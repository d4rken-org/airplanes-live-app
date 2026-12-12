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
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import java.time.LocalDate
import java.time.ZoneId

class HistoryScrubberTest : BaseComposeTest() {

    private var retries = 0
    private var statsToggles = 0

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
    ) = NativeMapViewModel.HistoryView(
        zone = utc,
        day = day,
        cursor = day.start + 11 * 3_600_000L,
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
    )

    private fun setScrubber(view: NativeMapViewModel.HistoryView, modifier: Modifier = Modifier) = composeRule.setContent {
        PreviewWrapper {
            Box(modifier) {
                HistoryScrubber(
                    view = view,
                    follow = false,
                    onSeek = {},
                    onTogglePlaying = {},
                    onCycleSpeed = {},
                    onToggleFollow = {},
                    onRetry = { retries++ },
                    onToggleStats = { statsToggles++ },
                )
            }
        }
    }

    private val statsLabel get() = context.getString(R.string.map_history_stats)
    private val showStats get() = context.getString(R.string.map_history_stats_show)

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
        val view = HistoryViews(listOf(day.date), utc, airborneOnly = true)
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
    fun `without a highlighted aircraft there is no Stats toggle`() {
        setScrubber(view())

        composeRule.onNodeWithText(statsLabel).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(showStats).assertDoesNotExist()
    }

    @Test
    fun `an area replay has no Stats toggle, also with a highlighted aircraft`() {
        setScrubber(view(hex = "ABC123", airborneOnly = true))

        composeRule.onNodeWithText(statsLabel).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(showStats).assertDoesNotExist()
    }

    @Test
    fun `a highlighted aircraft offers the Stats toggle, off until turned on`() {
        setScrubber(view(hex = "ABC123"))

        composeRule.onNodeWithText(statsLabel)
            .assertIsOff()
            .performClick()

        statsToggles shouldBe 1
    }

    @Test
    fun `Stats turned on shows as on`() {
        setScrubber(view(hex = "ABC123", statsOn = true))

        composeRule.onNodeWithText(statsLabel).assertIsOn()
    }

    @Test
    fun `a narrow row drops the labels of Follow and Stats but keeps their descriptions`() {
        // Text widths depend on the graphics mode, so the width lies between the measured full and compact rows
        var hostWidth by mutableStateOf(1000.dp)
        setScrubber(
            view(hex = "ABC123"),
            Modifier.composed { Modifier.wrapContentWidth(Alignment.Start, unbounded = true).width(hostWidth) },
        )
        val rowStart = composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_play))
            .getUnclippedBoundsInRoot().left
        val fullWidth = composeRule.onNodeWithText(statsLabel).getUnclippedBoundsInRoot().right - rowStart
        composeRule.runOnIdle { hostWidth = fullWidth - 1.dp }
        val compactWidth = composeRule.onNodeWithContentDescription(showStats).getUnclippedBoundsInRoot().right - rowStart
        composeRule.runOnIdle { hostWidth = (fullWidth + compactWidth) / 2 }

        // The row measured at full width to pick compact stays in the semantics tree, unplaced
        assertNoneDisplayed(statsLabel)
        assertNoneDisplayed(context.getString(R.string.map_control_follow))
        composeRule.onNodeWithContentDescription(showStats).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.map_control_follow)).assertIsDisplayed()
    }

    private fun assertNoneDisplayed(text: String) {
        val nodes = composeRule.onAllNodesWithText(text)
        repeat(nodes.fetchSemanticsNodes().size) { nodes[it].assertIsNotDisplayed() }
    }
}
