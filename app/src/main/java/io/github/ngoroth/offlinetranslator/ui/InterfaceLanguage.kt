package io.github.ngoroth.offlinetranslator.ui

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.LanguageId
import java.util.Locale

/** The platform application locales are the only persisted interface-language preference. */
object InterfaceLanguage {
    private val packs = InterfaceLanguagePacks(LanguageCatalog.entries.map { it.id })
    val choices get() = packs.choices

    fun current(context: Context): LanguageId = current(manager(context).applicationLocales)

    fun ensureDefault(context: Context): LanguageId {
        val manager = manager(context)
        val locales = manager.applicationLocales
        if (!locales.isEmpty) return current(locales)
        manager.applicationLocales = LocaleList.forLanguageTags(localeTag(LanguageCatalog.ENGLISH))
        return LanguageCatalog.ENGLISH
    }

    fun apply(context: Context, language: LanguageId) {
        val requested = LocaleList.forLanguageTags(localeTag(language))
        val manager = manager(context)
        if (manager.applicationLocales != requested) manager.applicationLocales = requested
    }

    fun localeTag(language: LanguageId): String = packs.localeTag(language)

    internal fun matches(language: LanguageId, locale: Locale) = packs.resolve(locale) == language

    private fun manager(context: Context): LocaleManager =
        requireNotNull(context.getSystemService(LocaleManager::class.java))

    private fun current(locales: LocaleList): LanguageId = packs.current(locales.size()) { locales[it] }
}

internal class InterfaceLanguagePacks(private val languages: List<LanguageId>) {
    val choices: List<Pair<LanguageId, String>> = languages.map { language ->
        val locale = Locale.forLanguageTag(localeTag(language))
        val name = when (language.value) {
            "kmr" -> "Kurdî (Kurmancî)"
            "ckb" -> "کوردی (سۆرانی)"
            else -> locale.getDisplayName(locale)
        }
        language to name
    }

    fun localeTag(language: LanguageId): String {
        require(language in languages) { "Unsupported interface language: $language" }
        return when (language.value) {
            "zh" -> "zh-Hans"
            "no" -> "nb"
            "kmr" -> "ku-Latn"
            else -> language.value
        }
    }

    fun resolve(locale: Locale): LanguageId? {
        val code = when (locale.language) {
            "in" -> "id"
            "iw" -> "he"
            "nb" -> "no"
            "ku" -> if (locale.script.isEmpty() || locale.script == "Latn") "kmr" else return null
            "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) return null else "zh"
            else -> locale.language
        }
        return languages.firstOrNull { it.value == code }
    }

    inline fun current(size: Int, localeAt: (Int) -> Locale): LanguageId {
        for (index in 0 until size) resolve(localeAt(index))?.let { return it }
        return LanguageCatalog.ENGLISH
    }
}
