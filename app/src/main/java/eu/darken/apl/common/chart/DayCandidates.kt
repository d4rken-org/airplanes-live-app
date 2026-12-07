package eu.darken.apl.common.chart

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * The local day starts within [windowStart]..[windowEnd], as hours since [windowStart]. Only the Mondays when
 * there are at least two of them, e.g. a 30-day window gives its Mondays, a 4-day window every midnight.
 */
fun dayStartCandidates(windowStart: Instant, windowEnd: Instant, zone: ZoneId): List<Double> {
    if (windowEnd < windowStart) return emptyList()

    val starts = generateSequence(windowStart.atZone(zone).toLocalDate()) { it.plusDays(1) }
        .map { it.atStartOfDay(zone) }
        .dropWhile { it.toInstant() < windowStart }
        .takeWhile { it.toInstant() <= windowEnd }
        .toList()

    val mondays = starts.filter { it.dayOfWeek == DayOfWeek.MONDAY }
    return (if (mondays.size >= 2) mondays else starts)
        .map { Duration.between(windowStart, it.toInstant()).toMillis() / MILLIS_PER_HOUR }
}

private const val MILLIS_PER_HOUR = 3_600_000.0
