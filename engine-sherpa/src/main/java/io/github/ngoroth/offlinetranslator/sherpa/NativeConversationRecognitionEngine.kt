package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.core.ConversationPipeline
import io.github.ngoroth.offlinetranslator.core.ConversationRecognitionEngineWithParts
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.RecognizedUtterance
import io.github.ngoroth.offlinetranslator.core.SpeechRecognitionReadiness
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.core.SpeechTooLongException
import io.github.ngoroth.offlinetranslator.core.UnsupportedSpeechLanguageException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import io.github.ngoroth.offlinetranslator.core.ListeningDraftSnapshot
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** One resident recognizer owns the immutable selected language pair. */
class NativeConversationRecognitionEngine internal constructor(
    private val pair: LanguagePair,
    private val ready: suspend () -> Boolean,
    private val installSelected: suspend () -> Unit,
    private val createRecognizer: suspend () -> NativeConversationRecognizer,
    private val listening: Boolean = false,
    private val padShortInputs: Boolean = true,
    val incrementalDrafts: Boolean = false,
) : ConversationRecognitionEngineWithParts {
    private val reverse = pair.reverse()
    private val mutex = Mutex()
    private val closed = AtomicBoolean()
    private val released = CompletableDeferred<Unit>()
    private var recognizer: NativeConversationRecognizer? = null
    private val mutableReadiness = MutableStateFlow(SpeechRecognitionReadiness.MISSING_LOCAL_MODEL)
    override val readinessState = mutableReadiness.asStateFlow()

    override suspend fun readiness(): SpeechRecognitionReadiness = mutex.withLock {
        ensureOpen(coroutineContext)
        checkReadiness().also { ensureOpen(coroutineContext); mutableReadiness.value = it }
    }

    override suspend fun install() = mutex.withLock {
        ensureOpen(coroutineContext)
        mutableReadiness.value = SpeechRecognitionReadiness.DOWNLOADING
        try {
            installSelected()
            ensureOpen(coroutineContext)
            val state = checkReadiness()
            ensureOpen(coroutineContext)
            mutableReadiness.value = state
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!closed.get()) mutableReadiness.value = SpeechRecognitionReadiness.DOWNLOAD_FAILED
            throw failure
        }
    }

    override suspend fun prepare() = mutex.withLock {
        val caller = coroutineContext
        ensureOpen(caller)
        if (recognizer != null) return@withLock
        var created: NativeConversationRecognizer? = null
        var resourcesReady = false
        try {
            withContext(Dispatchers.Default + NonCancellable) {
                ensureOpen(caller)
                val state = checkReadiness()
                ensureOpen(caller)
                if (state != SpeechRecognitionReadiness.READY) {
                    mutableReadiness.value = state
                    error("Selected speech model is not ready")
                }
                resourcesReady = true
                // Record ownership before crossing any cancellable return/dispatch boundary.
                ensureOpen(caller)
                created = createRecognizer()
                ensureOpen(caller)
                val warmed = requireNotNull(created).recognize(FloatArray(SpeechSegment.SAMPLE_RATE_HZ)) { ensureOpen(caller) }
                ensureOpen(caller)
                validateResult(warmed, allowEmptyText = true)
            }
            ensureOpen(caller)
            recognizer = created
            created = null
            mutableReadiness.value = SpeechRecognitionReadiness.READY
        } catch (failure: Throwable) {
            if (failure !is CancellationException && !closed.get() && resourcesReady) {
                mutableReadiness.value = SpeechRecognitionReadiness.CHECK_FAILED
            }
            try { created?.close() } catch (cleanup: Throwable) {
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    suspend fun recognizeListeningDraft(snapshot: ListeningDraftSnapshot): String = serialized { caller ->
        val native = checkNotNull(recognizer) as NativeListeningDraft
        check(listening && incrementalDrafts)
        val samples = FloatArray(snapshot.segment.sampleCount).also { snapshot.segment.copyNormalizedTo(it) }
        ensureOpen(caller)
        native.draft(snapshot.cut, samples)
    }

    override suspend fun recognize(segment: SpeechSegment): RecognizedUtterance {
        val padding = if (padShortInputs && !listening && segment.sampleCount <= 40_000) 6_400 else 0
        return decode(segment, paddingSamples = padding)
    }

    override suspend fun recognizePart(segment: SpeechSegment): RecognizedUtterance = decode(segment)

    override suspend fun recognizeJoined(first: SpeechSegment, second: SpeechSegment): RecognizedUtterance =
        decode(first, second)

    private suspend fun decode(
        first: SpeechSegment, second: SpeechSegment? = null, paddingSamples: Int = 0,
    ): RecognizedUtterance = serialized { caller ->
        val native = checkNotNull(recognizer) { "Conversation recognizer is not prepared" }
        val samples = if (second == null) {
            FloatArray(first.sampleCount + paddingSamples).also { first.copyNormalizedTo(it) }
        } else {
            val count = first.sampleCount + second.sampleCount
            if (count > ConversationRecognitionEngineWithParts.MAX_JOINED_SAMPLES) throw SpeechTooLongException()
            FloatArray(count).also {
                val destination = FloatBuffer.wrap(it)
                first.copyNormalizedTo(destination)
                second.copyNormalizedTo(destination)
            }
        }
        val result = native.recognize(samples) { ensureOpen(caller) }
        ensureOpen(caller)
        val direction = validateResult(result, allowEmptyText = false)
        RecognizedUtterance(direction, result.text)
    }

    private fun validateResult(result: NativeConversationRecognitionResult, allowEmptyText: Boolean): LanguagePair {
        // Upstream returns an empty result on invalid candidates and has no separate status.
        check(result.language.isNotBlank()) { "Recognizer returned no selected language" }
        val direction = when (result.language) {
            pair.source.value -> pair
            pair.target.value -> reverse
            else -> throw UnsupportedSpeechLanguageException()
        }
        if (result.text.length > ConversationPipeline.MAX_TEXT_CHARACTERS) {
            if (!listening && !allowEmptyText) throw SpeechTooLongException()
            throw IllegalArgumentException("Speech recognition text exceeds the input limit")
        }
        check(allowEmptyText || result.text.isNotBlank()) { "Speech recognition returned no text" }
        return direction
    }

    private suspend fun checkReadiness(): SpeechRecognitionReadiness = try {
        if (ready()) SpeechRecognitionReadiness.READY else SpeechRecognitionReadiness.MISSING_LOCAL_MODEL
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (space: io.github.ngoroth.offlinetranslator.core.PreparationFailure.SpeechStorage) {
        mutableReadiness.value = SpeechRecognitionReadiness.CHECK_FAILED
        throw space
    } catch (_: Exception) {
        SpeechRecognitionReadiness.CHECK_FAILED
    }

    private suspend fun <T> serialized(block: suspend (CoroutineContext) -> T): T {
        val caller = coroutineContext
        return mutex.withLock {
            ensureOpen(caller)
            // Native calls cannot be interrupted: retain the lease until actual return and stream disposal.
            withContext(Dispatchers.Default + NonCancellable) {
                ensureOpen(caller)
                block(caller).also { ensureOpen(caller) }
            }
        }
    }

    private fun ensureOpen(caller: CoroutineContext) {
        caller.ensureActive()
        check(!closed.get()) { "Conversation recognizer is closed" }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        CoroutineScope(Dispatchers.Default).launch {
            mutex.withLock {
                val previous = recognizer
                recognizer = null
                try {
                    previous?.close()
                    released.complete(Unit)
                } catch (failure: Throwable) {
                    released.completeExceptionally(failure)
                }
            }
        }
    }

    override suspend fun closeAndJoin() {
        close()
        withContext(NonCancellable) { released.await() }
    }
}

internal data class NativeConversationRecognitionResult(val text: String, val language: String)

internal interface NativeListeningDraft {
    fun draft(cut: Any, samples: FloatArray): String
}

internal interface NativeConversationRecognizer : AutoCloseable {
    suspend fun recognize(samples: FloatArray, ensureActive: suspend () -> Unit): NativeConversationRecognitionResult
}
