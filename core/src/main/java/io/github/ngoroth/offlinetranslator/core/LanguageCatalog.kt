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
        LanguageMetadata(LanguageId("af"), "Afrikaans", "Goeiemiddag."),
        LanguageMetadata(LanguageId("am"), "Amharic", "እንደምን ዋሉ።"),
        LanguageMetadata(LanguageId("ar"), "Arabic", "مرحبًا."),
        LanguageMetadata(LanguageId("as"), "Assamese", "নমস্কাৰ।"),
        LanguageMetadata(LanguageId("az"), "Azerbaijani", "Salam."),
        LanguageMetadata(LanguageId("ba"), "Bashkir", "Һаумыһығыҙ."),
        LanguageMetadata(LanguageId("be"), "Belarusian", "Добры дзень."),
        LanguageMetadata(LanguageId("bg"), "Bulgarian", "Добър ден."),
        LanguageMetadata(LanguageId("bn"), "Bengali", "শুভ অপরাহ্ণ।"),
        LanguageMetadata(LanguageId("ckb"), "Central Kurdish", "سڵاو."),
        LanguageMetadata(LanguageId("cs"), "Czech", "Dobrý den."),
        LanguageMetadata(LanguageId("da"), "Danish", "Goddag."),
        LanguageMetadata(LanguageId("el"), "Greek", "Καλησπέρα."),
        LanguageMetadata(LanguageId("et"), "Estonian", "Tere päevast."),
        LanguageMetadata(LanguageId("fa"), "Persian", "سلام."),
        LanguageMetadata(LanguageId("fi"), "Finnish", "Hyvää päivää."),
        LanguageMetadata(LanguageId("gu"), "Gujarati", "નમસ્તે."),
        LanguageMetadata(LanguageId("he"), "Hebrew", "שלום."),
        LanguageMetadata(LanguageId("hr"), "Croatian", "Dobar dan."),
        LanguageMetadata(LanguageId("hu"), "Hungarian", "Jó napot."),
        LanguageMetadata(LanguageId("hy"), "Armenian", "Բարի օր։"),
        LanguageMetadata(LanguageId("is"), "Icelandic", "Góðan daginn."),
        LanguageMetadata(LanguageId("ka"), "Georgian", "გამარჯობა."),
        LanguageMetadata(LanguageId("kk"), "Kazakh", "Сәлеметсіз бе."),
        LanguageMetadata(LanguageId("km"), "Khmer", "សួស្តី។"),
        LanguageMetadata(LanguageId("kmr"), "Kurdish", "Silav."),
        LanguageMetadata(LanguageId("kn"), "Kannada", "ನಮಸ್ಕಾರ."),
        LanguageMetadata(LanguageId("ky"), "Kyrgyz", "Саламатсызбы."),
        LanguageMetadata(LanguageId("lo"), "Lao", "ສະບາຍດີ."),
        LanguageMetadata(LanguageId("lt"), "Lithuanian", "Laba diena."),
        LanguageMetadata(LanguageId("lv"), "Latvian", "Labdien."),
        LanguageMetadata(LanguageId("mk"), "Macedonian", "Добар ден."),
        LanguageMetadata(LanguageId("ml"), "Malayalam", "നമസ്കാരം."),
        LanguageMetadata(LanguageId("mn"), "Mongolian", "Сайн байна уу."),
        LanguageMetadata(LanguageId("mr"), "Marathi", "नमस्कार."),
        LanguageMetadata(LanguageId("ms"), "Malay", "Selamat petang."),
        LanguageMetadata(LanguageId("my"), "Burmese", "မင်္ဂလာပါ။"),
        LanguageMetadata(LanguageId("no"), "Norwegian", "God dag."),
        LanguageMetadata(LanguageId("or"), "Odia", "ନମସ୍କାର।"),
        LanguageMetadata(LanguageId("pa"), "Punjabi", "ਸਤ ਸ੍ਰੀ ਅਕਾਲ।"),
        LanguageMetadata(LanguageId("ro"), "Romanian", "Bună ziua."),
        LanguageMetadata(LanguageId("si"), "Sinhala", "ආයුබෝවන්."),
        LanguageMetadata(LanguageId("sk"), "Slovak", "Dobrý deň."),
        LanguageMetadata(LanguageId("sl"), "Slovenian", "Dober dan."),
        LanguageMetadata(LanguageId("sq"), "Albanian", "Mirëdita."),
        LanguageMetadata(LanguageId("sr"), "Serbian", "Добар дан."),
        LanguageMetadata(LanguageId("sv"), "Swedish", "God dag."),
        LanguageMetadata(LanguageId("ta"), "Tamil", "வணக்கம்."),
        LanguageMetadata(LanguageId("te"), "Telugu", "నమస్కారం."),
        LanguageMetadata(LanguageId("tg"), "Tajik", "Салом."),
        LanguageMetadata(LanguageId("tk"), "Turkmen", "Salam."),
        LanguageMetadata(LanguageId("tt"), "Tatar", "Исәнмесез."),
        LanguageMetadata(LanguageId("uk"), "Ukrainian", "Добрий день."),
        LanguageMetadata(LanguageId("ur"), "Urdu", "السلام علیکم۔"),
        LanguageMetadata(LanguageId("uz"), "Uzbek", "Assalomu alaykum."),
    )
    private val byId = entries.associateBy { it.id }
    fun find(id: LanguageId): LanguageMetadata? = byId[id]
}
