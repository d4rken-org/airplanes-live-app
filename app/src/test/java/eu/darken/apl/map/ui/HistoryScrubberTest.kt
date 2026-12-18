package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayCoverage
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.map.core.ReplaySource
import eu.darken.apl.map.core.ReplayTail
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import testhelper.BaseComposeTest
import java.time.LocalDate
import java.time.ZoneId

class HistoryScrubberTest : BaseComposeTest() {

    private var retries = 0
    private var statsToggles = 0
    private var wholeDayToggles = 0

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val utc = ZoneId.of("UTC")
    private val day = ReplayDay.of(LocalDate.of(2026, 10, 14), utc)

    /** Seen from 10:00 to 10:30. */
    private val timeline = HistoryTimeline(
        AircraftHistoryTracks.Track(
            (0..30).map { TrailPoint(50.0, 8.0, 35_000.0, day.start + 10 * 3_600_000L + it * 60_000L) },
            300_000L,
            day.start,
            day.end,
        ),
        utc,
    )

    /** A session of three aircraft, 12:00 to 13:00 not loaded; [hex] highlights one of them. */
    private fun view(
        failed: Boolean = false,
        buffering: Boolean = false,
        retryable: Boolean = false,
        terminal: Boolean = false,
        hex: String? = null,
        airborneOnly: Boolean = false,
        reducedDetail: Boolean = false,
        statsOn: Boolean = false,
        wholeDay: Boolean = false,
        wholeDayOffered: Boolean = false,
        cursor: Long = day.start + 11 * 3_600_000L,
        shownStart: Long = day.start,
        shownEnd: Long = day.end,
    ) = NativeMapViewModel.HistoryView(
        zone = utc,
        day = day,
        cursor = cursor,
        playing = buffering,
        speed = 300,
        canGoBack = false,
        canGoForward = false,
        coverage = ReplayCoverage(
            stretches = listOf(day.start + 10 * 3_600_000L to day.start + 11 * 3_600_000L),
            sightings = emptyList(),
            notLoaded = listOf(day.start + 12 * 3_600_000L to day.start + 13 * 3_600_000L),
            failed = failed,
        ),
        buffering = buffering,
        aircraftCount = 3,
        retryable = retryable,
        terminal = terminal,
        hex = hex,
        timeline = timeline.takeIf { hex != null },
        aircraftDay = timeline.day(day.date).takeIf { hex != null },
        airborneOnly = airborneOnly,
        reducedDetail = reducedDetail,
        statsOn = statsOn,
        wholeDay = wholeDay,
        wholeDayOffered = wholeDayOffered,
        shownStart = shownStart,
        shownEnd = shownEnd,
    )

    private val seeks = mutableListOf<Long>()

    private fun setScrubber(view: NativeMapViewModel.HistoryView, modifier: Modifier = Modifier) = composeRule.setContent {
        PreviewWrapper {
            Box(modifier) {
                HistoryScrubber(
                    view = view,
                    follow = false,
                    onSeek = { seeks += it },
                    onTogglePlaying = {},
                    onCycleSpeed = {},
                    onToggleFollow = {},
                    onRetry = { retries++ },
                    onToggleStats = { statsToggles++ },
                    onToggleWholeDay = { wholeDayToggles++ },
                )
            }
        }
    }

    private val statsLabel get() = context.getString(R.string.map_history_stats)
    private val statsDescription get() = context.getString(R.string.map_history_stats_description)
    private val wholeDayLabel get() = context.getString(R.string.map_history_whole_day)
    private val wholeDayDescription get() = context.getString(R.string.map_history_whole_day_description, ReplayTail.TAIL_MS / 60_000)
    private val moreOptions get() = context.getString(R.string.map_history_more_options)

    private fun openMenu() {
        composeRule.onNodeWithContentDescription(moreOptions).performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun `a failed hour offers a retry that asks again`() {
        // An ordinary failure, e.g. the connection dropped: no problem holds the session
        setScrubber(view(failed = true, retryable = false, terminal = false))

        composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_retry))
            .assertHasClickAction()
            .performClick()

        retries shouldBe 1
    }

    @Test
    fun `a problem holding the whole session offers a retry too`() {
        setScrubber(view(failed = false, retryable = true))

        composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_retry))
            .assertHasClickAction()
            .performClick()

        retries shouldBe 1
    }

    @Test
    fun `without a failed hour there is no retry`() {
        setScrubber(view(failed = false))

        composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_retry)).assertDoesNotExist()
    }

    /** Stats on for the aircraft seen 10:00 to 10:30, its flight list [legs], the day loaded. */
    private fun statsListView(legs: StatsLegs): NativeMapViewModel.HistoryView {
        val snapshot = ReplaySnapshot(mapOf("AAAAAA" to timeline), ReplayLoad.loaded(day.start, day.end), highlight = "AAAAAA", version = 0)
        return HistoryViews(listOf(day.date), utc, day.start, day.end)
            .of(MapFrames.State(day = day.date, cursor = day.start + 10 * 3_600_000L), snapshot, stats = true, legs = legs)
    }

    @Test
    fun `a Stats flight list not ready yet offers a retry that asks again`() {
        val view = statsListView(StatsLegs.NotReady)
        view.statsEmpty shouldBe StatsEmpty.NOT_READY

        setScrubber(view)

        composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_retry))
            .assertHasClickAction()
            .performClick()

        retries shouldBe 1
    }

    @Test
    fun `a Stats flight list that asking again can't help offers no retry`() {
        val view = statsListView(StatsLegs.Failed(retryable = false))
        view.statsEmpty shouldBe StatsEmpty.FAILED

        setScrubber(view)

        composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_retry)).assertDoesNotExist()
    }

    @Test
    fun `playback waiting for an hour shows it is loading`() {
        setScrubber(view(buffering = true))

        composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_buffering)).assertExists()
        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists()
    }

    @Test
    fun `playback that is not waiting shows no loading`() {
        setScrubber(view(buffering = false))

        composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_buffering)).assertDoesNotExist()
        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
    }

    @Test
    fun `a watch changed on the server fails its hour but offers no retry`() {
        // What an area session holds after a 409 revision_conflict: the picked hour FAILED, loading held by WATCH_CHANGED
        val picked = day.start + 12 * 3_600_000L
        val load = ReplayLoad(day.start, day.end).with(picked, ReplayLoad.HourState.FAILED)
        val snapshot = ReplaySnapshot(emptyMap(), load, highlight = null, version = 0)
        val view = HistoryViews(listOf(day.date), utc, day.start, day.end, airborneOnly = true)
            .of(MapFrames.State(day = day.date, cursor = picked), snapshot, ReplaySource.Problem.WATCH_CHANGED)
        view.coverage.failed shouldBe true
        view.retryable shouldBe false

        setScrubber(view)

        composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_retry)).assertDoesNotExist()
    }

    @Test
    fun `the replay's notes are not part of the scrubber`() {
        setScrubber(view(airborneOnly = true, reducedDetail = true))

        composeRule.onNodeWithText(context.getString(R.string.map_history_airborne_only)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.map_history_simplified_tracks)).assertDoesNotExist()
        composeRule.onNodeWithText("Tracks simplified, too many to draw in full").assertDoesNotExist()
    }

    @Test
    fun `without anything to offer there is no menu`() {
        setScrubber(view())

        composeRule.onNodeWithContentDescription(moreOptions).assertDoesNotExist()
        composeRule.onNodeWithText(statsLabel).assertDoesNotExist()
    }

    @Test
    fun `the menu button says what it opens`() {
        setScrubber(view(hex = "ABC123"))

        composeRule.onNodeWithContentDescription(moreOptions)
            .assertHasClickAction()
            .assertIsDisplayed()
    }

    @Test
    fun `Stats is not in the row, only in the menu`() {
        setScrubber(view(hex = "ABC123"))

        composeRule.onNodeWithText(statsLabel).assertDoesNotExist()
        openMenu()
        composeRule.onNodeWithText(statsLabel).assertIsDisplayed()
    }

    @Test
    fun `without a highlighted aircraft the menu has no Stats`() {
        // Pinned aircraft replayed without a selection
        setScrubber(view(wholeDayOffered = true))
        openMenu()

        composeRule.onNodeWithText(statsLabel).assertDoesNotExist()
        composeRule.onNodeWithText(wholeDayLabel).assertIsDisplayed()
    }

    @Test
    fun `an area replay offers only Whole day, also with a highlighted aircraft`() {
        setScrubber(view(hex = "ABC123", airborneOnly = true, wholeDayOffered = true))
        openMenu()

        composeRule.onNodeWithText(statsLabel).assertDoesNotExist()
        composeRule.onNodeWithText(wholeDayLabel).assertIsDisplayed()
    }

    @Test
    fun `a single replay offers only Stats`() {
        setScrubber(view(hex = "ABC123"))
        openMenu()

        composeRule.onNodeWithText(statsLabel).assertIsDisplayed()
        composeRule.onNodeWithText(wholeDayLabel).assertDoesNotExist()
    }

    @Test
    fun `pinned aircraft with a highlight offer Stats, then Whole day`() {
        setScrubber(view(hex = "ABC123", wholeDayOffered = true))
        openMenu()

        val stats = composeRule.onNodeWithText(statsLabel).getUnclippedBoundsInRoot()
        val wholeDay = composeRule.onNodeWithText(wholeDayLabel).getUnclippedBoundsInRoot()
        (stats.bottom <= wholeDay.top) shouldBe true
        composeRule.onNode(hasText(statsDescription), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNode(hasText(wholeDayDescription), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `a highlighted aircraft offers Stats, off until turned on`() {
        setScrubber(view(hex = "ABC123"))
        openMenu()

        composeRule.onNodeWithText(statsLabel)
            .assertIsOff()
            .performClick()

        statsToggles shouldBe 1
        composeRule.onNodeWithText(statsLabel).assertDoesNotExist()
    }

    @Test
    fun `Stats turned on shows as checked`() {
        setScrubber(view(hex = "ABC123", statsOn = true))
        openMenu()

        composeRule.onNodeWithText(statsLabel).assertIsOn()
    }

    @Test
    fun `Whole day off shows as unchecked`() {
        setScrubber(view(wholeDayOffered = true, wholeDay = false))
        openMenu()

        composeRule.onNodeWithText(wholeDayLabel).assertIsOff()
    }

    @Test
    fun `Whole day on shows as checked`() {
        setScrubber(view(wholeDayOffered = true, wholeDay = true))
        openMenu()

        composeRule.onNodeWithText(wholeDayLabel).assertIsOn()
    }

    @Test
    fun `tapping Whole day toggles it once and closes the menu`() {
        setScrubber(view(hex = "ABC123", wholeDayOffered = true))
        openMenu()

        composeRule.onNodeWithText(wholeDayLabel).performClick()
        composeRule.waitForIdle()

        wholeDayToggles shouldBe 1
        statsToggles shouldBe 0
        composeRule.onNodeWithText(wholeDayLabel).assertDoesNotExist()
        composeRule.onNodeWithText(statsLabel).assertDoesNotExist()
    }

    @Test
    @Config(fontScale = 1.5f)
    fun `at font scale 1_5 the menu drops its descriptions but keeps the labels`() {
        assertLabelsWithoutDescriptions(1.5f)
    }

    @Test
    @Config(fontScale = 2f)
    fun `at font scale 2 the menu drops its descriptions but keeps the labels`() {
        assertLabelsWithoutDescriptions(2f)
    }

    private fun assertLabelsWithoutDescriptions(fontScale: Float) {
        setScrubber(view(hex = "ABC123", wholeDayOffered = true, wholeDay = true))
        composeRule.density.fontScale shouldBe fontScale
        openMenu()

        composeRule.onNodeWithText(statsLabel).assertIsDisplayed()
        composeRule.onNodeWithText(wholeDayLabel).assertIsDisplayed().assertIsOn()
        composeRule.onNode(hasText(statsDescription), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNode(hasText(wholeDayDescription), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `a narrow row drops the label of Follow but keeps its description and the menu`() {
        // Text widths depend on the graphics mode, so the width lies between the measured full and compact rows
        var hostWidth by mutableStateOf(1000.dp)
        setScrubber(
            view(hex = "ABC123"),
            Modifier.composed { Modifier.wrapContentWidth(Alignment.Start, unbounded = true).width(hostWidth) },
        )
        val followLabel = context.getString(R.string.map_control_follow)
        val rowStart = composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_play))
            .getUnclippedBoundsInRoot().left
        composeRule.onNodeWithText(followLabel).assertIsDisplayed()
        val fullWidth = composeRule.onNodeWithContentDescription(moreOptions).getUnclippedBoundsInRoot().right - rowStart
        composeRule.runOnIdle { hostWidth = fullWidth - 1.dp }
        val compactWidth = composeRule.onNodeWithContentDescription(moreOptions).getUnclippedBoundsInRoot().right - rowStart
        composeRule.runOnIdle { hostWidth = (fullWidth + compactWidth) / 2 }

        // The row measured at full width to pick compact stays in the semantics tree, unplaced
        assertNoneDisplayed(followLabel)
        composeRule.onNodeWithContentDescription(followLabel).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(moreOptions).assertIsDisplayed()
    }

    // A newest date replayed up to 14:30:00.003, from 08:00: an odd span that a Float would round
    private val clippedStart = day.start + 8 * 3_600_000L
    private val clippedEnd = day.start + 14 * 3_600_000L + 30 * 60_000L + 3

    private fun clippedView(cursor: Long = day.start + 11 * 3_600_000L) =
        view(cursor = cursor, shownStart = clippedStart, shownEnd = clippedEnd)

    private val timelineNode get() = composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_timeline))

    private fun progress(): Float =
        timelineNode.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun setProgress(value: Float) {
        timelineNode.performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        composeRule.waitForIdle()
    }

    /** The time one px of the timeline stands for, over `[start, end)`. */
    private fun msPerPx(start: Long, end: Long): Long {
        val width = timelineNode.fetchSemanticsNode().size.width
        return (end - start) / width + 1
    }

    @Test
    fun `a clipped timeline shows the cursor's place in the shown range`() {
        val cursor = day.start + 11 * 3_600_000L
        setScrubber(clippedView(cursor))

        progress() shouldBe ((cursor - clippedStart).toDouble() / (clippedEnd - clippedStart)).toFloat()
    }

    @Test
    fun `a cursor resting at the shown range's end is at the timeline's end`() {
        setScrubber(clippedView(cursor = clippedEnd))

        progress() shouldBe 1f
    }

    @Test
    fun `setting a clipped timeline's progress seeks within the shown range`() {
        setScrubber(clippedView())

        setProgress(0f)
        setProgress(1f)

        seeks shouldBe listOf(clippedStart, clippedEnd - 1)
    }

    @Test
    fun `dragging past a clipped timeline's right edge seeks to the shown range's last ms`() {
        setScrubber(clippedView())

        timelineNode.performTouchInput { swipe(center, Offset(width + 8f, centerY)) }
        composeRule.waitForIdle()

        seeks.isNotEmpty() shouldBe true
        seeks.last() shouldBe clippedEnd - 1
    }

    @Test
    fun `dragging past a clipped timeline's left edge seeks to the shown range's start`() {
        setScrubber(clippedView())

        timelineNode.performTouchInput { swipe(center, Offset(-8f, centerY)) }
        composeRule.waitForIdle()

        seeks.isNotEmpty() shouldBe true
        seeks.last() shouldBe clippedStart
    }

    @Test
    fun `a tap in a clipped timeline's middle seeks to the shown range's middle`() {
        setScrubber(clippedView())

        timelineNode.performTouchInput { click(center) }
        composeRule.waitForIdle()

        val middle = clippedStart + (clippedEnd - clippedStart) / 2
        val tolerance = msPerPx(clippedStart, clippedEnd)
        seeks.size shouldBe 1
        seeks.single() shouldBeInRange (middle - tolerance)..(middle + tolerance)
    }

    @Test
    fun `a full day's timeline still maps to the whole day`() {
        setScrubber(view())

        progress() shouldBe (11.0 / 24.0).toFloat()
        setProgress(0f)
        setProgress(1f)
        timelineNode.performTouchInput { click(center) }
        composeRule.waitForIdle()

        seeks.take(2) shouldBe listOf(day.start, day.end - 1)
        val middle = day.start + 12 * 3_600_000L
        val tolerance = msPerPx(day.start, day.end)
        seeks[2] shouldBeInRange (middle - tolerance)..(middle + tolerance)
    }

    private fun assertNoneDisplayed(text: String) {
        val nodes = composeRule.onAllNodesWithText(text)
        repeat(nodes.fetchSemanticsNodes().size) { nodes[it].assertIsNotDisplayed() }
    }
}
