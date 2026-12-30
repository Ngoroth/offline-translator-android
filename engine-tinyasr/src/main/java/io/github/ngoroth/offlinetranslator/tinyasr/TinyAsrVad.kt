package io.github.ngoroth.offlinetranslator.tinyasr

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.ListeningDraftSnapshot
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.core.VAD_MIN_SILENCE_MS_RANGE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** Capture uses Silero 6.2.2; the recognizer's internal speech filter uses its own weights. */
object TinyAsrVad {
    private const val THRESHOLD = 0.5f
    private const val ONSET_SAMPLES = SpeechSegment.SAMPLE_RATE_HZ / 4
    private const val MODEL_SHA256 = "1a153a22f4509e292a94e67d6f9b85e8deb25b4988682b7e174c65279d8788e3"
    private val loading = Mutex()
    @Volatile private var prepared = false

    private suspend fun prepare(context: Context) {
        if (prepared) return
        loading.withLock {
            if (prepared) return
            withContext(Dispatchers.IO) {
                val weights = context.assets.open("tinyasr/capture-silero-6.2.2.onnx").use { it.readBytes() }
                val digest = MessageDigest.getInstance("SHA-256").digest(weights)
                check(digest.joinToString("") { "%02x".format(it) } == MODEL_SHA256) { "Invalid capture model" }
                check(TinyAsrNative.prepareVad(weights)) { "Cannot prepare Silero VAD" }
                prepared = true
            }
        }
    }

    // No suspension between allocating native state and handing it to the reader.
    private suspend inline fun <T> open(context: Context, silenceMs: Int, create: (Stream, Int) -> T): T {
        require(silenceMs in VAD_MIN_SILENCE_MS_RANGE)
        prepare(context)
        currentCoroutineContext().ensureActive()
        val stream = Stream()
        return try {
            create(stream, silenceMs * SpeechSegment.SAMPLE_RATE_HZ / 1_000)
        } catch (failure: Throwable) {
            stream.close()
            throw failure
        }
    }

    private class Stream : AutoCloseable {
        private var handle = TinyAsrNative.openVad().also { check(it != 0L) }

        @Synchronized fun score(window: FloatArray): Float {
            check(handle != 0L)
            return TinyAsrNative.scoreVad(handle, window).also { check(it in 0f..1f) }
        }

        @Synchronized override fun close() {
            if (handle != 0L) TinyAsrNative.closeVad(handle)
            handle = 0L
        }
    }

    suspend fun createConversation(
        context: Context,
        silenceMs: Int,
        speechEndTime: (Long) -> Pair<Long, Boolean>? = { null },
    ) = open(context, silenceMs) { stream, silence ->
        ConversationSpeechSegmenter(THRESHOLD, ONSET_SAMPLES, silence, stream::score, speechEndTime, stream::close)
    }

    suspend fun createListening(
        context: Context,
        silenceMs: Int,
        onListeningDraft: ((ListeningDraftSnapshot) -> Unit)? = null,
        earlyBoundaries: Boolean = false,
        canSplit: (() -> Boolean)? = null,
        incrementalDrafts: Boolean = false,
    ) = open(context, silenceMs) { stream, silence ->
        ListeningSegmenter(THRESHOLD, ONSET_SAMPLES, silence, stream::score, onListeningDraft,
            earlyBoundaries, canSplit, stream::close).also { it.incrementalDrafts = incrementalDrafts }
    }
}
