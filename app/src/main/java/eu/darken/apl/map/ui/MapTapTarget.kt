package eu.darken.apl.map.ui

import eu.darken.apl.airport.core.AirportTarget
import eu.darken.apl.watch.core.WatchId

internal sealed interface MapTapTarget {
    data class Aircraft(val hex: String) : MapTapTarget
    data class Airport(val target: AirportTarget) : MapTapTarget
    data class Watch(val id: WatchId) : MapTapTarget
    data object Map : MapTapTarget
}

/** [distance] in px from the finger to where the feature is anchored. */
internal data class TapCandidate<out T>(val value: T, val distance: Float)

/**
 * What a tap on the map opens, from what was found under the finger (the `AtPoint` inputs) and within the slop box
 * around it (the rest).
 *
 * Close up an airport's name label sits above the aircraft parked there, so a label under the finger beats aircraft
 * that are only near it. An aircraft under the finger still beats the label. The order is: an aircraft under the
 * finger, a watch zone's label under it, an airport label under it, then a zone's center near it, then the nearest
 * aircraft, the selected airport and the nearest airport.
 *
 * "Watch this area" on an airport centers a zone on that airport, so with a zone center near the finger an airport
 * icon under it still opens the airport. Without a zone center near, [airportIconsAtPoint] changes nothing.
 */
internal fun mapTapTarget(
    aircraftAtPoint: List<TapCandidate<String>>,
    airportLabelsAtPoint: List<TapCandidate<AirportTarget>>,
    aircraftNearby: List<TapCandidate<String>>,
    selectedAirportNearby: AirportTarget?,
    airportsNearby: List<TapCandidate<AirportTarget>>,
    zoneLabelsAtPoint: List<TapCandidate<WatchId>> = emptyList(),
    airportIconsAtPoint: List<TapCandidate<AirportTarget>> = emptyList(),
    zoneDotsNearby: List<TapCandidate<WatchId>> = emptyList(),
): MapTapTarget {
    // A neighbour's anchor can be nearer than that of the aircraft under the finger, the nearest one wins
    if (aircraftAtPoint.isNotEmpty()) {
        return MapTapTarget.Aircraft((aircraftAtPoint + aircraftNearby).minBy { it.distance }.value)
    }
    zoneLabelsAtPoint.minByOrNull { it.distance }?.let { return MapTapTarget.Watch(it.value) }
    airportLabelsAtPoint.minByOrNull { it.distance }?.let { return MapTapTarget.Airport(it.value) }
    zoneDotsNearby.minByOrNull { it.distance }?.let { dot ->
        airportIconsAtPoint.minByOrNull { it.distance }?.let { return MapTapTarget.Airport(it.value) }
        return MapTapTarget.Watch(dot.value)
    }
    aircraftNearby.minByOrNull { it.distance }?.let { return MapTapTarget.Aircraft(it.value) }
    selectedAirportNearby?.let { return MapTapTarget.Airport(it) }
    airportsNearby.minByOrNull { it.distance }?.let { return MapTapTarget.Airport(it.value) }
    return MapTapTarget.Map
}
