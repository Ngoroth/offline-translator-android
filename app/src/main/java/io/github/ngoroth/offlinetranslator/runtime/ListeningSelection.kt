package io.github.ngoroth.offlinetranslator.runtime

import io.github.ngoroth.offlinetranslator.core.*
import io.github.ngoroth.offlinetranslator.speechmodels.SpeechModelStore

internal class ListeningCaptureRequest(
    val create: (SpeechModelStore, ListeningSelection) -> SpeechCaptureEngine,
)

internal class ListeningSelection(
    settings: AppSettings, supportsOverlap: (String) -> Boolean,
) {
    val pair = requireNotNull(settings.listeningLanguagePair)
    val engineId = settings.translationEngineId
    val vadMinSilenceMs = settings.vadMinSilenceMs
    val overlap = supportsOverlap(engineId)
}
