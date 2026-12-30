package io.github.ngoroth.offlinetranslator.conversation

import androidx.test.platform.app.InstrumentationRegistry
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.tinyasr.ConversationSpeechSegmenter
import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsrVad

/** Single-turn fixture: use the microphone endpoint and reject cuts instead of silently losing parts. */
internal class ConversationReplay private constructor() : ConversationSpeechCaptureListener, AutoCloseable {
    private lateinit var segmenter: ConversationSpeechSegmenter
    private var emit: ((SpeechSegment) -> Unit)? = null
    var acceptedSampleCount = 0L
        private set
    var currentSegmentStartSample = -1
        private set
    var currentNativeSegmentEndSample = -1
        private set

    fun accept(samples: ShortArray, offset: Int, count: Int, onSegment: (SpeechSegment) -> Unit) {
        acceptedSampleCount += count
        emit = onSegment
        try { segmenter.accept(samples, count, this, offset) } finally { emit = null }
    }

    override fun onSegment(segment: SpeechSegment) = error("Expected a terminal turn")
    override fun onFailure(reason: SpeechCaptureFailure) = error(reason.name)
    override fun offerPart(startSample: Long, segment: SpeechSegment, cut: ConversationSpeechCut): ConversationSpeechAdmission =
        error("Unexpected cut: $cut")

    override fun onTerminal(startSample: Long, first: SpeechSegment, second: SpeechSegment?, failure: ConversationFailure?) {
        check(second == null && failure == null)
        currentSegmentStartSample = startSample.toInt()
        checkNotNull(emit)(first)
    }

    override fun close() = segmenter.close()

    companion object {
        suspend fun create(silenceMs: Int, speechEndTime: (Long) -> Pair<Long, Boolean>? = { null }): ConversationReplay {
            val replay = ConversationReplay()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            replay.segmenter = TinyAsrVad.createConversation(context, silenceMs) { end ->
                replay.currentNativeSegmentEndSample = end.toInt()
                speechEndTime(end)
            }
            return replay
        }
    }
}
