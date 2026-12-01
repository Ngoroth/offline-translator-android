package io.github.ngoroth.offlinetranslator.sherpa

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureEngine
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureException
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureFailure
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureListener
import io.github.ngoroth.offlinetranslator.core.SpeechModelRole
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
    private val createSegmenter: suspend (speechEndTime: (Long) -> Pair<Long, Boolean>?) -> PcmSegmenter,
) : SpeechCaptureEngine {
    constructor(
        context: Context,
        models: SpeechModelStore,
        vadModelId: String,
        vadMinSilenceMs: Int,
        listening: Boolean = false,
    ) : this(AndroidMicrophoneSource(context), segmenterFactory(models, vadModelId, vadMinSilenceMs, listening))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val control = Mutex()
    private val closed = AtomicBoolean(false)
    private val microphoneOwnership = Any()
    private val releaseLock = Any()
    private var releaseFailure: Throwable? = null
    private var interruptionGeneration = 0L
    @Volatile private var running: Running? = null

    private class Running(
        val mic: AndroidMicrophoneSource.Session,
        val segmenter: PcmSegmenter,
        val listener: SpeechCaptureListener,
    ) {
        lateinit var job: Job
        @Volatile var stopRequested = false
        @Volatile var flush = false
        @Volatile var tail: SpeechSegment? = null
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun start(listener: SpeechCaptureListener) = control.withLock {
        throwIfReleaseFailed()
        check(!closed.get()) { "Capture engine is closed" }
        check(running?.job?.isCompleted != false) { "Microphone already active" }
        val generation = synchronized(microphoneOwnership) { interruptionGeneration }
        var mic: AndroidMicrophoneSource.Session? = null
        // Load native VAD before acquiring the microphone; Stop can revoke a pending start.
        val segmenter = createSegmenter { mic?.speechEndTime(it) }
        val context = coroutineContext
        try {
            synchronized(microphoneOwnership) {
                context.ensureActive()
                check(!closed.get()) { "Capture engine is closed" }
                if (generation != interruptionGeneration) {
                    throw CancellationException("Microphone start was interrupted")
                }
                val opened = microphone.open()
                mic = opened
                val session = Running(opened, segmenter, listener)
                running = session
                // Even cancellation before dispatch must enter readLoop's ownership finally block.
                session.job = scope.launch(start = CoroutineStart.ATOMIC) { readLoop(session) }
            }
        } catch (failure: Throwable) {
            cleanup(failure, { mic?.release() }, segmenter::close)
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

    private fun cleanup(primary: Throwable?, release: () -> Unit, closeSegmenter: () -> Unit) {
        val microphoneFailure = runCatching(release).exceptionOrNull()
        val segmenterFailure = runCatching(closeSegmenter).exceptionOrNull()
        if (microphoneFailure == null && segmenterFailure == null) return
        val failure = primary ?: microphoneFailure ?: requireNotNull(segmenterFailure)
        for (secondary in listOfNotNull(microphoneFailure, segmenterFailure)) {
            if (secondary !== failure && failure.suppressed.none { it === secondary }) failure.addSuppressed(secondary)
        }
        retainReleaseFailure(failure)
    }

    private suspend fun readLoop(session: Running) {
        val readBuffer = ShortArray(2_048)
        val onSegment: (SpeechSegment) -> Unit = session.listener::onSegment
        var failure: Exception? = null
        try {
            while (!session.stopRequested && !closed.get()) {
                val count = session.mic.read(readBuffer)
                if (count == 0) {
                    if (session.mic.isStopped) break
                    continue
                }
                session.segmenter.accept(readBuffer, count = count, onSegment = onSegment)
            }
            if (session.flush && !closed.get()) {
                session.segmenter.flush { next ->
                    session.tail?.let(session.listener::onFinalSegment)
                    session.tail = next
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!session.stopRequested && !closed.get()) failure = error
        } finally {
            cleanup(failure, session.mic::release, session.segmenter::close)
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
            }
        }
        throwIfReleaseFailed()
    }

    private companion object {
        fun segmenterFactory(
            models: SpeechModelStore,
            vadModelId: String,
            vadMinSilenceMs: Int,
            listening: Boolean,
        ): suspend ((Long) -> Pair<Long, Boolean>?) -> PcmSegmenter {
            require(vadMinSilenceMs in 300..1500)
            require(models.catalog.model(vadModelId).role == SpeechModelRole.VAD) { "Selected model is not a VAD" }
            return { speechEndTime ->
                if (listening) SherpaSpeechSegmenter.createListening(models, vadModelId, vadMinSilenceMs)
                else SherpaSpeechSegmenter.create(models, vadModelId, vadMinSilenceMs, speechEndTime = speechEndTime)
            }
        }
    }

}
