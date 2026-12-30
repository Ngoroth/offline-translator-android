package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore

/** Capture wrappers cannot change which component owns ASR. */
internal abstract class ListeningCaptureRequest(
    val create: (SpeechModelStore, ListeningSelection) -> SpeechCaptureEngine,
) {
    class Segmented(create: (SpeechModelStore, ListeningSelection) -> SpeechCaptureEngine) : ListeningCaptureRequest(create)

    open val observer: ListeningStreamObserver? = null
    open fun captureModel(pair: LanguagePair): String? = null
}

internal class ListeningSelection(
    settings: AppSettings, request: ListeningCaptureRequest, supportsOverlap: (String) -> Boolean,
) {
    val pair = requireNotNull(settings.listeningLanguagePair)
    val engineId = settings.translationEngineId
    val vadModelId = settings.vadModelId
    val vadMinSilenceMs = settings.vadMinSilenceMs
    val modelId = request.captureModel(pair)
    val rolling = modelId != null
    val observer = request.observer
    val preview = !rolling
    val overlap = !rolling && supportsOverlap(engineId)
}
