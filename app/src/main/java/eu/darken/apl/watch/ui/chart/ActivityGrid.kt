package eu.darken.apl.watch.ui.chart

import android.text.format.DateFormat
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.darken.apl.R
import eu.darken.apl.common.compose.Preview2
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.time.bestDateTimeFormatter
import eu.darken.apl.watch.core.history.WatchActivityGrid
import eu.darken.apl.watch.core.history.WatchActivityGrid.State
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.ceil

/**
 * One row per day, today last, one cell per local hour. With [shadeByCount] active cells get darker
 * the more aircraft they held, relative to the busiest hour shown.
 *
 * With [onSlotClick] a tap in a row picks the slot under it if [isSelectable], and a screen reader's click
 * on a row picks that day's newest selectable slot, named by [selectLabel]. [selectedSlot] gets an outline.
 *
 * With [pulseUnknown] the unknown cells that can still get data pulse.
 */
@Composable
fun ActivityGrid(
    grid: WatchActivityGrid,
    shadeByCount: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier,
    selectedSlot: WatchActivityGrid.Slot? = null,
    isSelectable: (WatchActivityGrid.Slot) -> Boolean = { false },
    onSlotClick: ((WatchActivityGrid.Slot) -> Unit)? = null,
    selectLabel: String = stringResource(R.string.watch_details_hour_select_action),
    pulseUnknown: Boolean = false,
) {
    val colors = GridColors(activeColor, inactiveColor)
    // Read while drawing, so the pulse redraws the rows without recomposing them
    val pulseAlpha = if (pulseUnknown) {
        rememberInfiniteTransition(label = "unknownPulse").animateFloat(
            initialValue = PULSE_ALPHA_MIN,
            targetValue = PULSE_ALPHA_MAX,
            animationSpec = infiniteRepeatable(
                animation = tween(1200, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "unknownPulseAlpha",
        )
    } else {
        null
    }
    val outlineColor = MaterialTheme.colorScheme.onSurface
    val maxCount = grid.maxCount
    val today = grid.days.last().date
    val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val currentSelectable by rememberUpdatedState(isSelectable)
    val currentOnSlotClick by rememberUpdatedState(onSlotClick)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        grid.days.forEach { day ->
            val label = if (day.date == today) {
                stringResource(R.string.watch_details_activity_today)
            } else {
                day.date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
            }
            val description = rowDescription(day, dateFormat.format(day.date), shadeByCount)
            val newestSelectable = if (onSlotClick != null) day.slots.lastOrNull(isSelectable) else null
            val selectedHour = day.slots.indexOfFirst { isSelectedCell(it, selectedSlot) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clearAndSetSemantics {
                        contentDescription = description
                        if (onSlotClick != null && newestSelectable != null) {
                            onClick(label = selectLabel) {
                                if (newestSelectable != selectedSlot) onSlotClick(newestSelectable)
                                true
                            }
                        }
                    }
                    .then(
                        if (onSlotClick == null) Modifier
                        else Modifier.pointerInput(day, rtl) {
                            detectTapGestures { offset ->
                                val hour = gridRowGeometry(size.width.toFloat(), day.slots.size, rtl)
                                    .slotAt(offset.x) ?: return@detectTapGestures
                                val slot = day.slots[hour]
                                if (currentSelectable(slot)) currentOnSlotClick?.invoke(slot)
                            }
                        }
                    ),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(LABEL_WIDTH),
                )
                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .height(14.dp),
                ) {
                    val geometry = gridRowGeometry(size.width + LABEL_WIDTH.toPx(), day.slots.size, rtl)
                    val cellWidth = geometry.cellWidth
                    val pulse = pulseAlpha?.value
                    day.slots.forEachIndexed { hour, slot ->
                        // A skipped DST hour has no hours and never gets data
                        val color = if (pulse != null && slot.state == State.UNKNOWN && slot.hours.isNotEmpty()) {
                            colors.inactive.copy(alpha = pulse)
                        } else {
                            colors.of(slot, if (shadeByCount) maxCount else 0)
                        }
                        if (color == Color.Transparent) return@forEachIndexed
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(geometry.cellStart(hour) - geometry.canvasLeft, 0f),
                            size = Size(cellWidth, size.height),
                            cornerRadius = CornerRadius(1.dp.toPx()),
                        )
                    }
                    if (selectedHour >= 0) {
                        val stroke = 1.5.dp.toPx()
                        val left = geometry.cellStart(selectedHour) - geometry.canvasLeft
                        // Around the cell, so its own color stays visible
                        drawRoundRect(
                            color = outlineColor,
                            topLeft = Offset(left - stroke / 2, -stroke / 2),
                            size = Size(cellWidth + stroke, size.height + stroke),
                            cornerRadius = CornerRadius(2.dp.toPx()),
                            style = Stroke(width = stroke),
                        )
                    }
                }
            }
        }

        val hourFormat = rememberHourFormat()
        Row(modifier = Modifier.padding(start = LABEL_WIDTH)) {
            listOf(0, 6, 12, 18).forEach { hour ->
                Text(
                    text = LocalTime.of(hour, 0).format(hourFormat),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** What the colors of an [ActivityGrid] drawn with the same arguments mean. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActivityGridLegend(
    grid: WatchActivityGrid,
    shadeByCount: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier,
) {
    val colors = GridColors(activeColor, inactiveColor)
    val maxCount = grid.maxCount
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier,
    ) {
        if (shadeByCount && maxCount > 0) {
            thresholds(maxCount).forEach { (level, from) ->
                LegendEntry(
                    color = colors.active(level),
                    label = stringResource(R.string.watch_details_activity_legend_count_x, from),
                )
            }
        } else {
            LegendEntry(colors.active(LEVELS), stringResource(R.string.watch_details_activity_legend_seen))
        }
        LegendEntry(colors.inactive, stringResource(R.string.watch_details_activity_legend_quiet))
        LegendEntry(colors.unknown, stringResource(R.string.watch_details_activity_legend_unknown))
    }
}

/**
 * Where the cells of a day row sit, in px from the row's left edge. The canvas follows the label in LTR and
 * precedes it in RTL, but draws hour 0 at its left edge in either direction.
 */
internal class GridRowGeometry(
    rowWidth: Float,
    labelWidth: Float,
    private val gap: Float,
    private val slots: Int,
    rtl: Boolean,
) {
    val canvasLeft: Float = if (rtl) 0f else labelWidth
    private val canvasWidth: Float = rowWidth - labelWidth
    val cellWidth: Float = (canvasWidth - gap * (slots - 1)) / slots

    fun cellStart(index: Int): Float = canvasLeft + index * (cellWidth + gap)

    fun cellCenter(index: Int): Float = cellStart(index) + cellWidth / 2

    /** The cell under [x], null on the label or past the row. A gap counts toward the cell left of it. */
    fun slotAt(x: Float): Int? {
        val local = x - canvasLeft
        if (local < 0f || local >= canvasWidth) return null
        return (local * slots / (canvasWidth + gap)).toInt().coerceIn(0, slots - 1)
    }
}

internal fun Density.gridRowGeometry(rowWidth: Float, slots: Int, rtl: Boolean) =
    GridRowGeometry(rowWidth, LABEL_WIDTH.toPx(), CELL_GAP.toPx(), slots, rtl)

/** Where [slot] sits in its day row of [this] grid, null when it isn't shown. */
internal fun WatchActivityGrid.columnOf(slot: WatchActivityGrid.Slot?): GridColumn? {
    days.forEach { day ->
        val index = day.slots.indexOfFirst { isSelectedCell(it, slot) }
        if (index >= 0) return GridColumn(index, day.slots.size)
    }
    return null
}

internal data class GridColumn(val index: Int, val slots: Int)

private fun isSelectedCell(slot: WatchActivityGrid.Slot, selected: WatchActivityGrid.Slot?): Boolean =
    slot.hours.isNotEmpty() && slot == selected

@Composable
private fun rowDescription(day: WatchActivityGrid.Day, date: String, shadeByCount: Boolean): String {
    val active = day.slots.count { it.state == State.ACTIVE }
    val peak = day.slots.maxOf { it.count }
    return if (shadeByCount && peak > 0) {
        pluralStringResource(R.plurals.watch_details_activity_row_peak_description, active, date, active, peak)
    } else {
        pluralStringResource(R.plurals.watch_details_activity_row_description, active, date, active)
    }
}

@Composable
private fun LegendEntry(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(color, RoundedCornerShape(2.dp)),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private class GridColors(private val activeColor: Color, inactiveColor: Color) {
    val inactive = inactiveColor
    val unknown = inactiveColor.copy(alpha = 0.12f)

    /** Even the lowest level stays clearly apart from the quiet and unknown cells. */
    fun active(level: Int): Color = activeColor.copy(alpha = 0.35f + 0.65f * (level - 1) / (LEVELS - 1))

    fun of(slot: WatchActivityGrid.Slot, maxCount: Int): Color = when (slot.state) {
        State.ACTIVE -> active(if (maxCount > 0) levelOf(slot.count, maxCount) else LEVELS)
        State.INACTIVE -> inactive
        State.UNKNOWN -> unknown
        State.NOT_YET -> Color.Transparent
    }
}

private const val LEVELS = 4
private val LABEL_WIDTH = 40.dp
private val CELL_GAP = 1.dp
private const val PULSE_ALPHA_MIN = 0.08f
private const val PULSE_ALPHA_MAX = 0.30f

/** 1 to [LEVELS], any positive count reaches at least the first. */
private fun levelOf(count: Int, maxCount: Int): Int =
    ceil(LEVELS * count.coerceAtLeast(1).toDouble() / maxCount).toInt().coerceIn(1, LEVELS)

/** The smallest count of each level that some count can reach, e.g. max 12 gives 1+, 4+, 7+, 10+. */
private fun thresholds(maxCount: Int): List<Pair<Int, Int>> = (1..maxCount)
    .groupBy { levelOf(it, maxCount) }
    .map { (level, counts) -> level to counts.min() }
    .sortedBy { it.first }

private fun previewGrid(counting: Boolean): WatchActivityGrid {
    val today = LocalDate.of(2026, 10, 14)
    return WatchActivityGrid(
        days = (6 downTo 0).map { back ->
            WatchActivityGrid.Day(
                date = today.minusDays(back.toLong()),
                slots = List(24) { hour ->
                    when {
                        back == 0 && hour > 15 -> WatchActivityGrid.Slot(State.NOT_YET)
                        back == 6 && hour < 10 -> WatchActivityGrid.Slot(State.UNKNOWN)
                        counting && hour in 6..22 -> WatchActivityGrid.Slot(State.ACTIVE, (hour * 7 + back * 3) % 12 + 1)
                        !counting && hour in 7..9 && back % 2 == 0 -> WatchActivityGrid.Slot(State.ACTIVE, 1)
                        else -> WatchActivityGrid.Slot(State.INACTIVE)
                    }
                },
            )
        },
    )
}

@Composable
private fun rememberHourFormat(): DateTimeFormatter {
    val locale = LocalConfiguration.current.locales[0]
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    return remember(locale, is24Hour) {
        bestDateTimeFormatter(locale, if (is24Hour) "HH" else "ha")
    }
}

@Composable
private fun ActivityGridWithLegend(grid: WatchActivityGrid, shadeByCount: Boolean) {
    Column {
        ActivityGrid(
            grid = grid,
            shadeByCount = shadeByCount,
            activeColor = MaterialTheme.colorScheme.primary,
            inactiveColor = MaterialTheme.colorScheme.outline,
        )
        ActivityGridLegend(
            grid = grid,
            shadeByCount = shadeByCount,
            activeColor = MaterialTheme.colorScheme.primary,
            inactiveColor = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Preview2
@Composable
private fun ActivityGridPreview() {
    PreviewWrapper {
        ActivityGridWithLegend(grid = previewGrid(counting = false), shadeByCount = false)
    }
}

@Preview2
@Composable
private fun ActivityGridCountsPreview() {
    PreviewWrapper {
        ActivityGridWithLegend(grid = previewGrid(counting = true), shadeByCount = true)
    }
}
