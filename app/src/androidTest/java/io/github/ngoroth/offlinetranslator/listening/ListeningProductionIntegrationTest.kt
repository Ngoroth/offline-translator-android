package io.github.ngoroth.offlinetranslator.listening

import android.Manifest
import android.graphics.Bitmap
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.os.SystemClock
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.conversation.ConversationProofFixtures
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.AppRuntime
import io.github.ngoroth.offlinetranslator.runtime.ListeningCaptureRequest
import io.github.ngoroth.offlinetranslator.runtime.ListeningSelection
import io.github.ngoroth.offlinetranslator.runtime.ListeningRuntimeOwner
import io.github.ngoroth.offlinetranslator.runtime.ListeningTranslationLease
import io.github.ngoroth.offlinetranslator.runtime.RecognitionSelection
import io.github.ngoroth.offlinetranslator.runtime.requireNoNetworks
import io.github.ngoroth.offlinetranslator.sherpa.*
import io.github.ngoroth.offlinetranslator.speech.AndroidRecognitionServices
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.WeakHashMap
import java.util.concurrent.FutureTask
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

    /** Staged offline fast speech or the five-minute, 30-detail reference lecture. */
    @Test fun quietBoundaryReplay() {
        val argument = InstrumentationRegistry.getArguments().getString("early")
        org.junit.Assume.assumeNotNull(argument)
        val early = requireNotNull(argument).toBooleanStrict()
        val lecture = InstrumentationRegistry.getArguments().getString("lecture")?.toBooleanStrict() ?: false
        val trace = DraftPerformanceEvidence(File(context.filesDir, "quiet-$early.jsonl"), intArrayOf())
        val render = DraftRenderEvidence(trace)
        val samples = if (lecture) 4_800_000 else 798_566
        val bytes = File(context.filesDir, "fast-input.pcm").inputStream().use { it.readNBytes(samples * 2 + 1) }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val expected = if (lecture) "1b4d78d88d0450252ee5733861c8774ee1414372e36b148ce721c419ad7aa2bc"
            else "2ed074e326f5e4528695c5d3410e04afdf0cbbf6f9d2864e4b22b3fbaa475fb6"
        assertEquals(expected, hash)
        val input = ShortArray(bytes.size / 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(input)
        val settings = runBlocking { runtime.settings.current() }
        assertEquals(if (lecture) pair else pair.reverse(), settings.listeningLanguagePair)
        assertEquals("tencent", settings.translationEngineId)
        assertEquals(SpeechRecognitionBackend.TINY_ASR, settings.speechRecognitionBackend)
        val network = context.getSystemService(ConnectivityManager::class.java)
        assertNull(network.activeNetwork)
        var capture: PacedCapture? = null
        var owner: ListeningRuntimeOwner? = null
        var mounted by mutableStateOf(true)
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalListeningRenderObserver provides render) {
                MaterialTheme {
                    ListeningRoute(runtime, ListeningCaptureRequest.Segmented { store, config ->
                        PacedCapture(store, config, trace, earlyBoundaries = true, adaptive = early).also { capture = it }
                    }, null, true, { mounted }, {}, {}) { selected, factory, fresh ->
                        runtime.createListeningOwner(selected, factory, fresh, trace::observe, trace::observe)
                            .also { owner = it }
                    }
                }
            }
        }
        var producer: Thread? = null
        try {
            awaitDrained()
            val active = requireNotNull(owner)
            val version = requireNotNull(active.translation.artifactUpdate?.state?.value?.activeProvider).sdkVersion
            assertTrue(version.contains("Hy-MT3-1.8B Q4_K_M 4c4370b3"))
            trace.record("prepared", "version" to version, "early" to early, "sha256" to hash)
            action.performClick()
            compose.waitUntil(60_000) { capture?.open == true && active.pipeline.state.value.captureActive }
            val c = requireNotNull(capture)
            val feed = FutureTask {
                trace.record("feedBegin")
                replay(c, input)
                trace.record("feedEnd")
            }
            producer = Thread(feed).also { it.start() }
            compose.waitUntil(samples / 16L + 50_000) { feed.isDone }
            feed.get()
            action.performClick()
            awaitDrained()
            compose.waitForIdle()
            val result = active.pipeline.state.value
            trace.record("settled", "state" to trace.state(result), "maxLateMs" to c.maxLateMs)
            assertEquals(input.size.toLong(), c.accepted)
            assertFalse(result.sessionActive)
            assertTrue(result.transcripts.isNotEmpty())
            assertSilent()
            assertNull(network.activeNetwork)
        } finally {
            try {
                capture?.interruptCurrent()
                producer?.join(2_000)
                compose.runOnIdle { mounted = false }
                runBlocking { runtime.closeAndJoin() }
            } finally {
                trace.write()
            }
        }
    }

    @Test fun preparedRussianListeningShowsTimerTranslation() {
        assertEquals(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH),
            runBlocking { runtime.settings.current() }.listeningLanguagePair)
        var capture: PacedCapture? = null
        var mounted by mutableStateOf(true)
        compose.setContent {
            if (mounted) MaterialTheme {
                ListeningRoute(runtime, ListeningCaptureRequest.Segmented { store, config -> PacedCapture(store, config).also { capture = it } },
                    null, true, { mounted }, {}, {})
            }
        }
        try {
            awaitDrained()
            action.performClick()
            compose.waitUntil(60_000) { capture?.open == true }
            val input = requireNotNull(capture)
            replay(input, pcm("short-human-ru-timer.wav"))
            action.performClick()
            awaitDrained()
            val translations = visibleTranslations()
            assertTrue("Expected an English timer instruction, got $translations", translations.any {
                it.contains("timer", ignoreCase = true) && it.contains("stop", ignoreCase = true)
            })
            assertSilent()
        } finally {
            compose.runOnIdle { mounted = false }
            runBlocking { runtime.closeAndJoin() }
        }
    }

    @Test fun whisperForcedSilenceSeamAndOrderedAisleTail() = shortWhisper(flushOnly = false)
    @Test fun whisperImmediateStopRetainsPostCheckpointVoice() = shortWhisper(flushOnly = true)
    @Test fun qualifiedSystemTranslatesWhileAcceptingAndDrainsAisle() = exercise(SpeechRecognitionBackend.SYSTEM_OFFLINE, immediate = false)
    @Test fun whisperStreamPerformance() = streamPerformance()
    @Test fun whisperStreamLecture() = streamPerformance(lecture = true)
    @Test fun earlyBoundaryLecture() = streamPerformance(lecture = true, earlyBoundaries = true)
    @Test fun earlyBoundaryHoldout() = streamPerformance(lecture = true, earlyBoundaries = true, holdout = true)

    @Test fun whisperStreamFirstWindowRecoversAndStopDrains() {
        val pcm = draftPcm()
        val network = context.getSystemService(ConnectivityManager::class.java)
        assertNull(network.activeNetwork)
        assertTrue(network.allNetworks.isEmpty())
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        assertSilent()
        val selected = runBlocking { runtime.settings.current() }
        assertEquals(pair, selected.listeningLanguagePair)
        assertEquals(SpeechRecognitionBackend.TINY_ASR, selected.speechRecognitionBackend)
        assertEquals("vad-silero-6.2.2", selected.vadModelId)
        assertEquals(700, selected.vadMinSilenceMs)
        val modelId = io.github.ngoroth.offlinetranslator.sherpa.WhisperConversationRecognitionEngine.MODEL_ID
        assertEquals("asr-whisper-small-multilingual-int8", modelId)
        assertEquals("tencent", selected.translationEngineId)
        assertTrue(selected.translationSetupComplete)

        val activeTrace = java.util.concurrent.atomic.AtomicReference<DraftPerformanceEvidence>()
        val capture = java.util.concurrent.atomic.AtomicReference<PacedStream>()
        val windows = java.util.concurrent.CopyOnWriteArrayList<Map<String, Any>>()
        val agreements = java.util.concurrent.CopyOnWriteArrayList<Map<String, Any>>()
        val closures = java.util.concurrent.CopyOnWriteArrayList<Map<String, Any>>()
        val failures = java.util.concurrent.CopyOnWriteArrayList<String>()
        var mounted by mutableStateOf(true)
        var owner: ListeningRuntimeOwner? = null
        compose.setContent {
            if (mounted) MaterialTheme {
                val observer = ListeningStreamObserver { event, fields ->
                    activeTrace.get().record(event, *fields.toList().toTypedArray())
                    when (event) {
                        "window" -> windows.add(fields)
                        "agreement" -> agreements.add(fields)
                        "closure" -> closures.add(fields)
                        "windowRejected", "streamRejected", "audioGap" -> failures.add(event)
                        else -> Unit
                    }
                }
                ListeningRoute(runtime, ListeningCaptureRequest.Rolling(pair, modelId, observer) { store, config ->
                    SherpaSpeechCaptureEngine(context, store, config.vadModelId, config.vadMinSilenceMs,
                        listening = true, whisperDirection = config.pair, whisperModelId = requireNotNull(config.modelId),
                        streamObserver = config.observer, openPcm = {
                            PacedStream(activeTrace.get()).also { it.begin(); capture.set(it) }
                        })
                }, null, true, { mounted }, {}, {}) { settings, factory, fresh ->
                    runtime.createListeningOwner(settings, factory, fresh).also { owner = it }
                }
            }
        }
        val englishCue = Regex(
            """\bwait\b[^.!?]*\bplatform\s*(?:6|six)\b[^.!?]*\b(?:do\s+not|don['’]t|never)\s+board\b[^.!?]*\bplatform\s*(?:4|four)\b""",
            RegexOption.IGNORE_CASE)
        val russianCue = Regex(
            """\b(?:ждите|ожидайте|подождите|ожидать)\b[^.!?]*(?:(?:платформ\p{L}*|перрон\p{L}*|пут\p{L}*)\s*(?:№\s*)?6|(?:6[-–]?\p{L}*|шест\p{L}*)\s+(?:платформ\p{L}*|перрон\p{L}*|пут\p{L}*))[^.!?]*\bне\s+(?:садитесь|садиться|производите\s+посадку|заходите|входите|входить|сесть|нужно\s+садиться)\b[^.!?]*(?:(?:платформ\p{L}*|перрон\p{L}*|пут\p{L}*)\s*(?:№\s*)?4|(?:4[-–]?\p{L}*|четв[её]рт\p{L}*)\s+(?:платформ\p{L}*|перрон\p{L}*|пут\p{L}*))""",
            RegexOption.IGNORE_CASE)
        try {
            compose.waitUntil(300_000) {
                compose.onAllNodes(hasTestTag("listening_action") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            val activeOwner = requireNotNull(owner)
            val provider = requireNotNull(activeOwner.translation.artifactUpdate?.state?.value?.activeProvider)
            assertTrue(provider.sdkVersion.contains("Hy-MT3-1.8B Q4_K_M 4c4370b3"))
            for (growth in listOf(true, false)) {
                val variant = if (growth) "growth" else "immediate-stop"
                val trace = DraftPerformanceEvidence(File(context.filesDir, "listening-proof/whisper-first-window-$variant.jsonl"))
                activeTrace.set(trace)
                windows.clear(); agreements.clear(); closures.clear(); failures.clear()
                trace.record("setup", "variant" to variant, "fixtureSha256" to DRAFT_WAV_SHA256,
                    "marksSha256" to DRAFT_MARKS_SHA256, "translator" to provider.sdkVersion,
                    "source" to pair.source.value, "target" to pair.target.value, "silenceMs" to selected.vadMinSilenceMs)
                try {
                    action.performClick()
                    val pipeline = activeOwner.pipeline
                    compose.waitUntil(180_000) { pipeline.state.value.captureActive }
                    val input = requireNotNull(capture.get())
                    var offset = 0
                    fun feedTo(end: Int) {
                        input.resumePacing()
                        while (offset < end) {
                            val edge = DRAFT_CUE_ENDS.firstOrNull { it in (offset + 1)..end } ?: end
                            // Keep full packets nearest the checkpoint so only its last packet can cross the decode tick.
                            val count = (edge - offset) % 512
                            val n = if (count == 0) 512 else count
                            input.feed(pcm, offset, n)
                            offset += n
                        }
                    }
                    val checkpoints = if (growth) listOf(48_640, 72_857, 96_921) else listOf(48_640)
                    for ((index, end) in checkpoints.withIndex()) {
                        feedTo(end)
                        compose.waitUntil(15_000) { agreements.size > index || failures.isNotEmpty() }
                        assertTrue(failures.toString(), failures.isEmpty())
                        assertEquals(end.toLong(), agreements[index].getValue("covered"))
                    }
                    assertEquals(checkpoints.map(Int::toLong), windows.map { it.getValue("endSample") })
                    assertTrue(windows.all { it["endpoint"] == false && it["tokenTimestamps"] == false })
                    if (growth) {
                        val last = agreements.last().getValue("settled") as Long
                        assertTrue(last > (windows.first().getValue("startSample") as Long))
                        if (windows.any { it["degradation"] != "NONE" }) {
                            assertTrue((windows.last().getValue("alignedCount") as Int) > 0)
                        }
                    } else feedTo(67_737)
                    trace.record("stopRequested", "acceptedSamples" to input.accepted)
                    action.performClick()
                    awaitDrained()
                    val state = pipeline.state.value
                    trace.record("finished", "state" to trace.state(state))
                    assertTrue(failures.toString(), failures.isEmpty())
                    assertEquals(offset.toLong(), input.accepted)
                    assertFalse(input.open)
                    assertNull(state.error)
                    assertEquals(0, state.droppedSegments)
                    assertFalse(state.queueOverflow)
                    assertEquals(offset.toLong(), closures.last().getValue("endSample"))
                    val liveEnds = windows.filter { it["endpoint"] == false }.map { it.getValue("endSample") }
                    assertEquals(checkpoints.map(Int::toLong), liveEnds)
                    if (!growth) assertEquals(listOf(67_737L),
                        windows.filter { it["endpoint"] == true }.map { it.getValue("endSample") })
                    val closedText = closures.map { it.getValue("text").toString() }.filter(String::isNotBlank)
                    assertEquals(closedText, state.transcripts.map { it.original })
                    assertTrue(state.transcripts.all { it.status == SpeechTranscriptStatus.COMPLETE })
                    assertEquals(1, closedText.sumOf { englishCue.findAll(it).count() })
                    assertEquals(1, state.transcripts.sumOf { russianCue.findAll(it.translation.orEmpty()).count() })
                    assertTrue(englishCue.containsMatchIn(closedText.first()))
                    assertTrue(russianCue.containsMatchIn(state.transcripts.first().translation.orEmpty()))
                    assertSilent()
                    assertNull(network.activeNetwork)
                    assertTrue(network.allNetworks.isEmpty())
                } finally { trace.write() }
            }
        } finally {
            compose.runOnIdle { mounted = false }
            runBlocking { runtime.closeAndJoin() }
        }
    }

    private fun shortWhisper(flushOnly: Boolean, evict: Boolean = false) {
        val trace = DraftPerformanceEvidence(File(context.filesDir, "listening-proof/whisper-short-$flushOnly.jsonl"))
        val closures = java.util.concurrent.CopyOnWriteArrayList<String>()
        var mounted by mutableStateOf(true)
        var source: PacedStream? = null
        var owner: ListeningRuntimeOwner? = null
        compose.setContent {
            if (mounted) MaterialTheme {
                val observer = ListeningStreamObserver { event, fields ->
                    trace.record(event, *fields.toList().toTypedArray())
                    if (event == "closure" && fields.getValue("text").toString().isNotBlank()) {
                        closures += fields.getValue("text").toString()
                    }
                }
                ListeningRoute(runtime, ListeningCaptureRequest.Rolling(pair, WhisperConversationRecognitionEngine.MODEL_ID, observer) { store, config ->
                    val paced = PacedStream(trace)
                    source = paced
                    SherpaSpeechCaptureEngine(context, store, config.vadModelId, config.vadMinSilenceMs,
                        listening = true, whisperDirection = config.pair, openPcm = { paced.also { it.begin() } },
                        whisperModelId = requireNotNull(config.modelId), streamObserver = config.observer)
                }, null, true, { mounted }, {}, {}) { settings, factory, fresh ->
                    check(settings.speechRecognitionBackend == SpeechRecognitionBackend.TINY_ASR)
                    runtime.createListeningOwner(settings, factory, fresh).also { owner = it }
                }
            }
        }
        try {
            compose.waitUntil(300_000) { compose.onAllNodes(hasTestTag("listening_action") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            action.performClick()
            compose.waitUntil(180_000) { owner?.pipeline?.state?.value?.captureActive == true }
            val input = requireNotNull(source)
            fun play(asset: String) {
                val samples = pcm(asset)
                for (offset in samples.indices step 512) input.feed(samples, offset, minOf(512, samples.size - offset))
            }
            if (!flushOnly) {
                play("short-human-en-right.wav")
                val silence = ShortArray(512)
                repeat(40) { input.feed(silence) }
                compose.waitUntil(120_000) { closures.size == 1 }
                assertTrue(input.open)
                if (evict) {
                    val pipeline = requireNotNull(owner).pipeline
                    compose.waitUntil(120_000) { pipeline.state.value.phase == SpeechPipelinePhase.TRANSLATING }
                    compose.runOnIdle { runtime.trimMemory() }
                    awaitDrained()
                    assertFalse(input.open)
                    assertTrue(pipeline.state.value.transcripts.none { it.translation != null })
                    compose.onNodeWithText(context.getString(R.string.retry_action)).performScrollTo().performClick()
                    compose.waitUntil(300_000) { compose.onAllNodes(hasTestTag("listening_action") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                    action.performClick()
                    compose.waitUntil(120_000) { input.open }
                    closures.clear()
                    play("short-human-en-right.wav")
                    repeat(40) { input.feed(silence) }
                    compose.waitUntil(120_000) { closures.size == 1 }
                }
            }
            play("short-human-en-aisle.wav")
            val expectedPrior = if (flushOnly) 0 else 1
            assertEquals(expectedPrior, closures.size)
            action.performClick()
            awaitDrained()
            assertEquals(expectedPrior + 1, closures.size)
            val rows = requireNotNull(owner).pipeline.state.value.transcripts
            assertEquals(closures.toList(), rows.map { it.original })
            assertTrue(rows.all { it.status == SpeechTranscriptStatus.COMPLETE })
            val visible = visibleTranslations()
            assertEquals("The final aisle instruction must be visible exactly once", 1, visible.count(::aisleSeven))
            assertTrue(aisleSeven(visible.first()))
            if (!flushOnly) assertTrue(visible.any { meaningful(it, true) })
            assertFalse(input.open)
            assertSilent()
        } finally {
            try { compose.runOnIdle { mounted = false }; runBlocking { runtime.closeAndJoin() } }
            finally { trace.write() }
        }
    }

    private fun streamPerformance(lecture: Boolean = false, earlyBoundaries: Boolean = false, holdout: Boolean = false) {
        val variant = when {
            holdout -> "early-holdout"
            earlyBoundaries -> "early-lecture"
            lecture -> "whisper-lecture"
            else -> "whisper-stream"
        }
        val cueEnds = when {
            holdout -> intArrayOf(519976, 1036113, 1497038, 1961352, 2416316, 2907141, 3390150, 3832814, 4316448, 4796188)
            lecture -> intArrayOf(474047, 974173, 1453601, 1917917, 2407609, 2878422, 3355277, 3859485, 4333819, 4800000)
            else -> DRAFT_CUE_ENDS
        }
        val wavSha = when {
            holdout -> "e4367aee9f7a3678ee42d1d1ab7f08dcfd4e63e1744f72332f6921ae2ec4e3b2"
            lecture -> "70b1d95e10417d084bfd9eee06efcd760bf3cd49d7b01f0ffd416c3edeb27075"
            else -> DRAFT_WAV_SHA256
        }
        val tailSamples = if (lecture) 0 else 88_000
        val trace = DraftPerformanceEvidence(File(context.filesDir, "listening-proof/draft-performance-$variant.jsonl"), cueEnds)
        val render = DraftRenderEvidence(trace)
        var mounted by mutableStateOf(true)
        var owner: ListeningRuntimeOwner? = null
        var capture: PacedStream? = null
        var segmentedCapture: PacedCapture? = null
        var contentInstalled = false
        var producer: FutureTask<Unit>? = null
        var pcmThread: Thread? = null
        val timeline = ListeningObservationTimeline()
        val liveFullyDrawnTranslations = mutableSetOf<String>()
        var stopRequested = false
        fun inspect(phase: String, state: SpeechPipelineState) {
            val start = System.nanoTime()
            val nodes = compose.onAllNodes(SemanticsMatcher("Listening translation surfaces") {
                val tag = it.config.getOrElse(SemanticsProperties.TestTag) { "" }
                tag == "listening_draft" || tag.startsWith("listening_row_")
            }).fetchSemanticsNodes()
            val view = compose.runOnIdle {
                val semantics = nodes.associate { node ->
                    node.config[SemanticsProperties.TestTag] to
                        (node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } to node.boundsInRoot)
                }
                render.snapshot(semantics)
            }
            val end = System.nanoTime()
            if (phase == "live" && !stopRequested && state.captureActive) {
                val surfaces = view.getJSONArray("surfaces")
                for (index in 0 until surfaces.length()) {
                    val spans = surfaces.getJSONObject(index).optJSONObject("draw")
                        ?.getJSONArray("fullyVisibleSpans") ?: continue
                    for (span in 0 until spans.length()) liveFullyDrawnTranslations += spans.getJSONObject(span).getString("text")
                }
            }
            val observation = timeline.observe(end)
            observation.holeAfterNs?.let { after ->
                trace.record("observationHole", "afterNs" to after, "beforeNs" to end, "phase" to phase)
            }
            trace.record("inspection", "phase" to phase, "startNs" to start, "endNs" to end,
                "acceptedSamples" to (segmentedCapture?.accepted ?: capture?.accepted ?: 0L), "pipeline" to trace.state(state), "view" to view,
                "continuityRun" to observation.run)
        }
        trace.record("setup", "variant" to variant, "fixtureSha256" to wavSha,
            "cueEndSamples" to JSONArray(cueEnds.toList()), "sampleRate" to 16_000, "nominalPacketSamples" to 512,
            "marksSha256" to (if (lecture) JSONObject.NULL else DRAFT_MARKS_SHA256),
            "postCueSilenceSamples" to tailSamples, "maxObservationGapMs" to 250,
            "device" to android.os.Build.FINGERPRINT, "locale" to context.resources.configuration.locales.toLanguageTags())
        try {
            val pcm = readPinnedPcm(when {
                holdout -> "holdout.wav"
                lecture -> "listening-latency.wav"
                else -> "clocked.wav"
            }, wavSha, cueEnds.last())
            val network = context.getSystemService(ConnectivityManager::class.java)
            assertNull(network.activeNetwork)
            assertTrue(network.allNetworks.isEmpty())
            assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
            assertTrue(audio.activePlaybackConfigurations.isEmpty())
            val selected = runBlocking { runtime.settings.current() }
            assertEquals(pair, selected.listeningLanguagePair)
            assertEquals(SpeechRecognitionBackend.TINY_ASR, selected.speechRecognitionBackend)
            assertEquals("vad-silero-6.2.2", selected.vadModelId)
            assertEquals(700, selected.vadMinSilenceMs)
            val modelId = io.github.ngoroth.offlinetranslator.sherpa.WhisperConversationRecognitionEngine.MODEL_ID
            assertEquals("asr-whisper-small-multilingual-int8", modelId)
            if (!earlyBoundaries) assertEquals("tencent", selected.translationEngineId)
            assertTrue(selected.translationSetupComplete)
            trace.record("settings", "source" to pair.source.value, "target" to pair.target.value, "silenceMs" to selected.vadMinSilenceMs,
                "vad" to selected.vadModelId, "asr" to (if (earlyBoundaries) "tinyasr" else modelId), "network" to "offline")
            compose.setContent {
                if (mounted) CompositionLocalProvider(LocalListeningRenderObserver provides render) {
                    MaterialTheme {
                        val request = if (earlyBoundaries) ListeningCaptureRequest.Segmented { store, config ->
                            PacedCapture(store, config, trace, earlyBoundaries = true).also { segmentedCapture = it }
                        } else ListeningCaptureRequest.Rolling(pair, modelId, ListeningStreamObserver { event, fields ->
                            trace.record(event, *fields.toList().toTypedArray())
                        }) { store, config ->
                            val source = PacedStream(trace)
                            capture = source
                            SherpaSpeechCaptureEngine(context, store, config.vadModelId, config.vadMinSilenceMs,
                                listening = true, whisperDirection = config.pair, whisperModelId = requireNotNull(config.modelId),
                                streamObserver = config.observer, openPcm = { source.also { it.open = true } })
                        }
                        ListeningRoute(runtime, request, null, true, { mounted }, {}, {}) { settings, factory, fresh ->
                            // Wrapping the native recognizer in a final-text-only decorator disables TinyASR drafts.
                            runtime.createListeningOwner(settings, factory, fresh, trace::observe)?.also {
                                owner = it
                                if (earlyBoundaries && settings.translationEngineId == "mozilla") {
                                    // Objects are staged and verified by the real engine with the network disabled.
                                    it.translation.prepare()
                                }
                            }
                        }
                    }
                }
            }
            contentInstalled = true
            compose.waitUntil(300_000) {
                compose.onAllNodes(hasTestTag("listening_action") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            val activeOwner = requireNotNull(owner)
            val provider = activeOwner.translation.artifactUpdate?.state?.value?.activeProvider
            if (!earlyBoundaries || selected.translationEngineId == "tencent") {
                assertTrue("Use the active Hy-MT3 pin, not the retired fallback",
                    provider?.sdkVersion?.contains("Hy-MT3-1.8B Q4_K_M 4c4370b3") == true)
            }
            trace.record("prepared", "translator" to (provider?.sdkVersion ?: selected.translationEngineId))
            action.performClick()
            compose.waitUntil(180_000) { activeOwner.pipeline.state.value.captureActive }
            val segmented = segmentedCapture
            if (earlyBoundaries) check((segmented?.listener as? ListeningDraftCaptureListener)?.incrementalDrafts == true) {
                "The TinyASR lecture must exercise incremental recognition"
            }
            val activeCapture = capture
            fun accepted() = segmented?.accepted ?: requireNotNull(activeCapture).accepted
            fun captureOpen() = segmented?.open ?: requireNotNull(activeCapture).open
            fun feedPcm(input: ShortArray, offset: Int, count: Int) {
                if (segmented != null) segmented.feed(input, offset, count)
                else requireNotNull(activeCapture).feed(input, offset, count)
            }
            val pipeline = activeOwner.pipeline
            inspect("live", pipeline.state.value)
            val feed = FutureTask<Unit> {
                var offset = 0
                var cue = 0
                while (offset < pcm.size) {
                    check(!Thread.currentThread().isInterrupted)
                    val next = minOf(offset + 512, cueEnds[cue])
                    feedPcm(pcm, offset, next - offset)
                    offset = next
                    if (offset == cueEnds[cue]) cue++
                }
                val silence = ShortArray(512)
                var remaining = tailSamples
                while (remaining > 0) {
                    check(!Thread.currentThread().isInterrupted)
                    val n = minOf(silence.size, remaining)
                    feedPcm(silence, 0, n)
                    remaining -= n
                }
            }
            producer = feed
            pcmThread = Thread(feed, "listening-draft-paced-pcm").apply { isDaemon = true; start() }
            while (!feed.isDone) {
                inspect("live", pipeline.state.value)
                SystemClock.sleep(30)
            }
            feed.get()
            assertEquals(pcm.size.toLong() + tailSamples, accepted())
            assertTrue(captureOpen())
            trace.record("stopRequested", "acceptedSamples" to accepted())
            stopRequested = true
            action.performClick()
            val deadline = SystemClock.elapsedRealtime() + 300_000L
            while (captureOpen() || pipeline.state.value.sessionActive) {
                inspect(if (captureOpen()) "live" else "drain", pipeline.state.value)
                check(SystemClock.elapsedRealtime() < deadline) { "Final drain did not settle" }
                SystemClock.sleep(30)
            }
            inspect("settled", pipeline.state.value)
            val frame = File(context.filesDir, "listening-proof/$variant-settled.png")
            frame.outputStream().use { stream ->
                check(compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
            val signature = ByteArray(8)
            java.io.DataInputStream(frame.inputStream()).use { it.readFully(signature) }
            check(frame.length() > signature.size &&
                signature.contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))) { "Invalid PNG evidence" }
            if (!lecture) assertTrue("Stop must follow the last marked sample by 5–6 seconds",
                requireNotNull(activeCapture).stopNanos - trace.lastCueUpperNanos in 5_000_000_000L..6_000_000_000L)
            assertFalse(pipeline.state.value.captureActive)
            assertNull(pipeline.state.value.listeningDraft)
            compose.onNodeWithTag("listening_draft").assertDoesNotExist()
            assertSilent()
            assertNull(network.activeNetwork)
            assertTrue(network.allNetworks.isEmpty())
            trace.record("finished", "maxFeedLateMs" to (segmented?.maxLateMs ?: requireNotNull(activeCapture).maxLateMs),
                "state" to trace.state(pipeline.state.value))
            val settled = pipeline.state.value
            assertNull(settled.error)
            assertEquals(0, settled.droppedSegments)
            assertFalse(settled.queueOverflow)
            assertTrue(settled.transcripts.isNotEmpty() && settled.transcripts.all { it.status == SpeechTranscriptStatus.COMPLETE })
            assertTrue("Expect distinct fully drawn live translations before Stop; cue meaning is judged separately",
                liveFullyDrawnTranslations.size >= 2)
            if (earlyBoundaries && !holdout) runBlocking {
                val contextCases = listOf(
                    Triple("green-kiosk", "Turn right at the green kiosk.",
                        "The kiosk marks the start of the paved passage to workshop number thirty two."),
                    Triple("lower-hall", "Walk down to the lower hall.",
                        "Look for the afternoon meeting point beneath the staircase."),
                    Triple("demo-time", "The demonstration starts at quarter past one.",
                        "Do not reserve the front bench for your own team."),
                    Triple("eastern-door", "Leave by the eastern door beside the big notice board.",
                        "Wait forty seconds outside before the last volunteer follows you out."),
                )
                for ((cue, sentence, following) in contextCases) {
                    val start = System.nanoTime()
                    val alone = activeOwner.translation.translate(pair, sentence)
                    val singleNs = System.nanoTime() - start
                    val contextStart = System.nanoTime()
                    val withContext = activeOwner.translation.translate(pair, "$sentence $following")
                    trace.record("contextProbe", "cue" to cue, "input" to sentence, "following" to following,
                        "alone" to alone, "withContext" to withContext, "aloneNs" to singleNs,
                        "withContextNs" to System.nanoTime() - contextStart)
                }
            }
        } catch (failure: Throwable) {
            trace.record("failure", "type" to failure.javaClass.name, "message" to failure.message.orEmpty())
            throw failure
        } finally {
            try {
                producer?.cancel(true)
                pcmThread?.join(2_000)
                try {
                    if (contentInstalled) {
                        compose.runOnIdle { mounted = false }
                        compose.waitForIdle()
                    }
                } finally {
                    runBlocking { runtime.closeAndJoin() }
                }
            } finally {
                trace.write()
            }
        }
    }

    private fun draftPcm(): ShortArray {
        return readPinnedPcm("clocked.wav", DRAFT_WAV_SHA256, DRAFT_CUE_ENDS.last())
    }

    private fun readPinnedPcm(name: String, expectedSha: String, samples: Int): ShortArray {
        val input = File(context.filesDir, "listening-proof/inputs/$name")
        val size = 44 + samples * 2
        val bytes = input.inputStream().use { it.readNBytes(size + 1) }
        require(bytes.size == size) { "Unexpected $name length" }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(sha == expectedSha) { "Staged $name SHA-256 mismatch" }
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun chunk(literal: String) { require(header.int == ByteBuffer.wrap(literal.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).int) }
        chunk("RIFF"); require(header.int == size - 8)
        chunk("WAVE"); chunk("fmt "); require(header.int == 16)
        require(header.short.toInt() == 1 && header.short.toInt() == 1 && header.int == 16_000)
        require(header.int == 32_000 && header.short.toInt() == 2 && header.short.toInt() == 16)
        chunk("data"); require(header.int == samples * 2 && header.remaining() == samples * 2)
        return ShortArray(samples).also { header.asShortBuffer().get(it) }
    }

    /** Diagnostic only: report actual outputs, never classify a homophone as a passing translation. */
    @Test fun compareAisleRecognitionContexts() = runBlocking {
        context.getSystemService(ConnectivityManager::class.java).requireNoNetworks { AssertionError("Listening proof requires an offline device") }
        val selected = runtime.settings.current()
        assertEquals(SpeechRecognitionBackend.TINY_ASR, selected.speechRecognitionBackend)
        assertEquals(pair, selected.listeningLanguagePair)
        assertEquals(700, selected.vadMinSilenceMs)
        val config = ListeningSelection(selected, runtime.listeningCaptureFactory, runtime.registry::supportsOverlappedListening)
        val engine = config.recognition.createEngine(context, runtime.speechModels, config.pair,
            config.speechRecognitionService, listening = true)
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

    @Test fun foregroundEvictionInterruptsTranslationAndPermitsLocalRestart() = shortWhisper(flushOnly = false, evict = true)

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
            ListeningRoute(runtime, ListeningCaptureRequest.Segmented { store, config -> PacedCapture(store, config).also { capture = it } },
                null, true, { mounted }, {}, {}) { settings, factory, fresh ->
                runtime.createListeningOwner(settings, factory, fresh) { real ->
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
    private class PacedStream(private val trace: DraftPerformanceEvidence) : ListeningPcmSource {
        private data class Packet(val pcm: ShortArray, val offset: Int, val count: Int,
            val accepted: java.util.concurrent.CountDownLatch = java.util.concurrent.CountDownLatch(1))
        private val packets = java.util.concurrent.SynchronousQueue<Packet>()
        private var pending: Packet? = null
        private var clockStart = 0L
        @Volatile var accepted = 0L
            private set
        @Volatile var maxLateMs = 0L
            private set
        @Volatile var open = false
        @Volatile var stopNanos = 0L
            private set
        override val isStopped get() = !open

        fun begin() {
            clockStart = 0
            accepted = 0
            maxLateMs = 0
            stopNanos = 0
            open = true
        }

        override suspend fun read(buffer: ShortArray): Int {
            pending?.accepted?.countDown()
            pending = null
            while (open) {
                val packet = packets.poll(25, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                packet.pcm.copyInto(buffer, 0, packet.offset, packet.offset + packet.count)
                pending = packet
                return packet.count
            }
            return 0
        }

        fun resumePacing() {
            clockStart = SystemClock.elapsedRealtime() - accepted * 1000 / 16_000
        }

        fun feed(pcm: ShortArray, offset: Int = 0, n: Int = pcm.size - offset) {
            if (clockStart == 0L) clockStart = SystemClock.elapsedRealtime()
            val deadline = clockStart + (accepted + n) * 1000 / 16_000
            val wait = deadline - SystemClock.elapsedRealtime()
            if (wait > 0) SystemClock.sleep(wait)
            val start = System.nanoTime()
            val packet = Packet(pcm, offset, n)
            check(open && packets.offer(packet, 250, java.util.concurrent.TimeUnit.MILLISECONDS))
            check(packet.accepted.await(250, java.util.concurrent.TimeUnit.MILLISECONDS))
            val late = SystemClock.elapsedRealtime() - deadline
            maxLateMs = maxOf(maxLateMs, late)
            check(late < 250) { "Fixture delivery missed sample deadline by $late ms" }
            val previous = accepted
            accepted += n
            trace.pcm(previous, accepted, start, System.nanoTime(), late)
        }

        override fun stop() {
            if (open) stopNanos = System.nanoTime()
            open = false
        }
        override fun release() = stop()
    }

    private inner class PacedCapture(
        val store: SpeechModelStore,
        val config: ListeningSelection,
        private val draftTrace: DraftPerformanceEvidence? = null,
        private val earlyBoundaries: Boolean = false,
        private val adaptive: Boolean = true,
    ) : SpeechCaptureEngine {
        private lateinit var segmenter: ListeningSegmenter
        lateinit var listener: SpeechCaptureListener
            private set
        val boundaries = java.util.concurrent.CopyOnWriteArrayList<Boundary>()
        @Volatile var open = false
        @Volatile var stopTime = 0L
        @Volatile var stopNanos = 0L
            private set
        private var released = false
        @Volatile var accepted = 0L
        private var clockStart = 0L
        @Volatile var maxLateMs = 0L
        fun untilCheckpoint() = (segmenter.nextCheckpoint ?: Long.MAX_VALUE) - accepted
        override suspend fun start(listener: SpeechCaptureListener) {
            val onDraft = (listener as? ListeningDraftCaptureListener)?.let { drafts ->
                val callback: (ListeningDraftSnapshot) -> Unit = { snapshot ->
                    draftTrace?.window(snapshot, delivered = true)
                    drafts.onListeningDraft(snapshot)
                }
                callback
            }
            segmenter = SherpaSpeechSegmenter.createListening(store, config.vadModelId, config.vadMinSilenceMs,
                onDraft, earlyBoundaries, if (adaptive && listener is ListeningDraftCaptureListener) {
                    listener::canSplitListeningSegment
                } else null, incrementalDrafts = (listener as? ListeningDraftCaptureListener)?.incrementalDrafts == true)
            draftTrace?.record("captureMode", "incrementalDrafts" to
                ((listener as? ListeningDraftCaptureListener)?.incrementalDrafts == true))
            released = false; clockStart = 0L; accepted = 0
            this.listener = listener; open = true
            draftTrace?.record("captureStarted")
        }
        private fun boundary(segment: SpeechSegment, terminal: Boolean) {
            val b = Boundary(segmenter.segmentStart, segmenter.segmentStart + segment.sampleCount, segmenter.forced,
                segmenter.pendingSilenceSamples, terminal, SystemClock.elapsedRealtime())
            boundaries.add(b)
            if (draftTrace == null) {
                record("start" to b.start, "end" to b.end, "forced" to b.forced, "pendingSilence" to b.silence, "terminal" to terminal)
            } else draftTrace.finalSegment(segment, b)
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
                val acceptedBefore = accepted
                val start = if (draftTrace != null) System.nanoTime() else 0L
                segmenter.accept(pcm, offset, n) { boundary(it, false); listener.onSegment(it) }
                accepted = segmenter.acceptedSampleCount
                draftTrace?.pcm(acceptedBefore, accepted, start, System.nanoTime(), late)
            }
            assertTrue("Listening must not start playback", audio.activePlaybackConfigurations.isEmpty())
        }
        @Synchronized override fun interruptCurrent() { open = false }
        override suspend fun stop(flush: Boolean): SpeechSegment? = synchronized(this) {
            if (released || !::segmenter.isInitialized) return@synchronized null
            stopTime = SystemClock.elapsedRealtime(); open = false
            stopNanos = System.nanoTime()
            draftTrace?.record("captureStopped", "stopNs" to stopNanos, "flush" to flush, "acceptedSamples" to accepted)
            var tail: SpeechSegment? = null
            try {
                if (flush) segmenter.flush { boundary(it, true); tail?.let(listener::onFinalSegment); tail = it }
                tail
            } finally { released = true; segmenter.close() }
        }
        override fun close() { interruptCurrent() }
    }

    private class DraftPerformanceEvidence(private val output: File, private val marks: IntArray = DRAFT_CUE_ENDS) {
        private data class Work(val id: Long, val kind: String, val offeredNs: Long)
        private val records = mutableListOf<JSONObject>()
        private val waiting = WeakHashMap<SpeechSegment, Work>()
        private val cueEnds = mutableSetOf<Long>()
        private val recognized = mutableListOf<Pair<String, Work>>()
        private var nextWork = 0L
        @Volatile var lastCueUpperNanos = 0L
            private set

        @Synchronized fun record(event: String, vararg fields: Pair<String, Any>) {
            val row = JSONObject().put("event", event).put("timeNs", System.nanoTime())
            fields.forEach { (key, value) -> row.put(key, if (value is Collection<*>) JSONArray(value) else value) }
            records += row
        }

        @Synchronized fun pcm(startSample: Long, endSample: Long, lowerNs: Long, upperNs: Long, lateMs: Long) {
            record("pcmAccepted", "startSample" to startSample, "endSampleExclusive" to endSample,
                "lowerNs" to lowerNs, "upperNs" to upperNs, "lateMs" to lateMs)
            val cue = marks.indexOf(endSample.toInt())
            if (cue >= 0) {
                cueEnds += endSample
                record("cueEndDelivered", "cue" to cue + 1, "endSampleExclusive" to endSample,
                    "lowerNs" to lowerNs, "upperNs" to upperNs)
                if (cue == marks.lastIndex) lastCueUpperNanos = upperNs
            }
        }

        @Synchronized fun window(snapshot: ListeningDraftSnapshot, delivered: Boolean) {
            val work = if (delivered) offer(snapshot.segment, "draft") else null
            record("draftWindow", "workId" to (work?.id ?: JSONObject.NULL), "delivered" to delivered,
                "generation" to snapshot.generation, "startSample" to snapshot.startSample,
                "endSampleExclusive" to snapshot.endSampleExclusive)
        }

        @Synchronized fun finalSegment(segment: SpeechSegment, boundary: Boundary) {
            val work = offer(segment, "final")
            record("finalSegment", "workId" to work.id, "startSample" to boundary.start,
                "endSampleExclusive" to boundary.end, "forced" to boundary.forced,
                "pendingSilenceSamples" to boundary.silence, "terminal" to boundary.terminal)
        }

        private fun offer(segment: SpeechSegment, kind: String): Work =
            Work(++nextWork, kind, System.nanoTime()).also { waiting[segment] = it }

        @Synchronized private fun beginRecognition(segment: SpeechSegment): Work? = waiting.remove(segment)

        @Synchronized private fun recognized(text: String, work: Work) { recognized.add(text.trim() to work) }

        fun observe(real: ConversationRecognitionEngine): ConversationRecognitionEngine =
            object : ConversationRecognitionEngine by real {
                override suspend fun recognize(segment: SpeechSegment): ConversationRecognitionResult {
                    val work = beginRecognition(segment)
                    return stage("asr", work?.kind ?: "unattributed", work, { result: ConversationRecognitionResult ->
                        JSONObject().put("text", result.text).put("direction", (result as? RecognizedUtterance)?.direction?.toString())
                    }) { real.recognize(segment) }.also { if (work != null) recognized(it.text, work) }
                }
            }

        fun observe(real: ListeningTranslationLease): ListeningTranslationLease = object : ListeningTranslationLease by real {
            override suspend fun translate(pair: LanguagePair, text: String) =
                stage("mt", "final", takeWork("final", text), { it }) { real.translate(pair, text) }

            override suspend fun translateListeningWithPrefix(pair: LanguagePair, text: String, onPrefix: (String) -> Unit) =
                stage("mt", "final", takeWork("final", text), { it }) { real.translateListeningWithPrefix(pair, text, onPrefix) }

            override suspend fun translateListeningDraft(
                epoch: Long, pair: LanguagePair, text: String, onPrefix: ((String) -> Unit)?, admit: () -> Boolean,
            ) = stage("mt", "draft", takeWork("draft", text), { it }) {
                real.translateListeningDraft(epoch, pair, text, onPrefix, admit)
            }
        }

        @Synchronized private fun takeWork(kind: String, text: String): Work? {
            val index = recognized.indexOfFirst { it.first == text && it.second.kind == kind }
            return if (index < 0) null else recognized.removeAt(index).second
        }

        private suspend fun <T> stage(
            name: String,
            kind: String,
            work: Work?,
            outputValue: (T) -> Any,
            call: suspend () -> T,
        ): T {
            val start = System.nanoTime()
            val id = work?.id ?: JSONObject.NULL
            record("stageStart", "stage" to name, "kind" to kind, "workId" to id, "startNs" to start,
                "acceptedToStartNs" to (if (name == "asr" && work != null) start - work.offeredNs else JSONObject.NULL))
            try {
                val result = call()
                val end = System.nanoTime()
                record("stageReturn", "stage" to name, "kind" to kind, "workId" to id, "endNs" to end,
                    "durationNs" to end - start, "result" to outputValue(result))
                return result
            } catch (failure: Throwable) {
                val end = System.nanoTime()
                record("stageReturn", "stage" to name, "kind" to kind, "workId" to id, "endNs" to end,
                    "durationNs" to end - start, "failure" to failure.javaClass.name)
                throw failure
            }
        }

        fun state(state: SpeechPipelineState) = JSONObject()
            .put("phase", state.phase.name).put("sessionActive", state.sessionActive).put("captureActive", state.captureActive)
            .put("queued", state.queuedSegments).put("dropped", state.droppedSegments).put("overflow", state.queueOverflow)
            .put("error", state.error?.toString() ?: JSONObject.NULL)
            .put("rows", JSONArray(state.transcripts.map {
                JSONObject().put("id", it.id).put("status", it.status.name).put("original", it.original)
                    .put("translation", it.translation ?: JSONObject.NULL).put("error", it.error?.toString() ?: JSONObject.NULL)
            }))
            .put("draft", state.listeningDraft?.let {
                JSONObject().put("translation", it.translation ?: JSONObject.NULL).put("itemId", it.itemId ?: JSONObject.NULL)
                    .put("startSample", it.startSample ?: JSONObject.NULL).put("endSampleExclusive", it.endSampleExclusive ?: JSONObject.NULL)
                    .put("translationPending", it.translationPending)
            } ?: JSONObject.NULL)

        @Synchronized fun write() {
            marks.forEachIndexed { i, end ->
                record("cueCoverage", "cue" to i + 1, "endSampleExclusive" to end, "delivered" to (end.toLong() in cueEnds))
            }
            output.parentFile!!.mkdirs()
            output.bufferedWriter().use { writer ->
                records.forEach { writer.appendLine(it.toString()) }
            }
        }
    }

    /** Collect draw and placement transitions as well as the attended inspections, on the main thread. */
    private class DraftRenderEvidence(private val trace: DraftPerformanceEvidence) : ListeningRenderObserver {
        private data class Draw(
            val layout: TextLayoutResult,
            val origin: Offset,
            val clip: Rect,
            val timestamp: Long,
            val version: Long,
        ) {
            val text get() = layout.layoutInput.text.text
        }

        private val drawn = mutableMapOf<String, Draw>()
        private val viewports = mutableMapOf<String, Rect>()
        private var state: SpeechPipelineState? = null
        private var version = 0L
        private var fontScale = 0f
        private var density = 0f

        override fun onStateApplied(state: SpeechPipelineState, fontScale: Float, density: Float) {
            val prior = this.state?.listeningDraft
            if (prior?.translation != null && state.listeningDraft?.translation == null &&
                state.transcripts.none { it.id == prior.itemId && it.status == SpeechTranscriptStatus.COMPLETE }) {
                trace.record("draftVisibilityGap", "itemId" to (prior.itemId ?: JSONObject.NULL),
                    "timeNs" to System.nanoTime())
            }
            if (this.state == state && this.fontScale == fontScale && this.density == density) return
            this.state = state
            this.fontScale = fontScale
            this.density = density
            trace.record("renderCommit", "version" to ++version, "state" to trace.state(state), "fontScale" to fontScale, "density" to density)
        }

        override fun onViewportPositioned(name: String, bounds: Rect) {
            if (viewports.put(name, bounds) != bounds) trace.record("viewportChanged", "name" to name, "bounds" to bounds.json())
        }

        override fun onTextDrawn(tag: String, layout: TextLayoutResult, origin: Offset, clippedBounds: Rect) {
            val draw = Draw(layout, origin, clippedBounds, System.nanoTime(), version)
            val previous = drawn.put(tag, draw)
            if (previous == null || previous.layout != layout || previous.origin != origin || previous.clip != clippedBounds) {
                trace.record("textDrawChanged", "tag" to tag, "draw" to describe(draw, viewport(tag)))
            }
        }

        override fun onTextRemoved(tag: String) {
            if (drawn.remove(tag) != null) trace.record("textRemoved", "tag" to tag, "version" to version)
        }

        private fun viewport(tag: String): Rect {
            val screen = viewports["screen"] ?: return Rect.Zero
            val surface = viewports[if (tag == "listening_draft") "draft" else "feed"] ?: return Rect.Zero
            return screen.intersect(surface).intersect(viewports["feed"] ?: return Rect.Zero)
        }

        fun snapshot(semantics: Map<String, Pair<List<String>, Rect>>): JSONObject {
            val surfaces = JSONArray()
            for ((tag, node) in semantics) {
                val actual = drawn[tag]
                val row = actual?.takeIf { it.text in node.first }
                val viewport = viewport(tag).intersect(node.second)
                surfaces.put(JSONObject().put("tag", tag).put("semanticsBounds", node.second.json())
                    .put("semanticsTextNotVisibilityEvidence", JSONArray(node.first))
                    .put("draw", row?.let { describe(it, viewport) } ?: JSONObject.NULL))
            }
            return JSONObject().put("version", version).put("fontScale", fontScale).put("density", density)
                .put("viewports", JSONObject(viewports.mapValues { it.value.json() })).put("surfaces", surfaces)
        }

        private val coverage = WeakHashMap<TextLayoutResult, Rect?>()

        private fun describe(draw: Draw, viewport: Rect): JSONObject {
            val layout = draw.layout
            val textBox = Rect(draw.origin.x, draw.origin.y, draw.origin.x + layout.size.width, draw.origin.y + layout.size.height)
            val visible = viewport.intersect(draw.clip)
            val lines = JSONArray()
            val spans = JSONArray()
            for (line in 0 until layout.lineCount) {
                val start = layout.getLineStart(line)
                val visibleEnd = layout.getLineEnd(line, visibleEnd = true)
                lines.put(JSONObject().put("startUtf16", start).put("visibleEndUtf16", visibleEnd)
                    .put("ellipsized", layout.isLineEllipsized(line))
                    .put("top", draw.origin.y + layout.getLineTop(line)).put("bottom", draw.origin.y + layout.getLineBottom(line)))
            }
            if (!coverage.containsKey(layout)) coverage[layout] = rasterInk(layout)
            val ink = coverage[layout]?.let {
                Rect(it.left + draw.origin.x, it.top + draw.origin.y, it.right + draw.origin.x, it.bottom + draw.origin.y)
            }
            if (hasFullInk(ink, visible)) spans.put(JSONObject().put("startUtf16", 0)
                .put("endUtf16", draw.text.length).put("text", draw.text))
            return JSONObject().put("drawNs", draw.timestamp).put("drawVersion", draw.version)
                .put("textLayoutInputNotVisibilityEvidence", draw.text).put("textLayoutBounds", textBox.json())
                .put("clippedTextBounds", draw.clip.json()).put("unobscuredBounds", visible.json())
                .put("rasterInkBounds", ink?.json() ?: JSONObject.NULL)
                .put("lines", lines).put("fullyVisibleSpans", spans)
        }

        private fun Rect.json() = JSONArray(listOf(left, top, right, bottom))
    }

    @Test fun whisperStreamCalibratesActualDraftAndHistoryInk() {
        val trace = DraftPerformanceEvidence(File(context.filesDir, "listening-proof/whisper-stream-calibration.jsonl"))
        val observer = DraftRenderEvidence(trace)
        val marker = "Platform six."
        val epoch = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val id = 731L
        var state by mutableStateOf(SpeechPipelineState(sessionActive = true, captureActive = true,
            listeningDraft = ListeningDraft(marker, 0, 40_000, 0, id)))
        compose.setContent {
            CompositionLocalProvider(LocalListeningRenderObserver provides observer) {
                MaterialTheme { Box(Modifier.width(320.dp).height(640.dp)) {
                    ListeningScreen(pair, state, false, false, true, {}, {}, listeningDraftEpoch = epoch) {}
                } }
            }
        }
        fun checkInk(tag: String): Long {
            val lower = System.nanoTime()
            val node = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
            val snapshot = compose.runOnIdle {
                observer.snapshot(mapOf(tag to (node.config[SemanticsProperties.Text].map { it.text } to node.boundsInRoot)))
            }
            val upper = System.nanoTime()
            trace.record("calibration", "tag" to tag, "beforeNs" to lower, "afterNs" to upper,
                "view" to snapshot)
            val draw = snapshot.getJSONArray("surfaces").getJSONObject(0).getJSONObject("draw")
            assertEquals(marker, draw.getJSONArray("fullyVisibleSpans").getJSONObject(0).getString("text"))
            return upper
        }
        try {
            checkInk("listening_draft")
            compose.runOnIdle {
                state = state.copy(captureActive = false, listeningDraft = null,
                    transcripts = listOf(SpeechTranscript(id, pair, translation = marker, status = SpeechTranscriptStatus.COMPLETE)))
            }
            checkInk("listening_row_$id")
            compose.runOnIdle {
                state = state.copy(captureActive = true, transcripts = emptyList(),
                    listeningDraft = ListeningDraft(marker, 0, 40_000, 0, id))
            }
            val timeline = ListeningObservationTimeline()
            val beforeHole = timeline.observe(checkInk("listening_draft"))
            compose.runOnIdle {
                state = state.copy(captureActive = false, listeningDraft = null,
                    transcripts = listOf(SpeechTranscript(id, pair, translation = marker, status = SpeechTranscriptStatus.COMPLETE)))
            }
            SystemClock.sleep(251)
            val afterHole = timeline.observe(checkInk("listening_row_$id"))
            trace.record("calibrationHole", "beforeNs" to beforeHole.upperNs, "afterNs" to afterHole.upperNs,
                "beforeRun" to beforeHole.run, "afterRun" to afterHole.run)
            assertFalse("A missed handoff must reject all pre-gap visible credit", afterHole.canCarryCreditFrom(beforeHole))
        } finally { trace.write() }
    }

    @Test fun draftGlyphCoverageRejectsOverhangAndUnverifiedInk() {
        val pixels = IntArray(12 * 8)
        pixels[3 * 12 + 2] = -1
        pixels[3 * 12 + 7] = -1
        val ink = inkBounds(pixels, 12, 8)
        assertTrue(hasFullInk(ink, Rect(0f, 0f, 12f, 8f)))
        assertFalse(hasFullInk(ink, Rect(3f, 0f, 12f, 8f)))
        assertFalse(hasFullInk(null, Rect(0f, 0f, 12f, 8f)))
        pixels[0] = -1
        assertNull(inkBounds(pixels, 12, 8))
        var layout: TextLayoutResult? = null
        var completeLayout: TextLayoutResult? = null
        compose.setContent {
            MaterialTheme {
                Text("Do not board at platform four", Modifier.width(40.dp), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, onTextLayout = { layout = it })
                Text("Platform six", onTextLayout = { completeLayout = it })
            }
        }
        compose.runOnIdle {
            val clipped = requireNotNull(layout)
            assertTrue(clipped.isLineEllipsized(0))
            assertNull(rasterInk(clipped))
            assertTrue(hasFullInk(rasterInk(requireNotNull(completeLayout)), Rect(-10f, -10f, 1000f, 1000f)))
        }
    }

    companion object {
        internal fun rasterInk(layout: TextLayoutResult): Rect? {
            if (layout.hasVisualOverflow || (0 until layout.lineCount).any(layout::isLineEllipsized)) return null
            val padding = 64
            val width = layout.size.width + 2 * padding
            val height = layout.size.height + 2 * padding
            if (width.toLong() * height > 4_000_000) return null
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            return try {
                val canvas = Canvas(bitmap.asImageBitmap())
                canvas.translate(padding.toFloat(), padding.toFloat())
                layout.multiParagraph.paint(canvas, color = Color.Black)
                val pixels = IntArray(width * height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                inkBounds(pixels, width, height)?.let {
                    Rect(it.left - padding, it.top - padding, it.right - padding, it.bottom - padding)
                }
            } finally { bitmap.recycle() }
        }

        fun hasFullInk(ink: Rect?, clip: Rect): Boolean = ink != null &&
            ink.left - 1 >= clip.left && ink.top - 1 >= clip.top &&
            ink.right + 1 <= clip.right && ink.bottom + 1 <= clip.bottom

        fun inkBounds(pixels: IntArray, width: Int, height: Int): Rect? {
            var left = width
            var right = -1
            var top = height
            var bottom = -1
            for (y in 0 until height) for (x in 0 until width) {
                if (pixels[y * width + x] ushr 24 == 0) continue
                if (x == 0 || y == 0 || x == width - 1 || y == height - 1) return null
                left = minOf(left, x); right = maxOf(right, x)
                top = minOf(top, y); bottom = maxOf(bottom, y)
            }
            if (right < 0) return null
            return Rect(left.toFloat(), top.toFloat(), (right + 1).toFloat(), (bottom + 1).toFloat())
        }

        const val DRAFT_WAV_SHA256 = "18906358cf85ddc55f51ddef43a427fed317a8b9477e5dacc430e409ffd934e2"
        const val DRAFT_MARKS_SHA256 = "231bc66f5dcf2b8f66d90326692a9c080af1ea504758455af27bfa98c76fba5d"
        val DRAFT_CUE_ENDS = intArrayOf(65_689, 107_336, 163_126, 235_458, 271_120, 339_993, 380_842, 429_861, 473_150)
    }
}
