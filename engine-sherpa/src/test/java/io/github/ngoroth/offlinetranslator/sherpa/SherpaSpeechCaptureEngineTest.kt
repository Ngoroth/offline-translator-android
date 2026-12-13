package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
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
        recognize: (SpeechSegment) -> ConversationRecognitionResult,
        translate: () -> String = { error("Unexpected translation") },
    ): ConversationPipeline {
        val recognition = object : ConversationRecognitionEngine {
            override val readinessState = MutableStateFlow(SpeechRecognitionReadiness.READY)
            override suspend fun readiness() = readinessState.value
            override suspend fun prepare() = Unit
            override suspend fun install() = Unit
            override suspend fun recognize(segment: SpeechSegment) = recognize.invoke(segment)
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
            override suspend fun translate(pair: LanguagePair, text: String) = translate.invoke()
            override fun close() = Unit
        }
        val output = object : ConversationSpeechOutput {
            override suspend fun readiness(): SpeechOutputReadiness = error("Unexpected output readiness")
            override suspend fun prepare(): Unit = error("Unexpected output preparation")
            override suspend fun speak(language: LanguageId, text: String, onPlaybackStarted: (SpeechPlaybackStart) -> Unit) =
                error("Unexpected playback")
            override fun interruptCurrent() = Unit
            override fun throwIfReleaseFailed() = Unit
            override fun close() = Unit
        }
        return ConversationPipeline(engine, recognition, models, translation, output, this, speechOutputEnabled = false)
    }

    private class Recorder(
        private val startSucceeds: Boolean = true,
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
            return if (emit.getAndSet(false)) 1 else 0
        }
        override fun captureTimestamp(timestamp: CaptureAudioTimestamp) = false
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
