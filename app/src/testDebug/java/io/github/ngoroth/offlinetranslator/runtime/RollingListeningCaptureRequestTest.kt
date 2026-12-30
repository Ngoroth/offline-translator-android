package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.sherpa.WhisperConversationRecognitionEngine
import org.junit.Assert.*
import org.junit.Test

class RollingListeningCaptureRequestTest {
    @Test fun listeningRejectsInvalidRollingInputsBeforeCaptureOrTranslation() {
        val pair = AppSettings().languagePair.reverse()
        val settings = AppSettings(listeningLanguagePair = pair)
        fun rolling(direction: LanguagePair, model: String) = RollingListeningCaptureRequest(direction, model, null) { _, _ ->
            error("Unexpected capture")
        }
        val model = WhisperConversationRecognitionEngine.MODEL_ID
        for ((selected, request) in listOf(
            settings to rolling(pair.reverse(), model),
            settings to rolling(pair, "other"),
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                ListeningSelection(selected, request) { error("No overlap for rolling") }
            }
        }
        val stream = ListeningSelection(settings, rolling(pair, model)) { error("No overlap for rolling") }
        assertTrue(stream.rolling)
        assertFalse(stream.preview || stream.overlap)
        val segmented = ListeningCaptureRequest.Segmented { _, _ -> error("Unexpected capture") }
        for (supported in listOf(true, false)) {
            val selected = ListeningSelection(settings, segmented) { supported }
            assertTrue(selected.preview)
            assertEquals(supported, selected.overlap)
            assertEquals(pair, selected.pair)
        }
    }
}
