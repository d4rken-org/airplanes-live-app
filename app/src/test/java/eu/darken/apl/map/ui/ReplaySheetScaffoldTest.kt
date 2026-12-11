package eu.darken.apl.map.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryFlights.FlightEnd
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftDetails
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import testhelper.BaseComposeTest
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
class ReplaySheetScaffoldTest : BaseComposeTest() {

    // Fixture as HistoryStatsSheetRegressionTest: airborne from 10:00 to 10:30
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

    private val rangeStart = at(9, 55)
    private val rangeEnd = at(10, 35)

    private fun flight() = HistoryFlights.Flight(
        start = at(10, 0),
        end = at(10, 30),
        takeOff = FlightEnd.Seen(at(10, 0)),
        landing = FlightEnd.Seen(at(10, 30)),
        airborneMs = 30 * 60_000L,
        distanceMeters = 420_000.0,
        highestFeet = 35_000.0,
        fastestKnots = 450.0,
        speeds = listOf(HistoryFlights.SpeedPiece(at(10, 0), at(10, 30), 420.0)),
    )

    private fun view(cursor: Long = at(10, 10)) = NativeMapViewModel.HistoryView(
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
        statsFlight = HistoryFlights.FlightAt(flight(), rangeStart, rangeEnd, cursorInRange = cursor in rangeStart..rangeEnd),
        statsTakeOff = StatsEnd.Seen(at(10, 0)),
        statsLanding = StatsEnd.Seen(at(10, 30)),
        statsEmpty = null,
    )

    private val details = MapAircraftDetails(hex = "3C6444", registration = "D-AIAB", icaoType = "A20N")
    private val formatter = UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, java.util.Locale.ENGLISH)

    private class Sample(
        val frame: Int,
        val offset: Float?,
        val current: SheetValue,
        val target: SheetValue,
        val animating: Boolean,
    ) {
        override fun toString() = "#$frame offset=$offset current=$current target=$target animating=$animating"
    }

    private fun sample(frame: Int, state: SheetState) = Sample(
        frame,
        runCatching { state.requireOffset() }.getOrNull(),
        state.currentValue,
        state.targetValue,
        state.isAnimationRunning,
    )

    /** Bounded: an endless settle loop never idles, so no waitForIdle after the gesture. */
    private fun advanceFrames(state: SheetState, frames: Int): List<Sample> = (1..frames).map {
        composeRule.mainClock.advanceTimeByFrame()
        sample(it, state)
    }

    private fun traceOf(samples: List<Sample>): String =
        (samples.take(8).map { it.toString() } + "..." + samples.takeLast(3).map { it.toString() }).joinToString("; ")

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun `F23 a long swipe down on the expanded Stats sheet past its peek settles at the peek`() {
        lateinit var state: SheetState
        composeRule.setContent {
            // As NativeMapScreen: Hidden refused while the replay's highlight stays
            val refuses = replaySheetRefusesHidden(inHistory = true, highlighted = true, coveredBySheet = false)
            state = rememberReplaySheetState(refusesHidden = { refuses }, initialValue = SheetValue.Expanded)
            val scaffold = rememberBottomSheetScaffoldState(bottomSheetState = state)
            Box(Modifier.size(400.dp, 800.dp)) {
                BottomSheetScaffold(
                    scaffoldState = scaffold,
                    sheetPeekHeight = 150.dp,
                    sheetDragHandle = null,
                    sheetSwipeEnabled = sheetSwipeEnabled(selected = false, inHistory = true, highlighted = true, stats = true),
                    sheetContent = {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(500.dp)
                                .testTag("sheet"),
                        )
                    },
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        composeRule.waitForIdle()
        withClue("starts expanded") { state.currentValue shouldBe SheetValue.Expanded }

        // Expanded top at 300 dp, peek top at 650 dp, hidden at 800 dp: drag the top down to 790 dp
        val travel = with(composeRule.density) { 480.dp.toPx() }
        composeRule.onNodeWithTag("sheet").performTouchInput {
            swipeDown(startY = 10f, endY = 10f + travel, durationMillis = 400)
        }
        composeRule.waitForIdle()

        withClue("settled value after the swipe") {
            state.currentValue shouldBe SheetValue.PartiallyExpanded
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1000dp-mdpi")
    fun `F33 a long swipe down on the expanded Stats sheet past the bottom settles at the peek`() {
        lateinit var state: SheetState
        composeRule.setContent {
            val refuses = replaySheetRefusesHidden(inHistory = true, highlighted = true, coveredBySheet = false)
            state = rememberReplaySheetState(refusesHidden = { refuses }, initialValue = SheetValue.Expanded)
            val scaffold = rememberBottomSheetScaffoldState(bottomSheetState = state)
            Box(Modifier.size(400.dp, 800.dp)) {
                BottomSheetScaffold(
                    scaffoldState = scaffold,
                    sheetPeekHeight = 150.dp,
                    sheetDragHandle = null,
                    sheetSwipeEnabled = sheetSwipeEnabled(selected = false, inHistory = true, highlighted = true, stats = true),
                    sheetContent = {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(500.dp)
                                .testTag("sheet"),
                        )
                    },
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        composeRule.waitForIdle()
        withClue("starts expanded") { state.currentValue shouldBe SheetValue.Expanded }
        val density = composeRule.density
        val expandedAnchor = with(density) { 300.dp.toPx() }
        val peekAnchor = with(density) { (800.dp - 150.dp).toPx() }
        val hiddenAnchor = with(density) { 800.dp.toPx() }
        val start = sample(0, state)
        withClue("starts at the expanded anchor $expandedAnchor px: $start") {
            (abs((start.offset ?: Float.NaN) - expandedAnchor) <= 0.5f) shouldBe true
        }

        composeRule.mainClock.autoAdvance = false
        // Expanded top at 300 dp, hidden at 800 dp. Under Robolectric only every other 20 dp move reached the sheet
        // (it moved 300 dp for 600 dp of finger), so the finger travels 1200 dp to push the sheet past the bottom
        val step = with(density) { 20.dp.toPx() }
        // Down on the sheet, then 60 moves of 20 dp each 16 ms apart in root coordinates, which don't move with the sheet
        composeRule.onNodeWithTag("sheet").performTouchInput { down(Offset(centerX, 10f)) }
        var finger = Offset.Zero
        val trajectory = (1..60).map {
            composeRule.onRoot().performTouchInput {
                moveBy(Offset(0f, step), delayMillis = 16)
                finger = currentPosition() ?: Offset.Unspecified
            }
            sample(it, state)
        }
        val rootHeight = composeRule.onRoot().fetchSemanticsNode().size.height
        val beforeUp = trajectory.last()
        withClue("the drag holds the sheet on the hidden anchor $hiddenAnchor px before the finger lifts: $beforeUp") {
            (abs((beforeUp.offset ?: Float.NaN) - hiddenAnchor) <= 0.5f) shouldBe true
        }
        composeRule.onRoot().performTouchInput { up() }
        val afterSwipe = sample(0, state)
        // 120 frames, ~2 s: Material3's default sheet spring settles well within that
        val samples = advanceFrames(state, 120)
        val end = samples.last()
        val report = "anchors: expanded $expandedAnchor, peek $peekAnchor, hidden $hiddenAnchor px; " +
            "before up: $beforeUp; after up: $afterSwipe; frames: ${traceOf(samples)}"

        assertSoftly {
            withClue("settled value: $report") { end.current shouldBe SheetValue.PartiallyExpanded }
            withClue("animation still running: $report") { end.animating shouldBe false }
            withClue("offset not at the peek anchor: $report") {
                (abs((end.offset ?: Float.NaN) - peekAnchor) <= 0.5f) shouldBe true
            }
        }
    }

    @Test
    @Config(qualifiers = "en-w412dp-h915dp-420dpi")
    fun `F34 the Stats content's height does not change with the sheet's progress`() {
        var progress by mutableFloatStateOf(0f)
        var height = 0
        var capPx = 0
        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(LocalUnitFormatter provides formatter) {
                    val density = LocalDensity.current
                    // As NativeMapScreen's statsMaxHeight on a 915 dp layout with the date bar and timeline of F27
                    val cap = with(density) {
                        statsSheetMaxHeight(
                            layoutHeight = 915.dp.roundToPx(),
                            dateBarBottom = 120.dp.roundToPx(),
                            timelineHeight = 72.dp.roundToPx(),
                            gap = 8.dp.roundToPx(),
                            peek = 180.dp.roundToPx(),
                        )
                    }
                    capPx = cap
                    Box(Modifier.fillMaxWidth()) {
                        HistoryStatsSheetContent(
                            view = view(),
                            details = details,
                            progress = { progress },
                            onSeek = {},
                            onCollapsedHeight = {},
                            modifier = Modifier
                                .onSizeChanged { height = it.height }
                                .heightIn(max = with(density) { cap.toDp() }),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        fun heightAt(value: Float): Int {
            composeRule.runOnIdle { progress = value }
            composeRule.waitForIdle()
            return height
        }

        val atPeek = heightAt(0f)
        val halfway = heightAt(0.5f)
        val atExpanded = heightAt(1f)
        val report = "cap $capPx px; height at progress 0: $atPeek px, 0.5: $halfway px, 1: $atExpanded px"
        withClue("measured: $report") { atPeek shouldBeGreaterThan 0 }
        assertSoftly {
            withClue("progress 0.5 vs 0: $report") { halfway shouldBe atPeek }
            withClue("progress 1 vs 0: $report") { atExpanded shouldBe atPeek }
        }
    }

    @Test
    @Config(qualifiers = "en-w412dp-h915dp-420dpi")
    fun `F34 a fling up from the Stats sheet's peek settles expanded`() {
        // On the identity row, above the graphs' scroll: the sheet's own drag
        flingUpFromPeek(startYDp = 20, label = "F34B")
    }

    @Test
    @Config(qualifiers = "en-w412dp-h915dp-420dpi")
    fun `F34 a fling up on the Stats graphs from the peek settles expanded`() {
        // On the graphs, inside their verticalScroll: the drag reaches the sheet through nested scroll
        flingUpFromPeek(startYDp = 100, label = "F34N")
    }

    @Test
    @Config(qualifiers = "en-w412dp-h915dp-420dpi")
    fun `F34 a held drag up on the Stats graphs from the peek follows the finger`() {
        flingUpFromPeek(startYDp = 100, label = "F34H", holdFirst = true)
    }

    @Test
    @Config(qualifiers = "en-w412dp-h915dp-420dpi")
    fun `F34 a held drag up on the Stats identity from the peek follows the finger`() {
        flingUpFromPeek(startYDp = 20, label = "F34I", holdFirst = true)
    }

    /** Control: the same drag with the content's height fixed at its expanded one, so the anchors don't move. */
    @Test
    @Config(qualifiers = "en-w412dp-h915dp-420dpi")
    fun `control a held drag up on the Stats graphs follows the finger with progress pinned at 1`() {
        flingUpFromPeek(startYDp = 100, label = "CTRL", holdFirst = true, pinProgress = true)
    }

    private fun flingUpFromPeek(startYDp: Int, label: String, holdFirst: Boolean = false, pinProgress: Boolean = false) {
        lateinit var state: SheetState
        var layoutHeight by mutableIntStateOf(0)
        var statsHeight by mutableIntStateOf(0)
        var natural by mutableIntStateOf(0)
        var peekPx = 0
        var capPx = 0
        var progressOf: () -> Float = { Float.NaN }
        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(LocalUnitFormatter provides formatter) {
                    val density = LocalDensity.current
                    state = rememberReplaySheetState(refusesHidden = { true }, initialValue = SheetValue.PartiallyExpanded)
                    val scaffold = rememberBottomSheetScaffoldState(bottomSheetState = state)
                    Box(
                        Modifier
                            .fillMaxSize()
                            .onSizeChanged { layoutHeight = it.height },
                    ) {
                        // As NativeMapScreen: naturalPeekPx, statsMaxHeight, replaySheetPeekPx with F27's date bar and timeline
                        val (peek, cap) = with(density) {
                            val minPeek = 180.dp.roundToPx()
                            val naturalPeek = when {
                                natural == 0 || layoutHeight == 0 -> minPeek
                                else -> min(natural, max(minPeek, (layoutHeight * 0.6f).roundToInt()))
                            }
                            val dateBarBottom = 120.dp.roundToPx()
                            val timeline = 72.dp.roundToPx()
                            val gap = 8.dp.roundToPx()
                            val cap = statsSheetMaxHeight(layoutHeight, dateBarBottom, timeline, gap, naturalPeek)
                            val peek = replaySheetPeekPx(
                                naturalPeek = naturalPeek,
                                cap = cap,
                                statsShown = true,
                                statsHasFlight = true,
                                layoutReady = layoutHeight > 0,
                                minTravel = 48.dp.roundToPx(),
                                minPeek = 48.dp.roundToPx(),
                                room = layoutHeight - dateBarBottom - timeline - 2 * gap,
                            )
                            peek to cap
                        }
                        peekPx = peek
                        capPx = cap
                        // As NativeMapScreen's sheetProgress
                        val progress: () -> Float = {
                            val expandedTop = if (statsHeight > 0) max(layoutHeight - max(statsHeight, peek), 0) else 0
                            sheetProgressOf(
                                offset = runCatching { state.requireOffset() }.getOrNull(),
                                layoutHeight = layoutHeight,
                                peek = peek,
                                expandedTop = expandedTop,
                                expanded = state.currentValue == SheetValue.Expanded,
                            )
                        }
                        progressOf = progress
                        BottomSheetScaffold(
                            scaffoldState = scaffold,
                            sheetPeekHeight = with(density) { peek.toDp() },
                            sheetDragHandle = null,
                            sheetSwipeEnabled = sheetSwipeEnabled(selected = false, inHistory = true, highlighted = true, stats = true),
                            sheetContent = {
                                HistoryStatsSheetContent(
                                    view = view(),
                                    details = details,
                                    progress = if (pinProgress) { { 1f } } else progress,
                                    onSeek = {},
                                    onCollapsedHeight = { natural = it },
                                    onExpand = {},
                                    onCollapse = {},
                                    peekPx = peek,
                                    modifier = Modifier
                                        .testTag("stats")
                                        .onSizeChanged { statsHeight = it.height }
                                        .heightIn(max = with(density) { cap.toDp() }),
                                )
                            },
                        ) { Box(Modifier.fillMaxSize()) }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        val start = sample(0, state)
        val restReport = "layout $layoutHeight px, peek $peekPx px, cap $capPx px, stats content $statsHeight px, " +
            "natural $natural px, progress ${progressOf()}; $start"
        withClue("starts at the peek: $restReport") { state.currentValue shouldBe SheetValue.PartiallyExpanded }
        withClue("the content is taller than the peek, the sheet can rise: $restReport") { statsHeight shouldBeGreaterThan peekPx }

        composeRule.mainClock.autoAdvance = false
        val density = composeRule.density
        val startY = with(density) { startYDp.dp.toPx() }
        val travel = with(density) { 120.dp.toPx() }
        if (holdFirst) {
            // A slow drag up in 12 steps of 10 dp, 32 ms apart, held before lifting: the sheet should follow the finger
            composeRule.onNodeWithTag("stats").performTouchInput { down(Offset(centerX, startY)) }
            val drag = (1..12).map {
                composeRule.onRoot().performTouchInput { moveBy(Offset(0f, -travel / 12), delayMillis = 32) }
                sample(it, state)
            }
            val held = drag.last()
            val moved = (start.offset ?: Float.NaN) - (held.offset ?: Float.NaN)
            val dragReport = "start y $startYDp dp; finger moved ${travel} px up; sheet moved $moved px " +
                "(at rest ${start.offset}, held ${held.offset}); stats content now $statsHeight px, progress now ${progressOf()}; " +
                "drag: ${drag.joinToString("; ")}"
            composeRule.onRoot().performTouchInput { up() }
            val afterUp = advanceFrames(state, 120).last()
            // Never further than the finger went; the drag moves the sheet at all
            withClue("the held sheet follows the finger, not past it: $dragReport") {
                (moved > 0f && moved <= travel + 1f) shouldBe true
            }
            return
        }
        composeRule.onNodeWithTag("stats").performTouchInput {
            swipeUp(startY = startY, endY = startY - travel, durationMillis = 80)
        }
        val afterSwipe = sample(0, state)
        val samples = advanceFrames(state, 120)
        val end = samples.last()
        val expandedAnchor = max(layoutHeight - statsHeight, 0).toFloat()
        val report = "start y $startYDp dp; layout $layoutHeight px, peek $peekPx px, cap $capPx px, stats content now $statsHeight px, " +
            "expanded anchor now $expandedAnchor px, progress now ${progressOf()}; at rest: $start; after swipe: $afterSwipe; " +
            "frames: ${traceOf(samples)}"

        assertSoftly {
            withClue("settled value: $report") { end.current shouldBe SheetValue.Expanded }
            withClue("animation still running: $report") { end.animating shouldBe false }
            withClue("offset not at the expanded anchor: $report") {
                (abs((end.offset ?: Float.NaN) - expandedAnchor) <= 0.5f) shouldBe true
            }
        }
    }
}
