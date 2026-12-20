package eu.darken.apl.legs.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.twotone.KeyboardArrowRight
import androidx.compose.material.icons.twotone.FlightLand
import androidx.compose.material.icons.twotone.FlightTakeoff
import androidx.compose.material.icons.twotone.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.darken.apl.R
import eu.darken.apl.common.flagEmoji
import eu.darken.apl.common.settings.UpgradeChip
import eu.darken.apl.common.time.durationTextCompact
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.ui.HistoryFormats
import eu.darken.apl.map.ui.rememberHistoryFormats
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** The callbacks of [RecentFlightsSection] for a sheet that hands them on. */
internal class RecentFlightsActions(
    val onAllFlights: () -> Unit,
    /** The tapped row's flight, made from the state the row was shown from. */
    val onOpenFlight: (MapOptions.ReplayLeg) -> Unit,
    val onRetry: () -> Unit,
    val onUpgrade: () -> Unit,
) {
    companion object {
        val None = RecentFlightsActions({}, {}, {}, {})
    }
}

@Composable
internal fun RecentFlightsSection(
    state: RecentFlightsUiState,
    actions: RecentFlightsActions,
    modifier: Modifier = Modifier,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
) {
    if (state == RecentFlightsUiState.Hidden) return

    Column(modifier = modifier.fillMaxWidth()) {
        val withAction = state is RecentFlightsUiState.Flights
        // The action's touch target is taller than the header text, it takes the header's spacing
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = if (withAction) 4.dp else 16.dp, bottom = if (withAction) 0.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.aircraft_flights_section_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            if (withAction) {
                TextButton(
                    onClick = actions.onAllFlights,
                    contentPadding = PaddingValues(start = 8.dp, end = 0.dp),
                ) {
                    Text(stringResource(R.string.aircraft_flights_all_action))
                    Icon(
                        Icons.AutoMirrored.TwoTone.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        when (state) {
            RecentFlightsUiState.Hidden -> Unit

            is RecentFlightsUiState.Locked -> LockedRow(count = state.count, onClick = actions.onUpgrade)

            RecentFlightsUiState.Loading -> FlightsLoading()

            is RecentFlightsUiState.Flights -> {
                val rows = remember(state, zone, today) {
                    state.legs.map { it.toFlightRow(zone, today) to MapOptions.ReplayLeg.of(state.hex, state.revision, it) }
                }
                rows.forEach { (row, target) -> FlightRow(row = row, onClick = { actions.onOpenFlight(target) }) }
            }

            RecentFlightsUiState.Empty -> SectionMessage(stringResource(R.string.aircraft_flights_empty))

            RecentFlightsUiState.NotReady -> SectionMessage(stringResource(R.string.aircraft_flights_not_ready))

            RecentFlightsUiState.AllowanceExhausted ->
                SectionMessage(stringResource(R.string.server_error_allowance_exhausted_msg))

            is RecentFlightsUiState.Failed -> FlightsFailed(retryable = state.retryable, onRetry = actions.onRetry)
        }
    }
}

@Composable
internal fun FlightsLoading(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        SectionMessage(stringResource(R.string.aircraft_flights_loading))
    }
}

@Composable
internal fun FlightsFailed(retryable: Boolean, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        SectionMessage(stringResource(R.string.aircraft_flights_failed), modifier = Modifier.weight(1f))
        if (retryable) {
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.aircraft_flights_retry_action))
            }
        }
    }
}

@Composable
internal fun SectionMessage(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(vertical = 6.dp),
    )
}

@Composable
private fun LockedRow(count: Int, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                onClickLabel = stringResource(R.string.common_upgrade_action),
                role = Role.Button,
                onClick = onClick,
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.TwoTone.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = pluralStringResource(R.plurals.aircraft_flights_locked_count_x, count, count),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = ROW_SEPARATOR,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .padding(horizontal = 6.dp)
                .semantics { hideFromAccessibility() },
        )
        UpgradeChip()
    }
}

/**
 * One flight in two lines; [showDay] puts its day before the second line. A list under departure date headers leaves
 * it out and marks each time on a later date, e.g. `Seen 00:05 +1 – 01:30 +1` under the day before.
 *
 * [fullNames] gives take-off and landing a line each, with the airport's name:
 * ```
 * DLH400
 * 🛫 🇩🇪 Frankfurt am Main Airport (FRA)
 * 🛬 near 🇺🇸 John F Kennedy International Airport (JFK)
 * ```
 */
@Composable
internal fun FlightRow(
    row: FlightRowModel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showDay: Boolean = true,
    fullNames: Boolean = false,
) {
    val formats = rememberHistoryFormats()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = row.callsign ?: stringResource(R.string.aircraft_flights_no_callsign),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            if (!fullNames) {
                routeText(row.route)?.let {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (fullNames) {
            when (val route = row.route) {
                is FlightRowRoute.Ended -> {
                    AirportLine(Icons.TwoTone.FlightTakeoff, R.string.aircraft_flights_departure_label, route.from)
                    AirportLine(Icons.TwoTone.FlightLand, R.string.aircraft_flights_arrival_label, route.to)
                }

                is FlightRowRoute.Ongoing -> route.from?.let {
                    AirportLine(Icons.TwoTone.FlightTakeoff, R.string.aircraft_flights_departure_label, FlightRowAirport.Code(it))
                }
            }
        }
        Text(
            text = timesLine(row, formats, showDay),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AirportLine(icon: ImageVector, @StringRes label: Int, airport: FlightRowAirport) {
    // A long name wraps instead of ending in an ellipsis, which would cut the code after it. The icon stays at its first line
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            icon,
            contentDescription = stringResource(label),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = airportText(airport, fullName = true),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun routeText(route: FlightRowRoute): String? = when (route) {
    is FlightRowRoute.Ended -> stringResource(R.string.aircraft_flights_route_x_y, airportText(route.from), airportText(route.to))
    is FlightRowRoute.Ongoing -> route.from?.let { stringResource(R.string.aircraft_flights_from_x, placeText(it, fullName = false)) }
}

@Composable
private fun airportText(airport: FlightRowAirport, fullName: Boolean = false): String = when (airport) {
    is FlightRowAirport.Code -> placeText(airport.place, fullName)
    is FlightRowAirport.Near -> stringResource(R.string.aircraft_flights_near_x, placeText(airport.place, fullName))
    FlightRowAirport.Unknown -> stringResource(
        if (fullName) R.string.aircraft_flights_unknown_airport_full else R.string.aircraft_flights_unknown_airport,
    )
}

/** `🇩🇪 FRA`, or with [fullName] `🇩🇪 Frankfurt am Main Airport (FRA)`. */
@Composable
private fun placeText(place: FlightRowPlace, fullName: Boolean): String {
    val text = place.name?.takeIf { fullName }
        ?.let { stringResource(R.string.aircraft_flights_airport_name_x_y, it, place.code) }
        ?: place.code
    return flagEmoji(place.country)?.let { "$it $text" } ?: text
}

@Composable
private fun timesLine(row: FlightRowModel, formats: HistoryFormats, showDay: Boolean): String {
    // The current flight needs no day
    val day = if (showDay && !row.leg.ongoing) {
        when (val d = row.day) {
            FlightRowDay.Today -> stringResource(R.string.aircraft_flights_today)
            FlightRowDay.Yesterday -> stringResource(R.string.aircraft_flights_yesterday)
            is FlightRowDay.Date -> formats.date.format(d.date)
        }
    } else {
        null
    }
    // With its day shown only the end can be on a later date; under a date header every time counts from that date
    val underHeader = !showDay
    val startDays = if (underHeader) row.daysAfterDeparture(row.date) else 0
    return when (val times = row.times) {
        is FlightRowTimes.Span -> {
            val endDays = if (underHeader) row.daysAfterDeparture(row.date.plusDays(times.plusDays.toLong())) else times.plusDays
            val span = stringResource(
                R.string.aircraft_flights_span_x_y,
                timeText(times.start, startDays, formats),
                timeText(times.end, endDays, formats),
            )
            val duration = durationTextCompact(times.durationMs)
            when (times.kind) {
                FlightRowSpanKind.OBSERVED -> when (day) {
                    null -> stringResource(R.string.aircraft_flights_flown_x_y, span, duration)
                    else -> stringResource(R.string.aircraft_flights_day_flown_x_y_z, day, span, duration)
                }

                FlightRowSpanKind.SEEN -> when (day) {
                    null -> stringResource(R.string.aircraft_flights_seen_x_y, span, duration)
                    else -> stringResource(R.string.aircraft_flights_day_seen_x_y_z, day, span, duration)
                }
            }
        }

        is FlightRowTimes.InFlightSince ->
            stringResource(R.string.aircraft_flights_in_flight_since_x, timeText(times.since, startDays, formats))

        is FlightRowTimes.InFlightSeenSince ->
            stringResource(R.string.aircraft_flights_in_flight_seen_since_x, timeText(times.since, startDays, formats))

        FlightRowTimes.InFlightCensored -> stringResource(R.string.aircraft_flights_in_flight_censored)

        is FlightRowTimes.CensoredLanded -> when (day) {
            null -> stringResource(R.string.aircraft_flights_censored_landed_x, timeText(times.at, startDays, formats))
            else -> stringResource(R.string.aircraft_flights_day_censored_landed_x_y, day, timeText(times.at, startDays, formats))
        }

        is FlightRowTimes.CensoredSeenUntil -> when (day) {
            null -> stringResource(R.string.aircraft_flights_censored_seen_until_x, timeText(times.at, startDays, formats))
            else -> stringResource(R.string.aircraft_flights_day_censored_seen_until_x_y, day, timeText(times.at, startDays, formats))
        }
    }
}

/** [time], marked when it is [days] dates later. */
@Composable
private fun timeText(time: LocalTime, days: Int, formats: HistoryFormats): String {
    val text = formats.time.format(time)
    return if (days > 0) stringResource(R.string.aircraft_flights_plus_days_x_y, text, days) else text
}

private const val ROW_SEPARATOR = "·"
