package eu.darken.apl.map.core

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.server.ServerClock
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.time.ZoneId

/** Back for an opening, as [MapFrames.backFromOpening] answers it after a later opening over a session. */
class MapFramesOpenedReplayTest : BaseTest() {

    private val provider = mockk<MapAircraftProvider>(relaxed = true)
    private val zone = ZoneId.of("UTC")
    private val base = 1_791_972_000_000L
    private val from = base - 3_600_000
    private val until = base + 7_200_000

    private fun snapshot() = ReplaySnapshot(emptyMap(), ReplayLoad(from, until), highlight = null, version = 0)

    private fun TestScope.frames(): MapFrames {
        val clock = ServerClock(object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        })
        return MapFrames(provider, clock, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
    }

    @Test
    fun `back after a second opening ended without publishing leaves the first opening's session shown`() = runTest {
        val frames = frames()
        val first = frames.hold { Unit }
        val earlier = frames.publish(first, zone, from, until, base, snapshot(), source = StaticReplaySource())
        frames.replay.value shouldBe earlier

        val second = frames.hold { Unit }
        frames.opening.value shouldBe true

        frames.release(second)

        frames.backFromOpening() shouldBe MapFrames.OpeningBack.NONE
        frames.replay.value shouldBe earlier
    }

    @Test
    fun `back after a second opening published closes the session it published`() = runTest {
        val frames = frames()
        val first = frames.hold { Unit }
        val earlier = frames.publish(first, zone, from, until, base, snapshot(), source = StaticReplaySource())
        frames.replay.value shouldBe earlier

        val second = frames.hold { Unit }
        frames.opening.value shouldBe true
        val later = frames.publish(second, zone, from, until, base + 60_000, snapshot(), source = StaticReplaySource())
        frames.replay.value shouldBe later

        frames.backFromOpening() shouldBe MapFrames.OpeningBack.CLOSED
        frames.replay.value shouldBe null
    }
}
