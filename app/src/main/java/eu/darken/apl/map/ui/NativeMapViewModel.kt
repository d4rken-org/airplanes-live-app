package eu.darken.apl.map.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.annotation.VisibleForTesting
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.apl.R
import eu.darken.apl.airport.core.AirportFlightsRepo
import eu.darken.apl.airport.core.AirportRepo
import eu.darken.apl.airport.core.AirportTarget
import eu.darken.apl.airport.core.toAirportRef
import eu.darken.apl.airport.core.toMapOptions
import eu.darken.apl.airport.ui.AirportDetailsState
import eu.darken.apl.airport.ui.currentWatchAreaAvailability
import eu.darken.apl.airport.ui.flights.AirportFlightsDisplay
import eu.darken.apl.airport.ui.flights.AirportFlightsUiState
import eu.darken.apl.airport.ui.flights.AirportSheetFlights
import eu.darken.apl.airport.ui.flights.flightsAirportId
import eu.darken.apl.airport.ui.lookUpAirportDetails
import eu.darken.apl.airport.ui.watchAreaAvailability
import eu.darken.apl.airport.ui.watchAreaDestination
import eu.darken.apl.ar.ui.DestinationAr
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.WebpageTool
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.datastore.value
import eu.darken.apl.common.datastore.valueBlocking
import eu.darken.apl.common.debug.logging.Logging.Priority.INFO
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.flight.Airport
import eu.darken.apl.common.flight.FlightRepo
import eu.darken.apl.common.flight.FlightRoute
import eu.darken.apl.common.flight.HeightAboveAirport
import eu.darken.apl.common.flight.PredictedPathRepo
import eu.darken.apl.common.flight.RouteProgress
import eu.darken.apl.common.flight.heightAboveAirport
import eu.darken.apl.common.flight.progressOf
import eu.darken.apl.common.flow.SingleEventFlow
import eu.darken.apl.common.flow.replayingShare
import eu.darken.apl.common.location.LocationManager2
import eu.darken.apl.common.permissions.Permission
import eu.darken.apl.common.uix.ScreenVisits
import eu.darken.apl.common.uix.ViewModel4
import eu.darken.apl.legs.core.FlightLegsRepo
import eu.darken.apl.legs.ui.DestinationAircraftFlights
import eu.darken.apl.legs.ui.RecentFlightsLoader
import eu.darken.apl.legs.ui.RecentFlightsUiState
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.IcaoCountries
import eu.darken.apl.main.core.findByHex
import eu.darken.apl.main.core.request.Bucket
import eu.darken.apl.main.core.request.RequestCoordinator
import eu.darken.apl.main.ui.settings.DestinationSettingsIndex
import eu.darken.apl.map.core.AircraftKind
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.AircraftShapes
import eu.darken.apl.map.core.AircraftShapesRepo
import eu.darken.apl.map.core.AirplanesLive
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftDetails
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.MapLabelField
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.MapSidebarData
import eu.darken.apl.map.core.MapViewport
import eu.darken.apl.map.core.MapWatches
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.PredictedLine
import eu.darken.apl.map.core.ReplayCoverage
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplayOthers
import eu.darken.apl.map.core.ReplaySource
import eu.darken.apl.map.core.SavedCamera
import eu.darken.apl.map.core.Sighting
import eu.darken.apl.map.core.WatchAreaSource
import eu.darken.apl.map.core.newestSighting
import eu.darken.apl.map.core.predictedLine as predictedLineOf
import eu.darken.apl.map.core.overlay.OverlayLayers
import eu.darken.apl.map.core.overlay.OverlayRepo
import eu.darken.apl.map.core.overlay.OverlaySpec
import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.map.core.selectedSighting
import eu.darken.apl.map.core.sighting
import eu.darken.apl.search.ui.DestinationSearch
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.api.OverlayDto
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.server.compat.AppCompatibility
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.status.ServerStatus
import eu.darken.apl.server.status.ServerStatusTracker
import eu.darken.apl.upgrade.UpgradeRepo
import eu.darken.apl.upgrade.ui.DestinationUpgrade
import eu.darken.apl.watch.core.AircraftQuickWatch
import eu.darken.apl.watch.core.LocationRadiusException
import eu.darken.apl.watch.core.LocationWatchChangedException
import eu.darken.apl.watch.core.LocationWatchCreator
import eu.darken.apl.watch.core.LocationWatchNotAllowedException
import eu.darken.apl.watch.core.WatchEligibility
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.WatchLimitReachedException
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.decodedFilter
import eu.darken.apl.watch.core.filter.LegacyWatchFilter
import eu.darken.apl.watch.core.singletonHex
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.Watch
import eu.darken.apl.watch.ui.AltitudeBand
import eu.darken.apl.watch.ui.AltitudeBandInput
import eu.darken.apl.watch.ui.DestinationCreateAircraftWatch
import eu.darken.apl.watch.ui.DestinationWatchDetails
import eu.darken.apl.watch.ui.RadiusStops
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.runningReduce
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@HiltViewModel
class NativeMapViewModel @Inject constructor(
    private val dispatcherProvider: DispatcherProvider,
    @param:ApplicationContext private val context: Context,
    sensorManager: SensorManager,
    private val mapSettings: MapSettings,
    private val webpageTool: WebpageTool,
    private val watchRepo: WatchRepo,
    private val aircraftRepo: AircraftRepo,
    private val flightRepo: FlightRepo,
    private val locationManager2: LocationManager2,
    private val provider: MapAircraftProvider,
    private val accessRepo: AccessRepo,
    private val serverClock: ServerClock,
    private val mapRequests: MapRequests,
    private val locationWatchCreator: LocationWatchCreator,
    private val airportRepo: AirportRepo,
    private val sessionManager: SessionManager,
    shapesRepo: AircraftShapesRepo,
    upgradeRepo: UpgradeRepo,
    compatibility: AppCompatibility,
    private val overlayRepo: OverlayRepo,
    serverEndpoint: ServerEndpoint,
    airportFlightsRepo: AirportFlightsRepo,
    monotonicClock: MonotonicClock,
    serverStatusTracker: ServerStatusTracker,
    private val aircraftSources: AircraftSource.Factory,
    private val watchAreaSources: WatchAreaSource.Factory,
    private val requestCoordinator: RequestCoordinator,
    predictedPathRepo: PredictedPathRepo,
    recentFlightsLoaders: RecentFlightsLoader.Factory,
    private val flightLegsRepo: FlightLegsRepo,
    statsLegsLoaders: StatsLegsLoader.Factory,
) : ViewModel4(
    dispatcherProvider = dispatcherProvider,
    tag = logTag("Map", "Native", "ViewModel"),
) {

    val hasRotationSensor: Boolean =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null ||
                sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) != null

    val events = SingleEventFlow<NativeMapEvents>()

    private val mapFrames = MapFrames(provider, serverClock, dispatcherProvider)

    /**
     * Collected by the map view itself, frames arrive too often to go through composition.
     *
     * Everything built on frames stops as soon as nothing shows the map, so returning to it starts
     * a new viewing loop, see the one-screen rule in [AircraftRepo.viewing]. While the history is
     * open they come from it instead, and no viewing loop runs.
     */
    val frames: SharedFlow<MapAircraftProvider.Frame> = mapFrames.frames
        // A cached frame can belong to a session the restarted producer drops, e.g. a changed watch's area
        .shareIn(vmScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)

    // Without them every aircraft keeps the generic icon
    val shapes: StateFlow<AircraftShapes?> = flow<AircraftShapes?> { emit(shapesRepo.shapes()) }
        .catch { log(tag, WARN) { "Aircraft shapes unavailable: ${it.asLog()}" } }
        .stateIn(vmScope, SharingStarted.Lazily, null)

    private val follow = MutableStateFlow(false)
    private val multiSelect = MutableStateFlow(false)
    private val isolate = MutableStateFlow(false)
    private val pinned = MutableStateFlow<List<AircraftHex>>(emptyList())
    /** The one selection, an aircraft or an airport, written in one go so a switch never passes through none. */
    private val selection = MutableStateFlow<Selected?>(null)
    private val selectedHex: Flow<AircraftHex?> = selection
        .map { (it as? Selected.Aircraft)?.hex }
        .distinctUntilChanged()
    private val currentHex: AircraftHex?
        get() = (selection.value as? Selected.Aircraft)?.hex
    private val myLocation = MutableStateFlow<Pair<Double, Double>?>(null)

    private val _listControls = MutableStateFlow(MapSidebarData.Controls())
    val listControls: StateFlow<MapSidebarData.Controls> = _listControls

    private val _initialCamera = MutableStateFlow<MapOptions.Camera?>(null)

    /** Where the map opens, known once the options and the saved view were read. */
    val initialCamera: StateFlow<MapOptions.Camera?> = _initialCamera

    private val _airportSheet = MutableStateFlow<AirportDetailsState?>(null)

    /**
     * Set while an airport is selected. Held here and not derived for subscribers, a partial airport's lookup
     * must not run again when the screen stops and starts.
     */
    val airportSheet: StateFlow<AirportDetailsState?> = _airportSheet
    private var airportLookup: Job? = null

    private val airportSheetFlights = AirportSheetFlights(
        scope = vmScope,
        details = _airportSheet,
        repo = airportFlightsRepo,
        isPro = upgradeRepo.upgradeInfo.map { info -> info.isSettled && info.isPro },
        serverClock = serverClock,
        monotonicClock = monotonicClock,
        deviceZone = { ZoneId.systemDefault() },
    )

    /** The flights section of [airportSheet], null without one. */
    val airportFlights: StateFlow<AirportFlightsUiState?> = airportSheetFlights.state

    val airportWatchArea: StateFlow<WatchEligibility> = watchAreaAvailability(accessRepo, sessionManager)
        .stateIn(vmScope, SharingStarted.WhileSubscribed(), currentWatchAreaAvailability(accessRepo, sessionManager))

    /** Where Back from an airport opened from the aircraft's route returns to, see [showAirport]. */
    private var airportReturn: AirportReturn? = null

    /** Where Back from an aircraft opened from an airport's flights returns to, see [openFlightAircraft]. */
    private var flightReturn: FlightReturn? = null

    /** What the aircraft showed before [showAirport], until an answer has it again after [onBack]. */
    private val returnedDetails = MutableStateFlow<MapAircraftDetails?>(null)

    /** Pro label fields the server allows, null without a list. */
    private val labelFieldAccess: Flow<Set<MapLabelField>?> = accessRepo.state
        .map { MapLabelField.fromWire(it?.mapLabelFields) }
        .distinctUntilChanged()

    /** Wire values of the shown label fields whose data the server has to send, the flag needs none. */
    private val requestedLabelFields: Flow<List<String>> =
        combine(mapSettings.labelFields, labelFieldAccess) { fields, access ->
            val shown = fields.restrictedTo(access)
            MapLabelField.entries
                .filter { it in REQUESTED_LABEL_FIELDS && shown.isEnabled(it) }
                .mapNotNull { it.wire }
        }.distinctUntilChanged()

    private val isProSettled: Flow<Boolean> = upgradeRepo.upgradeInfo
        .map { it.isSettled && it.isPro }
        .distinctUntilChanged()

    private val toggles = combine(
        combine(mapSettings.labelFields, labelFieldAccess) { f, a -> f to a },
        combine(
            mapSettings.isAllTracksEnabled.flow,
            mapSettings.isPredictedPathEnabled.flow,
            isProSettled,
        ) { a, p, pro -> Triple(a, p, pro) },
        combine(
            mapSettings.isMilitaryOnlyEnabled.flow,
            mapSettings.isMilitaryHighlightEnabled.flow,
            mapSettings.isWatchHighlightEnabled.flow,
        ) { o, h, w -> Triple(o, h, w) },
        combine(
            follow,
            mapSettings.aircraftKinds.flow,
            combine(
                mapSettings.mapTextScale.flow,
                mapSettings.mapIconScale.flow,
                mapSettings.radarOpacity.flow,
            ) { t, i, r -> Triple(t, i, r) },
        ) { f, k, s -> Triple(f, k, s) },
        combine(multiSelect, isolate) { m, i -> m to i },
    ) { (labelFields, access), (allTracks, predictedPath, isPro), (militaryOnly, militaryHighlight, watchHighlight), (follow, kinds, sizes), (multiSelect, isolate) ->
        Toggles(
            allTracks = allTracks,
            predictedPath = predictedPath,
            predictedPathLocked = !isPro,
            militaryOnly = militaryOnly,
            militaryHighlight = militaryHighlight,
            watchHighlight = watchHighlight,
            follow = follow,
            multiSelect = multiSelect,
            isolate = isolate,
            labelFields = labelFields,
            labelFieldAccess = access,
            kinds = kinds,
            textScale = sizes.first,
            iconScale = sizes.second,
            radarOpacity = sizes.third,
        )
    }

    // Collected only through [state], so the catalog is read while the map is shown
    private val overlays = combine(overlayRepo.state, mapSettings.enabledOverlays.flow) { overlayState, enabled ->
        Overlays(
            options = overlayOptions(overlayState, enabled),
            drawn = OverlayLayers.drawable(
                overlays = overlayState.catalog?.overlays.orEmpty(),
                enabled = enabled,
                isBlocked = overlayState.isBlocked,
                baseUrl = serverEndpoint.baseUrl,
            ),
            wind = windInfo(overlayState),
            sigmets = sigmetInfo(overlayState),
        )
    }.distinctUntilChanged()

    /** Isolating with nothing selected or pinned left shows everything again. */
    private val isolating = combine(isolate, selectedHex, pinned) { isolate, hex, pins ->
        isolate && (hex != null || pins.isNotEmpty())
    }

    /** One opening's loading; by identity, so an opening ending clears only its own, not one of the same aircraft. */
    private class HistoryLoading(val hex: AircraftHex)

    private val historyLoading = MutableStateFlow<HistoryLoading?>(null)

    /** The replay Stats was turned on in; any other replay, also a Full flight opened from it, starts with it off. */
    private val historyStats = MutableStateFlow<MapFrames.Replay?>(null)

    /** The leg of [replay] a Stats graph seek was made on, see [seekHistoryGraph]. */
    private class GraphSeek(val replay: MapFrames.Replay, val leg: RetainedLeg)

    /** Kept until a seek other than on the graphs, a day change, a highlight change or Stats turned off. */
    private val statsGraphSeek = MutableStateFlow<GraphSeek?>(null)

    @VisibleForTesting
    internal val statsGraphLeg: RetainedLeg? get() = statsGraphSeek.value?.leg

    private fun turnStatsOff() {
        historyStats.value = null
        statsGraphSeek.value = null
    }

    /** What a history view goes by beside the replay's state and snapshot. */
    private data class HistoryToggles(val stats: Boolean, val wholeDay: Boolean, val legs: StatsLegs, val retained: RetainedLeg?)

    /** Whether something collects [historyView]'s upstream, i.e. the screen shows it. */
    private val historyViewCollected = MutableStateFlow(false)

    /** The flight list of the shown replay's highlighted aircraft while Stats is on in it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val statsLegsLoader = statsLegsLoaders.create(
        scope = vmScope,
        key = mapFrames.replay.flatMapLatest { replay ->
            if (replay == null || replay.airborneOnly) {
                flowOf(null)
            } else {
                combine(
                    historyStats.map { it === replay }.distinctUntilChanged(),
                    replay.snapshot.map { it.highlight }.distinctUntilChanged(),
                ) { on, hex -> if (on && hex != null) StatsLegsKey(replay, hex) else null }
            }
        },
        shown = mapFrames.replay,
        visible = historyViewCollected,
    )

    /** Of aircraft and flight list revision, those whose Stats mismatch asked for the list again; oldest first. */
    private val mismatchRefreshes = LinkedHashSet<Pair<AircraftHex, String>>()

    private var historyJob: Job? = null

    /** A flight row's replay while it opens, of [legTarget], see [startFlightReplay]. */
    private var legJob: Job? = null
    private var legTarget: MapOptions.ReplayLeg? = null
    private var legLoading: HistoryLoading? = null

    /** [historyJob] when [legJob] started: another one there is that leg's opening. */
    private var legReplaced: Job? = null

    /** A request's own opening of the history, see [replayWhenNotLive] and [replayWindow]. */
    private var autoReplayJob: Job? = null

    /** What [MapAircraftProvider.select] returned for the current selection. */
    private var selectionGeneration = 0L

    /** What History offers for the selection, or for the pins without one; nothing while the history is open. */
    private val historyOffers = combine(
        accessRepo.state,
        selection,
        historyLoading,
        mapFrames.replay,
        pinned,
    ) { access, selected, loading, replay, pins ->
        val hex = (selected as? Selected.Aircraft)?.hex
        val tracks = access?.hasHistoryTracks == true
        HistoryOffers(
            action = when {
                hex == null || replay != null || !tracks -> null
                access?.offersHistoryTracks != true -> HistoryAction.LOCKED
                loading?.hex == hex -> HistoryAction.LOADING
                else -> HistoryAction.READY
            },
            pinned = if (hex != null && tracks) pins.count { !it.equals(hex, ignoreCase = true) } else 0,
            pinnedAction = when {
                selected != null || pins.isEmpty() || replay != null || !tracks -> null
                access?.offersHistoryTracks != true -> HistoryAction.LOCKED
                else -> HistoryAction.READY
            },
        )
    }.distinctUntilChanged()

    /** A history's opening holds the map, nothing of it shows yet: Back goes to [historyBack]. */
    val historyOpening: StateFlow<Boolean> = mapFrames.opening

    @OptIn(ExperimentalCoroutinesApi::class)
    val historyView: StateFlow<HistoryView?> = mapFrames.replay
        .flatMapLatest { replay ->
            if (replay == null) {
                flowOf(null)
            } else {
                val views = HistoryViews(
                    replay.days,
                    replay.zone,
                    from = replay.from,
                    until = replay.until,
                    airborneOnly = replay.airborneOnly,
                    wholeDayOffered = HistoryViews.wholeDayOffered(replay.source),
                )
                val problems = replay.source.problem
                val fullFlight = accessRepo.state.map { it.listsFullFlight }.distinctUntilChanged()
                val toggles = combine(
                    historyStats.map { it === replay }.distinctUntilChanged(),
                    replay.wholeDay,
                    statsLegsLoader.state,
                    statsGraphSeek.map { seek -> seek?.takeIf { it.replay === replay }?.leg }.distinctUntilChanged(),
                ) { stats, wholeDay, legs, retained -> HistoryToggles(stats, wholeDay, legs, retained) }
                val shown = combine(replay.state, replay.snapshot, problems, fullFlight, toggles) { state, snapshot, problem, listed, on ->
                    views.of(
                        state,
                        snapshot,
                        problem,
                        fullFlightListed = listed,
                        stats = on.stats,
                        wholeDay = on.wholeDay,
                        drawsWholeDay = replay.drawsWholeDay(on.wholeDay),
                        legs = on.legs,
                        retained = on.retained,
                    )
                }.refreshingLegsOnMismatch().drawingStatsTrail(replay)
                (replay.source as? AircraftSource)?.let { shown.requestingStatsHours(replay, it) } ?: shown
            }
        }
        .onStart { historyViewCollected.value = true }
        .onCompletion { historyViewCollected.value = false }
        .stateIn(vmScope, SharingStarted.WhileSubscribed(), null)

    /**
     * Asks for the flight list again where a view's Stats leg doesn't match the loaded positions, once per aircraft and
     * revision, also when that answer isn't ready or fails. A new answer reaches Stats through [statsLegsLoader].
     */
    private fun Flow<HistoryView>.refreshingLegsOnMismatch(): Flow<HistoryView> = onEach { view ->
        val hex = view.hex ?: return@onEach
        val flight = view.statsFlight ?: return@onEach
        if (view.statsGraph != StatsGraph.Mismatch) return@onEach
        val key = hex.uppercase() to flight.revision
        val first = synchronized(mismatchRefreshes) {
            mismatchRefreshes.add(key).also { added ->
                if (added && mismatchRefreshes.size > MAX_MISMATCH_REFRESHES) mismatchRefreshes.remove(mismatchRefreshes.first())
            }
        }
        if (first) vmScope.launch { refreshAfterMismatch(hex, flight.revision) }
    }

    /** Draws the trail of each view's [HistoryView.statsFlight] over its range, the day's without one. */
    private fun Flow<HistoryView>.drawingStatsTrail(replay: MapFrames.Replay): Flow<HistoryView> = onEach { view ->
        val hex = view.hex
        val flight = view.statsFlight
        val trail = if (hex != null && flight != null) MapFrames.StatsTrail(hex, flight.rangeStart, flight.rangeEnd, flight.flight.drawnEnd) else null
        mapFrames.setStatsTrail(replay, trail)
    }

    /** Asks [source] for [replay]'s [HistoryView.statsHours] of the highlighted aircraft while [replay]'s views flow. */
    private fun Flow<HistoryView>.requestingStatsHours(replay: MapFrames.Replay, source: AircraftSource): Flow<HistoryView> = flow {
        var applied: Pair<AircraftHex, Set<Long>>? = null
        try {
            this@requestingStatsHours.collect { view ->
                val hex = view.hex
                val wanted = if (hex != null && view.statsHours.isNotEmpty()) hex to view.statsHours else null
                if (wanted != applied) {
                    applied = wanted
                    if (wanted == null) {
                        source.clearExtraHours(replay)
                    } else {
                        source.requestExtraHours(replay, wanted.first, wanted.second)
                    }
                }
                emit(view)
            }
        } finally {
            source.clearExtraHours(replay)
        }
    }

    // Playback moves the cursor every frame, the sheet only needs to keep up roughly.
    // Gone with the history at once, what it last showed may be another aircraft than the selection.
    private val historyDetails: Flow<HistoryDetails?> = combine(
        historyView
            .map { view -> view?.let { historyDetails(it) } }
            .distinctUntilChanged()
            .conflate()
            .transform { details ->
                emit(details)
                if (details != null) delay(HISTORY_DETAILS_PERIOD)
            },
        mapFrames.replay,
    ) { details, replay -> details.takeIf { replay != null } }

    // Everything the sheet and banners show changes rarely compared to the frames
    private val frameSummary = frames
        .map { frame ->
            FrameSummary(
                selectedDetails = frame.selectedDetails,
                // Without its position, so the summary doesn't change with every move
                selectedPlane = frame.selected?.let { MapAircraftDetails.from(it, IcaoCountries.countryName(it.hex)) },
                selectedSquawk = frame.selected?.squawk,
                selectedMissing = frame.selectedMissing,
                shownCount = frame.shownCount,
                drawnCount = frame.traffic.size + if (frame.selectedInDrawnArea) 1 else 0,
                capped = frame.capped,
                totalMatching = frame.totalMatching,
                cutoffAltitudeFeet = frame.cutoffAltitudeFeet,
                filterPending = frame.filterPending,
                viewPending = frame.viewPending,
                selectedHex = frame.selectedHex,
                // Once it fades on the map its position is no longer current
                selectedFresh = frame.replay == null && frame.selected?.let { it.opacity >= 1f } == true,
                selectedDrawn = frame.replay == null && frame.selected != null,
                selectedSighting = frame.selectedSighting(),
            )
        }
        .distinctUntilChanged()
        // The sheet's state and its route both read it, mapping every frame once is enough
        .replayingShare(vmScope)

    // A selection from the search may not be in any answer this session
    @OptIn(ExperimentalCoroutinesApi::class)
    private val cachedSighting: Flow<Pair<AircraftHex, Sighting?>?> = selectedHex
        .flatMapLatest { hex ->
            if (hex == null) flowOf(null) else aircraftRepo.cachedByHex(hex).map { hex to it?.sighting() }
        }
        .distinctUntilChanged()

    val state: StateFlow<State?> = combine(
        combine(upgradeRepo.upgradeInfo, mapSettings.nativeMapStyle.flow, overlays) { upgrade, style, overlays ->
            Triple(upgrade.isSettled && upgrade.isPro, NativeMapStyle.fromKey(style).effective(upgrade), overlays)
        },
        combine(toggles, historyOffers, compatibility.state) { toggles, offers, compat ->
            Triple(toggles, offers, compat == CompatState.UpdateRequired)
        },
        combine(frameSummary, historyDetails, cachedSighting, returnedDetails) { summary, history, cached, returned ->
            FrameInputs(summary, history, cached, returned)
        },
        combine(provider.state, serverStatusTracker.status) { viewing, serverStatus -> viewing to serverStatus },
        combine(
            selection,
            myLocation,
            pinned,
            isolating,
            _listControls.map { it.isFiltering }.distinctUntilChanged(),
        ) { selected, location, pins, isolating, listFiltering ->
            Selection(selected, location, pins, isolating, listFiltering)
        },
    ) { (isPro, style, overlays), (toggles, offers, updateRequired), (summary, history, cached, returned), (viewing, serverStatus), (selected, location, pins, isolating, listFiltering) ->
        val hex = (selected as? Selected.Aircraft)?.hex
        // The history shows a past the live state says nothing about
        val live = history == null
        val waiting = (viewing as? AircraftRepo.MapViewingState.Waiting)?.reason?.takeIf { live }
        // A refused app explains itself, a failure from before the refusal must not read as a connection problem
        val offline = live && !updateRequired && isStaleAfter((viewing as? AircraftRepo.MapViewingState.Snapshot)?.error)
        // With a filter the server's counts describe aircraft that are not drawn
        val filtered = toggles.militaryOnly || toggles.kinds.isNotEmpty() || isolating || listFiltering
        // Without an answer coming, partial details are all there is
        val detailsLoading = live && hex != null && summary.selectedMissing != hex && waiting == null && !offline
        // The sheet opens on the tap and fills in as first the map and then the server know more.
        // A history describes its highlighted aircraft, also one besides the selection; without one it describes
        // none, nor may anything live show in it.
        val details = if (history != null) history.details else hex?.let {
            summary.selectedDetails
                ?.takeIf { it.hex == hex }
                ?.let { MapAircraftDetails.from(it, IcaoCountries.countryName(it.hex)) }
                ?: summary.selectedPlane?.takeIf { it.hex == hex }
                ?: returned?.takeIf { it.hex == hex }
                ?: MapAircraftDetails.pending(hex, IcaoCountries.countryName(hex))
        }
        // The frames can still describe the previous selection
        val current = summary.takeIf { live && hex != null && it.selectedHex == hex }
        // Until a frame describes this selection, the cache can't be weighed against the map
        val sighting = current?.let { c ->
            newestSighting(c.selectedSighting, cached?.takeIf { it.first == hex }?.second)
        }
        // Pinned aircraft have reserved places, isolating them leaves nothing for the cap to hide.
        // An answer for another filter has counts that don't apply.
        val capped = summary.capped && !isolating && !summary.filterPending
        State(
            tagline = tagline,
            isPro = isPro,
            style = style,
            toggles = toggles,
            overlays = overlays.options,
            overlaySpecs = overlays.drawn,
            wind = overlays.wind,
            sigmets = overlays.sigmets,
            selection = selected,
            details = details,
            shownCount = if (filtered) summary.drawnCount else summary.shownCount,
            capped = capped,
            totalMatching = summary.totalMatching.takeIf { !filtered },
            // The cutoff is about the answer, so are its counts, also when military-only draws fewer.
            // Military-only is filtered by the server, the list's filters narrow only what is drawn.
            capAltitude = capAltitude(
                capped,
                summary.cutoffAltitudeFeet,
                if (listFiltering) summary.drawnCount else summary.shownCount,
                summary.totalMatching.takeIf { !listFiltering },
            ),
            detailsLoading = detailsLoading,
            waiting = waiting,
            offline = offline,
            serverStatus = serverStatus,
            filterPending = live && summary.filterPending,
            viewPending = live && summary.viewPending,
            myLocation = location,
            // The frames can still describe the previous selection
            selectedMissing = live && hex != null && summary.selectedMissing == hex,
            pinned = pins,
            isolating = isolating,
            historyAction = offers.action,
            historyPinned = offers.pinned,
            pinnedHistory = offers.pinnedAction,
            historyNote = history?.note,
            seen = when {
                !live || hex == null -> null
                current?.selectedFresh == true -> Seen.Live
                sighting != null -> Seen.At(sighting.observedAt)
                // Answered without a position, or no answer is coming
                summary.selectedDetails?.hex == hex || !detailsLoading -> Seen.Unknown
                else -> null
            },
            lastSeenMark = sighting?.takeIf { !current.selectedDrawn }?.let {
                LastSeenMark(
                    hex = hex!!,
                    label = details?.let { d -> d.callsign ?: d.registration } ?: hex,
                    latitude = it.latitude,
                    longitude = it.longitude,
                    trackDegrees = it.trackDegrees,
                )
            },
        )
    }.stateIn(vmScope, SharingStarted.WhileSubscribed(), null)

    sealed interface RouteDisplay {
        data class Loading(val hex: AircraftHex) : RouteDisplay
        data class Result(
            val hex: AircraftHex,
            val route: FlightRoute?,
            val progress: RouteProgress,
            val heightAboveAirport: HeightAboveAirport? = null,
        ) : RouteDisplay
    }

    /** The selection and its callsign as the frames know it. */
    private val selectedFlight: Flow<Pair<AircraftHex?, String?>> = combine(selectedHex, frameSummary) { hex, summary ->
        val callsign = summary.selectedDetails?.takeIf { it.hex == hex }?.callsign?.trim()?.takeIf { it.isNotEmpty() }
            ?: summary.selectedPlane?.takeIf { it.hex == hex }?.callsign
        hex to callsign
    }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    val routeDisplay: Flow<RouteDisplay?> = combine(selectedFlight, mapFrames.replay) { flight, replay ->
        // Today's route says nothing about the flight shown from the history
        if (replay != null) null to null else flight
    }
        .distinctUntilChanged()
        .transformLatest { (hex, callsign) ->
            if (hex == null) {
                emit(null)
                return@transformLatest
            }
            // A hex lookup is a charged search term, the map answers from what it already has
            flightRepo.prefetch(hex, callsign ?: aircraftRepo.findByHex(hex)?.callsign)
            emitAll(
                routeDisplays(hex, flightRepo.getByHex(hex), frameSummary.map { it.selectedDetails }) {
                    serverClock.now()
                }
            )
        }
        // The sheet and the predicted line both read it, one lookup and one progress ticker serve both
        .replayingShare(vmScope)

    private val predictedPathKey: Flow<PredictedPathKey?> = selectedFlight
        .map { (hex, callsign) ->
            val normalized = callsign?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
            if (hex != null && normalized != null) PredictedPathKey(hex, normalized) else null
        }
        .distinctUntilChanged()

    private val isReplaying: Flow<Boolean> = mapFrames.replay.map { it != null }.distinctUntilChanged()

    private val serverPaths: Flow<ServerPathState> = predictedPathRequests(
        key = predictedPathKey,
        allowed = combine(
            mapSettings.isPredictedPathEnabled.flow,
            isProSettled,
            accessRepo.state.map { it?.offersPredictedPath == true },
            isReplaying,
        ) { enabled, isPro, offered, replaying -> enabled && isPro && offered && !replaying },
        fetch = { hex, callsign -> predictedPathRepo.fetch(hex, callsign) },
        clock = monotonicClock,
    )

    /** The selected live aircraft's line to its destination, see [predictedLineOf]. */
    val predictedLine: StateFlow<PredictedLine?> = combine(
        routeDisplay,
        frameSummary.map { it.selectedDetails }.distinctUntilChanged(),
        predictedPathKey,
        serverPaths,
        combine(mapSettings.isPredictedPathEnabled.flow, isProSettled, isReplaying) { e, p, r -> Triple(e, p, r) },
    ) { route, details, key, server, (enabled, isPro, replaying) ->
        if (details == null) return@combine null
        val hex = details.hex
        // Each can still describe the previous selection
        val result = (route as? RouteDisplay.Result)?.takeIf { it.hex.equals(hex, ignoreCase = true) }
            ?: return@combine null
        val pathKey = key?.takeIf { it.hex.equals(hex, ignoreCase = true) } ?: return@combine null
        predictedLineOf(
            hex = hex,
            callsign = pathKey.callsign,
            route = result.route,
            progress = result.progress,
            latitude = details.location?.latitude,
            longitude = details.location?.longitude,
            trackDegrees = details.groundTrack?.toDouble(),
            onGround = details.onGround,
            serverPath = server.path.takeIf { server.key == pathKey },
            enabled = enabled,
            isPro = isPro,
            replaying = replaying,
        )
    }
        .distinctUntilChanged()
        // An old line, e.g. a server path the access policy no longer offers, would be drawn until the fresh one
        .stateIn(vmScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)

    private val tagline: String = context.resources.getStringArray(R.array.map_taglines).random()

    private var initialized = false

    fun init() {
        if (initialized) return
        initialized = true

        val requested = mapRequests.take()
        // The work below may run after the screen collects the frames: a request that can open a replay keeps live
        // polling from starting until it is decided
        val undecided = requested
            ?.takeIf { it.areaReplay != null || it.replayWindow != null || it.replayAt != null || it.replayLeg != null }
            ?.let { mapFrames.hold() }
        launch {
            val area = requested?.areaReplay
            val leg = requested?.replayLeg
            if (area != null) {
                _initialCamera.value = requested.camera ?: circleCamera(area.circle)
                openAreaReplay(area)
                undecided?.let { mapFrames.release(it) }
            } else if (leg != null) {
                // Once the leg's opening holds the map this hold was replaced, releasing it does nothing
                val release = { undecided?.let { mapFrames.release(it) } ?: Unit }
                if (acceptsFlightReplay(leg)) startFlightReplay(leg, onEnd = release) else release()
                _initialCamera.value = requested.camera ?: cachedCamera(leg.hex.uppercase()) ?: DEFAULT_CAMERA
            } else if (requested != null && openWindowReplay(requested)) {
                undecided?.let { mapFrames.release(it) }
                if (requested.camera == null) _initialCamera.value = currentHex?.let { cachedCamera(it) } ?: DEFAULT_CAMERA
            } else {
                undecided?.let { mapFrames.release(it) }
                val (focus, pinsToFit) = show(requested?.filter, requested?.airport)
                val camera = requested?.camera
                    ?: focus?.let { cachedCamera(it) }
                    ?: savedCamera().takeIf { requested == null }
                    ?: DEFAULT_CAMERA
                _initialCamera.value = camera

                // Search results carry positions in the cache, fitting them beats guessing a zoom
                if (requested?.camera == null && pinsToFit.isNotEmpty()) fitToCached(pinsToFit)
                if (requested?.follow == true && focus != null) {
                    followSelected(focus, requested.replayAt, requested.replayWindow)
                }
            }

            // Asked for while the map was already open, it replaces the selection; the pins stay, see show()
            mapRequests.consumeEach { options ->
                // Launched, the request loop doesn't wait for the leg's positions to load
                options.replayLeg?.let { target ->
                    // On Main with the editor's state, so an editor about to open can't come up over the request
                    withContext(dispatcherProvider.Main) {
                        if (acceptsFlightReplay(target)) {
                            dropAreaDraft()
                            startFlightReplay(target)
                        }
                    }
                    return@consumeEach
                }
                // Also a request that keeps the selection replaces a flight row's replay still opening
                cancelFlightReplay()
                // An area replay keeps the selection, show() would replace it
                options.areaReplay?.let {
                    openAreaReplay(it)
                    return@consumeEach
                }
                // Like an area replay, before show() could pass through live polling
                if (openWindowReplay(options)) return@consumeEach
                autoReplayJob?.cancel()
                follow.value = false
                // On Main with the editor's state, so an editor about to open can't come up over the request
                val (focus, pinsToFit) = withContext(dispatcherProvider.Main) {
                    dropAreaDraft()
                    show(options.filter, options.airport)
                }
                val followed = focus?.takeIf { options.follow }
                // Following finds the aircraft itself, the cache can be older than what the server answers
                val camera = options.camera ?: focus?.takeIf { followed == null }?.let { cachedCamera(it) }
                if (camera != null) moveCamera(camera)
                if (options.camera == null && pinsToFit.isNotEmpty()) fitToCached(pinsToFit)
                if (followed != null) followSelected(followed, options.replayAt, options.replayWindow)
            }
        }

        launch { mapSettings.isAllTracksEnabled.flow.collect { provider.setTracksEnabled(it) } }
        launch {
            combine(
                combine(mapSettings.isMilitaryOnlyEnabled.flow, mapSettings.aircraftKinds.flow) { m, k -> m to k },
                isolate,
                pinned,
                _listControls.map { it.query.trim() to it.watchedOnly }.distinctUntilChanged(),
                // Nothing else keeps them current while the list is closed
                combine(mapWatches, requestedLabelFields) { w, l -> w to l },
            ) { _, _, _, _, watchesAndLabels -> watchesAndLabels }.collect { (watches, labelFields) ->
                filterWatches = watches
                filterLabelFields = labelFields
                applyFilter()
            }
        }
        // Follow mode moves the camera every frame, idle reports come far more often than a fetch or a save needs
        launch {
            cameraIdle.filterNotNull().sample(VIEWPORT_SAMPLE).collect { (viewport, _) -> provider.onViewport(viewport) }
        }
        launch {
            cameraIdle.filterNotNull().debounce(CAMERA_SAVE_DEBOUNCE).collect { (_, center) ->
                if (mapSettings.isRestoreLastViewEnabled.value()) {
                    mapSettings.lastCamera.update { SavedCamera.from(center) }
                }
            }
        }
    }

    /**
     * Selects [airport], or else the aircraft [filter] selects, instead of what was selected. Without an airport the
     * aircraft [filter] pins join the pins already there, as many as the limit leaves room for. Returns the focus and
     * the request's pinned aircraft, the ones to fit the camera to.
     *
     * Pins are never dropped, and isolation stays for a request of one aircraft. A request for a place or for nothing
     * ends it, isolation would hide that place's traffic.
     */
    private suspend fun show(
        filter: MapOptions.Filter?,
        airport: AirportTarget?,
        keepHold: Boolean = false,
    ): Pair<AircraftHex?, List<AircraftHex>> {
        val filter = filter ?: MapOptions.Filter()
        val focus = filter.selected.firstOrNull()?.uppercase()?.takeIf { airport == null }
        val requested = filter.filtered.map { it.uppercase() }.distinct()
        // The list's filters could hide what was asked for, or the traffic around an airport
        if (focus != null || requested.isNotEmpty() || airport != null) clearListFilters()

        val pinsToFit = if (airport == null && requested.isNotEmpty()) {
            val merged = (pinned.value + requested).distinct().take(MapAircraftProvider.MAX_PINNED)
            if (merged != pinned.value) {
                pinned.value = merged
                provider.pin(merged)
            }
            val pinnedForRequest = requested.filter { it in merged }
            // With none of them pinned, isolating would show only the pins from before
            if (pinnedForRequest.isNotEmpty()) isolate.value = filter.noIsolation != true
            if (pinnedForRequest.size < requested.size) {
                events.emit(NativeMapEvents.PinnedTruncated(requested.size, pinnedForRequest.size))
            }
            pinnedForRequest
        } else {
            if (focus == null) isolate.value = false
            emptyList()
        }
        // Selecting also ends a history that is open and applies the filter
        when {
            airport != null -> setSelection(Selected.Airport(airport))
            focus != null || currentHex != null || mapFrames.replay.value != null ->
                setSelection(focus?.let { Selected.Aircraft(it) }, keepHold = keepHold)
            else -> {
                if (selection.value != null) clearAirportSelection()
                applyFilter()
            }
        }
        return focus to pinsToFit
    }

    /** A map view created before the move runs, e.g. while the map's tab is not shown, starts there instead. */
    private suspend fun moveCamera(camera: MapOptions.Camera) {
        _initialCamera.value = camera
        events.emit(NativeMapEvents.MoveCamera(camera))
    }

    private suspend fun savedCamera(): MapOptions.Camera? {
        if (!mapSettings.isRestoreLastViewEnabled.value()) return null
        return mapSettings.lastCamera.value()?.toCamera()
    }

    private suspend fun cachedCamera(hex: AircraftHex): MapOptions.Camera? =
        aircraftRepo.findByHex(hex)?.location?.let { MapOptions.Camera(it.latitude, it.longitude, FOCUS_ZOOM) }

    private suspend fun fitToCached(hexes: List<AircraftHex>) {
        val cache = aircraftRepo.cache.first()
        fitPositions(hexes.mapNotNull { hex -> cache[hex]?.location?.let { it.latitude to it.longitude } })
    }

    /**
     * With [aroundHistory] the bounds keep clear of that history's overlays, also across the antimeridian; [generation]
     * see [isFitCurrent].
     */
    private suspend fun fitPositions(
        positions: List<Pair<Double, Double>>,
        aroundHistory: MapFrames.Replay? = null,
        generation: Long = 0,
    ) {
        if (positions.isEmpty()) return
        if (positions.size == 1 && aroundHistory == null) {
            moveCamera(MapOptions.Camera(positions[0].first, positions[0].second, FOCUS_ZOOM))
            return
        }
        val south = positions.minOf { it.first }
        val north = positions.maxOf { it.first }
        val west = positions.minOf { it.second }
        val east = positions.maxOf { it.second }
        if (east - west <= 180.0) {
            // Fitting needs the view's size, a map view created before the fit runs starts close to it
            if (aroundHistory == null) {
                _initialCamera.value = MapOptions.Camera((south + north) / 2, (west + east) / 2, zoomToShow(east - west, north - south))
            }
            events.emit(
                NativeMapEvents.FitBounds(
                    south = south,
                    west = west,
                    north = north,
                    east = east,
                    aroundHistory = aroundHistory,
                    generation = generation,
                )
            )
            return
        }
        // Across the antimeridian the short way round is the one through ±180
        val shifted = positions.map { if (it.second < 0) it.second + 360.0 else it.second }
        if (aroundHistory != null) {
            // East past 180 keeps the bounds in one piece
            events.emit(NativeMapEvents.FitBounds(south, shifted.min(), north, shifted.max(), aroundHistory, generation))
            return
        }
        val lonSpan = shifted.max() - shifted.min()
        val center = MapViewport.normalizeLongitude((shifted.max() + shifted.min()) / 2)
        moveCamera(MapOptions.Camera((south + north) / 2, center, zoomToShow(lonSpan, north - south)))
    }

    /** The newest [mapWatches] as [init] collects them. */
    @Volatile
    private var filterWatches = MapWatches()

    /** The newest [requestedLabelFields] as [init] collects them. */
    @Volatile
    private var filterLabelFields: List<String> = emptyList()

    private fun applyFilter() {
        val isolated = if (isolate.value) (pinned.value + listOfNotNull(currentHex)).toSet() else null
        val list = _listControls.value
        provider.setFilter(
            MapAircraftProvider.Filter(
                militaryOnly = mapSettings.isMilitaryOnlyEnabled.valueBlocking,
                isolated = isolated?.takeIf { it.isNotEmpty() },
                query = list.query.trim(),
                watches = filterWatches.takeIf { list.watchedOnly },
                kinds = mapSettings.aircraftKinds.valueBlocking,
                labelFields = filterLabelFields,
            )
        )
    }

    private val cameraIdle = MutableStateFlow<Pair<MapViewport, MapOptions.Camera>?>(null)

    fun onCameraIdle(viewport: MapViewport, center: MapOptions.Camera) {
        // A map view created later, e.g. after a rotation, starts where this one was
        _initialCamera.value = center
        cameraIdle.value = viewport to center
    }

    fun openWebsite() {
        val options = MapOptions(
            filter = MapOptions.Filter(selected = setOfNotNull(currentHex)),
            camera = cameraIdle.value?.second ?: _initialCamera.value,
        )
        webpageTool.open(options.createUrl())
    }

    fun onAircraftTapped(hex: AircraftHex) {
        log(tag) { "onAircraftTapped($hex)" }
        // The editor holds the map until it is done, a tap would open the aircraft sheet under it
        if (_areaDraft.value != null) return
        // The history draws the past, selecting would start the live map over
        mapFrames.replay.value?.let { replay ->
            highlightInHistory(replay, hex)
            return
        }
        if (multiSelect.value) {
            togglePin(hex)
            return
        }
        // Selecting it again would drop the answer and trail that tell where it was last seen
        if (hex == currentHex && state.value?.lastSeenMark?.hex == hex) return
        reselect(hex)
    }

    /** Only a session's own aircraft, the selection and the pins stay as they are. */
    private fun highlightInHistory(replay: MapFrames.Replay, hex: AircraftHex) {
        if (isFullFlightLoading(replay)) return
        val key = hex.uppercase()
        if (key == replay.hex || key !in replay.snapshot.value.tracks) return
        log(tag) { "highlightInHistory($key)" }
        changeHighlight(replay, key)
    }

    /** Every highlight change in a history; a graph seek's leg was the aircraft highlighted before. */
    private fun changeHighlight(replay: MapFrames.Replay, hex: AircraftHex?) {
        statsGraphSeek.value = null
        mapFrames.highlight(replay, hex)
    }

    private fun togglePin(hex: AircraftHex) {
        val current = pinned.value
        val next = if (hex in current) current - hex else (current + hex).take(MapAircraftProvider.MAX_PINNED)
        pinned.value = next
        if (next.isEmpty() && currentHex == null) isolate.value = false
        provider.pin(next)
    }

    /** Also while pinning: an airport is no pin, the pins stay. */
    fun onAirportTapped(target: AirportTarget) {
        log(tag) { "onAirportTapped($target)" }
        if (_areaDraft.value != null) return
        if (mapFrames.replay.value != null) return
        // The selected airport is drawn as it was found, tapping it again keeps its sheet as it is
        val selected = selection.value as? Selected.Airport
        if (selected != null && (target == selected.target || target == _airportSheet.value?.best)) return
        setSelection(Selected.Airport(target))
    }

    fun onWatchZoneTapped(id: WatchId) {
        log(tag) { "onWatchZoneTapped($id)" }
        if (_areaDraft.value != null) return
        if (mapFrames.replay.value != null) return
        openWatch(id)
    }

    fun onMapTapped() {
        if (_areaDraft.value != null) return
        // Looking around the history's track must not end it, only clears its highlight
        mapFrames.replay.value?.let { replay ->
            if (replay.hex != null && !isFullFlightLoading(replay)) {
                changeHighlight(replay, null)
                follow.value = false
            }
            return
        }
        when {
            selection.value is Selected.Airport -> select(null)
            !multiSelect.value && currentHex != null -> select(null)
        }
    }

    /**
     * [docked] where the list stays beside the map: it lists what the map shows, so the aircraft is already in
     * view, and moving the map would change the list under the finger.
     */
    fun onSidebarAircraftClicked(hex: AircraftHex, docked: Boolean) = launch {
        if (_areaDraft.value != null) return@launch
        if (multiSelect.value) {
            if (mapFrames.replay.value == null) togglePin(hex)
            return@launch
        }
        reselect(hex)
        if (docked) return@launch
        _isSidebarOpen.value = false
        val plane = frames.replayCache.lastOrNull()?.onScreen?.firstOrNull { it.hex == hex } ?: return@launch
        events.emit(NativeMapEvents.MoveCamera(MapOptions.Camera(plane.latitude, plane.longitude, FOCUS_ZOOM), keepZoom = true))
    }

    /** Toggles the pin like a tap in Multi-select, leaving the selection, the camera and the list as they are. */
    fun onSidebarAircraftLongClicked(hex: AircraftHex) {
        log(tag) { "onSidebarAircraftLongClicked($hex)" }
        if (_areaDraft.value != null) return
        if (mapFrames.replay.value != null) return
        togglePin(hex)
    }

    fun deselect() = select(null)

    /**
     * While a history opens, see [historyOpening], Back only stops that, as [historyBack] does. Otherwise back to the
     * airport of [flightReturn] or the aircraft of [airportReturn], or else the selection ends.
     */
    fun onBack() {
        if (mapFrames.opening.value) return historyBack()
        flightReturn?.let { return backToAirport(it) }
        val back = airportReturn ?: return deselect()
        log(tag) { "onBack(): back to ${back.hex}" }
        select(back.hex)
        returnedDetails.value = back.details
        // Following centers on the aircraft by itself
        if (back.follow) {
            startFollow(back.hex, FOLLOW_FRAME_WAIT)
        } else if (back.camera != null) {
            launch { moveCamera(back.camera) }
        }
    }

    /** The airport as it was, its flights as they were, the map where it was. */
    private fun backToAirport(back: FlightReturn) {
        log(tag) { "onBack(): back to ${back.details.best.code}" }
        setSelection(back.airport, restored = back.details)
        launch {
            back.camera?.let { moveCamera(it) }
            events.emit(NativeMapEvents.ExpandSheet(back.airport, back.listPosition))
        }
    }

    private fun select(hex: AircraftHex?) = setSelection(hex?.uppercase()?.let { Selected.Aircraft(it) })

    /** The aircraft [flightReturn] belongs to, selected again, is still that aircraft: Back still returns. */
    private fun reselect(hex: AircraftHex) {
        val next = hex.uppercase()
        val back = flightReturn?.takeIf { it.hex == next && currentHex == next }
            ?: return select(next)
        setSelection(Selected.Aircraft(next), holdFlightsOf = back.flightsAirportId, flightReturn = back)
    }

    /**
     * [restored] replaces what the airport [next] itself knows, it is only looked up again while still looking up.
     * [holdFlightsOf] keeps that airport's flights for [flightReturn], see [AirportSheetFlights.hold].
     */
    private fun setSelection(
        next: Selected?,
        restored: AirportDetailsState? = null,
        holdFlightsOf: String? = null,
        flightReturn: FlightReturn? = null,
        /** An opening holds the map already: the history shown ends behind it, the map stays held. */
        keepHold: Boolean = false,
    ) {
        cancelFlightReplay()
        historyJob?.cancel()
        autoReplayJob?.cancel()
        historyFit?.cancel()
        dropFullFlight()
        if (keepHold) mapFrames.closeBehindHold() else mapFrames.close()
        resetSelectionContext(holdFlightsOf, flightReturn)
        val hex = (next as? Selected.Aircraft)?.hex
        assignSelection(next, restored)
        if (hex == null) follow.value = false
        // Otherwise the next aircraft tapped would hide all others without any visible reason
        if (hex == null && pinned.value.isEmpty()) isolate.value = false
        applyFilter()
        if (next is Selected.Airport && restored?.lookingUp != false) lookUpAirport(next)
    }

    /** What a selection change resets beside the selection itself, see [setSelection]. Doesn't block. */
    private fun resetSelectionContext(holdFlightsOf: String? = null, flightReturn: FlightReturn? = null) {
        areaSession = null
        turnStatsOff()
        airportLookup?.cancel()
        airportReturn = null
        this.flightReturn = flightReturn
        returnedDetails.value = null
        if (holdFlightsOf != null) airportSheetFlights.hold(holdFlightsOf) else airportSheetFlights.release()
    }

    /** [next] as the selection, see [setSelection]. Doesn't block. */
    private fun assignSelection(next: Selected?, restored: AirportDetailsState? = null) {
        selection.value = next
        _airportSheet.value = (next as? Selected.Airport)?.let { restored ?: AirportDetailsState.of(it.target) }
        airportSheetFlights.sync()
        selectionGeneration = provider.select((next as? Selected.Aircraft)?.hex)
    }

    /**
     * [key]'s checked opening passed and publishes now, in one step with this, see [MapFrames.publish]: [key] selected
     * as [setSelection] does, the history it replaces ended by the publish and the opening's own work left running.
     * Doesn't block and doesn't read settings, the filter is applied once it opened. [key] selected already keeps what
     * [reselect] keeps, also the way back to an airport.
     */
    private fun commitCheckedOpening(key: AircraftHex) {
        autoReplayJob?.cancel()
        historyFit?.cancel()
        dropFullFlight()
        areaSession = null
        turnStatsOff()
        if (currentHex != key) {
            resetSelectionContext()
            assignSelection(Selected.Aircraft(key))
        }
    }

    /** Only for [selected], a result arriving after another selection is dropped. */
    private fun lookUpAirport(selected: Selected.Airport) {
        val target = selected.target as? AirportTarget.Partial ?: return
        airportLookup = vmScope.launch {
            val details = lookUpAirportDetails(target, airportRepo)
            _airportSheet.update { if (selection.value === selected) details else it }
            airportSheetFlights.sync()
        }
    }

    /** Without touching the aircraft side, nothing of it is selected. */
    private fun clearAirportSelection() {
        airportLookup?.cancel()
        airportReturn = null
        flightReturn = null
        airportSheetFlights.release()
        selection.value = null
        _airportSheet.value = null
        airportSheetFlights.sync()
    }

    /** A field the server doesn't allow opens the upgrade and keeps its stored choice. */
    fun toggleLabelField(field: MapLabelField) = launch {
        if (field.isPro) {
            val access = labelFieldAccess.first() ?: return@launch
            if (field !in access) {
                goUpgrade()
                return@launch
            }
        }
        val current = mapSettings.labelFields.first().isEnabled(field)
        mapSettings.setLabelField(field, !current)
    }

    fun toggleAllTracks() {
        mapSettings.isAllTracksEnabled.valueBlocking = !mapSettings.isAllTracksEnabled.valueBlocking
    }

    /** Without Pro this opens the upgrade and keeps the stored choice. */
    fun togglePredictedPath() = launch {
        if (!isProSettled.first()) {
            goUpgrade()
            return@launch
        }
        mapSettings.isPredictedPathEnabled.update { !it }
    }

    fun toggleMilitaryOnly() {
        mapSettings.isMilitaryOnlyEnabled.valueBlocking = !mapSettings.isMilitaryOnlyEnabled.valueBlocking
    }

    fun toggleAircraftKind(kind: AircraftKind) = launch {
        mapSettings.toggleAircraftKind(kind)
    }

    fun showAllAircraftKinds() = launch {
        mapSettings.showAllAircraftKinds()
    }

    fun toggleMilitaryHighlight() {
        mapSettings.isMilitaryHighlightEnabled.valueBlocking = !mapSettings.isMilitaryHighlightEnabled.valueBlocking
    }

    fun toggleWatchHighlight() {
        mapSettings.isWatchHighlightEnabled.valueBlocking = !mapSettings.isWatchHighlightEnabled.valueBlocking
    }

    /** A locked overlay opens the upgrade and keeps its stored choice. */
    fun toggleOverlay(id: String) = launch {
        if (overlayOptions(overlayRepo.state.value, emptySet()).firstOrNull { it.id == id }?.locked == true) {
            goUpgrade()
            return@launch
        }
        mapSettings.setOverlayEnabled(id, id !in mapSettings.enabledOverlays.value())
    }

    /** Flips with every request, so it is kept out of [State]. */
    val viewingAttempt: StateFlow<Boolean> = aircraftRepo.viewingAttempt

    fun retryViewing() {
        log(tag) { "retryViewing()" }
        aircraftRepo.retryViewing()
    }

    private var followJumpJob: Job? = null

    fun toggleFollow() {
        if (follow.value) {
            followJumpJob?.cancel()
            follow.value = false
            return
        }
        // A replay follows only its highlighted aircraft, also without a selection, never the live one
        val replay = mapFrames.replay.value
        val hex = (if (replay != null) replay.hex else currentHex) ?: return
        startFollow(hex, FOLLOW_FRAME_WAIT)
    }

    /**
     * Decides on the first frame of [hex] within [frameWait]. With [untilAnswered], for an aircraft just selected,
     * only on one that knows something of it: until the server answered, the provider's frames read as an aircraft
     * that is nowhere.
     */
    private fun startFollow(hex: AircraftHex, frameWait: Duration, untilAnswered: Boolean = false) {
        followJumpJob?.cancel()
        follow.value = true
        if (mapFrames.replay.value != null) return
        followJumpJob = vmScope.launch {
            val frame = withTimeoutOrNull(frameWait) {
                frames.first { frame ->
                    frame.selectedHex == hex && frame.replay == null && (
                        !untilAnswered || frame.selected != null || frame.selectedSighting() != null ||
                            frame.selectedMissing == hex
                        )
                }
            } ?: return@launch
            val drawn = frame.selected
            if (drawn != null) {
                // From far out the followed aircraft is lost among the others
                val zoom = (cameraIdle.value?.second ?: _initialCamera.value)?.zoom ?: return@launch
                if (zoom >= FOCUS_ZOOM) return@launch
                val followed = selection.value as? Selected.Aircraft
                if (!follow.value || followed?.hex != hex || mapFrames.replay.value != null) return@launch
                events.emit(
                    NativeMapEvents.MoveCamera(
                        MapOptions.Camera(drawn.latitude, drawn.longitude, FOCUS_ZOOM),
                        followJumpOf = followed,
                        zoomAtLeast = true,
                    )
                )
                return@launch
            }
            // Nothing to follow on the map: off to where it was last seen, following resumes once it shows up again
            val sighting = newestSighting(frame.selectedSighting(), aircraftRepo.findByHex(hex)?.sighting())
                ?: return@launch
            val followed = selection.value as? Selected.Aircraft
            if (!follow.value || followed?.hex != hex || mapFrames.replay.value != null) return@launch
            val zoom = maxOf(cameraIdle.value?.second?.zoom ?: FOCUS_ZOOM, FOCUS_ZOOM)
            events.emit(
                NativeMapEvents.MoveCamera(
                    MapOptions.Camera(sighting.latitude, sighting.longitude, zoom),
                    followJumpOf = followed,
                )
            )
        }
    }

    /** Whether a follow jump to [of] that the screen held back may still move the camera. */
    fun isFollowJumpCurrent(of: Selected.Aircraft): Boolean =
        follow.value && selection.value === of && mapFrames.replay.value == null

    /** Followed right after being selected, with its sheet at the peek. */
    private fun followSelected(hex: AircraftHex, replayAt: Long? = null, window: MapOptions.ReplayWindow? = null) {
        val selected = selection.value as? Selected.Aircraft ?: return
        if (selected.hex != hex) return
        startFollow(hex, FOLLOW_ANSWER_WAIT, untilAnswered = true)
        when {
            window != null -> replayWindow(selected, window)
            replayAt != null -> replayWhenNotLive(selected, replayAt)
        }
        launch { events.emit(NativeMapEvents.PeekSheet(selected)) }
    }

    /** Opens [selected]'s history at [window], live or not, and says so when it can't. */
    private fun replayWindow(selected: Selected.Aircraft, window: MapOptions.ReplayWindow) {
        autoReplayJob?.cancel()
        // Cancelled by the selection, but startHistory opens nothing while it is still active
        val cancelled = historyJob
        autoReplayJob = vmScope.launch {
            cancelled?.join()
            if (selection.value !== selected) return@launch
            val access = accessRepo.state.value
            if (access?.offersHistoryTracks != true) {
                if (access?.hasHistoryTracks == true) goUpgrade()
                return@launch
            }
            log(tag) { "replayWindow(): opening the history of ${selected.hex} at $window" }
            startHistory(
                selected.hex,
                announced = true,
                target = AircraftSource.Opening.Target.Nearest(window.from, window.until),
                scope = this,
            )
        }
    }

    /**
     * Opens [selected]'s history at [replayAt] once the answer for this selection leaves it out, within the wait a
     * follow gives the answer. Quietly: a history that is locked, fails or is empty leaves the sheet as it is.
     */
    private fun replayWhenNotLive(selected: Selected.Aircraft, replayAt: Long) {
        autoReplayJob?.cancel()
        // The shared frames replay the newest one, it can belong to an earlier selection of the same aircraft
        val generation = selectionGeneration
        autoReplayJob = vmScope.launch {
            val frame = withTimeoutOrNull(FOLLOW_ANSWER_WAIT) {
                frames.first { frame ->
                    frame.selectionGeneration == generation && frame.selectionAnswered &&
                        frame.selectedHex == selected.hex && frame.replay == null &&
                        (frame.selected != null || frame.selectedMissing == selected.hex)
                }
            } ?: return@launch
            if (frame.selected != null || selection.value !== selected) return@launch
            if (accessRepo.state.value?.offersHistoryTracks != true) return@launch
            log(tag) { "replayWhenNotLive(): ${selected.hex} is not live, opening its history at $replayAt" }
            // A child, so whatever cancels the wait also drops the loading
            startHistory(
                selected.hex,
                announced = false,
                target = AircraftSource.Opening.Target.At(replayAt, otherwise = AircraftSource.Opening.Target.Newest),
                scope = this,
            )
        }
    }

    /** The reference for how long ago the selection was seen, the device clock may be off. */
    fun serverNowMillis(): Long = serverClock.now().toEpochMilli()

    fun toggleMultiSelect() {
        multiSelect.value = !multiSelect.value
    }

    fun toggleIsolate() {
        isolate.value = !isolate.value
    }

    fun clearPinned() {
        pinned.value = emptyList()
        provider.pin(emptyList())
        isolate.value = false
    }

    fun setListQuery(query: String) {
        _listControls.update { it.copy(query = query) }
    }

    fun toggleListWatchedOnly() {
        _listControls.update { it.copy(watchedOnly = !it.watchedOnly) }
    }

    /** Choosing the current field again reverses its direction. */
    fun setListSort(field: MapSidebarData.SortField) {
        _listControls.update {
            if (it.sort == field) it.copy(ascending = !it.ascending) else it.copy(sort = field, ascending = true)
        }
    }

    /** Clears the search and the watched filter, Military-only and Isolate stay. */
    fun clearListFilters() {
        _listControls.update { it.copy(query = "", watchedOnly = false) }
    }

    /** Also clears Military-only, the chosen kinds and Isolate, everything the list offers to filter by. */
    fun clearAllListFilters() {
        clearListFilters()
        mapSettings.isMilitaryOnlyEnabled.valueBlocking = false
        showAllAircraftKinds()
        isolate.value = false
    }

    fun toggleSidebar() {
        // The list shows live aircraft, none of which are drawn during the history
        if (mapFrames.replay.value != null || _areaDraft.value != null) return
        _isSidebarOpen.value = !_isSidebarOpen.value
    }

    fun closeSidebar() {
        _isSidebarOpen.value = false
    }

    fun goToMyLocation() = launch {
        log(tag) { "goToMyLocation()" }
        if (!Permission.ACCESS_COARSE_LOCATION.isGranted(context)) {
            events.emit(NativeMapEvents.RequestLocationPermission)
            return@launch
        }

        val loc = locationManager2.currentLocation(10.seconds)
        if (loc == null) {
            log(tag, INFO) { "goToMyLocation(): Location unavailable" }
            events.emit(NativeMapEvents.LocationUnavailable)
            return@launch
        }
        myLocation.value = loc.latitude to loc.longitude
        follow.value = false
        events.emit(NativeMapEvents.MoveCamera(MapOptions.Camera(loc.latitude, loc.longitude, MY_LOCATION_ZOOM)))
    }

    fun reset() = launch {
        log(tag) { "reset()" }
        clearPinned()
        select(null)
        events.emit(NativeMapEvents.MoveCamera(DEFAULT_CAMERA))
    }

    fun onOpenUrl(url: String) = webpageTool.open(url)

    fun shareAircraft(details: MapAircraftDetails) = launch {
        val link = AirplanesLive.aircraftUrl(details.hex)
        val name = details.callsign ?: details.registration
        val extras = listOfNotNull(details.registration.takeIf { it != name }, details.icaoType)
        val text = when {
            name == null -> context.getString(R.string.map_aircraft_details_share_text_unnamed, link)
            extras.isEmpty() -> context.getString(R.string.map_aircraft_details_share_text, name, link)
            else -> context.getString(
                R.string.map_aircraft_details_share_text,
                context.getString(
                    R.string.map_aircraft_share_name_with_details_x,
                    name,
                    extras.joinToString(context.getString(R.string.common_list_separator)),
                ),
                link,
            )
        }
        events.emit(NativeMapEvents.ShareAircraft(text))
    }

    /** Every opening asks again, each answer counts against the viewing allowance. Also replays the pins. */
    fun openHistory() {
        cancelFlightReplay()
        // Only the wait for the answer, a history it is already loading is the one asked for
        if (historyJob?.isActive != true) autoReplayJob?.cancel()
        val hex = currentHex ?: return
        val access = accessRepo.state.value
        if (access?.offersHistoryTracks != true) {
            if (access?.hasHistoryTracks == true) goUpgrade()
            return
        }
        startHistory(hex, announced = true, pins = pinned.value)
    }

    /**
     * Only [announced] says when the history can't be shown. Opens at [target] ([held] was made with its own), with
     * [pins] replayed along, see [AircraftSource]. [notOpened] runs once it ended empty, failed or dropped, after the
     * map is no longer held.
     */
    private fun startHistory(
        hex: AircraftHex,
        announced: Boolean,
        target: AircraftSource.Opening.Target = AircraftSource.Opening.Target.Newest,
        scope: CoroutineScope = vmScope,
        pins: List<AircraftHex> = emptyList(),
        held: HeldOpening? = null,
        notOpened: (() -> Unit)? = null,
    ) {
        cancelFlightReplay()
        if (historyJob?.isActive == true || mapFrames.replay.value != null) {
            held?.let { mapFrames.release(it.hold) }
            return
        }
        suspend fun announce(event: NativeMapEvents) {
            if (announced) events.emit(event)
        }
        val loading = HistoryLoading(hex)
        historyLoading.value = loading
        historyJob = scope.launch {
            try {
                val viewing = provider.state.value as? AircraftRepo.MapViewingState.Waiting
                if (viewing?.reason is AircraftRepo.ViewingState.Reason.Exhausted) {
                    held?.let { mapFrames.release(it.hold) }
                    announce(NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
                    return@launch
                }
                val zone = ZoneId.systemDefault()
                val source = held?.source
                    ?: aircraftSources.create(listOf(hex) + pins, hex, aircraftHistoryWindow(serverClock.now()), zone)
                val hold = held?.hold ?: mapFrames.holdOpening(source, HISTORY_TIMEOUT, target)
                val replay = when (val opening = openAircraftSession(mapFrames, source, hex, HISTORY_TIMEOUT, hold = hold)) {
                    AircraftSessionOpening.Dropped -> {
                        notOpened?.invoke()
                        return@launch
                    }

                    AircraftSessionOpening.Empty -> {
                        announce(NativeMapEvents.HistoryEmpty)
                        notOpened?.invoke()
                        return@launch
                    }

                    is AircraftSessionOpening.Failed -> {
                        log(tag, WARN) { "History of $hex failed: ${source.problem.value}" }
                        announce(NativeMapEvents.HistoryUnavailable(opening.reason))
                        if (opening.reason == NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS) {
                            this@NativeMapViewModel.launch { accessRepo.refreshThrottled("history-restricted") }
                        }
                        notOpened?.invoke()
                        return@launch
                    }

                    is AircraftSessionOpening.Opened -> opening.replay.also { watchHistoryProblems(it, source) }
                }
                log(tag, INFO) { "History of $hex opened on ${replay.state.value.day}" }
                follow.value = false
                _isSidebarOpen.value = false
                fitHistory(replay)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(tag, WARN) { "History of $hex failed: ${e.asLog()}" }
                val reason = when ((e as? ServerApiException)?.code) {
                    ServerCodes.TIER_RESTRICTED -> NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS
                    ServerCodes.DAILY_ALLOWANCE_EXHAUSTED -> NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED
                    ServerCodes.APP_UPDATE_REQUIRED -> NativeMapEvents.HistoryUnavailable.Reason.UPDATE_REQUIRED
                    else -> NativeMapEvents.HistoryUnavailable.Reason.FAILED
                }
                announce(NativeMapEvents.HistoryUnavailable(reason))
                // The access state said feeder, the server disagrees: it is out of date
                if (reason == NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS) {
                    this@NativeMapViewModel.launch { accessRepo.refreshThrottled("history-restricted") }
                }
                notOpened?.invoke()
            } finally {
                historyLoading.compareAndSet(loading, null)
            }
        }
    }

    /** An aircraft's opening that holds the map already, see [openWindowReplay]. */
    private class HeldOpening(val source: AircraftSource, val hold: MapFrames.Hold<AircraftSource.Opening?>)

    /**
     * Opens the requested aircraft's history at its [MapOptions.ReplayWindow] through history tracks: the opening holds
     * the map before the selection changes, so neither live polling nor the history shown before runs in between.
     * False for any other request, and without history tracks offered: the request is then shown like any other.
     */
    private suspend fun openWindowReplay(options: MapOptions): Boolean {
        val window = options.replayWindow ?: return false
        val focus = options.filter?.selected?.firstOrNull()?.uppercase()
        if (!options.follow || focus == null || options.airport != null) return false
        if (accessRepo.state.value?.offersHistoryTracks != true) return false
        // Said without loading anything; the request is done, the map stays as it was
        val viewing = provider.state.value as? AircraftRepo.MapViewingState.Waiting
        if (viewing?.reason is AircraftRepo.ViewingState.Reason.Exhausted) {
            log(tag) { "openWindowReplay(): $focus, the viewing allowance is used up" }
            events.emit(NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
            return true
        }
        log(tag) { "openWindowReplay(): $focus at $window" }
        autoReplayJob?.cancel()
        follow.value = false
        val source = aircraftSources.create(listOf(focus), focus, aircraftHistoryWindow(serverClock.now()), ZoneId.systemDefault())
        val target = AircraftSource.Opening.Target.Nearest(window.from, window.until)
        val held = HeldOpening(source, mapFrames.holdOpening(source, HISTORY_TIMEOUT, target))
        // On Main with the editor's state, so an editor about to open can't come up over the request
        withContext(dispatcherProvider.Main) {
            dropAreaDraft()
            show(options.filter, options.airport, keepHold = true)
        }
        val selected = selection.value as? Selected.Aircraft
        if (selected?.hex != focus) {
            mapFrames.release(held.hold)
            return true
        }
        options.camera?.let { moveCamera(it) }
        launch { events.emit(NativeMapEvents.PeekSheet(selected)) }
        autoReplayJob = vmScope.launch {
            startHistory(
                focus,
                announced = true,
                scope = this,
                held = held,
                // Without a history to show, followed like any other request
                notOpened = { if (selection.value === selected) startFollow(focus, FOLLOW_ANSWER_WAIT, untilAnswered = true) },
            )
        }
        return true
    }

    /**
     * [hex]'s history paused at [at], once its positions in [range] pass [check], the flight list's point check, see
     * [openAircraftSessionChecked]. Replaces an opening or a history shown, which stays behind the hold until this one
     * opens. The pins are replayed along and stay pinned, isolation and the list's filters stay too; [hex] is selected
     * only once it opens.
     */
    internal suspend fun openAircraftHistory(
        hex: AircraftHex,
        at: Long,
        range: LongRange,
        check: suspend (List<TrailPoint>) -> Boolean,
    ): CheckedSessionOpening {
        val access = accessRepo.state.value
        if (access?.offersHistoryTracks != true) {
            val reason = if (access?.hasHistoryTracks == true) {
                NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS
            } else {
                NativeMapEvents.HistoryUnavailable.Reason.FAILED
            }
            return CheckedSessionOpening.NotEstablished(reason)
        }
        val key = hex.uppercase()
        val viewing = provider.state.value as? AircraftRepo.MapViewingState.Waiting
        // Also when only a history page ran into the limit, the live map never asked since
        if (viewing?.reason is AircraftRepo.ViewingState.Reason.Exhausted || requestCoordinator.holdsAllowance(Bucket.VIEWING)) {
            log(tag) { "openAircraftHistory(): $key, the viewing allowance is used up" }
            return CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED)
        }
        // The allowance check can suspend: a caller cancelled meanwhile, e.g. a replaced flight row, installs nothing
        currentCoroutineContext().ensureActive()
        log(tag) { "openAircraftHistory($key at $at, $range)" }
        val source = aircraftSources.create(listOf(key) + pinned.value, key, aircraftHistoryWindow(serverClock.now()), ZoneId.systemDefault())
        val replaced = historyJob
        // Started at once, so its hold keeps the map before what it replaces unwinds
        val opening = vmScope.async(start = CoroutineStart.UNDISPATCHED) {
            val result = openAircraftSessionChecked(
                frames = mapFrames,
                source = source,
                highlight = key,
                timeout = HISTORY_TIMEOUT,
                at = at,
                range = range,
                check = check,
                onPassed = { commitCheckedOpening(key) },
            )
            if (result is CheckedSessionOpening.Opened) {
                val replay = result.replay
                log(tag, INFO) { "History of $key opened at $at on ${replay.state.value.day}" }
                applyFilter()
                watchHistoryProblems(replay, source)
                follow.value = false
                _isSidebarOpen.value = false
                fitHistory(replay)
            }
            if (result == CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS)) {
                this@NativeMapViewModel.launch { accessRepo.refreshThrottled("history-restricted") }
            }
            result
        }
        replaced?.cancel()
        autoReplayJob?.cancel()
        // A Full flight shown keeps its way back to its area until this one opens
        if (fullFlight?.job?.isActive == true) dropFullFlight()
        historyJob = opening
        return try {
            opening.await()
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) opening.cancel()
            currentCoroutineContext().ensureActive()
            CheckedSessionOpening.Dropped
        }
    }

    /** The pinned aircraft without a selection, from an hour before now on, nothing highlighted. */
    fun openPinnedHistory() {
        val pins = pinned.value
        if (selection.value != null || pins.isEmpty()) return
        val access = accessRepo.state.value
        if (access?.offersHistoryTracks != true) {
            if (access?.hasHistoryTracks == true) goUpgrade()
            return
        }
        if (historyJob?.isActive == true || mapFrames.replay.value != null) return
        historyJob = vmScope.launch {
            val viewing = provider.state.value as? AircraftRepo.MapViewingState.Waiting
            if (viewing?.reason is AircraftRepo.ViewingState.Reason.Exhausted) {
                events.emit(NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
                return@launch
            }
            val zone = ZoneId.systemDefault()
            val now = serverClock.now()
            val window = aircraftHistoryWindow(now)
            val source = aircraftSources.create(pins, highlight = null, window, zone)
            val cursor = pinnedHistoryStart(now.toEpochMilli(), zone).coerceIn(window.from, window.until - 1)
            val replay = mapFrames.publish(zone, window.from, window.until, cursor, source.snapshot(null), source = source)
            log(tag, INFO) { "History of ${pins.size} pinned opened on ${replay.state.value.day}" }
            watchHistoryProblems(replay, source)
            follow.value = false
            _isSidebarOpen.value = false
            fitHistory(replay)
        }
    }

    /** The area replay shown or returned to, see [openAreaReplay]. */
    private var areaSession: AreaSession? = null

    /**
     * A location watch's area over the kept days, opened on [request]'s local day and paused at its picked hour with
     * nothing highlighted. Keeps the selection and the pins, the live map never shows while it opens.
     */
    private suspend fun openAreaReplay(request: MapOptions.AreaReplay) {
        log(tag) { "openAreaReplay(${request.localId} at ${request.at})" }
        // A request that can't open leaves what is shown or opening as it is, also a Full flight's way back
        val access = accessRepo.state.value
        if (access?.offersHistoryAreaTracks != true) {
            if (access?.hasHistoryAreaTracks == true) goUpgrade()
            return
        }
        val viewing = provider.state.value as? AircraftRepo.MapViewingState.Waiting
        // Also when only a history page ran into the limit, the live map never asked since
        if (viewing?.reason is AircraftRepo.ViewingState.Reason.Exhausted || requestCoordinator.holdsAllowance(Bucket.VIEWING)) {
            log(tag) { "openAreaReplay(): the viewing allowance is used up" }
            events.emit(NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
            return
        }
        val zone = request.zoneId
        val window = areaReplayWindow(request.at, serverClock.now().toEpochMilli())
        if (window == null) {
            log(tag, WARN) { "openAreaReplay(): ${request.at} is no longer kept" }
            events.emit(NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.OUT_OF_RANGE))
            return
        }
        // Replaced by this one: a Full flight still loading no longer goes back to its area
        val replacedFullFlight = fullFlight
        fullFlight = null
        // Ends an opening's hold, which drops that opening
        val hold = mapFrames.hold()
        try {
            replacedFullFlight?.job?.cancel()
            autoReplayJob?.cancel()
            historyJob?.cancel()
            historyFit?.cancel()
            follow.value = false
            // On Main with the editor's state, so an editor about to open can't come up over the request
            withContext(dispatcherProvider.Main) { dropAreaDraft() }
            val source = watchAreaSources.create(request.identity, zone, window)
            val replay = mapFrames.publish(zone, window.from, window.until, request.at, source.snapshot(null), source = source)
            areaSession = AreaSession(replay, request.circle)
            log(tag, INFO) { "Area of ${request.localId} opened on ${replay.state.value.day}" }
            _isSidebarOpen.value = false
            watchHistoryProblems(replay, source) { it.areaUnavailableReason() }
            fitHistory(replay)
        } finally {
            mapFrames.release(hold)
        }
    }

    /**
     * An area replay's highlighted aircraft opened on its own, and what Back from it restores: the area's [day],
     * [cursor] and [highlight] as they were at the tap, and the [camera].
     */
    private class FullFlight(
        val area: AreaSession,
        val camera: MapOptions.Camera?,
        val day: LocalDate,
        val cursor: Long,
        val highlight: AircraftHex?,
    ) {
        var job: Job? = null
    }

    private var fullFlight: FullFlight? = null

    private fun dropFullFlight() {
        fullFlight?.job?.cancel()
        fullFlight = null
    }

    /** While a Full flight loads, the area replay it returns to stays as it was left: its commands are ignored. */
    private fun isFullFlightLoading(replay: MapFrames.Replay): Boolean {
        val back = fullFlight ?: return false
        return back.job?.isActive == true && back.area.replay === replay
    }

    /**
     * The area replay's highlighted aircraft with all of its positions over the days the history keeps, not only those in
     * the circle, opened at the area's cursor or the nearest position. The area replay waits paused, Back returns to it
     * and to [currentCamera]. Idle reports lag behind the camera, so the map's own is passed in, null while it isn't
     * ready.
     */
    fun openFullFlight(currentCamera: MapOptions.Camera?) {
        val area = areaSession?.takeIf { mapFrames.replay.value === it.replay } ?: return
        val replay = area.replay
        val hex = replay.hex ?: return
        if (fullFlight?.job?.isActive == true) return
        log(tag) { "openFullFlight($hex)" }
        // Part of the area replay, opened through history tracks. The chip goes by the same, see
        // HistoryView.fullFlightOffered
        val access = accessRepo.state.value
        if (!access.listsFullFlight) return
        if (access?.offersHistoryAreaTracks != true) {
            goUpgrade()
            return
        }
        // Stops where it is drawn, so it is returned to as it was left
        if (replay.state.value.playing) mapFrames.setPlaying(replay, false)
        follow.value = false
        val left = replay.state.value
        val back = FullFlight(
            area = area,
            camera = currentCamera ?: cameraIdle.value?.second ?: _initialCamera.value,
            day = left.day,
            cursor = left.cursor,
            highlight = hex,
        )
        fullFlight = back
        back.job = vmScope.launch {
            val opening = try {
                val source = aircraftSources.create(listOf(hex), hex, aircraftHistoryWindow(serverClock.now()), replay.zone)
                openAircraftSession(
                    frames = mapFrames,
                    source = source,
                    highlight = hex,
                    timeout = HISTORY_TIMEOUT,
                    target = AircraftSource.Opening.Target.At(
                        left.cursor,
                        otherwise = AircraftSource.Opening.Target.Nearest(left.cursor, left.cursor + 1),
                    ),
                    returnTo = MapFrames.ReturnTarget.Session(replay),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(tag, WARN) { "Full flight of $hex failed: ${e.asLog()}" }
                val reason = when ((e as? ServerApiException)?.code) {
                    ServerCodes.TIER_RESTRICTED -> NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS
                    ServerCodes.DAILY_ALLOWANCE_EXHAUSTED -> NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED
                    ServerCodes.APP_UPDATE_REQUIRED -> NativeMapEvents.HistoryUnavailable.Reason.UPDATE_REQUIRED
                    else -> NativeMapEvents.HistoryUnavailable.Reason.FAILED
                }
                AircraftSessionOpening.Failed(reason)
            }
            when (opening) {
                is AircraftSessionOpening.Opened -> {
                    log(tag, INFO) { "Full flight of $hex opened on ${opening.replay.state.value.day}" }
                    watchHistoryProblems(opening.replay, opening.replay.source)
                    fitHistory(opening.replay)
                }

                AircraftSessionOpening.Empty -> {
                    events.emit(NativeMapEvents.HistoryEmpty)
                    backToArea(back)
                }

                is AircraftSessionOpening.Failed -> {
                    events.emit(NativeMapEvents.HistoryUnavailable(opening.reason))
                    if (opening.reason == NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS) {
                        this@NativeMapViewModel.launch { accessRepo.refreshThrottled("history-restricted") }
                    }
                    backToArea(back)
                }

                AircraftSessionOpening.Dropped -> backToArea(back)
            }
        }
    }

    /** The area replay [back] was opened from, paused as it was left, and the camera it had. Never the live map. */
    private fun backToArea(back: FullFlight) {
        if (fullFlight !== back) return
        log(tag) { "backToArea()" }
        fullFlight = null
        historyFit?.cancel()
        val area = back.area.replay
        // Restored before it shows again, so it comes back as it was left
        mapFrames.restore(area, back.day, back.cursor)
        if (area.hex != back.highlight) changeHighlight(area, back.highlight)
        mapFrames.replay.value
            ?.takeIf { (it.returnTo as? MapFrames.ReturnTarget.Session)?.replay === area }
            ?.let { mapFrames.leave(it) }
        turnStatsOff()
        follow.value = false
        back.camera?.let { launch { moveCamera(it) } }
    }

    /**
     * Back in a replay: from a Full flight, also one still loading, to its area replay, otherwise to the live map. A
     * history still opening only stops opening, also one over a Full flight shown, which stays.
     */
    fun historyBack() {
        val back = fullFlight
        if (mapFrames.opening.value && back?.job?.isActive != true) {
            cancelOpening()
            return
        }
        if (back == null) {
            closeHistory()
            return
        }
        back.job?.cancel()
        backToArea(back)
    }

    /**
     * The map shows again what the opening held, the selection and following stay as they were. An opening that
     * published its history since Back saw it loading has that history closed instead.
     */
    private fun cancelOpening() {
        log(tag) { "cancelOpening()" }
        when (mapFrames.backFromOpening()) {
            MapFrames.OpeningBack.RELEASED -> {
                historyJob?.cancel()
                autoReplayJob?.cancel()
                historyFit?.cancel()
            }

            MapFrames.OpeningBack.CLOSED -> closeHistory()
            MapFrames.OpeningBack.NONE -> Unit
        }
    }

    /** Where [circle] shows whole, for a map view created before the fit runs. */
    private fun circleCamera(circle: AreaCircle): MapOptions.Camera {
        val ring = areaRing(circle.latitude, circle.longitude, circle.radiusMeters.toDouble())
        return MapOptions.Camera(circle.latitude, circle.longitude, zoomToShow(ring.east - ring.west, ring.north - ring.south))
    }

    /**
     * Says what holds [source]'s loading while [replay] is shown or waits to be returned to, the opening's own failure
     * is told by its opener.
     */
    private fun watchHistoryProblems(
        replay: MapFrames.Replay,
        source: ReplaySource,
        reasonOf: (ReplaySource.Problem) -> NativeMapEvents.HistoryUnavailable.Reason? = { it.unavailableReason() },
    ) = vmScope.launch {
        combine(mapFrames.replay, source.problem) { shown, problem ->
            // Not loading while a session over it is shown, what it said before still holds once it is back
            val returnsTo = (shown?.returnTo as? MapFrames.ReturnTarget.Session)?.replay === replay
            problem.takeIf { shown === replay || returnsTo }
        }
            .takeWhile { it != null }
            .distinctUntilChanged()
            .collect { problem ->
                val reason = problem?.let(reasonOf) ?: return@collect
                log(tag, WARN) { "History loading held: $problem" }
                events.emit(NativeMapEvents.HistoryUnavailable(reason))
                if (reason == NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS) accessRepo.refreshThrottled("history-restricted")
            }
    }

    /** Back to the live map, the aircraft stays selected. */
    fun closeHistory() {
        historyJob?.cancel()
        historyFit?.cancel()
        dropFullFlight()
        mapFrames.close()
        areaSession = null
        turnStatsOff()
        follow.value = false
    }

    /** The history shown that commands may change, null while none is or a Full flight loads over it. */
    private fun commandedReplay(): MapFrames.Replay? = mapFrames.replay.value?.takeIf { !isFullFlightLoading(it) }

    fun showHistoryDay(forward: Boolean) {
        val replay = commandedReplay() ?: return
        val days = replay.days
        val date = days.getOrNull(days.indexOf(replay.state.value.day) + if (forward) 1 else -1) ?: return
        statsGraphSeek.value = null
        mapFrames.showDay(replay, date)
        fitHistory(replay)
    }

    /** On the day timeline, within the shown day. */
    fun seekHistory(time: Long) {
        val replay = commandedReplay() ?: return
        statsGraphSeek.value = null
        mapFrames.seek(replay, time)
    }

    /**
     * On the Stats graphs of [flight]: anywhere in the session, onto the date [time] falls on, and Stats keeps [flight]
     * while the cursor stays in its range. The camera stays where it is.
     */
    internal fun seekHistoryGraph(time: Long, flight: StatsFlight) {
        val replay = commandedReplay() ?: return
        val hex = replay.hex
        // Set first, the view of the new cursor already keeps the flight
        statsGraphSeek.value = if (hex != null && historyStats.value === replay) {
            GraphSeek(replay, RetainedLeg(hex, flight.leg.firstAt, flight.leg.lastAt))
        } else {
            null
        }
        mapFrames.seekAcrossDays(replay, time)
    }

    fun toggleHistoryPlaying() {
        val replay = commandedReplay() ?: return
        mapFrames.setPlaying(replay, !replay.state.value.playing)
    }

    /** Only where [HistoryView.statsOffered]. */
    fun toggleHistoryStats() {
        val replay = commandedReplay() ?: return
        if (replay.timeline == null || replay.airborneOnly) return
        statsGraphSeek.value = null
        historyStats.update { if (it === replay) null else replay }
    }

    /** Only where [HistoryView.wholeDayOffered]. */
    fun toggleHistoryWholeDay() {
        val replay = commandedReplay() ?: return
        if (!HistoryViews.wholeDayOffered(replay.source)) return
        mapFrames.setWholeDay(replay, !replay.wholeDay.value)
    }

    fun cycleHistorySpeed() {
        val replay = commandedReplay() ?: return
        val speeds = MapFrames.SPEEDS
        mapFrames.setSpeed(replay, speeds[(speeds.indexOf(replay.state.value.speed) + 1) % speeds.size])
    }

    private var historyFit: Job? = null

    /**
     * Around every aircraft's positions on the shown day; with none loaded yet, once the first arrive. An area replay
     * fits its circle at once, also while it is empty.
     */
    private fun fitHistory(replay: MapFrames.Replay) {
        historyFit?.cancel()
        val generation = historyFits.incrementAndGet()
        areaSession?.takeIf { it.replay === replay }?.let { area ->
            val ring = areaRing(area.circle.latitude, area.circle.longitude, area.circle.radiusMeters.toDouble())
            historyFit = vmScope.launch {
                events.emit(NativeMapEvents.FitBounds(ring.south, ring.west, ring.north, ring.east, replay, generation))
            }
            return
        }
        val date = replay.state.value.day
        historyFit = vmScope.launch {
            val positions = replay.snapshot.map { it.dayPositions(date) }.first { it.isNotEmpty() }
            if (!isShowing(replay) || replay.state.value.day != date) return@launch
            fitPositions(positions, aroundHistory = replay, generation = generation)
            // Aircraft whose hours load later are fit in once the whole day is there; a touch on the map ends the wait
            val day = replay.day(date)
            val hours = generateSequence(ReplayLoad.hourOf(day.start)) { it + ReplayLoad.HOUR_MS }.takeWhile { it < day.end }
            val loaded = replay.snapshot.first { snapshot -> hours.all { snapshot.load.state(it) == ReplayLoad.HourState.LOADED } }
            if (!isShowing(replay) || replay.state.value.day != date) return@launch
            val all = loaded.dayPositions(date)
            if (all.isNotEmpty() && all != positions) fitPositions(all, aroundHistory = replay, generation = generation)
        }
    }

    /** Counts history fits and touches on the map, see [isFitCurrent]. */
    private val historyFits = AtomicLong()

    /** A touch on the map: the camera is the user's now, a fit still waiting for its aircraft or the layout is dropped. */
    fun onMapTouched() {
        historyFit?.cancel()
        historyFits.incrementAndGet()
    }

    /** A location watch's area, see [HistoryView.airborneOnly]. */
    private val MapFrames.Replay.airborneOnly: Boolean get() = source is WatchAreaSource

    /** Whether [replay] is still the history shown, a fit asked for an earlier one is out of date. */
    fun isShowing(replay: MapFrames.Replay): Boolean = mapFrames.replay.value === replay

    /**
     * Whether the screen may still make [fit]: its history is shown, and neither a touch on the map nor another fit,
     * e.g. for another day, came after it.
     */
    fun isFitCurrent(fit: NativeMapEvents.FitBounds): Boolean {
        val replay = fit.aroundHistory ?: return true
        return isShowing(replay) && fit.generation == historyFits.get()
    }

    /** Asks the shown history again for the hours that failed to load, and Stats for its flight list. */
    fun retryHistory() {
        log(tag) { "retryHistory()" }
        val view = historyView.value ?: return
        if (!view.showRetry) return
        // Only while the list itself failed: asking again while one is shown can cost a viewing
        if (view.statsListRetryable) statsLegsLoader.retry()
        if (view.hoursRetryable) mapFrames.replay.value?.source?.retry()
    }

    private fun historyDetails(view: HistoryView): HistoryDetails {
        val hex = view.hex
        val timeline = view.timeline
        val day = view.aircraftDay
        if (hex == null || timeline == null || day == null) return HistoryDetails(details = null, note = null)
        val track = timeline.track
        // Drawn from computed circle crossings too, the details only from what was observed
        val drawn = timeline.positionAt(view.cursor)
        val position = timeline.detailsPositionAt(view.cursor)
        val note = when {
            drawn == null -> {
                // With the hours not loaded yet, which say nothing about whether it was seen. What the session's hours
                // say counts for it too, also where its own track holds nothing of them
                val span = (view.aircraftSpans + view.coverage.spans).sortedBy { it.kind }
                    .lastOrNull { view.cursor >= it.start && view.cursor < it.end }?.kind
                when (span) {
                    HistoryTimeline.SpanKind.NOT_RECORDED -> HistoryNote.NOT_RECORDED
                    HistoryTimeline.SpanKind.NOT_LOADED -> HistoryNote.NOT_LOADED
                    HistoryTimeline.SpanKind.OMITTED -> HistoryNote.OMITTED
                    else -> HistoryNote.NOT_SEEN
                }
            }

            position?.speedKnots != null -> HistoryNote.ESTIMATED
            else -> null
        }
        val details = MapAircraftDetails(
            hex = hex,
            isHistorical = true,
            callsign = view.callsign,
            registration = track.registration,
            country = IcaoCountries.countryName(hex),
            icaoType = track.aircraftType,
            altitudeFt = position?.point?.altitudeFeet?.roundToInt(),
            groundSpeedKt = position?.speedKnots?.toFloat(),
            trackDegrees = position?.trackDegrees,
            position = position?.point?.let { "%.4f, %.4f".format(Locale.ROOT, it.latitude, it.longitude) },
        )
        return HistoryDetails(details, note)
    }

    private val recentFlightsShown = MutableStateFlow(false)

    private val recentFlightsLoader = recentFlightsLoaders.create(
        scope = vmScope,
        hex = selectedHex,
        // The history reuses the sheet for its own aircraft and Stats
        visible = combine(recentFlightsShown, mapFrames.replay, mapFrames.opening) { shown, replay, opening ->
            shown && replay == null && !opening
        },
    )

    /** The Recent flights section of the selected aircraft's sheet. */
    val recentFlights: StateFlow<RecentFlightsUiState> = recentFlightsLoader.state

    /** Whether the sheet shows the section, expanded. */
    fun onRecentFlightsVisible(visible: Boolean) {
        recentFlightsShown.value = visible
    }

    fun retryRecentFlights() = recentFlightsLoader.retry()

    fun openAllFlights() {
        val hex = currentHex ?: return
        val details = state.value?.details?.takeIf { it.hex == hex }
        val label = details?.registration?.takeIf { it.isNotBlank() } ?: details?.callsign
        log(tag) { "openAllFlights($hex, $label)" }
        navTo(DestinationAircraftFlights(hex = hex, label = label))
    }

    /** A row of the selected aircraft's Recent flights; a row left from another selection is ignored. */
    fun openFlight(target: MapOptions.ReplayLeg) {
        log(tag) { "openFlight($target)" }
        if (currentHex != target.hex.uppercase()) {
            log(tag) { "openFlight(): ${target.hex} is no longer selected" }
            return
        }
        if (acceptsFlightReplay(target)) startFlightReplay(target)
    }

    /**
     * Whether [target] may open now: the server lists flights for this tier, and it is not the flight opening already.
     * Says so when the tier lacks it; the request is done either way.
     */
    private fun acceptsFlightReplay(target: MapOptions.ReplayLeg): Boolean {
        val access = accessRepo.state.value
        if (access?.offersHistoryLegs != true) {
            if (access?.hasHistoryLegs == true) {
                log(tag) { "acceptsFlightReplay(): flights aren't part of this tier" }
                launch { events.emit(NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS)) }
            } else {
                log(tag) { "acceptsFlightReplay(): flights aren't listed" }
            }
            return false
        }
        if (legJob?.isActive == true && legTarget == target) {
            log(tag) { "acceptsFlightReplay(): $target is opening already" }
            return false
        }
        return true
    }

    /**
     * [target]'s aircraft selected at once, then its history opened paused at the departure, only while its positions
     * still match the row, see [legMatches]. Over a history shown, the aircraft is selected only once it opens; one
     * that doesn't open ends that history, the aircraft selected on the live map. Replaces a flight row's replay or an
     * opening still loading, the map is held from here until it ended; the History button waits meanwhile. A flight
     * that changed or that the history no longer keeps is said so, and the aircraft's flights are asked again. [onEnd]
     * runs once it ended, also cancelled.
     */
    private fun startFlightReplay(target: MapOptions.ReplayLeg, onEnd: () -> Unit = {}) {
        val key = target.hex.uppercase()
        log(tag) { "startFlightReplay($target)" }
        // Until the leg's own opening holds the map: live polling doesn't run once what it replaces ended
        val transition = mapFrames.hold()
        cancelFlightReplay()
        historyJob?.cancel()
        autoReplayJob?.cancel()
        val shownHistory = mapFrames.replay.value
        // Only the selection: pins, isolation and the list's filters stay, the opening replays the pins along
        if (currentHex != key && shownHistory == null) selectForFlight(key)
        val loading = HistoryLoading(key)
        historyLoading.value = loading
        legLoading = loading
        legReplaced = historyJob
        legTarget = target
        // On Main, where the leg's ownership changes: a replaced leg can't install its opening in between
        val job = vmScope.launch(dispatcherProvider.Main, start = CoroutineStart.LAZY) {
            val outcome = openFlightReplay(key, target)
            if (legJob !== coroutineContext.job) return@launch
            if (outcome is CheckedSessionOpening.Mismatch || outcome is CheckedSessionOpening.NotEstablished) {
                if (shownHistory != null && mapFrames.replay.value === shownHistory) {
                    closeHistory()
                    if (currentHex != key) selectForFlight(key)
                }
            }
            when (outcome) {
                is CheckedSessionOpening.Opened, CheckedSessionOpening.Dropped -> Unit
                CheckedSessionOpening.Mismatch -> {
                    log(tag, WARN) { "Flight $target no longer matches its row" }
                    events.emit(NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED))
                    vmScope.launch { refreshAfterMismatch(target) }
                }

                is CheckedSessionOpening.NotEstablished -> events.emit(NativeMapEvents.HistoryUnavailable(outcome.reason))
            }
        }
        legJob = job
        // Also when cancelled before it ran
        job.invokeOnCompletion {
            mapFrames.release(transition)
            historyLoading.compareAndSet(loading, null)
            onEnd()
        }
        job.start()
    }

    /** [key] as the selection, nothing else of the map changes, see [startFlightReplay]. */
    private fun selectForFlight(key: AircraftHex) {
        resetSelectionContext()
        assignSelection(Selected.Aircraft(key))
        applyFilter()
    }

    /** A range the history no longer keeps, or no range, can't be the flight anymore: a mismatch without loading. */
    private suspend fun openFlightReplay(key: AircraftHex, target: MapOptions.ReplayLeg): CheckedSessionOpening {
        val kept = aircraftHistoryWindow(serverClock.now()).from
        if (target.lastAt < target.firstAt || target.firstAt < kept || target.departureAt < kept) {
            log(tag) { "openFlightReplay(): $target is outside what the history keeps" }
            return CheckedSessionOpening.Mismatch
        }
        val context = currentCoroutineContext()
        if (legJob !== context.job) return CheckedSessionOpening.Dropped
        context.ensureActive()
        return try {
            openAircraftHistory(key, at = target.departureAt, range = target.firstAt..target.lastAt) { legMatches(it, target) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(tag, WARN) { "openFlightReplay(): $target failed: ${e.asLog()}" }
            CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.FAILED)
        }
    }

    private suspend fun refreshAfterMismatch(target: MapOptions.ReplayLeg) {
        refreshAfterMismatch(target.hex, target.revision)
    }

    /** The repo asks once per revision; its answer shows where the list is shown, nothing is said here. */
    private suspend fun refreshAfterMismatch(hex: AircraftHex, revision: String) {
        try {
            flightLegsRepo.refreshAfterMismatch(hex, revision)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(tag, WARN) { "refreshAfterMismatch(): $hex failed: ${e.asLog()}" }
        }
    }

    /** Ends a flight row's replay still opening, see [startFlightReplay]; one that ended stays as it is. */
    private fun cancelFlightReplay() {
        val job = legJob ?: return
        val target = legTarget
        val loading = legLoading
        legJob = null
        legTarget = null
        legLoading = null
        if (!job.isActive) return
        log(tag) { "cancelFlightReplay(): $target" }
        job.cancel()
        // Its opening runs beside it, see openAircraftHistory, and holds the map until it unwound
        historyJob?.takeIf { it !== legReplaced }?.cancel()
        loading?.let { historyLoading.compareAndSet(it, null) }
    }

    fun upgradeForFlights() = goUpgrade()

    fun searchForType(type: String) = navTo(DestinationSearch(targetText = type))

    fun searchForAirline(designator: String) = navTo(DestinationSearch(targetText = designator))

    fun searchForSquawk(squawk: String) = navTo(DestinationSearch(targetSquawks = listOf(squawk)))

    /** Uppercase and trimmed. */
    val watchedHexes: StateFlow<Set<AircraftHex>> = watchRepo.watches
        .map { watches -> watches.mapNotNull { it.decodedFilter?.singletonHex }.toSet() }
        .distinctUntilChanged()
        .stateIn(vmScope, SharingStarted.WhileSubscribed(), emptySet())

    val mapWatches: StateFlow<MapWatches> = watchRepo.watches
        .map { MapWatches.from(it) }
        .distinctUntilChanged()
        .stateIn(vmScope, SharingStarted.WhileSubscribed(), MapWatches())

    /** The callsign and squawk watches the selected aircraft matches, from the values the map draws it with. */
    val selectedWatchMatches: StateFlow<List<MapWatches.Match>> = combine(frameSummary, selectedHex, mapWatches) { summary, hex, watches ->
        watchMatchesOf(watches, hex, summary.selectedPlane, summary.selectedDrawn, summary.selectedSquawk)
    }
        .distinctUntilChanged()
        .stateIn(vmScope, SharingStarted.WhileSubscribed(), emptyList())

    fun openWatch(id: WatchId) = navTo(DestinationWatchDetails(watchId = id))

    /**
     * An airport of the selected aircraft's route, Back returns to the aircraft at [currentCamera], or following it
     * again. Idle reports lag behind the camera, so the map's own is passed in, null while it isn't ready.
     */
    fun showAirport(airport: Airport, currentCamera: MapOptions.Camera?) {
        log(tag) { "showAirport($airport)" }
        if (_areaDraft.value != null || mapFrames.replay.value != null) return
        val target = airport.toAirportRef()?.let { AirportTarget.Partial(it) } ?: return
        val back = currentHex?.let { hex ->
            AirportReturn(
                hex = hex,
                camera = currentCamera ?: cameraIdle.value?.second ?: _initialCamera.value,
                follow = follow.value,
                details = state.value?.details?.takeIf { it.hex == hex && !it.isPartial && !it.isHistorical },
            )
        }
        setSelection(Selected.Airport(target))
        airportReturn = back
        target.toMapOptions()?.camera?.let { launch { moveCamera(it) } }
    }

    fun centerOnAirport() {
        val camera = _airportSheet.value?.best?.toMapOptions()?.camera ?: return
        log(tag) { "centerOnAirport($camera)" }
        launch { moveCamera(camera) }
    }

    fun watchAirportArea() {
        val destination = watchAreaDestination(
            currentWatchAreaAvailability(accessRepo, sessionManager),
            _airportSheet.value?.display,
        )
        destination?.let { navTo(it) }
    }

    fun openAirportWebsite() {
        val website = _airportSheet.value?.display?.website ?: return
        log(tag) { "openAirportWebsite($website)" }
        webpageTool.open(website)
    }

    fun openAirportWikipedia() {
        val wikipedia = _airportSheet.value?.display?.wikipedia ?: return
        log(tag) { "openAirportWikipedia($wikipedia)" }
        webpageTool.open(wikipedia)
    }

    fun setAirportFlightsVisible(visible: Boolean) = airportSheetFlights.setVisible(visible)

    fun showAirportFlights() = airportSheetFlights.showFlights()

    fun refreshAirportFlights() = airportSheetFlights.refresh()

    fun showMoreAirportFlights(direction: String) = airportSheetFlights.showMore(direction)

    fun selectAirportFlightsSection(kind: AirportFlightsDisplay.SectionKind) = airportSheetFlights.selectSection(kind)

    fun retryAirportFlights() = airportSheetFlights.retry()

    fun reloadAirportFlights() = airportSheetFlights.reload()

    /**
     * Selected and followed, Back returns to the airport's sheet with its list at [listPosition] and the map at
     * [currentCamera]. Idle reports lag behind the camera, so the map's own is passed in, null while it isn't ready.
     */
    fun openFlightAircraft(hex: AircraftHex, currentCamera: MapOptions.Camera?, listPosition: SheetListPosition) {
        if (_areaDraft.value != null) return
        val selected = hex.uppercase()
        log(tag) { "openFlightAircraft($selected)" }
        val airport = selection.value as? Selected.Airport
        val details = _airportSheet.value
        val back = if (airport != null && details != null) {
            FlightReturn(
                hex = selected,
                airport = airport,
                details = details,
                flightsAirportId = details.flightsAirportId,
                camera = currentCamera ?: cameraIdle.value?.second ?: _initialCamera.value,
                listPosition = listPosition,
            )
        } else {
            null
        }
        setSelection(Selected.Aircraft(selected), holdFlightsOf = back?.flightsAirportId, flightReturn = back)
        followSelected(selected)
    }

    override fun onCleared() {
        airportSheetFlights.close()
        super.onCleared()
    }

    private val _isSidebarOpen = MutableStateFlow(false)
    val isSidebarOpen: StateFlow<Boolean> = _isSidebarOpen

    private data class ListContext(
        val isolating: Boolean,
        val shapes: AircraftShapes?,
    )

    /** Null while the list is closed, it is only built while someone looks at it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val sidebarData: StateFlow<MapSidebarData?> = _isSidebarOpen.flatMapLatest { open ->
        if (open) listData() else flowOf(null)
    }.stateIn(vmScope, SharingStarted.WhileSubscribed(), null)

    // The newest frame right away when the list opens, then at most one per period
    private fun listData(): Flow<MapSidebarData> = combine(
        frames.conflate().transform {
            emit(it)
            delay(SIDEBAR_REFRESH)
        },
        _listControls,
        mapWatches,
        combine(isolating, shapes) { isolating, shapes -> ListContext(isolating = isolating, shapes = shapes) },
    ) { frame, controls, watches, context ->
        MapSidebarData.build(
            planes = frame.onScreen,
            controls = controls,
            watches = watches,
            // Sampled when the list is built, following reports the camera several times a second
            center = cameraIdle.value?.second?.let { it.lat to it.lon },
            shapes = context.shapes,
            // From the frame, they change together with the aircraft they let through
            mapFilters = frame.mapFilters,
            // Like the map's own note: isolated aircraft are complete, and a pending filter's cap is not known yet
            serverLimited = frame.capped && !context.isolating && !frame.filterPending,
        )
    }

    private val quickWatch = AircraftQuickWatch(watchRepo)

    /** Adds an aircraft that has no watch yet, otherwise opens its watch. */
    private val visits = ScreenVisits()

    fun onScreenShown() = visits.shown()

    fun onScreenHidden() = visits.hidden()

    fun onWatchAction(hex: AircraftHex) {
        val visit = visits.current()
        launch {
            when (val result = quickWatch.toggle(hex)) {
                is AircraftQuickWatch.Result.Added -> {
                    val details = state.value?.details?.takeIf { it.hex.equals(hex, ignoreCase = true) }
                    val label = details?.registration ?: details?.callsign ?: result.watch.hex
                    if (visits.isCurrent(visit)) events.emit(NativeMapEvents.WatchAdded(result.watch.id, label))
                }

                is AircraftQuickWatch.Result.Open -> {
                    if (visits.isCurrent(visit)) navTo(DestinationWatchDetails(watchId = result.watchId))
                }

                AircraftQuickWatch.Result.Repeated -> Unit

                is AircraftQuickWatch.Result.LimitReached -> {
                    if (visits.isCurrent(visit)) events.emit(NativeMapEvents.WatchLimitReached(result.error))
                }
            }
        }
    }

    /** Through the dialog, so a note can go along. */
    fun onWatchWithNote(hex: AircraftHex) {
        val visit = visits.current()
        launch {
            val existing = watchRepo.findAircraft(hex)
            if (!visits.isCurrent(visit)) return@launch
            navTo(if (existing != null) DestinationWatchDetails(watchId = existing.id) else DestinationCreateAircraftWatch(hex = hex))
        }
    }

    fun undoWatch(id: WatchId) = launch {
        quickWatch.undo(id)
    }

    private val _areaDraft = MutableStateFlow<AreaDraft?>(null)
    val areaDraft: StateFlow<AreaDraft?> = _areaDraft

    /** The watch being edited is drawn by the editor instead. */
    internal val watchZones: StateFlow<List<WatchZone>> = combine(
        watchRepo.watches,
        _areaDraft.map { it?.editing }.distinctUntilChanged(),
    ) { watches, editing ->
        watches
            .filter { it.id != editing }
            .mapNotNull { watch ->
                AreaDraft.Original.of(watch)?.let { WatchZone(watch.id, it.area, watch.name.orEmpty()) }
            }
    }
        .distinctUntilChanged()
        .stateIn(vmScope, SharingStarted.WhileSubscribed(), emptyList())

    val areaMaxRadiusKm: StateFlow<Int> = locationWatchCreator.maxRadiusKm
        .stateIn(vmScope, SharingStarted.WhileSubscribed(), LocationWatch.DEFAULT_MAX_RADIUS_KM)

    init {
        // Deleted or changed elsewhere, e.g. in its details: nothing left to save to, or saving would undo that
        launch {
            val edits = _areaDraft
                .map { draft -> draft?.editing?.let { EditKey(draft.session, it, draft.original) } }
                .distinctUntilChanged()
            combine(edits, watchRepo.watches) { edit, watches ->
                edit?.takeIf {
                    val watch = watches.firstOrNull { it.id == edit.watchId }
                    watch == null || AreaDraft.Original.of(watch) != edit.original
                }
            }.filterNotNull().collect { stale ->
                withContext(dispatcherProvider.Main) {
                    // A later editor for the same watch started from what is stored now
                    if (_areaDraft.value?.session == stale.session) dropAreaDraft()
                }
            }
        }
    }

    private data class EditKey(val session: Long, val watchId: WatchId, val original: AreaDraft.Original?)

    private var areaIds = 0L
    private var areaEntry: Job? = null
    private var areaLabel: Job? = null

    /**
     * Opens the area editor there, or for the watch whose [zone] center was pressed. While the editor
     * is open it moves its center instead.
     */
    fun onMapLongPressed(latitude: Double, longitude: Double, zone: WatchId? = null) {
        log(tag) { "onMapLongPressed($latitude, $longitude, $zone)" }
        // Only the shown aircraft is on the map, and its history owns the sheet
        if (mapFrames.replay.value != null) return
        val draft = _areaDraft.value
        if (draft != null) {
            if (!draft.saving) placeAreaDraft(latitude, longitude, session = draft.session)
            return
        }
        if (areaEntry?.isActive == true) return
        if (zone != null) {
            editAreaWatch(zone)
            return
        }
        areaEntry = vmScope.launch {
            if (!locationWatchCreator.isAllowedNow()) {
                events.emit(NativeMapEvents.LocationWatchNotAllowed)
                return@launch
            }
            watchRepo.limit.first().reached?.let {
                events.emit(NativeMapEvents.WatchLimitReached(WatchLimitReachedException(it)))
                return@launch
            }
            // The editor's state only changes on Main, where a map request dropping this entry cancels it first
            withContext(dispatcherProvider.Main) {
                ensureActive()
                // Opened meanwhile, the history keeps the map
                if (mapFrames.replay.value != null) return@withContext
                select(null)
                _isSidebarOpen.value = false
                // Unique across processes, counterpart: areaFitSession in NativeMapScreen
                placeAreaDraft(latitude, longitude, session = Random.nextLong())
            }
        }
    }

    /** Like a new area, an existing one is edited with access and limit as they are: it already counts. */
    private fun editAreaWatch(id: WatchId) {
        areaEntry = vmScope.launch {
            val watch = watchRepo.watches.first().firstOrNull { it.id == id } ?: return@launch
            val original = AreaDraft.Original.of(watch) ?: return@launch
            val filterOnly = watch.decodedFilter?.let { LegacyWatchFilter.definitionOf(it) } == null
            withContext(dispatcherProvider.Main) {
                ensureActive()
                if (mapFrames.replay.value != null) return@withContext
                select(null)
                _isSidebarOpen.value = false
                areaLabel?.cancel()
                _areaDraft.value = AreaDraft(
                    session = Random.nextLong(),
                    id = ++areaIds,
                    latitude = original.area.latitude,
                    longitude = original.area.longitude,
                    // Its own name, not the place's
                    label = watch.name.orEmpty(),
                    labelEdited = true,
                    editing = watch.id,
                    original = original,
                    originalRevision = watch.definitionRevision,
                    filterOnly = filterOnly,
                    unnamed = watch.name.isNullOrBlank(),
                )
            }
        }
    }

    private fun placeAreaDraft(latitude: Double, longitude: Double, session: Long) {
        val previous = _areaDraft.value
        val id = ++areaIds
        // A label the user wrote stays theirs, wherever the center goes
        val keepLabel = previous?.labelEdited == true
        _areaDraft.value = AreaDraft(
            session = session,
            id = id,
            latitude = latitude,
            longitude = longitude,
            pickedRadius = previous?.pickedRadius,
            bandInput = previous?.bandInput,
            label = if (keepLabel) previous.label else "",
            labelEdited = keepLabel,
            resolving = !keepLabel,
            editing = previous?.editing,
            original = previous?.original,
            originalRevision = previous?.originalRevision,
            filterOnly = previous?.filterOnly == true,
            unnamed = previous?.unnamed == true,
        )
        areaLabel?.cancel()
        if (keepLabel) return
        areaLabel = vmScope.launch {
            val label = locationWatchCreator.labelFor(latitude, longitude)
            // A lookup for an earlier center, or one the user already typed over, is stale
            _areaDraft.update { if (it?.id == id && !it.labelEdited) it.copy(label = label, resolving = false) else it }
        }
    }

    fun onAreaLabelChanged(label: String) = _areaDraft.update {
        if (it == null || it.saving) it else it.copy(label = label, labelEdited = true, resolving = false)
    }

    fun onAreaRadiusChanged(meters: Float) = _areaDraft.update {
        if (it == null || it.saving) it else it.copy(pickedRadius = meters)
    }

    fun onAreaBandChanged(input: AltitudeBandInput) = _areaDraft.update {
        if (it == null || it.saving) it else it.copy(bandInput = input)
    }

    fun cancelAreaDraft() {
        if (_areaDraft.value?.saving == true) return
        dropAreaDraft()
    }

    private fun dropAreaDraft() {
        // An editor still waiting to open would come up over whatever replaced it
        areaEntry?.cancel()
        areaLabel?.cancel()
        _areaDraft.value = null
    }

    /** [radiusInMeters] is what the editor shows, see [AreaDraft.shownRadius]. */
    fun createAreaWatch(radiusInMeters: Float) {
        val draft = _areaDraft.value ?: return
        if (draft.saving || !draft.labelAccepted) return
        val band = draft.band ?: return
        log(tag) { "createAreaWatch($radiusInMeters) for $draft" }
        // Frozen while saving, the watch is created from exactly this
        _areaDraft.value = draft.copy(saving = true)
        launch {
            try {
                val editing = draft.editing
                if (editing != null) {
                    checkNotNull(draft.original) { "Editing $editing without its original area" }
                    val maxRadiusKm = areaMaxRadiusKm.value
                    if (!draft.allowsSaving(radiusInMeters, maxRadiusKm)) {
                        throw LocationRadiusException(radiusInMeters, maxRadiusKm)
                    }
                    val filtersOffered = accessRepo.state.value?.offersWatchFilters == true
                    if (draft.filterOnly && draft.resetsHistory(radiusInMeters) && !filtersOffered) {
                        // The new area would exist only here, the server can't take it in the filter shape now
                        events.emit(NativeMapEvents.AreaEditNotAvailable)
                        return@launch
                    }
                    try {
                        watchRepo.updateLocation(
                            editing,
                            draft.latitude,
                            draft.longitude,
                            radiusInMeters,
                            band.minFt,
                            band.maxFt,
                            // Only a watch that had no name gets here with a blank label
                            draft.label.trim().ifEmpty { null },
                            expectedRevision = draft.originalRevision,
                        )
                    } catch (e: LocationWatchChangedException) {
                        // What the editor shows is not the watch anymore
                        if (_areaDraft.value?.id == draft.id) dropAreaDraft()
                        throw e
                    }
                    if (_areaDraft.value?.id == draft.id) dropAreaDraft()
                    return@launch
                }
                val watch = locationWatchCreator.create(
                    draft.latitude,
                    draft.longitude,
                    radiusInMeters,
                    minAltitudeFt = band.minFt,
                    maxAltitudeFt = band.maxFt,
                    draft.label,
                    note = "",
                )
                // Dropped meanwhile, another editor may be open with its own lookup running
                if (_areaDraft.value?.id == draft.id) dropAreaDraft()
                events.emit(NativeMapEvents.WatchAdded(watch.id, watch.label))
            } catch (e: LocationWatchNotAllowedException) {
                events.emit(NativeMapEvents.LocationWatchNotAllowed)
            } catch (e: WatchLimitReachedException) {
                events.emit(NativeMapEvents.WatchLimitReached(e))
            } finally {
                _areaDraft.update { if (it?.id == draft.id) it.copy(saving = false) else it }
            }
        }
    }

    fun deleteAreaWatch() {
        val draft = _areaDraft.value ?: return
        val id = draft.editing ?: return
        if (draft.saving) return
        log(tag) { "deleteAreaWatch() for $draft" }
        _areaDraft.value = draft.copy(saving = true)
        launch {
            try {
                watchRepo.delete(id)
                if (_areaDraft.value?.id == draft.id) dropAreaDraft()
            } finally {
                _areaDraft.update { if (it?.id == draft.id) it.copy(saving = false) else it }
            }
        }
    }

    fun goToAr() = navTo(DestinationAr)

    fun goUpgrade() = navTo(DestinationUpgrade)

    fun goSettings() = navTo(DestinationSettingsIndex)

    enum class HistoryAction { LOCKED, READY, LOADING }

    /** What the sheet says about the time shown in the history. */
    enum class HistoryNote { NOT_SEEN, NOT_RECORDED, NOT_LOADED, OMITTED, ESTIMATED }

    /** The shown history session; [hex], [timeline], [aircraftDay] and [callsign] are its highlighted aircraft's, null without one. */
    @ConsistentCopyVisibility
    data class HistoryView internal constructor(
        val zone: ZoneId,
        val day: ReplayDay,
        val cursor: Long,
        val playing: Boolean,
        val speed: Int,
        val canGoBack: Boolean,
        val canGoForward: Boolean,
        val hex: AircraftHex? = null,
        val timeline: HistoryTimeline? = null,
        val aircraftDay: HistoryTimeline.Day? = null,
        /** [aircraftDay]'s spans with the hours not loaded yet, see [HistoryTimeline.Day.spansWith]. */
        val aircraftSpans: List<HistoryTimeline.Span> = emptyList(),
        val callsign: String? = null,
        /** Of every aircraft of the session. */
        val coverage: ReplayCoverage = ReplayCoverage.EMPTY,
        /** Playback waits at the cursor for an hour to load. */
        val buffering: Boolean = false,
        val aircraftCount: Int = 0,
        /** The map draws the aircraft besides the highlighted one with fewer points or colours, see [ReplayOthers.Policy]. */
        val reducedDetail: Boolean = false,
        /** A problem holds all of the session's loading, and asking again may clear it. */
        val retryable: Boolean = false,
        /** A location watch's area: only what flew inside it, no aircraft on the ground. */
        val airborneOnly: Boolean = false,
        /** A problem holds the session that asking again can't clear, failed hours included. */
        val terminal: Boolean = false,
        /** The server lists the area replay and history tracks, which Full flight opens through, see [listsFullFlight]. */
        val fullFlightListed: Boolean = false,
        /** Stats was turned on in this replay, it shows only while [statsOffered], see [stats]. */
        val statsOn: Boolean = false,
        /** The highlighted aircraft's flight leg around [cursor] on [day], only worked out while [stats]. */
        internal val statsFlight: StatsFlight? = null,
        /** [statsFlight]'s ends as the sheet shows them. */
        internal val statsTakeOff: StatsEnd? = null,
        internal val statsLanding: StatsEnd? = null,
        /** How far the loaded positions bear out [statsFlight]'s figures and graphs. */
        internal val statsGraph: StatsGraph? = null,
        /** For the graphs over [statsFlight]'s range: what wasn't recorded and the hours not loaded for its aircraft. */
        internal val statsSpans: List<HistoryTimeline.Span> = emptyList(),
        /** Hours outside [day] to load for [statsFlight]'s range. */
        internal val statsHours: Set<Long> = emptySet(),
        /** An hour of [statsFlight]'s range near enough to [day] to load failed for its aircraft. */
        internal val statsRangeRetryable: Boolean = false,
        /** Why there is no [statsFlight] while [stats]. */
        internal val statsEmpty: StatsEmpty? = null,
        /** Asking for the flight list again may give one, see [NativeMapViewModel.retryHistory]. */
        internal val statsListRetryable: Boolean = false,
        /** See [MapFrames.Replay.wholeDay]. */
        val wholeDay: Boolean = false,
        /** What [NativeMapViewModel.toggleHistoryWholeDay] goes by, see [HistoryViews.wholeDayOffered]. */
        val wholeDayOffered: Boolean = false,
        /** The part of [day] the session covers, [shownEnd] exclusive, see [ReplayDay.shown]. */
        val shownStart: Long = day.start,
        val shownEnd: Long = day.end,
    ) {
        /** Whether asking again may load more: what the retry control and [NativeMapViewModel.retryHistory] go by. */
        val showRetry: Boolean get() = hoursRetryable || statsListRetryable

        /** Asking the session again may load failed hours or clear the problem holding them. */
        internal val hoursRetryable: Boolean
            get() = retryable ||
                ((coverage.failed || (statsGraph as? StatsGraph.NotLoaded)?.retryable == true || statsRangeRetryable) && !terminal)

        /**
         * An area replay's highlighted aircraft can be opened on its own, or the tier offers the upgrade for it; what
         * [NativeMapViewModel.openFullFlight] goes by.
         */
        val fullFlightOffered: Boolean get() = airborneOnly && hex != null && fullFlightListed

        /** What [NativeMapViewModel.toggleHistoryStats] goes by: a highlighted aircraft, not in an area replay. */
        val statsOffered: Boolean get() = hex != null && timeline != null && !airborneOnly

        val stats: Boolean get() = statsOn && statsOffered
    }

    /** [details] is null for a history without a highlighted aircraft. */
    private data class HistoryDetails(val details: MapAircraftDetails?, val note: HistoryNote?)

    /** [pinned] aircraft besides the selection go into its history, [pinnedAction] replays the pins without one. */
    private data class HistoryOffers(
        val action: HistoryAction?,
        val pinned: Int,
        val pinnedAction: HistoryAction?,
    )

    data class Toggles(
        val allTracks: Boolean = false,
        /** As stored, also while [predictedPathLocked]. */
        val predictedPath: Boolean = false,
        val predictedPathLocked: Boolean = true,
        val militaryOnly: Boolean = false,
        val militaryHighlight: Boolean = true,
        val watchHighlight: Boolean = true,
        val follow: Boolean = false,
        val multiSelect: Boolean = false,
        val isolate: Boolean = false,
        /** As stored, Pro fields included while the server doesn't allow them. */
        val labelFields: MapLabelFields = MapLabelFields(),
        val labelFieldAccess: Set<MapLabelField>? = null,
        /** Empty shows all kinds. */
        val kinds: Set<AircraftKind> = emptySet(),
        val textScale: Float = 1f,
        val iconScale: Float = 1f,
        val radarOpacity: Float = RadarOpacitySteps.DEFAULT,
    ) {
        /** What the map draws. */
        val shownLabelFields: MapLabelFields
            get() = labelFields.restrictedTo(labelFieldAccess)
    }

    /**
     * A map overlay the server offers. [title] is the server's English one, for ids the app doesn't know.
     * [available] is false while the server has no data for it and while overlays are blocked.
     */
    data class OverlayOption(
        val id: String,
        val title: String,
        val checked: Boolean,
        val locked: Boolean,
        val available: Boolean,
    )

    /**
     * The wind overlay's levels and legend data. [defaultLevel] stands in for a level the catalog doesn't list,
     * [validTime] is null while the server sends no frame.
     */
    data class WindInfo(
        val levels: List<WindLevelOption>,
        val defaultLevel: String?,
        val validTime: Long?,
        val bands: List<WindBand>,
    )

    data class WindLevelOption(
        val id: String,
        val title: String,
    )

    /** [color] is `#rrggbb`. */
    data class WindBand(
        val minKt: Int,
        val color: String,
        val opacity: Double,
    )

    /**
     * The SIGMETs overlay's legend data, [items] in catalog order. [fillOpacity] is the overlay style's fill opacity,
     * null while unknown.
     */
    data class SigmetInfo(
        val fillOpacity: Double?,
        val items: List<SigmetLegendItem>,
    )

    /** [title] is the server's English name for the hazard, [color] is `#rrggbb`. */
    data class SigmetLegendItem(
        val id: String,
        val title: String?,
        val color: String,
    )

    private data class Overlays(
        val options: List<OverlayOption>,
        val drawn: List<OverlaySpec>,
        val wind: WindInfo?,
        val sigmets: SigmetInfo?,
    )

    /** What the map's sheet shows. */
    sealed interface Selected {
        data class Aircraft(val hex: AircraftHex) : Selected

        // No data class: the same airport requested again is a new selection whose lookup must land
        class Airport(val target: AirportTarget) : Selected
    }

    private data class AirportReturn(
        val hex: AircraftHex,
        val camera: MapOptions.Camera?,
        val follow: Boolean,
        val details: MapAircraftDetails?,
    )

    /** [hex] is the aircraft opened from [airport]'s flights, [flightsAirportId] the id its flights are held for. */
    private class FlightReturn(
        val hex: AircraftHex,
        val airport: Selected.Airport,
        val details: AirportDetailsState,
        val flightsAirportId: String?,
        val camera: MapOptions.Camera?,
        val listPosition: SheetListPosition,
    )

    private data class FrameInputs(
        val summary: FrameSummary,
        val history: HistoryDetails?,
        val cached: Pair<AircraftHex, Sighting?>?,
        val returned: MapAircraftDetails?,
    )

    private data class Selection(
        val selected: Selected?,
        val myLocation: Pair<Double, Double>?,
        val pins: List<AircraftHex>,
        val isolating: Boolean,
        val listFiltering: Boolean,
    )

    private data class FrameSummary(
        val selectedDetails: Aircraft?,
        val selectedPlane: MapAircraftDetails?,
        /** Only there to match watches, see [MapPlane.squawk]. */
        val selectedSquawk: String?,
        val selectedMissing: AircraftHex?,
        val shownCount: Int,
        val drawnCount: Int,
        val capped: Boolean,
        val totalMatching: Int?,
        val cutoffAltitudeFeet: Double?,
        val filterPending: Boolean,
        val viewPending: Boolean,
        val selectedHex: AircraftHex?,
        val selectedFresh: Boolean,
        val selectedDrawn: Boolean,
        val selectedSighting: Sighting?,
    )


    /**
     * A location watch being set up on the map. [session] stays while it is open, [id] changes with
     * every new center.
     */
    data class AreaDraft(
        val session: Long,
        val id: Long,
        val latitude: Double,
        val longitude: Double,
        /** Null until the slider moves, see [eu.darken.apl.watch.ui.RadiusStops.shown]. */
        val pickedRadius: Float? = null,
        /** Null until the altitude fields change, the band then saves as typed. */
        val bandInput: AltitudeBandInput? = null,
        val label: String = "",
        val labelEdited: Boolean = false,
        val resolving: Boolean = false,
        val saving: Boolean = false,
        /** The watch whose area this changes, null for a new one. */
        val editing: WatchId? = null,
        /**
         * The edited watch's area. Its radius stays exact, even beyond today's limit, until the slider
         * or the center moves: moved, it is a new area as far as the limit goes.
         */
        val original: Original? = null,
        /** The edited watch's definition when the editor opened, the save is refused once it changed. */
        val originalRevision: Long? = null,
        /** The edited watch's filter has more than an area and band, e.g. `{"squawk":["7700"],"area":{...}}`. */
        val filterOnly: Boolean = false,
        /** The edited watch has no name, a blank label keeps it that way. */
        val unnamed: Boolean = false,
    ) {
        val labelAccepted: Boolean
            get() = unnamed || label.isNotBlank()

        /** The edited watch's definition as stored: its area and altitude band. */
        data class Original(
            val area: AreaCircle,
            val minAltitudeFt: Int?,
            val maxAltitudeFt: Int?,
        ) {
            val band: AltitudeBand
                get() = AltitudeBand(minAltitudeFt, maxAltitudeFt)

            companion object {
                /** Null for a watch without a decodable area. */
                fun of(watch: Watch): Original? {
                    val filter = watch.decodedFilter ?: return null
                    val area = filter.area ?: return null
                    return Original(
                        // counterpart: LocationWatch.radiusInMeters
                        area = AreaCircle(area.latitude, area.longitude, (area.radiusKm * 1000).toFloat()),
                        minAltitudeFt = filter.altitudeFt?.min,
                        maxAltitudeFt = filter.altitudeFt?.max,
                    )
                }
            }
        }

        /** The band as stored, or none for a new area. */
        val originalBand: AltitudeBand
            get() = original?.band ?: AltitudeBand(null, null)

        /** What saving stores, null while the typed band is invalid. */
        val band: AltitudeBand?
            get() = if (bandInput != null) bandInput.band else originalBand

        private val moved: Boolean
            get() = original != null && (latitude != original.area.latitude || longitude != original.area.longitude)

        /** What the editor shows and saves for these [stops]. */
        fun shownRadius(stops: List<Float>): Float? = when {
            original == null -> RadiusStops.shown(pickedRadius, stops)
            pickedRadius != null -> RadiusStops.clamp(pickedRadius, stops)
            moved -> RadiusStops.clamp(original.area.radiusMeters, stops)
            else -> original.area.radiusMeters
        }

        fun allowsSaving(radiusInMeters: Float, maxRadiusKm: Int): Boolean = when {
            original != null && !moved -> RadiusStops.saveAllowed(radiusInMeters, original.area.radiusMeters, maxRadiusKm)
            else -> RadiusStops.allows(radiusInMeters, maxRadiusKm)
        }

        /** An edited watch that moves, resizes or gets another altitude band starts its history over, a new label does not. */
        fun resetsHistory(radiusInMeters: Float?): Boolean = original != null &&
                (latitude != original.area.latitude || longitude != original.area.longitude ||
                        radiusInMeters != original.area.radiusMeters ||
                        band.let { it != null && it != original.band })
    }

    /** Where the selection was last seen, while the map does not draw it. */
    data class LastSeenMark(
        val hex: AircraftHex,
        val label: String,
        val latitude: Double,
        val longitude: Double,
        val trackDegrees: Float?,
    )

    /** How current the selection's details are. */
    sealed interface Seen {
        data object Live : Seen

        /** [millis] is server time. */
        data class At(val millis: Long) : Seen

        /** Not on the map and no position known. */
        data object Unknown : Seen
    }

    data class State(
        val tagline: String,
        val isPro: Boolean,
        val style: NativeMapStyle,
        val toggles: Toggles,
        /** Empty while overlays aren't offered or their catalog wasn't read yet. */
        val overlays: List<OverlayOption> = emptyList(),
        /** What the map draws of [overlays], in catalog order. */
        val overlaySpecs: List<OverlaySpec> = emptyList(),
        /** Null while the catalog has no wind overlay. */
        val wind: WindInfo? = null,
        /** Null while the catalog has no SIGMETs overlay. */
        val sigmets: SigmetInfo? = null,
        val selection: Selected?,
        val details: MapAircraftDetails?,
        val detailsLoading: Boolean,
        val shownCount: Int,
        val capped: Boolean,
        val totalMatching: Int?,
        val waiting: AircraftRepo.ViewingState.Reason?,
        val offline: Boolean,
        val serverStatus: ServerStatus = ServerStatus.Ok,
        /** The aircraft drawn were fetched for another filter. */
        val filterPending: Boolean,
        /** The aircraft for the view are still on the way, see [MapAircraftProvider.Frame.viewPending]. */
        val viewPending: Boolean,
        val myLocation: Pair<Double, Double>?,
        /** The newest answer for the selection did not include it, no details are coming for now. */
        val selectedMissing: Boolean,
        val pinned: List<AircraftHex>,
        /** Isolation is on and has something to isolate. */
        val isolating: Boolean,
        /** Null while there is no history to offer for the selection. */
        val historyAction: HistoryAction? = null,
        /** Pinned aircraft the selection's history replays along, 0 when it replays the selection alone. */
        val historyPinned: Int = 0,
        /** The history of the pins without a selection, null while there is none to offer. */
        val pinnedHistory: HistoryAction? = null,
        /** Set while the history is shown, see [HistoryNote]. */
        val historyNote: HistoryNote? = null,
        /** Null in the history and while nothing is known yet. */
        val seen: Seen? = null,
        val lastSeenMark: LastSeenMark? = null,
        val capAltitude: CapAltitude? = null,
    ) {
        val selectedHex: AircraftHex? get() = (selection as? Selected.Aircraft)?.hex
        val inHistory: Boolean get() = details?.isHistorical == true
        val pinnedCount: Int get() = pinned.size
    }

    data class CapAltitude(
        val aboveFeet: Int,
        val shownCount: Int,
        val totalMatching: Int?,
    )

    companion object {
        private const val FOCUS_ZOOM = 9.0
        private const val MY_LOCATION_ZOOM = 9.0
        private val SIDEBAR_REFRESH = 1.seconds
        private val DEFAULT_CAMERA = MapOptions.Camera(lat = 30.0, lon = 0.0, zoom = 3.0)
        private val VIEWPORT_SAMPLE = 500.milliseconds
        private val CAMERA_SAVE_DEBOUNCE = 2.seconds
        private val REQUESTED_LABEL_FIELDS = setOf(MapLabelField.REGISTRATION, MapLabelField.AIRLINE)
        private val HISTORY_TIMEOUT = 30.seconds
        private val HISTORY_DETAILS_PERIOD = 250.milliseconds
        private const val MAX_MISMATCH_REFRESHES = 32
        private val FOLLOW_FRAME_WAIT = 1.seconds

        // A new selection is asked for right away, the viewing rate limit can still hold it back for seconds
        private val FOLLOW_ANSWER_WAIT = 8.seconds
        private val ROUTE_PROGRESS_TICK = 30.seconds

        /** Blocked overlays stay listed with the stored choice, but none reads as one that would draw. */
        internal fun overlayOptions(overlays: OverlayState, enabled: Set<String>): List<OverlayOption> {
            if (!overlays.offered) return emptyList()
            val catalog = overlays.catalog ?: return emptyList()
            return catalog.overlays.filter(OverlayLayers::canDraw).map { overlay ->
                OverlayOption(
                    id = overlay.id,
                    title = overlay.title,
                    checked = overlay.id in enabled,
                    // A blocked server offers neither the overlay nor the upgrade
                    locked = overlay.isUpgradeRequired && !overlays.isBlocked,
                    available = overlay.isAvailable && !overlays.isBlocked,
                )
            }
        }

        internal fun windInfo(overlays: OverlayState): WindInfo? {
            val entry = overlays.catalog?.overlays?.firstOrNull { it.isWind } ?: return null
            val wind = entry.wind ?: return null
            return WindInfo(
                levels = wind.levels.map { WindLevelOption(id = it.id, title = it.title) },
                defaultLevel = wind.defaultLevel,
                validTime = entry.frame?.time,
                bands = wind.jet.bands.map { WindBand(minKt = it.minKt, color = it.color, opacity = it.opacity) },
            )
        }

        internal fun sigmetInfo(overlays: OverlayState): SigmetInfo? {
            val entry = overlays.catalog?.overlays?.firstOrNull { it.id == OverlayDto.ID_SIGMETS } ?: return null
            return SigmetInfo(
                fillOpacity = entry.style?.fillOpacity,
                items = entry.legend.orEmpty().mapNotNull { item ->
                    val id = item.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val color = item.color?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    SigmetLegendItem(id = id, title = item.title, color = color)
                },
            )
        }

        /** The summary only changes with what the sheet shows, an aging position needs the ticks to expire. */
        internal fun routeDisplays(
            hex: AircraftHex,
            routes: Flow<FlightRoute?>,
            selected: Flow<Aircraft?>,
            now: () -> Instant,
        ): Flow<RouteDisplay> {
            val ticks = flow {
                while (true) {
                    emit(Unit)
                    delay(ROUTE_PROGRESS_TICK)
                }
            }
            // Selecting the aircraft again drops its details until the server answers, its last ones still place it.
            // They are not a current observation though, the height only takes the newest frame's own.
            val details = selected
                .map { it?.takeIf { ac -> ac.hex == hex } }
                .map { it to it }
                .runningReduce { last, next -> (next.first ?: last.first) to next.second }
            return combine(routes, details, ticks) { route, (placing, current), _ ->
                routeDisplay(hex, route, placing, now(), current)
            }
                .distinctUntilChanged()
        }

        /** [current] is the newest frame's details only, [selected] can be the last ones known. */
        internal fun routeDisplay(
            hex: AircraftHex,
            route: FlightRoute?,
            selected: Aircraft?,
            now: Instant,
            current: Aircraft? = null,
        ): RouteDisplay {
            if (route == null) return RouteDisplay.Loading(hex)
            // The details can still be the previous selection's
            return RouteDisplay.Result(
                hex = hex,
                route = route,
                progress = route.progressOf(selected?.takeIf { it.hex == hex }, now),
                heightAboveAirport = route.heightAboveAirport(current?.takeIf { it.hex == hex }, now),
            )
        }

        /**
         * Rounds down to a whole 1,000 ft strictly below the cutoff, so "Above" holds for the
         * kept aircraft at exactly the cutoff: 24,125 gives 24,000, 24,000 gives 23,000.
         */
        internal fun capAltitude(
            capped: Boolean,
            cutoffFeet: Double?,
            shownCount: Int,
            totalMatching: Int?,
        ): CapAltitude? {
            if (!capped || cutoffFeet == null || !cutoffFeet.isFinite()) return null
            val aboveFeet = ((ceil(cutoffFeet / 1000) - 1) * 1000).toInt()
            if (aboveFeet < 1000) return null
            return CapAltitude(aboveFeet = aboveFeet, shownCount = shownCount, totalMatching = totalMatching)
        }

        /** Only for the selection the map draws live, a frame of another selection or a replay says nothing. */
        internal fun watchMatchesOf(
            watches: MapWatches,
            selectedHex: AircraftHex?,
            plane: MapAircraftDetails?,
            drawn: Boolean,
            squawk: String?,
        ): List<MapWatches.Match> = plane
            ?.takeIf { drawn && it.hex == selectedHex }
            ?.let { watches.matching(it.callsign, squawk) }
            .orEmpty()

        /**
         * A tar1090 zoom at which the spans fit a phone screen with some margin. At zoom z the world
         * is 256·2^z px wide, a phone shows roughly 400 of them; latitude counts double for mercator.
         */
        private fun zoomToShow(lonSpan: Double, latSpan: Double): Double {
            val span = maxOf(lonSpan, latSpan * 2).coerceAtLeast(0.01) * 1.3
            return log2(400 * 360 / (256 * span)).coerceIn(2.0, FOCUS_ZOOM)
        }
    }
}
