package eu.darken.apl.map.core

import eu.darken.apl.map.core.HistoryTrackPlanning.HourRange
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class HistoryTrackPlanningTest : BaseTest() {

    @Test
    fun `101 aircraft are two batches of 100 and 1`() {
        val hexes = (0 until 101).map { "%06X".format(0x3C0000 + it) }

        val batches = HistoryTrackPlanning.batches(hexes)

        batches.map { it.size } shouldBe listOf(100, 1)
        batches.flatten() shouldBe hexes.map { it.lowercase() }
    }

    @Test
    fun `ids go out lowercase and once`() {
        HistoryTrackPlanning.wireIds(listOf("4B1805", "3c6444", "3C6444", "4b1805")) shouldBe listOf("3c6444", "4b1805")
    }

    @Test
    fun `100 aircraft written twice are one batch`() {
        val hexes = (0 until 100).map { "%06X".format(0x3C0000 + it) }

        HistoryTrackPlanning.batches(hexes + hexes.map { it.lowercase() }) shouldHaveSize 1
    }

    @Test
    fun `a rolling 7-day window starting mid-hour spans 169 hours in two requests`() {
        val until = HOUR + 30 * MINUTE
        val from = until - 7 * DAY

        val ranges = HistoryTrackPlanning.ranges(from, until)

        ranges shouldBe listOf(HourRange(HOUR - 7 * DAY, HOUR), HourRange(HOUR, HOUR + HOUR_MS))
        ranges.sumOf { (it.until - it.from) / HOUR_MS } shouldBe 169
        ranges.forEach { (it.until - it.from) shouldBeLessThanOrEqual HistoryTrackPlanning.MAX_RANGE_MS }
    }

    @Test
    fun `whole hours of exactly 7 days are one request`() {
        HistoryTrackPlanning.ranges(HOUR - 7 * DAY, HOUR) shouldBe listOf(HourRange(HOUR - 7 * DAY, HOUR))
    }

    @Test
    fun `an until on an hour's start does not take that hour`() {
        HistoryTrackPlanning.ranges(HOUR + MINUTE, HOUR + HOUR_MS) shouldBe listOf(HourRange(HOUR, HOUR + HOUR_MS))
    }

    @Test
    fun `an empty window needs no request`() {
        HistoryTrackPlanning.ranges(HOUR, HOUR).shouldBeEmpty()
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR_MS = 3_600_000L
        private const val DAY = 24 * HOUR_MS

        /** 2026-11-15T10:00Z. */
        private const val HOUR = 1_794_736_800_000L
    }
}
