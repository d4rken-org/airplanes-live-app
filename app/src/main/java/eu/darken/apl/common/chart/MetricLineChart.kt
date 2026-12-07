package eu.darken.apl.common.chart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberAxisGuidelineComponent
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberAxisLabelComponent
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberBottom
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberStart
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoScrollState
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoZoomState
import com.patrykandpatrick.vico.compose.common.ProvideVicoTheme
import com.patrykandpatrick.vico.compose.common.fill
import com.patrykandpatrick.vico.compose.common.shader.verticalGradient
import com.patrykandpatrick.vico.compose.m3.common.rememberM3VicoTheme
import com.patrykandpatrick.vico.core.cartesian.Zoom
import com.patrykandpatrick.vico.core.cartesian.axis.BaseAxis
import com.patrykandpatrick.vico.core.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.core.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.core.cartesian.data.CartesianChartModel
import com.patrykandpatrick.vico.core.cartesian.data.CartesianLayerRangeProvider
import com.patrykandpatrick.vico.core.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.core.cartesian.data.LineCartesianLayerModel
import com.patrykandpatrick.vico.core.cartesian.layer.LineCartesianLayer
import com.patrykandpatrick.vico.core.common.shader.ShaderProvider
import com.patrykandpatrick.vico.core.common.shape.Shape
import eu.darken.apl.R
import eu.darken.apl.common.time.bestDateTimeFormatter
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToLong

/** The time span several charts share, e.g. a feeder history's oldest to newest hour. */
data class ChartWindow(val start: Instant, val end: Instant)

/**
 * A metric over [window], one point per hour. [scale] defaults to the data's peak. The latest value, formatted by
 * [formatLatest], is only shown when the last point is at the window's end.
 */
@Composable
fun MetricLineChart(
    title: String,
    data: List<ChartPoint>,
    window: ChartWindow?,
    lineColor: Color,
    formatLatest: (Double, Locale) -> String,
    modifier: Modifier = Modifier,
    scale: YScale? = null,
    startAxisSize: BaseAxis.Size = BaseAxis.Size.Auto(),
    noDataText: String = stringResource(R.string.feeder_chart_no_data),
) {
    val locale = LocalConfiguration.current.locales[0]
    val fontScale = LocalDensity.current.fontScale
    val plotWindow = window?.takeIf { data.size >= 2 && it.end > it.start }
    val latest = plotWindow
        ?.takeIf { data.last().timestamp == it.end }
        ?.let { formatLatest(data.last().value, locale) }

    Column(modifier = modifier) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            if (latest != null) {
                Text(
                    text = latest,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }

        if (plotWindow == null) {
            Text(
                text = noDataText,
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            MetricPlot(
                data = data,
                window = plotWindow,
                scale = scale,
                lineColor = lineColor,
                startAxisSize = startAxisSize,
                locale = locale,
                // The y labels are sp: a fixed 96dp fits four of them only at the default font scale, and with less
                // room Vico 2.1.2 widens the step and drops the top label.
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .height(96.dp * fontScale.coerceAtLeast(1f)),
            )
        }
    }
}

@Composable
private fun MetricPlot(
    data: List<ChartPoint>,
    window: ChartWindow,
    scale: YScale?,
    lineColor: Color,
    startAxisSize: BaseAxis.Size,
    locale: Locale,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val zone = ZoneId.systemDefault()

    val yScale = remember(data, scale) { scale ?: YScale.of(data.maxOf { it.value }) }
    val model = remember(data, window) {
        CartesianChartModel(
            LineCartesianLayerModel.build {
                series(x = data.map { window.hoursTo(it.timestamp) }, y = data.map { it.value })
            }
        )
    }
    val rangeProvider = remember(window, yScale) {
        CartesianLayerRangeProvider.fixed(
            minX = 0.0,
            maxX = window.hoursTo(window.end),
            minY = 0.0,
            maxY = yScale.max,
        )
    }

    val startLabel = rememberAxisLabelComponent(color = colors.onSurfaceVariant)
    val startFormatter = remember(locale) { CartesianValueFormatter { _, y, _ -> formatAxisValue(y, locale) } }
    val startPlacer = remember(yScale) { VerticalAxis.ItemPlacer.step({ yScale.step }) }

    val dateFormatter = remember(locale, zone) { bestDateTimeFormatter(locale, "MMMd").withZone(zone) }
    val dayLabel = remember(window, dateFormatter) {
        { x: Double -> dateFormatter.format(window.start.plusMillis((x * MILLIS_PER_HOUR).roundToLong())) }
    }
    val bottomLabel = rememberAxisLabelComponent(color = colors.onSurfaceVariant)
    val bottomFormatter = remember(dayLabel) { CartesianValueFormatter { _, x, _ -> dayLabel(x) } }
    val bottomPlacer = remember(window, zone, bottomLabel, dayLabel) {
        DayLabelPlacer(
            candidates = dayStartCandidates(window.start, window.end, zone),
            label = bottomLabel,
            text = dayLabel,
            policy = DayLabelPolicy.FIT_BOTH_EDGES,
        )
    }
    val xStep = remember { { _: CartesianChartModel -> 1.0 } }

    ProvideVicoTheme(rememberM3VicoTheme()) {
        CartesianChartHost(
            chart = rememberCartesianChart(
                rememberLineCartesianLayer(
                    lineProvider = LineCartesianLayer.LineProvider.series(
                        LineCartesianLayer.rememberLine(
                            fill = LineCartesianLayer.LineFill.single(fill(lineColor)),
                            areaFill = LineCartesianLayer.AreaFill.single(
                                fill(
                                    ShaderProvider.verticalGradient(
                                        arrayOf(lineColor.copy(alpha = 0.3f), Color.Transparent)
                                    )
                                )
                            ),
                        )
                    ),
                    rangeProvider = rangeProvider,
                ),
                startAxis = VerticalAxis.rememberStart(
                    label = startLabel,
                    line = null,
                    tick = null,
                    tickLength = 0.dp,
                    guideline = rememberAxisGuidelineComponent(
                        fill = fill(colors.outlineVariant),
                        shape = Shape.Rectangle,
                    ),
                    valueFormatter = startFormatter,
                    itemPlacer = startPlacer,
                    size = startAxisSize,
                ),
                bottomAxis = HorizontalAxis.rememberBottom(
                    label = bottomLabel,
                    line = null,
                    tick = null,
                    tickLength = 0.dp,
                    valueFormatter = bottomFormatter,
                    guideline = null,
                    itemPlacer = bottomPlacer,
                ),
                getXStep = xStep,
            ),
            model = model,
            modifier = modifier,
            scrollState = rememberVicoScrollState(scrollEnabled = false),
            zoomState = rememberVicoZoomState(
                zoomEnabled = false,
                initialZoom = remember { Zoom.Content },
                minZoom = remember { Zoom.Content },
                maxZoom = remember { Zoom.Content },
            ),
        )
    }
}

private fun ChartWindow.hoursTo(instant: Instant): Double =
    Duration.between(start, instant).toMillis() / MILLIS_PER_HOUR

private const val MILLIS_PER_HOUR = 3_600_000.0
