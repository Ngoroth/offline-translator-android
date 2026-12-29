package io.github.ngoroth.offlinetranslator.runtime

import android.net.ConnectivityManager
import android.provider.Settings
import android.util.Log
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.MainActivity
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.TranslatorHome
import io.github.ngoroth.offlinetranslator.conversation.ConversationProofFixtures
import io.github.ngoroth.offlinetranslator.conversation.ConversationTestTags
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import io.github.ngoroth.offlinetranslator.sherpa.WhisperConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.settings.SettingsTestTags
import io.github.ngoroth.offlinetranslator.translation.TranslationTestTags
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Isolated test fixture commit through both real gates; never a second production settings path. */
internal suspend fun commitNativeSettings(runtime: AppRuntime, selected: AppSettings) {
    runtime.owners.closeAndJoin()
    val current = runtime.settings.current()
    assertTrue(runtime.updateLanguagePair(current.languagePair, selected.languagePair))
    // Explicit fixture setup/restoration; ordinary Apply preserves these main-screen choices.
    assertTrue(runtime.owners.saveIfUnowned {
        runtime.settings.save(runtime.settings.current().copy(
            translationSetupComplete = selected.translationSetupComplete,
            listeningLanguagePair = selected.listeningLanguagePair,
            speechOutputEnabled = selected.speechOutputEnabled,
        ))
        true
    })
    assertTrue(runtime.applySettings(selected))
    assertEquals(selected, runtime.settings.current())
}

/** Explicit final-app offline smoke. Missing resources fail rather than becoming an Assume/pass. */
class SharedLanguagePairNativeTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var runtime: AppRuntime
    private lateinit var original: AppSettings
    private val shown = mutableStateOf(false)
    private val captureScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var capture: ConversationProofFixtures.PacedCapture? = null
    private val captureFactory: (SpeechModelStore, ConversationSessionConfig) -> SpeechCaptureEngine = { models, selected ->
        ConversationProofFixtures.PacedCapture(captureScope, models, selected.vadModelId, selected.vadMinSilenceMs)
            .also { capture = it }
    }
    private var scenario: ActivityScenario<out ComponentActivity>? = null
    private val ruEn = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)

    @Before fun retainOriginalAndRequireOffline() = runBlocking {
        assertEquals(1, Settings.Global.getInt(context.contentResolver, "airplane_mode_on"))
        assertEquals(0, Settings.Global.getInt(context.contentResolver, "wifi_on"))
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        assertNull("No default network during native offline proof", connectivity.activeNetwork)
        connectivity.requireNoNetworks { AssertionError("No current networks during native offline proof") }
        runtime = AppRuntime.get(context)
        original = runtime.settings.current()
    }

    @After fun restoreOriginalAndRelease() {
        try {
            try {
                if (scenario != null) compose.runOnIdle { shown.value = false }
            } finally {
                scenario?.close()
            }
        } finally {
            runBlocking {
                try {
                    if (::original.isInitialized) commitNativeSettings(runtime, original)
                } finally {
                    if (::runtime.isInitialized) runtime.closeAndJoin()
                    captureScope.cancel()
                }
            }
        }
    }

    @Test fun pivotPairsUseMainControlsAndRealOfflineSdkInBothDirections() {
        val frEs = LanguagePair(LanguageCatalog.FRENCH, LanguageCatalog.SPANISH)
        runBlocking { commitNativeSettings(runtime, original.copy(languagePair = frEs,
            translationEngineId = "tencent", translationSetupComplete = true,
            speechRecognitionBackend = SpeechRecognitionBackend.TINY_ASR,
            speechOutputBackend = SpeechOutputBackend.PIPER)) }
        showHome()
        // A valid text-only pair remains editable on Conversation without native capture construction.
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_FIRST).assertIsEnabled()
        assertNull(capture)
        clickHomeControl(compose.onNodeWithText(context.getString(R.string.mode_text)))
        awaitPair(frEs)
        translateFixture(frEs, "Je ne prendrai pas le bus à 15 heures.")
        compose.onNodeWithTag(TranslationTestTags.SWAP).performScrollTo().performClick()
        awaitPair(frEs.reverse())
        translateFixture(frEs.reverse(), "No tomaré el autobús a las 15 horas.")
        choose(TranslationTestTags.LANGUAGE_FIRST, LanguageCatalog.RUSSIAN)
        choose(TranslationTestTags.LANGUAGE_SECOND, LanguageCatalog.GERMAN)
        val ruDe = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.GERMAN)
        awaitPair(ruDe)
        translateFixture(ruDe, "Анна купит два билета завтра в 15:00.")
        compose.onNodeWithTag(TranslationTestTags.SWAP).performScrollTo().performClick()
        awaitPair(ruDe.reverse())
        translateFixture(ruDe.reverse(), "Anna kauft morgen um 15 Uhr zwei Fahrkarten.")
        clickHomeControl(compose.onNodeWithText(context.getString(R.string.mode_conversation)))
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
        compose.onNodeWithTag(ConversationTestTags.LANGUAGE_FIRST).assertIsEnabled()
        reopenHomeAndRuntime()
        awaitPair(ruDe.reverse())
        assertNull("Text-only restart must not construct capture", capture)
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsNotEnabled()
    }

    @Test fun selectedSystemAndPiperCompleteOfficialBothDirectionsStopAndReopenIdle() {
        runBlocking { commitNativeSettings(runtime, original.copy(languagePair = ruEn,
            translationEngineId = "tencent", translationSetupComplete = true,
            speechRecognitionBackend = SpeechRecognitionBackend.TINY_ASR,
            speechOutputBackend = SpeechOutputBackend.SYSTEM_OFFLINE)) }
        showHome()
        for (backend in listOf(SpeechOutputBackend.SYSTEM_OFFLINE, SpeechOutputBackend.PIPER)) {
            if (runtime.settings.state.value.settings?.speechOutputBackend != backend) chooseBackend(backend)
            awaitConversationReady()
            startCapture()
            replayAndAwaitComplete("speech-ru-fixture.wav", ruEn)
            replayAndAwaitComplete("speech-en-fixture.wav", ruEn.reverse())
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).performClick()
            compose.waitUntil(30_000) { capture?.running == false }
            // Begin another real fixture and stop the selected pipeline during its output phase.
            startCapture()
            runBlocking { requireNotNull(capture).replay(loadPcm("speech-en-fixture.wav")) }
            compose.waitUntil(120_000) {
                compose.onAllNodes(hasTestTag(ConversationTestTags.CURRENT_TURN) and
                    hasAnyDescendant(hasText(context.getString(R.string.conversation_speaking)))).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).performClick()
            compose.waitUntil(30_000) { capture?.running == false }
            Log.i(TAG, "backend=${backend.persistedId} fixtureDirections=ru-en,en-ru complete=true pipelineStop=true")
            reopenHomeAndRuntime()
            awaitConversationReady()
            assertFalse("Reopen must remain idle", requireNotNull(capture).running)
            compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).assertDoesNotExist()
            assertEquals(backend, runBlocking { runtime.settings.current().speechOutputBackend })
        }
    }

    @Test fun speechOutputChoiceKeepsTheLiveOwnerAndPersistsSilentTurnsAfterReopen() {
        runBlocking { commitNativeSettings(runtime, original.copy(languagePair = ruEn,
            translationEngineId = "tencent", translationSetupComplete = true,
            speechRecognitionBackend = SpeechRecognitionBackend.TINY_ASR,
            speechOutputBackend = SpeechOutputBackend.SYSTEM_OFFLINE, speechOutputEnabled = true)) }
        val observation = TurnObservation()
        showHome(observation.decorators, productionWindow = true)
        awaitPreparedConversationIdle(speechOutputEnabled = true)
        recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "conversation-output-idle",
            captureStatus = R.string.conversation_capture_off)
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOn().performClick()
        awaitSpeechOutputChoice(false)
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOff()
        startCapture()
        recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "conversation-output-active",
            captureStatus = R.string.conversation_capture_active)
        replayAndAwaitComplete("speech-en-fixture.wav", ruEn.reverse())
        val liveCapture = requireNotNull(capture)
        compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS)
            .assertTextContains(context.getString(R.string.conversation_capture_active))
        recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "conversation-output-silent",
            captureStatus = R.string.conversation_capture_active)

        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).performClick()
        awaitSpeechOutputChoice(true)
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOn()
        assertSame("A live output preference must not replace the capture owner", liveCapture, capture)
        assertTrue(liveCapture.running)
        compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).assertExists()
        val opening = liveCapture.openings
        val turn = observation.begin()
        val translated = try {
            val translated = runBlocking {
                liveCapture.awaitReplay()
                liveCapture.replay(loadPcm("speech-en-fixture.wav"))
                withTimeout(120_000) { turn.translated.await() }
            }
            awaitCaptureWait(liveCapture, R.string.conversation_translating)
            val reasonTag = hasTestTag(ConversationTestTags.CAPTURE_REASON)
            val reason = compose.onNode(reasonTag, useUnmergedTree = true)
            val reasonScrolls = compose.onAllNodes(reasonTag and hasAnyAncestor(hasTestTag(ConversationTestTags.CONTENT)),
                useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            if (reasonScrolls) {
                recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "conversation-output-processing-header",
                    captureStatus = R.string.conversation_capture_wait, captureReason = R.string.conversation_translating)
                reason.performScrollTo()
            }
            reason.assertIsDisplayed()
            recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "conversation-output-processing",
                captureStatus = R.string.conversation_capture_wait, captureReason = R.string.conversation_translating,
                observation = "Real Tencent translation returned; the test holds its result before the pipeline consumes it.")
            turn.releaseTranslation.complete(Unit)

            val playback = runBlocking { withTimeout(120_000) { turn.playbackStarted.await() } }
            assertNull("The System start callback is not physical playback timing", playback.presentationTimeNanos)
            assertFalse(playback.measured)
            awaitCaptureWait(liveCapture, R.string.conversation_speaking)
            showCurrentTranslation()
            recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "conversation-output-speaking",
                captureStatus = R.string.conversation_capture_wait, captureReason = R.string.conversation_speaking,
                observation = "Real System utterance start callback observed; the test holds pipeline settlement, not audible playback.")
            compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).performClick()
            runBlocking { withTimeout(30_000) { turn.outputCancelled.await() } }
            translated
        } finally {
            observation.end(turn)
        }
        awaitSpeechOutputChoice(false)
        awaitFixtureState(30_000, "Live UI mute must resume the same capture without stopping the session") {
            liveCapture.running && liveCapture.openings > opening && compose.onAllNodes(hasTestTag(ConversationTestTags.SESSION_ACTION) and
                    hasContentDescription(context.getString(R.string.conversation_stop)) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        assertSame("Mute must retain the same capture owner", liveCapture, capture)
        compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS)
            .assertTextContains(context.getString(R.string.conversation_capture_active))
        showCurrentTranslation()
        compose.onNode(hasTestTag(ConversationTestTags.CURRENT_TURN) and
            hasAnyDescendant(hasText(translated))).assertExists()
        recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "conversation-output-muted-live",
            captureStatus = R.string.conversation_capture_active)
        runBlocking { liveCapture.awaitReplay() }
        replayAndAwaitComplete("speech-ru-fixture.wav", ruEn)
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOff()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).performClick()
        compose.waitUntil(30_000) { capture?.running == false }
        reopenHomeAndRuntime()
        awaitPreparedConversationIdle(speechOutputEnabled = false)
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOff()
        assertFalse(runBlocking { runtime.settings.current().speechOutputEnabled })
        assertFalse(requireNotNull(capture).running)
        compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).assertDoesNotExist()
        recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "conversation-output-reopened-off",
            captureStatus = R.string.conversation_capture_off)
        val listening = compose.onNodeWithText(context.getString(R.string.mode_listening))
        clickHomeControl(listening)
        listening.assertIsSelected()
        compose.onNodeWithTag("listening_source").assertExists()
        recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "listening-idle")
        val text = compose.onNodeWithText(context.getString(R.string.mode_text))
        clickHomeControl(text)
        text.assertIsSelected()
        compose.onNodeWithTag(TranslationTestTags.INPUT).assertExists()
        recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "text-idle")
    }

    @Test fun unavailablePiperEnableKeepsTheSelectedPairAndCapturesAnotherSilentTurn() {
        val nlEn = LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.ENGLISH)
        runBlocking { commitNativeSettings(runtime, original.copy(languagePair = nlEn,
            translationEngineId = "tencent", translationSetupComplete = true,
            speechRecognitionBackend = SpeechRecognitionBackend.TINY_ASR,
            speechOutputBackend = SpeechOutputBackend.PIPER, speechOutputEnabled = false)) }
        showHome()
        prepareConversationFromMainControls()
        startCapture()
        replayAndAwaitComplete("speech-en-fixture.wav", nlEn.reverse())
        val liveCapture = requireNotNull(capture)
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOff().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag(ConversationTestTags.SPEECH_OUTPUT_UNAVAILABLE).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT_UNAVAILABLE).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsOff()
        compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS)
            .assertTextContains(context.getString(R.string.conversation_capture_active))
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled()
        assertSame(liveCapture, capture)
        assertTrue(liveCapture.running)
        val selected = runBlocking { runtime.settings.current() }
        assertEquals(nlEn, selected.languagePair)
        assertEquals(SpeechOutputBackend.PIPER, selected.speechOutputBackend)
        assertFalse(selected.speechOutputEnabled)
        recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "conversation-output-piper-unavailable")
        runBlocking { liveCapture.awaitReplay() }
        replayAndAwaitComplete("speech-en-fixture.wav", nlEn.reverse())
        assertTrue(liveCapture.running)
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).performClick()
        compose.waitUntil(30_000) { capture?.running == false }
        compose.onNodeWithTag(ConversationTestTags.OUTPUT_SETTINGS).performScrollTo().assertIsDisplayed().assertIsEnabled()
        recordRecognitionSurface(SpeechRecognitionBackend.TINY_ASR, "conversation-output-piper-idle-recovery")
    }

    private fun prepareConversationFromMainControls() {
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasTestTag(ConversationTestTags.PREPARE) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(ConversationTestTags.PREPARE).performScrollTo().performClick()
        awaitConversationReady()
    }

    private fun awaitSpeechOutputChoice(enabled: Boolean) {
        val expected = if (enabled) ToggleableState.On else ToggleableState.Off
        compose.waitUntil(60_000) {
            runtime.settings.state.value.settings?.speechOutputEnabled == enabled &&
                compose.onAllNodesWithTag(ConversationTestTags.SPEECH_OUTPUT_CHANGING).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithTag(ConversationTestTags.SPEECH_OUTPUT).fetchSemanticsNodes()
                    .singleOrNull()?.config?.get(SemanticsProperties.ToggleableState) == expected
        }
    }

    @Test fun whisperUsesSelectedPairAndRealOfflineVoicesInBothDirectionsForDutchEnglishRussian() {
        val backend = SpeechRecognitionBackend.TINY_ASR
        val nlEn = LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.ENGLISH)
        runBlocking { commitNativeSettings(runtime, original.copy(languagePair = nlEn,
            translationEngineId = "tencent", translationSetupComplete = true,
            speechRecognitionBackend = backend,
            speechOutputBackend = SpeechOutputBackend.SYSTEM_OFFLINE)) }
        showHome()
        val cases = listOf(
            Triple(nlEn, "conversation/nl-fleurs-test-0.wav", "short-human-en-right.wav"),
            Triple(LanguagePair(LanguageCatalog.DUTCH, LanguageCatalog.RUSSIAN),
                "conversation/nl-fleurs-test-1.wav", "short-human-ru-timer.wav"),
            Triple(ruEn, "short-human-ru-come.wav", "short-human-en-wait.wav"),
        )
        val sourceMeaning = mapOf(
            "conversation/nl-fleurs-test-0.wav" to listOf("organisaties", "presteren", "aanpak"),
            "conversation/nl-fleurs-test-1.wav" to listOf("varkens", "ziekte", "muggen", "mensen"),
            "short-human-en-right.wav" to listOf("turn", "right"),
            "short-human-ru-timer.wav" to listOf("останов", "таймер"),
            "short-human-ru-come.wav" to listOf("иди", "сюда"),
            "short-human-en-wait.wav" to listOf("wait", "minute"),
        )
        val failures = mutableListOf<String>()
        for ((pair, forward, reverse) in cases) {
            val current = runBlocking { runtime.settings.current().languagePair }
            if (current.target != pair.target) choose(ConversationTestTags.LANGUAGE_SECOND, pair.target)
            if (current.source != pair.source) choose(ConversationTestTags.LANGUAGE_FIRST, pair.source)
            awaitPair(pair)
            awaitConversationReady()
            startCapture()
            if (pair == nlEn) {
                runBlocking {
                    requireNotNull(capture).replay(ShortArray(32_000))
                    requireNotNull(capture).awaitReplay()
                }
                compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).assertDoesNotExist()
                assertTrue("Silence must not stop the selected capture", requireNotNull(capture).running)
                Log.i(TAG, "recognition=whisper silenceSeconds=2 acceptedTurn=false microphoneEvidence=false")
            }
            for ((asset, direction) in listOf(forward to pair, reverse to pair.reverse())) {
                replayAndAwaitComplete(asset, direction)
                val tree = recordRecognitionSurface(backend, "${direction.source.value}-${direction.target.value}")
                Log.i(TAG, "recognition=${backend.persistedId} fixture=$asset direction=${direction.id} " +
                    "complete=true microphoneEvidence=false physicalPresentationEvidence=false\n$tree")
                for (fragment in sourceMeaning.getValue(asset)) {
                    if (compose.onAllNodes(hasTestTag(ConversationTestTags.CURRENT_TURN) and
                            hasAnyDescendant(hasText(fragment, substring = true, ignoreCase = true)))
                            .fetchSemanticsNodes().size != 1) {
                        failures += "$asset (${direction.id}): missing source meaning '$fragment'"
                    }
                }
                compose.onNode(hasTestTag(ConversationTestTags.CURRENT_TURN) and
                    hasAnyDescendant(hasText(context.getString(R.string.conversation_failure_undetermined_language))))
                    .assertDoesNotExist()
            }
            compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).performClick()
            awaitFixtureState(120_000, "Whisper Stop must return to idle Start") {
                capture?.running == false &&
                    compose.onAllNodes(hasTestTag(ConversationTestTags.SESSION_ACTION) and
                        hasContentDescription(context.getString(R.string.conversation_start)) and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
            }
        }
        reopenHomeAndRuntime()
        awaitConversationReady()
        assertFalse("Whisper reopen must remain idle", requireNotNull(capture).running)
        compose.onNodeWithTag(ConversationTestTags.CURRENT_TURN).assertDoesNotExist()
        assertEquals(backend, runBlocking { runtime.settings.current().speechRecognitionBackend })
        assertTrue("Whisper lost fixture meaning: ${failures.joinToString("; ")}", failures.isEmpty())
    }

    private fun showCurrentTranslation() {
        val translation = compose.onNode(hasText(context.getString(R.string.conversation_translation)) and
            hasAnyAncestor(hasTestTag(ConversationTestTags.CURRENT_TURN)))
        translation.performScrollTo()
        val content = compose.onNodeWithTag(ConversationTestTags.CONTENT)
        val distance = translation.fetchSemanticsNode().boundsInRoot.top - content.fetchSemanticsNode().boundsInRoot.top
        content.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, distance) }
        translation.assertIsDisplayed()
    }

    private fun recordRecognitionSurface(
        backend: SpeechRecognitionBackend,
        name: String,
        captureStatus: Int? = null,
        captureReason: Int? = null,
        observation: String? = null,
    ): String {
        fun assertCaptureCue() {
            captureStatus?.let {
                compose.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS).assertIsDisplayed()
                    .assertHasNoClickAction().assertTextContains(context.getString(it))
                if (it == R.string.conversation_capture_wait) {
                    compose.onNodeWithText(context.getString(R.string.conversation_capture_active)).assertDoesNotExist()
                }
            }
            captureReason?.let {
                compose.onNodeWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true)
                    .assertTextContains(context.getString(it))
            }
        }
        assertCaptureCue()
        val evidence = File(context.filesDir, "${backend.persistedId}-recognition-proof").apply { mkdirs() }
        val tree = compose.onRoot(useUnmergedTree = true).printToString()
        val window = windowEvidence()
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            assertCaptureCue()
            File(evidence, "$name-ui.txt").writeText(listOfNotNull(window?.let {
                "screenshotPx=${screenshot.width}x${screenshot.height}\n$it"
            }, observation, tree).joinToString("\n\n"))
            File(evidence, "$name-ui.png").outputStream().use { output ->
                assertTrue(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
            }
        } finally { screenshot.recycle() }
        return tree
    }

    private fun windowEvidence(): String? {
        var evidence: String? = null
        scenario?.onActivity { activity ->
            if (activity !is MainActivity) return@onActivity
            val decor = activity.window.decorView
            val insets = requireNotNull(decor.rootWindowInsets)
            val origin = IntArray(2).also(decor::getLocationOnScreen)
            val status = insets.getInsets(WindowInsets.Type.statusBars())
            val navigation = insets.getInsets(WindowInsets.Type.navigationBars())
            val config = activity.resources.configuration
            evidence = """
                host=MainActivity windowDp=${config.screenWidthDp}x${config.screenHeightDp} fontScale=${config.fontScale} densityDpi=${config.densityDpi}
                orientation=${config.orientation} rotation=${activity.display?.rotation}
                displayBoundsPx=${activity.windowManager.maximumWindowMetrics.bounds}
                windowBoundsPx=${activity.windowManager.currentWindowMetrics.bounds}
                decorOriginPx=${origin[0]},${origin[1]} decorSizePx=${decor.width}x${decor.height}
                statusBarsVisible=${insets.isVisible(WindowInsets.Type.statusBars())} statusBarsInsetsPx=$status
                navigationBarsVisible=${insets.isVisible(WindowInsets.Type.navigationBars())} navigationBarsInsetsPx=$navigation
            """.trimIndent()
        }
        return evidence
    }

    private fun showHome(delegateDecorators: ConversationDelegateDecorators? = null, productionWindow: Boolean = false) {
        check(scenario == null)
        val host = if (productionWindow) ActivityScenario.launch(MainActivity::class.java)
            else ActivityScenario.launch(ComponentActivity::class.java)
        scenario = host
        host.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    if (shown.value) {
                        val store = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
                        DisposableEffect(store) { onDispose { store.viewModelStore.clear() } }
                        CompositionLocalProvider(LocalViewModelStoreOwner provides store) {
                            TranslatorHome(captureFactory = captureFactory, delegateDecorators = delegateDecorators,
                                screenAwake = (activity as? MainActivity)?.screenAwake)
                        }
                    }
                }
            }
        }
        compose.runOnIdle { shown.value = true }
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag(ConversationTestTags.LANGUAGE_FIRST).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun reopenHomeAndRuntime() {
        compose.runOnIdle { shown.value = false }
        compose.waitForIdle()
        runBlocking { runtime.closeAndJoin(); runtime = AppRuntime.get(context) }
        capture = null
        compose.runOnIdle { shown.value = true }
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag(ConversationTestTags.LANGUAGE_FIRST).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitCaptureWait(capture: ConversationProofFixtures.PacedCapture, reason: Int) {
        val reasonText = context.getString(reason)
        awaitFixtureState(30_000, "Expected capture closed while showing $reasonText") {
            !capture.running && compose.onAllNodesWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true)
                .fetchSemanticsNodes().any { node ->
                    node.config[SemanticsProperties.Text].any { it.text == reasonText }
                }
        }
        assertFalse("Capture must already be closed while showing $reasonText", capture.running)
    }

    private class TurnObservation {
        class Turn {
            val translated = CompletableDeferred<String>()
            val releaseTranslation = CompletableDeferred<Unit>()
            val playbackStarted = CompletableDeferred<SpeechPlaybackStart>()
            val releaseOutput = CompletableDeferred<Unit>()
            val outputCancelled = CompletableDeferred<Unit>()
        }

        @Volatile private var current: Turn? = null

        fun begin(): Turn {
            check(current == null)
            return Turn().also { current = it }
        }

        fun end(turn: Turn) {
            current = null
            turn.releaseTranslation.complete(Unit)
            turn.releaseOutput.complete(Unit)
        }

        val decorators = ConversationDelegateDecorators(
            translation = { actual ->
                object : TranslationEngine by actual {
                    override suspend fun translate(pair: LanguagePair, text: String): String {
                        val turn = current
                        val translated = try {
                            actual.translate(pair, text)
                        } catch (failure: Throwable) {
                            turn?.translated?.completeExceptionally(failure)
                            throw failure
                        }
                        turn?.let {
                            it.translated.complete(translated.trim())
                            it.releaseTranslation.await()
                        }
                        return translated
                    }
                }
            },
            output = { actual ->
                object : ConversationSpeechOutput by actual {
                    override suspend fun speak(
                        language: LanguageId, text: String, onPlaybackStarted: (SpeechPlaybackStart) -> Unit,
                    ) {
                        val turn = current
                        try {
                            actual.speak(language, text) { start ->
                                onPlaybackStarted(start)
                                turn?.playbackStarted?.complete(start)
                            }
                            if (turn != null) {
                                if (!turn.playbackStarted.isCompleted) {
                                    turn.playbackStarted.completeExceptionally(
                                        AssertionError("Native System speech returned without a user-utterance start callback"),
                                    )
                                }
                                // The delegate may already have drained. Only the pipeline's settlement is held.
                                turn.releaseOutput.await()
                            }
                        } catch (failure: Throwable) {
                            turn?.playbackStarted?.completeExceptionally(failure)
                            if (failure is CancellationException) turn?.outputCancelled?.complete(Unit)
                            throw failure
                        }
                    }
                }
            },
        )
    }

    private fun choose(button: String, language: LanguageId) {
        compose.onNodeWithTag(button).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag("${button}_option_${language.value}").performScrollTo().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasTestTag(button) and hasText(languageLabel(language), substring = true) and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitPair(pair: LanguagePair) {
        compose.waitUntil(30_000) { runtime.settings.state.value.settings?.languagePair == pair }
        assertEquals(pair, runBlocking { runtime.settings.current().languagePair })
    }

    private fun translateFixture(pair: LanguagePair, input: String) {
        val sourceControl = hasTestTag(TranslationTestTags.LANGUAGE_FIRST) and
            hasText(languageLabel(pair.source), substring = true) and isEnabled()
        val targetControl = hasTestTag(TranslationTestTags.LANGUAGE_SECOND) and
            hasText(languageLabel(pair.target), substring = true) and isEnabled()
        awaitFixtureState(45_000, "Visible requested pair and idle prepared Text owner before input") {
            compose.onAllNodes(sourceControl).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(targetControl).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasTestTag(TranslationTestTags.INPUT) and isEnabled()).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag(TranslationTestTags.TRANSLATE).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag(TranslationTestTags.PROGRESS).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag(TranslationTestTags.INPUT).performScrollTo().performTextReplacement(input)
        compose.onNodeWithTag(TranslationTestTags.INPUT).assertTextContains(input)
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        val translate = compose.onNodeWithTag(TranslationTestTags.TRANSLATE)
        translate.performScrollTo().assertIsEnabled()
        Log.i(TAG, "beforeTranslationPointer pair=${pair.id} " +
            "clippedPx=${translate.fetchSemanticsNode().boundsInRoot} " +
            "unclippedDp=${translate.getUnclippedBoundsInRoot()} " +
            "rootPx=${compose.onRoot().fetchSemanticsNode().boundsInRoot} ${textActionState()}")
        translate.assertIsDisplayed().performTouchInput { click() }
        Log.i(TAG, "afterTranslationPointer pair=${pair.id} ${textActionState()}")
        awaitFixtureState(120_000, "Actual completed requested-pair output") {
            val result = resultText()
            (result.isNotBlank() && result != context.getString(R.string.result_placeholder) &&
                compose.onAllNodes(hasTestTag(TranslationTestTags.TRANSLATE) and isEnabled()).fetchSemanticsNodes().isNotEmpty())
                || compose.onAllNodesWithTag(TranslationTestTags.RETRY).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(TranslationTestTags.RETRY).assertDoesNotExist()
        compose.onNodeWithTag(TranslationTestTags.INPUT).assertTextContains(input)
        val output = resultText()
        assertTrue(output.isNotBlank())
        assertEquals(pair, runBlocking { runtime.settings.current().languagePair })
        // Fixed evaluation input/output only; production adapters do not log conversation content.
        Log.i(TAG, "fixturePair=${pair.id} input=$input output=$output")
    }

    private fun awaitFixtureState(
        timeoutMillis: Long,
        description: String,
        diagnostics: (() -> String)? = null,
        condition: () -> Boolean,
    ) {
        try {
            compose.waitUntil(timeoutMillis, condition)
        } catch (failure: ComposeTimeoutException) {
            // Bounded diagnostics contain only this test's fixed evaluation fixtures.
            val tree = compose.onRoot(useUnmergedTree = true).printToString().take(16_384)
            throw AssertionError(
                "$description; latest=${runtime.settings.state.value.settings}; busy=${runtime.busy.value}; " +
                    "ownershipVersion=${runtime.owners.ownershipVersion.value}; ${diagnostics?.invoke().orEmpty()}\n$tree",
                failure,
            )
        }
    }

    private fun textActionState(): String =
        "progress=${compose.onAllNodesWithTag(TranslationTestTags.PROGRESS).fetchSemanticsNodes().size} " +
            "retry=${compose.onAllNodesWithTag(TranslationTestTags.RETRY).fetchSemanticsNodes().size} " +
            "enabledTranslate=${compose.onAllNodes(hasTestTag(TranslationTestTags.TRANSLATE) and isEnabled()).fetchSemanticsNodes().size} " +
            "result=${resultText().take(160)} busy=${runtime.busy.value} " +
            "ownershipVersion=${runtime.owners.ownershipVersion.value} " +
            "latestPair=${runtime.settings.state.value.settings?.languagePair}"

    private fun resultText(): String = compose.onAllNodesWithTag(
        TranslationTestTags.RESULT_TEXT, useUnmergedTree = true,
    ).fetchSemanticsNodes().flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }
        .joinToString(" ") { it.text }

    private fun chooseBackend(backend: SpeechOutputBackend) {
        clickHomeControl(compose.onNodeWithTag("settings_button"))
        compose.onNodeWithTag(SettingsTestTags.ADVANCED).performScrollTo().performClick()
        compose.onNodeWithTag(SettingsTestTags.OUTPUT_BACKEND).performScrollTo().performClick()
        compose.onNodeWithTag("${SettingsTestTags.OUTPUT_BACKEND}_option_${backend.persistedId}").performScrollTo().performClick()
        compose.onNodeWithTag(SettingsTestTags.APPLY).assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
        compose.waitUntil(30_000) { runtime.settings.state.value.settings?.speechOutputBackend == backend }
        compose.onNodeWithTag(SettingsTestTags.CLOSE).assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
    }

    private fun clickHomeControl(node: SemanticsNodeInteraction) {
        val inConversationScroll = compose.onAllNodes(
            hasTestTag("home_controls") and hasAnyAncestor(hasTestTag(ConversationTestTags.CONTENT)),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().isNotEmpty()
        val inText = compose.onAllNodesWithTag(TranslationTestTags.INPUT).fetchSemanticsNodes().isNotEmpty()
        if (inText || inConversationScroll) node.performScrollTo()
        node.assertIsEnabled().assertIsDisplayed().performTouchInput { click() }
    }

    private fun awaitPreparedConversationIdle(speechOutputEnabled: Boolean) {
        val start = hasTestTag(ConversationTestTags.SESSION_ACTION) and isEnabled() and
            hasContentDescription(context.getString(R.string.conversation_start))
        val output = if (speechOutputEnabled) " and genuine offline RU/EN System voices" else ""
        awaitFixtureState(120_000, "Prepared offline Start requires Tencent RU/EN, Whisper and VAD$output",
            diagnostics = ::preparedSpeechInventory) {
            capture?.running == false && compose.onAllNodes(start).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(start).assertIsDisplayed()
    }

    private fun preparedSpeechInventory(): String {
        val config = runtime.settings.state.value.settings?.conversationConfig()
            ?: return "Saved Conversation settings are not loaded"
        val required = runtime.catalog.requiredPackages(setOf(config.vadModelId, WhisperConversationRecognitionEngine.MODEL_ID))
        val installed = runtime.speechModels.packages.value.associate { it.id to it.state }
        return "Required speech packages: ${required.joinToString { id -> "$id=${installed[id] ?: "not in local inventory"}" }}"
    }

    private fun awaitConversationReady() {
        compose.waitUntil(120_000) {
            compose.onAllNodes(hasTestTag(ConversationTestTags.SESSION_ACTION) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun startCapture() {
        // A speaker change may still be refreshing readiness after its checked state has changed.
        awaitConversationReady()
        compose.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled().assertIsDisplayed().performClick()
        awaitFixtureState(120_000, "An enabled Start action must acquire the actual fixture capture") {
            capture?.running == true
        }
    }

    private fun replayAndAwaitComplete(asset: String, direction: LanguagePair) {
        val selected = requireNotNull(capture)
        val opening = selected.openings
        val pcm = loadPcm(asset)
        runBlocking { selected.replay(pcm) }
        val directionLabel = "${languageLabel(direction.source)} → ${languageLabel(direction.target)}"
        awaitFixtureState(120_000, "Actual complete turn for $asset and $directionLabel", diagnostics = {
            val pacing = capture?.pacing
            val currentTurn = hasTestTag(ConversationTestTags.CURRENT_TURN)
            val directedTurn = currentTurn and hasAnyDescendant(hasText(directionLabel))
            val completeTurn = currentTurn and
                hasAnyDescendant(hasText(context.getString(R.string.conversation_complete)))
            "asset=$asset deliveredFrames=${pacing?.frames} captureRunning=${capture?.running} " +
                "catchUpFrames=${pacing?.catchUpFrames} lateFrames=${pacing?.lateFrames} " +
                "maximumLatenessNanos=${pacing?.maximumLatenessNanos} " +
                "currentTurns=${compose.onAllNodes(currentTurn).fetchSemanticsNodes().size} " +
                "directedTurns=${compose.onAllNodes(directedTurn).fetchSemanticsNodes().size} " +
                "completeTurns=${compose.onAllNodes(completeTurn).fetchSemanticsNodes().size} " +
                "directedCompleteTurns=${compose.onAllNodes(directedTurn and completeTurn).fetchSemanticsNodes().size}"
        }) {
            selected.running && selected.openings > opening &&
                compose.onAllNodes(hasTestTag(ConversationTestTags.CURRENT_TURN) and
                    hasAnyDescendant(hasText(directionLabel)) and
                    hasAnyDescendant(hasText(context.getString(R.string.conversation_complete)))).fetchSemanticsNodes().isNotEmpty()
        }
        // Turn acceptance can cancel the unused replay tail; pacing remains diagnostic only.
        compose.onNode(hasTestTag(ConversationTestTags.CURRENT_TURN) and
            hasAnyDescendant(hasText(context.getString(R.string.conversation_translation)))).assertExists()
    }

    private fun languageLabel(language: LanguageId): String {
        return context.getString(checkNotNull(io.github.ngoroth.offlinetranslator.ui.languageNameResource(language)))
    }

    private fun loadPcm(asset: String): ShortArray {
        val file = File.createTempFile("shared-pair-fixture-", ".wav", context.cacheDir)
        return try {
            instrumentation.context.assets.open(asset).use { input -> file.outputStream().use { output -> input.copyTo(output) } }
            ConversationProofFixtures.readPcm(file)
        } finally { file.delete() }
    }

    private companion object { const val TAG = "SharedPairProof" }
}
