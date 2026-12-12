package io.github.ngoroth.offlinetranslator.core

interface SpeechCaptureListener {
    /** Must return promptly; the capture implementation may call this from its reader thread. */
    fun onSegment(segment: SpeechSegment)

    /** Additional terminal emissions delivered by stop(true), before its returned tail. */
    fun onFinalSegment(segment: SpeechSegment) = onSegment(segment)

    /** A failed source must stop reading and release its microphone before reporting the error. */
    fun onFailure(reason: SpeechCaptureFailure)
}

/** Opt-in for the active Listening session. Snapshots and final callbacks are ordered on the reader. */
interface ListeningDraftCaptureListener : SpeechCaptureListener {
    fun onListeningDraft(snapshot: ListeningDraftSnapshot)

    /** Optional cuts must not add work when earlier speech is still queued. */
    fun canSplitListeningSegment(): Boolean
}

/** Recognized source already decoded by the sequential Whisper Listening reader. */
interface ListeningStreamCaptureListener : SpeechCaptureListener {
    fun refreshListeningBlock(block: ListeningBlock?, hasHeadroom: () -> Boolean)
    fun closeListeningBlock(block: ListeningBlock): Boolean
    fun failListeningStream(error: SpeechPipelineError, unprocessedSamples: Long)
}

data class ListeningBlock(val text: String, val startSample: Long?, val endSample: Long?)

/** Optional, passive evidence from a production Listening session. */
fun interface ListeningStreamObserver {
    fun observe(event: String, fields: Map<String, Any>)
}

enum class SpeechCaptureFailure {
    PERMISSION_DENIED,
    MICROPHONE_UNAVAILABLE,
    READ_FAILED,
}

class SpeechCaptureException(val reason: SpeechCaptureFailure, cause: Throwable? = null) :
    RuntimeException(reason.name, cause)

/** Owns one foreground microphone session. Implementations must release the mic on stop/close. */
interface SpeechCaptureEngine : AutoCloseable {
    suspend fun start(listener: SpeechCaptureListener)

    /** Stops microphone use synchronously when the owner leaves the foreground. */
    fun interruptCurrent()

    /** Stops capture and returns the final partial utterance once when [flush] is true. */
    suspend fun stop(flush: Boolean): SpeechSegment?

    override fun close()
    suspend fun closeAndJoin() {
        interruptCurrent()
        stop(flush = false)
        close()
    }
}
