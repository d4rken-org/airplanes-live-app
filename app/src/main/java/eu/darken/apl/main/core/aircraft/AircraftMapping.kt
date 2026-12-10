package eu.darken.apl.main.core.aircraft

import android.location.Location
import eu.darken.apl.server.api.AircraftObservation
import java.time.Instant
import kotlin.math.roundToInt

/** [fetchedAt] is the server time of the response that carried this observation. */
fun AircraftObservation.toAircraft(fetchedAt: Instant): Aircraft {
    val hasWind = windDirectionDegrees != null && windSpeedKnots != null
    val windFrom = windDirectionDegrees?.takeIf { hasWind }
    val windSpeed = windSpeedKnots?.takeIf { hasWind }
    // Only this observation's own track fits its wind; the cache may keep an older track.
    // Pinned by AircraftDatabaseTest `wind without a track of its own gets no component from the cached track`
    val headwind = if (windFrom != null && windSpeed != null && trackDegrees != null) {
        headwindKnots(windFrom, windSpeed, trackDegrees)
    } else {
        null
    }
    return Aircraft(
        hex = id.uppercase(),
        registration = registration,
        callsign = callsign,
        operator = operator,
        airframe = aircraftType,
        description = description,
        airline = airline?.let { dto ->
            val designator = dto.designator?.takeIf { it.isNotBlank() } ?: return@let null
            val name = dto.name?.takeIf { it.isNotBlank() } ?: return@let null
            Airline(designator = designator, name = name)
        },
        squawk = squawk,
        emergency = emergency,
        source = source,
        military = military,
        ladd = ladd,
        pia = pia,
        outsideTemp = outsideTemperatureCelsius?.roundToInt(),
        windFromDegrees = windFrom,
        windSpeedKnots = windSpeed,
        headwindKnots = headwind,
        altitudeFt = barometricAltitudeFeet?.roundToInt(),
        onGround = onGround,
        geometricAltitudeFt = geometricAltitudeFeet?.roundToInt(),
        altitudeRate = verticalRateFeetPerMinute?.roundToInt(),
        groundSpeed = groundSpeedKnots?.toFloat(),
        indicatedAirSpeed = indicatedAirspeedKnots?.roundToInt(),
        trackheading = trueHeadingDegrees,
        groundTrack = trackDegrees?.toFloat(),
        location = position?.let {
            Location(LOCATION_PROVIDER).apply {
                latitude = it.latitude
                longitude = it.longitude
                time = it.observedAt ?: 0L
            }
        },
        messageSeenAt = messageObservedAt?.let { Instant.ofEpochMilli(it) },
        positionSeenAt = position?.observedAt?.let { Instant.ofEpochMilli(it) },
        fetchedAt = fetchedAt,
    )
}

private const val LOCATION_PROVIDER = "apl"
