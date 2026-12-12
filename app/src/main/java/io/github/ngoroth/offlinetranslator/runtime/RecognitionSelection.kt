package io.github.ngoroth.offlinetranslator.runtime

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.ConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.core.ConversationSessionConfig
import io.github.ngoroth.offlinetranslator.core.SpeechRecognitionBackend
import io.github.ngoroth.offlinetranslator.sherpa.WhisperConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.speech.AndroidConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore

/** The installed ASR resource, its recognizer and the Listening capabilities qualified with it. */
internal enum class RecognitionSelection(
    val modelId: String?,
    val segmentedListeningPreview: Boolean = false,
    val segmentedListeningOverlap: Boolean = false,
) {
    SYSTEM_OFFLINE(null),
    WHISPER_SMALL(WhisperConversationRecognitionEngine.MODEL_ID,
        segmentedListeningPreview = true, segmentedListeningOverlap = true);

    fun createEngine(
        context: Context, store: SpeechModelStore, config: ConversationSessionConfig,
        listening: Boolean = false, overlapListeningStages: Boolean = false,
    ): ConversationRecognitionEngine = when (this) {
        SYSTEM_OFFLINE -> AndroidConversationRecognitionEngine(context, config)
        WHISPER_SMALL -> WhisperConversationRecognitionEngine(store, config, listening, overlapListeningStages,
            modelId = requireNotNull(modelId))
    }

    companion object {
        fun forBackend(backend: SpeechRecognitionBackend): RecognitionSelection = when (backend) {
            SpeechRecognitionBackend.SYSTEM_OFFLINE -> SYSTEM_OFFLINE
            SpeechRecognitionBackend.WHISPER -> WHISPER_SMALL
        }
    }
}
