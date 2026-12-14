package io.github.ngoroth.offlinetranslator.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.util.BitSet
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

private const val TRANSLATION_QUOTA = 512
private const val MIN_SUBDIVISION_LENGTH = 128
private const val MAX_SUBDIVISIONS = 2

internal suspend fun translateConversationText(
    engine: TranslationEngine,
    pair: LanguagePair,
    text: String,
    checkCurrent: () -> Unit,
    onRecoveryFailed: () -> Unit,
): String {
    val context = coroutineContext
    fun checkOwner() {
        context.ensureActive()
        checkCurrent()
    }

    var recoveredLimit: TranslationFailure? = null
    fun checkRecoveredLease() {
        val limit = recoveredLimit ?: return
        val lease = engine.preparation.value
        if (lease.phase != TranslationPreparationPhase.READY) {
            onRecoveryFailed()
            throw (lease.lastFailure ?: limit)
        }
    }
    suspend fun recover(limit: TranslationFailure) {
        checkOwner()
        val state = engine.preparation.value
        if (state.phase == TranslationPreparationPhase.MISSING) throw limit
        state.lastFailure?.let { if (!it.isRangeLimit()) throw it }
        val ready = try {
            engine.prepareLocal() == ModelAvailability.READY
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            checkOwner()
            onRecoveryFailed()
            throw (failure as? TranslationFailure ?: limit)
        }
        checkOwner()
        if (!ready || engine.preparation.value.phase != TranslationPreparationPhase.READY) {
            onRecoveryFailed()
            throw limit
        }
        recoveredLimit = limit
    }

    val separator = when (pair.target.value) {
        "zh", "ja", "th" -> ""
        else -> " "
    }
    // Keep the provider string on the usual single-request path. Grow only on a second result.
    var target: CharSequence = ""
    suspend fun translateRange(start: Int, end: Int, depth: Int) {
        checkOwner()
        checkRecoveredLease()
        val result = try {
            engine.translate(pair, text.substring(start, end))
        } catch (failure: Exception) {
            checkOwner()
            if (failure !is TranslationFailure || !failure.isRangeLimit() ||
                depth == MAX_SUBDIVISIONS || end - start <= MIN_SUBDIVISION_LENGTH
            ) {
                throw failure
            }
            val split = text.subdivision(start, end) ?: throw failure
            recover(failure)
            translateRange(start, split, depth + 1)
            translateRange(split, end, depth + 1)
            return
        }
        checkOwner()
        // These are result contract failures, not provider requests to subdivide the input.
        if (result.length > TranslationEngine.MAX_INPUT_CHARACTERS) throw TranslationFailure.OutputLimit()
        result.validateEncoding()
        val piece = result.trim()
        require(piece.isNotEmpty())
        if (target.isEmpty()) {
            target = piece
        } else {
            if (target.length.toLong() + separator.length + piece.length > ConversationPipeline.MAX_TRANSCRIPT_CHARACTERS) {
                throw TranslationFailure.OutputLimit()
            }
            val combined = target as? StringBuilder ?: StringBuilder(target)
            target = combined.append(separator).append(piece)
        }
    }

    checkOwner()
    for (range in text.requestRanges(TRANSLATION_QUOTA, speech = false)) {
        translateRange(range.first, range.last + 1, depth = 0)
    }
    checkRecoveredLease()
    return target.toString()
}

private fun TranslationFailure.isRangeLimit() = this is TranslationFailure.InputLimit ||
    this is TranslationFailure.TokenLimit || this is TranslationFailure.OutputLimit

/** A split after whitespace owns that whitespace on the left. Ties go to the earlier scalar boundary. */
private fun String.subdivision(start: Int, end: Int): Int? {
    var first = start
    var last = end - 1
    while (this[first].isWhitespace()) first++
    while (this[last].isWhitespace()) last--
    var best: Int? = null
    var distance = Int.MAX_VALUE
    var whitespace = false
    for (cut in first + 1..last) {
        if (this[cut].isLowSurrogate()) continue
        val offset = abs(2 * (cut - start) - (end - start))
        val atSpace = offset * 2 <= end - start && this[cut - 1].isWhitespace()
        if ((atSpace && !whitespace) || (atSpace == whitespace && offset < distance)) {
            best = cut
            distance = offset
            whitespace = atSpace
        }
    }
    return best
}

internal fun conversationSpeechRanges(text: String, quota: Int): Sequence<IntRange> =
    text.requestRanges(quota, speech = true)

private fun String.requestRanges(quota: Int, speech: Boolean): Sequence<IntRange> = sequence {
    require(quota > 0 && isNotBlank())
    val viable = viableStarts(quota)
    require(!speech || viable[0]) { "Speech text cannot fit the selected voice quota" }
    var start = 0
    while (start < length) {
        val end = if (length - start <= quota) length else preferredEnd(start, start + quota, viable)
        // Unlike speech, MT accepts punctuation. A run of spaces too long to attach to either
        // neighbor is consumed here, never dispatched as a blank request.
        if (viable[start] || (start until end).any { !this@requestRanges[it].isWhitespace() }) yield(start until end)
        start = end
    }
}

/**
 * One bit per UTF-16 position, not a list of requests. A suffix can be spoken iff the nearest
 * feasible cut *after its first letter or digit* still fits. This reserves enough text on both
 * sides of long punctuation runs and detects an impossible final request before any playback.
 */
private fun String.viableStarts(quota: Int): BitSet {
    val viable = BitSet(length + 1)
    viable.set(length)
    var next = length
    var cut = -1
    var start = length
    while (start > 0) {
        val scalar = codePointBefore(start)
        start -= scalar.scalarWidth()
        if (Character.isLetterOrDigit(scalar)) cut = next
        if (cut >= 0 && cut - start <= quota) {
            viable.set(start)
            next = start
        }
    }
    return viable
}

private fun String.preferredEnd(start: Int, limit: Int, viable: BitSet): Int {
    val exact = viable[start]
    var content = !exact
    var best = start
    var priority = -1
    var boundary = 0
    var end = start
    while (end < limit) {
        val scalar = codePointAt(end)
        end += Character.charCount(scalar)
        if (end > limit) break
        if (Character.isLetterOrDigit(scalar)) content = true
        val last = this[end - 1]
        boundary = when {
            last in ".,:" && end >= 2 && this[end - 2].isDigit() && this[end].isDigit() -> 0
            last in ".!?。！？｡؟۔।॥…" -> 3
            last in ",:;，：；、،؛—–" -> 2
            last.isWhitespace() -> maxOf(boundary, 1)
            last in "\"'”’»)]}」』】）" -> boundary
            else -> 0
        }
        if (content && boundary >= priority && (!exact || viable[end])) {
            best = end
            priority = boundary
        }
    }
    return best
}

private fun String.validateEncoding() {
    var index = 0
    while (index < length) index += codePointAt(index).scalarWidth()
}

private fun Int.scalarWidth(): Int {
    if (this in 0xD800..0xDFFF) throw TranslationFailure.InvalidEncoding()
    return Character.charCount(this)
}
