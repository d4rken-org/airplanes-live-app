package eu.darken.apl.legs.core

import eu.darken.apl.server.api.AirportSummaryDto
import eu.darken.apl.server.api.HistoryLegAirportDto
import eu.darken.apl.server.api.HistoryLegDto
import eu.darken.apl.server.api.HistoryLegEndDto
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class FlightLegMappingTest : BaseTest() {

    @Test
    fun `evidence maps ground stops to observed, airborne ends to inferred, the rest to unobserved`() {
        end(evidence = "ground_stop").toLegEnd().evidence shouldBe LegEvidence.OBSERVED
        end(evidence = "airborne_end").toLegEnd().evidence shouldBe LegEvidence.INFERRED
        end(evidence = "unobserved").toLegEnd().evidence shouldBe LegEvidence.UNOBSERVED
        end(evidence = "radar").toLegEnd().evidence shouldBe LegEvidence.UNOBSERVED
    }

    @Test
    fun `an unobserved end keeps its matched airport, confidence comes from the evidence`() {
        val mapped = end(evidence = "unobserved", airport = matched(EDDF)).toLegEnd()

        mapped.evidence shouldBe LegEvidence.UNOBSERVED
        mapped.airport.shouldNotBeNull().id shouldBe "EDDF"
    }

    @Test
    fun `only a matched airport is carried`() {
        HistoryLegAirportDto(match = "matched", source = "scheduled", airport = EDDF).toLegAirport() shouldBe LegAirport(
            id = "EDDF",
            name = "Frankfurt am Main Airport",
            iata = "FRA",
            icao = "EDDF",
            ident = "EDDF",
            municipality = "Frankfurt am Main",
            country = "DE",
            isHeliport = false,
        )
        HistoryLegAirportDto(match = "ambiguous", source = "scheduled", airport = EDDF).toLegAirport().shouldBeNull()
        HistoryLegAirportDto(match = "insufficient_evidence", source = "scheduled").toLegAirport().shouldBeNull()
        HistoryLegAirportDto(match = "no_candidate", source = "all_airports").toLegAirport().shouldBeNull()
        HistoryLegAirportDto(match = "censored").toLegAirport().shouldBeNull()
        HistoryLegAirportDto(match = "matched", source = "scheduled").toLegAirport().shouldBeNull()
        HistoryLegAirportDto(match = "guessed", airport = EDDF).toLegAirport().shouldBeNull()
    }

    @Test
    fun `a heliport is marked`() {
        val heliport = EDDF.copy(id = "DE-0001", type = AirportSummaryDto.TYPE_HELIPORT, timeZone = null)

        HistoryLegAirportDto(match = "matched", source = "heliport", airport = heliport)
            .toLegAirport().shouldNotBeNull().isHeliport shouldBe true
        HistoryLegAirportDto(match = "matched", source = "all_airports", airport = heliport)
            .toLegAirport().shouldNotBeNull().isHeliport shouldBe true
    }

    @Test
    fun `an ended leg keeps its arrival`() {
        val mapped = leg(lifecycle = "ended", arrival = end(at = 2_000L)).toFlightLeg().shouldNotBeNull()

        mapped.ongoing shouldBe false
        mapped.arrival.shouldNotBeNull().at shouldBe 2_000L
    }

    @Test
    fun `an ongoing leg never has an arrival`() {
        leg(lifecycle = "ongoing", arrival = null).toFlightLeg().shouldNotBeNull().apply {
            ongoing shouldBe true
            arrival.shouldBeNull()
        }
        leg(lifecycle = "ongoing", arrival = end(at = 2_000L)).toFlightLeg().shouldNotBeNull().apply {
            ongoing shouldBe true
            arrival.shouldBeNull()
        }
    }

    @Test
    fun `an unknown lifecycle is ended with an arrival and dropped without one`() {
        leg(lifecycle = "paused", arrival = end(at = 2_000L)).toFlightLeg().shouldNotBeNull().apply {
            ongoing shouldBe false
            arrival.shouldNotBeNull()
        }
        leg(lifecycle = "paused", arrival = null).toFlightLeg().shouldBeNull()
    }

    @Test
    fun `leg fields are carried and a blank callsign is none`() {
        val mapped = leg(lifecycle = "ended", arrival = end(at = 2_000L)).copy(
            censoredStart = true,
            provisional = true,
            callsign = " DLH400 ",
        ).toFlightLeg().shouldNotBeNull()

        mapped.firstAt shouldBe 1_000L
        mapped.lastAt shouldBe 2_000L
        mapped.pointCount shouldBe 50
        mapped.censoredStart shouldBe true
        mapped.provisional shouldBe true
        mapped.callsign shouldBe "DLH400"

        leg(lifecycle = "ended", arrival = end(at = 2_000L)).copy(callsign = "  ")
            .toFlightLeg().shouldNotBeNull().callsign.shouldBeNull()
    }

    @Test
    fun `legs come out ascending by first sighting without the dropped ones`() {
        val legs = listOf(
            leg(lifecycle = "ended", arrival = end(at = 9_000L)).copy(key = "0", firstAt = 8_000L),
            leg(lifecycle = "paused", arrival = null).copy(key = "1", firstAt = 1_000L),
            leg(lifecycle = "ongoing", arrival = null).copy(key = "2", firstAt = 10_000L),
            leg(lifecycle = "ended", arrival = end(at = 3_000L)).copy(key = "3", firstAt = 2_000L),
        ).toFlightLegs()

        legs.map { it.firstAt } shouldBe listOf(2_000L, 8_000L, 10_000L)
        emptyList<HistoryLegDto>().toFlightLegs().shouldBeEmpty()
    }

    companion object {
        private val EDDF = AirportSummaryDto(
            id = "EDDF",
            name = "Frankfurt am Main Airport",
            type = AirportSummaryDto.TYPE_LARGE,
            ident = "EDDF",
            latitude = 50.0333,
            longitude = 8.5706,
            municipality = "Frankfurt am Main",
            country = "DE",
            icao = "EDDF",
            iata = "FRA",
            timeZone = "Europe/Berlin",
        )

        private fun matched(airport: AirportSummaryDto) =
            HistoryLegAirportDto(match = "matched", source = "scheduled", airport = airport)

        private fun end(
            evidence: String = "ground_stop",
            at: Long = 1_000L,
            airport: HistoryLegAirportDto = HistoryLegAirportDto(match = "no_candidate", source = "scheduled"),
        ) = HistoryLegEndDto(evidence = evidence, at = at, latitude = 50.0, longitude = 8.0, airport = airport)

        private fun leg(lifecycle: String, arrival: HistoryLegEndDto?) = HistoryLegDto(
            key = "0",
            firstAt = 1_000L,
            lastAt = 2_000L,
            pointCount = 50,
            lifecycle = lifecycle,
            startKind = "ground_stop",
            endKind = if (arrival == null) "open" else "ground_stop",
            departure = end(),
            arrival = arrival,
            censoredStart = false,
            unresolvedGaps = 0,
            longestUnresolvedGapMs = 0L,
            touchAndGoes = 0,
            callsign = null,
            callsignPoints = 0,
            callsignEligiblePoints = 0,
            provisional = false,
        )
    }
}
