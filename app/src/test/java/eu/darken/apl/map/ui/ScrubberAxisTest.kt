package eu.darken.apl.map.ui

import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.ui.AxisLabel.Kind.DAY_START
import eu.darken.apl.map.ui.AxisLabel.Kind.END_OF_DAY
import eu.darken.apl.map.ui.AxisLabel.Kind.HOUR
import eu.darken.apl.map.ui.AxisLabel.Kind.TIME
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

class ScrubberAxisTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val berlin = ZoneId.of("Europe/Berlin")
    private val kathmandu = ZoneId.of("Asia/Kathmandu")

    private val cest = ZoneOffset.ofHours(2)
    private val cet = ZoneOffset.ofHours(1)

    private fun at(date: LocalDate, hour: Int, minute: Int, zone: ZoneId) =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun at(date: LocalDate, hour: Int, minute: Int, offset: ZoneOffset) =
        date.atTime(hour, minute).toInstant(offset).toEpochMilli()

    private fun axis(start: Long, end: Long, day: ReplayDay, zone: ZoneId) = scrubberAxis(start, end, day, zone)

    /** The labels the full-day scrubber has always drawn: 00, 06, 12 and 18 at their real instants, then 24. */
    private fun fullDayLabels(day: ReplayDay, zone: ZoneId) = listOf(
        AxisLabel(day.date.atTime(0, 0).atZone(zone).toInstant().toEpochMilli(), DAY_START),
        AxisLabel(day.date.atTime(6, 0).atZone(zone).toInstant().toEpochMilli(), HOUR),
        AxisLabel(day.date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(), HOUR),
        AxisLabel(day.date.atTime(18, 0).atZone(zone).toInstant().toEpochMilli(), HOUR),
        AxisLabel(day.end, END_OF_DAY),
    )

    @Test
    fun `a full day has 00, 06, 12, 18 and 24`() {
        val day = ReplayDay.of(LocalDate.of(2026, 10, 14), utc)

        axis(day.start, day.end, day, utc) shouldBe fullDayLabels(day, utc)
    }

    @Test
    fun `the 23 hour day of the spring clock change keeps the full day's labels`() {
        val day = ReplayDay.of(LocalDate.of(2026, 3, 29), berlin)
        (day.end - day.start) shouldBe 23 * 3_600_000L

        val labels = axis(day.start, day.end, day, berlin)

        labels shouldBe fullDayLabels(day, berlin)
        labels[1].time shouldBe at(day.date, 6, 0, cest)
    }

    @Test
    fun `a full day whose midnight repeats keeps the full day's labels`() {
        val azores = ZoneId.of("Atlantic/Azores")
        val day = ReplayDay.of(LocalDate.of(2026, 10, 25), azores)
        (day.end - day.start) shouldBe 25 * 3_600_000L

        axis(day.start, day.end, day, azores) shouldBe fullDayLabels(day, azores)
    }

    @Test
    fun `a newest date from a repeated midnight has one label at midnight`() {
        val azores = ZoneId.of("Atlantic/Azores")
        val day = ReplayDay.of(LocalDate.of(2026, 10, 25), azores)
        val end = at(day.date, 9, 0, ZoneOffset.ofHours(-1))

        val midnights = axis(day.start, end, day, azores).filter {
            Instant.ofEpochMilli(it.time).atZone(azores).toLocalTime() == LocalTime.MIDNIGHT
        }

        midnights shouldBe listOf(AxisLabel(day.start, DAY_START))
    }

    @Test
    fun `the 25 hour day of the autumn clock change keeps the full day's labels`() {
        val day = ReplayDay.of(LocalDate.of(2026, 10, 25), berlin)
        (day.end - day.start) shouldBe 25 * 3_600_000L

        val labels = axis(day.start, day.end, day, berlin)

        labels shouldBe fullDayLabels(day, berlin)
        labels[1].time shouldBe at(day.date, 6, 0, cet)
    }

    @Test
    fun `the newest date ending at 00_31 has quarter hours and the end as a time`() {
        val date = LocalDate.of(2026, 10, 14)
        val day = ReplayDay.of(date, utc)
        val end = at(date, 0, 31, utc)

        axis(day.start, end, day, utc) shouldBe listOf(
            AxisLabel(day.start, DAY_START),
            AxisLabel(at(date, 0, 15, utc), TIME),
            AxisLabel(at(date, 0, 30, utc), TIME),
            AxisLabel(end, TIME),
        )
    }

    @Test
    fun `the newest date ending at 13_20 has three hour ticks`() {
        val date = LocalDate.of(2026, 10, 14)
        val day = ReplayDay.of(date, utc)
        val end = at(date, 13, 20, utc)

        axis(day.start, end, day, utc) shouldBe listOf(
            AxisLabel(day.start, DAY_START),
            AxisLabel(at(date, 3, 0, utc), HOUR),
            AxisLabel(at(date, 6, 0, utc), HOUR),
            AxisLabel(at(date, 9, 0, utc), HOUR),
            AxisLabel(at(date, 12, 0, utc), HOUR),
            AxisLabel(end, TIME),
        )
    }

    @Test
    fun `the oldest date from 22_10 has half hours and the end of the day`() {
        val date = LocalDate.of(2026, 10, 14)
        val day = ReplayDay.of(date, utc)
        val start = at(date, 22, 10, utc)

        axis(start, day.end, day, utc) shouldBe listOf(
            AxisLabel(start, TIME),
            AxisLabel(at(date, 22, 30, utc), TIME),
            AxisLabel(at(date, 23, 0, utc), TIME),
            AxisLabel(at(date, 23, 30, utc), TIME),
            AxisLabel(day.end, END_OF_DAY),
        )
    }

    @Test
    fun `a quarter hour offset puts the ticks on local whole hours`() {
        val date = LocalDate.of(2026, 10, 14)
        val day = ReplayDay.of(date, kathmandu)
        val start = at(date, 10, 20, kathmandu)
        val end = at(date, 16, 40, kathmandu)

        val labels = axis(start, end, day, kathmandu)

        labels shouldBe listOf(
            AxisLabel(start, TIME),
            AxisLabel(at(date, 12, 0, kathmandu), HOUR),
            AxisLabel(at(date, 14, 0, kathmandu), HOUR),
            AxisLabel(at(date, 16, 0, kathmandu), HOUR),
            AxisLabel(end, TIME),
        )
        // 12:00 at +05:45 is 06:15 UTC
        Instant.ofEpochMilli(labels[1].time).atZone(utc).minute shouldBe 15
    }

    @Test
    fun `a window in the second occurrence of the repeated hour ticks in it`() {
        val date = LocalDate.of(2026, 10, 25)
        val day = ReplayDay.of(date, berlin)
        val start = at(date, 2, 5, cet)
        val end = at(date, 2, 50, cet)

        axis(start, end, day, berlin) shouldBe listOf(
            AxisLabel(start, TIME),
            AxisLabel(at(date, 2, 15, cet), TIME),
            AxisLabel(at(date, 2, 30, cet), TIME),
            AxisLabel(at(date, 2, 45, cet), TIME),
            AxisLabel(end, TIME),
        )
    }

    @Test
    fun `a window over the whole repeated hour ticks both of its 02_00 once each`() {
        val date = LocalDate.of(2026, 10, 25)
        val day = ReplayDay.of(date, berlin)
        val start = at(date, 1, 30, cest)
        val end = at(date, 3, 30, cet)

        val labels = axis(start, end, day, berlin)

        labels shouldBe listOf(
            AxisLabel(start, TIME),
            AxisLabel(at(date, 2, 0, cest), HOUR),
            AxisLabel(at(date, 2, 0, cet), HOUR),
            AxisLabel(at(date, 3, 0, cet), HOUR),
            AxisLabel(end, TIME),
        )
        labels.map { it.time }.zipWithNext().all { (a, b) -> a < b } shouldBe true
    }

    @Test
    fun `local times skipped by the spring clock change get no tick`() {
        val date = LocalDate.of(2026, 3, 29)
        val day = ReplayDay.of(date, berlin)
        val start = at(date, 1, 10, cet)
        val end = at(date, 3, 50, cest)
        // 02:00 and 02:30 don't exist that night
        berlin.rules.getValidOffsets(LocalDateTime.of(date, LocalTime.of(2, 30))) shouldBe emptyList()

        val labels = axis(start, end, day, berlin)

        labels shouldBe listOf(
            AxisLabel(start, TIME),
            AxisLabel(at(date, 1, 30, cet), TIME),
            AxisLabel(at(date, 3, 0, cest), TIME),
            AxisLabel(at(date, 3, 30, cest), TIME),
            AxisLabel(end, TIME),
        )
        labels.map { it.time }.distinct().size shouldBe labels.size
    }

    @Test
    fun `a two minute window gets the quarter hour inside it`() {
        val date = LocalDate.of(2026, 10, 14)
        val day = ReplayDay.of(date, utc)
        val start = at(date, 12, 14, utc)
        val end = at(date, 12, 16, utc)

        axis(start, end, day, utc) shouldBe listOf(
            AxisLabel(start, TIME),
            AxisLabel(at(date, 12, 15, utc), TIME),
            AxisLabel(end, TIME),
        )
    }

    @Test
    fun `a window without a quarter hour inside has only its ends`() {
        val date = LocalDate.of(2026, 10, 14)
        val day = ReplayDay.of(date, utc)
        val start = at(date, 12, 16, utc)
        val end = at(date, 12, 20, utc)

        axis(start, end, day, utc) shouldBe listOf(AxisLabel(start, TIME), AxisLabel(end, TIME))
    }

    @Test
    fun `ticks on the ends themselves are not repeated`() {
        val date = LocalDate.of(2026, 10, 14)
        val day = ReplayDay.of(date, utc)
        val start = at(date, 12, 0, utc)
        val end = at(date, 13, 0, utc)

        axis(start, end, day, utc) shouldBe listOf(
            AxisLabel(start, TIME),
            AxisLabel(at(date, 12, 15, utc), TIME),
            AxisLabel(at(date, 12, 30, utc), TIME),
            AxisLabel(at(date, 12, 45, utc), TIME),
            AxisLabel(end, TIME),
        )
    }

    // Placement: three or more slots, the first being the start and the last the end

    private fun slot(anchor: Float, width: Float, kind: AxisLabel.Kind) = AxisSlot(anchor, width, kind)

    @Test
    fun `the ends sit at the edges and an interior label gap apart from one is drawn`() {
        val slots = listOf(
            slot(0f, 30f, DAY_START),
            slot(49f, 30f, HOUR), // 34 to 64
            slot(100f, 30f, END_OF_DAY),
        )

        placeAxisLabels(slots, available = 100f, gap = 4f) shouldBe listOf(0f, 34f, 70f)
    }

    @Test
    fun `an interior label too close to an end gives way to it`() {
        val slots = listOf(
            slot(0f, 30f, TIME),
            slot(20f, 30f, HOUR), // 5 to 35, over the start
            slot(85f, 30f, HOUR), // 70 to 100, over the end
            slot(100f, 30f, TIME),
        )

        placeAxisLabels(slots, available = 100f, gap = 4f) shouldBe listOf(0f, null, null, 70f)
    }

    @Test
    fun `ends that don't fit side by side draw only the clipped start`() {
        val slots = listOf(slot(0f, 30f, TIME), slot(50f, 30f, END_OF_DAY))

        placeAxisLabels(slots, available = 50f, gap = 4f) shouldBe listOf(0f, null)
    }

    @Test
    fun `ends that don't fit side by side draw only the clipped end`() {
        val slots = listOf(slot(0f, 30f, DAY_START), slot(50f, 30f, TIME))

        placeAxisLabels(slots, available = 50f, gap = 4f) shouldBe listOf(null, 20f)
    }

    @Test
    fun `ends that don't fit and are both clipped draw only the end`() {
        val slots = listOf(slot(0f, 30f, TIME), slot(50f, 30f, TIME))

        placeAxisLabels(slots, available = 50f, gap = 4f) shouldBe listOf(null, 20f)
    }

    @Test
    fun `ends fitting exactly with the gap are both drawn`() {
        val slots = listOf(slot(0f, 30f, TIME), slot(64f, 30f, TIME))

        placeAxisLabels(slots, available = 64f, gap = 4f) shouldBe listOf(0f, 34f)
    }

    @Test
    fun `interior labels that overlap each other keep the first`() {
        val slots = listOf(
            slot(0f, 20f, DAY_START),
            slot(100f, 20f, HOUR), // 90 to 110
            slot(110f, 20f, HOUR), // 100 to 120, over the one before
            slot(200f, 20f, HOUR), // 190 to 210
            slot(300f, 20f, END_OF_DAY),
        )

        placeAxisLabels(slots, available = 300f, gap = 4f) shouldBe listOf(0f, 90f, null, 190f, 280f)
    }

    @Test
    fun `a width narrower than one label draws only the end at the left edge`() {
        val slots = listOf(
            slot(0f, 30f, TIME),
            slot(10f, 30f, TIME),
            slot(20f, 30f, TIME),
        )

        placeAxisLabels(slots, available = 20f, gap = 4f) shouldBe listOf(null, null, 0f)
    }

    // Seeking

    private val seekStart = 1_791_000_000_123L
    private val seekEnd = seekStart + 72_000_003L

    @Test
    fun `the right end seeks to the last ms of an odd span`() {
        scrubberSeekTime(1f, seekStart, seekEnd) shouldBe seekEnd - 1
    }

    @Test
    fun `the left end seeks to the start`() {
        scrubberSeekTime(0f, seekStart, seekEnd) shouldBe seekStart
    }

    @Test
    fun `the middle seeks to the middle, rounded`() {
        // 72_000_003 / 2 = 36_000_001.5
        scrubberSeekTime(0.5f, seekStart, seekEnd) shouldBe seekStart + 36_000_002L
    }

    @Test
    fun `fractions outside 0 to 1 seek to the ends`() {
        scrubberSeekTime(1.5f, seekStart, seekEnd) shouldBe seekEnd - 1
        scrubberSeekTime(-0.5f, seekStart, seekEnd) shouldBe seekStart
    }

    @Test
    fun `an empty range or no fraction seeks nowhere`() {
        scrubberSeekTime(0.5f, seekStart, seekStart) shouldBe null
        scrubberSeekTime(Float.NaN, seekStart, seekEnd) shouldBe null
    }

    // Intervals within the shown range [100, 200)

    @Test
    fun `an interval over an edge is cut at it`() {
        shownPart(50, 150, 100, 200) shouldBe (100L to 150L)
        shownPart(150, 250, 100, 200) shouldBe (150L to 200L)
        shownPart(0, 300, 100, 200) shouldBe (100L to 200L)
    }

    @Test
    fun `an interval outside or only touching an edge is left out`() {
        shownPart(0, 100, 100, 200) shouldBe null
        shownPart(200, 300, 100, 200) shouldBe null
        shownPart(250, 300, 100, 200) shouldBe null
    }

    @Test
    fun `a single instant stays where it lies within`() {
        shownPart(100, 100, 100, 200) shouldBe (100L to 100L)
        shownPart(200, 200, 100, 200) shouldBe null
    }
}
