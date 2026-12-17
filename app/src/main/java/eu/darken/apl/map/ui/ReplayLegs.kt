package eu.darken.apl.map.ui

import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.server.api.TrailPoint

/**
 * Whether [points], an aircraft's observed positions in [leg]'s range sorted by time, are still [leg]'s flight: its
 * airborne ones, onGround unknown included, are exactly [MapOptions.ReplayLeg.pointCount], the first at
 * [MapOptions.ReplayLeg.firstAt] and the last at [MapOptions.ReplayLeg.lastAt].
 */
internal fun legMatches(points: List<TrailPoint>, leg: MapOptions.ReplayLeg): Boolean {
    val airborne = points.filter { it.onGround != true }
    return airborne.size == leg.pointCount &&
            airborne.firstOrNull()?.observedAt == leg.firstAt &&
            airborne.lastOrNull()?.observedAt == leg.lastAt
}
