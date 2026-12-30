package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.ListeningStreamObserver
import io.github.ngoroth.offlinetranslator.core.SpeechCaptureEngine
import io.github.ngoroth.offlinetranslator.sherpa.WhisperConversationRecognitionEngine
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore

/** Historical Whisper qualification only. Validate before acquiring a runtime owner. */
internal class RollingListeningCaptureRequest(
    private val direction: LanguagePair,
    private val modelId: String,
    override val observer: ListeningStreamObserver?,
    create: (SpeechModelStore, ListeningSelection) -> SpeechCaptureEngine,
) : ListeningCaptureRequest(create) {
    override fun captureModel(pair: LanguagePair): String {
        require(direction == pair && modelId == WhisperConversationRecognitionEngine.MODEL_ID) {
            "Rolling capture must use the selected Whisper model and Listening direction"
        }
        return modelId
    }
}
