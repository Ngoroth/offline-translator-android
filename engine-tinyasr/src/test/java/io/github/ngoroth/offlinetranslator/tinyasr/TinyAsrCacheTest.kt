package io.github.ngoroth.offlinetranslator.tinyasr

import io.github.ngoroth.offlinetranslator.core.PreparationFailure
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyAsrCacheTest {
    @Test fun reserveOnlyAppliesToMissingModelBytes() {
        val missing = 38_257_705L + 2_204_103L
        val threshold = missing + 32L * 1024 * 1024
        val failure = runCatching { TinyAsrCache.checkSpace(threshold - 1, missing) }.exceptionOrNull()
        assertTrue(failure is PreparationFailure.SpeechStorage)
        TinyAsrCache.checkSpace(threshold, missing)
        TinyAsrCache.checkSpace(0L, 0L)
    }
}
