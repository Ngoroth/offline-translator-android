package io.github.ngoroth.offlinetranslator.tinyasr

import io.github.ngoroth.offlinetranslator.core.ConversationFailure
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechAdmission
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechCaptureListener
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechCut
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureFailure
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import org.junit.Assert.*
import org.junit.Test

class ConversationSpeechSegmenterTest {
    @Test fun everyReadSizeScoresTheSameRealWindowsWithoutPaddingOrCountingLookaheadTwice() {
        val pcm = indexed(41 * FRAME + 511)
        for (reads in listOf(intArrayOf(1), intArrayOf(511), intArrayOf(512), intArrayOf(513),
            intArrayOf(2_048), irregular)) {
            var start = 0
            val events = capture(pcm, reads, inspect = { window ->
                assertEquals(576, window.size)
                for (i in window.indices) assertEquals(pcm[start + i] / 32_768f, window[i], 0f)
                start += FRAME
            }) { 0f }
            assertEquals(40 * FRAME, start)
            assertTrue(events.parts.isEmpty())
            assertFalse(events.terminal)
        }
    }

    @Test fun nativeShortWaveformAndClockSurviveLongIdleFalseOnsetAndThresholdEquality() {
        val first = 720 * FRAME
        val start = first + 8 * FRAME - 2 * 576 - 4_000
        val last = first + 32 * FRAME
        val pcm = indexed(last + 40_000)
        pcm[start - 1] = Short.MIN_VALUE
        pcm[start] = Short.MIN_VALUE
        pcm[start + 1] = Short.MAX_VALUE
        for (silence in listOf(4_800, 11_200, 24_000)) {
            val decision = last + FRAME + roundFrame(silence)
            val end = decision - silence
            val from = start - ROLL
            val to = minOf(end + ROLL, decision + FRAME)
            val measured = silence != 11_200
            val events = capture(pcm, irregular, silence = silence, measured = measured) { tail ->
                when {
                    tail < first - 9 * FRAME -> 0f
                    tail == first - FRAME -> 0.49f // Clears eight positive frames before confirmation.
                    tail in (first + FRAME) until (first + 8 * FRAME) -> 0.5f
                    tail <= last -> 0.9f
                    tail <= decision -> 0.35f
                    else -> 1f
                }
            }
            val expected = pcm.copyOfRange(from, to)
            for (i in start until end) expected[i - from] = (pcm[i] / 32_768f * 32_767).toInt().toShort()
            assertEquals(decision, events.scored)
            assertArrayEquals(expected, events.parts.single().copyPcm())
            if (silence == 4_800) assertNull(events.pending)
            else events.assertConfirmedPending(decision - 9 * FRAME)
            events.assertTiming(end, measured)
        }
    }

    @Test fun shortHysteresisIgnoresIntermediateScoresAndPositiveCancelsPendingQuiet() {
        val last = 40 * FRAME
        val firstQuiet = last + 4 * FRAME
        val nominal = firstQuiet + roundFrame(11_200)
        for (resume in listOf(false, true)) {
            val decision = if (resume) nominal + FRAME + roundFrame(11_200) else nominal + FRAME
            val pcm = indexed(decision + 2 * FRAME)
            val events = capture(pcm) { tail ->
                when {
                    tail <= last -> 1f
                    tail < firstQuiet -> 0.36f
                    tail == nominal -> if (resume) 0.51f else 0.5f
                    else -> 0.35f
                }
            }
            assertEquals(decision, events.scored)
            events.assertTiming(decision - 11_200)
            val pending = checkNotNull(events.pending)
            assertFalse(events.parts.single().sharesPcmWith(pending))
            assertEquals(decision - 11_200 + ROLL, events.parts.single().sampleCount)
            assertEquals(if (resume) nominal else decision, events.invalidatedAt)
            assertArrayEquals(pcm.copyOfRange(0, decision - 11_200 + ROLL).apply {
                for (i in 0 until decision - 11_200) {
                    this[i] = (this[i] / 32_768f * 32_767).toInt().toShort()
                }
            }, events.parts.single().copyPcm())
        }
    }

    @Test fun waitingCannotPromoteAShortTurnAndExtendedSilenceIsTotalNotAdditional() {
        for (length in 95_999..96_001) {
            val speech = Span(length)
            val pcm = indexed(speech.end + 32_000)
            val extended = length >= 96_000
            for (silence in listOf(11_200, 24_000)) {
                val events = speech.capture(pcm, silence = silence)
                val decision = speech.end + if (extended) 25_600 else FRAME + roundFrame(silence)
                val end = if (extended) speech.end else decision - silence
                assertEquals(decision, events.scored)
                events.assertConfirmedPending(if (extended) speech.end + 19_456 else decision - 9 * FRAME)
                events.assertTiming(end)
                assertEquals(end - speech.start + 2 * ROLL, events.parts.single().sampleCount)
            }
        }
    }

    @Test fun onePositiveFrameBeforeOrAtClosureWinsButTheNextFrameInTheSameReadIsTooLate() {
        val last = 220 * FRAME
        val decision = last + 25_600
        val pcm = indexed(decision + 32_000)
        for (resume in listOf(decision - FRAME, decision, decision + FRAME)) {
            val events = capture(pcm, measured = false) { tail -> if (tail <= last || tail == resume) 1f else 0f }
            val end = if (resume <= decision) resume else last
            assertEquals(end + 25_600, events.scored)
            assertEquals(last + 19_456, events.pendingAt)
            val pending = checkNotNull(events.pending)
            assertArrayEquals(pcm.copyOfRange(0, last + ROLL), pending.copyPcm())
            assertEquals(resume > decision, events.parts.single().sharesPcmWith(pending))
            assertEquals(resume.takeIf { it <= decision }, events.invalidatedAt)
            assertArrayEquals(pcm.copyOfRange(0, end + ROLL), events.parts.single().copyPcm())
            events.assertTiming(end, measured = false)
        }
    }

    @Test fun uncutSpeechRetainsEverySampleAcrossOldClampsAndTheJoinedStorageSeam() {
        val lengths = listOf(224_000, 227_200, 227_201, 230_000, 239_999, 240_000, 240_001, 241_632,
            288_000, 319_999, 320_000)
        val reads = listOf(intArrayOf(1), intArrayOf(511), intArrayOf(512), intArrayOf(513), intArrayOf(2_048), irregular)
        for ((index, length) in lengths.withIndex()) {
            val speech = Span(length)
            val pcm = indexed(speech.end + 32_000)
            val seam = speech.start + 160_000
            pcm[seam - 1] = Short.MIN_VALUE
            pcm[seam] = Short.MAX_VALUE
            val events = speech.capture(pcm, reads[index % reads.size])
            assertEquals(speech.end + 25_600, events.scored)
            assertNull(events.prefixAt)
            if (length <= 227_200) {
                events.assertConfirmedPending(speech.end + 19_456)
                events.assertPartition(pcm, speech.start - ROLL, speech.end + ROLL)
            } else {
                assertNull(events.pending)
                assertTrue(events.joined)
                events.assertPartition(pcm, speech.start - ROLL, seam, speech.end + ROLL)
            }
            events.assertTiming(speech.end)
        }
    }

    @Test fun maximalQuietRunsUseLongestThenEarliestFloorMidpointWithRealOuterContextOnly() {
        val speech = Span(288_000)
        val start = speech.start
        for (longer in listOf(false, true)) {
            val pcm = indexed(speech.end + 32_000)
            pcm.fill(99, start + 95_232, start + 96_769) // 1537 samples, midpoint exactly 6 s.
            pcm.fill(-99, start + 118_005, start + if (longer) 119_544 else 119_542)
            pcm.fill(0, start + 141_000, start + 142_536)
            val events = speech.capture(pcm, irregular)
            assertEquals(roundFrame(start + 160_000), events.prefixAt)
            val cut = start + if (longer) 118_774 else 96_000
            events.assertPartition(pcm, start - ROLL, cut, speech.end + ROLL)
            events.assertTiming(speech.end)
        }
    }

    @Test fun pauseCrossingTenSecondsWaitsForBothResumedContextAndAPositiveScore() {
        val end = 400 * FRAME
        val pcm = indexed(end + 32_000)
        pcm.fill(0, 158_000, 162_001) // Maximal run has floor midpoint exactly 10 s.
        val ready = roundFrame(162_001 + ROLL)
        val events = capture(pcm, irregular) { tail ->
            when {
                tail > end || tail in 158_000..162_001 -> 0f
                tail in ready..(ready + FRAME) -> 0.5f
                else -> 1f
            }
        }
        assertEquals(ready + 2 * FRAME, events.prefixAt)
        events.assertPartition(pcm, 0, 160_000, end + ROLL)
        events.assertTiming(end)
    }

    @Test fun internalTwelveHundredMillisecondPauseKeepsOneTurnAndOneImmutablePrefix() {
        val end = 550 * FRAME
        val pcm = indexed(end + 32_000)
        pcm.fill(0, 112_640, 131_840)
        pcm.fill(0, 190_000, 195_000)
        val events = capture(pcm, intArrayOf(513)) { tail ->
            if (tail > end || tail in 112_641..131_840 || tail in 190_001..195_000) 0f else 1f
        }
        assertEquals(roundFrame(160_000), events.prefixAt)
        events.assertConfirmedPending(end + roundFrame(ROLL))
        events.assertPartition(pcm, 0, 122_240, end + ROLL)
        events.assertTiming(end)
    }

    @Test fun resumedSpeechCanStillCreateAPrefixButCannotStartASecondPendingAttempt() {
        val pause = 220 * FRAME
        val resume = pause + 25_600
        val end = 400 * FRAME
        val pcm = indexed(end + 32_000)
        pcm.fill(0, pause, resume)
        val events = capture(pcm, irregular) { tail ->
            if (tail <= pause || tail in resume..end) 1f else 0f
        }
        assertEquals(pause + 19_456, events.pendingAt)
        val pending = checkNotNull(events.pending)
        assertArrayEquals(pcm.copyOfRange(0, pause + ROLL), pending.copyPcm())
        assertEquals(roundFrame(160_000), events.prefixAt)
        events.assertPartition(pcm, 0, pause + 12_800, end + ROLL)
        assertTrue(events.parts.none { it.sharesPcmWith(pending) })
        events.assertTiming(end)
    }

    @Test fun suffixRequiresReadinessAndANegativeFrameStrictlyBeforeClosure() {
        val end = 400 * FRAME
        val first = end + roundFrame(ROLL)
        val decision = end + 25_600
        val pcm = indexed(decision + 2 * FRAME)
        pcm.fill(0, 110_000, 120_000)
        for (ready in listOf(null, first, first + 2 * FRAME, decision - FRAME, decision)) {
            val events = capture(pcm, irregular, pendingReadyAt = ready) { tail ->
                when {
                    tail <= end -> 1f
                    tail == first -> 0.36f
                    tail == first + 3 * FRAME -> 0.5f
                    else -> 0.35f
                }
            }
            if (ready == null || ready >= decision) assertNull(events.pending)
            else events.assertConfirmedPending(maxOf(ready, first + FRAME))
            assertEquals(decision, events.scored)
            events.assertPartition(pcm, 0, 115_000, end + ROLL)
            events.assertTiming(end)
        }
    }

    @Test fun positiveOnTheSuffixDecisionFrameRetainsThePrefixAndExtendsTheSuffix() {
        val pause = 400 * FRAME
        val resume = pause + 25_600
        val pcm = indexed(resume + 32_000)
        pcm.fill(0, 110_000, 120_000)
        val events = capture(pcm) { tail -> if (tail <= pause || tail == resume) 1f else 0f }
        assertEquals(pause + roundFrame(ROLL), events.pendingAt)
        val pending = checkNotNull(events.pending)
        assertArrayEquals(pcm.copyOfRange(115_000, pause + ROLL), pending.copyPcm())
        assertFalse(events.parts.last().sharesPcmWith(pending))
        assertEquals(resume + 25_600, events.scored)
        events.assertPartition(pcm, 0, 115_000, resume + ROLL)
        events.assertTiming(resume)
    }

    @Test fun weakUnbracketedShortOrOutOfRangeRunsCannotTriggerRecognition() {
        val end = 550 * FRAME
        val pcm = indexed(end + 32_000)
        pcm.fill(0, 94_000, 97_998) // midpoint 95,999
        pcm.fill(0, 100_000, 101_535)
        pcm.fill(100, 104_000, 108_000)
        pcm.fill(0, 110_000, 113_000)
        pcm[111_500] = Short.MIN_VALUE // Widen before magnitude; neither sub-run is long enough.
        pcm.fill(-399, 120_000 - ROLL, 120_000)
        pcm.fill(0, 120_000, 123_000)
        pcm.fill(0, 136_000, 139_000)
        pcm.fill(399, 139_000, 139_000 + ROLL)
        pcm.fill(0, 158_001, 162_001) // midpoint 160,001
        pcm.fill(0, 170_000, 185_000)
        val events = capture(pcm, irregular) { if (it <= end) 1f else 0f }
        assertNull(events.prefixAt)
        events.assertPartition(pcm, 0, 160_000, end + ROLL)
        events.assertTiming(end)
    }

    @Test fun exactEnergyAndDurationQualifyButTrailingQuietNeverDelaysTheEndpoint() {
        val pcm = indexed(240_000)
        pcm.fill(100, 130_000 - ROLL, 131_536 + ROLL)
        pcm[130_000 - ROLL] = -400
        pcm.fill(-99, 130_000, 131_536)
        pcm[131_536 + ROLL - 1] = 400
        val split = capture(pcm) { if (it <= 200 * 1_024) 1f else 0f }
        assertEquals(roundFrame(160_000), split.prefixAt)
        split.assertPartition(pcm, 0, 130_768, 204_800 + ROLL)
        val last = 300 * FRAME
        val trailing = capture(pcm) { if (it <= last) 1f else 0f }
        assertNull(trailing.prefixAt)
        assertEquals(last + 25_600, trailing.scored)
        assertArrayEquals(pcm.copyOfRange(0, last + ROLL), trailing.parts.single().copyPcm())
    }

    @Test fun firstSampleOverTheJoinedBoundCommitsAndDecisionFrameResumptionKeepsAllContext() {
        val over = Span(320_001)
        val continuous = indexed(over.end + 64_000)
        val overflow = over.capture(continuous)
        assertEquals(listOf(over.end), overflow.cutAt)
        assertEquals(listOf(ConversationSpeechCut.FORCED), overflow.cuts)
        overflow.assertConfirmedPending(over.end + roundFrame(ROLL))
        overflow.assertPartition(continuous, over.start - ROLL, over.start + 160_000, over.end + ROLL)
        overflow.assertTiming(over.end)

        val speech = Span(320_000)
        val pcm = indexed(speech.end + 64_000)
        pcm.fill(0, speech.start + 95_232, speech.start + 96_768)
        val settled = speech.capture(pcm)
        settled.assertConfirmedPending(speech.end + roundFrame(ROLL))
        settled.assertPartition(pcm, speech.start - ROLL, speech.start + 96_000, speech.end + ROLL)
        settled.assertTiming(speech.end)
        val renewed = capture(pcm, minSpeech = speech.minimum) { tail ->
            if (tail in speech.first..speech.end || tail == speech.end + 25_600) 1f else 0f
        }
        val resume = speech.end + 25_600
        assertEquals(speech.end + roundFrame(ROLL), renewed.pendingAt)
        assertEquals(resume, renewed.invalidatedAt)
        assertEquals(resume + 25_600, renewed.scored)
        assertTrue(renewed.joined)
        assertEquals(listOf(ConversationSpeechCut.QUIET), renewed.cuts)
        renewed.assertPartition(pcm, speech.start - ROLL, speech.start + 96_000, speech.start + 256_000, resume + ROLL)
        renewed.assertTiming(resume)
    }

    @Test fun systemReservesPostRollAndNeverOffersPendingOrJoinedAudio() {
        for (length in listOf(227_199, 227_200, 227_201, 239_999, 240_000, 240_001, 241_632, 320_000)) {
            val speech = Span(length)
            val pcm = indexed(speech.end + 32_000)
            val events = speech.capture(pcm, joined = false)
            val from = speech.start - ROLL
            val to = speech.end + ROLL
            if (length <= 227_200) {
                assertTrue(events.cuts.isEmpty())
                events.assertPartition(pcm, from, to)
            } else {
                assertEquals(listOf(roundFrame(from + 233_601)), events.cutAt)
                assertEquals(listOf(ConversationSpeechCut.FORCED), events.cuts)
                events.assertPartition(pcm, from, speech.start + 160_000, to)
            }
            assertNull(events.pending)
            assertFalse(events.joined)
            events.assertTiming(speech.end)
        }
    }

    @Test fun repeatedQuietAndForcedCutsRetainTheSameRecurrentWindowsForEveryReadSize() {
        val end = 1_100 * FRAME
        val pcm = indexed(end + 32_000)
        pcm.fill(0, 110_000, 120_000)
        pcm.fill(0, 220_000, 230_000)
        for (reads in listOf(intArrayOf(1), intArrayOf(511), intArrayOf(512), intArrayOf(513),
            intArrayOf(2_048), irregular)) {
            for (joined in listOf(true, false)) {
                var start = 0
                val events = capture(pcm, reads, joined = joined, inspect = { window ->
                    for (i in window.indices) {
                        if (window[i] != pcm[start + i] / 32_768f) fail("Wrong recurrent input at ${start + i}")
                    }
                    start += FRAME
                }) { if (it <= end) 1f else 0f }
                assertEquals(end + 25_600, start)
                assertEquals(listOf(ConversationSpeechCut.QUIET, ConversationSpeechCut.QUIET,
                    ConversationSpeechCut.FORCED), events.cuts)
                assertEquals(listOf(roundFrame(160_000), if (joined) 320_512 else roundFrame(275_000),
                    roundFrame(if (joined) 545_001 else 458_601)), events.cutAt)
                events.assertPartition(pcm, 0, 115_000, 225_000, 385_000, end + ROLL)
                if (joined) events.assertConfirmedPending(end + roundFrame(ROLL)) else assertNull(events.pending)
                events.assertTiming(end)
            }
        }
    }

    @Test fun thirtySecondsFiveMinutesAndBeyondTheWholeBacklogKeepEveryNoGapSample() {
        for ((length, cutCount) in listOf(480_000 to 1, 4_800_000 to 28, 8_480_001 to 52)) {
            val speech = Span(length)
            val pcm = indexed(speech.end + 32_000)
            val events = speech.capture(pcm)
            val joined = length != 8_480_001
            assertEquals(joined, events.joined)
            assertEquals(List(cutCount) { ConversationSpeechCut.FORCED }, events.cuts)
            assertEquals(List(cutCount) { roundFrame(speech.start + 320_001 + it * 160_000) }, events.cutAt)
            val seams = IntArray(cutCount + if (joined) 1 else 0) { speech.start + (it + 1) * 160_000 }
            events.assertPartition(pcm, speech.start - ROLL, *seams, speech.end + ROLL)
            events.assertTiming(speech.end)
        }
    }

    @Test fun ambiguousScoresForceProgressRepeatedlyAndCannotCloseBehindACommittedCut() {
        val end = 1_200 * FRAME
        val pcm = indexed(end + 32_000)
        for (split in listOf(false, true)) {
            if (split) pcm.fill(0, 110_000, 120_000)
            val events = capture(pcm, irregular) { tail ->
                when {
                    tail <= 320_000 -> 1f
                    tail <= 320_000 + roundFrame(ROLL) -> 0f
                    tail <= end -> 0.4f
                    else -> 0f
                }
            }
            if (split) {
                assertEquals(320_000 + roundFrame(ROLL), events.pendingAt)
                assertEquals(capacityShift(115_000), events.invalidatedAt)
                assertEquals(listOf(roundFrame(160_000), capacityShift(115_000), capacityShift(275_000)), events.cutAt)
                events.assertPartition(pcm, 0, 115_000, 275_000, 435_000, end + ROLL)
            } else {
                assertEquals(listOf(capacityShift(0), capacityShift(160_000)), events.cutAt)
                assertTrue(events.joined)
                events.assertPartition(pcm, 0, 160_000, 320_000, 480_000, end + ROLL)
            }
            assertEquals(end + 25_600, events.scored)
            events.assertTiming(end)
        }
    }

    @Test fun systemPartitionsAnOversizedConfirmedEndAndRechecksTheRetainedWindowOnTheSameShift() {
        for (end in listOf(480 * FRAME, capacityShift(0))) {
            val pcm = indexed(end + 32_000)
            pcm.fill(0, 95_000, 97_000)
            val events = capture(pcm, irregular, joined = false) { tail ->
                when {
                    tail <= 30_000 -> 1f
                    tail <= end -> 0.4f
                    else -> 0f
                }
            }
            if (end == capacityShift(0)) {
                assertEquals(listOf(end, end), events.cutAt)
                assertEquals(listOf(ConversationSpeechCut.QUIET, ConversationSpeechCut.FORCED), events.cuts)
                events.assertPartition(pcm, 0, 96_000, 256_000, end + ROLL)
            } else {
                assertEquals(listOf(end + 25_600), events.cutAt)
                assertEquals(listOf(ConversationSpeechCut.QUIET), events.cuts)
                events.assertPartition(pcm, 0, 96_000, end + ROLL)
            }
            events.assertTiming(end)
        }
    }

    @Test fun refusalIncludesTheUnacceptedCutLookaheadAndReadRemainderWithoutAnotherScore() {
        for (quiet in listOf(true, false)) {
            val pcm = indexed(510_000)
            if (quiet) pcm.fill(0, 110_000, 120_000)
            val events = capture(pcm, intArrayOf(2_003), refuseAfter = if (quiet) 0 else 1) { 1f }
            val lastScore = roundFrame(if (quiet) 160_000 else 480_001)
            val readEnd = ((lastScore + FRAME + 2_002) / 2_003) * 2_003
            assertEquals(lastScore, events.scored)
            assertEquals(readEnd, events.readEnd)
            assertEquals(if (quiet) 0L else 160_000L, events.refusedStart)
            if (quiet) {
                events.assertPartition(pcm, 0, readEnd)
            } else {
                val middle = 160_000 + (readEnd - 160_000) / 2
                events.assertPartition(pcm, 0, 160_000, middle, readEnd)
            }
            events.assertIncomplete(ConversationFailure.SPEECH_TOO_LONG)
        }
    }

    @Test fun nearFullReaderReservesTheLastReadEvenWhenItsRemainderCannotFitBeforeCompaction() {
        val pcm = indexed(390_000)
        val pause = 250 * FRAME
        val reads = intArrayOf(511) + IntArray(173) { 2_048 }
        val events = capture(pcm, reads, refuseAfter = 0) { tail ->
            when {
                tail <= pause -> 1f
                tail <= pause + 19_456 -> 0f
                else -> 0.4f
            }
        }
        val readEnd = 511 + 173 * 2_048
        assertEquals(pause + 19_456, events.pendingAt)
        assertEquals(capacityShift(0), events.invalidatedAt)
        assertEquals(capacityShift(0), events.scored)
        assertEquals(readEnd, events.readEnd)
        events.assertPartition(pcm, 0, readEnd / 2, readEnd)
        events.assertIncomplete(ConversationFailure.SPEECH_TOO_LONG)
    }

    @Test fun revokedAdmissionStopsScoringWithoutPublishingAReserveOrAnEndpoint() {
        val pcm = indexed(400_000)
        val events = capture(pcm, irregular, refuseAfter = 0, revoke = true) { 1f }
        assertEquals(320_512, events.scored)
        assertEquals(0L, events.refusedStart)
        assertFalse(events.terminal)
        assertTrue(events.parts.isEmpty())
        assertTrue(events.clock.isEmpty())
    }

    @Test fun readFailureSealsOnlyRetainedSpeechThroughTheLastPartialFrameAndDiscardsSpeculation() {
        val pause = 400 * FRAME
        val pcm = indexed(pause + 19_456 + FRAME + 173)
        val pending = capture(pcm, irregular, readFailure = true) { if (it <= pause) 1f else 0f }
        assertEquals(pause + 19_456, pending.invalidatedAt)
        pending.assertPartition(pcm, 0, pcm.size)
        pending.assertIncomplete(ConversationFailure.CAPTURE_FAILED)

        val long = indexed(437_213)
        val rolling = capture(long, irregular, readFailure = true) { 1f }
        rolling.assertPartition(long, 0, 160_000, 160_000 + (long.size - 160_000) / 2, long.size)
        rolling.assertIncomplete(ConversationFailure.CAPTURE_FAILED)

        val idle = capture(long, irregular, readFailure = true) { 0f }
        assertEquals(SpeechCaptureFailure.READ_FAILED, idle.sourceFailure)
        assertTrue(idle.parts.isEmpty())
        assertTrue(idle.clock.isEmpty())
    }

    @Test fun declinedPendingOfferDoesNotSupplyTheTerminalRecording() {
        val end = 400 * FRAME
        val pcm = indexed(end + 32_000)
        val events = capture(pcm, irregular, acceptPending = false) { if (it <= end) 1f else 0f }
        assertEquals(end + 19_456, events.pendingAt)
        assertFalse(events.parts.single().sharesPcmWith(checkNotNull(events.pending)))
        events.assertPartition(pcm, 0, end + ROLL)
        events.assertTiming(end)
    }

    @Test fun interruptionDuringScoringDiscardsTheDecisionAndClosePropagatesReleaseFailureOnce() {
        val events = Events()
        val failure = IllegalStateException("release")
        var releases = 0
        var stopped = false
        val segmenter = ConversationSpeechSegmenter(0.5f, 4_000, 11_200, compute = {
            events.scored += FRAME
            if (events.scored == 40 * FRAME + FRAME + roundFrame(11_200)) stopped = true
            if (events.scored <= 40 * FRAME) 1f else 0f
        }, release = { releases++; throw failure })
        val pcm = indexed(80_000)
        assertFalse(segmenter.accept(pcm, pcm.size, events, isStopped = { stopped }))
        assertSame(failure, runCatching { segmenter.close() }.exceptionOrNull())
        segmenter.close()
        assertEquals(1, releases)
        assertEquals(40 * FRAME + FRAME + roundFrame(11_200), events.scored)
        assertFalse(events.terminal)
        assertTrue(events.parts.isEmpty())
    }

    // Move the configured onset minimum within one frame to make exact sample-level spans
    // observable on a 512-sample score grid. Keep nonempty leading history for both rolls.
    private inner class Span(length: Int) {
        val minimum = 4_000 + (length - 4_000 - 2 * 576) % FRAME
        val end = 40 * FRAME + roundFrame(length)
        val start = end - length
        val first = start + 2 * 576 + minimum - roundFrame(minimum)

        fun capture(pcm: ShortArray, reads: IntArray = irregular, silence: Int = 11_200, joined: Boolean = true) =
            this@ConversationSpeechSegmenterTest.capture(pcm, reads, minSpeech = minimum, silence = silence, joined = joined) { tail ->
                if (tail in first..end) 1f else 0f
            }
    }

    private fun capture(
        pcm: ShortArray,
        reads: IntArray = intArrayOf(pcm.size),
        minSpeech: Int = 4_000,
        silence: Int = 11_200,
        measured: Boolean = true,
        pendingReadyAt: Int? = 0,
        joined: Boolean = true,
        acceptPending: Boolean = true,
        refuseAfter: Int? = null,
        revoke: Boolean = false,
        readFailure: Boolean = false,
        inspect: ((FloatArray) -> Unit)? = null,
        score: (Int) -> Float,
    ): Events {
        val events = Events(pendingReadyAt, joined, acceptPending, refuseAfter, revoke)
        ConversationSpeechSegmenter(0.5f, minSpeech, silence, compute = { window ->
            inspect?.invoke(window)
            events.scored += FRAME
            score(events.scored)
        }, speechEndTime = { sample ->
            events.clock.add(sample)
            nanos(sample) to measured
        }).use { segmenter ->
            var offset = 0
            var read = 0
            while (offset < pcm.size) {
                val count = minOf(reads[read++ % reads.size], pcm.size - offset)
                events.readEnd = offset + count
                val terminal = segmenter.accept(pcm, count, events, offset)
                assertEquals(events.terminal || revoke && events.refusedStart != null, terminal)
                offset += count
                if (terminal) {
                    if (offset < pcm.size) assertTrue(segmenter.accept(pcm, pcm.size - offset, events, offset))
                    break
                }
            }
            if (readFailure) {
                segmenter.finishReadFailure(events)
                segmenter.finishReadFailure(events)
            }
        }
        return events
    }

    private class Events(
        private val pendingReadyAt: Int? = null,
        override val supportsJoinedRecognition: Boolean = true,
        private val acceptPending: Boolean = true,
        private val refuseAfter: Int? = null,
        private val revoke: Boolean = false,
    ) : ConversationSpeechCaptureListener {
        var scored = 0
        var readEnd = 0
        val cutAt = mutableListOf<Int>()
        val cuts = mutableListOf<ConversationSpeechCut>()
        val prefixAt get() = cutAt.firstOrNull()
        var pendingAt: Int? = null
        var pending: SpeechSegment? = null
        var pendingStart: Long? = null
        var invalidatedAt: Int? = null
        var refusedStart: Long? = null
        var terminal = false
        var joined = false
        var failure: ConversationFailure? = null
        var sourceFailure: SpeechCaptureFailure? = null
        val starts = mutableListOf<Long>()
        val parts = mutableListOf<SpeechSegment>()
        val clock = mutableListOf<Long>()

        override fun canRecognizePendingSegment() = pendingReadyAt != null && scored >= pendingReadyAt

        override fun offerPendingSegment(startSample: Long, segment: SpeechSegment): Boolean {
            assertTrue(supportsJoinedRecognition)
            assertFalse(terminal)
            assertNull(pending)
            assertTrue(clock.isEmpty())
            assertNull(segment.speechEndNanos)
            assertFalse(segment.speechEndMeasured)
            pendingAt = scored
            pending = segment
            pendingStart = startSample
            return acceptPending
        }

        override fun invalidatePendingSegment() {
            assertNotNull(pending)
            assertNull(invalidatedAt)
            assertFalse(terminal)
            invalidatedAt = scored
        }

        override fun offerPart(
            startSample: Long,
            segment: SpeechSegment,
            cut: ConversationSpeechCut,
        ): ConversationSpeechAdmission {
            assertFalse(terminal)
            assertNull(refusedStart)
            assertTrue(clock.isEmpty())
            assertTrue(segment.sampleCount in 96_000..166_400)
            assertNull(segment.speechEndNanos)
            assertFalse(segment.speechEndMeasured)
            if (cuts.size == refuseAfter) {
                refusedStart = startSample
                return if (revoke) ConversationSpeechAdmission.REVOKED else ConversationSpeechAdmission.EXHAUSTED
            }
            starts.add(startSample)
            parts.add(segment)
            cutAt.add(scored)
            cuts.add(cut)
            return ConversationSpeechAdmission.ACCEPTED
        }

        override fun onTerminal(
            startSample: Long,
            first: SpeechSegment,
            second: SpeechSegment?,
            failure: ConversationFailure?,
        ) {
            assertFalse(terminal)
            terminal = true
            this.failure = failure
            starts.add(startSample)
            parts.add(first)
            if (second != null) {
                joined = failure == null
                if (joined) assertTrue(supportsJoinedRecognition)
                starts.add(startSample + first.sampleCount)
                parts.add(second)
            }
        }

        override fun onSegment(segment: SpeechSegment) = fail("Missing absolute start")

        override fun onFailure(reason: SpeechCaptureFailure) {
            assertFalse(terminal)
            terminal = true
            sourceFailure = reason
        }

        fun assertConfirmedPending(at: Int) {
            assertEquals(at, pendingAt)
            val input = checkNotNull(pending)
            assertNull(invalidatedAt)
            assertEquals(starts.last(), pendingStart)
            assertTrue(parts.last().sharesPcmWith(input))
            assertNull(input.speechEndNanos)
            assertFalse(input.speechEndMeasured)
        }

        fun assertPartition(pcm: ShortArray, vararg boundaries: Int) {
            assertTrue(terminal)
            assertEquals(boundaries.size - 1, parts.size)
            for (i in parts.indices) {
                assertEquals(boundaries[i].toLong(), starts[i])
                assertArrayEquals(pcm.copyOfRange(boundaries[i], boundaries[i + 1]), parts[i].copyPcm())
            }
        }

        fun assertIncomplete(reason: ConversationFailure) {
            assertEquals(reason, failure)
            assertFalse(joined)
            assertTrue(clock.isEmpty())
            for (part in parts) {
                assertNull(part.speechEndNanos)
                assertFalse(part.speechEndMeasured)
            }
        }

        fun assertTiming(end: Int, measured: Boolean = true) {
            assertNull(failure)
            for (i in 0 until parts.lastIndex) {
                assertNull(parts[i].speechEndNanos)
                assertFalse(parts[i].speechEndMeasured)
            }
            assertEquals(listOf(end.toLong()), clock)
            assertEquals(nanos(end.toLong()), parts.last().speechEndNanos)
            assertEquals(measured, parts.last().speechEndMeasured)
        }
    }

    private companion object {
        const val FRAME = 512
        const val ROLL = 6_400
        val irregular = intArrayOf(13, 2_048, 3, 511, 173, 1, 1_500, 512, 513)
        fun roundFrame(samples: Int) = (samples + FRAME - 1) / FRAME * FRAME
        fun capacityShift(base: Int) = ((base + 353_024) / FRAME - 1) * FRAME
        fun nanos(sample: Long) = 1_000_000_000L + sample * 62_500L
        fun indexed(count: Int) = ShortArray(count) { i ->
            val sample = 400 + (i * 197 % 32_367)
            (if (i % 2 == 0) sample else -sample).toShort()
        }
    }
}
