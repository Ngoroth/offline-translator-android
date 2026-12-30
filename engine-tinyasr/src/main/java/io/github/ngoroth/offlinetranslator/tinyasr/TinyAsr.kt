package io.github.ngoroth.offlinetranslator.tinyasr

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.SpeechModelStatus
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.core.LanguageId
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.speechmodels.*
import org.json.JSONArray
import io.github.ngoroth.offlinetranslator.core.PreparationFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.zip.GZIPInputStream

/** English and Russian ship in the signed app. All other packages use the normal verified installer. */
object TinyAsr {
    private const val BUNDLED = "en-ru-uk"

    val bundledLanguages = setOf(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)

    private fun packageId(catalog: SpeechModelCatalog, language: LanguageId): String = when (language) {
        in bundledLanguages -> BUNDLED
        else -> catalog.models.single { it.adapter is TinyAsrModel && language in it.languages }.id
    }

    fun supports(catalog: SpeechModelCatalog, language: LanguageId): Boolean =
        language in bundledLanguages || catalog.models.any {
            it.adapter is TinyAsrModel && language in it.languages
        }

    fun modelIds(catalog: SpeechModelCatalog, languages: Collection<LanguageId>): Set<String> =
        languages.mapTo(linkedSetOf()) { packageId(catalog, it) } - BUNDLED

    suspend fun installedModels(store: SpeechModelStore): List<SpeechModelStatus> =
        store.catalog.models.mapNotNull { model ->
            val adapter = model.adapter as? TinyAsrModel ?: return@mapNotNull null
            val id = adapter.model.packageId
            if (!store.availability(setOf(id))) return@mapNotNull null
            store.packages.value.single { it.id == id }.copy(id = model.id, languages = model.languages,
                sizeBytes = store.packageInfo(id).files.sumOf { it.bytes })
        }

    suspend fun removeModel(context: Context, store: SpeechModelStore, id: String) = withContext(Dispatchers.IO) {
        val adapter = store.catalog.model(id).adapter as TinyAsrModel
        TinyAsrCache.remove(context, adapter)
        store.removeRecognitionModel(id)
    }

    /** A single idle immutable model. No TinyLID, draft, audio or transcript survives a handoff.
     * Active sessions exclusively own their handles until serialized teardown. */
    class ModelLifetime(private val store: SpeechModelStore) : AutoCloseable {
        private var generation = 0L
        private var idle = 0L
        private var modelId: String? = null
        private var foreground = false

        @Synchronized fun enterForeground() { foreground = true }
        @Synchronized fun trim() {
            generation++
            if (idle != 0L) TinyAsrNative.release(idle, 0L)
            idle = 0L
            modelId = null
        }
        @Synchronized override fun close() {
            foreground = false
            trim()
        }

        @Synchronized internal fun acquire(source: SpeechModelStore, id: String): Lease {
            require(source === store)
            if (id != modelId) trim()
            val lease = Lease(id, generation, idle)
            idle = 0L
            modelId = null
            return lease
        }

        internal inner class Lease(val id: String, val epoch: Long, val handle: Long) {
            fun recycle(model: Long) = synchronized(this@ModelLifetime) {
                if (foreground && epoch == generation && idle == 0L) {
                    modelId = id
                    idle = model
                } else TinyAsrNative.release(model, 0L)
            }
        }
    }

    fun createEngine(
        context: Context, store: SpeechModelStore, pair: LanguagePair, listening: Boolean,
        lifetime: ModelLifetime? = null,
    ): NativeConversationRecognitionEngine {
        val languages = if (listening) listOf(pair.source) else listOf(pair.source, pair.target)
        val ids = modelIds(store.catalog, languages)
        val packages = store.catalog.requiredPackages(ids)
        val selected = languages.associateBy { packageId(store.catalog, it) }
        suspend fun reserve() = withContext(Dispatchers.IO) { TinyAsrCache.reserve(context, store.catalog, selected.keys) }
        // Reuse the existing serialized session, cancellation and resource lifetime. No Whisper model is opened.
        return NativeConversationRecognitionEngine(
            pair = pair,
            ready = {
                if (packages.isNotEmpty() && !store.availability(packages)) false else {
                    reserve()
                    true
                }
            },
            installSelected = {
                for (id in ids) {
                    try {
                        store.install(store.catalog.requiredPackages(setOf(id)))
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (known: PreparationFailure) { throw known }
                    catch (failure: Exception) { throw PreparationFailure.Recognition(selected.getValue(id), failure) }
                }
                reserve()
            },
            createRecognizer = { open(context.applicationContext, store, pair, listening, lifetime) },
            listening = listening,
            padShortInputs = false,
            incrementalDrafts = listening,
        )
    }

    private suspend fun open(
        context: Context, store: SpeechModelStore, pair: LanguagePair, listening: Boolean, lifetime: ModelLifetime?,
    ): NativeConversationRecognizer {
        val source = packageId(store.catalog, pair.source)
        val target = if (listening) source else packageId(store.catalog, pair.target)
        var lid = 0L
        val lease = lifetime?.acquire(store, source)
        var first = lease?.handle ?: 0L
        var second = 0L
        try {
            if (!listening) {
                val bytes = GZIPInputStream(context.assets.open("tinyasr/tinylid.bin.data")).use { it.readNBytes(5_000_000) }
                check(bytes.size == 4_443_098)
                lid = TinyAsrNative.loadLid(bytes)
                check(lid != 0L) { "Cannot load TinyLID" }
            }
            val vad by lazy {
                TinyAsrCache.file(context, store.catalog, "silero_vad") { context.assets.open("tinyasr/silero_vad.onnx.data") }
            }
            suspend fun load(id: String): Long {
                val archive = if (id == BUNDLED) null else {
                    val adapter = store.catalog.model(id).adapter as TinyAsrModel
                    store.modelFile(adapter.model.packageId, adapter.model.path)
                }
                val file = TinyAsrCache.file(context, store.catalog, id) {
                    archive?.inputStream() ?: context.assets.open("tinyasr/$BUNDLED.tzf.data")
                }
                return TinyAsrNative.load(file.path, vad.path).also { check(it != 0L) { "Cannot load TinyASR" } }
            }
            if (first == 0L) first = load(source)
            if (source != target) second = load(target)
            return Session(pair, first, second, lid, lease)
        } catch (failure: Throwable) {
            TinyAsrNative.release(first, lid)
            TinyAsrNative.release(second, 0L)
            throw failure
        }
    }

    private class Session(
        val pair: LanguagePair, var first: Long, var second: Long, var lid: Long,
        private val lease: ModelLifetime.Lease?,
    ) : NativeConversationRecognizer, NativeListeningDraft {
        private var stream = 0L
        private var currentCut: Any? = null
        private var consumed = 0
        private val committed = mutableListOf<String>()
        private var partial = emptyList<String>()
        private var lastDraft = ""

        private fun separator(language: String) = when (language) {
            "zh", "ja", "th" -> ""
            else -> " "
        }

        private fun JSONArray.words() = List(length()) { getJSONObject(it).getString("text") }

        private fun discard() {
            if (stream != 0L) TinyAsrNative.discardDraft(stream)
            stream = 0L
            consumed = 0
            currentCut = null
            committed.clear()
            partial = emptyList()
            lastDraft = ""
        }

        override fun draft(cut: Any, samples: FloatArray): String {
            check(lid == 0L && first != 0L)
            if (currentCut !== cut || samples.size <= consumed) {
                discard()
                stream = TinyAsrNative.startDraft(first, pair.source.value)
                check(stream != 0L)
                currentCut = cut
            }
            try {
                val data = checkNotNull(TinyAsrNative.pushDraft(stream, samples, consumed))
                consumed = samples.size
                val events = JSONArray(data.decodeToString(throwOnInvalidSequence = true))
                for (i in 0 until events.length()) {
                    val event = events.getJSONObject(i)
                    when (event.getString("type")) {
                        "commit" -> {
                            committed.addAll(event.getJSONArray("words").words())
                            partial = emptyList()
                        }
                        "partial" -> partial = event.getJSONArray("open").words() + event.getJSONArray("tail").words()
                    }
                }
                val text = (committed + partial).joinToString(separator(pair.source.value)).trim()
                if (text == lastDraft) return ""
                lastDraft = text
                return text
            } catch (failure: Throwable) {
                discard()
                throw failure
            }
        }

        override suspend fun recognize(samples: FloatArray, ensureActive: suspend () -> Unit): NativeConversationRecognitionResult {
            check(first != 0L)
            discard()
            ensureActive()
            val direction = if (lid == 0L) 1 else TinyAsrNative.direction(lid, samples, "${pair.source.value},${pair.target.value}")
            if (direction == 0) return NativeConversationRecognitionResult("", pair.source.value)
            check(direction == 1 || direction == 2) { "Unsupported TinyLID result" }
            val result = decode(direction, samples, ensureActive)
            if (result.text.isNotBlank() || samples.all { it == 0f }) return result
            val alternate = 3 - direction
            if (samples.size > 2 * SpeechSegment.SAMPLE_RATE_HZ) {
                return if (lid == 0L) result else decode(alternate, samples, ensureActive)
            }
            // A short word may miss a native VAD frame. Give TinyLID's choice one
            // shifted frame before trying the other language. Never pad language ID.
            fun padded(leadMs: Int, tailMs: Int): FloatArray {
                val lead = leadMs * SpeechSegment.SAMPLE_RATE_HZ / 1000
                return FloatArray(lead + samples.size + tailMs * SpeechSegment.SAMPLE_RATE_HZ / 1000)
                    .also { samples.copyInto(it, destinationOffset = lead) }
            }
            val shifted = padded(32, 400)
            decode(direction, shifted, ensureActive).takeIf { it.text.isNotBlank() }?.let { return it }
            if (lid != 0L) {
                decode(alternate, samples, ensureActive).takeIf { it.text.isNotBlank() }?.let { return it }
                decode(alternate, shifted, ensureActive).takeIf { it.text.isNotBlank() }?.let { return it }
            }
            for (lead in intArrayOf(160, 256)) {
                val audio = padded(lead, if (lead == 160) 400 else 500)
                decode(direction, audio, ensureActive).takeIf { it.text.isNotBlank() }?.let { return it }
                if (lid != 0L) decode(alternate, audio, ensureActive).takeIf { it.text.isNotBlank() }?.let { return it }
            }
            return result
        }

        private suspend fun decode(direction: Int, samples: FloatArray, ensureActive: suspend () -> Unit): NativeConversationRecognitionResult {
            val language = if (direction == 1) pair.source.value else pair.target.value
            val model = if (direction == 2 && second != 0L) second else first
            ensureActive()
            val bytes = checkNotNull(TinyAsrNative.decode(model, samples, language)) { "TinyASR decode failed" }
            ensureActive()
            val text = buildList {
                for (row in bytes.decodeToString(throwOnInvalidSequence = true).lineSequence()) {
                    if (row.isBlank()) continue
                    val words = JSONArray(row)
                    for (i in 0 until words.length()) add(words.getJSONObject(i).getString("text"))
                }
            }.joinToString(separator(language)).trim()
            return NativeConversationRecognitionResult(text, language)
        }

        override fun close() {
            if (first == 0L) return
            discard()
            if (lease == null) TinyAsrNative.release(first, lid) else {
                TinyAsrNative.release(0L, lid)
                lease.recycle(first)
            }
            TinyAsrNative.release(second, 0L)
            first = 0L; second = 0L; lid = 0L
        }
    }
}

private object TinyAsrNative {
    init { System.loadLibrary("tinyasr") }
    external fun load(path: String, vad: String): Long
    external fun loadLid(data: ByteArray): Long
    external fun direction(lid: Long, samples: FloatArray, pair: String): Int
    external fun decode(model: Long, samples: FloatArray, language: String): ByteArray?
    external fun startDraft(model: Long, language: String): Long
    external fun pushDraft(handle: Long, samples: FloatArray, offset: Int): ByteArray?
    external fun discardDraft(handle: Long)
    external fun release(model: Long, lid: Long)
}
