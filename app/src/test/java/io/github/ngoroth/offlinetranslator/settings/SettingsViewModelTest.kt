package io.github.ngoroth.offlinetranslator.settings

import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.SettingsValidator
import io.github.ngoroth.offlinetranslator.sherpa.SherpaSpeechModelCatalog
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val frenchSpanish = LanguagePair(LanguageCatalog.FRENCH, LanguageCatalog.SPANISH)

    @Test fun liveOutputChoiceUpdatesAnOpenDraftAndNormalApplyWhileResetRestoresOn() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val repo = AppSettingsRepository(File(temp.root, "output-draft.json"), dispatcher)
        val vm = SettingsViewModel(repo, MutableStateFlow(true), { emptyList() },
            { repo.save(it); true }, MutableStateFlow(false),
            completeSetup = { error("Unexpected setup action") })
        try {
            runCurrent()
            vm.beginEditing()
            val stale = vm.state.value.draft.copy(ttsSpeedPercent = 120)
            vm.updateDraft(stale)
            assertTrue(repo.updateSpeechOutput(false) { true })
            runCurrent()
            assertFalse(vm.state.value.draft.speechOutputEnabled)
            vm.updateDraft(stale)
            assertFalse(vm.state.value.draft.speechOutputEnabled)
            vm.apply()
            runCurrent()
            assertEquals(120, repo.current().ttsSpeedPercent)
            assertFalse(repo.current().speechOutputEnabled)
            vm.reset()
            runCurrent()
            assertTrue(repo.current().speechOutputEnabled)
            assertEquals(AppSettings(), repo.current())
        } finally { vm.viewModelScope.cancel(); repo.closeAndJoin(); Dispatchers.resetMain() }
    }

    @Test fun invalidAdvancedDraftAndBusyApplyNeverPersist() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val repo = AppSettingsRepository(File(temp.root, "validation.json"), dispatcher)
        val editable = MutableStateFlow(true)
        val catalog = File("../engine-sherpa/src/main/assets/speech-models.json").inputStream().use(SherpaSpeechModelCatalog::parse)
        val validator = SettingsValidator(catalog, setOf("tencent"), { _, pair -> TencentTranslationEngine.capability(pair) })
        val vm = SettingsViewModel(repo, editable, validator::problems,
            { repo.save(it.copy(languagePair = repo.current().languagePair)); true }, MutableStateFlow(false),
            completeSetup = { error("Unexpected setup action") })
        try {
            runCurrent()
            vm.beginEditing()
            val original = vm.state.value.draft
            for ((draft, problem) in listOf(
                original.copy(vadMinSilenceMs = 299) to ConfigurationProblem.INVALID_SILENCE,
                original.copy(vadMinSilenceMs = 1501) to ConfigurationProblem.INVALID_SILENCE,
                original.copy(ttsSpeedPercent = 74) to ConfigurationProblem.INVALID_SPEED,
                original.copy(ttsSpeedPercent = 126) to ConfigurationProblem.INVALID_SPEED,
            )) {
                vm.updateDraft(draft)
                assertEquals(listOf(problem), vm.state.value.problems)
                assertFalse(vm.state.value.canApply)
                vm.apply()
                runCurrent()
                assertEquals(original, repo.current())
            }
            val offStep = original.copy(vadMinSilenceMs = 731, ttsSpeedPercent = 103)
            vm.updateDraft(offStep)
            assertTrue(vm.state.value.canApply)
            vm.apply()
            runCurrent()
            assertEquals(offStep, repo.current())
            vm.updateDraft(offStep.copy(vadMinSilenceMs = 900))
            editable.value = false
            runCurrent()
            vm.apply()
            vm.reset()
            runCurrent()
            assertEquals(offStep, repo.current())
        } finally { vm.viewModelScope.cancel(); repo.closeAndJoin(); Dispatchers.resetMain() }
    }

    @Test fun pairCommitPreservesAdvancedDraftCloseApplyAndAdvancedReset() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val repo = AppSettingsRepository(File(temp.root, "draft.json"), dispatcher)
        val vm = SettingsViewModel(repo, MutableStateFlow(true), { emptyList() },
            { repo.save(it.copy(languagePair = repo.current().languagePair)); true }, MutableStateFlow(false),
            completeSetup = { error("Unexpected setup action") })
        try {
            runCurrent()
            vm.beginEditing()
            vm.updateDraft(vm.state.value.draft.copy(speechOutputBackend = SpeechOutputBackend.PIPER, ttsSpeedPercent = 110, translationEngineId = "mozilla"))
            repo.save(repo.current().copy(languagePair = frenchSpanish))
            runCurrent()
            val draft = AppSettings(languagePair = frenchSpanish, speechOutputBackend = SpeechOutputBackend.PIPER, ttsSpeedPercent = 110, translationEngineId = "mozilla")
            assertEquals(draft, vm.state.value.draft)
            vm.cancelDraft()
            assertEquals(AppSettings(languagePair = frenchSpanish), vm.state.value.draft)
            assertEquals(AppSettings(languagePair = frenchSpanish), repo.current())
            vm.beginEditing()
            vm.updateDraft(draft)
            vm.apply()
            runCurrent()
            assertEquals(draft, repo.current())
            assertEquals(repo.current(), vm.state.value.draft)
            vm.reset()
            runCurrent()
            assertEquals(AppSettingsTestFixtures.freshInstall.copy(languagePair = frenchSpanish), repo.current())
            assertEquals(SpeechOutputBackend.SYSTEM_OFFLINE, vm.state.value.draft.speechOutputBackend)
            assertEquals(SpeechRecognitionBackend.TINY_ASR, vm.state.value.draft.speechRecognitionBackend)
        } finally { repo.closeAndJoin(); Dispatchers.resetMain() }
    }

    @Test fun successfulStaleApplyRefreshesActualRepositoryRatherThanSubmittedPair() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val repo = AppSettingsRepository(File(temp.root, "race.json"), dispatcher)
        val gate = CompletableDeferred<Unit>()
        val vm = SettingsViewModel(repo, MutableStateFlow(true), { emptyList() }, { draft ->
            gate.await()
            repo.save(draft.copy(languagePair = repo.current().languagePair))
            true
        }, MutableStateFlow(false), completeSetup = { error("Unexpected setup action") })
        try {
            runCurrent()
            vm.beginEditing()
            vm.updateDraft(vm.state.value.draft.copy(ttsSpeedPercent = 120, speechOutputBackend = SpeechOutputBackend.PIPER))
            vm.apply()
            runCurrent()
            assertTrue(vm.state.value.saving)
            repo.save(repo.current().copy(languagePair = frenchSpanish))
            runCurrent()
            gate.complete(Unit)
            val actual = AppSettings(languagePair = frenchSpanish, ttsSpeedPercent = 120,
                speechOutputBackend = SpeechOutputBackend.PIPER)
            vm.state.first { !it.saving }
            assertEquals(actual, repo.current())
            assertEquals(actual, vm.state.value.draft)
            assertFalse(vm.state.value.saveError)
        } finally { gate.complete(Unit); repo.closeAndJoin(); Dispatchers.resetMain() }
    }

    @Test fun failedSaveKeepsDraftWhileTeardownFailureBlocksRetryCommit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val repo = AppSettingsRepository(File(temp.root, "failure.json"), dispatcher)
        val teardown = MutableStateFlow(false)
        val vm = SettingsViewModel(repo, MutableStateFlow(true), { emptyList() }, { false }, teardown,
            completeSetup = { error("Unexpected setup action") })
        try {
            runCurrent()
            vm.beginEditing()
            vm.updateDraft(vm.state.value.draft.copy(ttsSpeedPercent = 110))
            vm.apply()
            runCurrent()
            assertTrue(vm.state.value.saveError)
            assertEquals(110, vm.state.value.draft.ttsSpeedPercent)
            assertEquals(AppSettings(), repo.current())
            teardown.value = true
            runCurrent()
            assertTrue(vm.state.value.teardownError)
            assertFalse(vm.state.value.canApply)
            assertFalse(vm.state.value.canReset)
            vm.apply()
            vm.reset()
            assertEquals(AppSettings(), repo.current())
        } finally { repo.closeAndJoin(); Dispatchers.resetMain() }
    }

    @Test fun outputAndResetCannotReactivateAStaleRecognitionChoice() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val file = File(temp.root, "settings.json")
        val repo = AppSettingsRepository(file, dispatcher)
        val vm = SettingsViewModel(repo, MutableStateFlow(true), { emptyList() },
            { repo.save(it); true }, MutableStateFlow(false), completeSetup = { error("Unexpected setup") })
        val selected = AppSettings(languagePair = frenchSpanish, translationSetupComplete = true,
            translationEngineId = "mozilla", vadMinSilenceMs = 1200)
        try {
            repo.save(selected)
            runCurrent()
            vm.beginEditing()
            vm.updateDraft(selected.copy(speechRecognitionBackend = SpeechRecognitionBackend.SYSTEM_OFFLINE,
                speechRecognitionService = "installed.provider/.RecognitionService", speechOutputBackend = SpeechOutputBackend.PIPER))
            vm.apply()
            runCurrent()
            val expected = selected.copy(speechOutputBackend = SpeechOutputBackend.PIPER)
            assertEquals(expected, repo.current())
            assertEquals(expected, vm.state.value.draft)
            vm.updateDraft(expected.copy(speechOutputBackend = SpeechOutputBackend.SYSTEM_OFFLINE))
            vm.cancelDraft()
            assertEquals(expected, vm.state.value.draft)
            vm.beginEditing()
            vm.reset()
            runCurrent()
            val reset = AppSettings(languagePair = frenchSpanish, translationSetupComplete = true)
            assertEquals(reset, repo.current())
            assertEquals(reset, vm.state.value.draft)
            vm.viewModelScope.cancel()
            repo.closeAndJoin()
            val reopened = AppSettingsRepository(file, dispatcher)
            try { assertEquals(reset, reopened.current()) } finally { reopened.closeAndJoin() }
        } finally { vm.viewModelScope.cancel(); repo.closeAndJoin(); Dispatchers.resetMain() }
    }

    @Test fun firstChoiceCompletesOnlyAfterPersistenceAndCannotBeRepeated() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            for (engineId in listOf("tencent", "mozilla", "isolated-provider")) {
                val file = File(temp.root, "setup-$engineId.json")
                val repo = AppSettingsRepository(file, dispatcher)
                val gate = CompletableDeferred<Unit>()
                var writes = 0
                val vm = SettingsViewModel(repo, MutableStateFlow(true), { emptyList() },
                    { repo.save(it); true }, MutableStateFlow(false), completeSetup = { chosen ->
                        writes++
                        gate.await()
                        repo.save(repo.current().copy(translationEngineId = chosen, translationSetupComplete = true))
                        true
                    })
                try {
                    vm.completeTranslationSetup(engineId)
                    assertEquals(0, writes)
                    runCurrent()
                    vm.completeTranslationSetup(engineId)
                    runCurrent()
                    assertTrue(vm.state.value.saving)
                    assertFalse(vm.state.value.translationSetupComplete)
                    assertFalse(repo.current().translationSetupComplete)
                    vm.completeTranslationSetup(engineId)
                    gate.complete(Unit)
                    runCurrent()
                    assertTrue(vm.state.value.translationSetupComplete)
                    assertEquals(engineId, repo.current().translationEngineId)
                    vm.completeTranslationSetup(engineId)
                    runCurrent()
                    assertEquals(1, writes)
                } finally {
                    gate.complete(Unit)
                    vm.viewModelScope.cancel()
                    repo.closeAndJoin()
                }
                val reopened = AppSettingsRepository(file, dispatcher)
                try {
                    runCurrent()
                    assertTrue(reopened.current().translationSetupComplete)
                    assertEquals(engineId, reopened.current().translationEngineId)
                } finally { reopened.closeAndJoin() }
            }
        } finally { Dispatchers.resetMain() }
    }

    @Test fun rejectedFailedBusyAndTeardownSetupNeverCompleteAndExplicitRetryWorks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val repo = AppSettingsRepository(File(temp.root, "setup-failure.json"), dispatcher)
        val editable = MutableStateFlow(false)
        val teardown = MutableStateFlow(false)
        var attempts = 0
        val vm = SettingsViewModel(repo, editable, { emptyList() }, { repo.save(it); true }, teardown,
            completeSetup = { engineId ->
                when (++attempts) {
                    1 -> false
                    2 -> throw java.io.IOException("Storage unavailable")
                    else -> {
                        repo.save(repo.current().copy(translationEngineId = engineId, translationSetupComplete = true))
                        true
                    }
                }
            })
        try {
            runCurrent()
            vm.completeTranslationSetup("tencent")
            runCurrent()
            assertEquals(0, attempts)
            editable.value = true
            teardown.value = true
            runCurrent()
            vm.completeTranslationSetup("tencent")
            runCurrent()
            assertEquals(0, attempts)
            teardown.value = false
            runCurrent()
            repeat(2) {
                vm.completeTranslationSetup("tencent")
                runCurrent()
                assertTrue(vm.state.value.saveError)
                assertFalse(vm.state.value.translationSetupComplete)
                assertFalse(repo.current().translationSetupComplete)
                assertFalse(vm.state.value.saving)
            }
            vm.completeTranslationSetup("tencent")
            runCurrent()
            assertTrue(vm.state.value.translationSetupComplete)
            assertFalse(vm.state.value.saveError)
            assertEquals("tencent", repo.current().translationEngineId)
        } finally {
            vm.viewModelScope.cancel()
            repo.closeAndJoin()
            Dispatchers.resetMain()
        }
    }

    @Test fun ordinaryDraftApplyAndResetPreserveLatestCommittedCompletion() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val repo = AppSettingsRepository(File(temp.root, "setup-draft.json"), dispatcher)
        val vm = SettingsViewModel(repo, MutableStateFlow(true), { emptyList() }, { repo.save(it); true },
            MutableStateFlow(false), completeSetup = { error("Ordinary editing must not complete setup") })
        try {
            runCurrent()
            vm.beginEditing()
            vm.updateDraft(vm.state.value.draft.copy(translationSetupComplete = true, ttsSpeedPercent = 110))
            assertFalse(vm.state.value.translationSetupComplete)
            vm.apply()
            runCurrent()
            assertFalse(repo.current().translationSetupComplete)
            repo.save(repo.current().copy(languagePair = frenchSpanish, translationSetupComplete = true))
            runCurrent()
            vm.updateDraft(vm.state.value.draft.copy(translationSetupComplete = false, ttsSpeedPercent = 115))
            vm.apply()
            runCurrent()
            assertTrue(repo.current().translationSetupComplete)
            assertEquals(frenchSpanish, repo.current().languagePair)
            vm.reset()
            runCurrent()
            assertTrue(repo.current().translationSetupComplete)
            assertTrue(vm.state.value.translationSetupComplete)
            assertEquals(frenchSpanish, repo.current().languagePair)
        } finally {
            vm.viewModelScope.cancel()
            repo.closeAndJoin()
            Dispatchers.resetMain()
        }
    }

    @Test fun loadFailureAndInvalidChoiceCannotCompleteSetup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val file = File(temp.root, "setup-load-error.json")
        file.writeText(AppSettingsTestFixtures.document().put("translationSetupComplete", false).toString())
        var failRead = true
        val delegate = AppSettingsSerializer()
        val serializer = object : androidx.datastore.core.Serializer<AppSettings> {
            override val defaultValue = delegate.defaultValue
            override suspend fun readFrom(input: java.io.InputStream): AppSettings {
                if (failRead) throw java.io.IOException("Unavailable settings")
                return delegate.readFrom(input)
            }
            override suspend fun writeTo(t: AppSettings, output: java.io.OutputStream) = delegate.writeTo(t, output)
        }
        val repo = AppSettingsRepository(file, dispatcher, serializer)
        var saves = 0
        val vm = SettingsViewModel(repo, MutableStateFlow(true),
            { if (it.translationEngineId == "unknown") listOf(ConfigurationProblem.UNKNOWN_ENGINE) else emptyList() },
            { repo.save(it); true }, MutableStateFlow(false), completeSetup = { engineId ->
                saves++
                repo.save(repo.current().copy(translationEngineId = engineId, translationSetupComplete = true))
                true
            })
        try {
            vm.completeTranslationSetup("tencent")
            runCurrent()
            assertTrue(vm.state.value.loadError)
            vm.completeTranslationSetup("tencent")
            runCurrent()
            assertEquals(0, saves)
            assertFalse(vm.state.value.translationSetupComplete)
            failRead = false
            vm.retry()
            runCurrent()
            assertFalse(vm.state.value.loadError)
            vm.completeTranslationSetup("unknown")
            runCurrent()
            assertEquals(0, saves)
            assertTrue(ConfigurationProblem.UNKNOWN_ENGINE in vm.state.value.problems)
            assertFalse(repo.current().translationSetupComplete)
            vm.completeTranslationSetup("tencent")
            runCurrent()
            assertEquals(1, saves)
            assertTrue(vm.state.value.translationSetupComplete)
        } finally {
            vm.viewModelScope.cancel()
            repo.closeAndJoin()
            Dispatchers.resetMain()
        }
    }
}
