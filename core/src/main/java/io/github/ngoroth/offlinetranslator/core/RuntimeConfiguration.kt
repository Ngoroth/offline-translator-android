package io.github.ngoroth.offlinetranslator.core

enum class SpeechModelRole { VAD, ASR }

val VAD_MIN_SILENCE_MS_RANGE = 300..1500
val TTS_SPEED_PERCENT_RANGE = 75..125

data class TextRuntimeConfig(val pair: LanguagePair, val engineId: String)

class ConversationSessionConfig(
    languages: List<LanguageId>,
    val engineId: String,
    val vadModelId: String,
    val vadMinSilenceMs: Int,
    val ttsSpeedPercent: Int,
) {
    val languages: List<LanguageId> = languages.toList()
    init {
        require(this.languages.size == 2 && this.languages.distinct().size == 2)
        require(vadMinSilenceMs in VAD_MIN_SILENCE_MS_RANGE && ttsSpeedPercent in TTS_SPEED_PERCENT_RANGE)
    }
    val pairs: Set<LanguagePair> = setOf(LanguagePair(this.languages[0], this.languages[1]), LanguagePair(this.languages[1], this.languages[0]))
    fun pairFor(source: LanguageId): LanguagePair = pairs.singleOrNull { it.source == source }
        ?: throw UnsupportedSpeechLanguageException()
}
