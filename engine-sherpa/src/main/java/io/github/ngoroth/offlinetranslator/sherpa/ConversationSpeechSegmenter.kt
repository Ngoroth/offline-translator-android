package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.core.ConversationFailure
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechAdmission
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechCaptureListener
import io.github.ngoroth.offlinetranslator.core.ConversationSpeechCut
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureFailure
import io.github.ngoroth.offlinetranslator.core.SpeechSegment
import kotlin.math.abs

/** One reader, one recurrent scorer, one turn. All positions are absolute, end-exclusive PCM samples. */
internal class ConversationSpeechSegmenter(
    private val threshold: Float,
    private val minSpeechSamples: Int,
    private val silenceSamples: Int,
    private val compute: Score,
    private val speechEndTime: (Long) -> Pair<Long, Boolean>? = { null },
    private val release: () -> Unit = {},
) : AutoCloseable {
    fun interface Score {
        fun compute(window: FloatArray): Float
    }

    // The first negative frame is not counted toward the short silence setting.
    private val shortDecision = FRAME + (silenceSamples + FRAME - 1) / FRAME * FRAME
    private val negativeThreshold = maxOf(0.01f, threshold - 0.15f)
    private val window = FloatArray(WINDOW)
    private val pcm = ShortArray(MAX_SPEECH + PRE_ROLL + EXTENDED_SILENCE + 2 * FRAME)
    private val history = PRE_ROLL + minSpeechSamples + 2 * WINDOW + FRAME
    private var base = 0L
    private var size = 0
    private var nextFrameEnd = 2L * FRAME
    private var firstPositive = -1L
    private var speechStart = -1L
    private var quietStart = -1L
    private var pendingSegment: SpeechSegment? = null
    private var pendingAttempted = false
    // Only the first window includes pre-roll. After a cut, base is the committed end.
    private val origin get() = maxOf(speechStart, base)
    private var scan = -1L
    private var runStart = -1L
    private var terminal = false
    private var closed = false

    /** Normal closure excludes the rest of this read. Refusal reserves it for recovery. */
    fun accept(
        input: ShortArray,
        count: Int,
        listener: ConversationSpeechCaptureListener,
        offset: Int = 0,
        isStopped: () -> Boolean = { false },
    ): Boolean {
        check(!closed)
        require(offset >= 0 && count >= 0 && offset <= input.size - count)
        val readEnd = offset + count
        var index = offset
        while (index < readEnd && !terminal && !isStopped()) {
            val remaining = (nextFrameEnd - base - size).toInt()
            val n = minOf(remaining, readEnd - index)
            input.copyInto(pcm, size, index, index + n)
            size += n
            index += n
            if (n == remaining) {
                // Silero sees the first 64 samples of the next submitted frame as lookahead.
                val start = size - 2 * FRAME
                for (i in window.indices) window[i] = pcm[start + i] / 32_768f
                val score = compute.compute(window)
                if (isStopped()) break
                val tail = nextFrameEnd - FRAME
                nextFrameEnd += FRAME
                when (advance(score, tail, listener)) {
                    ConversationSpeechAdmission.ACCEPTED -> Unit
                    ConversationSpeechAdmission.REVOKED -> terminal = true
                    ConversationSpeechAdmission.EXHAUSTED -> {
                        if (isStopped()) break
                        finishIncomplete(listener, ConversationFailure.SPEECH_TOO_LONG, input, index, readEnd)
                    }
                }
            }
        }
        return terminal
    }

    /** A failed read cannot confirm an endpoint, but all previously read speech is still owned. */
    fun finishReadFailure(listener: ConversationSpeechCaptureListener) {
        check(!closed)
        if (terminal) return
        if (speechStart < 0) {
            terminal = true
            listener.onFailure(SpeechCaptureFailure.READ_FAILED)
        } else {
            finishIncomplete(listener, ConversationFailure.CAPTURE_FAILED)
        }
    }

    private fun advance(
        score: Float,
        tail: Long,
        listener: ConversationSpeechCaptureListener,
    ): ConversationSpeechAdmission {
        if (speechStart < 0) {
            when {
                score < threshold -> firstPositive = -1L
                score > threshold && firstPositive < 0 -> firstPositive = tail
                score > threshold && tail - firstPositive >= minSpeechSamples -> {
                    speechStart = maxOf(0L, tail - 2 * WINDOW - minSpeechSamples)
                    discardBefore(maxOf(0L, speechStart - PRE_ROLL))
                    scan = speechStart
                    return ConversationSpeechAdmission.ACCEPTED
                }
            }
            // Roll idle history in batches, not once per frame or in proportion to leading silence.
            if (size >= 2 * history) discardBefore(base + size - history)
            return ConversationSpeechAdmission.ACCEPTED
        }

        if (score <= negativeThreshold) {
            // Freeze the span at the first quiet shift. The intermediate band neither cancels
            // nor confirms pending quiet. Renewed speech wins even on the decision frame.
            if (quietStart < 0) quietStart = tail - FRAME
            val span = quietStart - speechStart
            val quiet = tail - quietStart
            if (span >= EXTENDED_SPEECH) {
                if (quiet >= EXTENDED_SILENCE) return finish(quietStart, listener)
                // An ambiguous run can leave less than a full confirmation interval free.
                // Move only audio preceding the frozen end; a real negative is not stale quiet.
                if (nextFrameEnd - base > pcm.size) {
                    val admission = partition(quietStart, listener, continuing = false)
                    if (admission != ConversationSpeechAdmission.ACCEPTED) return admission
                }
                if (!pendingAttempted && listener.supportsJoinedRecognition) offerPendingSegment(quiet, listener)
            } else if (quiet - FRAME >= silenceSamples) {
                // The native short endpoint counts from the END of the first quiet frame.
                return finish(tail - silenceSamples, listener, short = true)
            } else if (!pendingAttempted && listener.supportsJoinedRecognition && base <= speechStart) {
                // The next score needs one frame of lookahead, already in pcm. Predict only
                // the earliest endpoint, and never change the reader's live samples.
                val end = quietStart + shortDecision - silenceSamples
                if (end + POST_ROLL <= base + size && shortDecision - quiet <= SHORT_PENDING_LEAD &&
                    listener.canRecognizePendingSegment()) {
                    val samples = pcm.copyOf((end + POST_ROLL - base).toInt())
                    normalizeShortSpeech(samples, end)
                    offerPendingSegment(SpeechSegment.fromPcm(samples), listener)
                }
            }
        }

        // Indefinite intermediate scores cannot pin a stale endpoint in a full window.
        // Advance on the scored frontier, keeping the next shift's real lookahead intact.
        if (score > threshold || nextFrameEnd - base > pcm.size) {
            quietStart = -1L
            invalidatePending(listener)
            return partition(tail, listener, continuing = true)
        }
        return ConversationSpeechAdmission.ACCEPTED
    }

    private fun partition(
        tail: Long,
        listener: ConversationSpeechCaptureListener,
        continuing: Boolean,
    ): ConversationSpeechAdmission {
        while (tail - origin >= LAST_CUT) {
            val joined = listener.supportsJoinedRecognition
            val overBound = if (joined) tail - origin > MAX_SPEECH
                else tail - base > SpeechSegment.MAX_SAMPLE_COUNT - POST_ROLL
            // Do not add a second early Whisper cut to a turn that still fits the original 20 s path.
            if (!overBound && (!continuing || joined && base > speechStart && tail - speechStart <= MAX_SPEECH)) break
            val quiet = confirmedCut(tail)
            if (quiet < 0 && !overBound) break
            val end = if (quiet >= 0) quiet else origin + LAST_CUT
            val cut = if (quiet >= 0) ConversationSpeechCut.QUIET else ConversationSpeechCut.FORCED
            val admission = listener.offerPart(base, segment(end), cut)
            if (admission != ConversationSpeechAdmission.ACCEPTED) return admission
            discardBefore(end)
            scan = end
            runStart = -1L
        }
        return ConversationSpeechAdmission.ACCEPTED
    }

    private fun invalidatePending(listener: ConversationSpeechCaptureListener) {
        if (pendingSegment == null) return
        pendingSegment = null
        listener.invalidatePendingSegment()
    }

    private fun offerPendingSegment(quiet: Long, listener: ConversationSpeechCaptureListener) {
        val requiredQuiet = if (base <= speechStart) SINGLE_PENDING_QUIET else SUFFIX_PENDING_QUIET
        if (quiet < requiredQuiet || quiet < POST_ROLL) return

        // The retained start is already the start of the single segment or suffix. Never
        // trim or move it here: a positive frame can still extend the turn or create a cut.
        val end = quietStart + POST_ROLL
        if (end - base > SpeechSegment.MAX_SAMPLE_COUNT || !listener.canRecognizePendingSegment()) return
        offerPendingSegment(segment(end), listener)
    }

    private fun offerPendingSegment(pending: SpeechSegment, listener: ConversationSpeechCaptureListener) {
        pendingAttempted = true
        if (listener.offerPendingSegment(base, pending)) pendingSegment = pending
    }

    /** Scan each sample once, only as far as a complete resumed interval can be confirmed now. */
    private fun confirmedCut(tail: Long): Long {
        var best = -1L
        var longest = 0L
        while (scan <= tail - RESUMED && (scan <= origin + LAST_CUT || runStart >= 0)) {
            val position = scan++
            if (abs(pcm[(position - base).toInt()].toInt()) < QUIET) {
                if (runStart < 0) runStart = position
            } else if (runStart >= 0) {
                val length = position - runStart
                val midpoint = runStart + length / 2
                if (length >= MIN_PAUSE && length > longest &&
                    midpoint - origin in FIRST_CUT.toLong()..LAST_CUT.toLong() &&
                    hasPeak(maxOf(origin, runStart - RESUMED), runStart) &&
                    hasPeak(position, position + RESUMED)) {
                    best = midpoint
                    longest = length
                }
                runStart = -1L
            }
        }
        return best
    }

    private fun hasPeak(start: Long, end: Long): Boolean {
        for (i in (start - base).toInt() until (end - base).toInt()) {
            if (abs(pcm[i].toInt()) >= PEAK) return true
        }
        return false
    }

    private fun normalizeShortSpeech(samples: ShortArray, end: Long) {
        for (i in (speechStart - base).toInt() until (end - base).toInt()) {
            samples[i] = (samples[i] / 32_768f * 32_767).toInt().toShort()
        }
    }

    private fun finish(
        end: Long,
        listener: ConversationSpeechCaptureListener,
        short: Boolean = false,
    ): ConversationSpeechAdmission {
        val admission = partition(end, listener, continuing = false)
        if (admission != ConversationSpeechAdmission.ACCEPTED) return admission
        terminal = true
        val timing = speechEndTime(end)
        val start = base
        val contextEnd = minOf(base + size, end + POST_ROLL)
        // Intermediate scores on the decision frame can extend a short recording
        // even without a new positive frame. The pending start has not moved.
        if (short && end != quietStart + shortDecision - silenceSamples) invalidatePending(listener)
        val pending = pendingSegment
        pendingSegment = null
        if (contextEnd - start > SpeechSegment.MAX_SAMPLE_COUNT) {
            // One joined Whisper request; the storage seam is not a committed part.
            val seam = origin + LAST_CUT
            val first = segment(seam)
            discardBefore(seam)
            listener.onTerminal(start, first, segment(contextEnd, timing))
        } else {
            if (pending == null && short && start <= speechStart) normalizeShortSpeech(pcm, end)
            val last = when {
                pending == null -> segment(contextEnd, timing)
                timing == null -> pending
                else -> pending.withSpeechEndTime(timing.first, timing.second)
            }
            listener.onTerminal(start, last)
        }
        return ConversationSpeechAdmission.ACCEPTED
    }

    private fun finishIncomplete(
        listener: ConversationSpeechCaptureListener,
        failure: ConversationFailure,
        input: ShortArray? = null,
        index: Int = 0,
        readEnd: Int = 0,
    ) {
        terminal = true
        invalidatePending(listener)
        val start = base
        val total = size + (readEnd - index)
        // Copy the first half before compacting: the unread tail of the 2,048-sample
        // microphone read may not fit until that storage is reclaimed.
        val first = if (total > SpeechSegment.MAX_SAMPLE_COUNT) {
            val seam = start + total / 2
            segment(seam).also { discardBefore(seam) }
        } else null
        if (input != null) input.copyInto(pcm, size, index, readEnd)
        val last = segment(start + total)
        if (first == null) listener.onTerminal(start, last, failure = failure)
        else listener.onTerminal(start, first, last, failure)
    }

    private fun segment(end: Long, timing: Pair<Long, Boolean>? = null) = SpeechSegment.fromPcm(
        pcm,
        speechEndNanos = timing?.first,
        speechEndMeasured = timing?.second == true,
        sampleCount = (end - base).toInt(),
    )

    private fun discardBefore(start: Long) {
        if (start == base) return
        val n = (start - base).toInt()
        pcm.copyInto(pcm, 0, n, size)
        size -= n
        base = start
    }

    override fun close() {
        if (closed) return
        closed = true
        pendingSegment = null
        pcm.fill(0)
        window.fill(0f)
        release()
    }

    private companion object {
        const val FRAME = SherpaSpeechSegmenter.FRAME_SAMPLES
        const val WINDOW = FRAME + 64
        const val RATE = SpeechSegment.SAMPLE_RATE_HZ
        const val PRE_ROLL = RATE * SherpaSpeechSegmenter.PRE_ROLL_MILLISECONDS / 1_000
        const val POST_ROLL = RATE * SherpaSpeechSegmenter.POST_ROLL_MILLISECONDS / 1_000
        const val EXTENDED_SPEECH = 6 * RATE
        const val EXTENDED_SILENCE = 1_600 * RATE / 1_000
        // Bound speculative work on long user-selected pauses to the last 288 ms.
        const val SHORT_PENDING_LEAD = 9 * FRAME
        const val SINGLE_PENDING_QUIET = 1_216 * RATE / 1_000
        const val SUFFIX_PENDING_QUIET = 400 * RATE / 1_000
        const val MAX_SPEECH = 20 * RATE
        const val FIRST_CUT = EXTENDED_SPEECH
        const val LAST_CUT = 10 * RATE
        const val MIN_PAUSE = 96 * RATE / 1_000
        const val RESUMED = 400 * RATE / 1_000
        const val QUIET = 100
        const val PEAK = 400
    }
}
