package io.github.ngoroth.offlinetranslator.speechmodels

import io.github.ngoroth.offlinetranslator.core.ConversationPipeline
import io.github.ngoroth.offlinetranslator.core.LanguageId
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.RecognizedUtterance
import io.github.ngoroth.offlinetranslator.core.SpeechRecognitionReadiness
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import io.github.ngoroth.offlinetranslator.core.SpeechTooLongException
import io.github.ngoroth.offlinetranslator.core.UnsupportedSpeechLanguageException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class NativeConversationRecognitionEngineTest {
    private val pair = LanguagePair(LanguageId("en"), LanguageId("nl"))
    private fun segment() = SpeechSegment.fromPcm(shortArrayOf(Short.MIN_VALUE, 0, Short.MAX_VALUE))

    @Test fun closeDuringPostInstallCheckCannotPublishLateReadiness(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = NativeConversationRecognitionEngine(pair, {
            entered.complete(Unit)
            release.await()
            true
        }, {}, { error("Installation cannot construct JNI") })
        val installation = async(Dispatchers.Default) { runCatching { engine.install() } }
        try {
            entered.await()
            val closing = async(start = CoroutineStart.UNDISPATCHED) { engine.closeAndJoin() }
            assertFalse(closing.isCompleted)
            release.complete(Unit)
            assertTrue(installation.await().isFailure)
            closing.await()
            assertNotEquals(SpeechRecognitionReadiness.READY, engine.readinessState.value)
        } finally { release.complete(Unit); installation.cancelAndJoin(); engine.closeAndJoin() }
    }

    @Test fun closeAloneRevokesValidNativeResultWithoutFreeingAnActiveCall() {
        assertCloseDuringDecode { it.recognize(segment()) }
        assertCloseDuringDecode { it.recognizeJoined(segment(), segment()) }
    }

    private fun assertCloseDuringDecode(
        decode: suspend (NativeConversationRecognitionEngine) -> RecognizedUtterance,
    ): Unit = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val native = Recognizer()
        val engine = NativeConversationRecognitionEngine(pair, { true }, {}, { native })
        engine.prepare()
        native.result = NativeConversationRecognitionResult("Late but readable", "nl")
        native.block = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        val recognition = async(Dispatchers.Default) { runCatching { decode(engine) } }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val closing = async(start = CoroutineStart.UNDISPATCHED) { engine.closeAndJoin() }
            assertFalse(closing.isCompleted)
            assertEquals(0, native.closes.get())
            release.countDown()
            assertTrue(recognition.await().isFailure)
            closing.await()
            assertEquals(1, native.closes.get())
            assertFalse(native.releasedDuringCall)
        } finally { release.countDown(); recognition.cancelAndJoin(); engine.closeAndJoin() }
    }

    @Test fun alternatingDirectionsReuseOneWarmOwnerAndPreserveOriginalTextWithoutInferenceResourceChecks(): Unit = runBlocking {
        val native = Recognizer()
        var creates = 0
        var checks = 0
        val engine = NativeConversationRecognitionEngine(pair, { checks++; true }, { error("Inference cannot install") }, {
            creates++; native
        })
        try {
            engine.prepare()
            engine.prepare()
            assertEquals(1, creates)
            assertEquals(1, native.calls)
            assertArrayEquals(FloatArray(16_000), native.samples, 0f)
            assertEquals(1, checks)
            native.result = NativeConversationRecognitionResult("  Go! Go!  ", "en")
            val first = engine.recognize(segment())
            assertEquals(pair, first.direction)
            assertEquals("  Go! Go!  ", first.text)
            val expected = FloatArray(3)
            expected[0] = -1f
            expected[2] = 32767f / 32768
            assertArrayEquals(expected, native.samples, 0f)
            native.result = NativeConversationRecognitionResult("Kom hier!", "nl")
            assertEquals(pair.reverse(), engine.recognize(segment()).direction)
            native.result = NativeConversationRecognitionResult("Come here!", "en")
            assertEquals(pair, engine.recognize(segment()).direction)
            assertEquals(4, native.calls) // One warmup and one call per turn.
            assertEquals(1, creates)
            assertEquals(1, checks)
        } finally { engine.closeAndJoin() }
        assertEquals(1, native.closes.get())
    }

    @Test fun standalonePaddingUsesCapturedSampleCountWithoutMillisecondRounding(): Unit = runBlocking {
        val native = Recognizer()
        val engine = NativeConversationRecognitionEngine(pair, { true }, {}, { native },
            trailingSilence = { if (it <= 40_000) 6_400 else 0 })
        try {
            engine.prepare()
            native.result = NativeConversationRecognitionResult("One", "en")
            var calls = 1
            for ((count, size) in listOf(
                1 to 6_401, 39_999 to 46_399, 40_000 to 46_400, 40_001 to 40_001, 240_000 to 240_000,
            )) {
                val pcm = ShortArray(count) { (it + 1).toShort() }
                engine.recognize(SpeechSegment.fromPcm(pcm))
                val expected = FloatArray(size) { if (it < count) pcm[it] / 32_768f else 0f }
                assertArrayEquals("Captured samples: $count", expected, native.samples, 0f)
                assertEquals(++calls, native.calls)
            }
        } finally { engine.closeAndJoin() }
    }

    @Test fun shortSuffixAndSegmentedListeningKeepOnlyCapturedSamples(): Unit = runBlocking {
        for (listening in listOf(false, true)) {
            val native = Recognizer()
            val engine = NativeConversationRecognitionEngine(pair, { true }, {}, { native }, listening = listening)
            try {
                engine.prepare()
                assertArrayEquals(FloatArray(16_000), native.samples, 0f)
                native.result = NativeConversationRecognitionResult("  Go! Go!  ", "en")
                val result = if (listening) engine.recognize(segment()) else engine.recognizePart(segment())
                assertEquals(RecognizedUtterance(pair, "  Go! Go!  "), result)
                assertArrayEquals(floatArrayOf(-1f, 0f, 32767f / 32768), native.samples, 0f)
                assertEquals(2, native.calls)
            } finally { engine.closeAndJoin() }
        }
    }

    @Test fun joinedStoragePreservesTheSeamInOneDecodeAndRejectsOneSampleOverBeforeInference(): Unit = runBlocking {
        val native = Recognizer()
        val engine = NativeConversationRecognitionEngine(pair, { true }, {}, { native })
        try {
            engine.prepare()
            native.result = NativeConversationRecognitionResult("  Kom, kom!  ", "nl")
            val first = ShortArray(166_400) { it.toShort() }
            val second = ShortArray(166_400) { (first.size + it).toShort() }
            first[first.lastIndex] = Short.MIN_VALUE
            second[0] = Short.MAX_VALUE
            val start = SpeechSegment.fromPcm(first)
            val result = engine.recognizeJoined(start, SpeechSegment.fromPcm(second))
            assertEquals(RecognizedUtterance(pair.reverse(), "  Kom, kom!  "), result)
            val expected = FloatArray(332_800) {
                val sample = if (it < first.size) first[it] else second[it - first.size]
                sample / 32_768f
            }
            assertArrayEquals(expected, native.samples, 0f)
            assertEquals(2, native.calls)
            val over = SpeechSegment.fromPcm(ShortArray(166_401))
            assertThrows(SpeechTooLongException::class.java) { runBlocking { engine.recognizeJoined(start, over) } }
            assertEquals(2, native.calls)
        } finally { engine.closeAndJoin() }
    }

    @Test fun reversedSelectionRoutesTheSameTranscriptByDetectedLanguage(): Unit = runBlocking {
        val native = Recognizer()
        val selected = pair.reverse()
        val engine = NativeConversationRecognitionEngine(selected, { true }, {}, { native })
        try {
            engine.prepare()
            native.result = NativeConversationRecognitionResult("OK", selected.source.value)
            assertEquals(selected, engine.recognize(segment()).direction)
            native.result = NativeConversationRecognitionResult("OK", selected.target.value)
            assertEquals(pair, engine.recognize(segment()).direction)
        } finally { engine.closeAndJoin() }
    }

    @Test fun missingOrForeignLanguageAndBlankTurnFailClosedWithoutDiscardingTheOwner(): Unit = runBlocking {
        val native = Recognizer()
        val engine = NativeConversationRecognitionEngine(pair, { true }, {}, { native })
        try {
            engine.prepare()
            for (result in listOf(NativeConversationRecognitionResult("", ""), NativeConversationRecognitionResult("Readable text", ""))) {
                native.result = result
                assertThrows(IllegalStateException::class.java) { runBlocking { engine.recognize(segment()) } }
            }
            for (language in listOf("ru", "EN", "en-US")) {
                native.result = NativeConversationRecognitionResult("Readable text", language)
                assertThrows(UnsupportedSpeechLanguageException::class.java) { runBlocking { engine.recognize(segment()) } }
            }
            for (text in listOf("", " \n\t")) {
                native.result = NativeConversationRecognitionResult(text, "en")
                assertThrows(IllegalStateException::class.java) { runBlocking { engine.recognize(segment()) } }
            }
            native.result = NativeConversationRecognitionResult("x".repeat(ConversationPipeline.MAX_TEXT_CHARACTERS + 1), "en")
            assertThrows(SpeechTooLongException::class.java) { runBlocking { engine.recognize(segment()) } }
            assertThrows(SpeechTooLongException::class.java) { runBlocking { engine.recognizePart(segment()) } }
            assertThrows(SpeechTooLongException::class.java) { runBlocking { engine.recognizeJoined(segment(), segment()) } }
            native.result = NativeConversationRecognitionResult("x".repeat(ConversationPipeline.MAX_TEXT_CHARACTERS), "nl")
            assertEquals(pair.reverse(), engine.recognize(segment()).direction)
            assertEquals(0, native.closes.get())
        } finally { engine.closeAndJoin() }
    }

    @Test fun failedWarmupDisposesUnpublishedOwnerAndRetryRequiresSelectedLanguage(): Unit = runBlocking {
        for (invalid in listOf(
            NativeConversationRecognitionResult("", ""),
            NativeConversationRecognitionResult("", "ru"),
        )) {
            val rejected = Recognizer().also { it.result = invalid }
            val replacement = Recognizer()
            var creates = 0
            val engine = NativeConversationRecognitionEngine(pair, { true }, {}, {
                if (creates++ == 0) rejected else replacement
            })
            try {
                assertTrue(runCatching { engine.prepare() }.isFailure)
                assertEquals(1, rejected.closes.get())
                assertEquals(SpeechRecognitionReadiness.CHECK_FAILED, engine.readinessState.value)
                assertThrows(IllegalStateException::class.java) { runBlocking { engine.recognize(segment()) } }
                engine.prepare() // Empty warmup text is allowed when Whisper returned a selected language.
                replacement.result = NativeConversationRecognitionResult("Ready", "en")
                assertEquals(pair, engine.recognize(segment()).direction)
                assertEquals(2, creates)
            } finally { engine.closeAndJoin() }
            assertEquals(1, replacement.closes.get())
        }
    }

    @Test fun concurrentPreparationCannotCreateOverlappingOwnersOrWarmTwice(): Unit = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val native = Recognizer()
        val creates = AtomicInteger()
        val engine = NativeConversationRecognitionEngine(pair, { true }, {}, {
            creates.incrementAndGet()
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            native
        })
        val first = async(Dispatchers.Default) { engine.prepare() }
        var second: kotlinx.coroutines.Deferred<Unit>? = null
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            second = async(start = CoroutineStart.UNDISPATCHED) { engine.prepare() }
            assertFalse(second.isCompleted)
            assertEquals(1, creates.get())
            release.countDown()
            first.await()
            second.await()
            assertEquals(1, creates.get())
            assertEquals(1, native.calls)
        } finally {
            release.countDown()
            first.cancelAndJoin()
            second?.cancelAndJoin()
            engine.closeAndJoin()
        }
    }

    @Test fun closeDuringConstructionWaitsForUnpublishedOwnerAndPreventsWarmup(): Unit = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val native = Recognizer()
        val engine = NativeConversationRecognitionEngine(pair, { true }, {}, {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            native
        })
        val preparation = async(Dispatchers.Default) { runCatching { engine.prepare() } }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val closing = async(start = CoroutineStart.UNDISPATCHED) { engine.closeAndJoin() }
            assertFalse(closing.isCompleted)
            assertEquals(0, native.closes.get())
            release.countDown()
            assertTrue(preparation.await().isFailure)
            closing.await()
            assertEquals(1, native.closes.get())
            assertEquals(0, native.calls)
        } finally { release.countDown(); preparation.cancelAndJoin(); engine.closeAndJoin() }
    }

    @Test fun cancellationDuringSuspendingCreationStillDisposesReturnedOwnerBeforeRetry(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val rejected = Recognizer()
        val replacement = Recognizer()
        var creates = 0
        val engine = NativeConversationRecognitionEngine(pair, { true }, {}, {
            if (creates++ == 0) {
                entered.complete(Unit)
                release.await()
                rejected
            } else replacement
        })
        val preparation = async(Dispatchers.Default) { engine.prepare() }
        try {
            entered.await()
            preparation.cancel()
            assertEquals(0, rejected.closes.get())
            release.complete(Unit)
            preparation.cancelAndJoin()
            assertEquals(1, rejected.closes.get())
            assertEquals(0, rejected.calls)
            assertThrows(IllegalStateException::class.java) { runBlocking { engine.recognize(segment()) } }
            engine.prepare()
            replacement.result = NativeConversationRecognitionResult("Recovered", "nl")
            assertEquals(pair.reverse(), engine.recognize(segment()).direction)
        } finally { release.complete(Unit); preparation.cancelAndJoin(); engine.closeAndJoin() }
    }

    @Test fun cancellationDuringWarmupCannotPublishOrReleaseBeforeActualReturn(): Unit = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val native = Recognizer().also { it.block = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) } }
        val engine = NativeConversationRecognitionEngine(pair, { true }, {}, { native })
        val preparation = async(Dispatchers.Default) { engine.prepare() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            preparation.cancel()
            assertEquals(0, native.closes.get())
            release.countDown()
            preparation.cancelAndJoin()
            assertEquals(1, native.closes.get())
            assertThrows(IllegalStateException::class.java) { runBlocking { engine.recognize(segment()) } }
        } finally { release.countDown(); preparation.cancelAndJoin(); engine.closeAndJoin() }
    }

    @Test fun cancelledActiveDecodeKeepsLeaseUntilReturnAndQueuedTurnCannotPublishAfterClose() {
        assertCancelledDecodeKeepsLease({ it.recognize(segment()) }, { it.recognize(segment()) })
        assertCancelledDecodeKeepsLease({ it.recognizePart(segment()) }, { it.recognizeJoined(segment(), segment()) })
    }

    private fun assertCancelledDecodeKeepsLease(
        decode: suspend (NativeConversationRecognitionEngine) -> RecognizedUtterance,
        queuedDecode: suspend (NativeConversationRecognitionEngine) -> RecognizedUtterance,
    ): Unit = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val native = Recognizer()
        val engine = NativeConversationRecognitionEngine(pair, { true }, {}, { native })
        engine.prepare()
        native.result = NativeConversationRecognitionResult("Late result", "en")
        native.block = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        val recognition = async(Dispatchers.Default) { decode(engine) }
        var queued: kotlinx.coroutines.Deferred<Result<*>>? = null
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            queued = async(start = CoroutineStart.UNDISPATCHED) { runCatching { queuedDecode(engine) } }
            recognition.cancel()
            val closing = async(start = CoroutineStart.UNDISPATCHED) { engine.closeAndJoin() }
            assertFalse(closing.isCompleted)
            assertEquals(0, native.closes.get())
            release.countDown()
            assertTrue(runCatching { recognition.await() }.exceptionOrNull() is CancellationException)
            assertTrue(queued.await().isFailure)
            closing.await()
            assertEquals(2, native.calls) // warmup plus the active decode; the queued turn never ran.
            assertEquals(1, native.closes.get())
            assertFalse(native.releasedDuringCall)
        } finally {
            release.countDown()
            recognition.cancelAndJoin()
            queued?.cancelAndJoin()
            engine.closeAndJoin()
        }
    }

    @Test fun missingDependenciesAndFailedFactoryCannotLeavePreparedStateAndExplicitInstallCanRecover(): Unit = runBlocking {
        var present = false
        var failCreation = true
        var creates = 0
        val native = Recognizer()
        val engine = NativeConversationRecognitionEngine(pair, { present }, { present = true }, {
            creates++
            if (failCreation) error("Construction failed") else native
        })
        try {
            assertEquals(SpeechRecognitionReadiness.MISSING_LOCAL_MODEL, engine.readiness())
            assertThrows(IllegalStateException::class.java) { runBlocking { engine.prepare() } }
            assertEquals(0, creates)
            engine.install()
            assertThrows(IllegalStateException::class.java) { runBlocking { engine.prepare() } }
            assertThrows(IllegalStateException::class.java) { runBlocking { engine.recognize(segment()) } }
            failCreation = false
            engine.prepare()
            native.result = NativeConversationRecognitionResult("Recovered", "en")
            assertEquals(pair, engine.recognize(segment()).direction)
            assertEquals(2, creates)
        } finally { engine.closeAndJoin() }
    }

    private class Recognizer : NativeConversationRecognizer {
        var result = NativeConversationRecognitionResult("", "en")
        var calls = 0
        var samples: FloatArray? = null
        var block: (() -> Unit)? = null
        val closes = AtomicInteger()
        private var active = false
        var releasedDuringCall = false
        override suspend fun recognize(samples: FloatArray, ensureActive: suspend () -> Unit): NativeConversationRecognitionResult {
            ensureActive()
            calls++
            this.samples = samples
            active = true
            return try {
                block?.invoke()
                result
            } finally { active = false }
        }
        override fun close() {
            if (active) releasedDuringCall = true
            closes.incrementAndGet()
        }
    }
}
