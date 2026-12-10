package eu.darken.apl.map.core

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.server.api.HistoryHourStatus

/**
 * What a replay session knows at one moment: the aircraft laid out so far, how far its hours have
 * loaded, and the one shown as selected. Never changed, every change is a new [version].
 */
data class ReplaySnapshot(
    /** By uppercase hex. */
    val tracks: Map<AircraftHex, HistoryTimeline>,
    val load: ReplayLoad,
    val highlight: AircraftHex?,
    val version: Long,
    /**
     * What the server said of completed hours for the whole session, also where no aircraft was, e.g. an area's.
     * Empty where only each aircraft's track says it.
     */
    val hours: List<HistoryHourStatus> = emptyList(),
) {
    val highlighted: HistoryTimeline? get() = highlight?.let { tracks[it] }

    val clock: ReplayClock by lazy { ReplayClock(tracks.values, load) }

    /** The [highlight]ed aircraft at [cursor], null without one or where it was not seen. */
    fun planeAt(cursor: Long): MapPlane? = highlight?.let { hex -> tracks[hex]?.planeAt(hex, cursor) }

    /** Every aircraft seen at [cursor], the [highlight]ed one too unless [withHighlight] is false. */
    fun planesAt(cursor: Long, withHighlight: Boolean = true): List<MapPlane> = tracks.mapNotNull { (hex, timeline) ->
        if (!withHighlight && hex == highlight) null else timeline.planeAt(hex, cursor)
    }
}
