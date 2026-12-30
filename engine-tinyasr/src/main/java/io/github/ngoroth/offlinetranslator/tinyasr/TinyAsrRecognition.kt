package io.github.ngoroth.offlinetranslator.tinyasr

import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.speechmodels.NativeConversationRecognitionResult

/** Order validated on the short-utterance fixture. Do not pad TinyLID input or replace nonempty text.
 * At most four decodes per selected language, one alternate only in Conversation. */
internal suspend fun recognizeTinyAsr(
    samples: FloatArray,
    direction: Int,
    allowAlternate: Boolean,
    decode: suspend (Int, FloatArray) -> NativeConversationRecognitionResult,
): NativeConversationRecognitionResult {
    val result = decode(direction, samples)
    if (result.text.isNotBlank() || samples.all { it == 0f }) return result
    val alternate = 3 - direction
    if (samples.size > 2 * SpeechSegment.SAMPLE_RATE_HZ) {
        return if (!allowAlternate) result else decode(alternate, samples)
    }
    // A short word may miss a native VAD frame. Give TinyLID's choice one
    // shifted frame before trying the other language. Never pad language ID.
    fun padded(leadMs: Int, tailMs: Int): FloatArray {
        val lead = leadMs * SpeechSegment.SAMPLE_RATE_HZ / 1000
        return FloatArray(lead + samples.size + tailMs * SpeechSegment.SAMPLE_RATE_HZ / 1000)
            .also { samples.copyInto(it, destinationOffset = lead) }
    }
    val shifted = padded(32, 400)
    decode(direction, shifted).takeIf { it.text.isNotBlank() }?.let { return it }
    if (allowAlternate) {
        decode(alternate, samples).takeIf { it.text.isNotBlank() }?.let { return it }
        decode(alternate, shifted).takeIf { it.text.isNotBlank() }?.let { return it }
    }
    for (lead in intArrayOf(160, 256)) {
        val audio = padded(lead, if (lead == 160) 400 else 500)
        decode(direction, audio).takeIf { it.text.isNotBlank() }?.let { return it }
        if (allowAlternate) decode(alternate, audio).takeIf { it.text.isNotBlank() }?.let { return it }
    }
    return result
}
