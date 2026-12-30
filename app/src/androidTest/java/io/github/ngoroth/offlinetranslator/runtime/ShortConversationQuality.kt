package io.github.ngoroth.offlinetranslator.runtime

import java.security.MessageDigest

/** Baseline for the private SAPI fixture only. Never trade a lost command for another improvement. */
internal object ShortConversationQuality {
    private const val MANIFEST_SHA256 = "ec4444bfdc81ba30f32ab9c8ee9d0d9e14c1f28da70b8312cc445d1461a7c5f3"
    private val empty = setOf("David-2-02", "David-2-08", "Zira-2-07", "Zira-2-08")
    private val direction = setOf("David-02", "Zira2-11")

    fun verifyManifest(lines: List<String>) {
        val canonical = lines.sorted().joinToString("\n", postfix = "\n")
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray())
            .joinToString("") { "%02x".format(it) }
        check(lines.size == 144 && digest == MANIFEST_SHA256) {
            "Unrecognized short Conversation fixture ($digest); verify prompts, voices and PCM hashes"
        }
    }

    fun compare(expected: String, actual: String): String {
        fun normalized(text: String) = text.lowercase().filter(Char::isLetterOrDigit)
        if (normalized(expected) == normalized(actual)) return "exact"
        // Only allow whole-prompt alternatives. A substring or a different number is not equivalent.
        val numeric = when (expected) {
            "The train leaves at six." -> "the train leaves at 6"
            "Room two hundred and three." -> "room 203"
            "Номер двести три." -> "номер 203"
            "One.", "Один." -> "1"
            "Two.", "Два." -> "2"
            else -> null
        }
        return if (actual.trim().trimEnd('.', '!', '?', '…').lowercase() == numeric) "equivalent" else "different"
    }

    fun verify(results: Map<String, String>) {
        val counts = results.values.groupingBy { it }.eachCount()
        val regressions = results.filter { (id, status) ->
            when (status) {
                "exact", "equivalent" -> false
                "empty" -> id !in empty
                "direction" -> id !in direction
                "different" -> id !in empty && id !in direction
                else -> true
            }
        }
        check(results.size == 144 && (counts["exact"] ?: 0) >= 129 && regressions.isEmpty()) {
            "Short Conversation: $counts; expected 144 results, >=129 exact, no new failures: $regressions"
        }
    }
}
