package eu.darken.apl.map.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import eu.darken.apl.R
import eu.darken.apl.common.chart.YScale
import eu.darken.apl.common.compose.Preview2
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.compose.SheetGlanceDefaults
import eu.darken.apl.common.time.durationTextCompact
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.common.units.text
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryFlights.AltitudePiece
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftDetails
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.TrailPoint
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

private val ALTITUDE_COMPACT = 56.dp
private val ALTITUDE_FULL = 130.dp
private val SPEED_COMPACT = 40.dp
private val SPEED_FULL = 90.dp
private val GRAPH_GAP = 6.dp
private val AXIS_GAP = 2.dp
private val PLOT_INSET = 2.dp

/** What a drag on the Stats graphs started on: the flight, its range, its ends and how far its positions loaded. */
internal data class StatsDragStart(
    val at: StatsFlight,
    val takeOff: StatsEnd?,
    val landing: StatsEnd?,
    val graph: StatsGraph?,
    val spans: List<HistoryTimeline.Span>,
)

/**
 * The Stats graphs' drag, held where the day timeline can mark the same range: during a drag the sheet and the
 * timeline show the flight it started on, the cursor moves on.
 */
@Stable
internal class StatsDragState {
    var start: StatsDragStart? by mutableStateOf(null)

    /** The flight to show for [view]: the drag's while one runs. */
    fun flightOf(view: NativeMapViewModel.HistoryView): StatsFlight? = start?.at ?: view.statsFlight
}

@Composable
internal fun rememberStatsDragState(): StatsDragState = remember { StatsDragState() }

/**
 * The highlighted aircraft's flight around the cursor while Stats is on: its identity, altitude and speed over the
 * flight and, as [progress] goes from 0 to 1, larger graphs and the flight's figures below them. [progress] is only
 * read during layout and drawing, [onCollapsedHeight] reports the height at 0. Not filling its constraints, it takes
 * the height it needs at 1, whatever the progress; given less, all below the identity scrolls. [onExpand], null where
 * the sheet can't rise, and [onCollapse] are the identity's accessibility actions while there is a flight. [peekPx] is
 * the sheet's visible height at rest: at progress 0 the graphs and their time axis shrink to fit it, null or 0 leaves
 * them at their natural size.
 */
@Composable
internal fun HistoryStatsSheetContent(
    view: NativeMapViewModel.HistoryView,
    details: MapAircraftDetails?,
    progress: () -> Float,
    onSeek: (Long) -> Unit,
    onCollapsedHeight: (Int) -> Unit,
    onExpand: (() -> Unit)? = null,
    onCollapse: (() -> Unit)? = null,
    peekPx: Int? = null,
    drag: StatsDragState = rememberStatsDragState(),
    modifier: Modifier = Modifier,
) {
    val currentProgress by rememberUpdatedState(progress)
    val currentOnCollapsedHeight by rememberUpdatedState(onCollapsedHeight)
    val formats = rememberHistoryFormats()
    val dragStart = drag.start
    val at = dragStart?.at ?: view.statsFlight
    val takeOff = if (dragStart != null) dragStart.takeOff else view.statsTakeOff
    val landing = if (dragStart != null) dragStart.landing else view.statsLanding
    val graph = if (dragStart != null) dragStart.graph else view.statsGraph
    val spans = dragStart?.spans ?: view.statsSpans
    val timeline = view.timeline
    val series = at?.flight?.series
    val callsign = remember(timeline, at?.leg) {
        at?.leg?.let { leg -> leg.callsign ?: timeline?.callsignOver(leg.firstAt, leg.lastAt) }
    }
    // Recomposes only when the sheet reaches or leaves full expansion, not every frame of a drag
    val expanded by remember { derivedStateOf { currentProgress() >= 1f } }
    val isExpanded = expanded
    // Collapsed, the peek shows the graphs from their top
    val scroll = rememberScrollState()
    val collapsed by remember { derivedStateOf { currentProgress() <= 0f } }
    LaunchedEffect(collapsed) { if (collapsed) scroll.scrollTo(0) }
    val measurer = rememberTextMeasurer()
    val axisStyle = MaterialTheme.typography.labelSmall
    // Tall enough for the labels at any font scale
    val axisHeight = with(LocalDensity.current) {
        measurer.measure(formats.time.format(LocalTime.NOON), axisStyle).size.height.toDp()
    }
    // MetricGraph's caption, one line at any font scale
    val captionHeight = measurer.measure(
        stringResource(R.string.map_history_stats_altitude),
        MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
    ).size.height
    val graphs = at != null && series != null
    // The graphs' plot height at progress 0, null for the natural one; set while measuring, before the graphs are
    val compactPlot = remember { mutableStateOf<Int?>(null) }

    Layout(
        contents = listOf(
            {
                StatsIdentity(
                    view = view,
                    details = details,
                    callsign = callsign,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        when {
                            at == null -> Unit
                            isExpanded -> onCollapse?.let { action -> collapse { action(); true } }
                            else -> onExpand?.let { action -> expand { action(); true } }
                        }
                    },
                )
            },
            {
                if (at != null && series != null) {
                    Layout(
                        content = {
                            FlightGraphs(
                                view = view,
                                at = at,
                                series = series,
                                spans = spans,
                                graph = graph,
                                progress = progress,
                                axisHeight = axisHeight,
                                compactPlot = { compactPlot.value },
                                captionHeight = captionHeight,
                                formats = formats,
                                onSeek = onSeek,
                                onDrag = { started ->
                                    // Not dragging yet, the live view's ends are those of the flight the drag starts on
                                    drag.start = started?.let {
                                        StatsDragStart(it, view.statsTakeOff, view.statsLanding, view.statsGraph, view.statsSpans)
                                    }
                                },
                            )
                            FlightFigures(
                                view = view,
                                flight = at.flight,
                                takeOff = takeOff,
                                landing = landing,
                                graph = graph,
                                formats = formats,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer { alpha = currentProgress().coerceIn(0f, 1f) },
                            )
                        },
                        modifier = Modifier.verticalScroll(scroll),
                    ) { (graphsMeasurable, figuresMeasurable), constraints ->
                        val children = constraints.copy(minHeight = 0)
                        val graphsPlaceable = graphsMeasurable.measure(children)
                        val figures = figuresMeasurable.measure(children)
                        val figuresGap = 16.dp.roundToPx()
                        // As tall as expanded at any progress, the figures following the graphs: Material3 1.4 anchors the
                        // expanded sheet its height above the bottom, a height that followed the drag would move that anchor
                        val height = statsGraphHeights(1f, axisHeight).total + figuresGap + figures.height
                        layout(constraints.maxWidth, height.coerceAtLeast(constraints.minHeight)) {
                            graphsPlaceable.placeRelative(0, 0)
                            figures.placeRelative(0, graphsPlaceable.height + figuresGap)
                        }
                    }
                } else {
                    Text(
                        text = stringResource(
                            when (view.statsEmpty) {
                                StatsEmpty.LOADING -> R.string.map_history_stats_loading
                                StatsEmpty.NOT_READY -> R.string.map_history_stats_not_ready
                                StatsEmpty.FAILED -> R.string.map_history_stats_failed
                                StatsEmpty.ALLOWANCE -> R.string.map_history_limit_reached
                                StatsEmpty.NOT_ENTITLED -> R.string.map_history_stats_not_entitled
                                StatsEmpty.NO_FLIGHT, null -> R.string.map_history_stats_no_flight
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        ),
        modifier = modifier,
    ) { (identityMeasurables, mainMeasurables), constraints ->
        val width = constraints.maxWidth
        val padH = SheetGlanceDefaults.PadH.roundToPx()
        val padTop = 12.dp.roundToPx()
        val padBottom = 8.dp.roundToPx()
        val gap = 8.dp.roundToPx()
        val inner = (width - 2 * padH).coerceAtLeast(0)

        val identity = identityMeasurables.first().measure(Constraints(maxWidth = inner))
        val mainTop = padTop + identity.height + gap
        val fitted = peekPx?.takeIf { it > 0 }?.let { fittedCompactPlot(it - mainTop - padBottom, axisHeight) }
        if (compactPlot.value != fitted) compactPlot.value = fitted
        val mainMax = when {
            constraints.hasBoundedHeight -> (constraints.maxHeight - mainTop - padBottom).coerceAtLeast(0)
            else -> Constraints.Infinity
        }
        val main = mainMeasurables.first().measure(Constraints(minWidth = inner, maxWidth = inner, maxHeight = mainMax))
        // The graphs' height at progress 0, whatever the progress now
        val collapsedMain = if (graphs) statsGraphHeights(0f, axisHeight).total else main.height
        currentOnCollapsedHeight(mainTop + collapsedMain + padBottom)

        val height = (mainTop + main.height + padBottom).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            identity.placeRelative(padH, padTop)
            main.placeRelative(padH, mainTop)
        }
    }
}

/** [callsign] is the flight's, over its whole range. */
@Composable
private fun StatsIdentity(
    view: NativeMapViewModel.HistoryView,
    details: MapAircraftDetails?,
    callsign: String?,
    modifier: Modifier = Modifier,
) {
    val headline = callsign ?: view.callsign ?: details?.registration ?: view.hex.orEmpty()
    val secondary = listOfNotNull(details?.registration?.takeIf { it != headline }, details?.icaoType).joinToString(" · ")
    Row(modifier = modifier) {
        Text(
            text = headline,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            modifier = Modifier.alignByBaseline(),
        )
        if (secondary.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = secondary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .alignByBaseline()
                    .weight(1f, fill = false),
            )
        }
    }
}

private class StatsGraphHeights(val altitude: Int, val speed: Int, val gap: Int, val axisGap: Int, val axis: Int) {
    val total: Int get() = altitude + gap + speed + axisGap + axis
}

/**
 * [compactPlot]: altitude and speed together at progress 0, split by [compactAltitudePlot] with [plotFloor]; null for
 * their natural heights.
 */
private fun Density.statsGraphHeights(
    progress: Float,
    axisHeight: Dp,
    compactPlot: Int? = null,
    plotFloor: Int = 0,
): StatsGraphHeights {
    val altitudeCompact: Float
    val speedCompact: Float
    if (compactPlot == null) {
        altitudeCompact = ALTITUDE_COMPACT.toPx()
        speedCompact = SPEED_COMPACT.toPx()
    } else {
        val altitude = compactAltitudePlot(compactPlot, plotFloor)
        altitudeCompact = altitude.toFloat()
        speedCompact = (compactPlot - altitude).toFloat()
    }
    return StatsGraphHeights(
        altitude = lerp(altitudeCompact, ALTITUDE_FULL.toPx(), progress).roundToInt(),
        speed = lerp(speedCompact, SPEED_FULL.toPx(), progress).roundToInt(),
        gap = GRAPH_GAP.roundToPx(),
        axisGap = AXIS_GAP.roundToPx(),
        axis = axisHeight.roundToPx(),
    )
}

/**
 * The altitude graph's share of [plot] px at progress 0, the speed graph has the rest: split as their natural heights,
 * 56:40, but each at least [floor] px. Where [plot] can't give both [floor], the split stays 56:40.
 *
 * plot 96, floor 16: 56. plot 64, floor 32: 32. plot 60, floor 32: 35.
 */
internal fun compactAltitudePlot(plot: Int, floor: Int): Int {
    val altitudeShare = ALTITUDE_COMPACT.value / (ALTITUDE_COMPACT.value + SPEED_COMPACT.value)
    val altitude = (plot * altitudeShare).roundToInt()
    return if (plot < 2 * floor) altitude else altitude.coerceIn(floor, plot - floor)
}

/** The plot height at progress 0 that fits the graphs into [available] px, null where their natural heights fit. */
private fun Density.fittedCompactPlot(available: Int, axisHeight: Dp): Int? {
    val natural = statsGraphHeights(0f, axisHeight)
    if (available >= natural.total) return null
    return (available - natural.gap - natural.axisGap - natural.axis).coerceAtLeast(0)
}

/** A graph's y-axis in the shown unit, [factor] of it per canonical unit: from [bottom] up to [scale]'s max. */
private data class GraphAxis(val scale: YScale, val bottom: Double, val factor: Double) {
    /** 0 at [bottom], 1 at the top, for a value in the shown unit. */
    fun fraction(shown: Double): Float = ((shown - bottom) / (scale.max - bottom)).toFloat()

    fun fractionOfCanonical(value: Double): Float = fraction(value * factor)

    fun canonicalAt(fraction: Float): Double = (bottom + fraction * (scale.max - bottom)) / factor

    /** In the shown unit, the steps from [bottom] up. */
    val grid: List<Double>
        get() = generateSequence(ceil(bottom / scale.step) * scale.step) { it + scale.step }
            .takeWhile { it <= scale.max + scale.step / 2 }
            .toList()
}

private fun UnitFormatter.altitudeFactor(): Double = when (aircraftUnits) {
    AircraftUnits.METRIC -> UnitFormatter.METERS_PER_FOOT
    AircraftUnits.AVIATION, AircraftUnits.IMPERIAL -> 1.0
}

private fun UnitFormatter.speedFactor(): Double = when (aircraftUnits) {
    AircraftUnits.AVIATION -> 1.0
    AircraftUnits.METRIC -> UnitFormatter.KMH_PER_KNOT
    AircraftUnits.IMPERIAL -> UnitFormatter.MPH_PER_KNOT
}

/** Down to the lowest altitude where it is below 0, ground is at 0. */
private fun altitudeAxis(series: HistoryFlights.FlightSeries, factor: Double): GraphAxis? {
    val max = series.maxAltitudeFeet ?: return null
    val min = series.minAltitudeFeet ?: 0.0
    return GraphAxis(YScale.of(max * factor), bottom = min(0.0, min * factor), factor = factor)
}

private fun speedAxis(series: HistoryFlights.FlightSeries, factor: Double): GraphAxis? {
    val max = series.maxKnots ?: return null
    return GraphAxis(YScale.of(max * factor), bottom = 0.0, factor = factor)
}

/**
 * Feet at [time], null where the altitude is unknown or there are no points. At a time two pieces share, the known
 * one's: the last altitude before a gap is known there.
 */
internal fun HistoryFlights.FlightSeries.altitudeAt(time: Long): Double? {
    val index = altitude.binarySearch { piece ->
        when {
            piece.to < time -> -1
            piece.from > time -> 1
            else -> 0
        }
    }
    if (index < 0) return null
    var first = index
    while (first > 0 && altitude[first - 1].to >= time) first--
    val piece = (first until altitude.size)
        .asSequence()
        .map { altitude[it] }
        .takeWhile { it.from <= time }
        .firstOrNull { it is AltitudePiece.Known && time <= it.to } as? AltitudePiece.Known
        ?: return null
    if (piece.to == piece.from) return piece.fromFeet
    return piece.fromFeet + (piece.toFeet - piece.fromFeet) * (time - piece.from) / (piece.to - piece.from)
}

internal fun HistoryFlights.FlightSeries.knotsAt(time: Long): Double? {
    val index = speed.binarySearch { piece ->
        when {
            piece.to < time -> -1
            piece.from > time -> 1
            else -> 0
        }
    }
    return speed.getOrNull(index)?.knots
}

/** Pixel positions in a graph over `[start, end]`, the plot [inset] from its top and bottom. */
private class Plot(private val start: Long, end: Long, private val width: Float, height: Float, inset: Float) {
    private val span = (end - start).coerceAtLeast(1).toFloat()
    val top = inset
    val bottom = height - inset

    fun x(time: Long): Float = (time - start) / span * width

    fun y(fraction: Float): Float = bottom - (bottom - top) * fraction

    fun fractionAt(y: Float): Float = (bottom - y) / (bottom - top)
}

/**
 * Altitude and speed over [at]'s range with a time axis below, [spans] shaded, one slider that seeks: a tap or a drag
 * maps its x over the range. [onDrag] gets the [at] a drag starts on and null when it ends; the caller shows that one
 * until then.
 */
@Composable
private fun FlightGraphs(
    view: NativeMapViewModel.HistoryView,
    at: StatsFlight,
    series: HistoryFlights.FlightSeries,
    spans: List<HistoryTimeline.Span>,
    graph: StatsGraph?,
    progress: () -> Float,
    axisHeight: Dp,
    compactPlot: () -> Int?,
    captionHeight: Int,
    formats: HistoryFormats,
    onSeek: (Long) -> Unit,
    onDrag: (StatsFlight?) -> Unit,
) {
    val currentProgress by rememberUpdatedState(progress)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentAt by rememberUpdatedState(at)
    // Leaving mid-drag ends the drag
    DisposableEffect(Unit) { onDispose { currentOnDrag(null) } }
    val units = LocalUnitFormatter.current
    val colors = MaterialTheme.colorScheme
    val start = at.rangeStart
    val end = at.rangeEnd
    // Not at.cursorInRange: during a drag the cursor moves over the range the drag started on
    val cursor = view.cursor.takeIf { it in start until end }

    val altitudeAxis = remember(series, units.aircraftUnits) { altitudeAxis(series, units.altitudeFactor()) }
    val speedAxis = remember(series, units.aircraftUnits) { speedAxis(series, units.speedFactor()) }

    val outside = stringResource(R.string.map_history_stats_outside)
    val unknown = stringResource(R.string.map_history_stats_unknown)
    val altitudeValue = when (cursor) {
        null -> outside
        else -> series.altitudeAt(cursor)?.let { units.altitude(it.roundToInt()).text() } ?: unknown
    }
    val speedValue = when (cursor) {
        null -> outside
        else -> series.knotsAt(cursor)?.let { units.speed(it).text() } ?: unknown
    }
    val altitudeTop = altitudeAxis?.let { units.altitude((it.scale.max / it.factor).roundToInt()).text() }
    val speedTop = speedAxis?.let { units.speed(it.scale.max / it.factor).text() }

    val description = stringResource(R.string.map_history_stats_graphs)
    val acrossDates = remember(start, end, view.zone) {
        Instant.ofEpochMilli(start).atZone(view.zone).toLocalDate() !=
            Instant.ofEpochMilli(maxOf(start, end - 1)).atZone(view.zone).toLocalDate()
    }
    val state = when (cursor) {
        null -> outside
        else -> {
            val local = Instant.ofEpochMilli(cursor).atZone(view.zone)
            // In the hour a clock change repeats, the time alone names two instants
            val time = when {
                view.zone.rules.getValidOffsets(local.toLocalDateTime()).size > 1 -> stringResource(
                    R.string.map_history_stats_time_utc_x,
                    local.format(formats.time),
                    utcOffsetText(local.offset),
                )

                else -> local.format(formats.time)
            }
            when {
                acrossDates -> stringResource(
                    R.string.map_history_stats_graphs_state_date_x,
                    local.format(formats.weekdayDay),
                    time,
                    altitudeValue,
                    speedValue,
                )

                else -> stringResource(R.string.map_history_stats_graphs_state_x, time, altitudeValue, speedValue)
            }
        }
    }
    val graphNote = when (graph) {
        StatsGraph.Loading -> stringResource(R.string.map_history_stats_loading)
        is StatsGraph.NotLoaded -> stringResource(R.string.map_history_stats_not_loaded)
        StatsGraph.Complete, StatsGraph.NotVerifiable, StatsGraph.Mismatch, null -> null
    }
    val stateText = if (graphNote != null) "$state, $graphNote" else state
    val fraction = ((view.cursor - start).toFloat() / (end - start).coerceAtLeast(1)).coerceIn(0f, 1f)

    fun seek(x: Float, width: Int, from: Long, to: Long) {
        if (width <= 0) return
        scrubberSeekTime(x / width, from, to)?.let(currentOnSeek)
    }

    val groundColor = Color(altitudeColor(GROUND_ALTITUDE))
    val hatchColor = colors.onSurfaceVariant.copy(alpha = 0.35f)
    val altitudeLines = remember(series, start, end, altitudeAxis, groundColor, hatchColor) {
        Modifier
            .unknownAltitude(series, start, end, hatchColor)
            .then(altitudeAxis?.let { Modifier.altitudeLines(series, start, end, it, groundColor) } ?: Modifier)
    }
    val lineColor = colors.primary
    val speedLines = remember(series, start, end, speedAxis, lineColor) {
        speedAxis?.let { Modifier.speedLines(series, start, end, it, lineColor) } ?: Modifier
    }

    Layout(
        content = {
            MetricGraph(
                title = stringResource(R.string.map_history_stats_altitude),
                value = altitudeValue,
                topLabel = altitudeTop,
                axis = altitudeAxis,
                start = start,
                end = end,
                spans = spans,
                cursor = cursor,
                lines = altitudeLines,
            )
            MetricGraph(
                title = stringResource(R.string.map_history_stats_speed),
                value = speedValue,
                topLabel = speedTop,
                axis = speedAxis,
                start = start,
                end = end,
                spans = spans,
                cursor = cursor,
                lines = speedLines,
            )
            RangeAxis(start = start, end = end, zone = view.zone, formats = formats)
        },
        modifier = Modifier
            .pointerInput(Unit) {
                detectTapGestures { seek(it.x, size.width, currentAt.rangeStart, currentAt.rangeEnd) }
            }
            .pointerInput(Unit) {
                // The range moves when the cursor crosses into another flight, the drag keeps the one it started on
                var dragged: StatsFlight? = null
                detectHorizontalDragGestures(
                    onDragStart = {
                        val started = currentAt
                        dragged = started
                        currentOnDrag(started)
                        seek(it.x, size.width, started.rangeStart, started.rangeEnd)
                    },
                    onDragEnd = {
                        dragged = null
                        currentOnDrag(null)
                    },
                    onDragCancel = {
                        dragged = null
                        currentOnDrag(null)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val range = dragged ?: currentAt
                        seek(change.position.x, size.width, range.rangeStart, range.rangeEnd)
                    },
                )
            }
            .semantics {
                contentDescription = description
                stateDescription = stateText
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                setProgress { value ->
                    val range = currentAt
                    val time = scrubberSeekTime(value, range.rangeStart, range.rangeEnd) ?: return@setProgress false
                    currentOnSeek(time)
                    true
                }
            },
    ) { measurables, constraints ->
        val heights = statsGraphHeights(currentProgress().coerceIn(0f, 1f), axisHeight, compactPlot(), captionHeight)
        val width = constraints.maxWidth
        val altitude = measurables[0].measure(Constraints.fixed(width, heights.altitude))
        val speed = measurables[1].measure(Constraints.fixed(width, heights.speed))
        val axis = measurables[2].measure(Constraints.fixed(width, heights.axis))
        layout(width, heights.total) {
            altitude.placeRelative(0, 0)
            speed.placeRelative(0, heights.altitude + heights.gap)
            axis.placeRelative(0, heights.total - heights.axis)
        }
    }
}

/**
 * One metric over `[start, end]`: [spans] shaded and the grid drawn each frame, [lines] cached, then the cursor and
 * the labels, see [metricGraphLabelsShown].
 */
@Composable
private fun MetricGraph(
    title: String,
    value: String,
    topLabel: String?,
    axis: GraphAxis?,
    start: Long,
    end: Long,
    spans: List<HistoryTimeline.Span>,
    cursor: Long?,
    lines: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall
    val label = remember(title, value, colors) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = colors.onSurface, fontWeight = FontWeight.Medium)) { append(title) }
            append("  ")
            withStyle(SpanStyle(color = colors.onSurfaceVariant)) { append(value) }
        }
    }
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .drawBehind {
                val plot = Plot(start, end, size.width, size.height, PLOT_INSET.toPx())
                spans.forEach { span ->
                    if (span.end <= start || span.start >= end) return@forEach
                    val left = plot.x(maxOf(span.start, start))
                    val width = (plot.x(minOf(span.end, end)) - left).coerceAtLeast(1f)
                    val color = span.kind.shade(colors)
                    drawRect(color, topLeft = Offset(left, 0f), size = Size(width, size.height))
                    if (span.kind == HistoryTimeline.SpanKind.NOT_RECORDED || span.kind == HistoryTimeline.SpanKind.NOT_LOADED) {
                        hatch(left, 0f, width, size.height, color)
                    }
                }
                val gridColor = colors.outlineVariant
                axis?.grid?.forEach { shown ->
                    val y = plot.y(axis.fraction(shown))
                    drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                }
            }
            .then(lines)
            .drawWithContent {
                drawContent()
                val plot = Plot(start, end, size.width, size.height, PLOT_INSET.toPx())
                if (cursor != null) {
                    val x = plot.x(cursor)
                    drawLine(colors.onSurface, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
                }
                val caption = measurer.measure(label, style)
                if (!metricGraphLabelsShown(ceil(size.height).toInt(), caption.size.height)) return@drawWithContent
                if (topLabel != null) {
                    val text = measurer.measure(topLabel, style.copy(color = colors.onSurfaceVariant))
                    drawText(text, topLeft = Offset(size.width - text.size.width, 0f))
                }
                val pad = 2.dp.toPx()
                drawRect(
                    colors.surfaceContainerLow.copy(alpha = 0.85f),
                    size = Size(caption.size.width + 2 * pad, caption.size.height.toFloat()),
                )
                drawText(caption, topLeft = Offset(pad, 0f))
            },
    )
}

/** [offset] after "UTC": "+2", "-3:30", "" for UTC itself. */
private fun utcOffsetText(offset: ZoneOffset): String {
    val seconds = offset.totalSeconds
    if (seconds == 0) return ""
    val sign = if (seconds < 0) "-" else "+"
    val minutes = abs(seconds) / 60
    val hours = "$sign${minutes / 60}"
    return if (minutes % 60 == 0) hours else "$hours:${(minutes % 60).toString().padStart(2, '0')}"
}

/**
 * A graph [plotHeight] px tall draws its caption and top-scale label only where the caption, [captionHeight] px, fits.
 */
internal fun metricGraphLabelsShown(plotHeight: Int, captionHeight: Int): Boolean = plotHeight >= captionHeight

/** Unknown altitude hatched, also without an altitude axis. Built once per size. */
private fun Modifier.unknownAltitude(
    series: HistoryFlights.FlightSeries,
    start: Long,
    end: Long,
    color: Color,
): Modifier = drawWithCache {
    val plot = Plot(start, end, size.width, size.height, PLOT_INSET.toPx())
    val unknown = Path()
    series.altitude.forEach { piece ->
        if (piece is AltitudePiece.Unknown) unknown.addRect(Rect(plot.x(piece.from), 0f, plot.x(piece.to), size.height))
    }
    val hatchStep = 6.dp.toPx()
    val hatch = Path().apply {
        var x = -size.height
        while (x < size.width) {
            moveTo(x, size.height)
            lineTo(x + size.height, 0f)
            x += hatchStep
        }
    }
    val stroke = Stroke(width = 1.dp.toPx())
    onDrawBehind {
        if (!unknown.isEmpty) clipPath(unknown) { drawPath(hatch, color, style = stroke) }
    }
}

/**
 * The line coloured like the map draws the altitude, a soft fill under it in the colours along it and the ground grey
 * at 0. Built once per size.
 */
private fun Modifier.altitudeLines(
    series: HistoryFlights.FlightSeries,
    start: Long,
    end: Long,
    axis: GraphAxis,
    groundColor: Color,
): Modifier = drawWithCache {
    val plot = Plot(start, end, size.width, size.height, PLOT_INSET.toPx())
    fun y(feet: Double) = plot.y(axis.fractionOfCanonical(feet))
    fun colorOf(feet: Double) = Color(altitudeColor(feet.roundToInt()))
    val zero = y(0.0)
    val line = Path()
    val fill = Path()
    val ground = Path()
    val fillStops = mutableListOf<Pair<Float, Color>>()
    fun addStop(x: Float, feet: Double) {
        val position = (x / size.width).coerceIn(0f, 1f)
        val last = fillStops.lastOrNull()?.first
        if (last == null || position * size.width >= last * size.width + 1f) fillStops += position to colorOf(feet)
    }

    var open = false
    var lastX = 0f
    var lastTo = Long.MIN_VALUE
    fun closeFill() {
        if (open) {
            fill.lineTo(lastX, zero)
            fill.close()
        }
        open = false
    }
    series.altitude.forEach { piece ->
        val x1 = plot.x(piece.from)
        val x2 = plot.x(piece.to)
        when (piece) {
            is AltitudePiece.Known -> {
                if (piece.fromFeet == 0.0 && piece.toFeet == 0.0) {
                    closeFill()
                    ground.moveTo(x1, zero)
                    ground.lineTo(x2, zero)
                } else {
                    if (!open || piece.from != lastTo) {
                        closeFill()
                        line.moveTo(x1, y(piece.fromFeet))
                        fill.moveTo(x1, zero)
                        fill.lineTo(x1, y(piece.fromFeet))
                        addStop(x1, piece.fromFeet)
                        open = true
                    }
                    line.lineTo(x2, y(piece.toFeet))
                    fill.lineTo(x2, y(piece.toFeet))
                    addStop(x2, piece.toFeet)
                    lastX = x2
                }
            }

            is AltitudePiece.Unknown, is AltitudePiece.Gap -> closeFill()
        }
        lastTo = piece.to
    }
    closeFill()

    // From the top down, the colours at the plot's edges and every map colour between them
    val topFeet = axis.canonicalAt(plot.fractionAt(0f))
    val bottomFeet = axis.canonicalAt(plot.fractionAt(size.height))
    val height = size.height
    val lineStops = buildList {
        add(0f to colorOf(topFeet))
        ALTITUDE_COLORS.asReversed().forEach { (feet, color) ->
            val stop = feet.toDouble()
            if (stop > bottomFeet && stop < topFeet) add(y(stop) / height to Color(color))
        }
        add(1f to colorOf(bottomFeet))
    }
    val lineBrush = Brush.verticalGradient(*lineStops.toTypedArray(), startY = 0f, endY = size.height)
    if (fillStops.size == 1) fillStops += fillStops.first()
    val fillBrush = fillStops.takeIf { it.isNotEmpty() }
        ?.let { Brush.horizontalGradient(*it.toTypedArray(), startX = 0f, endX = size.width) }

    val lineStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val groundStroke = Stroke(width = 3.dp.toPx())

    onDrawBehind {
        if (fillBrush != null) drawPath(fill, fillBrush, alpha = 0.25f)
        drawPath(ground, groundColor, style = groundStroke)
        drawPath(line, lineBrush, style = lineStroke)
    }
}

/** A step per speed piece, broken where there is none. Built once per size. */
private fun Modifier.speedLines(
    series: HistoryFlights.FlightSeries,
    start: Long,
    end: Long,
    axis: GraphAxis,
    color: Color,
): Modifier = drawWithCache {
    val plot = Plot(start, end, size.width, size.height, PLOT_INSET.toPx())
    val line = Path()
    var lastTo = Long.MIN_VALUE
    series.speed.forEach { piece ->
        val x1 = plot.x(piece.from)
        val y = plot.y(axis.fractionOfCanonical(piece.knots))
        if (piece.from == lastTo) line.lineTo(x1, y) else line.moveTo(x1, y)
        line.lineTo(plot.x(piece.to), y)
        lastTo = piece.to
    }
    val stroke = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round)
    onDrawBehind { drawPath(line, color, style = stroke) }
}

/** [rangeAxis] over `[start, end)` at the shortest step whose times don't touch, e.g. every 30 min or 2 h. */
@Composable
private fun RangeAxis(start: Long, end: Long, zone: ZoneId, formats: HistoryFormats) {
    val measurer = rememberTextMeasurer()
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.labelSmall
    Canvas(modifier = Modifier.fillMaxSize()) {
        val textStyle = style.copy(color = color)
        val span = (end - start).coerceAtLeast(1)
        val spacing = 8.dp.toPx()
        val widest = measurer.measure(formats.time.format(LocalTime.of(22, 58)), textStyle).size.width + spacing
        val labels = rangeAxis(start, end, zone, rangeAxisStepMinutes(span, size.width, widest))
        val texts = labels.map { label ->
            val time = Instant.ofEpochMilli(label.time).atZone(zone)
            val format = if (label.kind == AxisLabel.Kind.DATE) formats.weekdayDay else formats.time
            measurer.measure(time.format(format), textStyle)
        }
        val slots = labels.mapIndexed { index, label ->
            AxisSlot((label.time - start).toFloat() / span * size.width, texts[index].size.width.toFloat(), label.kind)
        }
        placeRangeAxisLabels(slots, size.width, spacing).forEachIndexed { index, left ->
            if (left != null) drawText(texts[index], topLeft = Offset(left, 0f))
        }
    }
}

/**
 * [flight]'s figures with [takeOff] and [landing], its ends: label and value per row, rows without a value left out.
 * The figures from its positions only where [graph] bears them out.
 */
@Composable
private fun FlightFigures(
    view: NativeMapViewModel.HistoryView,
    flight: HistoryFlights.LegFlight,
    takeOff: StatsEnd?,
    landing: StatsEnd?,
    graph: StatsGraph?,
    formats: HistoryFormats,
    modifier: Modifier = Modifier,
) {
    val units = LocalUnitFormatter.current
    // From the state shown, which a drag holds at the one it started with
    val withheld = when (graph) {
        StatsGraph.Loading -> stringResource(R.string.map_history_stats_loading)
        is StatsGraph.NotLoaded -> stringResource(R.string.map_history_stats_not_loaded)
        StatsGraph.Mismatch -> stringResource(R.string.map_history_stats_not_available)
        StatsGraph.Complete, StatsGraph.NotVerifiable, null -> null
    }
    fun figure(value: String?): String? = withheld ?: value
    val airborneMs = if (takeOff is StatsEnd.Seen && landing is StatsEnd.Seen) landing.time - takeOff.time else null
    val rows = listOfNotNull(
        takeOff?.let { stringResource(R.string.map_history_stats_took_off) to statsEndText(it, view, formats) },
        landing?.let { stringResource(R.string.map_history_stats_landed) to statsEndText(it, view, formats) },
        airborneMs?.let { stringResource(R.string.map_history_stats_airborne) to durationTextCompact(it) },
        figure(flight.distanceMeters?.let { units.distance(it).text() })
            ?.let { stringResource(R.string.map_history_stats_distance) to it },
        figure(flight.highestFeet?.let { units.altitude(it.roundToInt()).text() })
            ?.let { stringResource(R.string.map_history_stats_highest) to it },
        figure(flight.fastestKnots?.let { units.speed(it).text() })
            ?.let { stringResource(R.string.map_history_stats_fastest) to it },
    )
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyMedium
    // Every label on one line, the values line up after the longest
    val labelWidth = with(LocalDensity.current) {
        ((rows.maxOfOrNull { measurer.measure(it.first, style, maxLines = 1, softWrap = false).size.width } ?: 0) + 1).toDp()
    }
    Column(modifier = modifier) {
        Text(
            text = stringResource(R.string.map_history_stats_this_flight),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        rows.forEach { (label, value) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {}
                    .padding(vertical = 5.dp),
            ) {
                Text(
                    text = label,
                    style = style,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(labelWidth),
                )
                Spacer(Modifier.width(16.dp))
                Text(text = value, style = style, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun statsEndText(end: StatsEnd, view: NativeMapViewModel.HistoryView, formats: HistoryFormats): String = when (end) {
    is StatsEnd.Seen -> {
        val time = Instant.ofEpochMilli(end.time).atZone(view.zone)
        val text = time.format(formats.time)
        if (time.toLocalDate() == view.day.date) {
            text
        } else {
            stringResource(R.string.map_history_stats_time_other_day_x, text, time.format(formats.weekday))
        }
    }

    StatsEnd.NotSeen -> stringResource(R.string.map_history_stats_not_seen)
    StatsEnd.NotKept -> stringResource(R.string.map_history_stats_not_kept)
    StatsEnd.InFlight -> stringResource(R.string.map_history_stats_in_flight)
}

private val PREVIEW_ZONE: ZoneId = ZoneId.of("UTC")
private val PREVIEW_DATE: LocalDate = LocalDate.of(2026, 12, 10)

/** Taxis out at 07:00, climbs to 36,000 ft, cruises, descends and taxis in, a point a minute. */
private fun previewStatsView(cursorMinute: Int = 80): NativeMapViewModel.HistoryView {
    val day = ReplayDay.of(PREVIEW_DATE, PREVIEW_ZONE)
    val start = day.start + 7 * ReplayLoad.HOUR_MS
    var lat = 50.0
    val points = (0..150).map { minute ->
        val ground = minute < 10 || minute >= 140
        val feet = when {
            minute < 35 -> (minute - 10) * 1_440.0
            minute < 110 -> 36_000.0
            else -> 36_000.0 - (minute - 110) * 1_200.0
        }
        lat += (if (ground) 15.0 else 420.0) / 3_600.0
        TrailPoint(lat, 8.0, feet.takeIf { !ground }, start + minute * 60_000L, onGround = ground)
    }
    val timeline = HistoryTimeline(
        AircraftHistoryTracks.Track(
            points = points,
            maxGapMs = 300_000L,
            from = day.start,
            until = day.end,
            runs = listOf(HistoryRunSpan(HistoryRunSpan.KIND_CALLSIGN, "DLH4AB", start, start + 150 * 60_000L)),
        ),
        PREVIEW_ZONE,
    )
    val firstAt = start + 10 * 60_000L
    val lastAt = start + 139 * 60_000L
    val leg = FlightLeg(
        firstAt = firstAt,
        lastAt = lastAt,
        pointCount = 130,
        ongoing = false,
        departure = LegEnd(LegEvidence.OBSERVED, firstAt, airport = null),
        arrival = LegEnd(LegEvidence.OBSERVED, lastAt, airport = null),
        censoredStart = false,
        provisional = false,
        callsign = "DLH4AB",
    )
    return HistoryViews(listOf(PREVIEW_DATE), PREVIEW_ZONE, from = day.start, until = day.end).of(
        MapFrames.State(day = PREVIEW_DATE, cursor = start + cursorMinute * 60_000L),
        ReplaySnapshot(mapOf("3C6444" to timeline), ReplayLoad.COMPLETE, highlight = "3C6444", version = 0),
        stats = true,
        legs = StatsLegs.Ready(hex = "3C6444", revision = "preview", cutoff = day.start, legs = listOf(leg)),
    )
}

private val PREVIEW_DETAILS = MapAircraftDetails(hex = "3C6444", registration = "D-AIAB", icaoType = "A20N")

@Composable
private fun StatsPreview(view: NativeMapViewModel.HistoryView, progress: Float) {
    PreviewWrapper {
        HistoryStatsSheetContent(
            view = view,
            details = PREVIEW_DETAILS,
            progress = { progress },
            onSeek = {},
            onCollapsedHeight = {},
        )
    }
}

@Preview2
@Composable
private fun HistoryStatsPeekPreview() = StatsPreview(previewStatsView(), progress = 0f)

@Preview2
@Composable
private fun HistoryStatsExpandedPreview() = StatsPreview(previewStatsView(), progress = 1f)

@Preview2
@Composable
private fun HistoryStatsLoadingPreview() = StatsPreview(
    previewStatsView().copy(statsGraph = StatsGraph.Loading),
    progress = 1f,
)

@Preview2
@Composable
private fun HistoryStatsEmptyPreview() = StatsPreview(previewStatsView().copy(statsFlight = null), progress = 0f)
