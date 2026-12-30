package io.github.ngoroth.offlinetranslator.tinyasr

import io.github.ngoroth.offlinetranslator.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class TinyAsrSpeechCaptureEngineTest {
    @Test fun readerUsesLiveAdmissionForOptionalPauseAndReturnsOnlyTheUncommittedTail() = runTest {
        val frame = ListeningSegmenter.FRAME
        val input = ShortArray(180 * frame + 71) { if (it / frame in 150..153) 5 else 6000 }
        for (eligible in listOf(true, false)) {
            val previews = mutableListOf<ShortArray>()
            val live = mutableListOf<ShortArray>()
            val listener = object : ListeningDraftCaptureListener {
                override fun onSegment(segment: SpeechSegment) { live += segment.copyPcm() }
                override fun onFailure(reason: SpeechCaptureFailure) { fail(reason.name) }
                override fun canSplitListeningSegment() = eligible
                override fun onListeningDraft(snapshot: ListeningDraftSnapshot) {
                    previews += snapshot.segment.copyPcm()
                }
            }
            PcmCaptureCallbacks.listening(listener) { onDraft, canSplit ->
                ListeningSegmenter(.5f, 4 * frame, 22 * frame, { 1f }, onDraft, true, canSplit) {}
            }.use { reader ->
                reader.accept(input, input.size)
                assertArrayEquals(input.copyOf((if (eligible) 62 else 80) * frame), previews.single())
                val end = if (eligible) 152 * frame else 0
                if (eligible) assertArrayEquals(input.copyOf(end), live.single()) else assertTrue(live.isEmpty())
                var tail: SpeechSegment? = null
                reader.flush { tail = it }
                assertArrayEquals(input.copyOfRange(end, input.size), requireNotNull(tail).copyPcm())
            }
        }
    }

    @Test fun listeningReaderDispatchesDraftAndLiveFinalThenReturnsStopTail() = runTest {
        val frame = ListeningSegmenter.FRAME
        val events = mutableListOf<Pair<String, ShortArray>>()
        val regular = object : SpeechCaptureListener {
            override fun onSegment(segment: SpeechSegment) { events += "final" to segment.copyPcm() }
            override fun onFinalSegment(segment: SpeechSegment) { fail("The last terminal emission is the returned tail") }
            override fun onFailure(reason: SpeechCaptureFailure) { fail(reason.name) }
        }
        val listener = object : ListeningDraftCaptureListener, SpeechCaptureListener by regular {
            override fun canSplitListeningSegment() = true
            override fun onListeningDraft(snapshot: ListeningDraftSnapshot) {
                assertEquals(0L, snapshot.generation)
                assertEquals(62L * frame, snapshot.endSampleExclusive)
                events += "draft" to snapshot.segment.copyPcm()
            }
        }
        val speech = ShortArray(113 * frame) { (1 + it % 2000).toShort() }
        val stopPcm = ShortArray(94 * frame + 71) { (1 + it % 730).toShort() }
        for (optedIn in listOf(true, false)) {
            events.clear()
            PcmCaptureCallbacks.listening(if (optedIn) listener else regular) { onDraft, canSplit ->
                ListeningSegmenter(.5f, 4 * frame, 5 * frame, { if (it.last() > 0f) 1f else 0f }, onDraft,
                    earlyBoundaries = true, canSplit = canSplit) {}
            }.use { reader ->
                reader.accept(speech, speech.size)
                reader.accept(ShortArray(5 * frame), 5 * frame)
                reader.accept(stopPcm, stopPcm.size)
                var tail: SpeechSegment? = null
                reader.flush { tail = it }
                assertArrayEquals(stopPcm, requireNotNull(tail).copyPcm())
                reader.flush { fail("Stop tail was emitted twice") }
            }
            assertEquals(if (optedIn) listOf("draft", "final") else listOf("final"), events.map { it.first })
            if (optedIn) assertArrayEquals(speech.copyOf(62 * frame), events.first().second)
            assertArrayEquals(speech, events.last().second)
        }
    }

    @Test fun conversationReaderReleasesAtEndpointDespiteBlockedPrefixAndReopensOnlyAfterPlayback() = runBlocking {
        val pcm = conversationPcm()
        val source = PacedPcm(pcm)
        val next = PacedPcm(ShortArray(0), pauseAt = 0)
        val opens = AtomicInteger()
        val vadClosed = CompletableDeferred<Unit>()
        val engine = conversationEngine(openPcm = {
            if (opens.incrementAndGet() == 1) source else next
        }, closeVad = { vadClosed.complete(Unit) })
        val prefix = CompletableDeferred<Unit>()
        val finishPrefix = CompletableDeferred<Unit>()
        val speaking = CompletableDeferred<Unit>()
        val finishPlayback = CompletableDeferred<Unit>()
        val recognized = mutableListOf<SpeechSegment>()
        val translated = mutableListOf<String>()
        val spoken = mutableListOf<Pair<LanguageId, String>>()
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val pipeline = pipeline(engine, recognize = { segment ->
            recognized += segment
            if (recognized.size == 1) {
                prefix.complete(Unit)
                finishPrefix.await()
                RecognizedUtterance(pair, "At the")
            } else {
                RecognizedUtterance(pair, "blue elephant.")
            }
        }, translate = { text ->
            translated += text
            "У синего слона."
        }, playback = { language, text, onStarted ->
            spoken += language to text
            onStarted(SpeechPlaybackStart(30_000_000_000L, true))
            speaking.complete(Unit)
            finishPlayback.await()
        })
        try {
            assertTrue(pipeline.start())
            withTimeout(5_000) { prefix.await(); source.paused.await() }
            assertTrue(pipeline.state.value.captureActive)
            assertEquals(ConversationPhase.LISTENING, pipeline.state.value.phase)
            assertTrue(pipeline.state.value.transcripts.isEmpty())
            assertFalse(source.isStopped)
            assertFalse(vadClosed.isCompleted)
            assertArrayEquals(pcm.copyOf(122_240), recognized.single().copyPcm())
            assertNull(recognized.single().speechEndNanos)

            source.resume.complete(Unit)
            withTimeout(5_000) { source.released.await(); vadClosed.await() }
            assertTrue(source.isStopped)
            // The endpoint at 222,720 is inside this read. Ignore even the new speech in its last 512 samples.
            assertEquals(223_232, source.position)
            assertFalse(pipeline.state.value.captureActive)
            assertEquals(ConversationPhase.UNDERSTANDING, pipeline.state.value.phase)
            assertTrue(pipeline.state.value.transcripts.isEmpty())
            assertEquals(1, recognized.size)
            assertTrue(translated.isEmpty())
            assertTrue(spoken.isEmpty())

            finishPrefix.complete(Unit)
            withTimeout(5_000) { speaking.await() }
            assertEquals(2, recognized.size)
            assertArrayEquals(pcm.copyOfRange(122_240, 196_608 + 6_400), recognized.last().copyPcm())
            assertEquals(listOf("At the blue elephant."), translated)
            assertEquals(listOf(pair.target to "У синего слона."), spoken)
            assertFalse(pipeline.state.value.captureActive)
            assertEquals(1, opens.get())
            assertFalse(next.paused.isCompleted)
            finishPlayback.complete(Unit)
            val resumed = withTimeout(5_000) {
                next.paused.await()
                pipeline.state.first { it.captureActive }
            }
            assertEquals(2, opens.get())
            val row = resumed.transcripts.single()
            assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
            assertEquals(translated.single(), row.original)
            assertEquals(spoken.single().second, row.translation)
            assertNull(row.latencyMillis)
            assertFalse(row.latencyMeasured)
        } finally {
            finishPrefix.complete(Unit)
            finishPlayback.complete(Unit)
            pipeline.stop()
            engine.closeAndJoin()
        }
        assertTrue(next.released.isCompleted)
    }

    @Test fun interruptionRevokesPendingConversationStartAndAnInFlightEndpointScore() = runBlocking {
        val loading = CompletableDeferred<Unit>()
        val finishLoad = CompletableDeferred<Unit>()
        val scoringEnd = CompletableDeferred<Unit>()
        val finishScore = CountDownLatch(1)
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        val scores = AtomicInteger()
        val source = PacedPcm(ShortArray(32_768) { if (it < 30 * 512) 600 else 0 })
        val engine = TinyAsrSpeechCaptureEngine(
            AndroidMicrophoneSource({ false }, AudioRecordBoundaryFactory { error("Unexpected microphone") }),
            { error("Unexpected native segment callbacks") },
            openPcm = { opens.incrementAndGet(); source },
            createConversationSegmenter = { clock ->
                loading.complete(Unit)
                finishLoad.await()
                ConversationSpeechSegmenter(.5f, 4_000, 11_200, { window ->
                    // A first quiet shift followed by 22 shifts reaches the short 700 ms endpoint.
                    if (scores.incrementAndGet() == 30 + 1 + 22) {
                        scoringEnd.complete(Unit)
                        check(finishScore.await(5, TimeUnit.SECONDS))
                    }
                    if (window.first() > 0f) 1f else 0f
                }, clock, { closes.incrementAndGet() })
            },
        )
        val listener = RevokedListener()
        try {
            val starting = async { engine.start(listener) }
            withTimeout(5_000) { loading.await() }
            engine.interruptCurrent()
            finishLoad.complete(Unit)
            assertTrue(runCatching { starting.await() }.exceptionOrNull() is CancellationException)
            assertEquals(0, opens.get())
            assertEquals(1, closes.get())

            engine.start(listener)
            withTimeout(5_000) { scoringEnd.await() }
            engine.interruptCurrent()
            assertTrue(source.isStopped)
            finishScore.countDown()
            assertNull(withTimeout(5_000) { engine.stop(flush = false) })
            assertTrue(listener.events.toString(), listener.events.isEmpty())
            assertEquals(53, scores.get())
            assertEquals(1, opens.get())
            assertTrue(source.released.isCompleted)
            assertEquals(2, closes.get())
        } finally {
            finishLoad.complete(Unit)
            finishScore.countDown()
            engine.closeAndJoin()
        }
    }

    private class RevokedListener : ConversationSpeechCaptureListener {
        val events = mutableListOf<String>()
        override fun onSegment(segment: SpeechSegment) { events += "segment" }
        override fun offerPart(startSample: Long, segment: SpeechSegment, cut: ConversationSpeechCut): ConversationSpeechAdmission {
            events += "$startSample:${segment.sampleCount}:$cut"
            return ConversationSpeechAdmission.REVOKED
        }
        override fun onTerminal(startSample: Long, first: SpeechSegment, second: SpeechSegment?, failure: ConversationFailure?) {
            events += "terminal"
        }
        override fun onFailure(reason: SpeechCaptureFailure) { events += reason.name }
    }

    @Test fun revokingACutDoesNotReadAgainOrHandOffTheRetainedPcm() = runBlocking {
        val source = PacedPcm(conversationPcm())
        val engine = conversationEngine(openPcm = { source })
        val listener = RevokedListener()
        try {
            engine.start(listener)
            withTimeout(5_000) { source.released.await() }
            assertNull(engine.stop(false))
            assertEquals(161_792, source.position)
            assertEquals(listOf("0:122240:QUIET"), listener.events)
        } finally {
            engine.closeAndJoin()
        }
    }

    @Test fun interruptDuringPlatformOpenReleasesTheLateRecorderWithoutReading() = runBlocking {
        val opening = CompletableDeferred<Unit>()
        val finishOpen = CountDownLatch(1)
        val recorder = Recorder()
        val engine = conversationEngine(AndroidMicrophoneSource({ true }, AudioRecordBoundaryFactory {
            opening.complete(Unit)
            check(finishOpen.await(5, TimeUnit.SECONDS))
            recorder
        }))
        val listener = RevokedListener()
        try {
            val starting = async(Dispatchers.IO) { engine.start(listener) }
            withTimeout(5_000) { opening.await() }
            engine.interruptCurrent()
            finishOpen.countDown()
            assertTrue(runCatching { starting.await() }.exceptionOrNull() is CancellationException)
            assertFalse(recorder.isRecording)
            assertEquals(1, recorder.releases.get())
            assertEquals(0, recorder.reads.get())
            assertTrue(listener.events.isEmpty())
        } finally {
            finishOpen.countDown()
            engine.closeAndJoin()
        }
    }

    @Test fun revocationDuringFailedReaderReleaseDiscardsTheRetainedSpeech() = runBlocking {
        val source = PacedPcm(conversationPcm(), pauseAt = 41_739)
        val releasing = CompletableDeferred<Unit>()
        val finishRelease = CountDownLatch(1)
        val engine = conversationEngine(openPcm = {
            object : ListeningPcmSource by source {
                override fun release() {
                    releasing.complete(Unit)
                    check(finishRelease.await(5, TimeUnit.SECONDS))
                    source.release()
                }
            }
        })
        val listener = RevokedListener()
        try {
            engine.start(listener)
            withTimeout(5_000) { source.paused.await() }
            source.resume.completeExceptionally(SpeechCaptureException(SpeechCaptureFailure.READ_FAILED))
            withTimeout(5_000) { releasing.await() }
            engine.interruptCurrent()
            finishRelease.countDown()
            assertNull(withTimeout(5_000) { engine.stop(false) })
            assertTrue(source.released.isCompleted)
            assertTrue(listener.events.isEmpty())
        } finally {
            finishRelease.countDown()
            engine.closeAndJoin()
        }
    }

    @Test fun interruptedConversationDiscardsPcmAndJoinsOutstandingRecognitionWithoutReopening() = runBlocking {
        val source = PacedPcm(conversationPcm())
        val opens = AtomicInteger()
        val closed = CompletableDeferred<Unit>()
        val engine = conversationEngine(openPcm = { opens.incrementAndGet(); source }, closeVad = { closed.complete(Unit) })
        val prefix = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val pipeline = pipeline(engine, recognize = {
            calls.incrementAndGet()
            prefix.complete(Unit)
            withContext(NonCancellable) { finish.await() }
            RecognizedUtterance(pair, "Do not publish")
        })
        try {
            assertTrue(pipeline.start())
            withTimeout(5_000) { prefix.await(); source.paused.await() }
            pipeline.interruptCurrent()
            assertTrue(source.isStopped)
            assertFalse(pipeline.state.value.captureActive)
            val stopping = async(start = CoroutineStart.UNDISPATCHED) { pipeline.stop() }
            withTimeout(5_000) { source.released.await(); closed.await() }
            assertFalse(stopping.isCompleted)
            finish.complete(Unit)
            assertTrue(withTimeout(5_000) { stopping.await() }.isSuccess)
            assertFalse(pipeline.state.value.sessionActive)
            assertTrue(pipeline.state.value.transcripts.isEmpty())
            assertEquals(1, calls.get())
            assertEquals(1, opens.get())
        } finally {
            finish.complete(Unit)
            pipeline.stop()
            engine.closeAndJoin()
        }
    }

    @Test fun permissionLossRevokesTheFirstPartWithoutPublishingLateText() = runBlocking {
        rejectedConversation(ConversationFailure.PERMISSION_DENIED,
            readFailure = SpeechCaptureException(SpeechCaptureFailure.PERMISSION_DENIED))
    }

    @Test fun failedReleaseBlocksTerminalRecognitionAndRetainsBothReleaseFaults() = runBlocking {
        val recorderFailure = IllegalStateException("PCM release failed")
        val vadFailure = IllegalStateException("VAD release failed")
        rejectedConversation(ConversationFailure.CAPTURE_FAILED,
            releaseFailure = recorderFailure, vadFailure = vadFailure)
        assertSame(vadFailure, recorderFailure.suppressed.single())
    }

    @Test fun readFailureCannotDrainThroughAFailedMicrophoneRelease() = runBlocking {
        rejectedConversation(ConversationFailure.CAPTURE_FAILED,
            readFailure = SpeechCaptureException(SpeechCaptureFailure.READ_FAILED),
            releaseFailure = IllegalStateException("Recorder not released"))
    }

    private suspend fun CoroutineScope.rejectedConversation(
        expected: ConversationFailure,
        readFailure: Throwable? = null,
        releaseFailure: Throwable? = null,
        vadFailure: Throwable? = null,
    ) {
        val source = PacedPcm(conversationPcm(), releaseFailure = releaseFailure)
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        val engine = conversationEngine(openPcm = { opens.incrementAndGet(); source }, closeVad = {
            closes.incrementAndGet()
            if (vadFailure != null) throw vadFailure
        })
        val prefix = CompletableDeferred<Unit>()
        val recognized = AtomicInteger()
        val translated = AtomicInteger()
        val pipeline = pipeline(engine, recognize = {
            recognized.incrementAndGet()
            prefix.complete(Unit)
            // Nothing has settled when ownership is lost; no recovery row can be fabricated.
            kotlinx.coroutines.awaitCancellation()
        }, translate = { translated.incrementAndGet(); "Только начало" })
        try {
            assertTrue(pipeline.start())
            withTimeout(5_000) { prefix.await(); source.paused.await() }
            if (readFailure == null) source.resume.complete(Unit) else source.resume.completeExceptionally(readFailure)
            val terminal = withTimeout(5_000) { pipeline.state.first { !it.sessionActive } }
            assertEquals(ConversationPhase.ERROR, terminal.phase)
            assertEquals(expected, terminal.failure)
            assertFalse(terminal.captureActive)
            if (readFailure != null && releaseFailure != null) {
                val recovery = terminal.transcripts.single()
                assertEquals(ConversationTranscriptStatus.INCOMPLETE, recovery.status)
                assertEquals("", recovery.original)
                assertNull(recovery.translation)
            } else assertTrue(terminal.transcripts.isEmpty())
            assertSame(releaseFailure, withTimeout(5_000) { pipeline.stop() }.exceptionOrNull())
            assertTrue(source.released.isCompleted)
            assertEquals(1, closes.get())
            assertEquals(1, opens.get())
            assertEquals(1, recognized.get())
            assertEquals(0, translated.get())
            if (releaseFailure != null) {
                assertSame(releaseFailure, runCatching { pipeline.start() }.exceptionOrNull())
                assertSame(releaseFailure, runCatching { engine.stop(false) }.exceptionOrNull())
            }
        } finally {
            pipeline.stop()
            assertSame(releaseFailure, runCatching { engine.closeAndJoin() }.exceptionOrNull())
        }
    }

    /** Generate each read on demand; compare the actual decoder inputs against absolute source indices. */
    private class IndexedPcm(
        private val speechEnd: Int = Int.MAX_VALUE,
        private val quietMidpoints: IntArray = intArrayOf(),
        private val readSize: suspend (Int) -> Int,
    ) : ListeningPcmSource {
        val released = CompletableDeferred<Unit>()
        val parts = mutableListOf<Int>()
        var position = 0
            private set
        var decoded = 0
            private set
        @Volatile override var isStopped = false
            private set

        private fun sample(index: Int): Short {
            if (index >= speechEnd) return 0
            for (midpoint in quietMidpoints) if (index in midpoint - 1_024 until midpoint + 1_024) return 0
            return (500 + index % 30_011).toShort()
        }

        override suspend fun read(buffer: ShortArray): Int {
            val count = readSize(position)
            if (count == 0) isStopped = true
            for (i in 0 until count) buffer[i] = sample(position + i)
            position += count
            return count
        }

        fun verify(segment: SpeechSegment) {
            assertNull(segment.speechEndNanos)
            assertFalse(segment.speechEndMeasured)
            val pcm = segment.copyPcm()
            for (i in pcm.indices) {
                if (pcm[i] != sample(decoded + i)) fail("Discontinuous PCM at sample ${decoded + i}")
            }
            decoded += pcm.size
            parts += pcm.size
        }

        override fun stop() { isStopped = true }
        override fun release() { check(isStopped && released.complete(Unit)) }
    }

    @Test fun keepingUpWithIrregularReadsPastEightMillionSamplesIsOneCompleteConversationTurn() = runBlocking {
        val speechEnd = 8_640_000
        val sizes = intArrayOf(1, 511, 512, 513, 2_048, 997)
        var read = 0
        val progress = MutableStateFlow(0)
        var nextPart = 1
        val source = IndexedPcm(speechEnd) { start ->
            // The positive shift and lookahead announcing this forced cut have arrived.
            if (start >= (nextPart + 1) * 160_000 + 1_024 && start < speechEnd) {
                withTimeout(5_000) { progress.first { it >= nextPart } }
                nextPart++
            }
            sizes[read++ % sizes.size]
        }
        val next = PacedPcm(ShortArray(0), pauseAt = 0)
        val opens = AtomicInteger()
        val engine = conversationEngine(openPcm = { if (opens.incrementAndGet() == 1) source else next })
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val translations = mutableListOf<String>()
        val pipeline = pipeline(engine, recognize = { part ->
            source.verify(part)
            progress.value++
            RecognizedUtterance(pair, "cue${progress.value}")
        }, recognizeJoined = { first, second ->
            assertTrue(source.released.isCompleted)
            source.verify(first)
            source.verify(second)
            RecognizedUtterance(pair, "end")
        }, translate = { text -> translations += text; "Готово." })
        try {
            assertTrue(pipeline.start())
            val resumed = withTimeout(5_000) { next.paused.await(); pipeline.state.first { it.captureActive } }
            assertEquals(2, opens.get())
            assertEquals(List(53) { 160_000 } + 166_400, source.parts)
            assertEquals(speechEnd + 6_400, source.decoded)
            assertEquals(52, progress.value)
            val original = (1..52).joinToString(" ") { "cue$it" } + " end"
            assertEquals(listOf(original), translations)
            val row = resumed.transcripts.single()
            assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
            assertEquals(original, row.original)
            assertEquals("Готово.", row.translation)
        } finally {
            pipeline.stop()
            engine.closeAndJoin()
        }
    }

    @Test fun recognizerWithoutJoinedInputGetsQuietAndForcedPartsAndNoSpeculation() = runBlocking {
        val source = IndexedPcm(480_256, intArrayOf(120_000)) { 2_048 }
        val next = PacedPcm(ShortArray(0), pauseAt = 0)
        val opens = AtomicInteger()
        val engine = conversationEngine(openPcm = { if (opens.incrementAndGet() == 1) source else next })
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val pipeline = pipeline(engine, supportsJoined = false, recognize = { part ->
            source.verify(part)
            if (source.parts.size == 3) assertTrue(source.released.isCompleted)
            RecognizedUtterance(pair, "cue${source.parts.size}")
        }, translate = { "Готово." })
        try {
            assertTrue(pipeline.start())
            val resumed = withTimeout(5_000) { next.paused.await(); pipeline.state.first { it.captureActive } }
            assertEquals(listOf(120_000, 160_000, 206_656), source.parts)
            assertEquals("cue1 cue2 cue3", resumed.transcripts.single().original)
            assertEquals(ConversationTranscriptStatus.COMPLETE, resumed.transcripts.single().status)
            assertEquals(2, opens.get())
        } finally {
            pipeline.stop()
            engine.closeAndJoin()
        }
    }

    @Test fun fullConversationQueueStillAdmitsTheExactNormalJoinedTail() = runBlocking {
        conversationBacklog(normalEnd = true)
    }

    @Test fun firstRefusedCutDrainsThroughThePartialReadEndExactlyOnce() = runBlocking {
        conversationBacklog(normalEnd = false)
    }

    @Test fun stopDuringExhaustionJoinsTheBlockedCallAndFreezesOnlySettledText() = runBlocking {
        conversationBacklog(normalEnd = false, stop = true)
    }

    private suspend fun CoroutineScope.conversationBacklog(normalEnd: Boolean, stop: Boolean = false) {
        val second = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        // Two active/settled parts, then two quiet cuts and 51 forced cuts fill exactly 16 MiB.
        val committed = listOf(160_000, 160_000, 120_000, 108_608) + List(51) { 160_000 }
        val reserveStart = 320_000 + 8_388_608
        val speechEnd = reserveStart + 320_000
        val refusalRead = speechEnd + 1_024 - 321
        val source = IndexedPcm(if (normalEnd) speechEnd else Int.MAX_VALUE, intArrayOf(440_000, 548_608)) { start ->
            when {
                start < 482_000 -> minOf(2_048, 482_000 - start)
                start == 482_000 -> { withTimeout(5_000) { second.await() }; 2_048 }
                normalEnd -> 2_048
                start < refusalRead -> minOf(2_048, refusalRead - start)
                start == refusalRead -> 998 // 321 samples to the decision, then 677 unscored samples.
                else -> error("Read past the first refused cut")
            }
        }
        val next = PacedPcm(ShortArray(0), pauseAt = 0)
        val opens = AtomicInteger()
        val closed = CompletableDeferred<Unit>()
        val engine = conversationEngine(openPcm = { if (opens.incrementAndGet() == 1) source else next },
            closeVad = { closed.complete(Unit) })
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val translated = mutableListOf<String>()
        val spoken = mutableListOf<String>()
        var calls = 0
        val pipeline = pipeline(engine, recognize = { part ->
            source.verify(part)
            val ordinal = ++calls
            if (ordinal == 2) {
                second.complete(Unit)
                withContext(NonCancellable) { resume.await() }
            }
            RecognizedUtterance(pair, "cue$ordinal")
        }, recognizeJoined = { first, last ->
            assertTrue(normalEnd && source.released.isCompleted && closed.isCompleted)
            source.verify(first)
            source.verify(last)
            RecognizedUtterance(pair, "cue${++calls}")
        }, translate = { text -> translated += text; "Готово." },
            playback = { _, text, started -> spoken += text; started(SpeechPlaybackStart(null, false)) })
        try {
            assertTrue(pipeline.start())
            withTimeout(5_000) { source.released.await(); closed.await() }
            assertTrue(source.isStopped)
            assertEquals(1, opens.get())
            assertEquals(2, calls)
            assertFalse(pipeline.state.value.captureActive)
            assertTrue(pipeline.state.value.sessionActive)
            assertTrue(translated.isEmpty() && spoken.isEmpty())
            assertFalse(pipeline.start())
            if (normalEnd) {
                assertEquals(ConversationPhase.UNDERSTANDING, pipeline.state.value.phase)
                assertTrue(pipeline.state.value.transcripts.isEmpty())
                resume.complete(Unit)
                val resumed = withTimeout(5_000) { next.paused.await(); pipeline.state.first { it.captureActive } }
                assertEquals(committed + listOf(160_000, 166_400), source.parts)
                assertEquals(speechEnd + 6_400, source.decoded)
                val original = (1..56).joinToString(" ") { "cue$it" }
                assertEquals(listOf(original), translated)
                assertEquals(listOf("Готово."), spoken)
                val row = resumed.transcripts.single()
                assertEquals(original, row.original)
                assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
                assertEquals(2, opens.get())
                return
            }

            assertEquals(refusalRead + 998, source.position)
            val draining = withTimeout(5_000) {
                pipeline.state.first { it.phase == ConversationPhase.DRAINING && it.transcripts.singleOrNull()?.original == "cue1" }
            }
            assertEquals(ConversationFailure.SPEECH_TOO_LONG, draining.failure)
            val recovery = draining.transcripts.single()
            assertEquals(ConversationTranscriptStatus.INCOMPLETE, recovery.status)
            assertNull(recovery.translation)
            if (stop) {
                val stopping = async(start = CoroutineStart.UNDISPATCHED) { pipeline.stop() }
                assertFalse(stopping.isCompleted)
                resume.complete(Unit)
                assertTrue(withTimeout(5_000) { stopping.await() }.isSuccess)
                assertEquals(committed.take(2), source.parts)
                assertEquals(recovery, pipeline.state.value.transcripts.single())
            } else {
                resume.complete(Unit)
                val settled = withTimeout(5_000) { pipeline.state.first { !it.sessionActive } }
                assertEquals(ConversationPhase.ERROR, settled.phase)
                assertEquals(ConversationFailure.SPEECH_TOO_LONG, settled.failure)
                assertEquals(committed, source.parts.take(committed.size))
                val reserve = source.parts.drop(committed.size)
                assertEquals(2, reserve.size)
                assertTrue(kotlin.math.abs(reserve[0] - reserve[1]) <= 1)
                assertEquals(321_701, reserve.sum())
                assertEquals(source.position, source.decoded)
                val row = settled.transcripts.single()
                assertEquals(recovery.id, row.id)
                assertEquals(ConversationTranscriptStatus.INCOMPLETE, row.status)
                assertEquals((1..57).joinToString(" ") { "cue$it" }, row.original)
                assertNull(row.translation)
            }
            assertTrue(translated.isEmpty() && spoken.isEmpty())
            assertEquals(1, opens.get())
            assertTrue(pipeline.start())
            withTimeout(5_000) { next.paused.await(); pipeline.state.first { it.captureActive } }
            assertEquals(2, opens.get())
            assertTrue(pipeline.state.value.transcripts.isEmpty())
        } finally {
            resume.complete(Unit)
            pipeline.stop()
            engine.closeAndJoin()
        }
    }

    @Test fun permissionDenialRejectsLateSuccessAndQueuedAudioBeforeRecorderRelease() = runBlocking {
        for (physical in listOf(true, false)) {
            val second = CountDownLatch(1)
            val resume = CompletableDeferred<Unit>()
            val returned = CompletableDeferred<Unit>()
            val releasing = CompletableDeferred<Unit>()
            val finishRelease = CountDownLatch(1)
            val opens = AtomicInteger()
            val calls = AtomicInteger()
            val translations = AtomicInteger()
            val speeches = AtomicInteger()
            var through = 0
            fun readAudio(buffer: ShortArray): Int {
                // Three forced cuts; the second is still running when permission is lost.
                if (through == 670_013) {
                    check(second.await(5, TimeUnit.SECONDS))
                    throw SecurityException()
                }
                val count = minOf(buffer.size, 670_013 - through)
                buffer.fill(800, 0, count)
                through += count
                return count
            }
            fun holdRelease() {
                releasing.complete(Unit)
                check(finishRelease.await(5, TimeUnit.SECONDS))
            }
            val engine = if (physical) {
                conversationEngine(AndroidMicrophoneSource({ true }, AudioRecordBoundaryFactory {
                    opens.incrementAndGet()
                    Recorder(readAction = ::readAudio, releaseAction = ::holdRelease)
                }))
            } else conversationEngine(openPcm = {
                opens.incrementAndGet()
                object : ListeningPcmSource {
                    @Volatile override var isStopped = false
                    override suspend fun read(buffer: ShortArray) = readAudio(buffer)
                    override fun stop() { isStopped = true }
                    override fun release() = holdRelease()
                }
            })
            val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
            val pipeline = pipeline(engine, recognize = {
                val ordinal = calls.incrementAndGet()
                if (ordinal == 2) {
                    second.countDown()
                    withContext(NonCancellable) { resume.await() }
                    returned.complete(Unit)
                }
                RecognizedUtterance(pair, "cue$ordinal")
            }, translate = { translations.incrementAndGet(); it }, playback = { _, _, _ -> speeches.incrementAndGet() })
            try {
                assertTrue(pipeline.start())
                withTimeout(5_000) { releasing.await() }
                resume.complete(Unit)
                withTimeout(5_000) { returned.await() }
                val stopped = withTimeout(5_000) { pipeline.state.first { !it.sessionActive } }
                assertFalse(stopped.captureActive)
                assertEquals(ConversationFailure.PERMISSION_DENIED, stopped.failure)
                val row = stopped.transcripts.single()
                assertEquals(ConversationTranscriptStatus.INCOMPLETE, row.status)
                assertEquals(ConversationFailure.PERMISSION_DENIED, row.failure)
                assertEquals("cue1", row.original)
                assertNull(row.translation)
                assertEquals(2, calls.get())
                val stopping = async(start = CoroutineStart.UNDISPATCHED) { pipeline.stop() }
                assertFalse(stopping.isCompleted)
                finishRelease.countDown()
                withTimeout(5_000) { stopping.await().getOrThrow() }
                assertEquals(row, pipeline.state.value.transcripts.single())
                assertEquals(2, calls.get())
                assertEquals(0, translations.get())
                assertEquals(0, speeches.get())
                assertEquals(1, opens.get())
            } finally {
                second.countDown()
                resume.complete(Unit)
                finishRelease.countDown()
                pipeline.stop()
                engine.closeAndJoin()
            }
        }
    }

    @Test fun eofAndReadFailureDrainRetainedSpeechButPermissionLossRevokesIt() = runBlocking {
        for (failure in listOf(null, SpeechCaptureException(SpeechCaptureFailure.READ_FAILED), SecurityException())) {
            val permissionLost = failure is SecurityException
            val second = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val source = IndexedPcm { start ->
                if (start < 570_013) minOf(2_048, 570_013 - start) else {
                    withTimeout(5_000) { second.await() }
                    if (failure != null) throw failure
                    0 // EOF without a confirmed endpoint.
                }
            }
            val opens = AtomicInteger()
            val engine = conversationEngine(openPcm = { opens.incrementAndGet(); source })
            val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
            val pipeline = pipeline(engine, recognize = { part ->
                source.verify(part)
                val ordinal = source.parts.size
                if (ordinal == 2) {
                    second.complete(Unit)
                    if (permissionLost) kotlinx.coroutines.awaitCancellation()
                    resume.await()
                }
                if (ordinal > 2) assertTrue(source.released.isCompleted)
                RecognizedUtterance(pair, "cue$ordinal")
            })
            try {
                assertTrue(pipeline.start())
                withTimeout(5_000) { source.released.await() }
                if (!permissionLost) {
                    val draining = withTimeout(5_000) {
                        pipeline.state.first { it.phase == ConversationPhase.DRAINING && it.transcripts.singleOrNull()?.original == "cue1" }
                    }
                    assertEquals(ConversationFailure.CAPTURE_FAILED, draining.failure)
                    assertFalse(draining.captureActive)
                    assertEquals(listOf(160_000, 160_000), source.parts)
                    resume.complete(Unit)
                }
                val stopped = withTimeout(5_000) { pipeline.state.first { !it.sessionActive } }
                assertEquals(ConversationPhase.ERROR, stopped.phase)
                assertEquals(if (permissionLost) ConversationFailure.PERMISSION_DENIED else ConversationFailure.CAPTURE_FAILED,
                    stopped.failure)
                val row = stopped.transcripts.single()
                assertEquals(ConversationTranscriptStatus.INCOMPLETE, row.status)
                assertEquals(if (permissionLost) "cue1" else "cue1 cue2 cue3 cue4", row.original)
                assertNull(row.translation)
                assertEquals(if (permissionLost) 320_000 else 570_013, source.decoded)
                assertEquals(1, opens.get())
            } finally {
                resume.complete(Unit)
                pipeline.stop()
                engine.closeAndJoin()
            }
        }
    }

    @Test fun uncutConversationTimesOnlyTheLastSpeechSampleFromMeasuredOrEstimatedMicrophoneClock() = runBlocking {
        val speechEnd = 241_664
        val pcm = ShortArray(speechEnd + 25_600 + 512) { if (it < speechEnd) (500 + it % 997).toShort() else 0 }
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        for (measured in listOf(true, false)) {
            var through = 0
            val record = Recorder(readAction = { buffer ->
                val count = minOf(513, pcm.size - through)
                pcm.copyInto(buffer, 0, through, through + count)
                through += count
                count
            }, timestamp = { anchor ->
                anchor.framePosition = through + 1_024L
                anchor.nanoTime = 5_000_000_000L + anchor.framePosition * 62_500
                measured
            })
            val microphone = AndroidMicrophoneSource({ true }, AudioRecordBoundaryFactory { record }) {
                8_000_000_000L + through * 62_500L
            }
            val engine = conversationEngine(microphone)
            val expectedEnd = (if (measured) 5_000_000_000L else 8_000_000_000L) + speechEnd * 62_500L
            val joined = mutableListOf<Pair<SpeechSegment, SpeechSegment>>()
            val pipeline = pipeline(engine, recognize = { error("Unexpected fragment") }, recognizeJoined = { first, second ->
                joined += first to second
                RecognizedUtterance(pair, "Complete")
            }, translate = { "Целиком" }, playback = { _, _, onStarted ->
                onStarted(SpeechPlaybackStart(expectedEnd + 123_000_001L, true))
            })
            try {
                assertTrue(pipeline.start())
                val resumed = withTimeout(5_000) { pipeline.state.first { it.captureActive && it.transcripts.isNotEmpty() } }
                val (first, second) = joined.single()
                assertArrayEquals(pcm.copyOf(160_000), first.copyPcm())
                assertArrayEquals(pcm.copyOfRange(160_000, speechEnd + 6_400), second.copyPcm())
                assertNull(first.speechEndNanos)
                assertFalse(first.speechEndMeasured)
                assertEquals(expectedEnd, second.speechEndNanos)
                assertEquals(measured, second.speechEndMeasured)
                val row = resumed.transcripts.single()
                assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
                assertEquals(124L, row.latencyMillis)
                assertEquals(measured, row.latencyMeasured)
            } finally {
                pipeline.stop()
                engine.closeAndJoin()
            }
        }
    }

    private fun conversationPcm(speechEnd: Int = 196_608) = ShortArray(speechEnd + 32_768) {
        when (it) {
            in 112_640 until 131_840, in speechEnd until speechEnd + 25_600 + 512 -> 0
            else -> (500 + it % 997).toShort()
        }
    }

    /** Pause the reader itself after the cut; resume or fail it independently of recognition. */
    private class PacedPcm(
        private val pcm: ShortArray,
        private val pauseAt: Int = 167_936,
        private val releaseFailure: Throwable? = null,
    ) : ListeningPcmSource {
        val paused = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        @Volatile override var isStopped = false
            private set
        var position = 0
            private set

        override suspend fun read(buffer: ShortArray): Int {
            if (position == pauseAt) {
                paused.complete(Unit)
                resume.await()
            }
            if (isStopped) return 0
            val end = minOf(position + buffer.size, if (position < pauseAt) pauseAt else pcm.size)
            check(end > position) { "Reader continued past the supplied PCM" }
            pcm.copyInto(buffer, 0, position, end)
            val count = end - position
            position = end
            return count
        }

        override fun stop() {
            isStopped = true
            resume.complete(Unit)
        }

        override fun release() {
            check(released.complete(Unit))
            if (releaseFailure != null) throw releaseFailure
        }
    }

    private fun conversationEngine(
        microphone: AndroidMicrophoneSource = AndroidMicrophoneSource({ false }, AudioRecordBoundaryFactory {
            error("Injected PCM must not open a microphone")
        }),
        openPcm: (() -> ListeningPcmSource)? = null,
        closeVad: () -> Unit = {},
    ) = TinyAsrSpeechCaptureEngine(
        microphone, { error("Conversation must not use native segment callbacks") },
        openPcm = openPcm,
        createConversationSegmenter = { clock ->
            // Score the whole shift: the 1.2 s pause ends halfway through a 512-sample frame.
            ConversationSpeechSegmenter(.5f, 4_000, 11_200, { frame ->
                if ((0 until 512).any { frame[it] > 0f }) 1f else 0f
            }, clock, closeVad)
        },
    )

    @Test fun cancellationBeforeFirstDispatchReleasesMicrophoneAndSegmenter() = runTest {
        val record = Recorder()
        val source = AndroidMicrophoneSource({ true }, AudioRecordBoundaryFactory { record })
        val segmenter = Segmenter { assertEquals(1, record.releases.get()) }
        val engine = TinyAsrSpeechCaptureEngine(
            source, { segmenter }, readerDispatcher = StandardTestDispatcher(testScheduler),
        )
        val observer = Observer()
        engine.start(observer)
        assertTrue(record.isRecording)
        engine.close()
        assertFalse(record.isRecording)
        assertEquals(0, record.releases.get())
        assertEquals(0, segmenter.closes.get())
        assertEquals(SpeechCaptureFailure.MICROPHONE_UNAVAILABLE,
            assertThrows(SpeechCaptureException::class.java) { source.open() }.reason)

        // The reader was cancelled while still queued. Its finally block must still run.
        engine.closeAndJoin()
        assertEquals(0, record.reads.get())
        assertEquals(1, record.releases.get())
        assertEquals(1, segmenter.closes.get())
        assertFalse(observer.live.isCompleted)
        assertTrue(observer.final.isEmpty())

        val next = source.open()
        try {
            engine.closeAndJoin()
            assertTrue(record.isRecording)
            assertEquals(1, record.releases.get())
            assertEquals(1, segmenter.closes.get())
            assertEquals(SpeechCaptureFailure.MICROPHONE_UNAVAILABLE,
                assertThrows(SpeechCaptureException::class.java) { source.open() }.reason)
        } finally {
            next.release()
        }
    }

    @Test fun failedRecorderReleaseBlocksRecognitionAndRemainsVisibleAfterReaderCompletes() = runBlocking {
        val enteredRelease = CompletableDeferred<Unit>()
        val finishRelease = CountDownLatch(1)
        val recorderFailure = IllegalStateException("Recorder release failed")
        val segmenterFailure = IllegalStateException("VAD release failed")
        val record = Recorder {
            enteredRelease.complete(Unit)
            check(finishRelease.await(5, TimeUnit.SECONDS))
            throw recorderFailure
        }
        val segmenter = Segmenter(closeAction = { throw segmenterFailure })
        val engine = engine(record, segmenter)
        var recognitionCalls = 0
        val pipeline = pipeline(engine, recognize = {
            recognitionCalls++
            error("Recognition must not run with uncertain microphone ownership")
        })
        try {
            assertTrue(pipeline.start())
            withTimeout(5_000) { pipeline.state.first { it.captureActive } }
            record.emit.set(true)
            withTimeout(5_000) { enteredRelease.await() }
            assertFalse(pipeline.state.value.captureActive)
            assertEquals(0, recognitionCalls)
            assertFalse(pipeline.start())
            assertEquals(1, record.opens.get())
            assertEquals(0, segmenter.closes.get())

            finishRelease.countDown()
            val failed = withTimeout(5_000) { pipeline.state.first { !it.sessionActive } }
            assertEquals(ConversationFailure.CAPTURE_FAILED, failed.failure)
            assertTrue(failed.transcripts.isEmpty())
            assertSame(recorderFailure, pipeline.stop().exceptionOrNull())
            assertSame(segmenterFailure, recorderFailure.suppressed.single())
            assertSame(recorderFailure, runCatching { pipeline.start() }.exceptionOrNull())
            assertSame(recorderFailure, runCatching { engine.stop(false) }.exceptionOrNull())
            assertSame(recorderFailure, runCatching { engine.start(Observer()) }.exceptionOrNull())
            assertSame(recorderFailure, runCatching { engine.closeAndJoin() }.exceptionOrNull())
            assertEquals(0, recognitionCalls)
            assertEquals(1, record.opens.get())
            assertEquals(1, record.releases.get())
            assertEquals(1, segmenter.closes.get())
            assertEquals(0, segmenter.flushes)
        } finally {
            finishRelease.countDown()
            pipeline.stop()
            runCatching { engine.closeAndJoin() }
        }
        Unit
    }

    @Test fun freshRecorderThatDoesNotEnterRecordingStateCannotReopenAfterCompletedTurn() = runBlocking {
        val first = Recorder()
        val stopped = Recorder(startSucceeds = false)
        val attempts = AtomicInteger()
        val firstSegmenter = Segmenter()
        val nextSegmenter = Segmenter()
        val engine = TinyAsrSpeechCaptureEngine(
            AndroidMicrophoneSource({ true }, AudioRecordBoundaryFactory {
                if (attempts.getAndIncrement() == 0) first else stopped
            }),
            { if (attempts.get() == 0) firstSegmenter else nextSegmenter },
        )
        val recognized = mutableListOf<SpeechSegment>()
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        val pipeline = pipeline(engine, recognize = { segment ->
            recognized.add(segment)
            RecognizedUtterance(pair, "Good morning.")
        }, translate = { "Доброе утро." })
        val resumed = AtomicBoolean()
        val states = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            pipeline.state.collect { state ->
                if (state.captureActive && state.transcripts.isNotEmpty()) resumed.set(true)
            }
        }
        try {
            assertTrue(pipeline.start())
            val active = withTimeout(5_000) { pipeline.state.first { it.captureActive } }
            assertEquals(ConversationPhase.LISTENING, active.phase)
            assertTrue(first.isRecording)

            first.emit.set(true)
            val terminal = withTimeout(5_000) { pipeline.state.first { !it.sessionActive } }
            assertEquals(ConversationFailure.MICROPHONE_UNAVAILABLE, terminal.failure)
            assertEquals(ConversationPhase.ERROR, terminal.phase)
            assertFalse(terminal.captureActive)
            assertFalse("The finished turn must not be followed by an active cue", resumed.get())
            val completed = terminal.transcripts.single()
            assertEquals(ConversationTranscriptStatus.COMPLETE, completed.status)
            assertEquals("Доброе утро.", completed.translation)
            assertEquals(listOf(firstSegmenter.live), recognized)
            assertEquals("No automatic retry after the failed reopening", 2, attempts.get())
            assertEquals(1, first.releases.get())
            assertEquals(1, stopped.opens.get())
            assertEquals(1, stopped.releases.get())
            assertEquals(0, stopped.reads.get())
            assertEquals(1, nextSegmenter.closes.get())
            assertTrue(pipeline.stop().isSuccess)
        } finally {
            states.cancel()
            pipeline.stop()
            engine.closeAndJoin()
        }
    }

    @Test fun cancelledReadStillFlushesPartialPcmAndReportsOnlyTheScoringFailure() = runBlocking {
        for (failScore in listOf(false, true)) {
            val waiting = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val released = AtomicInteger()
            val input = object : ListeningPcmSource {
                var first = true
                override val isStopped get() = stopped.isCompleted
                override suspend fun read(buffer: ShortArray): Int {
                    if (first) { first = false; buffer[0] = 1; return 1 }
                    waiting.complete(Unit)
                    stopped.await()
                    throw CancellationException("Read interrupted by Stop")
                }
                override fun stop() { stopped.complete(Unit) }
                override fun release() { released.incrementAndGet() }
            }
            val engine = TinyAsrSpeechCaptureEngine(AndroidMicrophoneSource({ true }, AudioRecordBoundaryFactory { error("No device") }),
                { ListeningSegmenter(.5f, 1, 512, { if (failScore) error("Final VAD score") else 1f }, release = {}) },
                openPcm = { input })
            val failures = mutableListOf<SpeechCaptureFailure>()
            try {
                engine.start(object : SpeechCaptureListener {
                    override fun onSegment(segment: SpeechSegment) = error("Expected only a terminal tail")
                    override fun onFailure(reason: SpeechCaptureFailure) { failures += reason }
                })
                withTimeout(5_000) { waiting.await() }
                val tail = withTimeout(5_000) { engine.stop(flush = true) }
                if (failScore) {
                    assertNull(tail)
                    assertEquals(listOf(SpeechCaptureFailure.READ_FAILED), failures)
                } else {
                    assertArrayEquals(shortArrayOf(1), requireNotNull(tail).copyPcm())
                    assertTrue(failures.isEmpty())
                }
                assertEquals(1, released.get())
            } finally { engine.closeAndJoin() }
        }
    }

    @Test fun listeningStopDeliversFinalEmissionsInOrderThenReturnsTail() = runBlocking {
        val record = Recorder()
        val segmenter = Segmenter()
        val engine = engine(record, segmenter)
        val observer = Observer()
        try {
            engine.start(observer)
            record.emit.set(true)
            assertSame(segmenter.live, withTimeout(5_000) { observer.live.await() })
            val tail = engine.stop(flush = true)
            assertEquals(segmenter.final.dropLast(1), observer.final)
            assertSame(segmenter.final.last(), tail)
            assertNull(engine.stop(flush = true))
            assertEquals(1, record.releases.get())
            assertEquals(1, segmenter.closes.get())
            assertEquals(1, segmenter.flushes)
        } finally {
            engine.closeAndJoin()
        }
    }

    private fun engine(record: Recorder, segmenter: Segmenter) = TinyAsrSpeechCaptureEngine(
        AndroidMicrophoneSource({ true }, AudioRecordBoundaryFactory { record }),
        { segmenter },
    )

    private fun CoroutineScope.pipeline(
        engine: TinyAsrSpeechCaptureEngine,
        recognize: suspend (SpeechSegment) -> ConversationRecognitionResult,
        translate: (String) -> String = { error("Unexpected translation") },
        playback: (suspend (LanguageId, String, (SpeechPlaybackStart) -> Unit) -> Unit)? = null,
        recognizeJoined: (SpeechSegment, SpeechSegment) -> ConversationRecognitionResult = { _, _ -> error("Unexpected joined input") },
        supportsJoined: Boolean = true,
    ): ConversationPipeline {
        val recognition = object : ConversationRecognitionEngineWithParts {
            override val readinessState = MutableStateFlow(SpeechRecognitionReadiness.READY)
            override suspend fun readiness() = readinessState.value
            override suspend fun prepare() = Unit
            override suspend fun install() = Unit
            override suspend fun recognize(segment: SpeechSegment) = recognize.invoke(segment)
            override suspend fun recognizePart(segment: SpeechSegment) = recognize.invoke(segment)
            override suspend fun recognizeJoined(first: SpeechSegment, second: SpeechSegment) = recognizeJoined.invoke(first, second)
            override fun close() = Unit
        }
        val models = object : ConversationModelRepository {
            override val models = MutableStateFlow(emptyList<SpeechModelStatus>())
            override val downloadPackages = models
            override suspend fun isConversationReady() = true
            override suspend fun install() = Unit
            override fun close() = Unit
        }
        val translation = object : TranslationEngine {
            override val preparation = MutableStateFlow(TranslationPreparationState(TranslationPreparationPhase.READY))
            override suspend fun prepare() = ModelAvailability.READY
            override suspend fun modelAvailability() = ModelAvailability.READY
            override suspend fun translate(pair: LanguagePair, text: String) = translate.invoke(text)
            override fun close() = Unit
        }
        val output = object : ConversationSpeechOutput {
            override suspend fun readiness(): SpeechOutputReadiness {
                checkNotNull(playback)
                return SpeechOutputReadiness.READY
            }
            override suspend fun prepare() { checkNotNull(playback) }
            override suspend fun speak(language: LanguageId, text: String, onPlaybackStarted: (SpeechPlaybackStart) -> Unit) =
                checkNotNull(playback).invoke(language, text, onPlaybackStarted)
            override fun interruptCurrent() = Unit
            override fun throwIfReleaseFailed() = Unit
            override fun close() = Unit
        }
        val selected = if (supportsJoined) recognition else object : ConversationRecognitionEngine by recognition {}
        return ConversationPipeline(engine, selected, models, translation, output, this, speechOutputEnabled = playback != null)
    }

    private class Recorder(
        private val startSucceeds: Boolean = true,
        private val readAction: ((ShortArray) -> Int)? = null,
        private val timestamp: ((CaptureAudioTimestamp) -> Boolean)? = null,
        private val releaseAction: () -> Unit = {},
    ) : AudioRecordBoundary {
        val opens = AtomicInteger()
        val releases = AtomicInteger()
        val reads = AtomicInteger()
        val emit = AtomicBoolean()
        override val isInitialized = true
        @Volatile override var isRecording = false
            private set
        override fun startRecording() { opens.incrementAndGet(); isRecording = startSucceeds }
        override fun read(buffer: ShortArray): Int {
            reads.incrementAndGet()
            return readAction?.invoke(buffer) ?: if (emit.getAndSet(false)) 1 else 0
        }
        override fun captureTimestamp(timestamp: CaptureAudioTimestamp) = this.timestamp?.invoke(timestamp) == true
        override fun stop() { isRecording = false }
        override fun release() { releases.incrementAndGet(); releaseAction() }
    }

    private class Segmenter(private val closeAction: () -> Unit = {}) : PcmSegmenter {
        val live = SpeechSegment.fromPcm(shortArrayOf(1))
        val final = (2..4).map { SpeechSegment.fromPcm(shortArrayOf(it.toShort())) }
        val closes = AtomicInteger()
        var flushes = 0
        override fun accept(input: ShortArray, offset: Int, count: Int, onSegment: (SpeechSegment) -> Unit) = onSegment(live)
        override fun flush(onSegment: (SpeechSegment) -> Unit) { flushes++; final.forEach(onSegment) }
        override fun close() { closes.incrementAndGet(); closeAction() }
    }

    private class Observer : SpeechCaptureListener {
        val live = CompletableDeferred<SpeechSegment>()
        val final = mutableListOf<SpeechSegment>()
        override fun onSegment(segment: SpeechSegment) { live.complete(segment) }
        override fun onFinalSegment(segment: SpeechSegment) { final.add(segment) }
        override fun onFailure(reason: SpeechCaptureFailure) = error("Unexpected capture failure: $reason")
    }
}
