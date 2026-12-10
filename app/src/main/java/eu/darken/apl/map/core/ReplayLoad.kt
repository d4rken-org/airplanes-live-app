package eu.darken.apl.map.core

/**
 * How far a replay session's hours have loaded, for the whole session and not per aircraft: an hour can
 * hold no known aircraft before its first page arrived. Hours are UTC hour starts, epoch ms. Only
 * `[from, until)` can be loaded, time outside it counts as loaded and empty.
 */
data class ReplayLoad(
    val from: Long,
    val until: Long,
    val hours: Map<Long, HourState> = emptyMap(),
    /** Of the hours [hours] leaves out. */
    val otherwise: HourState = HourState.UNKNOWN,
    /** Loaded hours whose reload failed: they stay drawn as they were and are asked for again with the failed ones. */
    val refreshFailed: Set<Long> = emptySet(),
) {

    enum class HourState { UNKNOWN, LOADING, LOADED, FAILED }

    // Ascending starts of the hours in the window that are not loaded
    private val notLoadedHours: LongArray = run {
        if (until <= from) return@run LongArray(0)
        val starts = mutableListOf<Long>()
        var hour = hourOf(from)
        while (hour < until) {
            if ((hours[hour] ?: otherwise) != HourState.LOADED) starts.add(hour)
            hour += HOUR_MS
        }
        starts.toLongArray()
    }

    /** Of the hour starting at [hour]. */
    fun state(hour: Long): HourState = when {
        hour + HOUR_MS <= from || hour >= until -> HourState.LOADED
        else -> hours[hour] ?: otherwise
    }

    fun isLoaded(time: Long): Boolean = time < from || time >= until || state(hourOf(time)) == HourState.LOADED

    /** The first instant in `[a, b)` that is not loaded, null when all of it is. */
    fun firstNotLoaded(a: Long, b: Long): Long? {
        val lo = maxOf(a, from)
        val hi = minOf(b, until)
        if (hi <= lo) return null
        val index = firstEndingAfter(lo)
        val hour = notLoadedHours.getOrNull(index) ?: return null
        return maxOf(hour, lo).takeIf { it < hi }
    }

    /** What of `[a, b)` is not loaded, as ascending start to end pairs, neighbours joined. */
    fun notLoaded(a: Long, b: Long): List<Pair<Long, Long>> {
        val lo = maxOf(a, from)
        val hi = minOf(b, until)
        if (hi <= lo) return emptyList()
        val spans = mutableListOf<Pair<Long, Long>>()
        var index = firstEndingAfter(lo)
        while (index < notLoadedHours.size && notLoadedHours[index] < hi) {
            val start = maxOf(notLoadedHours[index], lo)
            val end = minOf(notLoadedHours[index] + HOUR_MS, hi)
            val last = spans.lastOrNull()
            if (last != null && last.second == start) spans[spans.lastIndex] = last.first to end else spans.add(start to end)
            index++
        }
        return spans
    }

    fun with(hour: Long, state: HourState): ReplayLoad = copy(hours = hours + (hourOf(hour) to state))

    /** Index of the first not loaded hour that ends after [time]. */
    private fun firstEndingAfter(time: Long): Int {
        var low = 0
        var high = notLoadedHours.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (notLoadedHours[mid] + HOUR_MS <= time) low = mid + 1 else high = mid
        }
        return low
    }

    companion object {
        const val HOUR_MS = 3_600_000L

        /** Nothing left to load anywhere. */
        val COMPLETE = ReplayLoad(0, 0)

        fun loaded(from: Long, until: Long) = ReplayLoad(from, until, otherwise = HourState.LOADED)

        fun hourOf(time: Long): Long = Math.floorDiv(time, HOUR_MS) * HOUR_MS
    }
}
