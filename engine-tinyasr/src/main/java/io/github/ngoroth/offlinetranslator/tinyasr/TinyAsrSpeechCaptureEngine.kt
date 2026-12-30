package io.github.ngoroth.offlinetranslator.tinyasr

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechCaptureListener
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureEngine
import io.github.ngoroth.offlinetranslator.core.ListeningDraftCaptureListener
import io.github.ngoroth.offlinetranslator.core.ListeningDraftSnapshot
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureException
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureFailure
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureListener
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.core.VAD_MIN_SILENCE_MS_RANGE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
class TinyAsrSpeechCaptureEngine internal constructor(
    private val microphone: AndroidMicrophoneSource,
    private val createSegmenter: suspend ((Long) -> Pair<Long, Boolean>?) -> PcmSegmenter,
    private val listening: Boolean = false,
    private val createListeningSegmenter: (suspend (SpeechCaptureListener) -> PcmCaptureCallbacks)? = null,
    private val openPcm: (() -> ListeningPcmSource)? = null,
    readerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val createConversationSegmenter: (suspend ((Long) -> Pair<Long, Boolean>?) -> ConversationSpeechSegmenter)? = null,
) : SpeechCaptureEngine {
    constructor(
        context: Context,
        vadMinSilenceMs: Int,
        listening: Boolean = false,
        openPcm: (() -> ListeningPcmSource)? = null,
    ) : this(
        AndroidMicrophoneSource(context),
        createSegmenter = { TinyAsrVad.createListening(context, vadMinSilenceMs) },
        listening = listening,
        createListeningSegmenter = { listener ->
            PcmCaptureCallbacks.listening(listener) { onDraft, canSplit ->
                TinyAsrVad.createListening(context, vadMinSilenceMs, onDraft,
                    earlyBoundaries = true, canSplit = canSplit,
                    incrementalDrafts = (listener as? ListeningDraftCaptureListener)?.incrementalDrafts == true)
            }
        },
        openPcm = openPcm,
        createConversationSegmenter = { speechEndTime ->
            TinyAsrVad.createConversation(context, vadMinSilenceMs, speechEndTime)
        },
    ) {
        require(vadMinSilenceMs in VAD_MIN_SILENCE_MS_RANGE)
    }

    private val scope = CoroutineScope(SupervisorJob() + readerDispatcher)
    private val control = Mutex()
    private val closed = AtomicBoolean(false)
    private val microphoneOwnership = Any()
    private val releaseLock = Any()
    private var releaseFailure: Throwable? = null
    private var interruptionGeneration = 0L
    @Volatile private var running: Running? = null

    private class Running(
        val mic: ListeningPcmSource,
        val callbacks: PcmCaptureCallbacks?,
        val listener: SpeechCaptureListener,
        conversation: Boolean,
    ) {
        // A Conversation endpoint and an external revocation can race to stop the same source.
        val conversationStop = if (conversation) CompletableDeferred<Unit>() else null
        var stopping = false // Guarded by microphoneOwnership; stopRequested is for external revocation only.
        lateinit var job: Job
        @Volatile var stopRequested = false
        @Volatile var flush = false
        @Volatile var tail: SpeechSegment? = null
        private var denied = false

        // The physical source can report first, before read() rethrows into the reader.
        fun permissionDenied() {
            if (denied || stopRequested) return
            denied = true
            listener.onFailure(SpeechCaptureFailure.PERMISSION_DENIED)
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    override suspend fun start(listener: SpeechCaptureListener) = control.withLock {
        throwIfReleaseFailed()
        check(!closed.get()) { "Capture engine is closed" }
        check(running?.job?.isCompleted != false) { "Microphone already active" }
        val generation = synchronized(microphoneOwnership) { interruptionGeneration }
        var mic: AndroidMicrophoneSource.Session? = null
        // Load native VAD before acquiring the microphone; Stop can revoke a pending start.
        val conversation = if (!listening && listener is ConversationSpeechCaptureListener) {
            createConversationSegmenter?.invoke { mic?.speechEndTime(it) }
        } else null
        val callbacks = when {
            conversation != null -> null
            listening -> requireNotNull(createListeningSegmenter)(listener)
            else -> PcmCaptureCallbacks(createSegmenter { mic?.speechEndTime(it) }, listener)
        }
        val context = coroutineContext
        fun checkOpening() {
            context.ensureActive()
            check(!closed.get()) { "Capture engine is closed" }
            if (generation != interruptionGeneration) throw CancellationException("Microphone start was interrupted")
        }
        fun openSource() = openPcm?.invoke() ?: microphone.open().also { mic = it }.let { MicrophonePcmSource(it, listening) }
        var conversationSource: ListeningPcmSource? = null
        try {
            // Opening the platform source can block. A concurrent interrupt must revoke the lease
            // without waiting for it, and no reader may start for an already retired opening.
            if (conversation != null) {
                synchronized(microphoneOwnership) { checkOpening() }
                conversationSource = openSource()
            }
            val session = synchronized(microphoneOwnership) {
                checkOpening()
                val opened = conversationSource ?: openSource()
                val session = Running(opened, callbacks, listener, conversation != null)
                if (conversation != null) mic?.onPermissionDenied = session::permissionDenied
                running = session
                session
            }
            // Even cancellation before dispatch must enter readLoop's ownership finally block.
            session.job = scope.launch(start = CoroutineStart.ATOMIC) { readLoop(session, conversation) }
        } catch (failure: Throwable) {
            // The source may have opened after revocation, before a reader acquired cleanup ownership.
            conversationSource?.let { source ->
                runCatching { source.stop() }.exceptionOrNull()?.let(::retainReleaseFailure)
            }
            cleanup(if (conversation == null) failure else null, { conversationSource?.release() ?: mic?.release() }) {
                (conversation ?: callbacks)?.close()
            }
            throw failure
        }
    }

    override suspend fun stop(flush: Boolean): SpeechSegment? = withContext(NonCancellable) {
        control.withLock {
            val session = requestStop(flush)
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
        requestStop()
    }

    private fun requestStop(flush: Boolean? = null): Running? {
        val session = synchronized(microphoneOwnership) {
            interruptionGeneration += 1
            val current = running ?: return null
            if (flush != null) current.flush = flush
            if (current.stopRequested) return current
            // Listening can still drain a read copied before Stop. Conversation revokes it immediately.
            if (flush != null || current.conversationStop != null) current.stopRequested = true
            if (current.conversationStop == null) {
                stopMicrophone(current)
                return current
            }
            current
        }
        stopMicrophone(session)
        return session
    }

    private fun stopMicrophone(session: Running) {
        val stopped = session.conversationStop
        if (stopped != null) synchronized(microphoneOwnership) {
            if (session.stopping) return
            session.stopping = true
        }
        try {
            session.mic.stop()
        } catch (failure: Throwable) {
            retainReleaseFailure(failure)
        } finally {
            stopped?.complete(Unit)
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

    private suspend fun readLoop(session: Running, conversation: ConversationSpeechSegmenter?) {
        val readBuffer = ShortArray(2_048)
        val isStopped = { session.stopRequested || closed.get() }
        if (conversation != null) {
            readConversation(session, conversation, readBuffer, isStopped)
            return
        }
        var failure: Exception? = null
        try {
            while (!isStopped()) {
                val count = try {
                    session.mic.read(readBuffer)
                } catch (failure: Exception) {
                    // Stopping the microphone can unblock a read by throwing. Still flush
                    // already accepted PCM; a failure in that work is not a cancelled read.
                    if (isStopped()) break
                    throw failure
                }
                if (count == 0) {
                    if (!session.mic.isStopped) continue
                    break
                }
                session.callbacks?.accept(readBuffer, count)
            }
            if (session.flush && !closed.get()) session.callbacks?.flush { session.tail = it }
        } catch (error: Exception) {
            coroutineContext.ensureActive()
            if (!isStopped() || session.flush && !closed.get()) failure = error
        } finally {
            readBuffer.fill(0)
            cleanup(failure, session.mic::release) { session.callbacks?.close() }
            failure?.let {
                session.listener.onFailure((it as? SpeechCaptureException)?.reason ?: SpeechCaptureFailure.READ_FAILED)
            }
        }
    }

    private suspend fun readConversation(
        session: Running,
        segmenter: ConversationSpeechSegmenter,
        buffer: ShortArray,
        isStopped: () -> Boolean,
    ) {
        val listener = session.listener as ConversationSpeechCaptureListener
        var failure: SpeechCaptureFailure? = null
        var reading = false
        try {
            while (!isStopped()) {
                reading = true
                val count = session.mic.read(buffer)
                if (isStopped()) break
                if (count == 0 && !session.mic.isStopped) continue
                if (count !in 1..buffer.size) {
                    failure = SpeechCaptureFailure.READ_FAILED
                    break
                }
                reading = false
                // A refusal consumes the remainder of this read in the terminal reserve, never a new read.
                if (segmenter.accept(buffer, count, listener, isStopped = isStopped)) break
            }
        } catch (cancelled: CancellationException) {
            if (isStopped()) throw cancelled
            reading = false
            failure = SpeechCaptureFailure.READ_FAILED
        } catch (error: Exception) {
            failure = when (error) {
                is SpeechCaptureException -> error.reason
                is SecurityException -> SpeechCaptureFailure.PERMISSION_DENIED
                else -> SpeechCaptureFailure.READ_FAILED
            }
            if (failure == SpeechCaptureFailure.PERMISSION_DENIED && !isStopped()) session.permissionDenied()
        } finally {
            buffer.fill(0)
            stopMicrophone(session)
            val stopped = requireNotNull(session.conversationStop)
            if (!stopped.isCompleted) withContext(NonCancellable) { stopped.await() }
            val released = cleanup(null, session.mic::release) {}
            try {
                // Only a source failure can seal retained PCM. Never drain an invalid VAD window,
                // an interrupted opening or a recording whose ownership could not be released.
                if (failure != null && failure != SpeechCaptureFailure.PERMISSION_DENIED && !isStopped()) {
                    if (reading && released &&
                        synchronized(releaseLock) { releaseFailure == null }
                    ) segmenter.finishReadFailure(listener)
                    else listener.onFailure(failure)
                }
            } finally {
                cleanup(null, {}, segmenter::close)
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
                // Close can cancel the scope between publishing the source and dispatching its
                // atomic reader. Join that reader even if the parent had already completed.
                running?.job?.join()
                scope.coroutineContext[Job]?.join()
                synchronized(microphoneOwnership) { running = null }
            }
        }
        throwIfReleaseFailed()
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
