package io.github.ngoroth.offlinetranslator.modelsmoke

import io.github.ngoroth.offlinetranslator.testkit.BoundedSynthesisCallback

internal class EvaluationSynthesis : (FloatArray) -> Int {
    private val bounded = BoundedSynthesisCallback()
    val sampleCount get() = bounded.sampleCount
    private var overflow = false
    private var sawCallbackOutput = false

    // A concrete boxed callback is required by JNI. Never throw from this method.
    override fun invoke(samples: FloatArray): Int {
        if (samples.isNotEmpty()) sawCallbackOutput = true
        if (samples.size > MAX_SAMPLES - sampleCount) overflow = true
        return bounded(samples)
    }

    fun verify(returned: Int?, cause: Exception? = null) {
        val reason = when {
            overflow || (returned != null && returned > MAX_SAMPLES) -> "sampleCapOverflow"
            returned == null && sawCallbackOutput -> "callFailedAfterCallbackOutput"
            returned == null -> "callFailedBeforeOutput"
            returned == 0 -> "emptyReturn"
            !bounded.valid || sampleCount == 0 || sampleCount != returned -> "invalidStream"
            else -> return
        }
        throw EvaluationSynthesisFailure(reason, cause)
    }

    private companion object { const val MAX_SAMPLES = 15 * 22050 }
}

internal class EvaluationSynthesisFailure(val reason: String, cause: Exception? = null) : IllegalStateException(reason, cause)
