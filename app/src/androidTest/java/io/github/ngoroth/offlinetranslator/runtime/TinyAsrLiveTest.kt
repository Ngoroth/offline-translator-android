package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsr
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.sherpa.*
import io.github.ngoroth.offlinetranslator.speechmodels.SelectedSpeechResources
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A paced source replaces the microphone. A recording lease replaces MT, not recognition or its pipeline. */
class TinyAsrLiveTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val pair = LanguagePair(LanguageId("en"), LanguageId("ru"))
    @org.junit.Before fun requireFixtures() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("tinyFixtures") == "true")
    }
    private fun pcm(name: String): ShortArray {
        val data = File(context.filesDir, "qa/$name.raw").readBytes()
        val pcm = ShortArray(data.size / 2)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
        return pcm
    }
    private class Input(val pcm: ShortArray) : ListeningPcmSource {
        var position = 0
        val done = CompletableDeferred<Unit>()
        private val stopped = CompletableDeferred<Unit>()
        override val isStopped get() = stopped.isCompleted
        override fun stop() { stopped.complete(Unit) }
        override fun release() = stop()
        override suspend fun read(buffer: ShortArray): Int {
            if (position == pcm.size) {
                done.complete(Unit)
                stopped.await()
                return 0
            }
            delay(32)
            if (isStopped) return 0
            val n = minOf(512, buffer.size, pcm.size - position)
            pcm.copyInto(buffer, 0, position, position+n)
            position += n
            return n
        }
    }
    private class Output : ListeningTranslationLease {
        override val preparation = MutableStateFlow(TranslationPreparationState(TranslationPreparationPhase.READY))
        override val listeningDraftEpoch = MutableStateFlow(1L)
        override suspend fun modelAvailability() = ModelAvailability.READY
        override suspend fun prepare() = ModelAvailability.READY
        override suspend fun translate(pair: LanguagePair, text: String) = text
        override suspend fun translateListeningWithPrefix(pair: LanguagePair, text: String, onPrefix: (String) -> Unit) = text
        override suspend fun translateListeningDraft(epoch: Long, pair: LanguagePair, text: String,
            onPrefix: ((String) -> Unit)?, admit: () -> Boolean) = if (admit()) text else ""
        override fun close() = Unit
    }
    /** Accelerated prerecorded audio, not a thermal or live microphone test. */
    @Test fun repeatedRecognition() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("tinySoak") == "true")
        check(context.getSystemService(android.net.ConnectivityManager::class.java)!!.activeNetwork == null)
        val store = SpeechModelStore(context, SherpaSpeechModelCatalog.fromAssets(context))
        val samples = pcm("en_2")
        val segment = SpeechSegment.fromPcm(samples)
        try {
            for (listening in listOf(false, true)) {
                val engine = TinyAsr.createEngine(context, store, pair, listening)
                try {
                    engine.prepare()
                    var total = 0L
                    var baseline: String? = null
                    var drafts = 0
                    while (total < 30L * 60 * 16000) {
                        if (listening) {
                            val cut = Any()
                            for (end in 32000 until samples.size step 32000) {
                                val draft = ListeningDraftSnapshot.fromPcm(total, total + end, samples, 0, end, cut)
                                if (engine.recognizeListeningDraft(draft).isNotBlank()) drafts++
                            }
                        }
                        val result = engine.recognize(segment)
                        check(result.direction == pair && result.text.isNotBlank())
                        if (baseline == null) baseline = result.text
                        check(baseline == result.text)
                        total += samples.size
                        if (total / samples.size % 40L == 0L) {
                            val heap = android.os.Debug.getNativeHeapAllocatedSize()
                            android.util.Log.i("TinySoak", "listening=$listening seconds=${total / 16000} heap=$heap drafts=$drafts")
                        }
                    }
                    if (listening) check(drafts > 0)
                } finally { engine.closeAndJoin() }
            }
        } finally { store.close() }
    }

    @Test fun incrementalThenStop() = runBlocking {
        val store = SpeechModelStore(context, SherpaSpeechModelCatalog.fromAssets(context))
        val settings = AppSettings(listeningLanguagePair = pair)
        val input = Input(pcm("en_4"))
        val recognition = TinyAsr.createEngine(context, store, pair, true)
        val capture = SherpaSpeechCaptureEngine(context, store, settings.vadModelId, 700, listening = true, openPcm = { input })
        val resources = SelectedSpeechResources.forListening(store, pair, settings.vadModelId, null, false)
        val owner = ListeningRuntimeOwner(pair,capture,recognition,resources,Output(),CoroutineScope(Dispatchers.Default + SupervisorJob()),
            streaming=false, streamObserver=null, initialPreview=true, overlapListeningStages=true)
        try {
            owner.models.install()
            recognition.prepare()
            val pipeline = owner.pipeline
            check(pipeline.start(pair))
            withTimeout(20000) {
                val a = pipeline.state.first { !it.listeningDraft?.translation.isNullOrBlank() }.listeningDraft!!
                pipeline.state.first { !it.listeningDraft?.translation.isNullOrBlank() && it.listeningDraft?.translation != a.translation }
                check(!input.done.isCompleted) { "Expected two distinct drafts before the end of the recording" }
                input.done.await()
                pipeline.stop()
                val final = pipeline.state.first { !it.sessionActive }
                check(final.listeningDraft == null)
                check(final.transcripts.all { it.status == SpeechTranscriptStatus.COMPLETE })
                val original = final.transcripts.joinToString(" ") { it.original }
                check(Regex("dinosaurs",RegexOption.IGNORE_CASE).findAll(original).count() == 1)
                check(original.contains("can fly", ignoreCase = true))
            }
        } finally { owner.closeAndJoin().getOrThrow(); store.close() }
    }

    @Test fun switchModesWithOneRetainedModel() = runBlocking<Unit> {
        val store = SpeechModelStore(context, SherpaSpeechModelCatalog.fromAssets(context))
        val lifetime = TinyAsr.ModelLifetime(store)
        val segment = SpeechSegment.fromPcm(pcm("en-2"))
        var baseline: String? = null
        suspend fun run(listening: Boolean, retain: Boolean): Long {
            val engine = TinyAsr.createEngine(context, store, pair, listening, if (retain) lifetime else null)
            try {
                val start = android.os.SystemClock.elapsedRealtime()
                engine.prepare()
                val elapsed = android.os.SystemClock.elapsedRealtime() - start
                val result = engine.recognize(segment)
                check(result.direction == pair && "not take the bus" in result.text)
                if (baseline == null) baseline = result.text
                check(baseline == result.text)
                return elapsed
            } finally { engine.closeAndJoin() }
        }
        try {
            lifetime.enterForeground()
            run(false, true)
            File(context.filesDir, "switch-model.tsv").bufferedWriter().use { out ->
                repeat(8) { i ->
                    val listening = i % 2 == 0
                    val retainedFirst = i % 4 < 2
                    val first = run(listening, retainedFirst)
                    val second = run(listening, !retainedFirst)
                    out.appendLine("$listening\t${if (retainedFirst) second else first}\t${if (retainedFirst) first else second}")
                }
            }
            lifetime.trim()
            run(true, true)
            lifetime.close()
            run(false, true)
        } finally { lifetime.close(); store.close() }
    }

    @Test fun reuseAndRebuild() = runBlocking {
        val store = SpeechModelStore(context, SherpaSpeechModelCatalog.fromAssets(context))
        val cache = File(context.cacheDir,"tinyasr-v1")
        suspend fun prepare(): Long {
            val engine = TinyAsr.createEngine(context,store,pair,false)
            try {
                val start = android.os.SystemClock.elapsedRealtime()
                engine.prepare()
                val elapsed = android.os.SystemClock.elapsedRealtime()-start
                val result = engine.recognize(SpeechSegment.fromPcm(pcm("en-2")))
                check(result.direction == pair && "not take the bus" in result.text)
                return elapsed
            } finally { engine.closeAndJoin() }
        }
        try {
            val rows = mutableListOf<String>()
            repeat(4) {
                cache.listFiles()?.filter { it.isFile }?.forEach { check(it.delete()) }
                val cold = prepare()
                val model = cache.listFiles()!!.maxBy { it.length() }
                val stamp = model.lastModified()
                val warm = prepare()
                check(stamp == model.lastModified())
                rows.add("$cold\t$warm")
            }
            File(context.filesDir,"cache.tsv").writeText(rows.joinToString("\n"))
            val model = cache.listFiles()!!.maxBy { it.length() }
            java.io.RandomAccessFile(model,"rw").use { it.writeInt(0) }
            prepare()
            check(cache.listFiles()!!.none { it.name.endsWith(".part") })
        } finally { store.close() }
    }
}
