package eu.darken.apl.map.ui

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import eu.darken.apl.R
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.time.bestDateTimeFormatter
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.text
import eu.darken.apl.map.core.AircraftShapes
import eu.darken.apl.map.core.overlay.OverlaySpec
import eu.darken.apl.server.api.OverlayDto
import java.time.Instant
import java.time.ZoneId

internal const val MAP_LEGEND_UNKNOWN_AIRCRAFT_TAG = "map_legend_unknown_aircraft"
internal const val MAP_LEGEND_MILITARY_TAG = "map_legend_military"
internal const val MAP_LEGEND_WATCHED_TAG = "map_legend_watched"
internal const val MAP_LEGEND_WATCHED_AREA_TAG = "map_legend_watched_area"
internal const val MAP_LEGEND_WIND_TAG = "map_legend_wind"
internal const val MAP_LEGEND_PREDICTED_PATH_TAG = "map_legend_predicted_path"
internal const val MAP_LEGEND_SIGMETS_TAG = "map_legend_sigmets"

private const val DIMMED_ALPHA = 0.38f
private val SAMPLE_WIDTH = 40.dp
private val SAMPLE_HEIGHT = 20.dp
private val SAMPLE_GAP = 12.dp
private val LINE_SAMPLE_WIDTH = 36.dp
private val SCALE_BAR_WIDTH = 12.dp
private val SCALE_LABEL_MIN_HEIGHT = 20.dp
private val SCALE_LABEL_GAP = 4.dp
private val WIND_KEY_KNOTS = listOf(0, 5, 10, 50)
private val WIND_KEY_SAMPLE_SIZE = 32.dp
private val JET_SWATCH_WIDTH = 24.dp
private val SIGMET_OUTLINE_WIDTH = 1.5.dp

/** The altitude scale as (feet, colour), highest first. The ground colour has its own swatch. */
internal fun altitudeLegendStops(): List<Pair<Int, Int>> =
    ALTITUDE_COLORS.filter { it.first != GROUND_ALTITUDE }.reversed()

internal fun altitudeLegendGroundColor(): Int = altitudeColor(GROUND_ALTITUDE)

/** [wind] while its barbs are drawn on the live map. */
internal fun drawnWind(
    wind: NativeMapViewModel.WindInfo?,
    drawn: List<OverlaySpec>,
    inHistory: Boolean,
): NativeMapViewModel.WindInfo? = wind.takeIf { !inHistory && drawn.any { spec -> spec.drawing is OverlaySpec.Wind } }

/** Only wind barbs on the live map get explained; without a forecast time there are none to explain. */
internal fun legendWind(
    wind: NativeMapViewModel.WindInfo?,
    drawn: List<OverlaySpec>,
    inHistory: Boolean,
): NativeMapViewModel.WindInfo? = drawnWind(wind, drawn, inHistory)?.takeIf { it.validTime != null }

/** [sigmets] while the SIGMETs overlay is drawn on the live map. */
internal fun legendSigmets(
    sigmets: NativeMapViewModel.SigmetInfo?,
    drawn: List<OverlaySpec>,
    inHistory: Boolean,
): NativeMapViewModel.SigmetInfo? =
    sigmets.takeIf { !inHistory && drawn.any { spec -> spec.id == OverlayDto.ID_SIGMETS } }

/** A SIGMET swatch as the map draws the area. [fill] is null without a fill opacity. */
internal data class SigmetSwatchColors(val outline: Color, val fill: Color?)

/** Null for a malformed [color]: it comes from the server, and the swatch then stays empty. */
internal fun sigmetSwatchColors(color: String, fillOpacity: Double?): SigmetSwatchColors? {
    val outline = runCatching { Color(color.toColorInt()) }.getOrNull()?.copy(alpha = 1f) ?: return null
    return SigmetSwatchColors(
        outline = outline,
        fill = fillOpacity?.let { outline.copy(alpha = it.toFloat().coerceIn(0f, 1f)) },
    )
}

@StringRes
private fun sigmetHazardName(id: String): Int? = when (id) {
    "ts" -> R.string.map_legend_sigmets_hazard_ts
    "turb" -> R.string.map_legend_sigmets_hazard_turb
    "ice" -> R.string.map_legend_sigmets_hazard_ice
    "va" -> R.string.map_legend_sigmets_hazard_va
    "mtw" -> R.string.map_legend_sigmets_hazard_mtw
    "tc" -> R.string.map_legend_sigmets_hazard_tc
    "dust" -> R.string.map_legend_sigmets_hazard_dust
    else -> null
}

@Composable
internal fun MapLegendDialog(
    militaryHighlight: Boolean,
    watchHighlight: Boolean,
    onDismiss: () -> Unit,
    wind: NativeMapViewModel.WindInfo? = null,
    predictedPath: Boolean = false,
    sigmets: NativeMapViewModel.SigmetInfo? = null,
    shapes: AircraftShapes? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.map_legend_title)) },
        text = {
            MapLegendContent(
                militaryHighlight = militaryHighlight,
                watchHighlight = watchHighlight,
                wind = wind,
                predictedPath = predictedPath,
                sigmets = sigmets,
                shapes = shapes,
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
    wind: NativeMapViewModel.WindInfo? = null,
    predictedPath: Boolean = false,
    sigmets: NativeMapViewModel.SigmetInfo? = null,
    shapes: AircraftShapes? = null,
    modifier: Modifier = Modifier,
) {
    val unknownKind = rememberUnknownKindSilhouette(shapes)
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
        if (unknownKind != null) {
            LegendEntry(
                title = stringResource(R.string.map_legend_unknown_aircraft_title),
                text = stringResource(R.string.map_legend_unknown_aircraft_text),
                modifier = Modifier.testTag(MAP_LEGEND_UNKNOWN_AIRCRAFT_TAG),
            ) {
                Image(
                    bitmap = unknownKind,
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color(altitudeColor(20_000))),
                    modifier = Modifier.size(SAMPLE_HEIGHT),
                )
            }
        }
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
            title = stringResource(R.string.map_legend_predicted_path_title),
            text = stringResource(R.string.map_legend_predicted_path_text),
            note = stringResource(
                R.string.map_legend_switch_off_x,
                stringResource(R.string.map_control_predicted_path),
            ).takeUnless { predictedPath },
            modifier = Modifier.testTag(MAP_LEGEND_PREDICTED_PATH_TAG),
        ) { PredictedPathSample() }
        LegendEntry(
            title = stringResource(R.string.map_legend_watched_area_title),
            text = stringResource(R.string.map_legend_watched_area_text),
            note = watchOff.takeUnless { watchHighlight },
            modifier = Modifier.testTag(MAP_LEGEND_WATCHED_AREA_TAG),
        ) { WatchedAreaSample() }
        if (wind != null) WindEntry(wind, Modifier.testTag(MAP_LEGEND_WIND_TAG))
        if (sigmets != null) SigmetEntry(sigmets, Modifier.testTag(MAP_LEGEND_SIGMETS_TAG))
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

/** Null without the shape or when it can't be drawn. */
@Composable
private fun rememberUnknownKindSilhouette(shapes: AircraftShapes?): ImageBitmap? {
    val shape = shapes?.shapes?.get(AircraftShapes.UNKNOWN_KIND.shape)
    val density = LocalDensity.current.density
    return remember(shape, density) {
        shape?.let {
            try {
                renderShapeSilhouette(it, density).asImageBitmap()
            } catch (e: RuntimeException) {
                log(TAG) { "Shape ${AircraftShapes.UNKNOWN_KIND.shape} could not be drawn: $e" }
                null
            }
        }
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

/** The barb key spans the whole width: at large font sizes its four labels don't fit beside a sample column. */
@Composable
private fun WindEntry(wind: NativeMapViewModel.WindInfo, modifier: Modifier = Modifier) {
    val textIndent = Modifier.padding(start = SAMPLE_WIDTH + SAMPLE_GAP)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LegendEntry(
            title = stringResource(R.string.map_legend_wind_title),
            text = stringResource(R.string.map_legend_wind_text),
        ) {}
        Text(
            text = stringResource(R.string.map_legend_wind_levels),
            style = MaterialTheme.typography.bodyMedium,
            modifier = textIndent,
        )
        WindBarbKey()
        Column(textIndent) {
            Text(stringResource(R.string.map_legend_wind_jet_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.map_legend_wind_jet_text), style = MaterialTheme.typography.bodyMedium)
        }
        wind.bands.forEachIndexed { index, band ->
            val upper = wind.bands.getOrNull(index + 1)?.minKt
            val label = if (upper != null) {
                stringResource(R.string.map_legend_wind_jet_band_x_y, band.minKt, upper)
            } else {
                stringResource(R.string.map_legend_wind_jet_band_from_x, band.minKt)
            }
            JetBandRow(band, label)
        }
        Column(textIndent) {
            wind.validTime?.let { validTime ->
                Text(
                    text = stringResource(R.string.map_legend_wind_valid_x, forecastTime(validTime)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                text = stringResource(R.string.map_legend_wind_disclaimer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun forecastTime(validTime: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    return remember(validTime, locale, is24Hour) {
        bestDateTimeFormatter(locale, if (is24Hour) "EEEMMMdHm" else "EEEMMMdhm")
            .format(Instant.ofEpochMilli(validTime).atZone(ZoneId.systemDefault()))
    }
}

/** A barb image is square and mostly padding around its station, so it is scaled into a fixed box. */
@Composable
private fun WindBarbKey() {
    val density = LocalDensity.current.density
    val barbs = remember(density) {
        WIND_KEY_KNOTS.map { WindBarbs.barb(it, density, southern = false).asImageBitmap() }
    }
    val tint = ColorFilter.tint(MaterialTheme.colorScheme.onSurface)
    Row(modifier = Modifier.fillMaxWidth()) {
        WIND_KEY_KNOTS.forEachIndexed { index, knots ->
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    bitmap = barbs[index],
                    contentDescription = null,
                    colorFilter = tint,
                    modifier = Modifier.size(WIND_KEY_SAMPLE_SIZE),
                )
                Text(
                    text = if (knots == 0) {
                        stringResource(R.string.map_legend_wind_calm)
                    } else {
                        stringResource(R.string.map_legend_wind_knots_x, knots)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun JetBandRow(band: NativeMapViewModel.WindBand, label: String) {
    // The colour comes from the server, a malformed one leaves the swatch empty
    val color = remember(band.color, band.opacity) {
        runCatching { Color(band.color.toColorInt()) }.getOrNull()
            ?.copy(alpha = band.opacity.toFloat().coerceIn(0f, 1f))
            ?: Color.Transparent
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(SAMPLE_WIDTH), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(width = JET_SWATCH_WIDTH, height = SCALE_BAR_WIDTH)
                    .background(color, RoundedCornerShape(3.dp)),
            )
        }
        Spacer(Modifier.width(SAMPLE_GAP))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SigmetEntry(sigmets: NativeMapViewModel.SigmetInfo, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LegendEntry(
            title = stringResource(R.string.map_legend_sigmets_title),
            text = stringResource(R.string.map_legend_sigmets_text),
        ) {}
        sigmets.items.forEach { item ->
            val name = sigmetHazardName(item.id)?.let { stringResource(it) } ?: item.title?.takeIf { it.isNotBlank() }
            if (name != null) SigmetHazardRow(item.color, sigmets.fillOpacity, name)
        }
        Column(Modifier.padding(start = SAMPLE_WIDTH + SAMPLE_GAP)) {
            Text(
                text = stringResource(R.string.map_legend_sigmets_validity),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.map_legend_sigmets_disclaimer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun SigmetHazardRow(color: String, fillOpacity: Double?, name: String) {
    val colors = remember(color, fillOpacity) { sigmetSwatchColors(color, fillOpacity) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(SAMPLE_WIDTH), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(width = JET_SWATCH_WIDTH, height = SCALE_BAR_WIDTH)) {
                if (colors == null) return@Canvas
                colors.fill?.let { drawRect(it) }
                val stroke = SIGMET_OUTLINE_WIDTH.toPx()
                drawRect(
                    color = colors.outline,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(width = stroke),
                )
            }
        }
        Spacer(Modifier.width(SAMPLE_GAP))
        Text(
            text = name,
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
private fun PredictedPathSample() {
    val color = Color(PREDICTED_PATH_COLOR)
    Canvas(Modifier.size(width = LINE_SAMPLE_WIDTH, height = SAMPLE_HEIGHT)) {
        val y = size.height / 2
        val dotRadius = PREDICTED_PATH_WIDTH.dp.toPx() / 2
        val step = dashIntervalsDp(PREDICTED_PATH_DASH, PREDICTED_PATH_WIDTH).sum().dp.toPx()
        val endRadius = PREDICTED_END_RADIUS.dp.toPx()
        // The stroke lies outside the marker's radius, as on the map
        val endOuter = endRadius + PREDICTED_END_STROKE_WIDTH.dp.toPx()
        val end = Offset(size.width - endOuter, y)
        var x = dotRadius
        while (x < end.x) {
            drawCircle(color.copy(alpha = PREDICTED_PATH_OPACITY), dotRadius, Offset(x, y))
            x += step
        }
        drawCircle(color, endOuter, end)
        drawCircle(Color.White, endRadius, end)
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

private val TAG = logTag("Map", "Legend")
