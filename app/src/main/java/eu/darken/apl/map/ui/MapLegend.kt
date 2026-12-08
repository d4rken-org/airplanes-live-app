package eu.darken.apl.map.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import eu.darken.apl.R
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.text

internal const val MAP_LEGEND_MILITARY_TAG = "map_legend_military"
internal const val MAP_LEGEND_WATCHED_TAG = "map_legend_watched"
internal const val MAP_LEGEND_WATCHED_AREA_TAG = "map_legend_watched_area"

private const val DIMMED_ALPHA = 0.38f
private val SAMPLE_WIDTH = 40.dp
private val SAMPLE_HEIGHT = 20.dp
private val SAMPLE_GAP = 12.dp
private val LINE_SAMPLE_WIDTH = 36.dp
private val SCALE_BAR_WIDTH = 12.dp
private val SCALE_LABEL_MIN_HEIGHT = 20.dp
private val SCALE_LABEL_GAP = 4.dp

/** The altitude scale as (feet, colour), highest first. The ground colour has its own swatch. */
internal fun altitudeLegendStops(): List<Pair<Int, Int>> =
    ALTITUDE_COLORS.filter { it.first != GROUND_ALTITUDE }.reversed()

internal fun altitudeLegendGroundColor(): Int = altitudeColor(GROUND_ALTITUDE)

@Composable
internal fun MapLegendDialog(
    militaryHighlight: Boolean,
    watchHighlight: Boolean,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.map_legend_title)) },
        text = {
            MapLegendContent(
                militaryHighlight = militaryHighlight,
                watchHighlight = watchHighlight,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close_action)) }
        },
    )
}

/** Entries whose map option is off are dimmed and say so. */
@Composable
internal fun MapLegendContent(
    militaryHighlight: Boolean,
    watchHighlight: Boolean,
    modifier: Modifier = Modifier,
) {
    val militaryOff = stringResource(
        R.string.map_legend_switch_off_x,
        stringResource(R.string.map_control_military_highlight),
    )
    val watchOff = stringResource(
        R.string.map_legend_switch_off_x,
        stringResource(R.string.map_control_watch_highlight),
    )
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AltitudeEntry()
        LegendEntry(
            title = stringResource(R.string.map_legend_military_title),
            text = stringResource(R.string.map_legend_military_text),
            note = militaryOff.takeUnless { militaryHighlight },
            modifier = Modifier.testTag(MAP_LEGEND_MILITARY_TAG),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_map_military_badge),
                contentDescription = null,
                modifier = Modifier.size(SAMPLE_HEIGHT),
            )
        }
        LegendEntry(
            title = stringResource(R.string.map_legend_watched_title),
            text = stringResource(R.string.map_legend_watched_text),
            note = watchOff.takeUnless { watchHighlight },
            modifier = Modifier.testTag(MAP_LEGEND_WATCHED_TAG),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_map_watch_badge),
                contentDescription = null,
                modifier = Modifier.size(SAMPLE_HEIGHT),
            )
        }
        LegendEntry(
            title = stringResource(R.string.map_legend_flown_path_title),
            text = stringResource(R.string.map_legend_flown_path_text),
        ) { FlownPathSample() }
        LegendEntry(
            title = stringResource(R.string.map_legend_no_reception_title),
            text = stringResource(R.string.map_legend_no_reception_text),
        ) { NoReceptionSample() }
        LegendEntry(
            title = stringResource(R.string.map_legend_watched_area_title),
            text = stringResource(R.string.map_legend_watched_area_text),
            note = watchOff.takeUnless { watchHighlight },
            modifier = Modifier.testTag(MAP_LEGEND_WATCHED_AREA_TAG),
        ) { WatchedAreaSample() }
    }
}

@Composable
private fun LegendEntry(
    title: String,
    text: String,
    note: String? = null,
    modifier: Modifier = Modifier,
    sample: @Composable BoxScope.() -> Unit,
) {
    val contentAlpha = if (note != null) DIMMED_ALPHA else 1f
    Row(modifier = modifier) {
        Box(
            modifier = Modifier
                .width(SAMPLE_WIDTH)
                .height(SAMPLE_HEIGHT)
                .alpha(contentAlpha),
            contentAlignment = Alignment.Center,
            content = sample,
        )
        Spacer(Modifier.width(SAMPLE_GAP))
        Column(modifier = Modifier.weight(1f)) {
            Column(Modifier.alpha(contentAlpha)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            if (note != null) {
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun AltitudeEntry() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LegendEntry(
            title = stringResource(R.string.map_legend_altitude_title),
            text = stringResource(R.string.map_legend_altitude_text),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_map_aircraft),
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color(altitudeColor(20_000))),
                modifier = Modifier.size(SAMPLE_HEIGHT),
            )
        }
        AltitudeScale()
        GroundRow()
    }
}

/**
 * Labels may wrap, and every label gets the height of the tallest so the colours stay evenly spaced. The bar's colours
 * and ticks sit at the label centres, so each label stays level with its colour at any font size.
 */
@Composable
private fun AltitudeScale() {
    val formatter = LocalUnitFormatter.current
    val stops = altitudeLegendStops()
    val labels = stops.mapIndexed { index, (feet, _) ->
        val altitude = formatter.altitude(feet).text()
        if (index == 0) stringResource(R.string.map_legend_altitude_and_above_x, altitude) else altitude
    }
    val colors = stops.map { Color(it.second) }
    val labelStyle = MaterialTheme.typography.bodySmall
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    SubcomposeLayout { constraints ->
        val sampleWidth = SAMPLE_WIDTH.roundToPx()
        val labelX = sampleWidth + SAMPLE_GAP.roundToPx()
        val gap = SCALE_LABEL_GAP.roundToPx()
        val labelConstraints = Constraints(
            maxWidth = if (constraints.hasBoundedWidth) {
                (constraints.maxWidth - labelX).coerceAtLeast(0)
            } else {
                Constraints.Infinity
            },
        )
        val rows = subcompose("labels") {
            labels.forEach { label ->
                Box(
                    modifier = Modifier.heightIn(min = SCALE_LABEL_MIN_HEIGHT),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(text = label, style = labelStyle, color = labelColor)
                }
            }
        }.map { it.measure(labelConstraints) }
        val slotHeight = rows.maxOf { it.height }
        val slotTops = rows.indices.map { index -> index * (slotHeight + gap) }
        val height = (rows.size * slotHeight + (rows.size - 1) * gap).coerceAtLeast(0)
        val centers = slotTops.map { top -> top + slotHeight / 2f }
        val bar = subcompose("bar") { AltitudeBar(colors, centers, labelColor) }
            .single()
            .measure(Constraints.fixed(sampleWidth, height))
        val width = (labelX + (rows.maxOfOrNull { it.width } ?: 0)).coerceIn(constraints.minWidth, constraints.maxWidth)
        layout(width, height) {
            bar.place(0, 0)
            rows.forEachIndexed { index, row -> row.place(labelX, slotTops[index] + (slotHeight - row.height) / 2) }
        }
    }
}

/** [colors] top to bottom, each at the matching y of [centers]. */
@Composable
private fun AltitudeBar(colors: List<Color>, centers: List<Float>, tickColor: Color) {
    Canvas(Modifier) {
        if (centers.isEmpty()) return@Canvas
        val barWidth = SCALE_BAR_WIDTH.toPx()
        val radius = barWidth / 2
        val left = (size.width - barWidth) / 2
        val first = centers.first()
        val last = centers.last()
        val brush = if (last > first) {
            Brush.verticalGradient(
                colorStops = centers.mapIndexed { index, y -> (y - first) / (last - first) to colors[index] }
                    .toTypedArray(),
                startY = first,
                endY = last,
            )
        } else {
            SolidColor(colors.first())
        }
        drawRoundRect(
            brush = brush,
            topLeft = Offset(left, first - radius),
            size = Size(barWidth, last - first + barWidth),
            cornerRadius = CornerRadius(radius, radius),
        )
        centers.forEach { y ->
            drawLine(
                color = tickColor,
                start = Offset(left + barWidth + 2.dp.toPx(), y),
                end = Offset(size.width, y),
                strokeWidth = 1.dp.toPx(),
            )
        }
    }
}

@Composable
private fun GroundRow() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(SAMPLE_WIDTH), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(SCALE_BAR_WIDTH)
                    .background(Color(altitudeLegendGroundColor()), RoundedCornerShape(3.dp)),
            )
        }
        Spacer(Modifier.width(SAMPLE_GAP))
        Text(
            text = stringResource(R.string.map_legend_altitude_ground),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FlownPathSample() {
    Canvas(Modifier.size(width = LINE_SAMPLE_WIDTH, height = SAMPLE_HEIGHT)) {
        val stroke = TRAIL_LINE_WIDTH.dp.toPx()
        val path = Path().apply {
            moveTo(stroke, size.height - stroke)
            cubicTo(
                size.width * 0.45f, size.height - stroke,
                size.width * 0.55f, stroke,
                size.width - stroke, stroke,
            )
        }
        drawPath(
            path = path,
            brush = Brush.horizontalGradient(
                listOf(Color(altitudeColor(2_000)), Color(altitudeColor(10_000)), Color(altitudeColor(25_000))),
            ),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun NoReceptionSample() {
    Canvas(Modifier.size(width = LINE_SAMPLE_WIDTH, height = SAMPLE_HEIGHT)) {
        val y = size.height / 2
        drawLine(
            color = Color(altitudeColor(GROUND_ALTITUDE)).copy(alpha = GAP_OPACITY),
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = GAP_LINE_WIDTH.dp.toPx(),
            cap = StrokeCap.Butt,
            pathEffect = PathEffect.dashPathEffect(
                dashIntervalsDp(GAP_DASH, GAP_LINE_WIDTH).map { it.dp.toPx() }.toFloatArray(),
            ),
        )
    }
}

@Composable
private fun WatchedAreaSample() {
    val zoneColor = Color(WATCH_ZONE_COLOR)
    Canvas(Modifier.size(width = LINE_SAMPLE_WIDTH, height = SAMPLE_HEIGHT)) {
        val center = Offset(size.width / 2, size.height / 2)
        val radius = size.height / 2 - 1.dp.toPx()
        drawCircle(zoneColor.copy(alpha = WATCH_ZONE_FILL_OPACITY), radius, center)
        drawCircle(
            color = zoneColor,
            radius = radius,
            center = center,
            style = Stroke(
                width = WATCH_ZONE_OUTLINE_WIDTH.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(
                    dashIntervalsDp(WATCH_ZONE_DASH, WATCH_ZONE_OUTLINE_WIDTH).map { it.dp.toPx() }.toFloatArray(),
                ),
            ),
        )
        val dotRadius = WATCH_ZONE_CENTER_RADIUS.dp.toPx()
        drawCircle(Color.White, dotRadius + WATCH_ZONE_CENTER_STROKE_WIDTH.dp.toPx(), center)
        drawCircle(zoneColor, dotRadius, center)
    }
}
