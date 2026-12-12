package io.github.ngoroth.offlinetranslator.sherpa

import io.github.ngoroth.offlinetranslator.core.LanguagePair
import kotlin.math.abs

/** A single block survives refreshes. Only an external endpoint can close it. */
internal class ListeningWindowSequence(private val direction: LanguagePair) {
    data class Block(val start: Long?, val end: Long?, val text: String)

    var settledSample = 0L
        private set
    private var previous: WhisperWindow? = null
    private var beforePrevious: WhisperWindow? = null
    private val context = ArrayDeque<WhisperAlignedSpan>()
    private val offsets = ArrayDeque<Int>()
    private val agreedText = StringBuilder()
    private var start: Long? = null
    private var end: Long? = null
    private var spanCount = 0
    val anchorStart: Long? get() = context.lastOrNull()?.startSample

    fun refresh(window: WhisperWindow): Block? {
        verifyDirection(window)
        val old = previous
        beforePrevious = old
        if (!reconcile(window, old)) {
            previous = window
            return null
        }
        val current = unsettled(window, old) ?: run { previous = window; return null }
        if (old != null) {
            val prior = unsettled(old, window).orEmpty()
            for (i in 0 until minOf(current.size, prior.size)) {
                val next = current[i]
                val before = prior[i]
                if (!matches(before, next) || before.endSample >= old.endSample || next.endSample >= window.endSample) break
                append(next)
            }
        }
        previous = window
        return block().takeIf { spanCount >= 2 && it.text.isNotBlank() }
    }

    fun prepareClose(window: WhisperWindow): Block? {
        verifyDirection(window)
        check(reconcile(window, window))
        val previouslySettled = settledSample
        val compared = if (window === previous) beforePrevious else previous
        val spans = unsettled(window, compared) ?: throw InvalidWhisperWindow(WhisperWindowIssue.OWNERSHIP)
        spans.forEach(::append)
        if (window.unalignedTail.isNotBlank()) {
            if ((window.spans.lastOrNull()?.endSample ?: window.startSample) < previouslySettled) {
                throw InvalidWhisperWindow(WhisperWindowIssue.OWNERSHIP)
            }
            appendText(window.unalignedTail)
            end = null
        }
        return retainedBlock()
    }

    fun commitClose(endSample: Long) {
        agreedText.clear()
        context.clear()
        offsets.clear()
        spanCount = 0
        start = null
        end = null
        previous = null
        beforePrevious = null
        settledSample = endSample
    }

    fun retainedBlock(): Block? = block().takeIf { it.text.isNotBlank() }

    private fun reconcile(window: WhisperWindow, evidence: WhisperWindow?): Boolean {
        for ((position, now) in window.spans.withIndex()) {
            val index = context.indexOfFirst { sameInterval(it, now) }
            if (index < 0) continue
            val prior = context[index]
            // The left edge of a window cannot revise the separator owned by earlier source.
            val separatorLength = if (position == 0) prior.text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0) else 0
            val replacement = if (position == 0) now.text.trimStart() else now.text
            if (prior.text.length - separatorLength == replacement.length &&
                prior.text.startsWith(replacement, separatorLength)) continue
            if (evidence?.spans?.none { matches(it, now) } != false) return false
            val from = offsets[index] + separatorLength
            val to = offsets[index] + prior.text.length
            val size = Character.codePointCount(agreedText, 0, agreedText.length) -
                Character.codePointCount(agreedText, from, to) + replacement.codePointCount(0, replacement.length)
            if (size > 1_024) throw ListeningCapacityExceeded()
            agreedText.replace(from, to, replacement)
            context[index] = prior.copy(text = prior.text.substring(0, separatorLength) + replacement)
            val delta = replacement.length - (to - from)
            for (after in index + 1 until offsets.size) offsets[after] += delta
        }
        return true
    }

    private fun block() = Block(start, end, agreedText.toString().trim())

    private fun append(span: WhisperAlignedSpan) {
        val offset = agreedText.length
        appendText(span.text)
        if (spanCount++ == 0) start = span.startSample
        end = span.endSample
        settledSample = maxOf(settledSample, span.endSample)
        context.addLast(span)
        offsets.addLast(offset)
        while (context.first().endSample <= settledSample - 24_000) {
            context.removeFirst()
            offsets.removeFirst()
        }
    }

    private fun appendText(text: String) {
        if (Character.codePointCount(agreedText, 0, agreedText.length) + text.codePointCount(0, text.length) > 1_024) {
            throw ListeningCapacityExceeded()
        }
        agreedText.append(text)
    }

    private fun verifyDirection(window: WhisperWindow) {
        if (!window.textIsEmpty && window.direction != direction) throw InvalidWhisperWindow(WhisperWindowIssue.DIRECTION)
    }

    private fun unsettled(window: WhisperWindow, compared: WhisperWindow?): List<WhisperAlignedSpan>? {
        val spans = window.spans
        var at = spans.indexOfFirst { it.endSample > settledSample }.let { if (it < 0) spans.size else it }
        val anchor = context.lastOrNull()
        if (anchor != null) {
            // A wholly pre-watermark span after the matched anchor is not part of it.
            val anchorIndex = (0 until at).indexOfFirst { matches(anchor, spans[it], leftEdge = it == 0) }
            if (anchorIndex >= 0 && anchorIndex + 1 < at) return null
        }
        while (at < spans.size && spans[at].startSample < settledSample) {
            val span = spans[at]
            // Only the first span can omit its already-owned left separator.
            if (context.none { matches(it, span, leftEdge = at == 0) }) {
                if (validAnchoredCrossing(window, at, compared)) break
                return null
            }
            at++
        }
        return spans.subList(at, spans.size)
    }

    private fun validAnchoredCrossing(window: WhisperWindow, at: Int, compared: WhisperWindow?): Boolean {
        val anchor = context.lastOrNull() ?: return false
        val predecessor = window.spans.getOrNull(at - 1) ?: return false
        val other = compared ?: return false
        val crossing = window.spans[at]
        if (settledSample - crossing.startSample > SEAM_TOLERANCE ||
            predecessor.endSample > crossing.startSample ||
            !matches(anchor, predecessor, leftEdge = at == 1)) return false
        // Repeated text elsewhere is not a substitute for the unique complete anchor at this seam.
        if (window.spans.indices.count { matches(anchor, window.spans[it], leftEdge = it == 0) } != 1) return false
        val otherAnchor = other.spans.indices.indexOfFirst { matches(anchor, other.spans[it], leftEdge = it == 0) }
        if (otherAnchor < 0 || (otherAnchor + 1 until other.spans.size).any { matches(anchor, other.spans[it]) }) {
            return false
        }
        val otherPredecessor = other.spans[otherAnchor]
        val otherCrossing = other.spans.getOrNull(otherAnchor + 1) ?: return false
        return otherPredecessor.endSample <= otherCrossing.startSample &&
            otherCrossing.endSample < other.endSample && matches(crossing, otherCrossing) &&
            other.spans.count { matches(crossing, it) } == 1
    }

    private fun matches(a: WhisperAlignedSpan, b: WhisperAlignedSpan, leftEdge: Boolean = false) =
        sameInterval(a, b) && (a.text == b.text || leftEdge && a.text.trimStart() == b.text.trimStart())

    private fun sameInterval(a: WhisperAlignedSpan, b: WhisperAlignedSpan) =
        a.startSample < b.endSample && b.startSample < a.endSample &&
            abs(a.startSample - b.startSample) <= SEAM_TOLERANCE && abs(a.endSample - b.endSample) <= SEAM_TOLERANCE

    private companion object {
        const val SEAM_TOLERANCE = 3_200
    }
}

internal class ListeningCapacityExceeded : RuntimeException()
