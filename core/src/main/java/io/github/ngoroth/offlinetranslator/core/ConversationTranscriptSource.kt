package io.github.ngoroth.offlinetranslator.core

/** Accumulates one turn without joining text across a missing part. */
internal class ConversationTranscriptSource {
    private class Piece(val text: String, val gap: Boolean)
    private val pieces = ArrayList<Piece>()
    private var gap = false
    private var undeterminedBlank: String? = null
    var units = 0L
        private set
    var failure: ConversationFailure? = null
        private set
    var direction: LanguagePair? = null
        private set
    var ambiguous = false
        private set

    fun append(result: Result<ConversationRecognitionResult>) {
        val value = result.getOrNull()
        val text = value?.text.orEmpty()
        val error = result.exceptionOrNull()
        if (error is SpeechTooLongException || text.length > ConversationPipeline.MAX_TEXT_CHARACTERS) {
            failure = ConversationFailure.SPEECH_TOO_LONG
            gap = true
            return
        }
        if (value is UndeterminedLanguage) ambiguous = true
        if (text.isBlank()) {
            if (value is UndeterminedLanguage && pieces.isEmpty()) undeterminedBlank = text
            if (failure == null) failure = when {
                value is UndeterminedLanguage -> ConversationFailure.UNDETERMINED_LANGUAGE
                error is UnsupportedSpeechLanguageException -> ConversationFailure.UNSUPPORTED_LANGUAGE
                else -> ConversationFailure.RECOGNITION_FAILED
            }
            gap = true
            return
        }
        if (value is RecognizedUtterance) {
            if (direction == null) direction = value.direction
            else if (direction != value.direction) ambiguous = true
        }
        val next = units + text.length + if (pieces.isEmpty()) 0 else 1
        check(next <= ConversationPipeline.MAX_TRANSCRIPT_CHARACTERS)
        units = next
        pieces.add(Piece(text, gap))
        gap = false
    }

    fun snapshot(): String {
        if (pieces.isEmpty()) return undeterminedBlank.orEmpty()
        if (pieces.size == 1) return pieces.first().text
        val spaced = ambiguous || when (direction?.source?.value) {
            "zh", "ja", "th" -> false
            else -> true
        }
        return buildString(units.toInt()) {
            for ((index, piece) in pieces.withIndex()) {
                if (index > 0) {
                    if (piece.gap) append('\n') else if (spaced) append(' ')
                }
                val text = piece.text
                var from = 0
                var to = text.length
                if (index > 0) while (from < to && text[from].isWhitespace()) from++
                if (index < pieces.lastIndex) while (to > from && text[to - 1].isWhitespace()) to--
                append(text, from, to)
            }
        }
    }
}
