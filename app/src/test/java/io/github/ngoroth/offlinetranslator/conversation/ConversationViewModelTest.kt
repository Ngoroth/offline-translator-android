package io.github.ngoroth.offlinetranslator.conversation

import io.github.ngoroth.offlinetranslator.core.ConversationFailure
import io.github.ngoroth.offlinetranslator.core.ConversationModelRepository
import io.github.ngoroth.offlinetranslator.core.ConversationPhase
import io.github.ngoroth.offlinetranslator.core.ConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.core.ConversationRecognitionEngineWithParts
import io.github.ngoroth.offlinetranslator.core.ConversationSessionConfig
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechAdmission
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechCaptureListener
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechCut
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechOutput
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.LanguageId
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.ModelAvailability
import io.github.ngoroth.offlinetranslator.core.RecognizedUtterance
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureEngine
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureFailure
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureListener
import io.github.ngoroth.offlinetranslator.core.SpeechModelStatus
import io.github.ngoroth.offlinetranslator.core.SpeechPlaybackStart
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.core.TranslationEngine
import io.github.ngoroth.offlinetranslator.core.TranslationArtifactUpdate
import io.github.ngoroth.offlinetranslator.core.TranslationArtifactUpdateState
import io.github.ngoroth.offlinetranslator.core.TranslationFailure
import io.github.ngoroth.offlinetranslator.core.ConversationTranscriptStatus
import io.github.ngoroth.offlinetranslator.core.TranslationPreparationState
import io.github.ngoroth.offlinetranslator.core.TranslationPreparationPhase
import io.github.ngoroth.offlinetranslator.core.SpeechOutputBackend
import io.github.ngoroth.offlinetranslator.core.SpeechOutputReadiness
import io.github.ngoroth.offlinetranslator.core.SpeechRecognitionBackend
import io.github.ngoroth.offlinetranslator.core.SpeechRecognitionReadiness
import io.github.ngoroth.offlinetranslator.runtime.ConversationRuntimeOwner
import io.github.ngoroth.offlinetranslator.runtime.RuntimeOwnerController
import io.github.ngoroth.offlinetranslator.runtime.TranslationEngineLifetime
import io.github.ngoroth.offlinetranslator.runtime.TranslationEngineRegistry
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import io.github.ngoroth.offlinetranslator.ui.ScreenAwake
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationViewModelTest {
    @Test fun delayedConversationActionsCannotReplayAfterLeavingTheHomeSurface() = runTest {
        withModel(supportsArtifactUpdate = true) { fixture ->
            var settingsOpen = false
            var conversation = true
            var version = 0L
            fun request() = ConversationSurfaceRequest({ conversation && !settingsOpen }, { version })
            for (switchMode in listOf(false, true)) {
                val grant = request()
                assertTrue(fixture.model.beginStartPermissionRequest())
                val consent = request()
                val attested = CompletableDeferred<Unit>()
                var launches = 0
                val install = async {
                    consent.launchSpeechInstall({ true }, { attested.await() }) { launches++ }
                }
                runCurrent()
                version++
                if (switchMode) conversation = false else settingsOpen = true
                grant.completePermission(fixture.model, granted = true, routeIsFresh = { true })
                assertFalse(consent.isCurrent())
                conversation = true
                settingsOpen = false
                attested.complete(Unit)
                install.await()
                assertEquals(0, launches)
                assertEquals(0, fixture.capture.starts)
            }
            val live = request()
            var launched = false
            live.launchSpeechInstall({ true }, { Unit }) { launched = true }
            assertTrue(launched)
            assertTrue(fixture.model.beginStartPermissionRequest())
            live.completePermission(fixture.model, granted = true, routeIsFresh = { true })
            runCurrent()
            assertEquals(1, fixture.capture.starts)
        }
    }

    @Test fun coldConversationCanUpdateUsablePreviousModelWithoutSpeechResourcesOrCapture() = runTest {
        withModel(initiallyReady = false, supportsArtifactUpdate = true, configure = {
            it.translation.localInstalled = true
            it.recognition.readinessState.value = SpeechRecognitionReadiness.MISSING_LOCAL_MODEL
            it.output.readiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE
        }) { fixture ->
            val model = fixture.model
            assertEquals(1, fixture.translation.localPreparations)
            assertEquals("Tencent Hy-MT2", model.artifactUpdate?.value?.activeProvider?.displayName)
            assertTrue(model.canUpdateArtifact)
            assertFalse(model.ready.value)
            val speechChecks = fixture.recognition.checks
            model.updateArtifact()
            runCurrent()
            assertEquals(TencentTranslationEngine.descriptor, model.artifactUpdate?.value?.activeProvider)
            assertFalse(model.canUpdateArtifact)
            assertFalse(model.canStart)
            assertEquals(0, fixture.capture.starts)
            assertEquals(0, fixture.models.installs)
            assertEquals(0, fixture.recognition.installs)
            assertEquals(speechChecks, fixture.recognition.checks)
            assertEquals(0, fixture.translation.preparations)
        }
    }

    @Test fun coldConversationWithUnusablePreviousModelDoesNotOfferAnUpdate() = runTest {
        val failure = TranslationFailure.RuntimeLoad()
        withModel(initiallyReady = false, supportsArtifactUpdate = true, configure = {
            it.translation.localInstalled = true
            it.translation.localFailure = failure
            it.recognition.readinessState.value = SpeechRecognitionReadiness.MISSING_LOCAL_MODEL
        }) { fixture ->
            assertEquals(1, fixture.translation.localPreparations)
            assertEquals(TranslationArtifactUpdateState(), fixture.model.artifactUpdate?.value)
            assertEquals(failure, fixture.model.preparationFailure.value)
            assertFalse(fixture.model.canStart)
            fixture.model.updateArtifact()
            runCurrent()
            assertEquals(0, fixture.translation.updates)
            assertEquals(0, fixture.models.installs)
        }
    }

    @Test fun pendingPermissionAndReservedUpdateRejectEachOtherAndStaleGrantCannotStartCapture() = runTest {
        withModel(supportsArtifactUpdate = true) { fixture ->
            val model = fixture.model
            assertTrue(model.beginStartPermissionRequest())
            model.updateArtifact()
            runCurrent()
            assertEquals(0, fixture.translation.updates)
            model.completeStartPermissionRequest(granted = true, isFresh = false)
            runCurrent()
            assertEquals(0, fixture.capture.starts)

            fixture.translation.updateGate = CompletableDeferred()
            model.updateArtifact()
            assertTrue(fixture.controller.artifactUpdateReserved.value)
            assertFalse(model.beginStartPermissionRequest())
            model.start()
            model.prepareLanguages()
            model.completeStartPermissionRequest(granted = true, isFresh = true)
            runCurrent()
            assertEquals(1, fixture.translation.updates)
            assertEquals(0, fixture.capture.starts)
            assertEquals(0, fixture.models.installs)
            fixture.translation.updateGate?.complete(Unit)
            runCurrent()
            assertEquals(0, fixture.capture.starts)
            model.start()
            runCurrent()
            assertEquals(1, fixture.capture.starts)
        }
    }

    @Test fun screenDemandCoversWaitingAndReleasesOnStopAndBackgroundWithoutResumingSession() = runTest {
        withModel { fixture ->
            assertFalse(fixture.screen.keepScreenOn)
            fixture.model.start()
            runCurrent()
            assertTrue(fixture.model.state.value.sessionActive)
            assertTrue(fixture.screen.keepScreenOn)
            fixture.model.stop()
            runCurrent()
            assertFalse(fixture.screen.keepScreenOn)
            fixture.model.start()
            runCurrent()
            assertTrue(fixture.screen.keepScreenOn)
            fixture.model.leaveForeground()
            assertFalse(fixture.screen.keepScreenOn)
            runCurrent()
            fixture.model.enterForeground()
            runCurrent()
            assertFalse(fixture.model.state.value.sessionActive)
            assertFalse(fixture.screen.keepScreenOn)
        }
    }

    @Test fun preparationErrorReleasesOnlyItsOwnDemandAndDisposedOwnerCannotReacquire() = runTest {
        withModel(initiallyReady = false) { fixture ->
            val other = fixture.screen.owner().acquire()
            fixture.models.installationGate = CompletableDeferred()
            fixture.models.installFailure = true
            fixture.model.prepareLanguages()
            runCurrent()
            other.close()
            assertTrue(fixture.screen.keepScreenOn)
            fixture.models.installationGate?.complete(Unit)
            runCurrent()
            assertEquals(ConversationPreparation.ERROR, fixture.model.preparation.value)
            assertFalse(fixture.screen.keepScreenOn)
            fixture.model.dispose()
            fixture.model.prepareLanguages()
            runCurrent()
            assertFalse(fixture.screen.keepScreenOn)
        }
    }

    @Test fun outputWarmupOwnsDemandButPreferenceSaveDoesNot() = runTest {
        withModel(speechOutputEnabled = false) { fixture ->
            fixture.preference.gate = CompletableDeferred()
            fixture.output.prepareGate = CompletableDeferred()
            fixture.model.toggleSpeechOutput()
            runCurrent()
            assertFalse(fixture.screen.keepScreenOn)
            fixture.preference.gate?.complete(Unit)
            runCurrent()
            assertTrue(fixture.screen.keepScreenOn)
            fixture.model.stop()
            runCurrent()
            assertFalse(fixture.screen.keepScreenOn)
        }
    }

    @Test fun localInitializationDemandIsRevokedBeforeLateNativeCompletion() = runTest {
        withModel(configure = {
            it.translation.localInstalled = true
            it.translation.localGate = CompletableDeferred()
        }) { fixture ->
            assertTrue(fixture.screen.keepScreenOn)
            fixture.model.leaveForeground()
            assertFalse(fixture.screen.keepScreenOn)
            fixture.translation.localGate?.complete(Unit)
            runCurrent()
            assertFalse(fixture.screen.keepScreenOn)
        }
    }

    @Test fun trimDuringInitialLocalPreparationSettlesIdleAndAllowsRecovery() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(dispatcher + scopeJob)
        val gate = CompletableDeferred<Unit>()
        var creations = 0
        var localPreparations = 0
        var preparations = 0
        val lifetime = TranslationEngineLifetime(backgroundScope,
            TranslationEngineRegistry({
                val first = ++creations == 1
                object : TranslationEngine {
                    override val preparation = MutableStateFlow(TranslationPreparationState(TranslationPreparationPhase.MISSING))
                    override suspend fun modelAvailability() = ModelAvailability.READY
                    override suspend fun prepareLocal(): ModelAvailability {
                        localPreparations++
                        preparation.value = TranslationPreparationState(TranslationPreparationPhase.LOADING)
                        if (first) gate.await()
                        preparation.value = TranslationPreparationState(TranslationPreparationPhase.READY)
                        return ModelAvailability.READY
                    }
                    override suspend fun prepare(): ModelAvailability { preparations++; return prepareLocal() }
                    override suspend fun translate(pair: LanguagePair, text: String) = text
                    override fun close() = Unit
                }
            }))
        val controller = RuntimeOwnerController(scope)
        val models = FakeModels(true)
        val capture = FakeCapture()
        val recognition = FakeRecognition()
        val pair = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)
        val owner = controller.replace {
            ConversationRuntimeOwner(
                config = ConversationSessionConfig(listOf(pair.source, pair.target), "tencent", SpeechRecognitionBackend.SYSTEM_OFFLINE,
                    "vad", 900, 100, SpeechOutputBackend.SYSTEM_OFFLINE),
                models = models, capture = capture, recognition = recognition,
                translation = lifetime.lease("tencent", setOf(pair, pair.reverse())), output = FakeOutput(),
                scope = scope, speechOutputEnabled = false,
            )
        }
        val model = ConversationViewModel(owner, controller, saveSpeechOutput = { _, _ -> true })
        try {
            runCurrent()
            assertEquals(ConversationPreparation.TRANSLATION, model.preparation.value)
            assertEquals(TranslationPreparationPhase.LOADING, model.translationPreparation.value.phase)
            lifetime.trimMemory()
            runCurrent()
            assertFalse(model.ready.value)
            assertEquals(ConversationPreparation.IDLE, model.preparation.value)
            assertEquals(TranslationPreparationPhase.MISSING, model.translationPreparation.value.phase)
            assertTrue(controller.isCurrent(owner))
            assertFalse(controller.busy.value)
            model.enterForeground()
            runCurrent()
            assertEquals(1, creations)
            assertEquals(1, localPreparations)
            assertEquals(0, preparations)
            assertEquals(0, models.installs)
            assertEquals(0, recognition.installs)
            assertEquals(0, capture.starts)
            model.prepareLanguages()
            runCurrent()
            assertTrue(model.ready.value)
            assertEquals(ConversationPreparation.IDLE, model.preparation.value)
            assertEquals(2, creations)
            assertEquals(1, preparations)
            assertEquals(1, models.installs)
            assertEquals(1, recognition.installs)
            model.leaveForeground()
            lifetime.leaveForeground()
            runCurrent()
            lifetime.enterForeground()
            model.enterForeground()
            runCurrent()
            assertTrue(model.ready.value)
            assertEquals(3, creations)
            assertEquals(1, preparations)
            assertEquals(1, models.installs)
            assertEquals(1, recognition.installs)
            assertEquals(0, capture.starts)
        } finally {
            gate.complete(Unit)
            model.disposeAndJoin()
            lifetime.closeAndJoin()
            scopeJob.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    @Test fun retainedTranslationEvictionRevokesIdleReadyWithoutWorkAndForegroundRecovers() = runTest {
        withModel { fixture ->
            fixture.translation.preparation.value = TranslationPreparationState(TranslationPreparationPhase.LOADING)
            runCurrent()
            assertTrue(fixture.model.ready.value)
            fixture.translation.preparation.value = TranslationPreparationState(TranslationPreparationPhase.MISSING)
            runCurrent()
            assertFalse(fixture.model.ready.value)
            fixture.model.start()
            fixture.model.enterForeground()
            runCurrent()
            assertEquals(0, fixture.capture.starts)
            assertEquals(1, fixture.translation.localPreparations)
            assertEquals(0, fixture.translation.preparations)
            assertEquals(0, fixture.models.installs)
            fixture.model.leaveForeground()
            runCurrent()
            fixture.model.enterForeground()
            runCurrent()
            assertTrue(fixture.model.ready.value)
            assertEquals(2, fixture.translation.localPreparations)
        }
    }

    @Test fun retainedTranslationFailureStopsActualCaptureAndRequiresExplicitRecovery() = runTest {
        withModel { fixture ->
            fixture.model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            val transcript = fixture.model.state.value.transcripts.single()
            val interrupts = fixture.capture.interrupts
            val preparations = fixture.translation.preparations
            val captures = fixture.capture.starts
            val failure = io.github.ngoroth.offlinetranslator.core.TranslationFailure.Memory()
            fixture.translation.preparation.value = TranslationPreparationState(TranslationPreparationPhase.FAILED, lastFailure = failure)
            runCurrent()
            assertFalse(fixture.model.ready.value)
            assertFalse(fixture.model.state.value.sessionActive)
            assertFalse(fixture.model.state.value.captureActive)
            assertTrue(fixture.capture.interrupts > interrupts)
            assertEquals(transcript, fixture.model.state.value.transcripts.single())
            assertEquals(failure, fixture.model.preparationFailure.value)
            assertEquals(ConversationPreparation.ERROR, fixture.model.preparation.value)
            assertEquals(1, fixture.translation.localPreparations)
            assertEquals(preparations, fixture.translation.preparations)
            assertEquals(0, fixture.models.installs)
            fixture.model.prepareLanguages()
            runCurrent()
            assertTrue(fixture.model.ready.value)
            assertEquals(null, fixture.model.preparationFailure.value)
            assertEquals(preparations + 1, fixture.translation.preparations)
            assertEquals(captures, fixture.capture.starts)
            assertFalse(fixture.model.state.value.sessionActive)
            assertFalse(fixture.model.state.value.captureActive)
        }
    }

    @Test fun stopRevokesPendingMutePersistenceWithoutHidingTheUnsavedChoiceOrUndoingMute() = runTest {
        withModel { fixture ->
            fixture.model.start()
            runCurrent()
            fixture.preference.gate = CompletableDeferred()
            fixture.model.toggleSpeechOutput()
            runCurrent()
            fixture.model.stop()
            runCurrent()
            fixture.preference.gate!!.complete(Unit)
            runCurrent()
            assertTrue(fixture.preference.saved)
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertTrue(fixture.model.speechOutputSaveError.value)
            assertFalse(fixture.model.state.value.sessionActive)
            fixture.model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            assertTrue(fixture.model.state.value.captureActive)
            assertEquals("translation", fixture.model.state.value.transcripts.single().translation)
            assertTrue(fixture.output.spoken.isEmpty())
        }
    }

    @Test fun voiceLostAtEnableCommitKeepsActualNonfatalReasonAndSavedOffChoice() = runTest {
        withModel(configure = { it.owner.pipeline.disableSpeechOutput(); it.preference.saved = false }) { fixture ->
            fixture.model.start()
            runCurrent()
            fixture.preference.unavailable = SpeechOutputReadiness.ENGINE_UNAVAILABLE
            fixture.model.toggleSpeechOutput()
            runCurrent()
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertFalse(fixture.preference.saved)
            assertEquals(SpeechOutputReadiness.ENGINE_UNAVAILABLE, fixture.model.outputReadiness.value)
            assertTrue(fixture.model.speechOutputUnavailable.value)
            assertFalse(fixture.model.speechOutputSaveError.value)
            fixture.capture.emit()
            runCurrent()
            assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.model.state.value.transcripts.single().status)
            assertTrue(fixture.model.state.value.captureActive)
        }
    }

    @Test fun savedOffMissingOutputStartsTextOnlyAndUnavailableEnableIsNonfatal() = runTest {
        withModel(configure = {
            it.owner.pipeline.disableSpeechOutput()
            it.preference.saved = false
            it.output.readiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE
        }) { fixture ->
            assertTrue(fixture.model.ready.value)
            assertEquals(null, fixture.model.outputReadiness.value)
            fixture.model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            assertEquals("translation", fixture.model.state.value.transcripts.single().translation)
            assertTrue(fixture.model.state.value.captureActive)
            assertEquals(2, fixture.capture.starts)
            fixture.model.toggleSpeechOutput()
            runCurrent()
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertFalse(fixture.preference.saved)
            assertTrue(fixture.model.speechOutputUnavailable.value)
            assertEquals(SpeechOutputReadiness.MISSING_LOCAL_VOICE, fixture.model.outputReadiness.value)
            assertTrue(fixture.model.state.value.sessionActive)
            fixture.capture.emit()
            runCurrent()
            assertTrue(fixture.model.state.value.transcripts.all { it.status == ConversationTranscriptStatus.COMPLETE })
            assertEquals(2, fixture.model.state.value.transcripts.size)
            assertEquals(3, fixture.capture.starts)
            assertTrue(fixture.output.spoken.isEmpty())
            assertEquals(0, fixture.models.installs)
        }
    }

    @Test fun missingPiperVoiceRecoveryPreparesOnlyAfterStopAndRequiresExplicitEnable() = runTest {
        withModel(
            speechOutputBackend = SpeechOutputBackend.PIPER,
            speechOutputEnabled = false,
            configure = {
                it.output.readiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE
                it.models.output = it.output
            },
        ) { fixture ->
            assertTrue(fixture.model.ready.value)
            assertTrue(fixture.owner.models.isConversationReady(speechOutputRequired = false))
            assertFalse(fixture.owner.models.isConversationReady(speechOutputRequired = true))
            fixture.model.start()
            runCurrent()
            fixture.model.toggleSpeechOutput()
            runCurrent()
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertFalse(fixture.preference.saved)
            assertTrue(fixture.model.speechOutputUnavailable.value)
            assertEquals(SpeechOutputReadiness.MISSING_LOCAL_VOICE, fixture.model.outputReadiness.value)
            assertEquals(null, fixture.model.speechOutputConfigurationProblem.value)
            assertFalse(fixture.model.speechOutputSaveError.value)
            assertEquals(0, fixture.models.installs)

            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(0, fixture.models.installs)
            assertEquals(SpeechOutputReadiness.MISSING_LOCAL_VOICE, fixture.output.readiness)
            assertTrue(fixture.model.state.value.sessionActive)
            assertTrue(fixture.model.state.value.captureActive)
            fixture.capture.emit()
            runCurrent()
            val silent = fixture.model.state.value.transcripts.single()
            assertEquals("original", silent.original)
            assertEquals("translation", silent.translation)
            assertEquals(ConversationTranscriptStatus.COMPLETE, silent.status)
            assertTrue(fixture.output.spoken.isEmpty())
            assertTrue(fixture.model.state.value.captureActive)

            fixture.model.stop()
            runCurrent()
            assertFalse(fixture.model.state.value.sessionActive)
            assertFalse(fixture.model.state.value.captureActive)
            assertFalse(fixture.controller.busy.value)
            fixture.model.prepareLanguages()
            runCurrent()
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertFalse(fixture.preference.saved)
            assertEquals(
                "Explicit idle recovery must prepare the missing Piper voice, not just silent-session resources",
                SpeechOutputReadiness.READY,
                fixture.output.readiness,
            )
            assertTrue(fixture.owner.models.isConversationReady(speechOutputRequired = true))
            assertEquals(ConversationPreparation.IDLE, fixture.model.preparation.value)
            assertTrue(fixture.model.ready.value)
            assertTrue(fixture.output.spoken.isEmpty())

            fixture.model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            val preparedButSilent = fixture.model.state.value.transcripts.single()
            assertEquals("translation", preparedButSilent.translation)
            assertEquals(ConversationTranscriptStatus.COMPLETE, preparedButSilent.status)
            assertTrue(fixture.output.spoken.isEmpty())
            fixture.model.toggleSpeechOutput()
            runCurrent()
            assertTrue(fixture.model.speechOutputEnabled.value)
            assertTrue(fixture.preference.saved)
            assertFalse(fixture.model.speechOutputUnavailable.value)
            assertEquals(SpeechOutputReadiness.READY, fixture.model.outputReadiness.value)
            assertEquals(preparedButSilent, fixture.model.state.value.transcripts.single())
            assertTrue(fixture.output.spoken.isEmpty())
            fixture.capture.emit()
            runCurrent()
            assertEquals(listOf("translation"), fixture.output.spoken)
            assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.model.state.value.transcripts.last().status)
            assertTrue(fixture.model.state.value.sessionActive)
            assertTrue(fixture.model.state.value.captureActive)
        }
    }

    @Test fun ordinarySilentPiperPreparationDoesNotInstallMissingVoices() = runTest {
        withModel(
            speechOutputBackend = SpeechOutputBackend.PIPER,
            speechOutputEnabled = false,
            configure = {
                it.output.readiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE
                it.models.output = it.output
            },
        ) { fixture ->
            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(ConversationPreparation.IDLE, fixture.model.preparation.value)
            assertTrue(fixture.model.ready.value)
            assertEquals(SpeechOutputReadiness.MISSING_LOCAL_VOICE, fixture.output.readiness)
            assertFalse(fixture.owner.models.isConversationReady(speechOutputRequired = true))
            assertEquals(null, fixture.model.outputReadiness.value)
            assertFalse(fixture.model.speechOutputUnavailable.value)
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertFalse(fixture.preference.saved)
            fixture.model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            assertEquals("translation", fixture.model.state.value.transcripts.single().translation)
            assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.model.state.value.transcripts.single().status)
            assertTrue(fixture.output.spoken.isEmpty())
            assertTrue(fixture.model.state.value.captureActive)
        }
    }

    @Test fun failedPiperRecoveryRetainsMissingVoiceAndSilentStartWithoutSavingEnable() = runTest {
        withModel(
            speechOutputBackend = SpeechOutputBackend.PIPER,
            speechOutputEnabled = false,
            configure = {
                it.output.readiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE
                it.models.output = it.output
            },
        ) { fixture ->
            fixture.model.toggleSpeechOutput()
            runCurrent()
            fixture.models.installFailure = true
            val installationGate = CompletableDeferred<Unit>()
            fixture.models.installationGate = installationGate
            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(ConversationPreparation.INSTALLING, fixture.model.preparation.value)
            fixture.model.toggleSpeechOutput()
            runCurrent()
            assertFalse(fixture.model.speechOutputChanging.value)
            assertFalse(fixture.preference.saved)
            installationGate.complete(Unit)
            runCurrent()
            assertEquals(ConversationPreparation.ERROR, fixture.model.preparation.value)
            assertEquals(SpeechOutputReadiness.MISSING_LOCAL_VOICE, fixture.model.outputReadiness.value)
            assertTrue(fixture.model.speechOutputUnavailable.value)
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertFalse(fixture.preference.saved)
            assertFalse(fixture.model.speechOutputSaveError.value)
            assertTrue(fixture.model.ready.value)
            assertFalse(fixture.owner.models.isConversationReady(speechOutputRequired = true))
            fixture.model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            assertEquals("translation", fixture.model.state.value.transcripts.single().translation)
            assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.model.state.value.transcripts.single().status)
            assertTrue(fixture.output.spoken.isEmpty())
            assertTrue(fixture.model.state.value.sessionActive)
            assertTrue(fixture.model.state.value.captureActive)
        }
    }

    @Test fun backgroundCancelsPiperRecoveryWithoutEnablingOrBlockingLaterSilentCapture() = runTest {
        withModel(
            speechOutputBackend = SpeechOutputBackend.PIPER,
            speechOutputEnabled = false,
            configure = {
                it.output.readiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE
                it.models.output = it.output
            },
        ) { fixture ->
            fixture.model.toggleSpeechOutput()
            runCurrent()
            val installationGate = CompletableDeferred<Unit>()
            fixture.models.installationGate = installationGate
            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(ConversationPreparation.INSTALLING, fixture.model.preparation.value)
            fixture.model.leaveForeground()
            runCurrent()
            installationGate.complete(Unit)
            runCurrent()
            assertFalse(fixture.model.ready.value)
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertFalse(fixture.preference.saved)
            assertEquals(SpeechOutputReadiness.MISSING_LOCAL_VOICE, fixture.output.readiness)
            assertFalse(fixture.model.state.value.captureActive)
            fixture.model.enterForeground()
            runCurrent()
            assertTrue(fixture.model.ready.value)
            assertTrue(fixture.model.speechOutputUnavailable.value)
            fixture.model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            assertEquals("translation", fixture.model.state.value.transcripts.single().translation)
            assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.model.state.value.transcripts.single().status)
            assertTrue(fixture.output.spoken.isEmpty())
            assertTrue(fixture.model.state.value.captureActive)
        }
    }

    @Test fun muteIsImmediateDespiteBlockedFailedSaveAndPreservesNativeBarrierAndText() = runTest {
        withModel { fixture ->
            fixture.model.start()
            runCurrent()
            fixture.output.playbackGate = CompletableDeferred()
            fixture.capture.emit()
            runCurrent()
            fixture.preference.gate = CompletableDeferred()
            fixture.preference.failure = java.io.IOException("Preference disk full")
            fixture.model.toggleSpeechOutput()
            assertFalse(fixture.model.speechOutputEnabled.value)
            runCurrent()
            assertFalse(fixture.model.state.value.captureActive)
            fixture.output.playbackGate!!.complete(Unit)
            runCurrent()
            assertTrue(fixture.model.state.value.captureActive)
            assertEquals("translation", fixture.model.state.value.transcripts.single().translation)
            assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.model.state.value.transcripts.single().status)
            fixture.preference.gate!!.complete(Unit)
            runCurrent()
            assertTrue(fixture.model.speechOutputSaveError.value)
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertTrue(fixture.model.state.value.sessionActive)
            fixture.capture.emit()
            runCurrent()
            assertEquals(2, fixture.model.state.value.transcripts.size)
            assertEquals(1, fixture.output.spoken.size)
        }
    }

    @Test fun enableWarmUpLeavesCompletedTurnsSilentAndDoesNotHoldOwnerGate() = runTest {
        withModel(configure = { it.owner.pipeline.disableSpeechOutput(); it.preference.saved = false }) { fixture ->
            fixture.model.start()
            runCurrent()
            fixture.output.prepareGate = CompletableDeferred()
            fixture.model.toggleSpeechOutput()
            runCurrent()
            assertTrue(fixture.model.speechOutputChanging.value)
            assertFalse(fixture.preference.saved)
            assertTrue(fixture.controller.saveSpeechOutput(fixture.owner, { true }) { true })
            fixture.capture.emit()
            runCurrent()
            val silent = fixture.model.state.value.transcripts.single()
            assertEquals(ConversationTranscriptStatus.COMPLETE, silent.status)
            assertTrue(fixture.output.spoken.isEmpty())
            fixture.output.prepareGate!!.complete(Unit)
            runCurrent()
            assertTrue(fixture.model.speechOutputEnabled.value)
            assertTrue(fixture.preference.saved)
            assertEquals(silent, fixture.model.state.value.transcripts.single())
            fixture.capture.emit()
            runCurrent()
            assertEquals(listOf("translation"), fixture.output.spoken)
            assertTrue(fixture.model.state.value.captureActive)
        }
    }

    @Test fun failedEnableSaveAndBackgroundDuringNativeWarmUpCannotResurrectOutput() = runTest {
        withModel(configure = { it.owner.pipeline.disableSpeechOutput(); it.preference.saved = false }) { fixture ->
            fixture.preference.failEnable = true
            fixture.model.toggleSpeechOutput()
            runCurrent()
            assertTrue(fixture.model.speechOutputSaveError.value)
            assertFalse(fixture.model.speechOutputUnavailable.value)
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertFalse(fixture.preference.saved)
            fixture.preference.failEnable = false
            fixture.output.prepareGate = CompletableDeferred()
            fixture.output.ignorePrepareCancellation = true
            fixture.model.toggleSpeechOutput()
            runCurrent()
            fixture.model.leaveForeground()
            fixture.output.prepareGate!!.complete(Unit)
            runCurrent()
            assertFalse(fixture.model.speechOutputEnabled.value)
            assertFalse(fixture.preference.saved)
            assertFalse(fixture.model.state.value.sessionActive)
            assertEquals(0, fixture.capture.starts)
        }
    }

    @Test fun translationLimitKeepsRecognizedSourceAndSkipsPlaybackWithoutStoppingNextTurn() = runTest {
        withModel { fixture ->
            fixture.model.start()
            runCurrent()
            fixture.translation.failure = io.github.ngoroth.offlinetranslator.core.TranslationFailure.TokenLimit()
            fixture.capture.emit()
            runCurrent()
            val row = fixture.model.state.value.transcripts.last()
            assertEquals("original", row.original)
            assertTrue(row.translationFailure is io.github.ngoroth.offlinetranslator.core.TranslationFailure.TokenLimit)
            assertEquals(ConversationTranscriptStatus.ERROR, row.status)
            assertEquals(null, row.translation)
            assertTrue(fixture.output.spoken.isEmpty())
            assertEquals(ConversationPhase.LISTENING, fixture.model.state.value.phase)
            assertTrue(fixture.model.state.value.captureActive)
            assertEquals(2, fixture.capture.starts)
            fixture.capture.emit()
            runCurrent()
            assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.model.state.value.transcripts.last().status)
        }
    }


    @Test fun unguardedLimitRevokesEvenAStartQueuedBeforeThePreparationObserverRuns() = runTest {
        withModel { fixture ->
            val failure = TranslationFailure.InputLimit()
            fixture.model.start()
            fixture.translation.preparation.value = TranslationPreparationState(
                TranslationPreparationPhase.FAILED, lastFailure = failure,
            )
            runCurrent()
            assertFalse(fixture.model.ready.value)
            assertEquals(failure, fixture.model.preparationFailure.value)
            assertEquals(0, fixture.translation.preparations)
            assertEquals(0, fixture.capture.starts)
        }
    }

    @Test fun liveLeaseDefersOnlyTheGuardedLimitAndSpeaksTheEntireRecoveredTurnBeforeReopening() = runTest {
        for (delayedObserver in listOf(false, true)) withLimitedTranslation(delayedObserver) { fixture, provider, _ ->
            val model = fixture.model
            fixture.output.playbackGate = CompletableDeferred()
            val interrupts = fixture.output.interrupts
            fixture.capture.emit()
            if (!delayedObserver) runCurrent()
            // The provider has published FAILED through the real lease but has not thrown yet.
            assertEquals(provider.limit, fixture.owner.translation.preparation.value.lastFailure)
            assertEquals(listOf(provider.first, provider.middle), provider.inputs)
            assertTrue(fixture.owner.pipeline.translationInProgress.value)
            assertEquals(null, model.translationPreparation.value.lastFailure)
            assertEquals(null, model.preparationFailure.value)
            assertTrue(model.ready.value)
            val row = model.state.value.transcripts.single()
            assertEquals(provider.original, row.original)
            assertEquals(ConversationTranscriptStatus.TRANSLATING, row.status)
            assertEquals(null, row.translation)

            provider.returnLimit.complete(Unit)
            if (!delayedObserver) runCurrent()
            assertEquals(1, provider.recoveries)
            assertEquals(row, model.state.value.transcripts.single())
            assertEquals(interrupts, fixture.output.interrupts)
            assertTrue(fixture.output.spoken.isEmpty())
            assertFalse(model.state.value.captureActive)
            assertEquals(1, fixture.capture.starts)

            provider.finishPreparation.complete(Unit)
            // In the delayed case READY has already superseded FAILED before Main can run.
            if (delayedObserver) assertEquals(TranslationPreparationPhase.READY, fixture.owner.translation.preparation.value.phase)
            runCurrent()
            assertEquals(provider.expectedInputs, provider.inputs)
            assertFalse(fixture.owner.pipeline.translationInProgress.value)
            assertEquals(TranslationPreparationPhase.READY, model.translationPreparation.value.phase)
            assertEquals(null, model.preparationFailure.value)
            assertTrue(model.ready.value)
            assertEquals(ConversationPhase.SPEAKING, model.state.value.phase)
            assertEquals(1, fixture.capture.starts)
            assertFalse(model.state.value.captureActive)
            assertEquals(1, fixture.output.spoken.size)
            fixture.output.playbackGate!!.complete(Unit)
            runCurrent()
            val complete = model.state.value.transcripts.single()
            assertEquals(row.id, complete.id)
            assertEquals(ConversationTranscriptStatus.COMPLETE, complete.status)
            assertEquals(provider.target, complete.translation)
            assertEquals(provider.target, fixture.output.spoken.joinToString(""))
            assertTrue(fixture.output.spoken.all { it.length in 1..256 })
            assertTrue(model.state.value.captureActive)
            assertEquals(2, fixture.capture.starts)
        }
    }

    @Test fun muteDuringLiveLeaseRecoveryDoesNotCancelTranslationOrSpeakOnTheNextOpening() = runTest {
        for (limit in listOf(TranslationFailure.InputLimit(), TranslationFailure.OutputLimit())) withLimitedTranslation { fixture, provider, _ ->
            provider.limit = limit
            holdTranslationRecovery(fixture, provider)
            fixture.model.toggleSpeechOutput()
            runCurrent()
            assertFalse(fixture.preference.saved)
            provider.finishPreparation.complete(Unit)
            runCurrent()
            assertEquals(provider.expectedInputs, provider.inputs)
            assertEquals(provider.target, fixture.model.state.value.transcripts.single().translation)
            assertTrue(fixture.output.spoken.isEmpty())
            assertEquals(2, fixture.capture.starts)
            assertTrue(fixture.model.state.value.captureActive)
        }
    }

    @Test fun failedLocalRecoveryAndExhaustedSubdivisionRequireManualPreparationEvenWithoutAnotherLeaseEmission() = runTest {
        for (failure in RecoveryFailure.entries) withLimitedTranslation { fixture, provider, _ ->
            val model = fixture.model
            provider.failure = failure
            holdTranslationRecovery(fixture, provider)
            provider.finishPreparation.complete(Unit)
            runCurrent()
            if (failure == RecoveryFailure.SUBDIVISION) {
                assertEquals(provider.limit, fixture.owner.translation.preparation.value.lastFailure)
                assertTrue(model.ready.value)
                assertTrue(model.state.value.sessionActive)
                provider.returnFinalLimit.complete(Unit)
                runCurrent()
                assertEquals(listOf(provider.first, provider.middle, provider.left, provider.left.take(128)), provider.inputs)
                assertEquals(2, provider.recoveries)
            } else {
                assertEquals(listOf(provider.first, provider.middle), provider.inputs)
                assertEquals(1, provider.recoveries)
            }
            val row = model.state.value.transcripts.single()
            assertEquals(provider.original, row.original)
            assertEquals(ConversationTranscriptStatus.ERROR, row.status)
            assertEquals(provider.limit, row.translationFailure)
            assertEquals(null, row.translation)
            assertFalse(fixture.owner.pipeline.translationInProgress.value)
            assertFalse(model.state.value.sessionActive)
            assertFalse(model.state.value.captureActive)
            assertTrue(model.state.value.translationRecoveryRequired)
            assertFalse(model.ready.value)
            assertEquals(ConversationPreparation.ERROR, model.preparation.value)
            assertEquals(provider.limit, model.preparationFailure.value)
            assertTrue(fixture.output.spoken.isEmpty())
            model.recheckReadiness()
            runCurrent()
            assertFalse(model.canStart)
            model.start()
            runCurrent()
            assertEquals(1, fixture.capture.starts)
            provider.failure = null
            model.prepareLanguages()
            runCurrent()
            assertTrue(model.canStart)
            assertEquals(null, model.preparationFailure.value)
            model.start()
            runCurrent()
            assertTrue(model.state.value.captureActive)
            assertTrue(model.state.value.transcripts.isEmpty())
            assertEquals(2, fixture.capture.starts)
        }
    }

    @Test fun evictionFatalFailureAndRecognitionLossRevokeLiveRecoveryBeforeLateNativeSuccess() = runTest {
        for (loss in LeaseLoss.entries) withLimitedTranslation { fixture, provider, lifetime ->
            holdTranslationRecovery(fixture, provider)
            val model = fixture.model
            val fatal = TranslationFailure.RuntimeLoad()
            val interrupts = fixture.output.interrupts
            when (loss) {
                LeaseLoss.EVICTION -> lifetime.trimMemory()
                LeaseLoss.RUNTIME -> provider.preparation.value = TranslationPreparationState(
                    TranslationPreparationPhase.FAILED, lastFailure = fatal,
                )
                LeaseLoss.RECOGNITION -> fixture.recognition.readinessState.value = SpeechRecognitionReadiness.ENGINE_UNAVAILABLE
            }
            runCurrent()
            assertFalse(model.state.value.sessionActive)
            assertFalse(model.ready.value)
            assertTrue(fixture.output.interrupts > interrupts)
            if (loss == LeaseLoss.RUNTIME) assertEquals(fatal, model.preparationFailure.value)
            if (loss == LeaseLoss.EVICTION) assertEquals(TranslationPreparationPhase.MISSING, model.translationPreparation.value.phase)
            val revoked = model.state.value.transcripts.single()
            assertEquals(provider.original, revoked.original)
            assertEquals(null, revoked.translation)
            provider.finishPreparation.complete(Unit)
            runCurrent()
            assertEquals(revoked, model.state.value.transcripts.single())
            assertFalse(model.canStart)
            assertNoTranslationRetry(fixture, provider)
        }
    }

    @Test fun stopAndBackgroundJoinLiveLeaseRecoveryWithoutPublishingTheLateResult() = runTest {
        for (background in listOf(false, true)) withLimitedTranslation { fixture, provider, _ ->
            holdTranslationRecovery(fixture, provider)
            val model = fixture.model
            if (background) {
                model.leaveForeground()
                model.enterForeground()
            } else model.stop()
            assertFalse(model.state.value.sessionActive)
            runCurrent()
            assertFalse(model.canStart)
            val revoked = model.state.value.transcripts
            provider.finishPreparation.complete(Unit)
            runCurrent()
            if (background) assertTrue(model.state.value.transcripts.isEmpty())
            else assertEquals(revoked, model.state.value.transcripts)
            assertNoTranslationRetry(fixture, provider)
        }
    }

    @Test fun replacementJoinsLiveLeaseRecoveryAndProtectsTheSuccessorFromTheRetiredProvider() = runTest {
        withLimitedTranslation { fixture, provider, _ ->
            holdTranslationRecovery(fixture, provider)
            val replacement = async { replaceOwner(fixture) }
            runCurrent()
            assertFalse(fixture.model.state.value.sessionActive)
            assertFalse(replacement.isCompleted)
            assertFalse(fixture.recognition.closed)
            provider.finishPreparation.complete(Unit)
            val successor = replacement.await()
            try {
                runCurrent()
                assertTrue(fixture.recognition.closed)
                assertTrue(fixture.model.state.value.transcripts.isEmpty())
                assertNoTranslationRetry(fixture, provider)
                successor.start()
                runCurrent()
                provider.preparation.value = TranslationPreparationState(
                    TranslationPreparationPhase.FAILED, lastFailure = TranslationFailure.RuntimeLoad(),
                )
                runCurrent()
                assertTrue(successor.ready.value)
                assertTrue(successor.state.value.captureActive)
                assertTrue(successor.state.value.transcripts.isEmpty())
            } finally {
                successor.disposeAndJoin()
            }
        }
    }

    private enum class LeaseLoss { EVICTION, RUNTIME, RECOGNITION }
    private enum class RecoveryFailure { FAILED_LEASE, READY_LEASE, SUBDIVISION }

    private class LimitedTranslation : TranslationEngine {
        val first = "a".repeat(512)
        val left = "b".repeat(256)
        private val right = "c".repeat(256)
        val middle = left + right
        private val end = "d".repeat(160)
        val original = first + middle + end
        val expectedInputs = listOf(first, middle, left, right, end)
        val target = listOf(first, left, right, end).joinToString(" ") { it.uppercase() }
        val inputs = mutableListOf<String>()
        var limit: TranslationFailure = TranslationFailure.TokenLimit()
        val returnLimit = CompletableDeferred<Unit>()
        val returnFinalLimit = CompletableDeferred<Unit>()
        val finishPreparation = CompletableDeferred<Unit>()
        var failure: RecoveryFailure? = null
        var recoveries = 0
        private val ready = TranslationPreparationState(TranslationPreparationPhase.READY)
        override val preparation = MutableStateFlow(ready)
        override suspend fun modelAvailability() = ModelAvailability.READY
        override suspend fun prepare(): ModelAvailability {
            preparation.value = ready
            return ModelAvailability.READY
        }
        override suspend fun prepareLocal(): ModelAvailability {
            if (preparation.value.phase == TranslationPreparationPhase.READY) return ModelAvailability.READY
            recoveries++
            withContext(NonCancellable) { finishPreparation.await() }
            if (failure == RecoveryFailure.FAILED_LEASE) return ModelAvailability.MISSING
            preparation.value = ready
            return if (failure == RecoveryFailure.READY_LEASE) ModelAvailability.MISSING else ModelAvailability.READY
        }
        override suspend fun translate(pair: LanguagePair, text: String): String {
            inputs += text
            if (text == middle || failure == RecoveryFailure.SUBDIVISION && text.startsWith('b')) {
                preparation.value = TranslationPreparationState(TranslationPreparationPhase.FAILED, lastFailure = limit)
                if (text == middle) returnLimit.await()
                if (text.length == 128) returnFinalLimit.await()
                throw limit
            }
            return text.uppercase()
        }
        override fun close() = Unit
    }

    private suspend fun TestScope.withLimitedTranslation(
        delayedObserver: Boolean = false,
        block: suspend TestScope.(Fixture, LimitedTranslation, TranslationEngineLifetime) -> Unit,
    ) {
        val worker = if (delayedObserver) UnconfinedTestDispatcher(testScheduler) else StandardTestDispatcher(testScheduler)
        val provider = LimitedTranslation()
        val lifetime = TranslationEngineLifetime(
            CoroutineScope(backgroundScope.coroutineContext + worker),
            TranslationEngineRegistry { provider },
        )
        try {
            withModel(translationLifetime = lifetime, worker = worker) { fixture ->
                try {
                    fixture.recognition.original = provider.original
                    fixture.model.start()
                    runCurrent()
                    assertTrue(fixture.model.state.value.captureActive)
                    block(fixture, provider, lifetime)
                } finally {
                    provider.returnLimit.complete(Unit)
                    provider.returnFinalLimit.complete(Unit)
                    provider.finishPreparation.complete(Unit)
                }
            }
        } finally {
            lifetime.closeAndJoin()
        }
    }

    private fun TestScope.holdTranslationRecovery(fixture: Fixture, provider: LimitedTranslation) {
        fixture.capture.emit()
        runCurrent()
        assertEquals(provider.limit, fixture.owner.translation.preparation.value.lastFailure)
        provider.returnLimit.complete(Unit)
        runCurrent()
        assertEquals(1, provider.recoveries)
        assertTrue(fixture.owner.pipeline.translationInProgress.value)
        assertTrue(fixture.model.ready.value)
        assertFalse(fixture.model.state.value.captureActive)
        assertEquals(null, fixture.model.preparationFailure.value)
        assertEquals(null, fixture.model.state.value.transcripts.single().translation)
        assertTrue(fixture.output.spoken.isEmpty())
    }

    private fun assertNoTranslationRetry(fixture: Fixture, provider: LimitedTranslation) {
        assertEquals(listOf(provider.first, provider.middle), provider.inputs)
        assertFalse(fixture.owner.pipeline.translationInProgress.value)
        assertTrue(fixture.output.spoken.isEmpty())
        assertEquals(1, fixture.capture.starts)
    }

    @Test fun scheduledRecognitionRequiresExplicitForegroundRecheckAndNeverStartsOrDownloadsImplicitly() = runTest {
        withModel(configure = { it.recognition.readinessState.value = SpeechRecognitionReadiness.MISSING_LOCAL_MODEL }) { fixture ->
            assertFalse(fixture.model.ready.value)
            assertEquals(SpeechRecognitionReadiness.MISSING_LOCAL_MODEL, fixture.model.recognitionReadiness.value)
            assertEquals(0, fixture.recognition.installs)
            fixture.recognition.installedReadiness = SpeechRecognitionReadiness.SCHEDULED
            fixture.recognition.checkedReadiness = SpeechRecognitionReadiness.MISSING_LOCAL_MODEL
            val checksBeforePrepare = fixture.recognition.checks
            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(1, fixture.models.installs)
            assertEquals(1, fixture.recognition.installs)
            assertEquals(SpeechRecognitionReadiness.SCHEDULED, fixture.model.recognitionReadiness.value)
            assertEquals("Preparation must preserve scheduled download state until explicit recheck",
                checksBeforePrepare, fixture.recognition.checks)
            assertFalse(fixture.model.ready.value)
            fixture.model.start()
            runCurrent()
            assertEquals(0, fixture.capture.starts)
            fixture.model.leaveForeground()
            runCurrent()
            fixture.recognition.checkedReadiness = SpeechRecognitionReadiness.READY
            fixture.model.enterForeground()
            runCurrent()
            assertTrue(fixture.model.ready.value)
            assertEquals(1, fixture.recognition.installs)
            assertEquals(0, fixture.capture.starts)
            fixture.model.start()
            runCurrent()
            assertEquals(1, fixture.capture.starts)
        }
    }

    @Test fun unsupportedDownloadFailureAndLateReadinessCannotEnableStart() = runTest {
        withModel { fixture ->
            fixture.recognition.readinessState.value = SpeechRecognitionReadiness.UNSUPPORTED
            runCurrent()
            assertFalse(fixture.model.ready.value)
            fixture.model.recheckReadiness()
            runCurrent()
            fixture.model.start()
            runCurrent()
            assertEquals(0, fixture.capture.starts)
            fixture.recognition.installedReadiness = SpeechRecognitionReadiness.DOWNLOAD_FAILED
            fixture.recognition.checkedReadiness = SpeechRecognitionReadiness.MISSING_LOCAL_MODEL
            val checksBeforePrepare = fixture.recognition.checks
            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(SpeechRecognitionReadiness.DOWNLOAD_FAILED, fixture.model.recognitionReadiness.value)
            assertFalse(fixture.model.ready.value)
            assertEquals("Preparation must not erase the failed download outcome",
                checksBeforePrepare, fixture.recognition.checks)
            fixture.model.disposeAndJoin()
            fixture.recognition.readinessState.value = SpeechRecognitionReadiness.READY
            fixture.model.enterForeground()
            fixture.model.start()
            runCurrent()
            assertFalse(fixture.model.ready.value)
            assertEquals(0, fixture.capture.starts)
        }
    }

    @Test fun recognitionPhraseFailureSkipsTranslationAndOutputThenListeningContinues() = runTest {
        withModel { fixture ->
            fixture.model.start()
            runCurrent()
            fixture.recognition.failNext = true
            fixture.capture.emit()
            runCurrent()
            assertEquals(ConversationFailure.RECOGNITION_FAILED, fixture.model.state.value.transcripts.last().failure)
            assertEquals(ConversationPhase.LISTENING, fixture.model.state.value.phase)
            assertTrue(fixture.model.state.value.sessionActive)
            assertEquals(0, fixture.translation.translations)
            assertTrue(fixture.output.spoken.isEmpty())
            fixture.capture.emit()
            runCurrent()
            assertEquals(1, fixture.translation.translations)
            assertEquals(listOf("translation"), fixture.output.spoken)
            assertEquals(ConversationPhase.LISTENING, fixture.model.state.value.phase)
        }
    }

    @Test fun missingLocalVoiceBlocksPreparedSessionAndRecheckNeverStartsCapture() = runTest {
        withModel(configure = { it.output.readiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE }) { fixture ->
            assertFalse(fixture.model.ready.value)
            assertEquals(SpeechOutputReadiness.MISSING_LOCAL_VOICE, fixture.model.outputReadiness.value)
            fixture.model.start()
            fixture.model.prepareLanguages()
            runCurrent()
            assertFalse(fixture.model.ready.value)
            assertEquals(ConversationPreparation.ERROR, fixture.model.preparation.value)
            assertEquals(0, fixture.capture.starts)
            fixture.output.readiness = SpeechOutputReadiness.READY
            fixture.model.recheckReadiness()
            runCurrent()
            assertTrue(fixture.model.ready.value)
            assertEquals(0, fixture.capture.starts)
            fixture.model.start()
            runCurrent()
            assertEquals(1, fixture.capture.starts)
        }
    }

    @Test fun terminalPlaybackFailureRefreshesMissingVoiceAndPreservesTranslationWithoutRestart() = runTest {
        withModel { fixture ->
            fixture.output.failMissingOnSpeak = true
            fixture.model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            assertEquals(ConversationFailure.PLAYBACK_FAILED, fixture.model.state.value.failure)
            assertEquals("original", fixture.model.state.value.transcripts.last().original)
            assertEquals("translation", fixture.model.state.value.transcripts.last().translation)
            assertEquals(SpeechOutputReadiness.MISSING_LOCAL_VOICE, fixture.model.outputReadiness.value)
            assertFalse(fixture.model.ready.value)
            assertFalse(fixture.model.state.value.sessionActive)
            assertFalse(fixture.model.state.value.captureActive)
            assertEquals(1, fixture.capture.starts)
            fixture.model.enterForeground()
            fixture.model.start()
            runCurrent()
            assertEquals(1, fixture.capture.starts)
        }
    }

    @Test fun backgroundInterruptsBothOwnersSynchronouslyAndClearsSession() = runTest {
        withModel { fixture ->
            fixture.model.start()
            runCurrent()
            assertEquals(ConversationPhase.LISTENING, fixture.model.state.value.phase)
            val captureBefore = fixture.capture.interrupts
            val outputBefore = fixture.output.interrupts
            fixture.model.leaveForeground()
            assertEquals(captureBefore + 1, fixture.capture.interrupts)
            assertEquals(outputBefore + 1, fixture.output.interrupts)
            assertFalse(fixture.model.state.value.sessionActive)
            runCurrent()
            assertEquals(ConversationPhase.READY, fixture.model.state.value.phase)
            assertTrue(fixture.model.state.value.transcripts.isEmpty())
            fixture.model.start()
            runCurrent()
            assertEquals(1, fixture.capture.starts)
        }
    }

    @Test fun preparationAndSessionHoldRuntimeGateAndRefuseSave() = runTest {
        withModel(initiallyReady = false) { fixture ->
            fixture.translation.preparationGate = CompletableDeferred()
            fixture.model.prepareLanguages()
            runCurrent()
            assertTrue("Controller must be busy while preparation is in-flight", fixture.controller.busy.value)
            var savedDuringPrepare = false
            assertFalse(fixture.controller.saveIfIdle({ false }) { savedDuringPrepare = true })
            assertFalse(savedDuringPrepare)
            assertFalse(fixture.models.closed.isCompleted)
            assertFalse(fixture.recognition.closed)

            fixture.translation.preparationGate!!.complete(ModelAvailability.READY)
            runCurrent()
            assertTrue(fixture.model.ready.value)
            assertFalse("Controller must be idle when preparation completes", fixture.controller.busy.value)

            fixture.model.start()
            runCurrent()
            assertTrue("Controller must be busy during active session", fixture.controller.busy.value)
            var savedDuringSession = false
            assertFalse(fixture.controller.saveIfIdle({ true }) { savedDuringSession = true })
            assertFalse(savedDuringSession)

            fixture.model.stop()
            runCurrent()
            assertFalse("Controller must be idle after stop", fixture.controller.busy.value)
        }
    }

    @Test fun speechInstallationHoldsRuntimeGateAndRefusesSaveWithoutClosingOwner() = runTest {
        withModel(initiallyReady = false) { fixture ->
            val installationGate = CompletableDeferred<Unit>()
            fixture.models.installationGate = installationGate
            try {
                fixture.model.prepareLanguages()
                runCurrent()
                assertEquals(1, fixture.models.installs)
                assertEquals(0, fixture.translation.preparations)
                assertEquals(ConversationPreparation.INSTALLING, fixture.model.preparation.value)
                assertFalse(fixture.model.ready.value)
                assertTrue(fixture.controller.busy.value)
                var committed = false
                assertFalse(fixture.controller.saveIfIdle({ false }) { committed = true })
                assertFalse(committed)
                assertFalse(fixture.models.closed.isCompleted)
                assertFalse(fixture.recognition.closed)

                installationGate.complete(Unit)
                runCurrent()
                assertEquals(1, fixture.translation.preparations)
                assertEquals(ConversationPreparation.IDLE, fixture.model.preparation.value)
                assertTrue(fixture.model.ready.value)
                assertFalse(fixture.controller.busy.value)
                assertTrue(fixture.controller.saveIfIdle({ true }) { committed = true })
                assertTrue(committed)
                assertFalse(fixture.models.closed.isCompleted)
            } finally {
                installationGate.complete(Unit)
            }
        }
    }

    @Test fun installedTranslationInitializesOnEntryWithoutInstallOrCapture() = runTest {
        withModel(initiallyReady = false, configure = {
            it.models.ready = true
            it.translation.localInstalled = true
        }) { fixture ->
            assertTrue("Installed translation must initialize on initial Conversation entry", fixture.model.ready.value)
            assertEquals(1, fixture.translation.localPreparations)
            assertEquals(0, fixture.models.installs)
            assertEquals(0, fixture.recognition.installs)
            assertEquals(0, fixture.capture.starts)
        }
    }

    @Test fun localInitializationRequiresAllRequiredSpeechButNotDisabledOutput() = runTest {
        for (missing in listOf("models", "recognition", "output", "disabledOutput")) {
            withModel(initiallyReady = false, speechOutputEnabled = missing != "disabledOutput", configure = {
                it.models.ready = missing != "models"
                it.translation.localInstalled = true
                if (missing == "recognition") it.recognition.readinessState.value = SpeechRecognitionReadiness.MISSING_LOCAL_MODEL
                if (missing == "output" || missing == "disabledOutput") it.output.readiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE
            }) { fixture ->
                val expected = if (missing == "disabledOutput") 1 else 0
                assertEquals(missing, expected, fixture.translation.localPreparations)
                assertEquals(missing, expected == 1, fixture.model.ready.value)
                assertEquals(0, fixture.translation.preparations)
                assertEquals(0, fixture.models.installs)
                assertEquals(0, fixture.recognition.installs)
                assertEquals(0, fixture.capture.starts)
            }
        }
    }

    @Test fun missingLocalTranslationRemainsManualWithoutInstallOrCapture() = runTest {
        withModel(initiallyReady = false, configure = { it.models.ready = true }) { fixture ->
            assertFalse(fixture.model.ready.value)
            assertEquals(ConversationPreparation.IDLE, fixture.model.preparation.value)
            assertEquals(1, fixture.translation.localPreparations)
            fixture.model.recheckReadiness()
            fixture.model.start()
            runCurrent()
            assertEquals(1, fixture.translation.localPreparations)
            assertEquals(0, fixture.translation.preparations)
            assertEquals(0, fixture.models.installs)
            assertEquals(0, fixture.recognition.installs)
            assertEquals(0, fixture.capture.starts)
            fixture.model.prepareLanguages()
            runCurrent()
            assertTrue(fixture.model.ready.value)
            assertEquals(1, fixture.translation.preparations)
            assertEquals(1, fixture.models.installs)
            assertEquals(0, fixture.capture.starts)
        }
    }

    @Test fun typedLocalFailureDoesNotRetryOnReadinessOrOutputUpdatesAndManualPrepareRecovers() = runTest {
        for (failure in listOf(
            io.github.ngoroth.offlinetranslator.core.TranslationFailure.RuntimeLoad(),
            io.github.ngoroth.offlinetranslator.core.TranslationFailure.ArtifactCorrupt(),
        )) {
            withModel(initiallyReady = false, configure = {
                it.models.ready = true
                it.translation.localInstalled = true
                it.translation.localFailure = failure
            }) { fixture ->
                assertFalse(fixture.model.ready.value)
                assertEquals(ConversationPreparation.ERROR, fixture.model.preparation.value)
                assertEquals(failure, fixture.model.preparationFailure.value)
                assertEquals(1, fixture.translation.localPreparations)
                fixture.recognition.readinessState.value = SpeechRecognitionReadiness.MISSING_LOCAL_MODEL
                runCurrent()
                fixture.recognition.readinessState.value = SpeechRecognitionReadiness.READY
                fixture.models.models.value = listOf(SpeechModelStatus(
                    "test", "Test", "test", "test", 0L,
                    io.github.ngoroth.offlinetranslator.core.SpeechModelInstallState.READY,
                ))
                fixture.model.recheckReadiness()
                runCurrent()
                fixture.model.toggleSpeechOutput()
                runCurrent()
                fixture.model.toggleSpeechOutput()
                runCurrent()
                assertFalse(fixture.model.ready.value)
                assertEquals(1, fixture.translation.localPreparations)
                assertEquals(failure, fixture.model.preparationFailure.value)
                assertEquals(0, fixture.models.installs)
                assertEquals(0, fixture.translation.preparations)
                assertEquals(0, fixture.capture.starts)
                fixture.model.prepareLanguages()
                runCurrent()
                assertTrue(fixture.model.ready.value)
                assertEquals(ConversationPreparation.IDLE, fixture.model.preparation.value)
                assertEquals(null, fixture.model.preparationFailure.value)
                assertEquals(1, fixture.translation.localPreparations)
                assertEquals(1, fixture.translation.preparations)
            }
        }
    }

    @Test fun foregroundEntryRetriesLocalFailureOnceAndDuplicateEntryDoesNotRetry() = runTest {
        withModel(initiallyReady = false, configure = {
            it.models.ready = true
            it.translation.localInstalled = true
            it.translation.localFailure = io.github.ngoroth.offlinetranslator.core.TranslationFailure.RuntimeLoad()
        }) { fixture ->
            fixture.model.enterForeground()
            fixture.model.enterForeground()
            runCurrent()
            assertEquals(1, fixture.translation.localPreparations)
            fixture.model.leaveForeground()
            runCurrent()
            fixture.translation.localFailure = null
            fixture.model.enterForeground()
            fixture.model.enterForeground()
            runCurrent()
            assertTrue(fixture.model.ready.value)
            assertEquals(2, fixture.translation.localPreparations)
            assertEquals(0, fixture.translation.preparations)
            assertEquals(0, fixture.models.installs)
            assertEquals(0, fixture.capture.starts)
        }
    }

    @Test fun cancelledLocalInitializationCannotPublishLateReadyOrErrorAndReentryWaits() = runTest {
        for (failure in listOf(null, io.github.ngoroth.offlinetranslator.core.TranslationFailure.RuntimeLoad())) {
            withModel(initiallyReady = false, configure = {
                it.models.ready = true
                it.translation.localInstalled = true
                it.translation.localGate = CompletableDeferred()
                it.translation.localFailure = failure
            }) { fixture ->
                assertEquals(ConversationPreparation.TRANSLATION, fixture.model.preparation.value)
                assertFalse(fixture.model.ready.value)
                fixture.model.enterForeground()
                fixture.model.leaveForeground()
                runCurrent()
                assertFalse(fixture.model.ready.value)
                assertEquals(null, fixture.model.preparationFailure.value)
                fixture.model.enterForeground()
                fixture.model.enterForeground()
                runCurrent()
                assertEquals(1, fixture.translation.localPreparations)
                fixture.translation.localGate!!.complete(Unit)
                runCurrent()
                assertEquals(2, fixture.translation.localPreparations)
                assertEquals(failure == null, fixture.model.ready.value)
                assertEquals(failure, fixture.model.preparationFailure.value)
                assertEquals(0, fixture.capture.starts)
            }
        }
    }

    @Test fun backgroundedLocalInitializationCannotPublishLateReadyOrError() = runTest {
        for (failure in listOf(null, io.github.ngoroth.offlinetranslator.core.TranslationFailure.RuntimeLoad())) {
            withModel(initiallyReady = false, configure = {
                it.models.ready = true
                it.translation.localInstalled = true
                it.translation.localGate = CompletableDeferred()
                it.translation.localFailure = failure
            }) { fixture ->
                assertEquals(ConversationPreparation.TRANSLATION, fixture.model.preparation.value)
                fixture.model.leaveForeground()
                runCurrent()
                fixture.translation.localGate!!.complete(Unit)
                runCurrent()
                assertFalse(fixture.model.ready.value)
                assertEquals(null, fixture.model.preparationFailure.value)
                assertFalse(fixture.model.preparation.value == ConversationPreparation.ERROR)
                assertEquals(1, fixture.translation.localPreparations)
                assertEquals(0, fixture.models.installs)
                assertEquals(0, fixture.capture.starts)
            }
        }
    }

    @Test fun disposalAndReplacementWaitForLocalInitializationAndRejectLateReadyOrError() = runTest {
        for (failure in listOf(null, io.github.ngoroth.offlinetranslator.core.TranslationFailure.RuntimeLoad())) {
            withModel(initiallyReady = false, configure = {
                it.models.ready = true
                it.translation.localInstalled = true
                it.translation.localGate = CompletableDeferred()
                it.translation.localFailure = failure
            }) { fixture ->
                assertEquals(ConversationPreparation.TRANSLATION, fixture.model.preparation.value)
                val disposal = async { fixture.model.disposeAndJoin() }
                runCurrent()
                val replacement = async {
                    fixture.controller.replace {
                        ConversationRuntimeOwner(
                            config = fixture.owner.config,
                            models = FakeModels(true), capture = FakeCapture(), recognition = FakeRecognition(),
                            translation = FakeTranslation(true), output = FakeOutput(),
                            scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
                        )
                    }
                }
                runCurrent()
                assertFalse(disposal.isCompleted)
                assertFalse(replacement.isCompleted)
                assertEquals(0, fixture.translation.closes)
                assertEquals(0, fixture.capture.closes)
                assertFalse(fixture.model.ready.value)
                fixture.translation.localGate!!.complete(Unit)
                disposal.await()
                val nextOwner = replacement.await()
                try {
                    fixture.model.recheckReadiness()
                    fixture.model.enterForeground()
                    fixture.model.prepareLanguages()
                    fixture.model.start()
                    runCurrent()
                    assertFalse(fixture.model.hasCurrentOwner)
                    assertFalse(fixture.model.ready.value)
                    assertEquals(null, fixture.model.preparationFailure.value)
                    assertFalse(fixture.model.preparation.value == ConversationPreparation.ERROR)
                    assertEquals(1, fixture.translation.localPreparations)
                    assertEquals(1, fixture.translation.closes)
                    assertEquals(0, fixture.capture.starts)
                    assertTrue(fixture.controller.isCurrent(nextOwner))
                } finally {
                    fixture.controller.release(nextOwner)
                }
            }
        }
    }

    @Test fun onePreparationActionRequiresSpeechAndTranslationReadiness() = runTest {
        withModel(initiallyReady = false) { fixture ->
            fixture.translation.preparationGate = CompletableDeferred()
            fixture.model.prepareLanguages()
            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(1, fixture.models.installs)
            assertEquals(1, fixture.translation.preparations)
            assertEquals(ConversationPreparation.TRANSLATION, fixture.model.preparation.value)
            assertFalse(fixture.model.ready.value)
            fixture.model.start()
            runCurrent()
            assertEquals(0, fixture.capture.starts)
            fixture.translation.preparationGate!!.complete(ModelAvailability.READY)
            runCurrent()
            assertTrue(fixture.model.ready.value)
            assertEquals(ConversationPreparation.IDLE, fixture.model.preparation.value)
        }
    }

    @Test fun failedOrIncompletePreparationCannotEnableAConversation() = runTest {
        withModel(initiallyReady = false) { fixture ->
            fixture.models.installFailure = true
            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(ConversationPreparation.ERROR, fixture.model.preparation.value)
            assertFalse(fixture.model.ready.value)
            assertEquals(0, fixture.translation.preparations)
            fixture.models.installFailure = false
            fixture.models.readyAfterInstall = false
            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(ConversationPreparation.ERROR, fixture.model.preparation.value)
            fixture.model.start()
            runCurrent()
            assertEquals(0, fixture.capture.starts)
        }
    }

    @Test fun translationPreparationFailureDoesNotEnableInstalledSpeechResources() = runTest {
        withModel(initiallyReady = false) { fixture ->
            fixture.translation.preparationGate = CompletableDeferred(ModelAvailability.MISSING)
            fixture.model.prepareLanguages()
            runCurrent()
            assertTrue(fixture.models.ready)
            assertEquals(ConversationPreparation.ERROR, fixture.model.preparation.value)
            assertFalse(fixture.model.ready.value)
            fixture.model.start()
            runCurrent()
            assertEquals(0, fixture.capture.starts)
        }
    }

    @Test fun damagedResourcesFoundAtStartRevokeReadinessAndRequirePreparation() = runTest {
        withModel { fixture ->
            fixture.models.ready = false
            fixture.model.start()
            runCurrent()
            assertEquals(ConversationFailure.MODELS_MISSING, fixture.model.state.value.failure)
            assertFalse(fixture.model.ready.value)
            assertFalse(fixture.model.state.value.sessionActive)
            assertEquals(0, fixture.capture.starts)
            fixture.model.prepareLanguages()
            runCurrent()
            assertTrue(fixture.model.ready.value)
            fixture.model.start()
            runCurrent()
            assertEquals(1, fixture.capture.starts)
        }
    }

    @Test fun stopDuringNativeWarmupPreventsTheFirstMicrophoneSample() = runTest {
        withModel { fixture ->
            fixture.recognition.preparationGate = CompletableDeferred()
            fixture.model.start()
            runCurrent()
            assertEquals(ConversationPhase.PREPARING, fixture.model.state.value.phase)
            fixture.model.stop()
            assertFalse(fixture.model.state.value.sessionActive)
            fixture.recognition.preparationGate!!.complete(Unit)
            runCurrent()
            assertEquals(0, fixture.capture.starts)
            assertTrue(fixture.output.spoken.isEmpty())
        }
    }

    @Test fun permissionRevocationStopsBothOwnersWithoutWaitingForTheWorker() = runTest {
        withModel { fixture ->
            fixture.model.start()
            runCurrent()
            val captureBefore = fixture.capture.interrupts
            val outputBefore = fixture.output.interrupts
            fixture.model.permissionDenied()
            assertTrue(fixture.model.permissionDenied.value)
            assertEquals(captureBefore + 1, fixture.capture.interrupts)
            assertEquals(outputBefore + 1, fixture.output.interrupts)
            assertFalse(fixture.model.state.value.sessionActive)
            runCurrent()
        }
    }

    @Test fun stopAndPermissionLossDiscardQueuedPartsAndRejectTheLateTerminalEvenAfterRestart() = runTest {
        for (permissionLost in listOf(false, true)) withModel { fixture ->
            val model = fixture.model
            model.start()
            runCurrent()
            val opening = holdPart(fixture)
            assertEquals(ConversationSpeechAdmission.ACCEPTED, opening.offerPart(96_000, part, ConversationSpeechCut.FORCED))
            val interrupts = fixture.capture.interrupts
            if (permissionLost) model.permissionDenied() else model.stop()
            assertEquals(permissionLost, model.permissionDenied.value)
            assertTrue(fixture.capture.interrupts > interrupts)
            assertFalse(model.state.value.sessionActive)
            assertFalse(model.state.value.captureActive)
            runCurrent()
            assertFalse(model.canStart)
            assertFalse(fixture.screen.keepScreenOn)
            fixture.recognition.recognitionGate!!.complete(Unit)
            runCurrent()
            assertTrue(model.canStart)
            assertEquals(1, fixture.capture.starts)
            model.start()
            runCurrent()
            opening.onTerminal(192_000, SpeechSegment.fromPcm(shortArrayOf(18)))
            assertEquals(ConversationSpeechAdmission.REVOKED, opening.offerPart(192_000, part, ConversationSpeechCut.FORCED))
            runCurrent()
            assertEquals(2, fixture.capture.starts)
            assertTrue(model.state.value.captureActive)
            assertTrue(model.state.value.transcripts.isEmpty())
            assertEquals(1, fixture.recognition.recognitions)
            assertEquals(0, fixture.translation.translations)
            assertTrue(fixture.output.spoken.isEmpty())
        }
    }

    @Test fun backgroundClearsTheLastTurnAndJoinsTheActivePartBeforeForegroundReadiness() = runTest {
        withModel { fixture ->
            val model = fixture.model
            model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            val previous = model.state.value.transcripts.single()
            val opening = holdPart(fixture)
            assertEquals(listOf(previous), model.state.value.transcripts)
            model.leaveForeground()
            assertFalse(model.state.value.captureActive)
            assertFalse(fixture.screen.keepScreenOn)
            model.enterForeground()
            runCurrent()
            assertFalse(model.ready.value)
            opening.onTerminal(96_000, SpeechSegment.fromPcm(shortArrayOf(18)))
            fixture.recognition.recognitionGate!!.complete(Unit)
            runCurrent()
            assertTrue(model.canStart)
            assertFalse(model.state.value.sessionActive)
            assertTrue(model.state.value.transcripts.isEmpty())
            assertEquals(2, fixture.capture.starts)
            assertEquals(2, fixture.recognition.recognitions)
            assertEquals(1, fixture.translation.translations)
            assertEquals(listOf("translation"), fixture.output.spoken)
        }
    }

    @Test fun muteDuringAnActivePartKeepsCaptureActiveAndPublishesOneSilentTranslation() = runTest {
        withModel { fixture ->
            val model = fixture.model
            model.start()
            runCurrent()
            val opening = holdPart(fixture)
            model.toggleSpeechOutput()
            runCurrent()
            assertFalse(fixture.preference.saved)
            assertTrue(model.state.value.captureActive)
            fixture.recognition.recognitionGate!!.complete(Unit)
            runCurrent()
            assertTrue(model.state.value.transcripts.isEmpty())
            assertEquals(0, fixture.translation.translations)
            opening.onTerminal(96_000, SpeechSegment.fromPcm(shortArrayOf(18)))
            runCurrent()
            val row = model.state.value.transcripts.single()
            assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
            assertEquals("original original", row.original)
            assertEquals("translation", row.translation)
            assertEquals(1, fixture.translation.translations)
            assertTrue(fixture.output.spoken.isEmpty())
            assertTrue(model.state.value.captureActive)
            assertEquals(2, fixture.capture.starts)
        }
    }

    private val part by lazy { SpeechSegment.fromPcm(ShortArray(96_000) { 17 }) }

    private fun TestScope.holdPart(fixture: Fixture, startSample: Long = 0): ConversationSpeechCaptureListener {
        val recognized = fixture.recognition.recognitions
        fixture.recognition.recognitionGate = CompletableDeferred()
        val opening = fixture.capture.conversationListener
        assertEquals(ConversationSpeechAdmission.ACCEPTED, opening.offerPart(startSample, part, ConversationSpeechCut.QUIET))
        runCurrent()
        assertEquals(recognized + 1, fixture.recognition.recognitions)
        assertEquals(ConversationPhase.LISTENING, fixture.model.state.value.phase)
        assertTrue(fixture.model.state.value.captureActive)
        assertTrue(fixture.screen.keepScreenOn)
        return opening
    }

    @Test fun stopDuringExhaustionFreezesTheSettledTextAndRejectsStartAndSettingsUntilDrainRevocation() = runTest {
        withModel { fixture ->
            val opening = holdDrain(fixture)
            val model = fixture.model
            val recovered = model.state.value.transcripts.single()
            assertEquals("original", recovered.original)
            assertEquals(ConversationTranscriptStatus.INCOMPLETE, recovered.status)
            assertEquals(ConversationFailure.SPEECH_TOO_LONG, recovered.failure)
            assertFalse(model.canStart)
            model.start()
            model.prepareLanguages()
            assertEquals(0, fixture.models.installs)
            assertFalse(fixture.controller.saveIfIdle({ true }) { error("Settings admitted during drain") })
            model.stop()
            assertFalse(model.state.value.sessionActive)
            runCurrent()
            assertFalse(model.canStart)
            fixture.recognition.recognitionGate!!.complete(Unit)
            runCurrent()
            assertEquals(recovered, model.state.value.transcripts.single())
            assertTrue(model.canStart)
            model.start()
            runCurrent()
            opening.onFailure(SpeechCaptureFailure.READ_FAILED)
            runCurrent()
            assertTrue(model.state.value.transcripts.isEmpty())
            assertTrue(model.state.value.captureActive)
            assertEquals(2, fixture.capture.starts)
            assertEquals(2, fixture.recognition.recognitions)
            assertEquals(0, fixture.translation.translations)
            assertTrue(fixture.output.spoken.isEmpty())
        }
    }

    @Test fun failedReaderReleaseKeepsOnlySettledTextAndBlocksRestartUntilDisposal() = runTest {
        val failure = IllegalStateException("Reader release failed")
        withModel(expectedDisposalFailure = failure) { fixture ->
            val model = fixture.model
            model.start()
            runCurrent()
            val opening = fixture.capture.conversationListener
            assertEquals(ConversationSpeechAdmission.ACCEPTED, opening.offerPart(0, part, ConversationSpeechCut.QUIET))
            runCurrent()
            fixture.capture.stopFailure = failure
            opening.onTerminal(96_000, part, failure = ConversationFailure.CAPTURE_FAILED)
            runCurrent()
            val row = model.state.value.transcripts.single()
            assertEquals(ConversationTranscriptStatus.INCOMPLETE, row.status)
            assertEquals("original", row.original)
            assertEquals(ConversationFailure.CAPTURE_FAILED, model.state.value.failure)
            assertFalse(model.state.value.sessionActive)
            assertFalse(model.ready.value)
            assertFalse(model.canStart)
            model.prepareLanguages()
            model.start()
            runCurrent()
            assertEquals(row, model.state.value.transcripts.single())
            assertEquals(0, fixture.models.installs)
            assertEquals(1, fixture.capture.starts)
            assertEquals(1, fixture.recognition.recognitions)
            assertTrue(fixture.output.spoken.isEmpty())
        }
    }

    @Test fun stopJoinsPendingRecognitionBeforeRestartAndRejectsTheMatchingLateTerminal() = runTest {
        withModel(recognition = JoinedRecognition()) { fixture ->
            val opening = holdPending(fixture)
            val model = fixture.model
            model.stop()
            assertFalse(model.state.value.sessionActive)
            runCurrent()
            assertFalse(model.canStart)
            fixture.recognition.recognitionGate!!.complete(Unit)
            runCurrent()
            assertTrue(model.canStart)
            model.start()
            runCurrent()
            opening.onTerminal(0, part)
            runCurrent()
            assertTrue(model.state.value.captureActive)
            assertTrue(model.state.value.transcripts.isEmpty())
            assertEquals(1, fixture.recognition.recognitions)
            assertEquals(0, fixture.translation.translations)
            assertTrue(fixture.output.spoken.isEmpty())
        }
    }

    @Test fun foregroundReentryWaitsForDrainAndPendingRecognitionAndClearsPrivateText() = runTest {
        for (pending in listOf(false, true)) withModel(recognition = JoinedRecognition()) { fixture ->
            val opening = if (pending) holdPending(fixture) else holdDrain(fixture)
            val model = fixture.model
            model.leaveForeground()
            assertFalse(model.state.value.sessionActive)
            assertFalse(fixture.screen.keepScreenOn)
            model.enterForeground()
            runCurrent()
            assertFalse(model.canStart)
            assertFalse(model.ready.value)
            assertEquals(ConversationSpeechAdmission.REVOKED, opening.offerPart(0, part, ConversationSpeechCut.QUIET))
            fixture.recognition.recognitionGate!!.complete(Unit)
            runCurrent()
            assertTrue(model.canStart)
            assertTrue(model.state.value.transcripts.isEmpty())
            assertEquals(1, fixture.capture.starts)
            assertEquals(if (pending) 1 else 2, fixture.recognition.recognitions)
            assertEquals(0, fixture.translation.translations)
            assertTrue(fixture.output.spoken.isEmpty())
        }
    }

    @Test fun replacementWaitsForDrainAndPendingRecognitionBeforeDisposalOrSuccessorCapture() = runTest {
        for (pending in listOf(false, true)) withModel(recognition = JoinedRecognition()) { fixture ->
            val opening = if (pending) holdPending(fixture) else holdDrain(fixture)
            val replacement = async { replaceOwner(fixture) }
            runCurrent()
            assertFalse(fixture.model.state.value.sessionActive)
            assertFalse(replacement.isCompleted)
            assertFalse(fixture.recognition.closed)
            assertEquals(0, fixture.capture.closes)
            fixture.recognition.recognitionGate!!.complete(Unit)
            val successor = replacement.await()
            try {
                runCurrent()
                assertTrue(fixture.recognition.closed)
                assertTrue(fixture.model.state.value.transcripts.isEmpty())
                successor.start()
                runCurrent()
                opening.onTerminal(0, part)
                runCurrent()
                assertTrue(successor.state.value.captureActive)
                assertTrue(successor.state.value.transcripts.isEmpty())
                assertEquals(if (pending) 1 else 2, fixture.recognition.recognitions)
                assertEquals(0, fixture.translation.translations)
                assertTrue(fixture.output.spoken.isEmpty())
            } finally {
                successor.disposeAndJoin()
            }
        }
    }

    private fun TestScope.holdPending(fixture: Fixture): ConversationSpeechCaptureListener {
        fixture.model.start()
        runCurrent()
        fixture.recognition.recognitionGate = CompletableDeferred()
        val opening = fixture.capture.conversationListener
        assertTrue(opening.offerPendingSegment(0, part))
        runCurrent()
        assertEquals(1, fixture.recognition.recognitions)
        assertTrue(fixture.model.state.value.captureActive)
        assertTrue(fixture.model.state.value.transcripts.isEmpty())
        return opening
    }

    private fun TestScope.holdDrain(fixture: Fixture): ConversationSpeechCaptureListener {
        fixture.model.start()
        runCurrent()
        val opening = fixture.capture.conversationListener
        assertEquals(ConversationSpeechAdmission.ACCEPTED, opening.offerPart(0, part, ConversationSpeechCut.QUIET))
        runCurrent()
        holdPart(fixture, 96_000)
        var start = 192_000L
        repeat(8_388_608 / part.sampleCount) {
            assertEquals(ConversationSpeechAdmission.ACCEPTED, opening.offerPart(start, part, ConversationSpeechCut.FORCED))
            start += part.sampleCount
        }
        assertEquals(ConversationSpeechAdmission.EXHAUSTED, opening.offerPart(start, part, ConversationSpeechCut.FORCED))
        opening.onTerminal(start, part, failure = ConversationFailure.SPEECH_TOO_LONG)
        runCurrent()
        assertEquals(ConversationPhase.DRAINING, fixture.model.state.value.phase)
        assertTrue(fixture.model.state.value.sessionActive)
        assertFalse(fixture.model.state.value.captureActive)
        assertTrue(fixture.controller.busy.value)
        assertTrue(fixture.screen.keepScreenOn)
        return opening
    }

    private suspend fun TestScope.replaceOwner(fixture: Fixture): ConversationViewModel {
        val owner = fixture.controller.replace {
            ConversationRuntimeOwner(
                config = fixture.owner.config,
                models = FakeModels(true), capture = FakeCapture(), recognition = FakeRecognition(),
                translation = FakeTranslation(true), output = FakeOutput(),
                scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            )
        }
        return ConversationViewModel(owner, fixture.controller, saveSpeechOutput = { _, _ -> true })
    }

    @Test fun disposalAwaitersAndDisposeShareRecognitionAndCaptureBarriers() = runTest {
        withModel { fixture ->
            fixture.recognition.recognitionGate = CompletableDeferred()
            fixture.capture.closeGate = CompletableDeferred()
            fixture.recognition.closeGate = CompletableDeferred()
            fixture.model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            assertEquals(ConversationPhase.UNDERSTANDING, fixture.model.state.value.phase)
            val first = async { fixture.model.disposeAndJoin() }
            val second = async { fixture.model.disposeAndJoin() }
            runCurrent()
            fixture.model.dispose()
            assertFalse(first.isCompleted)
            assertFalse(second.isCompleted)
            assertFalse(fixture.capture.closeStarted.isCompleted)
            assertFalse(fixture.recognition.closed)
            assertFalse(fixture.models.closed.isCompleted)
            fixture.recognition.recognitionGate!!.complete(Unit)
            fixture.capture.closeStarted.await()
            assertFalse(first.isCompleted)
            assertFalse(second.isCompleted)
            assertEquals(1, fixture.capture.closes)
            assertFalse(fixture.models.closed.isCompleted)
            fixture.capture.closeGate!!.complete(Unit)
            fixture.recognition.closeStarted.await()
            assertFalse(first.isCompleted)
            assertFalse(second.isCompleted)
            assertEquals(1, fixture.recognition.closes)
            assertFalse(fixture.models.closed.isCompleted)
            fixture.recognition.closeGate!!.complete(Unit)
            first.await()
            second.await()
            fixture.model.disposeAndJoin()
            assertEquals(1, fixture.capture.closes)
            assertEquals(1, fixture.recognition.closes)
            assertEquals(1, fixture.output.closes)
            assertEquals(1, fixture.translation.closes)
            assertEquals(1, fixture.models.closes)
            assertFalse(fixture.controller.teardownFailed.value)
            assertTrue(fixture.output.spoken.isEmpty())
            assertTrue(fixture.model.state.value.transcripts.isEmpty())
        }
    }

    @Test fun cancelledDisposalAwaiterDoesNotAbandonIndependentNativeCleanup() = runTest {
        withModel { fixture ->
            fixture.capture.closeGate = CompletableDeferred()
            val cancelledAwaiter = async { fixture.model.disposeAndJoin() }
            runCurrent()
            fixture.capture.closeStarted.await()
            cancelledAwaiter.cancelAndJoin()
            assertTrue(cancelledAwaiter.isCancelled)
            assertFalse(fixture.models.closed.isCompleted)
            val survivingAwaiter = async { fixture.model.disposeAndJoin() }
            runCurrent()
            assertFalse(survivingAwaiter.isCompleted)
            assertEquals(1, fixture.capture.closes)
            fixture.capture.closeGate!!.complete(Unit)
            survivingAwaiter.await()
            assertEquals(1, fixture.capture.closes)
            assertEquals(1, fixture.recognition.closes)
            assertEquals(1, fixture.models.closes)
            assertFalse(fixture.controller.teardownFailed.value)
            assertTrue(fixture.output.spoken.isEmpty())
            assertTrue(fixture.model.state.value.transcripts.isEmpty())
        }
    }

    @Test fun disposalCancelsAndJoinsReadinessBeforeClosingResources() = runTest {
        withModel(configure = { fixture ->
            fixture.models.readinessGate = CompletableDeferred()
            fixture.models.readinessExitGate = CompletableDeferred()
        }) { fixture ->
            assertEquals(ConversationPreparation.CHECKING, fixture.model.preparation.value)
            val disposal = async { fixture.model.disposeAndJoin() }
            runCurrent()
            fixture.models.readinessExiting.await()
            assertFalse(disposal.isCompleted)
            assertFalse(fixture.models.readinessFinished)
            assertFalse(fixture.capture.closeStarted.isCompleted)
            assertFalse(fixture.models.closed.isCompleted)
            fixture.models.readinessExitGate!!.complete(Unit)
            disposal.await()
            assertTrue(fixture.models.readinessFinished)
            assertFalse(fixture.model.ready.value)
            assertEquals(1, fixture.capture.closes)
            assertEquals(1, fixture.models.closes)
        }
    }

    @Test fun disposalCancelsAndJoinsPreparationBeforeClosingResources() = runTest {
        withModel(initiallyReady = false) { fixture ->
            fixture.translation.preparationGate = CompletableDeferred()
            fixture.translation.preparationExitGate = CompletableDeferred()
            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(ConversationPreparation.TRANSLATION, fixture.model.preparation.value)
            val disposal = async { fixture.model.disposeAndJoin() }
            runCurrent()
            fixture.translation.preparationExiting.await()
            assertFalse(disposal.isCompleted)
            assertFalse(fixture.translation.preparationFinished)
            assertFalse(fixture.capture.closeStarted.isCompleted)
            assertFalse(fixture.models.closed.isCompleted)
            fixture.translation.preparationExitGate!!.complete(Unit)
            disposal.await()
            assertTrue(fixture.translation.preparationFinished)
            assertFalse(fixture.model.ready.value)
            assertEquals(1, fixture.translation.closes)
            assertEquals(1, fixture.models.closes)
        }
    }

    @Test fun actualCloseFailureIsSharedByEveryDisposalAwaitAndPoisonsController() = runTest {
        val failure = IllegalStateException("Native capture close failed")
        withModel(expectedDisposalFailure = failure) { fixture ->
            fixture.capture.closeGate = CompletableDeferred()
            fixture.capture.closeFailure = failure
            val first = async { runCatching { fixture.model.disposeAndJoin() } }
            val second = async { runCatching { fixture.model.disposeAndJoin() } }
            runCurrent()
            fixture.capture.closeStarted.await()
            assertFalse(first.isCompleted)
            assertFalse(second.isCompleted)
            assertFalse(fixture.controller.teardownFailed.value)
            fixture.capture.closeGate!!.complete(Unit)
            assertFailureSemantics(failure, first.await().exceptionOrNull())
            assertFailureSemantics(failure, second.await().exceptionOrNull())
            assertFailureSemantics(failure, runCatching { fixture.model.disposeAndJoin() }.exceptionOrNull())
            fixture.model.dispose()
            assertTrue(fixture.controller.teardownFailed.value)
            assertTrue(fixture.controller.busy.value)
            assertEquals(1, fixture.capture.closes)
            assertEquals(1, fixture.output.closes)
            assertEquals(1, fixture.recognition.closes)
            assertEquals(1, fixture.translation.closes)
            assertEquals(1, fixture.models.closes)
            assertTrue(fixture.output.spoken.isEmpty())
            assertTrue(fixture.model.state.value.transcripts.isEmpty())
        }
    }

    @Test fun backgroundDuringPlaybackInterruptsOutputAndDoesNotAutomaticallyRestart() = runTest {
        withModel { fixture ->
            fixture.output.playbackGate = CompletableDeferred()
            fixture.model.start()
            runCurrent()
            fixture.capture.emit()
            runCurrent()
            assertEquals(ConversationPhase.SPEAKING, fixture.model.state.value.phase)
            assertFalse(fixture.model.state.value.captureActive)
            val captureBefore = fixture.capture.interrupts
            val outputBefore = fixture.output.interrupts
            fixture.model.leaveForeground()
            assertEquals(captureBefore + 1, fixture.capture.interrupts)
            assertEquals(outputBefore + 1, fixture.output.interrupts)
            assertFalse(fixture.model.state.value.sessionActive)
            fixture.output.playbackGate!!.complete(Unit)
            runCurrent()
            assertTrue(fixture.model.state.value.transcripts.isEmpty())
            fixture.model.enterForeground()
            runCurrent()
            assertEquals(1, fixture.capture.starts)
            fixture.model.start()
            runCurrent()
            assertEquals(2, fixture.capture.starts)
        }
    }

    @Test fun disposedOwnerIgnoresLateRouteAndPermissionCallbacks() = runTest {
        withModel { fixture ->
            fixture.model.start()
            runCurrent()
            fixture.model.dispose()
            runCurrent()
            fixture.models.closed.await()
            val captureInterrupts = fixture.capture.interrupts
            val outputInterrupts = fixture.output.interrupts
            fixture.model.stop()
            fixture.model.leaveForeground()
            fixture.model.permissionDenied()
            fixture.model.enterForeground()
            fixture.model.start()
            fixture.model.prepareLanguages()
            runCurrent()
            assertEquals(captureInterrupts, fixture.capture.interrupts)
            assertEquals(outputInterrupts, fixture.output.interrupts)
            assertEquals(1, fixture.capture.starts)
            assertEquals(0, fixture.models.installs)
            assertTrue(fixture.model.state.value.transcripts.isEmpty())
        }
    }

    @Test fun retainedTranslationMissingStopsCaptureAndOldFailureCannotDisableSuccessor() = runTest {
        withModel { fixture ->
            fixture.model.start()
            runCurrent()
            val interrupts = fixture.capture.interrupts
            fixture.translation.preparation.value = TranslationPreparationState(TranslationPreparationPhase.MISSING)
            runCurrent()
            assertFalse(fixture.model.ready.value)
            assertFalse(fixture.model.state.value.captureActive)
            assertTrue(fixture.capture.interrupts > interrupts)
            val successor = replaceOwner(fixture)
            try {
                runCurrent()
                val oldPreparation = fixture.model.preparation.value
                fixture.translation.preparation.value = TranslationPreparationState(
                    TranslationPreparationPhase.FAILED,
                    lastFailure = io.github.ngoroth.offlinetranslator.core.TranslationFailure.Memory(),
                )
                runCurrent()
                assertTrue(successor.ready.value)
                assertEquals(oldPreparation, fixture.model.preparation.value)
                assertEquals(null, fixture.model.preparationFailure.value)
            } finally {
                successor.disposeAndJoin()
            }
        }
    }

    private fun assertFailureSemantics(expected: Throwable, actual: Throwable?) {
        assertEquals(expected.javaClass, actual?.javaClass)
        val rootCause = generateSequence(actual) { it.cause }.lastOrNull()
        assertEquals(expected.javaClass, rootCause?.javaClass)
        assertEquals(expected.message, rootCause?.message)
    }

    private suspend fun TestScope.withModel(
        initiallyReady: Boolean = true,
        speechOutputBackend: SpeechOutputBackend = SpeechOutputBackend.SYSTEM_OFFLINE,
        speechOutputEnabled: Boolean = true,
        expectedDisposalFailure: Throwable? = null,
        supportsArtifactUpdate: Boolean = false,
        translationLifetime: TranslationEngineLifetime? = null,
        worker: CoroutineDispatcher? = null,
        recognition: FakeRecognition = FakeRecognition(),
        configure: (Fixture) -> Unit = {},
        block: suspend TestScope.(Fixture) -> Unit,
    ) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val fixture = createFixture(initiallyReady, worker ?: dispatcher, speechOutputBackend, speechOutputEnabled,
            supportsArtifactUpdate, translationLifetime, recognition)
        configure(fixture)
        try {
            runCurrent()
            block(fixture)
        } finally {
            fixture.recognition.recognitionGate?.complete(Unit)
            fixture.recognition.closeGate?.complete(Unit)
            fixture.capture.closeGate?.complete(Unit)
            fixture.models.readinessExitGate?.complete(Unit)
            fixture.translation.preparationExitGate?.complete(Unit)
            fixture.translation.localGate?.complete(Unit)
            fixture.translation.updateGate?.complete(Unit)
            fixture.preference.gate?.complete(Unit)
            fixture.output.prepareGate?.complete(Unit)
            fixture.output.playbackGate?.complete(Unit)
            try {
                val cleanupFailure = runCatching { fixture.model.disposeAndJoin() }.exceptionOrNull()
                if (expectedDisposalFailure == null) {
                    cleanupFailure?.let { throw it }
                } else {
                    assertFailureSemantics(expectedDisposalFailure, cleanupFailure)
                }
            } finally {
                fixture.observationJob.cancelAndJoin()
                Dispatchers.resetMain()
            }
        }
    }

    private suspend fun createFixture(
        initiallyReady: Boolean,
        dispatcher: CoroutineDispatcher,
        speechOutputBackend: SpeechOutputBackend,
        speechOutputEnabled: Boolean,
        supportsArtifactUpdate: Boolean,
        translationLifetime: TranslationEngineLifetime?,
        recognition: FakeRecognition,
    ): Fixture {
        val observationJob = SupervisorJob()
        val scope = CoroutineScope(dispatcher + observationJob)
        val controller = RuntimeOwnerController(scope)
        val models = FakeModels(initiallyReady)
        val capture = FakeCapture()
        val translation = FakeTranslation(initiallyReady, supportsArtifactUpdate)
        val output = FakeOutput()
        val config = ConversationSessionConfig(
            languages = listOf(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH),
            engineId = if (translationLifetime == null) "test" else "mozilla",
            vadModelId = "vad",
            vadMinSilenceMs = 900,
            ttsSpeedPercent = 100,
            speechOutputBackend = speechOutputBackend,
            speechRecognitionBackend = if (recognition is JoinedRecognition) SpeechRecognitionBackend.TINY_ASR
                else SpeechRecognitionBackend.SYSTEM_OFFLINE,
        )
        val owner = controller.replace {
            ConversationRuntimeOwner(
                config = config,
                models = models,
                capture = capture,
                recognition = recognition,
                translation = translationLifetime?.lease(config.engineId, config.pairs) ?: translation,
                output = output,
                scope = CoroutineScope(dispatcher + SupervisorJob()),
                speechOutputEnabled = speechOutputEnabled,
            )
        }
        val preference = OutputPreference().apply { saved = speechOutputEnabled }
        val screen = ScreenAwake {}.apply { setStarted(true) }
        val model = ConversationViewModel(owner, controller, saveSpeechOutput = { enabled, fresh ->
            controller.saveSpeechOutput(owner, fresh) {
                preference.gate?.await()
                if (!fresh()) false else {
                    preference.failure?.let { throw it }
                    if (enabled && preference.failEnable) throw java.io.IOException("Enable preference save failed")
                    if (enabled) preference.unavailable?.let {
                        throw io.github.ngoroth.offlinetranslator.runtime.SpeechOutputUnavailableException(it)
                    }
                    preference.saved = enabled
                    true
                }
            }
        }, screenAwake = screen)
        return Fixture(controller, observationJob, models, capture, recognition, translation, output, owner, model, preference, screen)
    }

    private class Fixture(
        val controller: RuntimeOwnerController,
        val observationJob: kotlinx.coroutines.Job,
        val models: FakeModels,
        val capture: FakeCapture,
        val recognition: FakeRecognition,
        val translation: FakeTranslation,
        val output: FakeOutput,
        val owner: ConversationRuntimeOwner,
        val model: ConversationViewModel,
        val preference: OutputPreference,
        val screen: ScreenAwake,
    )

    private class OutputPreference {
        var saved = true
        var gate: CompletableDeferred<Unit>? = null
        var failure: Exception? = null
        var unavailable: SpeechOutputReadiness? = null
        var failEnable = false
    }

    private class FakeModels(var ready: Boolean) : ConversationModelRepository {
        var installs = 0
        var output: FakeOutput? = null
        var installFailure = false
        var readyAfterInstall = true
        var installationGate: CompletableDeferred<Unit>? = null
        val closed = CompletableDeferred<Unit>()
        var closes = 0
        var readinessGate: CompletableDeferred<Unit>? = null
        var readinessExitGate: CompletableDeferred<Unit>? = null
        val readinessExiting = CompletableDeferred<Unit>()
        var readinessFinished = false
        override val models = MutableStateFlow<List<SpeechModelStatus>>(emptyList())
        override val downloadPackages = MutableStateFlow<List<SpeechModelStatus>>(emptyList())
        override suspend fun install(speechOutputRequired: Boolean) {
            installs++
            installationGate?.await()
            if (installFailure) error("Installation failed")
            ready = readyAfterInstall
            if (ready && speechOutputRequired) output?.readiness = SpeechOutputReadiness.READY
        }
        override suspend fun isConversationReady(speechOutputRequired: Boolean): Boolean {
            try {
                readinessGate?.await()
                return ready && (!speechOutputRequired ||
                    (output?.readiness ?: SpeechOutputReadiness.READY) == SpeechOutputReadiness.READY)
            } finally {
                readinessExiting.complete(Unit)
                withContext(NonCancellable) { readinessExitGate?.await() }
                readinessFinished = true
            }
        }
        override fun close() { closes++; closed.complete(Unit) }
    }

    private class FakeCapture : SpeechCaptureEngine {
        var starts = 0
        var interrupts = 0
        var closes = 0
        var closeGate: CompletableDeferred<Unit>? = null
        var closeFailure: Throwable? = null
        var stopFailure: Throwable? = null
        val closeStarted = CompletableDeferred<Unit>()
        private var listener: SpeechCaptureListener? = null
        val conversationListener get() = listener as ConversationSpeechCaptureListener
        override suspend fun start(listener: SpeechCaptureListener) { starts++; this.listener = listener }
        override fun interruptCurrent() { interrupts++ }
        override suspend fun stop(flush: Boolean): SpeechSegment? {
            stopFailure?.let { throw it }
            return null
        }
        fun emit() { requireNotNull(listener).onSegment(SpeechSegment.fromPcm(shortArrayOf(17))) }
        override fun close() { closes++ }
        override suspend fun closeAndJoin() {
            close()
            closeStarted.complete(Unit)
            closeGate?.await()
            closeFailure?.let { throw it }
        }
    }

    private class JoinedRecognition : FakeRecognition(), ConversationRecognitionEngineWithParts {
        override suspend fun recognizePart(segment: SpeechSegment) = recognize(segment)
        override suspend fun recognizeJoined(first: SpeechSegment, second: SpeechSegment) = error("Unexpected joined decode")
    }

    private open class FakeRecognition : ConversationRecognitionEngine {
        var original = "original"
        var preparationGate: CompletableDeferred<Unit>? = null
        var recognitionGate: CompletableDeferred<Unit>? = null
        var recognitions = 0
        var closed = false
        var closes = 0
        var closeGate: CompletableDeferred<Unit>? = null
        val closeStarted = CompletableDeferred<Unit>()
        override val readinessState = MutableStateFlow(SpeechRecognitionReadiness.READY)
        var checkedReadiness: SpeechRecognitionReadiness? = null
        var installedReadiness = SpeechRecognitionReadiness.READY
        var installs = 0
        var checks = 0
        var failNext = false
        override suspend fun readiness(): SpeechRecognitionReadiness {
            checks++
            checkedReadiness?.let { readinessState.value = it }
            return readinessState.value
        }
        override suspend fun install() { installs++; readinessState.value = installedReadiness }
        override suspend fun prepare() { preparationGate?.await() }
        override suspend fun recognize(segment: SpeechSegment): RecognizedUtterance {
            recognitions++
            withContext(NonCancellable) { recognitionGate?.await() }
            if (failNext) { failNext = false; error("Recognition failed") }
            return RecognizedUtterance(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH), original)
        }
        override fun close() { closes++; closed = true }
        override suspend fun closeAndJoin() {
            close()
            closeStarted.complete(Unit)
            closeGate?.await()
        }
    }

    private class FakeTranslation(private var ready: Boolean, supportsArtifactUpdate: Boolean = false) : TranslationEngine {
        private val updateState = MutableStateFlow(TranslationArtifactUpdateState())
        var updateGate: CompletableDeferred<Unit>? = null
        var updates = 0
        override val artifactUpdate: TranslationArtifactUpdate? = if (supportsArtifactUpdate) {
            object : TranslationArtifactUpdate {
                override val state = updateState
                override suspend fun update() {
                    updates++
                    updateGate?.await()
                    state.value = TranslationArtifactUpdateState(TencentTranslationEngine.descriptor)
                }
            }
        } else null
        var localInstalled = false
        var localPreparations = 0
        var localGate: CompletableDeferred<Unit>? = null
        var localFailure: io.github.ngoroth.offlinetranslator.core.TranslationFailure? = null
        override suspend fun prepareLocal(): ModelAvailability {
            localPreparations++
            if (localInstalled) {
                // Model a native call that finishes after cancellation and can return or throw late.
                withContext(NonCancellable) { localGate?.await() }
                localFailure?.let { throw it }
                ready = true
            }
            if (ready) preparation.value = TranslationPreparationState(TranslationPreparationPhase.READY)
            if (ready && artifactUpdate != null) {
                val previous = TencentTranslationEngine.descriptor.copy(displayName = "Tencent Hy-MT2")
                updateState.value = TranslationArtifactUpdateState(previous, offerAvailable = true)
            }
            return modelAvailability()
        }
        override val preparation = kotlinx.coroutines.flow.MutableStateFlow(TranslationPreparationState(
            if (ready) TranslationPreparationPhase.READY else TranslationPreparationPhase.MISSING,
        ))
        var preparations = 0
        var translations = 0
        var preparationGate: CompletableDeferred<ModelAvailability>? = null
        var closes = 0
        var preparationExitGate: CompletableDeferred<Unit>? = null
        val preparationExiting = CompletableDeferred<Unit>()
        var preparationFinished = false
        var failure: io.github.ngoroth.offlinetranslator.core.TranslationFailure? = null
        override suspend fun modelAvailability() = if (ready) ModelAvailability.READY else ModelAvailability.MISSING
        override suspend fun prepare(): ModelAvailability {
            preparations++
            try {
                val availability = preparationGate?.await() ?: ModelAvailability.READY
                ready = availability == ModelAvailability.READY
                preparation.value = TranslationPreparationState(
                    if (ready) TranslationPreparationPhase.READY else TranslationPreparationPhase.MISSING,
                )
                return availability
            } finally {
                preparationExiting.complete(Unit)
                withContext(NonCancellable) { preparationExitGate?.await() }
                preparationFinished = true
            }
        }
        override suspend fun translate(pair: LanguagePair, text: String): String {
            translations++
            failure?.let { failure = null; throw it }
            return "translation"
        }
        override fun close() { closes++ }
    }

    private class FakeOutput : ConversationSpeechOutput {
        var interrupts = 0
        var closes = 0
        val spoken = mutableListOf<String>()
        var playbackGate: CompletableDeferred<Unit>? = null
        var readiness = SpeechOutputReadiness.READY
        var failMissingOnSpeak = false
        var prepareGate: CompletableDeferred<Unit>? = null
        var ignorePrepareCancellation = false
        override suspend fun readiness() = readiness
        override suspend fun prepare() {
            if (ignorePrepareCancellation) withContext(NonCancellable) { prepareGate?.await() }
            else prepareGate?.await()
        }
        override suspend fun speak(language: LanguageId, text: String, onPlaybackStarted: (SpeechPlaybackStart) -> Unit) {
            spoken += text
            if (failMissingOnSpeak) {
                readiness = SpeechOutputReadiness.MISSING_LOCAL_VOICE
                error("Local voice disappeared")
            }
            onPlaybackStarted(SpeechPlaybackStart(null, measured = false))
            withContext(NonCancellable) { playbackGate?.await() }
        }
        override fun interruptCurrent() { interrupts++ }
        override fun throwIfReleaseFailed() = Unit
        override fun close() { closes++ }
    }
}
