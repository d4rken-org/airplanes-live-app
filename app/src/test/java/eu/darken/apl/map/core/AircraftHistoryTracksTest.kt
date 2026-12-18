package eu.darken.apl.map.core

import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class AircraftHistoryTracksTest : BaseTest() {

    @Test
    fun `segments keep where each point comes from through ordering and the cap`() {
        fun located(minute: Int, provenance: AircraftHistoryTracks.Provenance) =
            AircraftHistoryTracks.HistoryPoint(TrailPoint(50.0, 8.0, 35_000.0, minute * 60_000L), provenance)
        val first = AircraftHistoryTracks.Segment.bounded(
            listOf(located(2, AircraftHistoryTracks.Provenance.SYNTHETIC), located(1, AircraftHistoryTracks.Provenance.OBSERVED))
        )
        val second = AircraftHistoryTracks.Segment.bounded(
            listOf(located(4, AircraftHistoryTracks.Provenance.HALO), located(3, AircraftHistoryTracks.Provenance.OBSERVED))
        )
        first.points.map { it.observedAt / 60_000L } shouldBe listOf(1L, 2L)
        second.bounds shouldBe AircraftHistoryTracks.Bounds(3 * 60_000L, 3 * 60_000L)

        val (kept, omittedUntil) = AircraftHistoryTracks(maxPoints = 3).cap(listOf(first, second))

        kept.map { segment -> segment.points.map { it.provenance } } shouldBe listOf(
            listOf(AircraftHistoryTracks.Provenance.SYNTHETIC),
            listOf(AircraftHistoryTracks.Provenance.OBSERVED, AircraftHistoryTracks.Provenance.HALO),
        )
        kept.first().bounds shouldBe first.bounds
        omittedUntil shouldBe 2 * 60_000L
        AircraftHistoryTracks().cap(listOf(first, second)) shouldBe (listOf(first, second) to null)
    }
}
