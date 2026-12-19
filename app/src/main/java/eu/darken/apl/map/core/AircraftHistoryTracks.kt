package eu.darken.apl.map.core

import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.TrailPoint

/** The shape of an aircraft's history track, and the cap on how many points of it are kept. */
class AircraftHistoryTracks(
    private val maxPoints: Int = MAX_POINTS,
) {

    /** Where a point comes from. Of points sharing a time the earliest kind here is kept, see [Segment.bounded]. */
    enum class Provenance {
        OBSERVED,

        /** Where the aircraft crossed a watch circle's edge, computed from the points around it. */
        SYNTHETIC,

        /** A neighbour outside the requested range or hour, it only shapes the edges that cross the bound. */
        HALO,
    }

    /**
     * [synthetic] where the point is a computed circle crossing, whatever hour owns it: a crossing just past the hour
     * is a [Provenance.HALO] and still no observed position.
     */
    data class HistoryPoint(
        val point: TrailPoint,
        val provenance: Provenance,
        val synthetic: Boolean = provenance == Provenance.SYNTHETIC,
    ) {
        val observedAt: Long get() = point.observedAt
    }

    /** Inclusive, epoch ms. */
    data class Bounds(val start: Long, val end: Long)

    /**
     * Points nothing joins to those of another segment. Only [bounds] of it count, null for an aircraft's
     * own history, where only the track's range does and a sighting shows around its time.
     */
    data class Segment(val points: List<HistoryPoint>, val bounds: Bounds?) {
        companion object {
            fun observed(points: List<TrailPoint>) = Segment(points.map { HistoryPoint(it, Provenance.OBSERVED) }, bounds = null)

            /** Ascending; without [bounds], from its first to its last point that is not a [Provenance.HALO]. */
            fun bounded(points: List<HistoryPoint>, bounds: Bounds? = null): Segment {
                val sorted = points.sortedWith(ASCENDING)
                val inner = sorted.filter { it.provenance != Provenance.HALO }.ifEmpty { sorted }
                val derived = bounds ?: if (inner.isEmpty()) {
                    Bounds(Long.MAX_VALUE, Long.MIN_VALUE)
                } else {
                    Bounds(inner.first().observedAt, inner.last().observedAt)
                }
                return Segment(sorted, derived)
            }

            private val ASCENDING = compareBy<HistoryPoint> { it.observedAt }.thenBy { it.provenance.ordinal }
        }
    }

    /**
     * An aircraft's track over `[from, until)`, epoch ms. [segments] ascending, keeping the newest points within the
     * cap where the assembler applies one ([omittedUntil] notes where the dropped ones end), with the neighbours just
     * outside the range.
     */
    data class Track(
        val maxGapMs: Long,
        val from: Long,
        val until: Long,
        val segments: List<Segment>,
        /** Points before this were dropped to stay within the cap, null when none were. */
        val omittedUntil: Long? = null,
        val runs: List<HistoryRunSpan> = emptyList(),
        val hours: List<HistoryHourStatus> = emptyList(),
        val registration: String? = null,
        val aircraftType: String? = null,
        val category: String? = null,
        /** Null when no loaded hour named a known kind. */
        val kind: AircraftKind? = null,
    ) {
        /** A single segment of observed [points]. */
        constructor(
            points: List<TrailPoint>,
            maxGapMs: Long,
            from: Long,
            until: Long,
            omittedUntil: Long? = null,
            runs: List<HistoryRunSpan> = emptyList(),
            hours: List<HistoryHourStatus> = emptyList(),
            registration: String? = null,
            aircraftType: String? = null,
            category: String? = null,
            kind: AircraftKind? = null,
        ) : this(maxGapMs, from, until, listOf(Segment.observed(points)), omittedUntil, runs, hours, registration, aircraftType, category, kind)

        /** Of every segment, in order. */
        val points: List<TrailPoint> get() = segments.flatMap { segment -> segment.points.map { it.point } }
    }

    /**
     * The newest points of ascending [segments] within the cap, and where the dropped ones end, null when
     * none were. A segment the cap cuts keeps its bounds.
     */
    fun cap(segments: List<Segment>): Pair<List<Segment>, Long?> {
        if (segments.sumOf { it.points.size } <= maxPoints) return segments to null
        val kept = ArrayDeque<Segment>()
        var left = maxPoints
        for (segment in segments.asReversed()) {
            if (left <= 0) break
            val points = segment.points.takeLast(left)
            left -= points.size
            if (points.isNotEmpty()) kept.addFirst(segment.copy(points = points))
        }
        return kept.toList() to kept.firstOrNull()?.points?.first()?.observedAt
    }

    companion object {
        const val MAX_POINTS = 20_000
    }
}
