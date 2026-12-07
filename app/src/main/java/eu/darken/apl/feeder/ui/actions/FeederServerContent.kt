package eu.darken.apl.feeder.ui.actions

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.patrykandpatrick.vico.core.cartesian.axis.BaseAxis
import eu.darken.apl.R
import eu.darken.apl.common.chart.ChartPoint
import eu.darken.apl.common.chart.ChartState
import eu.darken.apl.common.chart.ChartWindow
import eu.darken.apl.common.chart.MetricLineChart
import eu.darken.apl.common.chart.YScale
import eu.darken.apl.common.chart.formatAxisValue
import eu.darken.apl.common.chart.formatValueWithDecimalBelowTen
import eu.darken.apl.common.chart.formatWholeValue
import eu.darken.apl.feeder.core.Feeder
import eu.darken.apl.feeder.core.server.feederCheckNameRes
import eu.darken.apl.feeder.core.server.feederProblemNameRes
import eu.darken.apl.feeder.ui.feederStatusText
import java.util.Locale
import kotlin.math.roundToInt

/** What the server reports about [feeder]; without server monitoring only that it is unavailable. */
@Composable
fun FeederServerSection(
    feeder: Feeder,
    sampleIntervalSeconds: Int?,
    modifier: Modifier = Modifier,
) {
    val entry = feeder.server?.entry
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.feeder_server_section_label),
            style = MaterialTheme.typography.labelLarge,
        )
        Spacer(Modifier.height(4.dp))
        Text(text = feederStatusText(feeder), style = MaterialTheme.typography.bodyMedium)

        entry?.problems.orEmpty()
            .map { stringResource(feederProblemNameRes(it)) }
            .distinct()
            .forEach { name ->
                Text(
                    text = name.replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

        val uncheckedNames = entry?.insufficientEvidence.orEmpty()
            .map { stringResource(feederCheckNameRes(it)) }
            .distinct()
        if (uncheckedNames.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.feeder_server_insufficient_evidence_x,
                    uncheckedNames.joinToString(stringResource(R.string.common_list_separator)),
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }

        sampleIntervalSeconds?.takeIf { it > 0 }?.let { seconds ->
            val minutes = (seconds / 60).coerceAtLeast(1)
            Text(
                text = pluralStringResource(R.plurals.feeder_server_sample_interval_x, minutes, minutes),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** The sheet's charts from the server's hourly history. */
@Composable
fun FeederServerChartsSection(
    charts: FeederServerCharts,
    modifier: Modifier = Modifier,
) {
    val locale = LocalConfiguration.current.locales[0]
    val rateScale = remember(charts.messageRate) { charts.messageRate.yScale() }
    val peersScale = remember(charts.mlatPeers) { charts.mlatPeers.yScale() }
    val outlierScale = remember(charts.mlatOutlierPercent) { charts.mlatOutlierPercent.yScale() }
    val uptimeScale = remember(charts.uptimePercent) { charts.uptimePercent.yScale(fixed = UPTIME_SCALE) }
    val latencyScale = remember(charts.latencyMs) { charts.latencyMs.yScale() }
    val startAxisSize = remember(rateScale, peersScale, outlierScale, uptimeScale, latencyScale, locale) {
        sharedStartAxisSize(listOfNotNull(rateScale, peersScale, outlierScale, uptimeScale, latencyScale), locale)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        ServerChart(
            title = stringResource(R.string.feeder_chart_beast_rate_label),
            state = charts.messageRate,
            window = charts.window,
            scale = rateScale,
            startAxisSize = startAxisSize,
            lineColor = MaterialTheme.colorScheme.primary,
            formatLatest = ::formatWholeValue,
        )
        Spacer(Modifier.height(CHART_SPACING))
        ServerChart(
            title = stringResource(R.string.feeder_chart_mlat_peers_label),
            state = charts.mlatPeers,
            window = charts.window,
            scale = peersScale,
            startAxisSize = startAxisSize,
            lineColor = MaterialTheme.colorScheme.tertiary,
            formatLatest = ::formatWholeValue,
        )
        Spacer(Modifier.height(CHART_SPACING))
        ServerChart(
            title = stringResource(R.string.feeder_chart_mlat_outlier_label),
            state = charts.mlatOutlierPercent,
            window = charts.window,
            scale = outlierScale,
            startAxisSize = startAxisSize,
            lineColor = MaterialTheme.colorScheme.error,
            formatLatest = ::formatValueWithDecimalBelowTen,
        )
        Spacer(Modifier.height(CHART_SPACING))
        ServerChart(
            title = stringResource(R.string.feeder_chart_uptime_label),
            state = charts.uptimePercent,
            window = charts.window,
            scale = uptimeScale,
            startAxisSize = startAxisSize,
            lineColor = MaterialTheme.colorScheme.secondary,
            formatLatest = ::formatWholeValue,
        )
        Spacer(Modifier.height(CHART_SPACING))
        ServerChart(
            title = stringResource(R.string.feeder_chart_latency_label),
            state = charts.latencyMs,
            window = charts.window,
            scale = latencyScale,
            startAxisSize = startAxisSize,
            lineColor = MaterialTheme.colorScheme.outline,
            formatLatest = ::formatWholeValue,
        )
    }
}

@Composable
private fun ServerChart(
    title: String,
    state: ChartState<List<ChartPoint>>,
    window: ChartWindow?,
    scale: YScale?,
    startAxisSize: BaseAxis.Size,
    lineColor: Color,
    formatLatest: (Double, Locale) -> String,
) {
    when (state) {
        is ChartState.Loading -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }

        is ChartState.Ready -> MetricLineChart(
            title = title,
            data = state.data,
            window = window,
            lineColor = lineColor,
            formatLatest = formatLatest,
            modifier = Modifier.fillMaxWidth(),
            scale = scale,
            startAxisSize = startAxisSize,
        )

        // Titled, so it is clear which metric lacks data
        is ChartState.NoData -> MetricLineChart(
            title = title,
            data = emptyList(),
            window = null,
            lineColor = lineColor,
            formatLatest = formatLatest,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun ChartState<List<ChartPoint>>.yScale(fixed: YScale? = null): YScale? {
    val peak = (this as? ChartState.Ready)?.data?.maxOfOrNull { it.value } ?: return null
    return fixed ?: YScale.of(peak)
}

/**
 * One start-axis width for all charts, so their plots line up. Vico 2.1.2 measures [BaseAxis.Size.Text] with the
 * axis label, which keeps only the first line, so the widest label is taken to be the one with the most characters.
 */
private fun sharedStartAxisSize(scales: List<YScale>, locale: Locale): BaseAxis.Size {
    val longest = scales
        .flatMap { scale -> (0..(scale.max / scale.step).roundToInt()).map { it * scale.step } }
        .map { formatAxisValue(it, locale) }
        .maxByOrNull { it.length }
        ?: return BaseAxis.Size.Auto()
    return BaseAxis.Size.Text(longest)
}

private val UPTIME_SCALE = YScale(step = 50.0, max = 100.0)
private val CHART_SPACING = 12.dp
