package io.github.ngoroth.offlinetranslator.tinyasr

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.PreparationFailure
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelDownloader
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelCatalog
import io.github.ngoroth.offlinetranslator.speechmodels.TinyAsrModel
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Private, evictable data only. The signed APK or verified package remains the source of truth. */
internal object TinyAsrCache {
    private const val RESERVE = 32L * 1024 * 1024
    private data class Pin(val bytes: Long, val digest: String)
    private val bundled = mapOf(
        "en-ru-uk" to Pin(38257705L, "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"),
        "silero_vad" to Pin(2204103L, "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"),
    )

    private fun pin(catalog: SpeechModelCatalog, id: String): Pin {
        bundled[id]?.let { return it }
        val model = catalog.model(id).adapter as TinyAsrModel
        return Pin(model.decodedBytes, model.decodedSha256)
    }

    private fun directory(context: Context) = File(context.cacheDir.canonicalFile, "tinyasr-v1").also {
        check(it.isDirectory || it.mkdirs()) { "Missing model cache" }
        check(it.canonicalFile == it.absoluteFile) { "Unsafe recognition cache directory" }
    }

    internal fun checkSpace(available: Long, needed: Long) {
        if (needed > 0 && available < needed + RESERVE) throw PreparationFailure.SpeechStorage()
    }

    // At most two language models and the detector persist. Drop obsolete entries before checking space.
    @Synchronized fun reserve(context: Context, catalog: SpeechModelCatalog, ids: Set<String>) {
        val directory = directory(context)
        val selected = (ids + "silero_vad").map { pin(catalog, it) }
        val retained = selected.map { it.digest }.toSet()
        directory.listFiles()?.filter { it.name !in retained }?.forEach { it.delete() }
        checkSpace(directory.usableSpace, selected.sumOf { if (File(directory, it.digest).length() == it.bytes) 0L else it.bytes })
    }

    @Synchronized fun size(context: Context, model: TinyAsrModel): Long {
        val file = File(directory(context), model.decodedSha256)
        return if (file.isFile && file.canonicalFile == file.absoluteFile) file.length() else 0L
    }

    @Synchronized fun remove(context: Context, model: TinyAsrModel) {
        val file = File(directory(context), model.decodedSha256)
        if (file.exists()) check(file.canonicalFile == file.absoluteFile && file.isFile && file.delete())
    }

    @Synchronized fun file(context: Context, catalog: SpeechModelCatalog, id: String, compressed: () -> InputStream): File {
        val directory = directory(context)
        val pin = pin(catalog, id)
        val file = File(directory, pin.digest)
        if (file.isFile && file.canonicalFile == file.absoluteFile && file.length() == pin.bytes &&
            SpeechModelDownloader.sha256(file) == pin.digest) return file
        if (file.exists()) check(file.delete())
        checkSpace(directory.usableSpace, pin.bytes)
        val tmp = File.createTempFile("model-", ".part", directory)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            var remaining = pin.bytes
            compressed().use { input ->
                GZIPInputStream(input, 65536).use { stream ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            remaining -= count
                            check(remaining >= 0) { "Model exceeds size limit" }
                            hash.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            check(remaining == 0L && hash.digest().joinToString("") { "%02x".format(it) } == pin.digest)
            check(tmp.renameTo(file))
            return file
        } finally { tmp.delete() }
    }
}
