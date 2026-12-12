package io.github.ngoroth.offlinetranslator.sherpa

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureEngine
import io.github.ngoroth.offlinetranslator.core.ListeningDraftCaptureListener
import io.github.ngoroth.offlinetranslator.core.ListeningDraftSnapshot
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureException
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureFailure
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureListener
import io.github.ngoroth.offlinetranslator.core.SpeechModelRole
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.ListeningStreamCaptureListener
import io.github.ngoroth.offlinetranslator.core.ListeningStreamObserver
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/** Emits bounded 16 kHz speech segments while the foreground owner keeps it active. */
class SherpaSpeechCaptureEngine internal constructor(
    private val microphone: AndroidMicrophoneSource,
    private val createSegmenter: suspend ((Long) -> Pair<Long, Boolean>?) -> PcmSegmenter,
    private val models: SpeechModelStore? = null,
    private val vadModelId: String = "",
    private val vadMinSilenceMs: Int = 700,
    private val listening: Boolean = false,
    private val whisperDirection: LanguagePair? = null,
    val streamObserver: ListeningStreamObserver? = null,
    private val openPcm: (() -> ListeningPcmSource)? = null,
    private val whisperModelId: String = WhisperConversationRecognitionEngine.MODEL_ID,
    readerDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SpeechCaptureEngine {
    constructor(
        context: Context,
        models: SpeechModelStore,
        vadModelId: String,
        vadMinSilenceMs: Int,
        listening: Boolean = false,
        whisperDirection: LanguagePair? = null,
        streamObserver: ListeningStreamObserver? = null,
        openPcm: (() -> ListeningPcmSource)? = null,
        whisperModelId: String = WhisperConversationRecognitionEngine.MODEL_ID,
    ) : this(AndroidMicrophoneSource(context), { speechEndTime ->
        SherpaSpeechSegmenter.create(models, vadModelId, vadMinSilenceMs, speechEndTime = speechEndTime)
    }, models, vadModelId, vadMinSilenceMs, listening, whisperDirection, streamObserver, openPcm, whisperModelId)
    private val scope = CoroutineScope(SupervisorJob() + readerDispatcher)
    private val control = Mutex()
    private val closed = AtomicBoolean(false)
    private val microphoneOwnership = Any()
    private val releaseLock = Any()
    private var releaseFailure: Throwable? = null
    private var interruptionGeneration = 0L
    @Volatile private var running: Running? = null
    private var whisper: WhisperWindowRecognizer? = null
    val rollingWhisperModelId: String? get() = if (whisperDirection != null) whisperModelId else null

    private class Running(
        val mic: ListeningPcmSource,
        val callbacks: PcmCaptureCallbacks?,
        val listener: SpeechCaptureListener,
    ) {
        lateinit var job: Job
        var stream: ListeningStreamIngress? = null
        @Volatile var stopRequested = false
        @Volatile var flush = false
        @Volatile var tail: SpeechSegment? = null
    }

    @OptIn(DelicateCoroutinesApi::class)
    override suspend fun start(listener: SpeechCaptureListener) = control.withLock {
        throwIfReleaseFailed()
        check(!closed.get()) { "Capture engine is closed" }
        check(running?.job?.isCompleted != false) { "Microphone already active" }
        val generation = synchronized(microphoneOwnership) { interruptionGeneration }
        var mic: AndroidMicrophoneSource.Session? = null
        // Load native VAD before acquiring the microphone; Stop can revoke a pending start.
        val direction = whisperDirection
        val streamListener = direction?.let { listener as ListeningStreamCaptureListener }
        val recognizer = direction?.let { pair ->
            whisper ?: SherpaModelFactories.createWhisperWindowRecognizer(
                requireNotNull(models), models.catalog.model(whisperModelId), pair,
            ).also { whisper = it }
        }
        var detector = direction?.let { SherpaSpeechSegmenter.createListeningEndpointDetector(requireNotNull(models), vadModelId, vadMinSilenceMs) }
        val callbacks = if (direction != null) null else if (listening) PcmCaptureCallbacks.listening(listener) { onDraft, canSplit ->
            SherpaSpeechSegmenter.createListening(requireNotNull(models), vadModelId, vadMinSilenceMs, onDraft,
                earlyBoundaries = true, canSplit = canSplit)
        } else PcmCaptureCallbacks(
            createSegmenter { mic?.speechEndTime(it) },
            listener,
        )
        val context = coroutineContext
        try {
            synchronized(microphoneOwnership) {
                context.ensureActive()
                check(!closed.get()) { "Capture engine is closed" }
                if (generation != interruptionGeneration) {
                    throw CancellationException("Microphone start was interrupted")
                }
                val opened = openPcm?.invoke() ?: microphone.open().also { mic = it }.let { MicrophonePcmSource(it, listening) }
                val session = Running(opened, callbacks, listener)
                if (direction != null) {
                    session.stream = ListeningStreamIngress(scope, direction, requireNotNull(streamListener),
                        streamObserver, requireNotNull(detector), requireNotNull(recognizer)::decode, opened::stop)
                    detector = null
                }
                running = session
                // Even cancellation before dispatch must enter readLoop's ownership finally block.
                session.job = scope.launch(start = CoroutineStart.ATOMIC) { readLoop(session) }
            }
        } catch (failure: Throwable) {
            cleanup(failure, { mic?.release() }) {
                try { detector?.close() } finally { callbacks?.close() }
            }
            throw failure
        }
    }

    override suspend fun stop(flush: Boolean): SpeechSegment? = withContext(NonCancellable) {
        control.withLock {
            val session = synchronized(microphoneOwnership) {
                interruptionGeneration += 1
                running?.also {
                    it.flush = flush
                    it.stopRequested = true
                    stopMicrophone(it)
                }
            }
            session?.job?.join()
            synchronized(microphoneOwnership) { running = null }
            // Carry the attestation out as data so a suspension cannot rewrap the native fault.
            runCatching {
                throwIfReleaseFailed()
                session?.tail
            }
        }
    }.getOrThrow()

    /** Called synchronously by lifecycle ON_STOP before the suspending cleanup begins. */
    override fun interruptCurrent() {
        synchronized(microphoneOwnership) {
            interruptionGeneration += 1
            running?.let(::stopMicrophone)
        }
    }

    private fun stopMicrophone(session: Running) {
        try {
            session.mic.stop()
        } catch (failure: Throwable) {
            retainReleaseFailure(failure)
        }
    }

    private fun retainReleaseFailure(failure: Throwable) = synchronized(releaseLock) {
        val previous = releaseFailure
        if (previous == null) releaseFailure = failure
        else if (previous !== failure && previous.suppressed.none { it === failure }) previous.addSuppressed(failure)
    }

    private fun throwIfReleaseFailed() {
        synchronized(releaseLock) { releaseFailure }?.let { throw it }
        microphone.throwIfReleaseFailed()
    }

    private inline fun cleanup(primary: Throwable?, release: () -> Unit, closeSegmenter: () -> Unit): Boolean {
        val microphoneFailure = runCatching(release).exceptionOrNull()
        val segmenterFailure = runCatching(closeSegmenter).exceptionOrNull()
        if (microphoneFailure == null && segmenterFailure == null) return true
        val failure = primary ?: microphoneFailure ?: requireNotNull(segmenterFailure)
        for (secondary in listOfNotNull(microphoneFailure, segmenterFailure)) {
            if (secondary !== failure && failure.suppressed.none { it === secondary }) failure.addSuppressed(secondary)
        }
        retainReleaseFailure(failure)
        return false
    }

    private suspend fun readLoop(session: Running) {
        val readBuffer = ShortArray(2_048)
        var failure: Exception? = null
        try {
            while (!session.stopRequested && !closed.get()) {
                val count = session.mic.read(readBuffer)
                if (count == 0) {
                    if (session.mic.isStopped) break
                    continue
                }
                session.stream?.accept(readBuffer, count) ?: session.callbacks?.accept(readBuffer, count)
            }
            if (session.flush && !closed.get()) session.callbacks?.flush { session.tail = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!session.stopRequested && !closed.get()) failure = error
        } finally {
            val released = cleanup(failure, session.mic::release) {}
            try {
                withContext(NonCancellable) { session.stream?.finish(released && session.flush && !closed.get()) }
            } finally {
                cleanup(failure, { session.stream?.close() }, { session.callbacks?.close() })
            }
            failure?.let {
                session.listener.onFailure((it as? SpeechCaptureException)?.reason ?: SpeechCaptureFailure.READ_FAILED)
            }
        }
    }

    override fun close() {
        requestClose()
        throwIfReleaseFailed()
    }

    private fun requestClose() {
        if (closed.compareAndSet(false, true)) {
            interruptCurrent()
            scope.cancel()
        }
    }

    override suspend fun closeAndJoin() {
        requestClose()
        withContext(NonCancellable) {
            control.withLock {
                scope.coroutineContext[Job]?.join()
                synchronized(microphoneOwnership) { running = null }
                whisper?.close()
                whisper = null
            }
        }
        throwIfReleaseFailed()
    }

    init {
        if (models != null) {
            require(vadMinSilenceMs in 300..1500)
            require(models.catalog.model(vadModelId).role == SpeechModelRole.VAD) { "Selected model is not a VAD" }
        }
    }
}

/** Physical input or a paced test reader, with the same stop/release lifecycle. */
interface ListeningPcmSource {
    val isStopped: Boolean
    suspend fun read(buffer: ShortArray): Int
    fun stop()
    fun release()
}

private class MicrophonePcmSource(
    private val session: AndroidMicrophoneSource.Session,
    private val retainReadOnStop: Boolean,
) : ListeningPcmSource {
    override val isStopped get() = session.isStopped
    override suspend fun read(buffer: ShortArray) = session.read(buffer, retainReadOnStop)
    override fun stop() { session.stop() }
    override fun release() { session.release() }
}

/** Binds only the listener for this reader, including the existing terminal tail protocol. */
internal class PcmCaptureCallbacks(
    private val segmenter: PcmSegmenter,
    private val listener: SpeechCaptureListener,
) : AutoCloseable {
    private val onSegment = listener::onSegment

    fun accept(pcm: ShortArray, count: Int) = segmenter.accept(pcm, count = count, onSegment = onSegment)

    fun flush(onTail: (SpeechSegment) -> Unit) {
        var tail: SpeechSegment? = null
        segmenter.flush { next ->
            tail?.let(listener::onFinalSegment)
            tail = next
            onTail(next)
        }
    }

    override fun close() = segmenter.close()

    companion object {
        suspend fun listening(
            listener: SpeechCaptureListener,
            createSegmenter: suspend (((ListeningDraftSnapshot) -> Unit)?, (() -> Boolean)?) -> ListeningSegmenter,
        ): PcmCaptureCallbacks {
            val drafts = listener as? ListeningDraftCaptureListener
            val segmenter = createSegmenter(drafts?.let { it::onListeningDraft }, drafts?.let { it::canSplitListeningSegment })
            return PcmCaptureCallbacks(segmenter, listener)
        }
    }
}
