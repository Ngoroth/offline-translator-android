package io.github.ngoroth.offlinetranslator.tinyasr

import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.speechmodels.NativeConversationRecognitionResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TinyAsrRecognitionTest {
    @Test fun blankShortInputRetriesShiftedOriginalBeforeAlternateAndStopsAtFirstText() = runBlocking {
        val calls = mutableListOf<Pair<Int, Int>>()
        val result = recognizeTinyAsr(floatArrayOf(0.5f), direction = 2, allowAlternate = true) { language, pcm ->
            calls.add(language to pcm.indexOfFirst { it == 0.5f })
            NativeConversationRecognitionResult(if (calls.size == 3) "Stop" else "", "en")
        }
        assertEquals("Stop", result.text)
        assertEquals(listOf(2 to 0, 2 to 512, 1 to 0), calls)
    }

    @Test fun boundedAttemptsRespectSilenceDurationAndKnownLanguage() = runBlocking {
        suspend fun attempts(pcm: FloatArray, alternate: Boolean): List<Int> {
            val directions = mutableListOf<Int>()
            recognizeTinyAsr(pcm, 1, alternate) { language, _ ->
                directions.add(language)
                NativeConversationRecognitionResult("", "en")
            }
            return directions
        }
        val limit = SpeechSegment.SAMPLE_RATE_HZ * 2
        val audio = FloatArray(limit) { 0.1f }
        assertEquals(listOf(1), attempts(FloatArray(limit), true))
        assertEquals(listOf(1, 2), attempts(audio.copyOf(limit + 1), true))
        assertEquals(listOf(1, 1, 1, 1), attempts(audio, false))
        assertEquals(listOf(1, 1, 2, 2, 1, 2, 1, 2), attempts(audio, true))
    }
}
