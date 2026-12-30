package io.github.ngoroth.offlinetranslator.listening

import org.json.JSONObject

/** Only for the pinned English → Russian Listening lecture, not the Conversation briefing. */
internal object ListeningLectureQuality {
    // Section numbers follow test-data/corpus/listening-latency/en.txt.
    // Keep direction, quantity/time and prohibition attached to their action or object.
    private val facts = linkedMapOf(
        "1D" to "поверните налево у син(?:ей|ой) двери",
        "1Q" to "соберите (?:17|семнадцать) (?:отпечатанных|печатных) карт",
        "1N" to "не используйте лифт",
        "2D" to "(?:поднимитесь|идите) наверх из заднего двор(?:а|ика)",
        "2Q" to "группа уходит в 0?8[:.]45",
        "2N" to "западные ворота (?:не открыты|закрыты)",
        "3D" to "оставайтесь на правой стороне",
        "3Q" to "лимит составляет (?:26|двадцать шесть) человек на мост[еу]",
        "3N" to "не собирайтесь в середине",
        "4D" to "идите на восток (?:вдоль канала|по каналу)",
        "4Q" to "(?:соберите|пока не увидите каменные часы на стене мастерской и не соберете) (?:14|четырнадцать) ключей",
        "4N" to "не (?:раздавайте|раздайте) запасной ключ",
        "5D" to "поверните направо у зеленого киоска",
        "5Q" to "(?:указателя|мастерской) номер (?:32|тридцать два)",
        "5N" to "не входи(?:те|ть) в зону погрузки",
        "6D" to "(?:идите|пройдите) на юг вдоль забора",
        "6Q" to "(?:на расстояние|на) (?:240|двести сорок) метров",
        "6N" to "короткий путь через траву (?:сегодня )?(?:закрыт|не открыт)",
        "7D" to "спуститесь в нижний зал",
        "7Q" to "(?:демонстрация начинается|начинается демонстрация) в (?:0?1|13)[:.]15",
        "7N" to "не (?:стоит брать места на передней лавке|зарезервируйте переднюю скамейку|бронируйте переднюю скамейку)",
        "8D" to "(?:воспользуйтесь северным входом|используйте северный вход)",
        "8Q" to "(?:оставьте|держите) (?:11|одиннадцать) бутылок",
        "8N" to "не (?:пополняйте|наполняйте повторно|заполняйте снова) стеклянные бутылки",
        "9D" to "(?:пройдите по узкому пути|возьмите узкий путь) (?:слева|влево) от пруда",
        "9Q" to "(?:ищут|ищите) (?:38|тридцать восемь) билетов",
        "9N" to "не (?:учитывайте|считайте) желтые билеты",
        "10D" to "(?:уходите|выйдите|выходите) через восточную дверь",
        "10Q" to "подождите (?:40|сорок) секунд",
        "10N" to "не (?:закрывайте|запирайте) защелк[уи]",
    )

    fun verify(engine: String, events: List<JSONObject>): Set<String> {
        val knownMisses = when (engine) {
            "tencent" -> setOf("5D", "8N", "10D")
            "mozilla" -> setOf("5D", "7D", "10D")
            else -> error("No Listening lecture baseline for $engine")
        }
        // The final screen alone omits the oldest rows. Neither drafts nor context probes count.
        val rows = sortedMapOf<Long, String>()
        var segments = 0
        for (event in events) {
            when (event.getString("event")) {
                "finalSegment" -> segments++
                "renderCommit", "finished" -> {
                    val visible = event.getJSONObject("state").getJSONArray("rows")
                    for (i in 0 until visible.length()) {
                        val row = visible.getJSONObject(i)
                        if (row.getString("status") == "COMPLETE") {
                            rows[row.getLong("id")] = row.getString("translation")
                        }
                    }
                }
            }
        }
        check(segments > 0 && rows.size == segments && rows.values.none { it.isBlank() }) {
            "$engine: expected $segments final translations, found ${rows.size} rows"
        }
        val text = rows.values.joinToString(" ").lowercase().replace('ё', 'е').replace(Regex("\\s+"), " ")
        val negation = Regex("""(?<![\p{L}\p{N}])не $""")
        var end = 0
        val missed = mutableSetOf<String>()
        for ((id, pattern) in facts) {
            val rule = Regex("""(?<![\p{L}\p{N}])(?:$pattern)(?![\p{L}\p{N}])""")
            val match = rule.findAll(text).singleOrNull()
            if (match == null || match.range.first < end || negation.containsMatchIn(text.take(match.range.first))) {
                missed += id
            } else {
                end = match.range.last + 1
            }
        }
        check(facts.size == 30 && (missed - knownMisses).isEmpty()) {
            "$engine: ${facts.size - missed.size}/30 facts; review ${missed - knownMisses}; all missing: $missed"
        }
        return missed
    }
}
