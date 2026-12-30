package io.github.ngoroth.offlinetranslator.ui

import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.R
import org.junit.Assert.assertEquals
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.ngoroth.offlinetranslator.conversation.ConversationPreparation
import io.github.ngoroth.offlinetranslator.conversation.ConversationScreen
import io.github.ngoroth.offlinetranslator.conversation.ConversationTestTags
import io.github.ngoroth.offlinetranslator.core.ConversationState
import io.github.ngoroth.offlinetranslator.core.TranslationProviderDescriptor
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationEngine
import io.github.ngoroth.offlinetranslator.translation.ModelUiStatus
import io.github.ngoroth.offlinetranslator.translation.TranslationScreen
import io.github.ngoroth.offlinetranslator.translation.TranslationTestTags
import io.github.ngoroth.offlinetranslator.translation.TranslationUiState
import java.util.Locale
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TranslatorHelpTest {
    @get:Rule val compose = createComposeRule()

    private data class LayoutCase(val conversation: Boolean, val locale: String, val fontScale: Float)

    @Test fun helpIsBelowAllLanguageControlsAndRightAlignedInBothModesLocalesAndFontScales() {
        val cases = listOf(false, true).flatMap { conversation ->
            listOf("en", "ru").flatMap { locale ->
                listOf(1f, 2f).map { LayoutCase(conversation, locale, it) }
            }
        }
        val selected = mutableStateOf(cases.first())
        var pixelsPerDp = 1f
        compose.setContent {
            val fixture = selected.value
            val config = Configuration(LocalConfiguration.current).apply {
                fontScale = fixture.fontScale
                setLocales(LocaleList(Locale.forLanguageTag(fixture.locale)))
            }
            val context = LocalContext.current.createConfigurationContext(config)
            val density = LocalDensity.current
            pixelsPerDp = density.density
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalContext provides context,
                LocalResources provides context.resources,
                LocalDensity provides Density(density.density, fixture.fontScale),
            ) {
                MaterialTheme {
                    Box(Modifier.width(420.dp).height(700.dp)) {
                        if (fixture.conversation) {
                            ConversationScreen(ConversationState(), emptyList(), emptyList(), ConversationPreparation.IDLE,
                                true, false, {}, {}, provider = TencentTranslationEngine.descriptor)
                        } else {
                            TranslationScreen(TranslationUiState(modelStatus = ModelUiStatus.READY),
                                {}, {}, {}, {}, {}, homeControls = {}, provider = TencentTranslationEngine.descriptor)
                        }
                    }
                }
            }
        }
        for (fixture in cases) {
            compose.runOnIdle { selected.value = fixture }
            val tags = if (fixture.conversation) listOf(ConversationTestTags.LANGUAGE_FIRST,
                ConversationTestTags.LANGUAGE_SECOND, ConversationTestTags.LANGUAGE_SWAP)
            else listOf(TranslationTestTags.LANGUAGE_FIRST, TranslationTestTags.LANGUAGE_SECOND, TranslationTestTags.SWAP)
            val controls = tags.map { compose.onNodeWithTag(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
            val help = compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
            assertTrue("Help must follow the entire language area: $fixture", help.top >= controls.maxOf { it.bottom })
            assertTrue("Help must share the language area's right edge: $fixture",
                abs(help.right - controls.maxOf { it.right }) <= pixelsPerDp)
        }
    }


    @Test fun privacyAndLicensesOpenOfflineEvenWithoutProvider() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val opened = mutableListOf<String>()
        val locale = mutableStateOf("en")
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                setLocales(LocaleList(Locale.forLanguageTag(locale.value)))
            }
            val localized = context.createConfigurationContext(config)
            CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides config,
                LocalResources provides localized.resources) {
                MaterialTheme { TranslatorHelp(false, null, { opened.add(it) }) }
            }
        }
        fun label(id: Int) = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(locale.value))
        }).getString(id)
        fun expectText(text: String) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(text, substring = true).assertIsDisplayed()
        }
        fun close() = compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE).performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performClick()
        for ((language, heading) in listOf("en" to "Privacy Policy", "ru" to "Политика конфиденциальности")) {
            compose.runOnIdle { locale.value = language }
            compose.onNodeWithText(label(R.string.help_privacy_policy)).performScrollTo().performClick()
            expectText("$heading — Offline Translator")
            close()
        }
        compose.onNodeWithText(label(R.string.help_licenses)).performScrollTo().performClick()
        expectText("Third-party notices")
        compose.onNodeWithText("Third-party notices").performClick()
        expectText("Original project materials")
        compose.onNodeWithText("Original project materials", substring = true).performFirstLinkClick()
        expectText("Apache License")
        close()
        expectText("Original project materials")
        close()
        for ((file, content) in listOf(
            "commons-codec-NOTICE.txt" to "Apache Commons Codec",
            "commons-compress-NOTICE.txt" to "Apache Commons Compress",
            "commons-io-NOTICE.txt" to "Apache Commons IO",
            "commons-lang3-NOTICE.txt" to "Apache Commons Lang",
            "Rust-Unicode-3.0.txt" to "UNICODE LICENSE V3",
            "Mozilla / CLI__LICENSE" to "University of Cincinnati",
            "Tencent / LICENSE" to "The ggml authors",
            "Tencent / vendor/hash/sha256/LICENSE" to "Igor Pavlov",
        )) {
            compose.onNodeWithTag(TranslatorHelpTestTags.LICENSE_LIST).performScrollToNode(hasText(file))
            compose.onNodeWithText(file).performClick()
            expectText(content)
            close()
        }
        close()
        assertTrue(opened.isEmpty())
        compose.onNodeWithText(label(R.string.help_report_issue)).performScrollTo().assertIsDisplayed().performClick()
        val project = "https://github.com/Ngoroth/offline-translator-android"
        assertEquals(listOf("$project/issues/new"), opened)
        compose.onNodeWithText(label(R.string.help_source_code)).performScrollTo().performClick()
        assertEquals(listOf("$project/issues/new", project), opened)
    }

    @Test fun helpRemainsOpenWhenProviderArrivesAndLosesLegalBranchWhenProviderDisappears() {
        val provider = mutableStateOf<TranslationProviderDescriptor?>(null)
        compose.setContent { MaterialTheme { TranslatorHelp(conversation = false, provider = provider.value) } }
        compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).assertDoesNotExist()
        compose.runOnIdle { provider.value = TencentTranslationEngine.descriptor }
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertIsDisplayed()
        compose.runOnIdle { provider.value = null }
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE).performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).assertIsDisplayed()
    }

    @Test fun tencentPreparationHelpRemainsWhenActiveTermsAreUnknownOrInvalidated() {
        val offered = TencentTranslationEngine.descriptor
        val active = mutableStateOf<TranslationProviderDescriptor?>(null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { MaterialTheme {
            TranslatorHelp(conversation = false, provider = offered, activeProvider = active.value)
        } }
        compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performClick()
        val guidance = compose.onNodeWithText(context.getString(R.string.tencent_model_explanation))
        guidance.performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).assertDoesNotExist()
        compose.runOnIdle { active.value = offered }
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertIsDisplayed()
        compose.runOnIdle { active.value = null }
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).assertDoesNotExist()
        guidance.performScrollTo().assertIsDisplayed()
    }
    @Test fun mozillaHelpAndTermsUseOnlyItsOwnModelExplanationAttributionAndDestination() {
        val other = MozillaTranslationEngine.descriptor
        val provider = mutableStateOf(other)
        val opened = mutableListOf<String>()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { MaterialTheme {
            TranslatorHelp(conversation = true, provider = provider.value, onOpenUri = opened::add)
        } }
        compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performClick()
        compose.onNodeWithText(context.getString(R.string.mozilla_model_explanation)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.tencent_model_explanation)).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().performClick()
        compose.onNodeWithText(other.attribution).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.provider_terms)).performScrollTo().performClick()
        compose.onNodeWithText(TencentTranslationEngine.descriptor.attribution).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(other.termsUrl), opened) }
        compose.runOnIdle { provider.value = other.copy(attribution = " \n") }
        compose.onNodeWithText(other.attribution).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.provider_terms)).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { provider.value = other.copy(termsUrl = "\t") }
        compose.onNodeWithText(other.attribution).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.provider_terms)).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_BACK).performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().assertIsDisplayed()
    }

    @Test fun blankProviderMetadataKeepsHelpAvailableWithoutLegalActions() {
        val provider = TencentTranslationEngine.descriptor.copy(attribution = " \n", termsUrl = "\t")
        compose.setContent { MaterialTheme { TranslatorHelp(conversation = false, provider = provider) } }
        compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertIsDisplayed()
        compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).assertDoesNotExist()
        compose.onNodeWithTag(TranslatorHelpTestTags.CLOSE).performClick()
        compose.onNodeWithTag(TranslatorHelpTestTags.DIALOG).assertDoesNotExist()
    }

}
