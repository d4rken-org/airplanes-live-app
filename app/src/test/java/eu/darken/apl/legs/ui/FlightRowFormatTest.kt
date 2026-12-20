package eu.darken.apl.legs.ui

import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.LegAirport
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class FlightRowFormatTest : BaseTest() {

    private val berlin = ZoneId.of("Europe/Berlin")
    private val today = LocalDate.of(2026, 12, 16)

    private fun at(date: LocalDate, hour: Int, minute: Int, zone: ZoneId = berlin): Long =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun utc(text: String): Long = Instant.parse(text).toEpochMilli()

    private fun airport(
        iata: String?,
        icao: String? = null,
        ident: String = "XXXX",
        name: String = "Airport $ident",
        country: String? = null,
    ) = LegAirport(
        id = "oa:$ident",
        name = name,
        iata = iata,
        icao = icao,
        ident = ident,
        municipality = null,
        country = country,
        isHeliport = false,
    )

    private val lhr = airport("LHR", "EGLL", "EGLL", name = "London Heathrow Airport", country = "GB")
    private val fra = airport("FRA", "EDDF", "EDDF", name = "Frankfurt am Main Airport", country = "DE")
    private val lhrPlace = FlightRowPlace("LHR", "London Heathrow Airport", "GB")
    private val fraPlace = FlightRowPlace("FRA", "Frankfurt am Main Airport", "DE")

    private fun end(evidence: LegEvidence, at: Long, airport: LegAirport? = null) = LegEnd(evidence, at, airport)

    private fun leg(
        firstAt: Long,
        lastAt: Long,
        departure: LegEnd = end(LegEvidence.OBSERVED, firstAt, lhr),
        arrival: LegEnd? = end(LegEvidence.OBSERVED, lastAt, fra),
        ongoing: Boolean = false,
        censoredStart: Boolean = false,
        callsign: String? = "DLH4AB",
    ) = FlightLeg(
        firstAt = firstAt,
        lastAt = lastAt,
        pointCount = 100,
        ongoing = ongoing,
        departure = departure,
        arrival = if (ongoing) null else arrival,
        censoredStart = censoredStart,
        provisional = false,
        callsign = callsign,
    )

    private val minute = 60_000L
    private val hour = 60 * minute

    @Test
    fun `both ends seen on the ground show their codes, take-off to landing and its duration`() {
        val takeOff = at(today, 11, 5)
        val landing = at(today, 12, 20)
        val row = leg(firstAt = takeOff - 10 * minute, lastAt = landing + 5 * minute,
            departure = end(LegEvidence.OBSERVED, takeOff, lhr),
            arrival = end(LegEvidence.OBSERVED, landing, fra),
        ).toFlightRow(berlin, today)

        row.callsign shouldBe "DLH4AB"
        row.route shouldBe FlightRowRoute.Ended(FlightRowAirport.Code(lhrPlace), FlightRowAirport.Code(fraPlace))
        row.times shouldBe FlightRowTimes.Span(
            kind = FlightRowSpanKind.OBSERVED,
            start = LocalTime.of(11, 5),
            end = LocalTime.of(12, 20),
            plusDays = 0,
            durationMs = 75 * minute,
        )
        row.day shouldBe FlightRowDay.Today
        row.date shouldBe today
    }

    @Test
    fun `the code is the IATA one, then ICAO, then the ident`() {
        val noIata = airport(iata = null, icao = "EDDM", ident = "EDDM")
        val identOnly = airport(iata = null, icao = null, ident = "DE-0042")
        val blankIata = airport(iata = " ", icao = "EDDH", ident = "EDDH")
        val first = at(today, 8, 0)
        val last = at(today, 9, 0)

        leg(first, last, departure = end(LegEvidence.OBSERVED, first, noIata), arrival = end(LegEvidence.OBSERVED, last, identOnly))
            .toFlightRow(berlin, today).route shouldBe
            FlightRowRoute.Ended(
                FlightRowAirport.Code(FlightRowPlace("EDDM", "Airport EDDM", null)),
                FlightRowAirport.Code(FlightRowPlace("DE-0042", "Airport DE-0042", null)),
            )
        leg(first, last, departure = end(LegEvidence.OBSERVED, first, blankIata))
            .toFlightRow(berlin, today).route shouldBe
            FlightRowRoute.Ended(FlightRowAirport.Code(FlightRowPlace("EDDH", "Airport EDDH", null)), FlightRowAirport.Code(fraPlace))
    }

    @Test
    fun `a blank name or country is none`() {
        val blank = airport("HAM", "EDDH", "EDDH", name = " ", country = " ")
        val first = at(today, 8, 0)
        val last = at(today, 9, 0)

        leg(first, last, departure = end(LegEvidence.OBSERVED, first, blank), arrival = end(LegEvidence.OBSERVED, last, fra))
            .toFlightRow(berlin, today).route shouldBe
            FlightRowRoute.Ended(FlightRowAirport.Code(FlightRowPlace("HAM", null, null)), FlightRowAirport.Code(fraPlace))
    }

    @Test
    fun `inferred and unobserved ends are only near their airport, without one they are unknown`() {
        val first = at(today, 10, 2)
        val last = at(today, 12, 58)
        val row = leg(
            first,
            last,
            departure = end(LegEvidence.INFERRED, first, lhr),
            arrival = end(LegEvidence.UNOBSERVED, last, fra),
        ).toFlightRow(berlin, today)
        row.route shouldBe FlightRowRoute.Ended(FlightRowAirport.Near(lhrPlace), FlightRowAirport.Near(fraPlace))

        leg(first, last, departure = end(LegEvidence.OBSERVED, first, null), arrival = end(LegEvidence.INFERRED, last, null))
            .toFlightRow(berlin, today).route shouldBe
            FlightRowRoute.Ended(FlightRowAirport.Unknown, FlightRowAirport.Unknown)

        // An ended flight without arrival
        leg(first, last, arrival = null).toFlightRow(berlin, today).route shouldBe
            FlightRowRoute.Ended(FlightRowAirport.Code(lhrPlace), FlightRowAirport.Unknown)
    }

    @Test
    fun `an end not seen on the ground shows the seen span, not take-off or landing`() {
        val first = at(today, 10, 2)
        val last = at(today, 12, 58)
        val expected = FlightRowTimes.Span(
            kind = FlightRowSpanKind.SEEN,
            start = LocalTime.of(10, 2),
            end = LocalTime.of(12, 58),
            plusDays = 0,
            durationMs = 2 * hour + 56 * minute,
        )

        // Take-off seen, the landing only inferred near an airport
        leg(
            first,
            last,
            departure = end(LegEvidence.OBSERVED, at(today, 10, 10), lhr),
            arrival = end(LegEvidence.INFERRED, at(today, 12, 40), fra),
        ).toFlightRow(berlin, today).times shouldBe expected

        leg(
            first,
            last,
            departure = end(LegEvidence.UNOBSERVED, first, lhr),
            arrival = end(LegEvidence.OBSERVED, at(today, 12, 40), fra),
        ).toFlightRow(berlin, today).times shouldBe expected

        leg(first, last, arrival = null).toFlightRow(berlin, today).times shouldBe expected
    }

    @Test
    fun `a landing after device-local midnight is a day later`() {
        val yesterday = today.minusDays(1)
        val takeOff = at(yesterday, 23, 30)
        val landing = at(today, 1, 10)
        val row = leg(takeOff, landing).toFlightRow(berlin, today)

        row.times shouldBe FlightRowTimes.Span(
            FlightRowSpanKind.OBSERVED,
            LocalTime.of(23, 30),
            LocalTime.of(1, 10),
            plusDays = 1,
            durationMs = 100 * minute,
        )
        row.day shouldBe FlightRowDay.Yesterday
        row.date shouldBe yesterday
    }

    @Test
    fun `a flight longer than a day can land two dates later`() {
        val start = today.minusDays(3)
        val takeOff = at(start, 22, 0)
        val landing = at(start.plusDays(2), 1, 0)
        val row = leg(takeOff, landing).toFlightRow(berlin, today)

        row.times shouldBe FlightRowTimes.Span(
            FlightRowSpanKind.OBSERVED,
            LocalTime.of(22, 0),
            LocalTime.of(1, 0),
            plusDays = 2,
            durationMs = 27 * hour,
        )
        row.day shouldBe FlightRowDay.Date(start)
    }

    @Test
    fun `durations over a DST change come from the instants, not the clock times`() {
        // 2026-10-25: 03:00 CEST becomes 02:00 CET
        val autumn = LocalDate.of(2026, 10, 25)
        leg(utc("2026-10-25T00:30:00Z"), utc("2026-10-25T02:30:00Z")).toFlightRow(berlin, autumn).times shouldBe
            FlightRowTimes.Span(FlightRowSpanKind.OBSERVED, LocalTime.of(2, 30), LocalTime.of(3, 30), 0, 2 * hour)

        // 2026-03-29: 02:00 CET becomes 03:00 CEST
        val spring = LocalDate.of(2026, 3, 29)
        leg(utc("2026-03-29T00:30:00Z"), utc("2026-03-29T01:30:00Z")).toFlightRow(berlin, spring).times shouldBe
            FlightRowTimes.Span(FlightRowSpanKind.OBSERVED, LocalTime.of(1, 30), LocalTime.of(3, 30), 0, hour)
    }

    @Test
    fun `a fractional offset zone moves the times and the date`() {
        val kathmandu = ZoneId.of("Asia/Kathmandu")
        // 23:45 to 00:15 at +05:45
        val row = leg(utc("2026-12-15T18:00:00Z"), utc("2026-12-15T18:30:00Z")).toFlightRow(kathmandu, today)

        row.times shouldBe FlightRowTimes.Span(FlightRowSpanKind.OBSERVED, LocalTime.of(23, 45), LocalTime.of(0, 15), 1, 30 * minute)
        row.day shouldBe FlightRowDay.Yesterday

        // The same flight is on one date in UTC
        leg(utc("2026-12-15T18:00:00Z"), utc("2026-12-15T18:30:00Z")).toFlightRow(ZoneId.of("UTC"), today).times shouldBe
            FlightRowTimes.Span(FlightRowSpanKind.OBSERVED, LocalTime.of(18, 0), LocalTime.of(18, 30), 0, 30 * minute)
    }

    @Test
    fun `without its start kept an ended flight shows its landing or its last position`() {
        val first = at(today, 9, 0)
        val last = at(today, 12, 58)
        val landed = leg(first, last, arrival = end(LegEvidence.OBSERVED, at(today, 12, 20), fra), censoredStart = true)
            .toFlightRow(berlin, today)
        landed.times shouldBe FlightRowTimes.CensoredLanded(LocalTime.of(12, 20))
        landed.day shouldBe FlightRowDay.Today

        leg(first, last, arrival = end(LegEvidence.INFERRED, at(today, 12, 40), fra), censoredStart = true)
            .toFlightRow(berlin, today).times shouldBe FlightRowTimes.CensoredSeenUntil(LocalTime.of(12, 58))
        leg(first, last, arrival = null, censoredStart = true)
            .toFlightRow(berlin, today).times shouldBe FlightRowTimes.CensoredSeenUntil(LocalTime.of(12, 58))
    }

    @Test
    fun `an ongoing flight shows where and since when it took off, if that was seen`() {
        val first = at(today, 16, 30)
        val takeOff = at(today, 16, 40)
        val seen = leg(first, at(today, 18, 0), departure = end(LegEvidence.OBSERVED, takeOff, fra), ongoing = true)
            .toFlightRow(berlin, today)
        seen.route shouldBe FlightRowRoute.Ongoing(from = fraPlace)
        seen.times shouldBe FlightRowTimes.InFlightSince(LocalTime.of(16, 40))

        val inferred = leg(first, at(today, 18, 0), departure = end(LegEvidence.INFERRED, takeOff, fra), ongoing = true)
            .toFlightRow(berlin, today)
        inferred.route shouldBe FlightRowRoute.Ongoing(from = null)
        inferred.times shouldBe FlightRowTimes.InFlightSeenSince(LocalTime.of(16, 30))

        leg(first, at(today, 18, 0), departure = end(LegEvidence.OBSERVED, takeOff, null), ongoing = true)
            .toFlightRow(berlin, today).route shouldBe FlightRowRoute.Ongoing(from = null)
    }

    @Test
    fun `an ongoing flight without its start kept says so`() {
        val first = at(today, 16, 30)
        val row = leg(first, at(today, 18, 0), departure = end(LegEvidence.UNOBSERVED, first, null), ongoing = true, censoredStart = true)
            .toFlightRow(berlin, today)

        row.times shouldBe FlightRowTimes.InFlightCensored
        row.route shouldBe FlightRowRoute.Ongoing(from = null)
        row.day shouldBe FlightRowDay.Today
    }

    @Test
    fun `a flight without callsign has none`() {
        leg(at(today, 8, 0), at(today, 9, 0), callsign = null).toFlightRow(berlin, today).callsign.shouldBeNull()
    }

    @Test
    fun `the day is today, yesterday or the date`() {
        fun dayOf(date: LocalDate) = leg(at(date, 8, 0), at(date, 9, 0)).toFlightRow(berlin, today).day

        dayOf(today) shouldBe FlightRowDay.Today
        dayOf(today.minusDays(1)) shouldBe FlightRowDay.Yesterday
        dayOf(today.minusDays(2)) shouldBe FlightRowDay.Date(today.minusDays(2))
        dayOf(today.minusDays(6)) shouldBe FlightRowDay.Date(today.minusDays(6))
    }

    @Test
    fun `the day is the one of the first time the row shows`() {
        val takeOff = at(today.minusDays(1), 23, 55)
        val first = at(today, 0, 5)
        val last = at(today, 1, 30)

        // The seen span starts at the first position, after midnight
        val seen = leg(first, last, departure = end(LegEvidence.OBSERVED, takeOff, lhr), arrival = end(LegEvidence.INFERRED, last, fra))
            .toFlightRow(berlin, today)
        seen.times shouldBe FlightRowTimes.Span(FlightRowSpanKind.SEEN, LocalTime.of(0, 5), LocalTime.of(1, 30), 0, 85 * minute)
        seen.day shouldBe FlightRowDay.Today

        // Take-off to landing starts at the take-off, before midnight
        val flown = leg(first, last, departure = end(LegEvidence.OBSERVED, takeOff, lhr), arrival = end(LegEvidence.OBSERVED, last, fra))
            .toFlightRow(berlin, today)
        flown.times shouldBe FlightRowTimes.Span(FlightRowSpanKind.OBSERVED, LocalTime.of(23, 55), LocalTime.of(1, 30), 1, 95 * minute)
        flown.day shouldBe FlightRowDay.Yesterday
    }

    @Test
    fun `All flights groups a row by the local date of its departure`() {
        val d = today.minusDays(1)
        val takeOff = at(d, 23, 55)
        val first = at(today, 0, 5)
        val last = at(today, 1, 30)
        val flight = leg(
            first,
            last,
            departure = end(LegEvidence.OBSERVED, takeOff, lhr),
            arrival = end(LegEvidence.INFERRED, last, fra),
        )

        val days = listOf(flight).toFlightDays(berlin, today)

        days.map { it.date } shouldBe listOf(d)
    }
}
