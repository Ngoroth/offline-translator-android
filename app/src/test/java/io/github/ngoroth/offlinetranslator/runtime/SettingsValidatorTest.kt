package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import io.github.ngoroth.offlinetranslator.sherpa.SherpaSpeechModelCatalog
import io.github.ngoroth.offlinetranslator.sherpa.WhisperConversationRecognitionEngine
import org.json.JSONObject
import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsrSpeechModelCatalog
import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsr
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelCatalog
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SettingsValidatorTest {
    @Test fun listeningRejectsInvalidRollingInputsBeforeCaptureOrTranslation() {
        val pair = AppSettings().languagePair.reverse()
        val settings = AppSettings(listeningLanguagePair = pair)
        fun rolling(direction: LanguagePair, model: String) = ListeningCaptureRequest.Rolling(direction, model, null) { _, _ ->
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

    @Test fun metadataChecksOnlyRequestedDirectionsAndOutputNeverQueriesTranslation() {
        val calls = mutableListOf<LanguagePair>()
        val forward = AppSettings().languagePair
        val registry = TranslationEngineRegistry(listOf(TranslationEngineRegistry.Registration(
            TencentTranslationEngine.descriptor, { pair ->
                calls += pair
                if (pair == forward) TranslationCapability.Direct else TranslationCapability.Unsupported
            }, create = { error("Metadata constructed an engine") },
        )))
        val validation = SettingsValidator(combinedCatalog(catalogDocument()),
            setOf("tencent"), registry::capability)
        val muted = AppSettings(speechOutputEnabled = false)
        assertTrue(validation.textProblems(muted).isEmpty())
        assertEquals(listOf(forward), calls)
        calls.clear()
        assertTrue(validation.listeningProblems(muted.copy(listeningLanguagePair = forward), rolling = true).isEmpty())
        assertEquals(listOf(forward), calls)
        calls.clear()
        assertEquals(listOf(ConfigurationProblem.UNSUPPORTED_PAIR), validation.conversationProblems(muted))
        assertEquals(listOf(forward, forward.reverse()), calls)
        calls.clear()
        assertNull(validation.speechOutputProblem(muted))
        assertEquals(ConfigurationProblem.UNSUPPORTED_VOICE, validation.speechOutputProblem(muted.copy(
            languagePair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.GERMAN),
            speechOutputBackend = SpeechOutputBackend.PIPER)))
        assertTrue(calls.isEmpty())
    }

    @Test fun combinedFailuresPreserveOrderAndDoNotRepeatReverseProblems() {
        val missing = AppSettings(languagePair = LanguagePair(LanguageId("zz"), LanguageCatalog.ENGLISH),
            translationEngineId = "unknown", vadModelId = "absent", vadMinSilenceMs = 299, ttsSpeedPercent = 126,
            speechOutputBackend = SpeechOutputBackend.PIPER)
        val validation = validator { error("Unknown engine cannot be queried") }
        assertEquals(listOf(ConfigurationProblem.UNKNOWN_LANGUAGE, ConfigurationProblem.UNKNOWN_ENGINE,
            ConfigurationProblem.UNKNOWN_MODEL, ConfigurationProblem.INCOMPATIBLE_MODEL,
            ConfigurationProblem.INVALID_SILENCE, ConfigurationProblem.INVALID_SPEED,
            ConfigurationProblem.UNSUPPORTED_VOICE), validation.conversationProblems(missing))
        val reverseOnly = validator { if (it == missing.languagePair) TranslationCapability.Direct else TranslationCapability.Unsupported }
        assertEquals(listOf(ConfigurationProblem.UNKNOWN_LANGUAGE, ConfigurationProblem.UNKNOWN_MODEL,
            ConfigurationProblem.INCOMPATIBLE_MODEL, ConfigurationProblem.INVALID_SILENCE, ConfigurationProblem.INVALID_SPEED,
            ConfigurationProblem.UNSUPPORTED_PAIR, ConfigurationProblem.UNSUPPORTED_VOICE),
            reverseOnly.conversationProblems(missing.copy(translationEngineId = "tencent")))
    }

    @Test fun textNameAndProviderDoNotImplyEitherSystemSpeechMapping() {
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.GERMAN)
        val system = AppSettings(languagePair = pair, listeningLanguagePair = pair)
        val catalog = combinedCatalog(catalogDocument())
        val noOutput = SettingsValidator(catalog, setOf("tencent"),
            { _, direction -> TencentTranslationEngine.capability(direction) }, systemOutput = { it != pair.target })
        assertEquals(listOf(ConfigurationProblem.UNSUPPORTED_VOICE), noOutput.conversationProblems(system))
        assertTrue(noOutput.listeningProblems(system).isEmpty())
        assertFalse(pair.target in noOutput.conversationLanguageCoverage(system))
        assertTrue(pair.target in noOutput.conversationLanguageCoverage(system.copy(speechOutputEnabled = false)))
    }

    @Test fun silentListeningStillChecksBothInclusiveNumericRanges() {
        val validation = validator()
        val settings = AppSettings(speechOutputEnabled = false, listeningLanguagePair = AppSettings().languagePair.reverse())
        for (speed in listOf(74, 75, 101, 125, 126)) {
            val expected = if (speed == 74 || speed == 126) listOf(ConfigurationProblem.INVALID_SPEED) else emptyList()
            assertEquals(expected, validation.listeningProblems(settings.copy(ttsSpeedPercent = speed)))
            assertEquals(expected, validation.conversationProblems(settings.copy(ttsSpeedPercent = speed)))
        }
        for (silence in listOf(299, 300, 701, 1500, 1501)) {
            val expected = if (silence == 299 || silence == 1501) listOf(ConfigurationProblem.INVALID_SILENCE) else emptyList()
            assertEquals(expected, validation.listeningProblems(settings.copy(vadMinSilenceMs = silence)))
            assertEquals(expected, validation.problems(settings.copy(vadMinSilenceMs = silence)))
        }
    }

    @Test fun disabledPiperRemovesOnlyVoicePrerequisitesAndCoverageRestrictions() {
        val validation = validator()
        val silent = AppSettings(languagePair = LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.ENGLISH),
            translationEngineId = "tencent", speechOutputBackend = SpeechOutputBackend.PIPER, speechOutputEnabled = false)
        assertEquals(emptyList<ConfigurationProblem>(), validation.conversationProblems(silent))
        assertTrue(LanguageCatalog.DUTCH in validation.conversationLanguageCoverage(silent))
        assertTrue(ConfigurationProblem.UNSUPPORTED_VOICE in validation.conversationProblems(silent.copy(speechOutputEnabled = true)))
        assertTrue(ConfigurationProblem.UNKNOWN_MODEL in validation.conversationProblems(silent.copy(vadModelId = "missing-vad")))
        assertTrue(ConfigurationProblem.INVALID_SPEED in validation.conversationProblems(silent.copy(ttsSpeedPercent = 126)))
        assertTrue(ConfigurationProblem.INVALID_SILENCE in validation.conversationProblems(silent.copy(vadMinSilenceMs = 299)))
        val noTranslation = SettingsValidator(
            combinedCatalog(catalogDocument()), setOf("tencent"),
            { _, pair -> if (pair.source == LanguageCatalog.DUTCH) TranslationCapability.Unsupported else TranslationCapability.Direct })
        assertTrue(ConfigurationProblem.UNSUPPORTED_PAIR in noTranslation.conversationProblems(silent))
    }

    private fun catalogDocument() = JSONObject(File("../engine-sherpa/src/main/assets/speech-models.json").readText())
    private fun tinyDocument() = JSONObject(File("../engine-tinyasr/src/main/assets/tinyasr-models.json").readText())
    private fun combinedCatalog(sherpa: JSONObject, tiny: JSONObject = tinyDocument()) = SpeechModelCatalog.merge(
        SherpaSpeechModelCatalog.parse(sherpa.toString().byteInputStream()),
        TinyAsrSpeechModelCatalog.parse(tiny.toString().byteInputStream()),
    )

    @Test fun recognitionPackagesHaveUniqueLanguagesAndDedicatedFiles() {
        val catalog = TinyAsrSpeechModelCatalog.parse(tinyDocument().toString().byteInputStream())
        val supported = LanguageCatalog.entries.map { it.id }.toSet()
        val languages = catalog.models.flatMap { it.languages }
        assertEquals(supported - TinyAsr.bundledLanguages, languages.toSet())
        assertEquals(languages.size, languages.distinct().size)
        assertEquals(catalog.packages.size, catalog.models.size)
        for (model in catalog.models) {
            val file = model.requiredRefs.single()
            assertEquals(model.id, file.packageId)
            assertEquals(file.path, catalog.packageInfo(file.packageId).files.single().path)
            assertFalse('/' in file.path)
        }
    }

    private fun validator(
        document: JSONObject = catalogDocument(),
        tiny: JSONObject = tinyDocument(),
        capability: (LanguagePair) -> TranslationCapability = TencentTranslationEngine::capability,
    ) = SettingsValidator(
        combinedCatalog(document, tiny),
        setOf("tencent"),
        { _, pair -> capability(pair) },
    )

    @Test fun systemPairIsEligibleButNativeRecognitionAndOutputKeepTheirRealCoverage() {
        val settings = AppSettings(languagePair = LanguagePair(LanguageCatalog.FRENCH, LanguageCatalog.SPANISH),
            translationEngineId = "tencent")
        val validation = validator()
        assertTrue(validation.problems(settings).isEmpty())
        assertTrue(validation.textProblems(settings).isEmpty())
        assertTrue(validation.conversationProblems(settings).isEmpty())
        assertEquals(LanguageCatalog.entries.map { it.id }.toSet(), validation.conversationLanguageCoverage(settings))
        for (native in listOf(settings.copy(speechOutputBackend = SpeechOutputBackend.PIPER))) {
            assertTrue(validation.textProblems(native).isEmpty())
            assertTrue(validation.conversationProblems(native).isNotEmpty())
            assertEquals(setOf(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH), validation.conversationLanguageCoverage(native))
        }
    }

    @Test fun systemCoverageDoesNotDependOnPiperMetadataButPiperStillRequiresItsModels() {
        val document = catalogDocument()
        val models = document.getJSONArray("models")
        for (index in models.length() - 1 downTo 0) {
            if (models.getJSONObject(index).getString("role") == SpeechModelRole.TTS.name) models.remove(index)
        }
        val validation = validator(document)
        val system = AppSettings(speechOutputBackend = SpeechOutputBackend.SYSTEM_OFFLINE,
            translationEngineId = "tencent")
        assertTrue(validation.conversationProblems(system).isEmpty())
        assertEquals(LanguageCatalog.entries.map { it.id }.toSet(), validation.conversationLanguageCoverage(system))
        val piper = system.copy(speechOutputBackend = SpeechOutputBackend.PIPER)
        assertTrue(validation.problems(piper).isEmpty())
        assertTrue(validation.listeningProblems(piper.copy(listeningLanguagePair = piper.languagePair)).isEmpty())
        assertEquals(ConfigurationProblem.UNKNOWN_MODEL, validation.speechOutputProblem(piper.copy(speechOutputEnabled = false)))
        assertTrue(ConfigurationProblem.UNKNOWN_MODEL in validation.conversationProblems(piper))
    }

    @Test fun wrongModelRoleBlocksAdvancedSettingsWithoutCorruptingTextPair() {
        val settings = AppSettings(vadModelId = "asr-ru-gigaam-v1",
            translationEngineId = "tencent")
        val validation = validator()
        assertTrue(validation.textProblems(settings).isEmpty())
        assertTrue(ConfigurationProblem.INCOMPATIBLE_MODEL in validation.problems(settings))
        assertTrue(ConfigurationProblem.INCOMPATIBLE_MODEL in validation.conversationProblems(settings))
    }


    @Test fun onlyBundledLanguagesRemainWithoutDownloadedModelDefinitions() {
        val document = tinyDocument()
        val models = document.getJSONArray("models")
        for (index in models.length() - 1 downTo 0) {
            if (models.getJSONObject(index).getString("role") == "ASR") models.remove(index)
        }
        val validation = validator(tiny = document)
        val system = AppSettings(languagePair = LanguagePair(LanguageCatalog.CHINESE, LanguageCatalog.JAPANESE),
            translationEngineId = "tencent")
        assertTrue(validation.conversationProblems(system).isNotEmpty())
        assertEquals(setOf(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN), validation.conversationLanguageCoverage(system))
    }

    @Test fun tinyAsrDutchPairsUseTheCatalogAndKeepOutputIndependent() {
        val document = catalogDocument()
        val models = document.getJSONArray("models")
        for (index in models.length() - 1 downTo 0) {
            val model = models.getJSONObject(index)
            if (model.getString("role") == "ASR" &&
                !model.getString("id").startsWith("tinyasr-")) models.remove(index)
        }
        val validation = validator(document)
        for (pair in listOf(
            LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.ENGLISH),
            LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.RUSSIAN),
            LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH),
        ).flatMap { listOf(it, it.reverse()) }) {
            val settings = AppSettings(languagePair = pair,
                translationEngineId = "tencent")
            assertEquals(emptyList<ConfigurationProblem>(), validation.problems(settings))
            assertEquals(emptyList<ConfigurationProblem>(), validation.conversationProblems(settings))
        }
        val dutch = AppSettings(languagePair = LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.ENGLISH),
            translationEngineId = "tencent")
        assertEquals(LanguageCatalog.entries.map { it.id }.toSet(), validation.conversationLanguageCoverage(dutch))
        val piper = dutch.copy(speechOutputBackend = SpeechOutputBackend.PIPER)
        assertTrue(ConfigurationProblem.UNSUPPORTED_VOICE in validation.conversationProblems(piper))
        assertEquals(setOf(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH), validation.conversationLanguageCoverage(piper))
    }

    @Test fun missingOrWrongRoleTinyAsrMetadataBlocksRecognitionButNotIndependentText() {
        val settings = AppSettings(languagePair = LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.ENGLISH),
            translationEngineId = "tencent")
        for (wrongRole in listOf(false, true)) {
            val document = catalogDocument()
            val tiny = tinyDocument()
            val models = tiny.getJSONArray("models")
            for (index in models.length() - 1 downTo 0) {
                if (models.getJSONObject(index).getString("id") == "tinyasr-nl-sv-no-da-is-af") {
                    models.remove(index)
                }
            }
            if (wrongRole) {
                val models = document.getJSONArray("models")
                for (index in 0 until models.length()) {
                    val model = models.getJSONObject(index)
                    if (model.getString("id") == "tts-ru-piper-denis-medium") {
                        model.put("id", "tinyasr-nl-sv-no-da-is-af")
                    }
                }
            }
            val validation = validator(document, tiny)
            val expected = ConfigurationProblem.INCOMPATIBLE_MODEL
            assertEquals(emptyList<ConfigurationProblem>(), validation.textProblems(settings))
            assertTrue(validation.problems(settings).isEmpty())
            assertTrue(expected in validation.conversationProblems(settings))
            assertEquals(LanguageCatalog.entries.map { it.id }.toSet() - LanguageCatalog.DUTCH, validation.conversationLanguageCoverage(settings))
        }
    }

    @Test fun directedListeningRequiresOnlySourceAsrWhileConversationAndRollingRequireBoth() {
        val document = tinyDocument()
        val models = document.getJSONArray("models")
        for (index in 0 until models.length()) {
            val model = models.getJSONObject(index)
            if (model.getString("id") == "tinyasr-nl-sv-no-da-is-af") {
                val languages = model.getJSONArray("languages")
                for (language in languages.length() - 1 downTo 0) {
                    if (languages.getString(language) == LanguageCatalog.DUTCH.value) languages.put(language, "sv")
                }
            }
        }
        val validation = validator(tiny = document)
        val settings = AppSettings(languagePair = LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.ENGLISH),
            translationEngineId = "tencent")
        assertEquals(emptyList<ConfigurationProblem>(), validation.textProblems(settings))
        assertEquals(emptyList<ConfigurationProblem>(), validation.problems(settings))
        for (pair in listOf(settings.languagePair, settings.languagePair.reverse())) {
            assertTrue(ConfigurationProblem.INCOMPATIBLE_MODEL in
                validation.conversationProblems(settings.copy(languagePair = pair)))
        }
        val directed = settings.copy(listeningLanguagePair = settings.languagePair.reverse(),
            speechOutputBackend = SpeechOutputBackend.PIPER)
        assertEquals(emptyList<ConfigurationProblem>(), validation.listeningProblems(directed))
        assertEquals(listOf(ConfigurationProblem.INCOMPATIBLE_MODEL),
            validation.listeningProblems(directed.copy(listeningLanguagePair = settings.languagePair)))
        assertEquals(listOf(ConfigurationProblem.INCOMPATIBLE_MODEL), validation.listeningProblems(directed, rolling = true))
        assertTrue(LanguageCatalog.ENGLISH in validation.conversationLanguageCoverage(settings))
        assertFalse(LanguageCatalog.DUTCH in validation.conversationLanguageCoverage(settings))
    }

    @Test fun listeningChecksItsTranslationDirectionWithoutRequiringReverseTranslation() {
        val direction = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.DUTCH)
        val validation = validator { pair ->
            if (pair == direction) TranslationCapability.Direct else TranslationCapability.Unsupported
        }
        val settings = AppSettings(languagePair = direction.reverse(), listeningLanguagePair = direction)
        assertEquals(emptyList<ConfigurationProblem>(), validation.listeningProblems(settings))
        assertEquals(listOf(ConfigurationProblem.UNSUPPORTED_PAIR),
            validation.listeningProblems(settings.copy(listeningLanguagePair = direction.reverse())))
    }
}
