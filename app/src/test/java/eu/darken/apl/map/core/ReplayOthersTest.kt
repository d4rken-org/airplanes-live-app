package eu.darken.apl.map.core

import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.withClue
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

class ReplayOthersTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 10, 14)

    // Altitudes in the middle of four different bands
    private val bandA = 1_000.0
    private val bandB = 5_000.0
    private val bandC = 9_000.0
    private val bandD = 13_000.0

    private fun at(hour: Int, minute: Int): Long =
        LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(utc).toInstant().toEpochMilli()

    /** One point a minute from [start], [count] of them, 0.01 degrees of latitude apart. */
    private fun minutes(start: Long, count: Int, lat: Double = 50.0) =
        (0 until count).map { TrailPoint(lat + 0.01 * it, 8.0, 35_000.0, start + it * 60_000L) }

    /** Like [minutes], one edge per entry of [bands], each ending at that altitude. */
    private fun banded(start: Long, bands: List<Double?>, lat: Double = 50.0) =
        (listOf(bands.first()) + bands).mapIndexed { i, altitude -> TrailPoint(lat + 0.01 * i, 8.0, altitude, start + i * 60_000L) }

    /** Northbound at 450 kt, 0.125 degrees of latitude a minute, one point a minute from [start]. */
    private fun flying(start: Long, lat: Double, count: Int = 3) =
        (0 until count).map { TrailPoint(lat + 0.125 * it, 8.0, 35_000.0, start + it * 60_000L) }

    /** Two stretches of two edges each, joined by a reception gap. */
    private fun withGap() = flying(at(10, 0), 50.0) + flying(at(10, 32), 54.0)

    private fun timeline(points: List<TrailPoint>) = HistoryTimeline(
        AircraftHistoryTracks.Track(points, 300_000L, at(0, 0), at(0, 0) + 86_400_000L),
        utc,
    )

    private fun ReplayOthers.Drawing.part(hex: String) = parts.single { it.hex == hex }

    private fun ReplayOthers.Part.geometry() = lines.associate { it.id to (it.latitudes.toList() to it.longitudes.toList()) }

    /** Which points of [minutes] or [banded] from 50.0 a line runs through. */
    private fun ReplayOthers.Line.points(lat: Double = 50.0) = latitudes.map { Math.round((it - lat) * 100).toInt() }

    @Test
    fun `another aircraft in the session leaves the ids of the others as they were`() {
        val a = timeline(minutes(at(10, 0), 30))
        val alone = ReplayOthers().build(mapOf("AAAAAA" to a), date)

        val joined = ReplayOthers().build(mapOf("BBBBBB" to timeline(minutes(at(10, 5), 30)), "AAAAAA" to a), date)

        joined.part("AAAAAA").geometry() shouldBe alone.part("AAAAAA").geometry()
        joined.part("AAAAAA").dots.map { it.id } shouldBe alone.part("AAAAAA").dots.map { it.id }
    }

    @Test
    fun `a later hour keeps the ids of the lines before it`() {
        val earlier = ReplayOthers().build(mapOf("AAAAAA" to timeline(minutes(at(10, 0), 61))), date).part("AAAAAA")
        val later = ReplayOthers().build(mapOf("AAAAAA" to timeline(minutes(at(10, 0), 91))), date).part("AAAAAA")

        earlier.lines shouldHaveSize 1
        later.lines shouldHaveSize 2
        val before = earlier.geometry()
        later.geometry().filterKeys { it in before } shouldBe before
        // Numbered within their UTC hour
        later.lines.map { it.id } shouldBe listOf("AAAAAA/e/${at(10, 0)}/0", "AAAAAA/e/${at(11, 0)}/0")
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
    fun `connected edges of one band are one line through all their points`() {
        val line = ReplayOthers().build(mapOf("AAAAAA" to timeline(banded(at(10, 0), listOf(bandA, bandA, bandA)))), date)
            .part("AAAAAA").lines.single()

        line.points() shouldBe listOf(0, 1, 2, 3)
        line.bandFeet shouldBe bandA
        line.gap shouldBe false
    }

    @Test
    fun `a band change starts a new line where the last one ended`() {
        val lines = ReplayOthers().build(mapOf("AAAAAA" to timeline(banded(at(10, 0), listOf(bandA, bandA, bandB, bandB)))), date)
            .part("AAAAAA").lines

        lines.map { it.points() } shouldBe listOf(listOf(0, 1, 2), listOf(2, 3, 4))
        lines.map { it.bandFeet } shouldBe listOf(bandA, bandB)
    }

    @Test
    fun `a break between positions starts a new line`() {
        val points = minutes(at(10, 0), 5) + minutes(at(10, 20), 5, lat = 51.0)

        val lines = ReplayOthers().build(mapOf("AAAAAA" to timeline(points)), date).part("AAAAAA").lines

        lines.map { it.points() } shouldBe listOf(listOf(0, 1, 2, 3, 4), listOf(100, 101, 102, 103, 104))
    }

    @Test
    fun `reception gaps are lines of their own, flagged as gaps, of the aircraft they belong to`() {
        val drawing = ReplayOthers().build(
            mapOf(
                "AAAAAA" to timeline(withGap()),
                "BBBBBB" to timeline(minutes(at(10, 0), 5)),
            ),
            date,
        )

        val a = drawing.part("AAAAAA")
        val gap = a.lines.single { it.gap }
        gap.hex shouldBe "AAAAAA"
        gap.bandFeet shouldBe null
        val runs = a.lines.filter { !it.gap }
        runs.map { it.latitudes.toList() } shouldBe listOf(listOf(50.0, 50.125, 50.25), listOf(54.0, 54.125, 54.25))
        runs.map { it.bandFeet }.toSet() shouldBe setOf(35_000.0)
        // Between the two runs
        gap.latitudes.first() shouldBe runs[0].latitudes.last()
        gap.latitudes.last() shouldBe runs[1].latitudes.first()
        drawing.part("BBBBBB").lines.none { it.gap } shouldBe true
    }

    @Test
    fun `edges are joined within the UTC hour they start in, the last one reaching into the next`() {
        val points = minutes(at(10, 59) + 30_000L, 3)

        val lines = ReplayOthers().build(mapOf("AAAAAA" to timeline(points)), date).part("AAAAAA").lines

        lines.map { it.id } shouldBe listOf("AAAAAA/e/${at(10, 0)}/0", "AAAAAA/e/${at(11, 0)}/0")
        lines.map { it.points() } shouldBe listOf(listOf(0, 1), listOf(1, 2))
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
        drawing.policy.oneColour shouldBe false
        drawing.part("AAAAAA").lines.single().points() shouldBe listOf(0, 3, 6, 9, 12, 15, 18, 21, 22)
        drawing.part("AAAAAA").dots shouldBe emptyList()
        ReplayOthers.step(tracks.values, date, limit = 10) shouldBe 3
        ReplayOthers.policy(tracks.values, date, edgeLimit = 10) shouldBe ReplayOthers.Policy(step = 3, oneColour = false)
    }

    @Test
    fun `thinned pieces start a new line where their band changes`() {
        // 8 edges, every second point stays; a piece takes the band of its last edge
        val points = banded(at(10, 0), listOf(bandA, bandA, bandA, bandA, bandB, bandB, bandB, bandB))

        val lines = ReplayOthers(edgeLimit = 4).build(mapOf("AAAAAA" to timeline(points)), date).part("AAAAAA").lines

        lines.map { it.points() } shouldBe listOf(listOf(0, 2, 4), listOf(4, 6, 8))
        lines.map { it.bandFeet } shouldBe listOf(bandA, bandB)
    }

    @Test
    fun `a thinned piece reaching into the next hour stays with the hour it starts in`() {
        // 20 edges from 10:51, every second point stays: the piece from 10:59 ends at 11:01
        val drawing = ReplayOthers(edgeLimit = 10).build(mapOf("AAAAAA" to timeline(minutes(at(10, 51), 21))), date)

        val lines = drawing.part("AAAAAA").lines
        drawing.reducedDetail shouldBe true
        lines.map { it.id } shouldBe listOf("AAAAAA/e/${at(10, 0)}/0", "AAAAAA/e/${at(11, 0)}/0")
        lines.map { it.points() } shouldBe listOf(listOf(0, 2, 4, 6, 8, 10), listOf(10, 12, 14, 16, 18, 20))
    }

    @Test
    fun `within the edge limit nothing is thinned`() {
        // 22 edges and a sighting, 23 features
        val points = minutes(at(10, 0), 23) + TrailPoint(51.0, 9.0, 20_000.0, at(11, 0))

        val drawing = ReplayOthers(edgeLimit = 23).build(mapOf("AAAAAA" to timeline(points)), date)

        drawing.reducedDetail shouldBe false
        drawing.part("AAAAAA").lines.single().points() shouldBe (0..22).toList()
        drawing.part("AAAAAA").dots.single().latitude shouldBe 51.0
    }

    @Test
    fun `a page adding a later hour reuses the lines of an earlier hour it left unchanged`() {
        val others = ReplayOthers()
        val earlier = minutes(at(8, 0), 31) + minutes(at(10, 0), 31, lat = 51.0)
        val first = others.build(mapOf("AAAAAA" to timeline(earlier)), date).part("AAAAAA")
        val hour8 = first.lines.filter { "/e/${at(8, 0)}/" in it.id }
        hour8.size shouldBe 1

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

    // Above the line limit

    private fun oneColour(bands: List<Double?>, lineLimit: Int): ReplayOthers.Drawing {
        val drawing = ReplayOthers(lineLimit = lineLimit).build(mapOf("AAAAAA" to timeline(banded(at(10, 0), bands))), date)
        drawing.policy shouldBe ReplayOthers.Policy(step = 1, oneColour = true)
        return drawing
    }

    @Test
    fun `above the line limit a run is one line in the band most of its edges carry, a tie going to the first`() {
        val line = oneColour(listOf(bandA, bandB, bandB, bandA), lineLimit = 2).part("AAAAAA").lines.single()

        line.points() shouldBe listOf(0, 1, 2, 3, 4)
        line.bandFeet shouldBe bandA
    }

    @Test
    fun `above the line limit an unknown altitude counts as a band of its own`() {
        oneColour(listOf(null, bandA, null), lineLimit = 2).part("AAAAAA").lines.single().bandFeet shouldBe null
    }

    @Test
    fun `above the line limit each run between breaks gets its own band`() {
        val points = banded(at(10, 0), listOf(bandA, bandB, bandB)) + banded(at(10, 20), listOf(bandA, bandA, bandB), lat = 51.0)

        val drawing = ReplayOthers(lineLimit = 3).build(mapOf("AAAAAA" to timeline(points)), date)

        drawing.policy.oneColour shouldBe true
        drawing.part("AAAAAA").lines.map { it.bandFeet } shouldBe listOf(bandB, bandA)
    }

    @Test
    fun `exactly the line limit keeps every band`() {
        val drawing = ReplayOthers(lineLimit = 3).build(mapOf("AAAAAA" to timeline(banded(at(10, 0), listOf(bandA, bandB, bandA)))), date)

        drawing.policy.oneColour shouldBe false
        drawing.part("AAAAAA").lines.map { it.bandFeet } shouldBe listOf(bandA, bandB, bandA)
    }

    @Test
    fun `a gap line counts toward the line limit`() {
        val tracks = mapOf("AAAAAA" to timeline(withGap()))

        ReplayOthers.lineCount(tracks.values, date) shouldBe 3
        ReplayOthers(lineLimit = 3).build(tracks, date).policy.oneColour shouldBe false
        ReplayOthers(lineLimit = 2).build(tracks, date).policy.oneColour shouldBe true
    }

    @Test
    fun `lines counted at full detail keep one colour even where thinning leaves fewer`() {
        // 12 lines at full detail; every second point stays, the pieces carry A, A, A, A, B, B: two lines
        val bands = listOf(bandC, bandA, bandD, bandA, bandC, bandA, bandD, bandA, bandC, bandB, bandD, bandB)
        val tracks = mapOf("AAAAAA" to timeline(banded(at(10, 0), bands)))

        val drawing = ReplayOthers(edgeLimit = 6, lineLimit = 5).build(tracks, date)

        drawing.policy shouldBe ReplayOthers.Policy(step = 2, oneColour = true)
        val line = drawing.part("AAAAAA").lines.single()
        line.points() shouldBe listOf(0, 2, 4, 6, 8, 10, 12)
        line.bandFeet shouldBe bandA
    }

    @Test
    fun `above both limits the thinned pieces are coloured by their most common band, without sightings`() {
        // Of the edges C and A are as common, C first; of the pieces (A, A, B) it is A
        val points = banded(at(10, 0), listOf(bandC, bandA, bandD, bandA, bandC, bandB)) + TrailPoint(51.0, 9.0, 20_000.0, at(12, 0))

        val drawing = ReplayOthers(edgeLimit = 4, lineLimit = 5).build(mapOf("AAAAAA" to timeline(points)), date)

        drawing.reducedDetail shouldBe true
        drawing.policy.oneColour shouldBe true
        val line = drawing.part("AAAAAA").lines.single()
        line.points() shouldBe listOf(0, 2, 4, 6)
        line.bandFeet shouldBe bandA
        drawing.part("AAAAAA").dots shouldBe emptyList()
    }

    @Test
    fun `an aircraft left as it was is coloured again when the day crosses the line limit`() {
        val others = ReplayOthers(lineLimit = 3)
        val a = timeline(banded(at(10, 0), listOf(bandA, bandB, bandA)))

        val alone = others.build(mapOf("AAAAAA" to a), date)
        alone.policy.oneColour shouldBe false
        alone.part("AAAAAA").lines.map { it.bandFeet } shouldBe listOf(bandA, bandB, bandA)

        val crowded = others.build(mapOf("AAAAAA" to a, "BBBBBB" to timeline(minutes(at(12, 0), 5))), date)
        crowded.policy.oneColour shouldBe true
        crowded.part("AAAAAA").lines.map { it.bandFeet } shouldBe listOf(bandA)

        val again = others.build(mapOf("AAAAAA" to a), date)
        again.policy.oneColour shouldBe false
        again.part("AAAAAA").lines.map { it.bandFeet } shouldBe listOf(bandA, bandB, bandA)

        val unchanged = others.build(mapOf("AAAAAA" to a), date)
        unchanged.part("AAAAAA") shouldBeSameInstanceAs again.part("AAAAAA")
        unchanged.part("AAAAAA").hours.single() shouldBeSameInstanceAs again.part("AAAAAA").hours.single()
    }

    @Test
    fun `the line count is what a full detail drawing builds`() {
        val tracks = mapOf(
            // Two runs and a gap
            "AAAAAA" to timeline(withGap()),
            // Three runs by band, a break, then two runs either side of 11:00
            "BBBBBB" to timeline(
                banded(at(10, 40), listOf(bandA, bandA, bandB, bandB, bandA)) +
                    banded(at(10, 58), listOf(bandA, bandA, bandA, bandA), lat = 51.0)
            ),
            // Unknown altitudes, one edge starting each side of 11:00
            "CCCCCC" to timeline(banded(at(10, 59) + 30_000L, listOf(null, null))),
        )

        val drawn = ReplayOthers().build(tracks, date).parts.sumOf { it.lines.size }

        drawn shouldBe 10
        ReplayOthers.lineCount(tracks.values, date) shouldBe drawn
    }

    @Test
    fun `the line count stops once it is above the limit`() {
        val tracks = mapOf("AAAAAA" to timeline(banded(at(10, 0), List(20) { if (it % 2 == 0) bandA else bandB })))

        ReplayOthers.lineCount(tracks.values, date) shouldBe 20
        ReplayOthers.lineCount(tracks.values, date, limit = 5) shouldBe 6
    }
}
