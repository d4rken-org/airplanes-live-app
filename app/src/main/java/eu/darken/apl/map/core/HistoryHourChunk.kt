package eu.darken.apl.map.core

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackHour
import eu.darken.apl.server.api.HistoryTrackSegment

/**
 * One aircraft's share of one UTC [hour] as a track page delivered it, epoch ms. It owns the points in
 * `[from, until)`; the others are neighbours. Without [segments] and [runs] the aircraft is known not to have been
 * there.
 */
data class AircraftHourChunk(
    /** Uppercase. */
    val hex: AircraftHex,
    val hour: Long,
    val from: Long,
    val until: Long,
    /** [HistoryHourStatus.COVERAGE_FULL], [HistoryHourStatus.COVERAGE_PARTIAL] or [HistoryHourStatus.COVERAGE_NONE]. */
    val coverage: String,
    val isFinal: Boolean,
    /** Each ascending; by aircraft at most one. */
    val segments: List<List<HistoryPoint>> = emptyList(),
    val runs: List<HistoryRunSpan> = emptyList(),
    val registration: String? = null,
    val aircraftType: String? = null,
    val category: String? = null,
    /** Null when the answer named no kind or [AircraftKind.UNKNOWN]. */
    val kind: AircraftKind? = null,
    /** The answer's, what a reopened hour lays out with. */
    val maxGapMs: Long = ReplaySource.DEFAULT_MAX_GAP_MS,
) {
    val isEmpty: Boolean get() = segments.isEmpty() && runs.isEmpty()

    val pointCount: Int get() = segments.sumOf { it.size }

    val status: HistoryHourStatus get() = HistoryHourStatus(hour, coverage, isFinal)

    companion object {
        /**
         * Points outside the hour are [Provenance.HALO], also one the circle clipped; the clipped first or last point
         * inside it is [Provenance.SYNTHETIC]. Either clipped one is [HistoryPoint.synthetic].
         */
        fun of(
            hour: HistoryTrackHour,
            aircraft: HistoryTrackAircraft,
            maxGapMs: Long = ReplaySource.DEFAULT_MAX_GAP_MS,
        ) = AircraftHourChunk(
            hex = aircraft.aircraftId.uppercase(),
            hour = hour.hour,
            from = hour.from,
            until = hour.until,
            coverage = hour.coverage,
            isFinal = hour.isFinal,
            segments = aircraft.segments.filter { it.points.isNotEmpty() }.map { it.toPoints(hour.from, hour.until) },
            runs = aircraft.runs,
            registration = aircraft.registration,
            aircraftType = aircraft.aircraftType,
            category = aircraft.category,
            kind = AircraftKind.fromWire(aircraft.kind).takeIf { it != AircraftKind.UNKNOWN },
            maxGapMs = maxGapMs,
        )

        fun empty(hex: AircraftHex, hour: HistoryTrackHour, maxGapMs: Long = ReplaySource.DEFAULT_MAX_GAP_MS) = AircraftHourChunk(
            hex = hex.uppercase(),
            hour = hour.hour,
            from = hour.from,
            until = hour.until,
            coverage = hour.coverage,
            isFinal = hour.isFinal,
            maxGapMs = maxGapMs,
        )

        private fun HistoryTrackSegment.toPoints(from: Long, until: Long): List<HistoryPoint> =
            points.mapIndexed { index, point ->
                val synthetic = (index == 0 && clippedStart) || (index == points.lastIndex && clippedEnd)
                val provenance = when {
                    point.observedAt < from || point.observedAt >= until -> Provenance.HALO
                    synthetic -> Provenance.SYNTHETIC
                    else -> Provenance.OBSERVED
                }
                HistoryPoint(point, provenance, synthetic)
            }
    }
}

/** A complete UTC [hour] inside a location watch: every aircraft the area had, each with its own chunk. */
data class AreaHourChunk(
    val hour: Long,
    val from: Long,
    val until: Long,
    val coverage: String,
    val isFinal: Boolean,
    /** Ascending by hex. */
    val aircraft: List<AircraftHourChunk>,
    /** The answer's, what a reopened hour lays out with. */
    val maxGapMs: Long = ReplaySource.DEFAULT_MAX_GAP_MS,
) {
    val pointCount: Int get() = aircraft.sumOf { it.pointCount }

    val status: HistoryHourStatus get() = HistoryHourStatus(hour, coverage, isFinal)
}
