package io.github.ngoroth.offlinetranslator.conversation

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.assertIsSelected
import io.github.ngoroth.offlinetranslator.core.SpeechOutputReadiness
import io.github.ngoroth.offlinetranslator.core.SpeechRecognitionReadiness
import android.content.ContextWrapper
import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import android.content.Intent
import android.content.res.Configuration
import android.os.LocaleList
import java.util.Locale
import java.io.File
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.HomeMode
import io.github.ngoroth.offlinetranslator.TranslatorHomeLayout
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.ConversationFailure
import io.github.ngoroth.offlinetranslator.core.ConversationPhase
import io.github.ngoroth.offlinetranslator.core.ConversationState
import io.github.ngoroth.offlinetranslator.core.ConversationTranscript
import io.github.ngoroth.offlinetranslator.core.ConversationTranscriptStatus
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.LanguageId
import io.github.ngoroth.offlinetranslator.core.SpeechModelRole
import io.github.ngoroth.offlinetranslator.core.SpeechModelInstallState
import io.github.ngoroth.offlinetranslator.core.SpeechModelStatus
import io.github.ngoroth.offlinetranslator.core.ConfigurationProblem
import io.github.ngoroth.offlinetranslator.core.PreparationFailure
import io.github.ngoroth.offlinetranslator.core.TranslationArtifactUpdateState
import io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase
import io.github.ngoroth.offlinetranslator.core.TranslationPreparationState
import io.github.ngoroth.offlinetranslator.core.TranslationFailure
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationEngine
import io.github.ngoroth.offlinetranslator.ui.pressSystemBack
import io.github.ngoroth.offlinetranslator.ui.TranslatorHelpTestTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import io.github.ngoroth.offlinetranslator.ui.TranslationPreparationTestTags

class ConversationScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tencentArtifactUpdateIsSeparateFromStartAndUsesActiveModelTerms() {
        val offered = TencentTranslationEngine.descriptor
        val oldTerms = "https://huggingface.co/tencent/Hy-MT2-1.8B-GGUF/blob/a0c709d9fac510f2c807aa3af52872340dc37a4a/LICENSE.txt"
        val previous = offered.copy(displayName = "Tencent Hy-MT2", attribution = "Hy-MT2 by Tencent", termsUrl = oldTerms)
        val update = mutableStateOf(TranslationArtifactUpdateState(previous, offerAvailable = true))
        val state = mutableStateOf(ConversationState())
        val speechReady = mutableStateOf(false)
        val updating = mutableStateOf(false)
        val opened = mutableListOf<String>()
        var updateRequests = 0
        var startRequests = 0
        var stopRequests = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides object : UriHandler {
                override fun openUri(uri: String) { opened += uri }
            }) {
                MaterialTheme {
                    ConversationScreen(
                        state.value, emptyList(), emptyList(), ConversationPreparation.IDLE,
                        speechReady.value, false, {}, {
                            val active = state.value.sessionActive
                            if (active) stopRequests++ else startRequests++
                            state.value = state.value.copy(sessionActive = !active)
                        }, provider = offered,
                        artifactUpdate = update.value, artifactUpdating = updating.value,
                        onUpdateArtifact = { updateRequests++ },
                    )
                }
            }
        }
        val sessionAction = compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION)
        val action = compose.onNodeWithTag(TranslationPreparationTestTags.UPDATE_ACTION)
        val updateCard = compose.onNodeWithTag(TranslationPreparationTestTags.UPDATE_CARD)
        fun assertActionFillsCard() {
            val cardBounds = updateCard.getUnclippedBoundsInRoot()
            val actionBounds = action.getUnclippedBoundsInRoot()
            assertEquals("Left card inset (dp)", 16f, (actionBounds.left - cardBounds.left).value, 0.5f)
            assertEquals("Right card inset (dp)", 16f, (cardBounds.right - actionBounds.right).value, 0.5f)
        }
        sessionAction.assertIsNotEnabled()
        action.performScrollTo().assertTextEquals(context.getString(R.string.translation_artifact_update_action))
            .assertHeightIsAtLeast(48.dp).assertIsEnabled()
        assertActionFillsCard()
        action.performClick()
        compose.runOnIdle {
            assertEquals(1, updateRequests)
            assertEquals(0, startRequests)
            speechReady.value = true
            updating.value = true
        }
        sessionAction.assertIsNotEnabled()
        action.assertIsNotEnabled()
        compose.runOnIdle {
            updating.value = false
            update.value = update.value.copy(preparation = TranslationPreparationState(
                TranslationPreparationPhase.FAILED, lastFailure = PreparationFailure.WifiRequired(),
            ))
        }
        action.performScrollTo().assertTextEquals(context.getString(R.string.retry_action)).assertIsEnabled()
        assertActionFillsCard()
        sessionAction.assertContentDescriptionEquals(context.getString(R.string.conversation_start))
            .assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithTag(TranslationPreparationTestTags.UPDATE_CARD, useUnmergedTree = true).assertDoesNotExist()
        sessionAction.assertContentDescriptionEquals(context.getString(R.string.conversation_stop))
            .assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle {
            assertEquals(1, startRequests)
            assertEquals(0, stopRequests)
        }
        sessionAction.performClick()
        sessionAction.assertContentDescriptionEquals(context.getString(R.string.conversation_start)).assertIsEnabled()
        action.performScrollTo().assertTextEquals(context.getString(R.string.retry_action)).assertIsEnabled()
        assertActionFillsCard()
        action.performClick()
        compose.runOnIdle {
            assertEquals(2, updateRequests)
            assertEquals(1, startRequests)
            assertEquals(1, stopRequests)
            updating.value = true
            update.value = update.value.copy(preparation = null)
        }
        compose.onNodeWithText(previous.attribution).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo().performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.provider_terms)).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(oldTerms), opened)
            speechReady.value = false
            updating.value = false
            update.value = TranslationArtifactUpdateState(offered)
        }
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.provider_terms)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(oldTerms, offered.termsUrl), opened) }
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_BACK).performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE).performClick()
        compose.onNodeWithTag(TranslationPreparationTestTags.UPDATE_CARD).assertDoesNotExist()
        sessionAction.assertIsNotEnabled()
    }


    @Test fun microphoneUsesFreshCaptureNotProcessingPhaseAndNeverActsAsAButton() {
        val state = mutableStateOf(ConversationState(sessionActive = true, captureActive = false,
            phase = ConversationPhase.LISTENING))
        val ownerAvailable = mutableStateOf(true)
        val changing = mutableStateOf(false)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { MaterialTheme {
            ConversationScreen(state.value, readyModels(), emptyList(), ConversationPreparation.IDLE, true, false, {}, {},
                ownerAvailable = ownerAvailable.value, languageChanging = changing.value)
        } }
        val capture = compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS)
        capture.assertIsDisplayed().assertHasNoClickAction().assertTextContains(context.getString(R.string.conversation_capture_wait))
        compose.runOnIdle { state.value = state.value.copy(captureActive = true) }
        val active = context.getString(R.string.conversation_capture_active)
        capture.assertTextContains(active).assertHasNoClickAction()
        compose.onNodeWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true).assertDoesNotExist()
        for ((phase, reason) in listOf(
            ConversationPhase.UNDERSTANDING to R.string.conversation_understanding,
            ConversationPhase.TRANSLATING to R.string.conversation_translating,
            ConversationPhase.SPEAKING to R.string.conversation_speaking,
        )) {
            compose.runOnIdle { state.value = state.value.copy(phase = phase, captureActive = false) }
            capture.assertTextContains(context.getString(R.string.conversation_capture_wait)).assertHasNoClickAction()
            compose.onNodeWithText(active).assertDoesNotExist()
            compose.onNodeWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true)
                .assertTextContains(context.getString(reason))
        }
        compose.runOnIdle { state.value = state.value.copy(phase = ConversationPhase.LISTENING, captureActive = true); ownerAvailable.value = false }
        capture.assertTextContains(context.getString(R.string.conversation_capture_wait))
        compose.runOnIdle { ownerAvailable.value = true; changing.value = true }
        capture.assertTextContains(context.getString(R.string.conversation_capture_wait))
        compose.runOnIdle { changing.value = false; state.value = state.value.copy(sessionActive = false) }
        capture.assertTextContains(context.getString(R.string.conversation_capture_off))
        compose.runOnIdle { state.value = state.value.copy(phase = ConversationPhase.ERROR, failure = ConversationFailure.CAPTURE_FAILED) }
        capture.assertTextContains(context.getString(R.string.conversation_capture_stopped))
    }

    @Test fun incompleteTurnRetainsOriginalAndOffersRestart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prior = ConversationTranscript(1, original = "The previous request. ".repeat(60),
            failure = ConversationFailure.TRANSLATION_FAILED, translationFailure = TranslationFailure.TokenLimit(),
            status = ConversationTranscriptStatus.ERROR)
        val state = mutableStateOf(ConversationState(phase = ConversationPhase.LISTENING,
            failure = prior.failure, translationFailure = prior.translationFailure,
            sessionActive = true, captureActive = true, transcripts = listOf(prior)))
        val render = "conversation_normal_render"
        var starts = 0
        var stops = 0
        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize().testTag(render)) {
                    ConversationScreen(state.value, readyModels(), emptyList(), ConversationPreparation.IDLE,
                        true, false, {}, {
                            if (state.value.sessionActive) {
                                stops++
                                state.value = ConversationState(transcripts = state.value.transcripts)
                            } else {
                                starts++
                                state.value = ConversationState(phase = ConversationPhase.LISTENING,
                                    captureActive = true, sessionActive = true)
                            }
                        }, provider = TencentTranslationEngine.descriptor)
                }
            }
        }
        val action = compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION)
        val error = compose.onNodeWithTag(ConversationTestTags.SESSION_ERROR)
        val capture = compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS)
        val incomplete = compose.onNodeWithTag(ConversationTestTags.INCOMPLETE, useUnmergedTree = true)
        val original = transcriptField(ConversationTestTags.CURRENT_TURN, ConversationTestTags.ORIGINAL)
        val content = compose.onNodeWithTag(ConversationTestTags.CONTENT)
        val priorError = context.getString(R.string.translation_limit_error)
        error.assertTextEquals(priorError)
        original.performScrollTo().performScrollToIndex(1).assertIsDisplayed()
        recordFrame(render, "normal-prior")

        val recovered = ConversationTranscript(2, original = "First recovered words",
            status = ConversationTranscriptStatus.INCOMPLETE, failure = ConversationFailure.SPEECH_TOO_LONG)
        val draining = ConversationState(phase = ConversationPhase.DRAINING, sessionActive = true,
            failure = recovered.failure, transcripts = listOf(prior, recovered))
        compose.runOnIdle { state.value = draining }
        assertEquals(0f, content.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 1f)
        capture.assertIsDisplayed().assertHasNoClickAction()
            .assertTextContains(context.getString(R.string.conversation_capture_stopped))
        compose.onNodeWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true)
            .assertIsDisplayed().assertTextEquals(context.getString(R.string.conversation_draining))
        error.performScrollTo().assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.conversation_failure_speech_too_long))
        compose.onNode(hasText(priorError) and hasAnyAncestor(hasTestTag(ConversationTestTags.PREVIOUS_TURN)))
            .assertExists()
        compose.onAllNodesWithText(priorError).assertCountEquals(1)
        incomplete.performScrollTo().assertIsDisplayed().assertTextEquals(context.getString(R.string.conversation_incomplete))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        original.performScrollTo().assertIsDisplayed().assertTextEquals(recovered.original)
        transcriptField(ConversationTestTags.CURRENT_TURN, ConversationTestTags.TRANSLATION).assertDoesNotExist()
        action.assertContentDescriptionEquals(context.getString(R.string.conversation_stop))
            .assertIsEnabled().assertIsDisplayed()
        recordFrame(render, "normal-draining")

        val settled = recovered.copy(original = "First recovered words\nLast recovered words")
        compose.runOnIdle { state.value = draining.copy(sessionActive = false, phase = ConversationPhase.ERROR,
            transcripts = listOf(prior, settled)) }
        compose.onNodeWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true).assertDoesNotExist()
        error.performScrollTo().assertTextEquals(context.getString(R.string.conversation_failure_speech_too_long))
        original.performScrollTo().assertIsDisplayed().assertTextEquals(settled.original)
        incomplete.assertIsDisplayed()
        action.assertContentDescriptionEquals(context.getString(R.string.conversation_start))
            .assertIsEnabled().assertIsDisplayed()
        recordFrame(render, "normal-stopped")
        val layouts = mutableListOf<TextLayoutResult>()
        original.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        assertWordSelection(original, layouts.single())
        action.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, starts) }
        error.assertDoesNotExist()
        incomplete.assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).assertDoesNotExist()
        capture.assertTextContains(context.getString(R.string.conversation_capture_active))
        recordFrame(render, "normal-restarted")

        val rows = listOf(longTranscript(3), longTranscript(4))
        compose.runOnIdle { state.value = state.value.copy(transcripts = rows) }
        traverseTranscripts(rows, render, "normal")
        compose.runOnIdle {
            state.value = draining.copy(transcripts = listOf(rows.last(), recovered.copy(id = 5, original = "")))
        }
        incomplete.performScrollTo().assertIsDisplayed()
        original.assertDoesNotExist()
        transcriptField(ConversationTestTags.CURRENT_TURN, ConversationTestTags.TRANSLATION).assertDoesNotExist()
        action.assertContentDescriptionEquals(context.getString(R.string.conversation_stop)).assertIsEnabled()
        compose.runOnIdle { state.value = draining.copy(transcripts = listOf(rows.last(), recovered.copy(id = 5))) }
        original.performScrollTo().assertTextEquals(recovered.original)
        action.assertContentDescriptionEquals(context.getString(R.string.conversation_stop))
            .assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, stops) }
        action.assertContentDescriptionEquals(context.getString(R.string.conversation_start)).assertIsEnabled()
        original.performScrollTo().assertIsDisplayed().assertTextEquals(recovered.original)
        incomplete.assertIsDisplayed()
        recordFrame(render, "normal-stop-during-drain")
    }

    @Test fun speakerExposesEffectiveStateActionAndTooltipWithoutBlockingStopOrImmediateMute() {
        val enabled = mutableStateOf(true)
        val changing = mutableStateOf(false)
        val ownerAvailable = mutableStateOf(true)
        var toggles = 0
        var stops = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(sessionActive = true, captureActive = false, phase = ConversationPhase.SPEAKING),
                readyModels(), emptyList(), ConversationPreparation.IDLE, true, false, {}, { stops++ },
                speechOutputEnabled = enabled.value, speechOutputChanging = changing.value,
                ownerAvailable = ownerAvailable.value, onToggleSpeechOutput = { enabled.value = !enabled.value; toggles++ })
        } }
        val speaker = compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT)
        speaker.assertIsDisplayed().assertIsOn().assertIsEnabled().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.conversation_output_on)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.conversation_output_disable))))
        speaker.performTouchInput { longClick() }
        compose.onNodeWithText(context.getString(R.string.conversation_output_on) + "\n" +
            context.getString(R.string.conversation_output_disable)).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle { changing.value = true }
        speaker.assertIsEnabled().performClick()
        speaker.assertIsOff().assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.conversation_output_off)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.conversation_output_enable))))
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, toggles); assertEquals(1, stops); changing.value = false }
        speaker.assertIsEnabled().performClick().assertIsOn()
        compose.runOnIdle { ownerAvailable.value = false }
        speaker.assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
    }

    @Test fun silentConversationShowsOnlyExplicitOutputFailureAndDefersRecoveryUntilStop() {
        val state = mutableStateOf(ConversationState(sessionActive = true, phase = ConversationPhase.TRANSLATING))
        val unavailable = mutableStateOf(false)
        val saveError = mutableStateOf(false)
        val problem = mutableStateOf<ConfigurationProblem?>(null)
        var installs = 0
        var rechecks = 0
        var settings = 0
        compose.setContent { MaterialTheme {
            ConversationScreen(state.value, readyModels(), emptyList(), ConversationPreparation.IDLE, true, false, {}, {},
                systemOutput = true, outputReadiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE,
                speechOutputEnabled = false, speechOutputUnavailable = unavailable.value,
                speechOutputProblem = problem.value, speechOutputSaveError = saveError.value,
                canInstallVoiceData = true, onInstallVoiceData = { installs++ }, onRecheck = { rechecks++ },
                onOpenAdvancedSettings = { settings++ })
        } }
        compose.onNodeWithTag(ConversationTestTags.OUTPUT_READINESS).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.INSTALL_VOICES).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
        compose.runOnIdle { unavailable.value = true; problem.value = ConfigurationProblem.UNSUPPORTED_VOICE; saveError.value = true }
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT_UNAVAILABLE).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.OUTPUT_READINESS).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT_SAVE_ERROR).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.INSTALL_VOICES).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.RECHECK).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.OUTPUT_SETTINGS).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOff().assertIsEnabled()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
        compose.runOnIdle { state.value = state.value.copy(sessionActive = false, captureActive = false, phase = ConversationPhase.READY) }
        compose.onNodeWithTag(ConversationTestTags.INSTALL_VOICES).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag(ConversationTestTags.RECHECK).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag(ConversationTestTags.OUTPUT_SETTINGS).performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, installs); assertEquals(1, rechecks); assertEquals(1, settings) }
    }

    @Test fun missingPiperVoiceShowsActualReasonAndPreparationBecomesEligibleOnlyAfterStop() {
        val state = mutableStateOf(ConversationState(sessionActive = true, captureActive = true, phase = ConversationPhase.LISTENING))
        val unavailable = mutableStateOf(false)
        val preparation = mutableStateOf(ConversationPreparation.IDLE)
        val readiness = mutableStateOf(SpeechOutputReadiness.MISSING_LOCAL_VOICE)
        var prepares = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { MaterialTheme {
            ConversationScreen(state.value, readyModels(), emptyList(), preparation.value, true, false,
                { prepares++; preparation.value = ConversationPreparation.INSTALLING },
                { state.value = ConversationState() },
                systemOutput = false, outputReadiness = readiness.value,
                speechOutputEnabled = false, speechOutputUnavailable = unavailable.value)
        } }
        compose.onNodeWithTag(ConversationTestTags.PREPARE).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.OUTPUT_READINESS).assertDoesNotExist()
        compose.runOnIdle { unavailable.value = true }
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT_UNAVAILABLE).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.OUTPUT_READINESS).performScrollTo()
            .assertTextContains(context.getString(R.string.conversation_failure_models))
        compose.onNodeWithText(context.getString(R.string.conversation_output_recovery_after_stop)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.INSTALL_VOICES).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.RECHECK).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.OUTPUT_SETTINGS).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, prepares) }
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOff()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled().performClick()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsEnabled()
            .assertHeightIsAtLeast(48.dp).performClick().assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOff().assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, prepares)
            preparation.value = ConversationPreparation.ERROR
            readiness.value = SpeechOutputReadiness.INITIALIZATION_FAILED
        }
        compose.onNodeWithTag(ConversationTestTags.OUTPUT_READINESS).performScrollTo()
            .assertTextContains(context.getString(R.string.conversation_failure_preparation))
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsEnabled()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOff().assertIsEnabled()
    }

    @Test fun outputOnlyStartupBlockerStillAllowsSilentEscapeWithoutAnOwner() {
        val enabled = mutableStateOf(true)
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(), emptyList(), emptyList(), ConversationPreparation.IDLE, false, false, {}, {},
                ownerAvailable = false, configurationProblem = ConfigurationProblem.UNSUPPORTED_VOICE,
                speechOutputEnabled = enabled.value, onToggleSpeechOutput = { enabled.value = false })
        } }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsEnabled().assertIsOn().performClick().assertIsOff()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
    }
    @Test fun narrowFontTwoPanelKeepsSpeakerStopAttributionAndRecoveryTouchableWhileTextScrolls() {
        val rows = listOf(longTranscript(1), longTranscript(2))
        val state = mutableStateOf(ConversationState())
        val speech = mutableStateOf(false)
        val render = "conversation_compact_render"
        var starts = 0
        var stops = 0
        val pixelsPerDp = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = 320
                screenHeightDp = 360
                fontScale = 2f
                setLocales(LocaleList(Locale.forLanguageTag("ru")))
            }
            val context = LocalContext.current.createConfigurationContext(configuration)
            val density = LocalDensity.current
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalContext provides context,
                LocalResources provides context.resources, LocalDensity provides Density(density.density, 2f)) {
                MaterialTheme {
                    Box(Modifier.width(320.dp).height(360.dp).testTag(render)) {
                        ConversationScreen(state.value, readyModels(), emptyList(), ConversationPreparation.IDLE, true, false, {}, {
                            if (state.value.sessionActive) {
                                stops++
                                state.value = state.value.copy(phase = ConversationPhase.ERROR, sessionActive = false)
                            } else {
                                starts++
                                state.value = ConversationState(phase = ConversationPhase.LISTENING,
                                    sessionActive = true, captureActive = true)
                            }
                        }, provider = TencentTranslationEngine.descriptor, speechOutputEnabled = speech.value,
                            onToggleSpeechOutput = { speech.value = !speech.value },
                            speechOutputUnavailable = state.value.sessionActive && !speech.value, systemOutput = true,
                            outputReadiness = if (speech.value) SpeechOutputReadiness.READY else SpeechOutputReadiness.MISSING_LOCAL_VOICE,
                            canInstallVoiceData = true)
                    }
                }
            }
        }
        fun assertPanel() {
            compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS).assertIsDisplayed().assertHasNoClickAction()
            compose.onNodeWithText(TencentTranslationEngine.descriptor.attribution).assertIsDisplayed()
            val speaker = compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsDisplayed().assertIsEnabled()
            if (speech.value) speaker.assertIsOn() else speaker.assertIsOff()
            val stop = compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsEnabled()
            for (node in listOf(speaker, stop)) {
                val bounds = node.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
                assertTrue("Pinned controls must retain unclipped physical touch targets",
                    bounds.width >= 48 * pixelsPerDp && bounds.height >= 48 * pixelsPerDp)
            }
            val speakerBounds = speaker.fetchSemanticsNode().boundsInRoot
            val stopBounds = stop.fetchSemanticsNode().boundsInRoot
            assertTrue("The speaker must stay beside, not overlap, Stop", speakerBounds.right <= stopBounds.left)
            val statusBounds = compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS).fetchSemanticsNode().boundsInRoot
            assertEquals("The primary action must stay on the screen axis, independently of the speaker",
                statusBounds.center.x, stopBounds.center.x, 1f)
            assertEquals("The speaker and primary action must share a vertical center",
                stopBounds.center.y, speakerBounds.center.y, 1f)
            assertTrue("The speaker must remain visually grouped with the primary action",
                stopBounds.left - speakerBounds.right <= speakerBounds.width)
        }
        fun record(name: String, status: String) {
            compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS).assertIsDisplayed()
                .assertHasNoClickAction().assertTextContains(status)
            assertPanel()
            recordFrame(render, name)
        }
        record("idle", "Микрофон выключен")
        compose.runOnIdle {
            state.value = ConversationState(sessionActive = true, captureActive = true, phase = ConversationPhase.LISTENING,
                transcripts = rows)
        }
        record("active", "Можно говорить")
        compose.runOnIdle { state.value = state.value.copy(captureActive = false, phase = ConversationPhase.TRANSLATING) }
        val reason = compose.onNodeWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true)
        reason.assertIsDisplayed()
        record("wait", "Подождите")
        compose.onNodeWithTag(ConversationTestTags.INSTALL_VOICES).performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        transcriptField(ConversationTestTags.CURRENT_TURN, ConversationTestTags.TRANSLATION)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS).assertTextContains("Подождите")
        assertPanel()
        val speaker = compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT)
        speaker.performTouchInput { click() }.assertIsOn()
        compose.runOnIdle {
            state.value = state.value.copy(phase = ConversationPhase.SPEAKING,
                transcripts = listOf(rows.first(), rows.last().copy(status = ConversationTranscriptStatus.SPEAKING)))
        }
        reason.performScrollTo().assertIsDisplayed().assertTextEquals("Произносим перевод…")
        record("speaking", "Подождите")
        traverseTranscripts(rows, render, "compact")
        speaker.performTouchInput { click() }.assertIsOff()

        val recovered = ConversationTranscript(3, original = "First words", status = ConversationTranscriptStatus.INCOMPLETE,
            failure = ConversationFailure.SPEECH_TOO_LONG)
        compose.runOnIdle {
            state.value = ConversationState(phase = ConversationPhase.DRAINING, sessionActive = true,
                transcripts = listOf(rows.last(), recovered), failure = recovered.failure)
        }
        reason.performScrollTo().assertIsDisplayed().assertTextContains("Остановить", substring = true)
        val action = compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION)
        action.assertContentDescriptionEquals("Остановить разговор")
        compose.onNodeWithTag(ConversationTestTags.INCOMPLETE, useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed().assertTextEquals("Неполная реплика")
        record("compact-draining", "Остановлено")
        action.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, stops) }
        reason.assertDoesNotExist()
        action.assertContentDescriptionEquals("Начать разговор").assertIsEnabled()
        compose.onNodeWithText(recovered.original).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ERROR).performScrollTo().assertIsDisplayed()
        record("compact-stopped", "Остановлено")
        action.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, starts) }
        compose.onNodeWithTag(ConversationTestTags.INCOMPLETE, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ERROR).assertDoesNotExist()
        record("compact-restarted", "Можно говорить")
    }

    private fun recordFrame(render: String, name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val evidence = File(context.filesDir, "conversation-compact-proof").apply { mkdirs() }
        val bitmap = compose.onNodeWithTag(render).captureToImage().asAndroidBitmap()
        try {
            File(evidence, "$name.png").outputStream().use {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun transcriptField(card: String, field: String) = compose.onNode(
        hasTestTag(field) and hasAnyAncestor(hasTestTag(card)), useUnmergedTree = true,
    )

    private fun longTranscript(id: Long): ConversationTranscript {
        fun field(first: String, line: String, last: String) = buildString {
            append("$first $id ")
            repeat(511 - length) { append('x') }
            append("\uD801\uDC00\n") // Supplementary letter across the first 512-unit boundary.
            repeat(310) { append("$line $id: $it\n") }
            append("$last $id")
        }
        return ConversationTranscript(id, direction = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN),
            original = field("First", "Map number", "Last"),
            translation = field("Начало", "Карта №", "Конец"),
            status = ConversationTranscriptStatus.COMPLETE)
    }

    private fun traverseTranscripts(rows: List<ConversationTranscript>, render: String, viewport: String) {
        val action = compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION)
        val speaker = compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT)
        val attribution = compose.onNodeWithText(TencentTranslationEngine.descriptor.attribution)
        val pinned = listOf(action, speaker, attribution).map { it.assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        assertTrue(pinned[1].right <= pinned[0].left)
        assertTrue(maxOf(pinned[0].bottom, pinned[1].bottom) <= pinned[2].top + 1f)
        for ((card, row) in listOf(ConversationTestTags.CURRENT_TURN to rows.last(),
            ConversationTestTags.PREVIOUS_TURN to rows.first())) {
            val turn = if (card == ConversationTestTags.CURRENT_TURN) "current" else "previous"
            for ((tag, expected) in listOf(ConversationTestTags.ORIGINAL to row.original,
                ConversationTestTags.TRANSLATION to requireNotNull(row.translation))) {
                val name = if (tag == ConversationTestTags.ORIGINAL) "original" else "translation"
                val field = transcriptField(card, tag).performScrollTo().assertIsDisplayed()
                val count = field.fetchSemanticsNode().config[SemanticsProperties.CollectionInfo].rowCount
                assertTrue("Long fields must have a distinct middle", count >= 3)
                val actual = StringBuilder()
                for (index in 0 until count) {
                    field.performScrollToIndex(index)
                    val block = compose.onNode(hasAnyAncestor(hasTestTag(card)) and hasAnyAncestor(hasTestTag(tag)) and
                        SemanticsMatcher("block $index") {
                            it.config.getOrNull(SemanticsProperties.CollectionItemInfo)?.rowIndex == index
                        }, useUnmergedTree = true)
                    val text = block.assertIsDisplayed().fetchSemanticsNode().config[SemanticsProperties.Text].single().text
                    assertTrue(text.length in 1..512 && text.lines().size <= 32)
                    assertTrue(!text.first().isLowSurrogate() && !text.last().isHighSurrogate())
                    actual.append(text)
                    val marker = when (index) {
                        0 -> "begin"
                        count / 2 -> "middle"
                        count - 1 -> "end"
                        else -> continue
                    }
                    val layouts = mutableListOf<TextLayoutResult>()
                    block.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
                    val layout = layouts.single()
                    assertTrue("No truncated layout", !layout.hasVisualOverflow)
                    if (index == count - 1) {
                        field.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, layout.size.height.toFloat()) }
                    }
                    val offset = if (index == count - 1) text.lastIndex else text.indexOfFirst { !it.isWhitespace() }
                    val glyph = layout.getBoundingBox(offset).center + block.fetchSemanticsNode().positionInRoot
                    val bounds = field.fetchSemanticsNode().boundsInRoot
                    assertTrue("$turn $name $marker must be visible", bounds.contains(glyph))
                    assertTrue(bounds.bottom <= compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS)
                        .fetchSemanticsNode().boundsInRoot.top + 1f)
                    listOf(action, speaker).forEach {
                        it.assertIsEnabled().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
                    }
                    listOf(action, speaker, attribution).forEachIndexed { i, node ->
                        assertBoundsUnchanged(pinned[i], node.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
                    }
                    recordFrame(render, "$viewport-$turn-$name-$marker")
                    if (index == 0) assertWordSelection(block, layout)
                }
                assertEquals(expected, actual.toString())
            }
        }
    }

    private fun assertWordSelection(node: SemanticsNodeInteraction, layout: TextLayoutResult) {
        val word = layout.getBoundingBox(2).center
        val popups = compose.onAllNodes(isPopup(), useUnmergedTree = true)
        val before = popups.fetchSemanticsNodes().size
        node.performTouchInput { longClick(word) }
        assertTrue("The selected word must show both selection handles",
            popups.fetchSemanticsNodes().size >= before + 2)
        node.performTouchInput { click(word) }
    }

    @Test fun phoneHomeControlsKeepEnglishModeLabelsOnOneLine() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val width = mutableStateOf(360.dp)
        val mode = mutableStateOf(HomeMode.Conversation)
        val configuration = Configuration(context.resources.configuration).apply {
            setLocales(LocaleList(Locale.ENGLISH))
            fontScale = 1f
        }
        val localized = context.createConfigurationContext(configuration)
        compose.setContent {
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalContext provides localized,
                LocalResources provides localized.resources, LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                MaterialTheme {
                    Box(Modifier.width(width.value)) {
                        TranslatorHomeLayout(mode.value, {}, {}, { it() }, {}, { it() })
                    }
                }
            }
        }
        for (screenWidth in listOf(360.dp, 412.dp, 680.dp)) {
            for (selected in HomeMode.entries) {
                compose.runOnIdle {
                    width.value = screenWidth
                    mode.value = selected
                }
                assertHomeRow(localized)
            }
        }
    }

    private fun assertHomeRow(localized: android.content.Context) {
        val buttons = HomeMode.entries.map { tab ->
            val label = localized.getString(tab.label)
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            assertEquals(label, 1, layouts.single().lineCount)
            val layout = layouts.single()
            assertTrue("$label: ${layout.size}, paragraph ${layout.multiParagraph.width}x${layout.multiParagraph.height}",
                !layout.hasVisualOverflow)
            compose.onNode(hasText(label) and hasClickAction()).assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
        }
        assertTrue(buttons.all { it.top == buttons.first().top && it.bottom == buttons.first().bottom })
        val settings = compose.onNodeWithTag("settings_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        val gap = settings.left - buttons.last().right
        assertTrue("Unexpected space between modes and settings: $gap", gap in 7.dp..9.dp)
    }

    @Test fun conversationFooterPaintsBehindNavigationWithoutCoveringActions() {
        val state = mutableStateOf(ConversationState())
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            // Match MainActivity's transparent navigation bar, including three-button navigation.
            val host = requireNotNull(LocalActivity.current).window
            DisposableEffect(host) {
                val contrast = host.isNavigationBarContrastEnforced
                host.isNavigationBarContrastEnforced = false
                onDispose { host.isNavigationBarContrastEnforced = contrast }
            }
            Box(Modifier.testTag("conversation_window")) {
                Screen(state.value, ConversationPreparation.IDLE, true)
            }
        }
        val window = compose.onNodeWithTag("conversation_window")
        val action = compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION)
        val navigation = WindowInsets.Type.navigationBars()
        fun setBottomInset(px: Int) {
            compose.runOnIdle {
                view.dispatchApplyWindowInsets(WindowInsets.Builder(view.rootWindowInsets)
                    .setInsets(navigation, Insets.of(0, 0, 0, px))
                    .setVisible(navigation, px > 0).build())
            }
        }
        val inset = with(compose.density) { 32.dp.roundToPx() }
        for (screen in listOf(
            ConversationState(),
            ConversationState(sessionActive = true, captureActive = true, phase = ConversationPhase.LISTENING),
            ConversationState(sessionActive = true, phase = ConversationPhase.TRANSLATING),
        )) {
            compose.runOnIdle { state.value = screen }
            setBottomInset(0)
            val initial = action.fetchSemanticsNode().boundsInRoot
            setBottomInset(inset)
            val button = action.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals("Controls must move above navigation", initial.bottom - inset, button.bottom, 1f)
            val bitmap = window.captureToImage().asAndroidBitmap()
            try {
                val footer = bitmap.getPixel(1, button.center.y.toInt())
                assertTrue("Expected a distinct footer in ${screen.phase}", footer != bitmap.getPixel(1, 1))
                for (x in listOf(1, bitmap.width / 2, bitmap.width - 2)) {
                    for (y in bitmap.height - inset until bitmap.height) {
                        assertEquals("Footer gap in ${screen.phase} at ($x, $y)", footer, bitmap.getPixel(x, y))
                    }
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun compactLargeFontHomeControlsWrapAndAlignWhileStayingReachable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(context.resources.configuration).apply {
            screenWidthDp = 320
            screenHeightDp = 360
            fontScale = 2f
            setLocales(LocaleList(Locale.forLanguageTag("ru")))
        }
        val localized = context.createConfigurationContext(configuration)
        val mode = mutableStateOf(HomeMode.Conversation)
        var settingsClicks = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalContext provides localized,
                LocalResources provides localized.resources, LocalDensity provides Density(density.density, 2f)) {
                MaterialTheme {
                    Box(Modifier.width(320.dp).height(360.dp)) {
                        TranslatorHomeLayout(
                            mode = mode.value,
                            onModeChanged = { mode.value = it },
                            onOpenSettings = { settingsClicks++ },
                            conversationContent = { homeControls ->
                                ConversationScreen(ConversationState(), readyModels(), emptyList(),
                                    ConversationPreparation.IDLE, true, false, {}, {}, homeControls = homeControls)
                            },
                            listeningContent = {},
                            textContent = { homeControls -> homeControls() },
                        )
                    }
                }
            }
        }
        val evidence = File(context.filesDir, "conversation-compact-proof").apply { mkdirs() }
        val bitmap = compose.onNodeWithTag("home_controls").captureToImage().asAndroidBitmap()
        try {
            File(evidence, "home-controls.png").outputStream().use {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
        val labels = HomeMode.entries.map { localized.getString(it.label) }
        val segments = labels.map { compose.onNode(hasText(it) and hasClickAction()) }
        val bounds = segments.map {
            it.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        }
        val first = bounds.first()
        assertTrue("Segment top and bottom edges must align", bounds.all { it.top == first.top && it.bottom == first.bottom })
        val layouts = labels.map { label ->
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(results)) }
            results.single().also {
                assertEquals(label, it.layoutInput.text.text)
                assertTrue("The label must be fully visible: $label; measured=${it.size}, " +
                    "paragraph=${it.multiParagraph.width}x${it.multiParagraph.height}, " +
                    "widthOverflow=${it.didOverflowWidth}, heightOverflow=${it.didOverflowHeight}",
                    !it.hasVisualOverflow)
            }
        }
        assertTrue("The compact case must actually wrap a label", layouts.any { it.lineCount > 1 })
        val settings = compose.onNodeWithTag("settings_button")
        val settingsBounds = settings.getUnclippedBoundsInRoot()
        assertTrue("Settings must have its own row", settingsBounds.top >= first.bottom)
        assertEquals(bounds.last().right, settingsBounds.right)
        settings.performScrollTo().assertIsDisplayed().assertIsEnabled()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, settingsClicks) }
        for (index in listOf(1, 2, 0)) {
            if (mode.value == HomeMode.Conversation) segments[index].performScrollTo()
            segments[index].assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
            segments[index].assertIsSelected()
            compose.runOnIdle { assertEquals(HomeMode.entries[index], mode.value) }
        }
    }


    @Test fun recognitionInstallerIsReachableAtLargeFontButNeverEnablesStaleStartOrIncompatibleLaunch() {
        val fontScale = mutableStateOf(1f)
        val readiness = mutableStateOf(SpeechRecognitionReadiness.MISSING_LOCAL_MODEL)
        val error = mutableStateOf(false)
        val installing = mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.value)) { MaterialTheme {
                ConversationScreen(ConversationState(), emptyList(), emptyList(),
                    if (installing.value) ConversationPreparation.CHECKING else ConversationPreparation.IDLE,
                    true, false, {}, {},
                    systemRecognition = true, recognitionReadiness = readiness.value,
                    canInstallRecognitionData = readiness.value == SpeechRecognitionReadiness.MISSING_LOCAL_MODEL,
                    recognitionInstallError = error.value,
                    onInstallRecognitionData = { error.value = true })
            } }
        }
        for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { fontScale.value = scale }
            compose.onNodeWithTag(ConversationTestTags.INSTALL_RECOGNITION_DATA).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp).performClick()
            compose.onNodeWithTag(ConversationTestTags.RECOGNITION_INSTALL_ERROR).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        }
        compose.runOnIdle { installing.value = true }
        compose.onNodeWithTag(ConversationTestTags.INSTALL_RECOGNITION_DATA).performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { installing.value = false; readiness.value = SpeechRecognitionReadiness.INCOMPATIBLE_SERVICE }
        compose.onNodeWithTag(ConversationTestTags.INSTALL_RECOGNITION_DATA).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.OPEN_ADVANCED_SETTINGS).performScrollTo().assertIsEnabled()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
    }
    @Test fun outputRecoveryKeepsInstallAvailableForEverySelectedPairWithoutStarting() {
        val pair = mutableStateOf(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH))
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(), emptyList(), emptyList(), ConversationPreparation.IDLE, false, false, {}, {},
                pair = pair.value, systemOutput = true, outputReadiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE,
                canInstallVoiceData = true)
        } }
        compose.onNodeWithTag(ConversationTestTags.INSTALL_VOICES).performScrollTo().assertIsEnabled()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        for (language in LanguageCatalog.entries.map { it.id }.filter { it != LanguageCatalog.ENGLISH && it != LanguageCatalog.RUSSIAN }) {
            compose.runOnIdle { pair.value = LanguagePair(language, LanguageCatalog.ENGLISH) }
            compose.onNodeWithTag(ConversationTestTags.INSTALL_VOICES).performScrollTo().assertIsEnabled()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
            compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo().performClick()
            compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
            compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE).performClick()
        }
        compose.runOnIdle { pair.value = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN) }
        compose.onNodeWithTag(ConversationTestTags.INSTALL_VOICES).performScrollTo().assertIsEnabled()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
    }

    @Test fun androidRecognitionStatesBlockStaleStartAndOfferExplicitEligibleSettingsAction() {
        val readiness = mutableStateOf(SpeechRecognitionReadiness.MISSING_LOCAL_MODEL)
        val eligible = mutableStateOf(true)
        var checks = 0
        var opens = 0
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(), emptyList(), emptyList(), ConversationPreparation.IDLE, true, false, {}, {},
                systemRecognition = true, recognitionReadiness = readiness.value, canChooseLocalRecognition = eligible.value,
                onRecheck = { checks++ }, onOpenAdvancedSettings = { opens++ })
        } }
        for (value in SpeechRecognitionReadiness.entries.filter { it != SpeechRecognitionReadiness.READY }) {
            compose.runOnIdle { readiness.value = value }
            compose.onNodeWithTag(ConversationTestTags.RECOGNITION_READINESS).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        }
        compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo().performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE).performClick()
        compose.runOnIdle { assertEquals(0, checks); assertEquals(0, opens) }
        compose.onNodeWithTag(ConversationTestTags.RECHECK_RECOGNITION).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag(ConversationTestTags.OPEN_ADVANCED_SETTINGS).performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, checks); assertEquals(1, opens); eligible.value = false }
        compose.onNodeWithTag(ConversationTestTags.OPEN_ADVANCED_SETTINGS).assertDoesNotExist()
        compose.runOnIdle { readiness.value = SpeechRecognitionReadiness.READY }
        compose.onNodeWithTag(ConversationTestTags.RECHECK_RECOGNITION).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.RECOGNITION_READINESS).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.PREPARATION).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
    }

    @Test fun fontTwoChineseStatusAndEveryCatalogChooserEntryRemainReachable() {
        var opens = 0
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                orientation = Configuration.ORIENTATION_LANDSCAPE
                screenWidthDp = 800
                screenHeightDp = 360
                setLocales(LocaleList(Locale.forLanguageTag("ru")))
            }
            val context = LocalContext.current.createConfigurationContext(configuration)
            val density = LocalDensity.current
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalContext provides context,
                LocalResources provides context.resources, LocalDensity provides Density(density.density, 2f)) { MaterialTheme {
                Box(Modifier.fillMaxWidth().height(360.dp)) {
                    ConversationScreen(ConversationState(), emptyList(), emptyList(), ConversationPreparation.ERROR, false, false, {}, {},
                        provider = TencentTranslationEngine.descriptor,
                        pair = LanguagePair(LanguageCatalog.CHINESE, LanguageCatalog.ENGLISH),
                        conversationCoverage = LanguageCatalog.entries.map { it.id }.toSet(),
                        systemRecognition = true, recognitionReadiness = SpeechRecognitionReadiness.DOWNLOAD_FAILED,
                        onOpenAdvancedSettings = { opens++ })
                }
            } }
        }
        compose.onNodeWithTag(ConversationTestTags.RECOGNITION_READINESS).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.RECHECK_RECOGNITION).performScrollTo().assertIsEnabled()
        compose.onNodeWithTag(ConversationTestTags.OPEN_ADVANCED_SETTINGS).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsEnabled()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsNotEnabled().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText(TencentTranslationEngine.descriptor.attribution).assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_FIRST).performScrollTo().performClick()
        for (language in LanguageCatalog.entries) {
            compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_option_${language.id.value}")
                .performScrollTo().assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        }
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_close").performClick()
        compose.runOnIdle { assertEquals(0, opens) }
    }

    @Test fun missingInstallerDoesNotLaunchAnyFallbackActivity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var launches = 0
        val guarded = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { launches++; throw SecurityException("Unexpected launch") }
        }
        assertEquals(false, installSystemVoiceData(guarded, null))
        assertEquals(false, installSystemVoiceData(guarded, "io.github.ngoroth.offlinetranslator.missingengine"))
        assertEquals(0, launches)
    }


    @Test fun chooserCoverageSelectionCloseAndBackDoNotPromiseInstalledReadiness() {
        val pair = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)
        val selections = mutableListOf<LanguagePair>()
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(), emptyList(), emptyList(), ConversationPreparation.IDLE, false, false, {}, {},
                pair = pair, conversationCoverage = setOf(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH),
                systemOutput = true, outputReadiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE,
                onPairSelected = selections::add)
        } }
        val first = compose.onNodeWithTag(ConversationTestTags.LANGUAGE_FIRST)
        first.performScrollTo().assertIsEnabled().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_option_ru").performScrollTo()
            .assertIsSelected().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_option_ru").performClick()
        compose.runOnIdle { assertTrue(selections.isEmpty()) }
        first.performClick()
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_option_fr").performScrollTo()
            .assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(LanguagePair(LanguageCatalog.FRENCH, LanguageCatalog.ENGLISH)), selections) }
        first.performClick()
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_close").performClick()
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_chooser").assertDoesNotExist()
        val beforeBack = compose.runOnIdle { selections.toList() }
        first.performClick()
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_chooser").assertIsDisplayed()
        pressSystemBack(compose, "${ConversationTestTags.LANGUAGE_FIRST}_chooser")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("${ConversationTestTags.LANGUAGE_FIRST}_chooser")
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_chooser").assertDoesNotExist()
        first.assertIsDisplayed()
        compose.runOnIdle { assertEquals(beforeBack, selections) }
        first.performClick()
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_option_en").performScrollTo().performClick()
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_SECOND).performScrollTo().performClick()
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_SECOND}_option_ru").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(LanguagePair(LanguageCatalog.FRENCH, LanguageCatalog.ENGLISH), pair.reverse(), pair.reverse()), selections) }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
    }

    @Test fun changingBusyAndTeardownBlockEditsAndStartButNeverStop() {
        val changing = mutableStateOf(false)
        val editable = mutableStateOf(true)
        val error = mutableStateOf<ConversationLanguageChangeError?>(null)
        val preparation = mutableStateOf(ConversationPreparation.IDLE)
        val ready = mutableStateOf(true)
        val state = mutableStateOf(ConversationState())
        var actions = 0
        compose.setContent { MaterialTheme {
            ConversationScreen(state.value, readyModels(), emptyList(), preparation.value, ready.value, false, {}, { actions++ },
                languageSelectionEnabled = editable.value, languageChanging = changing.value,
                languageChangeError = error.value)
        } }
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_FIRST).performScrollTo().performClick()
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_chooser").assertIsDisplayed()
        compose.runOnIdle { changing.value = true }
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_chooser").assertDoesNotExist()
        for (tag in listOf(ConversationTestTags.LANGUAGE_FIRST, ConversationTestTags.LANGUAGE_SECOND)) {
            compose.onNodeWithTag(tag).performScrollTo().assertIsNotEnabled()
        }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.runOnIdle { ready.value = false }
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { changing.value = false; editable.value = false }
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_FIRST).performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { editable.value = true; preparation.value = ConversationPreparation.CHECKING }
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_SECOND).performScrollTo().assertIsNotEnabled()
        compose.runOnIdle {
            preparation.value = ConversationPreparation.IDLE
            error.value = ConversationLanguageChangeError.TEARDOWN
        }
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_CHANGE_ERROR).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_FIRST).performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { ready.value = true }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(sessionActive = true, phase = ConversationPhase.SPEAKING) }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, actions) }
        compose.runOnIdle {
            state.value = ConversationState()
            error.value = ConversationLanguageChangeError.SAVE
        }
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_CHANGE_ERROR).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_FIRST).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_FIRST}_close").performClick()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
        compose.runOnIdle { state.value = state.value.copy(sessionActive = true, phase = ConversationPhase.SPEAKING) }
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_SECOND).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag("${ConversationTestTags.LANGUAGE_SECOND}_close").performClick()
    }
    @Test fun pendingFramesKeepCaptureActionAndEmptyBoundsUntilAuthoritativeReady() {
        checkPendingFrames(compact = false)
    }

    @Test fun compactLargeFontPendingFramesKeepCaptureActionAndEmptyBoundsUntilAuthoritativeReady() {
        checkPendingFrames(compact = true)
    }

    private fun checkPendingFrames(compact: Boolean) {
        val preparation = mutableStateOf(ConversationPreparation.CHECKING)
        val detail = mutableStateOf<TranslationPreparationState?>(null)
        val owner = mutableStateOf(false)
        val ready = mutableStateOf(false)
        val speechReady = mutableStateOf(true)
        var actions = 0
        var prepares = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (compact) 2f else 1f)) {
                MaterialTheme {
                    Box(if (compact) Modifier.fillMaxWidth().height(260.dp) else Modifier.fillMaxWidth()) {
                        ConversationScreen(ConversationState(), readyModels(), emptyList(), preparation.value, ready.value, false,
                            { prepares++ }, { actions++ }, provider = TencentTranslationEngine.descriptor,
                            ownerAvailable = owner.value, translationPreparation = detail.value,
                            systemRecognition = true, recognitionReadiness = if (speechReady.value)
                                SpeechRecognitionReadiness.READY else SpeechRecognitionReadiness.MISSING_LOCAL_MODEL)
                    }
                }
            }
        }
        var bounds: List<Rect>? = null
        fun assertFrame(pending: Boolean) {
            for (tag in listOf(ConversationTestTags.PREPARATION, ConversationTestTags.PREPARE,
                ConversationTestTags.PREPARATION_PROGRESS, ConversationTestTags.CAPTURE_REASON)) {
                compose.onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()
            }
            for (label in listOf(R.string.tencent_model_explanation, R.string.model_prepare_hint, R.string.model_missing_explanation,
                R.string.status_checking, R.string.conversation_checking, R.string.conversation_capture_wait,
                R.string.conversation_preparing_translation, R.string.conversation_resource_ready)) {
                compose.onNodeWithText(context.getString(label)).assertDoesNotExist()
            }
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertDoesNotExist()
            val capture = compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS)
                .assertIsDisplayed().assertHasNoClickAction()
                .assertTextContains(context.getString(R.string.conversation_capture_off))
            val action = compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION)
                .assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            val speaker = compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT)
                .assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            assertTrue("Footer actions must not overlap", action.fetchSemanticsNode().boundsInRoot.left >=
                speaker.fetchSemanticsNode().boundsInRoot.right)
            assertEquals("Compare at the same scroll position", 0f, compose.onNodeWithTag(ConversationTestTags.CONTENT)
                .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 0f)
            // Use measured, unclipped geometry even when the compact viewport scrolls the title offscreen.
            val actual = listOf(capture.fetchSemanticsNode(), action.fetchSemanticsNode(),
                compose.onNodeWithTag(ConversationTestTags.EMPTY_STATE).fetchSemanticsNode(),
                compose.onNodeWithText(context.getString(R.string.conversation_empty_title)).fetchSemanticsNode()).map {
                Rect(it.positionInRoot.x, it.positionInRoot.y,
                    it.positionInRoot.x + it.size.width, it.positionInRoot.y + it.size.height)
            }
            bounds?.zip(actual)?.forEach { (expected, frame) -> assertBoundsUnchanged(expected, frame) }
                ?: run { bounds = actual }
            if (pending) {
                action.assertIsNotEnabled().performClick()
                compose.runOnIdle { assertEquals(0, actions); assertEquals(0, prepares) }
            } else action.assertIsEnabled()
        }
        assertFrame(pending = true)
        for (stage in listOf(ConversationPreparation.CHECKING, ConversationPreparation.TRANSLATION)) {
            for (phase in listOf(null, TranslationPreparationPhase.MISSING,
                TranslationPreparationPhase.CHECKING, TranslationPreparationPhase.READY)) {
                compose.runOnIdle {
                    owner.value = true
                    preparation.value = stage
                    detail.value = phase?.let { TranslationPreparationState(it) }
                }
                assertFrame(pending = true)
            }
        }
        compose.runOnIdle { preparation.value = ConversationPreparation.IDLE; detail.value = null; ready.value = true; owner.value = false }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, actions); owner.value = true; speechReady.value = false }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, actions); speechReady.value = true }
        assertFrame(pending = false)
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).performClick()
        compose.runOnIdle { assertEquals(1, actions); assertEquals(0, prepares) }
        compose.onNodeWithText(context.getString(R.string.conversation_empty_title)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed()
    }

    @Test fun actualTranslationPreparationAndConfirmedMissingKeepManualRecovery() {
        val preparation = mutableStateOf(ConversationPreparation.TRANSLATION)
        val detail = mutableStateOf<TranslationPreparationState?>(null)
        var prepares = 0
        var actions = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(), readyModels(), emptyList(), preparation.value, false, false,
                { prepares++ }, { actions++ }, provider = MozillaTranslationEngine.descriptor,
                translationPreparation = detail.value)
        } }
        for ((phase, label) in listOf(TranslationPreparationPhase.VERIFYING to R.string.translation_verifying,
            TranslationPreparationPhase.LOADING to R.string.translation_loading,
            TranslationPreparationPhase.DOWNLOADING to R.string.translation_downloading)) {
            compose.runOnIdle { detail.value = TranslationPreparationState(phase,
                downloadedBytes = 25L, totalBytes = 100L) }
            compose.onNodeWithTag(ConversationTestTags.PREPARATION).assertExists()
            compose.onNode(hasText(context.getString(label)) and
                hasAnyAncestor(hasTestTag(ConversationTestTags.PREPARATION)))
                .performScrollTo().assertIsDisplayed()
            assertStageRange(TranslationPreparationTestTags.PROGRESS,
                if (phase == TranslationPreparationPhase.DOWNLOADING) 0.25f else null)
            compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsNotEnabled().performClick()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled().performClick()
            compose.runOnIdle { assertEquals(0, prepares); assertEquals(0, actions) }
        }
        compose.runOnIdle {
            detail.value = TranslationPreparationState(TranslationPreparationPhase.FAILED,
                lastFailure = TranslationFailure.RuntimeLoad())
        }
        compose.onNodeWithText(context.getString(R.string.translation_runtime_error)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.runOnIdle { preparation.value = ConversationPreparation.ERROR }
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, prepares); preparation.value = ConversationPreparation.IDLE; detail.value = null }
        compose.onNodeWithText(context.getString(R.string.model_prepare_hint)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(2, prepares); assertEquals(0, actions) }
    }

    @Test fun incompleteOrBusyPreparationCannotStartEvenWithInstalledSpeechPackages() {
        val ready = mutableStateOf(false)
        val preparation = mutableStateOf(ConversationPreparation.ERROR)
        compose.setContent { Screen(ConversationState(), preparation.value, ready.value) }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsEnabled()
        compose.runOnIdle {
            ready.value = true
            preparation.value = ConversationPreparation.TRANSLATION
        }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).assertDoesNotExist()
        compose.runOnIdle { preparation.value = ConversationPreparation.IDLE }
        compose.onNodeWithTag(ConversationTestTags.PREPARE).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
    }

    @Test fun unknownSystemRecognitionDoesNotInventRecovery() {
        checkUnknownReadinessGeometry(systemRecognition = true, preferenceChanging = false)
    }

    @Test fun outputPreferenceProgressKeepsGeometryAcrossReadiness() {
        checkUnknownReadinessGeometry(systemRecognition = false, preferenceChanging = true)
    }

    private fun checkUnknownReadinessGeometry(systemRecognition: Boolean, preferenceChanging: Boolean) {
        val pending = mutableStateOf(true)
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(), readyModels(), emptyList(),
                if (pending.value) ConversationPreparation.CHECKING else ConversationPreparation.IDLE,
                !pending.value, false, {}, {}, provider = TencentTranslationEngine.descriptor,
                ownerAvailable = !pending.value, systemOutput = true, systemRecognition = systemRecognition,
                recognitionReadiness = if (pending.value) null else SpeechRecognitionReadiness.READY,
                speechOutputChanging = preferenceChanging)
        } }
        compose.onNodeWithTag(ConversationTestTags.PREPARATION).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.RECHECK_RECOGNITION).assertDoesNotExist()
        if (preferenceChanging) compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT_CHANGING).assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        val empty = compose.onNodeWithTag(ConversationTestTags.EMPTY_STATE).fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { pending.value = false }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
        if (preferenceChanging) compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT_CHANGING).assertIsDisplayed()
        assertBoundsUnchanged(empty, compose.onNodeWithTag(ConversationTestTags.EMPTY_STATE).fetchSemanticsNode().boundsInRoot)
    }

    @Test fun completedTranslationMetadataDoesNotInventNewPreparation() {
        val phase = mutableStateOf(io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.LOADING)
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(), readyModels(), emptyList(), ConversationPreparation.IDLE, true, false, {}, {},
                provider = TencentTranslationEngine.descriptor, translationPreparation =
                    io.github.ngoroth.offlinetranslator.core.TranslationPreparationState(phase.value))
        } }
        for (value in listOf(io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.LOADING,
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.VERIFYING,
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.DOWNLOADING)) {
            compose.runOnIdle { phase.value = value }
            compose.onNodeWithTag(ConversationTestTags.PREPARATION).assertDoesNotExist()
            compose.onNodeWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
        }
    }

    @Test fun speechProgressUsesSelectedPackagesAndHandsOffWithoutAnOverallPercent() {
        val installed = SpeechModelStatus("shared-package", "Shared", "https://example.test", "test",
            100, SpeechModelInstallState.READY)
        val transfer = SpeechModelStatus("selected-package", "Selected", "https://example.test", "test",
            100, SpeechModelInstallState.DOWNLOADING, downloadedBytes = 25)
        val packages = mutableStateOf(listOf(installed, transfer))
        val preparation = mutableStateOf(ConversationPreparation.INSTALLING)
        val ready = mutableStateOf(false)
        val detail = mutableStateOf(TranslationPreparationState(
            TranslationPreparationPhase.DOWNLOADING, downloadedBytes = 100, totalBytes = 100))
        var prepares = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(), readyModels(), packages.value, preparation.value, ready.value, false, {
                prepares++
                packages.value = listOf(installed, transfer.copy(downloadedBytes = 0))
                preparation.value = ConversationPreparation.INSTALLING
            }, {}, translationPreparation = detail.value)
        } }
        assertStageRange(ConversationTestTags.PREPARATION_PROGRESS, 0.625f)
        compose.onNodeWithTag(ConversationTestTags.PREPARATION_PROGRESS)
            .assertContentDescriptionEquals(context.getString(R.string.speech_downloading))
        compose.onNodeWithText(context.getString(R.string.preparation_download_percent, 62)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TranslationPreparationTestTags.PROGRESS).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.runOnIdle { packages.value = listOf(installed, transfer.copy(downloadedBytes = 100)) }
        assertStageRange(ConversationTestTags.PREPARATION_PROGRESS, 1f)
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.runOnIdle { packages.value = listOf(installed,
            transfer.copy(state = SpeechModelInstallState.VERIFYING, downloadedBytes = 100)) }
        assertStageRange(ConversationTestTags.PREPARATION_PROGRESS, null)
        compose.onNodeWithTag(ConversationTestTags.PREPARATION_PROGRESS)
            .assertContentDescriptionEquals(context.getString(R.string.speech_verifying))
        assertNoProgressCounters()
        compose.runOnIdle {
            packages.value = listOf(installed, transfer.copy(state = SpeechModelInstallState.ERROR))
            preparation.value = ConversationPreparation.ERROR
        }
        compose.onNodeWithTag(ConversationTestTags.PREPARATION_PROGRESS).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, prepares) }
        assertStageRange(ConversationTestTags.PREPARATION_PROGRESS, 0.5f)
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.runOnIdle {
            preparation.value = ConversationPreparation.TRANSLATION
            detail.value = TranslationPreparationState(
                TranslationPreparationPhase.DOWNLOADING, downloadedBytes = 50, totalBytes = 100)
        }
        compose.onNodeWithTag(ConversationTestTags.PREPARATION_PROGRESS).assertDoesNotExist()
        assertStageRange(TranslationPreparationTestTags.PROGRESS, 0.5f)
        compose.onNodeWithTag(TranslationPreparationTestTags.PROGRESS)
            .assertContentDescriptionEquals(context.getString(R.string.translation_downloading))
        for (phase in listOf(TranslationPreparationPhase.VERIFYING, TranslationPreparationPhase.LOADING)) {
            compose.runOnIdle { detail.value = TranslationPreparationState(phase, downloadedBytes = 100, totalBytes = 100) }
            assertStageRange(TranslationPreparationTestTags.PROGRESS, null)
            assertNoProgressCounters()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        }
        compose.runOnIdle { preparation.value = ConversationPreparation.IDLE; ready.value = true }
        compose.onNodeWithTag(ConversationTestTags.PREPARATION_PROGRESS).assertDoesNotExist()
        compose.onNodeWithTag(TranslationPreparationTestTags.PROGRESS).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
    }

    @Test fun unknownSpeechCountsAndSystemDownloadsNeverShowNativeCompletion() {
        val transfer = SpeechModelStatus("package", "Selected", "https://example.test", "test",
            100, SpeechModelInstallState.DOWNLOADING, downloadedBytes = 25)
        val packages = mutableStateOf(listOf(transfer.copy(sizeBytes = 0)))
        val preparation = mutableStateOf(ConversationPreparation.INSTALLING)
        val system = mutableStateOf(false)
        val readiness = mutableStateOf(SpeechRecognitionReadiness.DOWNLOADING)
        var checks = 0
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(), readyModels(), packages.value, preparation.value, false, false, {}, {},
                systemRecognition = system.value, recognitionReadiness = readiness.value, onRecheck = { checks++ })
        } }
        for (statuses in listOf(listOf(transfer.copy(sizeBytes = 0)),
            listOf(transfer.copy(downloadedBytes = -1)), emptyList())) {
            compose.runOnIdle { packages.value = statuses }
            assertStageRange(ConversationTestTags.PREPARATION_PROGRESS, null)
            assertNoProgressCounters()
        }
        compose.runOnIdle {
            system.value = true
            packages.value = listOf(transfer.copy(state = SpeechModelInstallState.READY, downloadedBytes = 100))
        }
        assertStageRange(ConversationTestTags.PREPARATION_PROGRESS, null)
        assertNoProgressCounters()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsNotEnabled()
        for (external in listOf(SpeechRecognitionReadiness.DOWNLOADING, SpeechRecognitionReadiness.SCHEDULED,
            SpeechRecognitionReadiness.DOWNLOAD_FAILED)) {
            compose.runOnIdle { preparation.value = ConversationPreparation.ERROR; readiness.value = external }
            compose.onNodeWithTag(ConversationTestTags.PREPARATION_PROGRESS).assertDoesNotExist()
            compose.onNodeWithTag(ConversationTestTags.RECOGNITION_READINESS).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag(ConversationTestTags.RECHECK_RECOGNITION).performScrollTo().assertIsEnabled().performClick()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        }
        compose.runOnIdle { assertEquals(3, checks) }
    }

    @Test fun portraitFontTwoSpeechDownloadAndRetryRemainReachable() {
        checkSpeechDownloadLayout(wide = false)
    }

    @Test fun shortWideFontTwoSpeechDownloadAndRetryRemainReachable() {
        checkSpeechDownloadLayout(wide = true)
    }

    private fun checkSpeechDownloadLayout(wide: Boolean) {
        val transfer = SpeechModelStatus("package", "Selected", "https://example.test", "test",
            100, SpeechModelInstallState.DOWNLOADING)
        val packages = mutableStateOf(listOf(transfer))
        val preparation = mutableStateOf(ConversationPreparation.INSTALLING)
        var prepares = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) { MaterialTheme {
                Box(Modifier.width(if (wide) 600.dp else 320.dp).height(if (wide) 260.dp else 480.dp)) {
                    ConversationScreen(ConversationState(), readyModels(), packages.value, preparation.value, false, false, {
                        prepares++
                        preparation.value = ConversationPreparation.INSTALLING
                        packages.value = listOf(transfer)
                    }, {}, provider = TencentTranslationEngine.descriptor)
                }
            } }
        }
        val action = compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed()
            .assertIsNotEnabled().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        val speaker = compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        assertTrue("Speaker and session action must not overlap", speaker.right <= action.left + 1f)
        for (percent in listOf(0, 1, 50, 99, 100)) {
            compose.runOnIdle { packages.value = listOf(transfer.copy(downloadedBytes = percent.toLong())) }
            assertStageRange(ConversationTestTags.PREPARATION_PROGRESS, percent / 100f)
            compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsNotEnabled()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
            assertBoundsUnchanged(action, compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        }
        compose.runOnIdle {
            preparation.value = ConversationPreparation.ERROR
            packages.value = listOf(transfer.copy(state = SpeechModelInstallState.ERROR))
        }
        compose.onNodeWithTag(ConversationTestTags.PREPARATION_PROGRESS).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, prepares) }
        assertStageRange(ConversationTestTags.PREPARATION_PROGRESS, 0f)
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
    }

    private fun assertStageRange(tag: String, progress: Float?) {
        compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
                progress?.let { ProgressBarRangeInfo(it, 0f..1f) } ?: ProgressBarRangeInfo.Indeterminate))
    }

    private fun assertNoProgressCounters() {
        compose.onNode(SemanticsMatcher("percentage or byte counter") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any {
                Regex("\\d+\\s*%|\\d+\\s*/\\s*\\d+").containsMatchIn(it.text)
            } == true
        }).assertDoesNotExist()
    }

    @Test fun stopRemainsAvailableWhenActiveSessionCannotStartAnotherOne() {
        val state = mutableStateOf(ConversationState())
        val output = mutableStateOf(true)
        var stops = 0
        var toggles = 0
        compose.setContent { MaterialTheme {
            ConversationScreen(state.value, readyModels(), emptyList(), ConversationPreparation.TRANSLATION, false, false, {},
                { stops++; state.value = ConversationState() }, speechOutputEnabled = output.value,
                speechOutputChanging = true, onToggleSpeechOutput = { toggles++; output.value = false })
        } }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS).assertIsDisplayed().assertHasNoClickAction()
        for (phase in listOf(ConversationPhase.PREPARING, ConversationPhase.SPEAKING, ConversationPhase.ERROR)) {
            compose.runOnIdle { state.value = state.value.copy(phase = phase, sessionActive = true, captureActive = false) }
            compose.onNodeWithTag(ConversationTestTags.PREPARE).assertDoesNotExist()
            compose.runOnIdle { output.value = true }
            compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOn().assertIsEnabled().performClick().assertIsOff()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsEnabled().performClick()
            compose.runOnIdle { assertEquals(false, state.value.sessionActive) }
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        }
        compose.runOnIdle { state.value = state.value.copy(sessionActive = false) }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(3, stops); assertEquals(3, toggles) }
    }

    @Test fun newTurnReplacesCurrentAndKeepsImmediatelyPreviousEvenWhenItFailed() {
        val old = ConversationTranscript(1, original = "Older turn must leave the screen", translation = "Older translation",
            status = ConversationTranscriptStatus.COMPLETE)
        val failed = ConversationTranscript(2, original = "Previous turn failed", translation = "Previous text is still useful",
            status = ConversationTranscriptStatus.ERROR, failure = ConversationFailure.PLAYBACK_FAILED)
        val current = ConversationTranscript(3)
        val state = mutableStateOf(ConversationState(phase = ConversationPhase.UNDERSTANDING, sessionActive = true,
            captureActive = false, transcripts = listOf(old, failed, current)))
        compose.setContent { Screen(state.value, ConversationPreparation.IDLE, true) }
        compose.onNodeWithText(old.original).assertDoesNotExist()
        compose.onNodeWithText(requireNotNull(old.translation)).assertDoesNotExist()
        compose.onNodeWithText(failed.original).assertExists()
        compose.onNodeWithText(requireNotNull(failed.translation)).assertExists()
        compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).assertExists()

        val translating = current.copy(original = "Where is platform five?", status = ConversationTranscriptStatus.TRANSLATING)
        compose.runOnIdle { state.value = state.value.copy(phase = ConversationPhase.TRANSLATING,
            transcripts = listOf(old, failed, translating)) }
        compose.onNodeWithText(translating.original).assertExists()
        val speaking = translating.copy(translation = "Где пятая платформа?", status = ConversationTranscriptStatus.SPEAKING)
        compose.runOnIdle { state.value = state.value.copy(phase = ConversationPhase.SPEAKING, captureActive = false,
            transcripts = listOf(old, failed, speaking)) }
        compose.onNodeWithText(requireNotNull(speaking.translation)).assertExists()
        compose.onNodeWithText(failed.original).assertExists()
        val interrupted = speaking.copy(status = ConversationTranscriptStatus.INTERRUPTED)
        val next = ConversationTranscript(4, original = "The next person is speaking")
        compose.runOnIdle { state.value = state.value.copy(phase = ConversationPhase.UNDERSTANDING, captureActive = false,
            transcripts = listOf(old, failed, interrupted, next)) }
        compose.onNodeWithText(failed.original).assertDoesNotExist()
        compose.onNodeWithText(requireNotNull(failed.translation)).assertDoesNotExist()
        compose.onNodeWithText(interrupted.original).assertExists()
        compose.onNodeWithText(requireNotNull(interrupted.translation)).assertExists()
        compose.onNodeWithText(next.original).assertExists()
    }

    @Test fun shortViewportKeepsActionVisibleAndPreservesReadingUntilNextTurn() {
        val longOriginal = "Please keep the whole original available while the conversation continues. ".repeat(24)
        val longTranslation = "Весь перевод должен оставаться доступным даже при увеличенном шрифте. ".repeat(24)
        val row = ConversationTranscript(7, direction = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN), original = longOriginal,
            translation = longTranslation, status = ConversationTranscriptStatus.ERROR, failure = ConversationFailure.PLAYBACK_FAILED)
        val state = mutableStateOf(ConversationState(failure = ConversationFailure.CAPTURE_FAILED,
            transcripts = listOf(row)))
        val speechOutputEnabled = mutableStateOf(true)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                Box(Modifier.fillMaxWidth().height(260.dp)) {
                    MaterialTheme {
                        ConversationScreen(state.value, readyModels(), emptyList(), ConversationPreparation.ERROR, false, true, {}, {},
                            provider = TencentTranslationEngine.descriptor, speechOutputEnabled = speechOutputEnabled.value,
                            onToggleSpeechOutput = { speechOutputEnabled.value = !speechOutputEnabled.value })
                    }
                }
            }
        }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        val attribution = compose.onNodeWithText(TencentTranslationEngine.descriptor.attribution)
        attribution.assertIsDisplayed()
        for (tag in listOf(ConversationTestTags.LANGUAGE_FIRST, ConversationTestTags.LANGUAGE_SECOND)) {
            compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
                .assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
            compose.onNodeWithTag("${tag}_option_en").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed()
        }
        compose.onNodeWithTag(ConversationTestTags.PERMISSION_ERROR).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ERROR).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().assertIsDisplayed().assertIsEnabled()
        transcriptField(ConversationTestTags.CURRENT_TURN, ConversationTestTags.ORIGINAL)
            .performScrollTo().performScrollToIndex(1).assertIsDisplayed()
        val translation = transcriptField(ConversationTestTags.CURRENT_TURN, ConversationTestTags.TRANSLATION)
            .performScrollTo().performScrollToIndex(1).assertIsDisplayed()
        val reading = translation.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(reading > 0f)
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed()
        attribution.assertIsDisplayed()
        val content = compose.onNodeWithTag(ConversationTestTags.CONTENT)
        val position = content.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue("Reading a long translation must scroll only the working area", position > 0f)
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).performClick().assertIsOff()
        compose.waitForIdle()
        assertEquals(position, content.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 1f)
        compose.runOnIdle { state.value = state.value.copy(transcripts = listOf(row.copy(status = ConversationTranscriptStatus.COMPLETE))) }
        compose.waitForIdle()
        assertEquals(position, content.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 1f)
        assertEquals(reading, translation.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 1f)
        compose.runOnIdle { state.value = state.value.copy(transcripts = listOf(row, ConversationTranscript(8))) }
        compose.waitForIdle()
        assertEquals(0f, content.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 1f)
        val previous = transcriptField(ConversationTestTags.PREVIOUS_TURN, ConversationTestTags.TRANSLATION)
        assertTrue(previous.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
        compose.runOnIdle { state.value = state.value.copy(sessionActive = true, phase = ConversationPhase.ERROR) }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        attribution.assertIsDisplayed()
    }

    @Test fun compactRussianUnavailablePairKeepsSelectorsAndTextActionTouchableAndStopFixed() {
        val pair = mutableStateOf(LanguagePair(LanguageCatalog.FRENCH, LanguageCatalog.ENGLISH))
        val state = mutableStateOf(ConversationState())
        val selections = mutableListOf<LanguagePair>()
        var textOpens = 0
        var sessionActions = 0
        val pixelsPerDp = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                screenHeightDp = 260
                fontScale = 2f
                setLocales(LocaleList(Locale.forLanguageTag("ru")))
            }
            val context = LocalContext.current.createConfigurationContext(config)
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalConfiguration provides config, LocalContext provides context,
                LocalResources provides context.resources, LocalDensity provides Density(density.density, config.fontScale),
            ) {
                MaterialTheme {
                    Box(Modifier.fillMaxWidth().height(260.dp)) {
                        ConversationScreen(
                            state.value, emptyList(), emptyList(), ConversationPreparation.IDLE, false, false, {},
                            { sessionActions++ }, pair = pair.value, provider = TencentTranslationEngine.descriptor,
                            configurationProblem = ConfigurationProblem.UNSUPPORTED_VOICE,
                            conversationCoverage = setOf(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH),
                            ownerAvailable = false,
                            onPairSelected = { pair.value = it; selections += it },
                            onOpenText = { textOpens++ },
                        )
                    }
                }
            }
        }
        fun touchTarget(tag: String, scrollTo: Boolean = true): SemanticsNodeInteraction {
            val node = compose.onNodeWithTag(tag)
            if (scrollTo) node.performScrollTo()
            node.assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
            val snapshot = node.fetchSemanticsNode()
            val visible = snapshot.boundsInRoot
            val touchable = visible.height >= 48f * pixelsPerDp && visible.width >= 48f * pixelsPerDp
            assertTrue("The clipped $tag must retain a 48dp touch area: visible=${visible.width}x${visible.height}px, " +
                "layout=${snapshot.size}, required=${48f * pixelsPerDp}px", touchable)
            return node
        }
        touchTarget(ConversationTestTags.SESSION_ACTION, scrollTo = false).assertIsNotEnabled()
        val attribution = compose.onNodeWithText(TencentTranslationEngine.descriptor.attribution)
        attribution.assertIsDisplayed()
        for ((tag, language) in listOf(
            ConversationTestTags.LANGUAGE_FIRST to LanguageCatalog.SPANISH,
            ConversationTestTags.LANGUAGE_SECOND to LanguageCatalog.GERMAN,
        )) {
            touchTarget(tag).assertIsEnabled().performTouchInput { click() }
            touchTarget("${tag}_option_${language.value}").assertIsEnabled().performTouchInput { click() }
            touchTarget(ConversationTestTags.SESSION_ACTION, scrollTo = false).assertIsNotEnabled()
        }
        touchTarget(ConversationTestTags.LANGUAGE_SWAP).assertIsEnabled().performTouchInput { click() }
        touchTarget(ConversationTestTags.OPEN_TEXT).assertIsEnabled().performTouchInput { click() }
        attribution.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(
                LanguagePair(LanguageCatalog.SPANISH, LanguageCatalog.ENGLISH),
                LanguagePair(LanguageCatalog.SPANISH, LanguageCatalog.GERMAN),
                LanguagePair(LanguageCatalog.GERMAN, LanguageCatalog.SPANISH),
            ), selections)
            assertEquals(1, textOpens)
            state.value = state.value.copy(sessionActive = true, phase = ConversationPhase.SPEAKING)
        }
        touchTarget(ConversationTestTags.SESSION_ACTION, scrollTo = false).assertIsEnabled().performTouchInput { click() }
        attribution.assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, sessionActions) }
    }

    @Test fun helpAndTermsDismissWithoutRemovingLiveCurrentTurnUpdates() {
        val row = ConversationTranscript(9, original = "Call me in fifteen minutes", translation = "Перезвоните через пятнадцать минут",
            status = ConversationTranscriptStatus.COMPLETE, latencyMillis = 2_501, latencyMeasured = false)
        val state = mutableStateOf(ConversationState(transcripts = listOf(row)))
        val openedUris = mutableListOf<String>()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uriHandler = object : UriHandler {
            override fun openUri(uri: String) { openedUris += uri }
        }
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                MaterialTheme {
                    ConversationScreen(state.value, readyModels(), emptyList(), ConversationPreparation.IDLE, true, false, {}, {},
                        provider = TencentTranslationEngine.descriptor)
                }
            }
        }
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo().performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertIsDisplayed()
        compose.onNode(hasText(TencentTranslationEngine.descriptor.attribution) and
            hasAnyAncestor(hasTestTag(TranslatorHelpTestTags.TERMS_DIALOG)))
            .performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(context.getString(R.string.provider_terms)) and
            hasAnyAncestor(hasTestTag(TranslatorHelpTestTags.TERMS_DIALOG))).performScrollTo()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(listOf(TencentTranslationEngine.descriptor.termsUrl), openedUris) }
        val updated = row.copy(original = "Call me in five minutes", translation = "Перезвоните через пять минут",
            latencyMillis = 801, latencyMeasured = true)
        compose.runOnIdle { state.value = state.value.copy(transcripts = listOf(updated)) }
        pressSystemBack(compose, TranslatorHelpTestTags.TERMS_DIALOG)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag(TranslatorHelpTestTags.DIALOG).fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1 &&
                compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).isDisplayed()
        }
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_BACK).performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE).performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertDoesNotExist()
        compose.onNodeWithText(requireNotNull(row.translation)).assertDoesNotExist()
        compose.onNodeWithText(updated.original).assertExists()
        compose.onNodeWithText(requireNotNull(updated.translation)).assertExists()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsEnabled()
        repeat(3) {
            compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo().performClick()
            compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
            pressSystemBack(compose, TranslatorHelpTestTags.DIALOG)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag(TranslatorHelpTestTags.DIALOG)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
            }
            compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertDoesNotExist()
            compose.onNodeWithText(updated.original).assertExists()
            compose.onNodeWithText(requireNotNull(updated.translation)).assertExists()
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed()
        }
    }


    @Test fun emptyCardRemainsDuringActiveWaitUntilFirstCurrentTurnReplacesIt() {
        val state = mutableStateOf(ConversationState())
        var actions = 0
        compose.setContent { Screen(state.value, ConversationPreparation.IDLE, true, onSessionAction = { actions++ }) }
        compose.onNodeWithTag(ConversationTestTags.EMPTY_STATE).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle { state.value = state.value.copy(sessionActive = true, captureActive = true, phase = ConversationPhase.LISTENING) }
        compose.onNodeWithTag(ConversationTestTags.EMPTY_STATE).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, actions) }
        val first = ConversationTranscript(1, direction = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN),
            original = "Which platform should I use?", translation = "С какой платформы отправляться?",
            status = ConversationTranscriptStatus.SPEAKING)
        compose.runOnIdle { state.value = state.value.copy(phase = ConversationPhase.SPEAKING, captureActive = false, transcripts = listOf(first)) }
        compose.onNodeWithTag(ConversationTestTags.EMPTY_STATE).assertDoesNotExist()
        compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(first.original).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(requireNotNull(first.translation)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsEnabled()
    }

    @Test fun helpDismissalKeepsCurrentAndImmediatelyPreviousTurns() {
        val previous = ConversationTranscript(1, original = "Previous", translation = "Предыдущая",
            status = ConversationTranscriptStatus.COMPLETE, latencyMillis = 2501, latencyMeasured = true)
        val current = ConversationTranscript(2, original = "Current", translation = "Текущая",
            status = ConversationTranscriptStatus.COMPLETE, latencyMillis = null, latencyMeasured = false)
        compose.setContent { Screen(ConversationState(transcripts = listOf(previous, current)), ConversationPreparation.IDLE, true) }
        compose.onNodeWithText(requireNotNull(current.translation)).assertExists()
        compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo().performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE).performClick()
        compose.onNodeWithText(requireNotNull(current.translation)).assertExists()
        compose.onNodeWithText(requireNotNull(previous.translation)).assertExists()
        compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).assertExists()
        compose.onNodeWithTag(ConversationTestTags.PREVIOUS_TURN).assertExists()
    }

    @Test fun missingVoiceHasExplicitInstallRecheckFailureAndDisabledStart() {
        var installs = 0
        var rechecks = 0
        compose.setContent { MaterialTheme {
            ConversationScreen(ConversationState(), emptyList(), emptyList(), ConversationPreparation.IDLE, false, false, {}, {},
                systemOutput = true, outputReadiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE,
                canInstallVoiceData = true, installError = true, onInstallVoiceData = { installs++ }, onRecheck = { rechecks++ })
        } }
        compose.onNodeWithTag(ConversationTestTags.OUTPUT_READINESS).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.INSTALL_VOICES).performScrollTo().performClick()
        compose.onNodeWithTag(ConversationTestTags.RECHECK).performScrollTo().performClick()
        compose.onNodeWithTag(ConversationTestTags.INSTALL_ERROR).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, installs); assertEquals(1, rechecks) }
    }

    @Test fun invalidSelectedConfigurationBlocksStartButNeverStop() {
        val state = mutableStateOf(ConversationState())
        var actions = 0
        compose.setContent { MaterialTheme {
            ConversationScreen(state.value, readyModels(), emptyList(), ConversationPreparation.IDLE, true, false, {}, { actions++ },
                configurationProblem = ConfigurationProblem.UNKNOWN_MODEL)
        } }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(sessionActive = true, phase = ConversationPhase.SPEAKING) }
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, actions) }
    }


    @Test fun attributionAndActionBoundsStayFixedAcrossIdleActivePendingResultErrorStoppedAndScrolling() {
        val state = mutableStateOf(ConversationState())
        val blocked = mutableStateOf(false)
        var stops = 0
        val attribution = TencentTranslationEngine.descriptor.attribution
        compose.setContent { MaterialTheme {
            ConversationScreen(state.value, emptyList(), emptyList(),
                if (blocked.value) ConversationPreparation.TRANSLATION else ConversationPreparation.IDLE,
                !blocked.value, false, {}, { stops++ }, provider = TencentTranslationEngine.descriptor,
                configurationProblem = if (blocked.value) ConfigurationProblem.UNKNOWN_MODEL else null,
                languageChanging = blocked.value, systemRecognition = true,
                recognitionReadiness = if (blocked.value) SpeechRecognitionReadiness.MISSING_LOCAL_MODEL else SpeechRecognitionReadiness.READY)
        } }
        val attributionNode = compose.onNodeWithText(attribution)
        val action = compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION)
        val speaker = compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT)
        val speakerBounds = speaker.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        val attributionBounds = attributionNode.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val actionBounds = action.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        fun assertFixedFooter() {
            compose.onAllNodesWithText(attribution, useUnmergedTree = true).assertCountEquals(1)
            val actualAttribution = attributionNode.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val actualAction = action.assertIsDisplayed().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
            assertBoundsUnchanged(attributionBounds, actualAttribution)
            assertBoundsUnchanged(actionBounds, actualAction)
            assertBoundsUnchanged(speakerBounds, speaker.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        }
        compose.onNodeWithTag(ConversationTestTags.EMPTY_STATE).assertExists()
        compose.runOnIdle { state.value = ConversationState(sessionActive = true, captureActive = true, phase = ConversationPhase.LISTENING) }
        assertFixedFooter()
        action.assertIsEnabled()
        compose.onNodeWithTag(ConversationTestTags.EMPTY_STATE).assertExists()
        val previous = ConversationTranscript(1, original = "The previous passenger asked for a return ticket.",
            translation = "Предыдущий пассажир попросил билет туда и обратно.", status = ConversationTranscriptStatus.COMPLETE)
        val pending = ConversationTranscript(2, original = "Please keep the full request available. ".repeat(24),
            status = ConversationTranscriptStatus.TRANSLATING)
        val translated = pending.copy(translation = "Пожалуйста, сохраните весь перевод доступным. ".repeat(24),
            status = ConversationTranscriptStatus.COMPLETE)
        for ((phase, row) in listOf(ConversationPhase.TRANSLATING to pending,
            ConversationPhase.LISTENING to translated,
            ConversationPhase.ERROR to translated.copy(status = ConversationTranscriptStatus.ERROR,
                failure = ConversationFailure.PLAYBACK_FAILED))) {
            compose.runOnIdle { state.value = state.value.copy(phase = phase, captureActive = phase != ConversationPhase.ERROR,
                transcripts = listOf(previous, row)) }
            compose.onNodeWithTag(ConversationTestTags.EMPTY_STATE).assertDoesNotExist()
            assertFixedFooter()
            action.assertIsEnabled()
            transcriptField(ConversationTestTags.CURRENT_TURN,
                if (row.translation == null) ConversationTestTags.ORIGINAL else ConversationTestTags.TRANSLATION)
                .performScrollTo().performScrollToIndex(1).assertIsDisplayed()
            assertFixedFooter()
            compose.onNodeWithText(requireNotNull(previous.translation)).performScrollTo().assertIsDisplayed()
            assertTrue("Long turns must scroll the workspace",
                compose.onNodeWithTag(ConversationTestTags.CONTENT).fetchSemanticsNode()
                    .config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
            assertFixedFooter()
        }
        compose.runOnIdle { blocked.value = true }
        assertFixedFooter()
        action.assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, stops)
            state.value = ConversationState(transcripts = listOf(previous,
                translated.copy(status = ConversationTranscriptStatus.INTERRUPTED)))
        }
        assertFixedFooter()
        action.assertIsNotEnabled()
        compose.runOnIdle { blocked.value = false }
        assertFixedFooter()
        action.assertIsEnabled()
    }

    private fun assertBoundsUnchanged(expected: Rect, actual: Rect) {
        assertEquals("Footer left moved within a stable viewport", expected.left, actual.left, 1f)
        assertEquals("Footer top moved within a stable viewport", expected.top, actual.top, 1f)
        assertEquals("Footer right moved within a stable viewport", expected.right, actual.right, 1f)
        assertEquals("Footer bottom moved within a stable viewport", expected.bottom, actual.bottom, 1f)
    }


    @Composable
    private fun Screen(
        state: ConversationState,
        preparation: ConversationPreparation,
        ready: Boolean,
        permissionDenied: Boolean = false,
        onSessionAction: () -> Unit = {},
    ) {
        MaterialTheme {
            ConversationScreen(
                state = state,
                models = readyModels(),
                downloadPackages = emptyList(),
                preparation = preparation,
                ready = ready,
                permissionDenied = permissionDenied,
                onPrepare = {},
                onSessionAction = onSessionAction,
            )
        }
    }

    private fun readyModels() = SpeechModelRole.entries.map {
        SpeechModelStatus(it.name, it.name, "https://example.test", "test", 1_000_000, SpeechModelInstallState.READY,
            role = it, languages = setOf(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH))
    }
}
