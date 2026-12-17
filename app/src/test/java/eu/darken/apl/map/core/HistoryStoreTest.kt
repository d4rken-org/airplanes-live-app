package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.watch.core.history.WatchServerIdentity
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant

class HistoryStoreTest : BaseTest() {

    private var now = HOUR_0 + 7 * DAY + 30 * MINUTE
    private val serverClock = mockk<ServerClock>().also {
        every { it.now() } answers { Instant.ofEpochMilli(now) }
    }

    private fun store(limits: HistoryStore.Limits = HistoryStore.Limits()) = HistoryStore(serverClock, limits)

    private fun chunk(hex: String, hour: Long, points: Int = 2, final: Boolean = true) = AircraftHourChunk(
        hex = hex,
        hour = hour,
        from = hour,
        until = hour + HOUR,
        coverage = HistoryHourStatus.COVERAGE_FULL,
        isFinal = final,
        segments = if (points == 0) {
            emptyList()
        } else {
            listOf((0 until points).map { HistoryPoint(TrailPoint(50.0, 8.0, null, hour + it * 1_000L), Provenance.OBSERVED) })
        },
    )

    private fun area(hour: Long, vararg chunks: AircraftHourChunk) = AreaHourChunk(
        hour = hour,
        from = hour,
        until = hour + HOUR,
        coverage = HistoryHourStatus.COVERAGE_FULL,
        isFinal = true,
        aircraft = chunks.toList(),
    )

    @Test
    fun `only final hours are kept`() {
        val store = store()

        store.putAircraftHour(chunk("3C6444", HOUR_0 + 7 * DAY, final = false)) shouldBe false
        store.aircraftHour("3C6444", HOUR_0 + 7 * DAY).shouldBeNull()

        val final = chunk("3C6444", HOUR_0 + 7 * DAY)
        store.putAircraftHour(final) shouldBe true
        store.aircraftHour("3c6444", HOUR_0 + 7 * DAY) shouldBe final
    }

    @Test
    fun `a known empty hour is kept`() {
        val store = store()
        val empty = chunk("3C6444", HOUR_0 + 7 * DAY, points = 0)

        store.putAircraftHour(empty) shouldBe true

        store.aircraftHour("3C6444", HOUR_0 + 7 * DAY)!!.isEmpty shouldBe true
    }

    @Test
    fun `the least recently used hours go first when points run out`() {
        val store = store(HistoryStore.Limits(maxPoints = 10))
        val hour = HOUR_0 + 6 * DAY
        store.putAircraftHour(chunk("AAAAAA", hour, points = 4))
        store.putAircraftHour(chunk("BBBBBB", hour, points = 4))
        store.aircraftHour("AAAAAA", hour)

        store.putAircraftHour(chunk("CCCCCC", hour, points = 4))

        store.aircraftHour("AAAAAA", hour)!!.pointCount shouldBe 4
        store.aircraftHour("BBBBBB", hour).shouldBeNull()
        store.aircraftHour("CCCCCC", hour)!!.pointCount shouldBe 4
    }

    @Test
    fun `the least recently used hours go first when entries run out`() {
        val store = store(HistoryStore.Limits(maxEntries = 2))
        val hour = HOUR_0 + 6 * DAY
        store.putAircraftHour(chunk("AAAAAA", hour))
        store.putAircraftHour(chunk("AAAAAA", hour + HOUR))

        store.putAircraftHour(chunk("AAAAAA", hour + 2 * HOUR))

        store.aircraftHours("AAAAAA", hour, hour + 3 * HOUR).map { it.hour } shouldBe listOf(hour + HOUR, hour + 2 * HOUR)
    }

    @Test
    fun `an hour larger than the whole store is not kept and evicts nothing`() {
        val store = store(HistoryStore.Limits(maxPoints = 10))
        val hour = HOUR_0 + 6 * DAY
        store.putAircraftHour(chunk("AAAAAA", hour, points = 4))

        store.putAircraftHour(chunk("BBBBBB", hour, points = 11)) shouldBe false

        store.aircraftHour("AAAAAA", hour)!!.pointCount shouldBe 4
    }

    @Test
    fun `the byte estimate bounds the store too`() {
        val store = store(HistoryStore.Limits(maxBytes = 2_000))
        val hour = HOUR_0 + 6 * DAY
        store.putAircraftHour(chunk("AAAAAA", hour, points = 10))

        store.putAircraftHour(chunk("BBBBBB", hour, points = 10))

        store.aircraftHour("AAAAAA", hour).shouldBeNull()
        store.aircraftHour("BBBBBB", hour)!!.pointCount shouldBe 10
    }

    @Test
    fun `an hour is no longer served once retention moves past it`() {
        val store = store()
        // Now is 30 minutes into the hour 7 days after HOUR_0: HOUR_0 is the oldest hour served
        store.putAircraftHour(chunk("3C6444", HOUR_0)) shouldBe true
        store.putAircraftHour(chunk("3C6444", HOUR_0 - HOUR)) shouldBe false
        store.aircraftHour("3C6444", HOUR_0)!!.hour shouldBe HOUR_0

        now += HOUR

        store.aircraftHour("3C6444", HOUR_0).shouldBeNull()
        store.aircraftHours("3C6444", HOUR_0, HOUR_0 + DAY) shouldBe emptyList()
        store.putAircraftHour(chunk("3C6444", HOUR_0)) shouldBe false
    }

    @Test
    fun `an aircraft's held hours come back for a range`() {
        val store = store()
        val day = HOUR_0 + 5 * DAY
        listOf(0, 1, 5, 23, 24).forEach { store.putAircraftHour(chunk("3C6444", day + it * HOUR)) }
        store.putAircraftHour(chunk("4B1805", day + 2 * HOUR))

        store.aircraftHours("3c6444", day, day + DAY).map { (it.hour - day) / HOUR } shouldBe listOf(0L, 1L, 5L, 23L)
    }

    @Test
    fun `area hours are told apart by installation, watch and revision`() {
        val store = store()
        val hour = HOUR_0 + 6 * DAY
        val identity = WatchServerIdentity(localId = "local-1", serverWatchId = "w-1", revision = 2, installationId = "i-1")
        val hourChunk = area(hour, chunk("3C6444", hour))

        store.putAreaHour(identity, hourChunk) shouldBe true

        store.areaHour(identity, hour) shouldBe hourChunk
        store.areaHour(identity.copy(localId = "local-2"), hour) shouldBe hourChunk
        store.areaHour(identity.copy(installationId = "i-2"), hour).shouldBeNull()
        store.areaHour(identity.copy(serverWatchId = "w-2"), hour).shouldBeNull()
        store.areaHour(identity.copy(revision = 3), hour).shouldBeNull()
        store.areaHour(identity, hour + HOUR).shouldBeNull()
        store.aircraftHour("3C6444", hour).shouldBeNull()
    }

    @Test
    fun `a provisional area hour is not kept`() {
        val store = store()
        val hour = HOUR_0 + 6 * DAY
        val identity = WatchServerIdentity(localId = "local-1", serverWatchId = "w-1", revision = 2, installationId = "i-1")

        store.putAreaHour(identity, area(hour, chunk("3C6444", hour)).copy(isFinal = false)) shouldBe false

        store.areaHour(identity, hour).shouldBeNull()
    }

    @Test
    fun `an empty area hour is kept`() {
        val store = store()
        val hour = HOUR_0 + 6 * DAY
        val identity = WatchServerIdentity(localId = "local-1", serverWatchId = "w-1", revision = 2, installationId = "i-1")

        store.putAreaHour(identity, area(hour)) shouldBe true

        store.areaHour(identity, hour)!!.aircraft shouldBe emptyList()
    }

    @Test
    fun `a cached oldest hour is served whole until retention moves past its start`() {
        val store = store()
        val identity = WatchServerIdentity(localId = "local-1", serverWatchId = "w-1", revision = 2, installationId = "i-1")
        // Points at 10:10 and 10:50 of the hour that will be the oldest
        val aircraft = chunk("3C6444", HOUR_0, points = 0).copy(
            segments = listOf(
                listOf(
                    HistoryPoint(TrailPoint(50.0, 8.0, null, HOUR_0 + 10 * MINUTE), Provenance.OBSERVED),
                    HistoryPoint(TrailPoint(50.1, 8.0, null, HOUR_0 + 50 * MINUTE), Provenance.OBSERVED),
                )
            )
        )
        now = HOUR_0 + 7 * DAY + 5 * MINUTE
        store.putAreaHour(identity, area(HOUR_0, aircraft)) shouldBe true
        store.putAircraftHour(aircraft) shouldBe true

        // 7 days back is now 10:40, but the server keeps the whole hour from 10:00, 10:10 included
        now = HOUR_0 + 7 * DAY + 40 * MINUTE

        store.areaHour(identity, HOUR_0)!!.aircraft.single().pointCount shouldBe 2
        store.aircraftHour("3C6444", HOUR_0)!!.pointCount shouldBe 2

        now = HOUR_0 + 7 * DAY + HOUR

        store.areaHour(identity, HOUR_0).shouldBeNull()
        store.aircraftHour("3C6444", HOUR_0).shouldBeNull()
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 3_600_000L
        private const val DAY = 24 * HOUR

        /** 2026-11-08T10:00Z. */
        private const val HOUR_0 = 1_794_132_000_000L
    }
}
