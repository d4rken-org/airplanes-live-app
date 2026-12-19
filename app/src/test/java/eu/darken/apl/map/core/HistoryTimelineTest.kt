package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.map.core.AircraftHistoryTracks.Segment
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.watch.core.history.WatchActivityGrid
import eu.darken.apl.watch.core.history.WatchActivityTimeline
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class HistoryTimelineTest : BaseTest() {

    private val berlin = ZoneId.of("Europe/Berlin")
    private val day = LocalDate.of(2026, 10, 14)

    private fun at(hour: Int, minute: Int, date: LocalDate = day, zone: ZoneId = berlin): Long =
        LocalDateTime.of(date, java.time.LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    private fun point(time: Long, lat: Double = 50.0, lon: Double = 8.0, altitude: Double? = 35_000.0) =
        TrailPoint(latitude = lat, longitude = lon, altitudeFeet = altitude, observedAt = time)

    private fun timeline(
        points: List<TrailPoint>,
        from: Long = at(0, 0, day.minusDays(1)),
        until: Long = at(0, 0, day.plusDays(2)),
        runs: List<HistoryRunSpan> = emptyList(),
        hours: List<HistoryHourStatus> = emptyList(),
        omittedUntil: Long? = null,
        zone: ZoneId = berlin,
    ) = HistoryTimeline(
        AircraftHistoryTracks.Track(points, 300_000L, from, until, omittedUntil, runs, hours),
        zone,
    )

    @Test
    fun `an edge across midnight is cut there, into both days`() {
        val timeline = timeline(listOf(point(at(23, 58), lat = 50.0), point(at(0, 2, day.plusDays(1)), lat = 50.4)))

        val first = timeline.day(day).edges.single()
        first.end shouldBe at(0, 0, day.plusDays(1))
        first.endPoint.latitude shouldBe (50.2 plusOrMinus 1e-9)
        val second = timeline.day(day.plusDays(1)).edges.single()
        second.start shouldBe at(0, 0, day.plusDays(1))
        second.startPoint.latitude shouldBe (50.2 plusOrMinus 1e-9)
    }

    @Test
    fun `the day the clocks go back has 25 hours, labelled apart by offset`() {
        val fallBack = LocalDate.of(2026, 10, 25)
        val timeline = timeline(listOf(point(at(12, 0, fallBack))), from = at(0, 0, fallBack), until = at(0, 0, fallBack.plusDays(1)))

        val d = timeline.day(fallBack)
        (d.end - d.start) shouldBe 25 * 3_600_000L
    }

    @Test
    fun `gaps longer than the server's limit split stretches, a point alone is a sighting`() {
        val timeline = timeline(
            listOf(at(10, 0), at(10, 1), at(10, 2), at(10, 30), at(11, 0), at(11, 1)).map { point(it) }
        )

        val d = timeline.day(day)
        d.stretches.map { it.start to it.end } shouldBe listOf(at(10, 0) to at(10, 2), at(11, 0) to at(11, 1))
        d.sightings.map { it.observedAt } shouldBe listOf(at(10, 30))
    }

    @Test
    fun `positions are interpolated on an edge, shown briefly around a sighting, absent in a gap`() {
        val timeline = timeline(
            listOf(point(at(10, 0), lat = 50.0, altitude = 30_000.0), point(at(10, 2), lat = 50.2, altitude = 32_000.0), point(at(10, 30)))
        )

        val mid = timeline.positionAt(at(10, 1))!!
        mid.point.latitude shouldBe (50.1 plusOrMinus 1e-9)
        mid.point.altitudeFeet shouldBe (31_000.0 plusOrMinus 1e-6)
        mid.trackDegrees!!.toDouble() shouldBe (0.0 plusOrMinus 0.01)
        // 0.2 degrees of latitude in two minutes
        mid.speedKnots shouldBe 360

        timeline.positionAt(at(10, 15)) shouldBe null
        timeline.positionAt(at(10, 30) + 30_000)!!.trackDegrees shouldBe null
    }

    @Test
    fun `a replayed plane carries the track's registration`() {
        val timeline = HistoryTimeline(
            AircraftHistoryTracks.Track(
                points = listOf(point(at(10, 0)), point(at(10, 2))),
                maxGapMs = 300_000L,
                from = at(0, 0, day.minusDays(1)),
                until = at(0, 0, day.plusDays(2)),
                registration = "D-AIUA",
            ),
            berlin,
        )

        timeline.planeAt("3c65a3", at(10, 1))!!.registration shouldBe "D-AIUA"
    }

    @Test
    fun `a replayed plane without type or category is drawn by the track's kind`() {
        val shapes: AircraftShapes = Json { ignoreUnknownKeys = true }
            .decodeFromString(File("src/main/assets/${AircraftShapesRepo.ASSET}").readText())
        fun planeOf(kind: AircraftKind?) = HistoryTimeline(
            AircraftHistoryTracks.Track(
                points = listOf(point(at(10, 0)), point(at(10, 2))),
                maxGapMs = 300_000L,
                from = at(0, 0, day.minusDays(1)),
                until = at(0, 0, day.plusDays(2)),
                kind = kind,
            ),
            berlin,
        ).planeAt("3c65a3", at(10, 1))!!

        val helicopter = planeOf(AircraftKind.HELICOPTER)
        helicopter.kind shouldBe AircraftKind.HELICOPTER
        shapes.refOrUnknown(helicopter.aircraftType, helicopter.category, helicopter.kind)?.shape shouldBe "helicopter"

        val unknown = planeOf(null)
        unknown.kind shouldBe AircraftKind.UNKNOWN
        shapes.refOrUnknown(unknown.aircraftType, unknown.category, unknown.kind) shouldBe AircraftShapes.UNKNOWN_KIND
    }

    @Test
    fun `across the antimeridian the short way is taken`() {
        val timeline = timeline(listOf(point(at(10, 0), lon = 179.5), point(at(10, 2), lon = -179.5)))

        val mid = timeline.positionAt(at(10, 1))!!.point.longitude
        kotlin.math.abs(mid) shouldBe (180.0 plusOrMinus 1e-9)
    }

    @Test
    fun `only the requested range counts, the neighbours outside it just shape the edges`() {
        val from = at(10, 1)
        val timeline = timeline(listOf(point(at(10, 0), lat = 50.0), point(at(10, 2), lat = 50.2), point(at(9, 0) - 1)), from = from)

        val d = timeline.day(day)
        d.edges.single().start shouldBe from
        d.edges.single().startPoint.latitude shouldBe (50.1 plusOrMinus 1e-9)
        d.sightings shouldBe emptyList()
    }

    @Test
    fun `stretches carry the callsign they mostly had`() {
        val timeline = timeline(
            listOf(at(10, 0), at(10, 4), at(10, 8), at(10, 12)).map { point(it) },
            runs = listOf(
                HistoryRunSpan("callsign", "DLH1", at(10, 0), at(10, 3)),
                HistoryRunSpan("callsign", "DLH2", at(10, 3), at(10, 12)),
                HistoryRunSpan("squawk", "1000", at(10, 0), at(10, 12)),
            ),
        )

        timeline.day(day).stretches.single().callsign shouldBe "DLH2"
        timeline.callsignAt(at(10, 1)) shouldBe "DLH1"
        timeline.callsignAt(at(11, 0)) shouldBe null
    }

    @Test
    fun `what could not be seen is told apart`() {
        val from = at(6, 0)
        val until = at(18, 0)
        val timeline = timeline(
            listOf(point(at(12, 0))),
            from = from,
            until = until,
            hours = listOf(
                HistoryHourStatus(at(8, 0), HistoryHourStatus.COVERAGE_NONE),
                HistoryHourStatus(at(9, 0), HistoryHourStatus.COVERAGE_PARTIAL),
                HistoryHourStatus(at(10, 0), HistoryHourStatus.COVERAGE_FULL),
            ),
            omittedUntil = at(7, 0),
        )

        timeline.day(day).spans.map { Triple(it.kind, it.start, it.end) } shouldBe listOf(
            Triple(HistoryTimeline.SpanKind.PARTIAL, at(9, 0), at(10, 0)),
            Triple(HistoryTimeline.SpanKind.NOT_RECORDED, at(8, 0), at(9, 0)),
            Triple(HistoryTimeline.SpanKind.OMITTED, from, at(7, 0)),
            Triple(HistoryTimeline.SpanKind.OUTSIDE, at(0, 0), from),
            Triple(HistoryTimeline.SpanKind.OUTSIDE, until, at(0, 0, day.plusDays(1))),
        )
    }

    @Test
    fun `server hours land on the local clock of a half-hour zone`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val utcHour = LocalDateTime.of(day, java.time.LocalTime.of(0, 0)).atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
        val timeline = timeline(
            listOf(point(utcHour + 7_200_000)),
            from = at(0, 0, zone = kolkata),
            until = at(0, 0, day.plusDays(1), zone = kolkata),
            hours = listOf(HistoryHourStatus(utcHour, HistoryHourStatus.COVERAGE_NONE)),
            zone = kolkata,
        )

        val gap = timeline.day(day).spans.single { it.kind == HistoryTimeline.SpanKind.NOT_RECORDED }
        gap.start shouldBe at(5, 30, zone = kolkata)
        gap.end shouldBe at(6, 30, zone = kolkata)
    }

    @Test
    fun `playback jumps gaps, rests on sightings and stops where the day's positions end`() {
        val timeline = timeline(
            listOf(at(10, 0), at(10, 1), at(10, 30), at(11, 0), at(11, 1)).map { point(it) }
        )
        val d = timeline.day(day)

        timeline.advance(d, at(10, 0), 30_000) shouldBe HistoryTimeline.Step(at(10, 0) + 30_000, playing = true)
        // A large step does not skip the sighting in the gap
        timeline.advance(d, at(10, 0), 3_600_000) shouldBe
                HistoryTimeline.Step(at(10, 30), playing = true, holdMs = HistoryTimeline.SIGHTING_HOLD_MS)
        // Gaps take no time, the rest of the step goes on after them
        timeline.advance(d, at(10, 30), 30_000) shouldBe HistoryTimeline.Step(at(11, 0) + 30_000, playing = true)
        timeline.advance(d, at(11, 0), 3_600_000) shouldBe HistoryTimeline.Step(at(11, 1), playing = false)

        timeline.playFrom(d, at(11, 1)) shouldBe at(10, 0)
        timeline.playFrom(d, at(10, 15)) shouldBe at(10, 15)
    }

    @Test
    fun `the edge under the cursor is split there, and moving on reports what it went past`() {
        // Edges 10:00-10:01, 10:01-10:02, 10:02-10:03 at latitude 50.0 to 50.3, a sighting at 10:30, then 11:00-11:01
        val timeline = timeline(
            (0..3).map { point(at(10, it), lat = 50.0 + it * 0.1) } + point(at(10, 30)) + listOf(point(at(11, 0)), point(at(11, 1)))
        )
        val d = timeline.day(day)
        d.cursorPieces(at(10, 1) + 30_000).map { Triple(it.from.latitude, it.to.latitude, it.done) }.let { pieces ->
            pieces[0].first shouldBe (50.1 plusOrMinus 1e-9)
            pieces[0].second shouldBe (50.15 plusOrMinus 1e-9)
            pieces[0].third shouldBe true
            pieces[1].second shouldBe (50.2 plusOrMinus 1e-9)
            pieces[1].third shouldBe false
        }
        // On a point no edge is cut
        d.cursorPieces(at(10, 1)) shouldBe emptyList()

        // From inside the first edge to inside the third: the first two ended, the third was entered
        d.passed(at(10, 0) + 30_000, at(10, 2) + 30_000) shouldBe HistoryTimeline.Passed(listOf(0, 1), 2, emptyList(), emptyList())
        // Already inside it, the edge is not entered again
        d.passed(at(10, 2) + 10_000, at(10, 2) + 30_000) shouldBe HistoryTimeline.Passed(emptyList(), null, emptyList(), emptyList())
        // From an edge's start, it is entered; landing on an end finishes it
        d.passed(at(10, 1), at(10, 2)) shouldBe HistoryTimeline.Passed(listOf(1), null, emptyList(), emptyList())
        d.passed(at(10, 1), at(10, 1) + 1) shouldBe HistoryTimeline.Passed(emptyList(), 1, emptyList(), emptyList())
        // Past the end of the stretch, onto the sighting, then into the next stretch
        d.passed(at(10, 3), at(10, 30)) shouldBe HistoryTimeline.Passed(emptyList(), null, listOf(0), emptyList())
        d.passed(at(10, 30), at(11, 0) + 30_000) shouldBe HistoryTimeline.Passed(emptyList(), 3, emptyList(), emptyList())
    }

    @Test
    fun `moving past the far end of a gap reports the gap, once`() {
        val d = timeline(flying(at(10, 0), 50.0) + flying(at(10, 32), 54.0)).day(day)
        d.gaps.size shouldBe 1

        d.passed(at(10, 2), at(10, 31)).gaps shouldBe emptyList()
        d.passed(at(10, 2), at(10, 32)).gaps shouldBe listOf(0)
        d.passed(at(10, 32), at(10, 33)).gaps shouldBe emptyList()
    }

    @Test
    fun `playback into the next day stops before its midnight and plays again from the day's start`() {
        val timeline = timeline(
            listOf(point(at(22, 0)), point(at(22, 1)), point(at(23, 58)), point(at(0, 2, day.plusDays(1))))
        )
        val d = timeline.day(day)

        val end = timeline.advance(d, at(23, 58), 3_600_000)
        end shouldBe HistoryTimeline.Step(d.end - 1, playing = false)
        timeline.localDate(end.cursor) shouldBe day
        timeline.playFrom(d, end.cursor) shouldBe at(22, 0)
    }

    @Test
    fun `a slice across midnight takes the edges of both days whole, cut only at its own ends`() {
        val next = day.plusDays(1)
        // 23:50 to 00:10, latitude 50.0 up by 0.1 a point
        val times = listOf(at(23, 50), at(23, 55), at(23, 58), at(0, 2, next), at(0, 5, next), at(0, 10, next))
        val timeline = timeline(times.mapIndexed { index, time -> point(time, lat = 50.0 + index * 0.1) })

        val slice = timeline.slice(at(23, 52), at(0, 7, next))

        slice.date shouldBe day
        slice.start shouldBe at(23, 52)
        slice.end shouldBe at(0, 7, next)
        slice.edges.map { it.start to it.end } shouldBe listOf(
            at(23, 52) to at(23, 55),
            at(23, 55) to at(23, 58),
            at(23, 58) to at(0, 2, next),
            at(0, 2, next) to at(0, 5, next),
            at(0, 5, next) to at(0, 7, next),
        )
        // Two of five minutes along the first edge, two of five along the last
        slice.edges.first().startPoint.latitude shouldBe (50.04 plusOrMinus 1e-9)
        slice.edges.last().endPoint.latitude shouldBe (50.44 plusOrMinus 1e-9)
        slice.stretches.map { it.start to it.end } shouldBe listOf(at(23, 52) to at(0, 7, next))
        slice.sightings shouldBe emptyList()
        // The day alone stops at midnight
        timeline.day(day).edges.last().end shouldBe at(0, 0, next)
    }

    @Test
    fun `a slice on whole hours cuts edges and spans exactly there`() {
        val timeline = timeline(
            (0..34).map { point(at(9, 56) + it * 120_000L) },
            hours = listOf(
                HistoryHourStatus(at(9, 0), HistoryHourStatus.COVERAGE_NONE),
                HistoryHourStatus(at(10, 0), HistoryHourStatus.COVERAGE_PARTIAL),
                HistoryHourStatus(at(11, 0), HistoryHourStatus.COVERAGE_NONE),
            ),
        )

        val slice = timeline.slice(at(10, 0), at(11, 0))

        slice.edges.first().start shouldBe at(10, 0)
        slice.edges.first().a.observedAt shouldBe at(10, 0)
        slice.edges.last().end shouldBe at(11, 0)
        slice.edges.last().b.observedAt shouldBe at(11, 0)
        slice.edges.size shouldBe 30
        slice.stretches.map { it.start to it.end } shouldBe listOf(at(10, 0) to at(11, 0))
        slice.spans.map { Triple(it.kind, it.start, it.end) } shouldBe listOf(
            Triple(HistoryTimeline.SpanKind.PARTIAL, at(10, 0), at(11, 0)),
        )
    }

    @Test
    fun `a slice includes a sighting at its start and excludes one at its end`() {
        val timeline = timeline(listOf(point(at(10, 0)), point(at(11, 0))))

        timeline.slice(at(10, 0), at(11, 0)).sightings.map { it.observedAt } shouldBe listOf(at(10, 0))
        timeline.slice(at(10, 0) + 1, at(11, 0) + 1).sightings.map { it.observedAt } shouldBe listOf(at(11, 0))
        timeline.slice(at(10, 0) + 1, at(11, 0)).sightings shouldBe emptyList()
    }

    @Test
    fun `a slice of one millisecond holds what is there then, an empty one nothing`() {
        val timeline = timeline(listOf(point(at(10, 0)), point(at(10, 2), lat = 50.2), point(at(10, 30))))

        val onEdge = timeline.slice(at(10, 1), at(10, 1) + 1)
        onEdge.edges.map { it.start to it.end } shouldBe listOf(at(10, 1) to at(10, 1) + 1)
        onEdge.edges.single().startPoint.latitude shouldBe (50.1 plusOrMinus 1e-9)
        onEdge.sightings shouldBe emptyList()

        val onSighting = timeline.slice(at(10, 30), at(10, 30) + 1)
        onSighting.edges shouldBe emptyList()
        onSighting.sightings.map { it.observedAt } shouldBe listOf(at(10, 30))

        val empty = timeline.slice(at(10, 1), at(10, 1))
        empty.edges shouldBe emptyList()
        empty.sightings shouldBe emptyList()
        empty.stretches shouldBe emptyList()
        empty.isEmpty shouldBe true
    }

    @Test
    fun `a slice keeps the gaps it meets`() {
        val timeline = timeline(flying(at(10, 0), 50.0) + flying(at(10, 32), 54.0))
        timeline.day(day).gaps.size shouldBe 1

        timeline.slice(at(10, 10), at(10, 20)).gaps shouldBe timeline.day(day).gaps
        timeline.slice(at(10, 40), at(11, 0)).gaps shouldBe emptyList()
    }

    @Test
    fun `a slice is the same object again for the same range, another for another`() {
        val timeline = timeline(listOf(point(at(10, 0)), point(at(10, 2))))

        val slice = timeline.slice(at(10, 0), at(11, 0))

        (timeline.slice(at(10, 0), at(11, 0)) === slice) shouldBe true
        (timeline.slice(at(10, 0), at(12, 0)) === slice) shouldBe false
        (timeline.slice(at(9, 0), at(11, 0)) === slice) shouldBe false
        // Two other ranges later, the first is still kept
        (timeline.slice(at(10, 0), at(11, 0)) === slice) shouldBe true
    }

    /** Northbound at 450 kt, 0.125 degrees of latitude a minute, one point a minute from [start]. */
    private fun flying(start: Long, lat: Double, count: Int = 3) =
        (0 until count).map { point(start + it * 60_000L, lat = lat + 0.125 * it) }

    @Test
    fun `a reception gap of one flight is drawn, but never played or placed`() {
        val before = flying(at(10, 0), 50.0)
        val after = flying(at(10, 32), 54.0)
        val timeline = timeline(before + after)

        val d = timeline.day(day)
        d.gaps shouldBe listOf(TrailGap(before.last(), after.first()))
        d.edges.none { it.start < at(10, 32) && it.end > at(10, 2) } shouldBe true
        timeline.positionAt(at(10, 15)) shouldBe null
        timeline.advance(d, at(10, 2), 1_000) shouldBe HistoryTimeline.Step(at(10, 32) + 1_000, playing = true)
    }

    @Test
    fun `a gap between two known callsigns that differ is two flights, not joined`() {
        val before = flying(at(10, 0), 50.0)
        val after = flying(at(10, 32), 54.0)
        fun runs(second: String) = listOf(
            HistoryRunSpan("callsign", "DLH1", at(10, 0), at(10, 2)),
            HistoryRunSpan("callsign", second, at(10, 32), at(10, 34)),
        )

        timeline(before + after, runs = runs("DLH2")).day(day).gaps shouldBe emptyList()
        timeline(before + after, runs = runs("DLH1")).day(day).gaps.size shouldBe 1
        timeline(before + after, runs = runs("DLH1").take(1)).day(day).gaps.size shouldBe 1
    }

    @Test
    fun `callsigns seen shortly before and after a gap count, the one at its end first`() {
        val before = flying(at(10, 0), 50.0)
        val after = flying(at(10, 32), 54.0)
        fun gaps(vararg runs: HistoryRunSpan) = timeline(before + after, runs = runs.toList()).day(day).gaps

        // Neither run reaches the gap's end points
        gaps(HistoryRunSpan("callsign", "DLH1", at(10, 0), at(10, 1)), HistoryRunSpan("callsign", "DLH2", at(10, 33), at(10, 34))) shouldBe emptyList()
        gaps(HistoryRunSpan("callsign", "DLH1", at(10, 0), at(10, 1)), HistoryRunSpan("callsign", "DLH1", at(10, 33), at(10, 34))).size shouldBe 1
        // DLH1 was flown longer before the gap, but DLH2 at its start
        gaps(
            HistoryRunSpan("callsign", "DLH1", at(9, 55), at(10, 1)),
            HistoryRunSpan("callsign", "DLH2", at(10, 1), at(10, 2)),
            HistoryRunSpan("callsign", "DLH2", at(10, 32), at(10, 34)),
        ).size shouldBe 1
    }

    @Test
    fun `of positions sharing a time the gap starts at the first, where the line ends`() {
        val before = flying(at(10, 0), 50.0)
        val after = flying(at(10, 32), 54.0)
        val timeline = timeline(before + before.last().copy(latitude = 50.26) + after)

        val d = timeline.day(day)
        d.gaps.single().from shouldBe before.last()
        d.edges.last { it.end <= at(10, 2) }.endPoint.latitude shouldBe (before.last().latitude plusOrMinus 1e-9)
    }

    @Test
    fun `a gap across midnight is on both days, whole and with its own times`() {
        val before = flying(at(23, 40), 50.0)
        val after = flying(at(0, 20, day.plusDays(1)), 54.0)
        val timeline = timeline(before + after)

        val gap = TrailGap(before.last(), after.first())
        timeline.day(day).gaps shouldBe listOf(gap)
        timeline.day(day.plusDays(1)).gaps shouldBe listOf(gap)
    }

    @Test
    fun `a gap outside the requested range is not drawn`() {
        val timeline = timeline(flying(at(8, 0), 50.0) + flying(at(8, 32), 54.0), from = at(9, 0))

        timeline.day(day).gaps shouldBe emptyList()
    }

    @Test
    fun `days span the range in local time, the newest positions open it`() {
        val timeline = timeline(
            listOf(point(at(10, 0)), point(at(10, 1)), point(at(9, 0, day.plusDays(1))), point(at(9, 1, day.plusDays(1)))),
            from = at(12, 0, day.minusDays(1)),
            until = at(12, 0, day.plusDays(1)),
        )

        timeline.days shouldBe listOf(day.minusDays(1), day, day.plusDays(1))
        timeline.latestStart() shouldBe at(9, 0, day.plusDays(1))
        timeline(emptyList()).latestStart() shouldBe null
    }

    // Replaying a window

    @Test
    fun `a window with positions opens at the first one in it`() {
        val timeline = timeline(listOf(at(10, 0), at(10, 2), at(10, 30), at(10, 32), at(10, 40), at(10, 42)).map { point(it) })

        timeline.replayTimeFor(at(10, 15), at(11, 0)) shouldBe at(10, 30)
    }

    @Test
    fun `a window with only a sighting opens at the sighting`() {
        val timeline = timeline(listOf(at(10, 0), at(10, 2), at(10, 30)).map { point(it) })

        timeline.replayTimeFor(at(10, 15), at(10, 45)) shouldBe at(10, 30)
    }

    @Test
    fun `an edge across the window's start opens at the start, without a point in the window`() {
        val timeline = timeline(listOf(at(10, 58), at(11, 2)).map { point(it) })

        timeline.replayTimeFor(at(11, 0), at(11, 1)) shouldBe at(11, 0)
    }

    @Test
    fun `a position at the window's end is not in the window`() {
        // As close to the window as the edge starting at its end, a position in it would have won
        val before = at(10, 0) - 1
        val timeline = timeline(listOf(point(before - 60_000), point(before), point(at(11, 0)), point(at(11, 2))))

        timeline.replayTimeFor(at(10, 0), at(11, 0)) shouldBe before
    }

    @Test
    fun `a window without positions opens at the nearest one before or after it`() {
        val timeline = timeline(listOf(at(10, 0), at(10, 2), at(14, 0), at(14, 2)).map { point(it) })

        timeline.replayTimeFor(at(11, 0), at(12, 0)) shouldBe at(10, 2)
        timeline.replayTimeFor(at(13, 0), at(13, 30)) shouldBe at(14, 0)
    }

    @Test
    fun `a window after a track ending at midnight opens just before it, on the earlier day`() {
        val midnight = at(0, 0, day.plusDays(1))
        val timeline = timeline(listOf(point(at(23, 58)), point(at(0, 2, day.plusDays(1)))), until = midnight)

        val time = timeline.replayTimeFor(at(1, 0, day.plusDays(1)), at(2, 0, day.plusDays(1)))

        time shouldBe midnight - 1
        timeline.localDate(time!!) shouldBe day
        timeline.days.last() shouldBe day
    }

    @Test
    fun `an empty history has no time for a window`() {
        timeline(emptyList()).replayTimeFor(at(10, 0), at(11, 0)) shouldBe null
    }

    @Test
    fun `a window across midnight opens on the later day when the first position is there`() {
        val timeline = timeline(listOf(at(22, 0), at(22, 2), at(0, 10, day.plusDays(1)), at(0, 12, day.plusDays(1))).map { point(it) })

        val time = timeline.replayTimeFor(at(23, 30), at(0, 30, day.plusDays(1)))

        time shouldBe at(0, 10, day.plusDays(1))
        timeline.localDate(time!!) shouldBe day.plusDays(1)
    }

    @Test
    fun `the 23 o'clock slot of a half-hour zone opens on the next day when it was seen after midnight`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val next = day.plusDays(1)
        val now = LocalDateTime.of(next, java.time.LocalTime.NOON).atZone(kolkata).toInstant()
        val start = WatchActivityTimeline.hourOf(WatchActivityGrid.startOf(now, kolkata, days = 2))
        val activity = WatchActivityTimeline(start, List(48) { WatchActivityTimeline.Cell.ACTIVE }, List(48) { 1 })
        val slot = WatchActivityGrid.build(activity, kolkata, now, days = 2).days.single { it.date == day }.slots[23]
        val windowFrom = slot.hours.min().toEpochMilli()
        val windowUntil = slot.hours.max().toEpochMilli() + 3_600_000
        val timeline = timeline(
            listOf(at(22, 0, zone = kolkata), at(22, 2, zone = kolkata), at(0, 10, next, kolkata), at(0, 12, next, kolkata))
                .map { point(it) },
            from = at(0, 0, zone = kolkata),
            until = at(0, 0, next.plusDays(1), kolkata),
            zone = kolkata,
        )

        val time = timeline.replayTimeFor(windowFrom, windowUntil)

        time shouldBe at(0, 10, next, kolkata)
        timeline.localDate(time!!) shouldBe next
    }

    // Segments

    private fun located(time: Long, provenance: Provenance = Provenance.OBSERVED, lat: Double = 50.0) =
        AircraftHistoryTracks.HistoryPoint(point(time, lat = lat), provenance)

    private fun segmented(vararg segments: Segment) = HistoryTimeline(
        AircraftHistoryTracks.Track(
            maxGapMs = 300_000L,
            from = at(0, 0, day.minusDays(1)),
            until = at(0, 0, day.plusDays(2)),
            segments = segments.toList(),
        ),
        berlin,
    )

    private fun observed(points: List<TrailPoint>) = Segment.bounded(points.map { AircraftHistoryTracks.HistoryPoint(it, Provenance.OBSERVED) })

    @Test
    fun `nothing joins two segments, an exit and a re-entry are apart`() {
        // Two minutes apart, one segment would join them with an edge
        val exit = flying(at(10, 0), 50.0)
        val reentry = flying(at(10, 4), 50.5)
        val timeline = segmented(observed(exit), observed(reentry))

        val d = timeline.day(day)
        d.stretches.map { it.start to it.end } shouldBe listOf(at(10, 0) to at(10, 2), at(10, 4) to at(10, 6))
        d.edges.none { it.start < at(10, 4) && it.end > at(10, 2) } shouldBe true
        d.sightings shouldBe emptyList()
        timeline.positionAt(at(10, 3)) shouldBe null
        timeline.advance(d, at(10, 2), 1_000) shouldBe HistoryTimeline.Step(at(10, 4) + 1_000, playing = true)

        // A reception gap within one segment, none between two
        val before = flying(at(10, 0), 50.0)
        val after = flying(at(10, 32), 54.0)
        segmented(observed(before + after)).day(day).gaps.size shouldBe 1
        segmented(observed(before), observed(after)).day(day).gaps shouldBe emptyList()
    }

    @Test
    fun `a transit of only computed edge points moves, but is never a sighting`() {
        val timeline = segmented(
            Segment.bounded(listOf(located(at(10, 0), Provenance.SYNTHETIC, 50.0), located(at(10, 2), Provenance.SYNTHETIC, 50.2))),
            Segment.bounded(listOf(located(at(11, 0), Provenance.SYNTHETIC))),
        )

        val d = timeline.day(day)
        d.edges.size shouldBe 1
        d.stretches.map { it.start to it.end } shouldBe listOf(at(10, 0) to at(10, 2))
        d.sightings shouldBe emptyList()
        val plane = timeline.planeAt("3C65A3", at(10, 1))!!
        plane.latitude shouldBe (50.1 plusOrMinus 1e-9)
        // Placed on the line between them, estimated, not seen there
        timeline.positionAt(at(10, 1))!!.speedKnots shouldBe 360
        timeline.positionAt(at(11, 0)) shouldBe null
    }

    @Test
    fun `a seen point wins over a computed or neighbouring one at the same time`() {
        val timeline = segmented(
            Segment.bounded(
                listOf(
                    located(at(10, 0), Provenance.SYNTHETIC, lat = 49.0),
                    located(at(10, 0), Provenance.OBSERVED, lat = 50.0),
                    located(at(10, 2), Provenance.OBSERVED, lat = 50.2),
                )
            ),
            Segment.bounded(
                listOf(
                    located(at(12, 0), Provenance.HALO, lat = 51.0),
                    located(at(12, 0), Provenance.OBSERVED, lat = 50.0),
                )
            ),
        )

        val d = timeline.day(day)
        d.edges.single().startPoint.latitude shouldBe (50.0 plusOrMinus 1e-9)
        d.sightings.single().latitude shouldBe 50.0
        d.sightings.single().observedAt shouldBe at(12, 0)
    }

    @Test
    fun `a sighting in a segment shows only within the segment, the single history's around its time`() {
        val seen = at(10, 20)
        val entry = seen - 30_000
        val exit = seen + 30_000
        val inSegment = segmented(Segment.bounded(listOf(located(seen)), AircraftHistoryTracks.Bounds(entry, exit)))

        inSegment.positionAt(entry - 1_000) shouldBe null
        inSegment.positionAt(entry + 1_000)!!.point.observedAt shouldBe seen
        inSegment.positionAt(exit - 1_000)!!.point.observedAt shouldBe seen
        inSegment.positionAt(exit + 1_000) shouldBe null

        val single = timeline(listOf(point(seen)))
        single.positionAt(entry - 1_000)!!.point.observedAt shouldBe seen
        single.positionAt(exit + 1_000)!!.point.observedAt shouldBe seen
        single.positionAt(seen + HistoryTimeline.SIGHTING_SHOW_MS + 1) shouldBe null
    }

    @Test
    fun `the single history is one segment of seen points`() {
        val points = listOf(at(10, 0), at(10, 1), at(10, 30)).map { point(it) }
        val track = AircraftHistoryTracks.Track(points, 300_000L, at(0, 0), at(0, 0, day.plusDays(1)))

        val segment = track.segments.single()
        segment.bounds shouldBe null
        segment.points.map { it.provenance }.toSet() shouldBe setOf(Provenance.OBSERVED)
        track.points shouldBe points
    }

    @Test
    fun `hours not loaded yet are drawn over what was not recorded`() {
        val timeline = timeline(
            listOf(point(at(12, 0))),
            from = at(6, 0),
            until = at(18, 0),
            hours = listOf(HistoryHourStatus(at(8, 0), HistoryHourStatus.COVERAGE_NONE)),
        )
        val load = ReplayLoad(at(6, 0), at(18, 0), otherwise = ReplayLoad.HourState.LOADED)
            .with(at(8, 0), ReplayLoad.HourState.UNKNOWN)
            .with(at(13, 0), ReplayLoad.HourState.LOADING)
            .with(at(14, 0), ReplayLoad.HourState.FAILED)

        val d = timeline.day(day)
        d.spansWith(load).map { Triple(it.kind, it.start, it.end) } shouldBe listOf(
            Triple(HistoryTimeline.SpanKind.NOT_RECORDED, at(8, 0), at(9, 0)),
            Triple(HistoryTimeline.SpanKind.NOT_LOADED, at(8, 0), at(9, 0)),
            Triple(HistoryTimeline.SpanKind.NOT_LOADED, at(13, 0), at(15, 0)),
            Triple(HistoryTimeline.SpanKind.OUTSIDE, at(0, 0), at(6, 0)),
            Triple(HistoryTimeline.SpanKind.OUTSIDE, at(18, 0), at(0, 0, day.plusDays(1))),
        )
        // A single history has every hour loaded
        d.spansWith(ReplayLoad.loaded(at(6, 0), at(18, 0))) shouldBe d.spans
    }

    private fun edge(a: TrailPoint, b: TrailPoint) = HistoryTimeline.Edge(a, b, a.observedAt, b.observedAt)

    private fun ground(time: Long, lat: Double = 50.0, altitude: Double? = null) =
        point(time, lat = lat, altitude = altitude).copy(onGround = true)

    private fun airborne(time: Long, lat: Double = 50.0, altitude: Double = 35_000.0) =
        point(time, lat = lat, altitude = altitude).copy(onGround = false)

    @Test
    fun `a take-off edge keeps each end as observed and is unknown in between`() {
        val a = ground(at(10, 0), lat = 50.0)
        val b = airborne(at(10, 2), lat = 50.2, altitude = 1_500.0)
        val e = edge(a, b)

        e.pointAt(at(10, 0)) shouldBe TrailPoint(50.0, 8.0, null, at(10, 0), onGround = true)
        e.pointAt(at(10, 2)) shouldBe TrailPoint(50.2, 8.0, 1_500.0, at(10, 2), onGround = false)
        val mid = e.pointAt(at(10, 1))
        mid.latitude shouldBe (50.1 plusOrMinus 1e-9)
        mid.altitudeFeet shouldBe null
        mid.onGround shouldBe null
        mid.observedAt shouldBe at(10, 1)
    }

    @Test
    fun `an airborne edge stays airborne in between`() {
        val e = edge(airborne(at(10, 0), altitude = 30_000.0), airborne(at(10, 2), lat = 50.2, altitude = 32_000.0))

        e.pointAt(at(10, 0)) shouldBe TrailPoint(50.0, 8.0, 30_000.0, at(10, 0), onGround = false)
        e.pointAt(at(10, 2)) shouldBe TrailPoint(50.2, 8.0, 32_000.0, at(10, 2), onGround = false)
        val mid = e.pointAt(at(10, 1))
        mid.altitudeFeet shouldBe (31_000.0 plusOrMinus 1e-6)
        mid.onGround shouldBe false
    }

    @Test
    fun `a ground edge stays on the ground in between, a ground point keeps its own altitude`() {
        val e = edge(ground(at(10, 0), altitude = 400.0), ground(at(10, 2), lat = 50.2))

        e.pointAt(at(10, 0)) shouldBe TrailPoint(50.0, 8.0, 400.0, at(10, 0), onGround = true)
        e.pointAt(at(10, 2)) shouldBe TrailPoint(50.2, 8.0, null, at(10, 2), onGround = true)
        val mid = e.pointAt(at(10, 1))
        mid.latitude shouldBe (50.1 plusOrMinus 1e-9)
        mid.altitudeFeet shouldBe null
        mid.onGround shouldBe true
    }

    @Test
    fun `an edge with an unknown end is unknown in between, a known end keeps its altitude`() {
        val unknown = point(at(10, 2), lat = 50.2, altitude = null)
        val e = edge(airborne(at(10, 0), altitude = 3_000.0), unknown)

        e.pointAt(at(10, 0)) shouldBe TrailPoint(50.0, 8.0, 3_000.0, at(10, 0), onGround = false)
        e.pointAt(at(10, 2)) shouldBe TrailPoint(50.2, 8.0, null, at(10, 2), onGround = null)
        e.pointAt(at(10, 1)).onGround shouldBe null

        val both = edge(point(at(10, 0), altitude = 5_000.0), point(at(10, 2), altitude = 6_000.0))
        both.pointAt(at(10, 0)) shouldBe TrailPoint(50.0, 8.0, 5_000.0, at(10, 0), onGround = null)
        both.pointAt(at(10, 1)).altitudeFeet shouldBe (5_500.0 plusOrMinus 1e-6)
        both.pointAt(at(10, 1)).onGround shouldBe null
    }
}
