package eu.darken.apl.map.ui

import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryTimeline
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** A [StatsLegsLoader.Factory] whose loader shows [state], whatever its key; [key] is what the view model handed it. */
internal class FakeStatsLegs {
    val state = MutableStateFlow<StatsLegs>(StatsLegs.Off)
    var key: Flow<StatsLegsKey?>? = null
        private set
    var retries = 0
        private set

    val loader: StatsLegsLoader = mockk {
        every { state } returns this@FakeStatsLegs.state
        every { retry() } answers { this@FakeStatsLegs.retries += 1 }
    }

    val factory: StatsLegsLoader.Factory = mockk {
        every { create(any(), any(), any(), any()) } answers {
            key = secondArg()
            loader
        }
    }
}

/** A leg from [firstAt] to [lastAt], by default with both ends seen on the ground. */
internal fun testLeg(
    firstAt: Long,
    lastAt: Long,
    pointCount: Int,
    ongoing: Boolean = false,
    departure: LegEvidence = LegEvidence.OBSERVED,
    departureAt: Long = firstAt,
    arrival: LegEvidence = LegEvidence.OBSERVED,
    arrivalAt: Long = lastAt,
    censoredStart: Boolean = false,
    provisional: Boolean = false,
    callsign: String? = null,
) = FlightLeg(
    firstAt = firstAt,
    lastAt = lastAt,
    pointCount = pointCount,
    ongoing = ongoing,
    departure = LegEnd(departure, departureAt, airport = null),
    arrival = if (ongoing) null else LegEnd(arrival, arrivalAt, airport = null),
    censoredStart = censoredStart,
    provisional = provisional,
    callsign = callsign,
)

/** [hex]'s flight list of [legs]. */
internal fun readyLegs(hex: AircraftHex, vararg legs: FlightLeg, revision: String = "r1") =
    StatsLegs.Ready(hex = hex, revision = revision, cutoff = 0L, legs = legs.sortedBy { it.firstAt })

/** [leg] in [timeline] for a session `[from, until)`, as Stats shows it at [cursor]; [figures] adjusts what it worked out. */
internal fun testStatsFlight(
    timeline: HistoryTimeline,
    leg: FlightLeg,
    from: Long,
    until: Long,
    cursor: Long,
    revision: String = "r1",
    figures: (HistoryFlights.LegFlight) -> HistoryFlights.LegFlight = { it },
): StatsFlight {
    val bounds = HistoryFlights.LegBounds(leg.firstAt, leg.lastAt, leg.pointCount, leg.ongoing)
    val flight = figures(HistoryFlights.legFlight(timeline, bounds, from, until))
    return StatsFlight(leg, revision, flight, cursorInRange = cursor in flight.rangeStart until flight.rangeEnd)
}

/** [flight] with its speed one [knots] step from [from] to [to], in its figures and its graph. */
internal fun HistoryFlights.LegFlight.withSpeed(from: Long, to: Long, knots: Double): HistoryFlights.LegFlight {
    val speeds = listOf(HistoryFlights.SpeedPiece(from, to, knots))
    return copy(speeds = speeds, series = series.copy(speed = speeds, maxKnots = knots))
}
