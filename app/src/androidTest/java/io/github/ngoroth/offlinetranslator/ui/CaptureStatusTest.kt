package io.github.ngoroth.offlinetranslator.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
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

    @Test fun onlyConversationFramesTheScreenAndBothModesKeepTheBackgroundStable() {
        var dark by mutableStateOf(false)
        var mode by mutableStateOf(HomeMode.Conversation)
        var session by mutableStateOf(false)
        var recording by mutableStateOf(false)
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        var label = Color.Unspecified
        compose.setContent {
            TranslatorTheme(dark) {
                label = MaterialTheme.colorScheme.onSurfaceVariant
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
            compose.runOnIdle { dark = night; mode = HomeMode.Conversation }
            val header = compose.onNodeWithTag("home_controls")
            fun headerBackground() = header.captureToImage().toPixelMap().let { it[it.width / 2, 0] }
            val background = headerBackground()
            val idleScreen = compose.onRoot().captureToImage().toPixelMap()
            val surface = idleScreen[0, idleScreen.height / 2]
            val idlePanel = compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS).captureToImage().toPixelMap()[0, 0]
            fun checkStatus(selected: HomeMode, running: Boolean, capturing: Boolean) {
                compose.runOnIdle { mode = selected; session = running; recording = capturing }
                assertEquals(background, headerBackground())
                val screen = compose.onRoot().captureToImage().toPixelMap()
                val x = screen.width / 2
                val y = screen.height / 2
                val inset = if (night) 0 else with(compose.density) { 2.dp.roundToPx() }
                val width = with(compose.density) { (if (night) 2.dp else 4.dp).roundToPx() }
                assertEquals(surface, screen[screen.width / 40, y])
                val framed = selected == HomeMode.Conversation && running
                val edge = screen[inset + width / 2, y]
                if (framed) {
                    if (!night) assertEquals(surface, screen[0, y])
                    for (d in inset until inset + width) {
                        assertEquals(edge, screen[d, y])
                        assertEquals(edge, screen[screen.width - 1 - d, y])
                        assertEquals(edge, screen[x, d])
                        assertEquals(edge, screen[x, screen.height - 1 - d])
                    }
                    if (capturing) assertTrue(edge.green > edge.red && edge.green > edge.blue)
                    else assertTrue(edge.red > edge.green && edge.green > edge.blue)
                    val a = surface.luminance() + 0.05f
                    val b = edge.luminance() + 0.05f
                    assertTrue("Low frame contrast", maxOf(a, b) / minOf(a, b) >= 3f)
                } else {
                    assertEquals(surface, screen[0, y])
                    assertEquals(surface, edge)
                }
                val tag = if (selected == HomeMode.Listening) "listening_microphone" else ConversationTestTags.CAPTURE_STATUS
                val pixels = compose.onNodeWithTag(tag).assertIsDisplayed().captureToImage().toPixelMap()
                assertEquals(idlePanel, pixels[0, 0])
                val base = idlePanel.luminance() + 0.05f
                val ink = when {
                    !running -> label
                    capturing -> if (night) Color(0xFF95EBC1) else Color(0xFF195732)
                    else -> if (night) Color(0xFFFFD38B) else Color(0xFF704600)
                }
                var neutralPixels = 0
                var iconPixels = 0
                for (row in 0 until pixels.height) for (column in 0 until pixels.width) {
                    val pixel = pixels[column, row]
                    if (pixel == label) neutralPixels++
                    if (pixel == ink) iconPixels++
                }
                assertTrue("Missing neutral label: $tag", neutralPixels >= 10)
                assertTrue("Missing microphone color: $tag", iconPixels >= 10)
                for (foreground in listOf(label, ink)) {
                    val value = foreground.luminance() + 0.05f
                    assertTrue("Low contrast: $tag, night=$night", maxOf(value, base) / minOf(value, base) >= 4.5f)
                }
            }
            for ((running, capturing) in listOf(false to false, true to true, true to false, false to false)) {
                checkStatus(HomeMode.Conversation, running, capturing)
                checkStatus(HomeMode.Listening, running, capturing)
            }
        }
    }
}
