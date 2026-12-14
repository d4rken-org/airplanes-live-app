package eu.darken.apl.map.core

import eu.darken.apl.map.core.ReplayTailProgress.Update
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class ReplayTailProgressTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 10, 14)
    private val day = ReplayDay.of(date, utc)
    private val second = 1_000L

    private fun at(hour: Int, minute: Int, second: Int = 0): Long =
        LocalDateTime.of(date, LocalTime.of(hour, minute, second)).atZone(utc).toInstant().toEpochMilli()

    // One point a minute from 09:00 to 11:59 UTC
    private val tracks = mapOf(
        "AAAAAA" to HistoryTimeline(
            AircraftHistoryTracks.Track(
                points = (0 until 180).map { TrailPoint(50.0 + it * 0.01, 8.0, 35_000.0, at(9, 0) + it * 60_000L) },
                maxGapMs = 300_000,
                from = day.start,
                until = day.end,
            ),
            utc,
        )
    )

    private fun timeline(points: List<TrailPoint>) = HistoryTimeline(
        AircraftHistoryTracks.Track(points = points, maxGapMs = 300_000, from = day.start, until = day.end),
        utc,
    )

    private fun drawing(tracks: Map<String, HistoryTimeline> = this.tracks, tails: ReplayTail = ReplayTail()) =
        tails.build(tracks, day, ReplayTail.window(at(10, 30), day))

    /** Each feature as (id, start, end) in ms from the day's start, a sighting as (id, at, at), ids by position. */
    private fun ReplayTail.Drawing.features(): List<Triple<String, Long, Long>> =
        drawn.flatMap { part -> part.lines.map { it.start to it.end } + part.dots.map { it.at to it.at } }
            .mapIndexed { index, (start, end) -> Triple("$prefix$index", start, end) }

    /** The id of the edge starting at [hour]:[minute]. */
    private fun ReplayTail.Drawing.edge(hour: Int, minute: Int): String =
        features().single { it.second == at(hour, minute) - day.start && it.third > it.second }.first

    /** The id of the sighting at [hour]:[minute]. */
    private fun ReplayTail.Drawing.dot(hour: Int, minute: Int): String =
        features().single { it.second == at(hour, minute) - day.start && it.third == it.second }.first

    private fun Update.ids(): Pair<Set<String>, Set<String>> {
        val mark = shouldBeInstanceOf<Update.Mark>()
        return mark.shown.toSet() to mark.hidden.toSet()
    }

    @Test
    fun `the first cursor settles, moving on marks the edges that ended and those the tail left behind`() {
        val drawing = drawing()
        val progress = ReplayTailProgress().apply { written(drawing) }

        progress.next(date, at(10, 30, 30), settle = false) shouldBe Update.Settle(1, at(10, 30, 30) - day.start)
        progress.next(date, at(10, 30, 30), settle = false) shouldBe Update.None

        progress.next(date, at(10, 31, 30), settle = false).ids() shouldBe
            (setOf(drawing.edge(10, 30)) to setOf(drawing.edge(10, 11)))
    }

    @Test
    fun `marks across an hour crossing name edges of both hours`() {
        val drawing = drawing()
        val progress = ReplayTailProgress().apply { written(drawing) }
        progress.next(date, at(10, 59, 30), settle = false).shouldBeInstanceOf<Update.Settle>()

        val update = progress.next(date, at(11, 1, 30), settle = false)

        update.ids() shouldBe (setOf(drawing.edge(10, 59), drawing.edge(11, 0)) to setOf(drawing.edge(10, 40), drawing.edge(10, 41)))
        (update as Update.Mark).epoch shouldBe 1
    }

    @Test
    fun `an edge that ends and falls behind the tail in one step is not marked`() {
        val drawing = drawing()
        val progress = ReplayTailProgress().apply { written(drawing) }
        progress.next(date, at(10, 30, 30), settle = false)

        // 21 minutes on: the edges from 10:30 and 10:31 ended, but start before 10:31:30, so they never show
        val (shown, hidden) = progress.next(date, at(10, 51, 30), settle = false).ids()

        listOf(drawing.edge(10, 30), drawing.edge(10, 31)).forEach {
            (it in shown) shouldBe false
            (it in hidden) shouldBe false
        }
        (drawing.edge(10, 32) in shown) shouldBe true
        (drawing.edge(10, 29) in hidden) shouldBe true
    }

    @Test
    fun `more changes in one step than the cap settle instead`() {
        val progress = ReplayTailProgress(maxMarks = 3).apply { written(drawing()) }
        progress.next(date, at(10, 30), settle = false) shouldBe Update.Settle(1, at(10, 30) - day.start)

        // One edge each way
        progress.next(date, at(10, 31), settle = false).shouldBeInstanceOf<Update.Mark>()
        // Five each way
        progress.next(date, at(10, 36), settle = false) shouldBe Update.Settle(2, at(10, 36) - day.start)
    }

    @Test
    fun `going back settles`() {
        val progress = ReplayTailProgress().apply { written(drawing()) }
        progress.next(date, at(10, 30), settle = false)
        progress.next(date, at(10, 31), settle = false).shouldBeInstanceOf<Update.Mark>()

        progress.next(date, at(10, 20), settle = false) shouldBe Update.Settle(2, at(10, 20) - day.start)
    }

    @Test
    fun `a new drawing settles in a new epoch`() {
        val tails = ReplayTail()
        val a = drawing(tails = tails)
        tails.written(a)
        val progress = ReplayTailProgress().apply { written(a) }
        progress.next(date, at(10, 30), settle = false)
        progress.next(date, at(10, 31), settle = false).shouldBeInstanceOf<Update.Mark>()

        // Another aircraft only: an edge a minute from 10:20 to 10:40, then a sighting far off at 10:50
        val b = drawing(
            tails = tails,
            tracks = mapOf(
                "BBBBBB" to timeline(
                    (0..20).map { TrailPoint(40.0 + it * 0.01, 8.0, 35_000.0, at(10, 20) + it * 60_000L) } +
                        TrailPoint(60.0, 20.0, 10_000.0, at(10, 50))
                )
            )
        )
        b.features().count { it.third > it.second } shouldBe 20
        progress.written(b)

        progress.next(date, at(10, 32), settle = false) shouldBe Update.Settle(2, at(10, 32) - day.start)
        val marks = listOf(
            progress.next(date, at(10, 33), settle = false),
            progress.next(date, at(10, 41), settle = false),
            progress.next(date, at(10, 50), settle = false),
            progress.next(date, at(11, 0), settle = false),
            progress.next(date, at(11, 10, 30), settle = false),
        )

        marks.map { it.ids() } shouldBe listOf(
            setOf(b.edge(10, 32)) to emptySet<String>(),
            (33..39).map { b.edge(10, it) }.toSet() to setOf(b.edge(10, 20)),
            setOf(b.dot(10, 50)) to (21..29).map { b.edge(10, it) }.toSet(),
            emptySet<String>() to (30..39).map { b.edge(10, it) }.toSet(),
            emptySet<String>() to setOf(b.dot(10, 50)),
        )
        marks.forEach { (it as Update.Mark).epoch shouldBe 2 }
        // Built after a was written, b shares no id with it, so no mark can reach a feature of a still on screen
        val aIds = a.timing.ids.toSet()
        b.timing.ids.filter { it in aIds } shouldBe emptyList()
        marks.flatMap { (it as Update.Mark).shown + it.hidden }.filter { it in aIds } shouldBe emptyList()
    }

    @Test
    fun `settling where it settled already does nothing, elsewhere it settles again`() {
        val progress = ReplayTailProgress().apply { written(drawing()) }
        progress.next(date, at(10, 30), settle = true) shouldBe Update.Settle(1, at(10, 30) - day.start)
        progress.next(date, at(10, 30), settle = true) shouldBe Update.None

        progress.next(date, at(10, 31), settle = false).shouldBeInstanceOf<Update.Mark>()
        progress.next(date, at(10, 31), settle = true) shouldBe Update.Settle(2, at(10, 31) - day.start)
    }

    @Test
    fun `another day than drawn, no cursor or no drawing show nothing, once`() {
        val progress = ReplayTailProgress().apply { written(drawing()) }
        progress.next(date, at(10, 30), settle = false).shouldBeInstanceOf<Update.Settle>()

        val next = date.plusDays(1)
        progress.next(next, at(10, 30) + 86_400_000L, settle = false) shouldBe Update.Clear
        progress.next(next, at(10, 31) + 86_400_000L, settle = false) shouldBe Update.None
        progress.next(date, at(10, 31), settle = false) shouldBe Update.Settle(2, at(10, 31) - day.start)

        progress.next(date, null, settle = true) shouldBe Update.Clear

        progress.written(null)
        progress.next(date, at(10, 31), settle = true) shouldBe Update.Clear
        progress.next(date, at(10, 32), settle = true) shouldBe Update.None
    }

    @Test
    fun `marks agree with the tail rule at every cursor`() {
        // Northbound at 450 kt: lost from 10:09 to 10:16, then a sighting far off at 10:45
        val flying = (0..30).filter { it !in 10..15 }.map { TrailPoint(50.0 + 0.125 * it, 8.0, 35_000.0, at(10, it)) }
        val drawing = drawing(mapOf("AAAAAA" to timeline(flying + TrailPoint(60.0, 20.0, 10_000.0, at(10, 45)))))
        val progress = ReplayTailProgress().apply { written(drawing) }
        val features = drawing.features()
        val gap = drawing.drawn.flatMap { it.lines }.single { it.gap }
        (gap.start to gap.end) shouldBe (at(10, 9) - day.start to at(10, 16) - day.start)
        drawing.drawn.flatMap { it.dots }.single().at shouldBe at(10, 45) - day.start
        features.map { it.first } shouldBe drawing.timing.ids.toList()
        val shown = HashSet<String>()
        var cursor = at(10, 0)
        while (cursor < at(11, 30)) {
            when (val update = progress.next(date, cursor, settle = false)) {
                is Update.Settle -> {
                    shown.clear()
                    features.filter { ReplayTail.shows(it.second, it.third, update.at) }.mapTo(shown) { it.first }
                }

                is Update.Mark -> {
                    shown.addAll(update.shown)
                    shown.removeAll(update.hidden.toSet())
                }

                else -> Unit
            }
            shown shouldBe features.filter { ReplayTail.shows(it.second, it.third, cursor - day.start) }.map { it.first }.toSet()
            cursor += 47 * second
        }
    }
}
