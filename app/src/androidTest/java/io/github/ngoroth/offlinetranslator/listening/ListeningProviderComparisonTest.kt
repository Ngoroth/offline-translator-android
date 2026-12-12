package io.github.ngoroth.offlinetranslator.listening

import android.net.ConnectivityManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.ModelAvailability
import io.github.ngoroth.offlinetranslator.core.TranslationEngine
import io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationEngine
import io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationPreparation
import io.github.ngoroth.offlinetranslator.tencent.TencentArtifactPreparation
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class ListeningProviderComparisonTest {
    @Test fun compareIdenticalEnglishText() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("runListeningProviderComparison") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val network = context.getSystemService(ConnectivityManager::class.java)
        check(network.activeNetwork == null && network.allNetworks.isEmpty()) { "Use an offline emulator" }
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val cases = linkedMapOf(
            "east-door" to "Leave by the eastern door beside the big notice board.",
            "west-door" to "Leave by the western door next to the large photograph, wait 50 seconds.",
            "lower-hall" to "Walk down to the lower hall.",
            "green-kiosk" to "Turn right at the green kiosk and take the paved passage.",
            "demo-115" to "The demonstration starts at quarter past one.",
            "demo-230" to "The visitors arrive, since the demonstration starts at half past two.",
            "pond" to "Follow the path to the right of the pond as it bends past the green bench.",
            "spare-key" to "Collect 14 keys in envelopes from the attendant, but do not hand out the spare key.",
        )
        val directory = File(context.filesDir, "listening-proof").apply { mkdirs() }
        File(directory, "provider-comparison.jsonl").bufferedWriter(Charsets.UTF_8).use { result ->
            val providers: List<Pair<String, () -> TranslationEngine>> = listOf(
                "mozilla" to { MozillaTranslationEngine(setOf(pair), MozillaTranslationPreparation(context)) },
                "tencent" to { TencentTranslationEngine(setOf(pair), TencentArtifactPreparation(context)) },
            )
            for ((provider, open) in providers) {
                val engine = open()
                try {
                    // The host stages verified Mozilla objects; preparation generates only local configs.
                    val availability = if (provider == "mozilla") engine.prepare() else engine.prepareLocal()
                    check(availability == ModelAvailability.READY) { "$provider: ${engine.preparation.value}" }
                    val model = engine.artifactUpdate?.state?.value?.activeProvider?.sdkVersion
                    if (provider == "tencent") check(model?.contains("Hy-MT3-1.8B Q4_K_M 4c4370b3") == true) { "Unexpected model: $model" }
                    for ((id, text) in mapOf("warmup" to "Welcome to the museum.") + cases) {
                        val start = SystemClock.elapsedRealtimeNanos()
                        val translated = engine.translate(pair, text)
                        val elapsed = SystemClock.elapsedRealtimeNanos() - start
                        check(translated.isNotBlank()) { "$provider returned no text for $id" }
                        result.appendLine(JSONObject().put("provider", provider).put("model", model ?: JSONObject.NULL)
                            .put("id", id).put("input", text).put("output", translated).put("elapsedNs", elapsed).toString())
                        result.flush()
                    }
                } finally { engine.closeAndJoin() }
            }
        }
        check(network.activeNetwork == null && network.allNetworks.isEmpty()) { "Network became available during the comparison" }
    }
}
