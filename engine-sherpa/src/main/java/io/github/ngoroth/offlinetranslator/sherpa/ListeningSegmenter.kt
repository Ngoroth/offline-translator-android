package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.core.ListeningDraftSnapshot
import io.github.ngoroth.offlinetranslator.core.SpeechSegment

interface PcmSegmenter : AutoCloseable {
    fun accept(input: ShortArray, offset: Int = 0, count: Int = input.size - offset, onSegment: (SpeechSegment) -> Unit)
    fun flush(onSegment: (SpeechSegment) -> Unit)
}

/** One recurrent scoring stream. The 64-sample context is never emitted or counted twice. */
class ListeningSegmenter internal constructor(
    private val threshold: Float,
    private val onsetSamples: Int,
    private val endpointSamples: Int,
    private val score: (FloatArray) -> Float,
    private val onListeningDraft: ((ListeningDraftSnapshot) -> Unit)? = null,
    private val earlyBoundaries: Boolean = false,
    private val release: () -> Unit,
) : PcmSegmenter {
    private val window = FloatArray(CONTEXT + FRAME)
    private val frame = ShortArray(FRAME)
    // A full cut can wait through endpoint silence for a confirmed successor frame.
    private val pcm = ShortArray(CHECKPOINT + endpointSamples + FRAME)
    private var frameSize = 0
    private var size = 0
    private var voicedEnd = 0
    private var silence = 0
    private var silenceAtCap = 0
    private var active = false
    private var flushed = false
    private var closed = false
    private var generation = 0L
    var acceptedSampleCount = 0L
        private set
    /** Absolute scheduled boundary of the current active interval (diagnostic, not an emission). */
    val nextCheckpoint: Long? get() = if (active) acceptedSampleCount - frameSize - size + CHECKPOINT else null
    var segmentStart = 0L
        private set
    var forced = false
        private set
    var pendingSilenceSamples = 0
        private set

    override fun accept(input: ShortArray, offset: Int, count: Int, onSegment: (SpeechSegment) -> Unit) {
        check(!closed && !flushed)
        require(offset >= 0 && count >= 0 && offset <= input.size - count)
        var i = offset
        while (i < offset + count) {
            val n = minOf(FRAME - frameSize, offset + count - i)
            input.copyInto(frame, frameSize, i, i + n)
            frameSize += n
            acceptedSampleCount += n
            i += n
            if (frameSize == FRAME) advance(onSegment)
        }
    }

    private fun advance(onSegment: (SpeechSegment) -> Unit) {
        val n = frameSize
        // The only incomplete window is at Stop. Let VAD score through the last real
        // sample rather than an artificial trailing silence; padding is never emitted.
        val start = CONTEXT + FRAME - n
        if (n < FRAME) window.fill(0f, CONTEXT, start)
        for (i in 0 until n) window[start + i] = frame[i] / 32768f
        val positive = score(window) >= threshold
        window.copyInto(window, 0, FRAME, FRAME + CONTEXT)
        frameSize = 0
        if (!active && !positive) { size = 0; voicedEnd = 0; return }
        frame.copyInto(pcm, size, 0, n)
        size += n
        if (positive) {
            silence = 0
            voicedEnd = size
            if (size >= onsetSamples) active = true
        } else {
            silence += n
        }
        if (active && (silence >= endpointSamples ||
                earlyBoundaries && voicedEnd >= 140 * FRAME && silence >= 8 * FRAME)) {
            if (size > CHECKPOINT) emit(CHECKPOINT, true, onSegment, silenceAtCap)
            else emit(voicedEnd, false, onSegment)
            active = false
            silence = 0
        } else if (size == CHECKPOINT) {
            silenceAtCap = silence
            // Keep even a candidate trough pending. Stop exactly at the cap owns the
            // entire interval; do not manufacture a second row without a successor.
        } else if (size > CHECKPOINT && positive) {
            // This full, positively scored frame can own the successor, including any
            // intervening sub-endpoint pause. Each emitted interval still fits the cap.
            val end = if (earlyBoundaries && silenceAtCap == 0) quietBoundary(CHECKPOINT) else CHECKPOINT
            split(end, onSegment)
        } else if (onListeningDraft != null && !flushed && active && generation == 0L && size == INITIAL_PREVIEW) {
            onListeningDraft(ListeningDraftSnapshot.fromPcm(generation, acceptedSampleCount, pcm, 0, size))
        }
    }

    private fun quietBoundary(limit: Int): Int {
        // Look back at most 1.28 s for a 32 ms trough, without extending the latency deadline.
        val frames = minOf(40, limit / FRAME / 3)
        var best = Long.MAX_VALUE
        var total = 0L
        var boundary = limit
        for (j in 1..frames) {
            val center = limit - j * FRAME
            var energy = 0L
            for (i in center - FRAME / 2 until center + FRAME / 2) {
                val sample = pcm[i].toInt()
                energy += sample * sample
            }
            total += energy
            if (energy < best) { best = energy; boundary = center }
        }
        return if (best * frames * 16 < total) boundary else limit
    }

    private fun split(end: Int, onSegment: (SpeechSegment) -> Unit) {
        val retained = size - end
        val retainedVoiced = (voicedEnd - end).coerceAtLeast(0)
        emit(end, true, onSegment, if (end == CHECKPOINT) silenceAtCap else 0)
        pcm.copyInto(pcm, 0, end, end + retained)
        size = retained
        voicedEnd = retainedVoiced
    }

    private fun emit(length: Int, checkpoint: Boolean, onSegment: (SpeechSegment) -> Unit, boundarySilence: Int = silence) {
        if (active && voicedEnd > 0 && length > 0) {
            segmentStart = acceptedSampleCount - frameSize - size
            forced = checkpoint
            pendingSilenceSamples = boundarySilence
            generation++
            onSegment(SpeechSegment.fromPcm(pcm, sampleCount = length))
        }
        size = 0
        voicedEnd = 0
    }

    override fun flush(onSegment: (SpeechSegment) -> Unit) {
        check(!closed)
        if (flushed) return
        flushed = true
        if (size >= CHECKPOINT) {
            if (frameSize == 0 || (0 until frameSize).all { frame[it] == 0.toShort() }) {
                // Nothing but already-scored quiet frames or digital silence follows the cap.
                emit(CHECKPOINT, true, onSegment, silenceAtCap)
            } else {
                // An unscored terminal fragment could be the last phoneme or mic noise.
                // Give it real speech context without duplicating the capped interval.
                split(quietBoundary(CHECKPOINT / FRAME / 2 * FRAME), onSegment)
                frame.copyInto(pcm, size, 0, frameSize)
                size += frameSize
                frameSize = 0
                emit(size, false, onSegment)
            }
            return
        }
        val retainPartial = active && voicedEnd > 0 && frameSize > 0
        if (frameSize > 0) advance(onSegment)
        emit(if (retainPartial) size else voicedEnd, false, onSegment)
    }

    override fun close() {
        if (closed) return
        closed = true
        pcm.fill(0); frame.fill(0); window.fill(0f)
        release()
    }

    companion object {
        const val FRAME = 512
        const val CHECKPOINT = 375 * FRAME
        private const val CONTEXT = 64
        private const val INITIAL_PREVIEW = 80 * FRAME
    }
}
