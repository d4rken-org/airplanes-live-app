package eu.darken.apl.common.compose.preview

import android.location.Location
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.Airframe
import eu.darken.apl.main.core.aircraft.Airline
import eu.darken.apl.main.core.aircraft.Callsign
import eu.darken.apl.main.core.aircraft.Registration
import eu.darken.apl.main.core.aircraft.SquawkCode
import java.time.Instant

fun FakeAircraft(
    hex: AircraftHex = "ABC123",
    source: String? = "adsb_icao",
    registration: Registration? = "D-ABCD",
    callsign: Callsign? = "DLH123",
    operator: String? = "Lufthansa",
    airframe: Airframe? = "A320",
    description: String? = "Airbus A320neo",
    airline: Airline? = null,
    squawk: SquawkCode? = "1000",
    emergency: String? = null,
    military: Boolean = false,
    ladd: Boolean = false,
    pia: Boolean = false,
    outsideTemp: Int? = null,
    windFromDegrees: Double? = null,
    windSpeedKnots: Double? = null,
    headwindKnots: Double? = null,
    altitudeFt: Int? = 35000,
    onGround: Boolean? = false,
    geometricAltitudeFt: Int? = null,
    altitudeRate: Int? = 0,
    groundSpeed: Float? = 450f,
    indicatedAirSpeed: Int? = 280,
    trackheading: Double? = 45.0,
    groundTrack: Float? = 45f,
    location: Location? = null,
    messageSeenAt: Instant? = Instant.now(),
    positionSeenAt: Instant? = null,
    fetchedAt: Instant = Instant.now(),
) = Aircraft(
    hex = hex,
    source = source,
    registration = registration,
    callsign = callsign,
    operator = operator,
    airframe = airframe,
    description = description,
    airline = airline,
    squawk = squawk,
    emergency = emergency,
    military = military,
    ladd = ladd,
    pia = pia,
    outsideTemp = outsideTemp,
    windFromDegrees = windFromDegrees,
    windSpeedKnots = windSpeedKnots,
    headwindKnots = headwindKnots,
    altitudeFt = altitudeFt,
    onGround = onGround,
    geometricAltitudeFt = geometricAltitudeFt,
    altitudeRate = altitudeRate,
    groundSpeed = groundSpeed,
    indicatedAirSpeed = indicatedAirSpeed,
    trackheading = trackheading,
    groundTrack = groundTrack,
    location = location,
    messageSeenAt = messageSeenAt,
    positionSeenAt = positionSeenAt,
    fetchedAt = fetchedAt,
)
