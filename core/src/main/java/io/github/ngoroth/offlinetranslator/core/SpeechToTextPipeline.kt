package io.github.ngoroth.offlinetranslator.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

enum class SpeechPipelinePhase {
    READY,
    LISTENING,
    STOPPING,
    RECOGNIZING,
    TRANSLATING,
    ERROR,
}

enum class SpeechFailureStage {
    MODELS,
    CAPTURE,
    RECOGNITION,
    TRANSLATION,
}

enum class SpeechFailureReason {
    SPEECH_MODELS_MISSING,
    TRANSLATION_MODEL_MISSING,
    PERMISSION_DENIED,
    MICROPHONE_UNAVAILABLE,
    AUDIO_READ_FAILED,
    EMPTY_TRANSCRIPT,
    RESULT_TOO_LARGE,
    RECOGNITION_FAILED,
    TRANSLATION_FAILED,
}

enum class SpeechTranscriptStatus {
    RECOGNIZING,
    TRANSLATING,
    COMPLETE,
    ERROR,
}

data class SpeechPipelineError(
    val stage: SpeechFailureStage,
    val reason: SpeechFailureReason,
)

data class SpeechTranscript(
    val id: Long,
    val direction: LanguagePair,
    val original: String = "",
    val translation: String? = null,
    val status: SpeechTranscriptStatus = SpeechTranscriptStatus.RECOGNIZING,
    val error: SpeechPipelineError? = null,
)

/** The unresolved Listening feed slot; only a non-null translation can earn visibility credit. */
data class ListeningDraft(val translation: String?, val startSample: Long?, val endSampleExclusive: Long?, val leaseEpoch: Long,
    val itemId: Long? = null, val translationPending: Boolean = false, val repeatedPrefix: String? = null)

interface ListeningDraftTranslation {
    /** Read without the lease lock. Every invalidation permanently retires the old epoch. */
    val listeningDraftEpoch: StateFlow<Long>
    /** Check [admit] at delegate entry; [onPrefix] is provisional and belongs only to this call. */
    suspend fun translateListeningDraft(epoch: Long, pair: LanguagePair, text: String,
        onPrefix: ((String) -> Unit)? = null, admit: () -> Boolean): String
}

data class SpeechPipelineState(
    val phase: SpeechPipelinePhase = SpeechPipelinePhase.READY,
    val direction: LanguagePair? = null,
    val sessionActive: Boolean = false,
    val captureActive: Boolean = false,
    val transcripts: List<SpeechTranscript> = emptyList(),
    val error: SpeechPipelineError? = null,
    val queueOverflow: Boolean = false,
    val droppedSegments: Int = 0,
    val queuedSegments: Int = 0,
    val listeningDraft: ListeningDraft? = null,
)

enum class SpeechSegmentPolicy(
    internal val resetHistoryOnStart: Boolean,
    internal val acceptLiveSegmentsDuringStop: Boolean,
    internal val reservedFinalSegments: Int,
    internal val retryFailedSegments: Boolean,
) {
    Listening(
        resetHistoryOnStart = true,
        acceptLiveSegmentsDuringStop = true,
        reservedFinalSegments = 2,
        retryFailedSegments = false,
    ),
    Evaluation(
        resetHistoryOnStart = false,
        acceptLiveSegmentsDuringStop = false,
        reservedFinalSegments = 0,
        retryFailedSegments = true,
    ),
}

/**
 * Publishes segments in order. Segmented Listening may recognize the head of the bounded queue
 * while translating its predecessor. Audio and transcript state stay in memory until [clear].
 */
class SpeechToTextPipeline(
    private val capture: SpeechCaptureEngine,
    private val recognition: SpeechRecognitionEngine,
    private val models: SpeechModelRepository,
    private val translation: TranslationEngine,
    private val ownerScope: CoroutineScope,
    private val policy: SpeechSegmentPolicy,
    private val listeningDraftTranslation: ListeningDraftTranslation? = null,
    private val listeningStream: Boolean = false,
    private val streamObserver: ListeningStreamObserver? = null,
    private val initialListeningPreview: Boolean = false,
    private val overlapListeningStages: Boolean = false,
    private val serviceReadiness: StateFlow<SpeechRecognitionReadiness>? = null,
) {
    init { require(!overlapListeningStages || policy == SpeechSegmentPolicy.Listening && !listeningStream) }

    private val controlMutex = Mutex()
    private val identifiers = AtomicLong(1L)
    @Volatile private var activeSession: Session? = null
    @Volatile private var revoked = false

    /** Permanently revoke this route before its joined, suspending teardown. */
    fun revoke() {
        revoked = true
        capture.interruptCurrent()
        activeSession?.let { session ->
            synchronized(session) { clearListeningDraftLocked(session) }?.cancel()
            session.worker?.cancel()
        }
    }

    private val mutableState = MutableStateFlow(SpeechPipelineState())
    val state: StateFlow<SpeechPipelineState> = mutableState.asStateFlow()

    private class Work(
        val id: Long,
        var segment: SpeechSegment?,
        var recognizedText: String? = null,
        var exactTranslation: String? = null,
        val timing: ListeningTranslationTiming? = null,
    ) {
        var recognitionAhead: CompletableDeferred<String>? = null
    }

    private class InvalidTranscript(val reason: SpeechFailureReason) : Exception()

    private class Session(
        val id: Long,
        val direction: LanguagePair,
        val listeningDraftEpoch: Long?,
        val recognitionWake: Channel<Unit>?,
    ) {
        val queue = ArrayDeque<Work>()
        val wake = Channel<Unit>(Channel.CONFLATED)
        var accepting = true
        var closed = false
        var finalSegments = 0
        var pendingRetry: Work? = null
        var retryRequested = false
        var captureFailure: SpeechPipelineError? = null
        var worker: Job? = null
        var recognitionWorker: Job? = null
        var translationRunning = false
        var listeningDraftGeneration = 0L
        var initialPreviewOffered = false
        var pendingListeningDraft: ListeningDraftSnapshot? = null
        var runningListeningDraft: Job? = null
        var open: ListeningBlock? = null
        var gate: () -> Boolean = { false }
        var cached: Pair<ListeningBlock, String>? = null
        var openId: Long? = null
        var streamRefresh = false
        var refreshTiming: ListeningTranslationTiming? = null
    }

    private sealed interface NextAction {
        data class Process(val work: Work) : NextAction
        data class ProcessListeningDraft(val snapshot: ListeningDraftSnapshot) : NextAction
        data object Wait : NextAction
        data object ProcessStreamRefresh : NextAction
        data object Finish : NextAction
        data object Abandon : NextAction
    }

    private fun serviceUnavailable() = serviceReadiness != null && serviceReadiness.value != SpeechRecognitionReadiness.READY

    /** Checks offline readiness, then starts one explicitly directed microphone session. */
    suspend fun start(direction: LanguagePair): Boolean = controlMutex.withLock {
        if (revoked || activeSession != null) return@withLock false

        val speechReady = try {
            models.isReady(direction)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!speechReady || serviceUnavailable()) {
            mutableState.value = mutableState.value.copy(
                phase = SpeechPipelinePhase.ERROR,
                direction = direction,
                error = SpeechPipelineError(
                    SpeechFailureStage.MODELS,
                    SpeechFailureReason.SPEECH_MODELS_MISSING,
                ),
            )
            return@withLock false
        }
        val translationReady = try {
            translation.modelAvailability() == ModelAvailability.READY
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!translationReady) {
            mutableState.value = mutableState.value.copy(
                phase = SpeechPipelinePhase.ERROR,
                direction = direction,
                error = SpeechPipelineError(
                    SpeechFailureStage.MODELS,
                    SpeechFailureReason.TRANSLATION_MODEL_MISSING,
                ),
            )
            return@withLock false
        }

        coroutineContext.ensureActive()
        if (revoked || serviceUnavailable()) return@withLock false
        val listeningDraftEpoch = listeningDraftTranslation?.listeningDraftEpoch?.value
        val session = Session(identifiers.getAndIncrement(), direction, listeningDraftEpoch,
            if (overlapListeningStages) Channel(Channel.CONFLATED) else null)
        activeSession = session
        mutableState.value = mutableState.value.copy(
            phase = SpeechPipelinePhase.LISTENING,
            direction = direction,
            sessionActive = true,
            captureActive = false,
            transcripts = if (policy.resetHistoryOnStart) emptyList() else mutableState.value.transcripts,
            droppedSegments = if (policy.resetHistoryOnStart) 0 else mutableState.value.droppedSegments,
            error = null,
            queueOverflow = false,
            queuedSegments = 0,
            listeningDraft = null,
        )
        session.worker = ownerScope.launch {
            session.recognitionWake?.let { wake ->
                session.recognitionWorker = launch { recognizeAhead(session, wake) }
            }
            // A selected Android service can be replaced even when no phrase is in flight.
            val monitor = serviceReadiness?.let { readiness ->
                launch {
                    readiness.first { it != SpeechRecognitionReadiness.READY }
                    val error = SpeechPipelineError(SpeechFailureStage.RECOGNITION, SpeechFailureReason.RECOGNITION_FAILED)
                    stopFailedSession(session, error)
                    session.worker?.cancel()
                }
            }
            try { runWorker(session) } finally {
                monitor?.cancel()
                session.recognitionWorker?.cancel()
            }
        }

        try {
            val listener = SessionListener(session)
            capture.start(when {
                listeningStream -> streamListener(session, listener)
                initialListeningPreview && listeningDraftEpoch != null -> object : ListeningDraftCaptureListener, SpeechCaptureListener by listener {
                    override val incrementalDrafts = recognition.incrementalDrafts
                    override fun onListeningDraft(snapshot: ListeningDraftSnapshot) = acceptListeningDraft(session, snapshot)

                    override fun canSplitListeningSegment(): Boolean = overlapListeningStages && synchronized(session) {
                        !revoked && activeSession === session && session.accepting && session.queue.isEmpty() &&
                            session.pendingListeningDraft == null && session.runningListeningDraft == null
                    }
                }
                else -> listener
            })
            synchronized(session) {
                if (session.accepting) {
                    updateActiveState(session) { it.copy(captureActive = true) }
                    if (session.pendingListeningDraft != null) session.wake.trySend(Unit)
                }
            }
            true
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { runCatching { capture.stop(flush = false) } }
            abandonSession(session)
            throw cancelled
        } catch (failure: SpeechCaptureException) {
            failCapture(session, failure.reason)
            false
        } catch (_: Exception) {
            failCapture(session, SpeechCaptureFailure.MICROPHONE_UNAVAILABLE)
            false
        }
    }

    private fun streamListener(session: Session, listener: SpeechCaptureListener) =
        object : ListeningStreamCaptureListener, SpeechCaptureListener by listener {
            override fun refreshListeningBlock(block: ListeningBlock?, hasHeadroom: () -> Boolean) {
                synchronized(session) {
                    if (revoked || activeSession !== session || !session.accepting) return
                    session.gate = hasHeadroom
                    val sourceChanged = session.open?.text != block?.text
                    session.open = block
                    if (sourceChanged) {
                        session.cached = null
                        session.listeningDraftGeneration++
                        if (session.openId == null && block != null) session.openId = identifiers.getAndIncrement()
                        session.streamRefresh = block != null
                        session.refreshTiming?.record("mtSuperseded")
                        session.refreshTiming = streamObserver?.takeIf { block != null }?.let {
                            ListeningTranslationTiming(it, identifiers.getAndIncrement(), false).also { timing -> timing.record("mtEnqueue") }
                        }
                    }
                    val eligible = session.streamRefresh && session.queue.isEmpty() && hasHeadroom()
                    if (sourceChanged || session.streamRefresh) updateActiveState(session) { state ->
                        val draft = state.listeningDraft
                        if (draft == null || draft.itemId != session.openId || !sourceChanged && draft.translation != null) state
                        else state.copy(listeningDraft = draft.copy(translation = null, translationPending = eligible))
                    }
                    if (eligible) session.wake.trySend(Unit)
                }
            }

            override fun closeListeningBlock(block: ListeningBlock): Boolean = synchronized(session) {
                if (revoked || activeSession !== session || session.closed || session.queue.size >= MAX_QUEUED_SEGMENTS) return@synchronized false
                val openStart = session.open?.startSample
                val closesOpenSlot = !(openStart != null && block.endSample?.let { it <= openStart } == true)
                val id = session.openId?.takeIf { closesOpenSlot } ?: identifiers.getAndIncrement()
                val validEpoch = session.listeningDraftEpoch == listeningDraftTranslation?.listeningDraftEpoch?.value
                val cached = session.cached?.takeIf { closesOpenSlot && validEpoch && it.first.text == block.text }?.second
                if (closesOpenSlot) {
                    updateActiveState(session) { state ->
                        val draft = state.listeningDraft
                        if (draft == null || draft.itemId != id || !validEpoch || cached != null) state
                        else state.copy(listeningDraft = draft.copy(translation = null, translationPending = true))
                    }
                    session.open = null
                    session.openId = null
                    session.cached = null
                    session.streamRefresh = false
                    session.refreshTiming?.record("mtSuperseded")
                    session.refreshTiming = null
                }
                val timing = streamObserver?.let { ListeningTranslationTiming(it, id, true) }
                timing?.record("mtEnqueue")
                session.queue.addLast(Work(id, null, block.text, cached, timing))
                updateActiveState(session) { it.copy(queuedSegments = session.queue.size) }
                session.wake.trySend(Unit)
                true
            }

            override fun failListeningStream(error: SpeechPipelineError, unprocessedSamples: Long) {
                synchronized(session) {
                    if (revoked || activeSession !== session) return
                    session.accepting = false
                    session.closed = true
                    session.captureFailure = error
                    updateActiveState(session) { it.copy(captureActive = false, listeningDraft = null, error = error,
                        queueOverflow = true, droppedSegments = it.droppedSegments + 1) }
                    session.wake.trySend(Unit)
                }
            }
        }

    private suspend fun processStreamRefresh(session: Session) {
        val translator = checkNotNull(listeningDraftTranslation)
        val epoch = checkNotNull(session.listeningDraftEpoch)
        val (block, timing, id, generation) = synchronized(session) {
            val current = session.open ?: return
            StreamRefresh(current, session.refreshTiming ?: streamObserver?.let {
                ListeningTranslationTiming(it, identifiers.getAndIncrement(), false).also { timing -> timing.record("mtEnqueue") }
            }, checkNotNull(session.openId), session.listeningDraftGeneration).also {
                session.streamRefresh = false
                session.refreshTiming = null
            }
        }
        var entered = false
        val result = try {
            withContext(timing ?: kotlin.coroutines.EmptyCoroutineContext) {
                translator.translateListeningDraft(epoch, session.direction, block.text) {
                    synchronized(session) {
                        val current = !revoked && activeSession === session && session.accepting &&
                            translator.listeningDraftEpoch.value == epoch &&
                            session.listeningDraftGeneration == generation && session.openId == id
                        val admissible = current && session.queue.isEmpty() && session.gate()
                        if (admissible) {
                            entered = true
                            setStreamDraftPending(session, id, true)
                        } else if (current) {
                            session.streamRefresh = true
                            setStreamDraftPending(session, id, false)
                        }
                        admissible
                    }
                }.trim()
            }
        } catch (failure: CancellationException) {
            null
        } catch (_: Exception) {
            null
        }
        if (!entered) timing?.record("mtRejectedBeforeEntry")
        synchronized(session) {
            coroutineContext.ensureActive()
            if (revoked || activeSession !== session || translator.listeningDraftEpoch.value != epoch) return
            val open = session.open?.takeIf { session.openId == id && session.listeningDraftGeneration == generation }
            if (result.isNullOrBlank() || result.length > MAX_TRANSLATION_CHARACTERS) {
                if (open != null) setStreamDraftPending(session, session.openId, false)
                return
            }
            val pending = session.queue.firstOrNull { it.id == id && it.recognizedText == block.text }
            if (pending != null) {
                pending.exactTranslation = result
            } else if (open != null && session.queue.isEmpty() && session.accepting) {
                session.cached = open to result
                val from = open.startSample
                val to = open.endSample
                if (from != null && to != null) updateActiveState(session) {
                    it.copy(listeningDraft = ListeningDraft(result, from, to, epoch, session.openId))
                }
                else setStreamDraftPending(session, id, false)
            } else if (open != null) setStreamDraftPending(session, id, false)
        }
    }

    private data class StreamRefresh(
        val block: ListeningBlock,
        val timing: ListeningTranslationTiming?,
        val id: Long,
        val generation: Long,
    )

    private fun setStreamDraftPending(session: Session, id: Long?, pending: Boolean) {
        updateActiveState(session) { state ->
            val draft = state.listeningDraft
            if (draft == null || draft.itemId != id || draft.translation != null || draft.translationPending == pending) state
            else state.copy(listeningDraft = draft.copy(translationPending = pending))
        }
    }

    private inner class SessionListener(private val session: Session) : SpeechCaptureListener {
        override fun onSegment(segment: SpeechSegment) = acceptSegment(session, segment)
        override fun onFinalSegment(segment: SpeechSegment) = acceptSegment(session, segment, terminal = true)
        override fun onFailure(reason: SpeechCaptureFailure) = failCapture(session, reason)
    }

    /** The Listening owner observes the lease epoch even when no translation call is active. */
    fun invalidateListeningDraft() {
        val session = activeSession ?: return
        synchronized(session) {
            if (session.listeningDraftEpoch == listeningDraftTranslation?.listeningDraftEpoch?.value) null
            else clearListeningDraftLocked(session)
        }?.cancel()
    }

    private fun acceptListeningDraft(session: Session, snapshot: ListeningDraftSnapshot) {
        synchronized(session) {
            if (!isListeningDraftCurrentLocked(session, snapshot)) return
            if (recognition.incrementalDrafts) {
                // Never queue previews behind final work. At most one replacement can wait.
                if (session.queue.isNotEmpty() || session.pendingRetry != null) return
            } else {
                if (session.initialPreviewOffered || session.listeningDraftGeneration != 0L) return
                session.initialPreviewOffered = true
            }
            session.pendingListeningDraft = snapshot
            session.wake.trySend(Unit)
        }
    }

    /** Called under the session monitor, which never acquires the translation lifetime lock. */
    private fun isListeningDraftCurrentLocked(session: Session, snapshot: ListeningDraftSnapshot) =
        !revoked && activeSession === session && session.accepting &&
            session.listeningDraftEpoch == listeningDraftTranslation?.listeningDraftEpoch?.value &&
            (snapshot.generation == session.listeningDraftGeneration || !recognition.incrementalDrafts && overlapListeningStages && snapshot.generation == 0L)

    private fun canProcessListeningDraftLocked(session: Session, snapshot: ListeningDraftSnapshot) =
        isListeningDraftCurrentLocked(session, snapshot) && mutableState.value.captureActive &&
            (overlapListeningStages || session.queue.isEmpty()) && session.pendingRetry == null

    private fun clearListeningDraftLocked(session: Session, speculativeOnly: Boolean = false): Job? {
        session.pendingListeningDraft = null
        updateActiveState(session) {
            val draft = it.listeningDraft ?: return@updateActiveState it
            when {
                !speculativeOnly || draft.itemId == null -> it.copy(listeningDraft = null)
                // Keep the accepted item's prefix but retire the speculative suffix at Stop.
                draft.repeatedPrefix != null -> it.copy(listeningDraft =
                    ListeningDraft(draft.repeatedPrefix, null, null, draft.leaseEpoch, draft.itemId))
                else -> it
            }
        }
        return session.runningListeningDraft
    }

    /** Stops microphone capture, flushes its final partial segment once, then drains in order. */
    suspend fun stop() = controlMutex.withLock {
        val session = activeSession ?: return@withLock
        val draftToCancel = synchronized(session) {
            if (!session.accepting) return@withLock
            session.accepting = false
            if (listeningStream) setStreamDraftPending(session, session.openId, false)
            mutableState.update { it.copy(
                phase = SpeechPipelinePhase.STOPPING,
                queuedSegments = session.queue.size,
            ) }
            if (listeningStream) null else clearListeningDraftLocked(session, speculativeOnly = true)
        }
        draftToCancel?.cancel()

        // Stop is committed once accepting is revoked. Finish the capture release and
        // queue closure together, even if the caller stops waiting during capture.stop().
        withContext(NonCancellable) {
            val finalSegment = try {
                capture.stop(flush = true)
            } catch (cancelled: CancellationException) {
                failCapture(session, SpeechCaptureFailure.MICROPHONE_UNAVAILABLE)
                throw cancelled
            } catch (_: Exception) {
                failCapture(session, SpeechCaptureFailure.MICROPHONE_UNAVAILABLE)
                null
            }

            synchronized(session) {
                if (activeSession !== session) return@withContext
                if (finalSegment != null && !enqueueLocked(session, finalSegment, terminal = true)) {
                    mutableState.update { current -> current.copy(
                        queueOverflow = true,
                        droppedSegments = if (current.droppedSegments == Int.MAX_VALUE) Int.MAX_VALUE else current.droppedSegments + 1,
                    ) }
                }
                session.closed = true
                mutableState.update { it.copy(
                    phase = if (session.pendingRetry == null) SpeechPipelinePhase.STOPPING else SpeechPipelinePhase.ERROR,
                    captureActive = false,
                    queuedSegments = session.queue.size,
                ) }
                session.wake.trySend(Unit)
            }
        }
        coroutineContext.ensureActive()
    }

    /** Retries only the failed ASR or MT stage; queued later segments remain behind it. */
    suspend fun retry(): Boolean = controlMutex.withLock {
        val session = activeSession ?: return@withLock false
        val pending = synchronized(session) {
            val work = session.pendingRetry ?: return@synchronized null
            session.retryRequested = true
            work
        } ?: return@withLock false

        updateTranscript(session, pending.id) { row ->
            row.copy(status = if (pending.recognizedText == null) SpeechTranscriptStatus.RECOGNIZING else SpeechTranscriptStatus.TRANSLATING, error = null)
        }
        mutableState.update { it.copy(
            phase = if (pending.recognizedText == null) SpeechPipelinePhase.RECOGNIZING else SpeechPipelinePhase.TRANSLATING,
            error = null,
        ) }
        session.wake.trySend(Unit)
        true
    }

    /** Cancels the owner session and drops all audio/transcript data held by this pipeline. */
    suspend fun clear() = controlMutex.withLock {
        val session = activeSession
        activeSession = null
        if (session != null) {
            synchronized(session) {
                session.accepting = false
                session.closed = true
                session.queue.clear()
                session.pendingRetry = null
                session.retryRequested = false
                session.pendingListeningDraft = null
                mutableState.update { if (it.listeningDraft == null) it else it.copy(listeningDraft = null) }
                session.wake.close()
            }
            session.worker?.cancel()
            withContext(NonCancellable) { runCatching { capture.stop(flush = false) } }
        }
        mutableState.value = SpeechPipelineState()
    }

    private fun acceptSegment(session: Session, segment: SpeechSegment, terminal: Boolean = false) {
        if (activeSession !== session) return
        val draftToCancel = synchronized(session) {
            if (activeSession !== session || session.closed) return
            if (!session.accepting && !terminal && !policy.acceptLiveSegmentsDuringStop) return
            val draft = if (session.listeningDraftEpoch != null) {
                session.listeningDraftGeneration++
                if (overlapListeningStages && !recognition.incrementalDrafts) null else clearListeningDraftLocked(session, speculativeOnly = true)
            } else null
            if (!enqueueLocked(session, segment, terminal)) {
                mutableState.update { current -> current.copy(
                    queueOverflow = true,
                    droppedSegments = if (current.droppedSegments == Int.MAX_VALUE) Int.MAX_VALUE else current.droppedSegments + 1,
                    queuedSegments = session.queue.size,
                ) }
            } else {
                mutableState.update { it.copy(queuedSegments = session.queue.size) }
            }
            session.wake.trySend(Unit)
            draft
        }
        draftToCancel?.cancel()
    }

    /** Caller holds the session monitor. */
    private fun enqueueLocked(session: Session, segment: SpeechSegment, terminal: Boolean): Boolean {
        if (terminal && policy.reservedFinalSegments > 0) {
            if (session.finalSegments >= policy.reservedFinalSegments) return false
            session.finalSegments++
        } else if (session.queue.size >= MAX_QUEUED_SEGMENTS) return false
        session.queue.addLast(Work(identifiers.getAndIncrement(), segment))
        if (session.translationRunning) session.recognitionWake?.trySend(Unit)
        return true
    }

    private fun failCapture(session: Session, reason: SpeechCaptureFailure) {
        if (activeSession !== session) return
        val error = SpeechPipelineError(
            SpeechFailureStage.CAPTURE,
            when (reason) {
                SpeechCaptureFailure.PERMISSION_DENIED -> SpeechFailureReason.PERMISSION_DENIED
                SpeechCaptureFailure.MICROPHONE_UNAVAILABLE -> SpeechFailureReason.MICROPHONE_UNAVAILABLE
                SpeechCaptureFailure.READ_FAILED -> SpeechFailureReason.AUDIO_READ_FAILED
            },
        )
        val draftToCancel = synchronized(session) {
            if (activeSession !== session) return
            session.accepting = false
            session.closed = true
            session.captureFailure = error
            mutableState.update { it.copy(
                phase = SpeechPipelinePhase.ERROR,
                captureActive = false,
                error = error,
                queuedSegments = session.queue.size,
                listeningDraft = null,
            ) }
            session.wake.trySend(Unit)
            clearListeningDraftLocked(session)
        }
        draftToCancel?.cancel()
    }

    private suspend fun runWorker(session: Session) {
        while (activeSession === session) {
            val action = synchronized(session) {
                when {
                    activeSession !== session -> NextAction.Abandon
                    session.pendingRetry != null && session.retryRequested -> {
                        session.retryRequested = false
                        NextAction.Process(session.pendingRetry!!)
                    }
                    session.pendingRetry != null -> NextAction.Wait
                    session.pendingListeningDraft != null && mutableState.value.captureActive ->
                        NextAction.ProcessListeningDraft(checkNotNull(session.pendingListeningDraft)).also {
                            session.pendingListeningDraft = null
                        }
                    overlapListeningStages && session.pendingListeningDraft != null -> NextAction.Wait
                    session.queue.isNotEmpty() -> {
                        mutableState.update { it.copy(queuedSegments = session.queue.size - 1) }
                        NextAction.Process(session.queue.removeFirst())
                    }
                    session.closed -> NextAction.Finish
                    session.streamRefresh && session.accepting && mutableState.value.captureActive && session.gate() -> {
                        NextAction.ProcessStreamRefresh
                    }
                    else -> NextAction.Wait
                }
            }

            when (action) {
                is NextAction.Process -> process(session, action.work)
                is NextAction.ProcessListeningDraft -> processListeningDraft(session, action.snapshot)
                NextAction.ProcessStreamRefresh -> processStreamRefresh(session)
                NextAction.Wait -> if (session.wake.receiveCatching().isClosed) return
                NextAction.Finish -> {
                    finish(session)
                    return
                }
                NextAction.Abandon -> return
            }
        }
    }

    private suspend fun processListeningDraft(session: Session, snapshot: ListeningDraftSnapshot) = coroutineScope {
        val translator = checkNotNull(listeningDraftTranslation)
        val inference = launch(start = CoroutineStart.LAZY) {
            if (!synchronized(session) { canProcessListeningDraftLocked(session, snapshot) }) return@launch
            val original = try {
                recognition.recognizeListeningDraft(session.direction, snapshot).trim()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch
            }
            if (original.isEmpty() || original.length > MAX_ORIGINAL_CHARACTERS) return@launch
            coroutineContext.ensureActive()
            if (!synchronized(session) { canProcessListeningDraftLocked(session, snapshot) }) return@launch
            val epoch = checkNotNull(session.listeningDraftEpoch)
            fun publish(text: String, request: Job? = null) {
                synchronized(session) {
                    if (request?.isActive != false && canProcessListeningDraftLocked(session, snapshot)) updateActiveState(session) {
                        it.copy(listeningDraft = ListeningDraft(text, snapshot.startSample, snapshot.endSampleExclusive, epoch))
                    }
                }
            }
            var publishedResult = false
            try {
                val translated = withRecognitionAhead(session) {
                    coroutineScope {
                        val request = checkNotNull(coroutineContext[Job])
                        val prefix: ((String) -> Unit)? = if (!overlapListeningStages) null else { text ->
                            if (text.length <= MAX_TRANSLATION_CHARACTERS && text.isNotBlank()) publish(text, request)
                        }
                        translator.translateListeningDraft(epoch, session.direction, original, prefix) {
                            synchronized(session) { canProcessListeningDraftLocked(session, snapshot) }
                        }
                    }.trim()
                }
                if (translated.isEmpty() || translated.length > MAX_TRANSLATION_CHARACTERS) return@launch
                coroutineContext.ensureActive()
                publish(translated)
                publishedResult = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A preview failure never consumes a final.
            } finally {
                if (!publishedResult && overlapListeningStages && !recognition.incrementalDrafts) synchronized(session) { clearListeningDraftLocked(session) }
            }
        }
        val registered = synchronized(session) {
            if (!canProcessListeningDraftLocked(session, snapshot)) false
            else { session.runningListeningDraft = inference; true }
        }
        if (!registered) inference.cancel()
        try {
            // Joining the cancelled child still waits for a non-interruptible native call.
            inference.join()
        } finally {
            synchronized(session) { if (session.runningListeningDraft === inference) session.runningListeningDraft = null }
        }
    }

    /** Keep the lookahead in its original queue slot, including until failure/drain accounting. */
    private suspend fun recognizeAhead(session: Session, wake: Channel<Unit>) {
        for (signal in wake) {
            val work = synchronized(session) {
                session.queue.firstOrNull()?.takeIf {
                    session.translationRunning && !revoked && activeSession === session && it.recognitionAhead == null
                }?.also { it.recognitionAhead = CompletableDeferred() }
            } ?: continue
            val result = checkNotNull(work.recognitionAhead)
            try {
                result.complete(recognize(session, checkNotNull(work.segment)))
            } catch (failure: Exception) {
                result.completeExceptionally(failure)
                coroutineContext.ensureActive()
            }
        }
    }

    private inline fun <T> withRecognitionAhead(session: Session, translate: () -> T): T {
        val wake = session.recognitionWake ?: return translate()
        synchronized(session) {
            session.translationRunning = true
            if (session.queue.isNotEmpty()) wake.trySend(Unit)
        }
        try { return translate() } finally { synchronized(session) { session.translationRunning = false } }
    }

    private suspend fun recognize(session: Session, segment: SpeechSegment): String {
        val text = recognition.recognize(session.direction, segment).trim()
        if (text.isEmpty()) throw InvalidTranscript(SpeechFailureReason.EMPTY_TRANSCRIPT)
        if (text.length > MAX_ORIGINAL_CHARACTERS) throw InvalidTranscript(SpeechFailureReason.RESULT_TOO_LARGE)
        return text
    }

    private suspend fun process(session: Session, work: Work) {
        if (activeSession !== session) return
        val existing = mutableState.value.transcripts.any { it.id == work.id }
        if (!existing) {
            setTranscript(session, SpeechTranscript(work.id, session.direction))
        } else {
            updateTranscript(session, work.id) {
                it.copy(
                    status = if (work.recognizedText == null) SpeechTranscriptStatus.RECOGNIZING else SpeechTranscriptStatus.TRANSLATING,
                    error = null,
                )
            }
        }
        try {
            var original = work.recognizedText
            if (original == null) {
                updateActiveState(session) { it.copy(phase = SpeechPipelinePhase.RECOGNIZING, error = null) }
                original = work.recognitionAhead?.await() ?: recognize(session, checkNotNull(work.segment))
                work.recognizedText = original
                work.segment = null
                coroutineContext.ensureActive()
                if (revoked || activeSession !== session) return
            }
            updateTranscript(session, work.id) {
                it.copy(original = original, status = SpeechTranscriptStatus.TRANSLATING, error = null)
            }
            updateActiveState(session) { it.copy(phase = SpeechPipelinePhase.TRANSLATING, error = null) }
            val translated = work.exactTranslation?.takeIf {
                session.listeningDraftEpoch == listeningDraftTranslation?.listeningDraftEpoch?.value
            }?.also { work.timing?.record("mtExactReuse") } ?: withContext(work.timing ?: kotlin.coroutines.EmptyCoroutineContext) {
                withRecognitionAhead(session) { translateFinal(session, work.id, original).trim() }
            }
            if (translated.isEmpty() || translated.length > MAX_TRANSLATION_CHARACTERS) {
                throw IllegalStateException("Translation result is outside the accepted size")
            }
            coroutineContext.ensureActive()
            if (revoked || activeSession !== session) return
            updateActiveState(session) { current ->
                requireCurrentFinalLease(session)
                val complete = current.transcripts.map { row ->
                    if (row.id == work.id) row.copy(translation = translated, status = SpeechTranscriptStatus.COMPLETE, error = null)
                    else row
                }
                current.copy(transcripts = complete,
                    captureActive = current.captureActive && !(listeningStream && !isAccepting(session)),
                    listeningDraft = current.listeningDraft?.takeUnless { it.itemId == work.id || overlapListeningStages && it.itemId == null })
            }
            synchronized(session) {
                if (session.pendingRetry === work) session.pendingRetry = null
            }
            if (!isAccepting(session)) {
                updateActiveState(session) { it.copy(phase = SpeechPipelinePhase.STOPPING, error = null) }
            } else {
                updateActiveState(session) { it.copy(phase = SpeechPipelinePhase.LISTENING, error = null) }
            }
        } catch (failure: Exception) {
            if (failure is CancellationException && policy.retryFailedSegments) throw failure
            val stage = if (work.recognizedText == null) SpeechFailureStage.RECOGNITION else SpeechFailureStage.TRANSLATION
            val reason = if (stage == SpeechFailureStage.RECOGNITION) {
                (failure as? InvalidTranscript)?.reason ?: SpeechFailureReason.RECOGNITION_FAILED
            } else {
                SpeechFailureReason.TRANSLATION_FAILED
            }
            if (!revoked && activeSession === session) {
                failWork(session, work, stage, reason)
                if (!policy.retryFailedSegments && (failure is CancellationException ||
                        failure is SpeechRecognitionReleaseException || serviceUnavailable() || !hasCurrentFinalLease(session))) {
                    stopFailedSession(session, SpeechPipelineError(stage, reason))
                }
            }
            if (failure is CancellationException) throw failure
        }
    }

    private suspend fun stopFailedSession(session: Session, error: SpeechPipelineError): Unit = withContext(NonCancellable) {
        // A concurrent Stop owns its flush. Wait for all its accepted tails before retiring the queue.
        controlMutex.withLock {
            if (revoked || activeSession !== session) return@withLock
            try {
                if (!synchronized(session) { session.closed }) {
                    capture.interruptCurrent()
                    capture.stop(flush = false)
                }
            } finally {
                session.recognitionWorker?.cancelAndJoin()
                finish(session, error)
            }
        }
    }

    private fun hasCurrentFinalLease(session: Session) = listeningStream || translation !is ListeningPrefixTranslation ||
        session.listeningDraftEpoch == listeningDraftTranslation?.listeningDraftEpoch?.value

    private fun requireCurrentFinalLease(session: Session) {
        if (!hasCurrentFinalLease(session)) throw CancellationException("Listening lease was replaced")
    }

    private suspend fun translateFinal(session: Session, id: Long, text: String): String {
        val epoch = session.listeningDraftEpoch
        if (listeningStream || epoch == null || translation !is ListeningPrefixTranslation) {
            return translation.translate(session.direction, text)
        }
        val lease = checkNotNull(listeningDraftTranslation)
        requireCurrentFinalLease(session)
        // The child job is the callback's request identity. Retained callbacks cannot write
        // after this invocation returns, even if another request is using the same lease.
        return coroutineScope {
            val request = checkNotNull(coroutineContext[Job])
            translation.translateListeningWithPrefix(session.direction, text) { prefix ->
                if (prefix.length <= MAX_TRANSLATION_CHARACTERS && prefix.isNotBlank()) synchronized(session) {
                    updateActiveState(session) { state ->
                        if (request.isActive && !revoked &&
                            session.captureFailure == null && lease.listeningDraftEpoch.value == epoch) {
                            // The first full translation starts from the beginning of the preview.
                            // Keep it readable only while the translator repeats the exact same start.
                            val draft = state.listeningDraft
                            val preview = draft?.translation
                            if (draft != null && (draft.itemId == null || draft.repeatedPrefix != null) && preview != null &&
                                prefix.length < preview.length && preview.startsWith(prefix)) {
                                state.copy(listeningDraft = draft.copy(itemId = id, repeatedPrefix = prefix))
                            } else state.copy(listeningDraft = ListeningDraft(prefix, null, null, epoch, id))
                        } else state
                    }
                }
            }
        }
    }

    private fun failWork(
        session: Session,
        work: Work,
        stage: SpeechFailureStage,
        reason: SpeechFailureReason,
    ) {
        if (activeSession !== session) return
        val error = SpeechPipelineError(stage, reason)
        if (policy.retryFailedSegments) synchronized(session) { session.pendingRetry = work }
        updateActiveState(session) { state ->
            state.copy(
                transcripts = state.transcripts.map { row ->
                    if (row.id != work.id) row else row.copy(
                        original = work.recognizedText.orEmpty(), status = SpeechTranscriptStatus.ERROR, error = error)
                },
                listeningDraft = state.listeningDraft?.takeUnless { it.itemId == work.id || overlapListeningStages && it.itemId == null },
            )
        }
        updateActiveState(session) {
            if (!policy.retryFailedSegments) it.copy(
                phase = if (isAccepting(session)) SpeechPipelinePhase.LISTENING else SpeechPipelinePhase.STOPPING,
                droppedSegments = it.droppedSegments + if (it.droppedSegments == Int.MAX_VALUE) 0 else 1,
            ) else it.copy(phase = SpeechPipelinePhase.ERROR, error = error)
        }
    }

    private fun setTranscript(session: Session, transcript: SpeechTranscript) {
        if (activeSession !== session) return
        mutableState.update { current ->
            if (activeSession !== session) current
            else current.copy(
                transcripts = (current.transcripts + transcript)
                    .takeLast(MAX_VISIBLE_TRANSCRIPTS),
            )
        }
    }

    private fun updateTranscript(session: Session, id: Long, transform: (SpeechTranscript) -> SpeechTranscript) {
        if (activeSession !== session) return
        mutableState.update { current ->
            if (activeSession !== session) current
            else current.copy(transcripts = current.transcripts.map { if (it.id == id) transform(it) else it })
        }
    }

    private inline fun updateActiveState(session: Session, transform: (SpeechPipelineState) -> SpeechPipelineState) {
        mutableState.update { current -> if (activeSession === session) transform(current) else current }
    }

    private fun isAccepting(session: Session): Boolean = synchronized(session) { session.accepting }

    private fun finish(session: Session, terminalError: SpeechPipelineError? = null) {
        synchronized(session) {
            if (activeSession !== session) return
            activeSession = null
            val failure = terminalError ?: session.captureFailure
            // Normal Stop drains to an empty queue. A terminal provider fault cannot run
            // more inference, but each already accepted item still owns a place in history.
            val gaps = if (terminalError == null || session.queue.isEmpty()) emptyList() else session.queue.map { work ->
                SpeechTranscript(work.id, session.direction, original = work.recognizedText.orEmpty(),
                    status = SpeechTranscriptStatus.ERROR, error = terminalError)
            }
            mutableState.update { current ->
                var lost = gaps.size
                val rows = if (terminalError == null) current.transcripts else current.transcripts.map { row ->
                    if (row.status == SpeechTranscriptStatus.RECOGNIZING || row.status == SpeechTranscriptStatus.TRANSLATING) {
                        lost++
                        row.copy(status = SpeechTranscriptStatus.ERROR, error = terminalError)
                    } else row
                }
                current.copy(
                    phase = if (failure == null) SpeechPipelinePhase.READY else SpeechPipelinePhase.ERROR,
                    direction = null,
                    sessionActive = false,
                    captureActive = false,
                    error = failure,
                    transcripts = if (gaps.isEmpty()) rows else (rows + gaps).takeLast(MAX_VISIBLE_TRANSCRIPTS),
                    droppedSegments = current.droppedSegments + minOf(lost, Int.MAX_VALUE - current.droppedSegments),
                    queuedSegments = 0,
                    listeningDraft = null,
                )
            }
            session.queue.clear()
            session.pendingRetry = null
            session.wake.close()
        }
    }

    private fun abandonSession(session: Session) {
        if (activeSession !== session) return
        activeSession = null
        synchronized(session) {
            session.accepting = false
            session.closed = true
            session.queue.clear()
            session.pendingRetry = null
            session.pendingListeningDraft = null
            session.wake.close()
        }
        mutableState.value = SpeechPipelineState()
    }

    companion object {
        const val MAX_QUEUED_SEGMENTS = 3
        const val MAX_VISIBLE_TRANSCRIPTS = 30
        const val MAX_ORIGINAL_CHARACTERS = 2_048
        const val MAX_TRANSLATION_CHARACTERS = 4_096
    }
}
