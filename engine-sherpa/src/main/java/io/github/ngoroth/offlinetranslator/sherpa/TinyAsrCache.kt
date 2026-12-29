package io.github.ngoroth.offlinetranslator.sherpa

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.PreparationFailure
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelDownloader
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Private, evictable data only. The signed APK or verified package remains the source of truth. */
internal object TinyAsrCache {
    private const val RESERVE = 32L * 1024 * 1024
    private data class Pin(val bytes: Long, val digest: String)
    private val pins = mapOf(
        "tinyasr-en-es-it-pt" to Pin(36923569L, "93d31b5893148bc52012611ad0075fd84d1b51eee5b32bac8fca39fa1c8afdf3"),
        "en-ru-uk" to Pin(38257705L, "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"),
        "tinyasr-fr-de" to Pin(37013290L, "18d414e8063fc51930fde88790432d1072043f8a23962c494371471d3cdbb4dc"),
        "tinyasr-hi-mr-ur" to Pin(42916681L, "8b936c34c4aa1857425c016e5e304db87419129d3509835fd539ade5ddd4a133"),
        "tinyasr-id-ms" to Pin(37020915L, "6cf71c6dff66da4e56b82cba4aa1b2042674cd3da3ba599e84e9fdf9b3533b3b"),
        "tinyasr-ja" to Pin(43302166L, "a26b9d0a81371d26fd8bb53feff6488051496d9843da86a74f5838dc560b6da8"),
        "tinyasr-ko" to Pin(42241406L, "e35c44fd5da9f41daed7a7a2f18ef5cf3c00946a828de698258a28dce367dc4b"),
        "tinyasr-nl-sv-no-da-is-af" to Pin(42774575L, "e1e95c3cee91f2c3f812ef772588260b91312858924b791976af831baa1604be"),
        "tinyasr-pl-cs-sk" to Pin(39697123L, "85fe86f3c4dd21c290d8e564def1b3c0b45c92590a39f17baf3205d16189ca84"),
        "silero_vad" to Pin(2204103L, "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"),
        "tinyasr-th-lo" to Pin(41183271L, "2d80ed75a6ac3e7e7bf7a584f8ec3c879e82f100e5d0a5559147623e1764a42e"),
        "tinyasr-tr-az" to Pin(37020527L, "7026d94521e77c9a85daa14a24a5b255cb27fce9455de2bb4d1c92a3ff2cd3e6"),
        "tinyasr-vi" to Pin(41179177L, "6c4f2ad58ad6444bae8c636c98d0ed6ef8305f266bac5769d948dcb366ade31f"),
        "tinyasr-zh" to Pin(49852403L, "77e634e6b16298862169df056b9f279dc9d4fd13f982eccc4f690c86a35e1bdd"),
    )

    private fun directory(context: Context) = File(context.cacheDir.canonicalFile, "tinyasr-v1").also {
        check(it.isDirectory || it.mkdirs()) { "Missing model cache" }
        check(it.canonicalFile == it.absoluteFile) { "Unsafe recognition cache directory" }
    }

    internal fun checkSpace(available: Long, needed: Long) {
        if (needed > 0 && available < needed + RESERVE) throw PreparationFailure.SpeechStorage()
    }

    // At most two language models and the detector persist. Drop obsolete entries before checking space.
    @Synchronized fun reserve(context: Context, ids: Set<String>) {
        val directory = directory(context)
        val selected = (ids + "silero_vad").map(pins::getValue)
        val retained = selected.map { it.digest }.toSet()
        directory.listFiles()?.filter { it.name !in retained }?.forEach { it.delete() }
        checkSpace(directory.usableSpace, selected.sumOf { if (File(directory, it.digest).length() == it.bytes) 0L else it.bytes })
    }

    @Synchronized fun file(context: Context, id: String, compressed: () -> InputStream): File {
        val directory = directory(context)
        val pin = pins.getValue(id)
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
