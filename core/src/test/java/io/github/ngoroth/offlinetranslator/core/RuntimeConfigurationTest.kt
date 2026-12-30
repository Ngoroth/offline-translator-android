package io.github.ngoroth.offlinetranslator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RuntimeConfigurationTest {
    @Test fun silentPairBuildsRecognitionConfigurationWithoutResolvingUnsupportedVoices() {
        val settings = AppSettings(languagePair = LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.ENGLISH), speechOutputEnabled = false)
        val config = settings.conversationConfig()
        assertEquals(settings.languagePair, config.pairFor(LanguageCatalog.DUTCH))
        assertEquals(settings.languagePair.reverse(), config.pairFor(LanguageCatalog.ENGLISH))
        assertThrows(IllegalArgumentException::class.java) {
            settings.copy(ttsSpeedPercent = 126).conversationConfig()
        }
    }

    @Test fun conversationPreservesInclusiveAndOffStepValuesAndRejectsEachInvalidInput() {
        for ((silence, speed) in listOf(300 to 75, 731 to 103, 1500 to 125)) {
            val config = AppSettings(vadMinSilenceMs = silence, ttsSpeedPercent = speed).conversationConfig()
            assertEquals(silence, config.vadMinSilenceMs)
            assertEquals(speed, config.ttsSpeedPercent)
        }
        for (silence in listOf(299, 1501)) {
            assertThrows(IllegalArgumentException::class.java) {
                AppSettings(vadMinSilenceMs = silence).conversationConfig()
            }
        }
        for (speed in listOf(74, 126)) {
            assertThrows(IllegalArgumentException::class.java) {
                AppSettings(ttsSpeedPercent = speed).conversationConfig()
            }
        }
    }

    @Test fun canonicalLanguageIdentityAndSameLanguagePairRejection() {
        assertEquals(LanguageCatalog.GERMAN, LanguageId("DE"))
        assertEquals("en-us", LanguageId("EN-US").value)
        assertThrows(IllegalArgumentException::class.java) { LanguageId("../en") }
        assertThrows(IllegalArgumentException::class.java) { LanguagePair(LanguageId("en"), LanguageId("EN")) }
    }

    @Test fun supportedExecutionDoesNotClaimVerifiedDirectness() {
        TranslationCapability.Direct.requireSupported()
        TranslationCapability.Pivot(LanguageCatalog.ENGLISH).requireSupported()
        TranslationCapability.Unknown.requireSupported()
        val error = assertThrows(InvalidConfigurationException::class.java) {
            TranslationCapability.Unsupported.requireSupported()
        }
        assertEquals(ConfigurationProblem.UNSUPPORTED_PAIR, error.problem)
    }

    @Test fun snapshotOwnsCollectionsAndRoutesIdentifiedSourceWithoutDefaulting() {
        val settings = AppSettings()
        val languages = listOf(settings.languagePair.source, settings.languagePair.target).toMutableList()
        val snapshot = ConversationSessionConfig(
            languages = languages,
            engineId = "tencent",
            vadModelId = settings.vadModelId,
            vadMinSilenceMs = 900,
            ttsSpeedPercent = 110,
        )
        languages.clear()
        assertEquals(2, snapshot.languages.size)
        assertEquals(LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN), snapshot.pairFor(LanguageCatalog.ENGLISH))
        assertThrows(UnsupportedSpeechLanguageException::class.java) { snapshot.pairFor(LanguageCatalog.GERMAN) }
    }

    @Test fun systemOutputDoesNotRequireCuratedVoices() {
        val settings = AppSettings(
            languagePair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.GERMAN),
        )
        val system = settings.conversationConfig()
        assertEquals(listOf(LanguageCatalog.ENGLISH, LanguageCatalog.GERMAN), system.languages)
    }

    @Test fun sharedPairKeepsRecognitionAndOutputSelectionsIndependent() {
        val settings = AppSettings(languagePair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN))
        assertEquals(settings.languagePair, settings.textConfig().pair)
        val system = settings.conversationConfig()
        assertEquals(listOf(settings.languagePair.source, settings.languagePair.target), system.languages)

    }

    @Test fun routesEitherParticipantIndependentlyOfSpeechOutput() {
        val settings = AppSettings(
            languagePair = LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.RUSSIAN),
        )
        val config = settings.conversationConfig()
        assertEquals(settings.languagePair, config.pairFor(LanguageCatalog.DUTCH))
        assertEquals(settings.languagePair.reverse(), config.pairFor(LanguageCatalog.RUSSIAN))
        assertThrows(UnsupportedSpeechLanguageException::class.java) { config.pairFor(LanguageCatalog.ENGLISH) }
    }

    @Test fun unknownSelectionsRemainPersistableButInvalidNumericSnapshotCannotRun() {
        val settings = AppSettings(vadModelId = "removed-model", vadMinSilenceMs = 12345)
        assertEquals("removed-model", settings.vadModelId)
        assertNotEquals(AppSettings(), settings)
        assertThrows(IllegalArgumentException::class.java) { settings.conversationConfig() }
    }
}
