package io.github.ngoroth.offlinetranslator.runtime

import android.content.Context
import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.tinyasr.TinyAsr
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore

/** The installed ASR resource, its recognizer and the Listening capabilities qualified with it. */
internal enum class RecognitionSelection(
    val segmentedListeningPreview: Boolean = false,
    val segmentedListeningOverlap: Boolean = false,
) {
    SYSTEM_OFFLINE,
    TINY_ASR(segmentedListeningPreview = true, segmentedListeningOverlap = true);

    fun createEngine(
        context: Context, store: SpeechModelStore, pair: LanguagePair, speechRecognitionService: String?,
        listening: Boolean = false, lifetime: TinyAsr.ModelLifetime? = null,
    ): ConversationRecognitionEngine {
        require(this == TINY_ASR && speechRecognitionService == null) { "Stale recognition selection" }
        return TinyAsr.createEngine(context, store, pair, listening, lifetime)
    }

    companion object {
        fun forBackend(backend: SpeechRecognitionBackend): RecognitionSelection = when (backend) {
            SpeechRecognitionBackend.SYSTEM_OFFLINE -> SYSTEM_OFFLINE
            SpeechRecognitionBackend.TINY_ASR -> TINY_ASR
        }
    }
}

/** Capture wrappers cannot change which component owns ASR. */
internal sealed class ListeningCaptureRequest(val create: (SpeechModelStore, ListeningSelection) -> SpeechCaptureEngine) {
    class Segmented(create: (SpeechModelStore, ListeningSelection) -> SpeechCaptureEngine) : ListeningCaptureRequest(create)
    class Rolling(
        val pair: LanguagePair, val modelId: String, val observer: ListeningStreamObserver?,
        create: (SpeechModelStore, ListeningSelection) -> SpeechCaptureEngine,
    ) : ListeningCaptureRequest(create)
}

internal class ListeningSelection(
    settings: AppSettings, request: ListeningCaptureRequest, supportsOverlap: (String) -> Boolean,
) {
    val pair = requireNotNull(settings.listeningLanguagePair)
    val engineId = settings.translationEngineId
    val vadModelId = settings.vadModelId
    val vadMinSilenceMs = settings.vadMinSilenceMs
    val recognition = RecognitionSelection.forBackend(settings.speechRecognitionBackend)
    val speechRecognitionService = settings.speechRecognitionService
    // Only explicit rolling Whisper qualification requests supply a legacy model ID.
    val modelId = (request as? ListeningCaptureRequest.Rolling)?.modelId
    val rolling = request is ListeningCaptureRequest.Rolling
    val observer = (request as? ListeningCaptureRequest.Rolling)?.observer
    val preview = !rolling && recognition.segmentedListeningPreview
    val overlap = !rolling && recognition.segmentedListeningOverlap && supportsOverlap(engineId)

    init {
        if (request is ListeningCaptureRequest.Rolling) {
            require(request.pair == pair && recognition == RecognitionSelection.TINY_ASR &&
                request.modelId == io.github.ngoroth.offlinetranslator.sherpa.WhisperConversationRecognitionEngine.MODEL_ID) {
                "Rolling capture must use the selected Whisper model and Listening direction"
            }
        }
    }
}
