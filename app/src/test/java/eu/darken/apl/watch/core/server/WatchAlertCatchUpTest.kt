package eu.darken.apl.watch.core.server

import eu.darken.apl.watch.core.server.WatchAlertCatchUp.AircraftCandidate
import eu.darken.apl.watch.core.server.WatchAlertCatchUp.Candidate
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Duration
import java.time.Instant

class WatchAlertCatchUpTest : BaseTest() {

    private val now = Instant.parse("2026-10-18T12:00:00Z")
    private val gap = WatchAlertCatchUp.expectedGap(Duration.ofMinutes(60))

    private fun at(minutesBeforeNow: Long) = now.minus(Duration.ofMinutes(minutesBeforeNow))

    @Test
    fun `the expected gap is the interval plus the worker flex and a grace period`() {
        gap shouldBe Duration.ofMinutes(85)
        WatchAlertCatchUp.expectedGap(Duration.ofMinutes(15)) shouldBe Duration.ofMinutes(40)
    }

    @Test
    fun `after a poll within the gap every match alerts on its own, however old`() {
        val candidates = listOf(Candidate(1, at(600)), Candidate(2, at(1)))

        val result = WatchAlertCatchUp.classify(candidates, lastPollAt = at(85), now = now, expectedGap = gap, individualSoFar = 0)

        result.individual shouldBe candidates
        result.summarized.shouldBeEmpty()
    }

    @Test
    fun `without a poll since the list was read every match alerts on its own`() {
        val candidates = listOf(Candidate(1, at(600)))

        val result = WatchAlertCatchUp.classify(candidates, lastPollAt = null, now = now, expectedGap = gap, individualSoFar = 0)

        result.individual shouldBe candidates
        result.summarized.shouldBeEmpty()
    }

    @Test
    fun `after a long gap matches older than the gap are summarized and recent ones alert`() {
        val old = Candidate(1, at(86))
        val edge = Candidate(2, at(85))
        val recent = Candidate(3, at(5))

        val result = WatchAlertCatchUp.classify(
            listOf(recent, old, edge),
            lastPollAt = at(86),
            now = now,
            expectedGap = gap,
            individualSoFar = 0,
        )

        result.individual shouldBe listOf(edge, recent)
        result.summarized shouldBe listOf(old)
    }

    @Test
    fun `at most five matches of a run alert on their own, in event order`() {
        val candidates = (1L..7L).map { Candidate(it, at(10)) }

        val result = WatchAlertCatchUp.classify(candidates, lastPollAt = at(10), now = now, expectedGap = gap, individualSoFar = 0)

        result.individual shouldBe candidates.take(5)
        result.summarized shouldBe candidates.drop(5)
    }

    @Test
    fun `earlier pages of the run use up the budget`() {
        val candidates = (5L..7L).map { Candidate(it, at(10)) }

        val result = WatchAlertCatchUp.classify(candidates, lastPollAt = at(10), now = now, expectedGap = gap, individualSoFar = 4)

        result.individual shouldBe candidates.take(1)
        result.summarized shouldBe candidates.drop(1)

        val spent = WatchAlertCatchUp.classify(candidates, lastPollAt = at(10), now = now, expectedGap = gap, individualSoFar = 5)
        spent.individual.shouldBeEmpty()
        spent.summarized shouldBe candidates
    }

    private fun classifyAircraft(
        candidates: List<AircraftCandidate>,
        lastPollAt: Instant? = at(10),
        individualSoFar: Int = 0,
        perWatchSoFar: Map<String, Int> = emptyMap(),
    ) = WatchAlertCatchUp.classifyAircraft(
        candidates,
        lastPollAt = lastPollAt,
        now = now,
        expectedGap = gap,
        individualSoFar = individualSoFar,
        perWatchSoFar = perWatchSoFar,
    )

    @Test
    fun `one watch gets at most three aircraft alerts of a run, the others keep the rest of the budget`() {
        val busy = (1L..4L).map { AircraftCandidate(it, "w1", at(5)) }
        val other = (5L..7L).map { AircraftCandidate(it, "w2", at(5)) }

        val result = classifyAircraft(other + busy)

        result.individual shouldBe busy.take(3) + other.take(2)
        result.summarized shouldBe listOf(busy[3], other[2])
        result.individualTotal shouldBe 5
        result.perWatch shouldBe mapOf("w1" to 3, "w2" to 2)
    }

    @Test
    fun `aircraft alerts of earlier pages count against the run and the watch`() {
        val candidates = listOf(
            AircraftCandidate(10, "w1", at(5)),
            AircraftCandidate(11, "w2", at(5)),
            AircraftCandidate(12, "w2", at(5)),
        )

        val result = classifyAircraft(candidates, individualSoFar = 3, perWatchSoFar = mapOf("w1" to 3))

        result.individual shouldBe candidates.drop(1)
        result.summarized shouldBe candidates.take(1)
        result.individualTotal shouldBe 5
        result.perWatch shouldBe mapOf("w1" to 3, "w2" to 2)
    }

    @Test
    fun `an aircraft event that reached the cap never takes a slot`() {
        val capped = AircraftCandidate(1, "w1", at(5), capReached = true)
        val next = AircraftCandidate(2, "w1", at(5))

        val result = classifyAircraft(listOf(capped, next))

        result.individual shouldBe listOf(next)
        result.summarized shouldBe listOf(capped)
        result.individualTotal shouldBe 1
        result.perWatch shouldBe mapOf("w1" to 1)
    }

    @Test
    fun `after a long gap old aircraft events are summarized without using the budget`() {
        val old = AircraftCandidate(1, "w1", at(86))
        val recent = AircraftCandidate(2, "w1", at(5))

        val result = classifyAircraft(listOf(old, recent), lastPollAt = at(86))

        result.individual shouldBe listOf(recent)
        result.summarized shouldBe listOf(old)
        result.perWatch shouldBe mapOf("w1" to 1)
    }
}
