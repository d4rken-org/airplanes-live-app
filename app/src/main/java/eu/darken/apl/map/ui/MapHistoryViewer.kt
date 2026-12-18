package eu.darken.apl.map.ui

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.twotone.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.twotone.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.twotone.ShowChart
import androidx.compose.material.icons.twotone.Check
import androidx.compose.material.icons.twotone.Close
import androidx.compose.material.icons.twotone.Flight
import androidx.compose.material.icons.twotone.Grain
import androidx.compose.material.icons.twotone.MoreVert
import androidx.compose.material.icons.twotone.Pause
import androidx.compose.material.icons.twotone.PlayArrow
import androidx.compose.material.icons.twotone.Refresh
import androidx.compose.material.icons.twotone.Today
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import eu.darken.apl.R
import eu.darken.apl.common.time.bestDateTimeFormatter
import eu.darken.apl.common.time.dateTimeFormatterOf
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.ReplayTail
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** The day shown and the time at the cursor, with the way back to the live map. */
@Composable
internal fun HistoryDateBar(
    view: NativeMapViewModel.HistoryView,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val formats = rememberHistoryFormats()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 4.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPrevious, enabled = view.canGoBack) {
                Icon(
                    Icons.AutoMirrored.TwoTone.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.map_history_previous_day),
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = view.day.date.format(formats.date),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                )
                val time = Instant.ofEpochMilli(view.cursor).atZone(view.zone)
                // The offset tells the repeated hour of a clock change apart
                val zone = time.offset.takeIf { it != ZoneOffset.UTC }?.id
                    ?.let { stringResource(R.string.map_history_zone_utc_offset_x, it) }
                    ?: stringResource(R.string.map_history_zone_utc)
                val timeText = stringResource(R.string.map_history_time_in_zone_x, time.format(formats.time), zone)
                Text(
                    text = listOfNotNull(timeText, view.callsign).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onNext, enabled = view.canGoForward) {
                Icon(
                    Icons.AutoMirrored.TwoTone.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.map_history_next_day),
                )
            }
            IconButton(onClick = onClose) {
                Icon(Icons.TwoTone.Close, contentDescription = stringResource(R.string.map_history_close))
            }
        }
    }
}

/**
 * The playback controls above the timeline, which gets the whole width below them. The timeline marks [statsFlight]'s
 * range, e.g. the one a drag on the Stats graphs started on.
 */
@Composable
internal fun HistoryScrubber(
    view: NativeMapViewModel.HistoryView,
    follow: Boolean,
    onSeek: (Long) -> Unit,
    onTogglePlaying: () -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleFollow: () -> Unit,
    /** Asks again for the hours of the shown day that failed to load, or after a problem held all loading. */
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onToggleStats: () -> Unit = {},
    onToggleWholeDay: () -> Unit = {},
    statsFlight: StatsFlight? = view.statsFlight,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HistoryControls(
            view = view,
            follow = follow,
            onTogglePlaying = onTogglePlaying,
            onCycleSpeed = onCycleSpeed,
            onToggleFollow = onToggleFollow,
            onToggleStats = onToggleStats,
            onToggleWholeDay = onToggleWholeDay,
            onRetry = onRetry,
        )
        HistoryDayTimeline(view = view, statsFlight = statsFlight, onSeek = onSeek)
    }
}

internal enum class ReplayNote { AIRBORNE_ONLY, SIMPLIFIED }

internal val ReplayNote.explanationRes: Int
    get() = when (this) {
        ReplayNote.AIRBORNE_ONLY -> R.string.map_history_airborne_only_explanation
        ReplayNote.SIMPLIFIED -> R.string.map_history_simplified_tracks_explanation
    }

/** What the replay leaves out or draws simplified; a tap asks for the explanation. */
@Composable
internal fun HistoryNoteChips(
    view: NativeMapViewModel.HistoryView,
    onInfo: (ReplayNote) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!view.airborneOnly && !view.reducedDetail) return
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        FlowRow(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (view.airborneOnly) HistoryNoteChip(ReplayNote.AIRBORNE_ONLY, onInfo)
            if (view.reducedDetail) HistoryNoteChip(ReplayNote.SIMPLIFIED, onInfo)
        }
    }
}

@Composable
private fun HistoryNoteChip(note: ReplayNote, onInfo: (ReplayNote) -> Unit) {
    val (label, icon) = when (note) {
        ReplayNote.AIRBORNE_ONLY -> R.string.map_history_airborne_only to Icons.TwoTone.Flight
        ReplayNote.SIMPLIFIED -> R.string.map_history_simplified_tracks to Icons.TwoTone.Grain
    }
    val explanationText = stringResource(note.explanationRes)
    AssistChip(
        onClick = { onInfo(note) },
        label = { Text(stringResource(label)) },
        modifier = Modifier.semantics { contentDescription = explanationText },
        leadingIcon = {
            Icon(icon, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize))
        },
        colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = AssistChipDefaults.assistChipElevation(elevation = 3.dp),
    )
}

/** e.g. rowTop 100, rowHeight 40, gap 8: scrubberTop 148 shows, 147 hides, null shows. */
internal fun historyNotesShown(rowTop: Int, rowHeight: Int, scrubberTop: Int?, gap: Int): Boolean =
    scrubberTop == null || scrubberTop >= rowTop + rowHeight + gap

/** The date bar with the replay's notes 8dp below it; the notes give way where they would come near the scrubber. */
@Composable
internal fun HistoryTopOverlay(
    view: NativeMapViewModel.HistoryView,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    onNoteInfo: (ReplayNote) -> Unit,
    /** The scrubber's top in this overlay's coordinates, px; null while it is not measured. Read during layout. */
    scrubberTop: () -> Int?,
    /** In this overlay's coordinates, px: the date bar's bottom, and the shown chip row's bottom or 0. */
    onLayout: (dateBarBottom: Int, notesBottom: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // An unplaced row stays in the semantics tree, TalkBack could still reach hidden chips
    var notesHidden by remember { mutableStateOf(false) }
    Layout(
        contents = listOf(
            { HistoryDateBar(view, onPrevious, onNext, onClose, Modifier.widthIn(max = 420.dp)) },
            {
                HistoryNoteChips(
                    view = view,
                    onInfo = onNoteInfo,
                    modifier = if (notesHidden) Modifier.clearAndSetSemantics {} else Modifier,
                )
            },
        ),
        modifier = modifier,
    ) { (dateBarMeasurables, notesMeasurables), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val dateBar = dateBarMeasurables.single().measure(loose)
        // Measured even while hidden: a row that gets shorter must be able to come back without the scrubber moving
        val notes = notesMeasurables.singleOrNull()?.measure(loose)
        val gap = 8.dp.roundToPx()
        val rowTop = dateBar.height + gap
        val rowHeight = notes?.height ?: 0
        // Decided with this pass's row height, so a chip that appears near the scrubber is never drawn for a frame
        val shown = rowHeight > 0 && historyNotesShown(rowTop, rowHeight, scrubberTop(), gap)
        val notesBottom = if (shown) rowTop + rowHeight else 0
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else maxOf(dateBar.width, notes?.width ?: 0)
        val height = if (shown) notesBottom else dateBar.height
        layout(constraints.constrainWidth(width), constraints.constrainHeight(height)) {
            dateBar.placeRelative(0, 0)
            if (shown) notes?.placeRelative(0, rowTop)
            notesHidden = !shown
            onLayout(dateBar.height, notesBottom)
        }
    }
}

/** Play and speed in one pill, follow and the menu beside it; follow drops its label where the row does not fit. */
@Composable
private fun HistoryControls(
    view: NativeMapViewModel.HistoryView,
    follow: Boolean,
    onTogglePlaying: () -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleFollow: () -> Unit,
    onToggleStats: () -> Unit,
    onToggleWholeDay: () -> Unit,
    onRetry: () -> Unit,
) {
    val speedDescription = stringResource(R.string.map_history_speed_description, view.speed)
    val bufferingDescription = stringResource(R.string.map_history_buffering)

    @Composable
    fun ControlsRow(compact: Boolean) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 4.dp,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onTogglePlaying),
                    ) {
                        // Around the icon, which still pauses
                        if (view.buffering) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier
                                    .size(30.dp)
                                    .semantics { contentDescription = bufferingDescription },
                            )
                        }
                        Icon(
                            if (view.playing) Icons.TwoTone.Pause else Icons.TwoTone.PlayArrow,
                            contentDescription = stringResource(if (view.playing) R.string.map_history_pause else R.string.map_history_play),
                            modifier = Modifier.size(if (view.buffering) 16.dp else 20.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.map_history_speed, view.speed),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onCycleSpeed)
                            .semantics { contentDescription = speedDescription }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                    if (view.showRetry) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClick = onRetry),
                        ) {
                            Icon(
                                Icons.TwoTone.Refresh,
                                contentDescription = stringResource(R.string.map_history_retry),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            FollowToggle(
                follow = follow,
                compact = compact,
                onToggle = onToggleFollow,
                // Only a highlighted aircraft can be followed
                enabled = view.hex != null,
            )
        }
    }

    val menuOffered = view.statsOffered || view.wholeDayOffered
    var menuOpen by remember(menuOffered) { mutableStateOf(false) }

    // The menu opens from the whole row: it starts where the row starts and stays within the row's width
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val menuWidth = if (constraints.hasBoundedWidth) min(maxWidth, HistoryMenuMaxWidth) else HistoryMenuMaxWidth
        // The ⋮ is its own slot, so the full and compact rows share it
        SubcomposeLayout { constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val gap = 8.dp.roundToPx()
            val more = if (menuOffered) {
                subcompose("more") { HistoryMoreButton(onClick = { menuOpen = true }) }.first().measure(loose)
            } else {
                null
            }
            val moreSpace = more?.let { it.width + gap } ?: 0
            var row = subcompose("full") { ControlsRow(compact = false) }.first()
                .measure(loose.copy(maxWidth = Constraints.Infinity))
            if (row.width + moreSpace > constraints.maxWidth) {
                row = subcompose("compact") { ControlsRow(compact = true) }.first()
                    .measure(loose.copy(maxWidth = (constraints.maxWidth - moreSpace).coerceAtLeast(0)))
            }
            val height = maxOf(row.height, more?.height ?: 0)
            layout(row.width + moreSpace, height) {
                row.placeRelative(0, (height - row.height) / 2)
                more?.let { it.placeRelative(row.width + gap, (height - it.height) / 2) }
            }
        }
        if (menuOffered) {
            HistoryMenu(
                view = view,
                expanded = menuOpen,
                onExpandedChange = { menuOpen = it },
                width = menuWidth,
                onToggleStats = onToggleStats,
                onToggleWholeDay = onToggleWholeDay,
            )
        }
    }
}

private val HistoryMenuMaxWidth = 360.dp

/** Descriptions give way at this font scale, labels and checks stay. */
private const val HistoryMenuDescriptionsMaxFontScale = 1.5f

/** The ⋮ that opens [HistoryMenu]. */
@Composable
private fun HistoryMoreButton(onClick: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 4.dp,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClick),
        ) {
            Icon(
                Icons.TwoTone.MoreVert,
                contentDescription = stringResource(R.string.map_history_more_options),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** The replay's menu of [width], opening from its parent: Stats where offered, then Whole day where offered. */
@Composable
private fun HistoryMenu(
    view: NativeMapViewModel.HistoryView,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    width: Dp,
    onToggleStats: () -> Unit,
    onToggleWholeDay: () -> Unit,
) {
    val descriptions = LocalDensity.current.fontScale < HistoryMenuDescriptionsMaxFontScale
    DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
        if (view.statsOffered) {
            HistoryMenuItem(
                icon = Icons.AutoMirrored.TwoTone.ShowChart,
                label = stringResource(R.string.map_history_stats),
                description = stringResource(R.string.map_history_stats_description).takeIf { descriptions },
                checked = view.stats,
                width = width,
                onToggle = {
                    onExpandedChange(false)
                    onToggleStats()
                },
            )
        }
        if (view.wholeDayOffered) {
            HistoryMenuItem(
                icon = Icons.TwoTone.Today,
                label = stringResource(R.string.map_history_whole_day),
                description = stringResource(
                    R.string.map_history_whole_day_description,
                    ReplayTail.TAIL_MS / 60_000,
                ).takeIf { descriptions },
                checked = view.wholeDay,
                width = width,
                onToggle = {
                    onExpandedChange(false)
                    onToggleWholeDay()
                },
            )
        }
    }
}

@Composable
private fun HistoryMenuItem(
    icon: ImageVector,
    label: String,
    description: String?,
    checked: Boolean,
    width: Dp,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .width(width)
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // Kept while unchecked, so the texts don't move when it is checked
        Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (checked) Icon(Icons.TwoTone.Check, contentDescription = null)
        }
    }
}

/**
 * The part of the shown day the session covers, 00:00 to 24:00 on a full day: bars where the highlighted
 * aircraft has positions, labelled with its callsign, ticks for single sightings, and shading where nothing
 * could be seen. Below them a lighter band where any aircraft of the session has positions, hatched where
 * the day is not loaded yet. Tap or drag to move the cursor.
 */
@Composable
private fun HistoryDayTimeline(
    view: NativeMapViewModel.HistoryView,
    statsFlight: StatsFlight?,
    onSeek: (Long) -> Unit,
) {
    val formats = rememberHistoryFormats()
    val currentView by rememberUpdatedState(view)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val labelStyle = MaterialTheme.typography.labelSmall
    val timelineLabel = stringResource(R.string.map_history_timeline)

    fun seekTo(x: Float, width: Int) {
        if (width <= 0) return
        val shown = currentView
        scrubberSeekTime(x / width, shown.shownStart, shown.shownEnd)?.let { currentOnSeek(it) }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = colors.surfaceContainerHigh,
        shadowElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val shownStart = view.shownStart
            val shownEnd = view.shownEnd
            // Playback may rest at shownEnd itself
            val fraction = ((view.cursor - shownStart).toDouble() / (shownEnd - shownStart).coerceAtLeast(1))
                .coerceIn(0.0, 1.0)
                .toFloat()
            val timeLabel = Instant.ofEpochMilli(view.cursor).atZone(view.zone).format(formats.time)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .pointerInput(Unit) { detectTapGestures { seekTo(it.x, size.width) } }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { seekTo(it.x, size.width) },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                seekTo(change.position.x, size.width)
                            },
                        )
                    }
                    .semantics {
                        contentDescription = timelineLabel
                        stateDescription = timeLabel
                        progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                        setProgress { value ->
                            val shown = currentView
                            scrubberSeekTime(value, shown.shownStart, shown.shownEnd)?.let { currentOnSeek(it) }
                            true
                        }
                    },
            ) {
                val span = (shownEnd - shownStart).toFloat()
                fun x(time: Long) = (time - shownStart) / span * size.width
                fun shown(start: Long, end: Long) = shownPart(start, end, shownStart, shownEnd)
                fun shown(time: Long) = time in shownStart until shownEnd
                val barTop = size.height * 0.45f
                val barHeight = size.height * 0.45f
                clipRect(0f, 0f, size.width, size.height) {
                    drawRoundRect(
                        color = colors.surfaceVariant,
                        topLeft = Offset(0f, barTop),
                        size = Size(size.width, barHeight),
                        cornerRadius = CornerRadius(barHeight / 2),
                    )
                    // Without a highlighted aircraft, the session's own hours say what was not recorded
                    val spans = if (view.aircraftDay == null) view.coverage.spans else view.aircraftSpans
                    spans.forEach { gap ->
                        val (start, end) = shown(gap.start, gap.end) ?: return@forEach
                        val left = x(start)
                        val width = (x(end) - left).coerceAtLeast(1f)
                        val color = gap.kind.shade(colors)
                        drawRect(color, topLeft = Offset(left, barTop), size = Size(width, barHeight))
                        if (gap.kind == HistoryTimeline.SpanKind.NOT_RECORDED) hatch(left, barTop, width, barHeight, color)
                    }
                    val notLoadedColor = colors.onSurfaceVariant.copy(alpha = 0.2f)
                    view.coverage.notLoaded.forEach { (notLoadedStart, notLoadedEnd) ->
                        val (start, end) = shown(notLoadedStart, notLoadedEnd) ?: return@forEach
                        val left = x(start)
                        val width = (x(end) - left).coerceAtLeast(1f)
                        // The highlighted aircraft's spans already shade it
                        if (view.aircraftDay == null) drawRect(notLoadedColor, topLeft = Offset(left, barTop), size = Size(width, barHeight))
                        hatch(left, barTop, width, barHeight, notLoadedColor)
                    }
                    // A single aircraft's own bars would cover all of it
                    if (view.aircraftDay == null || view.aircraftCount > 1) {
                        val coverageColor = colors.primary.copy(alpha = 0.35f)
                        view.coverage.stretches.forEach { (stretchStart, stretchEnd) ->
                            val (start, end) = shown(stretchStart, stretchEnd) ?: return@forEach
                            val left = x(start)
                            drawRoundRect(
                                color = coverageColor,
                                topLeft = Offset(left, barTop),
                                size = Size((x(end) - left).coerceAtLeast(2f), barHeight),
                                cornerRadius = CornerRadius(barHeight / 4),
                            )
                        }
                        view.coverage.sightings.forEach { time ->
                            if (!shown(time)) return@forEach
                            val at = x(time)
                            drawLine(coverageColor, Offset(at, barTop), Offset(at, barTop + barHeight), strokeWidth = 2.dp.toPx())
                        }
                    }
                    val aircraftDay = view.aircraftDay
                    var labelsEnd = Float.NEGATIVE_INFINITY
                    aircraftDay?.stretches?.forEach { stretch ->
                        val (start, end) = shown(stretch.start, stretch.end) ?: return@forEach
                        val left = x(start)
                        val width = (x(end) - left).coerceAtLeast(2f)
                        drawRoundRect(
                            color = colors.primary,
                            topLeft = Offset(left, barTop),
                            size = Size(width, barHeight),
                            cornerRadius = CornerRadius(barHeight / 4),
                        )
                        val callsign = stretch.callsign ?: return@forEach
                        val text = measurer.measure(callsign, style = labelStyle.copy(color = colors.onSurface))
                        // Starts at its bar, unless that runs it off the end; skipped where it would cover the one before
                        val labelX = left.coerceAtMost(size.width - text.size.width)
                        if (labelX >= labelsEnd + 4.dp.toPx() && labelX >= 0f) {
                            drawText(text, topLeft = Offset(labelX, (barTop - text.size.height).coerceAtLeast(0f)))
                            labelsEnd = labelX + text.size.width
                        }
                    }
                    aircraftDay?.sightings?.forEach { sighting ->
                        if (!shown(sighting.observedAt)) return@forEach
                        val at = x(sighting.observedAt)
                        drawLine(colors.primary, Offset(at, barTop), Offset(at, barTop + barHeight), strokeWidth = 2.dp.toPx())
                    }
                    statsFlight?.let { flight ->
                        val scrim = colors.surfaceContainerHigh.copy(alpha = 0.6f)
                        val rangeLeft = x(flight.rangeStart).coerceIn(0f, size.width)
                        val rangeRight = x(flight.rangeEnd).coerceIn(rangeLeft, size.width)
                        drawRect(scrim, topLeft = Offset(0f, barTop), size = Size(rangeLeft, barHeight))
                        drawRect(scrim, topLeft = Offset(rangeRight, barTop), size = Size(size.width - rangeRight, barHeight))
                    }
                }
                val cursorX = fraction * size.width
                drawLine(colors.onSurface, Offset(cursorX, 0f), Offset(cursorX, size.height), strokeWidth = 2.dp.toPx())
                drawCircle(colors.onSurface, radius = 5.dp.toPx(), center = Offset(cursorX, barTop + barHeight / 2))
            }
            HourLabels(view, labelStyle, formats)
        }
    }
}

/** The labels of [scrubberAxis] at their real place, a clock change moves them. */
@Composable
private fun HourLabels(view: NativeMapViewModel.HistoryView, style: TextStyle, formats: HistoryFormats) {
    val measurer = rememberTextMeasurer()
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    // Tall enough for the labels at any font scale
    val height = with(LocalDensity.current) { measurer.measure(formats.endOfDay, style).size.height.toDp() }
    val start = view.shownStart
    val end = view.shownEnd
    val labels = remember(start, end, view.day, view.zone) { scrubberAxis(start, end, view.day, view.zone) }
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(height),
    ) {
        val span = (end - start).toFloat()
        val texts = labels.map { label ->
            val time = Instant.ofEpochMilli(label.time).atZone(view.zone)
            val text = when (label.kind) {
                AxisLabel.Kind.DAY_START, AxisLabel.Kind.HOUR -> time.format(formats.hour)
                AxisLabel.Kind.END_OF_DAY -> formats.endOfDay
                AxisLabel.Kind.TIME -> time.format(formats.time)
                AxisLabel.Kind.DATE -> time.format(formats.weekdayDay)
            }
            measurer.measure(text, style = style.copy(color = color))
        }
        val slots = labels.mapIndexed { index, label ->
            AxisSlot((label.time - start) / span * size.width, texts[index].size.width.toFloat(), label.kind)
        }
        placeAxisLabels(slots, size.width, 4.dp.toPx()).forEachIndexed { index, left ->
            if (left != null) drawText(texts[index], topLeft = Offset(left, 0f))
        }
    }
}

/** How the timelines shade a span of [this] kind. */
internal fun HistoryTimeline.SpanKind.shade(colors: ColorScheme): Color = when (this) {
    HistoryTimeline.SpanKind.PARTIAL -> colors.onSurfaceVariant.copy(alpha = 0.12f)
    HistoryTimeline.SpanKind.NOT_RECORDED -> colors.error.copy(alpha = 0.25f)
    HistoryTimeline.SpanKind.NOT_LOADED -> colors.onSurfaceVariant.copy(alpha = 0.2f)
    HistoryTimeline.SpanKind.OMITTED -> colors.tertiary.copy(alpha = 0.3f)
    HistoryTimeline.SpanKind.OUTSIDE -> colors.onSurfaceVariant.copy(alpha = 0.35f)
}

internal fun DrawScope.hatch(left: Float, top: Float, width: Float, height: Float, color: Color) {
    val step = 6.dp.toPx()
    clipRect(left, top, left + width, top + height) {
        var x = left - height
        while (x < left + width) {
            drawLine(color, Offset(x, top + height), Offset(x + height, top), strokeWidth = 1.dp.toPx())
            x += step
        }
    }
}

internal class HistoryFormats(
    val date: DateTimeFormatter,
    val time: DateTimeFormatter,
    val hour: DateTimeFormatter,
    val endOfDay: String,
    val weekday: DateTimeFormatter,
    val weekdayDay: DateTimeFormatter,
)

@Composable
internal fun rememberHistoryFormats(): HistoryFormats {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val is24Hour = DateFormat.is24HourFormat(context)
    return remember(locale, is24Hour) {
        val hourPattern = DateFormat.getBestDateTimePattern(locale, if (is24Hour) "HH" else "ha")
        val hour = dateTimeFormatterOf(hourPattern, locale)
        HistoryFormats(
            date = bestDateTimeFormatter(locale, "EEEdMMM"),
            time = bestDateTimeFormatter(locale, if (is24Hour) "Hm" else "hm"),
            hour = hour,
            // LocalTime has no 24:00, so the hour field becomes a literal, e.g. "HH 'Uhr'" to "'24' 'Uhr'"
            endOfDay = if (is24Hour) {
                dateTimeFormatterOf(hourPattern.replace(Regex("H+"), "'24'"), locale).format(LocalTime.MIDNIGHT)
            } else {
                LocalTime.MIDNIGHT.format(hour)
            },
            weekday = bestDateTimeFormatter(locale, "EEE"),
            weekdayDay = bestDateTimeFormatter(locale, "EEEd"),
        )
    }
}

@Composable
internal fun HistoryProBadge(modifier: Modifier = Modifier) {
    Box(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ) {
            Text(
                text = stringResource(R.string.upgrade_tier_chip_pro),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}
