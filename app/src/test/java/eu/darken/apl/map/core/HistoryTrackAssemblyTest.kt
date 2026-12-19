package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftHistoryTracks.Bounds
import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.map.core.HistoryTrackAssembly.Clip
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackHour
import eu.darken.apl.server.api.HistoryTrackSegment
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

class HistoryTrackAssemblyTest : BaseTest() {

    private fun point(time: Long, lat: Double = 50.0, lon: Double = 8.0, altitude: Double? = 30_000.0) =
        TrailPoint(latitude = lat, longitude = lon, altitudeFeet = altitude, observedAt = time)

    /** Every [stepMs] from [from] to [until] inclusive, each a little further north. */
    private fun every(from: Long, until: Long, stepMs: Long = 2 * MINUTE): List<TrailPoint> =
        (from..until step stepMs).mapIndexed { i, time -> point(time, lat = 50.0 + i * 0.001) }

    private fun hourDto(hour: Long, coverage: String = FULL, final: Boolean = true) =
        HistoryTrackHour(hour, hour, hour + HOUR, coverage, final, emptyList())

    /** As the server picks an entry's points: those in the range plus a neighbour beyond each bound it joins to. */
    private fun serverPoints(all: List<TrailPoint>, from: Long, until: Long): List<TrailPoint> {
        val sorted = all.sortedBy { it.observedAt }.distinctBy { it.observedAt }
        val first = sorted.indexOfFirst { it.observedAt >= from }.takeIf { it >= 0 } ?: sorted.size
        val end = sorted.indexOfFirst { it.observedAt >= until }.takeIf { it >= 0 } ?: sorted.size
        fun joined(a: TrailPoint, b: TrailPoint) = b.observedAt - a.observedAt <= GAP
        val start = if (first in 1 until sorted.size && joined(sorted[first - 1], sorted[first])) first - 1 else first
        val stop = if (end in 1 until sorted.size && joined(sorted[end - 1], sorted[end])) end + 1 else end
        return sorted.subList(start, stop).toList()
    }

    /** As the server clips runs into a range. */
    private fun serverRuns(all: List<HistoryRunSpan>, from: Long, until: Long): List<HistoryRunSpan> = all
        .filter { it.startAt < until && it.lastSeenAt >= from }
        .map { it.copy(startAt = it.startAt.coerceIn(from, until - 1), lastSeenAt = it.lastSeenAt.coerceIn(from, until - 1)) }
        .sortedWith(compareBy({ it.kind }, { it.startAt }, { it.value }, { it.lastSeenAt }))

    private fun serverChunk(
        hour: Long,
        all: List<TrailPoint>,
        runs: List<HistoryRunSpan> = emptyList(),
        coverage: String = FULL,
    ): AircraftHourChunk {
        val dto = hourDto(hour, coverage)
        val points = serverPoints(all, hour, hour + HOUR)
        val hourRuns = serverRuns(runs, hour, hour + HOUR)
        if (points.isEmpty() && hourRuns.isEmpty()) return AircraftHourChunk.empty(HEX, dto)
        return AircraftHourChunk.of(
            dto,
            HistoryTrackAircraft(
                aircraftId = HEX.lowercase(),
                registration = "D-ABCD",
                aircraftType = "A320",
                category = "A3",
                runs = hourRuns,
                segments = if (points.isEmpty()) emptyList() else listOf(HistoryTrackSegment(points)),
            ),
        )
    }

    private fun serverChunks(
        from: Long,
        until: Long,
        all: List<TrailPoint>,
        runs: List<HistoryRunSpan> = emptyList(),
        coverage: (Long) -> String = { FULL },
    ): List<AircraftHourChunk> = (ReplayLoad.hourOf(from) until until step HOUR).map { serverChunk(it, all, runs, coverage(it)) }

    /** The whole window's track in one piece, what the joined hours have to lay out alike. */
    private fun wholeWindow(
        all: List<TrailPoint>,
        from: Long,
        until: Long,
        runs: List<HistoryRunSpan>,
        hours: List<HistoryHourStatus>,
    ) = AircraftHistoryTracks.Track(
        points = serverPoints(all, from, until),
        maxGapMs = GAP,
        from = from,
        until = until,
        runs = serverRuns(runs, from, until),
        hours = hours,
        registration = "D-ABCD",
        aircraftType = "A320",
        category = "A3",
    )

    private fun assemble(
        from: Long,
        until: Long,
        chunks: List<AircraftHourChunk>,
        load: ReplayLoad = ReplayLoad.loaded(from, until),
        clip: Clip = Clip.AIRCRAFT,
        maxPoints: Int? = AircraftHistoryTracks.MAX_POINTS,
    ) = HistoryTrackAssembly.track(from, until, GAP, load, chunks, clip, maxPoints)

    private fun shouldLayOutAlike(assembled: AircraftHistoryTracks.Track, single: AircraftHistoryTracks.Track, zone: ZoneId) {
        assembled.runs shouldBe single.runs
        assembled.hours shouldBe single.hours
        assembled.registration shouldBe single.registration
        val a = HistoryTimeline(assembled, zone)
        val b = HistoryTimeline(single, zone)
        a.days shouldBe b.days
        a.days.forEach { date ->
            withClue("$date in $zone") { a.day(date) shouldBe b.day(date) }
        }
    }

    private fun areaChunk(hour: Long, vararg segments: HistoryTrackSegment) = AircraftHourChunk.of(
        hourDto(hour),
        HistoryTrackAircraft(aircraftId = HEX.lowercase(), runs = emptyList(), segments = segments.toList()),
    )

    @Test
    fun `joined hours reproduce the whole-window track, with a positionless hour and a run across midnight`() {
        val from = NIGHT
        val until = NIGHT + 4 * HOUR
        val points = listOf(point(NIGHT + 5 * MINUTE)) +
                every(NIGHT + 30 * MINUTE, NIGHT + HOUR + 58 * MINUTE) +
                every(NIGHT + 2 * HOUR + MINUTE, NIGHT + 2 * HOUR + 40 * MINUTE, 3 * MINUTE)
        val runs = listOf(
            HistoryRunSpan("callsign", "DLH4", NIGHT + 5 * MINUTE, NIGHT + 3 * HOUR + 30 * MINUTE),
            HistoryRunSpan("squawk", "1000", NIGHT + 5 * MINUTE, NIGHT + HOUR + 10 * MINUTE),
        )
        val chunks = serverChunks(from, until, points, runs) { if (it == NIGHT + 2 * HOUR) PARTIAL else FULL }
        chunks[3].segments.shouldBeEmpty()
        chunks[3].runs shouldHaveSize 1

        val assembled = assemble(from, until, chunks)

        assembled.segments shouldHaveSize 1
        assembled.runs shouldBe runs
        val single = wholeWindow(points, from, until, runs, chunks.map { it.status })
        shouldLayOutAlike(assembled, single, ZoneOffset.UTC)
        shouldLayOutAlike(assembled, single, BERLIN)

        val timeline = HistoryTimeline(assembled, ZoneOffset.UTC)
        timeline.day(LocalDate.of(2026, 11, 14)).sightings.map { it.observedAt } shouldBe listOf(NIGHT + 5 * MINUTE)
        timeline.day(LocalDate.of(2026, 11, 15)).spans shouldBe listOf(
            HistoryTimeline.Span(NIGHT + 2 * HOUR, NIGHT + 3 * HOUR, HistoryTimeline.SpanKind.PARTIAL),
            HistoryTimeline.Span(NIGHT + 4 * HOUR, NIGHT + 26 * HOUR, HistoryTimeline.SpanKind.OUTSIDE),
        )
        timeline.callsignAt(NIGHT + 3 * HOUR + 10 * MINUTE) shouldBe "DLH4"
    }

    @Test
    fun `a point at an hour's first ms belongs to that hour`() {
        val from = BASE
        val until = BASE + 2 * HOUR
        val points = listOf(point(BASE + 58 * MINUTE), point(BASE + HOUR, lat = 50.1), point(BASE + HOUR + 2 * MINUTE, lat = 50.2))
        val chunks = serverChunks(from, until, points)
        chunks[0].segments.single().map { it.provenance } shouldBe listOf(Provenance.OBSERVED, Provenance.HALO)

        val both = assemble(from, until, chunks)

        both.segments.single().points.map { it.observedAt to it.provenance } shouldBe listOf(
            BASE + 58 * MINUTE to Provenance.OBSERVED,
            BASE + HOUR to Provenance.OBSERVED,
            BASE + HOUR + 2 * MINUTE to Provenance.OBSERVED,
        )
        HistoryTimeline(both, ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14)).edges.map { it.start to it.end } shouldBe listOf(
            BASE + 58 * MINUTE to BASE + HOUR,
            BASE + HOUR to BASE + HOUR + 2 * MINUTE,
        )

        val firstOnly = assemble(from, until, chunks, ReplayLoad(from, until, mapOf(BASE to ReplayLoad.HourState.LOADED)))

        val segment = firstOnly.segments.single()
        segment.bounds shouldBe Bounds(BASE, BASE + HOUR)
        segment.points.last().provenance shouldBe Provenance.HALO
        val day = HistoryTimeline(firstOnly, ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14))
        day.edges.map { it.start to it.end } shouldBe listOf(BASE + 58 * MINUTE to BASE + HOUR)
        day.sightings.shouldBeEmpty()
        day.stretches.map { it.start to it.end } shouldBe listOf(BASE + 58 * MINUTE to BASE + HOUR)
    }

    @Test
    fun `an isolated point at an hour's first ms is a sighting only once that hour is loaded`() {
        val from = BASE
        val until = BASE + 2 * HOUR
        val points = listOf(point(BASE + 30 * MINUTE), point(BASE + HOUR))
        val chunks = serverChunks(from, until, points)

        val both = HistoryTimeline(assemble(from, until, chunks), ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14))
        both.sightings.map { it.observedAt } shouldBe listOf(BASE + 30 * MINUTE, BASE + HOUR)

        val load = ReplayLoad(from, until, mapOf(BASE to ReplayLoad.HourState.LOADED))
        val firstOnly = HistoryTimeline(assemble(from, until, chunks, load), ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14))
        firstOnly.sightings.map { it.observedAt } shouldBe listOf(BASE + 30 * MINUTE)
    }

    @Test
    fun `an hour not loaded in between splits the track without a reception gap across it`() {
        val from = BASE
        val until = BASE + 3 * HOUR
        val points = every(BASE, BASE + 2 * HOUR + 59 * MINUTE, MINUTE)
        val load = ReplayLoad(
            from,
            until,
            mapOf(BASE to ReplayLoad.HourState.LOADED, BASE + 2 * HOUR to ReplayLoad.HourState.LOADED),
        )

        val track = assemble(from, until, serverChunks(from, until, points), load)

        track.segments.map { it.bounds } shouldBe listOf(Bounds(BASE, BASE + HOUR), Bounds(BASE + 2 * HOUR, BASE + 3 * HOUR))
        track.hours.map { it.hour } shouldBe listOf(BASE, BASE + 2 * HOUR)
        val day = HistoryTimeline(track, ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14))
        day.gaps.shouldBeEmpty()
        day.edges.filter { it.end > BASE + HOUR && it.start < BASE + 2 * HOUR }.shouldBeEmpty()
        day.edges.first().start shouldBe BASE
        day.edges.maxOf { if (it.end <= BASE + HOUR) it.end else Long.MIN_VALUE } shouldBe BASE + HOUR
        day.edges.minOf { if (it.start >= BASE + 2 * HOUR) it.start else Long.MAX_VALUE } shouldBe BASE + 2 * HOUR
        day.stretches.map { it.start to it.end } shouldBe listOf(
            BASE to BASE + HOUR,
            BASE + 2 * HOUR to BASE + 2 * HOUR + 59 * MINUTE,
        )
        day.spansWith(load).filter { it.kind == HistoryTimeline.SpanKind.NOT_LOADED } shouldBe listOf(
            HistoryTimeline.Span(BASE + HOUR, BASE + 2 * HOUR, HistoryTimeline.SpanKind.NOT_LOADED),
        )
    }

    @Test
    fun `leaving and re-entering an area is two segments with nothing between`() {
        val chunk = areaChunk(
            BASE,
            HistoryTrackSegment(
                listOf(point(BASE + 10 * MINUTE), point(BASE + 11 * MINUTE), point(BASE + 12 * MINUTE), point(BASE + 13 * MINUTE)),
                clippedStart = true,
                clippedEnd = true,
            ),
            HistoryTrackSegment(
                listOf(point(BASE + 20 * MINUTE), point(BASE + 21 * MINUTE), point(BASE + 22 * MINUTE)),
                clippedStart = true,
                clippedEnd = true,
            ),
        )

        val track = assemble(BASE, BASE + HOUR, listOf(chunk), clip = Clip.AREA)

        track.segments.map { it.bounds } shouldBe listOf(
            Bounds(BASE + 10 * MINUTE, BASE + 13 * MINUTE),
            Bounds(BASE + 20 * MINUTE, BASE + 22 * MINUTE),
        )
        track.segments[0].points.map { it.provenance } shouldBe
                listOf(Provenance.SYNTHETIC, Provenance.OBSERVED, Provenance.OBSERVED, Provenance.SYNTHETIC)
        val day = HistoryTimeline(track, ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14))
        day.stretches.map { it.start to it.end } shouldBe listOf(
            BASE + 10 * MINUTE to BASE + 13 * MINUTE,
            BASE + 20 * MINUTE to BASE + 22 * MINUTE,
        )
        day.edges.filter { it.start < BASE + 20 * MINUTE && it.end > BASE + 13 * MINUTE }.shouldBeEmpty()
        day.gaps.shouldBeEmpty()
        day.sightings.shouldBeEmpty()
    }

    @Test
    fun `a transit of only two edge points is an edge and a stretch but no sighting`() {
        val chunk = areaChunk(
            BASE,
            HistoryTrackSegment(listOf(point(BASE + 10 * MINUTE), point(BASE + 10 * MINUTE + 40_000)), clippedStart = true, clippedEnd = true),
            HistoryTrackSegment(listOf(point(BASE + 30 * MINUTE)), clippedStart = true, clippedEnd = true),
        )

        val track = assemble(BASE, BASE + HOUR, listOf(chunk), clip = Clip.AREA)

        track.segments.first().points.map { it.provenance } shouldBe listOf(Provenance.SYNTHETIC, Provenance.SYNTHETIC)
        val day = HistoryTimeline(track, ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14))
        day.edges.map { it.start to it.end } shouldBe listOf(BASE + 10 * MINUTE to BASE + 10 * MINUTE + 40_000)
        day.stretches.map { it.start to it.end } shouldBe listOf(BASE + 10 * MINUTE to BASE + 10 * MINUTE + 40_000)
        day.sightings.shouldBeEmpty()
    }

    @Test
    fun `an observed point wins over a neighbour at the same ms`() {
        val halo = point(BASE + HOUR + 30_000, lat = 50.5)
        val real = point(BASE + HOUR + 30_000, lat = 50.6)
        val first = AircraftHourChunk.of(
            hourDto(BASE),
            HistoryTrackAircraft(HEX, runs = emptyList(), segments = listOf(HistoryTrackSegment(listOf(point(BASE + 59 * MINUTE), halo)))),
        )
        val second = AircraftHourChunk.of(
            hourDto(BASE + HOUR),
            HistoryTrackAircraft(
                HEX,
                runs = emptyList(),
                segments = listOf(HistoryTrackSegment(listOf(point(BASE + 59 * MINUTE), real, point(BASE + HOUR + 2 * MINUTE)))),
            ),
        )

        val points = assemble(BASE, BASE + 2 * HOUR, listOf(first, second)).segments.single().points

        points.map { it.observedAt } shouldBe listOf(BASE + 59 * MINUTE, BASE + HOUR + 30_000, BASE + HOUR + 2 * MINUTE)
        points[1] shouldBe HistoryPoint(real, Provenance.OBSERVED)
        points[0].provenance shouldBe Provenance.OBSERVED
    }

    @Test
    fun `a crossing over an hour's edge joins across it`() {
        val first = areaChunk(
            BASE,
            HistoryTrackSegment(
                listOf(point(BASE + 58 * MINUTE), point(BASE + 59 * MINUTE + 30_000), point(BASE + HOUR + 30_000)),
                clippedStart = true,
            ),
        )
        val second = areaChunk(
            BASE + HOUR,
            HistoryTrackSegment(
                listOf(point(BASE + 59 * MINUTE + 30_000), point(BASE + HOUR + 30_000), point(BASE + HOUR + MINUTE)),
                clippedEnd = true,
            ),
        )

        val joined = assemble(BASE, BASE + 2 * HOUR, listOf(first, second), clip = Clip.AREA)

        val segment = joined.segments.single()
        segment.bounds shouldBe Bounds(BASE + 58 * MINUTE, BASE + HOUR + MINUTE)
        segment.points.map { it.provenance } shouldBe
                listOf(Provenance.SYNTHETIC, Provenance.OBSERVED, Provenance.OBSERVED, Provenance.SYNTHETIC)
        val day = HistoryTimeline(joined, ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14))
        day.edges.map { it.start to it.end } shouldBe listOf(
            BASE + 58 * MINUTE to BASE + 59 * MINUTE + 30_000,
            BASE + 59 * MINUTE + 30_000 to BASE + HOUR + 30_000,
            BASE + HOUR + 30_000 to BASE + HOUR + MINUTE,
        )
        day.stretches.map { it.start to it.end } shouldBe listOf(BASE + 58 * MINUTE to BASE + HOUR + MINUTE)

        val firstOnly = assemble(
            BASE,
            BASE + 2 * HOUR,
            listOf(first, second),
            ReplayLoad(BASE, BASE + 2 * HOUR, mapOf(BASE to ReplayLoad.HourState.LOADED)),
            Clip.AREA,
        )
        firstOnly.segments.single().bounds shouldBe Bounds(BASE + 58 * MINUTE, BASE + HOUR)
        HistoryTimeline(firstOnly, ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14)).edges.last().end shouldBe BASE + HOUR
    }

    @Test
    fun `an area segment not continued in the next hour stays apart`() {
        val first = areaChunk(BASE, HistoryTrackSegment(listOf(point(BASE + 50 * MINUTE), point(BASE + 55 * MINUTE)), clippedEnd = true))
        val second = areaChunk(BASE + HOUR, HistoryTrackSegment(listOf(point(BASE + HOUR + 5 * MINUTE), point(BASE + HOUR + 8 * MINUTE)), clippedStart = true))

        val track = assemble(BASE, BASE + 2 * HOUR, listOf(first, second), clip = Clip.AREA)

        track.segments.map { it.bounds } shouldBe listOf(
            Bounds(BASE + 50 * MINUTE, BASE + 55 * MINUTE),
            Bounds(BASE + HOUR + 5 * MINUTE, BASE + HOUR + 8 * MINUTE),
        )
    }

    @Test
    fun `a crossing of the antimeridian takes the short way across an hour's edge`() {
        val points = listOf(
            point(BASE + 58 * MINUTE, lon = 179.8),
            point(BASE + 59 * MINUTE + 30_000, lon = 179.95),
            point(BASE + HOUR + MINUTE, lon = -179.9),
            point(BASE + HOUR + 2 * MINUTE, lon = -179.8),
        )
        val chunks = serverChunks(BASE, BASE + 2 * HOUR, points)

        val track = assemble(BASE, BASE + 2 * HOUR, chunks)

        track.segments.single().points.map { it.point } shouldBe points
        val day = HistoryTimeline(track, ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14))
        val across = day.edges.single { it.start < BASE + HOUR && it.end > BASE + HOUR }
        abs(across.pointAt(BASE + HOUR).longitude) shouldBeGreaterThan 179.9
        day.edges.forEach { abs(HistoryTimeline.normalize(it.b.longitude - it.a.longitude)) shouldBeLessThan 1.0 }
    }

    @Test
    fun `a 23 hour local day lays out like the whole-window track`() {
        val date = LocalDate.of(2026, 3, 29)
        localDay(date, BERLIN, expectedHours = 23)
    }

    @Test
    fun `a 25 hour local day lays out like the whole-window track`() {
        val date = LocalDate.of(2026, 10, 25)
        localDay(date, BERLIN, expectedHours = 25)
    }

    @Test
    fun `a local day starting mid-hour lays out like the whole-window track`() {
        val date = LocalDate.of(2026, 11, 15)
        val kolkata = ZoneId.of("Asia/Kolkata")
        localDay(date, kolkata, expectedHours = 24)

        val from = date.atStartOfDay(kolkata).toInstant().toEpochMilli()
        Math.floorMod(from, HOUR) shouldBe 30 * MINUTE
    }

    private fun localDay(date: LocalDate, zone: ZoneId, expectedHours: Int) {
        val from = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val until = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val points = every(ReplayLoad.hourOf(from) - 2 * MINUTE, until + 2 * MINUTE)
        val runs = listOf(HistoryRunSpan("callsign", "DLH4", ReplayLoad.hourOf(from), until))
        val chunks = serverChunks(from, until, points, runs)

        val track = assemble(from, until, chunks)

        shouldLayOutAlike(track, wholeWindow(points, from, until, runs, chunks.map { it.status }), zone)
        val timeline = HistoryTimeline(track, zone)
        timeline.days shouldBe listOf(date)
        val day = timeline.day(date)
        (day.end - day.start) shouldBe expectedHours * HOUR
        day.start shouldBe from
        day.edges.first().start shouldBe from
        day.edges.last().end shouldBe until
        day.edges.zipWithNext().forEach { (a, b) -> b.start shouldBe a.end }
        day.stretches.map { it.start to it.end } shouldBe listOf(from to until)
        day.gaps.shouldBeEmpty()
        day.spans.shouldBeEmpty()
    }

    @Test
    fun `joined hours over the point cap keep the newest points and note where the omitted ones end`() {
        val from = BASE
        val until = BASE + 7 * HOUR
        // A point a second for 7 hours: 25,200 points, over the point cap
        val all = every(from, until - 1_000, stepMs = 1_000)
        val chunks = serverChunks(from, until, all)

        val assembled = assemble(from, until, chunks, maxPoints = AircraftHistoryTracks.MAX_POINTS)

        withClue("assembled points ${assembled.points.size}") {
            (assembled.points.size <= AircraftHistoryTracks.MAX_POINTS) shouldBe true
        }
        // Where the newest MAX_POINTS of the ascending points start
        assembled.omittedUntil shouldBe from + (all.size - AircraftHistoryTracks.MAX_POINTS) * 1_000L
        HistoryTimeline(assembled, ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14)).spans
            .any { it.kind == HistoryTimeline.SpanKind.OMITTED } shouldBe true
    }

    @Test
    fun `joined hours without a point cap keep every point and omit nothing`() {
        val from = BASE
        val until = BASE + 7 * HOUR
        val all = every(from, until - 1_000, stepMs = 1_000)
        val chunks = serverChunks(from, until, all)

        val assembled = assemble(from, until, chunks, maxPoints = null)

        assembled.points.size shouldBe all.size
        assembled.omittedUntil shouldBe null
        HistoryTimeline(assembled, ZoneOffset.UTC).day(LocalDate.of(2026, 11, 14)).spans
            .none { it.kind == HistoryTimeline.SpanKind.OMITTED } shouldBe true
    }

    @Test
    fun `an area's hours over the point cap keep the newest points by default`() {
        val from = BASE
        val until = BASE + 7 * HOUR
        val all = every(from, until - 1_000, stepMs = 1_000)
        val chunks = (from until until step HOUR).map { hour ->
            areaChunk(hour, HistoryTrackSegment(all.filter { it.observedAt >= hour && it.observedAt < hour + HOUR }))
        }

        val assembled = HistoryTrackAssembly.track(from, until, GAP, ReplayLoad.loaded(from, until), chunks, Clip.AREA)

        assembled.points.size shouldBe AircraftHistoryTracks.MAX_POINTS
        assembled.omittedUntil shouldBe from + (all.size - AircraftHistoryTracks.MAX_POINTS) * 1_000L
    }

    @Test
    fun `a transit of two edge points across an hour's end shows no observed details before the next hour loads`() {
        // Enters the circle 30 s before the hour ends and leaves it 30 s after: both points are computed crossings
        val chunk = areaChunk(
            BASE,
            HistoryTrackSegment(
                listOf(point(BASE + 59 * MINUTE + 30_000), point(BASE + HOUR + 30_000, lat = 50.1)),
                clippedStart = true,
                clippedEnd = true,
            ),
        )
        // The next hour is not loaded yet
        val load = ReplayLoad.loaded(BASE, BASE + 2 * HOUR).with(BASE + HOUR, ReplayLoad.HourState.UNKNOWN)

        val track = assemble(BASE, BASE + 2 * HOUR, listOf(chunk), load = load, clip = Clip.AREA)

        val timeline = HistoryTimeline(track, ZoneOffset.UTC)
        val between = BASE + 59 * MINUTE + 45_000
        // Drawn between the two crossings, as a transit of two edge points inside one hour is
        (timeline.positionAt(between) != null) shouldBe true
        timeline.detailsPositionAt(between) shouldBe null
    }

    private fun kindChunk(hour: Long, kind: String?) = AircraftHourChunk.of(
        hourDto(hour),
        HistoryTrackAircraft(
            aircraftId = HEX.lowercase(),
            kind = kind,
            runs = emptyList(),
            segments = listOf(HistoryTrackSegment(listOf(point(hour + MINUTE), point(hour + 2 * MINUTE)))),
        ),
    )

    @Test
    fun `a chunk keeps a known kind and drops an absent, unknown or unrecognised one`() {
        kindChunk(BASE, "helicopter").kind shouldBe AircraftKind.HELICOPTER
        kindChunk(BASE, null).kind shouldBe null
        kindChunk(BASE, "unknown").kind shouldBe null
        kindChunk(BASE, "zeppelin").kind shouldBe null
    }

    @Test
    fun `the track takes the newest known kind across its hours`() {
        val chunks = listOf(kindChunk(BASE, "glider"), kindChunk(BASE + HOUR, "helicopter"), kindChunk(BASE + 2 * HOUR, null))

        assemble(BASE, BASE + 3 * HOUR, chunks).kind shouldBe AircraftKind.HELICOPTER
    }

    @Test
    fun `a newer hour without a known kind keeps an older hour's kind`() {
        val absent = listOf(kindChunk(BASE, "helicopter"), kindChunk(BASE + HOUR, null))
        val unknown = listOf(kindChunk(BASE, "helicopter"), kindChunk(BASE + HOUR, "unknown"))

        assemble(BASE, BASE + 2 * HOUR, absent).kind shouldBe AircraftKind.HELICOPTER
        assemble(BASE, BASE + 2 * HOUR, unknown).kind shouldBe AircraftKind.HELICOPTER
        assemble(BASE, BASE + 2 * HOUR, unknown, clip = Clip.AREA).kind shouldBe AircraftKind.HELICOPTER
    }

    @Test
    fun `a track whose hours name no known kind has none`() {
        val chunks = listOf(kindChunk(BASE, null), kindChunk(BASE + HOUR, "unknown"))

        assemble(BASE, BASE + 2 * HOUR, chunks).kind shouldBe null
    }

    companion object {
        private const val HEX = "3C6444"
        private const val MINUTE = 60_000L
        private const val HOUR = 3_600_000L
        private const val GAP = 300_000L
        private const val FULL = HistoryHourStatus.COVERAGE_FULL
        private const val PARTIAL = HistoryHourStatus.COVERAGE_PARTIAL
        private val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")

        /** 2026-11-14T10:00Z. */
        private val BASE = Instant.parse("2026-11-14T10:00:00Z").toEpochMilli()

        /** 2026-11-14T22:00Z, two hours before a UTC midnight. */
        private val NIGHT = Instant.parse("2026-11-14T22:00:00Z").toEpochMilli()
    }
}
