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
class SherpaSpeechCaptureEngine(
    context: Context,
    private val models: SpeechModelStore,
    private val vadModelId: String,
    private val vadMinSilenceMs: Int,
    private val listening: Boolean = false,
) : SpeechCaptureEngine {
    private val microphone = AndroidMicrophoneSource(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val control = Mutex()
    private val closed = AtomicBoolean(false)
    private val microphoneOwnership = Any()
    private var interruptionGeneration = 0L
    @Volatile private var running: Running? = null

    init {
        require(vadMinSilenceMs in 300..1500)
        require(models.catalog.model(vadModelId).role == SpeechModelRole.VAD) { "Selected model is not a VAD" }
    }

    private class Running(
        val mic: AndroidMicrophoneSource.Session,
        val segmenter: PcmSegmenter,
        val listener: SpeechCaptureListener,
    ) {
        lateinit var job: Job
        @Volatile var flush = false
        @Volatile var tail: SpeechSegment? = null
    }

    override suspend fun start(listener: SpeechCaptureListener) = control.withLock {
        check(!closed.get()) { "Capture engine is closed" }
        check(running == null) { "Microphone already active" }
        val generation = synchronized(microphoneOwnership) { interruptionGeneration }
        var mic: AndroidMicrophoneSource.Session? = null
        // Load native VAD before acquiring the microphone; Stop can revoke a pending start.
        val segmenter = if (listening) SherpaSpeechSegmenter.createListening(models, vadModelId, vadMinSilenceMs) else SherpaSpeechSegmenter.create(
            models, vadModelId, vadMinSilenceMs, speechEndTime = { mic?.speechEndTime(it) },
        )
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
                session.job = scope.launchCaptureReader(opened, segmenter, read = { readLoop(session) }) { failure ->
                    if (running === session) running = null
                    failure?.let(session.listener::onFailure)
                }
            }
        } catch (failure: Throwable) {
            try { mic?.release() } finally { segmenter.close() }
            throw failure
        }
    }

    override suspend fun stop(flush: Boolean): SpeechSegment? = control.withLock {
        val session = running ?: return@withLock null
        synchronized(microphoneOwnership) {
            interruptionGeneration += 1
            session.flush = flush
            running = null
            session.mic.stop()
        }
        session.job.join()
        session.tail
    }

    /** Called synchronously by lifecycle ON_STOP before the suspending cleanup begins. */
    override fun interruptCurrent() {
        synchronized(microphoneOwnership) {
            interruptionGeneration += 1
            running?.mic?.stop()
        }
    }

    private suspend fun readLoop(session: Running): SpeechCaptureFailure? {
        val readBuffer = ShortArray(2_048)
        val onSegment: (SpeechSegment) -> Unit = session.listener::onSegment
        return try {
            while (running === session && !closed.get()) {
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
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SpeechCaptureException) {
            error.reason.takeIf { running === session }
        } catch (_: Exception) {
            SpeechCaptureFailure.READ_FAILED.takeIf { running === session }
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            interruptCurrent()
            scope.cancel()
        }
    }

    override suspend fun closeAndJoin() {
        close()
        withContext(NonCancellable) {
            control.withLock {
                scope.coroutineContext[Job]?.join()
            }
        }
    }

}

// The caller already owns both resources. Even cancellation before dispatch must enter this finally.
@OptIn(DelicateCoroutinesApi::class)
internal inline fun CoroutineScope.launchCaptureReader(
    mic: AndroidMicrophoneSource.Session,
    segmenter: AutoCloseable,
    crossinline read: suspend () -> SpeechCaptureFailure?,
    crossinline onReleased: (SpeechCaptureFailure?) -> Unit,
): Job = launch(start = CoroutineStart.ATOMIC) {
    var failure: SpeechCaptureFailure? = null
    try {
        failure = read()
    } finally {
        try { mic.release() } finally { segmenter.close() }
        onReleased(failure)
    }
}
