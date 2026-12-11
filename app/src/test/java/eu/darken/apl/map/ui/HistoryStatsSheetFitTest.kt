package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.time.bestDateTimeFormatter
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryFlights.FlightEnd
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftDetails
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The labels and the longest values of "This flight" on a 360dp phone. Needs real text metrics. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryStatsSheetFitTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 12, 10)
    private val day = ReplayDay.of(date, utc)

    private fun at(hour: Int, minute: Int): Long = day.start + hour * 3_600_000L + minute * 60_000L

    private val timeline = HistoryTimeline(
        AircraftHistoryTracks.Track(
            (0..30).map { TrailPoint(50.0 + it * 0.125, 8.0, 5_000.0 + it * 1_000, at(10, it), onGround = false) },
            300_000L,
            day.start,
            day.end,
        ),
        utc,
    )

    /** Took off at 22:50 the day before. */
    private val takeOff = day.start - 70 * 60_000L

    private val view = NativeMapViewModel.HistoryView(
        zone = utc,
        day = day,
        cursor = at(10, 10),
        playing = false,
        speed = 300,
        canGoBack = false,
        canGoForward = false,
        hex = "3C6444",
        timeline = timeline,
        aircraftDay = timeline.day(date),
        callsign = "DLH4AB",
        aircraftCount = 1,
        statsOn = true,
        statsFlight = HistoryFlights.FlightAt(
            flight = HistoryFlights.Flight(
                start = at(10, 0),
                end = at(10, 30),
                takeOff = FlightEnd.Seen(takeOff),
                landing = FlightEnd.Cut(at(11, 0)),
                airborneMs = (12 * 60 + 45) * 60_000L,
                distanceMeters = 9_876_000.0,
                highestFeet = 41_000.0,
                fastestKnots = 588.0,
                speeds = listOf(HistoryFlights.SpeedPiece(at(10, 0), at(10, 30), 420.0)),
            ),
            rangeStart = at(9, 55),
            rangeEnd = at(10, 35),
            cursorInRange = true,
        ),
        statsTakeOff = StatsEnd.Seen(takeOff),
        statsLanding = StatsEnd.NotLoaded(retryable = true),
    )

    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    /** One line, not shortened and not cut off. */
    private fun SemanticsNode.assertWhole(text: String) = withClue(text) {
        val layout = textLayout()
        layout.lineCount shouldBe 1
        layout.didOverflowHeight shouldBe false
        layout.isLineEllipsized(0) shouldBe false
        layout.getLineEnd(0, visibleEnd = true) shouldBe text.length
    }

    private fun textNode(text: String, substring: Boolean = false): SemanticsNode = composeRule
        .onAllNodes(hasText(text, substring = substring), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .single()

    private fun assertFits() {
        composeRule.setContent {
            PreviewWrapper {
                HistoryStatsSheetContent(
                    view = view,
                    details = MapAircraftDetails(hex = "3C6444", registration = "D-AIAB", icaoType = "A20N"),
                    progress = { 1f },
                    onSeek = {},
                    onCollapsedHeight = {},
                )
            }
        }
        composeRule.waitForIdle()

        val widthPx = with(composeRule.density) { WIDTH.roundToPx() }
        composeRule.onRoot().fetchSemanticsNode().size.width shouldBe widthPx

        listOf(
            R.string.map_history_stats_this_flight,
            R.string.map_history_stats_took_off,
            R.string.map_history_stats_landed,
            R.string.map_history_stats_airborne,
            R.string.map_history_stats_distance,
            R.string.map_history_stats_highest,
            R.string.map_history_stats_fastest,
            R.string.map_history_stats_not_loaded,
        ).map { context.getString(it) }.forEach { textNode(it).assertWhole(it) }

        val locale = context.resources.configuration.locales[0]
        val weekday = Instant.ofEpochMilli(takeOff).atZone(utc).format(bestDateTimeFormatter(locale, "EEE"))
        val takeOffNode = textNode("($weekday)", substring = true)
        takeOffNode.assertWhole(takeOffNode.config[SemanticsProperties.Text].single().text)
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-420dpi")
    fun `English figures fit on one line each`() {
        assertFits()
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp-420dpi")
    fun `German figures fit on one line each`() {
        assertFits()
    }

    private companion object {
        val WIDTH = 360.dp
    }
}
