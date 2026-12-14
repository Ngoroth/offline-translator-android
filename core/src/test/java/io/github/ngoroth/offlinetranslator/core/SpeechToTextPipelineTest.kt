package io.github.ngoroth.offlinetranslator.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechToTextPipelineTest {
    @Test fun streamPublishesTwoCurrentUpdatesDespiteHeldAndCoalescedRevisions() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true, stream = true)
        assertTrue(fixture.pipeline.start(pair))
        val capture = fixture.capture.listener as ListeningStreamCaptureListener
        var reserve = true
        val stale = CompletableDeferred<Unit>()
        val growth = CompletableDeferred<Unit>()
        val directive = "Board at platform six."
        val qualified = "$directive But only if the guard waves."
        val expanded = "$qualified Then turn left."
        val obsolete = "$qualified Then turn"
        fun offer(text: String) = capture.refreshListeningBlock(ListeningBlock(text, 0, 72_000)) { reserve }
        fixture.draftTranslation.translate = {
            when (it) {
                directive -> stale.await()
                expanded -> growth.await()
            }
            "$it translated"
        }
        offer(directive)
        runCurrent()
        reserve = false
        offer("$directive But only")
        offer(qualified)
        stale.complete(Unit)
        runCurrent()
        assertNull(fixture.pipeline.state.value.listeningDraft?.translation)
        assertEquals(listOf(directive), fixture.draftTranslation.calls)
        reserve = true
        offer(qualified) // same source, newly recovered reserve
        runCurrent()
        val first = requireNotNull(fixture.pipeline.state.value.listeningDraft)
        assertEquals("$qualified translated", first.translation)
        assertTrue(fixture.pipeline.state.value.captureActive)
        reserve = false
        offer(obsolete)
        offer(expanded)
        runCurrent()
        assertNull(fixture.pipeline.state.value.listeningDraft?.translation)
        assertFalse(requireNotNull(fixture.pipeline.state.value.listeningDraft).translationPending)
        reserve = true
        offer(expanded)
        runCurrent()
        assertTrue(requireNotNull(fixture.pipeline.state.value.listeningDraft).translationPending)
        growth.complete(Unit)
        runCurrent()
        val second = requireNotNull(fixture.pipeline.state.value.listeningDraft)
        assertEquals(first.itemId, second.itemId)
        assertEquals("$expanded translated", second.translation)
        assertTrue(fixture.pipeline.state.value.captureActive)
        assertEquals(listOf(directive, qualified, expanded), fixture.draftTranslation.calls)
        assertTrue(capture.closeListeningBlock(ListeningBlock(expanded, 0, 72_000)))
        fixture.pipeline.stop()
        runCurrent()
        assertEquals(second.translation, fixture.pipeline.state.value.transcripts.single().translation)
    }

    @Test fun thousandfoldSegmentBurstHasBoundedQueueAndClearRejectsLateCallbacks() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        val gate = CompletableDeferred<String>()
        fixture.recognition.blockNext = gate
        fixture.recognition.ignoreCancellationOnGate = true
        assertTrue(fixture.pipeline.start(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)))
        fixture.capture.emit(segment(1));runCurrent()
        repeat(32000) { fixture.capture.emit(segment(2)) }
        val held = fixture.pipeline.state.value
        assertEquals(3,held.queuedSegments);assertEquals(31997,held.droppedSegments)
        assertTrue(held.queueOverflow);assertTrue(held.transcripts.size <= 30)
        fixture.pipeline.clear();fixture.capture.emit(segment(3));gate.complete("late");runCurrent()
        assertEquals(0,fixture.pipeline.state.value.queuedSegments)
        assertTrue(fixture.pipeline.state.value.transcripts.isEmpty());assertEquals(0,fixture.translation.calls)
    }
    @Test
    fun permissionFailureKeepsItsSpecificReason() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        fixture.capture.startFailure = SpeechCaptureException(SpeechCaptureFailure.PERMISSION_DENIED)
        assertFalse(fixture.pipeline.start(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)))
        assertEquals(SpeechFailureReason.PERMISSION_DENIED, fixture.pipeline.state.value.error?.reason)
        fixture.pipeline.clear()
    }

    @Test
    fun segmentsAreBoundedAndOwnTheirPcm() {
        val pcm = shortArrayOf(1, 2, 3)
        val segment = SpeechSegment.fromPcm(pcm)
        pcm[0] = 9
        val copy = segment.copyPcm()
        copy[1] = 8

        assertEquals(1, segment.copyPcm()[0].toInt())
        assertEquals(16_000, segment.sampleRateHz)
        assertEquals(2, segment.copyPcm()[1].toInt())
        assertEquals(SpeechSegment.MAX_DURATION_MILLIS.toLong(), SpeechSegment.fromPcm(ShortArray(SpeechSegment.MAX_SAMPLE_COUNT)).durationMillis)
        assertThrows<IllegalArgumentException> {
            SpeechSegment.fromPcm(ShortArray(SpeechSegment.MAX_SAMPLE_COUNT + 1))
        }
        assertThrows<IllegalArgumentException> { SpeechSegment.fromPcm(shortArrayOf(1), sampleRateHz = 8_000) }
    }

    @Test
    fun processesBothDirectionsInOrderAndFlushesOnStop() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        fixture.capture.finalSegment = segment(3)

        assertTrue(fixture.pipeline.start(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)))
        fixture.capture.emit(segment(1))
        fixture.capture.emit(segment(2))
        runCurrent()
        fixture.pipeline.stop()
        runCurrent()

        assertEquals(listOf("heard-1", "heard-2", "heard-3"), fixture.pipeline.state.value.transcripts.map { it.original })
        assertEquals(listOf("heard-1 translated", "heard-2 translated", "heard-3 translated"), fixture.pipeline.state.value.transcripts.map { it.translation })
        assertEquals(1, fixture.capture.stopCalls)
        assertEquals(SpeechPipelinePhase.READY, fixture.pipeline.state.value.phase)

        assertTrue(fixture.pipeline.start(LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)))
        fixture.capture.emit(segment(4))
        runCurrent()
        fixture.pipeline.stop()
        runCurrent()
        assertEquals(LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN), fixture.pipeline.state.value.transcripts.last().direction)
        assertEquals(4, fixture.pipeline.state.value.transcripts.last().original.removePrefix("heard-").toInt())
        fixture.pipeline.clear()
    }

    @Test
    fun stoppedSessionRejectsNewDirectionUntilDelayedWorkerDrains() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        val recognitionGate = CompletableDeferred<String>()
        fixture.recognition.blockNext = recognitionGate

        assertTrue(fixture.pipeline.start(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)))
        assertTrue(fixture.pipeline.state.value.sessionActive)
        assertTrue(fixture.pipeline.state.value.captureActive)
        fixture.capture.emit(segment(5))
        runCurrent()

        fixture.pipeline.stop()
        runCurrent()
        assertEquals(SpeechPipelinePhase.STOPPING, fixture.pipeline.state.value.phase)
        assertTrue(fixture.pipeline.state.value.sessionActive)
        assertFalse(fixture.pipeline.state.value.captureActive)
        assertFalse(fixture.pipeline.start(LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)))
        assertEquals(1, fixture.capture.startCalls)

        recognitionGate.complete("heard-5")
        runCurrent()
        assertEquals(SpeechPipelinePhase.READY, fixture.pipeline.state.value.phase)
        assertFalse(fixture.pipeline.state.value.sessionActive)
        assertEquals("heard-5 translated", fixture.pipeline.state.value.transcripts.single().translation)
        fixture.pipeline.clear()
    }

    @Test
    fun cancelledStopCommitsFinalTailAndDrainsBeforeRestart() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        val recognitionGate = CompletableDeferred<String>()
        val captureRelease = CompletableDeferred<Unit>()
        val direction = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)
        fixture.recognition.blockNext = recognitionGate
        fixture.capture.stopGate = captureRelease
        fixture.capture.finalSegment = segment(3)
        try {
            assertTrue(fixture.pipeline.start(direction))
            fixture.capture.emit(segment(1))
            runCurrent()
            fixture.recognition.blockNext = null
            fixture.capture.emit(segment(2))
            var stopReturned = false
            val stop = async {
                fixture.pipeline.stop()
                stopReturned = true
            }
            runCurrent()
            assertTrue(fixture.capture.stopStarted.isCompleted)
            assertTrue(fixture.capture.microphoneOwned)
            stop.cancel()
            runCurrent()
            assertFalse("Cancellation cannot finish before capture release", stop.isCompleted)
            captureRelease.complete(Unit)
            runCurrent()
            assertTrue(stop.isCompleted)
            assertTrue(stop.isCancelled)
            assertFalse("Stop must propagate caller cancellation after committing", stopReturned)
            assertFalse(fixture.capture.microphoneOwned)
            fixture.pipeline.stop()
            assertEquals("Repeated Stop must not flush again", 1, fixture.capture.stopCalls)
            assertFalse(fixture.pipeline.start(direction))
            recognitionGate.complete("heard-1")
            runCurrent()
            assertEquals(listOf("heard-1", "heard-2", "heard-3"), fixture.pipeline.state.value.transcripts.map { it.original })
            assertEquals(listOf("heard-1 translated", "heard-2 translated", "heard-3 translated"),
                fixture.pipeline.state.value.transcripts.map { it.translation })
            assertEquals(3, fixture.recognition.calls)
            assertFalse(fixture.pipeline.state.value.sessionActive)
            assertTrue("Drained Stop must allow restart without Clear", fixture.pipeline.start(direction))
        } finally {
            recognitionGate.complete("heard-1")
            captureRelease.complete(Unit)
            fixture.pipeline.clear()
            runCurrent()
        }
    }

    @Test
    fun captureCancellationClosesSessionAndRethrowsWithoutSecondFlush() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        val direction = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)
        val failure = CancellationException("Capture stop cancelled")
        fixture.capture.stopFailure = failure
        try {
            assertTrue(fixture.pipeline.start(direction))
            val stop = async { fixture.pipeline.stop() }
            runCurrent()
            assertTrue("Capture cancellation must cancel the Stop caller", stop.isCancelled)
            val result = runCatching { stop.await() }
            assertTrue("Capture cancellation must propagate", result.exceptionOrNull() is CancellationException)
            fixture.pipeline.stop()
            assertEquals(1, fixture.capture.stopCalls)
            runCurrent()
            assertFalse(fixture.capture.microphoneOwned)
            assertFalse(fixture.pipeline.state.value.sessionActive)
            assertEquals(SpeechPipelinePhase.ERROR, fixture.pipeline.state.value.phase)
            assertEquals(SpeechPipelineError(SpeechFailureStage.CAPTURE, SpeechFailureReason.MICROPHONE_UNAVAILABLE),
                fixture.pipeline.state.value.error)
            assertTrue("Capture failure must allow restart without Clear", fixture.pipeline.start(direction))
        } finally {
            fixture.capture.stopFailure = null
            fixture.pipeline.clear()
            runCurrent()
        }
    }

    @Test
    fun queueOverflowIsVisibleAndBounded() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        fixture.recognition.blockNext = CompletableDeferred()
        assertTrue(fixture.pipeline.start(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)))
        fixture.capture.emit(segment(1))
        runCurrent()
        repeat(4) { fixture.capture.emit(segment(it + 2)) }

        assertEquals(SpeechToTextPipeline.MAX_QUEUED_SEGMENTS, fixture.pipeline.state.value.queuedSegments)
        assertTrue(fixture.pipeline.state.value.queueOverflow)
        assertEquals(1, fixture.pipeline.state.value.droppedSegments)

        fixture.recognition.blockNext!!.complete("heard-1")
        fixture.recognition.blockNext = null
        runCurrent()
        fixture.pipeline.stop()
        runCurrent()
        assertEquals(4, fixture.pipeline.state.value.transcripts.size)
        fixture.pipeline.clear()
    }

    @Test
    fun recognitionFailureRetryRepeatsOnlyRecognition() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        fixture.recognition.failNext = true
        assertTrue(fixture.pipeline.start(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)))
        fixture.capture.emit(segment(1))
        runCurrent()

        assertEquals(SpeechFailureStage.RECOGNITION, fixture.pipeline.state.value.error?.stage)
        assertTrue(fixture.pipeline.retry())
        runCurrent()
        fixture.pipeline.stop()
        runCurrent()

        assertEquals(2, fixture.recognition.calls)
        assertEquals(1, fixture.translation.calls)
        assertEquals(SpeechTranscriptStatus.COMPLETE, fixture.pipeline.state.value.transcripts.single().status)
        fixture.pipeline.clear()
    }

    @Test
    fun emptyRecognitionResultIsRetainedForAsrRetry() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        fixture.recognition.nextResult = "   "
        assertTrue(fixture.pipeline.start(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)))
        fixture.capture.emit(segment(9))
        runCurrent()

        assertEquals(SpeechFailureReason.EMPTY_TRANSCRIPT, fixture.pipeline.state.value.error?.reason)
        assertEquals(0, fixture.translation.calls)
        fixture.recognition.nextResult = "heard-9"
        assertTrue(fixture.pipeline.retry())
        runCurrent()
        fixture.pipeline.stop()
        runCurrent()

        assertEquals(2, fixture.recognition.calls)
        assertEquals("heard-9 translated", fixture.pipeline.state.value.transcripts.single().translation)
        fixture.pipeline.clear()
    }

    @Test
    fun translationFailureRetryKeepsOriginalAndDoesNotRepeatAsr() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        fixture.translation.failNext = true
        assertTrue(fixture.pipeline.start(LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)))
        fixture.capture.emit(segment(7))
        runCurrent()

        val beforeRetry = fixture.pipeline.state.value.transcripts.single()
        assertEquals("heard-7", beforeRetry.original)
        assertNull(beforeRetry.translation)
        assertEquals(SpeechFailureStage.TRANSLATION, fixture.pipeline.state.value.error?.stage)

        assertTrue(fixture.pipeline.retry())
        runCurrent()
        fixture.pipeline.stop()
        runCurrent()

        assertEquals(1, fixture.recognition.calls)
        assertEquals(2, fixture.translation.calls)
        assertEquals("heard-7 translated", fixture.pipeline.state.value.transcripts.single().translation)
        fixture.pipeline.clear()
    }

    @Test
    fun clearDropsLateRecognitionResultsAndCurrentTranscript() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        val gate = CompletableDeferred<String>()
        fixture.recognition.blockNext = gate
        fixture.recognition.ignoreCancellationOnGate = true
        assertTrue(fixture.pipeline.start(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)))
        fixture.capture.emit(segment(8))
        runCurrent()

        fixture.pipeline.clear()
        gate.complete("late result")
        runCurrent()

        assertTrue(fixture.pipeline.state.value.transcripts.isEmpty())
        assertEquals(SpeechPipelinePhase.READY, fixture.pipeline.state.value.phase)
        assertEquals(0, fixture.translation.calls)
    }

    @Test
    fun missingSpeechModelsPreventMicrophoneStart() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Evaluation)
        fixture.models.ready = false

        assertFalse(fixture.pipeline.start(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)))
        assertEquals(0, fixture.capture.startCalls)
        assertEquals(SpeechFailureReason.SPEECH_MODELS_MISSING, fixture.pipeline.state.value.error?.reason)
    }

    @Test fun cancelledStopBoundsCallbacksAndReturnedTailAndRestartAppliesHistoryPolicy() = runTest {
        for (policy in SpeechSegmentPolicy.entries) {
            val f = Fixture(this, policy)
            val release = CompletableDeferred<Unit>()
            val first = CompletableDeferred<String>()
            f.recognition.blockNext = first
            f.capture.stopGate = release
            f.capture.extraFinal = segment(6)
            f.capture.finalSegment = segment(7)
            assertTrue(f.pipeline.start(pair))
            f.capture.emit(segment(1)); runCurrent()
            for (i in 2..4) f.capture.emit(segment(i))
            val stop = async { f.pipeline.stop() }
            runCurrent()
            assertTrue(f.capture.stopStarted.isCompleted)
            stop.cancel()
            f.capture.listener!!.onFinalSegment(segment(5))
            release.complete(Unit); runCurrent()
            assertTrue(stop.isCancelled)
            assertFalse(f.capture.microphoneOwned)
            f.pipeline.stop()
            assertEquals(1, f.capture.stopCalls)
            f.capture.listener!!.onFinalSegment(segment(8))
            val listening = policy == SpeechSegmentPolicy.Listening
            assertEquals(if (listening) 5 else 3, f.pipeline.state.value.queuedSegments)
            f.recognition.blockNext = null
            first.complete("heard-1"); runCurrent()
            val samples = if (listening) (1..6).toList() else (1..4).toList()
            assertEquals(samples, f.recognition.samples)
            val state = f.pipeline.state.value
            assertEquals(samples.map { "heard-$it translated" }, state.transcripts.map { it.translation })
            assertEquals(samples.size, state.transcripts.map { it.id }.distinct().size)
            assertEquals(if (listening) 1 else 3, state.droppedSegments)
            assertTrue(state.queueOverflow)
            assertTrue(f.pipeline.start(pair))
            assertEquals(if (listening) emptyList() else state.transcripts, f.pipeline.state.value.transcripts)
            assertEquals(if (listening) 0 else 3, f.pipeline.state.value.droppedSegments)
            f.pipeline.clear()
        }
    }

    @Test fun liveCallbackDuringStopIsAdmittedOnlyForListening() = runTest {
        for (policy in SpeechSegmentPolicy.entries) {
            val f = Fixture(this, policy)
            val release = CompletableDeferred<Unit>()
            f.capture.stopGate = release
            f.capture.finalSegment = segment(2)
            assertTrue(f.pipeline.start(pair))
            val stop = async { f.pipeline.stop() }
            runCurrent()
            f.capture.emit(segment(1))
            release.complete(Unit)
            stop.await()
            f.capture.emit(segment(3))
            runCurrent()
            assertEquals(if (policy == SpeechSegmentPolicy.Listening) listOf(1, 2) else listOf(2), f.recognition.samples)
            assertEquals(0, f.pipeline.state.value.droppedSegments)
        }
    }

    @Test fun evaluationRetryOwnsTheFailedRowAheadOfLaterWorkAfterStop() = runTest {
        for (stage in listOf(SpeechFailureStage.RECOGNITION, SpeechFailureStage.TRANSLATION)) {
            val f = Fixture(this, SpeechSegmentPolicy.Evaluation)
            f.recognition.failNext = stage == SpeechFailureStage.RECOGNITION
            f.translation.failNext = stage == SpeechFailureStage.TRANSLATION
            assertTrue(f.pipeline.start(pair))
            f.capture.emit(segment(1))
            f.capture.emit(segment(2))
            runCurrent()
            f.pipeline.stop(); runCurrent()
            val failed = f.pipeline.state.value
            assertEquals(stage, failed.error?.stage)
            assertEquals(1, failed.queuedSegments)
            assertEquals(listOf(1), f.recognition.samples)
            assertTrue(f.pipeline.retry()); runCurrent()
            val drained = f.pipeline.state.value
            assertFalse(drained.sessionActive)
            assertEquals(failed.transcripts.single().id, drained.transcripts.first().id)
            assertEquals(listOf("heard-1 translated", "heard-2 translated"), drained.transcripts.map { it.translation })
            assertEquals(if (stage == SpeechFailureStage.RECOGNITION) listOf(1, 1, 2) else listOf(1, 2), f.recognition.samples)
            assertEquals(0, drained.droppedSegments)
        }
    }

    @Test fun revocationRejectsLateNativeTranslationBeforeClear() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening)
        val result = CompletableDeferred<String>()
        f.translation.gate = result
        f.translation.holdNative = true
        assertTrue(f.pipeline.start(pair))
        f.capture.emit(segment(1)); runCurrent()
        assertEquals(1, f.translation.calls)
        f.pipeline.revoke()
        result.complete("retired"); runCurrent()
        assertNull(f.pipeline.state.value.transcripts.single().translation)
        f.pipeline.clear()
        assertTrue(f.pipeline.state.value.transcripts.isEmpty())
    }

    @Test fun listeningStopsCaptureBeforeDrainingFullLiveQueueAndTwoTerminalEmissions() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening)
        val gate = CompletableDeferred<String>()
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        f.translation.gate = gate
        assertTrue(f.pipeline.start(pair))
        f.capture.emit(segment(1)); runCurrent()
        assertTrue(f.capture.microphoneOwned)
        for (i in 2..5) f.capture.emit(segment(i))
        f.capture.extraFinal = segment(6); f.capture.finalSegment = segment(7)
        f.pipeline.stop()
        assertFalse(f.capture.microphoneOwned)
        assertTrue(f.pipeline.state.value.sessionActive)
        assertEquals(5, f.pipeline.state.value.queuedSegments)
        f.translation.gate = null; gate.complete("first"); runCurrent()
        assertFalse(f.pipeline.state.value.sessionActive)
        assertEquals(1, f.pipeline.state.value.droppedSegments)
        assertEquals(listOf("first", "heard-2 translated", "heard-3 translated", "heard-4 translated", "heard-6 translated", "heard-7 translated"),
            f.pipeline.state.value.transcripts.map { it.translation })
    }

    @Test fun fatalTranslationDuringStopRecordsEveryAcceptedSegmentWithoutReusingTheRetiredLease() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening)
        val held = CompletableDeferred<String>()
        val entered = mutableListOf<String>()
        lateinit var prefix: (String) -> Unit
        val engine = object : TranslationEngine by f.translation, ListeningPrefixTranslation {
            override suspend fun translateListeningWithPrefix(pair: LanguagePair, text: String, onPrefix: (String) -> Unit): String {
                entered += text
                prefix = onPrefix
                return held.await()
            }
        }
        val pipeline = SpeechToTextPipeline(f.capture, f.recognition, f.models, engine, this,
            policy = SpeechSegmentPolicy.Listening, listeningDraftTranslation = f.draftTranslation, overlapListeningStages = true)
        assertTrue(pipeline.start(pair))
        f.capture.emit(segment(1)); runCurrent()
        prefix("At the station")
        assertEquals("At the station", pipeline.state.value.listeningDraft?.translation)
        f.capture.emit(segment(2)); f.capture.emit(segment(3))
        runCurrent()
        assertEquals(listOf(1, 2), f.recognition.samples)
        f.capture.finalSegment = segment(4)
        pipeline.stop()
        assertEquals(3, pipeline.state.value.queuedSegments)
        assertEquals("At the station", pipeline.state.value.listeningDraft?.translation)
        prefix("At the station exit")
        assertEquals("At the station exit", pipeline.state.value.listeningDraft?.translation)
        f.draftTranslation.listeningDraftEpoch.value++
        pipeline.invalidateListeningDraft()
        prefix("Retired request")
        assertNull(pipeline.state.value.listeningDraft)
        held.completeExceptionally(TranslationFailure.RuntimeLoad())
        runCurrent()
        prefix("Stale instruction")

        val state = pipeline.state.value
        val error = SpeechPipelineError(SpeechFailureStage.TRANSLATION, SpeechFailureReason.TRANSLATION_FAILED)
        assertEquals(listOf("heard-1"), entered)
        assertEquals(listOf(error, error, error, error), state.transcripts.map { it.error })
        val ids = state.transcripts.map { it.id }
        assertEquals(ids.distinct().sorted(), ids)
        assertTrue(state.transcripts.all { it.status == SpeechTranscriptStatus.ERROR && it.translation == null })
        assertEquals(4, state.droppedSegments)
        assertNull(state.listeningDraft)
        assertEquals(error, state.error)
        assertEquals(0, state.queuedSegments)
        assertFalse(state.sessionActive)
        assertFalse(f.capture.microphoneOwned)
    }

    @Test fun listeningSkipsFailedRecognitionAndRejectsCallbacksFromPreviousSession() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening)
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        f.pipeline.start(pair)
        val old = f.capture.listener!!
        f.recognition.failNext = true
        f.capture.emit(segment(1)); f.capture.emit(segment(2)); runCurrent()
        assertEquals(listOf(null, "heard-2 translated"), f.pipeline.state.value.transcripts.map { it.translation })
        assertFalse(f.pipeline.retry())
        assertEquals(listOf(1, 2), f.recognition.samples)
        assertEquals(1, f.pipeline.state.value.droppedSegments)
        f.pipeline.stop(); runCurrent(); f.pipeline.start(pair)
        old.onSegment(segment(8)); f.capture.emit(segment(3)); runCurrent()
        assertEquals("heard-3 translated", f.pipeline.state.value.transcripts.single().translation)
        f.pipeline.clear()
    }

    @Test fun recognitionReleaseFailureStopsListeningEvenBeforeReadinessChanges() = runTest {
        val capture = FakeCapture()
        val recognition = object : SpeechRecognitionEngine {
            override suspend fun recognize(pair: LanguagePair, segment: SpeechSegment): String =
                throw SpeechRecognitionReleaseException(IllegalStateException("destroy failed"))
            override fun close() = Unit
        }
        val pipeline = SpeechToTextPipeline(capture, recognition, FakeModels(), FakeTranslation(), this,
            SpeechSegmentPolicy.Listening, serviceReadiness = MutableStateFlow(SpeechRecognitionReadiness.READY))
        assertTrue(pipeline.start(pair))
        capture.emit(segment(1)); runCurrent()
        assertFalse(capture.microphoneOwned)
        assertFalse(pipeline.state.value.sessionActive)
        assertEquals(SpeechFailureStage.RECOGNITION, pipeline.state.value.error?.stage)
        assertEquals(1, pipeline.state.value.droppedSegments)
        pipeline.clear()
    }

    @Test fun serviceLossRetiresHeldRecognitionAndQueueBeforeRecheck() = runTest {
        val service = MutableStateFlow(SpeechRecognitionReadiness.READY)
        val capture = FakeCapture()
        val held = CompletableDeferred<String>()
        val recognition = FakeRecognition().apply { blockNext = held; ignoreCancellationOnGate = true }
        val pipeline = SpeechToTextPipeline(capture, recognition, FakeModels(), FakeTranslation(), this,
            SpeechSegmentPolicy.Listening, serviceReadiness = service)
        assertTrue(pipeline.start(pair))
        capture.emit(segment(1)); runCurrent(); capture.emit(segment(2))
        service.value = SpeechRecognitionReadiness.ENGINE_UNAVAILABLE
        runCurrent()
        assertFalse(capture.microphoneOwned)
        assertEquals(2, pipeline.state.value.droppedSegments)
        assertEquals(List(2) { SpeechTranscriptStatus.ERROR }, pipeline.state.value.transcripts.map { it.status })
        assertFalse(pipeline.start(pair))
        assertEquals(1, capture.startCalls)
        service.value = SpeechRecognitionReadiness.READY
        recognition.blockNext = null
        assertTrue(pipeline.start(pair))
        held.complete("late"); capture.emit(segment(3)); runCurrent()
        assertEquals("heard-3 translated", pipeline.state.value.transcripts.single().translation)
        pipeline.clear()
    }

    @Test fun listeningIndependentProviderCancellationSettlesStopAndPermitsFreshStart() = runTest {
        for (asr in listOf(true, false)) for (stopFirst in listOf(true, false)) {
            val f = Fixture(this, SpeechSegmentPolicy.Listening)
            val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
            val gate = CompletableDeferred<String>()
            f.pipeline.start(pair); f.capture.emit(segment(1)); runCurrent()
            if (asr) f.recognition.blockNext = gate else f.translation.gate = gate
            f.capture.emit(segment(2)); runCurrent(); f.capture.emit(segment(3))
            val release = CompletableDeferred<Unit>()
            if (stopFirst) { f.capture.stopGate = release; async { f.pipeline.stop() }; runCurrent() }
            gate.cancel(); runCurrent(); release.complete(Unit); runCurrent()
            assertFalse(f.capture.microphoneOwned)
            assertFalse(f.pipeline.state.value.sessionActive)
            assertEquals(if (asr) SpeechFailureStage.RECOGNITION else SpeechFailureStage.TRANSLATION, f.pipeline.state.value.error?.stage)
            assertEquals(listOf("heard-1 translated"), f.pipeline.state.value.transcripts.mapNotNull { it.translation })
            f.recognition.blockNext = null; f.translation.gate = null
            assertTrue(f.pipeline.start(pair)); f.capture.emit(segment(4)); runCurrent()
            assertEquals("heard-4 translated", f.pipeline.state.value.transcripts.single().translation)
            f.pipeline.clear()
        }
    }

    @Test fun finalSupersedesInitialPreviewAndNoLaterSnapshotTriggersInference() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true)
        val nativeReturn = CompletableDeferred<String>()
        val finalReturn = CompletableDeferred<String>()
        f.recognition.blockNext = nativeReturn
        f.recognition.ignoreCancellationOnGate = true
        f.translation.gate = finalReturn
        assertTrue(f.pipeline.start(DraftFixtures.pair))
        f.capture.draft(0, 1)
        runCurrent()
        assertEquals(listOf(1), f.recognition.samples)
        f.capture.emit(segment(2))
        f.capture.draft(0, 3)
        f.capture.draft(1, 4)
        f.capture.draft(1, 5)
        runCurrent()
        assertEquals(1, f.pipeline.state.value.queuedSegments)
        assertEquals(listOf(1), f.recognition.samples)
        assertEquals(0, f.translation.calls)
        assertTrue(f.draftTranslation.calls.isEmpty())
        f.recognition.blockNext = null
        nativeReturn.complete("invalidated ASR")
        runCurrent()
        assertEquals(listOf(1, 2), f.recognition.samples)
        assertEquals(1, f.translation.calls)
        assertNull(f.pipeline.state.value.listeningDraft)
        assertTrue(f.draftTranslation.calls.isEmpty())
        finalReturn.complete("final translation")
        runCurrent()
        assertEquals(listOf(1, 2), f.recognition.samples)
        assertTrue(f.draftTranslation.calls.isEmpty())
        assertNull(f.pipeline.state.value.listeningDraft)
        assertEquals("final translation", f.pipeline.state.value.transcripts.single().translation)
        f.pipeline.stop()
    }

    @Test fun listeningStopWaitsForDraftMtAndOldCaptureCannotReviveIt() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true)
        val nativeReturn = CompletableDeferred<String>()
        f.draftTranslation.translate = { withContext(NonCancellable) { nativeReturn.await() } }
        f.pipeline.start(DraftFixtures.pair)
        val old = f.capture.listener as ListeningDraftCaptureListener
        f.capture.draft(0, 1)
        runCurrent()
        assertEquals(listOf("heard-1"), f.draftTranslation.calls)
        f.capture.finalSegment = segment(2)
        f.pipeline.stop()
        runCurrent()
        assertEquals(listOf(1), f.recognition.samples)
        assertFalse(f.pipeline.state.value.captureActive)
        assertFalse(f.pipeline.start(DraftFixtures.pair))
        nativeReturn.complete("late draft")
        runCurrent()
        assertNull(f.pipeline.state.value.listeningDraft)
        assertEquals("heard-2 translated", f.pipeline.state.value.transcripts.single().translation)
        assertTrue(f.pipeline.start(DraftFixtures.pair))
        old.onListeningDraft(draftSnapshot(0, 3))
        runCurrent()
        assertEquals(listOf(1, 2), f.recognition.samples)
        assertNull(f.pipeline.state.value.listeningDraft)
        f.pipeline.stop()
    }

    @Test fun listeningLeaseEpochClearsDisplayedDraftAndCancelsHeldAsrWithoutStoppingCapture() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true)
        f.pipeline.start(DraftFixtures.pair)
        f.capture.draft(0, 1)
        runCurrent()
        assertNotNull(f.pipeline.state.value.listeningDraft)
        f.draftTranslation.listeningDraftEpoch.value++
        f.pipeline.invalidateListeningDraft()
        assertNull(f.pipeline.state.value.listeningDraft)
        f.capture.draft(0, 2)
        runCurrent()
        assertEquals(listOf(1), f.recognition.samples)
        f.pipeline.stop()
        runCurrent()

        assertTrue(f.pipeline.start(DraftFixtures.pair))
        val nativeReturn = CompletableDeferred<String>()
        f.recognition.blockNext = nativeReturn
        f.recognition.ignoreCancellationOnGate = true
        f.capture.draft(0, 3)
        runCurrent()
        f.draftTranslation.listeningDraftEpoch.value++
        f.pipeline.invalidateListeningDraft()
        f.recognition.blockNext = null
        nativeReturn.complete("stale ASR")
        runCurrent()
        assertEquals(listOf("heard-1"), f.draftTranslation.calls)
        assertNull(f.pipeline.state.value.listeningDraft)
        assertTrue(f.pipeline.state.value.captureActive)
        f.capture.emit(segment(4))
        runCurrent()
        assertEquals("heard-4 translated", f.pipeline.state.value.transcripts.single().translation)
        f.pipeline.stop()
    }

    @Test fun listeningProvisionalFailuresDoNotDropFinalsAndReadFailureClearsDraft() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true)
        for (failure in 1..3) {
            f.pipeline.start(DraftFixtures.pair)
            f.recognition.failNext = failure == 1
            f.draftTranslation.translate = { if (failure == 2) " " else "x".repeat(SpeechToTextPipeline.MAX_TRANSLATION_CHARACTERS + 1) }
            f.capture.draft(0, 1)
            runCurrent()
            assertNull(f.pipeline.state.value.listeningDraft)
            f.capture.emit(segment(4))
            f.pipeline.stop()
            runCurrent()
            assertEquals("heard-4 translated", f.pipeline.state.value.transcripts.single().translation)
            assertEquals(0, f.pipeline.state.value.droppedSegments)
        }
        f.pipeline.start(DraftFixtures.pair)
        f.draftTranslation.translate = { "$it draft" }
        f.capture.draft(0, 5)
        runCurrent()
        assertEquals("heard-5 draft", f.pipeline.state.value.listeningDraft?.translation)
        requireNotNull(f.capture.listener).onFailure(SpeechCaptureFailure.READ_FAILED)
        runCurrent()
        val state = f.pipeline.state.value
        assertNull(state.listeningDraft)
        assertFalse(state.captureActive)
        assertEquals(SpeechFailureReason.AUDIO_READ_FAILED, state.error?.reason)
        assertEquals(0, state.droppedSegments)
        assertTrue(state.transcripts.isEmpty())
    }

    @Test fun listeningWithoutWhisperDraftOptInHasOnlyFinalCallbacks() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening)
        assertTrue(f.pipeline.start(DraftFixtures.pair))
        assertFalse(f.capture.listener is ListeningDraftCaptureListener)
        f.capture.emit(segment(1))
        f.pipeline.stop()
        runCurrent()
        assertEquals("heard-1 translated", f.pipeline.state.value.transcripts.single().translation)
    }

    @Test fun cancelledOrFailedFinalCannotPublishRetainedPrefixesInAnotherRequest() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening)
        val callbacks = mutableListOf<(String) -> Unit>()
        val result = mutableListOf<CompletableDeferred<String>>()
        val engine = object : TranslationEngine by f.translation, ListeningPrefixTranslation {
            override suspend fun translateListeningWithPrefix(pair: LanguagePair, text: String, onPrefix: (String) -> Unit): String {
                callbacks += onPrefix
                return CompletableDeferred<String>().also(result::add).await()
            }
        }
        val pipeline = SpeechToTextPipeline(f.capture, f.recognition, f.models, engine, this,
            policy = SpeechSegmentPolicy.Listening, listeningDraftTranslation = f.draftTranslation)
        pipeline.start(pair)
        assertFalse(f.capture.listener is ListeningDraftCaptureListener)
        f.capture.emit(segment(1)); runCurrent()
        callbacks[0]("Turn left")
        assertEquals("Turn left", pipeline.state.value.listeningDraft?.translation)
        pipeline.clear()
        pipeline.start(pair)
        f.capture.emit(segment(2)); runCurrent()
        callbacks[1]("Wait")
        callbacks[0]("Cancelled direction")
        assertEquals("Wait", pipeline.state.value.listeningDraft?.translation)
        result[1].completeExceptionally(IllegalStateException("Generation failed")); runCurrent()
        callbacks[1]("Failed direction")
        assertNull(pipeline.state.value.listeningDraft)
        assertNull(pipeline.state.value.transcripts.single().translation)
        assertEquals(SpeechPipelineError(SpeechFailureStage.TRANSLATION, SpeechFailureReason.TRANSLATION_FAILED),
            pipeline.state.value.transcripts.single().error)
        f.capture.emit(segment(3)); runCurrent()
        callbacks[2]("At the station")
        f.draftTranslation.listeningDraftEpoch.value++
        pipeline.invalidateListeningDraft()
        callbacks[2]("Wrong lease")
        assertNull(pipeline.state.value.listeningDraft)
        result[2].complete("Retired final"); runCurrent()
        assertTrue(pipeline.state.value.transcripts.all { it.translation == null })
        assertFalse(pipeline.state.value.sessionActive)
    }

    private class FakeDraftTranslation : ListeningDraftTranslation {
        override val listeningDraftEpoch = MutableStateFlow(0L)
        val calls = mutableListOf<String>()
        var translate: suspend (String) -> String = { "$it draft" }
        var beforeAdmission: suspend () -> Unit = {}
        var prefix: ((String) -> Unit)? = null
        override suspend fun translateListeningDraft(epoch: Long, pair: LanguagePair, text: String,
            onPrefix: ((String) -> Unit)?, admit: () -> Boolean): String {
            beforeAdmission()
            if (!admit()) throw CancellationException("Draft retired")
            prefix = onPrefix
            calls += text
            return translate(text)
        }
    }

    @Test fun finalWinsWhileDraftIsBetweenRecognitionAndDelegateAdmission() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true)
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.draftTranslation.beforeAdmission = {
            waiting.complete(Unit)
            withContext(NonCancellable) { release.await() }
        }
        f.pipeline.start(DraftFixtures.pair)
        f.capture.draft(0, 1)
        waiting.await()
        f.capture.emit(segment(2))
        f.capture.draft(1, 3)
        runCurrent()
        assertEquals(1, f.pipeline.state.value.queuedSegments)
        assertTrue(f.draftTranslation.calls.isEmpty())
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf(1, 2), f.recognition.samples)
        assertTrue(f.draftTranslation.calls.isEmpty())
        assertEquals("heard-2 translated", f.pipeline.state.value.transcripts.single().translation)
        f.pipeline.stop()
    }

    @Test fun listeningCorrectionWithdrawsStaleDraftAndReusesExactFinalInSameItem() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true, stream = true)
        assertTrue(fixture.pipeline.start(pair))
        val capture = fixture.capture.listener as ListeningStreamCaptureListener
        val mistaken = ListeningBlock("Wait 26 minutes. Only if called.", 0, 64_000)
        val corrected = mistaken.copy(text = "Wait 27 minutes. Only if called.")
        capture.refreshListeningBlock(mistaken) { true }
        runCurrent()
        val visible = requireNotNull(fixture.pipeline.state.value.listeningDraft)
        assertEquals("${mistaken.text} draft", visible.translation)
        capture.refreshListeningBlock(null) { false }
        val reserved = requireNotNull(fixture.pipeline.state.value.listeningDraft)
        assertEquals(visible.itemId, reserved.itemId)
        assertNull(reserved.translation)
        assertFalse(reserved.translationPending)
        capture.refreshListeningBlock(corrected) { true }
        runCurrent()
        assertEquals(visible.itemId, fixture.pipeline.state.value.listeningDraft?.itemId)
        assertTrue(capture.closeListeningBlock(corrected))
        fixture.pipeline.stop()
        runCurrent()
        val state = fixture.pipeline.state.value
        assertNull(state.listeningDraft)
        assertFalse(state.captureActive)
        assertEquals(visible.itemId, state.transcripts.single().id)
        assertEquals("${corrected.text} draft", state.transcripts.single().translation)
        assertEquals(0, fixture.recognition.calls)
        assertEquals(0, fixture.translation.calls)
    }

    @Test fun lateQualifierWithdrawsVisiblePrefixWhileDelegateIsBlocked() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true, stream = true)
        assertTrue(fixture.pipeline.start(pair))
        val capture = fixture.capture.listener as ListeningStreamCaptureListener
        val first = ListeningBlock("Board at platform six.", 0, 48_000)
        val qualified = first.copy(text = "${first.text} But only if the guard waves.", endSample = 72_000)
        capture.refreshListeningBlock(first) { true }
        runCurrent()
        val prior = requireNotNull(fixture.pipeline.state.value.listeningDraft)
        val release = CompletableDeferred<Unit>()
        fixture.draftTranslation.translate = {
            withContext(NonCancellable) { release.await() }
            "$it draft"
        }
        capture.refreshListeningBlock(qualified) { true }
        runCurrent()
        assertEquals(qualified.text, fixture.draftTranslation.calls.last())
        val waiting = requireNotNull(fixture.pipeline.state.value.listeningDraft)
        assertEquals(prior.itemId, waiting.itemId)
        assertNull(waiting.translation)
        assertTrue(waiting.translationPending)
        capture.refreshListeningBlock(qualified.copy(endSample = 74_000)) { false }
        runCurrent()
        assertEquals(waiting, fixture.pipeline.state.value.listeningDraft)
        assertEquals(listOf(first.text, qualified.text), fixture.draftTranslation.calls)
        assertTrue(capture.closeListeningBlock(qualified))
        fixture.pipeline.stop()
        assertTrue(fixture.pipeline.state.value.listeningDraft?.translationPending == true)
        assertTrue(fixture.pipeline.state.value.transcripts.none { it.translation != null })
        release.complete(Unit)
        runCurrent()
        assertNull(fixture.pipeline.state.value.listeningDraft)
        assertEquals(prior.itemId, fixture.pipeline.state.value.transcripts.single().id)
        assertEquals("${qualified.text} draft", fixture.pipeline.state.value.transcripts.single().translation)
    }

    @Test fun parkedAndRejectedRevisionsKeepTheSlotWithoutShowingPending() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true, stream = true)
        assertTrue(fixture.pipeline.start(pair))
        val capture = fixture.capture.listener as ListeningStreamCaptureListener
        val first = ListeningBlock("Board at platform six.", 0, 48_000)
        capture.refreshListeningBlock(first) { true }
        runCurrent()
        val id = requireNotNull(fixture.pipeline.state.value.listeningDraft?.itemId)
        val revised = first.copy(text = "Board at platform four.")
        capture.refreshListeningBlock(revised) { false }
        runCurrent()
        fun assertReserved() {
            val draft = requireNotNull(fixture.pipeline.state.value.listeningDraft)
            assertEquals(id, draft.itemId)
            assertNull(draft.translation)
            assertFalse(draft.translationPending)
        }
        assertReserved()
        fixture.draftTranslation.translate = { throw CancellationException("Delegate rejected the draft") }
        val qualified = revised.copy(text = "${revised.text} Only if called.")
        capture.refreshListeningBlock(qualified) { true }
        runCurrent()
        assertReserved()
        assertTrue(capture.closeListeningBlock(qualified))
        val required = requireNotNull(fixture.pipeline.state.value.listeningDraft)
        assertEquals(id, required.itemId)
        assertTrue(required.translationPending)
        fixture.pipeline.revoke()
        runCurrent()
        assertNull(fixture.pipeline.state.value.listeningDraft)
        assertTrue(fixture.pipeline.state.value.transcripts.none { it.translation != null })
    }

    @Test fun fullStreamQueueDrainsAdmittedFinalsOnceAndShowsRejectedStop() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true, stream = true)
        assertTrue(fixture.pipeline.start(pair))
        val capture = fixture.capture.listener as ListeningStreamCaptureListener
        val held = CompletableDeferred<String>()
        val stopping = CompletableDeferred<Unit>()
        fixture.translation.gate = held
        fixture.translation.holdNative = true
        fixture.capture.stopGate = stopping
        fun block(id: Int) = ListeningBlock("Source $id.", (id - 1) * 10_000L, id * 10_000L)
        assertTrue(capture.closeListeningBlock(block(1)))
        runCurrent()
        assertEquals(1, fixture.translation.calls)
        for (id in 2..4) assertTrue(capture.closeListeningBlock(block(id)))
        val stopped = async { fixture.pipeline.stop() }
        runCurrent()
        assertFalse(capture.closeListeningBlock(block(5)))
        capture.failListeningStream(SpeechPipelineError(SpeechFailureStage.CAPTURE, SpeechFailureReason.AUDIO_READ_FAILED), 10_000)
        assertTrue(fixture.pipeline.state.value.queueOverflow)
        fixture.translation.gate = null
        held.complete("Source 1. translated")
        stopping.complete(Unit)
        stopped.join()
        runCurrent()
        val state = fixture.pipeline.state.value
        assertEquals((1..4).map { "Source $it. translated" }, state.transcripts.map { it.translation })
        assertEquals(4, fixture.translation.calls)
        assertEquals(1, state.droppedSegments)
    }

    @Test fun stopDoesNotOvertakeHeldRequiredFinalWithLaterExactResult() = runTest {
        val fixture = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true, stream = true)
        assertTrue(fixture.pipeline.start(pair))
        val capture = fixture.capture.listener as ListeningStreamCaptureListener
        val older = ListeningBlock("Older required instruction.", 0, 24_000)
        val later = ListeningBlock("Later complete instruction.", 24_000, 48_000)
        val speculative = CompletableDeferred<String>()
        val heldFinal = CompletableDeferred<String>()
        fixture.draftTranslation.translate = { withContext(NonCancellable) { speculative.await() } }
        fixture.translation.gate = heldFinal
        fixture.translation.holdNative = true
        capture.refreshListeningBlock(later) { true }
        runCurrent()
        assertEquals(listOf(later.text), fixture.draftTranslation.calls)
        assertTrue(capture.closeListeningBlock(older))
        assertTrue(capture.closeListeningBlock(later))
        speculative.complete("Later exact result.")
        runCurrent()
        assertEquals(1, fixture.translation.calls)
        fixture.pipeline.stop()
        runCurrent()
        assertNull(fixture.pipeline.state.value.listeningDraft)
        assertTrue(fixture.pipeline.state.value.transcripts.none { it.status == SpeechTranscriptStatus.COMPLETE })
        heldFinal.complete("Older final result.")
        runCurrent()
        val rows = fixture.pipeline.state.value.transcripts
        assertEquals(listOf("Older final result.", "Later exact result."), rows.map { it.translation })
        assertTrue(rows.all { it.status == SpeechTranscriptStatus.COMPLETE })
        assertEquals(1, fixture.translation.calls)
    }

    @Test fun segmentedListeningRunsOnlyTheNextAsrDuringMtAndDrainsAcceptedTailsInOrder() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening, overlap = true)
        val first = CompletableDeferred<String>()
        f.translation.gate = first
        assertTrue(f.pipeline.start(pair))
        f.capture.emit(segment(1))
        runCurrent()
        val secondAsr = CompletableDeferred<String>()
        f.recognition.blockNext = secondAsr
        f.capture.emit(segment(2))
        runCurrent()
        assertEquals(listOf(1, 2), f.recognition.samples)
        assertEquals(1, f.translation.calls)
        assertTrue(f.pipeline.state.value.transcripts.none { it.status == SpeechTranscriptStatus.COMPLETE })

        for (i in 3..5) f.capture.emit(segment(i))
        f.capture.extraFinal = segment(6)
        f.capture.finalSegment = segment(7)
        f.pipeline.stop()
        runCurrent()
        assertEquals(listOf(1, 2), f.recognition.samples)
        assertFalse(f.capture.microphoneOwned)
        assertTrue(f.pipeline.state.value.sessionActive)
        first.complete("first")
        f.translation.gate = null
        runCurrent()
        assertEquals(listOf("first"), f.pipeline.state.value.transcripts.mapNotNull { it.translation })
        assertTrue(f.pipeline.state.value.sessionActive)
        f.recognition.blockNext = null
        secondAsr.complete("heard-2")
        runCurrent()
        val state = f.pipeline.state.value
        assertEquals(listOf(1, 2, 3, 4, 6, 7), f.recognition.samples)
        assertEquals(listOf("first", "heard-2 translated", "heard-3 translated", "heard-4 translated",
            "heard-6 translated", "heard-7 translated"), state.transcripts.map { it.translation })
        assertEquals(1, state.droppedSegments)
        assertFalse(state.sessionActive)
    }

    @Test fun optionalCutsPauseWhileSpeechIsQueuedAndResumeAfterDrain() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true, overlap = true)
        val held = CompletableDeferred<String>()
        f.translation.gate = held
        assertTrue(f.pipeline.start(pair))
        val listener = f.capture.listener as ListeningDraftCaptureListener
        assertTrue(listener.canSplitListeningSegment())
        f.capture.emit(segment(1))
        runCurrent()
        f.capture.emit(segment(2))
        runCurrent()
        assertFalse(listener.canSplitListeningSegment())
        f.translation.gate = null
        held.complete("One")
        runCurrent()
        assertTrue(listener.canSplitListeningSegment())
        f.pipeline.stop()
        runCurrent()
        assertFalse(listener.canSplitListeningSegment())
        assertEquals(listOf("One", "heard-2 translated"), f.pipeline.state.value.transcripts.map { it.translation })
    }

    @Test fun repeatingPrefixKeepsPreviewButCorrectionsAndShortFinalWin() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening)
        val held = CompletableDeferred<String>()
        lateinit var prefix: (String) -> Unit
        val engine = object : TranslationEngine by f.translation, ListeningPrefixTranslation {
            override suspend fun translateListeningWithPrefix(pair: LanguagePair, text: String, onPrefix: (String) -> Unit): String {
                prefix = onPrefix
                return held.await()
            }
        }
        val pipeline = SpeechToTextPipeline(f.capture, f.recognition, f.models, engine, this,
            policy = SpeechSegmentPolicy.Listening, listeningDraftTranslation = f.draftTranslation,
            initialListeningPreview = true, overlapListeningStages = true)
        f.draftTranslation.translate = { "Turn left at the station" }
        assertTrue(pipeline.start(pair))
        f.capture.draft(0, 1)
        runCurrent()
        f.capture.emit(segment(2))
        runCurrent()
        prefix("Turn")
        assertEquals("Turn left at the station", pipeline.state.value.listeningDraft?.translation)
        assertEquals("Turn", pipeline.state.value.listeningDraft?.repeatedPrefix)
        prefix("Turn left")
        assertEquals("Turn left at the station", pipeline.state.value.listeningDraft?.translation)
        pipeline.stop()
        pipeline.stop()
        assertEquals(1, f.capture.stopCalls)
        val stopping = pipeline.state.value
        assertFalse(stopping.captureActive)
        assertNull(stopping.transcripts.single().translation)
        assertEquals(stopping.transcripts.single().id, stopping.listeningDraft?.itemId)
        assertEquals("Turn left", stopping.listeningDraft?.translation)
        assertNull(stopping.listeningDraft?.repeatedPrefix)
        prefix("Turn right")
        assertEquals("Turn right", pipeline.state.value.listeningDraft?.translation)
        assertNull(pipeline.state.value.listeningDraft?.repeatedPrefix)
        held.complete("Stop")
        runCurrent()
        prefix("Obsolete")
        assertNull(pipeline.state.value.listeningDraft)
        assertEquals("Stop", pipeline.state.value.transcripts.single().translation)
        assertFalse(pipeline.state.value.sessionActive)
    }

    @Test fun firstPreviewStreamsAcrossItsCutAndNeverConsumesOrOvertakesAFinal() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true, overlap = true)
        val preview = CompletableDeferred<String>()
        val first = CompletableDeferred<String>()
        f.draftTranslation.translate = { preview.await() }
        f.translation.gate = first
        // Binding the ready local delegate establishes its lease epoch during readiness.
        f.translation.onAvailability = { f.draftTranslation.listeningDraftEpoch.value++ }
        assertTrue(f.pipeline.start(pair))
        f.capture.draft(0, 1)
        f.capture.emit(segment(2)) // Cut already queued before the first ASR gets CPU.
        f.capture.draft(1, 3)
        f.capture.emit(segment(4))
        runCurrent()
        val prefix = requireNotNull(f.draftTranslation.prefix)
        prefix("Early target")
        assertEquals("Early target", f.pipeline.state.value.listeningDraft?.translation)
        assertTrue(f.pipeline.state.value.transcripts.isEmpty())
        assertEquals(listOf(1, 2), f.recognition.samples)
        assertEquals(listOf("heard-1"), f.draftTranslation.calls)
        assertEquals(0, f.translation.calls)

        preview.complete("Provisional sentence")
        runCurrent()
        prefix("Obsolete preview")
        assertEquals("Provisional sentence", f.pipeline.state.value.listeningDraft?.translation)
        assertEquals(listOf(1, 2, 4), f.recognition.samples)
        assertEquals(1, f.translation.calls)
        f.translation.gate = null
        first.complete("First full sentence")
        runCurrent()
        prefix("Old words")
        assertNull(f.pipeline.state.value.listeningDraft)
        assertEquals(listOf("First full sentence", "heard-4 translated"), f.pipeline.state.value.transcripts.map { it.translation })
        assertEquals(0, f.pipeline.state.value.droppedSegments)
        f.pipeline.stop()
    }

    @Test fun stoppedOrReplacedPreviewCannotRepublishEvenIfNativeMtHasNotReturned() = runTest {
        for (stop in listOf(true, false)) {
            val f = Fixture(this, SpeechSegmentPolicy.Listening, drafts = true, overlap = true)
            val native = CompletableDeferred<String>()
            f.draftTranslation.translate = { withContext(NonCancellable) { native.await() } }
            f.pipeline.start(pair)
            f.capture.draft(0, 1)
            f.capture.emit(segment(2))
            runCurrent()
            val prefix = requireNotNull(f.draftTranslation.prefix)
            prefix("Live")
            assertEquals("Live", f.pipeline.state.value.listeningDraft?.translation)
            if (stop) f.pipeline.stop() else {
                f.draftTranslation.listeningDraftEpoch.value++
                f.pipeline.invalidateListeningDraft()
            }
            prefix("Late")
            assertNull(f.pipeline.state.value.listeningDraft)
            native.complete("Retired")
            runCurrent()
            assertNull(f.pipeline.state.value.listeningDraft)
            if (!stop) f.pipeline.stop()
            runCurrent()
            assertEquals("heard-2 translated", f.pipeline.state.value.transcripts.single().translation)
            assertFalse(f.pipeline.state.value.sessionActive)
        }
    }

    @Test fun failedLookaheadBecomesAnOrderedGapWithoutRepeatingRecognition() = runTest {
        val f = Fixture(this, SpeechSegmentPolicy.Listening, overlap = true)
        val first = CompletableDeferred<String>()
        f.translation.gate = first
        f.pipeline.start(pair)
        f.capture.emit(segment(1))
        runCurrent()
        f.recognition.nextResult = "  "
        f.capture.emit(segment(2))
        f.capture.emit(segment(3))
        runCurrent()
        assertEquals(listOf(1, 2), f.recognition.samples)
        assertEquals(0, f.pipeline.state.value.droppedSegments)
        f.pipeline.stop()
        f.translation.gate = null
        first.complete("One")
        runCurrent()
        val state = f.pipeline.state.value
        assertEquals(listOf(1, 2, 3), f.recognition.samples)
        assertEquals(listOf("One", null, "heard-3 translated"), state.transcripts.map { it.translation })
        assertEquals(SpeechFailureReason.EMPTY_TRANSCRIPT, state.transcripts[1].error?.reason)
        assertEquals(1, state.droppedSegments)
    }

    private companion object DraftFixtures {
        val pair = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
        fun draftSnapshot(generation: Long, value: Int) =
            ListeningDraftSnapshot.fromPcm(generation, value.toLong(), shortArrayOf(value.toShort()), 0, 1)
    }

    private class Fixture(scope: kotlinx.coroutines.CoroutineScope, policy: SpeechSegmentPolicy, drafts: Boolean = false,
        stream: Boolean = false, overlap: Boolean = false) {
        val capture = FakeCapture()
        val recognition = FakeRecognition()
        val translation = FakeTranslation()
        val models = FakeModels()
        val draftTranslation = FakeDraftTranslation()
        val pipeline = SpeechToTextPipeline(capture, recognition, models, translation, scope, policy = policy,
            listeningDraftTranslation = draftTranslation.takeIf { drafts }, listeningStream = stream,
            initialListeningPreview = drafts && !stream, overlapListeningStages = overlap)
    }

    private class FakeCapture : SpeechCaptureEngine {
        override fun interruptCurrent() = Unit
        var listener: SpeechCaptureListener? = null
        var extraFinal: SpeechSegment? = null
        var startCalls = 0
        var stopCalls = 0
        var finalSegment: SpeechSegment? = null
        var startFailure: SpeechCaptureException? = null
        var microphoneOwned = false
        val stopStarted = CompletableDeferred<Unit>()
        var stopGate: CompletableDeferred<Unit>? = null
        var stopFailure: Throwable? = null

        override suspend fun start(listener: SpeechCaptureListener) {
            startCalls++
            startFailure?.let { throw it }
            check(!microphoneOwned)
            microphoneOwned = true
            this.listener = listener
        }

        override suspend fun stop(flush: Boolean): SpeechSegment? {
            stopCalls++
            stopStarted.complete(Unit)
            withContext(NonCancellable) {
                stopGate?.await()
                microphoneOwned = false
            }
            stopFailure?.let { throw it }
            if (flush) extraFinal?.let { requireNotNull(listener).onFinalSegment(it) }
            val pending = finalSegment
            finalSegment = null
            return if (flush) pending else null
        }

        fun emit(segment: SpeechSegment) = requireNotNull(listener).onSegment(segment)
        fun draft(generation: Long, value: Int) = (listener as ListeningDraftCaptureListener).onListeningDraft(draftSnapshot(generation, value))

        override fun close() = Unit
    }

    private class FakeRecognition : SpeechRecognitionEngine {
        var calls = 0
        var failNext = false
        var blockNext: CompletableDeferred<String>? = null
        var ignoreCancellationOnGate = false
        var nextResult: String? = null
        val samples = mutableListOf<Int>()

        override suspend fun recognize(pair: LanguagePair, segment: SpeechSegment): String {
            calls++
            samples += segment.copyPcm().first().toInt()
            if (failNext) {
                failNext = false
                error("ASR failed")
            }
            val gate = blockNext
            if (gate != null) {
                val result = if (ignoreCancellationOnGate) {
                    withContext(NonCancellable) { gate.await() }
                } else {
                    gate.await()
                }
                if (result.isNotEmpty()) return result
            }
            nextResult?.let {
                nextResult = null
                return it
            }
            return "heard-${segment.copyPcm().first()}"
        }

        override fun close() = Unit
    }

    private class FakeTranslation : TranslationEngine {
        var gate: CompletableDeferred<String>? = null
        var holdNative = false
        override val preparation = kotlinx.coroutines.flow.MutableStateFlow(TranslationPreparationState(TranslationPreparationPhase.READY))
        var calls = 0
        var failNext = false

        var onAvailability: () -> Unit = {}
        override suspend fun modelAvailability(): ModelAvailability {
            onAvailability()
            return ModelAvailability.READY
        }
        override suspend fun prepare() = ModelAvailability.READY
        override suspend fun translate(pair: LanguagePair, text: String): String {
            calls++
            if (failNext) {
                failNext = false
                error("MT failed")
            }
            val pending = gate ?: return "$text translated"
            return if (holdNative) withContext(NonCancellable) { pending.await() } else pending.await()
        }

        override fun close() = Unit
    }

    private class FakeModels : SpeechModelRepository {
        var ready = true
        override val models = MutableStateFlow<List<SpeechModelStatus>>(emptyList())
        override suspend fun install() = Unit
        override suspend fun isReady(pair: LanguagePair) = ready
        override fun close() = Unit
    }

    private fun segment(value: Int) = SpeechSegment.fromPcm(shortArrayOf(value.toShort()))

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (actual: Throwable) {
            assertTrue("Expected ${T::class.java.simpleName}, got ${actual::class.java.simpleName}", actual is T)
            return
        }
        fail("Expected ${T::class.java.simpleName}")
    }
}
