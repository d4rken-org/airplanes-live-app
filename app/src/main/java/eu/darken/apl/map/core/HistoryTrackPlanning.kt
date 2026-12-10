package eu.darken.apl.map.core

/** How a by-aircraft replay is cut into track requests. Times are epoch ms. */
object HistoryTrackPlanning {

    const val MAX_AIRCRAFT = 100
    const val HOUR_MS = 3_600_000L
    const val MAX_RANGE_MS = 7 * 24 * HOUR_MS

    /** Whole UTC hours, `[from, until)`. */
    data class HourRange(val from: Long, val until: Long)

    /** Lowercase, without duplicates, ascending: `["3C6444", "3c6444"]` is `["3c6444"]`. */
    fun wireIds(hexes: Collection<String>): List<String> = hexes.map { it.lowercase() }.distinct().sorted()

    /** [wireIds] in batches of at most [MAX_AIRCRAFT]. */
    fun batches(hexes: Collection<String>): List<List<String>> = wireIds(hexes).chunked(MAX_AIRCRAFT)

    /**
     * The whole UTC hours covering `[from, until)`, in ranges of at most [MAX_RANGE_MS]. A 7-day window starting
     * at 10:30 covers 169 hours, from 10:00 seven days back to 11:00 today, and needs two.
     */
    fun ranges(from: Long, until: Long): List<HourRange> {
        if (until <= from) return emptyList()
        val start = ReplayLoad.hourOf(from)
        val end = ReplayLoad.hourOf(until - 1) + HOUR_MS
        return (start until end step MAX_RANGE_MS).map { HourRange(it, minOf(it + MAX_RANGE_MS, end)) }
    }
}
