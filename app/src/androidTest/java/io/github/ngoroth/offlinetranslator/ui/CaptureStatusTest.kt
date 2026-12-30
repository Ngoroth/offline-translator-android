package io.github.ngoroth.offlinetranslator.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import io.github.ngoroth.offlinetranslator.HomeMode
import io.github.ngoroth.offlinetranslator.TranslatorHomeLayout
import io.github.ngoroth.offlinetranslator.conversation.*
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.listening.ListeningScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CaptureStatusTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bothModesSignalActualCaptureWithoutRecoloringTheModeBar() {
        var dark by mutableStateOf(false)
        var mode by mutableStateOf(HomeMode.Conversation)
        var session by mutableStateOf(false)
        var recording by mutableStateOf(false)
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        compose.setContent {
            TranslatorTheme(dark) {
                TranslatorHomeLayout(mode, {}, {}, { controls ->
                    val state = ConversationState(sessionActive = session, captureActive = recording,
                        phase = if (session) ConversationPhase.TRANSLATING else ConversationPhase.READY)
                    ConversationScreen(state, emptyList(), emptyList(), ConversationPreparation.IDLE,
                        true, false, {}, {}, homeControls = controls)
                }, {
                    val state = SpeechPipelineState(sessionActive = session, captureActive = recording,
                        phase = if (session) SpeechPipelinePhase.TRANSLATING else SpeechPipelinePhase.READY)
                    ListeningScreen(pair, state, true, false, recording, {}, {}) {}
                }, {})
            }
        }
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark = night }
            val header = compose.onNodeWithTag("home_controls")
            val background = header.captureToImage().toPixelMap()[0, 0]
            fun panel(selected: HomeMode, running: Boolean, capturing: Boolean): Color {
                compose.runOnIdle { mode = selected; session = running; recording = capturing }
                assertEquals(background, header.captureToImage().toPixelMap()[0, 0])
                val tag = if (selected == HomeMode.Listening) "listening_microphone" else ConversationTestTags.CAPTURE_STATUS
                val pixels = compose.onNodeWithTag(tag).assertIsDisplayed().captureToImage().toPixelMap()
                val panel = pixels[0, 0]
                val base = panel.luminance() + 0.05f
                var readable = 0
                for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                    val value = pixels[x, y].luminance() + 0.05f
                    if (maxOf(value, base) / minOf(value, base) >= 4.5f) readable++
                }
                assertTrue("Low contrast: $tag, night=$night, recording=$capturing", readable >= 10)
                return panel
            }
            fun both(running: Boolean, capturing: Boolean): Color {
                val color = panel(HomeMode.Conversation, running, capturing)
                assertEquals(color, panel(HomeMode.Listening, running, capturing))
                return color
            }
            val idle = both(false, false)
            val active = both(true, true)
            val waiting = both(true, false)
            assertTrue(active.green > active.red && active.green > active.blue)
            assertTrue(waiting.red > waiting.green && waiting.green > waiting.blue)
            assertNotEquals(idle, active)
            assertNotEquals(idle, waiting)
            assertEquals(idle, both(false, false))
        }
    }
}
