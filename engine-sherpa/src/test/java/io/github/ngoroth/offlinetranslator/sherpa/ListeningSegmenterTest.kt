package io.github.ngoroth.offlinetranslator.sherpa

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
            for (i in window.indices) {
                val real = offset - 64 + i
                assertEquals(if (real in input.indices) input[real] / 32768f else 0f, window[i], 0f)
            }
            offset += frame; 1f
        }
        ListeningSegmenter(0.5f, 4000, 11200, scorer) {}.use { s ->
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
}
