package io.github.ngoroth.offlinetranslator.translation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationEngine
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.ngoroth.offlinetranslator.core.ConfigurationProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.TranslatorHomeLayout
import org.junit.Rule
import io.github.ngoroth.offlinetranslator.ui.TranslatorHelpTestTags
import io.github.ngoroth.offlinetranslator.ui.pressSystemBack
import org.junit.Test
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import java.util.Locale
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import io.github.ngoroth.offlinetranslator.core.TranslationProviderDescriptor
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import io.github.ngoroth.offlinetranslator.core.TranslationEngine
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.foundation.layout.width
import io.github.ngoroth.offlinetranslator.core.PreparationFailure
import io.github.ngoroth.offlinetranslator.core.TranslationArtifactUpdateState
import io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase
import io.github.ngoroth.offlinetranslator.core.TranslationPreparationState
import io.github.ngoroth.offlinetranslator.core.TranslationFailure
import io.github.ngoroth.offlinetranslator.ui.TranslationPreparationTestTags

class TranslationScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tencentArtifactUpdateCardShowsProgressAndRetryWithoutReplacingTranslate() {
        val offered = TencentTranslationEngine.descriptor
        val oldTerms = "https://huggingface.co/tencent/Hy-MT2-1.8B-GGUF/blob/a0c709d9fac510f2c807aa3af52872340dc37a4a/LICENSE.txt"
        val newTerms = "https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/blob/4c4370b31f13ccac4ac71133e3a0967c88cc792c/LICENSE.txt"
        val previous = offered.copy(displayName = "Tencent Hy-MT2", attribution = "Hy-MT2 by Tencent", termsUrl = oldTerms)
        val opened = mutableListOf<String>()
        val update = mutableStateOf(TranslationArtifactUpdateState(previous, offerAvailable = true))
        val updating = mutableStateOf(false)
        var requests = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            MaterialTheme {
                TranslationScreen(
                    TranslationUiState(input = "source text", modelStatus = ModelUiStatus.READY),
                    {}, {}, {}, {}, {}, homeControls = {}, provider = offered,
                    onOpenUri = opened::add,
                    artifactUpdate = update.value, artifactUpdating = updating.value,
                    onUpdateArtifact = { requests++ },
                )
            }
        }
        val action = compose.onNodeWithTag(TranslationPreparationTestTags.UPDATE_ACTION)
        val updateCard = compose.onNodeWithTag(TranslationPreparationTestTags.UPDATE_CARD)
        val translate = compose.onNodeWithTag(TranslationTestTags.TRANSLATE)
        val card = hasAnyAncestor(hasTestTag(TranslationPreparationTestTags.UPDATE_CARD))
        fun assertActionFillsCard() {
            val cardBounds = updateCard.getUnclippedBoundsInRoot()
            val actionBounds = action.getUnclippedBoundsInRoot()
            assertEquals("Left card inset (dp)", 16f, (actionBounds.left - cardBounds.left).value, 0.5f)
            assertEquals("Right card inset (dp)", 16f, (cardBounds.right - actionBounds.right).value, 0.5f)
        }
        action.performScrollTo().assertTextEquals(context.getString(R.string.translation_artifact_update_action))
            .assertHeightIsAtLeast(48.dp).assertIsEnabled()
        assertActionFillsCard()
        clickVisible(action)
        compose.onNode(hasText(context.getString(R.string.tencent_model_download_hint)) and card).assertExists()
        translate.assertIsEnabled()
        compose.onNodeWithTag(TranslationTestTags.PREPARE).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, requests)
            updating.value = true
            update.value = update.value.copy(preparation = TranslationPreparationState(
                TranslationPreparationPhase.DOWNLOADING, 30L, 100L,
            ))
        }
        compose.onNode(hasTestTag(TranslationPreparationTestTags.PROGRESS) and card)
            .performScrollTo().assertIsDisplayed()
        action.assertIsNotEnabled()
        translate.assertIsNotEnabled()
        compose.runOnIdle {
            updating.value = false
            update.value = update.value.copy(preparation = TranslationPreparationState(
                TranslationPreparationPhase.FAILED, lastFailure = PreparationFailure.WifiRequired(),
            ))
        }
        compose.onNode(hasText(context.getString(R.string.error_wifi_required)) and card).performScrollTo().assertIsDisplayed()
        translate.assertIsEnabled()
        fun openActiveTerms() {
            clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo())
            clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo())
            clickVisible(compose.onNodeWithText(context.getString(R.string.provider_terms)).performScrollTo())
            clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_BACK))
            clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE))
        }
        openActiveTerms()
        compose.runOnIdle { assertEquals(listOf(oldTerms), opened) }
        action.performScrollTo().assertTextEquals(context.getString(R.string.retry_action)).assertIsEnabled()
        assertActionFillsCard()
        clickVisible(action)
        compose.runOnIdle {
            assertEquals(2, requests)
            update.value = TranslationArtifactUpdateState(offered)
        }
        compose.onNodeWithTag(TranslationPreparationTestTags.UPDATE_CARD).assertDoesNotExist()
        compose.onNodeWithText(previous.attribution).assertDoesNotExist()
        compose.onNodeWithText(offered.attribution).assertIsDisplayed()
        openActiveTerms()
        compose.runOnIdle { assertEquals(listOf(oldTerms, newTerms), opened) }
    }

    @Test fun russianChooserKeepsAllLanguagesReachableAndDismissalNoOpAndAtomicSwap() {
        val pair = LanguagePair(LanguageCatalog.FRENCH, LanguageCatalog.SPANISH)
        val selections = mutableListOf<LanguagePair>()
        var sourceDescription = ""
        var targetDescription = ""
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                screenHeightDp = 260
                fontScale = 2f
                setLocales(LocaleList(Locale.forLanguageTag("ru")))
            }
            val context = LocalContext.current.createConfigurationContext(config)
            val density = LocalDensity.current
            CompositionLocalProvider(LocalConfiguration provides config, LocalContext provides context,
                LocalResources provides context.resources, LocalDensity provides Density(density.density, config.fontScale)) {
                sourceDescription = "${context.getString(R.string.language_source)}: ${io.github.ngoroth.offlinetranslator.ui.languageName(pair.source)}"
                targetDescription = "${context.getString(R.string.language_target)}: ${io.github.ngoroth.offlinetranslator.ui.languageName(pair.target)}"
                MaterialTheme {
                    TranslationScreen(TranslationUiState(direction = pair, input = "Je ne prendrai pas le bus.", modelStatus = ModelUiStatus.READY),
                        {}, selections::add, {}, {}, {}, homeControls = {})
                }
            }
        }
        val first = compose.onNodeWithTag(TranslationTestTags.LANGUAGE_FIRST)
        first.performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("${TranslationTestTags.LANGUAGE_FIRST}_option_fr").performScrollTo().assertIsSelected()
        LanguageCatalog.entries.forEach { metadata ->
            compose.onNodeWithTag("${TranslationTestTags.LANGUAGE_FIRST}_option_${metadata.id.value}")
                .performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        compose.onNodeWithTag("${TranslationTestTags.LANGUAGE_FIRST}_option_pt").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(listOf(LanguagePair(LanguageCatalog.PORTUGUESE, LanguageCatalog.SPANISH)), selections) }
        first.performClick()
        compose.onNodeWithTag("${TranslationTestTags.LANGUAGE_FIRST}_close").performClick()
        val beforeBack = compose.runOnIdle { selections.toList() }
        first.performClick()
        compose.onNodeWithTag("${TranslationTestTags.LANGUAGE_FIRST}_chooser").assertIsDisplayed()
        pressSystemBack(compose, "${TranslationTestTags.LANGUAGE_FIRST}_chooser")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("${TranslationTestTags.LANGUAGE_FIRST}_chooser")
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
        compose.onNodeWithTag("${TranslationTestTags.LANGUAGE_FIRST}_chooser").assertDoesNotExist()
        first.assertIsDisplayed()
        compose.runOnIdle { assertEquals(beforeBack, selections) }
        first.performClick()
        compose.onNodeWithTag("${TranslationTestTags.LANGUAGE_FIRST}_option_fr").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, selections.size) }
        compose.onNodeWithTag(TranslationTestTags.LANGUAGE_SECOND).performScrollTo().performClick()
        compose.onNodeWithTag("${TranslationTestTags.LANGUAGE_SECOND}_option_fr").performScrollTo().performClick()
        compose.onNodeWithTag(TranslationTestTags.SWAP).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(LanguagePair(LanguageCatalog.PORTUGUESE, LanguageCatalog.SPANISH), pair.reverse(), pair.reverse()), selections) }
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertTextContains("Je ne prendrai pas le bus.")
        compose.onNodeWithTag(TranslationTestTags.INPUT).assertContentDescriptionEquals(sourceDescription)
        compose.onNodeWithTag(TranslationTestTags.OUTPUT).performScrollTo().assertContentDescriptionEquals(targetDescription)
    }

    @Test fun missingStateOffersPreparationOnly() {
        show(TranslationUiState(modelStatus = ModelUiStatus.MISSING))
        compose.onNodeWithTag(TranslationTestTags.PREPARE).assertIsEnabled()
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertDoesNotExist()
    }

    @Test fun checkingStateIsNeutralAndBlocksPrimaryActions() {
        show(TranslationUiState(modelStatus = ModelUiStatus.CHECKING))

        compose.onNodeWithTag(TranslationTestTags.PROGRESS).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.INPUT).assertIsEnabled()
        compose.onNodeWithTag(TranslationTestTags.PREPARE).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsNotEnabled()
    }

    @Test fun pendingFramesKeepTranslateBoundsAndNeverClaimReadiness() {
        checkPendingFrames(compact = false)
    }

    @Test fun compactLargeFontPendingFramesKeepTranslateBoundsAndNeverClaimReadiness() {
        checkPendingFrames(compact = true)
    }

    private fun checkPendingFrames(compact: Boolean) {
        val state = mutableStateOf(TranslationUiState(input = "hello", modelStatus = ModelUiStatus.CHECKING,
            provider = TencentTranslationEngine.descriptor))
        val owner = mutableStateOf(false)
        var translations = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (compact) 2f else 1f)) {
                MaterialTheme {
                    Box(if (compact) Modifier.fillMaxWidth().height(260.dp) else Modifier.fillMaxWidth()) {
                        TranslationScreen(state.value, {}, {}, {}, { translations++ }, {}, homeControls = {},
                            ownerAvailable = owner.value)
                    }
                }
            }
        }
        var bounds: Rect? = null
        fun assertPendingFrame() {
            compose.onNodeWithTag(TranslationTestTags.PROGRESS).assertDoesNotExist()
            compose.onNodeWithTag(TranslationTestTags.PREPARE).assertDoesNotExist()
            for (label in listOf(R.string.tencent_model_explanation, R.string.model_prepare_hint, R.string.model_missing_explanation,
                R.string.status_checking, R.string.conversation_resource_ready)) {
                compose.onNodeWithText(context.getString(label)).assertDoesNotExist()
            }
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertDoesNotExist()
            compose.onNodeWithTag(TranslationTestTags.INPUT).assertIsEnabled()
            val action = compose.onNodeWithTag(TranslationTestTags.TRANSLATE)
                .assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertIsNotEnabled()
            val actual = action.fetchSemanticsNode().boundsInRoot
            bounds?.let { assertSameBounds("Pending Translate slot", it, actual) } ?: run { bounds = actual }
            action.performClick()
            compose.runOnIdle { assertEquals(0, translations) }
        }
        assertPendingFrame()
        for (phase in listOf(null, io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.MISSING,
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.CHECKING,
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.READY)) {
            compose.runOnIdle {
                owner.value = true
                state.value = state.value.copy(isPreparing = true,
                    preparation = phase?.let { io.github.ngoroth.offlinetranslator.core.TranslationPreparationState(it) })
            }
            assertPendingFrame()
        }
        compose.runOnIdle {
            state.value = state.value.copy(modelStatus = ModelUiStatus.READY, isPreparing = false, preparation = null)
            owner.value = false
        }
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, translations); owner.value = true }
        val ready = compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsDisplayed().assertIsEnabled()
        assertSameBounds("READY Translate slot", requireNotNull(bounds), ready.fetchSemanticsNode().boundsInRoot)
        ready.performClick()
        compose.runOnIdle { assertEquals(1, translations) }
    }

    @Test fun actualPreparationPhasesAndTypedFailureRemainVisibleAndRetryable() {
        val state = mutableStateOf(TranslationUiState(input = "hello", modelStatus = ModelUiStatus.CHECKING,
            isPreparing = true, provider = MozillaTranslationEngine.descriptor))
        var retries = 0
        var prepares = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { MaterialTheme {
            TranslationScreen(state.value, {}, {}, { prepares++ }, {}, { retries++ }, homeControls = {})
        } }
        for ((phase, label) in listOf(
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.VERIFYING to R.string.translation_verifying,
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.LOADING to R.string.translation_loading,
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.DOWNLOADING to R.string.translation_downloading)) {
            compose.runOnIdle { state.value = state.value.copy(preparation =
                io.github.ngoroth.offlinetranslator.core.TranslationPreparationState(phase,
                    downloadedBytes = 25, totalBytes = 100)) }
            compose.onNodeWithText(context.getString(label)).performScrollTo().assertIsDisplayed()
            assertPreparationRange(if (phase == TranslationPreparationPhase.DOWNLOADING) 0.25f else null)
            compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsNotEnabled()
        }
        val failure = io.github.ngoroth.offlinetranslator.core.TranslationFailure.RuntimeLoad()
        compose.runOnIdle { state.value = state.value.copy(error = TranslationUiError.PREPARATION_FAILED,
            preparation = io.github.ngoroth.offlinetranslator.core.TranslationPreparationState(
                io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.FAILED, lastFailure = failure)) }
        compose.onNodeWithText(context.getString(R.string.translation_runtime_error)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TranslationTestTags.RETRY).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            state.value = TranslationUiState(modelStatus = ModelUiStatus.MISSING, provider = MozillaTranslationEngine.descriptor)
        }
        compose.onNodeWithText(context.getString(R.string.model_prepare_hint)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TranslationTestTags.PREPARE).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, prepares) }
    }

    @Test fun completedPreparationMetadataDoesNotInventNewWork() {
        val state = show(TranslationUiState(input = "hello", modelStatus = ModelUiStatus.READY,
            preparation = io.github.ngoroth.offlinetranslator.core.TranslationPreparationState(
                io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.LOADING)))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for ((phase, label) in listOf(
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.LOADING to R.string.translation_loading,
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.VERIFYING to R.string.translation_verifying,
            io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase.DOWNLOADING to R.string.translation_downloading)) {
            compose.runOnIdle { state.value = state.value.copy(preparation =
                io.github.ngoroth.offlinetranslator.core.TranslationPreparationState(phase)) }
            compose.onNodeWithText(context.getString(label)).assertDoesNotExist()
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertDoesNotExist()
            compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsEnabled()
        }
        compose.runOnIdle { state.value = state.value.copy(isTranslating = true) }
        compose.onNodeWithTag(TranslationTestTags.PROGRESS).assertExists()
        compose.onNodeWithText(context.getString(R.string.status_translating)).assertIsDisplayed()
        compose.onNodeWithTag(TranslationPreparationTestTags.PROGRESS).assertDoesNotExist()
    }

    @Test fun downloadingAllowsEditingButTranslationBlocksIt() {
        val state = show(TranslationUiState(modelStatus = ModelUiStatus.DOWNLOADING))
        assertPreparationRange(null)
        val input = compose.onNodeWithTag(TranslationTestTags.INPUT).assertIsEnabled()
        input.performScrollTo().performTextReplacement("new text")
        input.assertTextContains("new text")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertDoesNotExist()

        compose.runOnIdle {
            state.value = TranslationUiState(
                input = "hello",
                modelStatus = ModelUiStatus.READY,
                isTranslating = true,
            )
        }
        input.assertIsNotEnabled()
        compose.onNodeWithTag(TranslationTestTags.PROGRESS).assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate))
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsNotEnabled()
    }

    @Test fun downloadProgressRequiresBothCountsAndNeverSkipsVerificationOrLoading() {
        val state = show(TranslationUiState(input = "hello", modelStatus = ModelUiStatus.CHECKING, isPreparing = true))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (percent in listOf(0, 1, 50, 58, 99, 100)) {
            compose.runOnIdle { state.value = state.value.copy(preparation = TranslationPreparationState(
                TranslationPreparationPhase.DOWNLOADING, downloadedBytes = percent.toLong(), totalBytes = 100)) }
            assertPreparationRange(percent / 100f)
            compose.onNodeWithTag(TranslationPreparationTestTags.PROGRESS)
                .assertContentDescriptionEquals(context.getString(R.string.translation_downloading))
            compose.onNodeWithText(context.getString(R.string.preparation_download_percent, percent))
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsNotEnabled()
            compose.onNodeWithTag(TranslationTestTags.PREPARE).assertDoesNotExist()
        }
        for ((downloaded, total) in listOf(null to 100L, 25L to null, null to null)) {
            compose.runOnIdle { state.value = state.value.copy(preparation = TranslationPreparationState(
                TranslationPreparationPhase.DOWNLOADING, downloadedBytes = downloaded, totalBytes = total)) }
            assertPreparationRange(null)
            assertNoVisiblePercentageOrBytes()
        }
        for (phase in listOf(TranslationPreparationPhase.VERIFYING, TranslationPreparationPhase.LOADING)) {
            compose.runOnIdle { state.value = state.value.copy(preparation =
                TranslationPreparationState(phase, downloadedBytes = 100, totalBytes = 100)) }
            assertPreparationRange(null)
            assertNoVisiblePercentageOrBytes()
            compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsNotEnabled()
        }
        compose.runOnIdle { state.value = state.value.copy(
            modelStatus = ModelUiStatus.READY, isPreparing = false,
            preparation = TranslationPreparationState(TranslationPreparationPhase.READY)) }
        compose.onNodeWithTag(TranslationPreparationTestTags.PROGRESS).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsEnabled()
    }

    @Test fun portraitFontTwoDownloadAndRetryRemainReachable() {
        checkDownloadRecoveryLayout(wide = false)
    }

    @Test fun shortWideFontTwoDownloadAndRetryRemainReachable() {
        checkDownloadRecoveryLayout(wide = true)
    }

    private fun checkDownloadRecoveryLayout(wide: Boolean) {
        val state = mutableStateOf(TranslationUiState(input = "hello", modelStatus = ModelUiStatus.DOWNLOADING,
            isPreparing = true, preparation = TranslationPreparationState(
                TranslationPreparationPhase.DOWNLOADING, downloadedBytes = 50, totalBytes = 100)))
        var retries = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) { MaterialTheme {
                Box(Modifier.width(if (wide) 600.dp else 320.dp).height(if (wide) 260.dp else 480.dp)) {
                    TranslationScreen(state.value, {}, {}, {}, {}, {
                        retries++
                        state.value = state.value.copy(isPreparing = true, preparation =
                            TranslationPreparationState(TranslationPreparationPhase.DOWNLOADING))
                    }, homeControls = {}, provider = TencentTranslationEngine.descriptor)
                }
            } }
        }
        assertPreparationRange(0.5f)
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(isPreparing = false, preparation =
            TranslationPreparationState(TranslationPreparationPhase.FAILED, lastFailure = TranslationFailure.Storage())) }
        compose.onNodeWithTag(TranslationPreparationTestTags.PROGRESS).assertDoesNotExist()
        val retry = compose.onNodeWithTag(TranslationTestTags.RETRY).assertIsDisplayed().assertIsEnabled()
            .assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        val attribution = compose.onNodeWithText(TencentTranslationEngine.descriptor.attribution)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Retry and attribution must not overlap", retry.bottom <= attribution.top + 1f)
        compose.onNodeWithTag(TranslationTestTags.RETRY).performClick()
        compose.runOnIdle { assertEquals(1, retries) }
        compose.onNodeWithTag(TranslationTestTags.RETRY).assertDoesNotExist()
        assertPreparationRange(null)
        compose.onNodeWithTag(TranslationTestTags.PREPARE).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertDoesNotExist()
    }

    private fun assertPreparationRange(progress: Float?) {
        compose.onNodeWithTag(TranslationPreparationTestTags.PROGRESS).performScrollTo().assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
                progress?.let { ProgressBarRangeInfo(it, 0f..1f) } ?: ProgressBarRangeInfo.Indeterminate))
    }

    private fun assertNoVisiblePercentageOrBytes() {
        compose.onNode(SemanticsMatcher("percentage or byte counter") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any {
                Regex("\\d+\\s*%|\\d+\\s*/\\s*\\d+").containsMatchIn(it.text)
            } == true
        }).assertDoesNotExist()
    }

    @Test fun readyResultIsVisibleAndTranslateEnabled() {
        show(
            TranslationUiState(
                direction = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN),
                input = "hello",
                result = "привет",
                modelStatus = ModelUiStatus.READY,
            ),
        )
        compose.onNodeWithText("привет").assertExists()
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsEnabled()
    }

    @Test fun englishInputValidationKeepsAcceptedTextAndResultWithoutRetry() {
        checkLocalizedInputValidation("en", compact = false)
    }

    @Test fun russianInputValidationRemainsReachableAtCompactLargeFont() {
        checkLocalizedInputValidation("ru", compact = true)
    }

    private fun checkLocalizedInputValidation(language: String, compact: Boolean) {
        val state = mutableStateOf(TranslationUiState(
            input = "Accepted text", result = "Accepted result",
            modelStatus = ModelUiStatus.READY, inputTooLong = true,
        ))
        var message = ""
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                setLocales(LocaleList(Locale.forLanguageTag(language)))
                if (compact) { screenHeightDp = 260; fontScale = 2f }
            }
            val context = LocalContext.current.createConfigurationContext(config)
            val density = LocalDensity.current
            message = context.getString(R.string.error_input_too_long, TranslationEngine.MAX_INPUT_CHARACTERS)
            CompositionLocalProvider(
                LocalConfiguration provides config, LocalContext provides context,
                LocalResources provides context.resources,
                LocalDensity provides Density(density.density, config.fontScale),
            ) {
                MaterialTheme {
                    Box(if (compact) Modifier.fillMaxWidth().height(260.dp) else Modifier.fillMaxWidth()) {
                        TranslationScreen(
                            state.value,
                            { state.value = state.value.copy(input = it, inputTooLong = false, result = "") },
                            {}, {}, {}, {}, homeControls = {}, provider = TencentTranslationEngine.descriptor,
                        )
                    }
                }
            }
        }
        val action = compose.onNodeWithTag(TranslationTestTags.TRANSLATE)
            .assertIsDisplayed().assertIsEnabled()
        val actionBefore = action.fetchSemanticsNode().boundsInRoot
        val attributionBefore = assertAttributionAboveAction()
        val field = compose.onNodeWithTag(TranslationTestTags.INPUT)
        field.performScrollTo().assertTextContains("Accepted text")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        compose.onNodeWithText(message).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TranslationTestTags.RESULT_TEXT).performScrollTo().assertTextEquals("Accepted result")
        compose.onNodeWithTag(TranslationTestTags.RETRY).assertDoesNotExist()
        assertSameBounds("Validation must not move Translate", actionBefore, action.fetchSemanticsNode().boundsInRoot)
        assertSameBounds("Validation must not move attribution", attributionBefore, assertAttributionAboveAction())
        field.performScrollTo().performTextReplacement("Corrected text")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        field.assertTextContains("Corrected text")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        compose.onNodeWithText(message).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.RETRY).assertDoesNotExist()
        action.assertIsEnabled()
    }

    @Test fun allRecoverableErrorsOfferRetry() {
        val state = show(
            TranslationUiState(modelStatus = ModelUiStatus.MISSING, error = TranslationUiError.WIFI_REQUIRED),
        )
        TranslationUiError.entries.forEachIndexed { index, error ->
            if (index > 0) compose.runOnIdle {
                state.value = TranslationUiState(modelStatus = ModelUiStatus.MISSING, error = error)
            }
            compose.onNodeWithTag(TranslationTestTags.RETRY).assertIsEnabled()
        }
    }

    @Test fun swapPreservesInputAndClearsStaleResult() {
        val state = mutableStateOf(
            TranslationUiState(
                direction = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH),
                input = "привет",
                result = "hello",
                modelStatus = ModelUiStatus.READY,
            ),
        )
        compose.setContent {
            MaterialTheme {
                TranslationScreen(
                    state = state.value,
                    onInputChanged = {},
                    onPairSelected = { selected ->
                        state.value = state.value.copy(
                            direction = selected,
                            result = "",
                            error = null,
                        )
                    },
                    onPrepare = {},
                    onTranslate = {},
                    onRetry = {},
                    homeControls = {},
                )
            }
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithTag(TranslationTestTags.INPUT).assertContentDescriptionEquals(
            "${context.getString(R.string.language_source)}: Russian",
        )
        compose.onNodeWithTag(TranslationTestTags.OUTPUT).assertContentDescriptionEquals(
            "${context.getString(R.string.language_target)}: English",
        )
        compose.onNodeWithText("hello").assertExists()

        compose.onNodeWithTag(TranslationTestTags.SWAP).performClick()

        compose.runOnIdle {
            assertEquals(LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN), state.value.direction)
        }
        compose.onNodeWithTag(TranslationTestTags.LANGUAGE_FIRST).assertTextContains("English")
        compose.onNodeWithTag(TranslationTestTags.LANGUAGE_SECOND).assertTextContains("Russian")
        compose.onNodeWithTag(TranslationTestTags.INPUT).assertTextContains("привет")
            .assertContentDescriptionEquals("${context.getString(R.string.language_source)}: English")
        compose.onNodeWithTag(TranslationTestTags.OUTPUT).assertContentDescriptionEquals(
            "${context.getString(R.string.language_target)}: Russian",
        )
        compose.onNodeWithText("hello").assertDoesNotExist()
    }

    @Test fun helpTermsOpenProviderDestinationAndReturnWithoutLosingInputOrResult() {
        val state = mutableStateOf(TranslationUiState(
            input = "hello", result = "привет", modelStatus = ModelUiStatus.READY,
        ))
        val openedUris = mutableListOf<String>()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            MaterialTheme {
                TranslationScreen(
                    state = state.value,
                    onInputChanged = { state.value = state.value.copy(input = it) },
                    onPairSelected = {},
                    onPrepare = {},
                    onTranslate = {},
                    onRetry = {},
                    homeControls = {},
                    onOpenUri = openedUris::add,
                    provider = TencentTranslationEngine.descriptor,
                )
            }
        }

        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().performTextReplacement("hello again")
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo().assertHeightIsAtLeast(48.dp))
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertDoesNotExist()
        compose.runOnIdle { assertTrue(openedUris.isEmpty()) }
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().assertHeightIsAtLeast(48.dp))
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertIsDisplayed()
        compose.onNode(hasText(TencentTranslationEngine.descriptor.attribution) and
            hasAnyAncestor(hasTestTag(TranslatorHelpTestTags.TERMS_DIALOG)))
            .performScrollTo().assertIsDisplayed()
        clickVisible(compose.onNode(hasText(context.getString(R.string.provider_terms)) and
            hasAnyAncestor(hasTestTag(TranslatorHelpTestTags.TERMS_DIALOG)))
            .performScrollTo().assertHeightIsAtLeast(48.dp))
        compose.runOnIdle {
            assertEquals(
                listOf(TencentTranslationEngine.descriptor.termsUrl),
                openedUris,
            )
        }
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_BACK).assertHeightIsAtLeast(48.dp))
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo())
        pressSystemBack(compose, TranslatorHelpTestTags.TERMS_DIALOG)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag(TranslatorHelpTestTags.DIALOG).fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1 &&
                compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).isDisplayed()
        }
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        pressSystemBack(compose, TranslatorHelpTestTags.DIALOG)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag(TranslatorHelpTestTags.DIALOG).fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertTextContains("hello again")
        compose.onNodeWithText("привет").performScrollTo().assertIsDisplayed()
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo())
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE).assertHeightIsAtLeast(48.dp))
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertTextContains("hello again")
        compose.onNodeWithText("привет").performScrollTo().assertIsDisplayed()
    }


    @Test fun shortLargeFontGermanPairKeepsControlsReachableAndInvalidPairBlocksInference() {
        val state = mutableStateOf(TranslationUiState(direction = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.GERMAN),
            input = "Meet at five", modelStatus = ModelUiStatus.READY))
        var swaps = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                MaterialTheme {
                    Box(Modifier.fillMaxWidth().height(260.dp)) {
                        TranslationScreen(state.value, {}, { swaps++ }, {}, {}, {},
                            homeControls = {}, provider = TencentTranslationEngine.descriptor)
                    }
                }
            }
        }
        compose.onNodeWithTag(TranslationTestTags.SWAP).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsDisplayed().assertIsEnabled()
        assertAttributionAboveAction()
        compose.runOnIdle {
            assertEquals(1, swaps)
            state.value = state.value.copy(configurationProblem = ConfigurationProblem.UNSUPPORTED_PAIR)
        }
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsNotEnabled()
    }

    @Test fun compactLargeFontViewportKeepsEditorActionAndHelpReachable() {
        val state = mutableStateOf(TranslationUiState(
            direction = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH),
            input = "Исходный текст", result = "Translated text", modelStatus = ModelUiStatus.READY,
        ))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            val density = LocalDensity.current
            val ime = WindowInsets.ime
            val navigation = WindowInsets.navigationBars
            val imeOcclusion = with(density) {
                (ime.getBottom(this) - navigation.getBottom(this)).coerceAtLeast(0).toDp()
            }
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                MaterialTheme {
                    Box(Modifier.fillMaxWidth().height(260.dp + imeOcclusion)) {
                        TranslatorHomeLayout(
                            mode = io.github.ngoroth.offlinetranslator.HomeMode.Text,
                            onModeChanged = {},
                            listeningContent = {},
                            onOpenSettings = {},
                            conversationContent = { _ -> },
                            textContent = { homeControls ->
                                TranslationScreen(
                                    state.value, { state.value = state.value.copy(input = it) }, {}, {}, {}, {},
                                    homeControls = homeControls,
                                    provider = TencentTranslationEngine.descriptor,
                                )
                            },
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("settings_button").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertIsDisplayed()
            .performTextReplacement("Новый текст")
        compose.onNodeWithTag(TranslationTestTags.INPUT).assertTextContains("Новый текст")
        val action = compose.onNodeWithTag(TranslationTestTags.TRANSLATE)
            .assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        val before = action.fetchSemanticsNode().boundsInRoot
        val attributionBefore = assertAttributionAboveAction()
        assertTrue("The visible action must retain a 48dp hit area",
            before.height >= 48f * context.resources.displayMetrics.density)
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo().assertHeightIsAtLeast(48.dp))
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().assertHeightIsAtLeast(48.dp))
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertIsDisplayed()
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_BACK).assertHeightIsAtLeast(48.dp))
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE).assertHeightIsAtLeast(48.dp))
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertTextContains("Новый текст")
        compose.onNodeWithText("Translated text").performScrollTo().assertIsDisplayed()
        val after = action.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertSameBounds("Scrolling must not move the primary action", before, after)
        assertSameBounds("Scrolling must not move attribution", attributionBefore, assertAttributionAboveAction())
    }

    private fun clickVisible(node: SemanticsNodeInteraction) {
        node.assertIsEnabled().assertIsDisplayed().performTouchInput { click() }
    }

    @Test fun absentProviderKeepsHelpAvailableWithoutTerms() {
        compose.setContent { MaterialTheme {
            TranslationScreen(
                TranslationUiState(input = "hello", result = "привет", modelStatus = ModelUiStatus.READY),
                {}, {}, {}, {}, {}, homeControls = {}, provider = null,
            )
        } }
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo().assertHeightIsAtLeast(48.dp))
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertDoesNotExist()
        clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE))
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertTextContains("hello")
        compose.onNodeWithText("привет").performScrollTo().assertIsDisplayed()
    }


    @Test fun providerMetadataChangesPreserveInputAndResult() {
        val provider = mutableStateOf<TranslationProviderDescriptor?>(null)
        val state = TranslationUiState(input = "Keep this request", result = "Keep this result",
            modelStatus = ModelUiStatus.READY)
        compose.setContent { MaterialTheme {
            TranslationScreen(state, {}, {}, {}, {}, {}, homeControls = {}, provider = provider.value)
        } }
        compose.onNodeWithText(TencentTranslationEngine.descriptor.attribution).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsEnabled()
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertTextContains("Keep this request")
        compose.onNodeWithTag(TranslationTestTags.RESULT_TEXT).performScrollTo().assertTextEquals("Keep this result")
        compose.runOnIdle {
            provider.value = TencentTranslationEngine.descriptor
        }
        compose.onNodeWithText(TencentTranslationEngine.descriptor.attribution).assertIsDisplayed()
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsEnabled()
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertTextContains("Keep this request")
        compose.onNodeWithTag(TranslationTestTags.RESULT_TEXT).performScrollTo().assertTextEquals("Keep this result")
        compose.runOnIdle {
            provider.value = TencentTranslationEngine.descriptor.copy(attribution = " \n", termsUrl = "\t")
        }
        compose.onNodeWithText(" \n").assertDoesNotExist()
        compose.onNodeWithText(TencentTranslationEngine.descriptor.attribution).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsEnabled()
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertTextContains("Keep this request")
        compose.onNodeWithTag(TranslationTestTags.RESULT_TEXT).performScrollTo().assertTextEquals("Keep this result")
    }

    @Test fun realImeKeepsTranslateFixedWhileLongEditorAndResultScroll() {
        val original = "A long editable request with enough lines to scroll.\n".repeat(30)
        val translated = "Длинный перевод остаётся доступным при открытой клавиатуре.\n".repeat(30)
        val state = mutableStateOf(TranslationUiState(input = original, result = translated, modelStatus = ModelUiStatus.READY))
        var keyboard: SoftwareKeyboardController? = null
        var imeBottom = 0
        lateinit var view: android.view.View
        compose.setContent { MaterialTheme {
            val density = LocalDensity.current
            keyboard = LocalSoftwareKeyboardController.current
            imeBottom = WindowInsets.ime.getBottom(density)
            view = LocalView.current
            TranslationScreen(state.value, { state.value = state.value.copy(input = it) }, {}, {}, {}, {},
                homeControls = {}, provider = TencentTranslationEngine.descriptor)
        } }
        try {
            compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().performClick()
            compose.runOnIdle { keyboard?.show() }
            compose.waitUntil(10_000) { imeBottom > 0 }
            val action = compose.onNodeWithTag(TranslationTestTags.TRANSLATE)
                .assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
            val before = action.fetchSemanticsNode().boundsInRoot
            val attributionBefore = assertAttributionAboveAction()
            compose.runOnIdle {
                val visible = android.graphics.Rect()
                val location = IntArray(2)
                view.getWindowVisibleDisplayFrame(visible)
                view.getLocationOnScreen(location)
                assertTrue("Translate must be above the actual keyboard", location[1] + before.bottom <= visible.bottom + 1f)
                assertTrue("Attribution must be above the actual keyboard", location[1] + attributionBefore.bottom <= visible.bottom + 1f)
            }
            compose.onNodeWithText(translated).performScrollTo().assertIsDisplayed()
            val after = action.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertSameBounds("Scrolling result must not move the action", before, after)
            assertSameBounds("Scrolling result must not move attribution", attributionBefore, assertAttributionAboveAction())
            compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertTextContains(original)
            clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo())
            compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
            compose.waitUntil(10_000) { imeBottom == 0 }
            clickVisible(compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo())
            compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertIsDisplayed()
            pressSystemBack(compose, TranslatorHelpTestTags.TERMS_DIALOG)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag(TranslatorHelpTestTags.TERMS_DIALOG)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty() &&
                    compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).isDisplayed()
            }
            pressSystemBack(compose, TranslatorHelpTestTags.DIALOG)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag(TranslatorHelpTestTags.DIALOG)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
            }
            compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().assertTextContains(original)
            compose.onNodeWithText(translated).performScrollTo().assertIsDisplayed()
        } finally {
            androidx.test.espresso.Espresso.closeSoftKeyboard()
        }
    }

    private fun assertAttributionAboveAction(): Rect {
        val attribution = TencentTranslationEngine.descriptor.attribution
        compose.onAllNodesWithText(attribution).assertCountEquals(1)
        val bounds = compose.onNodeWithText(attribution).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val action = compose.onNodeWithTag(TranslationTestTags.TRANSLATE).assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Attribution must be above Translate", bounds.bottom <= action.top + 1f)
        compose.onNode(hasTestTag(TranslationTestTags.OUTPUT) and hasAnyDescendant(hasText(attribution)))
            .assertDoesNotExist()
        return bounds
    }

    private fun assertSameBounds(message: String, expected: Rect, actual: Rect) {
        assertEquals("$message (left)", expected.left, actual.left, 1f)
        assertEquals("$message (top)", expected.top, actual.top, 1f)
        assertEquals("$message (right)", expected.right, actual.right, 1f)
        assertEquals("$message (bottom)", expected.bottom, actual.bottom, 1f)
    }

    private fun show(state: TranslationUiState): MutableState<TranslationUiState> {
        val current = mutableStateOf(state)
        compose.setContent {
            MaterialTheme {
                TranslationScreen(current.value, { current.value = current.value.copy(input = it) }, {}, {}, {}, {}, homeControls = {}, provider = TencentTranslationEngine.descriptor)
            }
        }
        return current
    }
}
