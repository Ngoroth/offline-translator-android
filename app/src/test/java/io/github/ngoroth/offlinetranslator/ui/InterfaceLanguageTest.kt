package io.github.ngoroth.offlinetranslator.ui

import io.github.ngoroth.offlinetranslator.R
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.core.LanguageId
import io.github.ngoroth.offlinetranslator.core.LanguagePair
import io.github.ngoroth.offlinetranslator.core.TranslationCapability
import io.github.ngoroth.offlinetranslator.speech.AndroidSpeechLocales
import io.github.ngoroth.offlinetranslator.tencent.TencentTranslationEngine
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class InterfaceLanguageTest {
    private val resources = File("src/main/res")
    private val xml = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder()

    @Test fun orderedPickerMatchesManifestLocalesAndActualPacksWithTranslatedNames() {
        val application = elements(File("src/main/AndroidManifest.xml"), "application").single()
        val config = application.getAttributeNS(ANDROID, "localeConfig")
        assertEquals("@xml/locale_config", config)
        val declared = elements(resources.resolve("${config.removePrefix("@")}.xml"), "locale")
            .map { it.getAttributeNS(ANDROID, "name") }
        val choices = InterfaceLanguage.choices
        assertEquals(LanguageCatalog.entries.map { it.id }, choices.map { it.first })
        val languages = InterfaceLanguagePacks(choices.map { it.first })
        val tags = choices.map { (language, selfName) ->
            val tag = InterfaceLanguage.localeTag(language)
            val locale = Locale.forLanguageTag(tag)
            assertTrue("Missing native name: $tag", selfName.isNotBlank() && selfName != tag)
            assertEquals(language, languages.resolve(locale))
            tag
        }
        assertEquals(tags.distinct(), tags)
        assertEquals(tags, declared)
        assertFalse("cmn-Hans-CN" in declared)
        assertFalse("zh-Hans-CN" in declared)

        val names = LanguageCatalog.entries.map { metadata ->
            assertNotNull(metadata.id.value, languageNameResource(metadata.id))
            "language_name_${metadata.id.value}"
        }.sorted()
        val packs = requireNotNull(resources.listFiles()).filter {
            it.name.startsWith("values") && it.resolve("strings.xml").isFile
        }.map { directory ->
            val strings = languageNames(directory.resolve("strings.xml"))
            assertEquals(directory.name, names, strings.map { it.getAttribute("name") }.sorted())
            assertTrue(directory.name, strings.all { it.textContent.isNotBlank() })
            when (directory.name) {
                "values" -> "en"
                "values-in" -> "id"
                "values-iw" -> "he"
                "values-b+ku+Latn" -> "ku-Latn"
                "values-b+ckb" -> "ckb"
                "values-b+zh+Hans" -> "zh-Hans"
                else -> directory.name.removePrefix("values-")
            }
        }
        assertEquals(tags.sorted(), packs.sorted())
    }

    @Test fun everyLocaleHasAllUiStringsAndMatchingFormatArguments() {
        fun read(file: File): Map<String, String> {
            val items = elements(file, "string")
            val pack = items.associate { it.getAttribute("name") to it.textContent }
            assertEquals("Duplicate key in $file", items.size, pack.size)
            return pack
        }
        val reference = read(resources.resolve("values/strings.xml"))
        val format = Regex("%([0-9]+[$][sd]|%)")
        fun args(value: String) = format.findAll(value).map { it.value }.sorted().toList()
        for (directory in resources.listFiles().orEmpty().filter { it.name.startsWith("values-") }) {
            val file = directory.resolve("strings.xml")
            if (!file.isFile) continue
            val translated = read(file)
            assertEquals(directory.name, reference.keys, translated.keys)
            for ((key, text) in translated) {
                assertTrue("$file: $key", text.isNotBlank() && '\uFFFD' !in text)
                assertEquals("$file: $key", args(reference.getValue(key)), args(text))
            }
        }
    }

    @Test fun incompleteConversationDistinguishesFinishingRecognitionFromStoppedInEveryPack() {
        val messages = listOf("conversation_draining", "conversation_incomplete", "conversation_failure_speech_too_long")
        val english = elements(resources.resolve("values/strings.xml"), "string")
            .associate { it.getAttribute("name") to it.textContent }
        for (directory in requireNotNull(resources.listFiles()).filter { it.name.startsWith("values") }) {
            val file = directory.resolve("strings.xml")
            if (!file.isFile) continue
            val strings = elements(file, "string").associate { it.getAttribute("name") to it.textContent }
            val localized = messages.map { name ->
                val text = strings.getValue(name)
                assertTrue("${directory.name}: $name", text.isNotBlank())
                if (directory.name != "values") assertNotEquals("${directory.name}: $name", english.getValue(name), text)
                text
            }
            assertEquals(directory.name, messages.size, localized.distinct().size)
            assertTrue(directory.name, strings.getValue("conversation_draining")
                .contains(strings.getValue("conversation_stop_short")))
        }
    }

    @Test fun germanRemainsATranslatedTextChoiceWithoutAnInterfacePack() {
        val german = LanguageCatalog.GERMAN
        val packs = InterfaceLanguagePacks(InterfaceLanguage.choices.map { it.first }.filterNot { it == german })
        val choices = packs.choices.map { it.first }
        assertFalse(german in choices)
        assertFalse("de" in choices.map(packs::localeTag))
        assertThrows(IllegalArgumentException::class.java) { packs.localeTag(german) }
        assertEquals(LanguageCatalog.RUSSIAN, packs.current("de-DE", "ru", "en"))
        assertEquals(LanguageCatalog.ENGLISH, packs.current("de"))

        val direction = LanguagePair(LanguageCatalog.ENGLISH, german)
        assertEquals(TranslationCapability.Direct, TencentTranslationEngine.capability(direction))
        assertEquals(R.string.language_name_de, languageNameResource(german))
        val name = languageNames(resources.resolve("values-ru/strings.xml"))
            .single { it.getAttribute("name") == "language_name_de" }
        assertEquals("Немецкий", name.textContent)
        assertTrue(AndroidSpeechLocales.supportsOutput(german))
    }

    @Test fun platformPreferenceUsesFirstCompatiblePackIncludingIndonesianAndSimplifiedChinese() {
        val packs = InterfaceLanguagePacks(InterfaceLanguage.choices.map { it.first })
        assertEquals(LanguageCatalog.ENGLISH, packs.current())
        for (tag in listOf("in", "id-ID")) assertEquals(LanguageCatalog.INDONESIAN, packs.current(tag))
        for (tag in listOf("zh", "zh-CN", "zh-Hans")) assertEquals(LanguageCatalog.CHINESE, packs.current(tag))
        for (tag in listOf("zh-Hant", "zh-TW", "zh-HK", "zh-MO")) {
            assertEquals(tag, LanguageCatalog.FRENCH, packs.current(tag, "fr-FR", "ru"))
        }
    }

    @Test fun systemOutputHasALocaleForEverySupportedLanguage() {
        for (entry in LanguageCatalog.entries) assertTrue(AndroidSpeechLocales.supportsOutput(entry.id))
        assertEquals("zh-Hans-CN", AndroidSpeechLocales.output(LanguageCatalog.CHINESE).toLanguageTag())
        val unknown = LanguageId("zz")
        assertFalse(AndroidSpeechLocales.supportsOutput(unknown))
    }

    private fun InterfaceLanguagePacks.current(vararg tags: String) = current(tags.size) { Locale.forLanguageTag(tags[it]) }

    private fun languageNames(file: File) = elements(file, "string").filter {
        it.getAttribute("name").startsWith("language_name_")
    }

    private fun elements(file: File, tag: String): List<Element> {
        val nodes = xml.parse(file).getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"
    }
}
