package io.github.ngoroth.offlinetranslator.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTranscriptTextTest {
    private val direction = LanguagePair(LanguageCatalog.ENGLISH, LanguageCatalog.RUSSIAN)
    private val supplementary = "\uD801\uDC00"

    @Test fun speechKeepsDelimitersAndPrefersLastSentenceThenClauseThenWhitespace() {
        assertSpeech(12, "“Go!”  ", "ask, not now")
        assertSpeech(10, "a。b？ ", "c、de fghi")
        assertSpeech(10, "ab， cd； ", "ef ghij")
        assertSpeech(10, "1. ", "More 3.14")
        assertSpeech(6, "a b ", "cd ef")
        assertSpeech(5, "abcd", supplementary + "XYZ")
        assertSpeech(2, supplementary, supplementary)
        assertSpeech(12, "a. b. c. d.")
    }

    @Test fun speechReservesContentAcrossPunctuationAndRejectsAnImpossibleTailBeforeTheFirstCall() {
        // Cutting at the period would strand the next word beyond the platform quota.
        assertSpeech(4, "a.--", "--b")
        assertSpeech(4, "a---", "---b", "---c")
        assertSpeech(4, "abc", "d...")
        for ((quota, text) in listOf(0 to "abc", 1 to "abc$supplementary", 3 to "abcde...", 3 to "a-----b",
            3 to "!!!", 3 to "  ", 3 to "")) {
            assertThrows(IllegalArgumentException::class.java) { conversationSpeechRanges(text, quota).first() }
        }
    }

    @Test fun originalAndSpeechHaveIndependentRequestQuotasAndExactUtf16Coverage() = runTest {
        for (length in listOf(255, 256, 257, 511, 512, 513, 4095, 4096, 4097, 8193)) {
            val text = buildString { repeat(length) { append('a' + it % 23) } }
            val engine = Translation { "answer ${requests.size}" }
            val expected = text.chunked(512)
            assertEquals(expected.indices.joinToString(" ") { "answer ${it + 1}" }, engine.translateText(text))
            assertEquals(expected, engine.requests)
            assertSpeech(256, *text.chunked(256).toTypedArray())
        }
    }

    @Test fun translationKeepsRepeatedPhrasesNumbersAndNegationAndNeverDispatchesBlankRanges() = runTest {
        val first = "Do not lock it! Do not lock it! 17 maps。  "
        val second = "x".repeat(511)
        val last = supplementary + " 17 maps"
        val engine = Translation { "answer" }
        assertEquals("answer answer answer", engine.translateText(first + second + last))
        assertEquals(listOf(first, second, last), engine.requests)

        val spaced = Translation { "part" }
        val source = "yes" + " ".repeat(1500) + "no"
        assertEquals("part part", spaced.translateText(source))
        assertEquals(listOf("yes", "no"), spaced.requests.map { it.trim() })
        assertTrue(spaced.requests.all { it.length <= 512 })
    }

    @Test fun targetLanguageAloneControlsTheSeamIncludingReversedDirection() = runTest {
        val text = "a".repeat(513)
        for (language in listOf(LanguageCatalog.CHINESE, LanguageCatalog.JAPANESE, LanguageCatalog.THAI, LanguageCatalog.KOREAN)) {
            val pair = LanguagePair(LanguageCatalog.ENGLISH, language)
            for (selected in listOf(pair, pair.reverse())) {
                val engine = Translation(selected) { if (requests.size == 1) "  17  " else "\n17!\t" }
                val expected = if (selected.target == LanguageCatalog.ENGLISH || selected.target == LanguageCatalog.KOREAN) {
                    "17 17!"
                } else "1717!"
                assertEquals(expected, engine.translateText(text))
            }
        }
    }

    @Test fun eachProviderLimitRecoversLocallyAndSubdividesOnlyItsFailedRangeLeftFirst() = runTest {
        val first = "a".repeat(511) + "!"
        val left = "b".repeat(255) + " "
        val right = "c".repeat(255) + "."
        val last = "do not repeat"
        val engine = Translation { source ->
            when (source) {
                left + right -> failLimit(TranslationFailure.TokenLimit())
                left -> failLimit(TranslationFailure.InputLimit())
                right -> failLimit(TranslationFailure.OutputLimit())
                else -> "part${requests.size}"
            }
        }
        val result = engine.translateText(first + left + right + last)
        assertEquals("part1 part4 part5 part7 part8 part9", result)
        assertEquals(listOf(first, left + right, left) + left.chunked(128) + right + right.chunked(128) + last,
            engine.requests)
        assertEquals(listOf(2, 3, 6), engine.preparedAfter)
        assertEquals(0, engine.recoveryFailures)
    }

    @Test fun subdivisionPrefersCentralWhitespaceAndOtherwiseTheNearestScalarBoundary() = runTest {
        val near = "a".repeat(149) + " "
        val outside = "x " + "a".repeat(98)
        for ((left, right) in listOf(
            near to "b".repeat(250),
            outside to "b".repeat(100),
            "a".repeat(99) to supplementary + "b".repeat(99),
        )) {
            val engine = Translation { if (requests.size == 1) throw TranslationFailure.TokenLimit() else "word" }
            assertEquals("word word", engine.translateText(left + right))
            assertEquals(listOf(left + right, left, right), engine.requests)
            assertEquals(listOf(1), engine.preparedAfter)
        }
    }

    @Test fun noThirdSubdivisionOrReplayAfterSuccessfulLeftRange() = runTest {
        val left = "a".repeat(199) + " "
        val right = "b".repeat(312)
        val finalLimit = TranslationFailure.OutputLimit()
        val engine = Translation { source ->
            when (source) {
                left + right, right -> throw TranslationFailure.TokenLimit()
                left -> "success"
                else -> throw finalLimit
            }
        }
        assertSame(finalLimit, runCatching { engine.translateText(left + right) }.exceptionOrNull())
        assertEquals(listOf(left + right, left, right, right.take(156)), engine.requests)
        assertEquals(listOf(1, 3), engine.preparedAfter)
    }

    @Test fun shortOrIndivisibleRangesAndNonLimitFailuresAreNotRetried() = runTest {
        for ((text, failure) in listOf(
            "a".repeat(128) to TranslationFailure.TokenLimit(),
            " ".repeat(150) + supplementary to TranslationFailure.InputLimit(),
            "x".repeat(512) to TranslationFailure.InvalidEncoding(),
            "x".repeat(512) to TranslationFailure.ModelMissing(),
            "x".repeat(512) to CancellationException(),
        )) {
            val engine = Translation { throw failure }
            assertSame(failure, runCatching { engine.translateText(text) }.exceptionOrNull())
            assertEquals(listOf(text), engine.requests)
            assertTrue(engine.preparedAfter.isEmpty())
        }
    }

    @Test fun aRangeLimitCannotRecoverAnIndependentlyEvictedOrFailedEngine() = runTest {
        val limit = TranslationFailure.InputLimit()
        val runtime = TranslationFailure.RuntimeLoad()
        for (state in listOf(
            TranslationPreparationState(TranslationPreparationPhase.MISSING),
            TranslationPreparationState(TranslationPreparationPhase.FAILED, lastFailure = runtime),
        )) {
            val engine = Translation {
                preparation.value = state
                throw limit
            }
            assertSame(state.lastFailure ?: limit, runCatching { engine.translateText("a".repeat(512)) }.exceptionOrNull())
            assertTrue(engine.preparedAfter.isEmpty())
        }
    }

    @Test fun unsuccessfulLocalRecoveryPreventsEitherChildAndPreservesTypedFailure() = runTest {
        val limit = TranslationFailure.TokenLimit()
        val runtime = TranslationFailure.RuntimeLoad()
        for (outcome in listOf(ModelAvailability.MISSING, ModelAvailability.READY, null)) {
            val engine = Translation { failLimit(limit) }
            engine.prepareResult = { outcome ?: throw runtime }
            val source = "x".repeat(512)
            assertSame(if (outcome == null) runtime else limit, runCatching { engine.translateText(source) }.exceptionOrNull())
            assertEquals(listOf(source), engine.requests)
            assertEquals(listOf(1), engine.preparedAfter)
            assertEquals(1, engine.recoveryFailures)
        }
    }

    @Test fun revocationWinsOverLateSuccessOrFailedRecovery() = runTest {
        for (outcome in listOf(ModelAvailability.READY, ModelAvailability.MISSING, null)) {
            var current = true
            val engine = Translation {
                if (outcome != null) throw TranslationFailure.TokenLimit()
                current = false
                "stale"
            }
            engine.prepareResult = {
                current = false
                requireNotNull(outcome)
            }
            val failure = runCatching {
                engine.translateText("x".repeat(513)) { if (!current) throw CancellationException() }
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertEquals(listOf("x".repeat(512)), engine.requests)
            assertEquals(0, engine.recoveryFailures)
        }
    }

    @Test fun coroutineCancellationStopsEvenANonSuspendingProviderBetweenRanges() = runTest {
        val engine = Translation {
            currentCoroutineContext().cancel()
            "unusable"
        }
        var published: String? = null
        launch { published = engine.translateText("x".repeat(513)) }.join()
        assertEquals(null, published)
        assertEquals(listOf("x".repeat(512)), engine.requests)
    }

    @Test fun invalidEncodingBlankAndOversizedResultsAreNotProviderLimitRetries() = runTest {
        val badSource = Translation { "unused" }
        assertTrue(runCatching { badSource.translateText("a".repeat(512) + "\uD800") }.exceptionOrNull()
            is TranslationFailure.InvalidEncoding)
        assertTrue(badSource.requests.isEmpty())
        for ((value, expected) in listOf(
            " \n\t" to IllegalArgumentException::class.java,
            "bad\uDC00" to TranslationFailure.InvalidEncoding::class.java,
            "a".repeat(4097) to TranslationFailure.OutputLimit::class.java,
        )) {
            val engine = Translation { value }
            assertEquals(expected, runCatching { engine.translateText("a".repeat(512)) }.exceptionOrNull()?.javaClass)
            assertEquals(1, engine.requests.size)
            assertTrue(engine.preparedAfter.isEmpty())
        }
    }

    @Test fun completeTargetCanCrossTheProviderQuotaButNotTheTranscriptBudgetIncludingSpaces() = runTest {
        for (length in listOf(4095, 4096, 4097)) {
            val first = "t".repeat(length - 2)
            val engine = Translation { if (requests.size == 1) first else "z" }
            assertEquals("$first z", engine.translateText("a".repeat(513)))
        }
        val source = "x".repeat(256 * 512)
        val full = "t".repeat(4096)
        val rest = full.dropLast(1)
        val exact = Translation { if (requests.size == 1) full else rest }
        assertEquals(full + " $rest".repeat(255), exact.translateText(source))
        val overflow = Translation { if (requests.size == 1 || requests.size == 256) full else rest }
        assertTrue(runCatching { overflow.translateText(source) }.exceptionOrNull() is TranslationFailure.OutputLimit)
        assertTrue(overflow.preparedAfter.isEmpty())
    }

    private fun assertSpeech(quota: Int, vararg chunks: String) {
        val text = chunks.joinToString("")
        val ranges = conversationSpeechRanges(text, quota).toList()
        var start = 0
        val expected = chunks.map { part ->
            val end = start + part.length
            (start until end).also { start = end }
        }
        assertEquals(expected, ranges)
        assertEquals(chunks.toList(), ranges.map { text.substring(it) })
    }

    private inner class Translation(
        private val selected: LanguagePair = direction,
        private val respond: suspend Translation.(String) -> String,
    ) : TranslationEngine {
        val requests = mutableListOf<String>()
        val preparedAfter = mutableListOf<Int>()
        var recoveryFailures = 0
        override val preparation = MutableStateFlow(TranslationPreparationState(TranslationPreparationPhase.READY))
        var prepareResult: () -> ModelAvailability = {
            preparation.value = TranslationPreparationState(TranslationPreparationPhase.READY)
            ModelAvailability.READY
        }

        suspend fun translateText(text: String, checkCurrent: () -> Unit = {}) =
            translateConversationText(this, selected, text, checkCurrent) { recoveryFailures++ }

        fun failLimit(limit: TranslationFailure): Nothing {
            preparation.value = TranslationPreparationState(TranslationPreparationPhase.FAILED, lastFailure = limit)
            throw limit
        }

        override suspend fun translate(pair: LanguagePair, text: String): String {
            assertEquals(selected, pair)
            assertEquals(TranslationPreparationPhase.READY, preparation.value.phase)
            requests.add(text)
            return respond(this, text)
        }

        override suspend fun prepareLocal(): ModelAvailability {
            preparedAfter.add(requests.size)
            return prepareResult()
        }

        override suspend fun modelAvailability(): ModelAvailability = error("Unexpected availability check")
        override suspend fun prepare(): ModelAvailability = error("Unexpected network preparation")
        override fun close() = error("The pipeline owns this translation engine")
    }
}
