package io.github.ngoroth.offlinetranslator.modelsmoke

import android.os.SystemClock
import io.github.ngoroth.offlinetranslator.testkit.*
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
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
    private val voice = run {
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = File(root, model.files.single { it.path.endsWith(".onnx") }.path).absolutePath,
                    tokens = File(root, "tokens.txt").absolutePath,
                    noiseScale = parameters.getDouble("noiseScale").toFloat(),
                    noiseScaleW = parameters.getDouble("noiseScaleW").toFloat(),
                    lengthScale = parameters.getDouble("lengthScale").toFloat(),
                ), numThreads = parameters.getInt("numThreads"), provider = "cpu", debug = false,
            ), maxNumSentences = 1, ruleFsts = "", ruleFars = "",
        )
        val speed = (parameters.getDouble("speed") * 100).toInt()
        require(speed in 75..125)
        PiperPhonemizer.initialize(EvaluationSession.context)
        val native = OfflineTts(config = config)
        try {
            EvaluationSynthesizer(native, speed / 100f)
        } catch (failure: Throwable) {
            native.release()
            throw failure
        }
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
