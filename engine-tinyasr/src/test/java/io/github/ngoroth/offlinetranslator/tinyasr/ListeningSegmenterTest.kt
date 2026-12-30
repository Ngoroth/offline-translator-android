package io.github.ngoroth.offlinetranslator.tinyasr

import io.github.ngoroth.offlinetranslator.core.ListeningDraftSnapshot
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import org.junit.Assert.*
import org.junit.Test

class ListeningSegmenterTest {
    private val frame = ListeningSegmenter.FRAME
    private val cap = ListeningSegmenter.CHECKPOINT

    @Test fun consecutiveCheckpointsPreserveContextAndRealPcmThroughFinalPartial() {
        val input = ShortArray(2 * cap + frame + 67) { ((it * 73) % 65521 - 32760).toShort() }
        var offset = 0
        var emitted = 0
        val lengths = mutableListOf<Int>()
        val scorer: (FloatArray) -> Float = { window ->
            assertEquals(576, window.size)
            val padding = (offset + frame - input.size).coerceAtLeast(0)
            for (i in window.indices) {
                val expected = when {
                    i < 64 -> input.getOrNull(offset - 64 + i)
                    i < 64 + padding -> null
                    else -> input[offset + i - 64 - padding]
                }
                assertEquals((expected ?: 0).toFloat() / 32768f, window[i], 0f)
            }
            offset += frame; 1f
        }
        ListeningSegmenter(0.5f, 4000, 11200, scorer, earlyBoundaries = true) {}.use { s ->
            val emit: (io.github.ngoroth.offlinetranslator.core.SpeechSegment) -> Unit = {
                assertEquals(emitted.toLong(), s.segmentStart)
                assertArrayEquals(input.copyOfRange(emitted, emitted + it.sampleCount), it.copyPcm())
                lengths.add(it.sampleCount); emitted += it.sampleCount
            }
            var i = 0
            while (i < input.size) { val n = minOf(1031, input.size - i); s.accept(input, i, n, emit); i += n }
            s.flush(emit); s.flush(emit)
            assertEquals(input.size.toLong(), s.acceptedSampleCount)
            assertEquals(input.size, emitted)
            assertEquals(listOf(cap, cap, frame + 67), lengths)
            assertEquals((input.size + frame - 1) / frame, offset / frame)
        }
    }

    @Test fun silenceAcrossCheckpointIsNotASecondUtteranceAndNewOnsetMustQualify() {
        for (resume in listOf(true, false)) {
            val intervals = mutableListOf<LongRange>()
            ListeningSegmenter(.5f, 4 * frame, 5 * frame, { if (it[64] > 0f) 1f else 0f }) {}.use { s ->
                fun feed(n: Int, voiced: Boolean) = s.accept(ShortArray(n * frame) { if (voiced) 1 else 0 }) {
                    intervals += s.segmentStart until s.segmentStart + it.sampleCount
                }
                feed(373, true); feed(3, false)
                if (resume) feed(1, true) else { feed(4, false); feed(1, true); feed(6, false); feed(4, true) }
                s.flush { intervals += s.segmentStart until s.segmentStart + it.sampleCount }
                assertEquals(listOf(0L until cap.toLong(), if (resume) cap.toLong() until (377L * frame)
                    else (387L * frame) until (391L * frame)), intervals)
            }
        }
    }

    @Test fun stopInSilenceAfterSplitHasNoTail() {
        ListeningSegmenter(.5f, 4 * frame, 5 * frame, { if (it[64] > 0f) 1f else 0f }) {}.use { s ->
            val lengths = mutableListOf<Int>()
            s.accept(ShortArray(cap) { 1 }) { lengths += it.sampleCount }
            s.accept(ShortArray(frame + 93)) { lengths += it.sampleCount }
            s.flush { lengths += it.sampleCount }
            assertEquals(listOf(cap), lengths)
        }
    }

    @Test fun hardCapStopKeepsPartialWithVoicedContextEvenWhenPaddedVadRejectsIt() {
        val speech = ShortArray(cap) { 5000 }
        val noise = shortArrayOf(1)
        val lastPhoneme = ShortArray(71) { 5000 }
        for (suffix in listOf(shortArrayOf(), noise, lastPhoneme)) {
            ListeningSegmenter(.5f, 4 * frame, 11_200, { if (it[64] > .01f && it.last() > .01f) 1f else 0f },
                earlyBoundaries = true) {}.use { s ->
                val finals = mutableListOf<ShortArray>()
                var nextStart = 0L
                val emit: (SpeechSegment) -> Unit = {
                    assertEquals(nextStart, s.segmentStart)
                    finals += it.copyPcm()
                    nextStart += it.sampleCount
                }
                s.accept(speech, onSegment = emit)
                s.accept(suffix, onSegment = emit)
                s.flush(emit)
                s.flush(emit)
                val input = speech + suffix
                assertEquals(if (suffix.isEmpty()) 1 else 2, finals.size)
                var consumed = 0
                for (pcm in finals) {
                    assertTrue(pcm.size <= cap)
                    assertTrue("A mic fragment must not own its own final", pcm.count { it == 5000.toShort() } >= 4 * 16_000)
                    assertArrayEquals(input.copyOfRange(consumed, consumed + pcm.size), pcm)
                    consumed += pcm.size
                }
                assertEquals(input.size, consumed)
            }
        }
    }

    @Test fun stopDuringLookaheadPreservesIdentifiableVoicedContextAndPauseExactlyOnce() {
        val stop = cap + frame + 71
        val input = ShortArray(stop) { i ->
            if (i in cap until cap + frame) 0 else (5000 + i % 1021).toShort()
        }
        ListeningSegmenter(.5f, 4 * frame, 11_200, { if (it.last() > .01f) 1f else 0f }, earlyBoundaries = true) {}.use { s ->
            var nextStart = 0
            var finals = 0
            val emit: (SpeechSegment) -> Unit = {
                assertEquals(nextStart.toLong(), s.segmentStart)
                assertTrue(it.sampleCount in 4 * 16_000..cap)
                assertArrayEquals(input.copyOfRange(nextStart, nextStart + it.sampleCount), it.copyPcm())
                nextStart += it.sampleCount
                finals++
            }
            s.accept(input, onSegment = emit)
            s.flush(emit)
            s.flush(emit)
            assertEquals(2, finals)
            assertEquals(stop, nextStart)
        }
    }

    @Test fun stopRetainsPartialAfterShortPauseInOpenSpeechEvenIfVadMissesIt() {
        val speech = ShortArray(100 * frame) { 5000 }
        val pause = ShortArray(frame)
        val suffix = ShortArray(71) { 5000 }
        // A scorer requiring a full voiced frame misses both the pause and the short suffix.
        ListeningSegmenter(.5f, 4 * frame, 11_200, { if (it[64] > .01f && it.last() > .01f) 1f else 0f },
            earlyBoundaries = true) {}.use { s ->
            val finals = mutableListOf<ShortArray>()
            val emit: (SpeechSegment) -> Unit = { finals += it.copyPcm() }
            for (part in listOf(speech, pause, suffix)) s.accept(part, onSegment = emit)
            s.flush(emit)
            s.flush(emit)
            assertArrayEquals(speech + pause + suffix, finals.single())
        }
    }

    @Test fun skippedDraftStillDeliversEveryNewSampleAfterCaptureReusesItsBuffer() {
        val drafts = mutableListOf<ListeningDraftSnapshot>()
        val pcm = ShortArray(400 * ListeningSegmenter.FRAME) { (it * 31).toShort() }
        ListeningSegmenter(0.5f, 512, 8192, { 1f }, { drafts.add(it) }) {}.use { capture ->
            capture.incrementalDrafts = true
            capture.accept(pcm) {}
            capture.flush {}
        }
        val consumed = drafts.first().sampleCount
        val third = drafts[2]
        val expected = FloatArray(third.sampleCount - consumed) { pcm[it + consumed] / 32768f }
        pcm.fill(0)
        assertArrayEquals(expected, third.normalizedAfter(consumed), 0f)
        assertArrayEquals(expected.copyOfRange(1, expected.size), third.normalizedAfter(consumed + 1), 0f)
        assertSame(drafts.first().cut, third.cut)
    }

    @Test fun firstPreviewDoesNotCutSpeechOrRecurAfterEndpointAndCap() {
        val input = ShortArray(145 * frame + cap + 65 * frame + 67) {
            if (it in 140 * frame until 145 * frame) 0 else (2000 + it % 512).toShort()
        }
        val windows = mutableListOf<ListeningDraftSnapshot>()
        fun capture(onDraft: ((ListeningDraftSnapshot) -> Unit)?): List<Pair<Long, ShortArray>> {
            val finals = mutableListOf<Pair<Long, ShortArray>>()
            ListeningSegmenter(.5f, 4 * frame, 5 * frame, { if (it[64] > 0) 1f else 0f }, onDraft, earlyBoundaries = true) {}.use { segmenter ->
                val emit: (SpeechSegment) -> Unit = { finals += segmenter.segmentStart to it.copyPcm() }
                for (offset in input.indices step 1031) {
                    segmenter.accept(input, offset, minOf(1031, input.size - offset), emit)
                }
                val beforeStop = windows.size
                segmenter.flush(emit)
                assertEquals(beforeStop, windows.size)
            }
            return finals
        }
        val baseline = capture(null)
        val enabled = capture { windows += it }
        assertEquals(listOf(140 * frame, cap, 65 * frame + 67), baseline.map { it.second.size })
        assertEquals(baseline.map { it.first }, enabled.map { it.first })
        baseline.zip(enabled).forEach { (a, b) -> assertArrayEquals(a.second, b.second) }
        val preview = windows.single()
        assertEquals(0L, preview.startSample)
        assertEquals(80L * frame, preview.endSampleExclusive)
        assertArrayEquals(input.copyOfRange(0, 80 * frame), preview.segment.copyPcm())
    }

    @Test fun silenceAndBackgroundNoiseCannotCreateAnOptionalTail() {
        val input = ShortArray(160 * frame) {
            when (it / frame) {
                in 0..149 -> 6000
                in 150..153 -> 0
                else -> 2
            }
        }
        ListeningSegmenter(.5f, 4 * frame, 22 * frame, { 1f }, earlyBoundaries = true,
            canSplit = { true }) {}.use { s ->
            s.accept(input) { fail("Noise triggered an optional split") }
            val rows = mutableListOf<ShortArray>()
            s.flush { rows += it.copyPcm() }
            assertArrayEquals(input, rows.single())
        }
    }

    @Test fun optionalPauseWaitsForCapacityAndKeepsBothSidesThroughStop() {
        val input = ShortArray(360 * frame + 71) {
            when (it / frame) {
                in 40..43, in 150..152, in 190..193, in 320..323 -> 3
                else -> 6000
            }
        }
        var ready = true
        var consumed = 0
        ListeningSegmenter(.5f, 4 * frame, 22 * frame, { 1f }, earlyBoundaries = true,
            canSplit = { ready }) {}.use { s ->
            val emit: (SpeechSegment) -> Unit = { segment ->
                assertEquals(consumed.toLong(), s.segmentStart)
                assertArrayEquals(input.copyOfRange(consumed, consumed + segment.sampleCount), segment.copyPcm())
                consumed += segment.sampleCount
            }
            s.accept(input, count = 180 * frame, onSegment = emit)
            assertEquals(0, consumed)
            ready = false
            s.accept(input, 180 * frame, 80 * frame, emit)
            assertEquals(0, consumed)
            ready = true
            s.accept(input, 260 * frame, onSegment = emit)
            assertEquals(322 * frame, consumed)
            s.flush(emit)
            assertEquals(input.size, consumed)
            s.flush { fail("Repeated Stop emitted a second tail") }
        }
    }

    @Test fun listeningSplitsInQuietTroughAndRetainsTheFollowingSyllableAtStop() {
        val input = ShortArray(cap + frame + 67) { if (it / frame in 360..361) 2 else 5000 }
        val lengths = mutableListOf<Int>()
        var consumed = 0
        ListeningSegmenter(.5f, 4 * frame, 22 * frame, { 1f }, earlyBoundaries = true) {}.use { segmenter ->
            val emit: (io.github.ngoroth.offlinetranslator.core.SpeechSegment) -> Unit = { segment ->
                assertEquals(consumed.toLong(), segmenter.segmentStart)
                assertArrayEquals(input.copyOfRange(consumed, consumed + segment.sampleCount), segment.copyPcm())
                lengths.add(segment.sampleCount)
                consumed += segment.sampleCount
            }
            segmenter.accept(input, onSegment = emit)
            segmenter.flush(emit)
            assertEquals(listOf(361 * frame, 15 * frame + 67), lengths)
        }
    }

    @Test fun sustainedSpeechEndsAtShortPauseBeforeTheFullSilenceTimeout() {
        val speech = ShortArray(150 * frame) { 1 }
        val finals = mutableListOf<ShortArray>()
        ListeningSegmenter(.5f, 4 * frame, 22 * frame, { if (it[64] > 0) 1f else 0f }, earlyBoundaries = true) {}.use {
            it.accept(speech) { fail("Uninterrupted speech was cut early") }
            it.accept(ShortArray(8 * frame)) { final -> finals += final.copyPcm() }
            assertArrayEquals(speech, finals.single())
            it.flush { fail("Trailing silence became a second segment") }
        }
    }
}
