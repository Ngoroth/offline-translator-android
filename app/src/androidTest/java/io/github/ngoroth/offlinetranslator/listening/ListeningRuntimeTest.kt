package io.github.ngoroth.offlinetranslator.listening

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.TranslatorHome
import io.github.ngoroth.offlinetranslator.conversation.ConversationProofFixtures
import io.github.ngoroth.offlinetranslator.conversation.ConversationTestTags
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.*
import io.github.ngoroth.offlinetranslator.sherpa.ListeningPcmSource
import io.github.ngoroth.offlinetranslator.sherpa.SherpaSpeechCaptureEngine
import io.github.ngoroth.offlinetranslator.sherpa.WhisperConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.speech.AndroidConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import io.github.ngoroth.offlinetranslator.translation.TranslationTestTags
import io.github.ngoroth.offlinetranslator.ui.TranslatorHelpTestTags
import io.github.ngoroth.offlinetranslator.ui.languageNameResource
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Offline, real runtime and leases. Only packaged PCM ever reaches an input. */
class ListeningRuntimeTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val audio = context.getSystemService(AudioManager::class.java)
    private lateinit var runtime: AppRuntime
    private lateinit var original: AppSettings
    private val enRu = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
    private val enDe = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.GERMAN)
    private val selected = AppSettings(translationSetupComplete = true, speechOutputBackend = SpeechOutputBackend.PIPER,
        speechOutputEnabled = true, languagePair = enRu.reverse(), listeningLanguagePair = enRu)
    private val whisper = WhisperConversationRecognitionEngine.MODEL_ID
    private val captures = CopyOnWriteArrayList<Capture>()
    private val owners = CopyOnWriteArrayList<ListeningRuntimeOwner>()
    private val segmented = ListeningCaptureRequest.Segmented { store, config -> capture(store, config) }
    private val proceed = CompletableDeferred<Unit>()
    private val requestSettings = mutableStateOf(false)
    private val settingsOpen = mutableStateOf(false)
    private val mounted = mutableStateOf(true)
    private val activeSurface = mutableStateOf<() -> Boolean>({ mounted.value })
    private var scenario: ActivityScenario<ComponentActivity>? = null

    @Before fun requireOfflineAndSaveSettings() = runBlocking {
        assertOffline()
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        assertTrue(audio.activePlaybackConfigurations.isEmpty())
        assertTrue(audio.activeRecordingConfigurations.isEmpty())
        runtime = AppRuntime.get(context)
        original = runtime.settings.current()
    }

    @After fun releaseAndRestoreSettings() {
        proceed.complete(Unit)
        try {
            scenario?.close()
        } finally {
            if (::runtime.isInitialized) runBlocking {
                try {
                    runtime.closeAndJoin()
                } finally {
                    if (::original.isInitialized) {
                        val restoring = AppRuntime.get(context)
                        try { commitNativeSettings(restoring, original) } finally { restoring.closeAndJoin() }
                    }
                }
            }
        }
        assertOffline()
    }

    private fun assertOffline() {
        val network = context.getSystemService(ConnectivityManager::class.java)
        assertNull(network.activeNetwork)
        network.requireNoNetworks { AssertionError("Disconnect all networks before the Listening runtime proof") }
    }

    @Test fun segmentedSystemAdmitsAnUnavailableServiceAndSelectsOnlyVad() = runBlocking {
        val settings = selected.copy(speechRecognitionBackend = SpeechRecognitionBackend.SYSTEM_OFFLINE,
            speechRecognitionService = "offline.fixture/offline.fixture.MissingRecognitionService")
        commitNativeSettings(runtime, settings)
        rejectRolling(settings, enRu, whisper)
        val owner = checkNotNull(runtime.createListeningOwner(settings, segmented, { true }))
        assertSelection(owner, settings, null)
        val recognition = checkNotNull(owner.recognition)
        assertTrue(recognition is AndroidConversationRecognitionEngine)
        assertFalse(owner.models.isReady(enRu))
        assertEquals(SpeechRecognitionReadiness.ENGINE_UNAVAILABLE, recognition.readinessState.value)
        assertEquals(ModelAvailability.READY, owner.translation.prepareLocal())
        assertEquals(0, captures.single().input.opens.get())
        runtime.release(owner)
        assertTrue(captures.single().closed.isCompleted)
    }

    @Test fun lostSystemServiceBetweenPhrasesReleasesInputAndRequiresRecheck() {
        val settings = selected.copy(speechRecognitionBackend = SpeechRecognitionBackend.SYSTEM_OFFLINE,
            speechRecognitionService = "offline.fixture/offline.fixture.RecognitionService")
        runBlocking { commitNativeSettings(runtime, settings) }
        val readiness = MutableStateFlow(SpeechRecognitionReadiness.READY)
        var available = true
        showListening(segmented, observeRecognition = { real ->
            object : ConversationRecognitionEngine by real {
                override val readinessState = readiness
                override suspend fun readiness(): SpeechRecognitionReadiness {
                    if (available) readiness.value = SpeechRecognitionReadiness.READY
                    return readiness.value
                }
                override suspend fun prepare() = Unit
                override suspend fun recognize(segment: SpeechSegment): ConversationRecognitionResult = error("One bad phrase")
            }
        })
        awaitStart()
        action.performClick()
        val input = captures.single().input
        val pipeline = owners.single().pipeline
        compose.waitUntil(60_000) { input.accepted.isCompleted && pipeline.state.value.captureActive }
        checkNotNull(captures.single().listener).onSegment(SpeechSegment.fromPcm(shortArrayOf(1)))
        compose.waitUntil(5_000) { pipeline.state.value.droppedSegments == 1 }
        assertFalse(input.isStopped)
        compose.runOnIdle {
            available = false
            readiness.value = SpeechRecognitionReadiness.CHECK_FAILED
        }
        compose.waitUntil(10_000) { !pipeline.state.value.sessionActive && input.releases.get() == 1 }
        assertEquals(SpeechFailureStage.RECOGNITION, pipeline.state.value.error?.stage)
        assertTrue(input.isStopped)
        action.assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.conversation_recognition_check_failed)).assertExists()
        compose.runOnIdle { available = true }
        action.assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.retry_action)).performScrollTo().performClick()
        awaitStart()
        assertEquals(1, input.opens.get())
    }

    @Test fun invalidRollingAndSpeedSelectionsNeverAcquireCapture() = runBlocking {
        commitNativeSettings(runtime, selected)
        rejectRolling(selected, enRu.reverse(), whisper)
        rejectRolling(selected, enRu, selected.vadModelId)
        for (speed in listOf(74, 75, 125, 126)) {
            val settings = selected.copy(ttsSpeedPercent = speed)
            val expected = if (speed == 75 || speed == 125) null else ConfigurationProblem.INVALID_SPEED
            assertEquals(expected, runtime.listeningProblem(settings, runtime.listeningCaptureFactory))
        }
        assertTrue(captures.isEmpty())
    }

    private suspend fun rejectRolling(settings: AppSettings, pair: LanguagePair, modelId: String) {
        val request = ListeningCaptureRequest.Rolling(pair, modelId, null) { store, config -> capture(store, config) }
        val version = runtime.owners.ownershipVersion.value
        val failure = runCatching { runtime.createListeningOwner(settings, request, { true }) }.exceptionOrNull()
        assertTrue("Expected rejection before allocation, got $failure", failure is IllegalArgumentException)
        assertEquals(version, runtime.owners.ownershipVersion.value)
        assertTrue(captures.isEmpty())
    }

    @Test fun segmentedWhisperStopsWithFinalAudioWithoutTargetVoiceCoverage() {
        assertNull(RecommendedConversationVoices.modelId(enDe.target))
        silentStop(selected.copy(listeningLanguagePair = enDe, ttsSpeedPercent = 75), rolling = false)
    }

    @Test fun rollingWhisperOwnsRecognitionAndStopsWithFinalAudio() {
        silentStop(selected.copy(ttsSpeedPercent = 125), rolling = true)
    }

    private fun silentStop(settings: AppSettings, rolling: Boolean) {
        val pair = checkNotNull(settings.listeningLanguagePair)
        val pcm = aislePcm()
        val voicePackages = setOf("ru-piper-denis-medium", "en-piper-joe-medium")
        fun voiceStates() = runBlocking {
            runtime.speechModels.availability(voicePackages)
            runtime.speechModels.packages.value.filter { it.id in voicePackages }.associate { it.id to it.state }
        }
        val voices = voiceStates()
        assertEquals(voicePackages, voices.keys)
        android.util.Log.i("ListeningRuntimeTest", "Piper before local Listening: $voices")
        runBlocking { commitNativeSettings(runtime, settings) }
        val requiredTranslations = AtomicInteger()
        val observer = ListeningStreamObserver { event, fields ->
            if (event == "mtEnqueue" && fields["required"] == true) requiredTranslations.incrementAndGet()
        }
        val request = if (rolling) ListeningCaptureRequest.Rolling(pair, whisper, observer) { store, config ->
            capture(store, config, pcm)
        } else ListeningCaptureRequest.Segmented { store, config -> capture(store, config, pcm) }
        val recognitionBuilds = AtomicInteger()
        val localChecks = AtomicInteger()
        val playback = AtomicInteger()
        val recording = AtomicInteger()
        val output = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                if (configs.isNotEmpty()) playback.incrementAndGet()
            }
        }
        val input = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                if (configs.isNotEmpty()) recording.incrementAndGet()
            }
        }
        val handler = Handler(Looper.getMainLooper())
        audio.registerAudioPlaybackCallback(output, handler)
        try {
            audio.registerAudioRecordingCallback(input, handler)
            try {
                showListening(request, observeTranslation = { lease ->
                    object : ListeningTranslationLease by lease {
                        override suspend fun prepare(): ModelAvailability = throw AssertionError("Implicit translation Prepare")
                        override suspend fun prepareLocal(): ModelAvailability {
                            localChecks.incrementAndGet()
                            return lease.prepareLocal()
                        }
                    }
                }, observeRecognition = { real ->
                    recognitionBuilds.incrementAndGet()
                    assertTrue(real is WhisperConversationRecognitionEngine)
                    object : ConversationRecognitionEngine by real {
                        override suspend fun install(): Unit = throw AssertionError("Implicit recognition install")
                    }
                })
                awaitStart()
                val owner = owners.single()
                val capture = captures.single()
                runBlocking { assertSelection(owner, settings, whisper) }
                assertEquals(if (rolling) 0 else 1, recognitionBuilds.get())
                assertEquals(rolling, owner.recognition == null)
                if (!rolling) assertEquals(SpeechRecognitionReadiness.READY, owner.recognition?.readinessState?.value)
                assertEquals(TranslationPreparationPhase.READY, owner.translation.preparation.value.phase)
                assertEquals(1, localChecks.get())
                assertEquals(0, capture.input.opens.get())
                action.performClick()
                compose.waitUntil(180_000) { capture.input.accepted.isCompleted && owner.pipeline.state.value.captureActive }
                val listener = checkNotNull(capture.listener)
                assertEquals(rolling, listener is ListeningStreamCaptureListener)
                assertEquals(!rolling, listener is ListeningDraftCaptureListener)
                assertEquals(!rolling, capture.canSplitAtStart)
                assertTrue(owner.pipeline.state.value.transcripts.isEmpty())
                assertFalse(capture.input.isStopped)
                assertEquals(1, capture.input.opens.get())
                compose.onNodeWithTag("conversation_speech_output").assertDoesNotExist()
                action.assertIsEnabled().assertTextContains(context.getString(R.string.listening_stop)).performClick()
                awaitStart()
                val state = owner.pipeline.state.value
                assertFalse(state.sessionActive)
                assertNull(state.error)
                assertEquals(0, state.droppedSegments)
                val row = state.transcripts.single()
                assertEquals(SpeechTranscriptStatus.COMPLETE, row.status)
                assertEquals(pair, row.direction)
                assertTrue(row.original.isNotBlank() && !row.translation.isNullOrBlank())
                compose.onNodeWithTag("listening_row_${row.id}").assertTextContains(checkNotNull(row.translation))
                assertEquals(if (rolling) 1 else 0, requiredTranslations.get())
                assertEquals(1, capture.flushes.get())
                assertEquals(1, capture.input.releases.get())
                assertTrue(capture.input.isStopped)
                unmount()
                compose.waitUntil(30_000) { !runtime.owners.isCurrent(owner) && capture.closed.isCompleted }
                assertEquals(1, capture.input.opens.get())
                assertEquals(1, capture.input.releases.get())
                assertEquals(voices, voiceStates())
                instrumentation.waitForIdleSync()
                assertEquals(0, playback.get())
                assertEquals(0, recording.get())
                assertTrue(audio.activePlaybackConfigurations.isEmpty())
                assertTrue(audio.activeRecordingConfigurations.isEmpty())
            } finally { audio.unregisterAudioRecordingCallback(input) }
        } finally { audio.unregisterAudioPlaybackCallback(output) }
    }

    private suspend fun assertSelection(owner: ListeningRuntimeOwner, settings: AppSettings, modelId: String?) {
        val selection = captures.single().selection
        assertEquals(settings.listeningLanguagePair, owner.pair)
        assertEquals(owner.pair, selection.pair)
        assertEquals(settings.translationEngineId, selection.engineId)
        assertEquals(settings.vadModelId, selection.vadModelId)
        assertEquals(settings.vadMinSilenceMs, selection.vadMinSilenceMs)
        assertEquals(modelId, selection.modelId)
        val models = setOfNotNull(settings.vadModelId, modelId)
        assertEquals(models, owner.models.models.value.map { it.id }.toSet())
        val packages = if (modelId == null) setOf(settings.vadModelId) else setOf(settings.vadModelId,
            "whisper-small-multilingual-int8-encoder", "whisper-small-multilingual-int8-decoder", "whisper-small-multilingual-int8-tokens")
        assertEquals(packages, owner.downloadPackages.value.map { it.id }.toSet())
        val reverse = owner.pair.reverse()
        assertFalse(owner.models.isReady(reverse))
        val rejected = runCatching { owner.translation.translate(reverse, "Please go to aisle seven.") }.exceptionOrNull()
        assertTrue("Listening lease accepted the reverse direction: $rejected", rejected is IllegalArgumentException)
    }

    @Test fun throwingObservationReleasesAcquiredDelegatesBeforeSuccessor() = exerciseInterruptedBuild(cancel = false)
    @Test fun cancelledBuildCannotPublishOrLeakAnOwner() = exerciseInterruptedBuild(cancel = true)

    private fun exerciseInterruptedBuild(cancel: Boolean) = runBlocking {
        commitNativeSettings(runtime, selected)
        val failure = IllegalStateException("Recognition observation failed")
        val cleanup = IllegalStateException("Capture cleanup failed")
        lateinit var recognition: ConversationRecognitionEngine
        lateinit var lease: ListeningTranslationLease
        val request = ListeningCaptureRequest.Segmented { store, config ->
            capture(store, config).apply {
                waitForClose = proceed
                if (!cancel) closeFailure = cleanup
            }
        }
        val version = runtime.owners.ownershipVersion.value
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            val building = currentCoroutineContext().job
            runCatching {
                runtime.createListeningOwner(selected, request, { true }, observeTranslation = { lease = it; it },
                    observeRecognition = {
                        recognition = it
                        if (!cancel) throw failure
                        building.cancel()
                        it
                    })
            }
        }
        val successor = try {
            withTimeout(30_000) { captures.single().closing.await() }
            // Undispatched entry reaches the same gate before we inspect the suspended contender.
            async(start = CoroutineStart.UNDISPATCHED) {
                runtime.createListeningOwner(selected, segmented, { true })
            }.also {
                assertFalse(it.isCompleted)
                assertFalse(opening.isCompleted)
                assertEquals(version, runtime.owners.ownershipVersion.value)
                assertEquals(1, captures.size)
            }
        } finally { proceed.complete(Unit) }
        if (cancel) {
            opening.join()
            assertTrue(opening.isCancelled)
        } else {
            val error = opening.await().exceptionOrNull()
            assertSame(failure, error)
            assertEquals(listOf(cleanup), failure.suppressed.toList())
        }
        val current = checkNotNull(successor.await())
        assertTrue(captures.first().closed.isCompleted)
        assertTrue(runCatching { recognition.readiness() }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { lease.modelAvailability() }.exceptionOrNull() is IllegalStateException)
        assertTrue(runtime.owners.isCurrent(current))
        assertEquals(2, captures.size)
        runtime.release(current)
    }

    @Test fun homeSeedsListeningOnceAndKeepsBothSwapsIndependentAcrossModes() {
        val initial = selected.copy(languagePair = enRu, listeningLanguagePair = null, speechOutputEnabled = false)
        runBlocking { commitNativeSettings(runtime, initial) }
        show {
            TranslatorHome(listeningCaptureFactory = segmented, captureFactory = { store, config ->
                SherpaSpeechCaptureEngine(context, store, config.vadModelId, config.vadMinSilenceMs,
                    openPcm = { error("Conversation must not start on a mode change") })
            })
        }
        awaitEnabled(ConversationTestTags.LANGUAGE_FIRST)
        switchMode(R.string.mode_listening)
        val seeded = initial.copy(listeningLanguagePair = enRu)
        awaitListeningPair(seeded)
        val first = captures.single()
        val version = runtime.owners.ownershipVersion.value
        compose.onNodeWithTag("listening_source").performScrollTo().performClick()
        compose.onNodeWithTag("listening_source_option_en").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(version, runtime.owners.ownershipVersion.value)
        assertSame(first, captures.single())
        swapListening()
        val swapped = seeded.copy(listeningLanguagePair = enRu.reverse())
        awaitListeningPair(swapped)
        assertTrue(first.closed.isCompleted)
        val active = captures.last()
        action.performClick()
        compose.waitUntil(180_000) { active.input.accepted.isCompleted }
        switchMode(R.string.mode_text)
        awaitEnabled(TranslationTestTags.SWAP)
        compose.waitUntil(30_000) { active.closed.isCompleted }
        assertEquals(1, active.input.releases.get())
        assertTrue(active.input.isStopped)
        assertLanguage(TranslationTestTags.LANGUAGE_FIRST, enRu.source)
        assertLanguage(TranslationTestTags.LANGUAGE_SECOND, enRu.target)
        // Use a third language so an accidental reseed cannot equal the saved Listening pair.
        compose.onNodeWithTag(TranslationTestTags.LANGUAGE_SECOND).performScrollTo().performClick()
        compose.onNodeWithTag("${TranslationTestTags.LANGUAGE_SECOND}_option_de").performScrollTo().performClick()
        awaitSettings(swapped.copy(languagePair = enDe))
        awaitEnabled(TranslationTestTags.SWAP)
        compose.onNodeWithTag(TranslationTestTags.SWAP).performScrollTo().performClick()
        val sharedSwapped = swapped.copy(languagePair = enDe.reverse())
        awaitSettings(sharedSwapped)
        awaitEnabled(TranslationTestTags.SWAP)
        switchMode(R.string.mode_listening, fromText = true)
        awaitListeningPair(sharedSwapped)
        assertEquals(0, captures.last().input.opens.get())
        swapListening()
        val independent = sharedSwapped.copy(listeningLanguagePair = enRu)
        awaitListeningPair(independent)
        switchMode(R.string.mode_conversation)
        awaitEnabled(ConversationTestTags.LANGUAGE_FIRST)
        assertLanguage(ConversationTestTags.LANGUAGE_FIRST, enDe.target)
        assertLanguage(ConversationTestTags.LANGUAGE_SECOND, enDe.source)
        switchMode(R.string.mode_listening)
        awaitListeningPair(independent)
        assertEquals(0, captures.last().input.opens.get())
    }

    @Test fun contenderAfterCommitIsNotDisplacedAndCancelledSwapAwaitsDisposal() {
        runBlocking { commitNativeSettings(runtime, selected) }
        val swapped = selected.copy(listeningLanguagePair = enRu.reverse())
        val contender = CompletableDeferred<TextRuntimeOwner>()
        val waiting = CompletableDeferred<Unit>()
        show {
            ListeningRoute(runtime, segmented, null, true, { mounted.value }, {}, {}) { settings, request, fresh ->
                if (settings == swapped && !contender.isCompleted) {
                    contender.complete(checkNotNull(runtime.openTextOwner(settings.textConfig(), null, fresh)))
                }
                runtime.createListeningOwner(settings, request, fresh).also { opened ->
                    if (opened == null) waiting.complete(Unit) else owners.add(opened)
                }
            }
        }
        awaitListeningPair(selected)
        swapListening()
        awaitSettings(swapped)
        compose.waitUntil(30_000) { waiting.isCompleted && contender.isCompleted }
        val other = runBlocking { contender.await() }
        assertTrue(runtime.owners.isCurrent(other))
        assertTrue(captures.single().closed.isCompleted)
        action.assertIsNotEnabled()
        swapListening()
        compose.onNodeWithText(context.getString(R.string.conversation_language_save_error)).assertExists()
        assertEquals(swapped, runBlocking { runtime.settings.current() })
        assertTrue(runtime.owners.isCurrent(other))
        assertEquals(1, captures.size)
        runBlocking { runtime.release(other) }
        awaitListeningPair(swapped)
        assertEquals(2, owners.size)
        val current = owners.last()
        val capture = captures.last()
        capture.waitForClose = proceed
        swapListening()
        compose.waitUntil(30_000) { capture.closing.isCompleted }
        compose.onNodeWithTag("listening_swap").assertIsNotEnabled()
        assertEquals(swapped, runBlocking { runtime.settings.current() })
        unmount()
        assertFalse(capture.closed.isCompleted)
        assertEquals(swapped, runBlocking { runtime.settings.current() })
        proceed.complete(Unit)
        compose.waitUntil(30_000) { capture.closed.isCompleted && !runtime.owners.isCurrent(current) && !runtime.busy.value }
        assertEquals(swapped, runBlocking { runtime.settings.current() })
        assertEquals(2, captures.size)
        compose.runOnIdle { mounted.value = true }
        awaitListeningPair(swapped)
        assertNotSame(current, owners.last())
        assertEquals(0, captures.last().input.opens.get())
    }

    @Test fun committedListeningPairRemainsUnavailableUntilExplicitRetry() {
        runBlocking { commitNativeSettings(runtime, selected) }
        val builds = AtomicInteger()
        showListening(ListeningCaptureRequest.Segmented { store, config ->
            if (builds.incrementAndGet() == 2) error("Injected Listening successor failure")
            capture(store, config)
        })
        awaitListeningPair(selected)
        swapListening()
        val swapped = selected.copy(listeningLanguagePair = enRu.reverse())
        awaitSettings(swapped)
        val retry = context.getString(R.string.retry_action)
        compose.waitUntil(30_000) { compose.onAllNodesWithText(retry).fetchSemanticsNodes().isNotEmpty() }
        action.assertIsNotEnabled()
        assertLanguage("listening_source", enRu.target)
        assertLanguage("listening_target", enRu.source)
        compose.onNodeWithText(context.getString(R.string.error_preparation_failed)).assertExists()
        assertEquals(2, builds.get())
        compose.onNodeWithText(retry).performScrollTo().performClick()
        awaitListeningPair(swapped)
        assertEquals(3, builds.get())
        assertEquals(0, captures.last().input.opens.get())
    }

    @Test fun openingSettingsStopsCaptureAndKeepsAcceptedTranslationOnReturn() =
        verifySettingsDuringTranslation(stopFirst = false)

    @Test fun settingsDuringStopDrainBeforeApplyingAnotherPair() =
        verifySettingsDuringTranslation(stopFirst = true)

    private fun verifySettingsDuringTranslation(stopFirst: Boolean) {
        runBlocking { commitNativeSettings(runtime, selected) }
        val completed = CopyOnWriteArrayList<Pair<LanguagePair, String>>()
        val pending = CompletableDeferred<String>()
        showListening(segmented, observeTranslation = { lease ->
            object : ListeningTranslationLease by lease {
                override suspend fun translateListeningWithPrefix(pair: LanguagePair, text: String, onPrefix: (String) -> Unit): String {
                    val translation = lease.translateListeningWithPrefix(pair, text, onPrefix)
                    pending.complete(translation)
                    proceed.await()
                    completed.add(pair to translation)
                    return translation
                }
            }
        })
        awaitStart()
        val capture = captures.single()
        val pipeline = owners.single().pipeline
        action.performClick()
        compose.waitUntil(180_000) { pipeline.state.value.captureActive && capture.input.accepted.isCompleted }
        checkNotNull(capture.listener).onSegment(SpeechSegment.fromPcm(aislePcm()))
        compose.waitUntil(180_000) { pending.isCompleted }
        if (stopFirst) {
            checkNotNull(capture.listener).onSegment(SpeechSegment.fromPcm(aislePcm()))
            action.performClick()
            compose.waitUntil(30_000) { capture.input.isStopped }
        }
        compose.runOnIdle { requestSettings.value = true }
        compose.waitUntil(30_000) { capture.input.isStopped }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val progress = context.getString(R.string.listening_finishing_translation)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(progress).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(progress).assertIsDisplayed()
        assertFalse(settingsOpen.value)
        if (stopFirst) {
            compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
            compose.onNodeWithText(progress).assertDoesNotExist()
            compose.runOnIdle { assertFalse(requestSettings.value); requestSettings.value = true }
        }
        val rowId = pipeline.state.value.transcripts.first().id
        proceed.complete(Unit)
        compose.waitUntil(180_000) { settingsOpen.value }
        compose.waitUntil(30_000) { !runtime.owners.isCurrent(owners.first()) }
        assertEquals(if (stopFirst) listOf(enRu, enRu) else listOf(enRu), completed.map { it.first })
        if (stopFirst) runBlocking { commitNativeSettings(runtime, selected.copy(listeningLanguagePair = enRu.reverse())) }
        compose.runOnIdle { settingsOpen.value = false }
        awaitStart()
        val row = compose.onNodeWithTag("listening_row_$rowId")
        if (stopFirst) row.assertDoesNotExist() else row.assertTextContains(completed.single().second)
        assertEquals(0, captures.last().input.opens.get())
    }

    @Test fun recompositionReusesOwnerAndBackgroundKeepsOnlyFinalRowsAndGap() =
        verifyRetainedHistory(displace = false)

    @Test fun controllerDisplacementReopensIdleWithOnlyFinalRowsAndGap() =
        verifyRetainedHistory(displace = true)

    private fun verifyRetainedHistory(displace: Boolean) {
        runBlocking { commitNativeSettings(runtime, selected) }
        val segment = SpeechSegment.fromPcm(aislePcm())
        val recognitionCalls = AtomicInteger()
        val translations = AtomicInteger()
        val pending = CompletableDeferred<(String) -> Unit>()
        showListening(segmented, observeRecognition = { real ->
            object : ConversationRecognitionEngine by real {
                override suspend fun recognize(segment: SpeechSegment): ConversationRecognitionResult {
                    val result = real.recognize(segment) as RecognizedUtterance
                    // The recognizer contract can return the opposite participant; Listening must reject it.
                    return if (recognitionCalls.incrementAndGet() == 2) result.copy(direction = enRu.reverse()) else result
                }
            }
        }, observeTranslation = { lease ->
            object : ListeningTranslationLease by lease {
                override suspend fun translateListeningWithPrefix(pair: LanguagePair, text: String, onPrefix: (String) -> Unit): String {
                    val translated = lease.translateListeningWithPrefix(pair, text, onPrefix)
                    if (translations.incrementAndGet() == 2) {
                        onPrefix(translated)
                        pending.complete(onPrefix)
                        withContext(NonCancellable) { proceed.await() }
                    }
                    return translated
                }
            }
        })
        awaitStart()
        val owner = owners.single()
        val capture = captures.single()
        val version = runtime.owners.ownershipVersion.value
        action.performClick()
        compose.waitUntil(180_000) { owner.pipeline.state.value.captureActive && capture.input.accepted.isCompleted }
        compose.runOnIdle { activeSurface.value = { mounted.value && !runtime.owners.teardownFailed.value } }
        compose.waitForIdle()
        assertEquals(version, runtime.owners.ownershipVersion.value)
        assertSame(owner, owners.single())
        assertTrue(runtime.owners.isCurrent(owner))
        assertFalse(capture.input.isStopped)
        val listener = checkNotNull(capture.listener)
        repeat(3) { listener.onSegment(segment) }
        compose.waitUntil(300_000) { pending.isCompleted }
        val before = owner.pipeline.state.value
        assertEquals(listOf(SpeechTranscriptStatus.COMPLETE, SpeechTranscriptStatus.ERROR, SpeechTranscriptStatus.TRANSLATING),
            before.transcripts.map { it.status })
        assertEquals(SpeechFailureStage.RECOGNITION, before.transcripts[1].error?.stage)
        assertEquals(1, before.droppedSegments)
        assertEquals(2, translations.get())
        compose.onNodeWithTag("listening_draft").assertIsDisplayed()
        val host = checkNotNull(scenario)
        if (displace) {
            val contender = runtime.scope.async { runtime.createTextOwner(selected.textConfig()) }
            try {
                compose.waitUntil(30_000) { capture.input.isStopped }
                assertFalse(capture.closed.isCompleted)
                assertFalse(contender.isCompleted)
            } finally { proceed.complete(Unit) }
            val other = runBlocking { withTimeout(60_000) { contender.await() } }
            assertTrue(runtime.owners.isCurrent(other))
            assertTrue(capture.closed.isCompleted)
            assertEquals(SpeechPipelineState(), owner.pipeline.state.value)
            compose.waitForIdle()
            action.assertIsNotEnabled()
            runBlocking { runtime.release(other) }
        } else {
            host.moveToState(Lifecycle.State.CREATED)
            runtime.leaveForeground()
            assertTrue(capture.input.isStopped)
            assertFalse(capture.closed.isCompleted)
            proceed.complete(Unit)
            runBlocking {
                withTimeout(60_000) {
                    capture.closed.await()
                    runtime.owners.ownershipVersion.first { it != version }
                }
            }
            runtime.enterForeground()
            host.moveToState(Lifecycle.State.RESUMED)
        }
        assertEquals(1, capture.input.releases.get())
        assertFalse(runtime.owners.isCurrent(owner))
        awaitStart()
        assertEquals(2, owners.size)
        assertEquals(2, captures.size)
        val successor = owners.last()
        assertNotSame(owner, successor)
        assertTrue(runtime.owners.isCurrent(successor))
        assertEquals(0, captures.last().input.opens.get())
        assertFalse(successor.pipeline.state.value.sessionActive)
        val latePrefix = runBlocking { pending.await() }
        latePrefix("Late translation")
        listener.onSegment(segment)
        listener.onFailure(SpeechCaptureFailure.READ_FAILED)
        compose.waitForIdle()
        assertEquals(SpeechPipelineState(), owner.pipeline.state.value)
        assertEquals(SpeechPipelineState(), successor.pipeline.state.value)
        val (complete, gap, unfinished) = before.transcripts
        compose.onNodeWithTag("listening_row_${complete.id}").assertTextContains(checkNotNull(complete.translation))
        compose.onNodeWithTag("listening_row_${gap.id}").assertTextContains(context.getString(R.string.listening_gap))
        compose.onAllNodesWithText(context.getString(R.string.listening_gap)).assertCountEquals(2)
        compose.onNodeWithTag("listening_row_${unfinished.id}").assertDoesNotExist()
        compose.onNodeWithTag("listening_draft").assertDoesNotExist()
        compose.onNodeWithText("Late translation").assertDoesNotExist()
        if (!displace) {
            val tencent = runtime.registry.descriptors.single { it.id == "tencent" }
            val mozilla = selected.copy(translationEngineId = "mozilla")
            runBlocking { assertTrue(runtime.applySettings(mozilla)) }
            awaitSettings(mozilla)
            compose.waitUntil(60_000) { captures.last().selection.engineId == "mozilla" }
            compose.onNodeWithTag("listening_row_${complete.id}").assertTextContains(checkNotNull(complete.translation))
            compose.onNodeWithText(tencent.attribution).assertExists()
            compose.onNodeWithTag(TranslatorHelpTestTags.ACTION).performScrollTo().performClick()
            compose.onNode(hasText(context.getString(R.string.mozilla_model_download_hint)) and
                hasAnyAncestor(hasTestTag(TranslatorHelpTestTags.DIALOG))).assertExists()
            compose.onNodeWithText(context.getString(R.string.tencent_model_explanation)).assertDoesNotExist()
            compose.onNodeWithTag(TranslatorHelpTestTags.TERMS_ACTION).performScrollTo().performClick()
            compose.onNode(hasText(tencent.attribution) and hasAnyAncestor(hasTestTag(TranslatorHelpTestTags.TERMS_DIALOG)))
                .assertExists()
        }
    }

    private fun showListening(
        request: ListeningCaptureRequest,
        observeTranslation: ((ListeningTranslationLease) -> ListeningTranslationLease)? = null,
        observeRecognition: ((ConversationRecognitionEngine) -> ConversationRecognitionEngine)? = null,
    ) = show {
        ListeningRoute(runtime, request, null, !settingsOpen.value, activeSurface.value, {}, {},
            settingsRequested = requestSettings.value,
            onCancelSettings = { requestSettings.value = false },
            onSettingsReady = { requestSettings.value = false; settingsOpen.value = true },
        ) { settings, factory, fresh ->
            runtime.createListeningOwner(settings, factory, fresh, observeTranslation, observeRecognition)?.also { owners.add(it) }
        }
    }

    private fun show(content: @Composable () -> Unit) {
        val host = ActivityScenario.launch(ComponentActivity::class.java)
        scenario = host
        host.onActivity { activity -> activity.setContent { MaterialTheme { if (mounted.value) content() } } }
    }

    private fun unmount() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        action.assertDoesNotExist()
    }

    private val action get() = compose.onNodeWithTag("listening_action")
    private fun awaitStart() = compose.waitUntil(300_000) {
        compose.onAllNodes(hasTestTag("listening_action") and isEnabled() and
            hasText(context.getString(R.string.conversation_start_short))).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitEnabled(tag: String) = compose.waitUntil(60_000) {
        compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitSettings(settings: AppSettings) = compose.waitUntil(30_000) {
        runtime.settings.state.value.settings == settings
    }

    private fun awaitListeningPair(settings: AppSettings) {
        awaitSettings(settings)
        awaitStart()
        val pair = checkNotNull(settings.listeningLanguagePair)
        assertEquals(pair, captures.last().selection.pair)
        assertLanguage("listening_source", pair.source)
        assertLanguage("listening_target", pair.target)
    }

    private fun assertLanguage(tag: String, language: LanguageId) {
        compose.onNodeWithTag(tag).assertTextContains(context.getString(checkNotNull(languageNameResource(language))), substring = true)
    }

    private fun swapListening() { compose.onNodeWithTag("listening_swap").performScrollTo().assertIsEnabled().performClick() }

    private fun switchMode(label: Int, fromText: Boolean = false) {
        val tab = compose.onNode(hasText(context.getString(label)) and hasClickAction())
        if (fromText) tab.performScrollTo()
        tab.assertIsEnabled().performClick()
    }

    private fun aislePcm(): ShortArray {
        val fixture = ConversationProofFixtures.SHORT_HUMAN_SOURCES.single { it.asset == "short-human-en-aisle.wav" }
        val file = File.createTempFile("listening-", ".wav", context.cacheDir)
        val pcm = try {
            instrumentation.context.assets.open(fixture.asset).use { input -> file.outputStream().use { input.copyTo(it) } }
            assertEquals(fixture.sha256, ConversationProofFixtures.sha256(file))
            ConversationProofFixtures.readPcm(file)
        } finally { file.delete() }
        // No endpoint silence: Stop, not a timer, must admit the last utterance.
        val first = pcm.indexOfFirst { abs(it.toInt()) >= 256 }
        val last = pcm.indexOfLast { abs(it.toInt()) >= 256 }
        require(first >= 0 && last > first + 512)
        return pcm.copyOfRange(first, last + 1)
    }

    private fun capture(store: SpeechModelStore, config: ListeningSelection, pcm: ShortArray = ShortArray(0)): Capture {
        val input = FixtureInput(pcm)
        val engine = if (!config.rolling) {
            SherpaSpeechCaptureEngine(context, store, config.vadModelId, config.vadMinSilenceMs,
                listening = true, openPcm = input::open)
        } else {
            SherpaSpeechCaptureEngine(context, store, config.vadModelId, config.vadMinSilenceMs,
                listening = true, whisperDirection = config.pair, whisperModelId = checkNotNull(config.modelId),
                openPcm = input::open, streamObserver = config.observer)
        }
        // Deliberately hide the concrete engine: the request alone must select rolling recognition.
        return Capture(engine, config, input).also { captures.add(it) }
    }

    private class Capture(private val engine: SpeechCaptureEngine, val selection: ListeningSelection,
        val input: FixtureInput) : SpeechCaptureEngine by engine {
        @Volatile var listener: SpeechCaptureListener? = null
        @Volatile var canSplitAtStart = false
        @Volatile var waitForClose: CompletableDeferred<Unit>? = null
        var closeFailure: Throwable? = null
        val closing = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val flushes = AtomicInteger()

        override suspend fun start(listener: SpeechCaptureListener) {
            this.listener = listener
            canSplitAtStart = listener is ListeningDraftCaptureListener && listener.canSplitListeningSegment()
            engine.start(listener)
        }

        override suspend fun stop(flush: Boolean): SpeechSegment? {
            if (flush) flushes.incrementAndGet()
            return engine.stop(flush)
        }

        override suspend fun closeAndJoin() {
            closing.complete(Unit)
            waitForClose?.await()
            engine.closeAndJoin()
            closed.complete(Unit)
            closeFailure?.let { throw it }
        }
    }

    private class FixtureInput(private val pcm: ShortArray) : ListeningPcmSource {
        val opens = AtomicInteger()
        val releases = AtomicInteger()
        val accepted = CompletableDeferred<Unit>()
        private val stopped = CompletableDeferred<Unit>()
        private var offset = 0
        override val isStopped get() = stopped.isCompleted

        fun open(): ListeningPcmSource {
            check(opens.incrementAndGet() == 1) { "A second input was opened" }
            return this
        }

        override suspend fun read(buffer: ShortArray): Int {
            if (offset < pcm.size) {
                val count = minOf(512, buffer.size, pcm.size - offset)
                pcm.copyInto(buffer, 0, offset, offset + count)
                offset += count
                return count
            }
            // Only the next read proves the capture engine consumed the preceding packet.
            accepted.complete(Unit)
            stopped.await()
            return 0
        }

        override fun stop() { stopped.complete(Unit) }
        override fun release() { releases.incrementAndGet(); stop() }
    }
}
