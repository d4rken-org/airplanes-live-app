package eu.darken.apl.map.ui

import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryFlights.AltitudePiece
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class HistoryStatsAltitudeAtTest : BaseTest() {

    @Test
    fun `F16 at the last known altitude before a gap the altitude is that altitude`() {
        // Pieces are contiguous edges, as series() builds them: Known ends where the Gap starts
        val series = HistoryFlights.FlightSeries(
            altitude = listOf(
                AltitudePiece.Known(from = 0L, to = 60_000L, fromFeet = 5_000.0, toFeet = 6_000.0),
                AltitudePiece.Gap(from = 60_000L, to = 660_000L),
                AltitudePiece.Known(from = 660_000L, to = 720_000L, fromFeet = 7_000.0, toFeet = 8_000.0),
            ),
            speed = emptyList(),
            maxAltitudeFeet = 8_000.0,
            minAltitudeFeet = 5_000.0,
            maxKnots = null,
        )

        series.altitudeAt(60_000L) shouldBe 6_000.0
    }
}
