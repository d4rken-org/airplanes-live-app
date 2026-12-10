package eu.darken.apl.main.core.aircraft

import kotlin.math.cos

/** Positive is a headwind, negative a tailwind. Example: wind from 322 at 75 kt, track 173 gives about -64.3. */
fun headwindKnots(windFromDegrees: Double, windSpeedKnots: Double, trackDegrees: Double): Double =
    windSpeedKnots * cos(Math.toRadians(windFromDegrees - trackDegrees))
