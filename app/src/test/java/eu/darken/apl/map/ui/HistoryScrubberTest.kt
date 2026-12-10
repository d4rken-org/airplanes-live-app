package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayCoverage
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.map.core.ReplaySource
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import java.time.LocalDate
import java.time.ZoneId

class HistoryScrubberTest : BaseComposeTest() {

    private var retries = 0

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val utc = ZoneId.of("UTC")
    private val day = ReplayDay.of(LocalDate.of(2026, 10, 14), utc)

    /** A session of three aircraft without a highlight, 12:00 to 13:00 not loaded. */
    private fun view(
        failed: Boolean = false,
        buffering: Boolean = false,
        retryable: Boolean = false,
        terminal: Boolean = false,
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
    )

    private fun setScrubber(view: NativeMapViewModel.HistoryView) = composeRule.setContent {
        PreviewWrapper {
            HistoryScrubber(
                view = view,
                follow = false,
                onSeek = {},
                onTogglePlaying = {},
                onCycleSpeed = {},
                onToggleFollow = {},
                onRetry = { retries++ },
            )
        }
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
}
