package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsr
import io.github.ngoroth.offlinetranslator.speech.SystemConversationSpeechOutput
import android.net.ConnectivityManager
import android.os.SystemClock.elapsedRealtime
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.conversation.ConversationProofFixtures
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationEngine
import io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationPreparation
import io.github.ngoroth.offlinetranslator.sherpa.*
import io.github.ngoroth.offlinetranslator.speechmodels.SelectedSpeechResources
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import io.github.ngoroth.offlinetranslator.tencent.TencentArtifactPreparation
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Device-only. No live microphone, transcript logging or automatic model downloads. */
class TinyAsrQualificationTest {
    private val device = InstrumentationRegistry.getInstrumentation()
    private val context = device.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val pair = AppSettings().languagePair

    private fun offline() = check(context.getSystemService(ConnectivityManager::class.java)!!.activeNetwork == null)

    @Test fun prepareMozilla() = runBlocking<Unit> {
        assumeTrue(arguments.getString("prepareTinyMozilla") == "true")
        val selected = arguments.getString("prepareMozillaSource")?.let {
            LanguagePair(LanguageId(it), LanguageCatalog.ENGLISH)
        } ?: pair
        val engine = MozillaTranslationEngine(setOf(selected, selected.reverse()), MozillaTranslationPreparation(context))
        try { check(engine.prepare() == ModelAvailability.READY) } finally { engine.closeAndJoin() }
    }

    @Test fun mozillaRecoversAfterRejectedDraft() = runBlocking<Unit> {
        assumeTrue(arguments.getString("tinyPlayback") == "mozilla")
        offline()
        val direction = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)
        val engine = MozillaTranslationEngine(setOf(direction), MozillaTranslationPreparation(context))
        try {
            check(engine.prepareLocal() == ModelAvailability.READY)
            val rejection = runCatching { engine.translate(direction, "Ёж. ".repeat(800)) }.exceptionOrNull()
            check(rejection is TranslationFailure.TokenLimit || rejection is TranslationFailure.OutputLimit)
            check(engine.preparation.value.phase == TranslationPreparationPhase.READY)
            check(engine.translate(direction, "Доброе утро.").isNotBlank())
        } finally { engine.closeAndJoin() }
    }

    @Test fun offlinePlayback() = runBlocking<Unit> {
        val provider = arguments.getString("tinyPlayback")
        assumeTrue(provider in setOf("tencent", "mozilla"))
        offline()
        val config = AppSettings(translationEngineId = requireNotNull(provider)).conversationConfig()
        val store = SpeechModelStore(context, speechModelCatalog(context))
        val models = SelectedSpeechResources.forConversation(store, config, TinyAsr.modelIds(store.catalog, config.languages), TinyAsr.bundledLanguages)
        val engine = TinyAsr.createEngine(context, store, pair, listening = false)
        val output = SystemConversationSpeechOutput(context, config)
        val translation: TranslationEngine = if (provider == "tencent")
            TencentTranslationEngine(config.pairs, TencentArtifactPreparation(context))
        else MozillaTranslationEngine(config.pairs, MozillaTranslationPreparation(context))
        try {
            models.install()
            check(translation.prepareLocal() == ModelAvailability.READY)
            output.prepare()
            engine.prepare()
            for (direction in config.pairs) {
                val temp = File.createTempFile("speech-", ".wav", context.cacheDir)
                val pcm = try {
                    device.context.assets.open("${direction.source.value}-2.wav").use { input ->
                        temp.outputStream().use { input.copyTo(it) }
                    }
                    ConversationProofFixtures.readPcm(temp)
                } finally { temp.delete() }
                val started = elapsedRealtime()
                val result = engine.recognize(SpeechSegment.fromPcm(pcm))
                check(result.direction == direction)
                val english = direction.source.value == "en"
                check(result.text.contains(if (english) "will not take the bus" else "не буду ехать на автобусе", true))
                val text = translation.translate(direction, result.text).lowercase()
                check(if (english) "не " in text && "автобус" in text else ("not " in text || "n't " in text) && "bus" in text)
                var playback = 0L
                output.speak(direction.target, text) { playback = elapsedRealtime() - started }
                check(playback > 0)
                android.util.Log.i("TinyPlayback", "$provider ${direction.source.value}: ${playback}ms to playback callback")
            }
        } finally {
            output.closeAndJoin()
            engine.closeAndJoin()
            translation.closeAndJoin()
            models.close()
            store.close()
        }
    }

    /** Local synthetic fixtures only. No voice input or generated text is logged. */
    @Test fun shortConversationUtterances() = runBlocking<Unit> {
        assumeTrue(arguments.getString("shortTinyFixtures") == "true")
        offline()
        val input = File(context.filesDir, "short-qa")
        val store = SpeechModelStore(context, speechModelCatalog(context))
        val engine = TinyAsr.createEngine(context, store, pair, listening = false)
        try {
            engine.prepare()
            val cases = File(input, "samples.tsv").readLines()
            ShortConversationQuality.verifyManifest(cases)
            val results = mutableMapOf<String, String>()
            File(context.filesDir, "short-results.tsv").bufferedWriter().use { report ->
                for (line in cases) {
                    val (id, hash, language, expected) = line.split('\t')
                    require(id.matches(Regex("[a-zA-Z0-9-]{1,32}")))
                    val file = File(input, "$id.raw")
                    check(file.length() in 2..320_000 && file.length() % 2 == 0L)
                    val bytes = file.readBytes()
                    check(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                        .joinToString("") { "%02x".format(it) } == hash)
                    val pcm = ShortArray(bytes.size / 2)
                    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                    val result = try {
                        engine.recognize(SpeechSegment.fromPcm(pcm))
                    } catch (empty: IllegalStateException) {
                        if (empty.message != "Speech recognition returned no text") throw empty
                        null
                    }
                    val status = when {
                        result == null -> "empty"
                        result.direction.source.value != language -> "direction"
                        else -> ShortConversationQuality.compare(expected, result.text)
                    }
                    report.appendLine("$id\t$status")
                    results[id] = status
                }
            }
            ShortConversationQuality.verify(results)
        } finally { engine.closeAndJoin(); store.close() }
    }

    /** Network disabled. Checks native initialization and nonempty translations, not linguistic accuracy. */
    @Test fun installedLanguageRoutes() = runBlocking<Unit> {
        val provider = arguments.getString("checkRoutes")
        assumeTrue(provider in setOf("mozilla", "tencent", "recognition"))
        offline()
        val codes = requireNotNull(arguments.getString("routeCodes")).split(':').map { LanguageId(it) }.toSet()
        require(codes.isNotEmpty() && LanguageCatalog.ENGLISH !in codes)
        val store = SpeechModelStore(context, speechModelCatalog(context))
        val failures = mutableListOf<String>()
        val preparation = MozillaTranslationPreparation(context)
        val artifacts = TencentArtifactPreparation(context)
        try {
            File(context.filesDir, "routes-$provider.tsv").bufferedWriter().use { report ->
                for (id in codes) {
                    val pair = LanguagePair(id, LanguageCatalog.ENGLISH)
                    val routes = setOf(pair, pair.reverse())
                    val status = try {
                        if (provider == "recognition") {
                            // Exercise the decoder language tag with a fixed input, not a transcription score.
                            val engine = TinyAsr.createEngine(context, store, pair, listening = true)
                            try {
                                if (engine.readiness() != SpeechRecognitionReadiness.READY) engine.install()
                                engine.prepare()
                                val pcm = ShortArray(16_000)
                                engine.recognizeListeningDraft(ListeningDraftSnapshot.fromPcm(1L, pcm.size.toLong(), pcm, 0, pcm.size))
                            } finally { engine.closeAndJoin() }
                        } else {
                            val engine: TranslationEngine = if (provider == "mozilla") MozillaTranslationEngine(routes, preparation)
                                else TencentTranslationEngine(routes, artifacts)
                            try {
                                check(engine.prepare() == ModelAvailability.READY)
                                for (direction in routes) {
                                    val text = requireNotNull(LanguageCatalog.find(direction.source)).warmUpText
                                    check(engine.translate(direction, text).isNotBlank())
                                }
                            } finally { engine.closeAndJoin() }
                        }
                        "ok"
                    } catch (error: Exception) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        failures += id.value
                        android.util.Log.e("LanguageRoutes", "$provider $id", error)
                        error.javaClass.simpleName
                    }
                    report.appendLine("${id.value}\t$status")
                    report.flush()
                }
            }
            check(failures.isEmpty()) { "$provider: $failures" }
        } finally { store.close() }
    }

    @Test fun conversationPairs() = runBlocking<Unit> {
        assumeTrue(arguments.getString("tinyFixtures") == "true")
        offline()
        val store = SpeechModelStore(context, speechModelCatalog(context))
        val languages = LanguageCatalog.entries.map { it.id }
        val errors = mutableListOf<String>()
        var checked = 0
        try {
            File(context.filesDir, "directions.tsv").bufferedWriter().use { log ->
                for ((index, source) in languages.withIndex()) for (target in languages.drop(index + 1)) {
                    val selected = LanguagePair(source, target)
                    val recognition = TinyAsr.createEngine(context, store, selected, listening = false)
                    try {
                        if (recognition.readiness() != SpeechRecognitionReadiness.READY) recognition.install()
                        recognition.prepare()
                        for (direction in listOf(selected, selected.reverse())) {
                            val id = direction.source.value
                            val bytes = File(context.filesDir, "qa/${id}_1.raw").readBytes()
                            val pcm = ShortArray(bytes.size / 2)
                            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                            val result = recognition.recognize(SpeechSegment.fromPcm(pcm))
                            checked++
                            if (result.direction != direction || result.text.isBlank()) errors += "$id-${direction.target.value}"
                            log.appendLine("$id\t${direction.target.value}\t${result.direction.source.value}\t${result.text.length}")
                        }
                        log.flush()
                    } finally { recognition.closeAndJoin() }
                }
            }
            check(checked == languages.size * (languages.size - 1))
            check(errors.isEmpty()) { "Unexpected directions: $errors" }
        } finally { store.close() }
    }
}
