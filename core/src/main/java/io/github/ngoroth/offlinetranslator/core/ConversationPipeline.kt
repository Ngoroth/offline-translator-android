package io.github.ngoroth.offlinetranslator.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

enum class ConversationPhase { READY, PREPARING, LISTENING, UNDERSTANDING, DRAINING, TRANSLATING, SPEAKING, ERROR }
enum class ConversationFailure {
    MODELS_MISSING, PREPARATION_FAILED, PERMISSION_DENIED, MICROPHONE_UNAVAILABLE,
    CAPTURE_FAILED, UNSUPPORTED_LANGUAGE, RECOGNITION_FAILED, TRANSLATION_FAILED, PLAYBACK_FAILED,
    UNDETERMINED_LANGUAGE, SPEECH_TOO_LONG,
}
enum class ConversationTranscriptStatus { UNDERSTANDING, TRANSLATING, SPEAKING, COMPLETE, ERROR, INCOMPLETE, INTERRUPTED }

data class ConversationTranscript(
    val id: Long,
    val direction: LanguagePair? = null,
    val original: String = "",
    val translation: String? = null,
    val status: ConversationTranscriptStatus = ConversationTranscriptStatus.UNDERSTANDING,
    val failure: ConversationFailure? = null,
    val latencyMillis: Long? = null,
    val latencyMeasured: Boolean = false,
    val translationFailure: TranslationFailure? = null,
)

data class ConversationState(
    val phase: ConversationPhase = ConversationPhase.READY,
    val sessionActive: Boolean = false,
    val captureActive: Boolean = false,
    val transcripts: List<ConversationTranscript> = emptyList(),
    val failure: ConversationFailure? = null,
    val translationFailure: TranslationFailure? = null,
    val translationRecoveryRequired: Boolean = false,
)

/** One foreground, automatically directed conversation with one turn per microphone opening. */
class ConversationPipeline(
    private val capture: SpeechCaptureEngine,
    private val recognition: ConversationRecognitionEngine,
    private val models: ConversationModelRepository,
    private val translation: TranslationEngine,
    private val output: ConversationSpeechOutput,
    private val ownerScope: CoroutineScope,
    speechOutputEnabled: Boolean = true,
) {
    private val control = Mutex()
    private val releaseLock = Any()
    private var releaseResult: Result<Unit> = Result.success(Unit)
    private val identifiers = AtomicLong(1)
    @Volatile private var active: Session? = null
    private val mutableState = MutableStateFlow(ConversationState())
    val state: StateFlow<ConversationState> = mutableState.asStateFlow()
    private val translating = MutableStateFlow(false)
    val translationInProgress: StateFlow<Boolean> = translating.asStateFlow()
    val releaseFailed: Boolean get() = synchronized(releaseLock) { releaseResult.isFailure }
    fun throwIfReleaseFailed() { synchronized(releaseLock) { releaseResult.exceptionOrNull() }?.let { throw it } }
    private val outputLock = Any()
    private val outputControl = Mutex()
    private val mutableSpeechOutputEnabled = MutableStateFlow(speechOutputEnabled)
    val speechOutputEnabled: StateFlow<Boolean> = mutableSpeechOutputEnabled.asStateFlow()
    private var outputGeneration = 0L
    private var outputWork: Deferred<*>? = null

    /** Revoke before any gate or disk wait; only the independent output child is cancelled. */
    fun disableSpeechOutput(): Long {
        val generation = synchronized(outputLock) {
            mutableSpeechOutputEnabled.value = false
            outputGeneration++
            outputWork?.cancel()
            outputGeneration
        }
        try { output.interruptCurrent() } catch (failure: Throwable) {
            recordReleaseFailure(failure, ConversationFailure.PLAYBACK_FAILED)
            active?.let { failSession(it, ConversationFailure.PLAYBACK_FAILED) }
        }
        return generation
    }

    fun isSpeechOutputRequestCurrent(generation: Long): Boolean =
        synchronized(outputLock) { outputGeneration == generation } && !releaseFailed

    /** Call only after local validation/readiness and the current-owner persistence commit. */
    fun enableSpeechOutput(generation: Long): Boolean = synchronized(outputLock) {
        if (outputGeneration != generation || releaseFailed) false else {
            mutableSpeechOutputEnabled.value = true
            true
        }
    }

    suspend fun checkSpeechOutput(
        readiness: suspend () -> SpeechOutputReadiness = { output.readiness() },
    ): SpeechOutputReadiness? {
        val generation = synchronized(outputLock) { outputGeneration.takeIf { mutableSpeechOutputEnabled.value } } ?: return null
        return runOutput(generation, readiness)
    }
    /** Final local attestation for an explicit enable commit, even while effectively off. */
    suspend fun checkSpeechOutputForEnable(): SpeechOutputReadiness? {
        val generation = synchronized(outputLock) { outputGeneration }
        return runOutput(generation) { output.readiness() }
    }


    /** Enable never installs. It shares the output-only revocation and actual native barrier. */
    suspend fun prepareSpeechOutput(
        generation: Long,
        readiness: suspend () -> SpeechOutputReadiness = { output.readiness() },
    ): SpeechOutputReadiness? = runOutput(generation) {
        val ready = readiness()
        if (ready != SpeechOutputReadiness.READY) return@runOutput ready
        output.prepare()
        output.readiness()
    }

    private suspend fun <T> runOutput(generation: Long, action: suspend () -> T): T? = outputControl.withLock {
        coroutineContext.ensureActive()
        if (!isSpeechOutputRequestCurrent(generation)) return@withLock null
        supervisorScope {
            val child = async(start = CoroutineStart.LAZY) { action() }
            synchronized(outputLock) {
                if (outputGeneration == generation) outputWork = child else child.cancel()
            }
            try {
                child.start()
                child.await()
            } catch (cancelled: CancellationException) {
                // Only a revoked output generation is benign. Parent Stop/owner loss still wins.
                coroutineContext.ensureActive()
                if (isSpeechOutputRequestCurrent(generation)) throw cancelled
                null
            } finally {
                withContext(NonCancellable) { child.join() }
                synchronized(outputLock) { if (outputWork === child) outputWork = null }
                try { output.throwIfReleaseFailed() } catch (failure: Throwable) {
                    recordReleaseFailure(failure, ConversationFailure.PLAYBACK_FAILED)
                    active?.let { failSession(it, ConversationFailure.PLAYBACK_FAILED) }
                    throw failure
                }
            }
        }
    }

    private class Session {
        @Volatile var accepting = true
        var opening: Opening? = null // Guarded by this session.
        lateinit var job: Job
    }

    /** Native preparation happens before the first microphone sample, never between speaker turns. */
    suspend fun start(): Boolean = control.withLock {
        val previous = active
        if (previous?.accepting == true) return@withLock false
        previous?.job?.join()
        synchronized(releaseLock) { releaseResult.exceptionOrNull() }?.let { throw it }
        val session = Session()
        session.job = ownerScope.launch(start = CoroutineStart.LAZY) { runSession(session) }
        active = session
        mutableState.value = ConversationState(phase = ConversationPhase.PREPARING, sessionActive = true)
        session.job.start()
        true
    }

    /** Foreground loss and Stop revoke ownership before any asynchronous cleanup can suspend. */
    fun interruptCurrent() {
        synchronized(outputLock) { outputGeneration++; outputWork?.cancel() }
        val session = active
        if (session != null) {
            synchronized(session) {
                session.opening?.let { opening ->
                    if (opening.tail != null || opening.committed > 0) {
                        opening.recovery?.let { publishRecovery(session, opening, it) }
                    }
                    opening.discard()
                }
                session.accepting = false
                session.opening = null
            }
        }
        mutableState.update { current -> current.copy(
            phase = if (current.failure == null) ConversationPhase.READY else ConversationPhase.ERROR,
            sessionActive = false,
            captureActive = false,
            transcripts = current.transcripts.map { row ->
                if (row.status in ACTIVE_TRANSCRIPT_STATUSES) row.copy(status = ConversationTranscriptStatus.INTERRUPTED)
                else row
            },
        ) }
        session?.job?.cancel()
        interruptLeases()
    }

    suspend fun stop(): Result<Unit> = withContext(NonCancellable) {
        interruptCurrent()
        control.withLock {
            val session = active
            if (session?.accepting == true) interruptCurrent()
            session?.job?.join()
            synchronized(releaseLock) { releaseResult }
        }
    }

    suspend fun clear(): Result<Unit> = withContext(NonCancellable) {
        interruptCurrent()
        control.withLock {
            val session = active
            if (session?.accepting == true) interruptCurrent()
            session?.job?.join()
            mutableState.value = ConversationState()
            synchronized(releaseLock) { releaseResult }
        }
    }

    private fun isCurrent(session: Session) = active === session && session.accepting

    private fun update(session: Session, transform: (ConversationState) -> ConversationState) {
        mutableState.update { if (isCurrent(session)) transform(it) else it }
    }

    private suspend fun runSession(session: Session) {
        try {
            if (!models.isConversationReady(speechOutputRequired = false) || translation.modelAvailability() != ModelAvailability.READY) {
                failSession(session, ConversationFailure.MODELS_MISSING)
                return
            }
            recognition.prepare()
            check(translation.prepare() == ModelAvailability.READY) { "Translation preparation failed" }
            val generation = synchronized(outputLock) { outputGeneration.takeIf { mutableSpeechOutputEnabled.value } }
            if (generation != null) {
                val resourcesReady = runOutput(generation) { models.isConversationReady(speechOutputRequired = true) }
                if (resourcesReady == false && isSpeechOutputRequestCurrent(generation)) {
                    failSession(session, ConversationFailure.MODELS_MISSING)
                    return
                }
                val ready = prepareSpeechOutput(generation)
                if (ready != null && ready != SpeechOutputReadiness.READY && isSpeechOutputRequestCurrent(generation)) {
                    failSession(session, ConversationFailure.MODELS_MISSING)
                    return
                }
            }
            while (isCurrent(session)) {
                coroutineContext.ensureActive()
                runTurn(session)
            }
        } catch (cancelled: CancellationException) {
            // A recognition provider can revoke its operation independently of an explicit Stop.
            if (isCurrent(session)) interruptCurrent()
            throw cancelled
        } catch (failure: TranslationFailure) {
            update(session) { it.copy(translationFailure = failure) }
            failSession(session, ConversationFailure.PREPARATION_FAILED)
        } catch (_: Exception) {
            failSession(session, ConversationFailure.PREPARATION_FAILED)
        } finally {
            synchronized(session) {
                session.accepting = false
                session.opening = null
            }
            interruptLeases()
            // Keep the completed owner until start() joins/replaces it; clearing it first lets
            // an old finalizer overwrite the state of a newly started session.
            mutableState.update {
                if (active === session) it.copy(sessionActive = false, captureActive = false) else it
            }
        }
    }

    /** All admission, transfer and settlement counters are guarded by the session. */
    private class Opening(val listener: ConversationSpeechCaptureListener, val id: Long) {
        val wake = Channel<Unit>(Channel.CONFLATED)
        val closed = CompletableDeferred<Unit>()
        val queue = ArrayDeque<SpeechSegment>()
        val source = Source()
        var waiting = 0L
        var outstanding = 0
        var committed = 0L
        var nextSample = -1L
        var exhausted = false
        var sealed = false
        var released = false
        var attempted = false
        var pending: Pending? = null
        var tail: Tail? = null
        var recovery: ConversationFailure? = null

        fun adjacent(start: Long) = start >= 0 && (nextSample < 0 || nextSample == start)

        fun eligible() = listener.supportsJoinedRecognition && !attempted && outstanding == 0 &&
            source.failure == null && !source.ambiguous

        fun discard() {
            queue.clear()
            pending = null
            tail = null
        }
    }

    private class Tail(val first: SpeechSegment, val second: SpeechSegment?)
    private class Pending(val start: Long, val ordinal: Long, val segment: SpeechSegment) {
        var started = false
        var result: Result<ConversationRecognitionResult>? = null
    }

    /** Keep pieces until direction is settled: a later disagreement changes every seam to a space. */
    private class Source {
        private class Piece(val text: String, val gap: Boolean)
        private val pieces = ArrayList<Piece>()
        private var gap = false
        private var undeterminedBlank: String? = null
        var units = 0L
            private set
        var failure: ConversationFailure? = null
            private set
        var direction: LanguagePair? = null
            private set
        var ambiguous = false
            private set

        fun append(result: Result<ConversationRecognitionResult>) {
            val value = result.getOrNull()
            val text = value?.text.orEmpty()
            val error = result.exceptionOrNull()
            if (error is SpeechTooLongException || text.length > MAX_TEXT_CHARACTERS) {
                failure = ConversationFailure.SPEECH_TOO_LONG
                gap = true
                return
            }
            if (value is UndeterminedLanguage) ambiguous = true
            if (text.isBlank()) {
                if (value is UndeterminedLanguage && pieces.isEmpty()) undeterminedBlank = text
                if (failure == null) failure = when {
                    value is UndeterminedLanguage -> ConversationFailure.UNDETERMINED_LANGUAGE
                    error is UnsupportedSpeechLanguageException -> ConversationFailure.UNSUPPORTED_LANGUAGE
                    else -> ConversationFailure.RECOGNITION_FAILED
                }
                gap = true
                return
            }
            if (value is RecognizedUtterance) {
                if (direction == null) direction = value.direction
                else if (direction != value.direction) ambiguous = true
            }
            val next = units + text.length + if (pieces.isEmpty()) 0 else 1
            check(next <= MAX_TRANSCRIPT_CHARACTERS)
            units = next
            pieces.add(Piece(text, gap))
            gap = false
        }

        fun snapshot(): String {
            if (pieces.isEmpty()) return undeterminedBlank.orEmpty()
            if (pieces.size == 1) return pieces.first().text
            val spaced = ambiguous || when (direction?.source?.value) {
                "zh", "ja", "th" -> false
                else -> true
            }
            return buildString(units.toInt()) {
                for ((index, piece) in pieces.withIndex()) {
                    if (index > 0) {
                        if (piece.gap) append('\n') else if (spaced) append(' ')
                    }
                    val text = piece.text
                    var from = 0
                    var to = text.length
                    if (index > 0) while (from < to && text[from].isWhitespace()) from++
                    if (index < pieces.lastIndex) while (to > from && text[to - 1].isWhitespace()) to--
                    append(text, from, to)
                }
            }
        }
    }

    // A retired listener never holds the FIFO, active audio or results.
    private inner class Listener(private val session: Session) : ConversationSpeechCaptureListener {
        override val supportsJoinedRecognition = recognition is ConversationRecognitionEngineWithParts

        private fun current() = session.opening?.takeIf {
            it.listener === this && !it.sealed && isCurrent(session)
        }

        override fun offerPart(
            startSample: Long, segment: SpeechSegment, cut: ConversationSpeechCut,
        ): ConversationSpeechAdmission {
            val opening = synchronized(session) {
                val turn = current() ?: return ConversationSpeechAdmission.REVOKED
                val count = segment.sampleCount
                val reserved = (turn.outstanding + 3L) * (MAX_TEXT_CHARACTERS + 1L)
                if (turn.exhausted || count < MIN_PART_SAMPLES || !turn.adjacent(startSample) ||
                    startSample > Long.MAX_VALUE - count || turn.waiting + count > MAX_WAITING_SAMPLES ||
                    turn.source.units + reserved > MAX_TRANSCRIPT_CHARACTERS
                ) {
                    turn.exhausted = true
                    return ConversationSpeechAdmission.EXHAUSTED
                }
                turn.pending = null
                turn.queue.addLast(segment)
                turn.waiting += count
                turn.outstanding++
                turn.committed++
                turn.nextSample = startSample + count
                turn
            }
            opening.wake.trySend(Unit)
            return ConversationSpeechAdmission.ACCEPTED
        }

        override fun canRecognizePendingSegment() = synchronized(session) {
            current()?.let { !it.exhausted && it.eligible() } == true
        }

        override fun offerPendingSegment(startSample: Long, segment: SpeechSegment): Boolean {
            val opening = synchronized(session) {
                val turn = current() ?: return false
                if (turn.exhausted || !turn.eligible() || !turn.adjacent(startSample) ||
                    startSample > Long.MAX_VALUE - segment.sampleCount) return false
                turn.attempted = true
                turn.pending = Pending(startSample, turn.committed, segment)
                turn
            }
            opening.wake.trySend(Unit)
            return true
        }

        override fun invalidatePendingSegment() {
            synchronized(session) { current()?.pending = null }
        }

        override fun onSegment(segment: SpeechSegment) = seal(0, segment, null, null, standalone = true)

        override fun onTerminal(
            startSample: Long, first: SpeechSegment, second: SpeechSegment?, failure: ConversationFailure?,
        ) = seal(startSample, first, second, failure)

        override fun onFailure(reason: SpeechCaptureFailure) =
            seal(0, null, null, reason.toConversationFailure())

        private fun seal(
            start: Long, first: SpeechSegment?, second: SpeechSegment?, failure: ConversationFailure?,
            standalone: Boolean = false,
        ) {
            val opening = synchronized(session) {
                val turn = current() ?: return
                turn.sealed = true
                val count = (first?.sampleCount ?: 0) + (second?.sampleCount ?: 0)
                val invalid = first != null && (!turn.adjacent(start) || start > Long.MAX_VALUE - count ||
                    standalone && turn.committed != 0L || count > RESERVE_SAMPLES ||
                    failure == null && second != null && (!supportsJoinedRecognition ||
                        count > ConversationRecognitionEngineWithParts.MAX_JOINED_SAMPLES))
                turn.recovery = when {
                    failure == ConversationFailure.PERMISSION_DENIED -> failure
                    turn.exhausted || invalid -> ConversationFailure.SPEECH_TOO_LONG
                    else -> failure
                }
                if (turn.recovery == ConversationFailure.PERMISSION_DENIED) turn.discard()
                else if (first != null && !invalid) turn.tail = Tail(first, second)
                val pending = turn.pending
                if (pending != null && (turn.recovery != null || second != null || first == null ||
                        pending.ordinal != turn.committed || pending.start != start ||
                        !first.sharesPcmWith(pending.segment))) turn.pending = null
                update(session) { it.copy(captureActive = false, phase = ConversationPhase.UNDERSTANDING) }
                turn
            }
            opening.closed.complete(Unit)
        }
    }

    private suspend fun runTurn(session: Session) = supervisorScope {
        val opening = Opening(Listener(session), identifiers.getAndIncrement())
        synchronized(session) {
            if (!isCurrent(session)) throw CancellationException("Conversation capture revoked")
            session.opening = opening
        }
        val consumer = async {
            try {
                consume(session, opening)
            } catch (cancelled: CancellationException) {
                session.job.cancel(cancelled)
                throw cancelled
            } catch (_: SpeechRecognitionPermissionException) {
                failSession(session, ConversationFailure.PERMISSION_DENIED)
            } catch (failure: SpeechRecognitionReleaseException) {
                recognitionReleaseFailed(session, failure)
            } catch (failure: Throwable) {
                failSession(session, ConversationFailure.RECOGNITION_FAILED)
                throw failure
            }
        }
        try {
            capture.start(opening.listener)
            synchronized(session) {
                if (!opening.sealed && session.opening === opening) {
                    update(session) { it.copy(phase = ConversationPhase.LISTENING, captureActive = true) }
                }
            }
            opening.closed.await()
            synchronized(session) {
                val failure = opening.recovery
                if (failure != null && isCurrent(session) &&
                    (failure == ConversationFailure.SPEECH_TOO_LONG || failure == ConversationFailure.CAPTURE_FAILED) &&
                    (opening.tail != null || opening.committed > 0)) {
                    publishRecovery(session, opening, failure)
                }
            }
            opening.recovery?.let { failure ->
                if (failure != ConversationFailure.SPEECH_TOO_LONG &&
                    (failure != ConversationFailure.CAPTURE_FAILED || opening.tail == null && opening.committed == 0L)
                ) failSession(session, failure)
            }
        } catch (cancelled: CancellationException) {
            if (isCurrent(session)) interruptCurrent()
            throw cancelled
        } catch (failure: Exception) {
            failSession(session, (failure as? SpeechCaptureException)?.reason?.toConversationFailure()
                ?: ConversationFailure.CAPTURE_FAILED)
        } finally {
            withContext(NonCancellable) {
                if (!interruptCapture()) failSession(session, ConversationFailure.CAPTURE_FAILED)
                stopCapture()
                if (releaseFailed) failSession(session, ConversationFailure.CAPTURE_FAILED)
            }
        }
        ensureActive()
        synchronized(session) { opening.released = true }
        opening.wake.trySend(Unit)
        consumer.await()
        ensureActive()
        val tail = synchronized(session) {
            if (!isCurrent(session)) return@supervisorScope
            opening.tail.also { opening.tail = null }
        }
        val single = opening.committed == 0L && opening.pending == null && opening.recovery == null
        if (single) publishRow(session, ConversationTranscript(opening.id))
        try {
            if (tail != null) finishRecognition(session, opening, tail)
        } catch (_: SpeechRecognitionPermissionException) {
            failSession(session, ConversationFailure.PERMISSION_DENIED)
            return@supervisorScope
        } catch (failure: SpeechRecognitionReleaseException) {
            recognitionReleaseFailed(session, failure)
            return@supervisorScope
        }
        ensureActive()
        val failure = opening.recovery ?: opening.source.failure
        val stop = opening.recovery != null || failure == ConversationFailure.SPEECH_TOO_LONG
        val text = opening.source.snapshot()
        synchronized(session) {
            if (!isCurrent(session)) return@supervisorScope
            session.opening = null
        }
        if (failure != null || opening.source.ambiguous) {
            val reason = failure ?: ConversationFailure.UNDETERMINED_LANGUAGE
            val incomplete = opening.recovery != null || failure != null && opening.source.units > 0
            publishRow(session, ConversationTranscript(opening.id, original = text, failure = reason,
                status = if (incomplete) ConversationTranscriptStatus.INCOMPLETE else ConversationTranscriptStatus.ERROR))
            if (stop) failSession(session, reason)
        } else {
            val direction = checkNotNull(opening.source.direction)
            val last = checkNotNull(tail).let { it.second ?: it.first }
            process(session, opening.id, direction, text, last.speechEndNanos, last.speechEndMeasured)
        }
    }

    private suspend fun consume(session: Session, opening: Opening) {
        for (signal in opening.wake) {
            while (true) {
                coroutineContext.ensureActive()
                val pending: Pending?
                val segment: SpeechSegment?
                synchronized(session) {
                    if (!isCurrent(session)) return
                    if (opening.sealed && !opening.released) {
                        pending = null
                        segment = null
                    } else {
                        segment = opening.queue.removeFirstOrNull()
                        if (segment != null) opening.waiting -= segment.sampleCount
                        pending = opening.pending?.takeIf { !opening.sealed && !it.started }
                        if (pending != null) pending.started = true
                        if (opening.released && segment == null) return
                    }
                }
                if (segment != null) {
                    val result = decode { recognizePart(segment) }
                    synchronized(session) {
                        if (!isCurrent(session) || opening.recovery == ConversationFailure.PERMISSION_DENIED) return
                        opening.source.append(result)
                        opening.outstanding--
                    }
                } else if (pending != null) {
                    val result = decode {
                        if (pending.ordinal == 0L) recognition.recognize(pending.segment)
                        else recognizePart(pending.segment)
                    }
                    synchronized(session) {
                        if (isCurrent(session) && opening.pending === pending) pending.result = result
                    }
                } else break
            }
        }
    }

    private suspend fun decode(call: suspend () -> ConversationRecognitionResult): Result<ConversationRecognitionResult> {
        coroutineContext.ensureActive()
        return try {
            Result.success(call())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SpeechRecognitionPermissionException) {
            throw failure
        } catch (failure: SpeechRecognitionReleaseException) {
            throw failure
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    private suspend fun finishRecognition(session: Session, opening: Opening, tail: Tail) {
        val matched = synchronized(session) {
            if (!isCurrent(session)) return
            opening.pending?.result.also { opening.pending = null }
        }
        val joined = tail.second != null && opening.recovery == null
        val result = matched ?: decode {
            when {
                joined -> (recognition as ConversationRecognitionEngineWithParts)
                    .recognizeJoined(tail.first, checkNotNull(tail.second))
                opening.committed != 0L || opening.recovery != null -> recognizePart(tail.first)
                else -> recognition.recognize(tail.first)
            }
        }
        synchronized(session) {
            if (!isCurrent(session)) return
            opening.source.append(result)
        }
        if (!joined && tail.second != null) {
            val second = decode { recognizePart(tail.second) }
            synchronized(session) { if (isCurrent(session)) opening.source.append(second) }
        }
    }

    private fun publishRecovery(session: Session, opening: Opening, failure: ConversationFailure) {
        publishRow(session, ConversationTranscript(opening.id, original = opening.source.snapshot(),
            status = ConversationTranscriptStatus.INCOMPLETE, failure = failure), ConversationPhase.DRAINING)
    }

    private fun publishRow(
        session: Session, row: ConversationTranscript, phase: ConversationPhase = ConversationPhase.UNDERSTANDING,
    ) = update(session) {
        val history = if (it.transcripts.lastOrNull()?.id == row.id) it.transcripts.dropLast(1) else it.transcripts
        it.copy(phase = phase, failure = row.failure, translationFailure = null,
            transcripts = boundedHistory(history + row))
    }

    private fun boundedHistory(rows: List<ConversationTranscript>): List<ConversationTranscript> {
        var units = 0
        for (index in rows.indices.reversed()) {
            val row = rows[index]
            units += row.original.length + (row.translation?.length ?: 0)
            if (units > MAX_HISTORY_CHARACTERS || rows.size - index > MAX_TRANSCRIPTS) return rows.drop(index + 1)
        }
        return rows
    }

    private suspend fun stopCapture() {
        try {
            capture.stop(flush = false)
        } catch (failure: Throwable) {
            recordReleaseFailure(failure, ConversationFailure.CAPTURE_FAILED)
        }
    }

    private suspend fun recognizePart(segment: SpeechSegment) =
        if (recognition is ConversationRecognitionEngineWithParts) recognition.recognizePart(segment)
        else recognition.recognize(segment)

    private suspend fun process(
        session: Session, id: Long, direction: LanguagePair, original: String, end: Long?, measured: Boolean,
    ) {
        val owner = coroutineContext
        fun checkCurrent() {
            owner.ensureActive()
            if (!isCurrent(session)) throw CancellationException("Conversation revoked")
        }
        checkCurrent()
        val row = ConversationTranscript(id, direction, original, status = ConversationTranscriptStatus.TRANSLATING)
        publishRow(session, row, ConversationPhase.TRANSLATING)
        var recoveryFailed = false
        val translated: String
        val generation: Long?
        translating.value = true
        try {
            translated = translateConversationText(translation, direction, original, ::checkCurrent) {
                recoveryFailed = true
            }
            checkCurrent()
            val lease = translation.preparation.value
            lease.lastFailure?.let { throw it }
            check(lease.phase != TranslationPreparationPhase.MISSING)
            generation = synchronized(outputLock) { outputGeneration.takeIf { mutableSpeechOutputEnabled.value } }
            publishRow(session, row.copy(translation = translated, status = if (generation == null)
                ConversationTranscriptStatus.COMPLETE else ConversationTranscriptStatus.SPEAKING),
                if (generation == null) ConversationPhase.TRANSLATING else ConversationPhase.SPEAKING)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            checkCurrent()
            val lease = translation.preparation.value
            val typed = error as? TranslationFailure ?: lease.lastFailure
            val unavailable = recoveryFailed || lease.phase == TranslationPreparationPhase.FAILED ||
                lease.phase == TranslationPreparationPhase.MISSING
            val fatal = typed is TranslationFailure.ModelMissing || typed is TranslationFailure.ArtifactCorrupt ||
                typed is TranslationFailure.RuntimeLoad || typed is TranslationFailure.Memory
            val reason = ConversationFailure.TRANSLATION_FAILED
            updateRow(session, id) { it.copy(status = ConversationTranscriptStatus.ERROR,
                failure = reason, translationFailure = typed) }
            update(session) { it.copy(failure = reason, translationFailure = typed,
                translationRecoveryRequired = unavailable) }
            if (fatal || unavailable) failSession(session, if (fatal) ConversationFailure.MODELS_MISSING else reason)
            return
        } finally {
            translating.value = false
        }
        if (generation == null) return
        try {
            runOutput(generation) {
                val quota = minOf(256, output.maximumInputLength())
                for (range in conversationSpeechRanges(translated, quota)) {
                    coroutineContext.ensureActive()
                    if (!isCurrent(session) || !isSpeechOutputRequestCurrent(generation)) return@runOutput
                    var awaitingStart = range.first == 0
                    try {
                        output.speak(direction.target, translated.substring(range)) { start ->
                            synchronized(outputLock) {
                                if (!awaitingStart || outputGeneration != generation) return@synchronized
                                awaitingStart = false
                                val presentation = start.presentationTimeNanos
                                val latency = if (end != null && presentation != null && end >= 0 && presentation >= end) {
                                    val nanos = presentation - end
                                    nanos / 1_000_000 + if (nanos % 1_000_000 == 0L) 0 else 1
                                } else null
                                updateRow(session, id) { it.copy(latencyMillis = latency,
                                    latencyMeasured = latency != null && measured && start.measured) }
                            }
                        }
                    } finally {
                        synchronized(outputLock) { awaitingStart = false }
                    }
                    output.throwIfReleaseFailed()
                }
            }
            checkCurrent()
            updateRow(session, id) { it.copy(status = ConversationTranscriptStatus.COMPLETE) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            checkCurrent()
            val reason = ConversationFailure.PLAYBACK_FAILED
            updateRow(session, id) { it.copy(status = ConversationTranscriptStatus.ERROR, failure = reason) }
            update(session) { it.copy(failure = reason) }
            if (isSpeechOutputRequestCurrent(generation)) {
                val ready = try {
                    checkSpeechOutput() == SpeechOutputReadiness.READY
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (!ready && isSpeechOutputRequestCurrent(generation)) failSession(session, reason)
            }
        }
    }

    private fun updateRow(session: Session, id: Long, transform: (ConversationTranscript) -> ConversationTranscript) {
        update(session) { it.copy(transcripts = it.transcripts.map { row -> if (row.id == id) transform(row) else row }) }
    }

    private fun recognitionReleaseFailed(session: Session, error: SpeechRecognitionReleaseException) {
        recordReleaseFailure(error.failure, ConversationFailure.RECOGNITION_FAILED)
        failSession(session, ConversationFailure.RECOGNITION_FAILED)
    }

    private fun failSession(session: Session, failure: ConversationFailure) {
        synchronized(session) {
            if (!isCurrent(session)) return
            session.opening?.let { opening ->
                if (opening.source.units > 0 || state.value.transcripts.lastOrNull()?.let {
                        it.id == opening.id && it.status == ConversationTranscriptStatus.INCOMPLETE
                    } == true) publishRecovery(session, opening, failure)
                opening.discard()
            }
            session.accepting = false
            session.opening = null
            mutableState.update { current ->
                if (active !== session) current else current.copy(
                    phase = ConversationPhase.ERROR,
                    failure = failure,
                    translationFailure = current.translationFailure.takeIf {
                        failure == ConversationFailure.MODELS_MISSING || failure == ConversationFailure.PREPARATION_FAILED ||
                            failure == ConversationFailure.TRANSLATION_FAILED
                    },
                    sessionActive = false,
                    captureActive = false,
                    transcripts = current.transcripts.map { row ->
                        if (row.status in ACTIVE_TRANSCRIPT_STATUSES) row.copy(
                            status = ConversationTranscriptStatus.ERROR,
                            failure = failure,
                        ) else row
                    },
                )
            }
        }
        session.job.cancel()
        interruptLeases()
    }

    private fun interruptCapture(): Boolean = try {
        capture.interruptCurrent()
        true
    } catch (failure: Throwable) {
        recordReleaseFailure(failure, ConversationFailure.CAPTURE_FAILED)
        false
    }

    private fun interruptLeases() {
        interruptCapture()
        try {
            output.interruptCurrent()
        } catch (failure: Throwable) {
            recordReleaseFailure(failure, ConversationFailure.PLAYBACK_FAILED)
        }
    }

    private fun recordReleaseFailure(caught: Throwable, reason: ConversationFailure) {
        synchronized(releaseLock) {
            val first = releaseResult.exceptionOrNull()
            if (first == null) {
                releaseResult = Result.failure(caught)
            } else if (first !== caught && !first.containsReleaseFailure(caught) && !caught.containsReleaseFailure(first)) {
                first.addSuppressed(caught)
            }
        }
        mutableState.update { it.copy(
            phase = ConversationPhase.ERROR,
            failure = it.failure ?: reason,
            sessionActive = false,
            captureActive = false,
        ) }
    }

    private fun Throwable.containsReleaseFailure(expected: Throwable): Boolean {
        if (this === expected) return true
        if (cause == null && suppressed.isEmpty()) return false
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        val pending = ArrayDeque<Throwable>()
        pending.add(this)
        while (pending.isNotEmpty()) {
            val next = pending.removeLast()
            if (next === expected) return true
            if (!seen.add(next)) continue
            next.cause?.let { pending.add(it) }
            pending.addAll(next.suppressed)
        }
        return false
    }

    private fun SpeechCaptureFailure.toConversationFailure() = when (this) {
        SpeechCaptureFailure.PERMISSION_DENIED -> ConversationFailure.PERMISSION_DENIED
        SpeechCaptureFailure.MICROPHONE_UNAVAILABLE -> ConversationFailure.MICROPHONE_UNAVAILABLE
        SpeechCaptureFailure.READ_FAILED -> ConversationFailure.CAPTURE_FAILED
    }

    companion object {
        const val MAX_TRANSCRIPTS = 30
        const val MAX_TEXT_CHARACTERS = 4_096
        const val MAX_TRANSCRIPT_CHARACTERS = 1_048_576
        const val MAX_HISTORY_CHARACTERS = 4_194_304
        private const val MAX_WAITING_SAMPLES = 8_388_608L
        private const val MIN_PART_SAMPLES = 96_000
        private const val RESERVE_SAMPLES = 353_024 + 2_048
        const val MAX_LATENCY_MILLIS = 2_000L
        private val ACTIVE_TRANSCRIPT_STATUSES = setOf(
            ConversationTranscriptStatus.UNDERSTANDING,
            ConversationTranscriptStatus.TRANSLATING,
            ConversationTranscriptStatus.SPEAKING,
        )
    }
}
