package io.github.ngoroth.offlinetranslator.core

enum class SpeechModelRole { VAD, ASR, TTS }

val VAD_MIN_SILENCE_MS_RANGE = 300..1500
val TTS_SPEED_PERCENT_RANGE = 75..125

data class TextRuntimeConfig(val pair: LanguagePair, val engineId: String)

object RecommendedConversationVoices {
    fun modelId(language: LanguageId): String? = when (language) {
        LanguageCatalog.RUSSIAN -> "tts-ru-piper-irina-medium"
        LanguageCatalog.ENGLISH -> "tts-en-piper-lessac-medium"
        else -> null
    }
}


class ConversationSessionConfig(
    languages: List<LanguageId>,
    val engineId: String,
    val speechRecognitionBackend: SpeechRecognitionBackend,
    val vadModelId: String,
    val vadMinSilenceMs: Int,
    val ttsSpeedPercent: Int,
    val speechOutputBackend: SpeechOutputBackend,
    val speechRecognitionService: String? = null,
) {
    val languages: List<LanguageId> = languages.toList()
    val ttsModelIds: Map<LanguageId, String> by lazy {
        if (speechOutputBackend == SpeechOutputBackend.PIPER) {
            this.languages.associateWith { language ->
                RecommendedConversationVoices.modelId(language)
                    ?: throw InvalidConfigurationException(ConfigurationProblem.UNSUPPORTED_VOICE)
            }
        } else emptyMap()
    }
    init {
        require(this.languages.size == 2 && this.languages.distinct().size == 2)
        require(vadMinSilenceMs in VAD_MIN_SILENCE_MS_RANGE && ttsSpeedPercent in TTS_SPEED_PERCENT_RANGE)
    }
    val pairs: Set<LanguagePair> = setOf(LanguagePair(this.languages[0], this.languages[1]), LanguagePair(this.languages[1], this.languages[0]))
    fun pairFor(source: LanguageId): LanguagePair = pairs.singleOrNull { it.source == source }
        ?: throw UnsupportedSpeechLanguageException()
}
