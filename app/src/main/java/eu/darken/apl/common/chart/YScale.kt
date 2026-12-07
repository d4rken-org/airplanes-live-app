package eu.darken.apl.common.chart

import kotlin.math.ceil
import kotlin.math.max

/** A y-range from 0 split into at most three round steps, e.g. a peak of 37 gives 0, 20, 40. */
data class YScale(val step: Double, val max: Double) {
    companion object {
        fun of(maxValue: Double): YScale {
            val top = max(maxValue, 1.0)
            var magnitude = 1.0
            while (true) {
                for (factor in STEP_FACTORS) {
                    val step = factor * magnitude
                    val intervals = ceil(top / step)
                    if (intervals <= MAX_INTERVALS) return YScale(step = step, max = intervals * step)
                }
                magnitude *= 10
            }
        }

        private val STEP_FACTORS = doubleArrayOf(1.0, 2.0, 5.0)
        private const val MAX_INTERVALS = 3
    }
}
