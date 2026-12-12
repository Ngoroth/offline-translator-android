package io.github.ngoroth.offlinetranslator.listening

/** A cue's meaning and ink are judged separately; a sampling hole always breaks credit. */
internal class ListeningObservationTimeline {
    data class Observation(val upperNs: Long, val run: Long, val holeAfterNs: Long?) {
        fun canCarryCreditFrom(prior: Observation, continuouslyVisible: Boolean = true): Boolean =
            continuouslyVisible && run == prior.run && upperNs >= prior.upperNs
    }

    private var previous: Observation? = null

    fun observe(upperNs: Long): Observation {
        val prior = previous
        require(prior == null || upperNs >= prior.upperNs)
        val hole = prior?.upperNs?.takeIf { upperNs - it > 250_000_000L }
        return Observation(upperNs, (prior?.run ?: 0L) + if (hole != null) 1 else 0, hole).also { previous = it }
    }
}
