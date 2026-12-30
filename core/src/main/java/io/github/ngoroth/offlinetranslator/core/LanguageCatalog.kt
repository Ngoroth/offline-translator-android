package io.github.ngoroth.offlinetranslator.core

data class LanguageMetadata(val id: LanguageId, val englishName: String, val warmUpText: String)

object LanguageCatalog {
    val RUSSIAN = LanguageId("ru")
    val ENGLISH = LanguageId("en")
    val GERMAN = LanguageId("de")
    val FRENCH = LanguageId("fr")
    val SPANISH = LanguageId("es")
    val ITALIAN = LanguageId("it")
    val PORTUGUESE = LanguageId("pt")
    val VIETNAMESE = LanguageId("vi")
    val INDONESIAN = LanguageId("id")
    val CHINESE = LanguageId("zh")
    val KOREAN = LanguageId("ko")
    val POLISH = LanguageId("pl")
    val THAI = LanguageId("th")
    val TURKISH = LanguageId("tr")
    val HINDI = LanguageId("hi")
    val JAPANESE = LanguageId("ja")
    val DUTCH = LanguageId("nl")
    val entries = listOf(
        LanguageMetadata(ENGLISH, "English", "Good afternoon."),
        LanguageMetadata(VIETNAMESE, "Vietnamese", "Chào buổi chiều."),
        LanguageMetadata(SPANISH, "Spanish", "Buenas tardes."),
        LanguageMetadata(INDONESIAN, "Indonesian", "Selamat siang."),
        LanguageMetadata(ITALIAN, "Italian", "Buon pomeriggio."),
        LanguageMetadata(CHINESE, "Chinese (Simplified Mandarin)", "下午好。"),
        LanguageMetadata(KOREAN, "Korean", "안녕하세요."),
        LanguageMetadata(GERMAN, "German", "Guten Tag."),
        LanguageMetadata(POLISH, "Polish", "Dzień dobry."),
        LanguageMetadata(PORTUGUESE, "Portuguese", "Boa tarde."),
        LanguageMetadata(RUSSIAN, "Russian", "Добрый день."),
        LanguageMetadata(THAI, "Thai", "สวัสดี"),
        LanguageMetadata(TURKISH, "Turkish", "İyi günler."),
        LanguageMetadata(FRENCH, "French", "Bonjour."),
        LanguageMetadata(HINDI, "Hindi", "नमस्ते।"),
        LanguageMetadata(JAPANESE, "Japanese", "こんにちは。"),
        LanguageMetadata(DUTCH, "Dutch", "Goedendag."),
    )
    private val byId = entries.associateBy { it.id }
    fun find(id: LanguageId): LanguageMetadata? = byId[id]
}
