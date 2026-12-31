package eu.darken.apl.watch.core.db.types

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.Callsign
import eu.darken.apl.main.core.aircraft.SquawkCode
import eu.darken.apl.server.api.WatchDefinition

/**
 * The four kinds of watch the create dialogs make, keyed as backup items and the database before v12 name
 * them. Every path that turns one into a filter builds its definition here, so a migrated, a restored and a
 * new watch of the same values store the same filter.
 */
object LegacyWatchTypes {
    const val AIRCRAFT = "aircraft"
    const val FLIGHT = "flight"
    const val SQUAWK = "squawk"
    const val LOCATION = "location"

    fun aircraft(hex: AircraftHex) = WatchDefinition(type = "hex", value = hex.uppercase())

    fun flight(callsign: Callsign) = WatchDefinition(type = "callsign", value = callsign.uppercase())

    fun squawk(code: SquawkCode) = WatchDefinition(type = "squawk", value = code)

    /** 3333.3f m is 3.333300048828125 km: the Float widened, then divided. */
    fun location(
        latitude: Double,
        longitude: Double,
        radiusInMeters: Float,
        minAltitudeFt: Int?,
        maxAltitudeFt: Int?,
    ) = WatchDefinition(
        type = LOCATION,
        latitude = latitude,
        longitude = longitude,
        radiusKm = radiusInMeters.toDouble() / 1000.0,
        minAltitudeFt = minAltitudeFt,
        maxAltitudeFt = maxAltitudeFt,
    )
}
