package eu.darken.apl.map.core

import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackHour
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.HistoryTracksResponse

/**
 * What the track pages of one UTC [hour] have proven so far, by aircraft or for an area. Never changed: [fold] a page
 * in for the next value. Aircraft ids are the lowercase wire ids, compared as the server orders them.
 *
 * An hour is complete only through a chain of pages from its start to one that moved past it; a page that doesn't
 * continue the chain proves nothing here.
 */
data class HistoryHourProgress(
    val hour: Long,
    /** Pages sent for another generation are ignored, see [replaced]. */
    val generation: Long = 0,
    val reach: Reach = Reach.None,
    /** False once a page of the chain said the hour is not final. */
    val allFinal: Boolean = true,
    /** Of the newest page that listed the hour, null before one did. */
    val from: Long? = null,
    val until: Long? = null,
    /** The worst any page of the chain reported. */
    val coverage: String? = null,
    /** Listed in the hour, by wire id. */
    val aircraft: Map<String, HistoryTrackAircraft> = emptyMap(),
    /** Of the newest page that listed the hour, null before one did. */
    val maxGapMs: Long? = null,
) {

    /** How far into the hour's aircraft, in ascending id order, the chain has come. */
    sealed interface Reach {
        data object None : Reach

        /** From the hour's start through [aircraftId], inclusive. */
        data class Through(val aircraftId: String) : Reach

        data object All : Reach
    }

    /**
     * The aircraft one page covered in one hour: after [after] (null: from the start) to the end, or through
     * [through] when not [toEnd]. Nothing when [through] equals [after].
     */
    data class Scan(val hour: Long, val after: String?, val through: String?, val toEnd: Boolean)

    val isComplete: Boolean get() = reach == Reach.All

    /** Cacheable, also as known empty. */
    val isFinal: Boolean get() = isComplete && allFinal

    /** Complete, but to be loaded again from the hour's first page later and replaced. */
    val isProvisional: Boolean get() = isComplete && !allFinal

    /** Whether the chain has covered [aircraftId]: listed or known empty, not unknown. */
    fun covers(aircraftId: String): Boolean = when (reach) {
        Reach.None -> false
        is Reach.Through -> aircraftId <= reach.aircraftId
        Reach.All -> true
    }

    /** Of [requested], those covered and not listed. */
    fun knownEmpty(requested: Collection<String>): List<String> =
        requested.map { it.lowercase() }.distinct().filter { covers(it) && it !in aircraft }

    /**
     * With the page that went out with [cursor] (null: from the start of its range) for the generation [sentFor] and
     * came back as [response]. Unchanged when the page is of another generation, doesn't list this hour, or doesn't
     * continue the chain. A page that scanned none of the hour's aircraft keeps [reach].
     */
    fun fold(sentFor: Long, cursor: HistoryTracksCursor?, response: HistoryTracksResponse): HistoryHourProgress {
        if (sentFor != generation || isComplete) return this
        val entry = response.hours.firstOrNull { it.hour == hour } ?: return this
        val scan = scanOf(hour, cursor, response.next)
        val continues = when (reach) {
            Reach.None -> scan.after == null
            is Reach.Through -> scan.after == reach.aircraftId
            Reach.All -> false
        }
        if (!continues) return this
        val reached = when {
            scan.toEnd -> Reach.All
            // Scanned no aircraft, yet what it said about the hour counts for the chain
            scan.through == null || scan.through == scan.after -> reach
            else -> Reach.Through(scan.through)
        }
        return copy(
            reach = reached,
            allFinal = allFinal && entry.isFinal,
            from = entry.from,
            until = entry.until,
            coverage = worse(coverage, entry.coverage),
            aircraft = aircraft + entry.aircraft.associateBy { it.aircraftId.lowercase() },
            maxGapMs = response.maxGapMs,
        )
    }

    /** Starts over with the hour's first page; pages still out for this value are ignored. */
    fun replaced(): HistoryHourProgress = HistoryHourProgress(hour = hour, generation = generation + 1)

    /**
     * Each of [requested] that is covered, as a chunk: listed ones with their entry, the others known empty. Null
     * before any page listed the hour.
     */
    fun chunks(requested: Collection<String>): List<AircraftHourChunk>? {
        val entry = entry() ?: return null
        val wanted = requested.mapTo(HashSet()) { it.lowercase() }
        val gap = maxGapMs ?: ReplaySource.DEFAULT_MAX_GAP_MS
        val listed = aircraft.filterKeys { it in wanted }.values.map { AircraftHourChunk.of(entry, it, gap) }
        val empty = knownEmpty(requested).map { AircraftHourChunk.empty(it, entry, gap) }
        return (listed + empty).sortedBy { it.hex }
    }

    /** The complete hour of an area, null before it is complete. */
    fun areaHour(): AreaHourChunk? {
        if (!isComplete) return null
        val entry = entry() ?: return null
        val gap = maxGapMs ?: ReplaySource.DEFAULT_MAX_GAP_MS
        return AreaHourChunk(
            hour = hour,
            from = entry.from,
            until = entry.until,
            coverage = entry.coverage,
            isFinal = entry.isFinal,
            aircraft = aircraft.values.map { AircraftHourChunk.of(entry, it, gap) }.sortedBy { it.hex },
            maxGapMs = gap,
        )
    }

    /** The hour as the chain reported it, the worst coverage and final only when every page was. */
    private fun entry(): HistoryTrackHour? {
        val from = from ?: return null
        val until = until ?: return null
        val coverage = coverage ?: return null
        return HistoryTrackHour(hour, from, until, coverage, isFinal = isFinal, aircraft = emptyList())
    }

    companion object {
        /**
         * The aircraft a page covered in [hour]: after the incoming [cursor]'s aircraft when it starts in this hour,
         * else from the start; through [next]'s aircraft when the page stopped in this hour, else to the end.
         */
        fun scanOf(hour: Long, cursor: HistoryTracksCursor?, next: HistoryTracksCursor?): Scan {
            val after = cursor?.takeIf { it.hour == hour }?.afterAircraftId
            return if (next != null && next.hour == hour) {
                // A page that stopped before any aircraft of the hour sends its incoming position back
                Scan(hour, after, through = next.afterAircraftId ?: after, toEnd = false)
            } else {
                Scan(hour, after, through = null, toEnd = true)
            }
        }

        private val COVERAGE_ORDER = listOf(
            HistoryHourStatus.COVERAGE_FULL,
            HistoryHourStatus.COVERAGE_PARTIAL,
            HistoryHourStatus.COVERAGE_NONE,
        )

        /** An unknown value counts as the worst. */
        private fun worse(a: String?, b: String): String {
            if (a == null) return b
            val rankA = COVERAGE_ORDER.indexOf(a).takeIf { it >= 0 } ?: COVERAGE_ORDER.size
            val rankB = COVERAGE_ORDER.indexOf(b).takeIf { it >= 0 } ?: COVERAGE_ORDER.size
            return if (rankB > rankA) b else a
        }
    }
}
