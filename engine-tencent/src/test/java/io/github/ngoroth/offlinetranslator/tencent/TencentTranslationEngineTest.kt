package io.github.ngoroth.offlinetranslator.tencent

import io.github.ngoroth.offlinetranslator.core.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TencentTranslationEngineTest {
    @get:Rule val temporary = TemporaryFolder()
    private val pair = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)

    @Test fun prepareLocalMissingArtifactNeverChecksWifiConnectsOrCreatesNative() = runBlocking {
        val root = temporary.newFolder()
        val artifacts = TencentArtifactPreparation(root,
            wifiAvailable = { error("Local preparation must not query Wi-Fi") },
            openConnection = { error("Local preparation must not connect") })
        val engine = TencentTranslationEngine(setOf(pair), artifacts) { error("Missing artifact must not create native inference") }
        try {
            repeat(2) {
                assertEquals(ModelAvailability.MISSING, engine.prepareLocal())
                assertEquals(TranslationPreparationPhase.MISSING, engine.preparation.value.phase)
                assertNull(engine.preparation.value.lastFailure)
            }
            assertFalse(File(root, "tencent-translation/model.part").exists())
        } finally { engine.closeAndJoin() }
    }

    @Test fun prepareLocalCorruptArtifactThrowsTypedFailureWithoutRepairOrNative() = runBlocking {
        val root = temporary.newFolder()
        val bytes = ByteArray(128) { it.toByte() }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        val pin = TencentTranslationArtifact("https://huggingface.co/pinned.gguf", bytes.size.toLong(), digest)
        val corrupt = bytes.copyOf().also { it[0] = 9 }
        val installed = File(root, "tencent-translation/${pin.fileName}").apply {
            requireNotNull(parentFile).mkdirs(); writeBytes(corrupt)
        }
        val artifacts = TencentArtifactPreparation(root, pin,
            { error("Local preparation must not query Wi-Fi") },
            { error("Local preparation must not repair or download") })
        val engine = TencentTranslationEngine(setOf(pair), artifacts) { error("Corrupt artifact must not create native inference") }
        try {
            repeat(2) {
                val failure = runCatching { engine.prepareLocal() }.exceptionOrNull()
                assertTrue(failure is TranslationFailure.ArtifactCorrupt)
                assertEquals(TranslationPreparationPhase.FAILED, engine.preparation.value.phase)
                assertSame(failure, engine.preparation.value.lastFailure)
                assertArrayEquals(corrupt, installed.readBytes())
            }
            assertFalse(File(root, "tencent-translation/model.part").exists())
        } finally { engine.closeAndJoin() }
    }

    @Test fun prepareLocalAfterCloseRejectsWithoutArtifactOrNativeWork() = runBlocking {
        val engine = TencentTranslationEngine(setOf(pair), artifacts())
        engine.closeAndJoin()
        assertTrue(runCatching { engine.prepareLocal() }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun defaultPrepareLocalOnlyObservesAvailabilityAndNeverCallsPrepare() = runBlocking {
        var observations = 0
        var availability = ModelAvailability.MISSING
        val engine = object : TranslationEngine {
            override val preparation = kotlinx.coroutines.flow.MutableStateFlow(TranslationPreparationState())
            override suspend fun modelAvailability(): ModelAvailability { observations++; return availability }
            override suspend fun prepare(): ModelAvailability = error("Default local preparation must not explicitly prepare")
            override suspend fun translate(pair: LanguagePair, text: String): String = error("Must not translate")
            override fun close() = Unit
        }
        val initial = engine.preparation.value
        assertEquals(ModelAvailability.MISSING, engine.prepareLocal())
        availability = ModelAvailability.READY
        assertEquals(ModelAvailability.READY, engine.prepareLocal())
        assertEquals(2, observations)
        assertSame(initial, engine.preparation.value)
    }

    @Test fun closingDuringDownloadCancelsAndJoinsStagingBeforeReportingReleased() = runBlocking {
        val root = temporary.newFolder()
        val bytes = ByteArray(128 * 1024) { it.toByte() }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        val pin = TencentTranslationArtifact("https://huggingface.co/pinned.gguf", bytes.size.toLong(), digest)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stream = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return super.read(buffer, offset, length)
            }
        }
        val artifacts = TencentArtifactPreparation(root, pin, { true }, { url ->
            object : HttpURLConnection(url) {
                override fun getResponseCode() = 200
                override fun getHeaderField(name: String) = if (name == "Content-Length") bytes.size.toString() else null
                override fun getInputStream() = stream
                override fun disconnect() { stream.close() }
                override fun usingProxy() = false
                override fun connect() = Unit
            }
        })
        val engine = TencentTranslationEngine(setOf(pair), artifacts)
        val preparing = launch(Dispatchers.Default) { engine.prepare() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            engine.close()
            val closing = async(Dispatchers.Default) { engine.closeAndJoin() }
            assertFalse(preparing.isCompleted)
            assertFalse(closing.isCompleted)
            release.countDown()
            preparing.join()
            closing.await()
            assertTrue(preparing.isCancelled)
            assertFalse(File(root, "tencent-translation/model.part").exists())
            assertNull(artifacts.verifiedFile())
        } finally {
            release.countDown()
            preparing.cancelAndJoin()
            engine.closeAndJoin()
        }
    }

    @Test fun directTranslationCoversEveryDirectedPairInTheTencentInventory() {
        val languages = LanguageCatalog.entries.map { it.id }
        assertEquals(72, languages.size)
        for (source in languages) for (target in languages) {
            if (source == target) continue
            val direction = LanguagePair(source, target)
            assertEquals(direction.toString(), TranslationCapability.Direct, TencentTranslationEngine.capability(direction))
        }
    }

    @Test fun unsupportedOrUnboundedSelectionIsRejectedWithoutNativeOrDownloadEffects() {
        val artifacts = TencentArtifactPreparation(temporary.newFolder(),
            wifiAvailable = { error("Selection must not query Wi-Fi") },
            openConnection = { error("Selection must not connect") })
        for (pairs in listOf(emptySet(), setOf(pair, pair.reverse(), LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.GERMAN)))) {
            assertTrue(runCatching { TencentTranslationEngine(pairs, artifacts) }.exceptionOrNull() is IllegalArgumentException)
        }
        val unsupported = LanguagePair(LanguageCatalog.ENGLISH, LanguageId("zz"))
        for (direction in listOf(unsupported, unsupported.reverse())) {
            assertEquals(TranslationCapability.Unsupported, TencentTranslationEngine.capability(direction))
            val error = runCatching {
                TencentTranslationEngine(setOf(direction), artifacts) { error("Selection must not create inference") }
            }.exceptionOrNull()
            assertTrue(error is InvalidConfigurationException)
            assertEquals(ConfigurationProblem.UNSUPPORTED_PAIR, (error as InvalidConfigurationException).problem)
        }
    }

    @Test fun invalidRequestsAndMissingReadinessNeverStartNativeOrNetwork() = runBlocking {
        val engine = TencentTranslationEngine(setOf(pair), artifacts())
        try {
            assertTrue(runCatching { engine.translate(pair.reverse(), "Hello") }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { engine.translate(pair, " ") }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { engine.translate(pair, "x".repeat(4097)) }.exceptionOrNull() is TranslationFailure.InputLimit)
            assertTrue(runCatching { engine.translate(pair, "Привет") }.exceptionOrNull() is TranslationFailure.ModelMissing)
            assertEquals(ModelAvailability.MISSING, engine.modelAvailability())
        } finally { engine.closeAndJoin() }
    }

    @Test fun onlyPinnedFileIsEligibleForLocalPreparation() = runBlocking {
        val fixture = PublicationFixture(wifi = false)
        val engine = fixture.engine()
        try {
            assertNull(engine.artifactUpdate)
            assertEquals(ModelAvailability.MISSING, engine.prepareLocal())
            assertTrue(fixture.events.isEmpty())
            assertEquals(0, fixture.requests)
            assertArrayEquals(fixture.previousBytes, fixture.previousFile.readBytes())
        } finally { engine.closeAndJoin() }
    }

    @Test fun cancellationImmediatelyAfterRenameKeepsCommittedIdentityAndAllowsColdLoad() = runBlocking {
        lateinit var updating: Job
        val fixture = PublicationFixture(afterPublish = { updating.cancel() })
        val unrelated = File(fixture.previousFile.parentFile, "unrelated.gguf").apply { writeText("leave intact") }
        val engine = fixture.engine()
        try {
            assertEquals(ModelAvailability.MISSING, engine.prepareLocal())
            updating = launch(start = CoroutineStart.LAZY) { engine.prepare() }
            updating.start()
            updating.join()
            assertTrue(updating.isCancelled)
            assertArrayEquals(fixture.currentBytes, fixture.currentFile.readBytes())
            assertTrue(fixture.previousFile.exists())
            assertEquals("stage translation", engine.translate(pair, "Привет"))
        } finally { engine.closeAndJoin() }
        fixture.wifi = false
        val restarted = fixture.engine(store = fixture.newStore())
        try {
            assertEquals(ModelAvailability.READY, restarted.prepareLocal())
            assertEquals("current translation", restarted.translate(pair, "Привет"))
            assertTrue(fixture.previousFile.exists())
            assertEquals("leave intact", unrelated.readText())
            assertEquals(1, fixture.requests)
        } finally { restarted.closeAndJoin() }
    }

    @Test fun corruptCommittedModelNeverFallsBackToPreviousEvenWhenBothFilesExist() = runBlocking {
        val fixture = PublicationFixture(wifi = false)
        fixture.currentFile.writeBytes(fixture.previousBytes)
        val engine = fixture.engine()
        try {
            assertTrue(runCatching { engine.prepareLocal() }.exceptionOrNull() is TranslationFailure.ArtifactCorrupt)
            assertTrue(fixture.events.isEmpty())
            assertTrue(fixture.previousFile.exists())
        } finally { engine.closeAndJoin() }
    }

    private inner class PublicationFixture(
        @Volatile var wifi: Boolean = true,
        private val afterPublish: () -> Unit = {},
    ) {
        private val root = temporary.newFolder()
        private val directory = File(root, "tencent-translation").apply { check(mkdir()) }
        val previousBytes = "previous fixture weights".toByteArray()
        val currentBytes = "current fixture weights".toByteArray()
        val current = pin(TencentTranslationArtifact.CURRENT, currentBytes)
        val previousFile = File(directory, "other.gguf").apply { writeBytes(previousBytes) }
        val currentFile = File(directory, current.fileName)
        val stage = File(directory, "model.part")
        val events = mutableListOf<String>()
        var requests = 0
            private set
        private var handleOpen = false
        private val artifacts = newStore()

        fun newStore() = TencentArtifactPreparation(root, current, { wifi }, ::connect,
            afterPublish = afterPublish)

        private fun connect(url: URL): HttpURLConnection {
            assertEquals(current.url, url.toString())
            requests++
            return object : HttpURLConnection(url) {
                override fun getResponseCode() = 200
                override fun getInputStream() = ByteArrayInputStream(currentBytes)
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun connect() = Unit
            }
        }

        fun engine(
            probe: (String) -> Unit = {},
            close: () -> Unit = {},
            cancel: () -> Unit = {},
            store: TencentArtifactPreparation = artifacts,
        ) = TencentTranslationEngine(setOf(pair), store) {
            check(!handleOpen) { "Two native handles would overlap" }
            handleOpen = true
            object : TencentInference {
                private lateinit var fileName: String
                private val name: String get() = when (fileName) {
                    current.fileName -> "current"
                    "model.part" -> "stage"
                    else -> error("Unexpected artifact: $fileName")
                }
                override fun load(modelPath: String) {
                    fileName = File(modelPath).name
                    events += "load $name"
                    assertArrayEquals(currentBytes, File(modelPath).readBytes())
                }
                override fun translate(target: String, text: String, onPrefix: ((String) -> Unit)?): String {
                    if (text == "1") probe(fileName)
                    return "$name translation"
                }
                override fun resetCancellation() = Unit
                override fun cancel() = cancel.invoke()
                override fun close() {
                    events += "close $name"
                    close.invoke()
                    handleOpen = false
                }
            }
        }

        private fun pin(original: TencentTranslationArtifact, bytes: ByteArray) = original.copy(
            bytes = bytes.size.toLong(),
            sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        )
    }

    private fun artifacts() = TencentArtifactPreparation(temporary.newFolder(), wifiAvailable = { false },
        openConnection = { error("Inference/readiness must never connect") })
}
