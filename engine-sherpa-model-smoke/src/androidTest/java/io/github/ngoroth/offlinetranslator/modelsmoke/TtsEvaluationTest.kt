package io.github.ngoroth.offlinetranslator.modelsmoke

import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.testkit.*
import org.json.JSONObject
import java.io.File

/** The reverse recognizer is always the fixed production baseline, including custom voice runs. */
object TtsEvaluationTest {
    suspend fun measure(cases: List<CorpusCase>,result: JSONObject,audioDirectory: File?) {
        require(cases.size == 24)
        val store = EvaluationSession.store(useCandidate = false)
        val oracle = EvaluationSession.recognizer(store)
        try {
            EvaluationVoice(cases.first().language).use { voice ->
                val temp = File(EvaluationSession.root,"temporary-tts.wav")
                try {
                    val direction = EvaluationSession.pair(cases.first())
                    val warmup = voice.synthesize(cases.first().reference,temp,warmup=true)
                    val warmText = oracle.recognize(direction,SpeechSegment.fromPcm(AudioResampler.resample(WaveReader.read(temp,22050).samples,22050)))
                    warmup.put("reverse",warmText);result.put("warmupTts",warmup)
                    if(!warmup.getBoolean("valid") || warmText.isBlank()) result.getJSONArray("reasons").put("invalidTtsWarmup")
                    for((index,case) in cases.withIndex()) {
                        EvaluationSession.faultCheckpoint(result.getJSONArray("standalone").length())
                        val destination = audioDirectory?.let { File(it,"own-${case.id}.wav") } ?: temp
                        val row = JSONObject().put("id",case.id).put("reference",case.reference).put("language",case.language)
                            .put("requiredPhrases",org.json.JSONArray(case.phrases)).put("validOutput",false).put("stage","synthesis")
                        try {
                            val signal = voice.synthesize(case.reference,destination)
                            row.put("signal",signal).put("stage","reverse")
                            val reverse = oracle.recognize(direction,SpeechSegment.fromPcm(AudioResampler.resample(WaveReader.read(destination,22050).samples,22050)))
                            row.put("reverse",reverse).put("missingPhrases",org.json.JSONArray(SemanticChecks.missing(reverse,case.phrases)))
                                .put("validOutput",signal.getBoolean("valid") && reverse.isNotBlank()).put("stage","scored")
                            if(audioDirectory == null && index < 2) retainSample(temp,"own-${case.id}.wav")
                        } catch(failure: Exception) {
                            if (failure is EvaluationSynthesisFailure) row.put("synthesisFailure", failure.reason)
                            row.put("notMeasured",failure.toString())
                        }
                        if(audioDirectory != null) row.recordAudio(destination)
                        result.getJSONArray("standalone").put(row)
                        if(!row.getBoolean("validOutput")) result.getJSONArray("reasons").put("TTS/output/${case.id}")
                        EvaluationSession.writeResult(result)
                    }
                    result.put("ttsScore",ModelEvaluationTest.score(cases,result.getJSONArray("standalone"),"reverse",cases.first().language,.30,.15,result.getJSONArray("reasons")))
                } finally { temp.delete() }
            }
        } finally { oracle.closeAndJoin();store.close() }
    }
    fun retainSample(file: File,name: String) {
        require(Integrity.safePath(name) && '/' !in name)
        val directory = File(EvaluationSession.root,"samples");directory.mkdirs()
        require((directory.listFiles()?.sumOf(File::length) ?: 0) + file.length() <= 32L*1024*1024)
        file.copyTo(File(directory,name),overwrite = true)
    }
}

internal fun JSONObject.recordAudio(file: File) {
    put("audio",if(file.isFile) file.name else JSONObject.NULL)
    put("audioBytes",if(file.isFile) file.length() else JSONObject.NULL)
}
