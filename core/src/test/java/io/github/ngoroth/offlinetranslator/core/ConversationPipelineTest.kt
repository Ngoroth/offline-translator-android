package io.github.ngoroth.offlinetranslator.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationPipelineTest {
    @Test fun disabledOutputCompletesTextThenReopensWithoutUsingVoicesOrReportingLatency() = runTest {
        val fixture = Fixture(this, speechOutputEnabled = false)
        fixture.output.ready = SpeechOutputReadiness.MISSING_LOCAL_VOICE
        fixture.output.rejectUse = true
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment(1_000_000_000L, measured = true))
        runCurrent()
        val row = fixture.pipeline.state.value.transcripts.single()
        assertEquals("No bus today", row.translation)
        assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
        assertNull(row.latencyMillis)
        assertFalse(row.latencyMeasured)
        assertTrue(fixture.pipeline.state.value.captureActive)
        assertEquals(2, fixture.capture.starts)
        assertEquals(0, fixture.output.started)
        assertEquals(0, fixture.output.quotaQueries)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun mutePreservesRecognitionAndTranslationWithoutAcceptingBusySpeech() = runTest {
        val fixture = Fixture(this)
        fixture.pipeline.start()
        runCurrent()
        val recognition = CompletableDeferred<Unit>()
        val first = fixture.capture.listener
        fixture.recognition.gate = recognition
        fixture.capture.emit(segment())
        runCurrent()
        assertFalse(fixture.capture.microphoneOwned)
        requireNotNull(first).onSegment(segment())
        fixture.pipeline.disableSpeechOutput()
        recognition.complete(Unit)
        runCurrent()
        val completed = fixture.pipeline.state.value.transcripts.single()
        assertEquals("No bus today", completed.translation)
        assertEquals(ConversationTranscriptStatus.COMPLETE, completed.status)
        assertEquals(0, fixture.output.started)
        assertEquals(2, fixture.capture.starts)
        assertTrue(fixture.pipeline.state.value.captureActive)
        val translating = CompletableDeferred<Unit>()
        fixture.translation.translationGate = translating
        fixture.capture.emit(segment())
        runCurrent()
        assertEquals(ConversationPhase.TRANSLATING, fixture.pipeline.state.value.phase)
        assertFalse(fixture.capture.microphoneOwned)
        val request = fixture.pipeline.disableSpeechOutput()
        assertEquals(SpeechOutputReadiness.READY, fixture.pipeline.prepareSpeechOutput(request))
        assertTrue(fixture.pipeline.enableSpeechOutput(request))
        fixture.pipeline.disableSpeechOutput()
        translating.complete(Unit)
        runCurrent()
        assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.pipeline.state.value.transcripts.last().status)
        assertEquals(0, fixture.output.started)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun muteDuringCaptureReleaseStillWaitsBeforeRecognitionThenReopensExactlyOnce() = runTest {
        val fixture = Fixture(this)
        fixture.pipeline.start()
        runCurrent()
        val reader = CompletableDeferred<Unit>()
        fixture.capture.stopGate = reader
        fixture.capture.emit(segment())
        runCurrent()
        fixture.pipeline.disableSpeechOutput()
        runCurrent()
        assertFalse(fixture.pipeline.state.value.captureActive)
        assertEquals(1, fixture.capture.starts)
        assertTrue(fixture.pipeline.state.value.transcripts.isEmpty())
        assertEquals(0, fixture.recognition.calls)
        assertEquals(0, fixture.translation.calls)
        reader.complete(Unit)
        runCurrent()
        assertEquals(2, fixture.capture.starts)
        assertTrue(fixture.pipeline.state.value.captureActive)
        assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.pipeline.state.value.transcripts.single().status)
        assertEquals(0, fixture.output.started)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun mutedNativeOutputMustQuiesceBeforeCaptureOrARevokedEnableCanFinish() = runTest {
        val fixture = Fixture(this)
        fixture.pipeline.start()
        runCurrent()
        val native = CompletableDeferred<Unit>()
        fixture.output.gate = native
        fixture.output.ignoreCancellation = true
        fixture.capture.emit(segment())
        runCurrent()
        fixture.pipeline.disableSpeechOutput()
        runCurrent()
        assertFalse(fixture.pipeline.state.value.captureActive)
        val enabling = fixture.pipeline.disableSpeechOutput()
        val prepared = async { fixture.pipeline.prepareSpeechOutput(enabling) }
        runCurrent()
        assertFalse(prepared.isCompleted)
        fixture.pipeline.disableSpeechOutput()
        native.complete(Unit)
        runCurrent()
        assertNull(prepared.await())
        assertFalse(fixture.pipeline.enableSpeechOutput(enabling))
        assertFalse(fixture.pipeline.speechOutputEnabled.value)
        assertTrue(fixture.pipeline.state.value.captureActive)
        assertEquals(2, fixture.capture.starts)
        assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.pipeline.state.value.transcripts.single().status)
        fixture.capture.emit(segment())
        runCurrent()
        assertEquals(2, fixture.pipeline.state.value.transcripts.size)
        assertEquals(1, fixture.output.started)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun muteDuringStartupReadinessOrWarmUpContinuesSameSilentSession() = runTest {
        for (warming in listOf(false, true)) {
            val fixture = Fixture(this)
            val barrier = CompletableDeferred<Unit>()
            if (warming) fixture.output.prepareGate = barrier else fixture.output.readinessGate = barrier
            fixture.pipeline.start()
            runCurrent()
            assertFalse(fixture.pipeline.state.value.captureActive)
            fixture.pipeline.disableSpeechOutput()
            runCurrent()
            assertTrue(fixture.pipeline.state.value.sessionActive)
            assertTrue(fixture.pipeline.state.value.captureActive)
            barrier.complete(Unit)
            fixture.capture.emit(segment())
            runCurrent()
            assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.pipeline.state.value.transcripts.single().status)
            assertEquals(0, fixture.output.started)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun enableSpeaksOnlyNewResultsAndStopWinsOverMutedNativeSettlement() = runTest {
        val fixture = Fixture(this, speechOutputEnabled = false)
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        val completed = fixture.pipeline.state.value.transcripts.single()
        val enabling = fixture.pipeline.disableSpeechOutput()
        assertEquals(SpeechOutputReadiness.READY, fixture.pipeline.prepareSpeechOutput(enabling))
        assertTrue(fixture.pipeline.enableSpeechOutput(enabling))
        assertEquals(0, fixture.output.started)
        val native = CompletableDeferred<Unit>()
        fixture.output.gate = native
        fixture.output.ignoreCancellation = true
        fixture.capture.emit(segment())
        runCurrent()
        fixture.pipeline.disableSpeechOutput()
        fixture.pipeline.interruptCurrent()
        native.complete(Unit)
        runCurrent()
        assertFalse(fixture.pipeline.state.value.sessionActive)
        assertFalse(fixture.pipeline.state.value.captureActive)
        assertEquals(completed, fixture.pipeline.state.value.transcripts.first())
        assertEquals("No bus today", fixture.pipeline.state.value.transcripts.last().translation)
        assertEquals(2, fixture.capture.starts)
        assertFalse(fixture.pipeline.enableSpeechOutput(enabling))
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun retainedOutputReleaseFaultCannotBecomeABenignMuteOrPermitRestart() = runTest {
        val fixture = Fixture(this)
        fixture.pipeline.start()
        runCurrent()
        fixture.output.gate = CompletableDeferred()
        fixture.capture.emit(segment())
        runCurrent()
        val failure = IllegalStateException("Native audio focus release failed")
        fixture.output.releaseFailure = failure
        fixture.pipeline.disableSpeechOutput()
        runCurrent()
        assertFalse(fixture.pipeline.state.value.sessionActive)
        assertFalse(fixture.pipeline.state.value.captureActive)
        assertEquals(ConversationFailure.PLAYBACK_FAILED, fixture.pipeline.state.value.failure)
        assertSame(failure, fixture.pipeline.stop().exceptionOrNull())
        assertContainsFailure(failure, runCatching { fixture.pipeline.start() }.exceptionOrNull())
        assertEquals(1, fixture.capture.starts)
    }

    @Test fun undeterminedTextIsRetainedWithoutTranslationAndNextTurnCanSucceed() = runTest {
        val fixture = Fixture(this)
        fixture.recognition.result = UndeterminedLanguage("Сто сорок шесть куруш")
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        val uncertain = fixture.pipeline.state.value.transcripts.single()
        assertEquals("Сто сорок шесть куруш", uncertain.original)
        assertNull(uncertain.direction)
        assertNull(uncertain.translation)
        assertEquals(ConversationTranscriptStatus.ERROR, uncertain.status)
        assertEquals(ConversationFailure.UNDETERMINED_LANGUAGE, uncertain.failure)
        assertEquals(ConversationFailure.UNDETERMINED_LANGUAGE, fixture.pipeline.state.value.failure)
        assertTrue(fixture.capture.running)
        assertEquals(0, fixture.translation.calls)
        assertEquals(0, fixture.output.started)
        fixture.recognition.result = null
        fixture.capture.emit(segment())
        runCurrent()
        assertEquals(uncertain, fixture.pipeline.state.value.transcripts.first())
        assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.pipeline.state.value.transcripts.last().status)
        assertNull(fixture.pipeline.state.value.failure)
        assertEquals(1, fixture.translation.calls)
        assertEquals(1, fixture.output.started)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun blankUndeterminedTextNeverBecomesASuccessfulTurn() = runTest {
        for (text in listOf("", " \t")) {
            val fixture = Fixture(this)
            fixture.recognition.result = UndeterminedLanguage(text)
            fixture.pipeline.start()
            runCurrent()
            fixture.capture.emit(segment())
            runCurrent()
            val row = fixture.pipeline.state.value.transcripts.single()
            assertEquals(text, row.original)
            assertEquals(ConversationFailure.UNDETERMINED_LANGUAGE, row.failure)
            assertNull(row.direction)
            assertNull(row.translation)
            assertEquals(0, fixture.translation.calls)
            assertEquals(0, fixture.output.started)
            assertTrue(fixture.pipeline.state.value.sessionActive)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun microphoneIsSuspendedDuringOutputAndAutomaticallyResumesWithoutEcho() = runTest {
        val fixture = Fixture(this)
        val playback = CompletableDeferred<Unit>()
        fixture.output.gate = playback
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        assertEquals(ConversationPhase.SPEAKING, fixture.pipeline.state.value.phase)
        assertFalse(fixture.capture.running)
        assertFalse(fixture.pipeline.state.value.captureActive)
        fixture.capture.emit(segment()) // A late reader callback containing the phone's own sound.
        runCurrent()
        assertEquals(1, fixture.pipeline.state.value.transcripts.size)
        playback.complete(Unit)
        runCurrent()
        assertTrue(fixture.capture.running)
        assertEquals(ConversationPhase.LISTENING, fixture.pipeline.state.value.phase)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun stopRejectsLateNativeResultsAndNeverStartsTheirTranslationOrPlayback() = runTest {
        val fixture = Fixture(this)
        val native = CompletableDeferred<Unit>()
        fixture.recognition.gate = native
        fixture.recognition.ignoreCancellation = true
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        fixture.pipeline.interruptCurrent()
        assertFalse(fixture.capture.running)
        assertFalse(fixture.pipeline.state.value.sessionActive)
        assertEquals(ConversationTranscriptStatus.INTERRUPTED, fixture.pipeline.state.value.transcripts.single().status)
        native.complete(Unit)
        runCurrent()
        assertEquals(0, fixture.output.started)
        assertEquals(0, fixture.translation.calls)
        assertNull(fixture.pipeline.state.value.transcripts.single().translation)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun stopDuringCapturePauseWaitsForReaderReleaseBeforeRestart() = runTest {
        val fixture = Fixture(this)
        val teardown = CompletableDeferred<Unit>()
        fixture.capture.stopGate = teardown
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        assertTrue(fixture.capture.microphoneOwned)
        assertFalse(fixture.capture.running)
        val stop = async { fixture.pipeline.stop() }
        runCurrent()
        assertFalse(stop.isCompleted)
        val restart = async { fixture.pipeline.start() }
        runCurrent()
        assertFalse(restart.isCompleted)
        teardown.complete(Unit)
        runCurrent()
        stop.await().getOrThrow()
        assertTrue(restart.await())
        runCurrent()
        assertEquals(0, fixture.output.started)
        assertEquals(0, fixture.recognition.calls)
        assertEquals(0, fixture.translation.calls)
        assertTrue(fixture.capture.running)
        assertEquals(ConversationPhase.LISTENING, fixture.pipeline.state.value.phase)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun clearWaitsForCancelledNativeOwnershipBeforeANewSessionCanListen() = runTest {
        val fixture = Fixture(this)
        val native = CompletableDeferred<Unit>()
        fixture.recognition.gate = native
        fixture.recognition.ignoreCancellation = true
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        val clear = async { fixture.pipeline.clear() }
        runCurrent()
        val start = async { fixture.pipeline.start() }
        runCurrent()
        assertFalse(start.isCompleted)
        assertFalse(fixture.capture.running)
        fixture.recognition.gate = null
        native.complete(Unit)
        runCurrent()
        clear.await().getOrThrow()
        assertTrue(start.await())
        runCurrent()
        assertTrue(fixture.pipeline.state.value.sessionActive)
        assertTrue(fixture.pipeline.state.value.transcripts.isEmpty())
        assertTrue(fixture.capture.running)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun busyBurstsAndRetiredCallbacksCannotBecomeTurnsOrMutateFreshCapture() = runTest {
        val fixture = Fixture(this)
        val native = CompletableDeferred<Unit>()
        fixture.recognition.gate = native
        fixture.pipeline.start()
        runCurrent()
        val retired = requireNotNull(fixture.capture.listener)
        val speech = segment()
        retired.onSegment(speech)
        assertFalse(fixture.pipeline.state.value.captureActive)
        runCurrent()
        repeat(32_000) { retired.onSegment(speech) }
        assertEquals(1, fixture.recognition.calls)
        assertFalse(fixture.capture.microphoneOwned)
        native.complete(Unit)
        runCurrent()
        val fresh = fixture.pipeline.state.value
        assertTrue(fresh.captureActive)
        assertEquals(ConversationTranscriptStatus.COMPLETE, fresh.transcripts.single().status)
        retired.onSegment(speech)
        retired.onFailure(SpeechCaptureFailure.READ_FAILED)
        runCurrent()
        assertEquals(fresh, fixture.pipeline.state.value)
        assertEquals(1, fixture.recognition.calls)
        fixture.capture.emit(speech)
        runCurrent()
        assertEquals(2, fixture.pipeline.state.value.transcripts.size)
        assertEquals(2, fixture.recognition.calls)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun callbackBeforeStartReturnsDoesNotPublishCaptureOrPermitRecognitionBeforeRelease() = runTest {
        val fixture = Fixture(this, speechOutputEnabled = false)
        val start = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.capture.beforeStartReturns = { listener ->
            listener.onSegment(segment())
            listener.onSegment(segment())
            start.await()
        }
        fixture.capture.stopGate = release
        try {
            fixture.pipeline.start()
            runCurrent()
            assertFalse(fixture.pipeline.state.value.captureActive)
            assertEquals(ConversationPhase.UNDERSTANDING, fixture.pipeline.state.value.phase)
            assertEquals(0, fixture.recognition.calls)
            start.complete(Unit)
            runCurrent()
            assertTrue(fixture.capture.microphoneOwned)
            assertFalse(fixture.pipeline.state.value.captureActive)
            assertEquals(0, fixture.recognition.calls)
            fixture.capture.beforeStartReturns = null
            release.complete(Unit)
            runCurrent()
            assertFalse(fixture.recognition.sawMicrophoneOwned)
            assertEquals(1, fixture.recognition.calls)
            assertEquals(2, fixture.capture.starts)
            assertTrue(fixture.pipeline.state.value.captureActive)
        } finally {
            start.complete(Unit)
            release.complete(Unit)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun slowPrefixDoesNotHoldCaptureOrAllowParallelRecognitionAndTheNextSpeakerCanReverseDirection() = runTest(timeout = 10.seconds) {
        for (system in listOf(false, true)) {
            val fixture = startConversation(system = system)
            val native = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val playback = CompletableDeferred<Unit>()
            fixture.recognition.gate = native
            fixture.capture.stopGate = release
            fixture.output.gate = playback
            val opening = fixture.capture.conversation
            try {
                assertEquals(!system, opening.supportsJoinedRecognition)
                assertEquals(!system, opening.canRecognizePendingSegment())
                opening.commitPart()
                assertFalse(opening.canRecognizePendingSegment())
                assertFalse(opening.offerPendingSegment(prefixEnd, suffix))
                fixture.recognition.entered.await()
                assertFalse(opening.canRecognizePendingSegment())
                fixture.assertListeningWithoutResult()
                assertTrue(fixture.capture.running)
                assertFalse(fixture.capture.stopStarted.isCompleted)
                assertEquals(
                    listOf(RecognitionRequest(prefix, part = !system, microphoneOwned = true)),
                    fixture.recognition.requests,
                )

                opening.onTerminal(prefixEnd, suffix)
                assertFalse(fixture.pipeline.state.value.captureActive)
                assertEquals(ConversationPhase.UNDERSTANDING, fixture.pipeline.state.value.phase)
                opening.sendLateSpeech()
                runCurrent()
                assertTrue(fixture.capture.stopStarted.isCompleted)
                assertTrue(fixture.capture.microphoneOwned)
                assertFalse(fixture.capture.running)
                release.complete(Unit)
                runCurrent()
                assertFalse(fixture.capture.microphoneOwned)
                assertFalse(fixture.recognition.returned.isCompleted)
                assertEquals(1, fixture.recognition.calls)
                fixture.assertNoResult()

                native.complete(Unit)
                fixture.pipeline.state.first { it.phase == ConversationPhase.SPEAKING }
                runCurrent()
                val speaking = fixture.pipeline.state.value.transcripts.single()
                assertEquals(original, speaking.original)
                assertEquals(direction, speaking.direction)
                assertEquals("One, one one!", speaking.translation)
                assertEquals(ConversationTranscriptStatus.SPEAKING, speaking.status)
                assertEquals(501L, speaking.latencyMillis)
                assertTrue(speaking.latencyMeasured)
                assertEquals(
                    listOf(
                        RecognitionRequest(prefix, part = !system, microphoneOwned = true),
                        RecognitionRequest(suffix, part = !system),
                    ),
                    fixture.recognition.requests,
                )
                assertEquals(listOf(direction to original), fixture.translation.requests)
                assertEquals(listOf(direction.target to speaking.translation), fixture.output.spoken)
                opening.sendLateSpeech()
                runCurrent()
                assertEquals(1, fixture.capture.starts)
                assertFalse(fixture.capture.microphoneOwned)
                assertFalse(fixture.pipeline.state.value.captureActive)

                playback.complete(Unit)
                runCurrent()
                val fresh = fixture.pipeline.state.value
                assertTrue(fresh.captureActive)
                assertEquals(2, fixture.capture.starts)
                assertEquals(speaking.copy(status = ConversationTranscriptStatus.COMPLETE), fresh.transcripts.single())
                opening.sendLateSpeech()
                runCurrent()
                assertEquals(fresh, fixture.pipeline.state.value)
                assertEquals(2, fixture.recognition.calls)

                val reply = RecognizedUtterance(direction.reverse(), "The train leaves tomorrow.")
                fixture.recognition.result = reply
                fixture.translation.result = "Поезд отправляется завтра."
                fixture.capture.emit(segment())
                runCurrent()
                val rows = fixture.pipeline.state.value.transcripts
                assertEquals(2, rows.size)
                assertEquals(fresh.transcripts.single(), rows.first())
                assertEquals(reply.direction, rows.last().direction)
                assertEquals(reply.text, rows.last().original)
                assertEquals(listOf(direction to original, reply.direction to reply.text), fixture.translation.requests)
                assertEquals(direction.source to fixture.translation.result, fixture.output.spoken.last())
                assertEquals(2, fixture.output.started)
                assertEquals(3, fixture.capture.starts)
            } finally {
                native.complete(Unit)
                release.complete(Unit)
                playback.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun matchedPendingSingleOrSuffixUsesOneDecodeAndOnlyPublishesAfterReleaseWithFinalTiming() = runTest {
        for (split in listOf(false, true)) {
            val fixture = startConversation()
            val opening = openingForPendingSegment(fixture, split)
            val pending = segment()
            val release = CompletableDeferred<Unit>()
            fixture.capture.stopGate = release
            fixture.recognition.result = if (split) lastResult else RecognizedUtterance(direction, original)
            val expected = buildList {
                if (split) add(RecognitionRequest(prefix, part = true, microphoneOwned = true))
                add(RecognitionRequest(pending, part = split, microphoneOwned = true))
            }
            try {
                val start = if (split) prefixEnd else 0L
                assertTrue(opening.offerPendingSegment(start, pending))
                assertFalse(opening.canRecognizePendingSegment())
                runCurrent()
                assertEquals(expected, fixture.recognition.requests)
                assertFalse(opening.canRecognizePendingSegment())
                fixture.assertListeningWithoutResult()
                assertTrue(fixture.capture.running)
                assertFalse(fixture.capture.stopStarted.isCompleted)

                val terminal = pending.withSpeechEndTime(999_999_999L, speechEndMeasured = split)
                assertNull(pending.speechEndNanos)
                assertTrue(terminal.sharesPcmWith(pending))
                opening.onTerminal(start, terminal)
                assertFalse(fixture.pipeline.state.value.captureActive)
                runCurrent()
                assertTrue(fixture.capture.stopStarted.isCompleted)
                assertTrue(fixture.capture.microphoneOwned)
                fixture.assertNoResult()

                release.complete(Unit)
                runCurrent()
                assertEquals(expected, fixture.recognition.requests)
                val row = fixture.pipeline.state.value.transcripts.single()
                assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
                assertEquals(original, row.original)
                assertEquals(501L, row.latencyMillis)
                assertEquals(split, row.latencyMeasured)
                assertEquals(listOf(direction to original), fixture.translation.requests)
                assertEquals(listOf(direction.target to fixture.translation.result), fixture.output.spoken)
                assertEquals(2, fixture.capture.starts)
                assertTrue(fixture.capture.conversation.canRecognizePendingSegment())
                assertFalse(opening.canRecognizePendingSegment())
            } finally {
                release.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun matchedPendingFailureIsPrivateUntilFinalizationAndNeverRetried() = runTest {
        for (split in listOf(false, true)) {
            val fixture = startConversation()
            val opening = openingForPendingSegment(fixture, split)
            val pending = segment()
            val native = CompletableDeferred<Unit>()
            if (split) fixture.recognition.gate = native
            fixture.recognition.failNext = true
            val start = if (split) prefixEnd else 0L
            assertTrue(opening.offerPendingSegment(start, pending))
            runCurrent()
            fixture.assertListeningWithoutResult()
            assertEquals(RecognitionRequest(pending, part = split, microphoneOwned = true), fixture.recognition.requests.last())

            val terminal = pending.withSpeechEndTime(1_000_000_000L, speechEndMeasured = true)
            opening.onTerminal(start, terminal)
            runCurrent()
            if (split) {
                assertFalse(fixture.capture.microphoneOwned)
                fixture.assertNoResult()
                native.complete(Unit)
                runCurrent()
            }
            assertEquals(if (split) 2 else 1, fixture.recognition.calls)
            val row = fixture.pipeline.state.value.transcripts.single()
            assertEquals(if (split) ConversationTranscriptStatus.INCOMPLETE else ConversationTranscriptStatus.ERROR, row.status)
            assertEquals(ConversationFailure.RECOGNITION_FAILED, row.failure)
            assertEquals(if (split) firstResult.text else "", row.original)
            fixture.assertRecoverableFailure(row)
        }
    }

    @Test fun identicalSamplesInDifferentStorageCannotReuseACompletedPendingSingleOrSuffix() = runTest {
        for (split in listOf(false, true)) {
            val fixture = startConversation()
            val opening = openingForPendingSegment(fixture, split)
            val pending = segment()
            val resumed = if (split) suffix else segment()
            fixture.recognition.result = RecognizedUtterance(direction.reverse(), "Discard this")
            val start = if (split) prefixEnd else 0L
            assertTrue(opening.offerPendingSegment(start, pending))
            runCurrent()
            fixture.assertListeningWithoutResult()
            assertFalse(resumed.sharesPcmWith(pending))
            fixture.recognition.result = RecognizedUtterance(direction, original)
            opening.onTerminal(start, resumed)
            runCurrent()

            assertEquals(
                buildList {
                    if (split) add(RecognitionRequest(prefix, part = true, microphoneOwned = true))
                    add(RecognitionRequest(pending, part = split, microphoneOwned = true))
                    add(RecognitionRequest(resumed, part = split))
                },
                fixture.recognition.requests,
            )
            assertEquals(original, fixture.pipeline.state.value.transcripts.single().original)
            assertEquals(listOf(direction to original), fixture.translation.requests)
            assertEquals(listOf(direction.target to fixture.translation.result), fixture.output.spoken)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun resumedSpeechWaitsForObsoleteRecognitionBeforePrefixOrJoinedDecodeAndIgnoresItsFailure() = runTest {
        for (split in listOf(false, true)) {
            val fixture = startConversation(recognizePrefix = {
                if (split) firstResult else RecognizedUtterance(direction, original)
            })
            val opening = fixture.capture.conversation
            val native = CompletableDeferred<Unit>()
            val pending = segment()
            fixture.recognition.gate = native
            fixture.recognition.ignoreCancellation = true
            fixture.recognition.failNext = true
            try {
                assertTrue(opening.offerPendingSegment(0, pending))
                runCurrent()
                val pendingRequest = RecognitionRequest(pending, microphoneOwned = true)
                assertEquals(listOf(pendingRequest), fixture.recognition.requests)
                opening.invalidatePendingSegment()
                if (split) opening.commitPart() else opening.onTerminal(0, prefix, suffix)
                runCurrent()
                assertFalse(fixture.recognition.returned.isCompleted)
                assertEquals(listOf(pendingRequest), fixture.recognition.requests)
                if (split) {
                    fixture.assertListeningWithoutResult()
                    assertTrue(fixture.capture.running)
                } else {
                    assertFalse(fixture.capture.microphoneOwned)
                    assertEquals(0, fixture.translation.calls)
                    assertEquals(0, fixture.output.started)
                }

                native.complete(Unit)
                runCurrent()
                if (split) {
                    fixture.assertListeningWithoutResult()
                    assertFalse(opening.canRecognizePendingSegment())
                    assertEquals(RecognitionRequest(prefix, part = true, microphoneOwned = true), fixture.recognition.requests.last())
                    opening.onTerminal(prefixEnd, suffix)
                    runCurrent()
                }
                assertEquals(
                    if (split) listOf(
                        pendingRequest,
                        RecognitionRequest(prefix, part = true, microphoneOwned = true),
                        RecognitionRequest(suffix, part = true),
                    ) else listOf(pendingRequest, RecognitionRequest(prefix, second = suffix)),
                    fixture.recognition.requests,
                )
                val row = fixture.pipeline.state.value.transcripts.single()
                assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
                assertEquals(original, row.original)
                assertEquals(listOf(direction to original), fixture.translation.requests)
                assertEquals(listOf(direction.target to fixture.translation.result), fixture.output.spoken)
                assertEquals(2, fixture.capture.starts)
            } finally {
                native.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun pendingRemainderRequiresSettledPredecessorsAndReusesOnlyThisOpeningAndInterval() = runTest {
        val fixture = startConversation()
        val pending = segment()
        val terminal = pending.withSpeechEndTime(1_000_000_000L, speechEndMeasured = true)
        fixture.recognition.recognizeInput = {
            RecognizedUtterance(direction, "part${fixture.recognition.calls}")
        }
        val opening = fixture.capture.conversation
        val firstEnd = opening.commitPart(startSample = 4_000_000_000L)
        val end = opening.commitPart(firstEnd, cut = ConversationSpeechCut.FORCED)
        assertFalse(opening.offerPendingSegment(end, pending))
        runCurrent()
        assertTrue(opening.canRecognizePendingSegment())
        assertFalse(opening.offerPendingSegment(end + 1, pending))
        assertTrue(opening.offerPendingSegment(end, pending))
        assertFalse(opening.offerPendingSegment(end, pending))
        runCurrent()
        fixture.assertListeningWithoutResult()
        opening.onTerminal(end, terminal)
        runCurrent()
        assertEquals("part1 part2 part3", fixture.pipeline.state.value.transcripts.single().original)
        assertEquals(RecognitionRequest(pending, part = true, microphoneOwned = true), fixture.recognition.requests.last())
        assertEquals(3, fixture.recognition.calls)

        for (resumed in listOf(false, true)) {
            val next = fixture.capture.conversation
            assertTrue(next.offerPendingSegment(91L, pending))
            runCurrent()
            if (resumed) {
                next.invalidatePendingSegment()
                assertFalse(next.canRecognizePendingSegment())
                assertFalse(next.offerPendingSegment(91L, pending))
            }
            next.onTerminal(if (resumed) 91L else 92L, terminal)
            runCurrent()
            assertEquals(RecognitionRequest(terminal), fixture.recognition.requests.last())
        }
        assertEquals(listOf("part1 part2 part3", "part5", "part7"), fixture.translation.requests.map { it.second })
        assertEquals(4, fixture.capture.starts)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun supersededPendingPermissionReleaseOrProviderRevocationStillStopsBeforeQueuedSpeech() = runTest {
        val release = IllegalStateException("Recognition release failed")
        for ((failure, reason) in listOf(
            CancellationException("Recognition revoked") to null,
            SpeechRecognitionPermissionException() to ConversationFailure.PERMISSION_DENIED,
            SpeechRecognitionReleaseException(release) to ConversationFailure.RECOGNITION_FAILED,
        )) {
            val fixture = startConversation()
            val opening = fixture.capture.conversation
            val native = CompletableDeferred<Unit>()
            fixture.recognition.recognizeInput = {
                withContext(NonCancellable) { native.await() }
                throw failure
            }
            try {
                assertTrue(opening.offerPendingSegment(0, segment()))
                runCurrent()
                opening.invalidatePendingSegment()
                opening.commitPart()
                opening.onTerminal(prefixEnd, suffix)
                runCurrent()
                assertFalse(fixture.capture.microphoneOwned)
                assertEquals(1, fixture.recognition.calls)
                native.complete(Unit)
                runCurrent()
                assertFalse(fixture.pipeline.state.value.sessionActive)
                assertEquals(reason, fixture.pipeline.state.value.failure)
                fixture.assertNoResult()
                assertEquals(1, fixture.recognition.calls)
                assertEquals(1, fixture.capture.starts)
            } finally {
                native.complete(Unit)
                val stopped = fixture.pipeline.clear()
                if (failure is SpeechRecognitionReleaseException) assertSame(release, stopped.exceptionOrNull())
                else stopped.getOrThrow()
            }
        }
    }

    @Test fun providerCancellationPermissionLossAndReleaseFailureRevokePendingRecognitionWithoutAnEndpoint() = runTest {
        val release = IllegalStateException("Recognition release failed")
        for ((failure, reason) in listOf(
            CancellationException("Recognition revoked") to null,
            SpeechRecognitionPermissionException() to ConversationFailure.PERMISSION_DENIED,
            SpeechRecognitionReleaseException(release) to ConversationFailure.RECOGNITION_FAILED,
        )) {
            val fixture = startConversation()
            val opening = fixture.capture.conversation
            fixture.recognition.recognizeInput = { throw failure }
            assertTrue(opening.offerPendingSegment(0, segment()))
            runCurrent()
            assertFalse(fixture.pipeline.state.value.sessionActive)
            assertFalse(fixture.pipeline.state.value.captureActive)
            assertFalse(fixture.capture.microphoneOwned)
            assertTrue(fixture.capture.stopStarted.isCompleted)
            if (reason != null) fixture.assertStopped(reason) else assertNull(fixture.pipeline.state.value.failure)
            opening.sendLateSpeech()
            runCurrent()
            fixture.assertNoResult()
            assertEquals(1, fixture.recognition.calls)
            assertEquals(1, fixture.capture.starts)
            if (failure is SpeechRecognitionReleaseException) {
                assertSame(release, fixture.pipeline.stop().exceptionOrNull())
                assertContainsFailure(release, runCatching { fixture.pipeline.start() }.exceptionOrNull())
                assertSame(release, fixture.pipeline.clear().exceptionOrNull())
            } else fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun stopOrReaderFailureReleasesCaptureBeforeJoiningPendingRecognitionAndRejectsLateConfirmation() = runTest {
        for (readerFailed in listOf(false, true)) {
            val fixture = startConversation()
            val opening = fixture.capture.conversation
            val pending = segment()
            val native = CompletableDeferred<Unit>()
            fixture.recognition.gate = native
            fixture.recognition.ignoreCancellation = true
            try {
                assertTrue(opening.offerPendingSegment(0, pending))
                runCurrent()
                assertTrue(fixture.recognition.entered.isCompleted)
                if (readerFailed) opening.onFailure(SpeechCaptureFailure.READ_FAILED) else fixture.pipeline.interruptCurrent()
                assertFalse(fixture.pipeline.state.value.captureActive)
                opening.onSegment(pending.withSpeechEndTime(1_000_000_000L, speechEndMeasured = true))
                runCurrent()
                if (readerFailed) fixture.assertStopped(ConversationFailure.CAPTURE_FAILED)
                assertFalse(fixture.capture.microphoneOwned)
                assertFalse(fixture.recognition.returned.isCompleted)
                fixture.assertNoResult()
                val stop = async { fixture.pipeline.stop() }
                runCurrent()
                val restart = async { fixture.pipeline.start() }
                runCurrent()
                assertFalse(stop.isCompleted)
                assertFalse(restart.isCompleted)
                assertEquals(1, fixture.capture.starts)
                native.complete(Unit)
                stop.await().getOrThrow()
                assertTrue(restart.await())
                runCurrent()
                opening.sendLateSpeech()
                runCurrent()
                assertEquals(1, fixture.recognition.calls)
                assertEquals(2, fixture.capture.starts)
                fixture.assertListeningWithoutResult()
            } finally {
                native.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun failedCaptureReleaseDiscardsMatchedPendingSpeechAndRetainsLateRecognitionReleaseFailure() = runTest {
        val fixture = startConversation()
        val native = CompletableDeferred<Unit>()
        val captureFailure = IllegalStateException("Capture release failed")
        val recognitionFailure = IllegalStateException("Recognition release failed")
        val pending = segment()
        fixture.recognition.gate = native
        fixture.recognition.ignoreCancellation = true
        fixture.recognition.recognizeInput = { throw SpeechRecognitionReleaseException(recognitionFailure) }
        fixture.capture.stopFailure = captureFailure
        try {
            assertTrue(fixture.capture.conversation.offerPendingSegment(0, pending))
            runCurrent()
            assertTrue(fixture.recognition.entered.isCompleted)
            fixture.capture.emit(pending.withSpeechEndTime(1_000_000_000L, speechEndMeasured = true))
            runCurrent()
            fixture.assertStopped(ConversationFailure.CAPTURE_FAILED)
            assertFalse(fixture.capture.microphoneOwned)
            val stop = async { fixture.pipeline.stop() }
            runCurrent()
            assertFalse(stop.isCompleted)
            native.complete(Unit)
            assertSame(captureFailure, stop.await().exceptionOrNull())
            assertSame(recognitionFailure, captureFailure.suppressed.single())
            assertContainsFailure(captureFailure, runCatching { fixture.pipeline.start() }.exceptionOrNull())
            assertEquals(1, fixture.capture.starts)
            assertEquals(1, fixture.recognition.calls)
            fixture.assertNoResult()
        } finally {
            native.complete(Unit)
            fixture.pipeline.stop()
        }
    }

    @Test fun terminalBeforeStartReturnsCannotPublishListeningOrBypassReleaseAndStartFailureDiscardsBothParts() = runTest(timeout = 10.seconds) {
        for (failed in listOf(false, true)) {
            val fixture = Fixture(this)
            val start = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fixture.capture.beforeStartReturns = { listener ->
                val opening = listener as ConversationSpeechCaptureListener
                opening.commitPart()
                opening.onTerminal(prefixEnd, suffix)
                opening.sendLateSpeech()
                start.await()
                if (failed) throw SpeechCaptureException(SpeechCaptureFailure.MICROPHONE_UNAVAILABLE)
            }
            fixture.capture.stopGate = release
            try {
                fixture.pipeline.start()
                runCurrent()
                assertFalse(fixture.pipeline.state.value.captureActive)
                assertEquals(ConversationPhase.UNDERSTANDING, fixture.pipeline.state.value.phase)
                fixture.assertNoResult()
                fixture.capture.beforeStartReturns = null
                start.complete(Unit)
                runCurrent()
                assertTrue(fixture.capture.stopStarted.isCompleted)
                assertFalse(fixture.pipeline.state.value.captureActive)
                assertTrue(fixture.recognition.requests.all { it.first === prefix })
                fixture.assertNoResult()
                release.complete(Unit)
                runCurrent()
                val settled = fixture.awaitSettlement()
                if (failed) {
                    assertEquals(ConversationFailure.MICROPHONE_UNAVAILABLE, settled.failure)
                    assertFalse(settled.sessionActive)
                    assertFalse(fixture.capture.microphoneOwned)
                    assertEquals(1, fixture.capture.starts)
                    assertTrue(fixture.recognition.requests.all { it.first === prefix })
                    fixture.assertNoResult()
                } else {
                    assertTrue(settled.captureActive)
                    assertEquals(2, fixture.capture.starts)
                    assertEquals(listOf(prefix, suffix), fixture.recognition.requests.map { it.first })
                    assertFalse(fixture.recognition.requests.last().microphoneOwned)
                    assertEquals(ConversationTranscriptStatus.COMPLETE, settled.transcripts.single().status)
                }
            } finally {
                start.complete(Unit)
                release.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun completedPrefixIsPrivateAndMutingDuringRecognitionOrReleaseDoesNotLoseTheFinalText() = runTest(timeout = 10.seconds) {
        for (muteDuringRelease in listOf(false, true)) {
            val fixture = startConversation()
            val native = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fixture.recognition.gate = native
            fixture.capture.stopGate = release
            try {
                fixture.capture.conversation.commitPart()
                fixture.recognition.entered.await()
                if (!muteDuringRelease) fixture.pipeline.disableSpeechOutput()
                native.complete(Unit)
                fixture.recognition.returned.await()
                runCurrent()
                fixture.assertListeningWithoutResult()
                fixture.capture.conversation.onTerminal(prefixEnd, suffix)
                runCurrent()
                if (muteDuringRelease) fixture.pipeline.disableSpeechOutput()
                assertTrue(fixture.capture.stopStarted.isCompleted)
                assertEquals(1, fixture.recognition.calls)
                fixture.assertNoResult()
                release.complete(Unit)
                val state = fixture.awaitSettlement()
                assertTrue(state.captureActive)
                assertEquals(2, fixture.capture.starts)
                val row = state.transcripts.single()
                assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
                assertEquals(original, row.original)
                assertEquals(fixture.translation.result, row.translation)
                assertNull(row.latencyMillis)
                assertFalse(row.latencyMeasured)
                assertEquals(1, fixture.translation.calls)
                assertEquals(0, fixture.output.started)
            } finally {
                native.complete(Unit)
                release.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun enableAtFinalTranslationThenMuteWaitsForActualPlaybackSettlementBeforeReopening() = runTest(timeout = 10.seconds) {
        val fixture = startConversation(speechOutputEnabled = false)
        val translation = CompletableDeferred<Unit>()
        val playback = CompletableDeferred<Unit>()
        fixture.translation.translationGate = translation
        fixture.output.gate = playback
        fixture.output.ignoreCancellation = true
        try {
            fixture.submitParts()
            fixture.pipeline.state.first { it.phase == ConversationPhase.TRANSLATING }
            val generation = fixture.pipeline.disableSpeechOutput()
            assertEquals(SpeechOutputReadiness.READY, fixture.pipeline.prepareSpeechOutput(generation))
            assertTrue(fixture.pipeline.enableSpeechOutput(generation))
            translation.complete(Unit)
            runCurrent()
            assertEquals(listOf(direction.target to fixture.translation.result), fixture.output.spoken)
            fixture.pipeline.disableSpeechOutput()
            runCurrent()
            assertFalse(fixture.pipeline.state.value.captureActive)
            assertFalse(fixture.capture.microphoneOwned)
            assertEquals(1, fixture.capture.starts)
            playback.complete(Unit)
            runCurrent()
            assertTrue(fixture.pipeline.state.value.captureActive)
            assertEquals(2, fixture.capture.starts)
            assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.pipeline.state.value.transcripts.single().status)
            assertEquals(1, fixture.output.started)
        } finally {
            translation.complete(Unit)
            playback.complete(Unit)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun uncutInputUsesOneJoinedDecodeAfterReleaseAndOnlyTheFinalEstimatedClock() = runTest {
        val fixture = startConversation()
        val first = SpeechSegment.fromPcm(ShortArray(166_400))
        val last = SpeechSegment.fromPcm(ShortArray(166_400), speechEndNanos = 1_000_000_000L)
        val release = CompletableDeferred<Unit>()
        fixture.capture.stopGate = release
        try {
            val opening = fixture.capture.conversation
            opening.onTerminal(0, first, last)
            assertFalse(fixture.pipeline.state.value.captureActive)
            assertEquals(ConversationPhase.UNDERSTANDING, fixture.pipeline.state.value.phase)
            opening.sendLateSpeech()
            runCurrent()
            assertTrue(fixture.capture.stopStarted.isCompleted)
            assertEquals(0, fixture.recognition.calls)
            fixture.assertNoResult()
            release.complete(Unit)
            runCurrent()
            assertEquals(listOf(RecognitionRequest(first, second = last)), fixture.recognition.requests)
            val row = fixture.pipeline.state.value.transcripts.single()
            assertEquals(500L, row.latencyMillis)
            assertFalse(row.latencyMeasured)
            assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
            assertEquals(listOf(direction to row.original), fixture.translation.requests)
            assertEquals(listOf(direction.target to row.translation), fixture.output.spoken)
            assertEquals(2, fixture.capture.starts)
        } finally {
            release.complete(Unit)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun systemAcceptsFifteenSecondsThenProcessesLongerSpeechAsSequentialRequests() = runTest {
        val fixture = startConversation(system = true)
        val first = fixture.capture.conversation
        assertFalse(first.supportsJoinedRecognition)
        assertFalse(first.canRecognizePendingSegment())
        assertFalse(first.offerPendingSegment(0, prefix))
        val full = SpeechSegment.fromPcm(ShortArray(240_000))
        fixture.capture.emit(full)
        runCurrent()
        val completed = fixture.pipeline.state.value.transcripts.single()
        assertEquals(ConversationTranscriptStatus.COMPLETE, completed.status)
        val opening = fixture.capture.conversation
        val cut = SpeechSegment.fromPcm(ShortArray(160_000))
        val tail = SpeechSegment.fromPcm(ShortArray(80_001))
        val end = opening.commitPart(segment = cut, cut = ConversationSpeechCut.FORCED)
        runCurrent()
        assertFalse(opening.offerPendingSegment(end, tail))
        opening.onTerminal(end, tail)
        runCurrent()
        val rows = fixture.pipeline.state.value.transcripts
        assertEquals(completed, rows.first())
        assertEquals("${completed.original} ${completed.original}", rows.last().original)
        assertEquals(ConversationTranscriptStatus.COMPLETE, rows.last().status)
        assertEquals(
            listOf(RecognitionRequest(full), RecognitionRequest(cut, microphoneOwned = true), RecognitionRequest(tail)),
            fixture.recognition.requests,
        )
        assertEquals(2, fixture.translation.calls)
        assertEquals(2, fixture.output.started)
        assertEquals(3, fixture.capture.starts)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun invalidCommittedIntervalsAreRefusedWithoutLosingTheRetainedTail() = runTest {
        val short = SpeechSegment.fromPcm(ShortArray(95_999))
        for ((start, part) in listOf(
            prefixEnd to short, -1L to prefix, 0L to prefix, prefixEnd - 1 to prefix,
            prefixEnd + 1 to prefix, Long.MAX_VALUE to prefix,
        )) {
            val fixture = startConversation()
            val opening = fixture.capture.conversation
            opening.commitPart()
            assertEquals(ConversationSpeechAdmission.EXHAUSTED, opening.offerPart(start, part, ConversationSpeechCut.QUIET))
            assertFalse(opening.canRecognizePendingSegment())
            opening.onTerminal(prefixEnd, suffix, failure = ConversationFailure.SPEECH_TOO_LONG)
            runCurrent()
            fixture.assertStopped(ConversationFailure.SPEECH_TOO_LONG)
            assertEquals(listOf(prefix, suffix), fixture.recognition.requests.map { it.first })
            fixture.assertIncomplete(original, ConversationFailure.SPEECH_TOO_LONG)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun invalidTerminalNeverReplaysAnAcceptedPartOrDecodesOversizedOrUnsupportedJoinedStorage() = runTest {
        val first = SpeechSegment.fromPcm(ShortArray(166_400))
        val last = SpeechSegment.fromPcm(ShortArray(166_401))
        val invalid = listOf<ConversationSpeechCaptureListener.() -> Unit>(
            { onTerminal(prefixEnd, first, last) },
            { onTerminal(prefixEnd - 1, suffix) },
            { onTerminal(prefixEnd + 1, suffix) },
            { onSegment(suffix) },
            { onTerminal(prefixEnd, SpeechSegment.fromPcm(ShortArray(188_672)), last, ConversationFailure.CAPTURE_FAILED) },
        )
        for (emit in invalid) {
            val fixture = startConversation()
            val opening = fixture.capture.conversation
            opening.commitPart()
            opening.emit()
            assertFalse(fixture.pipeline.state.value.captureActive)
            opening.sendLateSpeech()
            runCurrent()
            fixture.assertStopped(ConversationFailure.SPEECH_TOO_LONG)
            fixture.assertIncomplete(firstResult.text, ConversationFailure.SPEECH_TOO_LONG)
            assertEquals(listOf(prefix), fixture.recognition.requests.map { it.first })
            assertEquals(1, fixture.capture.starts)
            assertFalse(fixture.capture.microphoneOwned)
            fixture.pipeline.clear().getOrThrow()
        }
        for (system in listOf(false, true)) {
            val fixture = startConversation(system = system)
            fixture.capture.conversation.onTerminal(0, first, if (system) suffix else last)
            runCurrent()
            fixture.assertStopped(ConversationFailure.SPEECH_TOO_LONG)
            assertEquals(0, fixture.recognition.calls)
            assertEquals(0, fixture.translation.calls)
            assertEquals(0, fixture.output.started)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun limitOrSourceFailureReleasesCaptureDespiteUnfinishedPrefixAndRequiresExplicitRestart() = runTest(timeout = 10.seconds) {
        for (failure in listOf(ConversationFailure.SPEECH_TOO_LONG, ConversationFailure.PERMISSION_DENIED, ConversationFailure.CAPTURE_FAILED)) {
            val fixture = startConversation()
            val native = CompletableDeferred<Unit>()
            fixture.recognition.gate = native
            fixture.recognition.ignoreCancellation = true
            val opening = fixture.capture.conversation
            try {
                opening.commitPart()
                fixture.recognition.entered.await()
                val denied = failure == ConversationFailure.PERMISSION_DENIED
                if (denied) opening.onFailure(SpeechCaptureFailure.PERMISSION_DENIED)
                else opening.onTerminal(prefixEnd, suffix, failure = failure)
                assertFalse(fixture.pipeline.state.value.captureActive)
                opening.sendLateSpeech()
                runCurrent()
                assertFalse(fixture.capture.microphoneOwned)
                assertFalse(fixture.recognition.returned.isCompleted)
                if (denied) {
                    fixture.assertStopped(failure)
                    fixture.assertNoResult()
                } else {
                    fixture.assertDraining("", failure)
                    assertFalse(fixture.pipeline.start())
                }
                native.complete(Unit)
                fixture.recognition.returned.await()
                runCurrent()
                assertEquals(1, fixture.capture.starts)
                fixture.assertStopped(failure)
                if (denied) fixture.assertNoResult() else fixture.assertIncomplete(original, failure)
                assertTrue(fixture.pipeline.start())
                runCurrent()
                val fresh = fixture.pipeline.state.value
                assertTrue(fresh.captureActive)
                assertNull(fresh.failure)
                opening.sendLateSpeech()
                runCurrent()
                assertEquals(fresh, fixture.pipeline.state.value)
                assertTrue(fresh.transcripts.isEmpty())
                assertEquals(if (denied) 1 else 2, fixture.recognition.calls)
                fixture.capture.emit(segment())
                runCurrent()
                assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.pipeline.state.value.transcripts.single().status)
                assertEquals(3, fixture.capture.starts)
            } finally {
                native.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun exactWaitingSampleBudgetAllowsNormalJoinedTailAndReusesCapacityOnTransfer() = runTest {
        val fixture = startConversation()
        val opening = fixture.capture.conversation
        val waiting = waitingParts()
        val first = SpeechSegment.fromPcm(ShortArray(166_400))
        val last = SpeechSegment.fromPcm(ShortArray(166_400), speechEndNanos = 1_000_000_000L)
        val gate = CompletableDeferred<Unit>()
        fixture.recognition.gate = gate
        fixture.recognition.recognizeInput = { RecognizedUtterance(direction, "n${fixture.recognition.calls}") }
        try {
            var end = 0L
            for (part in waiting) end = opening.commitPart(end, part, ConversationSpeechCut.FORCED)
            assertEquals(8_388_608L, end)
            runCurrent()
            assertEquals(listOf(RecognitionRequest(waiting.first(), part = true, microphoneOwned = true)), fixture.recognition.requests)
            // The active slot is no longer charged, even before the request completes.
            end = opening.commitPart(end, waiting.first())
            assertFalse(opening.offerPendingSegment(end, first))
            fixture.assertListeningWithoutResult()
            opening.onTerminal(end, first, last)
            runCurrent()
            assertFalse(fixture.capture.microphoneOwned)
            assertEquals(1, fixture.recognition.calls)
            fixture.assertNoResult()
            gate.complete(Unit)
            runCurrent()
            val requests = fixture.recognition.requests
            assertEquals(waiting + waiting.first(), requests.dropLast(1).map { it.first })
            assertTrue(requests.dropLast(1).all { it.part && it.second == null })
            assertEquals(RecognitionRequest(first, second = last), requests.last())
            val expected = (1..waiting.size + 2).joinToString(" ") { "n$it" }
            val row = fixture.pipeline.state.value.transcripts.single()
            assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
            assertEquals(expected, row.original)
            assertEquals(listOf(direction to expected), fixture.translation.requests)
            assertEquals(1, fixture.output.started)
            assertEquals(2, fixture.capture.starts)
        } finally {
            gate.complete(Unit)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun firstNonFittingPartDrainsThroughUnalignedReadEndWithoutWaitingToShowSettledText() = runTest {
        val waiting = waitingParts()
        for (oneSampleOver in listOf(false, true)) {
            val fixture = startConversation(system = oneSampleOver)
            val opening = fixture.capture.conversation
            val blocked = CompletableDeferred<Unit>()
            val reason = ConversationFailure.SPEECH_TOO_LONG
            val refused = if (oneSampleOver) SpeechSegment.fromPcm(ShortArray(96_001)) else prefix
            val second = SpeechSegment.fromPcm(ShortArray(if (oneSampleOver) 177_535 else 177_536))
            val first = SpeechSegment.fromPcm(ShortArray(177_536))
            val queue = if (oneSampleOver) waiting.dropLast(1) else waiting
            fixture.recognition.recognizeInput = {
                val ordinal = fixture.recognition.calls
                if (ordinal == 2) blocked.await()
                RecognizedUtterance(direction, "n$ordinal")
            }
            try {
                var end = opening.commitPart()
                runCurrent()
                end = opening.commitPart(end)
                runCurrent()
                for (part in queue) end = opening.commitPart(end, part)
                assertEquals(if (oneSampleOver) 8_292_608L else 8_388_608L, end - 2 * prefixEnd)
                assertEquals(ConversationSpeechAdmission.EXHAUSTED, opening.offerPart(end, refused, ConversationSpeechCut.FORCED))
                assertEquals(2, fixture.recognition.calls)
                opening.onTerminal(end, first, second, reason)
                assertFalse(fixture.pipeline.state.value.captureActive)
                opening.sendLateSpeech()
                runCurrent()
                val snapshot = fixture.assertDraining("n1", reason)
                assertFalse(fixture.capture.microphoneOwned)
                assertEquals(2, fixture.recognition.calls)
                assertFalse(fixture.pipeline.start())
                blocked.complete(Unit)
                runCurrent()
                val expected = listOf(prefix, prefix) + queue + listOf(first, second)
                assertEquals(expected, fixture.recognition.requests.map { it.first })
                assertTrue(fixture.recognition.requests.all { it.part == !oneSampleOver && it.second == null })
                assertTrue(fixture.recognition.requests.drop(2).none { it.microphoneOwned })
                val recovered = fixture.assertIncomplete((1..expected.size).joinToString(" ") { "n$it" }, reason)
                assertEquals(snapshot.id, recovered.id)
                fixture.assertStopped(reason)
                assertEquals(1, fixture.capture.starts)
                assertTrue(fixture.pipeline.start())
                runCurrent()
                opening.sendLateSpeech()
                fixture.assertListeningWithoutResult()
                fixture.capture.emit(segment())
                runCurrent()
                val next = fixture.pipeline.state.value.transcripts.single()
                assertEquals("n${expected.size + 1}", next.original)
                assertEquals(ConversationTranscriptStatus.COMPLETE, next.status)
            } finally {
                blocked.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun textReservationsChargeActiveAndWaitingPartsAndLeaveRoomForBothRecoveryRequests() = runTest {
        // The first piece needs no separator. 3,841 + 255 × (4,096 + 1) fits exactly.
        val full = "а".repeat(4_096)
        val reason = ConversationFailure.SPEECH_TOO_LONG
        for (extra in 0..1) {
            val fixture = startConversation()
            val opening = fixture.capture.conversation
            val blocked = CompletableDeferred<Unit>()
            val first = "я".repeat(3_841 + extra)
            fixture.recognition.recognizeInput = {
                val ordinal = fixture.recognition.calls
                if (ordinal == 252) blocked.await()
                RecognizedUtterance(direction, if (ordinal == 1) first else full)
            }
            try {
                var end = 0L
                repeat(251) {
                    end = opening.commitPart(end)
                    runCurrent()
                }
                fixture.assertListeningWithoutResult()
                end = opening.commitPart(end)
                runCurrent()
                repeat(2 - extra) { end = opening.commitPart(end) }
                assertEquals(ConversationSpeechAdmission.EXHAUSTED, opening.offerPart(end, prefix, ConversationSpeechCut.QUIET))
                assertFalse(opening.offerPendingSegment(end, prefix))
                opening.onTerminal(end, prefix, prefix, reason)
                runCurrent()
                val snapshot = fixture.assertDraining(first + " $full".repeat(250), reason)
                assertEquals(252, fixture.recognition.calls)
                blocked.complete(Unit)
                runCurrent()
                val expected = first + " $full".repeat(255 - extra)
                val row = fixture.assertIncomplete(expected, reason)
                assertEquals(1_048_576 - extra * 4_096, row.original.length)
                assertEquals(snapshot.id, row.id)
                assertEquals(256 - extra, fixture.recognition.calls)
                fixture.assertStopped(reason)
            } finally {
                blocked.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun stopFreezesOnlySettledRecoveryAndClearErasesItWithoutReleasingOwnershipEarly() = runTest {
        for (clear in listOf(false, true)) {
            val fixture = startConversation()
            val opening = fixture.capture.conversation
            val second = CompletableDeferred<Unit>()
            val third = CompletableDeferred<Unit>()
            val reason = ConversationFailure.SPEECH_TOO_LONG
            fixture.recognition.recognizeInput = {
                val ordinal = fixture.recognition.calls
                when (ordinal) {
                    2 -> second.await()
                    3 -> withContext(NonCancellable) { third.await() }
                }
                RecognizedUtterance(direction, "n$ordinal")
            }
            try {
                var end = opening.commitPart()
                runCurrent()
                end = opening.commitPart(end)
                runCurrent()
                repeat(2) { end = opening.commitPart(end) }
                opening.onTerminal(end, prefix, suffix, reason)
                runCurrent()
                val snapshot = fixture.assertDraining("n1", reason)
                second.complete(Unit)
                runCurrent()
                assertEquals(3, fixture.recognition.calls)
                fixture.pipeline.interruptCurrent()
                assertFalse(fixture.pipeline.state.value.sessionActive)
                val frozen = fixture.assertIncomplete("n1 n2", reason)
                assertEquals(snapshot.id, frozen.id)
                val stopping = async { if (clear) fixture.pipeline.clear() else fixture.pipeline.stop() }
                runCurrent()
                assertFalse(stopping.isCompleted)
                assertFalse(fixture.capture.microphoneOwned)
                opening.sendLateSpeech()
                third.complete(Unit)
                stopping.await().getOrThrow()
                runCurrent()
                assertEquals(3, fixture.recognition.calls)
                assertEquals(1, fixture.capture.starts)
                if (clear) assertEquals(ConversationState(), fixture.pipeline.state.value)
                else assertEquals(frozen, fixture.assertIncomplete("n1 n2", reason))
                assertTrue(fixture.pipeline.start())
                runCurrent()
                opening.sendLateSpeech()
                fixture.assertListeningWithoutResult()
            } finally {
                second.complete(Unit)
                third.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun failedReadReleasesTheReaderAndDrainsItsRealTailOnlyAfterAnObsoletePendingRequestSettles() = runTest {
        val fixture = startConversation()
        val opening = fixture.capture.conversation
        val blocked = CompletableDeferred<Unit>()
        val pending = segment()
        val readEnd = SpeechSegment.fromPcm(ShortArray(120_013))
        val reason = ConversationFailure.CAPTURE_FAILED
        fixture.recognition.recognizeInput = {
            when (it) {
                prefix -> RecognizedUtterance(direction, "first")
                pending -> {
                    withContext(NonCancellable) { blocked.await() }
                    RecognizedUtterance(direction, "obsolete")
                }
                readEnd -> RecognizedUtterance(direction, "last")
                else -> RecognizedUtterance(direction, "middle")
            }
        }
        val retained = SpeechSegment.fromPcm(ShortArray(120_012))
        try {
            opening.commitPart()
            runCurrent()
            assertTrue(opening.offerPendingSegment(prefixEnd, pending))
            runCurrent()
            opening.onTerminal(prefixEnd, retained, readEnd, reason)
            runCurrent()
            val snapshot = fixture.assertDraining("first", reason)
            assertFalse(fixture.capture.microphoneOwned)
            assertEquals(2, fixture.recognition.calls)
            blocked.complete(Unit)
            runCurrent()
            fixture.assertStopped(reason)
            val row = fixture.assertIncomplete("first middle last", reason)
            assertEquals(snapshot.id, row.id)
            assertNull(row.latencyMillis)
            assertEquals(
                listOf(
                    RecognitionRequest(prefix, part = true, microphoneOwned = true),
                    RecognitionRequest(pending, part = true, microphoneOwned = true),
                    RecognitionRequest(retained, part = true),
                    RecognitionRequest(readEnd, part = true),
                ),
                fixture.recognition.requests,
            )
            assertEquals(1, fixture.capture.starts)
        } finally {
            blocked.complete(Unit)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun fatalCleanupOrAuthorizationDuringDrainKeepsOnlySafeTextAndSupersedesExhaustion() = runTest {
        for (reason in listOf(ConversationFailure.CAPTURE_FAILED, ConversationFailure.PERMISSION_DENIED, ConversationFailure.RECOGNITION_FAILED)) {
            val fixture = startConversation()
            val opening = fixture.capture.conversation
            val release = IllegalStateException("Release failed")
            val blocked = CompletableDeferred<Unit>()
            fixture.recognition.recognizeInput = {
                if (fixture.recognition.calls == 1) RecognizedUtterance(direction, "safe")
                else {
                    withContext(NonCancellable) { blocked.await() }
                    when (reason) {
                        ConversationFailure.PERMISSION_DENIED -> throw SpeechRecognitionPermissionException()
                        ConversationFailure.RECOGNITION_FAILED -> throw SpeechRecognitionReleaseException(release)
                        else -> RecognizedUtterance(direction, "late")
                    }
                }
            }
            try {
                var end = opening.commitPart()
                runCurrent()
                end = opening.commitPart(end)
                runCurrent()
                if (reason == ConversationFailure.CAPTURE_FAILED) fixture.capture.stopFailure = release
                end = opening.commitPart(end)
                opening.onTerminal(end, suffix, failure = ConversationFailure.SPEECH_TOO_LONG)
                runCurrent()
                assertFalse(fixture.capture.microphoneOwned)
                if (reason == ConversationFailure.CAPTURE_FAILED) fixture.assertStopped(reason)
                else fixture.assertDraining("safe", ConversationFailure.SPEECH_TOO_LONG)
                blocked.complete(Unit)
                runCurrent()
                fixture.assertStopped(reason)
                val row = fixture.pipeline.state.value.transcripts.single()
                assertEquals("safe", row.original)
                assertEquals(ConversationTranscriptStatus.INCOMPLETE, row.status)
                assertEquals(2, fixture.recognition.calls)
                assertEquals(0, fixture.translation.calls)
                assertEquals(0, fixture.output.started)
                assertEquals(1, fixture.capture.starts)
                if (reason != ConversationFailure.PERMISSION_DENIED) {
                    assertSame(release, fixture.pipeline.stop().exceptionOrNull())
                    assertContainsFailure(release, runCatching { fixture.pipeline.start() }.exceptionOrNull())
                }
            } finally {
                blocked.complete(Unit)
                fixture.pipeline.clear()
            }
        }
    }

    @Test fun cancellationByCurrentSystemServiceRevokesCaptureWithoutWaitingForAnEndpoint() = runTest(timeout = 10.seconds) {
        val fixture = startConversation(system = true, recognizePrefix = { throw CancellationException("Service revoked") })
        val opening = fixture.capture.conversation
        opening.commitPart()
        fixture.capture.stopStarted.await()
        fixture.pipeline.state.first { !it.sessionActive }
        runCurrent()
        assertFalse(fixture.capture.running)
        assertFalse(fixture.capture.microphoneOwned)
        assertFalse(fixture.pipeline.state.value.captureActive)
        opening.sendLateSpeech()
        runCurrent()
        assertEquals(1, fixture.recognition.calls)
        assertEquals(1, fixture.capture.starts)
        fixture.assertNoResult()
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun stopAndClearRevokePendingPrefixOrSuffixAndJoinLateNativeWorkBeforeReuse() = runTest(timeout = 10.seconds) {
        for (clear in listOf(false, true)) for (duringSuffix in listOf(false, true)) {
            val native = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<Unit>()
            suspend fun blocked(): RecognizedUtterance {
                entered.complete(Unit)
                withContext(NonCancellable) { native.await() }
                return RecognizedUtterance(direction, "late")
            }
            val fixture = startConversation(
                recognizePrefix = { if (duringSuffix) firstResult else blocked() },
                recognizeSuffix = { blocked() },
            )
            val opening = fixture.capture.conversation
            try {
                opening.commitPart()
                if (duringSuffix) opening.onTerminal(prefixEnd, suffix)
                else opening.commitPart(prefixEnd)
                entered.await()
                fixture.pipeline.interruptCurrent()
                val revoked = fixture.pipeline.state.value
                assertFalse(revoked.captureActive)
                assertFalse(revoked.sessionActive)
                assertFalse(fixture.capture.running)
                if (!duringSuffix) assertTrue(revoked.transcripts.isEmpty())
                opening.sendLateSpeech()
                val terminal = async { if (clear) fixture.pipeline.clear() else fixture.pipeline.stop() }
                runCurrent()
                val restart = async { fixture.pipeline.start() }
                runCurrent()
                assertFalse(fixture.capture.microphoneOwned)
                assertFalse(terminal.isCompleted)
                assertFalse(restart.isCompleted)
                assertEquals(1, fixture.capture.starts)
                assertEquals(revoked, fixture.pipeline.state.value)
                native.complete(Unit)
                terminal.await().getOrThrow()
                assertTrue(restart.await())
                runCurrent()
                val fresh = fixture.pipeline.state.value
                assertTrue(fresh.captureActive)
                assertEquals(2, fixture.capture.starts)
                opening.sendLateSpeech()
                runCurrent()
                assertEquals(fresh, fixture.pipeline.state.value)
                fixture.assertNoResult()
                assertEquals(if (duringSuffix) 2 else 1, fixture.recognition.calls)
            } finally {
                native.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun failedCaptureCleanupWhilePrefixIsPendingRetainsBothFaultsAndNeverRecognizesTail() = runTest(timeout = 10.seconds) {
        val fixture = startConversation()
        val native = CompletableDeferred<Unit>()
        val primary = IllegalStateException("Capture interruption failed")
        val secondary = IllegalStateException("Reader release failed")
        fixture.recognition.gate = native
        fixture.recognition.ignoreCancellation = true
        try {
            fixture.capture.conversation.commitPart()
            fixture.recognition.entered.await()
            fixture.capture.interruptFailure = primary
            fixture.capture.stopFailure = secondary
            fixture.capture.conversation.onTerminal(prefixEnd, suffix)
            runCurrent()
            fixture.assertStopped(ConversationFailure.CAPTURE_FAILED)
            assertFalse(fixture.capture.microphoneOwned)
            val stop = async { fixture.pipeline.stop() }
            runCurrent()
            assertFalse(stop.isCompleted)
            native.complete(Unit)
            assertSame(primary, stop.await().exceptionOrNull())
            assertSame(secondary, primary.suppressed.single())
            assertSame(primary, fixture.pipeline.clear().exceptionOrNull())
            assertContainsFailure(primary, runCatching { fixture.pipeline.start() }.exceptionOrNull())
            assertEquals(1, fixture.capture.starts)
            assertEquals(1, fixture.recognition.calls)
            fixture.assertNoResult()
        } finally {
            native.complete(Unit)
            fixture.pipeline.stop()
        }
    }

    @Test fun emptyOrFailedRecognitionOfEitherPartPreservesTheOtherAsIncompleteAndNextTurnRecovers() = runTest(timeout = 10.seconds) {
        val failures = listOf<suspend () -> ConversationRecognitionResult>(
            { RecognizedUtterance(direction, " \t") },
            { RecognizedUtterance(direction, "") },
            { error("Recognition failed") },
        )
        for (failedPart in failures) for (first in listOf(true, false)) {
            val fixture = startConversation(
                recognizePrefix = if (first) failedPart else ({ firstResult }),
                recognizeSuffix = if (first) ({ lastResult }) else failedPart,
            )
            val opening = fixture.capture.conversation
            opening.commitPart()
            runCurrent()
            fixture.assertListeningWithoutResult()
            assertEquals(!first, opening.canRecognizePendingSegment())
            opening.onTerminal(prefixEnd, suffix)
            val state = fixture.awaitSettlement()
            val failed = state.transcripts.single()
            assertEquals(ConversationTranscriptStatus.INCOMPLETE, failed.status)
            assertEquals(ConversationFailure.RECOGNITION_FAILED, failed.failure)
            assertEquals(if (first) lastResult.text else firstResult.text, failed.original)
            assertNull(failed.direction)
            assertNull(failed.translation)
            fixture.assertRecoverableFailure(failed)
        }
    }

    @Test fun failedMiddleIntervalLeavesOneGapAndCannotSuppressLaterSuccessOrStartTranslation() = runTest {
        for (failure in listOf(null, UnsupportedSpeechLanguageException(), IllegalStateException("Recognition failed"))) {
            val fixture = startConversation()
            val opening = fixture.capture.conversation
            fixture.recognition.recognizeInput = {
                when (fixture.recognition.calls) {
                    1 -> RecognizedUtterance(direction, "17, 17 ")
                    2 -> if (failure != null) throw failure else RecognizedUtterance(direction, "  ")
                    3 -> RecognizedUtterance(direction, " нет")
                    4 -> RecognizedUtterance(direction, "нет!")
                    else -> null
                }
            }
            var end = 0L
            repeat(3) { end = opening.commitPart(end) }
            runCurrent()
            fixture.assertListeningWithoutResult()
            assertFalse(opening.canRecognizePendingSegment())
            opening.onTerminal(end, suffix)
            runCurrent()
            assertEquals(4, fixture.recognition.calls)
            val reason = if (failure is UnsupportedSpeechLanguageException) ConversationFailure.UNSUPPORTED_LANGUAGE
                else ConversationFailure.RECOGNITION_FAILED
            val row = fixture.assertIncomplete("17, 17\nнет нет!", reason)
            assertNull(row.direction)
            fixture.assertRecoverableFailure(row)
        }
    }

    @Test fun laterDirectionConflictMakesEverySeamAmbiguousWithoutGuessingOrDroppingRepeatedText() = runTest {
        val fixture = startConversation()
        val pair = LanguagePair(LanguageCatalog.JAPANESE, LanguageCatalog.ENGLISH)
        fixture.recognition.recognizeInput = {
            when (fixture.recognition.calls) {
                1, 2 -> RecognizedUtterance(pair, "はい")
                3 -> RecognizedUtterance(pair.reverse(), "yes")
                else -> null
            }
        }
        val opening = fixture.capture.conversation
        opening.commitPart()
        opening.commitPart(prefixEnd)
        opening.onTerminal(2 * prefixEnd, suffix)
        runCurrent()
        val row = fixture.pipeline.state.value.transcripts.single()
        assertEquals("はい はい yes", row.original)
        assertEquals(ConversationTranscriptStatus.ERROR, row.status)
        assertEquals(ConversationFailure.UNDETERMINED_LANGUAGE, row.failure)
        assertNull(row.direction)
        assertNull(row.translation)
        fixture.assertRecoverableFailure(row)
    }

    @Test fun disagreementOrUndeterminedLanguageRetainsOnlyTheCompleteOriginalWithoutGuessingDirection() = runTest(timeout = 10.seconds) {
        for ((first, last) in listOf(
            firstResult to lastResult.copy(direction = direction.reverse()),
            UndeterminedLanguage(firstResult.text) to lastResult,
            firstResult to UndeterminedLanguage(lastResult.text),
            UndeterminedLanguage(firstResult.text) to UndeterminedLanguage(lastResult.text),
        )) {
            val fixture = startConversation(recognizePrefix = { first }, recognizeSuffix = { last })
            fixture.submitParts()
            val failed = fixture.awaitSettlement().transcripts.single()
            assertEquals(ConversationTranscriptStatus.ERROR, failed.status)
            assertEquals(ConversationFailure.UNDETERMINED_LANGUAGE, failed.failure)
            assertEquals(original, failed.original)
            assertNull(failed.direction)
            assertNull(failed.translation)
            fixture.assertRecoverableFailure(failed)
        }
    }

    @Test fun joinUsesTheSourceLanguageAndPreservesPunctuationAndRepetitions() = runTest(timeout = 10.seconds) {
        for ((source, first, last) in listOf(
            Triple(LanguageCatalog.CHINESE, "好，", "好！"),
            Triple(LanguageCatalog.JAPANESE, "はい、", "はい！"),
            Triple(LanguageCatalog.THAI, "ได้", "ได้!"),
            Triple(LanguageCatalog.KOREAN, "네,", "네!"),
        )) {
            val pair = LanguagePair(source, LanguageCatalog.ENGLISH)
            val expected = if (source == LanguageCatalog.KOREAN) "$first $last" else first + last
            val fixture = startConversation(
                recognizePrefix = { RecognizedUtterance(pair, "$first \t") },
                recognizeSuffix = { RecognizedUtterance(pair, "\n $last") },
            )
            fixture.submitParts()
            val row = fixture.awaitSettlement().transcripts.single()
            assertEquals(expected, row.original)
            assertEquals(listOf(pair to expected), fixture.translation.requests)
            assertEquals(listOf(pair.target to row.translation), fixture.output.spoken)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun longOriginalAndTargetCrossRequestBoundariesIndependentlyAndArePublishedWhole() = runTest(timeout = 10.seconds) {
        val pair = LanguagePair(LanguageCatalog.CHINESE, LanguageCatalog.JAPANESE)
        for ((sourceLength, targetLength) in listOf(
            511 to 255, 512 to 256, 513 to 257, 4_095 to 4_097, 4_096 to 4_095, 4_097 to 4_096,
        )) {
            val first = "\uD801\uDC00" + "八".repeat(sourceLength - 3)
            val last = "九"
            val fixture = startConversation(
                recognizePrefix = { RecognizedUtterance(pair, first) },
                recognizeSuffix = { RecognizedUtterance(pair, last) },
            )
            val original = first + last
            val target = "\uD801\uDC00" + "十".repeat(targetLength - 3) + "一"
            val requests = original.chunked(512)
            fixture.translation.translateRange = {
                val index = fixture.translation.calls - 1
                target.substring(index * targetLength / requests.size, (index + 1) * targetLength / requests.size)
            }
            fixture.submitParts()
            val row = fixture.awaitSettlement().transcripts.single()
            assertEquals(requests.map { pair to it }, fixture.translation.requests)
            assertEquals(original, row.original)
            assertEquals(target, row.translation)
            assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
            assertEquals(target.chunked(256).map { pair.target to it }, fixture.output.spoken)
            assertEquals(2, fixture.capture.starts)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun oversizedIndividualRecognitionIsNeverTruncatedOrAllowedToEraseValidPieces() = runTest(timeout = 10.seconds) {
        val text = "a".repeat(4_097)
        for (result in listOf(UndeterminedLanguage(text), RecognizedUtterance(direction, text))) {
            val fixture = startConversation()
            fixture.recognition.result = result
            fixture.capture.emit(segment())
            runCurrent()
            fixture.assertSourceLimit(fixture.pipeline.state.value.transcripts.single())
            fixture.pipeline.clear().getOrThrow()

            val split = startConversation(recognizeSuffix = { result })
            split.submitParts()
            split.awaitSettlement()
            split.assertStopped(ConversationFailure.SPEECH_TOO_LONG)
            split.assertIncomplete(firstResult.text, ConversationFailure.SPEECH_TOO_LONG)
            split.pipeline.clear().getOrThrow()
        }
        val first = "a".repeat(4_095)
        val fixture = startConversation(
            recognizePrefix = { UndeterminedLanguage(first) },
            recognizeSuffix = { UndeterminedLanguage("b") },
        )
        fixture.submitParts()
        val row = fixture.awaitSettlement().transcripts.single()
        assertEquals("$first b", row.original)
        assertEquals(ConversationFailure.UNDETERMINED_LANGUAGE, row.failure)
        assertNull(row.direction)
        fixture.assertRecoverableFailure(row)
    }

    @Test fun exhaustionSupersedesPreviousTranslationFailureWithoutChangingItsRow() = runTest {
        for (system in listOf(false, true)) {
            val fixture = startConversation(system = system)
            val failure = TranslationFailure.TokenLimit()
            fixture.translation.failure = failure
            fixture.capture.emit(segment())
            runCurrent()
            val previous = fixture.pipeline.state.value.transcripts.single()
            assertSame(failure, previous.translationFailure)
            assertSame(failure, fixture.pipeline.state.value.translationFailure)
            assertTrue(fixture.pipeline.state.value.captureActive)
            val opening = fixture.capture.conversation
            val blocked = CompletableDeferred<Unit>()
            fixture.recognition.gate = blocked
            try {
                opening.commitPart()
                runCurrent()
                opening.onTerminal(prefixEnd, suffix, failure = ConversationFailure.SPEECH_TOO_LONG)
                opening.onSegment(segment())
                runCurrent()
                val draining = fixture.pipeline.state.value
                assertEquals(ConversationPhase.DRAINING, draining.phase)
                assertNull(draining.translationFailure)
                assertEquals(previous, draining.transcripts.first())
                val empty = draining.transcripts.last()
                assertEquals("", empty.original)
                assertEquals(ConversationTranscriptStatus.INCOMPLETE, empty.status)
                assertNull(empty.translationFailure)
                blocked.complete(Unit)
                runCurrent()
                fixture.assertStopped(ConversationFailure.SPEECH_TOO_LONG)
                val state = fixture.pipeline.state.value
                assertNull(state.translationFailure)
                assertEquals(listOf(previous, empty.copy(original = original)), state.transcripts)
                assertEquals(2, fixture.capture.starts)
                assertEquals(3, fixture.recognition.calls)
                assertEquals(1, fixture.translation.calls)
                assertEquals(0, fixture.output.started)
            } finally {
                blocked.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun aggregateTargetFitsExactlyOrFailsWithoutPublishingOrSpeakingAPrefix() = runTest {
        val pair = LanguagePair(LanguageCatalog.CHINESE, LanguageCatalog.JAPANESE)
        val source = "八".repeat(4_096)
        val target = "十".repeat(4_096)
        for (overflow in listOf(false, true)) {
            val fixture = startConversation(speechOutputEnabled = overflow)
            fixture.recognition.recognizeInput = { RecognizedUtterance(pair, if (it === suffix && overflow) "九" else source) }
            fixture.translation.translateRange = { if (it == "九") "一" else target }
            val opening = fixture.capture.conversation
            var end = 0L
            repeat(if (overflow) 32 else 31) { end = opening.commitPart(end) }
            opening.onTerminal(end, suffix)
            runCurrent()
            val state = fixture.pipeline.state.value
            val row = state.transcripts.single()
            assertEquals(source.repeat(32) + if (overflow) "九" else "", row.original)
            if (overflow) {
                assertEquals(ConversationTranscriptStatus.ERROR, row.status)
                assertEquals(ConversationFailure.TRANSLATION_FAILED, row.failure)
                assertTrue(row.translationFailure is TranslationFailure.OutputLimit)
                assertSame(row.translationFailure, state.translationFailure)
                assertNull(row.translation)
            } else {
                assertEquals(ConversationTranscriptStatus.COMPLETE, row.status)
                assertEquals(target.repeat(256), row.translation)
            }
            assertTrue(state.captureActive)
            assertFalse(state.translationRecoveryRequired)
            assertFalse(fixture.pipeline.translationInProgress.value)
            assertEquals(0, fixture.translation.localPreparations)
            assertEquals(0, fixture.output.started)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun historyFitsTheExactCombinedCharacterLimitThenEvictsOldestWholeRowOnOneMore() = runTest {
        val pair = LanguagePair(LanguageCatalog.CHINESE, LanguageCatalog.JAPANESE)
        val source = "八".repeat(4_096)
        val target = "十".repeat(3_584)
        for (extra in 0..1) {
            val fixture = startConversation(speechOutputEnabled = false)
            fixture.recognition.recognizeInput = { RecognizedUtterance(pair, source) }
            fixture.translation.translateRange = {
                if (fixture.translation.calls == 1_024 && extra == 1) target + "一" else target
            }
            var previous = emptyList<ConversationTranscript>()
            repeat(4) {
                previous = fixture.pipeline.state.value.transcripts
                val opening = fixture.capture.conversation
                var end = 0L
                repeat(31) { end = opening.commitPart(end) }
                opening.onTerminal(end, suffix)
                runCurrent()
            }
            val rows = fixture.pipeline.state.value.transcripts
            assertEquals(3, previous.size)
            assertEquals(previous.drop(extra), rows.dropLast(1))
            assertEquals(4_194_304 - extra * 1_048_575, rows.sumOf { it.original.length + requireNotNull(it.translation).length })
            assertEquals(source.repeat(32), rows.last().original)
            assertEquals(target.repeat(256) + "一".repeat(extra), rows.last().translation)
            assertTrue(rows.all { it.status == ConversationTranscriptStatus.COMPLETE })
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun translationGuardCoversEveryRangeAndLocalRecoveryWithoutEarlyPublicationOrReplay() = runTest {
        val pair = direction.reverse()
        val first = "a".repeat(512)
        val left = "b".repeat(256)
        val right = "c".repeat(256)
        val last = "no17"
        val source = first + left + right + last
        val expected = "начало 17 нет конец"
        val fixture = startConversation()
        val limit = TranslationFailure.TokenLimit()
        val preparation = CompletableDeferred<Unit>()
        val finalRange = CompletableDeferred<Unit>()
        fixture.recognition.result = RecognizedUtterance(pair, source)
        fixture.translation.translateRange = { text ->
            assertTrue(fixture.pipeline.translationInProgress.value)
            assertFalse(fixture.capture.microphoneOwned)
            when (text) {
                first -> "начало"
                left + right -> {
                    fixture.translation.preparation.value = TranslationPreparationState(TranslationPreparationPhase.FAILED, lastFailure = limit)
                    throw limit
                }
                left -> "17"
                right -> "нет"
                last -> { finalRange.await(); "конец" }
                else -> error("Unexpected translation input")
            }
        }
        fixture.translation.recover = {
            assertTrue(fixture.pipeline.translationInProgress.value)
            preparation.await()
            fixture.translation.preparation.value = TranslationPreparationState(TranslationPreparationPhase.READY)
            ModelAvailability.READY
        }
        try {
            fixture.capture.emit(segment())
            runCurrent()
            val translating = fixture.pipeline.state.value
            val row = translating.transcripts.single()
            assertEquals(source, row.original)
            assertEquals(pair, row.direction)
            assertEquals(ConversationTranscriptStatus.TRANSLATING, row.status)
            assertNull(row.translation)
            assertNull(translating.translationFailure)
            assertTrue(fixture.pipeline.translationInProgress.value)
            assertEquals(1, fixture.translation.localPreparations)
            assertEquals(listOf(first, left + right).map { pair to it }, fixture.translation.requests)
            assertEquals(0, fixture.output.started)
            assertEquals(1, fixture.capture.starts)
            preparation.complete(Unit)
            runCurrent()
            assertEquals(translating, fixture.pipeline.state.value)
            assertTrue(fixture.pipeline.translationInProgress.value)
            assertEquals(0, fixture.output.started)
            assertEquals(listOf(first, left + right, left, right, last).map { pair to it }, fixture.translation.requests)
            finalRange.complete(Unit)
            runCurrent()
            assertFalse(fixture.pipeline.translationInProgress.value)
            val completed = fixture.pipeline.state.value.transcripts.single()
            assertEquals(row.id, completed.id)
            assertEquals(ConversationTranscriptStatus.COMPLETE, completed.status)
            assertEquals(expected, completed.translation)
            assertEquals(listOf(pair.target to expected), fixture.output.spoken)
            assertEquals(2, fixture.capture.starts)
        } finally {
            preparation.complete(Unit)
            finalRange.complete(Unit)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun failedLocalRecoveryOrExhaustedSubdivisionSettlesTheGuardAndCannotReopenAnUnusableEngine() = runTest {
        val first = "а".repeat(512)
        val middle = "б".repeat(512)
        val original = first + middle + "нет"
        for (failedPreparation in listOf(true, false)) for (leaseFailed in listOf(true, false)) {
            val fixture = startConversation()
            val limit = TranslationFailure.InputLimit()
            fixture.recognition.result = RecognizedUtterance(direction, original)
            fixture.translation.translateRange = { text ->
                if (text == first) "first" else {
                    if (leaseFailed) {
                        fixture.translation.preparation.value = TranslationPreparationState(TranslationPreparationPhase.FAILED, lastFailure = limit)
                    }
                    throw limit
                }
            }
            fixture.translation.recover = {
                if (failedPreparation) ModelAvailability.MISSING else {
                    fixture.translation.preparation.value = TranslationPreparationState(TranslationPreparationPhase.READY)
                    ModelAvailability.READY
                }
            }
            fixture.capture.emit(segment())
            runCurrent()
            val state = fixture.pipeline.state.value
            val row = state.transcripts.single()
            val expected = if (failedPreparation) listOf(first, middle)
                else listOf(first, middle, middle.take(256), middle.take(128))
            assertEquals(expected.map { direction to it }, fixture.translation.requests)
            assertEquals(if (failedPreparation) 1 else 2, fixture.translation.localPreparations)
            assertEquals(ConversationTranscriptStatus.ERROR, row.status)
            assertEquals(original, row.original)
            assertSame(limit, row.translationFailure)
            assertSame(limit, state.translationFailure)
            assertNull(row.translation)
            assertEquals(0, fixture.output.started)
            assertFalse(fixture.pipeline.translationInProgress.value)
            val unusable = failedPreparation || leaseFailed
            assertEquals(unusable, state.translationRecoveryRequired)
            assertEquals(!unusable, state.captureActive)
            if (unusable) {
                fixture.assertStopped(ConversationFailure.TRANSLATION_FAILED)
                assertEquals(1, fixture.capture.starts)
            } else assertEquals(2, fixture.capture.starts)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun leaseLostBeforeFinalTranslationReturnsPreventsTargetCommitEvenWithoutAnObserver() = runTest {
        val source = "а".repeat(513)
        val limit = TranslationFailure.TokenLimit()
        for (lease in listOf(
            TranslationPreparationState(TranslationPreparationPhase.MISSING),
            TranslationPreparationState(TranslationPreparationPhase.FAILED, lastFailure = limit),
        )) {
            val fixture = startConversation()
            fixture.recognition.result = RecognizedUtterance(direction, source)
            fixture.translation.translateRange = {
                if (it.length == 1) fixture.translation.preparation.value = lease
                "translated"
            }
            fixture.capture.emit(segment())
            runCurrent()
            val state = fixture.pipeline.state.value
            val row = state.transcripts.single()
            assertEquals(ConversationTranscriptStatus.ERROR, row.status)
            assertEquals(source, row.original)
            assertNull(row.translation)
            assertSame(lease.lastFailure, row.translationFailure)
            assertTrue(state.translationRecoveryRequired)
            assertFalse(fixture.pipeline.translationInProgress.value)
            assertFalse(state.sessionActive)
            assertEquals(1, fixture.capture.starts)
            assertEquals(0, fixture.output.started)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun invalidMiddleTranslationDiscardsEarlierSuccessWithoutPreparationOrMoreWork() = runTest {
        val first = "а".repeat(512)
        val middle = "б".repeat(512)
        val source = first + middle + "в"
        for (invalid in listOf("  ", "c".repeat(4_097), "\uD800", null)) {
            val fixture = startConversation()
            val failure = TranslationFailure.InvalidEncoding()
            fixture.recognition.result = RecognizedUtterance(direction, source)
            fixture.translation.translateRange = { if (it == first) "first" else invalid ?: throw failure }
            fixture.capture.emit(segment())
            runCurrent()
            val state = fixture.pipeline.state.value
            val row = state.transcripts.single()
            assertEquals(ConversationTranscriptStatus.ERROR, row.status)
            assertEquals(ConversationFailure.TRANSLATION_FAILED, row.failure)
            assertEquals(source, row.original)
            assertNull(row.translation)
            when {
                invalid == null -> assertSame(failure, row.translationFailure)
                invalid.length > 4_096 -> assertTrue(row.translationFailure is TranslationFailure.OutputLimit)
                invalid.isNotBlank() -> assertTrue(row.translationFailure is TranslationFailure.InvalidEncoding)
            }
            assertEquals(listOf(first, middle).map { direction to it }, fixture.translation.requests)
            assertEquals(0, fixture.translation.localPreparations)
            assertEquals(0, fixture.output.started)
            assertFalse(fixture.pipeline.translationInProgress.value)
            assertTrue(state.captureActive)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun stopDuringMiddleTranslationOrLocalPreparationRejectsLateSuccessAndJoinsBeforeRestart() = runTest {
        for (preparing in listOf(false, true)) {
            val fixture = startConversation()
            val blocked = CompletableDeferred<Unit>()
            val first = "а".repeat(512)
            val middle = "б".repeat(512)
            val source = first + middle + "в"
            fixture.recognition.result = RecognizedUtterance(direction, source)
            fixture.translation.translateRange = {
                if (it == first) "first" else {
                    if (preparing) throw TranslationFailure.OutputLimit()
                    withContext(NonCancellable) { blocked.await() }
                    "late"
                }
            }
            fixture.translation.recover = {
                withContext(NonCancellable) { blocked.await() }
                ModelAvailability.READY
            }
            try {
                fixture.capture.emit(segment())
                runCurrent()
                assertTrue(fixture.pipeline.translationInProgress.value)
                assertEquals(if (preparing) 1 else 0, fixture.translation.localPreparations)
                fixture.pipeline.interruptCurrent()
                val interrupted = fixture.pipeline.state.value.transcripts.single()
                assertEquals(source, interrupted.original)
                assertEquals(ConversationTranscriptStatus.INTERRUPTED, interrupted.status)
                assertNull(interrupted.translation)
                val stopping = async { fixture.pipeline.stop() }
                runCurrent()
                val restart = async { fixture.pipeline.start() }
                runCurrent()
                assertFalse(stopping.isCompleted)
                assertFalse(restart.isCompleted)
                blocked.complete(Unit)
                stopping.await().getOrThrow()
                assertTrue(restart.await())
                runCurrent()
                assertFalse(fixture.pipeline.translationInProgress.value)
                assertEquals(listOf(first, middle).map { direction to it }, fixture.translation.requests)
                assertEquals(0, fixture.output.started)
                assertTrue(fixture.pipeline.state.value.transcripts.isEmpty())
                assertTrue(fixture.pipeline.state.value.captureActive)
                assertEquals(2, fixture.capture.starts)
            } finally {
                blocked.complete(Unit)
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun typedTranslationAndPlaybackFailuresKeepOneCompleteOriginalAndOnlyModelLossStopsTheSession() = runTest(timeout = 10.seconds) {
        for (failure in listOf(TranslationFailure.TokenLimit(), TranslationFailure.ModelMissing(), null)) {
            val fixture = startConversation()
            fixture.translation.failure = failure
            fixture.output.fail = failure == null
            fixture.submitParts()
            val state = fixture.awaitSettlement()
            val row = state.transcripts.single()
            assertEquals(listOf(direction to original), fixture.translation.requests)
            assertEquals(ConversationTranscriptStatus.ERROR, row.status)
            assertEquals(original, row.original)
            assertEquals(direction, row.direction)
            assertSame(failure, row.translationFailure)
            assertSame(failure, state.translationFailure)
            assertEquals(if (failure == null) fixture.translation.result else null, row.translation)
            assertEquals(if (failure == null) ConversationFailure.PLAYBACK_FAILED else ConversationFailure.TRANSLATION_FAILED, row.failure)
            if (failure is TranslationFailure.ModelMissing) {
                fixture.assertStopped(ConversationFailure.MODELS_MISSING)
                assertEquals(1, fixture.capture.starts)
            } else {
                assertTrue(state.captureActive)
                assertEquals(2, fixture.capture.starts)
                fixture.translation.failure = null
                fixture.output.fail = false
                fixture.capture.emit(segment())
                runCurrent()
                val recovered = fixture.pipeline.state.value
                assertEquals(row, recovered.transcripts.first())
                assertEquals(ConversationTranscriptStatus.COMPLETE, recovered.transcripts.last().status)
                assertNull(recovered.translationFailure)
                assertNull(recovered.failure)
            }
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun prefixDoesNotEvictHistoryUntilTheCompletedTurnTakesExactlyOneSlot() = runTest(timeout = 10.seconds) {
        val entered = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        val fixture = startConversation(speechOutputEnabled = false, recognizePrefix = {
            entered.complete(Unit)
            held.await()
            firstResult
        })
        repeat(30) {
            fixture.capture.emit(segment())
            runCurrent()
        }
        val history = fixture.pipeline.state.value.transcripts
        assertEquals(30, history.size)
        fixture.capture.conversation.commitPart()
        entered.await()
        assertEquals(history, fixture.pipeline.state.value.transcripts)
        held.complete(Unit)
        fixture.capture.conversation.onTerminal(prefixEnd, suffix)
        val rows = fixture.awaitSettlement().transcripts
        assertEquals(history.drop(1), rows.dropLast(1))
        assertEquals(original, rows.last().original)
        assertEquals(31, fixture.translation.calls)
        assertEquals(32, fixture.capture.starts)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun missingResourcesDoNotAcquireMicrophoneOwnership() = runTest {
        val fixture = Fixture(this)
        fixture.models.ready = false
        fixture.pipeline.start()
        runCurrent()
        assertEquals(ConversationFailure.MODELS_MISSING, fixture.pipeline.state.value.failure)
        assertFalse(fixture.pipeline.state.value.sessionActive)
        assertFalse(fixture.capture.running)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun unavailableRecognitionNeverInstallsOrAcquiresMicrophone() = runTest {
        for (state in SpeechRecognitionReadiness.entries.filter { it != SpeechRecognitionReadiness.READY }) {
            val fixture = Fixture(this)
            fixture.recognition.readinessState.value = state
            fixture.pipeline.start()
            runCurrent()
            assertEquals(ConversationFailure.MODELS_MISSING, fixture.pipeline.state.value.failure)
            assertFalse(fixture.capture.running)
            assertEquals(0, fixture.recognition.installations)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun failedRecognitionPreservesErrorThenProcessesNextPhraseWithoutRestart() = runTest {
        val fixture = Fixture(this)
        fixture.recognition.failNext = true
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        val failure = fixture.pipeline.state.value.transcripts.single()
        assertEquals(ConversationTranscriptStatus.ERROR, failure.status)
        assertEquals(ConversationFailure.RECOGNITION_FAILED, failure.failure)
        assertEquals(0, fixture.translation.calls)
        assertEquals(0, fixture.output.started)
        assertEquals(ConversationPhase.LISTENING, fixture.pipeline.state.value.phase)
        assertTrue(fixture.capture.running)
        fixture.capture.emit(segment())
        runCurrent()
        assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.pipeline.state.value.transcripts.last().status)
        assertEquals(failure, fixture.pipeline.state.value.transcripts.first())
        assertEquals(1, fixture.translation.calls)
        assertEquals(1, fixture.output.started)
        assertEquals(ConversationPhase.LISTENING, fixture.pipeline.state.value.phase)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun outputFailurePreservesTranslatedTextAndRestoresListening() = runTest {
        val fixture = Fixture(this)
        fixture.output.fail = true
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        val row = fixture.pipeline.state.value.transcripts.single()
        assertEquals(ConversationFailure.PLAYBACK_FAILED, row.failure)
        assertEquals(ConversationTranscriptStatus.ERROR, row.status)
        assertEquals("No bus today", row.translation)
        assertTrue(fixture.capture.running)
        assertEquals(ConversationPhase.LISTENING, fixture.pipeline.state.value.phase)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun platformQuotaSerializesSpeechThroughFinalDrainAndOnlyFirstPresentationSetsLatency() = runTest {
        val target = "abcdefghijklmnopqrstuvwxy"
        val ranges = target.chunked(12).map { direction.target to it }
        for (measured in listOf(true, false)) {
            val fixture = startConversation()
            val drains = List(ranges.size) { CompletableDeferred<Unit>() }
            var firstCallback: ((SpeechPlaybackStart) -> Unit)? = null
            val late = SpeechPlaybackStart(3_000_000_000L, measured = true)
            fixture.translation.result = target
            fixture.output.quota = 12
            fixture.output.speakRange = { ordinal, callback ->
                if (ordinal == 1) {
                    firstCallback = callback
                    callback(SpeechPlaybackStart(if (measured) 1_500_000_001L else null, measured))
                } else {
                    requireNotNull(firstCallback)(late)
                    callback(late)
                }
                drains[ordinal - 1].await()
            }
            try {
                val opening = fixture.capture.conversation
                fixture.capture.emit(segment(1_000_000_000L, measured = true))
                for (index in ranges.indices) {
                    runCurrent()
                    assertEquals(ranges.take(index + 1), fixture.output.spoken)
                    assertFalse(fixture.capture.microphoneOwned)
                    assertEquals(1, fixture.capture.starts)
                    val state = fixture.pipeline.state.value
                    assertEquals(ConversationPhase.SPEAKING, state.phase)
                    assertTrue(state.sessionActive)
                    assertFalse(state.captureActive)
                    val row = state.transcripts.single()
                    assertEquals(ConversationTranscriptStatus.SPEAKING, row.status)
                    assertEquals(target, row.translation)
                    assertEquals(if (measured) 501L else null, row.latencyMillis)
                    assertEquals(measured, row.latencyMeasured)
                    opening.onSegment(segment())
                    drains[index].complete(Unit)
                }
                runCurrent()
                val settled = fixture.pipeline.state.value
                assertEquals(2, fixture.capture.starts)
                assertTrue(settled.captureActive)
                assertEquals(ConversationTranscriptStatus.COMPLETE, settled.transcripts.single().status)
                assertEquals(ranges, fixture.output.spoken)
                requireNotNull(firstCallback)(late)
                assertEquals(settled, fixture.pipeline.state.value)
            } finally {
                drains.forEach { it.complete(Unit) }
                fixture.pipeline.clear().getOrThrow()
            }
        }
    }

    @Test fun impossibleFinalSpeechRangeFailsBeforeAudioAndDoesNotDropPunctuation() = runTest {
        val fixture = startConversation()
        fixture.output.quota = 12
        val target = "abcdefghijklmnopqrstuvwx" + "!".repeat(12)
        fixture.translation.result = target
        fixture.capture.emit(segment())
        runCurrent()
        val row = fixture.pipeline.state.value.transcripts.single()
        assertEquals(ConversationTranscriptStatus.ERROR, row.status)
        assertEquals(ConversationFailure.PLAYBACK_FAILED, row.failure)
        assertEquals(target, row.translation)
        assertNull(row.latencyMillis)
        assertEquals(0, fixture.output.started)
        assertTrue(fixture.pipeline.state.value.captureActive)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun middleSpeechFailureNeverRetriesOrSpeaksTheTailAndHonorsVoiceAndReleaseFailures() = runTest {
        val target = "abcdefghijklmnopqrstuvwxy"
        val release = IllegalStateException("Playback release failed")
        for (failure in listOf(null, SpeechOutputReadiness.ENGINE_UNAVAILABLE, SpeechOutputReadiness.READY)) {
            val fixture = startConversation()
            fixture.translation.result = target
            fixture.output.quota = 12
            fixture.output.speakRange = { ordinal, callback ->
                callback(fixture.output.start)
                if (ordinal == 2) {
                    if (failure == null) fixture.output.releaseFailure = release
                    else {
                        fixture.output.ready = failure
                        error("Playback failed")
                    }
                }
            }
            fixture.capture.emit(segment())
            runCurrent()
            val state = fixture.pipeline.state.value
            val row = state.transcripts.single()
            assertEquals(ConversationTranscriptStatus.ERROR, row.status)
            assertEquals(ConversationFailure.PLAYBACK_FAILED, row.failure)
            assertEquals(target, row.translation)
            assertEquals(target.chunked(12).take(2).map { direction.target to it }, fixture.output.spoken)
            if (failure == SpeechOutputReadiness.READY) {
                assertTrue(state.captureActive)
                assertEquals(2, fixture.capture.starts)
            } else {
                fixture.assertStopped(ConversationFailure.PLAYBACK_FAILED)
                assertEquals(1, fixture.capture.starts)
            }
            if (failure == null) {
                assertSame(release, fixture.pipeline.stop().exceptionOrNull())
                assertContainsFailure(release, runCatching { fixture.pipeline.start() }.exceptionOrNull())
                assertSame(release, fixture.pipeline.clear().exceptionOrNull())
            } else fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun muteDuringSecondSpeechRequestJoinsPlaybackAndReenableOnlyAppliesToFreshText() = runTest {
        val fixture = startConversation()
        val target = "abcdefghijklmnopqrstuvwxy"
        val release = CompletableDeferred<Unit>()
        val expected = target.chunked(12).take(2).map { direction.target to it }
        fixture.translation.result = target
        fixture.output.quota = 12
        fixture.output.speakRange = { ordinal, callback ->
            callback(fixture.output.start)
            if (ordinal == 2) withContext(NonCancellable) { release.await() }
        }
        try {
            fixture.capture.emit(segment())
            runCurrent()
            assertEquals(expected, fixture.output.spoken)
            val generation = fixture.pipeline.disableSpeechOutput()
            val preparing = async { fixture.pipeline.prepareSpeechOutput(generation) }
            runCurrent()
            assertFalse(preparing.isCompleted)
            assertFalse(fixture.capture.microphoneOwned)
            assertEquals(1, fixture.capture.starts)
            assertEquals(target, fixture.pipeline.state.value.transcripts.single().translation)
            release.complete(Unit)
            runCurrent()
            assertEquals(SpeechOutputReadiness.READY, preparing.await())
            assertTrue(fixture.pipeline.enableSpeechOutput(generation))
            runCurrent()
            val first = fixture.pipeline.state.value.transcripts.single()
            assertEquals(ConversationTranscriptStatus.COMPLETE, first.status)
            assertEquals(target, first.translation)
            assertEquals(expected, fixture.output.spoken)
            assertEquals(2, fixture.capture.starts)
            fixture.translation.result = "new"
            fixture.capture.emit(segment())
            runCurrent()
            assertEquals(expected + (direction.target to "new"), fixture.output.spoken)
            assertEquals(first, fixture.pipeline.state.value.transcripts.first())
            assertEquals(3, fixture.capture.starts)
        } finally {
            release.complete(Unit)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun muteOrStopAtSpeechRequestBoundaryCannotStartAnotherRequestOrUseLateCallbacks() = runTest {
        for (stop in listOf(false, true)) {
            val fixture = startConversation()
            val target = "abcdefghijklmnopqrstuvwxy"
            fixture.translation.result = target
            fixture.output.quota = 12
            fixture.output.speakRange = { _, callback ->
                if (stop) fixture.pipeline.interruptCurrent() else fixture.pipeline.disableSpeechOutput()
                callback(fixture.output.start)
            }
            fixture.capture.emit(segment(1_000_000_000L, measured = true))
            runCurrent()
            val state = fixture.pipeline.state.value
            val row = state.transcripts.single()
            assertEquals(target, row.translation)
            assertNull(row.latencyMillis)
            assertFalse(row.latencyMeasured)
            assertEquals(listOf(direction.target to target.take(12)), fixture.output.spoken)
            assertEquals(!stop, state.captureActive)
            assertEquals(if (stop) 1 else 2, fixture.capture.starts)
            assertEquals(if (stop) ConversationTranscriptStatus.INTERRUPTED else ConversationTranscriptStatus.COMPLETE, row.status)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun clearDuringNativeSpeechJoinsTheCurrentRequestAndRejectsTheTailBeforeRestart() = runTest {
        val fixture = startConversation()
        val target = "abcdefghijklmnopqrstuvwxy"
        val release = CompletableDeferred<Unit>()
        fixture.translation.result = target
        fixture.output.quota = 12
        fixture.output.speakRange = { ordinal, callback ->
            if (ordinal == 2) withContext(NonCancellable) { release.await() }
            callback(fixture.output.start)
        }
        try {
            fixture.capture.emit(segment())
            runCurrent()
            assertEquals(2, fixture.output.started)
            val clear = async { fixture.pipeline.clear() }
            runCurrent()
            val restart = async { fixture.pipeline.start() }
            runCurrent()
            assertFalse(clear.isCompleted)
            assertFalse(restart.isCompleted)
            assertFalse(fixture.pipeline.state.value.sessionActive)
            assertEquals(1, fixture.capture.starts)
            release.complete(Unit)
            clear.await().getOrThrow()
            assertTrue(restart.await())
            runCurrent()
            assertTrue(fixture.pipeline.state.value.transcripts.isEmpty())
            assertTrue(fixture.pipeline.state.value.captureActive)
            assertEquals(2, fixture.capture.starts)
            assertEquals(target.chunked(12).take(2).map { direction.target to it }, fixture.output.spoken)
        } finally {
            release.complete(Unit)
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun uncertainCaptureReleaseCannotRecognizeTranslatePlayOrReopen() = runTest {
        val fixture = Fixture(this)
        val failure = IllegalStateException("Microphone release failed")
        fixture.capture.stopFailure = failure
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        val state = fixture.pipeline.state.value
        assertEquals(ConversationFailure.CAPTURE_FAILED, state.failure)
        assertFalse(state.sessionActive)
        assertFalse(state.captureActive)
        assertEquals(1, fixture.capture.starts)
        assertEquals(0, fixture.recognition.calls)
        assertEquals(0, fixture.translation.calls)
        assertEquals(0, fixture.output.started)
        assertSame(failure, fixture.pipeline.stop().exceptionOrNull())
        assertContainsFailure(failure, runCatching { fixture.pipeline.start() }.exceptionOrNull())
    }

    @Test fun failureFromCurrentMicrophoneIsTerminalAndCannotAcceptMoreSpeech() = runTest {
        val fixture = Fixture(this)
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.fail(SpeechCaptureFailure.READ_FAILED)
        fixture.capture.emit(segment())
        runCurrent()
        val state = fixture.pipeline.state.value
        assertEquals(ConversationPhase.ERROR, state.phase)
        assertFalse(state.sessionActive)
        assertFalse(state.captureActive)
        assertFalse(fixture.capture.microphoneOwned)
        assertEquals(ConversationFailure.CAPTURE_FAILED, state.failure)
        assertTrue(state.transcripts.isEmpty())
        assertEquals(1, fixture.capture.starts)
        assertEquals(0, fixture.recognition.calls)
        assertEquals(0, fixture.translation.calls)
        assertEquals(0, fixture.output.started)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun recoverableTranslationFailureKeepsOriginalAndNextTurnUsesFreshCapture() = runTest {
        val fixture = Fixture(this)
        fixture.translation.failNext = true
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        val failed = fixture.pipeline.state.value.transcripts.single()
        assertEquals(ConversationFailure.TRANSLATION_FAILED, failed.failure)
        assertEquals("Сегодня без автобуса", failed.original)
        assertNull(failed.translation)
        assertEquals(0, fixture.output.started)
        assertEquals(2, fixture.capture.starts)
        assertTrue(fixture.pipeline.state.value.captureActive)
        fixture.capture.emit(segment())
        runCurrent()
        assertEquals(failed, fixture.pipeline.state.value.transcripts.first())
        assertEquals(ConversationTranscriptStatus.COMPLETE, fixture.pipeline.state.value.transcripts.last().status)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun unsupportedLanguageNeverGetsAGuessedTranslationAndSessionKeepsListening() = runTest {
        val fixture = Fixture(this)
        fixture.recognition.unsupported = true
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment())
        runCurrent()
        val row = fixture.pipeline.state.value.transcripts.single()
        assertEquals(ConversationFailure.UNSUPPORTED_LANGUAGE, row.failure)
        assertNull(row.direction)
        assertNull(row.translation)
        assertEquals(0, fixture.output.started)
        assertTrue(fixture.capture.running)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun latencyIncludesSpeechEndAndNeverPromotesEstimatedOrReversedTiming() = runTest {
        val fixture = Fixture(this)
        fixture.output.start = SpeechPlaybackStart(3_100_000_000L, measured = true)
        fixture.pipeline.start()
        runCurrent()
        fixture.capture.emit(segment(end = 1_000_000_000L, measured = true))
        runCurrent()
        val measured = fixture.pipeline.state.value.transcripts.last()
        assertEquals(2_100L, measured.latencyMillis)
        assertTrue(measured.latencyMeasured)
        assertTrue(requireNotNull(measured.latencyMillis) > ConversationPipeline.MAX_LATENCY_MILLIS)
        fixture.output.start = SpeechPlaybackStart(3_000_000_000L, measured = true)
        fixture.capture.emit(segment(end = 1_000_000_000L, measured = true))
        runCurrent()
        assertEquals(2_000L, fixture.pipeline.state.value.transcripts.last().latencyMillis)
        fixture.output.start = SpeechPlaybackStart(3_000_000_001L, measured = true)
        fixture.capture.emit(segment(end = 1_000_000_000L, measured = true))
        runCurrent()
        assertEquals(2_001L, fixture.pipeline.state.value.transcripts.last().latencyMillis)
        fixture.capture.emit(segment(end = 1_000_000_000L, measured = false))
        runCurrent()
        assertFalse(fixture.pipeline.state.value.transcripts.last().latencyMeasured)
        fixture.output.start = SpeechPlaybackStart(900_000_000L, measured = true)
        fixture.capture.emit(segment(end = 1_000_000_000L, measured = true))
        runCurrent()
        val reversed = fixture.pipeline.state.value.transcripts.last()
        assertNull(reversed.latencyMillis)
        assertFalse(reversed.latencyMeasured)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun headBackedPresentationRemainsEstimatedAndPhaseOnlySuccessNeverReusesEarlierLatency() = runTest {
        val fixture = Fixture(this)
        fixture.pipeline.start()
        runCurrent()
        fixture.output.start = SpeechPlaybackStart(3_100_000_000L, measured = true)
        fixture.capture.emit(segment(end = 1_000_000_000L, measured = true))
        runCurrent()
        assertEquals(2_100L, fixture.pipeline.state.value.transcripts.last().latencyMillis)
        assertTrue(fixture.pipeline.state.value.transcripts.last().latencyMeasured)
        fixture.output.start = SpeechPlaybackStart(1_600_000_000L, measured = false)
        fixture.capture.emit(segment(end = 1_000_000_000L, measured = true))
        runCurrent()
        assertEquals(600L, fixture.pipeline.state.value.transcripts.last().latencyMillis)
        assertFalse(fixture.pipeline.state.value.transcripts.last().latencyMeasured)
        fixture.output.start = SpeechPlaybackStart(null, measured = false)
        fixture.capture.emit(segment(end = 1_000_000_000L, measured = true))
        runCurrent()
        val latest = fixture.pipeline.state.value.transcripts.last()
        assertEquals(ConversationTranscriptStatus.COMPLETE, latest.status)
        assertEquals("Сегодня без автобуса", latest.original)
        assertEquals("No bus today", latest.translation)
        assertNull(latest.latencyMillis)
        assertFalse(latest.latencyMeasured)
        assertTrue(fixture.capture.running)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun selectedOutputReadinessBlocksMicrophoneEvenWithAllModelsPresent() = runTest {
        val fixture = Fixture(this)
        fixture.output.ready = SpeechOutputReadiness.MISSING_LOCAL_VOICE
        fixture.pipeline.start()
        runCurrent()
        assertEquals(ConversationFailure.MODELS_MISSING, fixture.pipeline.state.value.failure)
        assertFalse(fixture.capture.microphoneOwned)
        assertEquals(0, fixture.output.started)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun voiceRemovedDuringPreparationCannotStartMicrophone() = runTest {
        val fixture = Fixture(this)
        fixture.output.readyAfterPrepare = SpeechOutputReadiness.MISSING_LOCAL_VOICE
        fixture.pipeline.start()
        runCurrent()
        assertEquals(ConversationFailure.MODELS_MISSING, fixture.pipeline.state.value.failure)
        assertFalse(fixture.capture.microphoneOwned)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun stopDuringTranslationPreparationCannotEnableCaptureOnLateCompletion() = runTest {
        val fixture = Fixture(this)
        val preparation = CompletableDeferred<Unit>()
        fixture.translation.preparationGate = preparation
        fixture.pipeline.start()
        runCurrent()
        assertEquals(ConversationPhase.PREPARING, fixture.pipeline.state.value.phase)
        assertFalse(fixture.capture.microphoneOwned)
        assertFalse(fixture.capture.running)
        fixture.pipeline.stop().getOrThrow()
        preparation.complete(Unit)
        runCurrent()
        assertFalse(fixture.pipeline.state.value.sessionActive)
        assertFalse(fixture.capture.microphoneOwned)
        assertTrue(fixture.pipeline.state.value.transcripts.isEmpty())
        fixture.pipeline.start()
        runCurrent()
        assertTrue(fixture.capture.running)
        assertEquals(ConversationPhase.LISTENING, fixture.pipeline.state.value.phase)
        fixture.pipeline.clear().getOrThrow()
    }

    @Test fun stopInterruptsReplacementInstalledWhileWaitingForControl() =
        assertReplacementInterrupted(clear = false)

    @Test fun clearInterruptsReplacementInstalledWhileWaitingForControl() =
        assertReplacementInterrupted(clear = true)

    private fun assertReplacementInterrupted(clear: Boolean) = runTest {
        // Reach replacement capture deterministically instead of racing optional output warm-up.
        val fixture = Fixture(this, speechOutputEnabled = false)
        val firstRelease = CompletableDeferred<Unit>()
        val replacementRelease = CompletableDeferred<Unit>()
        try {
            assertTrue(fixture.pipeline.start())
            runCurrent()
            fixture.capture.emit(segment())
            runCurrent()
            assertEquals(1, fixture.pipeline.state.value.transcripts.size)
            fixture.capture.stopGate = firstRelease
            val firstStop = CompletableDeferred<Unit>()
            fixture.capture.stopStarted = firstStop
            fixture.pipeline.interruptCurrent()
            runCurrent()
            assertTrue(firstStop.isCompleted)
            assertTrue(fixture.capture.microphoneOwned)

            val restart = async { fixture.pipeline.start() }
            runCurrent()
            assertFalse(restart.isCompleted)
            val terminal = async {
                if (clear) fixture.pipeline.clear() else fixture.pipeline.stop()
            }
            runCurrent()
            assertFalse(terminal.isCompleted)
            fixture.capture.stopGate = replacementRelease
            firstRelease.complete(Unit)
            runCurrent()
            assertTrue(restart.isCompleted)
            assertTrue(restart.await())
            assertFalse("Replacement must be interrupted before joining it", fixture.capture.running)
            assertFalse("Stop/Clear revokes replacement eligibility while release is pending",
                fixture.pipeline.state.value.sessionActive)
            assertTrue("Stop/Clear must await the acquired replacement microphone",
                fixture.capture.microphoneOwned)
            assertFalse(terminal.isCompleted)

            replacementRelease.complete(Unit)
            runCurrent()
            assertTrue("Stop/Clear must complete after replacement release", terminal.isCompleted)
            terminal.await().getOrThrow()
            assertFalse(fixture.capture.microphoneOwned)
            assertFalse(fixture.pipeline.state.value.sessionActive)
            if (clear) assertEquals(ConversationState(), fixture.pipeline.state.value)
        } finally {
            firstRelease.complete(Unit)
            replacementRelease.complete(Unit)
            fixture.pipeline.interruptCurrent()
            runCurrent()
            fixture.pipeline.clear().getOrThrow()
        }
    }

    @Test fun interruptionRevokesStateAndAllAwaitersWaitForStickyReleaseFailures() = runTest {
        val fixture = Fixture(this)
        fixture.pipeline.start()
        runCurrent()
        val detail = IllegalArgumentException("Shared native lease detail")
        val captureFailure = IllegalStateException("Native lease release failed", detail)
        val outputFailure = IllegalStateException("Native lease release failed", detail)
        val stopFailure = IllegalStateException("Native lease release failed", detail)
        val release = CompletableDeferred<Unit>()
        fixture.capture.interruptFailure = captureFailure
        fixture.output.interruptFailure = outputFailure
        fixture.capture.stopFailure = stopFailure
        fixture.capture.stopGate = release

        assertTrue(runCatching { fixture.pipeline.interruptCurrent() }.isSuccess)
        assertEquals(1, fixture.capture.interrupts)
        assertEquals(1, fixture.output.interrupts)
        assertFalse(fixture.pipeline.state.value.sessionActive)
        assertFalse(fixture.pipeline.state.value.captureActive)
        assertEquals(ConversationPhase.ERROR, fixture.pipeline.state.value.phase)
        fixture.capture.emit(segment())
        val stop = async { fixture.pipeline.stop() }
        val clear = async { fixture.pipeline.clear() }
        val cancelledClear = async { fixture.pipeline.clear() }
        val restart = async { runCatching { fixture.pipeline.start() } }
        runCurrent()
        assertTrue(fixture.capture.stopStarted.isCompleted)
        assertTrue(fixture.capture.microphoneOwned)
        assertFalse(stop.isCompleted)
        assertFalse(clear.isCompleted)
        assertFalse(cancelledClear.isCompleted)
        assertFalse(restart.isCompleted)
        stop.cancel()
        cancelledClear.cancel()
        runCurrent()
        assertFalse("Cancelled awaiter must still join terminal capture cleanup", stop.isCompleted)
        assertFalse("Cancelled clear must still join terminal capture cleanup", cancelledClear.isCompleted)
        release.complete(Unit)
        runCurrent()
        assertTrue(stop.isCompleted)
        assertTrue(cancelledClear.isCompleted)
        assertSame(captureFailure, clear.await().exceptionOrNull())
        assertContainsFailure(captureFailure, restart.await().exceptionOrNull())
        assertSame(outputFailure, captureFailure.suppressed[0])
        assertSame(stopFailure, captureFailure.suppressed[1])
        assertEquals(2, captureFailure.suppressed.size)
        assertEquals(ConversationState(), fixture.pipeline.state.value)
        assertFalse(fixture.capture.microphoneOwned)
        assertEquals(1, fixture.capture.starts)
        assertEquals(0, fixture.output.started)
        assertSame(captureFailure, fixture.pipeline.stop().exceptionOrNull())
        assertSame(captureFailure, fixture.pipeline.clear().exceptionOrNull())
        assertEquals(ConversationState(), fixture.pipeline.state.value)
    }

    @Test fun readerFailureCallbackDoesNotEscapeAndFinalizerStillAwaitsCaptureAfterOutputFailure() = runTest {
        val fixture = Fixture(this)
        fixture.pipeline.start()
        runCurrent()
        val primary = IllegalStateException("Output interruption failed")
        val secondary = IllegalStateException("Terminal microphone release failed")
        val release = CompletableDeferred<Unit>()
        fixture.output.interruptFailure = primary
        fixture.capture.stopFailure = secondary
        fixture.capture.stopGate = release
        try {
            assertTrue(runCatching { fixture.capture.fail(SpeechCaptureFailure.READ_FAILED) }.isSuccess)
            runCurrent()
            assertFalse(fixture.capture.running)
            assertEquals(ConversationFailure.CAPTURE_FAILED, fixture.pipeline.state.value.failure)
            assertFalse(fixture.pipeline.state.value.sessionActive)
            val stop = async { fixture.pipeline.stop() }
            runCurrent()
            assertTrue(fixture.capture.stopStarted.isCompleted)
            assertFalse(stop.isCompleted)
            release.complete(Unit)
            runCurrent()
            assertSame(primary, stop.await().exceptionOrNull())
            assertSame(secondary, primary.suppressed.single())
        } finally {
            release.complete(Unit)
        }
        assertFalse(fixture.capture.microphoneOwned)
        assertContainsFailure(primary, runCatching { fixture.pipeline.start() }.exceptionOrNull())
        assertEquals(1, fixture.capture.starts)
        assertSame(primary, fixture.pipeline.clear().exceptionOrNull())
    }

    @Test fun captureInterruptFailureDuringPauseStillAwaitsReleaseAndNeverResumesOrPlays() = runTest {
        val fixture = Fixture(this)
        fixture.pipeline.start()
        runCurrent()
        val primary = IllegalStateException("Microphone interruption failed")
        val secondary = IllegalStateException("Microphone release failed after interruption")
        val release = CompletableDeferred<Unit>()
        fixture.capture.interruptFailure = primary
        fixture.capture.stopFailure = secondary
        fixture.capture.stopGate = release
        fixture.capture.emit(segment())
        runCurrent()
        assertTrue(fixture.capture.stopStarted.isCompleted)
        assertTrue(fixture.capture.microphoneOwned)
        assertFalse(fixture.pipeline.state.value.sessionActive)
        assertFalse(fixture.pipeline.state.value.captureActive)
        assertEquals(ConversationPhase.ERROR, fixture.pipeline.state.value.phase)
        assertEquals(ConversationFailure.CAPTURE_FAILED, fixture.pipeline.state.value.failure)
        assertTrue(fixture.pipeline.state.value.transcripts.isEmpty())
        assertEquals(0, fixture.recognition.calls)
        assertEquals(0, fixture.translation.calls)
        assertEquals(0, fixture.output.started)
        assertTrue(fixture.output.interrupts > 0)
        val stop = async { fixture.pipeline.stop() }
        runCurrent()
        assertFalse(stop.isCompleted)
        release.complete(Unit)
        runCurrent()
        assertSame(primary, stop.await().exceptionOrNull())
        assertSame(secondary, primary.suppressed.single())
        assertFalse(fixture.capture.microphoneOwned)
        assertEquals(1, fixture.capture.starts)
        assertEquals(0, fixture.output.started)
        assertContainsFailure(primary, runCatching { fixture.pipeline.start() }.exceptionOrNull())
        assertSame(primary, fixture.pipeline.clear().exceptionOrNull())
    }

    @Test fun cleanupResultsPreservePrimaryIdentityAndIndependentSharedCauseFailures() = runTest {
        val fixture = Fixture(this)
        fixture.pipeline.start()
        runCurrent()
        val detail = IllegalArgumentException("Shared output detail")
        val primary = IllegalStateException("Output release failed", detail)
        fixture.output.interruptFailure = primary
        fixture.pipeline.interruptCurrent()
        val stop = async { fixture.pipeline.stop() }
        runCurrent()
        assertSame(primary, stop.await().exceptionOrNull())
        assertTrue("Repeated native faults must not suppress the primary onto itself", primary.suppressed.isEmpty())
        val independent = IllegalStateException("Output release failed", detail)
        fixture.output.interruptFailure = independent
        val clear = async { fixture.pipeline.clear() }
        runCurrent()
        assertSame(primary, clear.await().exceptionOrNull())
        assertSame(independent, primary.suppressed.single())
        assertSame(primary, fixture.pipeline.stop().exceptionOrNull())
        assertContainsFailure(primary, runCatching { fixture.pipeline.start() }.exceptionOrNull())
        assertEquals(1, fixture.capture.starts)
    }

    private val direction = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH)
    private val prefix = SpeechSegment.fromPcm(ShortArray(96_000))
    private val prefixEnd = prefix.sampleCount.toLong()
    private val suffix = segment(end = 999_999_999L, measured = true)
    private val firstResult = RecognizedUtterance(direction, "Один,  один \t")
    private val lastResult = RecognizedUtterance(direction, "\n один!")
    private val original = "Один,  один один!"

    private suspend fun TestScope.startConversation(
        system: Boolean = false,
        speechOutputEnabled: Boolean = true,
        recognizePrefix: suspend () -> ConversationRecognitionResult = { firstResult },
        recognizeSuffix: suspend () -> ConversationRecognitionResult = { lastResult },
    ): Fixture {
        val fixture = Fixture(this, speechOutputEnabled, system)
        fixture.recognition.recognizeInput = { input ->
            when (input) {
                prefix -> recognizePrefix()
                suffix -> recognizeSuffix()
                else -> null
            }
        }
        fixture.translation.result = "One, one one!"
        assertTrue(fixture.pipeline.start())
        runCurrent()
        return fixture
    }

    private fun TestScope.openingForPendingSegment(fixture: Fixture, split: Boolean): ConversationSpeechCaptureListener {
        val opening = fixture.capture.conversation
        if (split) {
            opening.commitPart()
            runCurrent()
            fixture.assertListeningWithoutResult()
        }
        assertTrue(opening.canRecognizePendingSegment())
        return opening
    }

    private fun waitingParts(): List<SpeechSegment> {
        val samples = ShortArray(160_000)
        return buildList {
            repeat(51) {
                samples[0] = it.toShort()
                add(SpeechSegment.fromPcm(samples))
            }
            add(SpeechSegment.fromPcm(samples, sampleCount = 132_608))
            add(prefix)
        }
    }

    private fun ConversationSpeechCaptureListener.commitPart(
        startSample: Long = 0,
        segment: SpeechSegment = prefix,
        cut: ConversationSpeechCut = ConversationSpeechCut.QUIET,
    ): Long {
        assertEquals(ConversationSpeechAdmission.ACCEPTED, offerPart(startSample, segment, cut))
        return startSample + segment.sampleCount
    }

    private suspend fun Fixture.submitParts() {
        capture.conversation.commitPart()
        recognition.returned.await()
        assertListeningWithoutResult()
        capture.conversation.onTerminal(prefixEnd, suffix)
    }

    private fun Fixture.assertDraining(original: String, reason: ConversationFailure): ConversationTranscript {
        val state = pipeline.state.value
        assertTrue(state.sessionActive)
        assertFalse(state.captureActive)
        assertEquals(ConversationPhase.DRAINING, state.phase)
        assertEquals(reason, state.failure)
        assertNull(state.translationFailure)
        return assertIncomplete(original, reason)
    }

    private fun Fixture.assertIncomplete(original: String, reason: ConversationFailure): ConversationTranscript {
        val row = pipeline.state.value.transcripts.single()
        assertEquals(ConversationTranscriptStatus.INCOMPLETE, row.status)
        assertEquals(reason, row.failure)
        assertEquals(original, row.original)
        assertNull(row.translation)
        assertNull(row.translationFailure)
        assertEquals(0, translation.calls)
        assertEquals(0, output.started)
        return row
    }

    private suspend fun Fixture.awaitSettlement() =
        pipeline.state.first { it.captureActive || !it.sessionActive }

    private fun Fixture.assertListeningWithoutResult() {
        val state = pipeline.state.value
        assertTrue(state.sessionActive)
        assertTrue(state.captureActive)
        assertEquals(ConversationPhase.LISTENING, state.phase)
        assertNull(state.failure)
        assertNoResult()
    }

    private fun Fixture.assertNoResult() {
        assertTrue(pipeline.state.value.transcripts.isEmpty())
        assertEquals(0, translation.calls)
        assertEquals(0, output.started)
    }

    private fun Fixture.assertStopped(reason: ConversationFailure) {
        val state = pipeline.state.value
        assertFalse(state.captureActive)
        assertFalse(state.sessionActive)
        assertEquals(ConversationPhase.ERROR, state.phase)
        assertEquals(reason, state.failure)
    }

    private fun Fixture.assertSourceLimit(row: ConversationTranscript) {
        assertStopped(ConversationFailure.SPEECH_TOO_LONG)
        assertEquals(ConversationFailure.SPEECH_TOO_LONG, row.failure)
        assertEquals(ConversationTranscriptStatus.ERROR, row.status)
        assertEquals("", row.original)
        assertNull(row.direction)
        assertNull(row.translation)
        assertEquals(1, capture.starts)
        assertEquals(0, translation.calls)
        assertEquals(0, output.started)
    }

    private suspend fun Fixture.assertRecoverableFailure(failed: ConversationTranscript) {
        assertEquals(failed.failure, pipeline.state.value.failure)
        assertTrue(pipeline.state.value.captureActive)
        assertEquals(2, capture.starts)
        assertEquals(0, translation.calls)
        assertEquals(0, output.started)
        capture.emit(segment())
        val recovered = awaitSettlement()
        assertEquals(failed, recovered.transcripts.first())
        assertEquals(ConversationTranscriptStatus.COMPLETE, recovered.transcripts.last().status)
        assertNull(recovered.failure)
        assertEquals(1, translation.calls)
        assertEquals(1, output.started)
        pipeline.clear().getOrThrow()
    }

    private fun ConversationSpeechCaptureListener.sendLateSpeech() {
        repeat(1_000) {
            assertFalse(offerPendingSegment(0, prefix))
            invalidatePendingSegment()
            assertEquals(ConversationSpeechAdmission.REVOKED, offerPart(0, prefix, ConversationSpeechCut.QUIET))
            onTerminal(prefixEnd, suffix)
            onTerminal(0, prefix, suffix)
            onSegment(suffix)
            onTerminal(0, prefix, failure = ConversationFailure.SPEECH_TOO_LONG)
            onFailure(SpeechCaptureFailure.READ_FAILED)
        }
    }

    private fun assertContainsFailure(expected: Throwable, actual: Throwable?) {
        assertTrue("Awaited release must expose its failure", actual != null)
        val pending = mutableListOf(requireNotNull(actual))
        val seen = mutableSetOf<Throwable>()
        while (pending.isNotEmpty()) {
            val next = pending.removeAt(pending.lastIndex)
            if (next === expected) return
            if (!seen.add(next)) continue
            next.cause?.let { pending.add(it) }
            pending.addAll(next.suppressed)
        }
        throw AssertionError("Actual release failure was lost: ${expected.message}")
    }

    private class Fixture(scope: CoroutineScope, speechOutputEnabled: Boolean = true, system: Boolean = false) {
        val capture = Capture()
        val recognition = Recognition { capture.microphoneOwned }
        val models = Models(recognition)
        val output = Output()
        val translation = Translation()
        private val engine = if (system) object : ConversationRecognitionEngine by recognition {} else recognition
        val pipeline = ConversationPipeline(capture, engine, models, translation, output, scope, speechOutputEnabled)
    }

    private class Capture : SpeechCaptureEngine {
        var running = false
        var starts = 0
        var interrupts = 0
        var interruptFailure: Throwable? = null
        var stopFailure: Throwable? = null
        var stopStarted = CompletableDeferred<Unit>()
        @Volatile var microphoneOwned = false
        var stopGate: CompletableDeferred<Unit>? = null
        private var stopClaimed = false
        var listener: SpeechCaptureListener? = null
            private set
        val conversation get() = listener as ConversationSpeechCaptureListener
        var beforeStartReturns: (suspend (SpeechCaptureListener) -> Unit)? = null
        override suspend fun start(listener: SpeechCaptureListener) {
            check(!running && !microphoneOwned)
            starts++
            running = true
            microphoneOwned = true
            stopClaimed = false
            this.listener = listener
            beforeStartReturns?.invoke(listener)
        }
        fun emit(segment: SpeechSegment) { requireNotNull(listener).onSegment(segment) }
        fun fail(reason: SpeechCaptureFailure) { requireNotNull(listener).onFailure(reason) }
        override fun interruptCurrent() {
            interrupts++
            running = false
            interruptFailure?.let { throw it }
        }
        override suspend fun stop(flush: Boolean): SpeechSegment? {
            check(!flush)
            running = false
            if (!microphoneOwned || stopClaimed) return null
            stopClaimed = true
            stopStarted.complete(Unit)
            stopGate?.await()
            microphoneOwned = false
            stopFailure?.let { throw it }
            return null
        }
        override fun close() { running = false }
    }

    private data class RecognitionRequest(
        val first: SpeechSegment,
        val second: SpeechSegment? = null,
        val part: Boolean = false,
        val microphoneOwned: Boolean = false,
    )

    private class Recognition(private val microphoneOwned: () -> Boolean) : ConversationRecognitionEngineWithParts {
        val requests = CopyOnWriteArrayList<RecognitionRequest>()
        val calls get() = requests.size
        val sawMicrophoneOwned get() = requests.any { it.microphoneOwned }
        val entered = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        var recognizeInput: (suspend (SpeechSegment) -> ConversationRecognitionResult?)? = null
        var gate: CompletableDeferred<Unit>? = null
        var ignoreCancellation = false
        var unsupported = false
        var failNext = false
        var installations = 0
        var result: ConversationRecognitionResult? = null
        override val readinessState = MutableStateFlow(SpeechRecognitionReadiness.READY)
        override suspend fun readiness() = readinessState.value
        override suspend fun install() {
            installations++
            readinessState.value = SpeechRecognitionReadiness.READY
        }
        override suspend fun prepare() { check(readiness() == SpeechRecognitionReadiness.READY) }
        override suspend fun recognize(segment: SpeechSegment) = recognize(RecognitionRequest(segment, microphoneOwned = microphoneOwned()))
        override suspend fun recognizePart(segment: SpeechSegment) =
            recognize(RecognitionRequest(segment, part = true, microphoneOwned = microphoneOwned()))
        override suspend fun recognizeJoined(first: SpeechSegment, second: SpeechSegment) =
            recognize(RecognitionRequest(first, second, microphoneOwned = microphoneOwned()))

        private suspend fun recognize(request: RecognitionRequest): ConversationRecognitionResult {
            requests.add(request)
            entered.complete(Unit)
            try {
                val current = gate
                if (current != null) {
                    if (ignoreCancellation) withContext(NonCancellable) { current.await() } else current.await()
                }
                if (unsupported) throw UnsupportedSpeechLanguageException()
                if (failNext) { failNext = false; error("Phrase recognition failed") }
                recognizeInput?.invoke(request.first)?.let { return it }
                result?.let { return it }
                return RecognizedUtterance(LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH), "Сегодня без автобуса")
            } finally {
                returned.complete(Unit)
            }
        }
        override fun close() = Unit
    }

    private class Models(private val recognition: Recognition) : ConversationModelRepository {
        var ready = true
        override val models = MutableStateFlow<List<SpeechModelStatus>>(emptyList())
        override val downloadPackages = MutableStateFlow<List<SpeechModelStatus>>(emptyList())
        override suspend fun install(speechOutputRequired: Boolean) { ready = true; recognition.install() }
        override suspend fun isConversationReady(speechOutputRequired: Boolean) = ready && recognition.readiness() == SpeechRecognitionReadiness.READY
        override fun close() = Unit
    }

    private class Output : ConversationSpeechOutput {
        var ready = SpeechOutputReadiness.READY
        var readyAfterPrepare = SpeechOutputReadiness.READY
        var rejectUse = false
        var readinessGate: CompletableDeferred<Unit>? = null
        var prepareGate: CompletableDeferred<Unit>? = null
        var ignoreCancellation = false
        var releaseFailure: Throwable? = null
        override suspend fun readiness(): SpeechOutputReadiness {
            check(!rejectUse) { "Disabled output must not be queried" }
            readinessGate?.await()
            return ready
        }
        val spoken = mutableListOf<Pair<LanguageId, String>>()
        val started get() = spoken.size
        var quota = 4_096
        var quotaQueries = 0
        var speakRange: (suspend (Int, (SpeechPlaybackStart) -> Unit) -> Unit)? = null
        override suspend fun maximumInputLength(): Int {
            quotaQueries++
            check(!rejectUse) { "Disabled output must not be queried" }
            return quota
        }
        var fail = false
        var interrupts = 0
        var interruptFailure: Throwable? = null
        var gate: CompletableDeferred<Unit>? = null
        var start = SpeechPlaybackStart(1_500_000_000L, measured = true)
        override suspend fun prepare() {
            check(!rejectUse) { "Disabled output must not warm up" }
            prepareGate?.await()
            ready = readyAfterPrepare
        }
        override suspend fun speak(language: LanguageId, text: String, onPlaybackStarted: (SpeechPlaybackStart) -> Unit) {
            if (fail) error("Output device unavailable")
            spoken.add(language to text)
            speakRange?.let { it(started, onPlaybackStarted); return }
            onPlaybackStarted(start)
            if (ignoreCancellation) withContext(NonCancellable) { gate?.await() } else gate?.await()
        }
        override fun interruptCurrent() {
            interrupts++
            interruptFailure?.let { throw it }
        }
        override fun throwIfReleaseFailed() { releaseFailure?.let { throw it } }
        override fun close() = Unit
    }

    private class Translation : TranslationEngine {
        override val preparation = kotlinx.coroutines.flow.MutableStateFlow(TranslationPreparationState(TranslationPreparationPhase.READY))
        val requests = mutableListOf<Pair<LanguagePair, String>>()
        val calls get() = requests.size
        var result = "No bus today"
        var failure: TranslationFailure? = null
        var preparationGate: CompletableDeferred<Unit>? = null
        var translationGate: CompletableDeferred<Unit>? = null
        var translateRange: (suspend (String) -> String)? = null
        var recover: (suspend () -> ModelAvailability)? = null
        var localPreparations = 0
        var failNext = false
        override suspend fun modelAvailability() = ModelAvailability.READY
        override suspend fun prepareLocal(): ModelAvailability {
            localPreparations++
            return recover?.invoke() ?: ModelAvailability.READY
        }
        override suspend fun prepare(): ModelAvailability {
            preparationGate?.await()
            return ModelAvailability.READY
        }
        override suspend fun translate(pair: LanguagePair, text: String): String {
            requests.add(pair to text)
            translationGate?.await()
            failure?.let { throw it }
            if (failNext) { failNext = false; error("Translation unavailable for this utterance") }
            return translateRange?.invoke(text) ?: result
        }
        override fun close() = Unit
    }

    private fun segment(end: Long? = null, measured: Boolean = false) =
        SpeechSegment.fromPcm(shortArrayOf(1, 2, 3), speechEndNanos = end, speechEndMeasured = measured)
}
