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

        internal fun fromPcmWindow(pcm: ShortArray, start: Int, end: Int): SpeechSegment {
            require(end - start in 1..MAX_SAMPLE_COUNT)
            return SpeechSegment(pcm.copyOfRange(start, end), null, false)
        }
    }
}

/** Owned PCM from one active cut, never a finalized segment. Sample bounds are session-relative. */
class ListeningDraftSnapshot private constructor(
    val generation: Long,
    val endSampleExclusive: Long,
    val segment: SpeechSegment,
    /** Identity is local to this open interval, even after a Stop and restart at sample zero. */
    val cut: Any,
) {
    val startSample: Long get() = endSampleExclusive - segment.sampleCount

    companion object {
        fun fromPcm(generation: Long, endSampleExclusive: Long, pcm: ShortArray, start: Int, end: Int, cut: Any = Any()) =
            ListeningDraftSnapshot(generation, endSampleExclusive, SpeechSegment.fromPcmWindow(pcm, start, end), cut)
    }
}
