package io.github.ngoroth.offlinetranslator.runtime

import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.conversation.ConversationProofFixtures
import io.github.ngoroth.offlinetranslator.conversation.ConversationViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

/** Real production VM and controller with official RU PCM through native VAD, TinyASR, MT, TTS, playback. */
class RuntimeSettingsNativeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var runtime: AppRuntime
    private lateinit var original: AppSettings
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    @Before fun setUp() = runBlocking {
        runtime = AppRuntime.get(context)
        original = runtime.settings.current()
        val config = AppSettings(
            speechOutputBackend = SpeechOutputBackend.PIPER,
            translationEngineId = "tencent",
        )
        commitNativeSettings(runtime, config)
    }

    @After fun tearDown() {
        scope.cancel()
        if (!::original.isInitialized) return
        runBlocking {
            runtime.closeAndJoin()
            val restoring = AppRuntime.get(context)
            try {
                commitNativeSettings(restoring, original)
                assertEquals(original, restoring.settings.current())
            } finally {
                restoring.closeAndJoin()
            }
        }
    }

    @Test fun preparedRuntimeOwnerProcessesOfficialRussianFixture() = runBlocking {
        val config = runtime.settings.current().conversationConfig()
        var pacedCapture: ConversationProofFixtures.PacedCapture? = null
        val owner = runtime.createConversationOwner(config) { store, sel ->
            ConversationProofFixtures.PacedCapture(scope, store, sel.vadModelId, sel.vadMinSilenceMs).also {
                pacedCapture = it
            }
        }
        val viewModel = ConversationViewModel(owner, runtime.owners,
            saveSpeechOutput = { enabled, fresh -> runtime.saveSpeechOutput(owner, enabled, fresh) },
            speechOutputProblem = { runtime.speechOutputProblem(owner.config) })

        try {
            assertEquals("Prepared translation weights required; no downloads", ModelAvailability.READY, owner.translation.prepareLocal())
            assertTrue("Selected speech resources must be ready", runtime.conversationReady(owner))
            withTimeout(30_000) { viewModel.ready.first { it } }

            viewModel.start()
            withTimeout(30_000) {
                owner.pipeline.state.first { it.phase == ConversationPhase.LISTENING || it.phase == ConversationPhase.ERROR }
            }
            assertEquals(ConversationPhase.LISTENING, owner.pipeline.state.value.phase)
            assertTrue("Runtime controller must report busy during active session", runtime.busy.value)

            // Settings save must be rejected while the session is active without modifying persisted settings
            val beforeBusyApply = runtime.settings.current()
            assertFalse(runtime.applySettings(AppSettings(vadMinSilenceMs = 1200)))
            assertEquals(beforeBusyApply, runtime.settings.current())

            val pcm = loadOfficialRussianPcm()
            val capture = requireNotNull(pacedCapture)
            val previousId = owner.pipeline.state.value.transcripts.lastOrNull()?.id ?: 0L

            capture.replay(pcm)
            withTimeout(45_000) {
                owner.pipeline.state.first { state ->
                    state.transcripts.any { it.id > previousId && it.status == ConversationTranscriptStatus.COMPLETE }
                }
            }
            val completed = owner.pipeline.state.value.transcripts.last { it.id > previousId }
            assertEquals(ConversationTranscriptStatus.COMPLETE, completed.status)
            val direction = checkNotNull(completed.direction)
            assertEquals(LanguageCatalog.RUSSIAN, direction.source)
            assertEquals(LanguageCatalog.ENGLISH, direction.target)
            val translatedText = checkNotNull(completed.translation)
            assertTrue("Translation must be non-empty", translatedText.isNotBlank())

            viewModel.stop()
            withTimeout(15_000) {
                owner.pipeline.state.first { !it.sessionActive }
            }
            assertFalse("Pipeline must not be active after stop", owner.pipeline.state.value.sessionActive)
        } finally {
            viewModel.disposeAndJoin()
        }
    }

    @Test fun obsoleteRecognitionSettingsDoNotReplaceTinyAsrOrOpenStaleCapture() = runBlocking {
        val originalSettings = runtime.settings.current()
        val serializer = io.github.ngoroth.offlinetranslator.settings.AppSettingsSerializer()
        val bytes = java.io.ByteArrayOutputStream()
        serializer.writeTo(originalSettings, bytes)
        val legacy = org.json.JSONObject(bytes.toString("UTF-8"))
            .put("speechRecognitionBackend", "system-offline")
            .put("speechRecognitionService", "missing.provider/.RecognitionService")
        val obsolete = serializer.readFrom(legacy.toString().byteInputStream())
        assertEquals(originalSettings, obsolete)
        val owner = runtime.createConversationOwner(obsolete.conversationConfig())
        try {
            assertTrue(runtime.applySettings(obsolete))
            assertEquals(originalSettings, runtime.settings.current())
            assertTrue(runtime.owners.isCurrent(owner))
        } finally { runtime.release(owner) }
        val stale = obsolete.copy(vadMinSilenceMs = if (obsolete.vadMinSilenceMs == 700) 800 else 700)
        assertNull(runtime.createConversationOwnerIfUnowned(stale.conversationConfig()) { _, _ ->
            error("Stale capture must not open")
        })
        runtime.closeAndJoin()
        runtime = AppRuntime.get(context)
        assertEquals(originalSettings, runtime.settings.current())
    }

    @Test fun setupCannotStealAnOwnerAndCommitsItsChoiceOnlyOnce() = runBlocking {
        for (engineId in listOf("tencent", "mozilla")) {
            runtime.settings.save(runtime.settings.current().copy(translationSetupComplete = false))
            var closed = false
            val contender = object : RuntimeOwner {
                override val isBusy = false
                override val activity = kotlinx.coroutines.flow.MutableStateFlow(false)
                override fun interrupt() = Unit
                override suspend fun closeAndJoin(): Result<Unit> { closed = true; return Result.success(Unit) }
            }
            runtime.owners.replace { contender }
            assertFalse(runtime.completeTranslationSetup(engineId))
            assertFalse(runtime.settings.current().translationSetupComplete)
            assertTrue(runtime.owners.isCurrent(contender))
            assertFalse(closed)
            runtime.owners.release(contender)
            assertTrue(runtime.completeTranslationSetup(engineId))
            val selected = runtime.settings.current()
            assertTrue(selected.translationSetupComplete)
            assertEquals(engineId, selected.translationEngineId)
            val other = if (engineId == "tencent") "mozilla" else "tencent"
            assertFalse(runtime.completeTranslationSetup(other))
            assertEquals(selected, runtime.settings.current())
            assertTrue(runtime.applySettings(selected.copy(translationSetupComplete = false)))
            assertTrue(runtime.settings.current().translationSetupComplete)
            assertTrue(runtime.updateLanguagePair(selected.languagePair, selected.languagePair.reverse()))
            val swapped = selected.copy(languagePair = selected.languagePair.reverse())
            assertEquals(swapped, runtime.settings.current())
            runtime.closeAndJoin()
            runtime = AppRuntime.get(context)
            assertEquals(swapped, runtime.settings.current())
            assertFalse(runtime.completeTranslationSetup(other))
            assertEquals(swapped, runtime.settings.current())
        }
    }

    private fun loadOfficialRussianPcm(): ShortArray {
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val temp = File(context.cacheDir, "temp-native-ru.wav")
        testContext.assets.open("speech-ru-fixture.wav").use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        }
        try {
            return ConversationProofFixtures.readPcm(temp)
        } finally {
            temp.delete()
        }
    }
}
