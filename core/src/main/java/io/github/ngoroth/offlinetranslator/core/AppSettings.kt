package io.github.ngoroth.offlinetranslator.core

data class AppSettings(
    val languagePair: LanguagePair = LanguagePair(LanguageCatalog.RUSSIAN, LanguageCatalog.ENGLISH),
    val speechOutputEnabled: Boolean = true,
    val translationEngineId: String = "tencent",
    val translationSetupComplete: Boolean = false,
    val vadModelId: String = "vad-silero-6.2.2",
    val vadMinSilenceMs: Int = 700,
    val ttsSpeedPercent: Int = 100,
    val listeningLanguagePair: LanguagePair? = null,
) {
    fun textConfig(): TextRuntimeConfig = TextRuntimeConfig(languagePair, translationEngineId)
    fun conversationConfig(): ConversationSessionConfig = ConversationSessionConfig(
        languages = listOf(languagePair.source, languagePair.target),
        engineId = translationEngineId,
        vadModelId = vadModelId,
        vadMinSilenceMs = vadMinSilenceMs,
        ttsSpeedPercent = ttsSpeedPercent,
    )
}
