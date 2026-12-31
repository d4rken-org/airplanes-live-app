package eu.darken.apl.watch.ui

import android.Manifest
import android.content.Context
import android.os.Build
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Check
import androidx.compose.material.icons.twotone.CheckCircle
import androidx.compose.material.icons.twotone.Add
import androidx.compose.material.icons.twotone.AirplanemodeInactive
import androidx.compose.material.icons.twotone.Close
import androidx.compose.material.icons.twotone.Delete
import androidx.compose.material.icons.twotone.NotificationsActive
import androidx.compose.material.icons.twotone.SelectAll
import androidx.compose.material.icons.twotone.SortByAlpha
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import eu.darken.apl.common.compose.SquawkText
import eu.darken.apl.common.units.distanceText
import eu.darken.apl.main.core.aircraft.isLiveAt
import eu.darken.apl.R
import eu.darken.apl.common.compose.LoadingBox
import eu.darken.apl.common.compose.Preview2
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.compose.StatusPill
import eu.darken.apl.common.compose.StatusPillDefaults
import eu.darken.apl.common.compose.aplContentWindowInsets
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.common.error.ErrorEventHandler
import eu.darken.apl.common.navigation.NavigationEventHandler
import eu.darken.apl.common.planespotters.PlanespottersMeta
import eu.darken.apl.common.settings.UpgradeChip
import eu.darken.apl.common.planespotters.PlanespottersThumbnail
import eu.darken.apl.common.planespotters.coil.AircraftThumbnailQuery
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.currentLocation
import eu.darken.apl.main.core.aircraft.isEmergencySquawk
import eu.darken.apl.main.ui.update.UpdateRequiredCard
import eu.darken.apl.main.ui.update.UpdateRequiredNotice
import eu.darken.apl.main.ui.update.rememberUpdateRequiredNotice
import eu.darken.apl.watch.core.types.Watch
import eu.darken.apl.watch.core.WatchSortMode
import eu.darken.apl.watch.core.history.LastSighting
import eu.darken.apl.watch.core.history.WatchActivityTimeline
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.server.WatchServerStatus
import eu.darken.apl.watch.ui.create.watchLimitReachedText
import eu.darken.apl.watch.ui.chart.ActivityHeatStrip
import eu.darken.apl.watch.ui.preview.mockAircraftWatchStatus
import eu.darken.apl.watch.ui.preview.mockFlightWatchStatus
import eu.darken.apl.watch.ui.preview.mockLocationWatchStatus
import eu.darken.apl.watch.ui.preview.mockSquawkWatchStatus
import eu.darken.apl.watch.ui.thumbnail.LocationMapThumbnail
import eu.darken.apl.watch.ui.thumbnail.LocationThumbnailSpec
import eu.darken.apl.common.time.bestDateTimeFormatter
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

private val TAG = logTag("Watch", "List", "Screen")

@Composable
fun WatchListScreenHost(
    vm: WatchListViewModel = hiltViewModel(),
) {
    NavigationEventHandler(vm)
    ErrorEventHandler(vm)

    // The state carries a clock that ticks while collected, a stopped screen must not keep it going
    val state by vm.state.collectAsStateWithLifecycle(initialValue = null)
    val updateNotice = rememberUpdateRequiredNotice()

    LaunchedEffect(Unit) { vm.onScreenOpened() }

    // The repeating check follows the visible screen, not the composition, which survives a Home press
    val lifecycleOwner = LocalLifecycleOwner.current
    var isVisible by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> isVisible = true
                Lifecycle.Event.ON_STOP -> isVisible = false
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(isVisible) {
        if (isVisible) vm.pollWhileVisible()
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.events.collect { event ->
                when (event) {
                    WatchListEvents.RequestNotificationPermission -> if (Build.VERSION.SDK_INT >= 33) {
                        log(TAG) { "Requesting notification permission" }
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
        }
    }

    state?.let {
        WatchListScreen(
            state = it,
            onRefresh = vm::refresh,
            onAddWatch = vm::showAddWatchOptions,
            onWatchClick = { item -> vm.openWatchDetails(item.status.id) },
            onThumbnailClick = vm::openThumbnail,
            onAircraftTap = vm::showAircraftDetails,
            onShowAllTracked = vm::showAllTracked,
            onDeleteSelected = vm::deleteSelected,
            onSortModeSelected = vm::setSortMode,
            onUpgrade = vm::goUpgrade,
            updateNotice = updateNotice,
        )
    } ?: Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        LoadingBox()
    }
}

@Composable
fun WatchListScreen(
    state: WatchListViewModel.State,
    onRefresh: () -> Unit,
    onAddWatch: (WatchListViewModel.WatchType) -> Unit,
    onWatchClick: (WatchListViewModel.WatchItem) -> Unit,
    onThumbnailClick: (PlanespottersMeta) -> Unit,
    onAircraftTap: (Aircraft) -> Unit,
    onShowAllTracked: (status: Watch.Status) -> Unit,
    onDeleteSelected: (Set<String>) -> Unit,
    onSortModeSelected: (WatchSortMode) -> Unit,
    onUpgrade: () -> Unit = {},
    updateNotice: UpdateRequiredNotice? = null,
) {
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var selectedIds by rememberSaveable(stateSaver = SelectionSaver) { mutableStateOf(emptySet<String>()) }
    val isSelectionMode = selectedIds.isNotEmpty()
    val currentItemIds = remember(state.items) { state.items.map { it.status.id }.toSet() }
    val effectiveSelectedIds = selectedIds.intersect(currentItemIds)

    BackHandler(enabled = isSelectionMode) { selectedIds = emptySet() }

    Scaffold(
        contentWindowInsets = aplContentWindowInsets(hasBottomNav = true),
        topBar = {
            if (isSelectionMode) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { selectedIds = emptySet() }) {
                            Icon(Icons.TwoTone.Close, contentDescription = stringResource(R.string.common_cancel_action))
                        }
                    },
                    title = {
                        Text(
                            pluralStringResource(
                                R.plurals.watch_list_selected_x_items_msg,
                                effectiveSelectedIds.size,
                                effectiveSelectedIds.size,
                            )
                        )
                    },
                    actions = {
                        IconButton(onClick = { selectedIds = currentItemIds }) {
                            Icon(Icons.TwoTone.SelectAll, contentDescription = stringResource(R.string.common_list_select_all_action))
                        }
                        IconButton(onClick = { showDeleteDialog = true }) {
                            Icon(Icons.TwoTone.Delete, contentDescription = stringResource(R.string.watch_list_delete_selected_action))
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = {
                        Column {
                            Text(stringResource(R.string.watch_list_page_label))
                            Text(
                                text = pluralStringResource(R.plurals.watch_list_yours_x_active_msg, state.items.size, state.items.size),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = { showAddDialog = true }) {
                            Icon(Icons.TwoTone.Add, contentDescription = stringResource(R.string.common_add_action))
                        }
                        Box {
                            IconButton(onClick = { sortMenuExpanded = true }) {
                                Icon(Icons.TwoTone.SortByAlpha, contentDescription = stringResource(R.string.watch_list_sort_action))
                            }
                            DropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.watch_sort_mode_by_note)) },
                                    onClick = {
                                        onSortModeSelected(WatchSortMode.BY_NOTE)
                                        sortMenuExpanded = false
                                    },
                                    leadingIcon = if (state.currentSortMode == WatchSortMode.BY_NOTE) {
                                        { Icon(Icons.TwoTone.Check, contentDescription = null) }
                                    } else null,
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.watch_sort_mode_by_last_seen)) },
                                    onClick = {
                                        onSortModeSelected(WatchSortMode.BY_LAST_SEEN)
                                        sortMenuExpanded = false
                                    },
                                    leadingIcon = if (state.currentSortMode == WatchSortMode.BY_LAST_SEEN) {
                                        { Icon(Icons.TwoTone.Check, contentDescription = null) }
                                    } else null,
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.watch_sort_mode_by_most_seen)) },
                                    onClick = {
                                        onSortModeSelected(WatchSortMode.BY_MOST_SEEN)
                                        sortMenuExpanded = false
                                    },
                                    leadingIcon = if (state.currentSortMode == WatchSortMode.BY_MOST_SEEN) {
                                        { Icon(Icons.TwoTone.Check, contentDescription = null) }
                                    } else null,
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.watch_sort_mode_by_created)) },
                                    onClick = {
                                        onSortModeSelected(WatchSortMode.BY_CREATED)
                                        sortMenuExpanded = false
                                    },
                                    leadingIcon = if (state.currentSortMode == WatchSortMode.BY_CREATED) {
                                        { Icon(Icons.TwoTone.Check, contentDescription = null) }
                                    } else null,
                                )
                            }
                        }
                    },
                )
            }
        },
    ) { contentPadding ->
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
        ) {
            if (state.items.isEmpty() && !state.isRefreshing) {
                Column(modifier = Modifier.fillMaxSize()) {
                    updateNotice?.let {
                        UpdateRequiredCard(
                            notice = it,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    EmptyWatchContent(
                        onAddWatch = { showAddDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
            } else {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val gridColumns = (maxWidth / 350.dp).toInt().coerceIn(1, 3)
                    LazyVerticalStaggeredGrid(
                        columns = StaggeredGridCells.Fixed(gridColumns),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                    updateNotice?.let { notice ->
                        item(key = "update_required", span = StaggeredGridItemSpan.FullLine) {
                            UpdateRequiredCard(
                                notice = notice,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                            )
                        }
                    }
                    if (state.showServerUnavailable) {
                        item(key = "server_unavailable", span = StaggeredGridItemSpan.FullLine) {
                            WatchBannerCard(
                                title = stringResource(R.string.watch_server_unavailable_banner_title),
                                message = stringResource(R.string.watch_server_unavailable_banner_msg),
                            )
                        }
                    }
                    state.overLimitBanner?.let { banner ->
                        item(key = "over_limit", span = StaggeredGridItemSpan.FullLine) {
                            OverLimitBannerCard(banner)
                        }
                    }
                    items(
                        items = state.items,
                        key = { it.status.id },
                        span = { item ->
                            if (item is WatchListViewModel.WatchItem.Multi) {
                                StaggeredGridItemSpan.FullLine
                            } else {
                                StaggeredGridItemSpan.SingleLane
                            }
                        },
                    ) { item ->
                        val isSelected = item.status.id in effectiveSelectedIds
                        when (item) {
                            is WatchListViewModel.WatchItem.Single -> SingleWatchItem(
                                item = item,
                                now = state.now,
                                isSelectionMode = isSelectionMode,
                                isSelected = isSelected,
                                onClick = {
                                    if (isSelectionMode) {
                                        selectedIds = if (item.status.id in selectedIds) {
                                            selectedIds - item.status.id
                                        } else {
                                            selectedIds + item.status.id
                                        }
                                    } else {
                                        onWatchClick(item)
                                    }
                                },
                                onLongClick = {
                                    selectedIds = if (item.status.id in selectedIds) {
                                        selectedIds - item.status.id
                                    } else {
                                        selectedIds + item.status.id
                                    }
                                },
                                onThumbnailClick = if (isSelectionMode) null else onThumbnailClick,
                            )

                            is WatchListViewModel.WatchItem.Multi -> MultiWatchItem(
                                item = item,
                                now = state.now,
                                isSelectionMode = isSelectionMode,
                                isSelected = isSelected,
                                onClick = {
                                    if (isSelectionMode) {
                                        selectedIds = if (item.status.id in selectedIds) {
                                            selectedIds - item.status.id
                                        } else {
                                            selectedIds + item.status.id
                                        }
                                    } else {
                                        onWatchClick(item)
                                    }
                                },
                                onLongClick = {
                                    selectedIds = if (item.status.id in selectedIds) {
                                        selectedIds - item.status.id
                                    } else {
                                        selectedIds + item.status.id
                                    }
                                },
                                onThumbnailClick = if (isSelectionMode) null else onThumbnailClick,
                                onAircraftTap = if (isSelectionMode) null else onAircraftTap,
                                onShowMore = if (isSelectionMode) null else {{ onShowAllTracked(item.status) }},
                            )
                        }
                    }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text(stringResource(R.string.watch_list_add_title)) },
            text = {
                Column {
                    val limit = state.watchLimit
                    val reached = limit.reached
                    val max = limit.max
                    val limitText = when {
                        reached != null -> watchLimitReachedText(reached)
                        max == null -> null
                        else -> pluralStringResource(R.plurals.watch_limit_count_msg, max, limit.count, max)
                    }
                    limitText?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (reached == null) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    WatchListViewModel.WatchType.entries.forEach { type ->
                        AddWatchTypeItem(
                            icon = type.icon,
                            label = stringResource(
                                when (type) {
                                    WatchListViewModel.WatchType.FLIGHT ->
                                        R.string.watch_list_add_watch_type_label_flight

                                    WatchListViewModel.WatchType.AIRCRAFT ->
                                        R.string.watch_list_add_watch_type_label_aircraft

                                    WatchListViewModel.WatchType.SQUAWK ->
                                        R.string.watch_list_add_watch_type_label_squawk

                                    WatchListViewModel.WatchType.LOCATION ->
                                        R.string.watch_list_add_watch_type_label_location
                                }
                            ),
                            requiresUpgrade = type in state.gatedWatchTypes || state.watchLimit.reached?.isShown == true,
                            onClick = {
                                onAddWatch(type)
                                showAddDialog = false
                            },
                            onUpgrade = {
                                onUpgrade()
                                showAddDialog = false
                            },
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text(stringResource(R.string.common_cancel_action))
                }
            },
            confirmButton = {},
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.watch_list_remove_confirmation_title)) },
            text = {
                Text(
                    pluralStringResource(
                        R.plurals.watch_list_remove_selected_confirmation_message,
                        effectiveSelectedIds.size,
                        effectiveSelectedIds.size,
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteSelected(effectiveSelectedIds)
                    selectedIds = emptySet()
                    showDeleteDialog = false
                }) {
                    Text(stringResource(R.string.watch_list_remove_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.common_cancel_action))
                }
            },
        )
    }
}

@Composable
private fun AddWatchTypeItem(
    icon: ImageVector,
    label: String,
    requiresUpgrade: Boolean,
    onClick: () -> Unit,
    onUpgrade: () -> Unit,
) {
    TextButton(
        onClick = if (requiresUpgrade) onUpgrade else onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(text = label, modifier = Modifier.weight(1f))
        if (requiresUpgrade) UpgradeChip()
    }
}

@Composable
private fun OverLimitBannerCard(banner: OverLimitBanner) {
    WatchBannerCard(
        title = stringResource(R.string.watch_over_limit_banner_title),
        message = when (val count = banner.count) {
            null -> stringResource(banner.messageRes)
            else -> pluralStringResource(banner.messageRes, count, count)
        },
    )
}

@Composable
private fun WatchBannerCard(title: String, message: String) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun EmptyWatchContent(
    onAddWatch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.watch_list_list_addnew_msg),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(bottom = 16.dp),
        )
        FilledTonalButton(onClick = onAddWatch) {
            Text(stringResource(R.string.common_add_action))
        }
    }
}

@Composable
private fun WatchCard(
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    content: @Composable ColumnScope.(secondaryColor: Color) -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .semantics { if (isSelectionMode) selected = isSelected }
            .clip(CardDefaults.shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        colors = if (isSelected) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        } else {
            CardDefaults.cardColors()
        },
    ) {
        // The fixed grey is made for the plain card, on the selected tint it would all but vanish
        val secondaryColor = if (isSelected) {
            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
        content(secondaryColor)
    }
}

@Composable
private fun SingleWatchItem(
    item: WatchListViewModel.WatchItem.Single,
    now: Instant,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onThumbnailClick: ((PlanespottersMeta) -> Unit)?,
) {
    val status = item.status
    val aircraft = item.aircraft

    // A watched aircraft is known by its photo even while it is not flying
    val photoQuery = when {
        status is AircraftWatch.Status -> AircraftThumbnailQuery(hex = status.hex, registration = item.registration)
        aircraft != null -> AircraftThumbnailQuery(hex = aircraft.hex, registration = aircraft.registration)
        else -> null
    }

    WatchCard(
        isSelectionMode = isSelectionMode,
        isSelected = isSelected,
        onClick = onClick,
        onLongClick = onLongClick,
    ) { secondaryColor ->
        Box {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = if (photoQuery != null) WATCH_PHOTO_WIDTH + 12.dp else 12.dp,
                        end = 12.dp,
                        top = 8.dp,
                        bottom = 8.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                WatchHeader(
                    title = when (status) {
                        is AircraftWatch.Status -> item.registration ?: "#${status.hex.uppercase()}"
                        is FlightWatch.Status -> status.callsign.uppercase()
                        else -> "?"
                    },
                    item = item,
                    now = now,
                    isSelected = isSelected,
                    secondaryColor = secondaryColor,
                )

                status.type?.let { type ->
                    WatchTypeRow(
                        type = type,
                        details = when (status) {
                            // Without a registration the title already is the hex
                            is AircraftWatch.Status -> listOfNotNull(
                                "#${status.hex.uppercase()}".takeIf { item.registration != null },
                                aircraft?.callsign?.takeIf { it.isNotBlank() },
                            )

                            else -> listOfNotNull(aircraft?.registration, aircraft?.hex?.let { "#${it.uppercase()}" })
                        },
                        isSelected = isSelected,
                        secondaryColor = secondaryColor,
                    )
                }

                if (status.note.isNotBlank()) WatchNote(status.note)

                if (aircraft != null) {
                    aircraft.description?.let { DetailText(it, secondaryColor) }
                    val location = aircraft.currentLocation
                    val distance = if (item.ourLocation != null && location != null) {
                        distanceText(item.ourLocation.distanceTo(location))
                    } else null
                    SquawkAndDistance(aircraft, distance, secondaryColor)
                }
            }

            if (photoQuery != null) {
                // The card's corners clip the photo, it runs edge to edge
                PlanespottersThumbnail(
                    query = photoQuery,
                    modifier = Modifier.width(WATCH_PHOTO_WIDTH),
                    shape = RectangleShape,
                    aspectRatio = WATCH_PHOTO_ASPECT,
                    onImageClick = onThumbnailClick,
                    onImageLongClick = onLongClick,
                )
            }
        }

        ActivityFooter(item, secondaryColor)
    }
}

@Composable
private fun MultiWatchItem(
    item: WatchListViewModel.WatchItem.Multi,
    now: Instant,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onThumbnailClick: ((PlanespottersMeta) -> Unit)?,
    onAircraftTap: ((Aircraft) -> Unit)?,
    onShowMore: (() -> Unit)?,
) {
    val status = item.status

    WatchCard(
        isSelectionMode = isSelectionMode,
        isSelected = isSelected,
        onClick = onClick,
        onLongClick = onLongClick,
    ) { secondaryColor ->
        val hasFooter = item.activity?.hasData == true
        val trackedSorted = remember(status.tracked, now, item.ourLocation) {
            status.tracked.sortedWith(
                compareBy<Aircraft> { !it.isLiveAt(now) }.thenBy { ac ->
                    val location = ac.currentLocation
                    if (item.ourLocation != null && location != null) {
                        item.ourLocation.distanceTo(location)
                    } else {
                        Float.MAX_VALUE
                    }
                }
            )
        }
        val noneAtLastCheck = trackedSorted.isEmpty() &&
            status.isServerHeld && status.server?.presence == WatchServerStatus.Presence.ABSENT

        val identity: @Composable () -> Unit = {
            WatchHeader(
                // The squawk title names its type, the location title is the user's own label
                leadingIcon = status.type?.icon?.takeIf { status is SquawkWatch.Status },
                title = when (status) {
                    is SquawkWatch.Status -> stringResource(R.string.watch_list_item_squawk_title, status.squawk.uppercase())
                    is LocationWatch.Status -> status.label
                    is FilterWatch.Status -> status.watch.title
                    else -> "?"
                },
                item = item,
                now = now,
                isSelected = isSelected,
                secondaryColor = secondaryColor,
            )

            if (status is LocationWatch.Status) {
                WatchTypeRow(
                    type = WatchListViewModel.WatchType.LOCATION,
                    details = listOfNotNull(
                        stringResource(R.string.watch_list_item_location_radius_x, radiusText(status.radiusInMeters)),
                        altitudeBandText(status.watch.minAltitudeFt, status.watch.maxAltitudeFt),
                    ),
                    isSelected = isSelected,
                    secondaryColor = secondaryColor,
                )
            }

            // A filter watch without a name is titled by its note
            val noteIsTitle = status is FilterWatch.Status && status.watch.name.isNullOrBlank()
            if (status.note.isNotBlank() && !noteIsTitle) WatchNote(status.note)

            if (status is LocationWatch.Status && noneAtLastCheck) NoneAtLastCheckRow(secondaryColor)
        }

        val tracked: @Composable () -> Unit = {
            if (trackedSorted.isNotEmpty()) {
                val rowsShown = multiRowsShown(trackedSorted.size)
                Column(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    trackedSorted.take(rowsShown).forEach { ac ->
                        TrackedAircraftRow(
                            aircraft = ac,
                            secondaryColor = secondaryColor,
                            onClick = onAircraftTap?.let { tap -> { tap(ac) } },
                            onLongClick = onLongClick,
                            onThumbnailClick = onThumbnailClick,
                        )
                    }
                }
                if (rowsShown < trackedSorted.size && onShowMore != null) {
                    TextButton(onClick = onShowMore) {
                        Text(
                            text = when (status) {
                                is LocationWatch.Status -> stringResource(R.string.common_show_on_map_action)
                                else -> pluralStringResource(
                                    R.plurals.watch_list_show_all_x_action,
                                    status.tracked.size,
                                    status.tracked.size,
                                )
                            },
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            } else if (noneAtLastCheck && status !is LocationWatch.Status) {
                DetailText(stringResource(R.string.watch_list_item_none_at_last_check_msg), secondaryColor)
            }
        }

        if (status is LocationWatch.Status) {
            // The map runs along the title lines only, the aircraft below it get the full width
            Box {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = WATCH_PHOTO_WIDTH + 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    identity()
                }

                LocationMapThumbnail(
                    watch = status.watch,
                    spec = LocationThumbnailSpec.LIST,
                    iconSize = 24.dp,
                    modifier = Modifier
                        .width(WATCH_PHOTO_WIDTH)
                        .aspectRatio(WATCH_PHOTO_ASPECT),
                )
            }

            val summary = item.locationSummary
            if (trackedSorted.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 12.dp,
                            end = 12.dp,
                            top = 4.dp,
                            bottom = if (hasFooter || summary != null) 0.dp else 8.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    tracked()
                }
            }

            if (summary != null) {
                LocationSummaryRow(
                    summary = summary,
                    now = now,
                    secondaryColor = secondaryColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = if (hasFooter) 0.dp else 8.dp),
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = if (hasFooter) 0.dp else 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                identity()
                tracked()
            }
        }

        ActivityFooter(item, secondaryColor)
    }
}

@Composable
private fun WatchHeader(
    title: String,
    item: WatchListViewModel.WatchItem,
    now: Instant,
    isSelected: Boolean,
    secondaryColor: Color,
    leadingIcon: ImageVector? = null,
) {
    val statusKind = when {
        item.serverLabel != null -> WatchStatusKind.SERVER_TEXT
        item.status.liveNow(item.liveCount) != null -> WatchStatusKind.LIVE
        else -> WatchStatusKind.AGE
    }
    val hasBell = item.status.watch.isNotificationEnabled
    WatchHeaderLayout(
        title = {
            // The gap sits on the title's side, so a status pushed onto the next line starts flush
            Row(
                modifier = Modifier.padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leadingIcon != null) {
                    WatchTypeIcon(leadingIcon, isSelected, secondaryColor, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        status = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (hasBell) {
                    Icon(
                        imageVector = Icons.TwoTone.NotificationsActive,
                        contentDescription = stringResource(R.string.watch_details_enable_notifications_label),
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                WatchStatusLabel(item, statusKind, now)
            }
        },
        wrappedStatusInset = wrappedStatusInset(statusKind, hasBell, isSelected),
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * Title and status share a line while they fit, a long title or large font pushes the status below.
 * A status on its own line moves [wrappedStatusInset] towards the start, so what is visible of it starts at the
 * title's edge.
 */
@Composable
internal fun WatchHeaderLayout(
    title: @Composable () -> Unit,
    status: @Composable () -> Unit,
    wrappedStatusInset: Dp,
    modifier: Modifier = Modifier,
) {
    Layout(
        contents = listOf(title, status),
        modifier = modifier,
    ) { (titleMeasurables, statusMeasurables), constraints ->
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val titlePlaceable = titleMeasurables.single().measure(childConstraints)
        val statusPlaceable = statusMeasurables.single().measure(childConstraints)
        val width = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            titlePlaceable.width + statusPlaceable.width
        }

        if (titlePlaceable.width + statusPlaceable.width <= width) {
            val height = maxOf(titlePlaceable.height, statusPlaceable.height)
            layout(width, height) {
                titlePlaceable.placeRelative(0, (height - titlePlaceable.height) / 2)
                statusPlaceable.placeRelative(width - statusPlaceable.width, (height - statusPlaceable.height) / 2)
            }
        } else {
            layout(width, titlePlaceable.height + statusPlaceable.height) {
                titlePlaceable.placeRelative(0, 0)
                statusPlaceable.placeRelative(-wrappedStatusInset.roundToPx(), titlePlaceable.height)
            }
        }
    }
}

internal enum class WatchStatusKind { SERVER_TEXT, LIVE, AGE }

/**
 * Only an unhighlighted pill on an unselected card has the card's own colour, all that shows of its start is padding.
 * A bell, the server text, a highlighted pill and any pill on a selected card are visible from their first pixel.
 */
internal fun wrappedStatusInset(kind: WatchStatusKind, hasBell: Boolean, isSelected: Boolean): Dp =
    if (kind == WatchStatusKind.AGE && !hasBell && !isSelected) StatusPillDefaults.HorizontalPadding else 0.dp

/** Spelled out because the icon alone does not tell the kinds of watch apart. */
@Composable
private fun WatchTypeRow(
    type: WatchListViewModel.WatchType,
    details: List<String>,
    isSelected: Boolean,
    secondaryColor: Color,
) {
    val label = stringResource(type.shortLabelRes)
    Row(verticalAlignment = Alignment.CenterVertically) {
        WatchTypeIcon(type.icon, isSelected, secondaryColor, Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(label) }
                if (details.isNotEmpty()) append(details.joinToString(" · ", prefix = " · "))
            },
            style = MaterialTheme.typography.bodySmall,
            color = secondaryColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun WatchTypeIcon(icon: ImageVector, isSelected: Boolean, secondaryColor: Color, modifier: Modifier) {
    Icon(
        imageVector = if (isSelected) Icons.TwoTone.CheckCircle else icon,
        contentDescription = null,
        tint = if (isSelected) MaterialTheme.colorScheme.primary else secondaryColor,
        modifier = modifier,
    )
}

@Composable
private fun WatchStatusLabel(
    item: WatchListViewModel.WatchItem,
    kind: WatchStatusKind,
    now: Instant,
) {
    val status = item.status
    when (kind) {
        WatchStatusKind.SERVER_TEXT -> item.serverLabel?.let {
            Text(
                text = stringResource(it.textRes),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.tertiary,
            )
        }

        WatchStatusKind.LIVE -> {
            val count = status.liveNow(item.liveCount)?.count
            StatusPill(
                text = when {
                    item is WatchListViewModel.WatchItem.Multi && count != null -> pluralStringResource(
                        R.plurals.watch_list_status_x_active,
                        count,
                        count,
                    )

                    else -> stringResource(R.string.watch_list_status_active)
                },
                highlighted = true,
            )
        }

        WatchStatusKind.AGE -> {
            val lastPing = status.lastSeenAt(item.historyLastSeenAt)
            StatusPill(
                text = lastPing?.let {
                    DateUtils.getRelativeTimeSpanString(
                        it.toEpochMilli(),
                        now.toEpochMilli(),
                        DateUtils.MINUTE_IN_MILLIS,
                    ).toString()
                } ?: stringResource(R.string.watch_list_status_not_seen_yet),
                highlighted = false,
            )
        }
    }
}

@Composable
private fun NoneAtLastCheckRow(secondaryColor: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = Icons.TwoTone.AirplanemodeInactive,
            contentDescription = null,
            tint = secondaryColor,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        DetailText(stringResource(R.string.watch_list_item_none_at_last_check_msg), secondaryColor)
    }
}

@Composable
private fun WatchNote(note: String) {
    Text(
        text = note,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun DetailText(text: String, color: Color) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun SquawkAndDistance(aircraft: Aircraft, distance: String?, color: Color) {
    val squawk = aircraft.squawk
    if (squawk == null && distance == null) return
    val style = MaterialTheme.typography.bodySmall
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (squawk != null) {
            SquawkText(squawk, isEmergency = aircraft.isEmergencySquawk, style = style, color = color)
        }
        if (squawk != null && distance != null) Text(" · ", style = style, color = color)
        if (distance != null) Text(distance, style = style, color = color)
    }
}

@Composable
private fun TrackedAircraftRow(
    aircraft: Aircraft,
    secondaryColor: Color,
    onClick: (() -> Unit)?,
    onLongClick: () -> Unit,
    onThumbnailClick: ((PlanespottersMeta) -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                } else {
                    Modifier
                }
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlanespottersThumbnail(
            query = AircraftThumbnailQuery(hex = aircraft.hex, registration = aircraft.registration),
            modifier = Modifier.size(width = 54.dp, height = 36.dp),
            onImageClick = onThumbnailClick,
            onImageLongClick = onLongClick,
        )
        Spacer(Modifier.width(8.dp))
        val name = aircraft.callsign?.takeIf { it.isNotBlank() }
            ?: aircraft.registration
            ?: "#${aircraft.hex.uppercase()}"
        val rest = listOfNotNull(
            aircraft.registration?.takeIf { it != name },
            aircraft.description ?: aircraft.airframe,
        )
        Text(
            text = buildAnnotatedString {
                append(name)
                if (rest.isNotEmpty()) {
                    withStyle(SpanStyle(color = secondaryColor)) { append(rest.joinToString(" · ", prefix = " · ")) }
                }
            },
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LocationSummaryRow(
    summary: WatchListViewModel.LocationSummary,
    now: Instant,
    secondaryColor: Color,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val is24Hour = DateFormat.is24HourFormat(context)
    val zone = ZoneId.systemDefault()
    val text = remember(summary, now, locale, is24Hour, zone) {
        locationSummaryText(context, summary, now, zone)
    } ?: return
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = secondaryColor,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** E.g. "Last: 3C65A3, 14:32 · 38 hourly sightings in 24 h", null when there is nothing to say. */
internal fun locationSummaryText(
    context: Context,
    summary: WatchListViewModel.LocationSummary,
    now: Instant,
    zone: ZoneId,
): String? {
    val last = summary.lastSighting?.let {
        context.getString(
            R.string.watch_list_item_location_last_sighting_x,
            it.name,
            sightingTimeText(context, it.at, now, zone),
        )
    }
    val count = summary.hourlySightingsInDay?.let {
        context.resources.getQuantityString(R.plurals.watch_list_item_location_hourly_sightings_x, it, it)
    }
    return when {
        last != null && count != null -> context.getString(R.string.watch_list_item_location_summary_x, last, count)
        else -> last ?: count
    }
}

/** "14:32" on the day of [now], else with its date, "Nov 17, 14:32". */
internal fun sightingTimeText(context: Context, at: Instant, now: Instant, zone: ZoneId): String {
    val locale = context.resources.configuration.locales[0]
    val time = if (DateFormat.is24HourFormat(context)) "Hm" else "hm"
    val sighted = at.atZone(zone)
    val sameDay = sighted.toLocalDate() == now.atZone(zone).toLocalDate()
    return bestDateTimeFormatter(locale, if (sameDay) time else "MMMd$time").format(sighted)
}

@Composable
private fun ActivityFooter(item: WatchListViewModel.WatchItem, secondaryColor: Color) {
    val timeline = item.activity?.takeIf { it.hasData } ?: return
    val description = stringResource(R.string.watch_chart_activity_7d_label)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.watch_chart_activity_start_short_label),
            style = MaterialTheme.typography.labelSmall,
            color = secondaryColor,
        )
        ActivityHeatStrip(
            timeline = timeline,
            activeColor = MaterialTheme.colorScheme.primary,
            inactiveColor = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 6.dp)
                .height(8.dp),
        )
        Text(
            text = stringResource(R.string.watch_chart_activity_end_short_label),
            style = MaterialTheme.typography.labelSmall,
            color = secondaryColor,
        )
    }
}

private val WATCH_PHOTO_WIDTH = 104.dp
private const val WATCH_PHOTO_ASPECT = 3f / 2f
private const val MULTI_ROWS_SHOWN = 2

// The show-all button is taller than one row, so a single hidden aircraft gets its row instead
private fun multiRowsShown(tracked: Int): Int =
    if (tracked <= MULTI_ROWS_SHOWN + 1) tracked else MULTI_ROWS_SHOWN

@Preview2
@Composable
private fun EmptyWatchContentPreview() {
    PreviewWrapper {
        EmptyWatchContent(onAddWatch = {}, modifier = Modifier.fillMaxWidth())
    }
}

@Preview2
@Composable
private fun SingleAircraftWatchItemPreview() {
    PreviewWrapper {
        SingleWatchItem(
            item = WatchListViewModel.WatchItem.Single(
                status = mockAircraftWatchStatus(aircraft = FakeAircraft(), note = "Spotted at EDDF last spring"),
                aircraft = FakeAircraft(),
                ourLocation = null,
                activity = previewTimeline { it % 9 == 0 },
                liveCount = 1,
            ),
            now = Instant.now(),
            onClick = {},
            onThumbnailClick = {},
        )
    }
}

@Preview2
@Composable
private fun SingleAircraftWatchItemNoAircraftPreview() {
    PreviewWrapper {
        SingleWatchItem(
            item = WatchListViewModel.WatchItem.Single(
                status = mockAircraftWatchStatus(aircraft = null),
                aircraft = null,
                ourLocation = null,
            ),
            now = Instant.now(),
            onClick = {},
            onThumbnailClick = {},
        )
    }
}

@Preview2
@Composable
private fun SingleFlightWatchItemPreview() {
    PreviewWrapper {
        SingleWatchItem(
            item = WatchListViewModel.WatchItem.Single(
                status = mockFlightWatchStatus(callsign = "BAW123"),
                aircraft = null,
                ourLocation = null,
                activity = previewTimeline { it % 13 < 2 },
            ),
            now = Instant.now(),
            onClick = {},
            onThumbnailClick = {},
        )
    }
}

@Preview2
@Composable
private fun MultiWatchItemPreview() {
    PreviewWrapper {
        MultiWatchItem(
            item = WatchListViewModel.WatchItem.Multi(
                status = mockSquawkWatchStatus(
                    aircraft = (1..3).map { FakeAircraft(hex = "AC${it}000") }.toSet(),
                ),
                ourLocation = null,
                activity = previewTimeline { it % 5 == 0 },
                liveCount = 3,
            ),
            now = Instant.now(),
            onClick = {},
            onThumbnailClick = {},
            onAircraftTap = {},
            onShowMore = {},
        )
    }
}

@Preview2
@Composable
private fun LocationWatchItemPreview() {
    PreviewWrapper {
        MultiWatchItem(
            item = WatchListViewModel.WatchItem.Multi(
                status = mockLocationWatchStatus(
                    aircraft = (1..2).map { FakeAircraft(hex = "AC${it}000") }.toSet(),
                ),
                ourLocation = null,
                liveCount = 2,
                locationSummary = WatchListViewModel.LocationSummary(
                    lastSighting = LastSighting(at = Instant.now().minus(Duration.ofMinutes(20)), hex = "3C65A3"),
                    hourlySightingsInDay = 38,
                ),
            ),
            now = Instant.now(),
            isSelected = true,
            isSelectionMode = true,
            onClick = {},
            onThumbnailClick = {},
            onAircraftTap = {},
            onShowMore = {},
        )
    }
}

/** A week of hours, the first day unknown, then [active] hours seen and the others quiet. */
private fun previewTimeline(active: (Int) -> Boolean): WatchActivityTimeline {
    val cells = (0 until 7 * 24 + 1).map { hour ->
        when {
            hour < 24 -> WatchActivityTimeline.Cell.UNKNOWN
            active(hour) -> WatchActivityTimeline.Cell.ACTIVE
            else -> WatchActivityTimeline.Cell.INACTIVE
        }
    }
    return WatchActivityTimeline(Instant.now().minus(Duration.ofDays(7)), cells)
}

private val SelectionSaver = Saver<Set<String>, ArrayList<String>>(
    save = { ArrayList(it) },
    restore = { it.toSet() },
)
