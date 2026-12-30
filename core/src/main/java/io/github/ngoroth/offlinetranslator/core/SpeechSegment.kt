package io.github.ngoroth.offlinetranslator.core

import java.nio.FloatBuffer

/** A bounded, mono 16 kHz PCM utterance emitted by VAD. */
class SpeechSegment private constructor(
    private val samples: ShortArray,
    val speechEndNanos: Long?,
    val speechEndMeasured: Boolean,
) {

    val sampleRateHz: Int get() = SAMPLE_RATE_HZ
    val sampleCount: Int get() = samples.size
    val durationMillis: Long get() = sampleCount * 1_000L / SAMPLE_RATE_HZ

    /** True only for views of the very same immutable recording, not equal sample values. */
    fun sharesPcmWith(other: SpeechSegment): Boolean = samples === other.samples

    /** Attach timing resolved at the endpoint without recopying the pending recording. */
    fun withSpeechEndTime(speechEndNanos: Long?, speechEndMeasured: Boolean): SpeechSegment {
        require(speechEndNanos == null || speechEndNanos > 0)
        require(!speechEndMeasured || speechEndNanos != null)
        return SpeechSegment(samples, speechEndNanos, speechEndMeasured)
    }

    /** Returns a copy so a recognizer cannot mutate data retained by another stage. */
    fun copyPcm(): ShortArray = samples.copyOf()

    /** Copies immutable PCM directly into caller-owned storage without an intermediate array. */
    fun copyNormalizedTo(destination: FloatBuffer) {
        require(destination.remaining() >= samples.size) { "Insufficient remaining PCM buffer capacity" }
        for (sample in samples) destination.put(sample / 32_768f)
    }

    /** Copies immutable PCM directly into caller-owned native input storage. */
    fun copyNormalizedTo(destination: FloatArray) {
        require(destination.size >= samples.size) { "Insufficient PCM array capacity" }
        for (index in samples.indices) destination[index] = samples[index] / 32_768f
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val MAX_DURATION_MILLIS = 15_000
        const val MAX_SAMPLE_COUNT = SAMPLE_RATE_HZ * MAX_DURATION_MILLIS / 1_000

        fun fromPcm(
            pcm: ShortArray,
            sampleRateHz: Int = SAMPLE_RATE_HZ,
            speechEndNanos: Long? = null,
            speechEndMeasured: Boolean = false,
            sampleCount: Int = pcm.size,
        ): SpeechSegment {
            require(sampleRateHz == SAMPLE_RATE_HZ) { "Speech segments must use 16 kHz PCM" }
            require(sampleCount in 1..minOf(pcm.size, MAX_SAMPLE_COUNT)) { "Invalid speech segment length" }
            require(speechEndNanos == null || speechEndNanos > 0) { "Invalid speech-end timestamp" }
            require(!speechEndMeasured || speechEndNanos != null) { "Measured timing needs a timestamp" }
            return SpeechSegment(pcm.copyOf(sampleCount), speechEndNanos, speechEndMeasured)
        }
    }
}

/** Owned PCM from one active cut, never a finalized segment. Sample bounds are session-relative. */
class ListeningDraftSnapshot private constructor(
    val generation: Long,
    val endSampleExclusive: Long,
    private val previous: ListeningDraftSnapshot?,
    private val pcm: ShortArray,
    /** Local to one open interval, even after a restart at sample zero. */
    val cut: Any,
) {
    val sampleCount: Int = (previous?.sampleCount ?: 0) + pcm.size
    val startSample: Long get() = endSampleExclusive - sampleCount

    /** Only non-streaming consumers need a contiguous copy of the whole prefix. */
    val segment: SpeechSegment by lazy {
        if (previous == null) SpeechSegment.fromPcm(pcm) else {
            val all = ShortArray(sampleCount)
            var block: ListeningDraftSnapshot? = this
            while (block != null) {
                block.pcm.copyInto(all, block.sampleCount - block.pcm.size)
                block = block.previous
            }
            SpeechSegment.fromPcm(all)
        }
    }

    /** The consumer can skip arbitrarily many updates. Never borrow the capture buffer. */
    fun normalizedAfter(consumed: Int): FloatArray {
        require(consumed in 0 until sampleCount)
        val result = FloatArray(sampleCount - consumed)
        var block: ListeningDraftSnapshot? = this
        while (block != null && block.sampleCount > consumed) {
            val offset = block.sampleCount - block.pcm.size - consumed
            for (i in maxOf(0, -offset) until block.pcm.size) result[offset + i] = block.pcm[i] / 32_768f
            block = block.previous
        }
        return result
    }

    fun append(endSampleExclusive: Long, source: ShortArray, end: Int): ListeningDraftSnapshot {
        require(end > sampleCount && end <= minOf(source.size, SpeechSegment.MAX_SAMPLE_COUNT))
        require(endSampleExclusive - end == startSample)
        return ListeningDraftSnapshot(generation, endSampleExclusive, this, source.copyOfRange(sampleCount, end), cut)
    }

    companion object {
        fun fromPcm(generation: Long, endSampleExclusive: Long, pcm: ShortArray, start: Int, end: Int, cut: Any = Any()): ListeningDraftSnapshot {
            require(start >= 0 && end in start..pcm.size && end - start in 1..SpeechSegment.MAX_SAMPLE_COUNT)
            return ListeningDraftSnapshot(generation, endSampleExclusive, null, pcm.copyOfRange(start, end), cut)
        }
    }
}
