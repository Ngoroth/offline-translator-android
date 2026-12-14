package io.github.ngoroth.offlinetranslator.sherpa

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

class SherpaSpeechCaptureEngineTest {
    @Test fun stopBetweenIdleSelectionAndWaitDrainsTheSubTickTail() = kotlinx.coroutines.runBlocking {
        for (flush in listOf(true, false)) {
            val observeIdle = java.util.concurrent.atomic.AtomicBoolean()
            val gap = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = java.util.concurrent.CountDownLatch(1)
            val listener = StreamResult()
            val pair = listener.pair
            val observer = io.github.ngoroth.offlinetranslator.core.ListeningStreamObserver { name, _ ->
                if (name == "awaitPcm" && observeIdle.compareAndSet(true, false)) {
                    gap.complete(Unit)
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                }
            }
            testStream(this, listener, observer) { start, count ->
                WhisperWindow(start, start + count, pair, emptyList(), "Keep the tail.", 0, false)
            }.use { stream ->
                try {
                    observeIdle.set(true)
                    stream.accept(ShortArray(512) { 1 }, 512)
                    kotlinx.coroutines.withTimeout(5_000) { gap.await() }
                    val stopping = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        stream.finish(flush)
                    }
                    release.countDown()
                    kotlinx.coroutines.withTimeout(5_000) { stopping.await() }
                } finally { release.countDown() }
            }
            assertEquals(if (flush) listOf("Keep the tail.") else emptyList(), listener.finals)
            assertNull(listener.missing)
        }
    }

    @Test fun silenceDoesNotConsumeTheRingOrBecomeSource() = kotlinx.coroutines.runBlocking {
        val listener = StreamResult()
        val windows = java.util.concurrent.CopyOnWriteArrayList<LongRange>()
        val idle = mutableListOf<LongRange>()
        val observer = io.github.ngoroth.offlinetranslator.core.ListeningStreamObserver { name, fields ->
            if (name == "idlePcm") idle += (fields.getValue("startSample") as Long) until (fields.getValue("endSample") as Long)
        }
        val silence = ShortArray(512)
        val leading = 1_025L * silence.size
        testStream(this, listener, observer) { start, count ->
            windows += start until start + count
            WhisperWindow(start, start + count, listener.pair, emptyList(), "Only spoken text.", 0, false)
        }.use { stream ->
            repeat(1_025) { stream.accept(silence, silence.size) }
            stream.accept(ShortArray(1_024) { 1 }, 1_024)
            repeat(30) { stream.accept(silence, silence.size) }
            stream.finish(true)
        }
        assertEquals(listOf(leading until leading + 1_024 + 11_264), windows)
        assertEquals(0L, idle.first().first)
        assertEquals(leading + 1_024 + 30 * 512 - 1, idle.last().last)
        assertEquals(listOf("Only spoken text."), listener.finals)
        assertNull(listener.missing)
    }

    @Test fun rejectedStopBlockCountsItsExactInterval() = kotlinx.coroutines.runBlocking {
        val listener = StreamResult(admit = false)
        testStream(this, listener, null) { start, count ->
            WhisperWindow(start, start + count, listener.pair, emptyList(), "Rejected tail.", 0, false)
        }.use { stream ->
            stream.accept(ShortArray(2_048) { 1 }, 2_048)
            stream.finish(true)
        }
        assertEquals(listOf("Rejected tail."), listener.attempts)
        assertTrue(listener.finals.isEmpty())
        assertEquals(2_048L, listener.missing)
    }

    @Test fun streamStopsAtStalledNativeCeilingWithoutReplayingOrLosingAdmittedFinal() = kotlinx.coroutines.runBlocking {
        val listener = StreamResult()
        val events = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val windows = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val observer = ListeningStreamObserver { event, fields ->
            when (event) {
                "closure", "agreement" -> events.trySend(event)
                "streamRejected" -> events.trySend(fields.getValue("reason").toString())
                else -> Unit
            }
        }
        suspend fun event() = kotlinx.coroutines.withTimeout(5_000) { events.receive() }
        testStream(this, listener, observer) { start, count ->
            windows += count
            WhisperWindow(start, start + count, listener.pair, emptyList(), "Keep the spoken cue.", 0, false)
        }.use { stream ->
            stream.accept(ShortArray(512) { 1 }, 512)
            stream.accept(ShortArray(11_264), 11_264)
            assertEquals("agreement", event())
            assertEquals("closure", event())
            stream.accept(ShortArray(192_000) { 1 }, 192_000)
            repeat(7) { assertEquals("agreement", event()) }
            stream.accept(ShortArray(512) { 1 }, 512)
            assertEquals("STALLED", event())
            stream.finish(true)
        }
        assertEquals(listOf(11_776, 48_000, 72_000, 96_000, 120_000, 144_000, 168_000, 192_000), windows)
        assertEquals(listOf("Keep the spoken cue."), listener.finals)
        assertEquals(192_512L, listener.missing)
    }

    @Test fun streamRecoversAcrossLargerWindowsAndStopsWithTheUntimedCueOnce() = kotlinx.coroutines.runBlocking {
        val cue = "Please wait at Platform 6, but do not board at Platform 4."
        for (growth in listOf(true, false)) {
            val listener = StreamResult()
            val results = kotlinx.coroutines.channels.Channel<Pair<Long, Long>>(4)
            val observer = ListeningStreamObserver { event, fields ->
                if (event == "agreement") results.trySend(fields.getValue("covered") as Long to fields.getValue("settled") as Long)
            }
            val windows = java.util.concurrent.CopyOnWriteArrayList<Long>()
            testStream(this, listener, observer) { start, count ->
                val end = start + count
                windows += end
                val aligned = end == 72_857L || end == 96_921L
                val text = when (end) {
                    48_640L -> cue.replace("Platform 4", "Platform 6")
                    else -> cue
                }
                WhisperWindowNativeResult(text.encodeToByteArray(), "en".encodeToByteArray(),
                    floatArrayOf(0f), floatArrayOf(if (aligned) 4.46f else 7f),
                    arrayOf(" $text".encodeToByteArray()), false).align(listener.pair, start, count)
            }.use { stream ->
                stream.accept(ShortArray(512), 512)
                var offset = 512
                val checkpoints = if (growth) listOf(48_640, 72_857, 96_921) else listOf(48_640)
                for (checkpoint in checkpoints) {
                    val size = checkpoint - offset
                    stream.accept(ShortArray(size) { 1 }, size)
                    offset = checkpoint
                    val (covered, settled) = kotlinx.coroutines.withTimeout(5_000) { results.receive() }
                    assertEquals(checkpoint.toLong(), covered)
                    assertEquals(if (checkpoint == 96_921) 71_872L else 0L, settled)
                }
                if (!growth) {
                    val size = 67_737 - offset
                    stream.accept(ShortArray(size) { 1 }, size)
                }
                stream.finish(true)
                assertEquals(if (growth) checkpoints.map(Int::toLong) else listOf(48_640L, 67_737L), windows)
                assertEquals(listOf(cue), listener.finals)
                assertNull(listener.missing)
            }
        }
    }

    private class StreamResult(private val admit: Boolean = true) :
        io.github.ngoroth.offlinetranslator.core.ListeningStreamCaptureListener {
        val pair = io.github.ngoroth.offlinetranslator.core.LanguagePair(
            io.github.ngoroth.offlinetranslator.core.LanguageId("en"), io.github.ngoroth.offlinetranslator.core.LanguageId("ru"))
        val attempts = mutableListOf<String>()
        val finals = mutableListOf<String>()
        var missing: Long? = null
        override fun onSegment(segment: SpeechSegment) = error("Unexpected legacy segment")
        override fun onFailure(reason: SpeechCaptureFailure) = error(reason)
        override fun refreshListeningBlock(block: io.github.ngoroth.offlinetranslator.core.ListeningBlock?, hasHeadroom: () -> Boolean) = Unit
        override fun closeListeningBlock(block: io.github.ngoroth.offlinetranslator.core.ListeningBlock): Boolean {
            attempts += block.text
            if (admit) finals += block.text
            return admit
        }
        override fun failListeningStream(error: io.github.ngoroth.offlinetranslator.core.SpeechPipelineError, unprocessedSamples: Long) {
            missing = unprocessedSamples
        }
    }

    private fun testStream(
        scope: kotlinx.coroutines.CoroutineScope,
        listener: StreamResult,
        observer: io.github.ngoroth.offlinetranslator.core.ListeningStreamObserver?,
        decode: (Long, Int) -> WhisperWindow,
    ) = ListeningStreamIngress(scope, listener.pair, listener, observer,
        ListeningEndpointDetector(.5f, 512, 11_200, { samples -> if (samples.last() > 0f) 1f else 0f }, {}),
        { _, start, count -> decode(start, count) }, {})

    @Test fun fullQueueStopAccountsForRejectedPcmAndDrainsFourFinalsInOrder() = kotlinx.coroutines.runBlocking {
        val pair = LanguagePair(LanguageId("en"), LanguageId("ru"))
        val held = kotlinx.coroutines.CompletableDeferred<Unit>()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val closed = kotlinx.coroutines.channels.Channel<Unit>(4)
        val gap = kotlinx.coroutines.CompletableDeferred<Long>()
        lateinit var ingress: ListeningStreamIngress
        val scope = this
        val capture = object : SpeechCaptureEngine {
            override suspend fun start(listener: SpeechCaptureListener) {
                ingress = ListeningStreamIngress(scope, pair, listener as ListeningStreamCaptureListener,
                    ListeningStreamObserver { event, fields ->
                        if (event == "closure") check(closed.trySend(Unit).isSuccess)
                        if (event == "audioGap") gap.complete(fields.getValue("unprocessed") as Long)
                    }, ListeningEndpointDetector(.5f, 512, 11_200, { if (it.last() > 0f) 1f else 0f }, {}),
                    { pcm, start, count ->
                        WhisperWindow(start, start + count, pair, emptyList(),
                            "Source ${(pcm[0] * 32768).toInt()}.", 0, false)
                    }, {})
            }
            override fun interruptCurrent() = Unit
            override suspend fun stop(flush: Boolean): SpeechSegment? {
                ingress.finish(flush)
                return null
            }
            override fun close() = Unit
        }
        val models = object : SpeechModelRepository {
            override val models = kotlinx.coroutines.flow.MutableStateFlow(emptyList<SpeechModelStatus>())
            override suspend fun isReady(pair: LanguagePair) = true
            override suspend fun install() = Unit
            override fun close() = Unit
        }
        val recognition = object : SpeechRecognitionEngine {
            override suspend fun recognize(pair: LanguagePair, segment: SpeechSegment): String = error("Already decoded")
            override fun close() = Unit
        }
        val translation = object : TranslationEngine {
            override val preparation = kotlinx.coroutines.flow.MutableStateFlow(TranslationPreparationState(TranslationPreparationPhase.READY))
            override suspend fun modelAvailability() = ModelAvailability.READY
            override suspend fun prepare() = ModelAvailability.READY
            override suspend fun translate(pair: LanguagePair, text: String): String {
                if (text == "Source 1.") {
                    entered.complete(Unit)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        kotlinx.coroutines.withTimeout(5_000) { held.await() }
                    }
                }
                return "$text translated"
            }
            override fun close() = Unit
        }
        val pipeline = SpeechToTextPipeline(capture, recognition, models, translation, this,
            policy = SpeechSegmentPolicy.Listening, listeningStream = true)
        try {
            assertTrue(pipeline.start(pair))
            for (id in 1..4) {
                ingress.accept(ShortArray(1_024) { id.toShort() }, 1_024)
                ingress.accept(ShortArray(11_264), 11_264)
                kotlinx.coroutines.withTimeout(5_000) { closed.receive() }
                if (id == 1) kotlinx.coroutines.withTimeout(5_000) { entered.await() }
            }
            assertEquals(3, pipeline.state.value.queuedSegments)
            ingress.accept(ShortArray(512) { 5 }, 512)
            kotlinx.coroutines.withTimeout(5_000) { pipeline.stop() }
            assertEquals(512L, gap.await())
            assertTrue(pipeline.state.value.queueOverflow)
            assertTrue(pipeline.state.value.transcripts.none { it.status == SpeechTranscriptStatus.COMPLETE })
            held.complete(Unit)
            val final = kotlinx.coroutines.withTimeout(5_000) { pipeline.state.first { !it.sessionActive } }
            assertEquals((1..4).map { "Source $it. translated" }, final.transcripts.map { it.translation })
        } finally {
            held.complete(Unit)
            pipeline.clear()
            ingress.close()
        }
    }

    @Test fun sourceCapStopsAndReportsExactlyTheUnadmittedSuffix() = kotlinx.coroutines.runBlocking {
        val listener = StreamResult()
        val stopped = kotlinx.coroutines.CompletableDeferred<Unit>()
        val refreshes = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val retained = "a".repeat(512) + "b".repeat(512)
        val callbacks = object : io.github.ngoroth.offlinetranslator.core.ListeningStreamCaptureListener by listener {
            override fun refreshListeningBlock(block: io.github.ngoroth.offlinetranslator.core.ListeningBlock?, hasHeadroom: () -> Boolean) {
                refreshes.trySend(Unit)
            }
        }
        ListeningStreamIngress(this, listener.pair, callbacks, null,
            ListeningEndpointDetector(.5f, 512, 11_200, { 1f }, {}), { _, start, count ->
                val end = start + count
                val spans = buildList {
                    if (start <= 12_000) add(WhisperAlignedSpan(12_000, 20_000, "a".repeat(512)))
                    if (start <= 21_000) add(WhisperAlignedSpan(21_000, 35_000, "b".repeat(512)))
                    if (end > 60_000) add(WhisperAlignedSpan(45_000, 60_000, "c"))
                }
                WhisperWindow(start, end, listener.pair, spans, "", spans.size, false)
            }, { stopped.complete(Unit) }).use { stream ->
            stream.accept(ShortArray(48_000) { 1 }, 48_000)
            kotlinx.coroutines.withTimeout(5_000) { refreshes.receive() }
            repeat(2) { index ->
                stream.accept(ShortArray(24_000) { 1 }, 24_000)
                kotlinx.coroutines.withTimeout(5_000) { if (index == 0) refreshes.receive() else stopped.await() }
            }
            stream.finish(true)
        }
        assertEquals(listOf(retained), listener.finals)
        assertEquals(61_000L, listener.missing)
    }

    @Test fun blockedDecodeCatchesUpFromOldestPcmAndStopDrainsWithoutRedecode() = kotlinx.coroutines.runBlocking {
        val pair = io.github.ngoroth.offlinetranslator.core.LanguagePair(
            io.github.ngoroth.offlinetranslator.core.LanguageId("en"), io.github.ngoroth.offlinetranslator.core.LanguageId("ru"))
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val refreshed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val requests = java.util.concurrent.CopyOnWriteArrayList<LongRange>()
        val closed = mutableListOf<String>()
        val listener = object : io.github.ngoroth.offlinetranslator.core.ListeningStreamCaptureListener {
            override fun onSegment(segment: SpeechSegment) = error("Unexpected legacy segment")
            override fun onFailure(reason: SpeechCaptureFailure) = error(reason)
            override fun failListeningStream(error: io.github.ngoroth.offlinetranslator.core.SpeechPipelineError, unprocessedSamples: Long) =
                fail("$error lost $unprocessedSamples samples")
            override fun closeListeningBlock(block: io.github.ngoroth.offlinetranslator.core.ListeningBlock) = closed.add(block.text)
            override fun refreshListeningBlock(block: io.github.ngoroth.offlinetranslator.core.ListeningBlock?, hasHeadroom: () -> Boolean) {
                if (block != null) refreshed.complete(Unit)
            }
        }
        val input = ShortArray(144_000) { (1 + it % 997).toShort() }
        ListeningStreamIngress(this, pair, listener, null, ListeningEndpointDetector(.5f, 512, 11_200, { 1f }, {}), {
            pcm, start, count ->
            requests += start until start + count
            for (i in 0 until count) assertEquals(input[(start + i).toInt()] / 32768f, pcm[i], 0f)
            if (start + count == 48_000L) {
                entered.complete(Unit)
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            }
            WhisperWindow(start, start + count, pair, buildList {
                if (start == 0L) add(WhisperAlignedSpan(0, 20_000, "Wait here."))
                add(WhisperAlignedSpan(22_000, 40_000, if (start == 0L) " Only until called." else "Only until called."))
            }, if (count > 48_000) " Then turn left" else "", if (start == 0L) 2 else 1, false)
        }, { fail("Input stopped unexpectedly") }).use { stream ->
            try {
                stream.accept(input, 48_000)
                kotlinx.coroutines.withTimeout(5_000) { entered.await() }
                val continuation = input.copyOfRange(48_000, input.size)
                stream.accept(continuation, continuation.size)
            } finally { release.countDown() }
            kotlinx.coroutines.withTimeout(5_000) { refreshed.await() }
            stream.finish(true)
        }
        assertEquals(listOf(0L until 48_000L, 0L until 72_000L) + (96_000L..144_000L step 24_000).map { 16_000L until it }, requests)
        assertEquals(listOf("Wait here. Only until called. Then turn left"), closed)
    }

    @Test fun liveReserveCountsRetainedPcmAndRecoversWhileRecognitionContinues() = kotlinx.coroutines.runBlocking {
        val listener = StreamResult()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val observations = kotlinx.coroutines.channels.Channel<Pair<Long, Boolean>>(16)
        var through = 0L
        val callback = object : ListeningStreamCaptureListener by listener {
            override fun refreshListeningBlock(block: ListeningBlock?, hasHeadroom: () -> Boolean) {
                if (block != null) check(observations.trySend(through to hasHeadroom()).isSuccess)
            }
        }
        ListeningStreamIngress(this, listener.pair, callback, null,
            ListeningEndpointDetector(.5f, 512, 11_200, { 1f }, {}), { _, start, count ->
                through = start + count
                if (through == 48_000L) {
                    entered.complete(Unit)
                    Thread.sleep(1_750)
                }
                val spans = (0L until through step 12_000L).filter { it >= start && it + 10_000 < through }
                    .map { WhisperAlignedSpan(it, it + 10_000, if (it == start) "Cue${it}." else " Cue${it}.") }
                WhisperWindow(start, through, listener.pair, spans, "", spans.size, false)
            }, {}).use { stream ->
            stream.accept(ShortArray(48_000) { 1 }, 48_000)
            kotlinx.coroutines.withTimeout(5_000) { entered.await() }
            stream.accept(ShortArray(302_000) { 1 }, 302_000)
            assertEquals(72_000L to false, kotlinx.coroutines.withTimeout(5_000) { observations.receive() })
            assertEquals(96_000L to false, kotlinx.coroutines.withTimeout(5_000) { observations.receive() })
            assertEquals(120_000L to true, kotlinx.coroutines.withTimeout(5_000) { observations.receive() })
            stream.finish(true)
        }
        assertNull(listener.missing)
    }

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
        val engine = SherpaSpeechCaptureEngine(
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
    ) = SherpaSpeechCaptureEngine(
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
        val engine = SherpaSpeechCaptureEngine(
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
        val engine = SherpaSpeechCaptureEngine(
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
            val engine = SherpaSpeechCaptureEngine(AndroidMicrophoneSource({ true }, AudioRecordBoundaryFactory { error("No device") }),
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

    private fun engine(record: Recorder, segmenter: Segmenter) = SherpaSpeechCaptureEngine(
        AndroidMicrophoneSource({ true }, AudioRecordBoundaryFactory { record }),
        { segmenter },
    )

    private fun CoroutineScope.pipeline(
        engine: SherpaSpeechCaptureEngine,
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
            override suspend fun isConversationReady(speechOutputRequired: Boolean) = true
            override suspend fun install(speechOutputRequired: Boolean) = Unit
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
