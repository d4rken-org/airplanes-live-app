package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftDetails
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.Test
import testhelper.BaseComposeTest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

class HistoryStatsSheetTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 12, 10)
    private val day = ReplayDay.of(date, utc)

    private fun at(hour: Int, minute: Int): Long = day.start + hour * 3_600_000L + minute * 60_000L

    /** Airborne from 10:00 to 10:30, climbing from 5,000 ft by 1,000 ft a minute, heading north at 450 kt. */
    private val timeline = HistoryTimeline(
        AircraftHistoryTracks.Track(
            (0..30).map { TrailPoint(50.0 + it * 0.125, 8.0, 5_000.0 + it * 1_000, at(10, it), onGround = false) },
            300_000L,
            day.start,
            day.end,
        ),
        utc,
    )

    /** Its leg, drawn over 09:55 to 10:35. */
    private val leg = testLeg(at(10, 0), at(10, 30), pointCount = 31)

    private fun flight(
        cursor: Long,
        distanceMeters: Double? = 420_000.0,
        highestFeet: Double? = 35_000.0,
        fastestKnots: Double? = 450.0,
    ) = testStatsFlight(timeline, leg, day.start, day.end, cursor) {
        it.withSpeed(at(10, 0), at(10, 30), 420.0)
            .copy(distanceMeters = distanceMeters, highestFeet = highestFeet, fastestKnots = fastestKnots)
    }

    private fun view(
        cursor: Long = at(10, 10),
        flight: StatsFlight? = flight(cursor),
        takeOff: StatsEnd = StatsEnd.Seen(at(10, 0)),
        landing: StatsEnd = StatsEnd.Seen(at(10, 30)),
        graph: StatsGraph = StatsGraph.Complete,
        empty: StatsEmpty? = null,
    ) = NativeMapViewModel.HistoryView(
        zone = utc,
        day = day,
        cursor = cursor,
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
        statsFlight = flight,
        statsTakeOff = takeOff.takeIf { flight != null },
        statsLanding = landing.takeIf { flight != null },
        statsGraph = graph.takeIf { flight != null },
        statsEmpty = empty,
    )

    private val seeks = mutableListOf<Long>()
    private val collapsedHeights = mutableListOf<Int>()
    private var progress by mutableFloatStateOf(1f)

    private fun setSheet(view: NativeMapViewModel.HistoryView) = composeRule.setContent {
        PreviewWrapper {
            CompositionLocalProvider(
                LocalUnitFormatter provides UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, Locale.ENGLISH),
            ) {
                HistoryStatsSheetContent(
                    view = view,
                    details = MapAircraftDetails(hex = "3C6444", registration = "D-AIAB", icaoType = "A20N"),
                    progress = { progress },
                    onSeek = { seeks += it },
                    onCollapsedHeight = { collapsedHeights += it },
                )
            }
        }
    }

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun graphs(): SemanticsNodeInteraction =
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))

    private fun SemanticsNodeInteraction.state(): String =
        fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    /** The row of [label], merged with its value. */
    private fun row(label: String, value: String) = composeRule.onNode(hasText(label) and hasText(value, substring = true))

    @Test
    fun `the graphs are one slider over the flight that seeks`() {
        setSheet(view())

        graphs().assertContentDescriptionEquals(string(R.string.map_history_stats_graphs))
        graphs().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current shouldBe 0.375f

        graphs().performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }

        seeks shouldBe listOf(at(10, 15))
    }

    @Test
    fun `the slider states the time, altitude and speed at the cursor`() {
        setSheet(view(cursor = at(10, 10)))

        val state = graphs().state()
        state shouldContain "10:10"
        state shouldContain "15,000 ft"
        state shouldContain "420 kt"
    }

    /**
     * A flight from [firstAt] to [lastAt] in [zone], a point a minute at 450 kt, in a session from a day before to a day
     * after, shown at [cursor].
     */
    private fun flightView(zone: ZoneId, firstAt: Long, lastAt: Long, cursor: Long): NativeMapViewModel.HistoryView {
        val from = firstAt - 24 * 3_600_000L
        val until = lastAt + 24 * 3_600_000L
        val points = (firstAt..lastAt step 60_000L).mapIndexed { i, time ->
            TrailPoint(50.0 + i * 0.125, 8.0, 5_000.0 + i * 100, time, onGround = false)
        }
        val track = HistoryTimeline(AircraftHistoryTracks.Track(points, 300_000L, from, until), zone)
        val listed = testStatsFlight(track, testLeg(firstAt, lastAt, pointCount = points.size), from, until, cursor) {
            it.withSpeed(firstAt, lastAt, 420.0)
        }
        val date = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate()
        return view(cursor = cursor, flight = listed).copy(
            zone = zone,
            day = ReplayDay.of(date, zone),
            timeline = track,
            aircraftDay = track.day(date),
        )
    }

    @Test
    fun `within one date the slider states the time without the date`() {
        setSheet(view(cursor = at(10, 10)))

        val state = graphs().state()
        state.substringBefore(",") shouldContain "10:10"
        state shouldNotContain "Thu"
        state shouldNotContain "UTC"
    }

    @Test
    fun `over two dates the slider states the cursor's date before its time`() {
        // Thu 10 23:00 to Fri 11 01:30 UTC
        val firstAt = at(23, 0)
        val lastAt = day.end + 90 * 60_000L
        setSheet(flightView(utc, firstAt, lastAt, cursor = day.end + 70 * 60_000L))

        val state = graphs().state()
        val date = state.substringBefore(",")
        date shouldContain "Fri"
        date shouldContain "11"
        state.substringAfter(",").substringBefore(",") shouldContain "1:10"
        state shouldContain "420 kt"
        state shouldNotContain "UTC"
    }

    @Test
    fun `in the hour a clock change repeats the slider states the time's UTC offset`() {
        // Berlin, Sun 25 Oct 2026: 03:00 CEST becomes 02:00 CET; the flight lies within the day
        val berlin = ZoneId.of("Europe/Berlin")
        val firstAt = LocalDate.of(2026, 10, 25).atTime(0, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val lastAt = firstAt + 110 * 60_000L

        // 00:30 UTC is 02:30 CEST
        setSheet(flightView(berlin, firstAt, lastAt, cursor = firstAt + 30 * 60_000L))

        val state = graphs().state()
        state.substringBefore(",") shouldContain "2:30"
        state.substringBefore(",") shouldContain "(UTC+2)"
        state shouldNotContain "Sun"
    }

    @Test
    fun `the repeated hour's second time states its own offset`() {
        val berlin = ZoneId.of("Europe/Berlin")
        val firstAt = LocalDate.of(2026, 10, 25).atTime(0, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val lastAt = firstAt + 110 * 60_000L

        // 01:30 UTC is 02:30 CET
        setSheet(flightView(berlin, firstAt, lastAt, cursor = firstAt + 90 * 60_000L))

        val state = graphs().state()
        state.substringBefore(",") shouldContain "2:30"
        state.substringBefore(",") shouldContain "(UTC+1)"
    }

    @Test
    fun `outside the flight the slider says so`() {
        setSheet(view(cursor = at(11, 0)))

        graphs().state() shouldBe string(R.string.map_history_stats_outside)
    }

    @Test
    fun `the identity names the callsign, registration and type`() {
        setSheet(view())

        composeRule.onNodeWithText("DLH4AB").assertExists()
        composeRule.onNodeWithText("D-AIAB · A20N").assertExists()
    }

    @Test
    fun `the identity names the leg's own callsign`() {
        val listed = testStatsFlight(timeline, leg.copy(callsign = "EWG7"), day.start, day.end, at(10, 10))
        setSheet(view(flight = listed))

        composeRule.onNodeWithText("EWG7").assertExists()
    }

    @Test
    fun `take-off seen on another day shows its weekday, an ongoing flight's landing reads in flight`() {
        setSheet(view(takeOff = StatsEnd.Seen(day.start - 70 * 60_000L), landing = StatsEnd.InFlight))

        row(string(R.string.map_history_stats_took_off), "(Wed)").assertExists()
        row(string(R.string.map_history_stats_landed), string(R.string.map_history_stats_in_flight)).assertExists()
    }

    @Test
    fun `a take-off before the kept history and a landing not seen say so`() {
        setSheet(view(takeOff = StatsEnd.NotKept, landing = StatsEnd.NotSeen))

        row(string(R.string.map_history_stats_took_off), string(R.string.map_history_stats_not_kept)).assertExists()
        row(string(R.string.map_history_stats_landed), string(R.string.map_history_stats_not_seen)).assertExists()
    }

    @Test
    fun `the figures from the positions show loading while an hour of the flight loads`() {
        setSheet(view(graph = StatsGraph.Loading))

        val loading = string(R.string.map_history_stats_loading)
        row(string(R.string.map_history_stats_distance), loading).assertExists()
        row(string(R.string.map_history_stats_highest), loading).assertExists()
        row(string(R.string.map_history_stats_fastest), loading).assertExists()
        row(string(R.string.map_history_stats_airborne), string(R.string.map_history_stats_minutes_x, 30)).assertExists()
    }

    @Test
    fun `the figures of a flight whose hour didn't load say not loaded, its seen ends stay`() {
        setSheet(view(graph = StatsGraph.NotLoaded(retryable = true)))

        val notLoaded = string(R.string.map_history_stats_not_loaded)
        row(string(R.string.map_history_stats_distance), notLoaded).assertExists()
        row(string(R.string.map_history_stats_highest), notLoaded).assertExists()
        row(string(R.string.map_history_stats_fastest), notLoaded).assertExists()
        row(string(R.string.map_history_stats_took_off), "10:00").assertExists()
        row(string(R.string.map_history_stats_landed), "10:30").assertExists()
    }

    @Test
    fun `the figures the loaded positions don't bear out are not available`() {
        setSheet(view(graph = StatsGraph.Mismatch))

        val notAvailable = string(R.string.map_history_stats_not_available)
        row(string(R.string.map_history_stats_distance), notAvailable).assertExists()
        row(string(R.string.map_history_stats_highest), notAvailable).assertExists()
        row(string(R.string.map_history_stats_fastest), notAvailable).assertExists()
        row(string(R.string.map_history_stats_airborne), string(R.string.map_history_stats_minutes_x, 30)).assertExists()
    }

    @Test
    fun `figures that can't be verified still show`() {
        setSheet(view(graph = StatsGraph.NotVerifiable))

        row(string(R.string.map_history_stats_distance), "420 km").assertExists()
    }

    @Test
    fun `airborne time is left out unless both ends were seen on the ground`() {
        setSheet(view(landing = StatsEnd.NotSeen))

        composeRule.onNodeWithText(string(R.string.map_history_stats_airborne)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.map_history_stats_distance)).assertExists()
    }

    @Test
    fun `highest and fastest are left out when unknown`() {
        setSheet(view(flight = flight(at(10, 10), highestFeet = null, fastestKnots = null)))

        composeRule.onNodeWithText(string(R.string.map_history_stats_highest)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.map_history_stats_fastest)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.map_history_stats_airborne)).assertExists()
    }

    @Test
    fun `the figures show the flight's values in the shown units`() {
        setSheet(view())

        row(string(R.string.map_history_stats_distance), "420 km").assertExists()
        row(string(R.string.map_history_stats_highest), "35,000 ft").assertExists()
        row(string(R.string.map_history_stats_fastest), "450 kt").assertExists()
    }

    @Test
    fun `airborne time reads in hours and minutes`() {
        setSheet(view(landing = StatsEnd.Seen(at(10, 0) + (2 * 60 + 45) * 60_000L)))

        row(string(R.string.map_history_stats_airborne), string(R.string.map_history_stats_hours_minutes_x, 2, 45))
            .assertExists()
    }

    @Test
    fun `airborne time under an hour reads in minutes`() {
        setSheet(view(landing = StatsEnd.Seen(at(10, 45))))

        row(string(R.string.map_history_stats_airborne), string(R.string.map_history_stats_minutes_x, 45)).assertExists()
    }

    @Test
    fun `without a flight on the day it says so and shows no graphs`() {
        setSheet(view(flight = null, empty = StatsEmpty.NO_FLIGHT))

        composeRule.onNodeWithText("DLH4AB").assertExists()
        composeRule.onNodeWithText(string(R.string.map_history_stats_no_flight)).assertExists()
        graphs().assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.map_history_stats_this_flight)).assertDoesNotExist()
    }

    @Test
    fun `a flight list not ready yet says so`() {
        setSheet(view(flight = null, empty = StatsEmpty.NOT_READY))

        composeRule.onNodeWithText(string(R.string.map_history_stats_not_ready)).assertExists()
        graphs().assertDoesNotExist()
    }

    @Test
    fun `a flight list that failed to load says so`() {
        setSheet(view(flight = null, empty = StatsEmpty.FAILED))

        composeRule.onNodeWithText(string(R.string.map_history_stats_failed)).assertExists()
        composeRule.onNodeWithText(string(R.string.map_history_stats_no_flight)).assertDoesNotExist()
    }

    @Test
    fun `a used up allowance says so`() {
        setSheet(view(flight = null, empty = StatsEmpty.ALLOWANCE))
        composeRule.onNodeWithText(string(R.string.map_history_limit_reached)).assertExists()
    }

    @Test
    fun `a plan without flights says so`() {
        setSheet(view(flight = null, empty = StatsEmpty.NOT_ENTITLED))
        composeRule.onNodeWithText(string(R.string.map_history_stats_not_entitled)).assertExists()
    }

    @Test
    fun `the peek height stays while the graphs grow`() {
        progress = 0f
        setSheet(view())
        composeRule.waitForIdle()
        val peek = collapsedHeights.last()
        val compactGraphs = graphs().fetchSemanticsNode().size.height

        composeRule.runOnIdle { progress = 1f }
        composeRule.waitForIdle()

        graphs().fetchSemanticsNode().size.height shouldBeGreaterThan compactGraphs
        collapsedHeights.last() shouldBe peek
    }

    @Test
    fun `F10 the graphs state that the flight's positions are loading`() {
        setSheet(view(graph = StatsGraph.Loading))

        graphs().state() shouldContain string(R.string.map_history_stats_loading)
    }

    @Test
    fun `the graphs state that an hour of the flight didn't load`() {
        setSheet(view(graph = StatsGraph.NotLoaded(retryable = true)))

        graphs().state() shouldContain string(R.string.map_history_stats_not_loaded)
    }

    @Test
    fun `complete graphs state neither loading nor not loaded`() {
        setSheet(view(graph = StatsGraph.Complete))

        val state = graphs().state()
        state shouldNotContain string(R.string.map_history_stats_loading)
        state shouldNotContain string(R.string.map_history_stats_not_loaded)
    }

    @Test
    fun `a flight whose middle hour still loads shows its graphs stating so, with its seen ends`() {
        // 10:00 to 12:30, 11:00 still loading
        val from = day.start - DAY_MS
        val until = day.end + DAY_MS
        val points = (0..150).map { TrailPoint(50.0 + it * 0.01, 8.0, 5_000.0 + it * 100, at(10, 0) + it * 60_000L, onGround = false) }
        val loaded = points.filter { ReplayLoad.hourOf(it.observedAt) != at(11, 0) }
        val track = HistoryTimeline(AircraftHistoryTracks.Track(loaded, 300_000L, from, until), utc)
        val load = ReplayLoad.loaded(from, until).with(at(11, 0), ReplayLoad.HourState.LOADING)
        val view = HistoryViews(listOf(date.minusDays(1), date, date.plusDays(1)), utc, from, until).of(
            state = MapFrames.State(day = date, cursor = at(10, 10)),
            snapshot = ReplaySnapshot(mapOf("3C6444" to track), load, "3C6444", version = 1),
            stats = true,
            legs = readyLegs("3C6444", testLeg(at(10, 0), at(12, 30), pointCount = points.size)),
        )
        view.statsGraph shouldBe StatsGraph.Loading

        setSheet(view)

        graphs().assertExists()
        graphs().state() shouldContain string(R.string.map_history_stats_loading)
        row(string(R.string.map_history_stats_took_off), "10:00").assertExists()
        row(string(R.string.map_history_stats_landed), "12:30").assertExists()
    }

    @Test
    fun `a seek to the slider's end stays inside the flight's range`() {
        setSheet(view())

        graphs().performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }

        // The range is 09:55 to 10:35, its end exclusive
        seeks shouldBe listOf(at(10, 35) - 1)
    }

    /** The 10:00 to 10:30 leg as [HistoryViews] works it out, taking off at 09:58 and landing at 10:33. */
    private fun evidenceView(): NativeMapViewModel.HistoryView {
        val evidence = testLeg(at(10, 0), at(10, 30), pointCount = 31, departureAt = at(9, 58), arrivalAt = at(10, 33))
        return HistoryViews(listOf(date), utc, day.start, day.end).of(
            state = MapFrames.State(day = date, cursor = at(10, 10)),
            snapshot = ReplaySnapshot(mapOf("3C6444" to timeline), ReplayLoad.loaded(day.start, day.end), "3C6444", version = 1),
            stats = true,
            legs = readyLegs("3C6444", evidence),
        )
    }

    @Test
    fun `airborne time runs from the seen take-off to the seen landing, not between the leg's first and last points`() {
        setSheet(evidenceView())

        row(string(R.string.map_history_stats_airborne), string(R.string.map_history_stats_minutes_x, 35)).assertExists()
    }

    @Test
    fun `airborne time from the seen ends stays while an hour of the flight loads`() {
        setSheet(evidenceView().copy(statsGraph = StatsGraph.Loading))

        row(string(R.string.map_history_stats_airborne), string(R.string.map_history_stats_minutes_x, 35)).assertExists()
    }

    @Test
    fun `airborne time from the seen ends stays while an hour of the flight isn't loaded`() {
        setSheet(evidenceView().copy(statsGraph = StatsGraph.NotLoaded(retryable = true)))

        row(string(R.string.map_history_stats_airborne), string(R.string.map_history_stats_minutes_x, 35)).assertExists()
    }

    companion object {
        private const val DAY_MS = 24 * 3_600_000L
    }
}
