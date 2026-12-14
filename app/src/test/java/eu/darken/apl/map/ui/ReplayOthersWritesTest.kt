package eu.darken.apl.map.ui

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplayTail
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.LocalDate
import java.time.ZoneId
import java.util.IdentityHashMap

@OptIn(ExperimentalCoroutinesApi::class)
class ReplayOthersWritesTest : BaseTest() {

    private val day = LocalDate.of(2026, 10, 14)
    private val nextDay = day.plusDays(1)
    private val names = IdentityHashMap<Map<AircraftHex, HistoryTimeline>, String>()

    /**
     * New tracks, told apart from others by identity like a frame's; [name] is what [Write] shows of them. Each holds an
     * aircraft of its own, since [Writes.input] drops a value equal to the one it holds.
     */
    private fun tracks(name: String): Map<AircraftHex, HistoryTimeline> =
        hashMapOf<AircraftHex, HistoryTimeline>(name to mockk()).also { names[it] = name }

    private fun shows(
        tracks: Map<AircraftHex, HistoryTimeline>,
        playing: Boolean,
        date: LocalDate = day,
        highlight: AircraftHex? = null,
        session: Long = 1,
    ) = ReplayOthersLayer.Input(tracks, date, highlight, playing, session = session)

    private val replayDay = ReplayDay.of(day, ZoneId.of("UTC"))

    /** A cursor in [hour] UTC on [day]. */
    private fun cursor(hour: Int) = replayDay.start + hour * 3_600_000L + 1_800_000L

    /** The tail's window around [hour] UTC on [day]. */
    private fun window(hour: Int) = ReplayTail.window(cursor(hour), replayDay)

    private fun showsTail(
        tracks: Map<AircraftHex, HistoryTimeline>,
        playing: Boolean,
        hour: Int,
        session: Long = 1,
        buffering: Boolean = false,
    ) = ReplayOthersLayer.Input(
        tracks = tracks,
        date = day,
        highlight = null,
        playing = playing,
        session = session,
        tail = ReplayOthersLayer.Tail(replayDay, window(hour)),
        buffering = buffering,
        cursorHour = ReplayLoad.hourOf(cursor(hour)),
    )

    /** [window] null for Whole day. */
    private data class Write(val at: Long, val tracks: String?, val date: LocalDate?, val window: ReplayTail.Window? = null)

    /** Runs [ReplayOthersWrites] on virtual time, recording each write. */
    private inner class Writes(private val scope: TestScope) {
        val input = MutableStateFlow<ReplayOthersLayer.Input?>(null)
        val written = mutableListOf<Write>()
        /** What each build was given, as [Write] shows it. */
        val builds = mutableListOf<String?>()
        /** The tail's window of each build, null for Whole day. */
        val builtWindows = mutableListOf<ReplayTail.Window?>()
        /** Runs inside each build, which returns its input. */
        var building: suspend (ReplayOthersLayer.Input?) -> Unit = {}
        /** Tracks whose drawing is the same as the one written. */
        val unchanged = mutableSetOf<String>()
        private val writes = ReplayOthersWrites(now = { scope.testScheduler.currentTime })
        private val stamps = ReplayOthersStamps(now = { scope.testScheduler.currentTime })

        fun start(): Job = scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
            writes.run(
                input = input,
                build = { next ->
                    builds += names[next?.tracks]
                    builtWindows += next?.tail?.window
                    building(next)
                    next
                },
                write = { built ->
                    written += Write(scope.testScheduler.currentTime, names[built?.tracks], built?.date, built?.tail?.window)
                },
                unchanged = { built -> names[built?.tracks] in unchanged },
            )
        }

        fun advanceTo(time: Long) {
            scope.advanceTimeBy(time - scope.testScheduler.currentTime)
            scope.runCurrent()
        }

        /** Publishes [shown] at [time], stamped like [ReplayOthersLayer.show] does. */
        fun show(time: Long, shown: ReplayOthersLayer.Input?) {
            advanceTo(time)
            input.value = stamps.stamp(shown)
            scope.runCurrent()
        }
    }

    @Test
    fun `the first input is written at once`() = runTest {
        val writes = Writes(this).apply { start() }

        writes.show(500, shows(tracks("a"), playing = true))

        writes.written shouldBe listOf(Write(500, "a", day))
    }

    @Test
    fun `updates while playing are written together 8 s after the write before`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, shows(tracks("a"), playing = true))

        writes.show(1_000, shows(tracks("b"), playing = true))
        writes.show(3_000, shows(tracks("c"), playing = true))
        writes.advanceTo(7_999)
        writes.written shouldBe listOf(Write(0, "a", day))

        writes.advanceTo(8_000)
        writes.written shouldBe listOf(Write(0, "a", day), Write(8_000, "c", day))
        writes.advanceTo(30_000)
        writes.written shouldBe listOf(Write(0, "a", day), Write(8_000, "c", day))
    }

    @Test
    fun `playing while an update waits moves its write to 8 s after the write before`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, shows(tracks("a"), playing = false))
        val b = tracks("b")

        writes.show(100, shows(b, playing = false))
        writes.show(200, shows(b, playing = true))
        writes.advanceTo(1_000)
        writes.written shouldBe listOf(Write(0, "a", day))

        writes.advanceTo(8_000)
        writes.written shouldBe listOf(Write(0, "a", day), Write(8_000, "b", day))
    }

    @Test
    fun `a pause after a write while playing writes a waiting update at once`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, shows(tracks("a"), playing = true))
        val b = tracks("b")

        writes.show(100, shows(b, playing = true))
        writes.show(200, shows(b, playing = false))

        writes.written shouldBe listOf(Write(0, "a", day), Write(200, "b", day))
    }

    @Test
    fun `a new highlight leaves a waiting update's write where it was`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, shows(tracks("a"), playing = true))
        val b = tracks("b")

        writes.show(100, shows(b, playing = true))
        writes.show(2_000, shows(b, playing = true, highlight = "AAAAAA"))
        writes.show(5_000, shows(b, playing = true, highlight = "BBBBBB"))
        writes.show(7_000, shows(b, playing = true, highlight = null))
        writes.advanceTo(7_999)
        writes.written shouldBe listOf(Write(0, "a", day))

        writes.advanceTo(8_000)
        writes.written shouldBe listOf(Write(0, "a", day), Write(8_000, "b", day))
        writes.advanceTo(30_000)
        writes.written shouldBe listOf(Write(0, "a", day), Write(8_000, "b", day))
    }

    @Test
    fun `a pause with nothing new writes nothing`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, shows(a, playing = true))

        writes.show(100, shows(a, playing = false))
        writes.advanceTo(30_000)

        writes.written shouldBe listOf(Write(0, "a", day))
    }

    @Test
    fun `a replay closing while an update waits is written at once and the update never`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, shows(tracks("a"), playing = true))

        writes.show(100, shows(tracks("b"), playing = true))
        writes.show(300, null)
        writes.written shouldBe listOf(Write(0, "a", day), Write(300, null, null))

        writes.advanceTo(30_000)
        writes.written shouldBe listOf(Write(0, "a", day), Write(300, null, null))
    }

    @Test
    fun `another day while playing is written at once`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, shows(tracks("a"), playing = true))
        val b = tracks("b")

        writes.show(100, shows(b, playing = true))
        writes.show(300, shows(b, playing = true, date = nextDay))

        writes.written shouldBe listOf(Write(0, "a", day), Write(300, "b", nextDay))
    }

    @Test
    fun `another day while paused is written at once`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, shows(tracks("a"), playing = false))
        val b = tracks("b")

        writes.show(100, shows(b, playing = false))
        writes.show(300, shows(b, playing = false, date = nextDay))

        writes.written shouldBe listOf(Write(0, "a", day), Write(300, "b", nextDay))
    }

    @Test
    fun `updates while paused are written at most every second`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, shows(tracks("a"), playing = false))

        writes.show(100, shows(tracks("b"), playing = false))
        writes.advanceTo(999)
        writes.written shouldBe listOf(Write(0, "a", day))
        writes.advanceTo(1_000)
        writes.written shouldBe listOf(Write(0, "a", day), Write(1_000, "b", day))

        writes.show(1_100, shows(tracks("c"), playing = false))
        writes.advanceTo(1_999)
        writes.written shouldBe listOf(Write(0, "a", day), Write(1_000, "b", day))
        writes.advanceTo(2_000)
        writes.written shouldBe listOf(Write(0, "a", day), Write(1_000, "b", day), Write(2_000, "c", day))
    }

    @Test
    fun `a build that another day overtakes is not written, the other day is`() = runTest {
        val writes = Writes(this)
        val gate = CompletableDeferred<Unit>()
        writes.building = { if (names[it?.tracks] == "b") gate.await() }
        writes.start()
        writes.show(0, shows(tracks("a"), playing = true))

        writes.show(100, shows(tracks("b"), playing = true))
        writes.advanceTo(8_000)
        writes.show(8_100, shows(tracks("c"), playing = true, date = nextDay))
        writes.advanceTo(8_200)
        gate.complete(Unit)
        runCurrent()

        writes.written shouldBe listOf(Write(0, "a", day), Write(8_200, "c", nextDay))
    }

    @Test
    fun `a play while an update is building waits for the playing interval`() = runTest {
        val writes = Writes(this)
        val gate = CompletableDeferred<Unit>()
        writes.building = { if (names[it?.tracks] == "b") gate.await() }
        writes.start()
        writes.show(0, shows(tracks("a"), playing = false))
        val b = tracks("b")

        writes.show(100, shows(b, playing = false))
        writes.advanceTo(1_000)
        writes.show(1_200, shows(b, playing = true))
        writes.advanceTo(1_300)
        gate.complete(Unit)
        runCurrent()
        writes.advanceTo(7_999)
        writes.written shouldBe listOf(Write(0, "a", day))

        writes.advanceTo(8_000)
        writes.written shouldBe listOf(Write(0, "a", day), Write(8_000, "b", day))
        writes.advanceTo(30_000)
        writes.written shouldBe listOf(Write(0, "a", day), Write(8_000, "b", day))
    }

    @Test
    fun `a replay closing during its first build clears what was built`() = runTest {
        val writes = Writes(this)
        val gate = CompletableDeferred<Unit>()
        writes.building = { if (names[it?.tracks] == "a") gate.await() }
        writes.start()
        writes.show(0, shows(tracks("a"), playing = true))

        writes.show(100, null)
        writes.advanceTo(200)
        gate.complete(Unit)
        runCurrent()
        writes.advanceTo(30_000)

        writes.builds shouldBe listOf("a", null)
        writes.written shouldBe listOf(Write(200, null, null))
    }

    @Test
    fun `a replay opening while the closed one is cleared is written right after the clearing`() = runTest {
        val writes = Writes(this)
        val gateN = CompletableDeferred<Unit>()
        writes.building = { if (it == null) gateN.await() }
        writes.start()
        writes.show(0, shows(tracks("a"), playing = false))

        writes.show(500, null)
        writes.show(600, shows(tracks("c"), playing = false))
        writes.advanceTo(700)
        gateN.complete(Unit)
        runCurrent()
        writes.advanceTo(30_000)

        writes.written shouldBe listOf(Write(0, "a", day), Write(700, null, null), Write(700, "c", day))
    }

    @Test
    fun `starting again over what was written writes nothing`() = runTest {
        val writes = Writes(this)
        val first = writes.start()
        writes.show(0, shows(tracks("a"), playing = true))
        first.cancel()

        writes.start()
        writes.advanceTo(30_000)

        writes.written shouldBe listOf(Write(0, "a", day))
    }

    // The tail

    @Test
    fun `another window of the tail while playing is written 2 s after the write before`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = true, hour = 10))

        writes.show(100, showsTail(a, playing = true, hour = 11))
        writes.advanceTo(1_999)
        writes.written shouldBe listOf(Write(0, "a", day, window(10)))

        writes.advanceTo(2_000)
        writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(2_000, "a", day, window(11)))
    }

    @Test
    fun `another window of the tail while paused is written once it has rested 300 ms`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = false, hour = 10))

        writes.show(100, showsTail(a, playing = false, hour = 11))
        writes.advanceTo(399)
        writes.written shouldBe listOf(Write(0, "a", day, window(10)))

        writes.advanceTo(400)
        writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(400, "a", day, window(11)))
    }

    @Test
    fun `dragging over several hours, the windows passed meanwhile are never built, the last one once it rests`() = runTest {
        val writes = Writes(this)
        val gate = CompletableDeferred<Unit>()
        writes.building = { if (it?.tail?.window == window(11)) gate.await() }
        writes.start()
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = false, hour = 10))

        writes.show(100, showsTail(a, playing = false, hour = 11))
        // Rested, its build starts and takes until 600
        writes.advanceTo(400)
        writes.show(450, showsTail(a, playing = false, hour = 12))
        writes.show(500, showsTail(a, playing = false, hour = 13))
        writes.advanceTo(600)
        gate.complete(Unit)
        runCurrent()
        writes.advanceTo(30_000)

        writes.builtWindows shouldBe listOf(window(10), window(11), window(13))
        // The last window rests from when it was shown, not from the end of the build before
        writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(800, "a", day, window(13)))
    }

    @Test
    fun `new tracks of the tail are written at most every 2 s while playing`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, showsTail(tracks("a"), playing = true, hour = 10))

        writes.show(100, showsTail(tracks("b"), playing = true, hour = 10))
        writes.advanceTo(1_999)
        writes.written shouldBe listOf(Write(0, "a", day, window(10)))

        writes.advanceTo(2_000)
        writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(2_000, "b", day, window(10)))
    }

    @Test
    fun `new tracks of the tail are written at most every second while paused`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, showsTail(tracks("a"), playing = false, hour = 10))

        writes.show(100, showsTail(tracks("b"), playing = false, hour = 10))
        writes.advanceTo(999)
        writes.written shouldBe listOf(Write(0, "a", day, window(10)))

        writes.advanceTo(1_000)
        writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(1_000, "b", day, window(10)))
    }

    @Test
    fun `new tracks that leave the tail's window as it was write nothing`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, showsTail(tracks("a"), playing = true, hour = 10))
        writes.unchanged += "b"

        writes.show(100, showsTail(tracks("b"), playing = true, hour = 10))
        writes.advanceTo(30_000)
        writes.builds shouldBe listOf("a", "b")
        writes.written shouldBe listOf(Write(0, "a", day, window(10)))

        writes.show(31_000, showsTail(tracks("c"), playing = true, hour = 10))
        writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(31_000, "c", day, window(10)))
    }

    @Test
    fun `switching between the tail and Whole day is written at once both ways`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, shows(a, playing = true))

        writes.show(100, showsTail(a, playing = true, hour = 10))
        writes.show(200, shows(a, playing = true))

        writes.written shouldBe listOf(Write(0, "a", day), Write(100, "a", day, window(10)), Write(200, "a", day))
    }

    @Test
    fun `another session's tail is written at once`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = true, hour = 10, session = 1))

        writes.show(100, showsTail(a, playing = true, hour = 10, session = 2))

        writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(100, "a", day, window(10)))
    }

    @Test
    fun `a tail build that a switch back to what was written overtakes is not written`() = runTest {
        val writes = Writes(this)
        val gate = CompletableDeferred<Unit>()
        writes.building = { if (it?.tail != null) gate.await() }
        writes.start()
        val a = tracks("a")
        writes.show(0, shows(a, playing = false))

        writes.show(100, showsTail(a, playing = false, hour = 10))
        writes.show(150, shows(a, playing = false))
        writes.advanceTo(200)
        gate.complete(Unit)
        runCurrent()
        writes.advanceTo(30_000)

        writes.builtWindows shouldBe listOf(null, window(10))
        writes.written shouldBe listOf(Write(0, "a", day))
    }

    @Test
    fun `while playing the tail is written at most every 2 s, new windows included`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, showsTail(tracks("a"), playing = true, hour = 10))

        // New tracks every 500 ms, the window moving on an hour every 2 s, like playback at 1,800 times
        (1..12).forEach { i ->
            val time = i * 500L
            writes.show(time, showsTail(tracks("t$i"), playing = true, hour = 10 + (time / 2_000).toInt()))
        }
        writes.advanceTo(6_000)

        withClue("written at ${writes.written.map { it.at }}") {
            writes.written.map { it.at } shouldBe listOf(0L, 2_000L, 4_000L, 6_000L)
        }
    }

    @Test
    fun `while paused a moving window is written once it rests 300 ms or a second after the write before`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = false, hour = 10))

        // Dragged over an hour every 100 ms for a second
        (1..10).forEach { i ->
            writes.show(i * 100L, showsTail(a, playing = false, hour = 10 + i))
        }
        withClue("written at ${writes.written.map { it.at }}") {
            writes.written.drop(1).count { it.at <= 1_000 } shouldBeLessThanOrEqual 1
        }

        writes.advanceTo(1_300)
        writes.written.last().window shouldBe window(20)
        writes.written.last().at shouldBeLessThanOrEqual 1_300L
    }

    @Test
    fun `an aircraft first seen outside the window does not cause a tail write`() = runTest {
        // Ten minutes from each start, a point a minute
        fun timeline(vararg starts: Long) = HistoryTimeline(
            AircraftHistoryTracks.Track(
                points = starts.flatMap { start -> (0 until 10).map { TrailPoint(50.0 + 0.01 * it, 8.0, 35_000.0, start + it * 60_000L) } },
                maxGapMs = 300_000,
                from = replayDay.start,
                until = replayDay.end,
            ),
            ZoneId.of("UTC"),
        )
        fun at(hour: Int, minute: Int = 0) = replayDay.start + hour * 3_600_000L + minute * 60_000L
        val tails = ReplayTail()
        val input = MutableStateFlow<ReplayOthersLayer.Input?>(null)
        val written = mutableListOf<ReplayTail.Drawing>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            ReplayOthersWrites(now = { testScheduler.currentTime }).run(
                input = input,
                build = { next ->
                    val tail = next?.tail
                    if (next == null || tail == null) null else tails.build(next.tracks, tail.day, tail.window)
                },
                write = { drawing -> drawing?.let { written += it } },
                unchanged = { drawing -> drawing != null && written.lastOrNull()?.let { drawing.sameAs(it) } == true },
            )
        }
        fun show(tracks: Map<AircraftHex, HistoryTimeline>) {
            input.value = showsTail(tracks, playing = true, hour = 10)
            runCurrent()
        }
        val a = timeline(at(10))

        show(mapOf("AAAAAA" to a))
        written shouldHaveSize 1

        show(mapOf("AAAAAA" to a, "BBBBBB" to timeline(at(15))))
        advanceTimeBy(10_000)
        runCurrent()
        written shouldHaveSize 1

        show(mapOf("AAAAAA" to a, "BBBBBB" to timeline(at(10, 30), at(15))))
        advanceTimeBy(10_000)
        runCurrent()
        written shouldHaveSize 2
        written.last().drawn.map { it.hex }.toSet() shouldBe setOf("AAAAAA", "BBBBBB")
    }

    @Test
    fun `a window that changes during a build rests from its change, not from the build's end`() = runTest {
        val writes = Writes(this)
        val gate = CompletableDeferred<Unit>()
        writes.building = { if (it?.tail?.window == window(11)) gate.await() }
        writes.start()
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = false, hour = 10))

        writes.show(100, showsTail(a, playing = false, hour = 11))
        // Rested, its build starts and takes until 600
        writes.advanceTo(400)
        writes.show(450, showsTail(a, playing = false, hour = 12))
        writes.show(500, showsTail(a, playing = false, hour = 13))
        writes.advanceTo(600)
        gate.complete(Unit)
        runCurrent()
        writes.advanceTo(30_000)

        withClue("written at ${writes.written.map { it.at }}") {
            writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(800, "a", day, window(13)))
        }
    }

    @Test
    fun `a window dragged away and back rests a fresh 300 ms from its return`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = false, hour = 10))

        writes.show(100, showsTail(a, playing = false, hour = 11))
        writes.show(200, showsTail(a, playing = false, hour = 10))
        writes.show(300, showsTail(a, playing = false, hour = 11))
        writes.advanceTo(30_000)

        withClue("written at ${writes.written.map { it.at }}") {
            writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(600, "a", day, window(11)))
        }
    }

    @Test
    fun `a pause writes a window that came while playing at once`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = false, hour = 10))

        // The cursor's hour 11 is still in the written window(10), so playing waits for the 2 s interval
        writes.show(100, showsTail(a, playing = true, hour = 11))
        writes.show(200, showsTail(a, playing = false, hour = 11))
        writes.advanceTo(30_000)

        withClue("written at ${writes.written.map { it.at }}") {
            writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(200, "a", day, window(11)))
        }
    }

    @Test
    fun `new tracks that leave the window as it was keep the playing interval from the write before`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, showsTail(tracks("a"), playing = true, hour = 10))
        writes.unchanged += "b"
        val b = tracks("b")

        writes.show(2_000, showsTail(b, playing = true, hour = 10))
        writes.builds shouldBe listOf("a", "b")
        // Drawn in another window, b's tracks are no longer the same as what was written
        writes.unchanged -= "b"
        writes.show(2_100, showsTail(b, playing = true, hour = 11))
        writes.advanceTo(30_000)

        withClue("built ${writes.builds}, written at ${writes.written.map { it.at }}") {
            writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(2_100, "b", day, window(11)))
        }
    }

    @Test
    fun `while playing a cursor outside the written window is written at once`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = true, hour = 10))

        // The clock jumped empty hours: hour 14 is outside window(10), which holds hours 9 to 11
        writes.show(300, showsTail(a, playing = true, hour = 14))
        writes.advanceTo(30_000)

        withClue("written at ${writes.written.map { it.at }}") {
            writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(300, "a", day, window(14)))
        }
    }

    @Test
    fun `a pause with nothing new to write grants no write at once later`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = false, hour = 10))

        // Play and pause again over what was written: nothing to build, so no pause is waiting
        writes.show(100, showsTail(a, playing = true, hour = 10))
        writes.show(200, showsTail(a, playing = false, hour = 10))
        writes.show(300, showsTail(a, playing = true, hour = 10))
        writes.show(400, showsTail(tracks("b"), playing = true, hour = 10))
        writes.advanceTo(30_000)

        withClue("written at ${writes.written.map { it.at }}") {
            writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(2_000, "b", day, window(10)))
        }
    }

    @Test
    fun `a window dragged after a pause with nothing new to write rests 300 ms`() = runTest {
        val writes = Writes(this).apply { start() }
        val a = tracks("a")
        writes.show(0, showsTail(a, playing = false, hour = 10))

        // Play and pause again over what was written, then drag
        writes.show(100, showsTail(a, playing = true, hour = 10))
        writes.show(200, showsTail(a, playing = false, hour = 10))
        writes.show(300, showsTail(a, playing = false, hour = 11))
        writes.advanceTo(30_000)

        withClue("written at ${writes.written.map { it.at }}") {
            writes.written shouldBe listOf(Write(0, "a", day, window(10)), Write(600, "a", day, window(11)))
        }
    }

    @Test
    fun `while playing an empty window written on a skip does not hold back the tracks that follow`() = runTest {
        // Ten minutes from start, a point a minute
        fun timeline(start: Long) = HistoryTimeline(
            AircraftHistoryTracks.Track(
                points = (0 until 10).map { TrailPoint(50.0 + 0.01 * it, 8.0, 35_000.0, start + it * 60_000L) },
                maxGapMs = 300_000,
                from = replayDay.start,
                until = replayDay.end,
            ),
            ZoneId.of("UTC"),
        )
        fun at(hour: Int) = replayDay.start + hour * 3_600_000L
        val tails = ReplayTail()
        val input = MutableStateFlow<ReplayOthersLayer.Input?>(null)
        val written = mutableListOf<Pair<Long, ReplayTail.Drawing>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            ReplayOthersWrites(now = { testScheduler.currentTime }).run(
                input = input,
                build = { next ->
                    val tail = next?.tail
                    if (next == null || tail == null) null else tails.build(next.tracks, tail.day, tail.window)
                },
                write = { drawing -> drawing?.let { written += testScheduler.currentTime to it } },
                unchanged = { drawing -> drawing != null && written.lastOrNull()?.second?.let { drawing.sameAs(it) } == true },
                drawsNothing = { drawing -> drawing?.drawn?.isEmpty() == true },
            )
        }
        fun show(time: Long, tracks: Map<AircraftHex, HistoryTimeline>, hour: Int, buffering: Boolean = false) {
            advanceTimeBy(time - testScheduler.currentTime)
            runCurrent()
            input.value = showsTail(tracks, playing = true, hour = hour, buffering = buffering)
            runCurrent()
        }
        val a = mapOf("AAAAAA" to timeline(at(10)))

        show(0, a, hour = 10)
        // The clock skipped to 12:30 while that hour still loads: window(12) holds 11:00 to 14:00, a is at 10:00
        show(1_700, a, hour = 12, buffering = true)
        written.map { it.first } shouldBe listOf(0L)
        // The hour arrived
        show(1_800, a + ("BBBBBB" to timeline(at(12))), hour = 12)
        advanceTimeBy(30_000)
        runCurrent()

        withClue("written at ${written.map { it.first }}") {
            val b = written.first { (_, drawing) -> drawing.drawn.any { it.hex == "BBBBBB" } }
            b.first shouldBeLessThanOrEqual 1_800L
        }
    }

    @Test
    fun `another session's Whole day is written at once`() = runTest {
        val writes = Writes(this).apply { start() }
        writes.show(0, ReplayOthersLayer.Input(tracks("a"), day, null, playing = false, session = 1))

        writes.show(300, ReplayOthersLayer.Input(tracks("b"), day, null, playing = false, session = 2))
        writes.advanceTo(30_000)

        withClue("written at ${writes.written.map { it.at }}") {
            writes.written shouldBe listOf(Write(0, "a", day), Write(300, "b", day))
        }
    }

    @Test
    fun `a build of the session before that another session overtakes is not written, the other session is`() = runTest {
        val writes = Writes(this)
        val gate = CompletableDeferred<Unit>()
        writes.building = { if (names[it?.tracks] == "b") gate.await() }
        writes.start()
        writes.show(0, shows(tracks("a"), playing = false, session = 1))

        writes.show(100, shows(tracks("b"), playing = false, session = 1))
        // Due at 1,000, its build takes until 1,200
        writes.advanceTo(1_000)
        writes.show(1_100, shows(tracks("c"), playing = false, session = 2))
        writes.advanceTo(1_200)
        gate.complete(Unit)
        runCurrent()
        writes.advanceTo(30_000)

        withClue("built ${writes.builds}, written at ${writes.written.map { it.at }}") {
            writes.builds shouldBe listOf("a", "b", "c")
            writes.written shouldBe listOf(Write(0, "a", day), Write(1_200, "c", day))
        }
    }
}
