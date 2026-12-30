package io.github.ngoroth.offlinetranslator.conversation

import io.github.ngoroth.offlinetranslator.speechmodels.NativeConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsr
import io.github.ngoroth.offlinetranslator.runtime.speechModelCatalog
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.runtime.appendReleaseFailure
import io.github.ngoroth.offlinetranslator.runtime.requireNoNetworks
import io.github.ngoroth.offlinetranslator.sherpa.*
import io.github.ngoroth.offlinetranslator.speechmodels.SelectedSpeechResources
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import io.github.ngoroth.offlinetranslator.tencent.TencentArtifactPreparation
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain

/** Fixed PCM only. The reader, Silero, TinyASR, local MT, Piper, AudioTrack and screen are production code. */
class ConversationSpeechContinuityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val ui = createComposeRule()

    // In particular, don't even launch the Compose host in an ordinary connected test run.
    @get:Rule val gatedScreen: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            assumeTrue(InstrumentationRegistry.getArguments().getString("runSpeechContinuity") == "true")
            check(context.packageName == QA && instrumentation.context.packageName == "$QA.test")
            check(Process.myUserHandle() == UserHandle.getUserHandleForUid(0))
            check(Build.SUPPORTED_ABIS.first() == "x86_64")
            requireOffline()
        }
    }).around(ui)

    private fun requireOffline() {
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_DENIED)
        check(Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON) == 1)
        check(Settings.Global.getInt(context.contentResolver, "wifi_on") == 0)
        val network = context.getSystemService(ConnectivityManager::class.java)
        check(network.activeNetwork == null)
        network.requireNoNetworks { AssertionError("Continuity proof requires an offline device") }
    }

    private enum class Kind { SPLIT, MEDIUM, NEXT, COUNT, HUMAN, UNCUT, DOUBLE, LATE, MUTE, STOP, LECTURE, DRAIN, DRAIN_STOP }
    private data class Case(
        val id: String, val source: String, val kind: Kind, val spoken: Boolean,
        val early: Boolean? = null,
    ) {
        val stress get() = kind == Kind.DRAIN || kind == Kind.DRAIN_STOP
        val diagnostic get() = kind == Kind.COUNT || kind == Kind.HUMAN
        val revoked get() = kind == Kind.DRAIN_STOP || kind == Kind.STOP
        val extended get() = !diagnostic && kind != Kind.NEXT
        val rolling get() = kind == Kind.LECTURE || kind == Kind.DOUBLE || stress
        val language get() = if (source.startsWith("en") || source == "right" || source == "aisle")
            LanguageCatalog.ENGLISH else LanguageCatalog.RUSSIAN
    }

    @Test fun thirtySeconds() = proof("thirtySeconds", listOf(
        Case("off-en30", "en30", Kind.LECTURE, false),
        Case("off-en30-next", "ennext", Kind.NEXT, false),
        Case("on-en30", "en30", Kind.LECTURE, true),
        Case("on-en30-next", "ennext", Kind.NEXT, true),
    ))

    @Test fun fiveMinutes() = proof("fiveMinutes", listOf(
        Case("on-en300", "en300", Kind.LECTURE, true),
        Case("on-en300-next", "ennext", Kind.NEXT, true),
    ))

    @Test fun overload() = proof("overload", listOf(
        Case("drain", "en300", Kind.DRAIN, true),
        Case("drain-next", "ennext", Kind.NEXT, true),
        Case("drain-stop", "en300", Kind.DRAIN_STOP, true),
    ))

    @Test fun longSilent() = longTurns("longSilent", false)
    @Test fun longSpoken() = longTurns("longSpoken", true)

    private fun longTurns(method: String, spoken: Boolean) = proof(method, buildList {
        for (name in LONG) {
            val id = (if (spoken) "on-" else "off-") + name
            add(Case(id, name, Kind.SPLIT, spoken))
            add(Case("$id-next", name.take(2) + "next", Kind.NEXT, spoken))
        }
    })

    @Test fun extendedSpeech() = proof("extendedSpeech", buildList {
        for (pair in 1..2) {
            for (language in listOf("ru", "en")) {
                for (kind in listOf(Kind.MEDIUM, Kind.SPLIT)) {
                    val medium = kind == Kind.MEDIUM
                    val name = language + if (medium) "8" else "18"
                    val source = language + if (medium) "pause" else "18"
                    for (early in listOf(pair == 2, pair == 1)) {
                        val mode = if (early) "early" else "control"
                        add(Case("$mode-$name-$pair", source, kind, spoken = true, early = early))
                    }
                }
            }
        }
    })

    @Test fun shortControls() = proof("shortControls", buildList {
        for (name in SHORT + PHASE + "repeat") add(Case("short-$name", name, Kind.COUNT, false))
        for (name in listOf("one1g100p24", "two1g100p24", "repeat")) {
            add(Case("on-$name", name, Kind.COUNT, true))
            add(Case("on-$name-next", "runext", Kind.NEXT, true))
        }
    })

    @Test fun humanControls() {
        checkHumanGrading()
        proof("humanControls", HUMAN.keys.map { Case("human-$it", it, Kind.HUMAN, false) })
    }

    @Test fun boundaries() = proof("boundaries", listOf(
        Case("uncut", "en18", Kind.UNCUT, true),
        Case("uncut-next", "ennext", Kind.NEXT, true),
        Case("limit", "ru18", Kind.DOUBLE, true),
        Case("limit-next", "runext", Kind.NEXT, true),
        Case("late", "enpause", Kind.LATE, true),
        Case("late-next", "ennext", Kind.NEXT, true),
        Case("mute", "en18", Kind.MUTE, true),
        Case("stop", "ru18", Kind.STOP, true),
    ))

    private val config = ConversationSessionConfig(
        languages = listOf(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH), engineId = "tencent",
        vadModelId = "vad-silero-6.2.2",
        vadMinSilenceMs = 700, ttsSpeedPercent = 100, speechOutputBackend = SpeechOutputBackend.PIPER,
    )
    private val root by lazy { File(context.filesDir, "conversation-proof/continuity") }
    private lateinit var out: File
    private val inputs = mutableMapOf<String, ShortArray>()
    private lateinit var lectureWindows: JSONArray
    private val release = ArrayDeque<suspend () -> Unit>()
    private fun <T> owned(close: suspend (T) -> Unit, create: () -> T) = lazy {
        create().also { value -> release.addFirst { close(value) } }
    }
    private val store by owned<SpeechModelStore>({ it.close() }) { SpeechModelStore(context, speechModelCatalog(context)) }
    private val models by owned<ConversationModelRepository>({ it.close() }) {
        SelectedSpeechResources.forConversation(store, config,
                TinyAsr.modelIds(store.catalog, config.languages), TinyAsr.bundledLanguages)
    }
    private val tinyAsr by owned(NativeConversationRecognitionEngine::closeAndJoin) {
        TinyAsr.createEngine(context, store, config.pairFor(config.languages.first()), listening = false)
    }
    private val translation by owned(TencentTranslationEngine::closeAndJoin) {
        TencentTranslationEngine(config.pairs, TencentArtifactPreparation(context))
    }
    private val piper by owned(SherpaConversationSpeechOutput::closeAndJoin) { SherpaConversationSpeechOutput(context, store, config) }
    private val reader by owned(SherpaSpeechCaptureEngine::closeAndJoin) {
        SherpaSpeechCaptureEngine(context, store, config.vadModelId, config.vadMinSilenceMs, openPcm = ::openPcm)
    }
    private lateinit var pipeline: ConversationPipeline
    private val issues = mutableListOf<String>()
    private val events = mutableListOf<JSONObject>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
        record("owner-error", "failure" to error.stackTraceToString())
        expect(false, "owner-error")
    })
    @Volatile private var trial: Trial? = null
    @Volatile private var opening: Opening? = null
    @Volatile private var openings = 0
    private var releases = 0
    @Volatile private var action: Deferred<Unit>? = null

    // No disk writes on the reader or playback callback. Flush every trial, including a failed last one.
    @Synchronized private fun record(event: String, vararg fields: Pair<String, Any?>) {
        val current = trial
        val entry = JSONObject().put("ns", System.nanoTime()).put("event", event)
            .put("id", current?.case?.id ?: "session").put("source", current?.case?.source.orEmpty())
            .put("opening", current?.input?.number ?: openings)
        for ((key, value) in fields) entry.put(key, value ?: JSONObject.NULL)
        events.add(entry)
    }

    @Synchronized private fun flushEvents() {
        FileOutputStream(File(out, "events.jsonl"), true).bufferedWriter().use { writer ->
            for (entry in events) writer.appendLine(entry.toString())
        }
        events.clear()
    }

    @Synchronized private fun expect(ok: Boolean, criterion: String) {
        if (!ok) {
            issues.add("${trial?.case?.id ?: "session"}:$criterion")
            record("violation", "criterion" to criterion)
        }
    }

    private fun proof(method: String, cases: List<Case>) = runBlocking<Unit> {
        out = File(root, method)
        check(out.mkdir()) { "Use fresh QA evidence for each selector" }
        var failure: Throwable? = null
        suspend fun cleanup(block: suspend () -> Unit) {
            try { block() } catch (error: Throwable) { failure = appendReleaseFailure(failure, error) }
        }
        val completed = mutableListOf<String>()
        try {
            record("begin", "selector" to method, "cases" to JSONArray(cases.map { it.id }),
                "fingerprint" to Build.FINGERPRINT, "vad" to config.vadModelId, "silenceMs" to config.vadMinSilenceMs,
                "speed" to config.ttsSpeedPercent, "backend" to "TINY_ASR",
                "engine" to config.engineId, "output" to config.speechOutputBackend.name, "microphone" to false)
            readInputs(method == "humanControls")
            if (cases.any { it.kind == Kind.LECTURE || it.stress }) {
                val (lecture, windows) = ConversationProofFixtures.readLecture(File(root, "lecture"))
                lectureWindows = windows
                record("lecture", "windows" to windows,
                    "manifestSha" to "60c598a62ae97e011f2bfcc179fe86ba79af857f14e16a37c22e32968dd4062c",
                    "wavSha" to "70b1d95e10417d084bfd9eee06efcd760bf3cd49d7b01f0ffd416c3edeb27075")
                if (method == "thirtySeconds") {
                    val first = ConversationProofFixtures.firstThirtySeconds(lecture)
                    val raw = bytes(first)
                    check(sha(raw) == "2a85bc1d205f01c64b9ce4066fbb50683cea1a7fca991a0fcf8e3dd8c10456ca")
                    File(out, "en30.pcm").writeBytes(raw)
                    inputs["en30"] = first
                } else inputs["en300"] = lecture
            }
            requireOffline()
            check(models.isConversationReady(speechOutputRequired = true))
            check(tinyAsr.readiness() == SpeechRecognitionReadiness.READY)
            check(translation.prepareLocal() == ModelAvailability.READY)
            pipeline = ConversationPipeline(capture, recognition, models, translator, output, scope,
                speechOutputEnabled = cases.first().spoken)
            mountScreen()
            startSession("initial")
            for (case in cases) {
                requireOffline()
                if (case.spoken != pipeline.speechOutputEnabled.value) toggleOutput(case.spoken)
                withTimeout(if (case.source == "en300") 1_800_000L else 240_000L) { turn(case) }
                completed.add(case.id)
                if (case.kind == Kind.DRAIN) {
                    startSession("restart")
                    check(pipeline.state.value.transcripts.isEmpty() && pipeline.state.value.failure == null)
                }
            }
            check(completed == cases.map { it.id } && completed.distinct().size == completed.size)
            if (method == "extendedSpeech") comparePairs()
        } catch (error: Throwable) {
            failure = error
        } finally {
            withContext(NonCancellable) {
                if (::pipeline.isInitialized) cleanup { pipeline.clear().getOrThrow() }
                cleanup { scope.coroutineContext.job.cancelAndJoin() }
                while (release.isNotEmpty()) cleanup(release.removeFirst())
                cleanup { requireOffline() }
                cleanup { trial?.save() }
                expect(openings == releases && opening == null, "release-all-openings")
                if (issues.isNotEmpty()) cleanup { error("Failed criteria: ${issues.joinToString()}") }
                record(if (failure == null) "done" else "failed", "completed" to JSONArray(completed),
                    "openings" to openings, "releases" to releases, "issues" to JSONArray(issues),
                    "failure" to failure?.stackTraceToString())
                flushEvents()
            }
        }
        // A Compose assertion can include the entire transcript. Keep diagnostics private, not in logcat.
        failure?.let { throw AssertionError("$method: ${it.javaClass.simpleName}; see QA continuity events.jsonl") }
    }

    private fun readInputs(human: Boolean) {
        val dir = File(root, "inputs")
        fun inventory(folder: File, names: Set<String>) {
            check(Files.isDirectory(folder.toPath(), NOFOLLOW_LINKS) && folder.list()?.toSet() == names)
        }
        fun manifest(path: String, pin: String): JSONObject {
            val file = File(dir, path)
            check(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() in 1L..65_536L)
            val bytes = file.readBytes()
            check(sha(bytes) == pin)
            record("manifest", "path" to path, "sha" to pin)
            return JSONObject(bytes.toString(Charsets.UTF_8))
        }
        inventory(dir, setOf("pcm-manifest.json", "in", "extra", "phase-input"))
        val regular = LONG + listOf("runext", "ennext", "one", "two", "repeat")
        val extra = SHORT.drop(2)
        inventory(File(dir, "in"), regular.map { "$it.pcm" }.toSet())
        inventory(File(dir, "extra"), extra.map { "$it.pcm" }.toSet())
        inventory(File(dir, "phase-input"), PHASE.map { "$it.pcm" }.toSet() + "manifest.json")
        val main = manifest("pcm-manifest.json", "e75c4f6caeb22796537bc7a633c100ce2f71b635e938e2acab4d53b49c63915f")
        check(main.getInt("sample_rate_hz") == 16_000 && main.getString("encoding") == "raw signed PCM16 little-endian mono")
        val files = main.getJSONObject("files")
        val phase = manifest("phase-input/manifest.json", "ba3baed7b3115ab8c06501acbfdf503a5cfa2fdb5766315b84016867efc681c7")
        check(files.length() == regular.size + extra.size && phase.length() == PHASE.size)
        for (name in regular + extra + PHASE) {
            val path = when (name) {
                in regular -> "in/$name.pcm"
                in extra -> "extra/$name.pcm"
                else -> "phase-input/$name.pcm"
            }
            val spec = if (name in PHASE) phase.getJSONObject(name) else files.getJSONObject(path)
            val file = File(dir, path)
            val samples = spec.getInt("samples")
            check(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() == samples * 2L)
            val bytes = file.readBytes()
            check(bytes.size == samples * 2 && sha(bytes) == spec.getString("sha256"))
            inputs[name] = ShortArray(samples).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        }
        if (human) {
            val sources = ConversationProofFixtures.SHORT_HUMAN_SOURCES
            check(sources.size == HUMAN.size)
            for ((index, entry) in HUMAN.entries.withIndex()) {
                val (id, baseline) = entry
                val source = sources[index]
                check(source.language == baseline.language && source.asset.endsWith("-$id.wav"))
                val file = File(out, source.asset)
                instrumentation.context.assets.open(source.asset).use { input -> file.outputStream().use { input.copyTo(it) } }
                check(file.length() == source.bytes && ConversationProofFixtures.sha256(file) == source.sha256)
                val pcm = ConversationProofFixtures.readPcm(file)
                check(pcm.size == source.samples)
                check(sha(bytes(pcm)) == baseline.sourceSha)
                inputs[id] = pcm
                record("human", "source" to id, "asset" to source.asset, "sha" to source.sha256,
                    "samples" to pcm.size, "reference" to source.reference, "lang" to source.language.value)
            }
        }
    }

    private fun waveform(case: Case): ShortArray {
        val pcm = inputs.getValue(case.source)
        return when (case.kind) {
            Kind.UNCUT -> pcm.copyOf().apply {
                for (i in 5 * 16_000 until 11 * 16_000) if (abs(this[i].toInt()) < 100) {
                    this[i] = (this[i] + if (i % 2 == 0) 128 else -128).toShort()
                }
            }
            Kind.DOUBLE -> pcm + pcm
            Kind.MEDIUM -> pcm.copyOfRange(163_200, 288_000).also {
                val pin = if (case.source == "rupause")
                    "511338ff174d9f07224f2c9fa60176e796dc467b5ab58ce4d509f5b652668f89"
                else "3ea379f4a60623b6cde02e04c05894ce137926eb85537fbb8037c63812622c19"
                check(sha(bytes(it)) == pin)
            }
            Kind.LATE -> ShortArray(pcm.size + 19_200).also { extended ->
                check((144_000 until 163_200).all { abs(pcm[it].toInt()) < 100 })
                pcm.copyInto(extended, endIndex = 163_200)
                pcm.copyInto(extended, destinationOffset = 182_400, startIndex = 163_200)
            }
            else -> pcm
        }
    }

    /** A source never borrows another opening's cursor, even when a later opening is already active. */
    private inner class Opening(val number: Int, val opened: Long) : ListeningPcmSource {
        private val ready = Channel<Unit>(Channel.CONFLATED)
        @Volatile override var isStopped = false
            private set
        @Volatile var assigned: Trial? = null
        @Volatile var offered = 0
        @Volatile var read = 0
        @Volatile var stopped = 0L
        @Volatile var released = 0L
        @Volatile var joined = 0L

        fun offer(end: Int) {
            offered = end
            ready.trySend(Unit)
        }

        override suspend fun read(buffer: ShortArray): Int {
            while (!isStopped && read == offered) {
                if (ready.receiveCatching().isClosed && !isStopped) error("Proof input exhausted before endpoint")
            }
            if (isStopped) return 0
            val current = checkNotNull(assigned)
            // Do not race the first real result with saturation. Once the second call is in
            // the active slot, feed freely again, with a deliberately non-frame-aligned read.
            if (current.case.stress && current.emissions.size == 2) current.secondStarted.await()
            if (isStopped) return 0
            check(!current.terminal && current.refused == null)
            val count = minOf(current.readSize, offered - read, buffer.size)
            for (i in 0 until count) {
                val index = read + i - LEAD
                buffer[i] = when {
                    index < 0 -> 0
                    index < current.pcm.size -> current.pcm[index]
                    current.case.stress -> current.pcm[index - current.pcm.size]
                    else -> 0
                }
            }
            read += count
            val offset = System.nanoTime() - current.epoch
            current.delivered.record(read * SAMPLE_NS, offset, catchUp = offered > read)
            if (read == current.total) {
                // Let the final partial read be processed. A subsequent read is an error, not
                // an unbounded wait for a third copy or more synthetic silence.
                ready.close()
            }
            return count
        }

        @Synchronized override fun stop() {
            if (isStopped) return
            stopped = System.nanoTime()
            isStopped = true
            ready.close()
            assigned?.secondStarted?.complete(Unit)
            record("interrupt", "opening" to number, "read" to read, "capture" to pipeline.state.value.captureActive)
        }

        override fun release() {
            expect(opening === this && released == 0L && isStopped, "reader-release")
            released = System.nanoTime()
            releases++
            opening = null
            record("release", "opening" to number, "read" to read)
        }
    }

    private fun openPcm(): ListeningPcmSource {
        check(opening == null)
        val next = Opening(++openings, System.nanoTime())
        opening = next
        record("open", "opening" to next.number, "opened" to next.opened, "phase" to pipeline.state.value.phase.name)
        return next
    }

    private class Emission(
        val kind: String, val ordinal: Int, val start: Int, val accepted: Int, val time: Long,
        val segments: List<SpeechSegment>, val cut: ConversationSpeechCut? = null,
    ) {
        val samples = segments.sumOf { it.sampleCount }
        val end = start + samples
    }
    private class Decode(val emission: Emission, val started: Long, val pending: Boolean, val live: Boolean) {
        val kind get() = emission.kind
        var submitted = 0L
        var finished = 0L
        var result: ConversationRecognitionResult? = null
        val direction get() = (result as? RecognizedUtterance)?.direction
    }

    private class PairObservation(
        val input: String, val segments: List<String>, val closure: Int, val row: ConversationTranscript, val latency: Long,
    )
    private val pairs = mutableMapOf<String, PairObservation>()

    private fun comparePairs() {
        for (duration in listOf("8", "18")) {
            val deltas = mutableListOf<Long>()
            for (language in listOf("ru", "en")) for (pair in 1..2) {
                val key = "$language$duration-$pair"
                val control = pairs.getValue("control-$key")
                val early = pairs.getValue("early-$key")
                val delta = early.latency - control.latency
                val identical = control.input == early.input && control.segments == early.segments &&
                    control.closure == early.closure && control.row.direction == early.row.direction &&
                    control.row.original == early.row.original && control.row.translation == early.row.translation
                record("pair", "key" to key, "controlNs" to control.latency, "earlyNs" to early.latency,
                    "deltaNs" to delta, "identical" to identical)
                expect(identical, "paired-content-$key")
                deltas.add(delta)
            }
            deltas.sort()
            val median = (deltas[1] + deltas[2]) / 2.0
            record("median", "duration" to duration, "deltaNs" to median)
            expect(median < 0, "paired-improvement-$duration")
        }
    }

    private inner class Trial(val case: Case, val input: Opening, val before: List<ConversationTranscript>, val pcm: ShortArray) {
        val total = LEAD + pcm.size + if (case.stress) pcm.size else 48_000
        val readSize = if (case.stress) 2_039 else FRAME
        val planned = (total + readSize - 1) / readSize
        val schedule = ConversationProofFixtures.FramePacing(if (case.stress) 0 else planned)
        val delivered = ConversationProofFixtures.FramePacing(planned)
        var epoch = 0L
        var peakPending = 0
        var lateProcessing = 0
        var latePlayback = 0
        var lateAdmitted = 0
        val emissions = mutableListOf<Emission>()
        val decodes = mutableListOf<Decode>()
        @Volatile var pending: Emission? = null
        @Volatile var invalidated = false
        @Volatile var refused: Emission? = null
        var queuedBytes = 0L
        var peakQueuedBytes = 0L
        var peakRetainedRead = 0
        var peakActiveSamples = 0
        val secondStarted = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        val readerJoined = CompletableDeferred<Unit>()
        val reused get() = pending?.let { candidate ->
            val final = emissions.lastOrNull()
            !invalidated && terminal && final != null && final.start == candidate.start &&
                final.ordinal == candidate.ordinal && final.kind == candidate.kind &&
                final.segments.singleOrNull()?.sharesPcmWith(candidate.segments.single()) == true
        } == true
        // Only read once the terminal and all recognition work have settled.
        val effectiveDecodes get() = if (pending == null || reused) decodes else decodes.filterNot { it.pending }
        val recognitionStarted = CompletableDeferred<Boolean>()
        val presented = CompletableDeferred<Boolean>()
        @Volatile var terminal = false
        @Volatile var actionNs = 0L
        var translationAttempts = 0
        val translations = mutableListOf<String>()
        var sourceCursor = 0
        var speechCursor = 0
        val clips = JSONArray()
        @Volatile var clip: Clip? = null
        var presentation: SpeechPlaybackStart? = null
        var drained = 0L
        var translatedAt = 0L
        var closedAt = 0L
        lateinit var inputSha: String

        private fun sample(index: Int): Short {
            if (index !in LEAD until total) return 0
            val offset = index - LEAD
            return if (case.stress) pcm[offset % pcm.size] else pcm.getOrElse(offset) { 0 }
        }

        // This producer has no inference, UI or reader dependency. Continue the original clock even
        // after revocation: speech arriving during the busy interval must be lost, not replayed.
        suspend fun pace() {
            epoch = System.nanoTime()
            if (case.stress) {
                input.offer(total)
                return
            }
            var offset = 0
            while (offset < total) {
                currentCoroutineContext().ensureActive()
                val end = minOf(offset + FRAME, total)
                val deadline = end * SAMPLE_NS
                val wait = epoch + deadline - System.nanoTime()
                if (wait > 0) delay((wait + 999_999) / 1_000_000)
                schedule.record(deadline, System.nanoTime() - epoch, catchUp = wait <= 0)
                val state = pipeline.state.value
                if (case.kind == Kind.LATE && end > RESUMPTION) {
                    for (i in maxOf(offset, RESUMPTION) until end) if (abs(sample(i).toInt()) >= 100) {
                        if (state.captureActive || opening != null) lateAdmitted++
                        else if (state.phase == ConversationPhase.SPEAKING) latePlayback++
                        else if (state.phase == ConversationPhase.UNDERSTANDING || state.phase == ConversationPhase.TRANSLATING) lateProcessing++
                    }
                }
                if (!input.isStopped) {
                    peakPending = maxOf(peakPending, end - input.read)
                    input.offer(end)
                }
                offset = end
            }
        }

        fun save() {
            record(if (case.stress) "cyclic" else "paced", "epoch" to epoch, "schedule" to schedule.toJson(),
                "reader" to delivered.toJson(), "readSize" to readSize, "offered" to input.offered,
                "suppliedStart" to 0, "suppliedEnd" to input.read, "peakPendingSamples" to peakPending,
                "plannedEnd" to if (case.stress) null else epoch + total * SAMPLE_NS,
                "sourceEnd" to if (case.stress) null else epoch + (LEAD + pcm.size) * SAMPLE_NS,
                "busyProcessingSamples" to lateProcessing, "busySpeechOutputSamples" to latePlayback, "lateAdmitted" to lateAdmitted)
            if (clips.length() > 0) File(out, "${case.id}-clips.json").writeText(clips.toString(2))
            val start = emissions.firstOrNull()?.start ?: 0
            val end = emissions.lastOrNull()?.end ?: 0
            val speechEnd = end - ROLL
            val accepted = emissions.lastOrNull()?.accepted ?: 0
            var cursor = start
            var mismatches = 0
            var effectiveSamples = 0
            val hashes = mutableListOf<String>()
            val effective = effectiveDecodes
            refused?.let { part ->
                val samples = part.segments.single().copyPcm()
                val file = File(out, "${case.id}-refused.pcm")
                file.writeBytes(bytes(samples))
                record("refused", "file" to file.name, "sha" to ConversationProofFixtures.sha256(file),
                    "ordinal" to part.ordinal, "start" to part.start, "end" to part.end, "readEnd" to part.accepted)
                expect(samples.indices.all { samples[it] == sample(part.start + it) }, "refused-source-bytes")
            }
            for (call in decodes) {
                val item = call.emission
                val used = call in effective && call.submitted != 0L
                record("asr-input", "ordinal" to item.ordinal, "start" to item.start, "end" to item.end,
                    "pending" to call.pending, "effective" to used, "submitted" to call.submitted,
                    "padding" to if (item.kind == "single" && item.samples <= 40_000) ROLL else 0,
                    "finished" to call.finished, "text" to call.result?.text, "lang" to call.direction?.source?.value)
                if (call.pending && !used) {
                    val file = File(out, "${case.id}-discarded.pcm")
                    file.writeBytes(bytes(item.segments.single().copyPcm()))
                    record("discarded", "file" to file.name, "sha" to ConversationProofFixtures.sha256(file),
                        "ordinal" to item.ordinal, "start" to item.start, "end" to item.end)
                }
            }
            if (case.kind == Kind.LECTURE) {
                // Cue ownership is by source window, not by a decoder split or MT sentence.
                // Preserve each intersecting ASR ordinal for the independent meaning review.
                repeat(if (case.source == "en30") 1 else lectureWindows.length()) { index ->
                    val window = lectureWindows.getJSONObject(index)
                    val first = LEAD + window.getInt("startSample")
                    val last = LEAD + if (case.source == "en30") pcm.size else window.getInt("endSample")
                    val ordinals = effective.filter { it.submitted != 0L &&
                        it.emission.start < last && it.emission.end > first }.map { it.emission.ordinal }
                    expect(ordinals.isNotEmpty(), "covered-section-${index + 1}")
                    for (fact in listOf("direction", "number", "negation")) {
                        record("lecture-cue", "section" to index + 1, "fact" to fact,
                            "reference" to window.getJSONObject("cues").getString(fact), "start" to first, "end" to last,
                            "asrOrdinals" to JSONArray(ordinals))
                    }
                }
            }
            for (part in emissions) {
                val call = effective.getOrNull(part.ordinal)
                val submitted = call != null && call.submitted != 0L &&
                    (part === call.emission || (call.pending && reused && call.emission.ordinal == part.ordinal))
                expect(cursor == part.start && part.end <= part.accepted && part.accepted <= input.read, "owned-bounds")
                if (part.cut != null) {
                    val origin = if (part.ordinal == 0) start + ROLL else part.start
                    expect(part.end - origin in 96_000..160_000 && when (part.cut) {
                        ConversationSpeechCut.QUIET -> abs(sample(part.end).toInt()) < 100
                        ConversationSpeechCut.FORCED -> part.end - origin == 160_000
                    }, "cut-bounds")
                }
                cursor = part.start
                for (segment in part.segments) {
                    val samples = segment.copyPcm()
                    val index = hashes.size
                    val file = File(out, if (emissions.size == 1 && part.segments.size == 1)
                        "${case.id}.pcm" else "${case.id}-$index.pcm")
                    file.writeBytes(bytes(samples))
                    val hash = ConversationProofFixtures.sha256(file)
                    hashes.add(hash)
                    val first = cursor
                    for (actual in samples) {
                        val raw = sample(cursor)
                        val expected = if (!case.extended && cursor in start + ROLL until speechEnd)
                            (raw / 32_768f * 32_767).toInt().toShort() else raw
                        if (actual != expected) mismatches++
                        cursor++
                    }
                    if (submitted) effectiveSamples += samples.size
                    record("segment", "part" to index, "ordinal" to part.ordinal, "kind" to part.kind,
                        "file" to file.name, "start" to first, "end" to cursor, "effective" to submitted,
                        "sha" to hash, "accepted" to part.accepted, "emissionNs" to part.time,
                        "speechEndNs" to segment.speechEndNanos, "measured" to segment.speechEndMeasured)
                    expect(segment.speechEndNanos == null && !segment.speechEndMeasured, "injected-clock-provenance")
                    BASELINE[case.source]?.let { pin ->
                        record("baseline", "sha" to pin.second, "accepted" to pin.first)
                        expect(pin.first == accepted && pin.second == hash, "baseline-bytes-and-closure")
                    }
                    HUMAN[case.source]?.let { pin ->
                        expect(pin.start == first && pin.end == cursor && pin.accepted == accepted &&
                            pin.captureSha == hash, "human-bytes-and-closure")
                    }
                }
            }
            val requiredEnd = when {
                case.stress -> input.read
                case.kind == Kind.LATE -> RESUMPTION
                else -> LEAD + pcm.size
            }
            val outside = (0 until start).count { abs(sample(it).toInt()) >= 100 } +
                (end until requiredEnd).count { abs(sample(it).toInt()) >= 100 }
            val activeEnd = (requiredEnd - 1 downTo 0).firstOrNull { abs(sample(it).toInt()) >= 100 }?.plus(1)
            val presentationNs = presentation?.presentationTimeNanos
            val latency = if (presentationNs != null && activeEnd != null) presentationNs - (epoch + activeEnd * SAMPLE_NS) else null
            record("coverage", "start" to start, "end" to end, "samples" to end - start, "mismatches" to mismatches,
                "effectiveSamples" to effectiveSamples, "activeOutside" to outside, "activeEnd" to activeEnd,
                "detectedEnd" to speechEnd.takeIf { terminal && !case.stress }, "leadingExcluded" to start,
                "trailingExcluded" to input.read - end, "captureWindowSamples" to input.read - start,
                "closureSample" to accepted.takeIf { terminal }, "endToPresentationNs" to latency, "estimatedInputClock" to true,
                "peakQueuedBytes" to peakQueuedBytes, "queuedBytes" to queuedBytes,
                "peakRetainedThroughRead" to peakRetainedRead, "peakActiveSamples" to peakActiveSamples,
                "overTwoSeconds" to latency?.let { it > 2_000_000_000L }, "memory" to ConversationProofFixtures.memorySnapshot())
            expect(emissions.isNotEmpty() && mismatches == 0 && start >= 0 && end <= input.read, "contiguous-pcm")
            if (!case.revoked) {
                expect(effectiveSamples == end - start && queuedBytes == 0L, "effective-pcm-and-empty-queue")
                if (case.kind != Kind.HUMAN) expect(outside == 0, "all-active-samples")
            }
            if (case.kind == Kind.UNCUT) expect(emissions.single().segments.first().sampleCount == 160_000 + ROLL, "storage-seam")
            if (case.kind == Kind.LATE) {
                expect(accepted < RESUMPTION && end < RESUMPTION && lateProcessing > 0 && latePlayback > 0 && lateAdmitted == 0,
                    "late-continuation-during-busy-interval")
            }
            if (case.early != null && latency != null) {
                pairs[case.id] = PairObservation(inputSha, hashes, accepted, pipeline.state.value.transcripts.last(), latency)
            }
        }
    }

    private val capture by lazy { object : SpeechCaptureEngine by reader {
        override suspend fun start(listener: SpeechCaptureListener) {
            check(listener is ConversationSpeechCaptureListener)
            val expected = openings + 1
            reader.start(object : ConversationSpeechCaptureListener {
                override val supportsJoinedRecognition = listener.supportsJoinedRecognition.also { check(it) }

                private fun current(): Trial {
                    val current = checkNotNull(trial)
                    val state = pipeline.state.value
                    expect(current.input.number == expected && opening === current.input && !current.terminal &&
                        state.captureActive && state.transcripts == current.before, "fresh-opening-without-provisional-row")
                    return current
                }

                override fun canRecognizePendingSegment() =
                    trial?.case?.early != false && listener.canRecognizePendingSegment()

                override fun offerPendingSegment(startSample: Long, segment: SpeechSegment): Boolean {
                    val current = current()
                    return synchronized(current) {
                        check(current.pending == null && current.case.early != false)
                        val kind = if (current.emissions.isEmpty()) "single" else "suffix"
                        val part = Emission(kind, current.emissions.size, Math.toIntExact(startSample),
                            current.input.read, System.nanoTime(), listOf(segment))
                        val accepted = listener.offerPendingSegment(startSample, segment)
                        if (accepted) current.pending = part
                        record("pending", "ordinal" to part.ordinal, "start" to part.start, "end" to part.end,
                            "read" to part.accepted, "samples" to part.samples, "accepted" to accepted,
                            "identity" to System.identityHashCode(segment))
                        accepted
                    }
                }

                override fun invalidatePendingSegment() {
                    val current = current()
                    current.invalidated = true
                    record("invalidate", "ordinal" to current.pending?.ordinal, "read" to current.input.read)
                    listener.invalidatePendingSegment()
                }

                override fun offerPart(startSample: Long, segment: SpeechSegment, cut: ConversationSpeechCut): ConversationSpeechAdmission {
                    val current = current()
                    // Serialize only the boundary observations, never inference or a gate.
                    return synchronized(current) {
                        val part = Emission("prefix", current.emissions.size, Math.toIntExact(startSample),
                            current.input.read, System.nanoTime(), listOf(segment), cut)
                        current.peakRetainedRead = maxOf(current.peakRetainedRead, part.accepted - part.start)
                        val admission = listener.offerPart(startSample, segment, cut)
                        val bytes = 2L * segment.sampleCount
                        when (admission) {
                            ConversationSpeechAdmission.ACCEPTED -> {
                                current.emissions.add(part)
                                current.queuedBytes += bytes
                                current.peakQueuedBytes = maxOf(current.peakQueuedBytes, current.queuedBytes)
                                expect(current.queuedBytes <= QUEUE_BYTES, "production-queue-bound")
                            }
                            ConversationSpeechAdmission.EXHAUSTED -> {
                                expect(current.case.stress && current.refused == null &&
                                    current.queuedBytes + bytes > QUEUE_BYTES, "first-over-quota")
                                current.refused = part
                            }
                            ConversationSpeechAdmission.REVOKED -> expect(false, "unexpected-revocation")
                        }
                        record("capture", "kind" to part.kind, "ordinal" to part.ordinal, "accepted" to part.accepted,
                            "start" to part.start, "end" to part.end, "samples" to part.samples,
                            "admission" to admission.name, "cut" to cut.name, "queuedBytes" to current.queuedBytes)
                        admission
                    }
                }

                override fun onTerminal(startSample: Long, first: SpeechSegment, second: SpeechSegment?, failure: ConversationFailure?) {
                    val current = current()
                    val read = current.input.read
                    val time = System.nanoTime()
                    synchronized(current) {
                        expect(failure == if (current.case.stress) ConversationFailure.SPEECH_TOO_LONG else null, "terminal-reason")
                        fun append(kind: String, start: Int, segments: List<SpeechSegment>) {
                            val part = Emission(kind, current.emissions.size, start, read, time, segments)
                            current.emissions.add(part)
                            record("capture", "kind" to part.kind, "ordinal" to part.ordinal, "accepted" to read,
                                "start" to part.start, "end" to part.end, "samples" to part.samples, "failure" to failure?.name,
                                "queuedBytes" to current.queuedBytes, "admission" to "terminal")
                        }
                        val start = Math.toIntExact(startSample)
                        current.peakRetainedRead = maxOf(current.peakRetainedRead, read - start)
                        val pending = current.pending
                        record("terminal", "start" to start, "read" to read, "failure" to failure?.name,
                            "identity" to System.identityHashCode(first),
                            "sameBacking" to pending?.segments?.single()?.sharesPcmWith(first),
                            "speechEndNs" to (second ?: first).speechEndNanos, "measured" to (second ?: first).speechEndMeasured)
                        when {
                            failure != null -> {
                                append("reserve", start, listOf(first))
                                if (second != null) append("reserve", start + first.sampleCount, listOf(second))
                            }
                            second != null -> append("joined", start, listOf(first, second))
                            else -> append(if (current.emissions.isEmpty()) "single" else "suffix", start, listOf(first))
                        }
                        current.terminal = true
                    }
                    listener.onTerminal(startSample, first, second, failure)
                }

                override fun onSegment(segment: SpeechSegment) = error("Conversation endpoint without an absolute sample")
                override fun onFailure(reason: SpeechCaptureFailure) {
                    record("source-failure", "reason" to reason.name)
                    expect(false, "reader-failure")
                    listener.onFailure(reason)
                }
            })
        }

        override suspend fun stop(flush: Boolean): SpeechSegment? {
            val current = trial
            expect(!flush && !pipeline.state.value.captureActive, "capture-off-before-stop")
            val tail = reader.stop(flush)
            val joined = System.nanoTime()
            current?.input?.joined = joined
            expect(tail == null && opening == null, "joined-reader-without-flush")
            record("stop", "opening" to openings, "joined" to joined, "flush" to flush)
            current?.readerJoined?.complete(Unit)
            return tail
        }
    } }

    private val recognition by lazy { object : ConversationRecognitionEngineWithParts by tinyAsr {
        override suspend fun recognize(segment: SpeechSegment) = observe("single", segment) { tinyAsr.recognize(segment) }
        override suspend fun recognizePart(segment: SpeechSegment) = observe("part", segment) { tinyAsr.recognizePart(segment) }
        override suspend fun recognizeJoined(first: SpeechSegment, second: SpeechSegment) =
            observe("joined", first, second) { tinyAsr.recognizeJoined(first, second) }
    } }

    private suspend fun observe(role: String, vararg parts: SpeechSegment,
        recognize: suspend () -> ConversationRecognitionResult): ConversationRecognitionResult {
        val current = checkNotNull(trial)
        val call = synchronized(current) {
            val state = pipeline.state.value
            val candidate = current.pending?.takeIf { parts.size == 1 && parts[0] === it.segments.single() }
            val item = candidate ?: current.emissions.single { emission ->
                parts.size == emission.segments.size && parts.indices.all { parts[it] === emission.segments[it] }
            }
            val expectedRole = when (item.kind) {
                "single", "joined" -> item.kind
                else -> "part"
            }
            val call = Decode(item, System.nanoTime(), candidate != null, state.captureActive && opening === current.input)
            expect(role == expectedRole && item.samples <= ConversationRecognitionEngineWithParts.MAX_JOINED_SAMPLES,
                "bounded-asr-input-identity")
            expect(current.decodes.lastOrNull()?.let { it.finished in 1..call.started } != false, "serialized-recognition")
            current.decodes.add(call)
            current.peakActiveSamples = maxOf(current.peakActiveSamples, item.samples)
            if (item.cut != null) {
                current.queuedBytes -= 2L * item.samples
                expect(current.queuedBytes >= 0, "queued-before-consumption")
            }
            if (call.live) {
                expect(state.transcripts == current.before && (item.cut != null || call.pending), "private-live-asr")
            } else if (item.cut == null && !call.pending) {
                expect(current.input.joined in 1..call.started && opening == null, "terminal-asr-after-join")
            }
            if (call.pending && current.case.early == true) expect(call.live && !current.terminal, "pending-asr-during-capture")
            if (item.ordinal == 0 && item.cut != null) {
                expect(call.live && (current.case.stress || call.started < current.epoch + (LEAD + current.pcm.size) * SAMPLE_NS),
                    "useful-prefix-during-capture")
                current.recognitionStarted.complete(true)
            }
            record("asr-start", "kind" to item.kind, "ordinal" to item.ordinal, "started" to call.started,
                "start" to item.start, "end" to item.end, "read" to current.input.read, "role" to role,
                "capture" to call.live, "pending" to call.pending, "queuedBytes" to current.queuedBytes,
                "identity" to System.identityHashCode(parts[0]))
            call
        }
        val item = call.emission
        try {
            if (current.case.stress && item.ordinal == 1 && item.cut != null) {
                current.secondStarted.complete(Unit)
                withContext(NonCancellable) { current.releaseSecond.await() }
                currentCoroutineContext().ensureActive()
            }
            call.submitted = System.nanoTime()
            val result = recognize()
            call.result = result
            record("tinyAsr", "kind" to item.kind, "ordinal" to item.ordinal, "pending" to call.pending,
                "text" to result.text, "lang" to call.direction?.source?.value)
            return result
        } catch (error: Throwable) {
            record("asr-error", "kind" to item.kind, "ordinal" to item.ordinal, "failure" to error.javaClass.name)
            if (!call.pending && !current.case.stress && !(error is CancellationException && current.case.revoked)) {
                expect(false, "recognition-failed")
            }
            throw error
        } finally {
            call.finished = System.nanoTime()
            record("asr-end", "kind" to item.kind, "ordinal" to item.ordinal, "finished" to call.finished,
                "elapsedNs" to call.finished - call.started)
        }
    }

    /** The QA pair always uses space seams. Failed intervals have no replacement words. */
    private fun original(calls: List<Decode>): String = buildString {
        var previous = -1
        for ((index, call) in calls.withIndex()) {
            val text = call.result?.text
            if (text.isNullOrBlank()) continue
            if (previous < 0) append(text) else {
                while (isNotEmpty() && last().isWhitespace()) setLength(length - 1)
                if (index > previous + 1) appendLine() else append(' ')
                append(text.trimStart())
            }
            previous = index
        }
    }

    private val translator by lazy { object : TranslationEngine by translation {
        override suspend fun prepare() = translation.prepareLocal()
        override suspend fun prepareLocal(): ModelAvailability = translation.prepareLocal().also {
            record("mt-local", "availability" to it.toString())
        }
        override suspend fun translate(pair: LanguagePair, text: String): String {
            val current = checkNotNull(trial)
            val started = System.nanoTime()
            val ordinal = current.translationAttempts++
            val row = pipeline.state.value.transcripts.last()
            val source = row.original
            val start = source.indexOf(text, current.sourceCursor)
            val end = start + text.length
            record("mt-input", "ordinal" to ordinal, "start" to start, "end" to end,
                "text" to text, "lang" to pair.source.value, "target" to pair.target.value)
            expect(!current.case.stress && current.terminal && current.input.joined in 1..started && opening == null &&
                current.decodes.all { it.finished in 1..started } && current.effectiveDecodes.all { it.direction == pair } &&
                original(current.effectiveDecodes) == source && row.translation == null && current.clips.length() == 0,
                "complete-source-before-mt")
            expect(text.isNotBlank() && text.length <= 512 && start >= current.sourceCursor &&
                (current.sourceCursor until start).all { source[it].isWhitespace() }, "ordered-mt-range")
            val result = try {
                translation.translate(pair, text)
            } catch (error: Throwable) {
                record("mt-error", "ordinal" to ordinal, "failure" to error.javaClass.name)
                throw error
            }
            current.sourceCursor = end
            current.translatedAt = System.nanoTime()
            expect(result.isNotBlank(), "nonblank-mt")
            record("mt-output", "ordinal" to ordinal, "start" to start, "end" to end,
                "successfulOrdinal" to current.translations.size, "text" to result, "elapsedNs" to current.translatedAt - started)
            current.translations.add(result)
            return result
        }
    } }

    private class Clip(val text: String) {
        @Volatile var presentation: SpeechPlaybackStart? = null
        val pcm: ByteBuffer = ByteBuffer.allocate(RATE * 60 * 2).order(ByteOrder.LITTLE_ENDIAN)
        var blocks = 0
        var peak = 0
        var overflow = false
        var requests = 0
    }

    /** JNI requires an explicit invoke(float[]) returning boxed Integer. Copy only accepted blocks. */
    private class Tap(private val original: (FloatArray) -> Int, private val clip: Clip) : (FloatArray) -> Int {
        override fun invoke(block: FloatArray): Int {
            val accepted = original(block)
            if (accepted == 1) {
                if (block.size > clip.pcm.remaining() / 2) {
                    clip.overflow = true
                    return 0
                }
                for (value in block) {
                    val sample = (value * if (value < 0f) 32_768f else 32_767f).roundToInt()
                    clip.peak = maxOf(clip.peak, abs(sample))
                    clip.pcm.putShort(sample.toShort())
                }
                clip.blocks++
            }
            return accepted
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun observeVoices() {
        val field = piper.javaClass.getDeclaredField("voices").apply { isAccessible = true }
        val voices = field.get(piper) as MutableMap<LanguageId, Any>
        check(voices.keys == config.languages.toSet())
        val type = Class.forName("io.github.ngoroth.offlinetranslator.sherpa.ConversationVoice")
        for (entry in voices.entries) {
            val native = entry.value
            val language = entry.key
            entry.setValue(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                try {
                    if (method.name == "generate") {
                        val current = checkNotNull(trial)
                        val clip = checkNotNull(current.clip)
                        clip.requests++
                        val arguments = checkNotNull(args)
                        expect(language == config.pairFor(current.case.language).target &&
                            arguments[0] == clip.text, "piper-request")
                        method.invoke(native, arguments[0], Tap(arguments[1] as (FloatArray) -> Int, clip))
                    } else method.invoke(native, *(args ?: emptyArray()))
                } catch (error: InvocationTargetException) { throw error.targetException }
            })
        }
        record("tap", "voices" to voices.size)
    }

    private val output by lazy { object : ConversationSpeechOutput by piper {
        private var observed = false
        override suspend fun prepare() {
            piper.prepare()
            if (!observed) {
                observeVoices()
                observed = true
            }
        }
        override suspend fun speak(language: LanguageId, text: String, onPlaybackStarted: (SpeechPlaybackStart) -> Unit) {
            val current = checkNotNull(trial)
            val ordinal = current.clips.length()
            val start = current.speechCursor
            val end = start + text.length
            val target = checkNotNull(pipeline.state.value.transcripts.last().translation)
            val started = System.nanoTime()
            val clip = Clip(text)
            record("speak", "ordinal" to ordinal, "start" to start, "end" to end, "text" to text,
                "lang" to language.value, "capture" to pipeline.state.value.captureActive)
            expect(observed && opening == null && !pipeline.state.value.captureActive && current.clip == null &&
                (ordinal == 0 || current.drained in 1..started) && current.translatedAt in 1..started &&
                language == config.pairFor(current.case.language).target && text.length in 1..256 &&
                text.any(Char::isLetterOrDigit) && target.startsWith(text, start) &&
                target == current.translations.joinToString(" ") { it.trim() }, "final-target-output")
            current.clip = clip
            var drained = 0L
            try {
                piper.speak(language, text) { startEvent ->
                    val time = startEvent.presentationTimeNanos
                    expect(clip.presentation == null && time != null && time in started..System.nanoTime() &&
                        opening == null && !pipeline.state.value.captureActive, "single-presentation-without-capture")
                    clip.presentation = startEvent
                    if (ordinal == 0) current.presentation = startEvent
                    record("presentation", "ordinal" to ordinal, "nsStart" to time, "measured" to startEvent.measured)
                    onPlaybackStarted(startEvent)
                    current.presented.complete(true)
                }
                piper.throwIfReleaseFailed()
                drained = System.nanoTime()
                current.drained = drained
                current.speechCursor = end
                record("drained", "ordinal" to ordinal, "finished" to drained, "elapsedNs" to drained - started)
                expect(clip.requests == 1 && clip.blocks > 0 && clip.peak > 0 && !clip.overflow &&
                    clip.presentation?.presentationTimeNanos?.let { it <= drained } == true && opening == null &&
                    !pipeline.state.value.captureActive, "drained-piper-blocks")
            } finally {
                current.clip = null
                // The JNI tap is done. Retain even a failed partial clip, never mark it drained.
                withContext(NonCancellable + Dispatchers.IO) {
                    val file = File(out, "${current.case.id}-$ordinal.wav")
                    ConversationProofFixtures.writeClip(file, RATE, clip.pcm)
                    val hash = ConversationProofFixtures.sha256(file)
                    val frames = clip.pcm.position() / 2
                    current.clips.put(JSONObject().put("ordinal", ordinal).put("start", start).put("end", end)
                        .put("file", file.name).put("sha", hash).put("frames", frames).put("rate", RATE)
                        .put("presentationNs", clip.presentation?.presentationTimeNanos ?: JSONObject.NULL)
                        .put("drainedNs", drained).put("text", text))
                    record("audio", "ordinal" to ordinal, "file" to file.name, "rate" to RATE, "frames" to frames,
                        "peak" to clip.peak, "blocks" to clip.blocks, "sha" to hash, "drained" to (drained > 0))
                }
            }
        }
    } }

    private fun mountScreen() {
        ui.setContent {
            val host = LocalView.current
            DisposableEffect(host) {
                val previous = host.keepScreenOn
                host.keepScreenOn = true
                onDispose { host.keepScreenOn = previous }
            }
            MaterialTheme {
                ConversationScreen(pipeline.state.collectAsState().value, emptyList(), emptyList(), ConversationPreparation.IDLE,
                    ready = true, permissionDenied = false, onPrepare = { error("Unexpected installation") },
                    onSessionAction = {
                        val stopping = pipeline.state.value.sessionActive
                        trial?.actionNs = System.nanoTime()
                        if (stopping) pipeline.interruptCurrent()
                        record(if (stopping) "stop-click" else "start-click")
                        action = scope.async { if (stopping) pipeline.stop().getOrThrow() else check(pipeline.start()) }
                    },
                    provider = TencentTranslationEngine.descriptor,
                    speechOutputEnabled = pipeline.speechOutputEnabled.collectAsState().value,
                    onToggleSpeechOutput = {
                        val enable = !pipeline.speechOutputEnabled.value
                        trial?.actionNs = System.nanoTime()
                        val generation = pipeline.disableSpeechOutput()
                        record("output-click", "enable" to enable)
                        action = scope.async {
                            if (enable) {
                                check(pipeline.prepareSpeechOutput(generation) == SpeechOutputReadiness.READY)
                                check(pipeline.enableSpeechOutput(generation))
                            }
                        }
                    })
            }
        }
        scope.launch(Dispatchers.Unconfined) {
            pipeline.state.collect { state ->
                val row = state.transcripts.lastOrNull()
                record("state", "phase" to state.phase.name, "session" to state.sessionActive, "capture" to state.captureActive,
                    "turn" to row?.id, "status" to row?.status?.name, "failure" to state.failure?.name,
                    "original" to row?.original, "translation" to row?.translation)
                trial?.let { current ->
                    if (!state.sessionActive || (state.captureActive && openings > current.input.number)) {
                        current.recognitionStarted.complete(false)
                        current.presented.complete(false)
                    }
                    if (!current.terminal || current.case.kind == Kind.STOP) {
                        expect(state.transcripts == current.before, "no-provisional-row")
                    } else if (current.case.stress && state.transcripts != current.before) {
                        expect(row?.status == ConversationTranscriptStatus.INCOMPLETE && row.translation == null &&
                            !state.captureActive, "only-incomplete-recovery")
                    }
                    if (state.captureActive) expect(opening != null && state.phase == ConversationPhase.LISTENING, "fresh-active-cue")
                }
            }
        }
    }

    private suspend fun click(tag: String) {
        action = null
        ui.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled().performClick()
        checkNotNull(action).await()
    }

    private suspend fun startSession(label: String) = withTimeout(180_000) {
        val previous = openings
        click(ConversationTestTags.SESSION_ACTION)
        val state = pipeline.state.first { it.captureActive || !it.sessionActive }
        check(state.captureActive && state.sessionActive && openings == previous + 1)
        cue(R.string.conversation_capture_active, true)
        screenshot(label)
    }

    private suspend fun toggleOutput(enabled: Boolean) {
        click(ConversationTestTags.SPEECH_OUTPUT)
        check(pipeline.speechOutputEnabled.value == enabled)
        val speaker = ui.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT)
        if (enabled) speaker.assertIsOn() else speaker.assertIsOff()
    }

    private fun cue(status: Int, running: Boolean) {
        val expected = context.getString(status)
        ui.onNodeWithTag(ConversationTestTags.CAPTURE_STATUS).assertIsDisplayed().assertHasNoClickAction().assertTextContains(expected)
        val description = context.getString(if (running) R.string.conversation_stop else R.string.conversation_start)
        ui.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsDisplayed().assertIsEnabled().assertContentDescriptionEquals(description)
        val speaker = ui.onNodeWithTag(ConversationTestTags.SPEECH_OUTPUT).assertIsDisplayed().assertIsEnabled()
        if (pipeline.speechOutputEnabled.value) speaker.assertIsOn() else speaker.assertIsOff()
        record("cue", "status" to expected, "action" to description, "capture" to pipeline.state.value.captureActive,
            "enabled" to pipeline.speechOutputEnabled.value)
    }

    private fun screenshot(label: String) {
        val image = ui.onRoot().captureToImage().asAndroidBitmap()
        val file = File(out, "$label.png")
        try {
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            record("frame", "file" to file.name, "sha" to ConversationProofFixtures.sha256(file))
        } finally { image.recycle() }
    }

    private fun render(row: ConversationTranscript, previous: Boolean, label: String) {
        val tag = if (previous) ConversationTestTags.PREVIOUS_TURN else ConversationTestTags.CURRENT_TURN
        val card = hasAnyAncestor(hasTestTag(tag))
        val texts = ui.onAllNodes(card, useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
        record("screen", "turn" to row.id, "card" to tag, "texts" to JSONArray(texts))
        val original = texts.indexOf(context.getString(R.string.conversation_original))
        check(original >= 0)
        if (!previous) screenshot("$label-top")
        renderField(card, ConversationTestTags.ORIGINAL, row.original, "$label-original")
        val translation = row.translation
        if (translation == null) {
            check(row.status == ConversationTranscriptStatus.INCOMPLETE)
            ui.onNode(card and hasTestTag(ConversationTestTags.INCOMPLETE), useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed().assertTextContains(context.getString(R.string.conversation_incomplete))
        } else {
            check(texts.indexOf(context.getString(R.string.conversation_translation)) > original)
            renderField(card, ConversationTestTags.TRANSLATION, translation, "$label-translation")
            ui.onNode(card and hasText(context.getString(R.string.conversation_complete)), useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed()
            val translated = ui.onNode(card and hasTestTag(ConversationTestTags.TRANSLATION), useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode()
            check(abs(translated.positionInRoot.y + translated.size.height - translated.boundsInRoot.bottom) <= 1f)
        }
        screenshot("$label-end")
    }

    private fun renderField(card: SemanticsMatcher, tag: String, expected: String, label: String) {
        val field = card and hasTestTag(tag)
        val viewport = ui.onNode(field, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val count = viewport.fetchSemanticsNode().config.getOrNull(SemanticsProperties.CollectionInfo)?.rowCount
        if (count == null) {
            viewport.assertTextEquals(expected)
            if (expected.length > 100) screenshot(label)
            return
        }
        check(count > 0)
        var offset = 0
        for (index in 0 until count) {
            viewport.performScrollToIndex(index)
            val block = ui.onNode(hasAnyAncestor(field) and SemanticsMatcher("block $index") {
                it.config.getOrNull(SemanticsProperties.CollectionItemInfo)?.rowIndex == index
            }, useUnmergedTree = true).assertIsDisplayed()
            val node = block.fetchSemanticsNode()
            val text = node.config[SemanticsProperties.Text].single().text
            check(text.isNotEmpty() && expected.startsWith(text, offset))
            record("screen-block", "field" to label, "ordinal" to index, "start" to offset, "end" to offset + text.length,
                "text" to text)
            if (index == 0 || (offset <= expected.length / 2 && offset + text.length > expected.length / 2)) {
                screenshot("$label-$index")
            }
            offset += text.length
            if (index == count - 1) {
                // A 512-unit block can itself be taller than the viewport.
                viewport.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, node.size.height.toFloat()) }
                val last = block.assertIsDisplayed().fetchSemanticsNode()
                check(abs(last.positionInRoot.y + last.size.height - last.boundsInRoot.bottom) <= 1f)
                screenshot("$label-tail")
            }
        }
        check(offset == expected.length)
    }

    private suspend fun direct(mode: String, segment: SpeechSegment): RecognizedUtterance {
        val start = System.nanoTime()
        val result = tinyAsr.recognize(segment)
        record("direct", "mode" to mode, "samples" to segment.sampleCount, "sha" to sha(bytes(segment.copyPcm())),
            "text" to result.text, "lang" to result.direction.source.value, "elapsedNs" to System.nanoTime() - start)
        return result
    }

    private suspend fun exerciseOverload(current: Trial): ConversationTranscript {
        var stopping: Deferred<Unit>? = null
        val snapshot: ConversationTranscript
        try {
            current.readerJoined.await()
            val stopped = pipeline.state.value
            val input = current.input
            val refused = checkNotNull(current.refused)
            val reserve = current.emissions.filter { it.kind == "reserve" }
            val queued = current.emissions.drop(2).filter { it.cut != null }.sumOf { it.samples * 2L }
            check(stopped.sessionActive && !stopped.captureActive && stopped.phase == ConversationPhase.DRAINING &&
                stopped.failure == ConversationFailure.SPEECH_TOO_LONG && stopped.translationFailure == null)
            check(input.released in 1..input.joined && opening == null && openings == input.number)
            check(current.decodes.size == 2 && current.decodes[1].finished == 0L && current.decodes[1].submitted == 0L)
            check(current.decodes[0].direction == config.pairFor(LanguageCatalog.ENGLISH))
            check(reserve.size in 1..2 && reserve.first().start == refused.start && reserve.last().end == input.read &&
                refused.end <= input.read && refused.accepted == input.read && input.read <= current.total &&
                input.read - refused.start <= 353_024 + 2_048)
            check(queued == current.queuedBytes && queued <= QUEUE_BYTES && queued + 2L * refused.samples > QUEUE_BYTES)
            snapshot = stopped.transcripts.last()
            check(stopped.transcripts == current.before + snapshot && snapshot.status == ConversationTranscriptStatus.INCOMPLETE &&
                snapshot.original.isNotBlank() && snapshot.original == current.decodes[0].result?.text && snapshot.translation == null)
            record("recovery", "turn" to snapshot.id, "original" to snapshot.original, "queuedBytes" to queued,
                "refusedStart" to refused.start, "refusedEnd" to refused.end, "readEnd" to input.read,
                "joined" to input.joined, "blocked" to true, "memory" to ConversationProofFixtures.memorySnapshot())
            cue(R.string.conversation_capture_stopped, true)
            ui.onNodeWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true)
                .assertTextContains(context.getString(R.string.conversation_draining))
            render(snapshot, false, "${current.case.id}-blocked")
            if (current.case.revoked) {
                action = null
                ui.onNodeWithTag(ConversationTestTags.SESSION_ACTION).assertIsEnabled().performClick()
                stopping = checkNotNull(action)
                check(!pipeline.state.value.sessionActive && !stopping.isCompleted && current.decodes[1].finished == 0L)
            }
        } finally {
            record("release-gate", "revoked" to current.case.revoked)
            current.releaseSecond.complete(Unit)
        }
        stopping?.await()
        return snapshot
    }

    private fun checkRecovery(current: Trial, snapshot: ConversationTranscript, settled: ConversationState) {
        val row = settled.transcripts.last()
        val calls = current.effectiveDecodes
        check(!settled.sessionActive && !settled.captureActive && opening == null && openings == current.input.number)
        check(current.translationAttempts == 0 && current.clips.length() == 0 && current.presentation == null)
        check(row.id == snapshot.id && settled.transcripts == current.before + row &&
            row.status == ConversationTranscriptStatus.INCOMPLETE && row.translation == null && row.translationFailure == null)
        if (current.case.revoked) {
            check(row == snapshot && calls.size == 2 && calls.last().submitted == 0L && calls.last().finished > 0)
        } else {
            check(settled.failure == ConversationFailure.SPEECH_TOO_LONG && settled.phase == ConversationPhase.ERROR)
            check(calls.all { it.submitted > 0 && it.finished >= it.submitted } && row.original == original(calls))
            ui.onNodeWithTag(ConversationTestTags.SESSION_ERROR).performScrollTo().assertIsDisplayed()
                .assertTextEquals(context.getString(R.string.conversation_failure_speech_too_long))
        }
        record("row", "turn" to row.id, "original" to row.original, "translation" to row.translation,
            "status" to row.status.name, "failure" to row.failure?.name, "revoked" to current.case.revoked,
            "reopened" to null, "successfulResults" to calls.count { it.result != null })
        cue(if (settled.failure == null) R.string.conversation_capture_off else R.string.conversation_capture_stopped, false)
        render(row, false, "${current.case.id}-stopped")
    }

    private fun checkRecognition(current: Trial) {
        val case = current.case
        val parts = current.emissions
        val decodes = current.effectiveDecodes
        val attempted = current.decodes.count { it.pending }
        record("pending-result", "early" to case.early, "attempts" to attempted, "reused" to current.reused,
            "invalidated" to current.invalidated, "discarded" to (current.decodes.size - decodes.size))
        expect(attempted == (if (current.pending == null) 0 else 1) &&
            (case.early == null || case.early == current.reused), "pending-terminal-identity")
        if (attempted > 0 && !current.reused) {
            expect(case.revoked || current.invalidated && current.pending!!.end < parts.last().end, "discard-only-on-continuation")
        }
        if (case.kind != Kind.DRAIN_STOP) {
            expect(decodes.size == parts.size && decodes.withIndex().all { (index, call) ->
                call.emission.ordinal == index && call.kind == parts[index].kind && call.submitted > 0 &&
                    call.finished in call.submitted..current.closedAt
            }, "one-bounded-decode-per-input")
        }
        when (case.kind) {
            Kind.LECTURE, Kind.DOUBLE -> {
                expect(parts.size > 1 && parts.dropLast(1).all { it.cut != null } && parts.last().cut == null,
                    "rolling-closure")
                val useful = decodes.count { it.live && it.emission.cut != null && it.result != null &&
                    it.started < current.epoch + (LEAD + current.pcm.size) * SAMPLE_NS }
                record("overlap", "liveCuts" to useful)
                expect(useful >= if (case.source == "en300") 2 else 1, "useful-live-recognition")
            }
            Kind.DRAIN, Kind.DRAIN_STOP -> check(current.refused != null)
            Kind.SPLIT, Kind.MUTE -> expect(parts.map { it.kind } == listOf("prefix", "suffix") &&
                parts.first().cut == ConversationSpeechCut.QUIET, "quiet-split")
            Kind.STOP -> expect(parts.single().cut == ConversationSpeechCut.QUIET, "stop-after-cut")
            Kind.UNCUT -> expect(parts.single().kind == "joined", "one-joined-decode")
            else -> expect(parts.single().kind == "single", "one-standalone-decode")
        }
        if (case.kind == Kind.MUTE || case.kind == Kind.STOP) {
            val first = decodes.first()
            expect(current.actionNs in first.started..first.finished, "action-during-recognition")
        }
    }

    private suspend fun turn(case: Case) = coroutineScope {
        val before = pipeline.state.value
        check(before.captureActive && before.sessionActive && pipeline.speechOutputEnabled.value == case.spoken)
        val source = checkNotNull(opening)
        check(source.assigned == null && !source.isStopped)
        val current = Trial(case, source, before.transcripts, waveform(case))
        trial = current
        source.assigned = current
        val raw = inputs.getValue(case.source)
        current.inputSha = sha(bytes(current.pcm))
        record("input", "sha" to current.inputSha, "baseSha" to if (raw === current.pcm) current.inputSha else sha(bytes(raw)),
            "samples" to current.pcm.size, "total" to current.total, "enabled" to case.spoken, "lead" to LEAD,
            "kind" to case.kind.name, "opened" to source.opened, "previous" to before.transcripts.lastOrNull()?.id)
        if (raw !== current.pcm) File(out, "${case.id}-input.pcm").writeBytes(bytes(current.pcm))
        if (case.diagnostic) direct("source", SpeechSegment.fromPcm(current.pcm))
        cue(R.string.conversation_capture_active, true)
        val clock = async(Dispatchers.IO) { current.pace() }
        val snapshot = if (case.stress) exerciseOverload(current) else null
        when (case.kind) {
            Kind.STOP, Kind.MUTE -> {
                check(current.recognitionStarted.await())
                if (case.kind == Kind.STOP) click(ConversationTestTags.SESSION_ACTION) else toggleOutput(false)
                cue(if (case.kind == Kind.STOP) R.string.conversation_capture_off else R.string.conversation_capture_active,
                    case.kind != Kind.STOP)
                screenshot("${case.id}-revoked")
            }
            Kind.SPLIT, Kind.DOUBLE, Kind.LECTURE -> {
                check(current.recognitionStarted.await())
                cue(R.string.conversation_capture_active, true)
                screenshot("${case.id}-prefix")
            }
            else -> Unit
        }
        if (!case.revoked && !case.stress) {
            val waiting = pipeline.state.first { !it.captureActive }
            check(waiting.sessionActive)
            cue(R.string.conversation_capture_wait, true)
            if (case.extended) screenshot("${case.id}-wait")
            if (case.spoken && case.kind != Kind.MUTE) {
                check(current.presented.await())
                cue(R.string.conversation_capture_wait, true)
                ui.onNodeWithTag(ConversationTestTags.CAPTURE_REASON, useUnmergedTree = true)
                    .assertTextContains(context.getString(R.string.conversation_speaking))
                if (case.extended) screenshot("${case.id}-playing")
            }
        }
        val settled = pipeline.state.first { state ->
            !state.sessionActive || (state.captureActive && openings > source.number)
        }
        current.closedAt = System.nanoTime()
        clock.await()
        check(pipeline.state.value == settled)
        expect((case.stress || current.schedule.covers(current.total, FRAME, SAMPLE_NS)) &&
            current.delivered.covers(source.read, current.readSize, SAMPLE_NS), "paced-frames")
        expect(source.stopped > 0 && source.released in source.stopped..source.joined && source.joined <= current.closedAt,
            "reader-stop-release-join")
        checkRecognition(current)
        if (snapshot != null) {
            checkRecovery(current, snapshot, settled)
        } else if (case.revoked) {
            check(!settled.sessionActive && !settled.captureActive && opening == null && openings == source.number)
            expect(settled.transcripts == current.before && current.translationAttempts == 0 && current.clips.length() == 0,
                "revoked-without-result")
            check(settled.failure == null && settled.phase == ConversationPhase.READY)
            cue(R.string.conversation_capture_off, false)
            screenshot("${case.id}-stopped")
        } else {
            check(settled.captureActive && settled.sessionActive && openings == source.number + 1)
            val next = checkNotNull(opening)
            val row = settled.transcripts.last()
            record("row", "turn" to row.id, "original" to row.original, "translation" to row.translation,
                "status" to row.status.name, "lang" to row.direction?.source?.value, "failure" to row.failure?.name,
                "latencyMillis" to row.latencyMillis, "latencyMeasured" to row.latencyMeasured,
                "reopened" to next.number, "reopenNs" to next.opened, "observedActiveNs" to current.closedAt)
            check(row.status == ConversationTranscriptStatus.COMPLETE && row.failure == null && settled.failure == null)
            expect(row.id > (current.before.lastOrNull()?.id ?: 0L) &&
                settled.transcripts == current.before.takeLast(ConversationPipeline.MAX_TRANSCRIPTS - 1) + row, "one-new-row")
            val decodes = current.effectiveDecodes
            val target = checkNotNull(row.translation)
            expect(row.direction == config.pairFor(case.language) && decodes.all { it.direction == row.direction }, "direction")
            expect(original(decodes) == row.original && current.sourceCursor in 1..row.original.length &&
                (current.sourceCursor until row.original.length).all { row.original[it].isWhitespace() } &&
                target.isNotBlank() && target == current.translations.joinToString(" ") { it.trim() }, "complete-mt")
            expect(case.rolling || current.translationAttempts == 1, "single-run6-mt")
            expect(row.latencyMillis == null && !row.latencyMeasured, "no-invented-input-clock")
            if (case.spoken && case.kind != Kind.MUTE) {
                val presentation = current.presentation?.presentationTimeNanos
                expect(current.speechCursor == target.length && current.clips.length() > 0 &&
                    (case.rolling || current.clips.length() == 1) && presentation != null &&
                    presentation <= current.drained && current.drained <= next.opened, "complete-drained-output-before-reopen")
            } else {
                expect(current.clips.length() == 0 && current.clip == null && current.presentation == null &&
                    current.drained == 0L && current.translatedAt in 1..next.opened, "silent-reopen")
            }
            cue(R.string.conversation_capture_active, true)
            render(row, false, case.id)
            current.before.lastOrNull()?.let { render(it, true, "${case.id}-previous") }
                ?: ui.onNodeWithTag(ConversationTestTags.PREVIOUS_TURN).assertDoesNotExist()
            if (case.diagnostic) {
                val replay = direct("replay", current.emissions.single().segments.single())
                expect(replay == decodes.single().result, "identical-captured-replay")
            }
            grade(case, row)
        }
        try {
            current.save()
            record("case-complete")
        } finally {
            source.assigned = null
            trial = null
        }
        flushEvents()
    }

    private fun count(text: String, word: String): Int {
        val tokens = text.lowercase().split(SEPARATORS).filter { it.isNotEmpty() }
        return if (tokens.all { it == word || it == "1" }) tokens.size else -1
    }

    // V1 raw recognition and Original were identical for each control. A reference error is
    // grandfathered only on the same side of the same control, with the exact observed text.
    private data class HumanBaseline(
        val language: LanguageId, val original: String, val translation: String,
        val sourceSha: String, val captureSha: String, val start: Int, val end: Int, val accepted: Int,
        val originalMeaning: Regex, val translationMeaning: Regex,
    ) {
        fun grade(direction: LanguagePair?, original: String, translation: String): HumanGrade {
            val originalError = !originalMeaning.matches(ConversationProofFixtures.normalizedText(original))
            val translationError = !translationMeaning.matches(ConversationProofFixtures.normalizedText(translation))
            return HumanGrade(originalError, translationError,
                direction?.source == language && (!originalError || original == this.original) &&
                    (!translationError || translation == this.translation))
        }
    }

    private data class HumanGrade(val originalError: Boolean, val translationError: Boolean, val nonRegression: Boolean)

    private fun gradeHuman(case: Case, row: ConversationTranscript, translation: String) {
        val baseline = HUMAN.getValue(case.source)
        val previous = baseline.grade(config.pairFor(baseline.language), baseline.original, baseline.translation)
        val candidate = baseline.grade(row.direction, row.original, translation)
        record("human-baseline", "sourceSha" to baseline.sourceSha, "captureSha" to baseline.captureSha,
            "start" to baseline.start, "end" to baseline.end, "accepted" to baseline.accepted,
            "raw" to baseline.original, "lang" to baseline.language.value, "original" to baseline.original,
            "translation" to baseline.translation)
        record("human-meaning", "baselineOriginalReferenceError" to previous.originalError,
            "baselineTranslationReferenceError" to previous.translationError,
            "originalReferenceError" to candidate.originalError, "translationReferenceError" to candidate.translationError,
            "nonRegression" to candidate.nonRegression)
        expect(candidate.nonRegression, "human-non-regression")
    }

    private fun checkHumanGrading() {
        for ((id, baseline) in HUMAN) {
            val direction = config.pairFor(baseline.language)
            val original = baseline.original
            val translation = baseline.translation
            check(baseline.grade(direction, original, translation) == HumanGrade(id == "aisle", id == "aisle", true))
            check(!baseline.grade(config.pairFor(direction.target), original, translation).nonRegression)
            check(!baseline.grade(direction, "$original $original", translation).nonRegression)
            check(!baseline.grade(direction, original, "$translation $translation").nonRegression)
        }
        val aisle = HUMAN.getValue("aisle")
        val direction = config.pairFor(aisle.language)
        val corrected = "Please go to aisle seven."
        val translated = "Пожалуйста, пройдите в проход 7."
        check(aisle.grade(direction, corrected, translated) == HumanGrade(false, false, true))
        check(aisle.grade(direction, corrected, aisle.translation) == HumanGrade(false, true, true))
        for (text in listOf("Please go to 7.", "Aisle seven.", "Please go to aisle eight.",
            "Please go to aisle seven or eight.", "Don't go to aisle seven.", "Please go to aisle 7 7.")) {
            check(!aisle.grade(direction, text, aisle.translation).nonRegression)
        }
        for (text in listOf("Пожалуйста, на остров 7.", "Пройдите в проход 8.", "Не идите в ряд 7.",
            "Идите в ряд 7 или 8.", "Пройдите в ряд ряд 7.")) {
            check(!aisle.grade(direction, aisle.original, text).nonRegression)
        }
        val right = HUMAN.getValue("right")
        check(!right.grade(direction, "Turn left.", right.translation).nonRegression)
        check(!right.grade(direction, right.original, "Поверните направо и налево.").nonRegression)
    }

    // These are omission alarms, not a semantic score. The section/fact matrix and listening
    // verdict must be graded against the actual ASR, displayed fields and indexed clips.
    private fun gradeLecture(case: Case, side: String, normalized: String) {
        val source = side == "original"
        val first = if (source) listOf(
            "welcome", "morning briefing", "left at the blue door", "(?:seventeen|17) printed maps",
            "(?:do not|don t) use the (?:lift|elevator)", "first group", "(?:begin|start) the tour",
        ) else listOf(
            "добро пожаловать|приветству", "утренн[а-я]* (?:брифинг|инструктаж|совещан|собран|встреч)",
            "(?:налево|влево).{0,45}(?:син|голуб).{0,20}двер|(?:син|голуб).{0,20}двер.{0,45}(?:налево|влево)",
            "(?:семнадцат|17).{0,40}карт", "не .{0,45}лифт", "перв[а-я]* групп", "экскурси|тур[ау]?",
        )
        val remaining = if (source) listOf(
            "rear courtyard", "wooden bridge", "along the canal", "green kiosk", "workshop",
            "south along the fence", "lower hall", "north entrance", "left of the pond", "eastern door",
            "(?:forty|40) seconds", "(?:do not|don t) lock the latch",
        ) else listOf(
            "задн[а-я]* двор|внутренн[а-я]* двор", "деревянн[а-я]* мост", "канал", "зелен[а-я]* киоск",
            "мастерск|цех", "юг.{0,40}(?:забор|оград|изгород)", "нижн[а-я]* зал", "северн[а-я]* вход",
            "лев[а-я]*.{0,30}пруд", "восточн[а-я]* двер", "(?:сорок|40) секунд", "не .{0,50}(?:защелк|задвижк|щеколд|засов)",
        )
        var cursor = 0
        val anchors = if (case.source == "en30") first else first + remaining
        val positions = JSONArray()
        for ((index, pattern) in anchors.withIndex()) {
            val expression = Regex(pattern)
            val match = expression.find(normalized, cursor)
            positions.put(match?.range?.first ?: -1)
            expect(match != null, "$side-lecture-anchor-$index")
            if (match != null) {
                cursor = match.range.last + 1
                // Only the opening and its protected facts are unique, not every noun in the lecture.
                if (index <= 4) expect(expression.find(normalized, cursor) == null, "$side-lecture-repeat-$index")
            }
        }
        record("lecture-anchors", "side" to side, "positions" to positions)
    }

    // Conservative lexical checks catch missing clauses before the required human text/image/audio review.
    private fun grade(case: Case, row: ConversationTranscript) {
        val translated = checkNotNull(row.translation)
        if (case.kind == Kind.HUMAN) return gradeHuman(case, row, translated)
        if (case.kind == Kind.COUNT) {
            val intended = when { case.source.startsWith("one") -> 1; case.source.startsWith("two") -> 2; else -> 3 }
            val actual = count(row.original, "один")
            val target = count(translated, "one")
            record("count", "expected" to intended, "original" to actual, "translation" to target,
                "exact" to (intended == actual), "tripleControl" to (intended == 3))
            expect((intended == actual || (intended == 3 && actual == 4)) && target == actual, "count-or-known-triple")
            return
        }
        for ((side, text) in listOf("original" to row.original, "translation" to translated)) {
            val normalized = ConversationProofFixtures.normalizedText(text)
            if (case.kind == Kind.LECTURE) {
                gradeLecture(case, side, normalized)
                continue
            }
            val words = when (case.kind) {
                Kind.NEXT -> listOf("поезд|train", "уход|уйд|отправ|отход|leav|depart", "завтра|tomorrow",
                    "семь|семи|seven|\\b7\\b", "утр|morning|a m|\\bam\\b")
                else -> buildList {
                    if (case.kind != Kind.MEDIUM) addAll(listOf("семь[её]|family", "парк|park", "площад|square|plaza", "музе|museum"))
                    if (case.kind != Kind.LATE) addAll(listOf("останов|stopp", "фонтан|fountain",
                        "огром|больш|гигант|huge|large|giant|enormous|massive", "картин|полотн|painting|picture|canvas",
                        "стекл|glass", "син[иея]|голуб|blue", "слон|elephant"))
                }
            }
            val hits = words.map { Regex(it).findAll(normalized).toList() }
            val expected = if (case.kind == Kind.DOUBLE) 2 else 1
            val missing = hits.indices.filter { hits[it].size < expected }
            val repeated = hits.indices.filter { hits[it].size > expected && !(case.extended && case.kind != Kind.MEDIUM && it == 6) }
            val ordered = !case.extended || missing.isEmpty() && (0 until expected).all { occurrence ->
                fun at(index: Int) = hits[index][occurrence].range.first
                when (case.kind) {
                    Kind.MEDIUM -> at(1) < at(3) && at(3) < at(6)
                    Kind.LATE -> at(0) < at(2)
                    else -> at(0) < at(2) && at(3) < at(5) && at(5) < at(7) && at(7) < at(10) &&
                        (occurrence == 0 || hits[10][occurrence - 1].range.first < at(0))
                }
            }
            val tail = Regex("слон|elephant|фонтан|fountain").containsMatchIn(normalized)
            record("meaning", "side" to side, "missing" to JSONArray(missing), "repeated" to JSONArray(repeated),
                "ordered" to ordered, "negation" to ConversationProofFixtures.hasNegation(text))
            expect(missing.isEmpty() && repeated.isEmpty() && ordered && !ConversationProofFixtures.hasNegation(text) &&
                (case.kind !in setOf(Kind.NEXT, Kind.LATE) || !tail), "$side-meaning")
        }
    }

    private companion object {
        const val QA = "io.github.ngoroth.offlinetranslator.qa"
        const val LEAD = 8_000
        const val RESUMPTION = LEAD + 182_400
        const val FRAME = 512
        const val SAMPLE_NS = 62_500L
        const val ROLL = 6_400
        const val RATE = 22_050
        const val QUEUE_BYTES = 16_777_216L
        val LONG = listOf("ru13", "en13", "ru14", "en14", "ru15", "en15", "ru18", "en18", "rupause", "enpause")
        val SHORT = listOf("one", "two", "one1", "two1", "one2", "two2", "one3", "two3")
        // edff37e V1 human-baseline.tsv, in SHORT_HUMAN_SOURCES order. Match whole commands:
        // a second number, contradictory direction, negation or duplicated phrase must not pass.
        val HUMAN = mapOf(
            "timer" to HumanBaseline(LanguageCatalog.RUSSIAN, "Остановить таймер.", "Stop the timer.",
                "d70593c731b098472fb97c4348e8975c578f40c6704d755fa1c1f3ba00adfd07",
                "60369663d86900a329d87e26db91b928b5971656b82f0ac4ac26058af2cd3105", 16608, 54592, 59904,
                Regex("(?:останов|выключ)(?:ить|и|ите) таймер"), Regex("(?:stop|turn off) (?:the )?timer")),
            "come" to HumanBaseline(LanguageCatalog.RUSSIAN, "Иди сюда", "Come here.",
                "5c893a2a55d4285a71e3183de5e99496491a22c3f9dc9828d1b6093c64805782",
                "027ea0be1efcb343e66c4c8a3c6fd1acbf34394d504f5b5a86c7289488ff09d5", 8928, 35648, 40960,
                Regex("(?:иди|подойди)(?:те)? сюда"), Regex("(?:come|get) (?:over )?here")),
            "right" to HumanBaseline(LanguageCatalog.ENGLISH, "Turn to the right.", "Поверните направо.",
                "6d6679b5a43ca0ca15f434c5ae19cac1301feccad3debb7b503bff8c332d14bd",
                "7d9c316d4451b505349d5bc0ed7c2a9be4956a557e689d16602aa0b2547376ac", 19680, 47936, 53248,
                Regex("turn (?:to the )?right"), Regex("(?:поверни|сверни)(?:те)? (?:направо|вправо)")),
            "aisle" to HumanBaseline(LanguageCatalog.ENGLISH, "Please go to Isle 7.", "Пожалуйста, отправляйтесь на остров 7.",
                "69e722e7e12f83bf045ca43375f5bc619684c30dad7d3761ddd6274f4d8c67f6",
                "850316b59e9d6033ff95e0cc36b129567e029adfb479a0478fb2bd82e4dcd1bf", 14560, 51008, 56320,
                Regex("(?:please )?go to (?:the )?aisle (?:seven|7)"),
                Regex("(?:пожалуйста )?(?:идите|пройдите|перейдите|направляйтесь|отправляйтесь) " +
                    "(?:в|на) (?:(?:ряд|проход) (?:семь|7)|(?:седьмой|7 й) (?:ряд|проход))")),
        )
        val PHASE = listOf("one1g100p4", "one1g100p8", "one1g100p12", "one1g100p16", "one1g100p20", "one1g100p24",
            "one1g100p28", "oneg100p8", "oneg100p16", "oneg100p24", "oneg5p0", "oneg5p8", "oneg5p16", "oneg5p24",
            "one2g5p0", "one2g5p16", "two1g100p8", "two1g100p16", "two1g100p24")
        val SEPARATORS = Regex("[\\p{P}\\p{Z}\\s]+")
        fun bytes(pcm: ShortArray): ByteArray = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            .apply { asShortBuffer().put(pcm) }.array()
        fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

        // edff37e out/phase/on events: submitted sample at handoff and exact, unpadded captured S16LE.
        val BASELINE = mapOf(
            "one" to (27648 to "bf6ecedd8709b9f41ea1ed69aac419d9f1b9f372b60201f4add618c0104e69bd"),
            "two" to (36864 to "bccf7973706e13d116131305edeafe062103917fb77aa5355c4aa370b0679384"),
            "one1" to (30208 to "6d372294f4fb39c175975b990b4aadbdbf7d3bbffb013cc0afefea6ad82fcfc4"),
            "two1" to (44032 to "629a64869838dc8e51a38c9a69520aeaa54b9f925453c15545a089cf59dfb8b3"),
            "one2" to (26112 to "df1899a054fa99d5542f0bea04de16aded186f73a21736b0a4ba703a192b5183"),
            "two2" to (33792 to "69de3d0bdf2d9e2c1b654026907181f331f414a02459740e1da833ccd7a92304"),
            "one3" to (25600 to "dd0904d38ee0a79599b02fff46452a8d44c92f58010e727e4fd18fc48c6b65a1"),
            "two3" to (31232 to "5dc2a154dff43e8308bf12ec96b5793d11ca93f9ea437ac70eaa9505077e4481"),
            "repeat" to (46592 to "539ec5327138692b8b881ce18e9088b0822016bc9ddb551fa105dcf777e1f0d3"),
            "one1g100p4" to (30208 to "552b14717210d8af1f6489edd40e950e28e8cf8e367735cca46b1e273155ac9f"),
            "one1g100p8" to (30208 to "849db7ed43a29271d0b04d4f0204bd7703b7461a4338891f1155a62542733649"),
            "one1g100p12" to (30208 to "9cfd1bfbb7e145cccb20a067568557d5ef9cd1047941b0cfca94923ea60b6013"),
            "one1g100p16" to (30208 to "5bf187148d11af64073d1974d3fb875677414f56a5ec8098aa099be7106388cb"),
            "one1g100p20" to (30208 to "fdf51d39bd07f2a07ebe8c4a5ae7305700cb06c2cf8a6a1c01b98075ce3d2363"),
            "one1g100p24" to (30720 to "9b571af91f89c7f73a8560111f4ca471d2c1b6db2411840ca02706cc28b012da"),
            "one1g100p28" to (30720 to "c8278fb117e183bf284d7bc5d56f521d3fb93c54d2ea509721b389a16ebed9e9"),
            "oneg100p8" to (27648 to "8197c57b8a7351cafa5c36c77f6b94f089b7af3a4686291d8f6a46fed9d7b8a1"),
            "oneg100p16" to (27648 to "90660267eba0f0ca72f2bc8f74cd7e06e6b8a27efda510fc78d1018e42ddcb15"),
            "oneg100p24" to (28160 to "d9a45651e0c1c9dc99fc49043dd3681f0b2f5e9c44047b18255ce6a3abf353df"),
            "oneg5p0" to (28672 to "a4f4baaad4aca7d8f4138222dc91380f8ebd9dc01e0948c11f01879eadc60192"),
            "oneg5p8" to (28672 to "6dfb501eb25ace43befcf50a11e24e756caf9a3977f1e54885e2d69952b61a75"),
            "oneg5p16" to (28672 to "1504cc6e6f5ccb44ebd54132211f41d0f685dfc8899ac4db34704c5574081cea"),
            "oneg5p24" to (28672 to "ed36d073515e2bba363e423607d7be14db9fc21c0589b3f286c7bbb15669192f"),
            "one2g5p0" to (27648 to "daf4b82dda9100cff1aef05c943f0183feb785a1d7690d42ac8585b68b83fb62"),
            "one2g5p16" to (27648 to "94a97f6eb6ab8bb7c2a735623e4602be2be090b53a0abf47b4603d8fed3b7da4"),
            "two1g100p8" to (44032 to "034185378232c599e3619c93d9b43eef6be1bf5c15d7de95d9e748b88791be42"),
            "two1g100p16" to (44032 to "5e0c281d27287b4dd182cb66e8402666cdd89c2d6f0850145e0b1c211eb60426"),
            "two1g100p24" to (44544 to "488869241653d15aaa1f5d005d0596b8c934cb169f02ba4e09a5161e050b5325"),
            "runext" to (58368 to "a5b807d2f4ac8775003b808fc741cacb6554270454c23277ef8d57d7d25b84d2"),
            "ennext" to (54784 to "2d1cb78fd3b8dcb1245f9a921f5628d26caa3cdedd68df9c713a36d9218751a6"),
        )
    }
}
