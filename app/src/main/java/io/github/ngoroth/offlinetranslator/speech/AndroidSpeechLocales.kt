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
        "af" to "af-ZA", "am" to "am-ET", "ar" to "ar-EG", "as" to "as-IN",
        "az" to "az-AZ", "ba" to "ba-RU", "be" to "be-BY", "bg" to "bg-BG",
        "bn" to "bn-BD", "ckb" to "ckb-IQ", "cs" to "cs-CZ", "da" to "da-DK",
        "el" to "el-GR", "et" to "et-EE", "fa" to "fa-IR", "fi" to "fi-FI",
        "gu" to "gu-IN", "he" to "he-IL", "hr" to "hr-HR", "hu" to "hu-HU",
        "hy" to "hy-AM", "is" to "is-IS", "ka" to "ka-GE", "kk" to "kk-KZ",
        "km" to "km-KH", "kmr" to "ku-Latn-TR", "kn" to "kn-IN", "ky" to "ky-KG",
        "lo" to "lo-LA", "lt" to "lt-LT", "lv" to "lv-LV", "mk" to "mk-MK",
        "ml" to "ml-IN", "mn" to "mn-MN", "mr" to "mr-IN", "ms" to "ms-MY",
        "my" to "my-MM", "no" to "nb-NO", "or" to "or-IN", "pa" to "pa-IN",
        "ro" to "ro-RO", "si" to "si-LK", "sk" to "sk-SK", "sl" to "sl-SI",
        "sq" to "sq-AL", "sr" to "sr-RS", "sv" to "sv-SE", "ta" to "ta-IN",
        "te" to "te-IN", "tg" to "tg-TJ", "tk" to "tk-TM", "tt" to "tt-RU",
        "uk" to "uk-UA", "ur" to "ur-PK", "uz" to "uz-UZ",
    )

    fun supportsOutput(language: LanguageId): Boolean = language.value in outputTags
    fun output(language: LanguageId): Locale = Locale.forLanguageTag(outputTags.getValue(language.value))
}
