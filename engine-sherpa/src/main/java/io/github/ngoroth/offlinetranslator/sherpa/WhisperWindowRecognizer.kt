package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import kotlin.math.roundToLong

/** Sequential use by one Listening owner; a WAV stream lives only for a single call. */
internal class WhisperWindowRecognizer(
    encoder: String,
    decoder: String,
    tokens: String,
    private val pair: LanguagePair,
) : AutoCloseable {
    private var handle = WhisperWindowNative.open(
        encoder.encodeToByteArray(), decoder.encodeToByteArray(), tokens.encodeToByteArray(),
        "${pair.source.value},${pair.target.value}".encodeToByteArray(),
    )

    @Synchronized
    fun decode(pcm: FloatArray, startSample: Long, sampleCount: Int): WhisperWindow {
        check(handle != 0L) { "Listening Whisper recognizer is closed" }
        val result = try {
            WhisperWindowNative.decode(handle, pcm, sampleCount)
        } catch (failure: IllegalStateException) {
            throw InvalidWhisperWindow(WhisperWindowIssue.NATIVE_RESULT, failure)
        } ?: throw InvalidWhisperWindow(WhisperWindowIssue.NATIVE_RESULT)
        return result.align(pair, startSample, sampleCount)
    }

    @Synchronized
    override fun close() {
        if (handle == 0L) return
        WhisperWindowNative.release(handle)
        handle = 0L
    }
}

internal data class WhisperAlignedSpan(val startSample: Long, val endSample: Long, val text: String)

internal data class WhisperWindow(
    val startSample: Long,
    val endSample: Long,
    val direction: LanguagePair,
    val spans: List<WhisperAlignedSpan>,
    /** No synthetic range: only a later aligned decode, endpoint or Stop can settle this text. */
    val unalignedTail: String,
    val nativeSegmentCount: Int,
    val nativeTokenTimestamps: Boolean,
    val degradation: WhisperWindowIssue? = null,
) {
    val textIsEmpty get() = spans.isEmpty() && unalignedTail.isBlank()
}

internal enum class WhisperWindowIssue {
    NATIVE_RESULT, UTF8, DIRECTION, ARRAYS, TOKEN_TIMESTAMPS, TIMESTAMP, CONTENT, OWNERSHIP, STALLED,
    ABSENT_ARRAYS, OUTSIDE_PCM, TERMINAL_ZERO_DURATION, UNTIMED_REMAINDER,
}

internal class InvalidWhisperWindow(val reason: WhisperWindowIssue, cause: Throwable? = null) :
    IllegalStateException(reason.name, cause)

/** Wire snapshot uses complete UTF-8 strings, never raw BPE tokens or JNI modified UTF-8. */
internal class WhisperWindowNativeResult(
    private val text: ByteArray,
    private val language: ByteArray,
    private val starts: FloatArray?,
    private val durations: FloatArray?,
    private val segmentTexts: Array<ByteArray>?,
    private val tokenTimestamps: Boolean,
) {
    fun align(pair: LanguagePair, startSample: Long, sampleCount: Int): WhisperWindow {
        val endSample = startSample + sampleCount
        val fullText = text.strictUtf8()
        val direction = when (language.strictUtf8()) {
            pair.source.value -> pair
            pair.target.value -> pair.reverse()
            else -> throw InvalidWhisperWindow(WhisperWindowIssue.DIRECTION)
        }
        val count = starts?.size ?: 0
        checkWindow((starts == null && durations == null && segmentTexts == null) ||
            count > 0 && durations?.size == count && segmentTexts?.size == count, WhisperWindowIssue.ARRAYS)
        checkWindow(!tokenTimestamps, WhisperWindowIssue.TOKEN_TIMESTAMPS)
        if (count == 0) return WhisperWindow(startSample, endSample, direction, emptyList(), fullText, 0, false,
            WhisperWindowIssue.ABSENT_ARRAYS.takeIf { fullText.isNotBlank() })
        requireNotNull(starts); requireNotNull(durations); requireNotNull(segmentTexts)
        val spans = ArrayList<WhisperAlignedSpan>(count)
        var previousEnd = 0L
        var textOffset = 0
        var alignedTextEnd = 0
        var degradation: WhisperWindowIssue? = null
        for (index in 0 until count) {
            val start = starts[index].toDouble()
            val duration = durations[index].toDouble()
            val rawEnd = (start + duration) * SpeechSegment.SAMPLE_RATE_HZ
            checkWindow(start.isFinite() && duration.isFinite() && start >= 0 && duration >= 0 &&
                rawEnd < Long.MAX_VALUE.toDouble(), WhisperWindowIssue.TIMESTAMP)
            val from = (start * SpeechSegment.SAMPLE_RATE_HZ).roundToLong()
            val to = rawEnd.roundToLong()
            val terminalZero = duration == 0.0 && index == count - 1
            checkWindow(from >= previousEnd && (to > from || terminalZero), WhisperWindowIssue.TIMESTAMP)

            val segment = segmentTexts[index].strictUtf8().trim()
            var contentStart = textOffset
            while (contentStart < fullText.length && fullText[contentStart].isWhitespace()) contentStart++
            checkWindow(segment.isNotEmpty() && fullText.startsWith(segment, contentStart), WhisperWindowIssue.CONTENT)
            val contentEnd = contentStart + segment.length
            degradation = degradation ?: when {
                to > sampleCount -> WhisperWindowIssue.OUTSIDE_PCM
                terminalZero -> WhisperWindowIssue.TERMINAL_ZERO_DURATION
                else -> null
            }
            if (degradation == null) {
                spans += WhisperAlignedSpan(startSample + from, startSample + to, fullText.substring(textOffset, contentEnd))
                alignedTextEnd = contentEnd
            }
            previousEnd = to
            textOffset = contentEnd
        }
        val tail = fullText.substring(alignedTextEnd)
        return WhisperWindow(startSample, endSample, direction, spans, tail, count, false,
            degradation ?: WhisperWindowIssue.UNTIMED_REMAINDER.takeIf { tail.isNotBlank() })
    }

    private fun checkWindow(valid: Boolean, reason: WhisperWindowIssue) {
        if (!valid) throw InvalidWhisperWindow(reason)
    }

    private fun ByteArray.strictUtf8(): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(this)).toString()
    } catch (failure: CharacterCodingException) {
        throw InvalidWhisperWindow(WhisperWindowIssue.UTF8, failure)
    }
}

private object WhisperWindowNative {
    init { System.loadLibrary("listening_whisper") }
    external fun open(encoder: ByteArray, decoder: ByteArray, tokens: ByteArray, candidates: ByteArray): Long
    external fun decode(handle: Long, pcm: FloatArray, sampleCount: Int): WhisperWindowNativeResult?
    external fun release(handle: Long)
}
