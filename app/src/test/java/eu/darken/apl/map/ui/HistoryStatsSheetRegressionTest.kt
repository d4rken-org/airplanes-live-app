package eu.darken.apl.map.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftDetails
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class HistoryStatsSheetRegressionTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 12, 10)
    private val day = ReplayDay.of(date, utc)

    private fun at(hour: Int, minute: Int): Long = day.start + hour * 3_600_000L + minute * 60_000L

    /** Airborne from 10:00 to 10:30, climbing from 5,000 ft by 1,000 ft a minute. */
    private val timeline = HistoryTimeline(
        AircraftHistoryTracks.Track(
            (0..30).map { TrailPoint(50.0 + it * 0.125, 8.0, 5_000.0 + it * 1_000, at(10, it), onGround = false) },
            300_000L,
            day.start,
            day.end,
        ),
        utc,
    )

    private val rangeStart = at(9, 55)
    private val rangeEnd = at(10, 35)

    /** [leg] in [timeline], drawn over [rangeStart] to [rangeEnd]. */
    private fun flight(
        cursor: Long,
        timeline: HistoryTimeline = this.timeline,
        rangeEnd: Long = this.rangeEnd,
        leg: FlightLeg = testLeg(at(10, 0), at(10, 30), pointCount = 31),
    ): StatsFlight = testStatsFlight(timeline, leg, day.start, day.end, cursor) {
        it.withSpeed(leg.firstAt, leg.lastAt, 420.0)
            .copy(distanceMeters = 420_000.0, highestFeet = 35_000.0, fastestKnots = 450.0, rangeEnd = rangeEnd)
    }.let { it.copy(cursorInRange = cursor in it.rangeStart until it.rangeEnd) }

    private fun view(
        cursor: Long = at(10, 10),
        timeline: HistoryTimeline = this.timeline,
        rangeEnd: Long = this.rangeEnd,
        takeOff: StatsEnd? = StatsEnd.Seen(at(10, 0)),
        landing: StatsEnd? = StatsEnd.Seen(at(10, 30)),
        statsFlight: StatsFlight? = flight(cursor, timeline, rangeEnd),
        graph: StatsGraph? = StatsGraph.Complete,
        statsEmpty: StatsEmpty? = null,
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
        statsFlight = statsFlight,
        statsTakeOff = takeOff,
        statsLanding = landing,
        statsGraph = graph,
        statsEmpty = statsEmpty,
    )

    private val details = MapAircraftDetails(hex = "3C6444", registration = "D-AIAB", icaoType = "A20N")
    private val seeks = mutableListOf<Long>()
    private var progress by mutableFloatStateOf(1f)

    private fun setSheet(
        view: () -> NativeMapViewModel.HistoryView,
        modifier: Modifier = Modifier,
        drag: StatsDragState? = null,
        onSeek: (Long) -> Unit = { seeks += it },
        wrap: @Composable (@Composable () -> Unit) -> Unit = { it() },
    ) = composeRule.setContent {
        PreviewWrapper {
            CompositionLocalProvider(
                LocalUnitFormatter provides UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, java.util.Locale.ENGLISH),
            ) {
                wrap {
                    HistoryStatsSheetContent(
                        view = view(),
                        details = details,
                        progress = { progress },
                        onSeek = onSeek,
                        onCollapsedHeight = {},
                        onExpand = {},
                        onCollapse = {},
                        modifier = modifier,
                        drag = drag ?: rememberStatsDragState(),
                    )
                }
            }
        }
    }

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    private val graphsMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    private fun graphs(): SemanticsNodeInteraction = composeRule.onNode(graphsMatcher)

    private fun row(label: String, value: String) = composeRule.onNode(hasText(label) and hasText(value, substring = true))

    private fun rows(label: String, value: String) = composeRule.onAllNodes(hasText(label) and hasText(value, substring = true))

    private val expandable = SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)

    private val formatter = UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, java.util.Locale.ENGLISH)

    private fun hhmm(time: Long): String = Instant.ofEpochMilli(time).atZone(utc).toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString()

    @Test
    fun `F11 expanded in a short sheet the figures scroll into view`() {
        progress = 1f
        setSheet(view = { view() }, modifier = Modifier.fillMaxWidth()) { content ->
            Box(Modifier.fillMaxWidth().height(260.dp)) { content() }
        }

        val fastest = string(R.string.map_history_stats_fastest)
        // Scroll the innermost scroller holding the row to its end. performScrollTo() loops forever on a 0 px viewport.
        composeRule.onAllNodes(hasScrollAction() and hasAnyDescendant(hasText(fastest))).onLast()
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(fastest).assertIsDisplayed()
    }

    @Test
    fun `F12 during a drag the graphs keep the range they had when the drag started`() {
        progress = 0f
        val cursor = at(10, 10)
        var current by mutableStateOf(view(cursor = cursor))
        setSheet(view = { current })

        graphs().performTouchInput {
            down(Offset(width * 0.25f, height / 2f))
            moveTo(Offset(width * 0.5f, height / 2f))
        }
        withClue("the drag started and seeked") { seeks.shouldNotBeEmpty() }

        // Mid-drag the cursor's flight range grows to 09:55..11:35
        composeRule.runOnIdle { current = view(cursor = cursor, rangeEnd = at(11, 35)) }
        composeRule.waitForIdle()

        graphs().performTouchInput { moveTo(Offset(width * 0.75f, height / 2f)) }
        // Still dragging: the slider's position is the cursor over the range the drag started on
        val during = graphs().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        graphs().performTouchInput { up() }

        // 10:10 over 09:55..10:35 is 15/40; over 09:55..11:35 it would be 15/100
        val original = (cursor - rangeStart).toFloat() / (rangeEnd - rangeStart)
        withClue("seek at 3/4 during the drag maps over 09:55..10:35") { hhmm(seeks.last()) shouldBe "10:25" }
        withClue("slider semantics during the drag (0.375 = drag-start range, 0.15 = new range)") {
            during shouldBe original
        }
    }

    @Test
    fun `F13 stats while the day and the flight list still load shows loading, not no flight`() {
        // On the ground 01:00 to 01:30, the rest of the day still loading
        val ground = HistoryTimeline(
            AircraftHistoryTracks.Track(
                (0..30).map { TrailPoint(50.0, 8.0, null, at(1, it), onGround = true) },
                300_000L,
                day.start,
                day.end,
            ),
            utc,
        )
        val load = ReplayLoad(day.start, day.end, hours = mapOf(at(1, 0) to ReplayLoad.HourState.LOADED), otherwise = ReplayLoad.HourState.LOADING)
        val view = HistoryViews(listOf(date), utc, day.start, day.end).of(
            MapFrames.State(day = date, cursor = at(1, 15)),
            ReplaySnapshot(mapOf("3C6444" to ground), load, highlight = "3C6444", version = 0),
            stats = true,
            legs = StatsLegs.Loading,
        )
        view.stats shouldBe true
        view.statsFlight.shouldBeNull()
        progress = 0f
        setSheet(view = { view })

        composeRule.onNodeWithText(string(R.string.map_history_stats_no_flight)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.map_history_stats_loading)).assertExists()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `F14 altitude unknown over the whole range is drawn hatched`() {
        // Control: known altitude around an unknown stretch 10:09..10:21, hatched by the code under test
        val control = HistoryTimeline(
            AircraftHistoryTracks.Track(
                (0..30).map { TrailPoint(50.0 + it * 0.125, 8.0, (5_000.0 + it * 1_000).takeIf { _ -> it !in 10..20 }, at(10, it), onGround = false) },
                300_000L,
                day.start,
                day.end,
            ),
            utc,
        )
        // Subject: no altitude at any point, only Unknown pieces
        val unknown = HistoryTimeline(
            AircraftHistoryTracks.Track(
                (0..30).map { TrailPoint(50.0 + it * 0.125, 8.0, null, at(10, it), onGround = false) },
                300_000L,
                day.start,
                day.end,
            ),
            utc,
        )
        val subjectSeries = flight(at(12, 0), timeline = unknown).flight.series
        subjectSeries.maxAltitudeFeet.shouldBeNull()
        subjectSeries.altitude.all { it is HistoryFlights.AltitudePiece.Unknown } shouldBe true
        subjectSeries.altitude.shouldNotBeEmpty()
        flight(at(12, 0), timeline = control).flight.series.maxAltitudeFeet.shouldNotBeNull()

        progress = 1f
        // Cursor outside the range: no cursor line; no spans, no grid in the unknown-only graph
        val cursor = at(12, 0)
        val views = listOf(view(cursor = cursor, timeline = control), view(cursor = cursor, timeline = unknown))
        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(
                    LocalUnitFormatter provides UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, java.util.Locale.ENGLISH),
                ) {
                    Row {
                        views.forEach { v ->
                            Box(Modifier.weight(1f)) {
                                HistoryStatsSheetContent(v, details, { progress }, {}, {})
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val altitudeHeightPx = with(composeRule.density) { 130.dp.roundToPx() }
        val labelPx = with(composeRule.density) { 24.dp.roundToPx() }

        /** Pixels unlike the region's most common colour, in [from]..[to] of the range, below the graph's label. */
        fun drawnPixels(bitmap: Bitmap, from: Long, to: Long): Int {
            val x1 = ((from - rangeStart).toFloat() / (rangeEnd - rangeStart) * bitmap.width).toInt()
            val x2 = ((to - rangeStart).toFloat() / (rangeEnd - rangeStart) * bitmap.width).toInt()
            val pixels = (x1 until x2).flatMap { x -> (labelPx until altitudeHeightPx - 4).map { y -> bitmap.getPixel(x, y) } }
            val common = pixels.groupingBy { it }.eachCount().maxBy { it.value }.key
            return pixels.count { it != common }
        }

        val bitmaps = composeRule.onAllNodes(graphsMatcher).fetchSemanticsNodes().indices.map { i ->
            composeRule.onAllNodes(graphsMatcher)[i].captureToImage().asAndroidBitmap()
        }
        withClue("control: the unknown stretch inside a known flight is hatched (harness sees drawing)") {
            drawnPixels(bitmaps[0], at(10, 12), at(10, 18)) shouldBeGreaterThan 0
        }
        withClue("all altitude unknown: hatched") {
            drawnPixels(bitmaps[1], at(10, 5), at(10, 25)) shouldBeGreaterThan 0
        }
    }

    @Test
    fun `F15 the distance shows not loaded when an hour of the flight failed to load`() {
        setSheet(view = { view(graph = StatsGraph.NotLoaded(retryable = true)) })

        val notLoaded = string(R.string.map_history_stats_not_loaded)
        row(string(R.string.map_history_stats_distance), notLoaded).assertExists()
    }

    @Test
    fun `F17 at the peek the stats identity line offers to expand the sheet`() {
        progress = 0f
        setSheet(view = { view() })

        val expandable = SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)
        composeRule.onNode(hasText("DLH4AB") and (expandable or hasAnyAncestor(expandable))).assertExists()
    }

    @Test
    fun `F19 outside the flight the identity names the flight's callsign`() {
        // Taxis out at 07:00, airborne 07:10 to 08:00, taxis in until 08:10; callsign over all of it
        val start = at(7, 0)
        val points = (0..70).map { minute ->
            val ground = minute < 10 || minute >= 60
            TrailPoint(50.0 + minute * 0.05, 8.0, if (ground) null else 20_000.0, start + minute * 60_000L, onGround = ground)
        }
        val callsigned = HistoryTimeline(
            AircraftHistoryTracks.Track(
                points = points,
                maxGapMs = 300_000L,
                from = day.start,
                until = day.end,
                runs = listOf(HistoryRunSpan(HistoryRunSpan.KIND_CALLSIGN, "DLH4AB", start, start + 70 * 60_000L)),
            ),
            utc,
        )
        val view = HistoryViews(listOf(date), utc, day.start, day.end).of(
            MapFrames.State(day = date, cursor = at(12, 0)),
            ReplaySnapshot(mapOf("3C6444" to callsigned), ReplayLoad.COMPLETE, highlight = "3C6444", version = 0),
            stats = true,
            // Listed without a callsign
            legs = readyLegs("3C6444", testLeg(start + 10 * 60_000L, start + 59 * 60_000L, pointCount = 50)),
        )
        view.callsign.shouldBeNull()
        view.statsFlight.shouldNotBeNull().cursorInRange shouldBe false
        progress = 0f
        setSheet(view = { view })

        composeRule.onNodeWithText("DLH4AB").assertExists()
    }

    @Test
    fun `F21 during a drag the take-off and landing rows keep the drag-start flight's ends`() {
        progress = 1f
        var current by mutableStateOf(view())
        setSheet(view = { current })

        graphs().performTouchInput {
            down(Offset(width * 0.25f, height / 2f))
            moveTo(Offset(width * 0.5f, height / 2f))
        }
        withClue("the drag started and seeked") { seeks.shouldNotBeEmpty() }

        // Mid-drag the cursor's flight becomes a second one, 11:00 to 11:40, with its own ends
        val second = flight(at(11, 10), leg = testLeg(at(11, 0), at(11, 40), pointCount = 41), rangeEnd = at(11, 45))
        composeRule.runOnIdle {
            current = view(
                statsFlight = second,
                takeOff = StatsEnd.Seen(at(11, 0)),
                landing = StatsEnd.Seen(at(11, 40)),
            )
        }
        composeRule.waitForIdle()

        val tookOff = string(R.string.map_history_stats_took_off)
        val landed = string(R.string.map_history_stats_landed)
        val tookOffDuring = rows(tookOff, "10:00").fetchSemanticsNodes()
        val landedDuring = rows(landed, "10:30").fetchSemanticsNodes()
        val tookOffLive = rows(tookOff, "11:00").fetchSemanticsNodes()
        graphs().performTouchInput { up() }

        assertSoftly {
            withClue("Took off 10:00 (drag-start flight) during the drag") { tookOffDuring.size shouldBe 1 }
            withClue("Landed 10:30 (drag-start flight) during the drag") { landedDuring.size shouldBe 1 }
            withClue("Took off 11:00 (live flight) during the drag") { tookOffLive.size shouldBe 0 }
        }
    }

    @Test
    fun `a list revision without the dragged leg mid-drag keeps the drag on that leg, its flight shows after release`() {
        progress = 1f
        val drag = StatsDragState()
        var current by mutableStateOf(view())
        val first = current.statsFlight.shouldNotBeNull()
        // What the screen seeks with: the time and the flight the drag state gives for the current view
        val graphSeeks = mutableListOf<Pair<Long, StatsFlight?>>()
        setSheet(view = { current }, drag = drag, onSeek = { graphSeeks += it to drag.flightOf(current) })

        graphs().performTouchInput {
            down(Offset(width * 0.25f, height / 2f))
            moveTo(Offset(width * 0.5f, height / 2f))
        }
        withClue("the drag started and seeked") { graphSeeks.shouldNotBeEmpty() }

        // Revision r2 lists another flight, 11:00 to 11:40, and not the dragged one
        val second = flight(at(11, 10), leg = testLeg(at(11, 0), at(11, 40), pointCount = 41), rangeEnd = at(11, 45))
            .copy(revision = "r2")
        composeRule.runOnIdle {
            current = view(statsFlight = second, takeOff = StatsEnd.Seen(at(11, 0)), landing = StatsEnd.Seen(at(11, 40)))
        }
        composeRule.waitForIdle()
        val before = graphSeeks.size
        graphs().performTouchInput { moveTo(Offset(width * 0.75f, height / 2f)) }
        composeRule.waitForIdle()
        val moved = graphSeeks.drop(before)
        graphs().performTouchInput { up() }
        composeRule.waitForIdle()

        assertSoftly {
            withClue("the move after r2 seeked") { moved.shouldNotBeEmpty() }
            moved.forEach { (time, flight) ->
                withClue("seek to $time in r1's range") { (time in first.rangeStart until first.rangeEnd) shouldBe true }
                withClue("seek to $time on r1's leg") {
                    flight?.leg shouldBe first.leg
                    flight?.revision shouldBe "r1"
                }
            }
            withClue("after release") { drag.flightOf(current) shouldBe second }
            withClue("Took off 11:00 after release") { rows(string(R.string.map_history_stats_took_off), "11:00").fetchSemanticsNodes().size shouldBe 1 }
        }
    }

    @Test
    fun `F22 an empty Stats sheet offers no expand action`() {
        progress = 0f
        setSheet(view = { view(statsFlight = null, takeOff = null, landing = null, graph = null) })

        composeRule.onNodeWithText(string(R.string.map_history_stats_no_flight)).assertExists()
        composeRule.onAllNodes(expandable, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `F25 the screen reader node with the callsign carries the expand action itself`() {
        progress = 0f
        setSheet(view = { view() })

        val node = composeRule.onNodeWithText("DLH4AB").fetchSemanticsNode()
        withClue("actions on the callsign's merged node: ${node.config.map { it.key.name }}") {
            (SemanticsActions.Expand in node.config) shouldBe true
        }
    }

    @Test
    fun `F21 during a drag the figures keep loading while the drag-start flight's hours load`() {
        var current by mutableStateOf(view(graph = StatsGraph.Loading))
        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(LocalUnitFormatter provides formatter) {
                    HistoryStatsSheetContent(
                        view = current,
                        details = details,
                        progress = { 1f },
                        onSeek = { seeks += it },
                        onCollapsedHeight = {},
                    )
                }
            }
        }

        graphs().performTouchInput {
            down(Offset(width * 0.25f, height / 2f))
            moveTo(Offset(width * 0.5f, height / 2f))
        }
        withClue("the drag started and seeked") { seeks.shouldNotBeEmpty() }

        // Mid-drag the same flight's hours have loaded, and with them its figures
        composeRule.runOnIdle { current = view() }
        composeRule.waitForIdle()

        val loading = string(R.string.map_history_stats_loading)
        val distanceLoading = rows(string(R.string.map_history_stats_distance), loading).fetchSemanticsNodes().size
        val highestLoading = rows(string(R.string.map_history_stats_highest), loading).fetchSemanticsNodes().size
        graphs().performTouchInput { up() }

        assertSoftly {
            withClue("Distance flown: loading during the drag, like the drag-start flight") { distanceLoading shouldBe 1 }
            withClue("Highest: loading during the drag, like the drag-start flight") { highestLoading shouldBe 1 }
        }
    }

    /**
     * The peek the screen applies while Stats is shown, as NativeMapScreen computes it from its inline natural peek and
     * the real helpers: a layout whose expanded cap is [capOverNatural] above the content's natural peek.
     */
    private class Peek(val natural: Int, val cap: Int, val applied: Int)

    private fun screenPeek(natural: Int, capOverNaturalDp: Int, statsHasFlight: Boolean): Peek = with(composeRule.density) {
        val dateBarBottom = 120.dp.roundToPx()
        val timeline = 72.dp.roundToPx()
        val gap = 8.dp.roundToPx()
        val layoutHeight = natural + capOverNaturalDp.dp.roundToPx() + dateBarBottom + 2 * gap + timeline
        // NativeMapScreen: naturalPeekPx
        val minPeekPx = 180.dp.roundToPx()
        val naturalPeek = min(natural, max(minPeekPx, (layoutHeight * 0.6f).roundToInt()))
        val cap = statsSheetMaxHeight(layoutHeight, dateBarBottom, timeline, gap, naturalPeek)
        val applied = replaySheetPeekPx(
            naturalPeek,
            cap,
            statsShown = true,
            statsHasFlight = statsHasFlight,
            layoutReady = true,
            minTravel = 48.dp.roundToPx(),
            minPeek = 48.dp.roundToPx(),
            room = layoutHeight - dateBarBottom - timeline - 2 * gap,
        )
        Peek(naturalPeek, cap, applied)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "en-w360dp-h800dp-420dpi")
    fun `F27 at the shortened Stats peek the time axis lies within the visible peek`() {
        var natural by mutableIntStateOf(0)
        var visible by mutableStateOf<Int?>(null)
        var cap by mutableStateOf<Int?>(null)
        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(LocalUnitFormatter provides formatter) {
                    val density = LocalDensity.current
                    val box = visible?.let { with(density) { Modifier.fillMaxWidth().height(it.toDp()).clipToBounds() } }
                        ?: Modifier.fillMaxWidth()
                    // As the screen's statsModifier: at most the cap, not the peek the sheet shows of it at rest
                    val capped = cap?.let {
                        with(density) { Modifier.wrapContentHeight(Alignment.Top, unbounded = true).heightIn(max = it.toDp()) }
                    } ?: Modifier
                    Box(box) {
                        HistoryStatsSheetContent(
                            view = view(),
                            details = details,
                            progress = { 0f },
                            onSeek = {},
                            onCollapsedHeight = { natural = it },
                            peekPx = visible,
                            modifier = capped,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        withClue("natural peek measured") { natural shouldBeGreaterThan 0 }

        // Natural peek ~182 dp, cap 18 dp above it: the peek is shortened to cap - 48 dp
        val peek = screenPeek(natural, capOverNaturalDp = 18, statsHasFlight = true)
        withClue("natural ${peek.natural} px, cap ${peek.cap} px, applied ${peek.applied} px: the peek is shortened") {
            (peek.applied < peek.natural) shouldBe true
        }
        composeRule.runOnIdle {
            visible = peek.applied
            cap = peek.cap
        }
        composeRule.waitForIdle()

        // The time axis is the graphs' bottom band, its labels drawn from its top at their full height
        val node = graphs().fetchSemanticsNode()
        val axisBottom = node.positionInRoot.y + node.size.height
        withClue("time axis bottom $axisBottom px vs visible peek ${peek.applied} px (natural ${peek.natural} px, cap ${peek.cap} px)") {
            axisBottom shouldBeLessThanOrEqual peek.applied.toFloat()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "en-w360dp-h800dp-420dpi")
    fun `F28 an empty Stats sheet's message lies within the peek the screen applies`() {
        var natural by mutableIntStateOf(0)
        var cap by mutableStateOf<Int?>(null)
        val empty = view(statsFlight = null, takeOff = null, landing = null, graph = null, statsEmpty = StatsEmpty.NO_FLIGHT)
        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(LocalUnitFormatter provides formatter) {
                    val density = LocalDensity.current
                    // As the screen's statsModifier: at most the cap, the sheet shows the peek of it at rest
                    val capped = cap?.let { with(density) { Modifier.heightIn(max = it.toDp()) } } ?: Modifier
                    Box(Modifier.fillMaxWidth()) {
                        HistoryStatsSheetContent(
                            view = empty,
                            details = details,
                            progress = { 0f },
                            onSeek = {},
                            onCollapsedHeight = { natural = it },
                            modifier = capped,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        withClue("natural peek measured") { natural shouldBeGreaterThan 0 }

        // A short screen: the cap 24 dp above the empty sheet's natural height, less than its 48 dp travel
        val peek = screenPeek(natural, capOverNaturalDp = 24, statsHasFlight = false)
        composeRule.runOnIdle { cap = peek.cap }
        composeRule.waitForIdle()

        val message = composeRule.onNodeWithText(string(R.string.map_history_stats_no_flight)).fetchSemanticsNode()
        val messageBottom = message.positionInRoot.y + message.size.height
        withClue("message bottom $messageBottom px vs applied peek ${peek.applied} px (natural ${peek.natural} px, cap ${peek.cap} px)") {
            messageBottom shouldBeLessThanOrEqual peek.applied.toFloat()
        }
    }

    /**
     * The peek NativeMapScreen applies while Stats shows a flight, for a map layout [layoutHeightDp] tall (a landscape
     * phone), with the date bar and timeline sizes of the other [screenPeek].
     */
    private fun screenPeek(natural: Int, layoutHeightDp: Int): Peek = with(composeRule.density) {
        val dateBarBottom = 120.dp.roundToPx()
        val timeline = 72.dp.roundToPx()
        val gap = 8.dp.roundToPx()
        val layoutHeight = layoutHeightDp.dp.roundToPx()
        val minPeekPx = 180.dp.roundToPx()
        val naturalPeek = min(natural, max(minPeekPx, (layoutHeight * 0.6f).roundToInt()))
        val cap = statsSheetMaxHeight(layoutHeight, dateBarBottom, timeline, gap, naturalPeek)
        val applied = replaySheetPeekPx(
            naturalPeek,
            cap,
            statsShown = true,
            statsHasFlight = true,
            layoutReady = true,
            minTravel = 48.dp.roundToPx(),
            minPeek = 48.dp.roundToPx(),
            room = layoutHeight - dateBarBottom - timeline - 2 * gap,
        )
        Peek(naturalPeek, cap, applied)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "en-w800dp-h360dp-420dpi")
    fun `F30 with a large font in landscape no graph caption is drawn outside its graph at the peek`() {
        val fontScale = 2f
        var natural by mutableIntStateOf(0)
        var visible by mutableStateOf<Int?>(null)
        var cap by mutableStateOf<Int?>(null)
        var measurer: TextMeasurer? = null
        var captionStyle: TextStyle? = null
        var scaledDensity: Density? = null
        composeRule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = fontScale)) {
                PreviewWrapper {
                    CompositionLocalProvider(LocalUnitFormatter provides formatter) {
                        val density = LocalDensity.current
                        scaledDensity = density
                        measurer = rememberTextMeasurer()
                        // MetricGraph's caption: labelSmall, its title in medium weight
                        captionStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium)
                        val box = visible?.let { with(density) { Modifier.fillMaxWidth().height(it.toDp()).clipToBounds() } }
                            ?: Modifier.fillMaxWidth()
                        val capped = cap?.let {
                            with(density) { Modifier.wrapContentHeight(Alignment.Top, unbounded = true).heightIn(max = it.toDp()) }
                        } ?: Modifier
                        Box(box) {
                            HistoryStatsSheetContent(
                                view = view(),
                                details = details,
                                progress = { 0f },
                                onSeek = {},
                                onCollapsedHeight = { natural = it },
                                peekPx = visible,
                                modifier = capped,
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        withClue("natural peek measured") { natural shouldBeGreaterThan 0 }

        val peek = screenPeek(natural, layoutHeightDp = 360)
        withClue("natural ${peek.natural} px, cap ${peek.cap} px, applied ${peek.applied} px: the peek is shortened") {
            (peek.applied < peek.natural) shouldBe true
        }
        composeRule.runOnIdle {
            visible = peek.applied
            cap = peek.cap
        }
        composeRule.waitForIdle()

        val density = scaledDensity.shouldNotBeNull()
        withClue("font scale applied") { density.fontScale shouldBe fontScale }
        // Both captions are one line of the same style; "Speed  420 kt" and "Altitude  …" measure the same height
        val captionHeight = composeRule.runOnIdle {
            measurer.shouldNotBeNull().measure("Speed  420 kt", captionStyle.shouldNotBeNull()).size.height
        }

        // The graphs' layout: the altitude plot, the speed plot, the time axis band
        val graphs = composeRule.onNode(graphsMatcher).fetchSemanticsNode()
        // SemanticsInfo.childrenInfo is Kotlin-internal in Compose UI 1.12; its JVM getter is public
        @Suppress("UNCHECKED_CAST")
        val children = (graphs.layoutInfo.javaClass.getMethod("getChildrenInfo").invoke(graphs.layoutInfo) as List<LayoutInfo>)
            .filter { it.isPlaced }
        withClue("graph children: ${children.map { it.height }}") { children.size shouldBe 3 }
        val (altitude, speed, axis) = children
        val top = graphs.positionInRoot.y
        fun yOf(info: LayoutInfo) = info.coordinates.localToRoot(androidx.compose.ui.geometry.Offset.Zero).y - top
        val dp = { px: Int -> px / density.density }
        val report = "applied peek ${peek.applied} px (${dp(peek.applied)} dp), natural ${peek.natural} px, cap ${peek.cap} px, " +
            "graphs ${graphs.size.height} px; altitude plot y=${yOf(altitude)} h=${altitude.height} px (${dp(altitude.height)} dp), " +
            "speed plot y=${yOf(speed)} h=${speed.height} px (${dp(speed.height)} dp), " +
            "axis band y=${yOf(axis)} h=${axis.height} px; caption height $captionHeight px (${dp(captionHeight)} dp); " +
            "speed caption bottom ${yOf(speed) + captionHeight} px vs axis band top ${yOf(axis)} px; " +
            "labels shown: altitude ${metricGraphLabelsShown(altitude.height, captionHeight)}, " +
            "speed ${metricGraphLabelsShown(speed.height, captionHeight)}"

        // A plot shorter than its caption draws no labels, as MetricGraph decides it
        fun captionInside(plot: LayoutInfo) =
            plot.height >= captionHeight || !metricGraphLabelsShown(plot.height, captionHeight)
        assertSoftly {
            withClue("altitude caption drawn outside its plot: $report") { captionInside(altitude) shouldBe true }
            withClue("speed caption drawn outside its plot into the axis band: $report") { captionInside(speed) shouldBe true }
        }
    }

    @Test
    fun `F30 a graph draws its labels only where its caption fits`() {
        metricGraphLabelsShown(plotHeight = 40, captionHeight = 32) shouldBe true
        metricGraphLabelsShown(plotHeight = 32, captionHeight = 32) shouldBe true
        metricGraphLabelsShown(plotHeight = 31, captionHeight = 32) shouldBe false
    }
}
