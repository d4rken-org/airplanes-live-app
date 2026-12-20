package eu.darken.apl.legs.ui

import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.LegAirport
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** A [FlightLeg] as the two lines of a [FlightRow], times in the device's zone. */
data class FlightRowModel(
    val leg: FlightLeg,
    /** Null without one. */
    val callsign: String?,
    val route: FlightRowRoute,
    val times: FlightRowTimes,
    /** The device-local date of the first time [times] shows, what its day label goes by. */
    val date: LocalDate,
    val day: FlightRowDay,
    /** The device-local date of the departure, the date header a list puts the row under. */
    val departureDate: LocalDate,
)

/** How many device-local dates [shown] is after [FlightRowModel.departureDate], 0 for that date or an earlier one. */
internal fun FlightRowModel.daysAfterDeparture(shown: LocalDate): Int =
    ChronoUnit.DAYS.between(departureDate, shown).toInt().coerceAtLeast(0)

/** [name] null without one, [country] as the server gives it, an ISO 3166-1 alpha-2 code. */
data class FlightRowPlace(val code: String, val name: String?, val country: String?)

sealed interface FlightRowAirport {
    /** Seen on the ground there. */
    data class Code(val place: FlightRowPlace) : FlightRowAirport

    /** Not seen on the ground, the airport is only where the track began or ended. */
    data class Near(val place: FlightRowPlace) : FlightRowAirport

    data object Unknown : FlightRowAirport
}

sealed interface FlightRowRoute {
    data class Ended(val from: FlightRowAirport, val to: FlightRowAirport) : FlightRowRoute

    /** [from] only for a take-off seen on the ground at a known airport. */
    data class Ongoing(val from: FlightRowPlace?) : FlightRowRoute
}

enum class FlightRowSpanKind {
    /** Take-off to landing, both seen on the ground. */
    OBSERVED,

    /** First to last position of the track. */
    SEEN,
}

sealed interface FlightRowTimes {
    /** [end] is [plusDays] device-local dates after [start]. */
    data class Span(
        val kind: FlightRowSpanKind,
        val start: LocalTime,
        val end: LocalTime,
        val plusDays: Int,
        val durationMs: Long,
    ) : FlightRowTimes

    /** Ongoing, the take-off was seen. */
    data class InFlightSince(val since: LocalTime) : FlightRowTimes

    /** Ongoing, [since] is the first position. */
    data class InFlightSeenSince(val since: LocalTime) : FlightRowTimes

    data object InFlightCensored : FlightRowTimes

    data class CensoredLanded(val at: LocalTime) : FlightRowTimes

    data class CensoredSeenUntil(val at: LocalTime) : FlightRowTimes
}

sealed interface FlightRowDay {
    data object Today : FlightRowDay
    data object Yesterday : FlightRowDay
    data class Date(val date: LocalDate) : FlightRowDay
}

fun FlightLeg.toFlightRow(zone: ZoneId, today: LocalDate): FlightRowModel {
    val arrival = arrival
    val landed = arrival != null && arrival.evidence == LegEvidence.OBSERVED
    val (times, anchor) = when {
        ongoing && censoredStart -> FlightRowTimes.InFlightCensored to firstAt
        ongoing && departure.evidence == LegEvidence.OBSERVED ->
            FlightRowTimes.InFlightSince(departure.at.localTime(zone)) to departure.at

        ongoing -> FlightRowTimes.InFlightSeenSince(firstAt.localTime(zone)) to firstAt
        censoredStart && landed -> FlightRowTimes.CensoredLanded(arrival.at.localTime(zone)) to arrival.at

        censoredStart -> FlightRowTimes.CensoredSeenUntil(lastAt.localTime(zone)) to lastAt
        departure.evidence == LegEvidence.OBSERVED && landed ->
            span(FlightRowSpanKind.OBSERVED, departure.at, arrival.at, zone) to departure.at

        else -> span(FlightRowSpanKind.SEEN, firstAt, lastAt, zone) to firstAt
    }
    val route = if (ongoing) {
        FlightRowRoute.Ongoing(from = departure.takeIf { it.evidence == LegEvidence.OBSERVED }?.airport?.place)
    } else {
        FlightRowRoute.Ended(from = departure.label(), to = arrival?.label() ?: FlightRowAirport.Unknown)
    }
    val date = anchor.localDate(zone)
    return FlightRowModel(
        leg = this,
        callsign = callsign,
        route = route,
        times = times,
        date = date,
        day = when (date) {
            today -> FlightRowDay.Today
            today.minusDays(1) -> FlightRowDay.Yesterday
            else -> FlightRowDay.Date(date)
        },
        departureDate = departure.at.localDate(zone),
    )
}

private fun span(kind: FlightRowSpanKind, start: Long, end: Long, zone: ZoneId) = FlightRowTimes.Span(
    kind = kind,
    start = start.localTime(zone),
    end = end.localTime(zone),
    plusDays = ChronoUnit.DAYS.between(start.localDate(zone), end.localDate(zone)).toInt().coerceAtLeast(0),
    durationMs = (end - start).coerceAtLeast(0),
)

private fun LegEnd.label(): FlightRowAirport {
    val place = airport?.place ?: return FlightRowAirport.Unknown
    return if (evidence == LegEvidence.OBSERVED) FlightRowAirport.Code(place) else FlightRowAirport.Near(place)
}

private val LegAirport.place: FlightRowPlace
    get() = FlightRowPlace(
        code = listOf(iata, icao, ident).firstNotNullOfOrNull { it?.trim()?.takeIf { code -> code.isNotEmpty() } } ?: ident,
        name = name.trim().takeIf { it.isNotEmpty() },
        country = country?.trim()?.takeIf { it.isNotEmpty() },
    )

private fun Long.localTime(zone: ZoneId): LocalTime = Instant.ofEpochMilli(this).atZone(zone).toLocalTime()

private fun Long.localDate(zone: ZoneId): LocalDate = Instant.ofEpochMilli(this).atZone(zone).toLocalDate()
