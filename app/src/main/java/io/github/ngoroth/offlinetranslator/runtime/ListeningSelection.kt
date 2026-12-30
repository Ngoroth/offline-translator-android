package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore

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
    // Only explicit rolling Whisper qualification requests supply a legacy model ID.
    val modelId = (request as? ListeningCaptureRequest.Rolling)?.modelId
    val rolling = request is ListeningCaptureRequest.Rolling
    val observer = (request as? ListeningCaptureRequest.Rolling)?.observer
    val preview = !rolling
    val overlap = !rolling && supportsOverlap(engineId)

    init {
        if (request is ListeningCaptureRequest.Rolling) {
            require(request.pair == pair &&
                request.modelId == io.github.ngoroth.offlinetranslator.sherpa.WhisperConversationRecognitionEngine.MODEL_ID) {
                "Rolling capture must use the selected Whisper model and Listening direction"
            }
        }
    }
}
