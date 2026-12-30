package io.github.ngoroth.offlinetranslator.core

import kotlinx.coroutines.flow.StateFlow

enum class SpeechPipelinePhase {
    READY,
    LISTENING,
    STOPPING,
    RECOGNIZING,
    TRANSLATING,
    ERROR,
}

enum class SpeechFailureStage {
    MODELS,
    CAPTURE,
    RECOGNITION,
    TRANSLATION,
}

enum class SpeechFailureReason {
    SPEECH_MODELS_MISSING,
    TRANSLATION_MODEL_MISSING,
    PERMISSION_DENIED,
    MICROPHONE_UNAVAILABLE,
    AUDIO_READ_FAILED,
    EMPTY_TRANSCRIPT,
    RESULT_TOO_LARGE,
    RECOGNITION_FAILED,
    TRANSLATION_FAILED,
}

enum class SpeechTranscriptStatus {
    RECOGNIZING,
    TRANSLATING,
    COMPLETE,
    ERROR,
}

data class SpeechPipelineError(
    val stage: SpeechFailureStage,
    val reason: SpeechFailureReason,
)

data class SpeechTranscript(
    val id: Long,
    val direction: LanguagePair,
    val original: String = "",
    val translation: String? = null,
    val status: SpeechTranscriptStatus = SpeechTranscriptStatus.RECOGNIZING,
    val error: SpeechPipelineError? = null,
)

/** The unresolved Listening feed slot; only a non-null translation can earn visibility credit. */
data class ListeningDraft(val translation: String?, val startSample: Long?, val endSampleExclusive: Long?, val leaseEpoch: Long,
    val itemId: Long? = null, val translationPending: Boolean = false, val repeatedPrefix: String? = null)

interface ListeningDraftTranslation {
    /** Read without the lease lock. Every invalidation permanently retires the old epoch. */
    val listeningDraftEpoch: StateFlow<Long>
    /** Check [admit] at delegate entry; [onPrefix] is provisional and belongs only to this call. */
    suspend fun translateListeningDraft(epoch: Long, pair: LanguagePair, text: String,
        onPrefix: ((String) -> Unit)? = null, admit: () -> Boolean): String
}

data class SpeechPipelineState(
    val phase: SpeechPipelinePhase = SpeechPipelinePhase.READY,
    val direction: LanguagePair? = null,
    val sessionActive: Boolean = false,
    val captureActive: Boolean = false,
    val transcripts: List<SpeechTranscript> = emptyList(),
    val error: SpeechPipelineError? = null,
    val queueOverflow: Boolean = false,
    val droppedSegments: Int = 0,
    val queuedSegments: Int = 0,
    val listeningDraft: ListeningDraft? = null,
)

/** Account for in-flight and queued work exactly once on terminal failure. */
internal fun SpeechPipelineState.finished(
    failure: SpeechPipelineError?,
    terminalError: SpeechPipelineError?,
    gaps: List<SpeechTranscript>,
): SpeechPipelineState {
    var lost = gaps.size
    val rows = if (terminalError == null) this.transcripts else this.transcripts.map { row ->
        if (row.status == SpeechTranscriptStatus.RECOGNIZING || row.status == SpeechTranscriptStatus.TRANSLATING) {
            lost++
            row.copy(status = SpeechTranscriptStatus.ERROR, error = terminalError)
        } else row
    }
    return copy(
        phase = if (failure == null) SpeechPipelinePhase.READY else SpeechPipelinePhase.ERROR,
        direction = null,
        sessionActive = false,
        captureActive = false,
        error = failure,
        transcripts = if (gaps.isEmpty()) rows else (rows + gaps).takeLast(SpeechToTextPipeline.MAX_VISIBLE_TRANSCRIPTS),
        droppedSegments = this.droppedSegments + minOf(lost, Int.MAX_VALUE - this.droppedSegments),
        queuedSegments = 0,
        listeningDraft = null,
    )
}
