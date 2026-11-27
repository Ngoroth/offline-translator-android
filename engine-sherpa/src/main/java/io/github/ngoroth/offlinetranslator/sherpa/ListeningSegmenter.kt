package io.github.ngoroth.offlinetranslator.sherpa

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
    private val release: () -> Unit,
) : PcmSegmenter {
    private val window = FloatArray(CONTEXT + FRAME)
    private val frame = ShortArray(FRAME)
    private val pcm = ShortArray(CHECKPOINT)
    private var frameSize = 0
    private var size = 0
    private var voicedEnd = 0
    private var silence = 0
    private var active = false
    private var flushed = false
    private var closed = false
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
        for (i in 0 until n) window[CONTEXT + i] = frame[i] / 32768f
        if (n < FRAME) window.fill(0f, CONTEXT + n)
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
        } else silence += n
        if (active && silence >= endpointSamples) {
            emit(voicedEnd, false, onSegment)
            active = false
            silence = 0
        } else if (size == CHECKPOINT) {
            emit(size, true, onSegment)
        }
    }

    private fun emit(length: Int, checkpoint: Boolean, onSegment: (SpeechSegment) -> Unit) {
        if (active && voicedEnd > 0 && length > 0) {
            segmentStart = acceptedSampleCount - size
            forced = checkpoint
            pendingSilenceSamples = silence
            onSegment(SpeechSegment.fromPcm(pcm, sampleCount = length))
        }
        size = 0
        voicedEnd = 0
    }

    override fun flush(onSegment: (SpeechSegment) -> Unit) {
        check(!closed)
        if (flushed) return
        flushed = true
        if (frameSize > 0) advance(onSegment)
        emit(voicedEnd, false, onSegment)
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
    }
}
