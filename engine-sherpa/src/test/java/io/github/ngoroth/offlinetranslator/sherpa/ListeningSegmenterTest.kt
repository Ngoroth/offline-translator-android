package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.core.ListeningDraftSnapshot
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import org.junit.Assert.*
import org.junit.Test

class ListeningSegmenterTest {
    @Test fun liveBlockIncludesLateQualifierWithoutClosingInEitherScript() {
        val examples = listOf(
            Triple("en", "Board at platform six.", " But only if the guard waves."),
            Triple("zh", "请登车。", "但只有在列车员示意后。"),
        )
        for ((language, directive, qualifier) in examples) {
            val pair = io.github.ngoroth.offlinetranslator.core.LanguagePair(
                io.github.ngoroth.offlinetranslator.core.LanguageId(language),
                io.github.ngoroth.offlinetranslator.core.LanguageId("ru"),
            )
            val assembler = ListeningWindowSequence(pair)
            val spans = listOf(WhisperAlignedSpan(0, 20_000, directive),
                WhisperAlignedSpan(21_600, 35_000, qualifier))
            val first = WhisperWindow(0, 48_000, pair, spans, "", 2, false)
            val next = first.copy(endSample = 72_000)
            assertNull(assembler.refresh(first))
            assertEquals(directive + qualifier, assembler.refresh(next)?.text)
            assertEquals(directive + qualifier, assembler.prepareClose(next)?.text)
        }
    }

    @Test fun correctionInsideRetainedOverlapWithdrawsThenReplacesWholeBlock() {
        val pair = io.github.ngoroth.offlinetranslator.core.LanguagePair(
            io.github.ngoroth.offlinetranslator.core.LanguageId("en"),
            io.github.ngoroth.offlinetranslator.core.LanguageId("ru"),
        )
        val assembler = ListeningWindowSequence(pair)
        fun decode(minutes: Int, end: Long) = WhisperWindow(0, end, pair, listOf(
            WhisperAlignedSpan(13_000, 20_000, "Wait $minutes minutes."),
            WhisperAlignedSpan(21_600, 32_000, " Only if the guard waves."),
        ), "", 2, false)
        assertNull(assembler.refresh(decode(26, 48_000)))
        assertEquals("Wait 26 minutes. Only if the guard waves.", assembler.refresh(decode(26, 72_000))?.text)
        assertNull(assembler.refresh(decode(27, 96_000)))
        assertEquals("Wait 27 minutes. Only if the guard waves.", assembler.refresh(decode(27, 120_000))?.text)
        assertEquals("Wait 27 minutes. Only if the guard waves.", assembler.prepareClose(decode(27, 124_000))?.text)
    }

    @Test fun nativeTimestampResultRetainsUnicodeUnalignedTailWithoutInventingBounds() {
        val pair = io.github.ngoroth.offlinetranslator.core.LanguagePair(
            io.github.ngoroth.offlinetranslator.core.LanguageId("en"),
            io.github.ngoroth.offlinetranslator.core.LanguageId("ru"),
        )
        val head = "Cafe\u0301."
        val tail = " 𐐀"
        fun result(starts: FloatArray?, durations: FloatArray?, segments: Array<ByteArray>?) =
            WhisperWindowNativeResult((head + tail).encodeToByteArray(), "en".encodeToByteArray(),
                starts, durations, segments, false).align(pair, 16_000, 48_000)
        val texts = arrayOf(head.encodeToByteArray(), tail.encodeToByteArray())
        val mixed = result(floatArrayOf(0f, 1f), floatArrayOf(1f, 0f), texts)
        assertEquals(listOf(WhisperAlignedSpan(16_000, 32_000, head)), mixed.spans)
        assertEquals(tail, mixed.unalignedTail)
        assertEquals(head + tail, result(null, null, null).unalignedTail)
        assertThrows(InvalidWhisperWindow::class.java) {
            result(floatArrayOf(0f, Float.NaN), floatArrayOf(1f, 1f), texts)
        }
    }

    @Test fun hostWhisperShapesDegradeWithoutSettlingAndRecoverAlignedPrefix() {
        val pair = io.github.ngoroth.offlinetranslator.core.LanguagePair(
            io.github.ngoroth.offlinetranslator.core.LanguageId("en"),
            io.github.ngoroth.offlinetranslator.core.LanguageId("ru"))
        val first = "Please wait at Platform 6, but do not board at Platform 4."
        val mistaken = first.replace("Platform 4", "Platform 6")
        fun adapt(end: Int, full: String, starts: FloatArray, lengths: FloatArray, vararg text: String) =
            WhisperWindowNativeResult(full.encodeToByteArray(), "en".encodeToByteArray(), starts, lengths,
                Array(text.size) { text[it].encodeToByteArray() }, false).align(pair, 512, end - 512)
        val sequence = ListeningWindowSequence(pair)
        for (end in listOf(48_640, 49_152)) {
            val short = adapt(end, mistaken, floatArrayOf(0f), floatArrayOf(7f), " $mistaken")
            assertEquals(WhisperWindowIssue.OUTSIDE_PCM, short.degradation)
            assertEquals(mistaken, short.unalignedTail)
            assertTrue(short.spans.isEmpty())
            assertNull(sequence.refresh(short))
            assertEquals(0L, sequence.settledSample)
        }
        val tail = " 6. Platform 6. Platform"
        val follow = adapt(72_857, first + tail, floatArrayOf(0f, 4.48f, 5.48f, 6.48f),
            floatArrayOf(4.48f, 1f, 1f, 0f), " $first ", " 6.", " Platform 6.", " Platform")
        assertEquals(first, follow.spans.single().text)
        assertEquals(tail, follow.unalignedTail)
        assertNull(sequence.refresh(follow))
        val second = " Six volunteers will meet you by the..."
        val recovered = adapt(96_921, first + second, floatArrayOf(0f, 4.46f), floatArrayOf(4.46f, 1.54f),
            " $first", second)
        assertNull(sequence.refresh(recovered))
        assertEquals(71_872L, sequence.settledSample)
        assertEquals(first + second, sequence.prepareClose(recovered)?.text)
        val stop = adapt(67_737, first, floatArrayOf(0f), floatArrayOf(7f), " $first")
        val immediate = ListeningWindowSequence(pair).prepareClose(stop)
        assertEquals(first, immediate?.text)
        assertNull(immediate?.start)
        assertNull(immediate?.end)
        assertEquals(WhisperWindowIssue.CONTENT, assertThrows(InvalidWhisperWindow::class.java) {
            adapt(48_640, "wait  here", floatArrayOf(0f), floatArrayOf(7f), "wait here")
        }.reason)
        assertEquals(WhisperWindowIssue.TIMESTAMP, assertThrows(InvalidWhisperWindow::class.java) {
            adapt(48_640, "wait here", floatArrayOf(0f, 2f), floatArrayOf(7f, 1f), "wait", " here")
        }.reason)
    }

    @Test fun leftRolloverPreservesSettledSeparatorsThroughCorrectionAndStop() {
        for ((language, first, separator, next, corrected) in listOf(
            listOf("en", "First", " ", "next", "last"),
            listOf("zh", "甲", "", "乙", "丙"),
        )) {
            val pair = io.github.ngoroth.offlinetranslator.core.LanguagePair(
                io.github.ngoroth.offlinetranslator.core.LanguageId(language),
                io.github.ngoroth.offlinetranslator.core.LanguageId("ru"))
            fun adapt(start: Long, count: Int, full: String, times: FloatArray, lengths: FloatArray, vararg spans: String) =
                WhisperWindowNativeResult(full.encodeToByteArray(), language.encodeToByteArray(), times, lengths,
                    Array(spans.size) { spans[it].encodeToByteArray() }, false).align(pair, start, count)
            val original = first + separator + next
            val initial = adapt(0, 60_000, original, floatArrayOf(0f, 1.875f), floatArrayOf(1.25f, 1.25f),
                first, separator + next)
            fun settledSequence() = ListeningWindowSequence(pair).also {
                assertNull(it.refresh(initial))
                assertEquals(original, it.refresh(initial.copy(endSample = 72_000))?.text)
                assertEquals(50_000L, it.settledSample)
            }
            fun rolled(text: String, count: Int) =
                adapt(26_000, count, text, floatArrayOf(.25f), floatArrayOf(1.26f), separator + text)
            val rollover = rolled(next, 60_000)
            assertEquals(next, rollover.spans.single().text)
            assertEquals(50_160L, rollover.spans.single().endSample)
            val sequence = settledSequence()
            assertEquals(original, sequence.refresh(rollover)?.text)
            assertEquals(original, sequence.refresh(rolled(next, 72_000))?.text)
            assertEquals(original, sequence.prepareClose(rolled(next, 78_000))?.text)
            assertEquals(50_000L, sequence.settledSample)
            sequence.commitClose(104_000)
            assertNull(sequence.retainedBlock())

            val correcting = settledSequence()
            assertNull(correcting.refresh(rolled(corrected, 84_000)))
            val updated = first + separator + corrected
            assertEquals(updated, correcting.refresh(rolled(corrected, 90_000))?.text)
            assertEquals(updated, correcting.prepareClose(rolled(corrected, 96_000))?.text)
        }
    }

    @Test fun retainedAnchorAdmitsBoundedDriftFromPinnedWhisperWindows() {
        // Exact decoded strings and float fields from first-window-diagnosis/anchor-c-api.tsv.
        val pair = io.github.ngoroth.offlinetranslator.core.LanguagePair(
            io.github.ngoroth.offlinetranslator.core.LanguageId("en"), io.github.ngoroth.offlinetranslator.core.LanguageId("ru"))
        val anchor = "Six volunteers will meet you by the red door."
        val second = " Turn right at the ticket machine and then take the stairs on your left."
        val third = " The footpath leads to the private gardens, not back to the public entrance."
        val earlyTail = " Do not go"
        val lateTail = " Do not go back to the public f—"
        fun adapt(count: Int, times: FloatArray, lengths: FloatArray, vararg spans: String) =
            WhisperWindowNativeResult(spans.joinToString("").trimStart().encodeToByteArray(), "en".encodeToByteArray(),
                times, lengths, Array(spans.size) { spans[it].encodeToByteArray() }, false).align(pair, 68_992, count)
        val early = adapt(177_008, floatArrayOf(0f, 2.55999994f, 6.11999989f, 10.5799999f),
            floatArrayOf(2.55999994f, 3.55999994f, 4.46000004f, .5f), " $anchor", second, third, earlyTail)
        val late = adapt(192_000, floatArrayOf(0f, 2.67999983f, 6.11999989f, 10.5799999f),
            floatArrayOf(2.67999983f, 3.44000006f, 4.46000004f, 1.5f), " $anchor", second, third, lateTail)
        fun settled() = ListeningWindowSequence(pair).also {
            fun prefix(count: Int) = adapt(count, floatArrayOf(0f), floatArrayOf(2.67999983f), " $anchor")
            assertNull(it.refresh(prefix(48_000)))
            assertNull(it.refresh(prefix(72_000)))
            assertEquals(111_872L, it.settledSample)
            assertEquals(68_992L, it.anchorStart)
        }
        val sequence = settled()
        assertEquals(1_920L, sequence.settledSample - early.spans[1].startSample)
        assertNull(sequence.refresh(early))
        assertEquals(anchor + second + third, sequence.refresh(late)?.text)
        assertEquals(238_272L, sequence.settledSample)
        assertEquals(166_912L, sequence.anchorStart)
        assertEquals(anchor + second + third + lateTail, sequence.prepareClose(late)?.text)
        val stopping = settled()
        assertNull(stopping.refresh(late))
        assertEquals(anchor + second + third + earlyTail, stopping.prepareClose(early)?.text)

        val wrongPredecessor = early.copy(spans = early.spans.mapIndexed { i, span ->
            if (i == 0) span.copy(text = "Different predecessor.") else span
        })
        assertThrows(InvalidWhisperWindow::class.java) { settled().prepareClose(wrongPredecessor) }
        val largeCrossing = early.copy(spans = listOf(early.spans[0].copy(endSample = 108_000),
            early.spans[1].copy(startSample = 108_000)) + early.spans.drop(2))
        assertThrows(InvalidWhisperWindow::class.java) { settled().prepareClose(largeCrossing) }
        val elsewhere = early.copy(spans = early.spans.drop(1) + early.spans.last().copy(
            startSample = 244_000, endSample = 245_000, text = anchor))
        assertThrows(InvalidWhisperWindow::class.java) { settled().prepareClose(elsewhere) }
    }

    @Test fun interposedSpanCannotDisappearDuringAnchorAgreementOrStop() {
        val pair = io.github.ngoroth.offlinetranslator.core.LanguagePair(
            io.github.ngoroth.offlinetranslator.core.LanguageId("en"), io.github.ngoroth.offlinetranslator.core.LanguageId("ru"))
        fun adapt(count: Int, starts: FloatArray, durations: FloatArray, vararg spans: String) =
            WhisperWindowNativeResult(spans.joinToString("").encodeToByteArray(), "en".encodeToByteArray(),
                starts, durations, Array(spans.size) { spans[it].encodeToByteArray() }, false).align(pair, 0, count)
        fun settled() = ListeningWindowSequence(pair).also {
            it.refresh(adapt(48_000, floatArrayOf(0f), floatArrayOf(.625f), "A"))
            it.refresh(adapt(60_000, floatArrayOf(0f), floatArrayOf(.625f), "A"))
        }
        val interposed = adapt(72_000, floatArrayOf(0f, .50625f, .625f),
            floatArrayOf(.50625f, .1125f, .25f), "A", " X", " B")
        val crossing = adapt(96_000, floatArrayOf(0f, .50625f), floatArrayOf(.50625f, .36875f), "A", " B")
        assertEquals(listOf(0L to 8_100L, 8_100L to 9_900L, 10_000L to 14_000L),
            interposed.spans.map { it.startSample to it.endSample })
        assertEquals(8_100L, crossing.spans.last().startSample)
        for ((first, second) in listOf(interposed to crossing, crossing to interposed)) {
            val sequence = settled()
            assertNull(sequence.refresh(first))
            assertNull(sequence.refresh(second))
            assertEquals(10_000L, sequence.settledSample)
            assertEquals("A", sequence.retainedBlock()?.text)
            assertEquals(WhisperWindowIssue.OWNERSHIP,
                assertThrows(InvalidWhisperWindow::class.java) { sequence.prepareClose(second) }.reason)
            assertEquals(10_000L, sequence.settledSample)
        }
        val stop = settled()
        assertNull(stop.refresh(interposed))
        assertEquals(WhisperWindowIssue.OWNERSHIP,
            assertThrows(InvalidWhisperWindow::class.java) { stop.prepareClose(crossing) }.reason)
        assertEquals("A", stop.retainedBlock()?.text)
    }

    @Test fun noSpaceCrossingKeepsBothOccurrencesWithDifferentAudioOwnership() {
        val pair = io.github.ngoroth.offlinetranslator.core.LanguagePair(
            io.github.ngoroth.offlinetranslator.core.LanguageId("zh"), io.github.ngoroth.offlinetranslator.core.LanguageId("ru"))
        fun decode(count: Int, seam: Float, repeated: Boolean) = WhisperWindowNativeResult(
            (if (repeated) "等待等待" else "等待").encodeToByteArray(), "zh".encodeToByteArray(),
            if (repeated) floatArrayOf(0f, seam) else floatArrayOf(0f),
            if (repeated) floatArrayOf(seam, 1f) else floatArrayOf(seam),
            if (repeated) arrayOf("等待".encodeToByteArray(), "等待".encodeToByteArray()) else arrayOf("等待".encodeToByteArray()),
            false).align(pair, 0, count)
        val sequence = ListeningWindowSequence(pair)
        sequence.refresh(decode(48_000, 2f, false))
        sequence.refresh(decode(60_000, 2f, false))
        assertEquals(32_000L, sequence.settledSample)
        assertNull(sequence.refresh(decode(72_000, 1.9f, true)))
        assertEquals("等待等待", sequence.refresh(decode(96_000, 1.9f, true))?.text)
        assertEquals(46_400L, sequence.settledSample)
        assertEquals("等待等待", sequence.prepareClose(decode(100_000, 1.9f, true))?.text)
    }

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
