package eu.darken.apl.map.core

import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs

class ReplayOthersTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 10, 14)

    private fun at(hour: Int, minute: Int): Long =
        LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(utc).toInstant().toEpochMilli()

    /** One point a minute from [start], [count] of them, 0.01 degrees of latitude apart. */
    private fun minutes(start: Long, count: Int, lat: Double = 50.0) =
        (0 until count).map { TrailPoint(lat + 0.01 * it, 8.0, 35_000.0, start + it * 60_000L) }

    /** Northbound at 450 kt, 0.125 degrees of latitude a minute, one point a minute from [start]. */
    private fun flying(start: Long, lat: Double, count: Int = 3) =
        (0 until count).map { TrailPoint(lat + 0.125 * it, 8.0, 35_000.0, start + it * 60_000L) }

    private fun timeline(points: List<TrailPoint>) = HistoryTimeline(
        AircraftHistoryTracks.Track(points, 300_000L, at(0, 0), at(0, 0) + 86_400_000L),
        utc,
    )

    private fun ReplayOthers.Drawing.part(hex: String) = parts.single { it.hex == hex }

    private fun ReplayOthers.Part.geometry() = lines.associate { it.id to (it.latitudes.toList() to it.longitudes.toList()) }

    @Test
    fun `another aircraft in the session leaves the ids of the others as they were`() {
        val a = timeline(minutes(at(10, 0), 30))
        val alone = ReplayOthers().build(mapOf("AAAAAA" to a), date)

        val joined = ReplayOthers().build(mapOf("BBBBBB" to timeline(minutes(at(10, 5), 30)), "AAAAAA" to a), date)

        joined.part("AAAAAA").geometry() shouldBe alone.part("AAAAAA").geometry()
        joined.part("AAAAAA").dots.map { it.id } shouldBe alone.part("AAAAAA").dots.map { it.id }
    }

    @Test
    fun `a later hour keeps the ids of the edges before it`() {
        val earlier = ReplayOthers().build(mapOf("AAAAAA" to timeline(minutes(at(10, 0), 51))), date).part("AAAAAA")
        val later = ReplayOthers().build(mapOf("AAAAAA" to timeline(minutes(at(10, 0), 91))), date).part("AAAAAA")

        earlier.lines shouldHaveSize 50
        later.lines shouldHaveSize 90
        val before = earlier.geometry()
        later.geometry().filterKeys { it in before } shouldBe before
        // Numbered within their UTC hour
        later.lines.map { it.id } shouldContainAll listOf("AAAAAA/e/${at(10, 0)}/59", "AAAAAA/e/${at(11, 0)}/0")
    }

    @Test
    fun `only aircraft with new data are built again`() {
        val others = ReplayOthers()
        val a = timeline(minutes(at(10, 0), 30))
        val b = timeline(minutes(at(12, 0), 30))
        val first = others.build(mapOf("AAAAAA" to a, "BBBBBB" to b), date)

        val again = others.build(mapOf("AAAAAA" to a, "BBBBBB" to b), date)
        again.part("AAAAAA") shouldBeSameInstanceAs first.part("AAAAAA")
        again.part("BBBBBB") shouldBeSameInstanceAs first.part("BBBBBB")

        val paged = others.build(mapOf("AAAAAA" to a, "BBBBBB" to timeline(minutes(at(12, 0), 40))), date)
        paged.part("AAAAAA") shouldBeSameInstanceAs first.part("AAAAAA")
        paged.part("BBBBBB") shouldNotBeSameInstanceAs first.part("BBBBBB")

        others.build(mapOf("AAAAAA" to a), date.plusDays(1)).part("AAAAAA") shouldNotBeSameInstanceAs first.part("AAAAAA")
    }

    @Test
    fun `reception gaps are lines flagged as gaps, of the aircraft they belong to`() {
        val drawing = ReplayOthers().build(
            mapOf(
                "AAAAAA" to timeline(flying(at(10, 0), 50.0) + flying(at(10, 32), 54.0)),
                "BBBBBB" to timeline(minutes(at(10, 0), 5)),
            ),
            date,
        )

        val a = drawing.part("AAAAAA")
        val gap = a.lines.single { it.gap }
        gap.hex shouldBe "AAAAAA"
        gap.bandFeet shouldBe null
        gap.latitudes.first() shouldBe 50.25
        gap.latitudes.last() shouldBe 54.0
        a.lines.count { !it.gap } shouldBe 4
        a.lines.filter { !it.gap }.map { it.bandFeet }.toSet() shouldBe setOf(35_000.0)
        drawing.part("BBBBBB").lines.none { it.gap } shouldBe true
    }

    @Test
    fun `the highlighted aircraft is drawn with its hex too, the layers leave it out`() {
        val drawing = ReplayOthers().build(
            mapOf("AAAAAA" to timeline(minutes(at(10, 0), 5)), "BBBBBB" to timeline(minutes(at(11, 0), 5))),
            date,
        )

        drawing.parts.flatMap { part -> part.lines.map { it.hex } }.toSet() shouldBe setOf("AAAAAA", "BBBBBB")
    }

    @Test
    fun `above the edge limit each stretch keeps every k-th point and its ends, and no sightings`() {
        // 22 edges and a sighting; with a limit of 10 every third point stays
        val points = minutes(at(10, 0), 23) + TrailPoint(51.0, 9.0, 20_000.0, at(11, 0))
        val tracks = mapOf("AAAAAA" to timeline(points))

        val drawing = ReplayOthers(edgeLimit = 10).build(tracks, date)

        drawing.reducedDetail shouldBe true
        val lines = drawing.part("AAAAAA").lines
        lines shouldHaveSize 8
        lines.flatMap { it.latitudes.toList() }.map { Math.round((it - 50.0) * 100).toInt() }.distinct() shouldBe
                listOf(0, 3, 6, 9, 12, 15, 18, 21, 22)
        lines.zipWithNext().all { (a, b) -> abs(a.latitudes.last() - b.latitudes.first()) < 1e-9 } shouldBe true
        drawing.part("AAAAAA").dots shouldBe emptyList()
        ReplayOthers.step(tracks.values, date, limit = 10) shouldBe 3
    }

    @Test
    fun `within the edge limit nothing is thinned`() {
        // 22 edges and a sighting, 23 features
        val points = minutes(at(10, 0), 23) + TrailPoint(51.0, 9.0, 20_000.0, at(11, 0))

        val drawing = ReplayOthers(edgeLimit = 23).build(mapOf("AAAAAA" to timeline(points)), date)

        drawing.reducedDetail shouldBe false
        drawing.part("AAAAAA").lines shouldHaveSize 22
        drawing.part("AAAAAA").dots.single().latitude shouldBe 51.0
    }

    @Test
    fun `a page adding a later hour reuses the lines of an earlier hour it left unchanged`() {
        val others = ReplayOthers()
        val earlier = minutes(at(8, 0), 31) + minutes(at(10, 0), 31, lat = 51.0)
        val first = others.build(mapOf("AAAAAA" to timeline(earlier)), date).part("AAAAAA")
        val hour8 = first.lines.filter { "/e/${at(8, 0)}/" in it.id }
        hour8.size shouldBe 30

        // The next page adds 12:00 to 12:30; 08:00 to 09:00 holds the same edges as before
        val paged = others.build(mapOf("AAAAAA" to timeline(earlier + minutes(at(12, 0), 31, lat = 52.0))), date).part("AAAAAA")

        val pagedById = paged.lines.associateBy { it.id }
        hour8.map { pagedById[it.id]?.latitudes?.toList() } shouldBe hour8.map { it.latitudes.toList() }
        hour8.count { pagedById[it.id] === it } shouldBe hour8.size
    }

    @Test
    fun `sightings and gaps count toward the limit along with the edges`() {
        // 90 edges, just under the limit of 100
        val a = timeline(minutes(at(10, 0), 91))
        // 40 single sightings ten minutes apart, each a dot, with gap paths between them
        val b = timeline((0 until 40).map { TrailPoint(40.0 + it, 2.0, 20_000.0, at(0, 0) + it * 10 * 60_000L) })
        val tracks = mapOf("AAAAAA" to a, "BBBBBB" to b)

        val drawing = ReplayOthers(edgeLimit = 100).build(tracks, date)
        val features = drawing.parts.sumOf { part -> part.lines.sumOf { it.latitudes.size - 1 } + part.dots.size }

        withClue("features drawn: $features") { drawing.reducedDetail shouldBe true }
    }
}
