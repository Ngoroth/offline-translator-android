package io.github.ngoroth.offlinetranslator.core

sealed class PreparationFailure(message: String, cause: Throwable? = null) : TranslationFailure(message, cause) {
    class SpeechStorage : PreparationFailure("Insufficient storage for speech models")
    class Recognition(val language: LanguageId, cause: Throwable) :
        PreparationFailure("Cannot install selected speech recognition package", cause)

    class WifiRequired(cause: Throwable? = null) :
        PreparationFailure("A validated Wi-Fi connection is required", cause)

    class PreparationTimedOut(cause: Throwable? = null) :
        PreparationFailure("Model preparation timed out", cause)

    class ProviderFailure(cause: Throwable) :
        PreparationFailure("The translation model could not be prepared", cause)
}
