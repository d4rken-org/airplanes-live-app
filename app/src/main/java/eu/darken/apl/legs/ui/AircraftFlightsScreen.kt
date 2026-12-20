package eu.darken.apl.legs.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.twotone.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.darken.apl.R
import eu.darken.apl.common.compose.aplContentWindowInsets
import eu.darken.apl.common.error.ErrorEventHandler
import eu.darken.apl.common.navigation.NavigationEventHandler
import eu.darken.apl.common.time.bestDateTimeFormatter
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.map.core.MapOptions
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun AircraftFlightsScreenHost(
    hex: String,
    label: String?,
    vm: AircraftFlightsViewModel = hiltViewModel(),
) {
    NavigationEventHandler(vm)
    ErrorEventHandler(vm)

    LaunchedEffect(hex, label) {
        vm.init(hex, label)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        try {
            lifecycleOwner.lifecycle.currentStateFlow.collect { vm.onVisible(it.isAtLeast(Lifecycle.State.STARTED)) }
        } finally {
            vm.onVisible(false)
        }
    }

    val state by vm.state.collectAsStateWithLifecycle()
    val zone = remember { ZoneId.systemDefault() }
    AircraftFlightsScreen(
        state = state,
        label = label,
        hex = hex,
        zone = zone,
        today = LocalDate.now(zone),
        onBack = { vm.navUp() },
        onFlight = vm::openFlight,
        onRetry = vm::retry,
        onUpgrade = vm::upgrade,
    )
}

@Composable
fun AircraftFlightsScreen(
    state: AircraftFlightsViewModel.State,
    label: String?,
    hex: String,
    zone: ZoneId,
    today: LocalDate,
    onBack: () -> Unit,
    /** The tapped row's flight, made from the state the row was shown from. */
    onFlight: (MapOptions.ReplayLeg) -> Unit,
    onRetry: () -> Unit,
    onUpgrade: () -> Unit,
) {
    Scaffold(
        contentWindowInsets = aplContentWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.aircraft_flights_all_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = label ?: hex,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.TwoTone.ArrowBack, contentDescription = stringResource(R.string.common_back_action))
                    }
                },
            )
        },
    ) { padding ->
        when (val flights = state.flights) {
            is RecentFlightsUiState.Flights -> FlightDays(
                flights = flights,
                zone = zone,
                today = today,
                onFlight = onFlight,
                modifier = Modifier.padding(padding),
            )

            else -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                when (flights) {
                    is RecentFlightsUiState.Flights -> Unit
                    RecentFlightsUiState.Hidden, is RecentFlightsUiState.Locked ->
                        ProMessage(canUpgrade = state.canUpgrade, onUpgrade = onUpgrade)

                    RecentFlightsUiState.Loading -> FlightsLoading()
                    RecentFlightsUiState.Empty -> SectionMessage(stringResource(R.string.aircraft_flights_empty))
                    RecentFlightsUiState.NotReady -> SectionMessage(stringResource(R.string.aircraft_flights_not_ready))
                    RecentFlightsUiState.AllowanceExhausted ->
                        SectionMessage(stringResource(R.string.server_error_allowance_exhausted_msg))

                    is RecentFlightsUiState.Failed -> FlightsFailed(retryable = flights.retryable, onRetry = onRetry)
                }
            }
        }
    }
}

@Composable
private fun FlightDays(
    flights: RecentFlightsUiState.Flights,
    zone: ZoneId,
    today: LocalDate,
    onFlight: (MapOptions.ReplayLeg) -> Unit,
    modifier: Modifier = Modifier,
) {
    val days = remember(flights.legs, zone, today) { flights.legs.toFlightDays(zone, today) }
    val locale = LocalConfiguration.current.locales[0]
    val sameYear = remember(locale) { bestDateTimeFormatter(locale, "EEEEdMMMM") }
    val otherYear = remember(locale) { bestDateTimeFormatter(locale, "EEEEdMMMMy") }
    val todayText = stringResource(R.string.aircraft_flights_today)
    val yesterdayText = stringResource(R.string.aircraft_flights_yesterday)
    LazyColumn(modifier = modifier.fillMaxSize()) {
        days.forEach { day ->
            item {
                Text(
                    text = when (day.date) {
                        today -> todayText
                        today.minusDays(1) -> yesterdayText
                        else -> (if (day.date.year == today.year) sameYear else otherYear).format(day.date)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
                        .semantics { heading() },
                )
            }
            items(day.rows) { row ->
                FlightRow(
                    row = row,
                    onClick = { onFlight(MapOptions.ReplayLeg.of(flights.hex, flights.revision, row.leg)) },
                    showDay = false,
                    fullNames = true,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        item {
            Text(
                text = stringResource(R.string.aircraft_flights_all_footer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Composable
private fun ProMessage(canUpgrade: Boolean, onUpgrade: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionMessage(stringResource(R.string.aircraft_flights_pro_msg), modifier = Modifier.weight(1f))
        if (canUpgrade) {
            TextButton(onClick = onUpgrade) {
                Text(stringResource(R.string.common_upgrade_action))
            }
        }
    }
}

/** The flights departing on one device-local [date], newest first. */
internal data class FlightDay(val date: LocalDate, val rows: List<FlightRowModel>)

/** Newest date first, except that the ongoing flight's date leads, with that flight on top. */
internal fun List<FlightLeg>.toFlightDays(zone: ZoneId, today: LocalDate): List<FlightDay> = newestFirst()
    .map { it.toFlightRow(zone, today) }
    .groupBy { it.departureDate }
    .map { (date, rows) -> FlightDay(date, rows) }
    .sortedWith(compareByDescending<FlightDay> { day -> day.rows.any { it.leg.ongoing } }.thenByDescending { it.date })
