package io.github.ngoroth.offlinetranslator.listening

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.conversation.ConversationProofFixtures
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.AppRuntime
import io.github.ngoroth.offlinetranslator.runtime.requireNoNetworks
import io.github.ngoroth.offlinetranslator.sherpa.*
import io.github.ngoroth.offlinetranslator.speech.AndroidRecognitionServices
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.math.abs

/** Only PCM capture is controlled. Preparation, segmentation, recognition, translation and UI are production. */
class ListeningProductionIntegrationTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val runtime = AppRuntime.get(context)
    private val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val action get() = compose.onNodeWithTag("listening_action")
    private val evidence by lazy { File(context.filesDir, "listening-proof/" + UUID.randomUUID() + ".jsonl").also { it.parentFile!!.mkdirs() } }
    @Synchronized private fun record(vararg fields: Pair<String, Any>) { evidence.appendText(JSONObject(mapOf(*fields)).toString() + "\n") }

    @Test fun whisperForcedSilenceSeamAndOrderedAisleTail() = exercise(SpeechRecognitionBackend.WHISPER, immediate = false)
    @Test fun whisperImmediateStopRetainsPostCheckpointVoice() = exercise(SpeechRecognitionBackend.WHISPER, immediate = true)
    @Test fun qualifiedSystemTranslatesWhileAcceptingAndDrainsAisle() = exercise(SpeechRecognitionBackend.SYSTEM_OFFLINE, immediate = false)

    /** Diagnostic only: report actual outputs, never classify a homophone as a passing translation. */
    @Test fun compareAisleRecognitionContexts() = runBlocking {
        context.getSystemService(ConnectivityManager::class.java).requireNoNetworks { AssertionError("Listening proof requires an offline device") }
        val selected = runtime.settings.current()
        assertEquals(SpeechRecognitionBackend.WHISPER, selected.speechRecognitionBackend)
        assertEquals(pair, selected.listeningLanguagePair)
        assertEquals(700, selected.vadMinSilenceMs)
        val config = selected.copy(languagePair = pair).conversationConfig()
        val engine = runtime.createRecognition(config)
        try {
            engine.prepare()
            suspend fun observe(case: String, segment: SpeechSegment) {
                val result = engine.recognize(segment)
                record("context" to case, "samples" to segment.sampleCount, "original" to result.text,
                    "direction" to (result as? RecognizedUtterance)?.direction.toString())
            }
            val asset = "short-human-en-aisle.wav"
            val raw = pcm(asset, trim = false)
            observe("full pinned WAV", SpeechSegment.fromPcm(raw))
            val input = pcm(asset)
            assertEquals(39158, input.size)
            observe("whole delivered clip", SpeechSegment.fromPcm(input))
            val segments = mutableListOf<SpeechSegment>()
            SherpaSpeechSegmenter.create(runtime.speechModels, config.vadModelId, config.vadMinSilenceMs).use { vad ->
                vad.accept(input, onSegment = segments::add); vad.flush(segments::add)
            }
            observe("Conversation production context", segments.single())
            segments.clear()
            SherpaSpeechSegmenter.createListening(runtime.speechModels, config.vadModelId, config.vadMinSilenceMs).use { vad ->
                vad.accept(input, onSegment = segments::add); vad.flush(segments::add)
            }
            observe("Listening isolated context", segments.single())
            // Exact real-sample interval from whisper2, relative to the first delivered aisle sample.
            observe("Listening observed Stop tail", SpeechSegment.fromPcm(input.copyOfRange(10240, 10240 + 21504)))
        } finally { engine.closeAndJoin() }
    }

    @Test fun foregroundEvictionInterruptsTranslationAndPermitsLocalRestart() = exercise(SpeechRecognitionBackend.WHISPER, immediate = false, evict = true)

    private fun exercise(backend: SpeechRecognitionBackend, immediate: Boolean, evict: Boolean = false) {
        val network = context.getSystemService(ConnectivityManager::class.java)
        assertNull(network.activeNetwork)
        network.requireNoNetworks { AssertionError("Listening proof requires an offline device") }
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        assertTrue(audio.activePlaybackConfigurations.isEmpty())
        val selected = runBlocking { runtime.settings.current() }
        assertEquals(pair, selected.listeningLanguagePair)
        assertEquals(backend, selected.speechRecognitionBackend)
        if (backend == SpeechRecognitionBackend.SYSTEM_OFFLINE) {
            assertEquals(AndroidRecognitionServices.GOOGLE_COMPONENT, selected.speechRecognitionService)
            val identity = requireNotNull(AndroidRecognitionServices.status(context, AndroidRecognitionServices.GOOGLE_COMPONENT).identity)
            assertTrue(AndroidRecognitionServices.isQualified(identity))
            record("serviceIdentity" to identity.toString())
        }
        assertTrue(selected.translationSetupComplete)
        assertTrue("Set endpoint silence to at least 700 ms", selected.vadMinSilenceMs >= 700)
        record("backend" to backend.name, "service" to selected.speechRecognitionService.orEmpty(), "engine" to selected.translationEngineId,
            "silenceMs" to selected.vadMinSilenceMs, "immediate" to immediate, "crossfadeSamples" to 128, "trimAmplitude" to 256)
        var capture: PacedCapture? = null
        var owner: io.github.ngoroth.offlinetranslator.runtime.ListeningRuntimeOwner? = null
        var mounted by mutableStateOf(true)
        compose.setContent { if (mounted) MaterialTheme {
            ListeningRoute(runtime, { store, config -> PacedCapture(store, config).also { capture = it } }, null, true, { mounted }, {}, {}) { settings, factory, fresh ->
                runtime.createListeningOwner(settings, factory, fresh) { config ->
                    val real = runtime.createRecognition(config)
                    object : ConversationRecognitionEngine by real {
                        override suspend fun recognize(segment: SpeechSegment): ConversationRecognitionResult = try {
                            real.recognize(segment).also { record("samples" to segment.sampleCount, "original" to it.text.take(2048),
                                "recognizedDirection" to ((it as? RecognizedUtterance)?.direction.toString())) }
                        } catch (failure: Throwable) { record("recognitionException" to failure.javaClass.name); throw failure }
                    }
                }.also { owner = it }
            }
        } }
        try {
            compose.waitUntil(300_000) { compose.onAllNodes(hasTestTag("listening_action") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            action.performClick()
            compose.waitUntil(180_000) { capture?.open == true }
            val c = requireNotNull(capture)
            if (evict) {
                val fixture = pcm("short-human-en-right.wav")
                fun utterance() {
                    val before = c.boundaries.size
                    replay(c, fixture)
                    val silence = ShortArray(512)
                    repeat(60) { if (c.boundaries.size == before) c.feed(silence) }
                    assertTrue(c.boundaries.size > before)
                }
                val selectedOwner = requireNotNull(owner)
                runBlocking {
                    // Queue the trim when translation starts, not after Compose goes idle.
                    val trim = async(Dispatchers.Main, start = CoroutineStart.UNDISPATCHED) {
                        withTimeout(120_000) { selectedOwner.pipeline.state.first { it.phase == SpeechPipelinePhase.TRANSLATING } }
                        assertTrue(c.open)
                        assertEquals(SpeechPipelinePhase.TRANSLATING, selectedOwner.pipeline.state.value.phase)
                        runtime.trimMemory()
                    }
                    utterance()
                    trim.await()
                }
                compose.waitUntil(120_000) { !c.open && !selectedOwner.pipeline.state.value.sessionActive }
                assertEquals(SpeechFailureStage.TRANSLATION, selectedOwner.pipeline.state.value.error?.stage)
                assertTrue(selectedOwner.pipeline.state.value.transcripts.none { it.translation != null })
                action.assertIsNotEnabled()
                compose.onNodeWithText(context.getString(R.string.retry_action)).performScrollTo().performClick()
                compose.waitUntil(300_000) { compose.onAllNodes(hasTestTag("listening_action") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                assertFalse(c.open); assertSame(selectedOwner, owner)
                action.performClick(); compose.waitUntil(120_000) { c.open }
                utterance()
                compose.waitUntil(180_000) { visibleTranslations().any { meaningful(it, true) } }
                action.performClick(); awaitDrained(); assertFalse(c.open)
                return
            }
            val system = backend == SpeechRecognitionBackend.SYSTEM_OFFLINE
            val clip = pcm(if (system) "short-human-en-right.wav" else "speech-en-fixture.wav")
            val aisle = pcm("short-human-en-aisle.wav")
            if (!immediate && !system) runBlocking {
                SherpaSpeechSegmenter.create(runtime.speechModels, selected.vadModelId, selected.vadMinSilenceMs).use { vad ->
                    fun emit(s: SpeechSegment) { record("comparison" to "Conversation", "startWithPreroll" to vad.currentSegmentStartSample,
                        "nativeEnd" to vad.currentNativeSegmentEndSample, "samples" to s.sampleCount, "inputSamples" to aisle.size) }
                    vad.accept(aisle, onSegment = ::emit); vad.flush(::emit)
                }
                SherpaSpeechSegmenter.createListening(runtime.speechModels, selected.vadModelId, selected.vadMinSilenceMs).use { vad ->
                    fun emit(s: SpeechSegment) { record("comparison" to "Listening", "start" to vad.segmentStart, "samples" to s.sampleCount, "inputSamples" to aisle.size) }
                    vad.accept(aisle, onSegment = ::emit); vad.flush(::emit)
                }
            }
            val silence = ShortArray(512)
            val loop = crossfadeLoop(clip)
            var index = 0
            val next = ShortArray(512)
            // Place a real voiced phrase fragment across the immediate-Stop seam, not synthetic tone.
            val seamLead = 16 * 512
            val seamOffset = if (immediate) (0 until loop.size - 2 * seamLead step 512).maxBy { start ->
                (start until start + 2 * seamLead step 16).sumOf { abs(loop[it].toInt()) }
            } else 0
            fun frame() {
                if (immediate && c.untilCheckpoint() == seamLead.toLong()) index = seamOffset
                for (i in next.indices) { next[i] = loop[index]; index = (index + 1) % loop.size }
                val left = c.untilCheckpoint()
                c.feed(if (!immediate && !system && c.boundaries.none { it.forced } && left in 1..6144) silence else next)
            }
            if (system) {
                replay(c, clip); repeat(52) { c.feed(silence) }
            } else {
                val deadline = SystemClock.elapsedRealtime() + 35_000
                while (c.boundaries.none { it.forced } && SystemClock.elapsedRealtime() < deadline) frame()
                val split = c.boundaries.first { it.forced }
                assertEquals(ListeningSegmenter.CHECKPOINT.toLong(), split.end - split.start)
                assertEquals("Natural endpoints cannot stand in for the first forced checkpoint", split, c.boundaries.first())
                if (immediate) {
                    repeat(2) { frame() }
                    action.performClick()
                    compose.waitUntil(5_000) { !c.open }
                    assertTrue("Stop must be requested within 250 ms of forced emission", c.stopTime - split.time in 0..250)
                    awaitDrained()
                    val tail = c.boundaries.last()
                    assertEquals(split.end, tail.start); assertTrue(tail.terminal && tail.end > tail.start)
                    assertTrue(tail.end <= split.end + 4000)
                    assertSilent(); return
                }
                assertTrue("The real forced checkpoint must fall in pending endpoint silence", split.silence > 0)
            }
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            val producer = java.util.concurrent.FutureTask<Unit> {
                while (!finished.get()) {
                    if (system) { replay(c, clip); repeat(52) { c.feed(silence) } } else frame()
                }
            }
            val pipeline = requireNotNull(owner).pipeline
            val timeline = if (system) null else CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) {
                var previous: Triple<Long?, SpeechTranscriptStatus?, SpeechPipelinePhase>? = null
                var remaining = 64
                pipeline.state.collect { state ->
                    val row = state.transcripts.lastOrNull()
                    val key = Triple(row?.id, row?.status, state.phase)
                    if (key != previous && remaining > 0) {
                        previous = key
                        remaining--
                        record("event" to "pipelineTransition", "elapsedMs" to SystemClock.elapsedRealtime(),
                            "rowId" to (row?.id ?: -1), "rowStatus" to row?.status.toString(), "phase" to state.phase.name,
                            "error" to (row?.error ?: state.error).toString(), "accepted" to c.accepted)
                    }
                }
            }
            Thread(producer, "fixed-listening-pcm").start()
            try {
                var previousSamples = c.accepted
                for (required in 1..2) {
                    try {
                        compose.waitUntil(240_000) {
                            if (producer.isDone) producer.get()
                            visibleTranslations().count { meaningful(it, system) } >= required && c.accepted > previousSamples
                        }
                    } catch (failure: Throwable) {
                        if (!system) try {
                            val state = pipeline.state.value
                            record("event" to "progressWaitFailed", "required" to required, "exception" to failure.javaClass.name,
                                "phase" to state.phase.name, "error" to state.error.toString(), "accepted" to c.accepted,
                                "elapsedMs" to SystemClock.elapsedRealtime(), "maxLateMs" to c.maxLateMs,
                                "captureOpen" to c.open, "queued" to state.queuedSegments, "dropped" to state.droppedSegments)
                            for (row in state.transcripts) record("event" to "pipelineRow", "rowId" to row.id,
                                "status" to row.status.name, "error" to row.error.toString(), "original" to row.original.take(2048),
                                "translation" to row.translation.orEmpty().take(4096), "matches" to meaningful(row.translation.orEmpty(), false))
                            for (node in translationNodes()) {
                                val text = node.config[SemanticsProperties.Text].joinToString(" ") { it.text }
                                record("event" to "viewportRow", "tag" to node.config[SemanticsProperties.TestTag],
                                    "bounds" to node.boundsInRoot.toString(), "visible" to !node.boundsInRoot.isEmpty,
                                    "matches" to meaningful(text, false), "text" to text.take(4096))
                            }
                        } catch (diagnostic: Throwable) { if (diagnostic !== failure) failure.addSuppressed(diagnostic) }
                        throw failure
                    }
                    previousSamples = c.accepted
                    record("orderedBeforeStopNewestFirst" to visibleTranslations().toString(), "captureOpen" to c.open,
                        "accepted" to previousSamples, "elapsedMs" to SystemClock.elapsedRealtime())
                }
            } finally {
                timeline?.cancel()
                finished.set(true)
                producer.get(15, java.util.concurrent.TimeUnit.SECONDS)
            }
            repeat(55) { c.feed(silence) }
            assertTrue(c.open)
            if (!system) assertTrue(c.boundaries.any { it.start == c.boundaries.first().end && it.end > it.start })
            val previous = c.boundaries.size
            val start = c.accepted
            record("aisleInputStart" to start, "aisleInputSamples" to aisle.size)
            replay(c, aisle)
            assertEquals("Aisle must still be pending at Stop", previous, c.boundaries.size)
            assertTrue(c.accepted > start)
            action.performClick(); compose.waitUntil(5_000) { !c.open }
            awaitDrained()
            assertEquals(previous + 1, c.boundaries.size)
            val tail = c.boundaries.last(); assertTrue(tail.terminal && tail.end > start && tail.start >= start)
            val results = visibleTranslations()
            record("rendered" to results.toString(), "pipelineRows" to owner?.pipeline?.state?.value?.transcripts.toString(), "maxLateMs" to c.maxLateMs)
            val aisleText = results.filter(::aisleSeven)
            assertEquals("The final meaningful aisle translation must appear exactly once", 1, aisleText.size)
            assertEquals("The bottommost visible translation must be the drained aisle", aisleText.single(), results.first())
            record("afterStop" to aisleText.single(), "terminalResults" to aisleText.size,
                "gapVisible" to compose.onAllNodesWithText(context.getString(R.string.listening_gap)).fetchSemanticsNodes().isNotEmpty())
            assertSilent()
        } finally { compose.runOnIdle { mounted = false }; compose.waitForIdle(); runBlocking { runtime.closeAndJoin() } }
    }

    private fun assertSilent() {
        assertTrue(audio.activePlaybackConfigurations.isEmpty())
        compose.onNodeWithTag("conversation_speech_output").assertDoesNotExist()
    }
    private fun awaitDrained() = compose.waitUntil(300_000) {
        compose.onAllNodes(hasTestTag("listening_action") and isEnabled() and hasText(context.getString(R.string.conversation_start_short))).fetchSemanticsNodes().isNotEmpty()
    }
    private fun translationNodes() = compose.onAllNodes(SemanticsMatcher("Listening translation") {
        it.config.contains(SemanticsProperties.TestTag) && it.config[SemanticsProperties.TestTag].startsWith("listening_row_")
    }).fetchSemanticsNodes()

    private fun visibleTranslations() = translationNodes().filter { !it.boundsInRoot.isEmpty }
        .sortedByDescending { it.boundsInRoot.bottom }
        .also { rows ->
            val ids = rows.map { it.config[SemanticsProperties.TestTag].substringAfterLast('_').toLong() }
            assertTrue("Translations must read oldest to newest from top to bottom: $ids",
                ids.zipWithNext().all { (lower, upper) -> lower > upper })
        }.map { it.config[SemanticsProperties.Text].joinToString(" ") { value -> value.text } }
    private fun aisleSeven(text: String): Boolean {
        val normalized = ConversationProofFixtures.normalizedText(text)
        return Regex("\\b(?:7|семь|седьм(?:ой|ом|ому|ого))\\b").containsMatchIn(normalized) &&
            Regex("(?:проход|ряд|отдел|коридор)").containsMatchIn(normalized) && !ConversationProofFixtures.hasNegation(text)
    }
    @Test fun fixtureMeaningRejectsOppositePolarityAndWrongNumbers() {
        assertTrue(meaningful("Поверните направо", true)); assertTrue(meaningful("Поворачивайте в правую сторону", true))
        assertFalse(meaningful("Вы правы", true)); assertFalse(meaningful("Не поворачивайте направо", true))
        assertTrue(aisleSeven("Перейдите в седьмой ряд")); assertTrue(aisleSeven("Пройдите в проход 7")); assertFalse(aisleSeven("ряд 17"))
    }
    private fun meaningful(text: String, system: Boolean): Boolean = if (system) ConversationProofFixtures.normalizedText(text).let {
        Regex("(?:поверн|поворач)").containsMatchIn(it) && Regex("\\b(?:(?:на|в)\\s*право|в\\s+правую\\s+сторону)\\b").containsMatchIn(it) && !ConversationProofFixtures.hasNegation(it)
    }
        else listOf("желт", "жёлт", "ламп", "фонар", "сумерк", "квартал", "бордел").count { text.contains(it, true) } >= 2

    private fun pcm(asset: String, trim: Boolean = true): ShortArray {
        val file = File.createTempFile("listening-fixture-", ".wav", context.cacheDir)
        val raw = try {
            instrumentation.context.assets.open(asset).use { input -> file.outputStream().use { input.copyTo(it) } }
            ConversationProofFixtures.readPcm(file)
        } finally { file.delete() }
        if (!trim) return raw
        val start = raw.indexOfFirst { abs(it.toInt()) >= 256 }; val end = raw.indexOfLast { abs(it.toInt()) >= 256 } + 1
        require(start >= 0 && end > start + 512)
        record("asset" to asset, "trimStart" to start, "trimEnd" to end)
        return raw.copyOfRange(start, end)
    }
    private fun crossfadeLoop(input: ShortArray): ShortArray = input.copyOf(input.size - 128).also { out ->
        for (i in 0 until 128) out[i] = ((input[out.size + i] * (128-i) + input[i] * i) / 128).toShort()
    }
    private fun replay(c: PacedCapture, input: ShortArray) {
        var i = 0
        while (i < input.size) { val n = minOf(512, input.size - i); c.feed(input, i, n); i += n }
    }

    private data class Boundary(val start: Long, val end: Long, val forced: Boolean, val silence: Int, val terminal: Boolean, val time: Long)
    private inner class PacedCapture(val store: SpeechModelStore, val config: ConversationSessionConfig) : SpeechCaptureEngine {
        private lateinit var segmenter: ListeningSegmenter
        private lateinit var listener: SpeechCaptureListener
        val boundaries = java.util.concurrent.CopyOnWriteArrayList<Boundary>()
        @Volatile var open = false
        @Volatile var stopTime = 0L
        private var released = false
        @Volatile var accepted = 0L
        private var clockStart = 0L
        @Volatile var maxLateMs = 0L
        fun untilCheckpoint() = (segmenter.nextCheckpoint ?: Long.MAX_VALUE) - accepted
        override suspend fun start(listener: SpeechCaptureListener) {
            segmenter = SherpaSpeechSegmenter.createListening(store, config.vadModelId, config.vadMinSilenceMs)
            released = false; clockStart = 0L; accepted = 0
            this.listener = listener; open = true
        }
        private fun boundary(segment: SpeechSegment, terminal: Boolean) {
            val b = Boundary(segmenter.segmentStart, segmenter.segmentStart + segment.sampleCount, segmenter.forced,
                segmenter.pendingSilenceSamples, terminal, SystemClock.elapsedRealtime())
            boundaries.add(b)
            record("start" to b.start, "end" to b.end, "forced" to b.forced, "pendingSilence" to b.silence, "terminal" to terminal)
        }
        fun feed(pcm: ShortArray, offset: Int = 0, n: Int = pcm.size - offset) {
            if (clockStart == 0L) clockStart = SystemClock.elapsedRealtime()
            val deadline = clockStart + (accepted + n) * 1000 / 16000
            val wait = deadline - SystemClock.elapsedRealtime()
            if (wait > 0) SystemClock.sleep(wait)
            val late = SystemClock.elapsedRealtime() - deadline
            maxLateMs = maxOf(maxLateMs, late)
            check(late < 250) { "Fixture delivery missed sample deadline by $late ms" }
            synchronized(this) {
                check(open)
                segmenter.accept(pcm, offset, n) { boundary(it, false); listener.onSegment(it) }
                accepted = segmenter.acceptedSampleCount
            }
            assertTrue("Listening must not start playback", audio.activePlaybackConfigurations.isEmpty())
        }
        @Synchronized override fun interruptCurrent() { open = false }
        override suspend fun stop(flush: Boolean): SpeechSegment? = synchronized(this) {
            if (released || !::segmenter.isInitialized) return@synchronized null
            stopTime = SystemClock.elapsedRealtime(); open = false
            var tail: SpeechSegment? = null
            try {
                if (flush) segmenter.flush { boundary(it, true); tail?.let(listener::onFinalSegment); tail = it }
                tail
            } finally { released = true; segmenter.close() }
        }
        override fun close() { interruptCurrent() }
    }
}
