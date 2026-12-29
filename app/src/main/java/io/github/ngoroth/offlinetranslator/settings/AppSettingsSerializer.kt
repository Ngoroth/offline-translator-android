package io.github.ngoroth.offlinetranslator.settings

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import io.github.ngoroth.offlinetranslator.core.AppSettings
import io.github.ngoroth.offlinetranslator.core.LanguageId
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.SpeechOutputBackend
import io.github.ngoroth.offlinetranslator.core.SpeechRecognitionBackend
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

class AppSettingsSerializer : Serializer<AppSettings> {
    override val defaultValue: AppSettings = AppSettings()

    override suspend fun readFrom(input: InputStream): AppSettings {
        val raw = input.use { stream ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                if (bytes.size() + count > MAX_BYTES) throw CorruptionException("Settings document exceeds limit")
                bytes.write(buffer, 0, count)
            }
            bytes.toByteArray()
        }
        try {
            val root = JSONObject(raw.toString(Charsets.UTF_8))
            require(integer(root, "schemaVersion") == 7) { "Unsupported settings schema" }
            require(root.keys().asSequence().all { it in FIELDS }) { "Unknown settings field" }
            val backendId = identifier(root, "speechOutputBackend")
            val backend = SpeechOutputBackend.entries.firstOrNull { it.persistedId == backendId }
                ?: throw IllegalArgumentException("Unknown speech output backend")
            val recognitionId = identifier(root, "speechRecognitionBackend")
            // Schema 7 also shipped with Whisper and Android recognition. Validate the
            // old fields, but never activate a saved service or discard unrelated settings.
            require(recognitionId == SpeechRecognitionBackend.TINY_ASR.persistedId ||
                recognitionId == "whisper" || recognitionId == SpeechRecognitionBackend.SYSTEM_OFFLINE.persistedId) {
                "Unknown speech recognition backend"
            }
            val service = root.get("speechRecognitionService")
            require(service === JSONObject.NULL || service is String && validRecognitionService(service)) {
                "Invalid recognition service component"
            }
            return AppSettings(
                languagePair = languagePair(root, "languagePair"),
                listeningLanguagePair = if (root.has("listeningLanguagePair")) languagePair(root, "listeningLanguagePair") else null,
                speechOutputBackend = backend,
                speechOutputEnabled = if (root.has("speechOutputEnabled")) {
                    root.get("speechOutputEnabled").let { require(it is Boolean); it }
                } else true,
                translationEngineId = identifier(root, "translationEngineId"),
                translationSetupComplete = root.get("translationSetupComplete").let { require(it is Boolean); it },
                vadModelId = identifier(root, "vadModelId"),
                vadMinSilenceMs = integer(root, "vadMinSilenceMs"),
                ttsSpeedPercent = integer(root, "ttsSpeedPercent"),
            )
        } catch (invalid: JSONException) {
            throw CorruptionException("Malformed settings document", invalid)
        } catch (invalid: IllegalArgumentException) {
            throw CorruptionException("Invalid settings document", invalid)
        }
    }

    override suspend fun writeTo(t: AppSettings, output: OutputStream) {
        require(t.speechRecognitionBackend == SpeechRecognitionBackend.TINY_ASR && t.speechRecognitionService == null)
        val root = JSONObject()
            .put("schemaVersion", 7)
            .put("languagePair", JSONObject().put("source", t.languagePair.source.value).put("target", t.languagePair.target.value))
            .put("speechOutputBackend", t.speechOutputBackend.persistedId)
            .put("speechOutputEnabled", t.speechOutputEnabled)
            .put("speechRecognitionBackend", t.speechRecognitionBackend.persistedId)
            .put("speechRecognitionService", JSONObject.NULL)
            .put("translationEngineId", t.translationEngineId)
            .put("translationSetupComplete", t.translationSetupComplete)
            .put("vadModelId", t.vadModelId)
            .put("vadMinSilenceMs", t.vadMinSilenceMs)
            .put("ttsSpeedPercent", t.ttsSpeedPercent)
        t.listeningLanguagePair?.let {
            root.put("listeningLanguagePair", JSONObject().put("source", it.source.value).put("target", it.target.value))
        }
        val bytes = root.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES)
        output.write(bytes)
    }

    private fun languagePair(root: JSONObject, key: String): LanguagePair {
        val pair = root.getJSONObject(key)
        require(pair.keys().asSequence().all { it == "source" || it == "target" }) {
            "Unknown language pair field"
        }
        return LanguagePair(LanguageId(string(pair, "source")), LanguageId(string(pair, "target")))
    }

    private fun validRecognitionService(value: String): Boolean =
        value.length <= 512 && COMPONENT.matches(value)

    private fun identifier(root: JSONObject, key: String): String = string(root, key).also { require(ID.matches(it)) }
    private fun string(root: JSONObject, key: String): String = root.get(key).let { require(it is String); it }
    private fun integer(root: JSONObject, key: String): Int {
        val value = root.get(key)
        require(value is Number && (value is Byte || value is Short || value is Int || value is Long))
        val long = value.toLong()
        require(long in Int.MIN_VALUE..Int.MAX_VALUE)
        return long.toInt()
    }

    companion object {
        const val MAX_BYTES = 64 * 1024
        private val FIELDS = setOf(
            "schemaVersion", "languagePair", "speechOutputBackend", "speechOutputEnabled", "speechRecognitionBackend",
            "speechRecognitionService", "translationEngineId", "translationSetupComplete",
            "vadModelId", "vadMinSilenceMs", "ttsSpeedPercent", "listeningLanguagePair",
        )
        private val COMPONENT = Regex("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*/\\.?[A-Za-z_\\$][A-Za-z0-9_\\$]*(?:\\.[A-Za-z_\\$][A-Za-z0-9_\\$]*)*")
        private val ID = Regex("[a-z0-9][a-z0-9._-]{0,127}")
    }
}
