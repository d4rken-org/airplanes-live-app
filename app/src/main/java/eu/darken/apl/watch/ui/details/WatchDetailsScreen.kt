package eu.darken.apl.watch.ui.details

import android.Manifest
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.ContentCopy
import androidx.compose.material.icons.twotone.Delete
import androidx.compose.material.icons.twotone.Edit
import androidx.compose.material.icons.twotone.EditLocation
import androidx.compose.material.icons.twotone.EditNote
import androidx.compose.material.icons.twotone.Height
import androidx.compose.material.icons.twotone.History
import androidx.compose.material.icons.twotone.Map
import androidx.compose.material.icons.twotone.MoreVert
import androidx.compose.material.icons.twotone.Navigation
import androidx.compose.material.icons.twotone.NotificationsActive
import androidx.compose.material.icons.twotone.NotificationsOff
import androidx.compose.material.icons.twotone.Place
import androidx.compose.material.icons.twotone.Search
import androidx.compose.material.icons.twotone.TripOrigin
import androidx.compose.material.icons.twotone.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isFinite
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.darken.apl.R
import eu.darken.apl.common.chart.ChartState
import eu.darken.apl.common.compose.GlanceMetric
import eu.darken.apl.common.compose.SheetAction
import eu.darken.apl.common.compose.SheetActionsAnchor
import eu.darken.apl.common.compose.SheetGlanceArrangement
import eu.darken.apl.common.compose.SheetGlanceDefaults
import eu.darken.apl.common.compose.SheetGlanceLayout
import eu.darken.apl.common.compose.SnackbarPresenter
import eu.darken.apl.common.compose.StatusPill
import eu.darken.apl.common.compose.grownMediaWidthDp
import eu.darken.apl.common.compose.keepInVisibleWindow
import eu.darken.apl.common.compose.rememberCopyToClipboard
import eu.darken.apl.common.compose.rememberModalSheetProgress
import eu.darken.apl.common.compose.rememberSheetOpeningDrag
import eu.darken.apl.common.compose.sheetGlanceMediaStage
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.error.ErrorEventHandler
import eu.darken.apl.common.flight.Airport
import eu.darken.apl.common.flight.ui.GlanceRoute
import eu.darken.apl.common.navigation.NavigationEventHandler
import eu.darken.apl.common.planespotters.PlanespottersMeta
import eu.darken.apl.common.planespotters.PlanespottersThumbnail
import eu.darken.apl.common.planespotters.coil.AircraftThumbnailQuery
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.altitudeText
import eu.darken.apl.common.units.distanceText
import eu.darken.apl.common.units.speedText
import eu.darken.apl.common.units.text
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.SquawkEmergency
import eu.darken.apl.main.core.aircraft.isLiveAt
import eu.darken.apl.main.core.aircraft.sourceType
import eu.darken.apl.watch.core.capabilities
import eu.darken.apl.watch.core.history.HistoryFill
import eu.darken.apl.watch.core.history.HourAircraft
import eu.darken.apl.watch.core.history.WatchActivityGrid
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import eu.darken.apl.watch.ui.AltitudeBand
import eu.darken.apl.watch.ui.AltitudeBandInput
import eu.darken.apl.watch.ui.AltitudeBandInputSaver
import eu.darken.apl.watch.ui.LocationAltitudeBandFields
import eu.darken.apl.watch.ui.LocationRadiusPicker
import eu.darken.apl.watch.ui.RadiusStops
import eu.darken.apl.watch.ui.altitudeBandText
import eu.darken.apl.watch.ui.altitudeBandUnit
import eu.darken.apl.watch.ui.altitudeBandValueText
import eu.darken.apl.watch.ui.chart.ActivityGrid
import eu.darken.apl.watch.ui.chart.ActivityGridLegend
import eu.darken.apl.watch.ui.chart.WatchCountChart
import eu.darken.apl.watch.ui.icon
import eu.darken.apl.watch.ui.radiusText
import eu.darken.apl.watch.ui.showHistoryNoAccess
import eu.darken.apl.watch.ui.thumbnail.LocationMapThumbnail
import eu.darken.apl.watch.ui.thumbnail.LocationThumbnailSpec
import eu.darken.apl.watch.ui.thumbnail.WatchTypeTile
import eu.darken.apl.watch.ui.title
import eu.darken.apl.watch.ui.type
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

private val TAG = logTag("Watch", "Details", "Screen")

@Composable
fun WatchDetailsSheetHost(
    watchId: String,
    vm: WatchDetailsViewModel = hiltViewModel(),
) {
    NavigationEventHandler(vm)
    ErrorEventHandler(vm)

    LaunchedEffect(watchId) {
        vm.init(watchId)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    val state by vm.state.collectAsStateWithLifecycle(initialValue = null)
    val currentState = state ?: return

    var showRemoveDialog by remember { mutableStateOf(false) }

    val sheetState = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    // Shown inside the sheet, which has a window of its own, the screen's snackbars would be under its scrim
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbars = remember { SnackbarPresenter(snackbarHostState, scope) }
    WatchDetailsEventEffects(
        events = vm.events,
        snackbars = snackbars,
        onRemovalConfirmation = { showRemoveDialog = true },
        onUpgrade = vm::goUpgrade,
    )
    val copyToClipboard = rememberCopyToClipboard(snackbars)
    ModalBottomSheet(onDismissRequest = { vm.navUp() }, sheetState = sheetState, dragHandle = null) {
        val progress = rememberModalSheetProgress(sheetState)
        BoxWithConstraints(modifier = progress.modifier) {
            WatchDetailsContent(
                state = currentState,
                progress = progress,
                maxPhotoHeight = if (maxHeight.isFinite) with(LocalDensity.current) { (maxHeight * 0.45f).roundToPx() } else 0,
                onPhotoClick = { meta ->
                    if (sheetState.currentValue == SheetValue.Expanded) vm.openThumbnail(meta) else scope.launch { sheetState.expand() }
                },
                onNoteChanged = vm::updateNote,
                onNotificationsChanged = { enabled ->
                    if (enabled && Build.VERSION.SDK_INT >= 33) {
                        log(TAG) { "Requesting notification permission" }
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    vm.enableNotifications(enabled)
                },
                onShowOnMap = vm::showOnMap,
                onShowInSearch = vm::showInSearch,
                onRemove = { vm.removeAlert() },
                onThumbnailClick = vm::openThumbnail,
                onAircraftClick = vm::showAircraft,
                onAirportClick = vm::showAirport,
                onLocationSaved = vm::updateLocation,
                onExpand = { sheetState.expand() },
                onHourSlotClick = vm::selectHourSlot,
                onHourReplayClick = vm::replayHourSlot,
                onPreviousHour = vm::showPreviousHour,
                onNextHour = vm::showNextHour,
                onCloseHour = vm::clearHourSelection,
                onRetryHour = vm::retryHourAircraft,
                onHourAircraftClick = vm::showHourAircraft,
                onReplayAllHour = vm::replayAll,
                onReplayPickedHours = vm::replayPickedHours,
                onCopy = copyToClipboard,
            )
            SheetActionsAnchor(sheetState = sheetState, label = watchTitle(currentState), onDismiss = { vm.navUp() })
            SnackbarHost(
                snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .keepInVisibleWindow(WindowInsets.safeDrawing),
            )
        }
    }

    if (showRemoveDialog) {
        AlertDialog(
            onDismissRequest = { showRemoveDialog = false },
            title = { Text(stringResource(R.string.watch_list_remove_confirmation_title)) },
            text = { Text(stringResource(R.string.watch_list_remove_confirmation_message)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.removeAlert(confirmed = true)
                    showRemoveDialog = false
                }) {
                    Text(stringResource(R.string.common_remove_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveDialog = false }) {
                    Text(stringResource(R.string.common_cancel_action))
                }
            },
        )
    }
}

/** The only collector of [events], a second one would take some of them away from it. */
@Composable
internal fun WatchDetailsEventEffects(
    events: Flow<WatchDetailsEvents>,
    snackbars: SnackbarPresenter,
    onRemovalConfirmation: () -> Unit,
    onUpgrade: () -> Unit,
) {
    val context = LocalContext.current
    val currentSnackbars by rememberUpdatedState(snackbars)
    val currentOnRemovalConfirmation by rememberUpdatedState(onRemovalConfirmation)
    val currentOnUpgrade by rememberUpdatedState(onUpgrade)
    LaunchedEffect(events) {
        events.collect { event ->
            when (event) {
                is WatchDetailsEvents.RemovalConfirmation -> currentOnRemovalConfirmation()
                is WatchDetailsEvents.HistoryUpsell -> currentSnackbars.showAction {
                    if (showHistoryNoAccess(context)) currentOnUpgrade()
                }
            }
        }
    }
}

private val SectionPadding = Modifier.padding(horizontal = 16.dp)

@Composable
internal fun WatchDetailsContent(
    state: WatchDetailsViewModel.State,
    progress: () -> Float,
    maxPhotoHeight: Int,
    onPhotoClick: (PlanespottersMeta) -> Unit,
    onNoteChanged: (String) -> Unit,
    onNotificationsChanged: (Boolean) -> Unit,
    onShowOnMap: () -> Unit,
    onShowInSearch: () -> Unit,
    onRemove: () -> Unit,
    onThumbnailClick: (PlanespottersMeta) -> Unit,
    onAircraftClick: (Aircraft) -> Unit,
    onLocationSaved: (radiusInMeters: Float, band: AltitudeBand, label: String, onDone: (saved: Boolean) -> Unit) -> Unit,
    onExpand: suspend () -> Unit,
    modifier: Modifier = Modifier,
    onAirportClick: ((Airport) -> Unit)? = null,
    onHourSlotClick: (WatchActivityGrid.Slot) -> Unit = {},
    onHourReplayClick: (WatchActivityGrid.Slot) -> Unit = {},
    onPreviousHour: () -> Unit = {},
    onNextHour: () -> Unit = {},
    onCloseHour: () -> Unit = {},
    onRetryHour: () -> Unit = {},
    onHourAircraftClick: (HourAircraft) -> Unit = {},
    onReplayAllHour: () -> Unit = {},
    onReplayPickedHours: () -> Unit = {},
    onCopy: (String) -> Unit = {},
) {
    val now = state.now
    val status = state.status

    var editingArea by rememberSaveable(status.id) { mutableStateOf(false) }
    var editRequest by remember { mutableStateOf<EditRequest?>(null) }
    val noteFocus = remember { FocusRequester() }
    val noteInView = remember { BringIntoViewRequester() }
    val areaInView = remember { BringIntoViewRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // The menu's edit entries open the sheet fully, then bring the editor into reach
    LaunchedEffect(editRequest) {
        val request = editRequest ?: return@LaunchedEffect
        onExpand()
        // The header grows with the sheet's position, give the expanded layout a frame before measuring the editor
        withFrameNanos { }
        when (request.target) {
            EditTarget.NOTE -> {
                // A note still focused from before gains nothing from the focus request alone
                noteFocus.requestFocus()
                noteInView.bringIntoView()
                keyboard?.show()
            }

            EditTarget.AREA -> areaInView.bringIntoView()
        }
    }

    // Full height keeps the expanded sheet at the top, which progress is measured against
    Column(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(rememberSheetOpeningDrag(progress))
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        Glance(
            state = state,
            progress = progress,
            maxPhotoHeight = maxPhotoHeight,
            onPhotoClick = onPhotoClick,
            menu = {
                MoreMenu(
                    showEditArea = status is LocationWatch.Status,
                    onEditNote = { editRequest = EditRequest(EditTarget.NOTE) },
                    onEditArea = {
                        editingArea = true
                        editRequest = EditRequest(EditTarget.AREA)
                    },
                    onRemove = onRemove,
                )
            },
        )
        CheckHealth(state, modifier = SectionPadding.padding(bottom = 8.dp))
        Actions(
            status = status,
            onShowOnMap = onShowOnMap,
            onShowInSearch = onShowInSearch,
            onNotificationsChanged = onNotificationsChanged,
            modifier = SectionPadding,
        )

        when (status) {
            // Only alongside the Live chip, older data would contradict its time
            is AircraftWatch.Status, is FlightWatch.Status -> state.aircraft
                ?.takeIf { state.liveCount > 0 && it.isLiveAt(now) }
                ?.let { aircraft ->
                    FlightData(aircraft, state, onAirportClick, modifier = SectionPadding.padding(top = 16.dp))
                }

            is SquawkWatch.Status, is LocationWatch.Status -> state.matches?.let { matches ->
                MatchesSection(
                    matches = matches,
                    now = now,
                    onAircraftClick = onAircraftClick,
                    onThumbnailClick = onThumbnailClick,
                    modifier = SectionPadding.padding(top = 16.dp),
                )
            }

            is FilterWatch.Status -> Unit
        }

        HistorySection(
            state = state,
            hours = HourCallbacks(
                onSlotClick = onHourSlotClick,
                onReplayClick = onHourReplayClick,
                onPrevious = onPreviousHour,
                onNext = onNextHour,
                onClose = onCloseHour,
                onRetry = onRetryHour,
                onAircraftClick = onHourAircraftClick,
                onReplayAll = onReplayAllHour,
                onReplayHours = onReplayPickedHours,
            ),
            modifier = SectionPadding.padding(top = 16.dp),
        )

        Spacer(Modifier.height(16.dp))

        if (status is LocationWatch.Status) {
            LocationArea(
                status = status,
                maxRadiusKm = state.maxRadiusKm,
                editing = editingArea,
                onEditingChange = { editingArea = it },
                onSave = onLocationSaved,
                onCopy = onCopy,
                modifier = SectionPadding
                    .padding(bottom = 12.dp)
                    .bringIntoViewRequester(areaInView),
            )
        }

        var noteText by rememberSaveable(status.id) { mutableStateOf(status.note) }
        OutlinedTextField(
            value = noteText,
            onValueChange = {
                noteText = it
                onNoteChanged(it)
            },
            label = { Text(stringResource(R.string.watchlist_note_label)) },
            modifier = SectionPadding
                .fillMaxWidth()
                .focusRequester(noteFocus)
                .bringIntoViewRequester(noteInView),
            minLines = 2,
            maxLines = 4,
        )
    }
}

private enum class EditTarget { NOTE, AREA }

/** A class, not a data class: every tap is a new request, so a cancelled one never blocks the next. */
private class EditRequest(val target: EditTarget)

/** Photo, map or type tile at the sheet's top start, then title and status, then what else identifies the watch. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Glance(
    state: WatchDetailsViewModel.State,
    progress: () -> Float,
    maxPhotoHeight: Int,
    onPhotoClick: (PlanespottersMeta) -> Unit,
    menu: @Composable () -> Unit,
) {
    val status = state.status
    val aircraft = state.aircraft
    val photo = when (status) {
        is AircraftWatch.Status -> AircraftThumbnailQuery(hex = status.hex, registration = state.registration, large = true)
        else -> aircraft?.let { AircraftThumbnailQuery(hex = it.hex, registration = it.registration, large = true) }
    }
    val location = status as? LocationWatch.Status
    val hasPicture = photo != null || location != null
    val titleStyle = MaterialTheme.typography.titleLarge
    val currentProgress by rememberUpdatedState(progress)
    val fullyExpanded by remember { derivedStateOf { currentProgress() >= 1f } }
    BoxWithConstraints {
        val density = LocalDensity.current
        // Rendered once at the size it grows to, so dragging the sheet never asks for a new map
        val mapSpec = location?.let {
            LocationThumbnailSpec.header(density.grownMediaWidthDp(constraints.maxWidth, maxPhotoHeight))
        }
        SheetGlanceLayout(
            progress = progress,
            arrangement = SheetGlanceArrangement.STACKED,
            // A type tile has nothing to show bigger
            growMedia = hasPicture,
            maxMediaHeight = maxPhotoHeight,
            mediaWidth = if (hasPicture) SheetGlanceDefaults.PhotoWidth else 88.dp,
            mediaAspect = if (hasPicture) SheetGlanceDefaults.PHOTO_ASPECT else 1f,
            actionCenter = with(LocalDensity.current) { titleStyle.lineHeight.toDp() } / 2,
            media = {
                when {
                    location != null && mapSpec != null -> LocationMapThumbnail(
                        watch = location.watch,
                        spec = mapSpec,
                        modifier = Modifier.fillMaxSize(),
                    )

                    // A callsign can move to another aircraft, its photo must not linger
                    photo != null -> key(photo.hex) {
                        PlanespottersThumbnail(
                            query = photo,
                            shape = RectangleShape,
                            aspectRatio = null,
                            onImageClick = onPhotoClick,
                            creditSpread = { sheetGlanceMediaStage(progress()) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    else -> WatchTypeTile(icon = status.type?.icon ?: Icons.TwoTone.Visibility, modifier = Modifier.fillMaxSize())
                }
            },
            identity = {
                // A long title or a large font pushes the status onto its own line
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = watchTitle(state),
                        style = titleStyle,
                        maxLines = if (fullyExpanded) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    StatusChip(state)
                }
            },
            secondary = {
                val registration = state.registration
                val lines = when (status) {
                    is AircraftWatch.Status -> listOf(
                        aircraft?.description ?: aircraft?.airframe,
                        listOfNotNull(
                            "#${status.hex.uppercase()}".takeIf { registration != null },
                            aircraft?.callsign?.takeIf { it.isNotBlank() },
                        ).joinToString(" · "),
                        aircraft?.operator,
                    )

                    is FlightWatch.Status -> listOf(
                        aircraft?.description ?: aircraft?.airframe,
                        listOfNotNull(aircraft?.registration, aircraft?.hex?.let { "#${it.uppercase()}" })
                            .joinToString(" · "),
                        aircraft?.operator,
                    )

                    is SquawkWatch.Status -> listOf(
                        stringResource(R.string.watch_list_item_squawk_subtitle),
                        SquawkEmergency.fromSquawk(status.squawk)?.let { stringResource(it.meaningRes) },
                    )

                    is LocationWatch.Status -> listOf(
                        listOfNotNull(
                            stringResource(R.string.watch_list_item_location_radius_x, radiusText(status.radiusInMeters)),
                            altitudeBandText(status.watch.minAltitudeFt, status.watch.maxAltitudeFt),
                        ).joinToString(" · "),
                    )

                    is FilterWatch.Status -> emptyList()
                }.filterNot { it.isNullOrBlank() }

                // Without aircraft data the type of watch is the only thing left to say
                val shown = if (status is FilterWatch.Status) lines else lines.ifEmpty {
                    listOf(
                        stringResource(
                            if (status is FlightWatch.Status) R.string.watch_list_item_flight_subtitle
                            else R.string.watch_list_item_aircraft_subtitle
                        )
                    )
                }
                shown.forEachIndexed { index, line ->
                    Text(
                        text = line!!,
                        style = if (index == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                        color = if (index == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            action = menu,
        )
    }
}

@Composable
private fun watchTitle(state: WatchDetailsViewModel.State): String = when (val status = state.status) {
    is AircraftWatch.Status -> state.registration ?: "#${status.hex.uppercase()}"
    is FlightWatch.Status -> status.callsign.uppercase()
    is SquawkWatch.Status -> stringResource(R.string.watch_list_item_squawk_title, status.squawk.uppercase())
    is LocationWatch.Status -> status.label
    is FilterWatch.Status -> status.watch.title
}

private fun relative(at: Instant, now: Instant): String = DateUtils.getRelativeTimeSpanString(
    at.toEpochMilli(),
    now.toEpochMilli().coerceAtLeast(at.toEpochMilli()),
    DateUtils.MINUTE_IN_MILLIS,
).toString()

@Composable
private fun StatusChip(state: WatchDetailsViewModel.State) {
    val live = state.live
    val count = live?.count
    StatusPill(
        text = when {
            count != null && state.status.watch.capabilities(null).counts ->
                pluralStringResource(R.plurals.watch_list_status_x_active, count, count)

            live != null -> stringResource(R.string.watch_list_status_active)
            else -> state.lastSeenAt?.let { relative(it, state.now) }
                ?: stringResource(R.string.watch_list_status_not_seen_yet)
        },
        highlighted = live != null,
    )
}

/** Whether the server is monitoring the watch, apart from what it saw. */
@Composable
private fun CheckHealth(state: WatchDetailsViewModel.State, modifier: Modifier = Modifier) {
    val label = state.serverLabel ?: return
    Text(
        text = stringResource(label.textRes),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.tertiary,
        modifier = modifier,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(
    status: Watch.Status,
    onShowOnMap: () -> Unit,
    onShowInSearch: () -> Unit,
    onNotificationsChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Short labels keep all three on one row of a narrow phone, large fonts still wrap
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        // Neither the map nor the search can show a filter watch yet
        if (status !is FilterWatch.Status) {
            SheetAction(Icons.TwoTone.Map, stringResource(R.string.map_page_label), onShowOnMap)
            if (status !is LocationWatch.Status) {
                SheetAction(Icons.TwoTone.Search, stringResource(R.string.search_page_label), onShowInSearch)
            }
        }
        NotifyToggle(
            enabled = status.watch.isNotificationEnabled,
            onChange = onNotificationsChanged,
        )
    }
}

@Composable
private fun NotifyToggle(enabled: Boolean, onChange: (Boolean) -> Unit) {
    val label = stringResource(if (enabled) R.string.watch_details_notify_on else R.string.watch_details_notify_off)
    val semantics = Modifier.semantics {
        role = Role.Switch
        toggleableState = ToggleableState(enabled)
    }
    val content: @Composable RowScope.() -> Unit = {
        Icon(
            imageVector = if (enabled) Icons.TwoTone.NotificationsActive else Icons.TwoTone.NotificationsOff,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Text(text = label, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
    }
    // One button restyled in place, swapping composables would drop focus on every toggle
    Button(
        onClick = { onChange(!enabled) },
        colors = if (enabled) ButtonDefaults.buttonColors() else ButtonDefaults.outlinedButtonColors(),
        elevation = if (enabled) ButtonDefaults.buttonElevation() else null,
        border = if (enabled) null else ButtonDefaults.outlinedButtonBorder(enabled = true),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        modifier = semantics,
        content = content,
    )
}

@Composable
private fun MoreMenu(
    showEditArea: Boolean,
    onEditNote: () -> Unit,
    onEditArea: () -> Unit,
    onRemove: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.TwoTone.MoreVert, contentDescription = stringResource(R.string.watch_details_more_action))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.watch_details_edit_note_action)) },
                leadingIcon = { Icon(Icons.TwoTone.EditNote, contentDescription = null) },
                onClick = {
                    open = false
                    onEditNote()
                },
            )
            if (showEditArea) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.watch_details_location_edit_action)) },
                    leadingIcon = { Icon(Icons.TwoTone.EditLocation, contentDescription = null) },
                    onClick = {
                        open = false
                        onEditArea()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.watch_list_remove_action), color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.TwoTone.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                onClick = {
                    open = false
                    onRemove()
                },
            )
        }
    }
}

/** How the live aircraft of a single-aircraft watch flies and where to. */
@Composable
private fun FlightData(
    aircraft: Aircraft,
    state: WatchDetailsViewModel.State,
    onAirportClick: ((Airport) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SquawkEmergency.fromSquawk(aircraft.squawk)?.let { emergency ->
            Text(
                text = stringResource(R.string.watch_details_squawk_meaning_x, aircraft.squawk!!, stringResource(emergency.meaningRes)),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        val route = state.route
        if (route != null && (route.origin != null || route.destination != null)) {
            GlanceRoute(route, state.routeProgress, onAirportClick = onAirportClick)
        }

        Row(modifier = Modifier.fillMaxWidth()) {
            GlanceMetric(
                value = altitudeText(aircraft.altitudeFt, aircraft.onGround),
                label = stringResource(R.string.common_altitude_label),
                modifier = Modifier.weight(1f),
            )
            val groundSpeed = aircraft.groundSpeed
            GlanceMetric(
                value = speedText(groundSpeed ?: aircraft.indicatedAirSpeed),
                label = stringResource(
                    if (groundSpeed == null && aircraft.indicatedAirSpeed != null) R.string.map_aircraft_details_ias_label
                    else R.string.common_speed_label
                ),
                modifier = Modifier.weight(1f),
            )
            GlanceMetric(
                value = aircraft.squawk,
                label = stringResource(R.string.common_squawk_label),
                modifier = Modifier.weight(1f),
            )
            val track = aircraft.groundTrack?.toDouble()
            val direction = track ?: aircraft.trackheading
            GlanceMetric(
                value = direction?.let { LocalUnitFormatter.current.degrees(it).text() },
                label = stringResource(
                    if (track == null && aircraft.trackheading != null) R.string.map_aircraft_details_heading_label
                    else R.string.map_aircraft_details_track_label
                ),
                modifier = Modifier.weight(1f),
            ) {
                val degrees = direction ?: return@GlanceMetric
                Icon(
                    Icons.TwoTone.Navigation,
                    contentDescription = null,
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(degrees.toFloat()),
                )
            }
        }

        val footer = listOfNotNull(
            distanceText(state.distanceInMeter)?.let { stringResource(R.string.general_xdistance_away_label, it) },
            stringResource(aircraft.sourceType.labelRes),
        )
        Caption(footer.joinToString(" · "))
    }
}

private const val MATCH_ROWS = 5

@Composable
private fun MatchesSection(
    matches: WatchDetailsViewModel.Matches,
    now: Instant,
    onAircraftClick: (Aircraft) -> Unit,
    onThumbnailClick: (PlanespottersMeta) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        SectionTitle(stringResource(R.string.watch_details_matches_title))
        val plainSource = !matches.checking && !matches.checkLimitReached && !matches.checkFailed
        val caption = when {
            matches.checking -> stringResource(R.string.watch_details_matches_checking)
            matches.checkLimitReached -> stringResource(R.string.watch_details_matches_check_limit_reached)
            matches.checkFailed -> stringResource(R.string.watch_details_matches_check_failed)
            else -> matches.checkAt
                ?.let { stringResource(R.string.watch_details_matches_from_check_x, relative(it, now)) }
                ?: stringResource(R.string.watch_details_matches_from_cache)
        }

        // The check can have counted aircraft whose details are no longer cached
        val total = maxOf(matches.total ?: 0, matches.aircraft.size)
        if (matches.aircraft.isEmpty()) {
            if (matches.checking) {
                Caption(caption)
                return@Column
            }
            // The empty text already names the source
            if (!(plainSource && total == 0)) Caption(caption)
            Text(
                text = when {
                    total > 0 -> pluralStringResource(R.plurals.watch_details_matches_no_details_x, total, total)
                    matches.checkAt != null && plainSource -> stringResource(
                        R.string.watch_details_matches_none_at_check_x,
                        relative(matches.checkAt, now),
                    )

                    matches.checkAt != null -> stringResource(R.string.watch_details_matches_none)
                    else -> stringResource(R.string.watch_details_matches_none_recent)
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp),
            )
            return@Column
        }

        Caption(
            if (matches.sortedByDistance) {
                stringResource(
                    R.string.watch_details_matches_caption_x_y,
                    caption,
                    stringResource(
                        if (matches.fromWatchCenter) R.string.watch_details_matches_sorted_center_inline
                        else R.string.watch_details_matches_sorted_you_inline
                    ),
                )
            } else {
                caption
            }
        )
        Spacer(Modifier.height(8.dp))
        val shown = matches.aircraft.take(MATCH_ROWS)
        shown.forEach { match ->
            MatchRow(match, onAircraftClick, onThumbnailClick)
        }
        if (shown.size < matches.aircraft.size) {
            Caption(
                stringResource(R.string.watch_details_matches_shown_x, shown.size, matches.aircraft.size),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (matches.aircraft.size < total) {
            Caption(
                pluralStringResource(R.plurals.watch_details_matches_partial_x, total, matches.aircraft.size, total),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun MatchRow(
    match: WatchDetailsViewModel.Match,
    onAircraftClick: (Aircraft) -> Unit,
    onThumbnailClick: (PlanespottersMeta) -> Unit,
) {
    val aircraft = match.aircraft
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onAircraftClick(aircraft) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlanespottersThumbnail(
            query = AircraftThumbnailQuery(hex = aircraft.hex, registration = aircraft.registration),
            onImageClick = onThumbnailClick,
            modifier = Modifier.width(72.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = aircraft.callsign?.takeIf { it.isNotBlank() }
                    ?: aircraft.registration
                    ?: "#${aircraft.hex.uppercase()}",
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    aircraft.registration.takeIf { aircraft.callsign?.isNotBlank() == true },
                    aircraft.description ?: aircraft.airframe,
                ).joinToString(" · ").ifEmpty { "#${aircraft.hex.uppercase()}" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        distanceText(match.distanceInMeter)?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

private class HourCallbacks(
    val onSlotClick: (WatchActivityGrid.Slot) -> Unit,
    val onReplayClick: (WatchActivityGrid.Slot) -> Unit,
    val onPrevious: () -> Unit,
    val onNext: () -> Unit,
    val onClose: () -> Unit,
    val onRetry: () -> Unit,
    val onAircraftClick: (HourAircraft) -> Unit,
    val onReplayAll: () -> Unit,
    val onReplayHours: () -> Unit,
)

private fun isSeen(slot: WatchActivityGrid.Slot): Boolean = slot.state == WatchActivityGrid.State.ACTIVE

@Composable
private fun HistorySection(state: WatchDetailsViewModel.State, hours: HourCallbacks, modifier: Modifier = Modifier) {
    val counting = state.status.watch.capabilities(null).counts
    val selection = state.hourSelection
    // Where hours are listed, a tap picks one and its card opens the replay
    val replay = state.hourReplay && selection?.listsAircraft != true
    val activity = state.activityState
    val fill = state.historyFill
    Column(modifier = modifier) {
        SectionTitle(stringResource(R.string.watch_details_activity_title))
        if (selection != null && selection.selected.isEmpty()) {
            Caption(
                stringResource(
                    if (selection.listsAircraft) R.string.watch_details_hour_hint else R.string.watch_details_hour_replay_hint
                )
            )
        }
        if (replay && activity is ChartState.Ready && activity.data.days.any { day -> day.slots.any(::isSeen) }) {
            Caption(stringResource(R.string.watch_details_hour_replay_hint))
        }

        when (activity) {
            is ChartState.Ready -> {
                if (fill != null || !activity.data.hasData) {
                    Text(
                        text = stringResource(
                            when (fill) {
                                HistoryFill.LOADING -> R.string.watch_details_activity_loading
                                HistoryFill.RECALCULATING -> R.string.watch_details_activity_recalculating
                                null -> R.string.watch_details_activity_empty
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                ActivityGrid(
                    grid = activity.data,
                    shadeByCount = counting,
                    activeColor = MaterialTheme.colorScheme.primary,
                    inactiveColor = MaterialTheme.colorScheme.outline,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    selectedSlot = if (replay) null else selection?.selectedSlot,
                    isSelectable = if (replay) ::isSeen else { slot -> selection?.isSelectable(slot) == true },
                    onSlotClick = when {
                        replay -> hours.onReplayClick
                        selection != null -> hours.onSlotClick
                        else -> null
                    },
                    selectLabel = stringResource(
                        if (replay) R.string.watch_details_hour_replay_action else R.string.watch_details_hour_select_action
                    ),
                    pulseUnknown = fill != null,
                )
            }

            else -> ChartLoading()
        }

        val grid = if (activity is ChartState.Ready) activity.data else null
        if (grid != null) {
            ActivityGridLegend(
                grid = grid,
                shadeByCount = counting,
                activeColor = MaterialTheme.colorScheme.primary,
                inactiveColor = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        if (selection != null && selection.selected.isNotEmpty()) {
            HourAircraftSection(
                selection = selection,
                grid = grid,
                onPreviousHour = hours.onPrevious,
                onNextHour = hours.onNext,
                onClose = hours.onClose,
                onRetry = hours.onRetry,
                onAircraftClick = hours.onAircraftClick,
                onReplayAll = hours.onReplayAll,
                onReplayHours = hours.onReplayHours,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
        }

        state.countState?.let { countState ->
            Spacer(Modifier.height(16.dp))
            when (countState) {
                is ChartState.Ready -> WatchCountChart(
                    counts = countState.data.counts,
                    now = state.now,
                    zone = ZoneId.systemDefault(),
                    modifier = Modifier.fillMaxWidth(),
                )

                is ChartState.NoData -> {
                    SectionTitle(stringResource(R.string.watch_details_counts_title))
                    if (fill != null) {
                        ChartLoading()
                    } else {
                        Text(
                            text = stringResource(R.string.watch_chart_no_data),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                is ChartState.Loading -> ChartLoading()
            }
        }
    }
}

@Composable
private fun ColumnScope.ChartLoading() {
    CircularProgressIndicator(
        modifier = Modifier
            .padding(16.dp)
            .size(24.dp)
            .align(Alignment.CenterHorizontally),
        strokeWidth = 2.dp,
    )
}

/** Edited as a whole and saved once, a new radius or altitude band starts the watch's history over. */
@Composable
private fun LocationArea(
    status: LocationWatch.Status,
    maxRadiusKm: Int,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    onSave: (radiusInMeters: Float, band: AltitudeBand, label: String, onDone: (saved: Boolean) -> Unit) -> Unit,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        if (!editing) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    SectionTitle(stringResource(R.string.watch_details_area_title))
                }
                FilledTonalButton(
                    onClick = { onEditingChange(true) },
                    contentPadding = PaddingValues(start = 12.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                ) {
                    Icon(Icons.TwoTone.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.watch_details_area_edit_action),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (editing) {
                LocationAreaEditor(
                    status = status,
                    maxRadiusKm = maxRadiusKm,
                    onEditingChange = onEditingChange,
                    onSave = onSave,
                )
            } else {
                LocationAreaSummary(status = status, onCopy = onCopy)
            }
        }
    }
}

@Composable
private fun LocationAreaSummary(status: LocationWatch.Status, onCopy: (String) -> Unit) {
    val coordinates = LocationWatch.formatCoordinates(status.watch.latitude, status.watch.longitude, decimals = 4)
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Icon(Icons.TwoTone.Place, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            AreaValue(
                label = stringResource(R.string.watch_details_area_center_label),
                value = coordinates,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 16.dp),
            )
            IconButton(onClick = { onCopy(coordinates) }) {
                Icon(Icons.TwoTone.ContentCopy, contentDescription = stringResource(R.string.common_copy_action))
            }
        }
        HorizontalDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            AreaCell(
                icon = Icons.TwoTone.TripOrigin,
                label = stringResource(R.string.watch_location_radius_label),
                value = radiusText(status.radiusInMeters),
                modifier = Modifier.weight(1f),
            )
            VerticalDivider()
            AreaCell(
                icon = Icons.TwoTone.Height,
                label = stringResource(R.string.common_altitude_label),
                value = altitudeBandValueText(status.watch.minAltitudeFt, status.watch.maxAltitudeFt)
                    ?: stringResource(R.string.watch_location_altitude_any),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun AreaCell(icon: ImageVector, label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        AreaValue(
            label = label,
            value = value,
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
        )
    }
}

@Composable
private fun AreaValue(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun LocationAreaEditor(
    status: LocationWatch.Status,
    maxRadiusKm: Int,
    onEditingChange: (Boolean) -> Unit,
    onSave: (radiusInMeters: Float, band: AltitudeBand, label: String, onDone: (saved: Boolean) -> Unit) -> Unit,
) {
    Column(modifier = Modifier.padding(16.dp)) {
        var label by rememberSaveable(status.id) { mutableStateOf(status.label) }
        val distanceUnit = LocalUnitFormatter.current.distanceUnit
        val stops = remember(maxRadiusKm, distanceUnit) { RadiusStops.forLimit(maxRadiusKm, distanceUnit) }
        // Null until the slider moves: the stored radius stays exact, even beyond today's limit, so saving only a new label keeps it
        var picked by rememberSaveable(status.id) { mutableStateOf<Float?>(null) }
        // Until the save is done, so a rejected radius keeps the edits and a late success can't close newer ones
        var saving by remember { mutableStateOf(false) }
        // The limit can arrive or drop while editing, a moved radius never goes beyond it
        val pickedNow = picked?.let { RadiusStops.clamp(it, stops) }
        val radiusInMeters = pickedNow ?: status.radiusInMeters
        val radiusChanged = pickedNow != null && pickedNow != status.radiusInMeters
        val bandUnit = altitudeBandUnit()
        val storedBand = AltitudeBand(status.watch.minAltitudeFt, status.watch.maxAltitudeFt)
        // Starts over when the stored band changes, an untouched bound must not save an outdated one
        var bandInput by rememberSaveable(status.id, bandUnit, storedBand, stateSaver = AltitudeBandInputSaver) {
            mutableStateOf(AltitudeBandInput.of(storedBand, bandUnit))
        }
        val band = bandInput.band

        Text(
            text = stringResource(R.string.watch_details_location_edit_action),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        OutlinedTextField(
            value = label,
            onValueChange = { label = it },
            label = { Text(stringResource(R.string.watch_list_add_location_label_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        LocationRadiusPicker(
            stops = stops,
            radiusInMeters = radiusInMeters,
            onRadiusChange = { picked = it },
            modifier = Modifier.padding(top = 12.dp),
        )
        LocationAltitudeBandFields(
            input = bandInput,
            onInputChange = { bandInput = it },
            modifier = Modifier.padding(top = 12.dp),
        )
        if (radiusChanged || bandInput.isChanged) {
            ResetWarning(modifier = Modifier.padding(top = 12.dp))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(enabled = !saving, onClick = { onEditingChange(false) }) {
                Text(stringResource(R.string.common_cancel_action))
            }
            Button(
                enabled = !saving && label.isNotBlank() && band != null &&
                        (!radiusChanged || RadiusStops.allows(radiusInMeters, maxRadiusKm)),
                onClick = {
                    val chosenBand = band ?: return@Button
                    saving = true
                    onSave(radiusInMeters, chosenBand, label) { saved ->
                        saving = false
                        if (saved) onEditingChange(false)
                    }
                },
            ) {
                Text(stringResource(R.string.common_save_action))
            }
        }
    }
}

@Composable
private fun ResetWarning(modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Icon(Icons.TwoTone.History, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(
                text = stringResource(R.string.watch_location_edit_recalc_warning),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text = text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}
