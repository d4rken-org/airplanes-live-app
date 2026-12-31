package eu.darken.apl.watch.ui.preview

import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.Callsign
import eu.darken.apl.main.core.aircraft.SquawkCode
import eu.darken.apl.watch.core.db.types.LegacyWatchTypes
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch

fun mockAircraftWatch(hex: AircraftHex = "ABC123", note: String = ""): AircraftWatch =
    Watch.from(WatchEntity.legacy(LegacyWatchTypes.aircraft(hex), note = note)) as AircraftWatch

fun mockAircraftWatchStatus(aircraft: Aircraft? = FakeAircraft(), note: String = "") = AircraftWatch.Status(
    watch = mockAircraftWatch(hex = aircraft?.hex ?: "ABC123", note = note),
    lastHit = null,
    tracked = if (aircraft != null) setOf(aircraft) else emptySet(),
)

fun mockFlightWatch(callsign: Callsign = "BAW123"): FlightWatch =
    Watch.from(WatchEntity.legacy(LegacyWatchTypes.flight(callsign))) as FlightWatch

fun mockFlightWatchStatus(callsign: Callsign = "BAW123") = FlightWatch.Status(
    watch = mockFlightWatch(callsign),
    lastHit = null,
)

fun mockSquawkWatch(code: SquawkCode = "7700"): SquawkWatch =
    Watch.from(WatchEntity.legacy(LegacyWatchTypes.squawk(code))) as SquawkWatch

fun mockSquawkWatchStatus(aircraft: Set<Aircraft> = emptySet()) = SquawkWatch.Status(
    watch = mockSquawkWatch(),
    lastHit = null,
    tracked = aircraft,
)

fun mockLocationWatch(
    label: String = "London Heathrow",
    latitude: Double = 51.47,
    longitude: Double = -0.46,
    radiusInMeters: Float = 25000f,
): LocationWatch = Watch.from(
    WatchEntity.legacy(
        LegacyWatchTypes.location(latitude, longitude, radiusInMeters, minAltitudeFt = null, maxAltitudeFt = null),
        name = label,
    )
) as LocationWatch

fun mockLocationWatchStatus(aircraft: Set<Aircraft> = emptySet()) = LocationWatch.Status(
    watch = mockLocationWatch(),
    lastHit = null,
    tracked = aircraft,
)
