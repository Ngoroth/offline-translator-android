package io.github.ngoroth.offlinetranslator.core

interface SpeechRecognitionEngine : AutoCloseable {
    /** Performs local recognition only. Implementations must not fetch models here. */
    suspend fun recognize(pair: LanguagePair, segment: SpeechSegment): String

    val incrementalDrafts: Boolean get() = false
    suspend fun recognizeListeningDraft(pair: LanguagePair, snapshot: ListeningDraftSnapshot): String =
        recognize(pair, snapshot.segment)

    override fun close()
    suspend fun closeAndJoin() { close() }
}
