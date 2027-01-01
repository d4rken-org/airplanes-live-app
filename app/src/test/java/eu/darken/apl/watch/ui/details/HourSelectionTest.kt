package eu.darken.apl.watch.ui.details

import eu.darken.apl.watch.core.history.HourAircraft
import eu.darken.apl.watch.core.history.HourAircraftState
import eu.darken.apl.watch.core.history.HourCoverage
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant

class HourSelectionTest : BaseTest() {

    @Test
    fun `a picked hour the grid doesn't show replays when its aircraft are listed`() {
        val now = Instant.parse("2026-12-31T12:30:00Z")
        val hour = Instant.parse("2026-12-31T10:00:00Z")
        val selection = WatchDetailsViewModel.HourSelection(
            range = WatchDetailsViewModel.HourSelection.rangeAt(now),
            selected = listOf(hour),
            selectedSlot = null,
            aircraft = HourAircraftState.Complete(
                aircraft = listOf(HourAircraft(hex = "3C6444", lastSeenAt = hour.plusSeconds(600))),
                provisional = false,
                coverage = HourCoverage.FULL,
            ),
            replayHours = true,
        )

        selection.canReplayHours shouldBe true
    }
}
