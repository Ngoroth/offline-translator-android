package io.github.ngoroth.offlinetranslator.ui

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.LanguageId
import java.util.Locale

/** The platform application locales are the only persisted interface-language preference. */
object InterfaceLanguage {
    private val packs = InterfaceLanguagePacks(
        listOf(
            LanguageCatalog.ENGLISH, LanguageCatalog.VIETNAMESE, LanguageCatalog.SPANISH,
            LanguageCatalog.INDONESIAN, LanguageCatalog.ITALIAN, LanguageCatalog.CHINESE,
            LanguageCatalog.KOREAN, LanguageCatalog.GERMAN, LanguageCatalog.POLISH,
            LanguageCatalog.PORTUGUESE, LanguageCatalog.RUSSIAN, LanguageCatalog.THAI,
            LanguageCatalog.TURKISH, LanguageCatalog.FRENCH, LanguageCatalog.HINDI,
            LanguageCatalog.JAPANESE, LanguageCatalog.DUTCH,
        ),
    )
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

    private fun manager(context: Context): LocaleManager =
        requireNotNull(context.getSystemService(LocaleManager::class.java))

    private fun current(locales: LocaleList): LanguageId = packs.current(locales.size()) { locales[it] }
}

internal class InterfaceLanguagePacks(private val languages: List<LanguageId>) {
    val choices: List<Pair<LanguageId, String>> = languages.map { language ->
        val locale = Locale.forLanguageTag(localeTag(language))
        language to locale.getDisplayName(locale)
    }

    fun localeTag(language: LanguageId): String {
        require(language in languages) { "Unsupported interface language: $language" }
        return if (language == LanguageCatalog.CHINESE) "zh-Hans" else language.value
    }

    inline fun current(size: Int, localeAt: (Int) -> Locale): LanguageId {
        for (index in 0 until size) {
            val locale = localeAt(index)
            val code = if (locale.language == "in") "id" else locale.language
            val language = languages.firstOrNull { it.value == code } ?: continue
            if (language == LanguageCatalog.CHINESE &&
                (locale.script == "Hant" || locale.country == "TW" ||
                    locale.country == "HK" || locale.country == "MO")) continue
            return language
        }
        return LanguageCatalog.ENGLISH
    }
}
