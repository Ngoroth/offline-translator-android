package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.core.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SherpaSpeechCaptureEngineTest {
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
