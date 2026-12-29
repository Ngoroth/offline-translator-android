package io.github.ngoroth.offlinetranslator.runtime

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.sherpa.*
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import io.github.ngoroth.offlinetranslator.speechmodels.SelectedSpeechResources

class TinyAsrDownloadTest {
    @Test fun prepareConversationSpeechCapture() = runBlocking<Unit> {
        val device = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("checkDownload") == "online")
        val context = object : ContextWrapper(device.targetContext) {
            override fun getNoBackupFilesDir() = File(baseContext.noBackupFilesDir, "test-capture").apply { mkdirs() }
        }
        val config = AppSettings().conversationConfig()
        val store = SpeechModelStore(context, SherpaSpeechModelCatalog.fromAssets(context))
        val models = SelectedSpeechResources.forConversation(store, config, TinyAsr.modelIds(store.catalog, config.languages), TinyAsr.bundledLanguages)
        val engine = TinyAsr.createEngine(context, store, AppSettings().languagePair, listening = false)
        try {
            models.install(speechOutputRequired = false)
            engine.install()
            check(models.isConversationReady(speechOutputRequired = false))
            check(engine.readiness() == SpeechRecognitionReadiness.READY)
            engine.prepare()
        } finally {
            engine.closeAndJoin()
            models.close()
            store.close()
            context.noBackupFilesDir.deleteRecursively()
        }
    }

    @Test fun prepareMissingFrench() = runBlocking {
        val params = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(params.getString("checkDownload") in listOf("online", "offline"))
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir() = File(base.noBackupFilesDir, "test-french-${params.getString("checkDownload")}").apply { mkdirs() }
        }
        val store = SpeechModelStore(context, SherpaSpeechModelCatalog.fromAssets(context))
        val pair = LanguagePair(LanguageId("ru"),LanguageId("fr"))
        val engine = TinyAsr.createEngine(context,store,pair,false)
        try {
            check(engine.readiness() == SpeechRecognitionReadiness.MISSING_LOCAL_MODEL)
            if (params.getString("checkDownload") == "offline") {
                val failure = runCatching { engine.install() }.exceptionOrNull()
                check(failure is PreparationFailure.WifiRequired)
                check(engine.readiness() == SpeechRecognitionReadiness.MISSING_LOCAL_MODEL)
            } else {
                engine.install()
                check(engine.readiness() == SpeechRecognitionReadiness.READY)
                engine.prepare()
            }
        } finally {
            engine.closeAndJoin(); store.close()
            context.noBackupFilesDir.deleteRecursively()
        }
    }
}
