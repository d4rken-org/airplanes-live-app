package eu.darken.apl.map.ui

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.HistoryTimeline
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
    ) = ReplayOthersLayer.Input(tracks, date, highlight, playing)

    private data class Write(val at: Long, val tracks: String?, val date: LocalDate?)

    /** Runs [ReplayOthersWrites] on virtual time, recording each write. */
    private inner class Writes(private val scope: TestScope) {
        val input = MutableStateFlow<ReplayOthersLayer.Input?>(null)
        val written = mutableListOf<Write>()
        /** What each build was given, as [Write] shows it. */
        val builds = mutableListOf<String?>()
        /** Runs inside each build, which returns its input. */
        var building: suspend (ReplayOthersLayer.Input?) -> Unit = {}
        private val writes = ReplayOthersWrites(now = { scope.testScheduler.currentTime })

        fun start(): Job = scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
            writes.run(
                input = input,
                build = { next ->
                    builds += names[next?.tracks]
                    building(next)
                    next
                },
                write = { built -> written += Write(scope.testScheduler.currentTime, names[built?.tracks], built?.date) },
            )
        }

        fun advanceTo(time: Long) {
            scope.advanceTimeBy(time - scope.testScheduler.currentTime)
            scope.runCurrent()
        }

        fun show(time: Long, shown: ReplayOthersLayer.Input?) {
            advanceTo(time)
            input.value = shown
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
}
