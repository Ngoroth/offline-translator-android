package io.github.ngoroth.offlinetranslator.modelsmoke

import android.os.SystemClock
import io.github.ngoroth.offlinetranslator.testkit.*
import io.github.ngoroth.offlinetranslator.core.LanguageId
import io.github.ngoroth.offlinetranslator.core.SpeechModelRole
import io.github.ngoroth.offlinetranslator.sherpa.SherpaSpeechModelAdapter
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelDefinition
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelRef
import io.github.ngoroth.offlinetranslator.sherpa.SherpaModelFactories
import org.json.JSONObject
import java.io.File

internal fun nowNanos() = SystemClock.elapsedRealtimeNanos()
internal fun millisSince(start: Long) = (nowNanos() - start) / 1_000_000.0

/** Fixed, test-only adapter registry. Native resources have explicit scenario owners. */
class EvaluationVoice(language: String) : AutoCloseable {
    private val model = EvaluationSession.models().let { models ->
        val selected = EvaluationSession.selected()
        if(selected.role == EvaluationModelRole.TTS && selected.language == language) selected
        else models.single { it.role == EvaluationModelRole.TTS && it.language == language && it.id ==
            if(language == "ru") "vits-piper-ru_RU-irina-medium" else "vits-piper-en_US-lessac-medium" }
    }
    private val root = File(EvaluationSession.root, "models/${model.id}")
    private val parameters = model.json.getJSONObject("parameters")
    private fun ref(path: String) = SpeechModelRef(model.id, path)
    private val definition = SpeechModelDefinition(model.id, model.id, SpeechModelRole.TTS, setOf(LanguageId(language)),
        model.json.getInt("sampleRateHz"), SherpaSpeechModelAdapter.PiperVits(
            ref(model.files.single { it.path.endsWith(".onnx") }.path), ref("tokens.txt"), ref("espeak-ng-data"),
            parameters.getDouble("noiseScale").toFloat(), parameters.getDouble("noiseScaleW").toFloat(),
            parameters.getDouble("lengthScale").toFloat(), parameters.getInt("numThreads")), model.files.map { ref(it.path) })
    private val voice = SherpaModelFactories.createPiperVoice(
        EvaluationSession.context, definition, speedPercent = (parameters.getDouble("speed") * 100).toInt(),
    ) { ref ->
        File(root, ref.path).absolutePath
    }

    fun synthesize(text: String, destination: File, warmup: Boolean = false): JSONObject {
        require(text.length in 1..4096)
        val start = nowNanos()
        val callback = EvaluationSynthesis()
        val samples = try {
            voice.synthesize(text, callback)
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            callback.verify(null, failure)
            throw failure
        }
        val compute = millisSince(start)
        callback.verify(samples.size)
        require(voice.sampleRate == 22050)
        val pcm = WaveWriter.fromFloats(samples)
        val signal = SignalMetrics.measure(pcm)
        val seconds = pcm.size / 22050.0
        WaveWriter.write(destination,pcm,22050)
        WaveReader.read(destination,22050)
        return JSONObject().put("durationSeconds",seconds).put("sampleCount",pcm.size).put("sampleRateHz",22050)
            .put("callbackSampleCount",callback.sampleCount)
            .put("rms",signal.rms).put("zeroFraction",signal.zeroFraction).put("clippingFraction",signal.clippingFraction)
            .put("computeMs",compute).put("rtf",compute / 1000 / seconds).put("sha256",Integrity.sha256(destination))
            .put("valid", seconds in .5..15.0 && EvaluationGates.signal(signal) && (warmup || compute / 1000 / seconds <= 1.0))
    }
    override fun close() = voice.close()
}
