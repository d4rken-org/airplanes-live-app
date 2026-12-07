package eu.darken.apl.common.chart

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import org.junit.Test
import testhelper.BaseComposeTest
import java.time.Duration
import java.time.Instant

class MetricLineChartTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val start = Instant.parse("2026-11-01T00:00:00Z")
    private val window = ChartWindow(start, at(48))

    private fun at(hour: Int): Instant = start.plus(Duration.ofHours(hour.toLong()))

    private fun points(hours: IntRange) = hours.map { ChartPoint(at(it), it + 0.5) }

    private fun setChart(data: List<ChartPoint>, window: ChartWindow?) = composeRule.setContent {
        PreviewWrapper {
            MetricLineChart(
                title = TITLE,
                data = data,
                window = window,
                lineColor = Color.Red,
                formatLatest = { value, _ -> "latest $value" },
            )
        }
    }

    @Test
    fun `no data shows the title and the no data text but no latest value`() {
        setChart(data = emptyList(), window = null)

        composeRule.onNodeWithText(TITLE).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.feeder_chart_no_data)).assertExists()
        composeRule.onNodeWithText("latest", substring = true).assertDoesNotExist()
    }

    @Test
    fun `a series ending at the window end shows its latest value`() {
        setChart(data = points(0..48), window = window)

        composeRule.onNodeWithText(TITLE).assertExists()
        composeRule.onNodeWithText("latest 48.5").assertExists()
        composeRule.onNodeWithText(context.getString(R.string.feeder_chart_no_data)).assertDoesNotExist()
    }

    @Test
    fun `a series ending before the window end shows no latest value`() {
        setChart(data = points(0..40), window = window)

        composeRule.onNodeWithText(TITLE).assertExists()
        composeRule.onNodeWithText("latest", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.feeder_chart_no_data)).assertDoesNotExist()
    }

    @Test
    fun `the plot grows with the font scale`() {
        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)) {
                    MetricLineChart(
                        title = TITLE,
                        data = points(0..48),
                        window = window,
                        lineColor = Color.Red,
                        formatLatest = { value, _ -> "latest $value" },
                        modifier = Modifier.testTag("chart"),
                    )
                }
            }
        }

        val root = composeRule.onNodeWithTag("chart").getBoundsInRoot()
        val title = composeRule.onNodeWithText(TITLE).getBoundsInRoot()
        val plotHeight = root.bottom - title.bottom - 4.dp

        withClue("plot height $plotHeight at font scale 1.3") {
            plotHeight.value shouldBeGreaterThanOrEqual (96.dp * 1.3f - 1.dp).value
        }
    }

    companion object {
        private const val TITLE = "Messages/s"
    }
}
