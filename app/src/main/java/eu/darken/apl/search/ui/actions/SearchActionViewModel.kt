package eu.darken.apl.search.ui.actions

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.darken.apl.airport.core.AirportTarget
import eu.darken.apl.airport.core.toAirportRef
import eu.darken.apl.airport.ui.DestinationAirportDetails
import eu.darken.apl.common.WebpageTool
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.flight.Airport
import eu.darken.apl.common.flight.FlightRepo
import eu.darken.apl.common.flight.FlightRoute
import eu.darken.apl.common.flight.HeightAboveAirport
import eu.darken.apl.common.flight.RouteProgress
import eu.darken.apl.common.flight.heightAboveAirport
import eu.darken.apl.common.flight.progressOf
import eu.darken.apl.common.flight.routeLookupKeys
import eu.darken.apl.common.flow.SingleEventFlow
import eu.darken.apl.common.flow.combine
import eu.darken.apl.common.flow.replayingShare
import eu.darken.apl.common.location.LocationManager2
import eu.darken.apl.common.uix.ViewModel4
import eu.darken.apl.legs.ui.DestinationAircraftFlights
import eu.darken.apl.legs.ui.RecentFlightsLoader
import eu.darken.apl.legs.ui.RecentFlightsUiState
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.currentLocation
import eu.darken.apl.main.core.getByHex
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.ui.DestinationMap
import eu.darken.apl.map.ui.NativeMapViewModel
import eu.darken.apl.search.ui.DestinationSearch
import eu.darken.apl.search.ui.SearchViewModel
import eu.darken.apl.server.ServerClock
import eu.darken.apl.upgrade.ui.DestinationUpgrade
import eu.darken.apl.watch.core.AircraftQuickWatch
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.decodedFilter
import eu.darken.apl.watch.core.singletonHex
import eu.darken.apl.watch.core.types.Watch
import eu.darken.apl.watch.ui.DestinationCreateAircraftWatch
import eu.darken.apl.watch.ui.DestinationWatchDetails
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.time.Duration
import java.time.Instant
import javax.inject.Inject


@HiltViewModel
class SearchActionViewModel @Inject constructor(
    dispatcherProvider: DispatcherProvider,
    private val aircraftRepo: AircraftRepo,
    private val watchRepo: WatchRepo,
    private val locationManager2: LocationManager2,
    private val flightRepo: FlightRepo,
    private val serverClock: ServerClock,
    private val webpageTool: WebpageTool,
    recentFlightsLoaders: RecentFlightsLoader.Factory,
) : ViewModel4(
    dispatcherProvider = dispatcherProvider,
    tag = logTag("Search", "Action", "ViewModel"),
) {

    val events = SingleEventFlow<SearchActionEvents>()

    private var aircraftHex: AircraftHex = ""
    private val hexFlow = MutableStateFlow<AircraftHex?>(null)

    fun init(hex: AircraftHex) {
        if (this.aircraftHex == hex) return
        this.aircraftHex = hex
        hexFlow.value = hex
        log(tag) { "Loading for $aircraftHex" }
    }

    private val quickWatch = AircraftQuickWatch(watchRepo)

    /** Null when the app has no data for the aircraft, it only knows what searches and the map brought in. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val aircraft: Flow<Aircraft?> = hexFlow
        .filterNotNull()
        .flatMapLatest { aircraftRepo.getByHex(it) }
        .replayingShare(viewModelScope)

    init {
        aircraft
            .routeLookupKeys()
            .onEach { (hex, callsign) -> flightRepo.prefetch(hex, callsign) }
            .launchIn(viewModelScope)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val route: Flow<FlightRoute?> = hexFlow
        .filterNotNull()
        .flatMapLatest { hex -> flightRepo.getByHex(hex) }
        .distinctUntilChanged()

    /** A position ages out of the route line without a new one arriving. */
    private val clockTicks = flow {
        while (true) {
            emit(Unit)
            delay(CLOCK_TICK.toMillis())
        }
    }

    /** Live ends once the position is too old, without a new one arriving. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val liveEnds = aircraft.flatMapLatest { ac ->
        flow {
            emit(Unit)
            val ends = ac?.positionSeenAt?.plus(SearchViewModel.LIVE_POSITION_WITHIN) ?: return@flow
            val left = Duration.between(serverClock.now(), ends)
            if (left.isNegative) return@flow
            delay(left.toMillis() + 1)
            emit(Unit)
        }
    }

    val state = combine(
        watchRepo.watches,
        aircraft,
        locationManager2.state,
        route,
        clockTicks,
        liveEnds,
    ) { watches, ac, locationState, flightRoute, _, _ ->
        val now = serverClock.now()
        State(
            aircraft = ac,
            distanceInMeter = run {
                if (locationState !is LocationManager2.State.Available) return@run null
                val location = ac?.currentLocation ?: return@run null
                locationState.location.distanceTo(location)
            },
            watch = watches.firstOrNull { it.decodedFilter?.singletonHex == aircraftHex.uppercase() },
            route = flightRoute,
            routeProgress = ac?.let { flightRoute?.progressOf(it, now) } ?: RouteProgress.Unknown,
            heightAboveAirport = flightRoute?.heightAboveAirport(ac, now),
            seen = ac?.let { seen(it, now) },
        )
    }.asStateFlow()

    private val recentFlightsShown = MutableStateFlow(false)

    private val recentFlightsLoader = recentFlightsLoaders.create(
        scope = vmScope,
        hex = hexFlow,
        visible = recentFlightsShown,
    )

    val recentFlights: StateFlow<RecentFlightsUiState> = recentFlightsLoader.state

    /** Whether the sheet shows the section, expanded. */
    fun onRecentFlightsVisible(visible: Boolean) {
        recentFlightsShown.value = visible
    }

    fun retryRecentFlights() = recentFlightsLoader.retry()

    fun openAllFlights() = launch {
        val hex = aircraftHex
        val ac = aircraft.firstOrNull()?.takeIf { it.hex.equals(hex, ignoreCase = true) }
        val label = ac?.registration?.trim()?.takeIf { it.isNotEmpty() } ?: ac?.callsign?.trim()?.takeIf { it.isNotEmpty() }
        log(tag) { "openAllFlights($hex, $label)" }
        navTo(DestinationAircraftFlights(hex = hex, label = label))
    }

    fun openFlight(target: MapOptions.ReplayLeg) {
        log(tag) { "openFlight($target)" }
        navTo(DestinationMap(mapOptions = MapOptions.focus(target.hex).copy(replayLeg = target)))
    }

    fun upgradeForFlights() = goUpgrade()

    fun serverNow(): Long = serverClock.now().toEpochMilli()

    fun openPhoto(link: String) = webpageTool.open(link)

    fun showMap() = launch {
        log(tag) { "showMap()" }
        val ac = aircraft.firstOrNull()
        val mapOptions = ac?.let { MapOptions.focus(it) } ?: MapOptions.focus(aircraftHex)
        navTo(DestinationMap(mapOptions = mapOptions))
    }

    fun showWatch() = launch {
        log(tag) { "showWatch()" }
        val watch = state.firstOrNull()?.watch
        if (watch != null) {
            navTo(DestinationWatchDetails(watchId = watch.id))
        } else {
            navTo(DestinationCreateAircraftWatch(hex = aircraftHex))
        }
    }

    fun onWatchAction() = launch {
        val hex = aircraftHex
        log(tag) { "onWatchAction($hex)" }
        when (val result = quickWatch.toggle(hex)) {
            is AircraftQuickWatch.Result.Added -> {
                val ac = aircraft.firstOrNull()?.takeIf { it.hex.equals(hex, ignoreCase = true) }
                val label = ac?.registration ?: ac?.callsign?.trim()?.takeIf { it.isNotEmpty() } ?: result.watch.hex
                events.emit(SearchActionEvents.WatchAdded(result.watch.id, label))
            }

            is AircraftQuickWatch.Result.Open -> navTo(DestinationWatchDetails(watchId = result.watchId))

            AircraftQuickWatch.Result.Repeated -> Unit

            is AircraftQuickWatch.Result.LimitReached -> events.emit(SearchActionEvents.WatchLimitReached(result.error))
        }
    }

    fun undoWatch(id: WatchId) = launch {
        log(tag) { "undoWatch($id)" }
        quickWatch.undo(id)
    }

    fun goUpgrade() = navTo(DestinationUpgrade)

    fun showAirport(airport: Airport) {
        log(tag) { "showAirport($airport)" }
        airport.toAirportRef()?.let { navTo(DestinationAirportDetails(AirportTarget.Partial(it))) }
    }

    fun searchForType(type: String) {
        log(tag) { "searchForType($type)" }
        navTo(DestinationSearch(targetText = type))
    }

    fun searchForAirline(designator: String) {
        log(tag) { "searchForAirline($designator)" }
        navTo(DestinationSearch(targetText = designator))
    }

    fun searchForSquawk(squawk: String) {
        log(tag) { "searchForSquawk($squawk)" }
        navTo(DestinationSearch(targetSquawks = listOf(squawk)))
    }

    data class State(
        val aircraft: Aircraft?,
        val distanceInMeter: Float?,
        val watch: Watch?,
        val route: FlightRoute? = null,
        val routeProgress: RouteProgress = RouteProgress.Unknown,
        val heightAboveAirport: HeightAboveAirport? = null,
        val seen: NativeMapViewModel.Seen? = null,
    )

    companion object {
        private val CLOCK_TICK: Duration = Duration.ofSeconds(30)

        internal fun seen(aircraft: Aircraft, now: Instant): NativeMapViewModel.Seen {
            val seenAt = SearchViewModel.seenAt(aircraft) ?: return NativeMapViewModel.Seen.Unknown
            return if (SearchViewModel.isLive(aircraft, now)) {
                NativeMapViewModel.Seen.Live
            } else {
                NativeMapViewModel.Seen.At(seenAt.toEpochMilli())
            }
        }
    }
}
