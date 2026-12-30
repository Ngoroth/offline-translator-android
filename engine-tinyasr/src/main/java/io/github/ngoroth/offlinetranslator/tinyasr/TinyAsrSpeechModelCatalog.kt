package io.github.ngoroth.offlinetranslator.tinyasr

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.SpeechModelRole
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelCatalog
import io.github.ngoroth.offlinetranslator.speechmodels.TinyAsrModel
import java.io.InputStream

object TinyAsrSpeechModelCatalog {
    fun fromAssets(context: Context) = context.assets.open("tinyasr-models.json").use(::parse)

    fun parse(input: InputStream): SpeechModelCatalog = SpeechModelCatalog.parse(input, "tinyasr") { reader ->
        with(reader) {
            fields("family", "model", "decodedBytes", "decodedSha256")
            require(text("family") == "tinyAsr" && role == SpeechModelRole.ASR)
            require(sampleRateHz == 16_000 && languages.isNotEmpty())
            TinyAsrModel(ref("model"), intRange("decodedBytes", 1..134_217_728).toLong(),
                text("decodedSha256").also { require(it.matches(Regex("[a-f0-9]{64}"))) })
        }
    }
}
