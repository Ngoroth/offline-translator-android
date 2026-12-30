package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsr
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
    @Test fun removeSharedPackageOffline() = runBlocking<Unit> {
        val params = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(params.getString("tinyFixtures") == "true")
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir() = File(base.noBackupFilesDir, "test-remove").apply { mkdirs() }
            override fun getCacheDir() = File(noBackupFilesDir, "cache").apply { mkdirs() }
        }
        val catalog = speechModelCatalog(base)
        val source = SpeechModelStore(base, catalog)
        val store = SpeechModelStore(context, catalog)
        try {
            val french = LanguageId("fr")
            val german = LanguageId("de")
            val id = TinyAsr.modelIds(catalog, listOf(french, german)).single()
            val pkg = catalog.packageInfo(catalog.requiredPackages(setOf(id)).single())
            val archive = source.modelFile(pkg.id, pkg.files.single().path)
            val stage = File(context.noBackupFilesDir, "speech-models/staging/${pkg.id}").apply { mkdirs() }
            archive.copyTo(File(stage, "archive.complete"), overwrite = true)
            store.install(setOf(pkg.id))
            check(TinyAsr.installedModels(context, store).single().languages == setOf(french, german))
            val file = store.modelFile(pkg.id, pkg.files.single().path)
            val directory = requireNotNull(file.parentFile)
            val foreign = File(directory, "unknown.txt").apply { writeText("preserve") }
            file.writeText("damaged")
            check(runCatching { store.install(setOf(pkg.id)) }.isFailure)
            check(runCatching { TinyAsr.removeModel(context, store, id) }.isFailure)
            check(foreign.readText() == "preserve" && foreign.delete())
            check(TinyAsr.installedModels(context, store).single().state == SpeechModelInstallState.ERROR)
            check(runCatching { store.install(setOf(pkg.id)) }.isFailure)
            check(file.readText() == "damaged")
            fun stageCopy() = archive.copyTo(File(stage, "archive.complete"), overwrite = true)
            val completed = stageCopy()
            check(!store.restoreRecognitionModel(id) {
                // An active session declines publication after staging. No store lock is held here.
                check(!store.restoreRecognitionModel(id) { error("Concurrent restore") })
                check(runCatching { store.removeRecognitionModel(id) }.isFailure)
                check(store.recognitionModels().single().state == SpeechModelInstallState.ERROR)
                false
            })
            check(completed.isFile && file.readText() == "damaged")
            check(store.restoreRecognitionModel(id) { commit -> commit(); true })
            check(!completed.exists() && store.availability(setOf(pkg.id)))
            // Simulate a process exit immediately after unlink, before pointer cleanup.
            check(file.delete())
            stageCopy()
            store.install(setOf(pkg.id))
            check(store.availability(setOf(pkg.id)))
            val pair = LanguagePair(LanguageId("ru"), french)
            val engine = TinyAsr.createEngine(context, store, pair, false)
            try {
                check(engine.readiness() == SpeechRecognitionReadiness.READY)
                engine.prepare()
                val adapter = catalog.model(id).adapter as io.github.ngoroth.offlinetranslator.speechmodels.TinyAsrModel
                check(TinyAsr.installedModels(context, store).single().sizeBytes == file.length() + adapter.decodedBytes)
            } finally { engine.closeAndJoin() }
            TinyAsr.removeModel(context, store, id)
            check(TinyAsr.installedModels(context, store).isEmpty())
            for (language in listOf(french, german, LanguageId("en"))) {
                val pair = LanguagePair(LanguageId("ru"), language)
                val engine = TinyAsr.createEngine(context, store, pair, false)
                try {
                    check(engine.readiness() == if (language.value == "en") SpeechRecognitionReadiness.READY
                        else SpeechRecognitionReadiness.MISSING_LOCAL_MODEL)
                } finally { engine.closeAndJoin() }
            }
            archive.copyTo(File(stage, "archive.complete"), overwrite = true)
            store.install(setOf(pkg.id))
            check(store.availability(setOf(pkg.id)))
        } finally {
            store.close()
            source.close()
            context.noBackupFilesDir.deleteRecursively()
        }
    }

    @Test fun prepareConversationSpeechCapture() = runBlocking<Unit> {
        val device = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("checkDownload") == "online")
        val context = object : ContextWrapper(device.targetContext) {
            override fun getNoBackupFilesDir() = File(baseContext.noBackupFilesDir, "test-capture").apply { mkdirs() }
        }
        val config = AppSettings().conversationConfig()
        val store = SpeechModelStore(context, speechModelCatalog(context))
        val models = SelectedSpeechResources.forConversation(store, config, TinyAsr.modelIds(store.catalog, config.languages), TinyAsr.bundledLanguages)
        val engine = TinyAsr.createEngine(context, store, AppSettings().languagePair, listening = false)
        try {
            models.install()
            engine.install()
            check(models.isConversationReady())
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
        val store = SpeechModelStore(context, speechModelCatalog(context))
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
