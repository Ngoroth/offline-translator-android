package io.github.ngoroth.offlinetranslator.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ListeningScreenTest {
    @get:Rule val compose = createComposeRule()
    @Test fun distinguishesMissingVadFromSpeechTransferAndLocalChecking() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        var checked by mutableStateOf(false)
        var stage by mutableStateOf(SpeechModelInstallState.MISSING)
        compose.setContent { MaterialTheme {
            ListeningPreparation(checked, false, stage != SpeechModelInstallState.MISSING, SpeechRecognitionReadiness.READY,
                TranslationPreparationState(TranslationPreparationPhase.READY), listOf(SpeechModelStatus("vad", "VAD", "", "", 100, stage, 25)))
        } }
        val missing = ctx.getString(R.string.model_vad_silero) + ": " + ctx.getString(R.string.model_prepare_hint)
        compose.onNodeWithText(ctx.getString(R.string.conversation_checking)).assertIsDisplayed()
        compose.onNodeWithText(missing).assertDoesNotExist()
        compose.runOnIdle { checked = true }
        compose.onNodeWithText(missing).assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.conversation_resource_ready)).assertDoesNotExist()
        for ((state, label) in listOf(SpeechModelInstallState.DOWNLOADING to R.string.speech_downloading, SpeechModelInstallState.VERIFYING to R.string.speech_verifying)) {
            compose.runOnIdle { stage = state }
            compose.onNodeWithText(ctx.getString(label)).assertIsDisplayed()
            compose.onNodeWithText(missing).assertDoesNotExist()
        }
    }

    @Test fun compactLargeTextKeepsStopAndDirectionVisibleWithoutStealingReadingPosition() {
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        fun row(id: Long) = SpeechTranscript(id, pair, translation = "Translation #" + id, status = SpeechTranscriptStatus.COMPLETE)
        var snapshot by mutableStateOf(SpeechPipelineState(sessionActive = true, captureActive = true, transcripts = (1L..25L).map(::row)))
        var stops = 0
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                MaterialTheme { Box(Modifier.width(360.dp).height(290.dp)) {
                    ListeningScreen(pair, snapshot, false, false, true, {}, { stops++ }) {}
                } }
            }
        }
        compose.onNodeWithText("Translation #25").assertIsDisplayed()
        compose.onNodeWithTag("listening_microphone").assertTextContains(ctx.getString(R.string.listening_microphone)).assertIsDisplayed()
        for ((tag, label, lang) in listOf(Triple("listening_source", R.string.listening_source, pair.source), Triple("listening_target", R.string.listening_target, pair.target))) {
            val expectedName = ctx.getString(requireNotNull(io.github.ngoroth.offlinetranslator.ui.languageNameResource(lang)))
            compose.onNodeWithTag(tag).assertIsDisplayed().assertTextContains(ctx.getString(label), substring = true)
                .assertTextContains(expectedName, substring = true).assert(!hasClickAction())
        }
        compose.onNodeWithTag("conversation_speech_output").assertDoesNotExist()
        compose.onNodeWithTag("listening_feed").performTouchInput { swipeDown() }
        compose.onNodeWithTag("listening_latest").assertIsDisplayed()
        val reading = compose.onAllNodes(hasAnyAncestor(hasTestTag("listening_feed")) and hasText("Translation #", substring = true)).fetchSemanticsNodes()
            .first().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
        val before = compose.onNodeWithText(reading).fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { snapshot = snapshot.copy(transcripts = snapshot.transcripts + row(26)) }
        assertEquals(before, compose.onNodeWithText(reading).fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithTag("listening_latest").performClick()
        compose.onNodeWithText("Translation #26").assertIsDisplayed()
        compose.onNodeWithTag("listening_action").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, stops) }
    }
}
