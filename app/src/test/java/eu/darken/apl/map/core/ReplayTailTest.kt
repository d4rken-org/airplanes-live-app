package eu.darken.apl.map.core

import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class ReplayTailTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 10, 14)
    private val day = ReplayDay.of(date, utc)
    private val hour = ReplayLoad.HOUR_MS
    private val minute = 60_000L
    private val tail = ReplayTail.TAIL_MS

    private fun at(hour: Int, minute: Int): Long =
        LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(utc).toInstant().toEpochMilli()

    /** One point a minute from [start], [count] of them, 0.01 degrees of latitude apart. */
    private fun minutes(start: Long, count: Int, lat: Double = 50.0, altitude: Double = 35_000.0) =
        (0 until count).map { TrailPoint(lat + 0.01 * it, 8.0, altitude, start + it * minute) }

    /** Northbound at 450 kt, 0.125 degrees of latitude a minute, one point a minute from [start]. */
    private fun flying(start: Long, lat: Double, count: Int = 3) =
        (0 until count).map { TrailPoint(lat + 0.125 * it, 8.0, 35_000.0, start + it * minute) }

    private fun timeline(points: List<TrailPoint>) = HistoryTimeline(
        AircraftHistoryTracks.Track(points, 300_000L, day.start - 24 * hour, day.end + 24 * hour),
        utc,
    )

    private fun ReplayTail.Drawing.lines() = parts.flatMap { it.lines }

    private fun ReplayTail.Drawing.dots() = parts.flatMap { it.dots }

    // The tail rule

    @Test
    fun `an edge shows only while it lies wholly within the tail up to the cursor`() {
        val at = 10 * hour
        // Inside
        ReplayTail.shows(at - 10 * minute, at - 9 * minute, at) shouldBe true
        // Straddling the lower bound
        ReplayTail.shows(at - tail - minute / 2, at - tail + minute / 2, at) shouldBe false
        // Ending after the cursor, the one under it
        ReplayTail.shows(at - minute / 2, at + minute / 2, at) shouldBe false
        // Exactly on the bounds
        ReplayTail.shows(at - tail, at - tail + minute, at) shouldBe true
        ReplayTail.shows(at - minute, at, at) shouldBe true
        ReplayTail.shows(at - tail, at, at) shouldBe true
    }

    @Test
    fun `a gap shows only when it began within the tail and has ended`() {
        val at = 10 * hour
        // Long, began before the tail: never brings back old geometry
        ReplayTail.shows(at - 2 * hour, at - minute, at) shouldBe false
        ReplayTail.shows(at - 5 * minute, at - minute, at) shouldBe true
        // Not ended yet
        ReplayTail.shows(at - 5 * minute, at + minute, at) shouldBe false
    }

    @Test
    fun `a gap crossing midnight is timed from the shown day's start on both sides`() {
        // From 23:55 the day before to 00:05, relative to the shown day's start
        val start = -5 * minute
        val end = 5 * minute

        ReplayTail.shows(start, end, at = 4 * minute) shouldBe false
        ReplayTail.shows(start, end, at = 10 * minute) shouldBe true
        ReplayTail.shows(start, end, at = 16 * minute) shouldBe false
    }

    @Test
    fun `a sighting shows from its time until the tail has passed it`() {
        val at = 10 * hour
        ReplayTail.shows(at, at, at) shouldBe true
        ReplayTail.shows(at - tail, at - tail, at) shouldBe true
        ReplayTail.shows(at - tail - 1, at - tail - 1, at) shouldBe false
        ReplayTail.shows(at + 1, at + 1, at) shouldBe false
    }

    // The window

    @Test
    fun `the window is the cursor's hour and its neighbours`() {
        ReplayTail.window(at(10, 30), day) shouldBe ReplayTail.Window(at(9, 0), at(12, 0))
        ReplayTail.window(at(10, 30), day).hours shouldBe listOf(at(9, 0), at(10, 0), at(11, 0))
    }

    @Test
    fun `the window keeps to the shown day at its first and last hour`() {
        ReplayTail.window(at(0, 10), day).hours shouldBe listOf(at(0, 0), at(1, 0))
        ReplayTail.window(at(23, 50), day).hours shouldBe listOf(at(22, 0), at(23, 0))
    }

    @Test
    fun `the window keeps to a local day that starts within a UTC hour`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val local = ReplayDay.of(date, kolkata)

        // The day starts at 18:30 UTC the day before: its first hour is the UTC hour 18:00
        ReplayTail.window(local.start, local).hours shouldBe listOf(local.start - 30 * minute, local.start + 30 * minute)
        ReplayTail.window(local.end - 1, local).hours shouldBe listOf(local.end - 90 * minute, local.end - 30 * minute)
    }

    // Building

    @Test
    fun `every edge of the window is a two point feature of its own, timed from the day's start`() {
        val points = minutes(at(10, 0), 4)
        val drawing = ReplayTail().build(mapOf("AAAAAA" to timeline(points)), day, ReplayTail.window(at(10, 30), day))

        val lines = drawing.lines()
        drawing.timing.ids.toList() shouldBe listOf("a0", "a1", "a2")
        lines.map { it.start } shouldBe (0..2).map { 10 * hour + it * minute }
        lines.map { it.end } shouldBe (1..3).map { 10 * hour + it * minute }
        lines.forEach {
            it.latitudes.size shouldBe 2
            it.gap shouldBe false
            it.hex shouldBe "AAAAAA"
        }
        lines[1].latitudes.toList() shouldBe listOf(points[1].latitude, points[2].latitude)
        drawing.dayStart shouldBe day.start
        drawing.reducedDetail shouldBe false
    }

    @Test
    fun `edges are coloured by their own band, never merged`() {
        val points = listOf(
            TrailPoint(50.0, 8.0, 1_000.0, at(10, 0)),
            TrailPoint(50.01, 8.0, 1_000.0, at(10, 1)),
            TrailPoint(50.02, 8.0, 5_000.0, at(10, 2)),
        )

        val lines = ReplayTail().build(mapOf("AAAAAA" to timeline(points)), day, ReplayTail.window(at(10, 30), day)).lines()

        lines.map { it.bandFeet } shouldBe listOf(1_000.0, 5_000.0)
    }

    @Test
    fun `gaps and sightings carry their times, after the hour's edges`() {
        val sighting = TrailPoint(52.0, 9.0, 20_000.0, at(11, 30))
        val points = flying(at(10, 0), 50.0) + flying(at(10, 32), 54.0) + sighting

        val drawing = ReplayTail().build(mapOf("AAAAAA" to timeline(points)), day, ReplayTail.window(at(10, 30), day))

        val gap = drawing.lines().single { it.gap }
        gap.start shouldBe at(10, 2) - day.start
        gap.end shouldBe at(10, 32) - day.start
        gap.bandFeet shouldBe null
        val dot = drawing.dots().single()
        dot.at shouldBe at(11, 30) - day.start
        // 10:00 holds four edges and the gap, 11:00 the sighting
        drawing.timing.ids.toList() shouldBe (0..5).map { "a$it" }
        (drawing.timing.starts[4] to drawing.timing.ends[4]) shouldBe (gap.start to gap.end)
        (drawing.timing.starts[5] to drawing.timing.ends[5]) shouldBe (dot.at to dot.at)
    }

    @Test
    fun `ids are positions over every aircraft, hour and kind, by hex then hour`() {
        val tracks = listOf("BBBBBB", "AAAAAA").associateWith { hex ->
            val lat = if (hex == "AAAAAA") 50.0 else 40.0
            timeline(flying(at(9, 50), lat, count = 15) + flying(at(10, 35), lat + 6.0) + TrailPoint(lat, 9.0, 1_000.0, at(11, 30)))
        }

        val drawing = ReplayTail().build(tracks, day, ReplayTail.window(at(10, 30), day))

        drawing.drawn.map { it.hex to it.hour } shouldBe listOf("AAAAAA", "BBBBBB").flatMap { hex ->
            listOf(at(9, 0), at(10, 0), at(11, 0)).map { hex to it }
        }
        val features = drawing.drawn.flatMap { part -> part.lines.map { it.start to it.end } + part.dots.map { it.at to it.at } }
        drawing.timing.ids.toList() shouldBe features.indices.map { "a$it" }
        drawing.timing.starts.toList().zip(drawing.timing.ends.toList()) shouldBe features
        drawing.lines().any { it.gap } shouldBe true
        drawing.dots() shouldHaveSize 2
    }

    @Test
    fun `only the window's hours are drawn`() {
        val points = minutes(at(6, 0), 3) + minutes(at(10, 0), 3, lat = 51.0) + minutes(at(14, 0), 3, lat = 52.0)

        val drawing = ReplayTail().build(mapOf("AAAAAA" to timeline(points)), day, ReplayTail.window(at(10, 30), day))

        drawing.lines().map { it.start / hour }.toSet() shouldBe setOf(10L)
    }

    @Test
    fun `moving the cursor back leaves nothing of the hours shown before`() {
        val points = minutes(at(2, 0), 3) + minutes(at(6, 0), 3, lat = 51.0) + minutes(at(12, 0), 3, lat = 52.0)
        val tracks = mapOf("AAAAAA" to timeline(points))
        val tails = ReplayTail()

        tails.build(tracks, day, ReplayTail.window(at(12, 0), day))
        tails.build(tracks, day, ReplayTail.window(at(6, 0), day))
        val drawing = tails.build(tracks, day, ReplayTail.window(at(2, 0), day))

        drawing.parts.map { it.hour }.toSet() shouldBe setOf(at(1, 0), at(2, 0), at(3, 0))
        drawing.lines().forEach { (it.start / hour) shouldBe 2L }
        drawing.lines() shouldHaveSize 2
    }

    @Test
    fun `above the edge limit the window alone is thinned, ends kept, no sightings and never in one colour`() {
        // 22 edges and a sighting in the window, a busy hour far outside it
        val points = minutes(at(10, 0), 23) + TrailPoint(51.0, 9.0, 20_000.0, at(11, 0)) + minutes(at(20, 0), 50, lat = 40.0)
        val tracks = mapOf("AAAAAA" to timeline(points))
        val window = ReplayTail.window(at(10, 30), day)

        val drawing = ReplayTail(edgeLimit = 10).build(tracks, day, window)

        drawing.step shouldBe 3
        drawing.reducedDetail shouldBe true
        drawing.lines().map { it.start } shouldBe listOf(0, 3, 6, 9, 12, 15, 18, 21).map { 10 * hour + it * minute }
        drawing.lines().map { it.end } shouldBe listOf(3, 6, 9, 12, 15, 18, 21, 22).map { 10 * hour + it * minute }
        drawing.dots() shouldBe emptyList()
        ReplayOthers.step(tracks.values, date, limit = 10, window = window) shouldBe 3
        ReplayOthers.policy(tracks.values, date, edgeLimit = 10, window = window) shouldBe ReplayOthers.Policy(step = 3, oneColour = false)
        // The whole day counts the busy hour too
        ReplayOthers.step(tracks.values, date, limit = 10) shouldBe 8
    }

    @Test
    fun `a quiet window is not thinned however busy the rest of the day`() {
        val points = minutes(at(10, 0), 5) + minutes(at(20, 0), 50, lat = 40.0)

        val drawing = ReplayTail(edgeLimit = 10).build(mapOf("AAAAAA" to timeline(points)), day, ReplayTail.window(at(10, 30), day))

        drawing.step shouldBe 1
        drawing.lines() shouldHaveSize 4
    }

    @Test
    fun `an hour that stays in the window and holds the same is kept, another one is built`() {
        val tails = ReplayTail()
        val a = timeline(minutes(at(10, 0), 30) + minutes(at(11, 0), 3, lat = 51.0))
        val first = tails.build(mapOf("AAAAAA" to a), day, ReplayTail.window(at(10, 30), day))

        tails.build(mapOf("AAAAAA" to a), day, ReplayTail.window(at(10, 30), day)).sameAs(first) shouldBe true

        // New data after the window
        val paged = timeline(minutes(at(10, 0), 30) + minutes(at(11, 0), 3, lat = 51.0) + minutes(at(15, 0), 3))
        val again = tails.build(mapOf("AAAAAA" to paged), day, ReplayTail.window(at(10, 30), day))
        again.sameAs(first) shouldBe true

        // Moved on by an hour: 10:00 and 11:00 stay
        val moved = tails.build(mapOf("AAAAAA" to paged), day, ReplayTail.window(at(11, 30), day))
        moved.parts.single { it.hour == at(10, 0) } shouldBeSameInstanceAs first.parts.single { it.hour == at(10, 0) }
        moved.parts.single { it.hour == at(11, 0) } shouldBeSameInstanceAs first.parts.single { it.hour == at(11, 0) }
        moved.sameAs(first) shouldBe false

        // New data inside the window
        val inside = timeline(minutes(at(10, 0), 40) + minutes(at(11, 0), 3, lat = 51.0))
        val changed = tails.build(mapOf("AAAAAA" to inside), day, ReplayTail.window(at(10, 30), day))
        changed.parts.single { it.hour == at(10, 0) } shouldNotBeSameInstanceAs first.parts.single { it.hour == at(10, 0) }
        changed.sameAs(first) shouldBe false
    }

    @Test
    fun `the tail never reuses what the whole day drew, and the other way round`() {
        val a = timeline(minutes(at(10, 0), 5))
        val whole = ReplayOthers().build(mapOf("AAAAAA" to a), date)
        val drawing = ReplayTail().build(mapOf("AAAAAA" to a), day, ReplayTail.window(at(10, 30), day))

        // One merged line of 5 points for the whole day, an edge each for the tail
        whole.parts.single().lines.single().latitudes.size shouldBe 5
        drawing.lines() shouldHaveSize 4
        val wholeIds = whole.parts.single().lines.map { it.id }.toSet()
        drawing.timing.ids.none { it in wholeIds } shouldBe true
    }

    @Test
    fun `a gap that began before midnight and ended after it is a tail feature of the second day`() {
        // Lost at 23:53 the day before, found again at 00:05, 450 kt on both sides and across
        val points = flying(day.start - 9 * minute, 50.0) + flying(day.start + 5 * minute, 51.75)
        val timeline = timeline(points)
        val gap = timeline.day(date).gaps.single()
        gap.from.observedAt shouldBe day.start - 7 * minute
        gap.to.observedAt shouldBe day.start + 5 * minute

        val drawing = ReplayTail().build(mapOf("AAAAAA" to timeline), day, ReplayTail.window(day.start + 10 * minute, day))

        val gaps = drawing.lines().filter { it.gap }
        gaps shouldHaveSize 1
        gaps.single().start shouldBe -7 * minute
        gaps.single().end shouldBe 5 * minute
    }

    @Test
    fun `an aircraft added with nothing in the window leaves the drawing the same`() {
        val tails = ReplayTail()
        val a = timeline(minutes(at(10, 0), 30))
        val window = ReplayTail.window(at(10, 30), day)
        val first = tails.build(mapOf("AAAAAA" to a), day, window)

        val b = timeline(minutes(at(15, 0), 3, lat = 40.0))
        val second = tails.build(mapOf("AAAAAA" to a, "BBBBBB" to b), day, window)

        second.lines() shouldHaveSize first.lines().size
        second.sameAs(first) shouldBe true
    }

    @Test
    fun `a drawing written after another never shares an id with it, its ids are positions under one prefix`() {
        val tails = ReplayTail()
        val tracks = mapOf("AAAAAA" to timeline(minutes(at(9, 0), 6 * 60)))

        val first = tails.build(tracks, day, ReplayTail.window(at(10, 15), day))
        tails.written(first)
        // Written: the next drawing is built while the first is on screen
        val second = tails.build(tracks, day, ReplayTail.window(at(13, 15), day))

        listOf(first, second).forEach { drawing ->
            val ids = drawing.timing.ids.toList()
            val prefix = ids.first().trimEnd { it.isDigit() }
            ids shouldBe ids.indices.map { "$prefix$it" }
        }
        first.timing.ids.toSet().intersect(second.timing.ids.toSet()).shouldBeEmpty()
    }

    @Test
    fun `a drawing rebuilt the same under the other prefix is the same as the written one, one not written keeps the prefix`() {
        val tails = ReplayTail()
        val tracks = mapOf("AAAAAA" to timeline(minutes(at(10, 0), 30)))
        val window = ReplayTail.window(at(10, 30), day)
        val written = tails.build(tracks, day, window)
        tails.written(written)

        val rebuilt = tails.build(tracks, day, window)
        rebuilt.timing.ids.first() shouldNotBe written.timing.ids.first()
        rebuilt.sameAs(written) shouldBe true

        // Not written, so the next one is again numbered apart from what the map shows
        val next = tails.build(tracks, day, ReplayTail.window(at(11, 30), day))
        next.timing.ids.first() shouldBe rebuilt.timing.ids.first()
        next.timing.ids.toSet().intersect(written.timing.ids.toSet()).shouldBeEmpty()
    }
}
