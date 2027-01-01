package eu.darken.apl.map.ui

import android.Manifest
import android.content.Intent
import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Refresh
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.darken.apl.R
import eu.darken.apl.airport.core.AirportTarget
import eu.darken.apl.airport.ui.AIRPORT_SHEET_LEADING_ITEMS
import eu.darken.apl.airport.ui.AirportDetailsSheetContent
import eu.darken.apl.airport.ui.AirportDetailsState
import eu.darken.apl.airport.ui.flights.AirportFlightsActions
import eu.darken.apl.airport.ui.flights.AirportFlightsUiState
import eu.darken.apl.common.compose.HideBottomNavBar
import eu.darken.apl.common.compose.SnackbarPresenter
import eu.darken.apl.common.compose.aplContentWindowInsets
import eu.darken.apl.common.compose.rememberCopyToClipboard
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.error.ErrorEventHandler
import eu.darken.apl.common.flight.RouteProgress
import eu.darken.apl.common.navigation.LocalCoveredBySheet
import eu.darken.apl.common.navigation.NavigationEventHandler
import eu.darken.apl.common.time.relativeResetText
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.text
import eu.darken.apl.legs.ui.RecentFlightsActions
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.ui.update.UpdateRequiredCard
import eu.darken.apl.main.ui.update.rememberUpdateRequiredNotice
import eu.darken.apl.map.core.MapAircraftDetails
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.overlay.OverlaySpec
import eu.darken.apl.map.core.overlay.WIND_LEVEL_SURFACE
import eu.darken.apl.map.core.overlay.resolveWindBand
import eu.darken.apl.map.core.overlay.windBand
import eu.darken.apl.server.status.rememberServerStatusNow
import eu.darken.apl.server.status.serverStatusText
import eu.darken.apl.server.status.until
import eu.darken.apl.watch.ui.RadiusStops
import eu.darken.apl.watch.ui.showWatchAdded
import eu.darken.apl.watch.ui.showWatchLimitReached
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import java.time.Instant
import java.time.ZoneId
import kotlin.time.Duration.Companion.milliseconds

private val TAG = logTag("Map", "Native", "Screen")

@Composable
fun NativeMapScreenHost(
    vm: NativeMapViewModel = hiltViewModel(),
) {
    NavigationEventHandler(vm)
    ErrorEventHandler(vm)

    LaunchedEffect(Unit) { vm.init() }
    DisposableEffect(vm) {
        vm.onScreenShown()
        onDispose { vm.onScreenHidden() }
    }

    // Collections stop while the screen is not started, which lets the server polling stop too
    val fullState = vm.state.collectAsStateWithLifecycle()
    // Only the status and the sheet read the rest, the screen itself skips its changes
    val state by remember { derivedStateOf { fullState.value?.let { ScreenState(it) } } }
    val startCamera by vm.initialCamera.collectAsStateWithLifecycle()
    val sidebarData = vm.sidebarData.collectAsStateWithLifecycle()
    val isSidebarOpen by vm.isSidebarOpen.collectAsStateWithLifecycle()
    val listControls by vm.listControls.collectAsStateWithLifecycle()
    // Only the airport's sheet and the map's airport read them
    val airportSheet = vm.airportSheet.collectAsStateWithLifecycle()
    val airportWatchArea = vm.airportWatchArea.collectAsStateWithLifecycle()
    val airportFlights = vm.airportFlights.collectAsStateWithLifecycle()
    val shapes by vm.shapes.collectAsStateWithLifecycle()
    // Playback moves the cursor every frame, only the history's own overlays read it, see [HistoryShown]
    val historyView = vm.historyView.collectAsStateWithLifecycle()
    val viewingAttempt = vm.viewingAttempt.collectAsStateWithLifecycle()
    val watchedHexes by vm.watchedHexes.collectAsStateWithLifecycle()
    val mapWatches by vm.mapWatches.collectAsStateWithLifecycle()
    val watchZones by vm.watchZones.collectAsStateWithLifecycle()
    val watchMatches by vm.selectedWatchMatches.collectAsStateWithLifecycle()
    val historyOpening by vm.historyOpening.collectAsStateWithLifecycle()
    val inHistory by remember { derivedStateOf { historyView.value != null } }
    // The history's sheet describes its highlighted aircraft, without one it is hidden
    val historyHighlighted by remember { derivedStateOf { historyView.value?.hex != null } }
    // With Stats on, the sheet shows the highlighted aircraft's flight instead, see [ReplaySheetContent]
    val statsSheetShown by remember { derivedStateOf { historyView.value?.stats == true } }
    // An aircraft highlighted in an area replay can be opened on its own
    val fullFlightOffered by remember { derivedStateOf { historyView.value?.fullFlightOffered == true } }
    val updateNotice = rememberUpdateRequiredNotice()
    val areaDraft by vm.areaDraft.collectAsStateWithLifecycle()
    val areaMaxRadiusKm by vm.areaMaxRadiusKm.collectAsStateWithLifecycle()
    val distanceUnit = LocalUnitFormatter.current.distanceUnit
    val areaStops = remember(areaMaxRadiusKm, distanceUnit) { RadiusStops.forLimit(areaMaxRadiusKm, distanceUnit) }
    val areaRadius = areaDraft?.shownRadius(areaStops)
    // How far up from the map's bottom the area editor reaches, 0 while it isn't shown
    var areaCoveredPx by remember { mutableIntStateOf(0) }
    // Between the map's bottom and the window's, e.g. the bottom navigation
    var mapBottomGapPx by remember { mutableIntStateOf(0) }
    val rootView = LocalView.current.rootView

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    // Replaced by the next tap instead of queueing behind it
    var capSnackbar by remember { mutableStateOf<Job?>(null) }
    val watchSnackbarHostState = remember { SnackbarHostState() }
    val watchSnackbars = remember { SnackbarPresenter(watchSnackbarHostState, scope) }
    val copyToClipboard = rememberCopyToClipboard(watchSnackbars)
    val context = LocalContext.current
    val density = LocalDensity.current
    val controller = remember { NativeMapController() }
    val historyLayout = remember { HistoryLayout() }
    val noteExplanations = remember {
        ReplayNoteExplanations { text -> scope.launch { snackbarHostState.showSnackbar(text) } }
    }
    // A set and not the view, so the playback's steps don't run the effect below
    val shownReplayNotes by remember {
        derivedStateOf<Set<ReplayNote>> {
            val view = historyView.value
            if (view == null || historyLayout.notesBottom == 0) {
                emptySet()
            } else {
                buildSet {
                    if (view.airborneOnly) add(ReplayNote.AIRBORNE_ONLY)
                    if (view.reducedDetail) add(ReplayNote.SIMPLIFIED)
                }
            }
        }
    }
    // An explanation for a chip that is gone would describe nothing on screen
    LaunchedEffect(shownReplayNotes) { noteExplanations.keepOnly(shownReplayNotes) }
    val currentLayoutDirection by rememberUpdatedState(LocalLayoutDirection.current)
    // Set below with what the screen shows
    val sheetRefusesHidden = remember { mutableStateOf(false) }
    val sheetState = rememberReplaySheetState(refusesHidden = { sheetRefusesHidden.value })
    // Shared by the Stats sheet and the day timeline, both show the flight a drag on the graphs started on
    val statsDrag = rememberStatsDragState()
    val sheetRequests = remember { SheetRequests() }
    // Follow keeps the aircraft above it, read outside composition only
    var followInsetPx by remember { mutableIntStateOf(0) }
    // Waits for the sheet to rise, any newer camera move replaces it
    var followJump by remember { mutableStateOf<Job?>(null) }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        log(TAG) { "locationPermissionLauncher: $isGranted" }
        if (isGranted) {
            vm.goToMyLocation()
        } else {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(R.string.map_my_location_permission_required))
            }
        }
    }

    // Its progress changes with the answers, only the sheet reads it
    val routeDisplay = vm.routeDisplay.collectAsStateWithLifecycle(initialValue = null)
    // Only the map reads it
    val predictedLine = vm.predictedLine.collectAsStateWithLifecycle()

    val accessibilityManager = LocalAccessibilityManager.current
    LaunchedEffect(Unit) {
        vm.events
            .onEach { event ->
                when (event) {
                    NativeMapEvents.RequestLocationPermission -> {
                        locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                    }

                    NativeMapEvents.LocationUnavailable -> scope.launch {
                        snackbarHostState.showSnackbar(context.getString(R.string.map_my_location_unavailable))
                    }

                    is NativeMapEvents.WatchAdded -> watchSnackbars.showAction {
                        if (showWatchAdded(context, event.label, accessibilityManager)) vm.undoWatch(event.watchId)
                    }

                    is NativeMapEvents.WatchLimitReached -> watchSnackbars.showAction {
                        if (showWatchLimitReached(context, event.error)) vm.goUpgrade()
                    }

                    NativeMapEvents.LocationWatchNotAllowed -> watchSnackbars.showAction {
                        val result = watchSnackbarHostState.showSnackbar(
                            message = context.getString(R.string.watch_location_not_allowed_msg),
                            actionLabel = context.getString(R.string.common_upgrade_action),
                            duration = SnackbarDuration.Long,
                        )
                        if (result == SnackbarResult.ActionPerformed) vm.goUpgrade()
                    }

                    NativeMapEvents.AreaEditNotAvailable -> watchSnackbars.showAction {
                        watchSnackbarHostState.showSnackbar(context.getString(R.string.watch_details_hour_not_available))
                    }

                    is NativeMapEvents.MoveCamera -> {
                        followJump?.cancel()
                        val jump = event.followJumpOf
                        if (jump != null) {
                            followJump = scope.launch {
                                // The jump's selection may not be composed yet, or its sheet still rising: the inset
                                // is its peek once it rests
                                withTimeoutOrNull(FOLLOW_JUMP_SHEET_WAIT) {
                                    snapshotFlow {
                                        state?.selection === jump && sheetState.currentValue != SheetValue.Hidden &&
                                                sheetState.targetValue == sheetState.currentValue
                                    }.first { it }
                                }
                                // The inset is written once the risen sheet is composed
                                withFrameNanos { }
                                // Deselected, replaced or no longer followed while it waited
                                if (!vm.isFollowJumpCurrent(jump)) return@launch
                                historyLayout.fit?.cancel()
                                controller.moveTo(
                                    event.camera,
                                    event.keepZoom,
                                    bottomInset = followInsetPx,
                                    zoomAtLeast = event.zoomAtLeast,
                                )
                            }
                        } else {
                            historyLayout.fit?.cancel()
                            controller.moveTo(event.camera, event.keepZoom, zoomAtLeast = event.zoomAtLeast)
                        }
                    }

                    is NativeMapEvents.FitBounds -> if (event.aroundHistory != null) {
                        followJump?.cancel()
                        historyLayout.fit?.cancel()
                        historyLayout.fit = scope.launch {
                            // Once the date bar, the timeline and the sheet, resting or hidden, are laid out
                            withTimeoutOrNull(HISTORY_FIT_WAIT) {
                                snapshotFlow {
                                    val rest = if (historyHighlighted) SheetValue.PartiallyExpanded else SheetValue.Hidden
                                    val current = sheetState.currentValue
                                    // An expanded Stats sheet stays up while the day changes, the fit keeps clear of it
                                    val resting = current == rest || (statsSheetShown && current == SheetValue.Expanded)
                                    historyLayout.ready && resting && sheetState.targetValue == current
                                }.first { it }
                            }
                            withFrameNanos { }
                            // Closed, opened again, fit again or touched meanwhile: these bounds are out of date
                            if (!vm.isFitCurrent(event)) return@launch
                            controller.fitBounds(
                                event.south,
                                event.west,
                                event.north,
                                event.east,
                                historyLayout.padding(density, currentLayoutDirection),
                            )
                        }
                    } else {
                        followJump?.cancel()
                        historyLayout.fit?.cancel()
                        controller.fitBounds(
                            event.south,
                            event.west,
                            event.north,
                            event.east,
                            NativeMapController.Padding(with(density) { 64.dp.roundToPx() }),
                        )
                    }

                    is NativeMapEvents.HistoryUnavailable -> scope.launch {
                        val text = when (event.reason) {
                            NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS -> R.string.map_history_no_access
                            NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED -> R.string.map_history_limit_reached
                            NativeMapEvents.HistoryUnavailable.Reason.UPDATE_REQUIRED -> R.string.map_history_update_required
                            NativeMapEvents.HistoryUnavailable.Reason.FAILED -> R.string.map_history_failed
                            NativeMapEvents.HistoryUnavailable.Reason.WATCH_CHANGED -> R.string.watch_details_hour_changed
                            NativeMapEvents.HistoryUnavailable.Reason.WATCH_UNAVAILABLE -> R.string.watch_details_hour_not_available
                            NativeMapEvents.HistoryUnavailable.Reason.OUT_OF_RANGE -> R.string.watch_details_hour_out_of_range
                            NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED -> R.string.map_history_flight_changed
                        }
                        snackbarHostState.showSnackbar(context.getString(text))
                    }

                    NativeMapEvents.HistoryEmpty -> scope.launch {
                        snackbarHostState.showSnackbar(context.getString(R.string.map_history_empty))
                    }

                    is NativeMapEvents.PinnedTruncated -> scope.launch {
                        snackbarHostState.showSnackbar(pinnedTruncatedText(context.resources, event))
                    }

                    is NativeMapEvents.ShareAircraft -> {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, event.text)
                        }
                        context.startActivity(Intent.createChooser(intent, context.getString(R.string.common_share_action)))
                    }

                    is NativeMapEvents.PeekSheet -> sheetRequests.request(event.selection, listPosition = null)

                    is NativeMapEvents.ExpandSheet -> sheetRequests.request(event.selection, event.listPosition)
                }
            }
            .launchIn(this)
    }

    var isFullscreen by rememberSaveable { mutableStateOf(false) }
    val railLabels = rememberRailIntro()
    // The labels still animate out after the intro ends
    var railSettled by remember { mutableStateOf(!railLabels) }
    LaunchedEffect(railLabels) {
        if (!railLabels) {
            delay(RAIL_LABEL_EXIT)
            railSettled = true
        }
    }
    HideBottomNavBar(hidden = isFullscreen)
    var optionsOpen by rememberSaveable { mutableStateOf(false) }

    val scaffoldState = rememberBottomSheetScaffoldState(
        bottomSheetState = sheetState,
        snackbarHostState = snackbarHostState,
    )

    val selection = state?.selection
    val selectedHex = state?.selectedHex
    val airportSelected = selection is NativeMapViewModel.Selected.Airport
    var lastDetails by remember { mutableStateOf<MapAircraftDetails?>(null) }
    // While the sheet slides away it keeps showing the aircraft it showed, and selecting the same
    // aircraft again keeps the full details until the server answers again. What the history showed
    // never stands in for the aircraft now, nor the other way round.
    val details = remember {
        derivedStateOf {
            val freshDetails = fullState.value?.details
            // A replay's sheet never shows what the live map left, nor the other way round
            val last = lastDetails?.takeIf { it.isHistorical == inHistory }
            when {
                freshDetails == null -> last
                freshDetails.isPartial && last?.let {
                    !it.isPartial && it.hex == freshDetails.hex && it.isHistorical == freshDetails.isHistorical
                } == true -> last

                else -> freshDetails
            }
        }
    }
    // From a flow, so the screen itself doesn't read the details
    LaunchedEffect(Unit) {
        snapshotFlow { details.value }.collect { if (it != null) lastDetails = it }
    }
    val hasDetails by remember { derivedStateOf { details.value != null } }
    // Like the aircraft's details, the airport's stay while the sheet slides away
    var lastAirport by remember { mutableStateOf<AirportDetailsState?>(null) }
    LaunchedEffect(Unit) {
        snapshotFlow { airportSheet.value }.collect { if (it != null) lastAirport = it }
    }
    var lastAirportFlights by remember { mutableStateOf<AirportFlightsUiState?>(null) }
    LaunchedEffect(Unit) {
        snapshotFlow { airportFlights.value }.collect { if (it != null) lastAirportFlights = it }
    }
    // Only the sheet reads it
    val recentFlights = vm.recentFlights.collectAsStateWithLifecycle()
    val recentFlightsActions = remember(vm) {
        RecentFlightsActions(vm::openAllFlights, vm::openFlight, vm::retryRecentFlights, vm::upgradeForFlights)
    }
    LaunchedEffect(Unit) {
        try {
            snapshotFlow { sheetState.currentValue == SheetValue.Expanded && !inHistory }
                .collect { vm.onRecentFlightsVisible(it) }
        } finally {
            vm.onRecentFlightsVisible(false)
        }
    }
    // Whichever took over the sheet drops what the other one left in it
    LaunchedEffect(selection) {
        when (selection) {
            is NativeMapViewModel.Selected.Airport -> lastDetails = null
            is NativeMapViewModel.Selected.Aircraft -> lastAirport = null
            null -> Unit
        }
    }
    val airportInSheet by remember {
        derivedStateOf {
            // A replay's sheet is its highlighted aircraft's; the airport selection waits for the live map
            if (inHistory) return@derivedStateOf false
            when (state?.selection) {
                is NativeMapViewModel.Selected.Airport -> true
                is NativeMapViewModel.Selected.Aircraft -> false
                null -> details.value == null && lastAirport != null
            }
        }
    }
    val detailsLoading by remember {
        derivedStateOf { details.value?.isPartial == true && fullState.value?.detailsLoading == true }
    }
    val sheetListState = rememberLazyListState()
    val shownHex by remember { derivedStateOf { details.value?.hex } }
    LaunchedEffect(shownHex) { sheetListState.scrollToItem(0) }
    val airportListState = rememberLazyListState()
    val airportFlightsActions = remember(vm) {
        AirportFlightsActions(
            onShowFlights = vm::showAirportFlights,
            onRefresh = vm::refreshAirportFlights,
            onShowMore = vm::showMoreAirportFlights,
            onSelectSection = vm::selectAirportFlightsSection,
            onRetry = vm::retryAirportFlights,
            onReload = vm::reloadAirportFlights,
            onOpenAircraft = { hex ->
                val position = SheetListPosition(
                    airportListState.firstVisibleItemIndex,
                    airportListState.firstVisibleItemScrollOffset,
                )
                vm.openFlightAircraft(hex, controller.camera(), position)
            },
        )
    }
    val shownAirport by remember { derivedStateOf { (airportSheet.value ?: lastAirport)?.target } }
    LaunchedEffect(shownAirport) {
        // Coming back to it, the list returns to where it was instead
        if (!sheetRequests.restoresList(shownAirport)) airportListState.scrollToItem(0)
    }
    // Back belongs to a sheet opened over the map, also before it has drawn its own window
    val coveredBySheet = LocalCoveredBySheet.current
    BackHandler(enabled = selection != null && !inHistory && !historyOpening && !coveredBySheet) { vm.onBack() }
    // Registered later, so it goes first: back collapses an expanded sheet before it closes
    BackHandler(enabled = selection != null && sheetState.currentValue == SheetValue.Expanded && !coveredBySheet) {
        scope.launch { sheetState.partialExpand() }
    }
    // Registered later, so it goes first: back from the history is back to the live map, or from a Full flight to its
    // area. While a history opens it stops only that, the selection stays
    BackHandler(enabled = (inHistory || historyOpening) && !coveredBySheet) { vm.historyBack() }
    // Registered later, so it goes first: back collapses an expanded Stats sheet before it leaves the replay
    BackHandler(
        enabled = statsBackCollapses(
            inHistory = inHistory,
            stats = statsSheetShown,
            expanded = sheetState.currentValue == SheetValue.Expanded,
            coveredBySheet = coveredBySheet,
        ),
    ) {
        scope.launch { sheetState.partialExpand() }
    }
    // The hides the screen asks for come once the highlight cleared, the replay closed or another sheet covers the map
    sheetRefusesHidden.value = replaySheetRefusesHidden(inHistory, historyHighlighted, coveredBySheet)
    // Large enough, the list stays beside the map instead of covering it. A phone in landscape is wide enough,
    // but the map beside the list would be a strip under the app bar.
    val configuration = LocalConfiguration.current
    val listDocked = configuration.screenWidthDp.dp >= DOCKED_LIST_MIN_WIDTH &&
            configuration.screenHeightDp.dp >= DOCKED_LIST_MIN_HEIGHT
    val listOverlaid = isSidebarOpen && !listDocked
    // The overlaid list covers everything else, so back closes it first
    BackHandler(enabled = listOverlaid && !coveredBySheet) { vm.closeSidebar() }
    BackHandler(enabled = areaDraft != null && !coveredBySheet) { vm.cancelAreaDraft() }
    // A sheet restored before the map's state is pending, Back cancels it
    BackHandler(enabled = optionsOpen && state == null && !coveredBySheet) { optionsOpen = false }
    // Once per draft, not when coming back to one left open: the area in view above the editor
    var areaFitSession by rememberSaveable { mutableLongStateOf(-1L) }
    val currentAreaStops by rememberUpdatedState(areaStops)
    LaunchedEffect(areaDraft?.session) {
        val session = areaDraft?.session ?: return@LaunchedEffect
        if (session == areaFitSession) return@LaunchedEffect
        // The aircraft sheet makes way first, and the editor has to be measured
        withTimeoutOrNull(AREA_FIT_WAIT) {
            snapshotFlow {
                sheetState.currentValue == SheetValue.Hidden && sheetState.targetValue == SheetValue.Hidden && areaCoveredPx > 0
            }.first { it }
        } ?: return@LaunchedEffect
        withFrameNanos { }
        val draft = areaDraft ?: return@LaunchedEffect
        val radius = draft.shownRadius(currentAreaStops) ?: return@LaunchedEffect
        // Centered between the rail and its mirror, so either layout direction keeps clear of it
        val side = with(density) { (16.dp + MapControlRailWidth + 8.dp).roundToPx() }
        val top = with(density) { 64.dp.roundToPx() }
        // A short landscape map with the editor up leaves nothing to fit into
        if (historyLayout.mapHeight - top - areaCoveredPx <= 0) return@LaunchedEffect
        areaFitSession = session
        val ring = areaRing(draft.latitude, draft.longitude, radius.toDouble())
        controller.fitBounds(
            ring.south,
            ring.west,
            ring.north,
            ring.east,
            NativeMapController.Padding(left = side, top = top, right = side, bottom = areaCoveredPx),
        )
    }
    // The history needs the map, the sheet rests collapsed and at its top once it opens.
    // Not again when coming back to a history left open, the sheet stays as it was left.
    var historySheetSettled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(inHistory) {
        if (!inHistory) {
            historyLayout.fit?.cancel()
            historySheetSettled = false
            return@LaunchedEffect
        }
        if (historySheetSettled) return@LaunchedEffect
        sheetListState.scrollToItem(0)
        if (sheetState.currentValue != SheetValue.Hidden) sheetState.partialExpand()
        historySheetSettled = true
    }
    // Until the row is measured, about the height of its pills
    var floatingRowHeight by remember { mutableIntStateOf(with(density) { 40.dp.roundToPx() }) }

    // The sheet's peek is the glance at rest, measured by the sheet content itself
    var sheetLayoutHeight by remember { mutableIntStateOf(0) }
    // The Stats content takes the height it needs, the expanded sheet's top is where that leaves it
    var statsSheetHeight by remember { mutableIntStateOf(0) }
    // Measured by the content shown, neither the aircraft nor the airport peeks at the other's glance
    var glancePeekPx by remember(airportInSheet) { mutableIntStateOf(0) }
    val minPeekPx = with(density) { 180.dp.roundToPx() }
    val naturalPeekPx = when {
        glancePeekPx == 0 || sheetLayoutHeight == 0 -> minPeekPx
        // Large fonts on a short screen must still leave room for the map
        else -> min(glancePeekPx, max(minPeekPx, (sheetLayoutHeight * 0.6f).roundToInt()))
    }
    val historyGapPx = with(density) { 8.dp.roundToPx() }
    // The capped Stats sheet keeps the date bar, the controls and the timeline above it when expanded
    val statsMaxHeight = statsSheetMaxHeight(
        layoutHeight = sheetLayoutHeight,
        dateBarBottom = historyLayout.dateBarBottom,
        timelineHeight = historyLayout.scrubberHeight,
        gap = historyGapPx,
        peek = naturalPeekPx,
    )
    // At rest too, the timeline riding on the sheet stays below the date bar
    val statsPeekRoom = if (historyLayout.dateBarBottom > 0 && historyLayout.scrubberHeight > 0) {
        sheetLayoutHeight - historyLayout.dateBarBottom - historyLayout.scrubberHeight - 2 * historyGapPx
    } else {
        0
    }
    // The drag's flight while one runs, as the sheet shows it
    val statsHasFlight by remember { derivedStateOf { historyView.value?.let { statsDrag.flightOf(it) } != null } }
    val peekPx = replaySheetPeekPx(
        naturalPeek = naturalPeekPx,
        cap = statsMaxHeight,
        statsShown = statsSheetShown,
        statsHasFlight = statsHasFlight,
        layoutReady = historyLayout.ready,
        minTravel = with(density) { 48.dp.roundToPx() },
        minPeek = with(density) { 48.dp.roundToPx() },
        room = statsPeekRoom,
    )
    val statsSheetRises by remember(peekPx) { derivedStateOf { statsSheetHeight > peekPx } }
    // The peek and not where the sheet is, dragging or expanding the sheet leaves the followed aircraft in place
    val restingSheetInset = if (sheetState.currentValue != SheetValue.Hidden) peekPx else 0
    SideEffect { followInsetPx = restingSheetInset }
    // Set while a sheet opened over the map, e.g. the watch details, stands in for the aircraft's sheet: whether to expand it again
    var restoreExpanded by rememberSaveable { mutableStateOf<Boolean?>(null) }
    // In the history the sheet follows the highlight, not the selection
    val sheetWanted = if (inHistory) historyHighlighted else selection != null
    val currentSheetWanted by rememberUpdatedState(sheetWanted)
    // The peek grows while the details load, each change cancels the running settle, so every change settles again
    LaunchedEffect(selection, sheetWanted, peekPx, coveredBySheet) {
        if (!sheetWanted) {
            sheetState.hide()
            if (selection == null) {
                lastDetails = null
                lastAirport = null
            }
        } else if (!coveredBySheet && restoreExpanded == null && sheetState.targetValue != SheetValue.Expanded) {
            // The sheet needs its content laid out before it can peek
            withFrameNanos { }
            if (restoreExpanded == null && sheetState.targetValue != SheetValue.Expanded && !sheetRequests.holds(selection)) {
                sheetState.partialExpand()
            }
        }
    }
    LaunchedEffect(selection, coveredBySheet) {
        if (selection == null) {
            restoreExpanded = null
            return@LaunchedEffect
        }
        if (coveredBySheet) {
            if (restoreExpanded == null) restoreExpanded = sheetState.targetValue == SheetValue.Expanded
            sheetState.hide()
            return@LaunchedEffect
        }
        val expand = restoreExpanded ?: return@LaunchedEffect
        withFrameNanos { }
        // Cleared first, an interrupted animation must not leave it set
        restoreExpanded = null
        // Requested since, the request places the sheet
        if (sheetRequests.holds(selection)) return@LaunchedEffect
        // As the settling decides: a replay without a highlight shows no sheet
        if (!currentSheetWanted) return@LaunchedEffect
        if (expand) sheetState.expand() else sheetState.partialExpand()
    }
    // Today's content fills an expanded sheet: once Stats is gone, the sheet returns to its peek, or hides as settled
    var statsWasShown by remember { mutableStateOf(false) }
    LaunchedEffect(statsSheetShown) {
        if (statsSheetShown) {
            statsWasShown = true
            return@LaunchedEffect
        }
        if (!statsWasShown) return@LaunchedEffect
        statsWasShown = false
        if (currentSheetWanted && sheetState.targetValue == SheetValue.Expanded) sheetState.partialExpand()
    }
    // After each composition: a request applies once its selection is shown, whether the event or the state came first
    val sheetRequest = sheetRequests.pending
    SideEffect {
        sheetRequests.shown = selection
        val request = sheetRequest ?: return@SideEffect
        if (selection !== request.selection) {
            // Replaced by another selection, also one that came before the request's own was ever shown
            if (selection !== request.shownBefore) sheetRequests.drop(request)
            return@SideEffect
        }
        if (coveredBySheet || request.job != null) return@SideEffect
        request.job = scope.launch {
            try {
                // Lands after the settle's frame, which leaves the sheet to a held request
                withFrameNanos { }
                coroutineScope {
                    val position = request.listPosition
                    val restoreTarget = (request.selection as? NativeMapViewModel.Selected.Airport)?.target
                    if (position != null && restoreTarget != null) launch {
                        // Until the sheet has settled expanded, the list's height follows its progress until then,
                        // and the list is laid out with its flights section and is as long as it was
                        val ready = withTimeoutOrNull(AIRPORT_LIST_RESTORE_WAIT) {
                            snapshotFlow {
                                sheetState.currentValue == SheetValue.Expanded &&
                                        sheetState.targetValue == SheetValue.Expanded &&
                                        shownAirport == restoreTarget &&
                                        airportFlights.value != null &&
                                        airportListState.layoutInfo.totalItemsCount >
                                        maxOf(position.index, AIRPORT_SHEET_LEADING_ITEMS)
                            }.first { it }
                        }
                        val count = airportListState.layoutInfo.totalItemsCount
                        when {
                            ready != null -> airportListState.scrollToItem(position.index, position.offset)
                            shownAirport == restoreTarget && count > 0 -> airportListState.scrollToItem(count - 1)
                        }
                    }
                    // Its own child, a drag interrupting the animation leaves the list's restore running
                    launch { if (position != null) sheetState.expand() else sheetState.partialExpand() }
                }
            } finally {
                sheetRequests.done(request)
            }
        }
    }
    val sheetProgress: () -> Float = {
        // Material3 1.4 anchors the expanded sheet's top its height above the bottom, no higher than the top
        val expandedTop = if (statsSheetShown && statsSheetHeight > 0) {
            max(sheetLayoutHeight - max(statsSheetHeight, peekPx), 0)
        } else {
            0
        }
        sheetProgressOf(
            offset = runCatching { sheetState.requireOffset() }.getOrNull(),
            layoutHeight = sheetLayoutHeight,
            peek = peekPx,
            expandedTop = expandedTop,
            expanded = sheetState.currentValue == SheetValue.Expanded,
        )
    }
    // A shown sheet is only hidden for a selection when the user swipes it away, which ends the selection
    var sheetShown by remember { mutableStateOf(false) }
    LaunchedEffect(sheetState.currentValue) {
        if (sheetState.currentValue != SheetValue.Hidden) {
            sheetShown = true
            return@LaunchedEffect
        }
        // Hidden by the history's cleared highlight, the selection waits for the live map
        if (sheetShown && restoreExpanded == null && !inHistory && vm.state.value?.selection != null) vm.deselect()
        sheetShown = false
    }
    // Decided here and not in the lazy item: the sheet lays that out also while collapsed or covered
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val airportFlightsVisible by remember(coveredBySheet, listOverlaid) {
        derivedStateOf {
            airportInSheet && airportSheet.value != null &&
                    sheetState.currentValue != SheetValue.Hidden &&
                    !coveredBySheet && !listOverlaid &&
                    lifecycleState.isAtLeast(Lifecycle.State.STARTED)
        }
    }
    LaunchedEffect(airportFlightsVisible) { vm.setAirportFlightsVisible(airportFlightsVisible) }
    DisposableEffect(vm) { onDispose { vm.setAirportFlightsVisible(false) } }

    MapFullscreenEffect(isFullscreen)

    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f

    Scaffold(
        topBar = {
            if (!isFullscreen) {
                MapTopBar(
                    isPro = state?.isPro == true,
                    tagline = state?.tagline ?: stringResource(R.string.map_page_label),
                    onTierClick = { vm.goUpgrade() },
                    onSettingsClick = { vm.goSettings() },
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = when {
            !isFullscreen -> aplContentWindowInsets(hasBottomNav = true)
            // Pre-R the immersive effect can't hide the system bars, so keep their inset
            android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R -> aplContentWindowInsets(hasBottomNav = false)
            else -> WindowInsets(0, 0, 0, 0)
        },
    ) { contentPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = contentPadding.calculateTopPadding()),
        ) {
            val sheetCornerRadius by animateDpAsState(
                // An expanded Stats sheet stops below the history's controls, its corners stay round
                targetValue = if (sheetState.currentValue == SheetValue.Expanded && !statsSheetShown) 0.dp else 28.dp,
                label = "sheetCornerRadius",
            )
            // The map runs under the cutout in fullscreen and under side navigation bars in landscape, the overlays must not
            val avoidCutout = isFullscreen && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
            val screenInsets = if (avoidCutout) {
                WindowInsets.displayCutout
            } else {
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
            }
            val listPaneShown = isSidebarOpen && listDocked && !inHistory
            // The pane beside the map takes the end edge's insets
            val overlayInsets = if (listPaneShown) {
                screenInsets.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)
            } else {
                screenInsets
            }
            val cutoutSafe = Modifier.windowInsetsPadding(overlayInsets)
            val cutoutTop = if (avoidCutout) WindowInsets.displayCutout.getTop(density) else 0
            val layoutDirection = LocalLayoutDirection.current
            val overlayStartPx = if (layoutDirection == LayoutDirection.Ltr) {
                overlayInsets.getLeft(density, layoutDirection)
            } else {
                overlayInsets.getRight(density, layoutDirection)
            }
            val overlayEndPx = if (layoutDirection == LayoutDirection.Ltr) {
                overlayInsets.getRight(density, layoutDirection)
            } else {
                overlayInsets.getLeft(density, layoutDirection)
            }
            // The history has follow beside its playback controls, share and deselect wait until it is left
            val showFloatingActions = ((selectedHex != null && hasDetails) || airportSelected) &&
                    !listOverlaid && !inHistory && !coveredBySheet && areaDraft == null
            // The status keeps clear of the floating actions above the resting sheet
            val floatingActionsSpace = if (showFloatingActions && sheetState.targetValue != SheetValue.Expanded) {
                floatingRowHeight + with(density) { 8.dp.roundToPx() }
            } else {
                0
            }
            // The history's controls and timeline ride above the resting sheet
            val historyBarSpace = if (inHistory && historyLayout.scrubberHeight > 0) {
                historyLayout.scrubberHeight + with(density) { 8.dp.roundToPx() }
            } else {
                0
            }
            val pinnedHistory = state?.pinnedHistory?.takeIf {
                selection == null && !inHistory && !listOverlaid && !coveredBySheet && areaDraft == null
            }
            // Until the button is measured, about the height of its pill
            var pinnedHistoryHeight by remember { mutableIntStateOf(with(density) { 40.dp.roundToPx() }) }
            // Where the floating actions sit above a resting sheet, the button sits above the map's bottom
            val pinnedHistorySpace = if (pinnedHistory != null) pinnedHistoryHeight + with(density) { 12.dp.roundToPx() } else 0

            val listActions = remember(vm, listDocked) {
                MapListActions(
                    onClose = { vm.closeSidebar() },
                    onQueryChange = { vm.setListQuery(it) },
                    onToggleWatchedOnly = { vm.toggleListWatchedOnly() },
                    onToggleMilitaryOnly = { vm.toggleMilitaryOnly() },
                    onToggleAircraftKind = { vm.toggleAircraftKind(it) },
                    onShowAllAircraftKinds = { vm.showAllAircraftKinds() },
                    onToggleIsolate = { vm.toggleIsolate() },
                    onSort = { vm.setListSort(it) },
                    onClearFilters = { vm.clearAllListFilters() },
                    onAircraftClick = { hex -> vm.onSidebarAircraftClicked(hex, docked = listDocked) },
                    onAircraftLongClick = { hex -> vm.onSidebarAircraftLongClicked(hex) },
                )
            }
            val listFilters = state?.let {
                MapListFilters(
                    militaryOnly = it.toggles.militaryOnly,
                    kinds = it.toggles.kinds,
                    isolate = it.toggles.isolate,
                    canIsolate = it.selectedHex != null || it.pinnedCount > 0,
                )
            } ?: MapListFilters()

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .onSizeChanged { sheetLayoutHeight = it.height },
            ) {
                BottomSheetScaffold(
                    scaffoldState = scaffoldState,
                    sheetContent = {
                        if (airportInSheet) {
                            val airport = airportSheet.value ?: lastAirport ?: return@BottomSheetScaffold
                            // A different airport must not show the previous one's snapshot as its placeholder
                            key(airport.target) {
                                AirportDetailsSheetContent(
                                    display = airport.display,
                                    lookingUp = airport.lookingUp,
                                    watchArea = airportWatchArea.value,
                                    onShowOnMap = null,
                                    onWatchArea = vm::watchAirportArea,
                                    onOpenWebsite = vm::openAirportWebsite,
                                    onOpenWikipedia = vm::openAirportWikipedia,
                                    progress = sheetProgress,
                                    topInset = cutoutTop,
                                    maxPhotoHeight = (sheetLayoutHeight * 0.45f).roundToInt(),
                                    // A title that takes a second line once fully expanded must not move the peek
                                    onCollapsedHeight = { if (sheetProgress() < 1f) glancePeekPx = it },
                                    listState = airportListState,
                                    modifier = Modifier.windowInsetsPadding(overlayInsets.only(WindowInsetsSides.Horizontal)),
                                    flights = if (airportSheet.value != null) airportFlights.value else lastAirportFlights,
                                    flightsActions = airportFlightsActions,
                                )
                            }
                            return@BottomSheetScaffold
                        }
                        val shown = details.value ?: return@BottomSheetScaffold
                        ReplaySheetContent(
                            history = historyView,
                            details = shown,
                            progress = sheetProgress,
                            // On the flight the graphs show, the drag's while one runs
                            onSeek = { time ->
                                historyView.value?.let(statsDrag::flightOf)?.let { vm.seekHistoryGraph(time, it) }
                            },
                            onCollapsedHeight = { glancePeekPx = it },
                            onExpand = if (statsSheetRises) {
                                { scope.launch { sheetState.expand() } }
                            } else {
                                null
                            },
                            onCollapse = { scope.launch { sheetState.partialExpand() } },
                            statsPeek = peekPx,
                            statsDrag = statsDrag,
                            statsModifier = Modifier
                                .onSizeChanged { statsSheetHeight = it.height }
                                .heightIn(max = with(density) { statsMaxHeight.toDp() })
                                .windowInsetsPadding(overlayInsets.only(WindowInsetsSides.Horizontal)),
                        ) {
                            val latest = fullState.value
                            val currentRoute = (routeDisplay.value as? NativeMapViewModel.RouteDisplay.Result)
                                ?.takeIf { it.hex == state?.selectedHex }
                            val selection = latest?.takeIf { it.selectedHex.equals(shown.hex, ignoreCase = true) }
                            val lastPositionAt = selection?.let {
                                lastPositionNoteAt(
                                    inHistory = it.inHistory,
                                    selectedMissing = it.selectedMissing,
                                    seen = it.seen,
                                    partialDetails = shown.isPartial,
                                    unavailable = unavailableText(it, vm::serverNowMillis, barVisible = !isFullscreen) != null,
                                )
                            }
                            // A blocked request explains more than the aircraft missing from older answers
                            val note = if (latest?.inHistory == true) {
                                latest.historyNote?.let { stringResource(it.textRes) }
                            } else if (lastPositionAt != null) {
                                lastPositionNote(lastPositionAt, vm::serverNowMillis)
                            } else {
                                latest?.takeIf { shown.isPartial && !detailsLoading }?.let { current ->
                                    unavailableText(current, vm::serverNowMillis, barVisible = !isFullscreen)
                                        ?: stringResource(R.string.watch_list_item_no_current_data_msg).takeIf { current.selectedMissing }
                                }
                            }
                            AircraftDetailsSheetContent(
                                details = shown,
                                loading = detailsLoading,
                                note = note,
                                route = currentRoute?.route,
                                routeProgress = currentRoute?.progress ?: RouteProgress.Unknown,
                                heightAboveAirport = currentRoute?.heightAboveAirport,
                                progress = sheetProgress,
                                topInset = cutoutTop,
                                maxPhotoHeight = (sheetLayoutHeight * 0.45f).roundToInt(),
                                onCollapsedHeight = { glancePeekPx = it },
                                listState = sheetListState,
                                watched = shown.hex.trim().uppercase() in watchedHexes,
                                seen = selection?.seen?.takeIf { lastPositionAt == null },
                                serverNow = vm::serverNowMillis,
                                placeAction = null,
                                onWatchAction = vm::onWatchAction,
                                onWatchWithNote = vm::onWatchWithNote,
                                watchMatches = watchMatches.takeIf { !inHistory }.orEmpty(),
                                onOpenWatch = vm::openWatch,
                                onAirportClick = { vm.showAirport(it, controller.camera()) },
                                onFullFlight = if (fullFlightOffered) {
                                    { vm.openFullFlight(controller.camera()) }
                                } else {
                                    null
                                },
                                onTypeClick = vm::searchForType,
                                onAirlineClick = vm::searchForAirline,
                                onSquawkClick = vm::searchForSquawk,
                                onCopy = copyToClipboard,
                                recentFlights = sheetRecentFlights(recentFlights.value, inHistory),
                                recentFlightsActions = recentFlightsActions,
                                onPhotoClick = { link ->
                                    when {
                                        sheetState.currentValue == SheetValue.Expanded -> vm.onOpenUrl(link)
                                        !inHistory -> scope.launch { sheetState.expand() }
                                    }
                                },
                                modifier = Modifier.windowInsetsPadding(overlayInsets.only(WindowInsetsSides.Horizontal)),
                            )
                        }
                    },
                    sheetPeekHeight = with(density) { peekPx.toDp() },
                    sheetShape = RoundedCornerShape(topStart = sheetCornerRadius, topEnd = sheetCornerRadius),
                    sheetDragHandle = null,
                    // A drag would cancel the hide that follows a deselection and leave the sheet up,
                    // and the history keeps it collapsed unless it shows Stats. A pinned replay has no selection
                    sheetSwipeEnabled = sheetSwipeEnabled(
                        selected = selection != null,
                        inHistory = inHistory,
                        highlighted = historyHighlighted,
                        stats = statsSheetShown,
                    ),
                    snackbarHost = {
                        val actionsSpace = if (showFloatingActions) floatingRowHeight + with(density) { 8.dp.roundToPx() } else 0
                        val lift = with(density) {
                            snackbarLiftPx(sheetState.currentValue, inHistory, actionsSpace, historyBarSpace).toDp()
                        }
                        SnackbarHost(snackbarHostState, modifier = Modifier.padding(bottom = lift + with(density) { areaCoveredPx.toDp() }))
                    },
                    modifier = Modifier.fillMaxSize(),
                ) { _ ->
                    Box(modifier = Modifier.fillMaxSize()) {
                        var mapCredits by remember { mutableStateOf<Pair<String?, List<String>>>(null to emptyList()) }
                        var idleZoom by remember { mutableStateOf<Double?>(null) }
                        val camera = startCamera
                        val current = state
                        if (camera != null && current != null) {
                            NativeMapView(
                                controller = controller,
                                styleUrl = current.style.styleUrl(darkTheme),
                                startCamera = camera,
                                frames = vm.frames,
                                shapes = shapes,
                                labelFields = current.toggles.shownLabelFields,
                                militaryHighlight = current.toggles.militaryHighlight,
                                textScale = current.toggles.textScale,
                                iconScale = current.toggles.iconScale,
                                radarOpacity = current.toggles.radarOpacity,
                                // A replay draws the past, the watches are about now
                                watches = mapWatches.takeIf { current.toggles.watchHighlight && !inHistory },
                                zones = watchZones.takeIf { current.toggles.watchHighlight && !inHistory }.orEmpty(),
                                pinned = current.pinned.takeIf { !inHistory }.orEmpty(),
                                follow = current.toggles.follow,
                                followInset = { followInsetPx },
                                myLocation = current.myLocation,
                                lastSeen = current.lastSeenMark,
                                predictedLine = predictedLine.value,
                                // Like the airport sheet, the selected airport shows on the live map only
                                airport = airportSheet.value?.best?.takeIf { !inHistory },
                                area = areaDraft?.let { draft ->
                                    areaRadius?.let { AreaCircle(draft.latitude, draft.longitude, it) }
                                },
                                // Like the watches, the overlays show the present
                                overlays = current.overlaySpecs.takeIf { !inHistory }.orEmpty(),
                                onCameraIdle = { viewport, center ->
                                    idleZoom = center.zoom.toMapLibreZoom()
                                    vm.onCameraIdle(viewport, center)
                                },
                                onAircraftTapped = vm::onAircraftTapped,
                                onAirportTapped = vm::onAirportTapped,
                                onWatchZoneTapped = vm::onWatchZoneTapped,
                                onMapTapped = vm::onMapTapped,
                                onMapLongPressed = vm::onMapLongPressed,
                                onCreditsChanged = { url, credits -> mapCredits = url to credits },
                                onMapTouched = {
                                    SeenMapCredits.process.markDisplayedSeen()
                                    vm.onMapTouched()
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        var mapSize by remember { mutableStateOf(IntSize.Zero) }
                        val layoutDirection = LocalLayoutDirection.current
                        val insetTopPx = overlayInsets.getTop(density)
                        val insetBottomPx = overlayInsets.getBottom(density)
                        val insetEndPx = if (layoutDirection == LayoutDirection.Ltr) {
                            overlayInsets.getRight(density, layoutDirection)
                        } else {
                            overlayInsets.getLeft(density, layoutDirection)
                        }
                        val sheetTop = runCatching { sheetState.requireOffset() }.getOrNull()
                        // The sheet is centered and has a maximum width, on wide screens the end corner stays free
                        val sheetCoversEnd = with(density) {
                            val sheetWidth = minOf(mapSize.width, BottomSheetDefaults.SheetMaxWidth.roundToPx())
                            (mapSize.width - sheetWidth) / 2 < insetEndPx + (16.dp + MapControlRailWidth).roundToPx()
                        }
                        // The floating actions ride the sheet's edge while it rises, the rail stays clear of them until then
                        val railActionsSpace = if (showFloatingActions) floatingRowHeight + with(density) { 8.dp.roundToPx() } else 0
                        val freeBottomPx = if (sheetCoversEnd && sheetTop != null) {
                            (sheetTop - railActionsSpace - historyBarSpace).coerceAtMost(mapSize.height.toFloat())
                        } else {
                            mapSize.height.toFloat()
                        }.coerceAtMost((mapSize.height - areaCoveredPx).toFloat())
                            .coerceAtMost((mapSize.height - pinnedHistorySpace).toFloat())
                        historyLayout.mapHeight = mapSize.height
                        historyLayout.coveredBottom = sheetTop
                            ?.let { (mapSize.height - (it - floatingActionsSpace - historyBarSpace)).roundToInt() }
                            ?.coerceAtLeast(0) ?: 0
                        historyLayout.restingCoveredBottom = if (statsSheetShown) {
                            peekPx + floatingActionsSpace + historyBarSpace
                        } else {
                            historyLayout.coveredBottom
                        }
                        historyLayout.coveredEnd = insetEndPx + with(density) { (16.dp + MapControlRailWidth).roundToPx() }
                        val railRoom = with(density) { (freeBottomPx - insetTopPx).toDp() } - 16.dp
                        val railMaxHeight = if (mapSize != IntSize.Zero) {
                            (railRoom - 16.dp).coerceAtLeast(0.dp)
                        } else {
                            Dp.Unspecified
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .onSizeChanged { mapSize = it }
                                // Unpadded like the map itself, the fit's padding is measured against it
                                .onGloballyPositioned {
                                    historyLayout.map = it
                                    mapBottomGapPx = (rootView.height - it.boundsInWindow().bottom).roundToInt().coerceAtLeast(0)
                                }
                                .then(cutoutSafe)
                        ) {
                            // 0 while no chip shows
                            var chipsHeightPx by remember { mutableIntStateOf(0) }
                            HistoryShown(historyView) { history ->
                                val overlayPlacement = remember { HistoryOverlayPlacement(historyLayout) }
                                DisposableEffect(Unit) {
                                    onDispose {
                                        historyLayout.notesBottom = 0
                                        noteExplanations.clear()
                                    }
                                }
                                HistoryTopOverlay(
                                    view = history,
                                    onPrevious = { vm.showHistoryDay(forward = false) },
                                    onNext = { vm.showHistoryDay(forward = true) },
                                    onClose = { vm.closeHistory() },
                                    onNoteInfo = { note -> noteExplanations.show(note, context.getString(note.explanationRes)) },
                                    // Read while the overlay measures, so the sheet's offset of this frame decides
                                    scrubberTop = {
                                        val top = overlayPlacement.top
                                        val sheetOffset = runCatching { sheetState.requireOffset() }.getOrNull()
                                        val height = historyLayout.scrubberHeight
                                        if (top == null || sheetOffset == null || height == 0) {
                                            null
                                        } else {
                                            // As the scrubber below is offset, inside the overlays' bottom inset
                                            val bottom = sheetOffset - floatingActionsSpace -
                                                    with(density) { 8.dp.roundToPx() } - insetBottomPx
                                            bottom.roundToInt() - height - top
                                        }
                                    },
                                    onLayout = overlayPlacement::onLayout,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(start = 16.dp, top = 16.dp, end = 16.dp + MapControlRailWidth + 8.dp)
                                        .onGloballyPositioned { overlay ->
                                            val map = historyLayout.map?.takeIf { it.isAttached } ?: return@onGloballyPositioned
                                            overlayPlacement.onPositioned(map.localPositionOf(overlay, Offset.Zero).y.roundToInt())
                                        },
                                )
                            }
                            if (!inHistory) current?.let {
                                WithCap(fullState, vm::serverNowMillis, barVisible = !isFullscreen) { cap ->
                                    // A queued explanation for a chip that is gone would describe nothing on screen
                                    val capShown = cap != null
                                    DisposableEffect(capShown) { onDispose { if (capShown) capSnackbar?.cancel() } }
                                    DisposableEffect(Unit) { onDispose { chipsHeightPx = 0 } }
                                    MapFilterChips(
                                        militaryOnly = it.toggles.militaryOnly,
                                        kinds = it.toggles.kinds,
                                        isolating = it.isolating,
                                        pinnedCount = it.pinnedCount,
                                        query = listControls.query,
                                        watchedOnly = listControls.watchedOnly,
                                        cap = cap,
                                        onClearMilitaryOnly = { vm.toggleMilitaryOnly() },
                                        onClearKinds = { vm.showAllAircraftKinds() },
                                        onClearIsolate = { vm.toggleIsolate() },
                                        onClearPinned = { vm.clearPinned() },
                                        onClearQuery = { vm.setListQuery("") },
                                        onClearWatchedOnly = { vm.toggleListWatchedOnly() },
                                        onCapInfo = {
                                            if (cap != null) {
                                                capSnackbar?.cancel()
                                                capSnackbar = scope.launch { snackbarHostState.showSnackbar(cap.explanation) }
                                            }
                                        },
                                        // Keeps clear of the rail
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(start = 16.dp, top = 16.dp, end = 16.dp + MapControlRailWidth + 8.dp)
                                            .onSizeChanged { chipsHeightPx = it.height },
                                    )
                                }
                            }

                            MapControlRail(
                                isFullscreen = isFullscreen,
                                showAr = vm.hasRotationSensor,
                                showLabels = railLabels,
                                onOptions = {
                                    // The sheet needs the map's state, a tap before it would open it later
                                    if (state != null) {
                                        if (listOverlaid) vm.closeSidebar()
                                        optionsOpen = true
                                    }
                                },
                                onAircraftList = if (inHistory || areaDraft != null) null else {
                                    { vm.toggleSidebar() }
                                },
                                onAr = { vm.goToAr() },
                                onFullscreen = { isFullscreen = !isFullscreen },
                                onMyLocation = { vm.goToMyLocation() },
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(16.dp)
                                    .heightIn(max = railMaxHeight),
                            )

                            // Rides above the aircraft sheet; an expanded sheet, or too little map above it, leaves no room
                            // for it
                            val statusBottomPx = (
                                    sheetTop
                                        ?.let { (it - floatingActionsSpace - historyBarSpace).coerceAtMost(mapSize.height.toFloat()) }
                                        ?: mapSize.height.toFloat()
                                    ).coerceAtMost((mapSize.height - areaCoveredPx).toFloat())
                                .coerceAtMost((mapSize.height - pinnedHistorySpace).toFloat())
                            val statusRoom = with(density) { (statusBottomPx - insetTopPx).toDp() }
                            // 0 while neither the status nor the update card shows
                            var statusHeightPx by remember { mutableIntStateOf(0) }
                            val statusHeight = with(density) { statusHeightPx.toDp() }
                            if (sheetState.targetValue != SheetValue.Expanded && statusRoom >= MIN_STATUS_ROOM) {
                                DisposableEffect(Unit) { onDispose { statusHeightPx = 0 } }
                                // Keeps clear of the rail's foot, on both sides to stay centered
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(horizontal = 16.dp + MapControlRailWidth + 8.dp)
                                        .padding(bottom = STATUS_BOTTOM_MARGIN)
                                        .offset { IntOffset(0, -(mapSize.height - statusBottomPx).roundToInt()) }
                                        .onSizeChanged { statusHeightPx = it.height },
                                ) {
                                    val notice = updateNotice
                                    if (notice != null) {
                                        UpdateRequiredCard(
                                            notice = notice,
                                            modifier = Modifier.widthIn(max = 360.dp),
                                        )
                                    } else {
                                        MapStatus(
                                            fullState = fullState,
                                            attempt = viewingAttempt,
                                            serverNow = vm::serverNowMillis,
                                            barVisible = !isFullscreen,
                                            onRetry = { vm.retryViewing() },
                                        )
                                    }
                                }
                            }

                            val creditTop = mapCreditTop(
                                inHistory = inHistory,
                                dateBarBottomPx = historyLayout.dateBarBottom,
                                notesBottomPx = historyLayout.notesBottom,
                                insetTopPx = insetTopPx,
                                liveChipsHeightPx = chipsHeightPx,
                                density = density,
                            )
                            val creditDarkStyle = when (current?.style) {
                                NativeMapStyle.DARK, NativeMapStyle.FIORD -> true
                                NativeMapStyle.POSITRON, NativeMapStyle.LIBERTY, NativeMapStyle.BRIGHT -> false
                                NativeMapStyle.AUTO, null -> darkTheme
                            }
                            MapCredit(
                                styleKey = mapCredits.first,
                                credits = mapCredits.second,
                                // Of the overlays that are on, also while the history leaves them off the map
                                enabledOverlayCredits = state?.overlaySpecs
                                    ?.map { it.attribution }
                                    ?.filter { it.isNotEmpty() }
                                    ?.toSet(),
                                canShow = lifecycleState.isAtLeast(Lifecycle.State.STARTED) &&
                                        !optionsOpen && !listOverlaid && !coveredBySheet &&
                                        sheetState.targetValue != SheetValue.Expanded && railSettled,
                                darkStyle = creditDarkStyle,
                                room = mapCreditRoom(statusRoom = statusRoom, creditTop = creditTop, statusHeight = statusHeight),
                                onOpenUrl = vm::onOpenUrl,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(start = 16.dp, top = creditTop, end = 16.dp + MapControlRailWidth + 8.dp),
                                label = (idleZoom ?: camera?.zoom?.toMapLibreZoom())
                                    ?.let { zoom ->
                                        windLevelName(
                                            wind = drawnWind(current?.wind, current?.overlaySpecs.orEmpty(), inHistory),
                                            mapLibreZoom = zoom,
                                            surfaceName = stringResource(R.string.map_overlay_wind_level_surface),
                                        )
                                    }
                                    ?.let { stringResource(R.string.map_wind_level_label_x, it) },
                            )

                            if (sheetTop != null) HistoryShown(historyView) { scrubbed ->
                                DisposableEffect(Unit) { onDispose { historyLayout.scrubberHeight = 0 } }
                                HistoryScrubber(
                                    view = scrubbed,
                                    follow = state?.toggles?.follow == true,
                                    onSeek = vm::seekHistory,
                                    onTogglePlaying = vm::toggleHistoryPlaying,
                                    onCycleSpeed = vm::cycleHistorySpeed,
                                    onToggleFollow = vm::toggleFollow,
                                    onRetry = vm::retryHistory,
                                    onToggleStats = vm::toggleHistoryStats,
                                    onToggleWholeDay = vm::toggleHistoryWholeDay,
                                    statsFlight = statsDrag.flightOf(scrubbed),
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(horizontal = 12.dp)
                                        .widthIn(max = BottomSheetDefaults.SheetMaxWidth - 24.dp)
                                        .fillMaxWidth()
                                        .onSizeChanged { historyLayout.scrubberHeight = it.height }
                                        .offset {
                                            val bottom = sheetTop - floatingActionsSpace - with(density) { 8.dp.roundToPx() }
                                            IntOffset(0, -(mapSize.height - bottom).roundToInt())
                                        },
                                )
                            }

                            if (pinnedHistory != null) {
                                PinnedHistoryButton(
                                    action = pinnedHistory,
                                    count = state?.pinnedCount ?: 0,
                                    onClick = vm::openPinnedHistory,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(12.dp)
                                        .onSizeChanged { pinnedHistoryHeight = it.height },
                                )
                            }

                            val draft = areaDraft
                            if (draft != null) {
                                DisposableEffect(Unit) { onDispose { areaCoveredPx = 0 } }
                                HoldWindowForKeyboard()
                                // The keyboard, or in fullscreen the navigation bar, rises from the window's bottom, the map may end above it
                                val bottomInsetPx = maxOf(
                                    WindowInsets.ime.getBottom(density),
                                    if (isFullscreen) WindowInsets.navigationBars.getBottom(density) else 0,
                                )
                                val keyboardLiftPx = (bottomInsetPx - mapBottomGapPx).coerceAtLeast(0)
                                MapAreaEditor(
                                    draft = draft,
                                    stops = areaStops,
                                    radiusInMeters = areaRadius,
                                    maxRadiusKm = areaMaxRadiusKm,
                                    onLabelChange = vm::onAreaLabelChanged,
                                    onRadiusChange = vm::onAreaRadiusChanged,
                                    onBandChange = vm::onAreaBandChanged,
                                    onCancel = vm::cancelAreaDraft,
                                    onCreate = vm::createAreaWatch,
                                    onDelete = vm::deleteAreaWatch,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = with(density) { keyboardLiftPx.toDp() })
                                        .padding(12.dp)
                                        .widthIn(max = BottomSheetDefaults.SheetMaxWidth - 24.dp)
                                        .fillMaxWidth()
                                        .onGloballyPositioned { editor ->
                                            val map = historyLayout.map?.takeIf { it.isAttached } ?: return@onGloballyPositioned
                                            val top = map.localPositionOf(editor, Offset.Zero).y.roundToInt()
                                            // With its margin, so what is fit above it doesn't touch it
                                            areaCoveredPx = (map.size.height - top + with(density) { 12.dp.roundToPx() }).coerceAtLeast(0)
                                        },
                                )
                            }
                        }
                    }
                }

                // Above the whole scaffold, so they can sit on the sheet's photo as well as above the sheet
                if (showFloatingActions) {
                    SheetFloatingActions(
                        sheetTop = { runCatching { sheetState.requireOffset() }.getOrNull() },
                        contentScroll = {
                            val list = if (airportSelected) airportListState else sheetListState
                            when {
                                list.firstVisibleItemIndex == 0 -> list.firstVisibleItemScrollOffset
                                else -> Int.MAX_VALUE / 2
                            }
                        },
                        progress = sheetProgress,
                        safeTop = cutoutTop,
                        sheetMaxWidth = with(density) { BottomSheetDefaults.SheetMaxWidth.roundToPx() },
                        startInset = overlayStartPx,
                        endInset = overlayEndPx,
                        onRowHeight = { floatingRowHeight = it },
                        // The airport has nothing to follow, share or look back on
                        follow = (state?.toggles?.follow == true).takeIf { !airportSelected },
                        onToggleFollow = { vm.toggleFollow() },
                        onShare = if (airportSelected) null else {
                            { details.value?.let { vm.shareAircraft(it) } }
                        },
                        onClose = { vm.deselect() },
                        history = state?.historyAction.takeIf { !airportSelected },
                        historyPinned = state?.historyPinned ?: 0,
                        onHistory = { vm.openHistory() },
                        onCenter = if (airportSelected && airportSheet.value?.display?.hasPosition == true) {
                            vm::centerOnAirport
                        } else {
                            null
                        },
                    )
                }

                // Above the scaffold too, a selected aircraft's sheet would cover the list's lower rows
                MapSidebar(
                    visible = listOverlaid,
                    sidebarData = sidebarData,
                    controls = listControls,
                    filters = listFilters,
                    shapes = shapes,
                    selectedHex = selectedHex,
                    pinned = state?.pinned.orEmpty(),
                    actions = listActions,
                    // Its start is mid-screen, only its end and top can meet a cutout or a side navigation bar
                    panelModifier = Modifier.windowInsetsPadding(screenInsets.only(WindowInsetsSides.End + WindowInsetsSides.Top)),
                )

                // Watch messages answer a tap on the sheet, so they cover its card rather than the map above it
                SnackbarHost(
                    watchSnackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        // Above the area editor, whose answers these are while it is shown
                        .padding(bottom = with(density) { areaCoveredPx.toDp() })
                        .windowInsetsPadding(overlayInsets.only(WindowInsetsSides.Horizontal))
                        .then(
                            // The editor's height already clears the navigation bar
                            if (isFullscreen && areaCoveredPx == 0) {
                                Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                            } else {
                                Modifier
                            }
                        ),
                )
            }

            if (listPaneShown) {
                MapListPane(
                    sidebarData = sidebarData,
                    controls = listControls,
                    filters = listFilters,
                    shapes = shapes,
                    selectedHex = selectedHex,
                    pinned = state?.pinned.orEmpty(),
                    actions = listActions,
                    modifier = Modifier.windowInsetsPadding(screenInsets.only(WindowInsetsSides.End + WindowInsetsSides.Top)),
                )
            }
        }
    }

    // Switches flip the stored value, so the sheet waits for the state that shows it
    val current = state
    if (optionsOpen && current != null) {
        MapOptionsSheet(
            toggles = current.toggles,
            overlays = current.overlays,
            legendWind = legendWind(current.wind, current.overlaySpecs, inHistory),
            legendSigmets = legendSigmets(current.sigmets, current.overlaySpecs, inHistory),
            shapes = shapes,
            onToggleLabelField = { vm.toggleLabelField(it) },
            onToggleAllTracks = { vm.toggleAllTracks() },
            onTogglePredictedPath = { vm.togglePredictedPath() },
            onToggleMilitaryHighlight = { vm.toggleMilitaryHighlight() },
            onToggleWatchHighlight = { vm.toggleWatchHighlight() },
            onToggleOverlay = { vm.toggleOverlay(it) },
            onUpgrade = {
                optionsOpen = false
                vm.goUpgrade()
            },
            onToggleMultiSelect = { vm.toggleMultiSelect() },
            onOpenWebsite = {
                optionsOpen = false
                vm.openWebsite()
            },
            onResetMap = {
                optionsOpen = false
                vm.reset()
            },
            onDismiss = { optionsOpen = false },
        )
    }
}

// The filter chips with their margin
private val STATUS_TOP_ROOM = 16.dp + 48.dp

private val STATUS_BOTTOM_MARGIN = 24.dp

private val RAIL_LABEL_EXIT = 600.milliseconds

// Plus the status' touch height and its bottom margin
private val MIN_STATUS_ROOM = STATUS_TOP_ROOM + 48.dp + STATUS_BOTTOM_MARGIN

/**
 * The height the map credit may take with its top at [creditTop]: it keeps 8dp clear of the status' top while
 * [statusHeight] is above 0, of the bottom of [statusRoom] otherwise. All are measured from the overlays' top.
 */
internal fun mapCreditRoom(statusRoom: Dp, creditTop: Dp, statusHeight: Dp): Dp {
    val bottom = if (statusHeight > 0.dp) statusRoom - statusHeight - STATUS_BOTTOM_MARGIN else statusRoom
    return (bottom - 8.dp - creditTop).coerceAtLeast(0.dp)
}

/**
 * The map credit's top, measured from the overlays' top ([insetTopPx] below the map's): 8dp below the history's
 * replay notes, or its date bar without them, both in map px. On the live map below its filter chips.
 */
internal fun mapCreditTop(
    inHistory: Boolean,
    dateBarBottomPx: Int,
    notesBottomPx: Int,
    insetTopPx: Int,
    liveChipsHeightPx: Int,
    density: Density,
): Dp = with(density) {
    when {
        inHistory && dateBarBottomPx > 0 -> (max(dateBarBottomPx, notesBottomPx) - insetTopPx).toDp() + 8.dp
        !inHistory && liveChipsHeightPx > 0 -> 16.dp + liveChipsHeightPx.toDp() + 8.dp
        else -> 16.dp
    }
}

internal fun pinnedTruncatedText(resources: Resources, event: NativeMapEvents.PinnedTruncated): String =
    resources.getQuantityString(
        R.plurals.map_pinned_request_limit,
        event.requested,
        event.pinned,
        event.requested,
        MapAircraftProvider.MAX_PINNED,
    )

/**
 * How far snackbars rise above their place at the bottom: above the resting sheet, clear of the floating actions or
 * the history's scrubber. A replay without a sheet keeps its scrubber at the bottom, they stay above it.
 */
internal fun snackbarLiftPx(sheet: SheetValue, inHistory: Boolean, actionsSpace: Int, historyBarSpace: Int): Int = when {
    sheet == SheetValue.PartiallyExpanded -> actionsSpace + historyBarSpace
    sheet == SheetValue.Hidden && inHistory -> historyBarSpace
    else -> 0
}

/** The name of the level whose barbs [wind] shows at [mapLibreZoom]; null without [wind] or levels. */
internal fun windLevelName(wind: NativeMapViewModel.WindInfo?, mapLibreZoom: Double, surfaceName: String): String? {
    if (wind == null) return null
    val id = resolveWindBand(windBand(mapLibreZoom), wind.levels.map { it.id }, wind.defaultLevel) ?: return null
    return if (id == WIND_LEVEL_SURFACE) surfaceName else wind.levels.first { it.id == id }.title
}

// Material's expanded width and medium height classes, which leave the map 480dp beside the list
private val DOCKED_LIST_MIN_WIDTH = 840.dp
private val DOCKED_LIST_MIN_HEIGHT = 480.dp

private const val HISTORY_FIT_WAIT = 2_000L
private const val AREA_FIT_WAIT = 2_000L
private const val AIRPORT_LIST_RESTORE_WAIT = 2_000L
private const val FOLLOW_JUMP_SHEET_WAIT = 1_500L

/** The part of [NativeMapViewModel.State] the screen itself reads. */
private data class ScreenState(
    val tagline: String,
    val isPro: Boolean,
    val style: NativeMapStyle,
    val toggles: NativeMapViewModel.Toggles,
    val overlays: List<NativeMapViewModel.OverlayOption>,
    val overlaySpecs: List<OverlaySpec>,
    val wind: NativeMapViewModel.WindInfo?,
    val sigmets: NativeMapViewModel.SigmetInfo?,
    val selection: NativeMapViewModel.Selected?,
    val myLocation: Pair<Double, Double>?,
    val pinned: List<AircraftHex>,
    val isolating: Boolean,
    val historyAction: NativeMapViewModel.HistoryAction?,
    val historyPinned: Int,
    val pinnedHistory: NativeMapViewModel.HistoryAction?,
    val lastSeenMark: NativeMapViewModel.LastSeenMark?,
) {
    val selectedHex: AircraftHex? get() = (selection as? NativeMapViewModel.Selected.Aircraft)?.hex
    val pinnedCount: Int get() = pinned.size

    constructor(state: NativeMapViewModel.State) : this(
        tagline = state.tagline,
        isPro = state.isPro,
        style = state.style,
        toggles = state.toggles,
        overlays = state.overlays,
        overlaySpecs = state.overlaySpecs,
        wind = state.wind,
        sigmets = state.sigmets,
        selection = state.selection,
        myLocation = state.myLocation,
        pinned = state.pinned,
        isolating = state.isolating,
        historyAction = state.historyAction,
        historyPinned = state.historyPinned,
        pinnedHistory = state.pinnedHistory,
        lastSeenMark = state.lastSeenMark,
    )
}

/**
 * Where the history's overlays cover the map, in px, so its day is fitted between them, and the
 * pending fit, which closing the history or another camera move cancels.
 */
private class HistoryLayout {
    var dateBarBottom by mutableIntStateOf(0)

    /** The shown replay notes' bottom, 0 while none show. */
    var notesBottom by mutableIntStateOf(0)
    var scrubberHeight by mutableIntStateOf(0)
    var coveredBottom = 0

    /** [coveredBottom] with the sheet at its peek, where an expanded Stats sheet goes back to. */
    var restingCoveredBottom = 0
    var coveredEnd = 0
    var mapHeight = 0
    var map: LayoutCoordinates? = null
    var fit: Job? = null

    val ready: Boolean get() = dateBarBottom > 0 && scrubberHeight > 0

    fun padding(density: Density, direction: LayoutDirection): NativeMapController.Padding = historyFitPadding(
        dateBarBottom = dateBarBottom,
        notesBottom = notesBottom,
        coveredBottom = coveredBottom,
        restingCoveredBottom = restingCoveredBottom,
        coveredEnd = coveredEnd,
        mapHeight = mapHeight,
        margin = with(density) { 16.dp.roundToPx() },
        minRoom = with(density) { 96.dp.roundToPx() },
        rtl = direction == LayoutDirection.Rtl,
    )
}

/**
 * The padding a replay's day is fitted within, px: below the date bar and its notes, above what covers the map's
 * bottom, clear of the rail at the end. The rail's end is the left in right-to-left layouts; the map's padding is not
 * mirrored.
 */
internal fun historyFitPadding(
    dateBarBottom: Int,
    notesBottom: Int,
    coveredBottom: Int,
    restingCoveredBottom: Int,
    coveredEnd: Int,
    mapHeight: Int,
    margin: Int,
    minRoom: Int,
    rtl: Boolean,
): NativeMapController.Padding {
    val top = max(dateBarBottom, notesBottom) + margin
    // Too little room left above an expanded Stats sheet: where it rests. Then still too little: centred on the
    // whole map is better than squeezed
    val bottom = listOf(coveredBottom, restingCoveredBottom)
        .map { it + margin }
        .firstOrNull { mapHeight - top - it >= minRoom }
        ?: return NativeMapController.Padding(margin)
    val end = coveredEnd + margin
    return if (rtl) {
        NativeMapController.Padding(left = end, top = top, right = margin, bottom = bottom)
    } else {
        NativeMapController.Padding(left = margin, top = top, right = end, bottom = bottom)
    }
}

/** Where the history's top overlay sits in the map, and the map px of the bottoms from its latest layout pass. */
private class HistoryOverlayPlacement(private val layout: HistoryLayout) {
    /** The overlay's top in the map, px; null until it was positioned. */
    var top by mutableStateOf<Int?>(null)
        private set
    private var dateBarBottom = 0
    private var notesBottom = 0

    /** In the overlay's own coordinates, see [HistoryTopOverlay]. */
    fun onLayout(dateBarBottom: Int, notesBottom: Int) {
        this.dateBarBottom = dateBarBottom
        this.notesBottom = notesBottom
        publish()
    }

    fun onPositioned(top: Int) {
        this.top = top
        publish()
    }

    // Every layout pass repeats its values, the states ignore writes of the value they hold
    private fun publish() {
        val top = top ?: return
        layout.dateBarBottom = top + dateBarBottom
        layout.notesBottom = if (notesBottom > 0) top + notesBottom else 0
    }
}

/**
 * The latest [NativeMapEvents.PeekSheet] or [NativeMapEvents.ExpandSheet], held until the screen shows its
 * selection and the sheet got there. The events arrive apart from the state, either can come first.
 */
private class SheetRequests {
    var pending by mutableStateOf<SheetRequest?>(null)
        private set

    /** The selection the screen last composed. */
    var shown: NativeMapViewModel.Selected? = null

    fun request(selection: NativeMapViewModel.Selected, listPosition: SheetListPosition?) {
        pending?.job?.cancel()
        pending = SheetRequest(selection, listPosition, shownBefore = shown)
    }

    fun drop(request: SheetRequest) {
        request.job?.cancel()
        done(request)
    }

    fun done(request: SheetRequest) {
        if (pending === request) pending = null
    }

    fun holds(selection: NativeMapViewModel.Selected?): Boolean = selection != null && pending?.selection === selection

    fun restoresList(target: AirportTarget?): Boolean {
        val request = pending ?: return false
        return target != null && request.listPosition != null &&
                (request.selection as? NativeMapViewModel.Selected.Airport)?.target == target
    }
}

/** Expands with the airport's list at [listPosition], without one it peeks. */
private class SheetRequest(
    val selection: NativeMapViewModel.Selected,
    val listPosition: SheetListPosition?,
    val shownBefore: NativeMapViewModel.Selected?,
) {
    var job: Job? = null
}

/** Its own scope reads the cursor, so a playback step recomposes the overlays and not the screen. */
@Composable
private fun BoxScope.HistoryShown(
    history: State<NativeMapViewModel.HistoryView?>,
    content: @Composable BoxScope.(NativeMapViewModel.HistoryView) -> Unit,
) {
    val view = history.value ?: return
    content(view)
}

private val NativeMapViewModel.HistoryNote.textRes: Int
    get() = when (this) {
        NativeMapViewModel.HistoryNote.NOT_SEEN -> R.string.map_history_not_seen
        NativeMapViewModel.HistoryNote.NOT_RECORDED -> R.string.map_history_not_recorded
        NativeMapViewModel.HistoryNote.NOT_LOADED -> R.string.map_history_not_loaded
        NativeMapViewModel.HistoryNote.OMITTED -> R.string.map_history_omitted
        NativeMapViewModel.HistoryNote.ESTIMATED -> R.string.map_history_estimated
    }

/**
 * Why no answers arrive or positions are aging, null while the map is up to date. While [barVisible]
 * the bar above the navigation says why the server gives no data, see [viewingMessage].
 */
@Composable
private fun unavailableText(state: NativeMapViewModel.State, serverNow: () -> Long, barVisible: Boolean): String? =
    when (val message = viewingMessage(state.waiting, state.offline, state.serverStatus, barVisible)) {
        null -> null
        is ViewingMessage.AllowanceUsedUp -> {
            val resetsAt = message.resetsAt
            // Server time: the reset instant is the server's. The text counts whole minutes at its finest
            val now by produceState(initialValue = serverNow(), key1 = resetsAt) {
                while (true) {
                    delay(60_000)
                    value = serverNow()
                }
            }
            stringResource(
                R.string.map_status_allowance_used_up,
                relativeResetText(resetsAt, now, LocalConfiguration.current.locales[0]),
            )
        }

        ViewingMessage.Unavailable -> stringResource(R.string.map_status_unavailable)
        ViewingMessage.ConnectionProblem -> stringResource(R.string.map_status_connection_problem)
        ViewingMessage.PositionsOutdated -> stringResource(R.string.map_status_positions_outdated)
        is ViewingMessage.Server -> {
            val instantNow = remember(serverNow) { { Instant.ofEpochMilli(serverNow()) } }
            val now = rememberServerStatusNow(message.status.until, instantNow)
            serverStatusText(message.status, now, ZoneId.systemDefault(), LocalConfiguration.current.locales[0])
        }
    }

/**
 * Null while nothing is left out, or while no answer can come that zooming in would change. Read
 * in its own scope, a new answer recomposes only [content].
 */
@Composable
private fun WithCap(
    fullState: State<NativeMapViewModel.State?>,
    serverNow: () -> Long,
    barVisible: Boolean,
    content: @Composable (cap: MapCapNote?) -> Unit,
) {
    val state = fullState.value
    val altitude = state?.capAltitude
    // A refused app gets no new answers, the counts are from before
    val cap = if (
        state?.capped == true &&
        state.waiting !is AircraftRepo.ViewingState.Reason.UpdateRequired &&
        unavailableText(state, serverNow, barVisible) == null
    ) {
        val shown = state.shownCount
        if (altitude != null) {
            MapCapNote(
                stringResource(R.string.map_cap_chip_altitude, LocalUnitFormatter.current.altitudeAtMost(altitude.aboveFeet).text()),
                altitude.totalMatching
                    ?.let { pluralStringResource(R.plurals.map_status_capped_altitude, it, altitude.shownCount, it) }
                    ?: pluralStringResource(
                        R.plurals.map_status_capped_altitude_unknown_total,
                        altitude.shownCount,
                        altitude.shownCount,
                    ),
            )
        } else {
            state.totalMatching
                ?.let {
                    MapCapNote(
                        stringResource(R.string.map_cap_chip, shown, it),
                        pluralStringResource(R.plurals.map_status_capped, it, shown, it),
                    )
                }
                ?: MapCapNote(
                    pluralStringResource(R.plurals.map_cap_chip_unknown_total, shown, shown),
                    pluralStringResource(R.plurals.map_status_capped_unknown_total, shown, shown),
                )
        }
    } else {
        null
    }
    content(cap)
}

/**
 * Why the map shows no aircraft, only aging positions, aircraft of the other filter, or not yet
 * those of the view. Failed requests can be retried from it, [attempt] is true while a request is out.
 */
@Composable
private fun MapStatus(
    fullState: State<NativeMapViewModel.State?>,
    attempt: State<Boolean>,
    serverNow: () -> Long,
    barVisible: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = fullState.value ?: return
    val text = unavailableText(state, serverNow, barVisible)
        ?: stringResource(R.string.map_status_filter_loading).takeIf { state.filterPending || state.viewPending }
        ?: return
    // Restricted, revoked or used up, another request can't change it
    val retryable = state.waiting is AircraftRepo.ViewingState.Reason.Offline || (state.waiting == null && state.offline)
    val shape = RoundedCornerShape(16.dp)
    val color = Color.Black.copy(alpha = 0.6f)
    if (!retryable) {
        Box(
            modifier = modifier
                .widthIn(max = 360.dp)
                .background(color, shape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(text = text, color = Color.White, fontSize = 12.sp, textAlign = TextAlign.Center)
        }
        return
    }
    val retrying = attempt.value
    Surface(
        onClick = onRetry,
        enabled = !retrying,
        shape = shape,
        color = color,
        contentColor = Color.White,
        modifier = modifier.widthIn(max = 360.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = text,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (retrying) {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier
                        .padding(1.dp)
                        .size(14.dp),
                )
            } else {
                Icon(
                    Icons.TwoTone.Refresh,
                    contentDescription = stringResource(R.string.common_refresh_action),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
