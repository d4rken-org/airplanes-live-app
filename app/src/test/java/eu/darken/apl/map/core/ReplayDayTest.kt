package eu.darken.apl.map.core

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class ReplayDayTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val berlin = ZoneId.of("Europe/Berlin")
    private val hour = 3_600_000L

    private fun instant(text: String) = Instant.parse(text).toEpochMilli()

    private fun local(date: LocalDate, hour: Int, minute: Int, zone: ZoneId) =
        LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    /** Every date of a session over `[from, until)`, with the part of it shown. */
    private fun shown(zone: ZoneId, from: Long, until: Long): List<Pair<LocalDate, ReplayDay.Shown?>> {
        val replay = MapFrames.Replay(
            zone,
            from,
            until,
            ReplaySnapshot(emptyMap(), ReplayLoad(from, until), highlight = null, version = 0),
            MapFrames.State(day = MapFrames.localDate(from, zone), cursor = from),
            source = StaticReplaySource(),
        )
        return replay.days.map { it to replay.day(it).shown(from, until) }
    }

    private val d12 = LocalDate.of(2026, 10, 12)
    private val d13 = d12.plusDays(1)
    private val d14 = d12.plusDays(2)
    private val d15 = d12.plusDays(3)

    @Test
    fun `the oldest date starts at the session's start, the newest ends at its end, a middle one is whole`() {
        val from = local(d12, 14, 30, utc)
        val until = local(d14, 9, 15, utc)
        val day13 = ReplayDay.of(d13, utc)

        shown(utc, from, until) shouldBe listOf(
            d12 to ReplayDay.Shown(from, day13.start),
            d13 to ReplayDay.Shown(day13.start, day13.end),
            d14 to ReplayDay.Shown(ReplayDay.of(d14, utc).start, until),
        )
    }

    @Test
    fun `a session from midnight to midnight shows whole days, the newest being the day before its end's date`() {
        val from = ReplayDay.of(d12, utc).start
        val until = ReplayDay.of(d15, utc).start

        shown(utc, from, until) shouldBe listOf(d12, d13, d14).map { date ->
            val day = ReplayDay.of(date, utc)
            date to ReplayDay.Shown(day.start, day.end)
        }
        ReplayDay.of(d15, utc).shown(from, until).shouldBeNull()
    }

    @Test
    fun `a session within one date cuts it at both ends`() {
        val from = local(d13, 10, 0, utc)
        val until = local(d13, 14, 0, utc)

        shown(utc, from, until) shouldBe listOf(d13 to ReplayDay.Shown(from, until))
    }

    @Test
    fun `a session over two partial dates cuts each at its own end`() {
        val from = local(d12, 20, 0, utc)
        val until = local(d13, 3, 0, utc)
        val midnight = ReplayDay.of(d13, utc).start

        shown(utc, from, until) shouldBe listOf(
            d12 to ReplayDay.Shown(from, midnight),
            d13 to ReplayDay.Shown(midnight, until),
        )
    }

    @Test
    fun `a session starting on the 23 hour day of the spring clock change`() {
        val date = LocalDate.of(2026, 3, 29)
        val day = ReplayDay.of(date, berlin)
        val from = local(date, 10, 0, berlin)

        day.end - day.start shouldBe 23 * hour
        val (first, part) = shown(berlin, from, local(date.plusDays(2), 6, 0, berlin)).first()

        first shouldBe date
        part shouldBe ReplayDay.Shown(from, day.end)
        from - day.start shouldBe 9 * hour
        day.end - from shouldBe 14 * hour
    }

    @Test
    fun `a session ending on the 25 hour day of the autumn clock change`() {
        val date = LocalDate.of(2026, 10, 25)
        val day = ReplayDay.of(date, berlin)
        val until = local(date, 12, 0, berlin)

        day.end - day.start shouldBe 25 * hour
        val (last, part) = shown(berlin, local(date.minusDays(2), 18, 0, berlin), until).last()

        last shouldBe date
        part shouldBe ReplayDay.Shown(day.start, until)
        until - day.start shouldBe 13 * hour
    }

    @Test
    fun `a half hour offset zone cuts its dates at its own midnight`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        // 01:30 on the 14th to 05:30 on the 15th, local midnight at 18:30 UTC
        val from = instant("2026-10-13T20:00:00Z")
        val until = instant("2026-10-15T00:00:00Z")
        val midnight = instant("2026-10-14T18:30:00Z")

        shown(kolkata, from, until) shouldBe listOf(
            d14 to ReplayDay.Shown(from, midnight),
            d15 to ReplayDay.Shown(midnight, until),
        )
    }

    @Test
    fun `a quarter hour offset zone cuts its dates at its own midnight`() {
        val kathmandu = ZoneId.of("Asia/Kathmandu")
        // 17:45 on the 14th to 05:45 on the 15th, local midnight at 18:15 UTC
        val from = instant("2026-10-14T12:00:00Z")
        val until = instant("2026-10-15T00:00:00Z")
        val midnight = instant("2026-10-14T18:15:00Z")

        shown(kathmandu, from, until) shouldBe listOf(
            d14 to ReplayDay.Shown(from, midnight),
            d15 to ReplayDay.Shown(midnight, until),
        )
    }

    @Test
    fun `a session covering a single millisecond of a date shows that millisecond`() {
        val day = ReplayDay.of(d13, utc)

        day.shown(day.end - 1, day.end + hour) shouldBe ReplayDay.Shown(day.end - 1, day.end)
        day.shown(day.start - hour, day.start + 1) shouldBe ReplayDay.Shown(day.start, day.start + 1)
        shown(utc, day.end - 1, day.end + hour).first() shouldBe (d13 to ReplayDay.Shown(day.end - 1, day.end))
    }

    @Test
    fun `a date the session covers none of has nothing shown`() {
        val day = ReplayDay.of(d13, utc)

        day.shown(day.end, day.end + hour).shouldBeNull()
        day.shown(day.start - 2 * hour, day.start).shouldBeNull()
        day.shown(day.end + hour, day.end + 2 * hour).shouldBeNull()
        // A skipped date: no time at all
        ReplayDay(d13, day.start, day.start).shown(day.start - hour, day.start + hour).shouldBeNull()
    }
}
