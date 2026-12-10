package eu.darken.apl.map.core

import eu.darken.apl.map.core.HistoryHourProgress.Reach
import eu.darken.apl.map.core.HistoryHourProgress.Scan
import eu.darken.apl.server.api.Allowance
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackHour
import eu.darken.apl.server.api.HistoryTrackSegment
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.HistoryTracksResponse
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.server.api.UsageUpdate
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class HistoryHourProgressTest : BaseTest() {

    private fun aircraft(id: String) = HistoryTrackAircraft(
        aircraftId = id,
        runs = listOf(HistoryRunSpan("callsign", "DLH1", HOUR_10 + 1_000, HOUR_10 + 2_000)),
        segments = listOf(HistoryTrackSegment(listOf(TrailPoint(50.0, 8.0, 3000.0, HOUR_10 + 1_000)))),
    )

    private fun hour(hour: Long, vararg ids: String, final: Boolean = true, coverage: String = "full") = HistoryTrackHour(
        hour = hour,
        from = hour,
        until = hour + HOUR_MS,
        coverage = coverage,
        isFinal = final,
        aircraft = ids.map { aircraft(it) },
    )

    private fun page(vararg hours: HistoryTrackHour, next: HistoryTracksCursor? = null) = HistoryTracksResponse(
        operationId = "op",
        serverTime = HOUR_12,
        from = HOUR_10,
        until = HOUR_12,
        maxGapMs = 300_000L,
        hours = hours.toList(),
        next = next,
        usage = UsageUpdate("principal", "VIEWING", 0L, Allowance(used = 0, remaining = 1)),
    )

    @Test
    fun `a page with a cursor and next in the same hour covers between them`() {
        val cursor = HistoryTracksCursor(HOUR_11, "3c0000")
        val next = HistoryTracksCursor(HOUR_11, "4b0000")

        HistoryHourProgress.scanOf(HOUR_11, cursor, next) shouldBe Scan(HOUR_11, after = "3c0000", through = "4b0000", toEnd = false)
        HistoryHourProgress.scanOf(HOUR_10, cursor, next) shouldBe Scan(HOUR_10, after = null, through = null, toEnd = true)

        val progress = HistoryHourProgress(HOUR_11, reach = Reach.Through("3c0000"))
            .fold(0, cursor, page(hour(HOUR_11, "3d0000", "4b0000"), next = next))

        progress.reach shouldBe Reach.Through("4b0000")
        progress.isComplete shouldBe false
        progress.knownEmpty(listOf("3c0000", "3c0001", "3d0000", "4a0000", "4b0000", "4b0001")) shouldBe
                listOf("3c0000", "3c0001", "4a0000")
        progress.covers("4b0001") shouldBe false
    }

    @Test
    fun `aircraft after the cursor are unknown until a page covers them`() {
        val first = HistoryHourProgress(HOUR_10)
            .fold(0, null, page(hour(HOUR_10, "3c0000"), next = HistoryTracksCursor(HOUR_10, "3c0000")))

        first.knownEmpty(listOf("3a0000", "3c0000", "4b0000")) shouldBe listOf("3a0000")

        val second = first.fold(
            0,
            HistoryTracksCursor(HOUR_10, "3c0000"),
            page(hour(HOUR_10, "4c0000"), hour(HOUR_11)),
        )

        second.isComplete shouldBe true
        second.knownEmpty(listOf("3a0000", "3c0000", "4b0000", "4c0000")) shouldBe listOf("3a0000", "4b0000")
        second.aircraft.keys shouldBe setOf("3c0000", "4c0000")
    }

    @Test
    fun `an empty page with next still moves the chain`() {
        val cursor = HistoryTracksCursor(HOUR_10, "3c0000")
        val start = HistoryHourProgress(HOUR_10, reach = Reach.Through("3c0000"))

        val moved = start.fold(0, cursor, page(hour(HOUR_10), next = HistoryTracksCursor(HOUR_10, "4b0000")))

        moved.reach shouldBe Reach.Through("4b0000")
        moved.knownEmpty(listOf("3d0000", "4c0000")) shouldBe listOf("3d0000")
    }

    @Test
    fun `a page that stopped before any aircraft proves nothing`() {
        val cursor = HistoryTracksCursor(HOUR_10, "3c0000")
        val start = HistoryHourProgress(HOUR_10, reach = Reach.Through("3c0000"))

        start.fold(0, cursor, page(next = cursor)) shouldBeSameInstanceAs start
        HistoryHourProgress(HOUR_11).fold(0, null, page(hour(HOUR_10), next = HistoryTracksCursor(HOUR_11))).reach shouldBe
                Reach.None
    }

    @Test
    fun `a later hour of a page is covered from its start`() {
        val progress = HistoryHourProgress(HOUR_11).fold(
            0,
            HistoryTracksCursor(HOUR_10, "3c0000"),
            page(hour(HOUR_10, "4b0000"), hour(HOUR_11, "3c0000"), next = HistoryTracksCursor(HOUR_11, "3c0000")),
        )

        progress.reach shouldBe Reach.Through("3c0000")
        progress.knownEmpty(listOf("3a0000")) shouldBe listOf("3a0000")
    }

    @Test
    fun `a chain with a non-final page stays provisional even when the last page is final`() {
        val progress = HistoryHourProgress(HOUR_10)
            .fold(0, null, page(hour(HOUR_10, "3c0000", final = false), next = HistoryTracksCursor(HOUR_10, "3c0000")))
            .fold(0, HistoryTracksCursor(HOUR_10, "3c0000"), page(hour(HOUR_10, "4b0000", final = true)))

        progress.isComplete shouldBe true
        progress.isFinal shouldBe false
        progress.isProvisional shouldBe true
        progress.chunks(listOf("3c0000"))!!.single().isFinal shouldBe false
    }

    @Test
    fun `a chain of final pages is final, with the worst coverage`() {
        val progress = HistoryHourProgress(HOUR_10)
            .fold(0, null, page(hour(HOUR_10, "3c0000", coverage = "partial"), next = HistoryTracksCursor(HOUR_10, "3c0000")))
            .fold(0, HistoryTracksCursor(HOUR_10, "3c0000"), page(hour(HOUR_10, coverage = "full")))

        progress.isFinal shouldBe true
        progress.coverage shouldBe "partial"
        val chunks = progress.chunks(listOf("3C0000", "4B0000")).shouldNotBeNull()
        chunks.map { it.hex } shouldBe listOf("3C0000", "4B0000")
        chunks.map { it.isEmpty } shouldBe listOf(false, true)
        chunks.forEach {
            it.isFinal shouldBe true
            it.coverage shouldBe "partial"
        }
    }

    @Test
    fun `a page that doesn't continue the chain is ignored`() {
        val start = HistoryHourProgress(HOUR_10, reach = Reach.Through("3c0000"))

        start.fold(0, HistoryTracksCursor(HOUR_10, "4b0000"), page(hour(HOUR_10, "4c0000"))) shouldBeSameInstanceAs start
        start.fold(0, null, page(hour(HOUR_10, "3a0000"))) shouldBeSameInstanceAs start
    }

    @Test
    fun `a late page from before a replacement is ignored`() {
        val provisional = HistoryHourProgress(HOUR_10).fold(0, null, page(hour(HOUR_10, "3c0000", final = false)))
        provisional.isProvisional shouldBe true

        val replaced = provisional.replaced()
        replaced.generation shouldBe 1
        replaced.reach shouldBe Reach.None
        replaced.aircraft.keys.shouldBeEmpty()

        replaced.fold(0, null, page(hour(HOUR_10, "3c0000", final = false))) shouldBeSameInstanceAs replaced

        val reloaded = replaced.fold(1, null, page(hour(HOUR_10, "3c0000", "4b0000", final = true)))
        reloaded.isFinal shouldBe true
        reloaded.aircraft.keys shouldBe setOf("3c0000", "4b0000")
    }

    @Test
    fun `a page that doesn't list the hour proves nothing`() {
        val start = HistoryHourProgress(HOUR_11)

        start.fold(0, null, page(hour(HOUR_10, "3c0000"))) shouldBeSameInstanceAs start
    }

    @Test
    fun `an area hour is complete with its page without next`() {
        val first = HistoryHourProgress(HOUR_10)
            .fold(0, null, page(hour(HOUR_10, "3c0000"), next = HistoryTracksCursor(HOUR_10, "3c0000")))
        first.areaHour().shouldBeNull()

        val complete = first.fold(0, HistoryTracksCursor(HOUR_10, "3c0000"), page(hour(HOUR_10, "4b0000")))

        val area = complete.areaHour().shouldNotBeNull()
        area.isFinal shouldBe true
        area.aircraft.map { it.hex } shouldBe listOf("3C0000", "4B0000")
        area.from shouldBe HOUR_10
        area.until shouldBe HOUR_10 + HOUR_MS
    }

    @Test
    fun `a non-final page that stopped at the hour's start keeps the chain provisional`() {
        // Lists the hour as not final, then stops before scanning any of its aircraft
        val progress = HistoryHourProgress(HOUR_10)
            .fold(0, null, page(hour(HOUR_10, final = false, coverage = "partial"), next = HistoryTracksCursor(HOUR_10, null)))
            .fold(0, HistoryTracksCursor(HOUR_10, null), page(hour(HOUR_10, "3c0000", final = true)))

        progress.isComplete shouldBe true
        progress.isFinal shouldBe false
        progress.coverage shouldBe "partial"
    }

    companion object {
        private const val HOUR_MS = 3_600_000L

        /** 2026-11-15T10:00Z. */
        private const val HOUR_10 = 1_794_736_800_000L
        private const val HOUR_11 = HOUR_10 + HOUR_MS
        private const val HOUR_12 = HOUR_11 + HOUR_MS
    }
}
