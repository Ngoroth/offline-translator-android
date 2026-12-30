package io.github.ngoroth.offlinetranslator.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.ConfigurationProblem
import io.github.ngoroth.offlinetranslator.core.LanguageId

@Composable
fun languageName(id: LanguageId): String {
    val resource = languageNameResource(id) ?: return id.value
    return stringResource(resource)
}

internal fun languageNameResource(id: LanguageId): Int? = when (id.value) {
    "en" -> R.string.language_name_en
    "vi" -> R.string.language_name_vi
    "es" -> R.string.language_name_es
    "id" -> R.string.language_name_id
    "it" -> R.string.language_name_it
    "zh" -> R.string.language_name_zh
    "ko" -> R.string.language_name_ko
    "de" -> R.string.language_name_de
    "pl" -> R.string.language_name_pl
    "pt" -> R.string.language_name_pt
    "ru" -> R.string.language_name_ru
    "th" -> R.string.language_name_th
    "tr" -> R.string.language_name_tr
    "fr" -> R.string.language_name_fr
    "hi" -> R.string.language_name_hi
    "ja" -> R.string.language_name_ja
    "nl" -> R.string.language_name_nl
    "af" -> R.string.language_name_af
    "am" -> R.string.language_name_am
    "ar" -> R.string.language_name_ar
    "as" -> R.string.language_name_as
    "az" -> R.string.language_name_az
    "ba" -> R.string.language_name_ba
    "be" -> R.string.language_name_be
    "bg" -> R.string.language_name_bg
    "bn" -> R.string.language_name_bn
    "ckb" -> R.string.language_name_ckb
    "cs" -> R.string.language_name_cs
    "da" -> R.string.language_name_da
    "el" -> R.string.language_name_el
    "et" -> R.string.language_name_et
    "fa" -> R.string.language_name_fa
    "fi" -> R.string.language_name_fi
    "gu" -> R.string.language_name_gu
    "he" -> R.string.language_name_he
    "hr" -> R.string.language_name_hr
    "hu" -> R.string.language_name_hu
    "hy" -> R.string.language_name_hy
    "is" -> R.string.language_name_is
    "ka" -> R.string.language_name_ka
    "kk" -> R.string.language_name_kk
    "km" -> R.string.language_name_km
    "kmr" -> R.string.language_name_kmr
    "kn" -> R.string.language_name_kn
    "ky" -> R.string.language_name_ky
    "lo" -> R.string.language_name_lo
    "lt" -> R.string.language_name_lt
    "lv" -> R.string.language_name_lv
    "mk" -> R.string.language_name_mk
    "ml" -> R.string.language_name_ml
    "mn" -> R.string.language_name_mn
    "mr" -> R.string.language_name_mr
    "ms" -> R.string.language_name_ms
    "my" -> R.string.language_name_my
    "no" -> R.string.language_name_no
    "or" -> R.string.language_name_or
    "pa" -> R.string.language_name_pa
    "ro" -> R.string.language_name_ro
    "si" -> R.string.language_name_si
    "sk" -> R.string.language_name_sk
    "sl" -> R.string.language_name_sl
    "sq" -> R.string.language_name_sq
    "sr" -> R.string.language_name_sr
    "sv" -> R.string.language_name_sv
    "ta" -> R.string.language_name_ta
    "te" -> R.string.language_name_te
    "tg" -> R.string.language_name_tg
    "tk" -> R.string.language_name_tk
    "tt" -> R.string.language_name_tt
    "uk" -> R.string.language_name_uk
    "ur" -> R.string.language_name_ur
    "uz" -> R.string.language_name_uz
    else -> null
}

@Composable
fun configurationProblemMessage(problem: ConfigurationProblem): String = stringResource(when (problem) {
    ConfigurationProblem.UNKNOWN_LANGUAGE -> R.string.configuration_unknown_language
    ConfigurationProblem.UNKNOWN_ENGINE -> R.string.configuration_unknown_engine
    ConfigurationProblem.UNSUPPORTED_PAIR -> R.string.configuration_unsupported_pair
    ConfigurationProblem.UNKNOWN_MODEL -> R.string.configuration_unknown_model
    ConfigurationProblem.INCOMPATIBLE_MODEL -> R.string.configuration_incompatible_model
    ConfigurationProblem.UNSUPPORTED_VOICE -> R.string.configuration_unsupported_voice
    ConfigurationProblem.INVALID_SILENCE -> R.string.configuration_silence
    ConfigurationProblem.INVALID_SPEED -> R.string.configuration_speed
})
