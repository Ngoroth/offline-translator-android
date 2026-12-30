package io.github.ngoroth.offlinetranslator.speech

import io.github.ngoroth.offlinetranslator.core.LanguageId
import java.util.Locale

/** Platform locale tags are deliberately distinct from the base language IDs. */
internal object AndroidSpeechLocales {
    private val outputTags = mapOf(
        "en" to "en-US", "vi" to "vi-VN", "es" to "es-ES", "id" to "id-ID",
        "it" to "it-IT", "zh" to "zh-Hans-CN", "ko" to "ko-KR", "de" to "de-DE",
        "pl" to "pl-PL", "pt" to "pt-BR", "ru" to "ru-RU", "th" to "th-TH",
        "tr" to "tr-TR", "fr" to "fr-FR", "hi" to "hi-IN", "ja" to "ja-JP",
        "nl" to "nl-NL",
    )

    fun supportsOutput(language: LanguageId): Boolean = language.value in outputTags
    fun output(language: LanguageId): Locale = Locale.forLanguageTag(outputTags.getValue(language.value))
}
