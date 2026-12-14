package io.github.ngoroth.offlinetranslator.core

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Correlates queue and delegate observations without influencing admission. */
class ListeningTranslationTiming(
    private val observer: ListeningStreamObserver,
    private val id: Long,
    private val required: Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ListeningTranslationTiming>

    fun record(event: String) {
        observer.observe(event, mapOf("workId" to id, "required" to required, "atNs" to System.nanoTime()))
    }
}
