package eu.darken.apl.map.ui

import eu.darken.apl.map.ui.AxisLabel.Kind.DATE
import eu.darken.apl.map.ui.AxisLabel.Kind.TIME
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class StatsRangeAxisTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val berlin = ZoneId.of("Europe/Berlin")
    private val kolkata = ZoneId.of("Asia/Kolkata")

    private val cest = ZoneOffset.ofHours(2)
    private val cet = ZoneOffset.ofHours(1)

    private fun at(date: LocalDate, hour: Int, minute: Int, zone: ZoneId) =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun at(date: LocalDate, hour: Int, minute: Int, offset: ZoneOffset) =
        date.atTime(hour, minute).toInstant(offset).toEpochMilli()

    private fun times(date: LocalDate, zone: ZoneId, vararg hours: Int) =
        hours.map { AxisLabel(at(date, it, 0, zone), TIME) }

    @Test
    fun `a range across midnight dates the midnight, the times are local multiples of the step`() {
        val date = LocalDate.of(2026, 12, 10)
        val next = date.plusDays(1)

        rangeAxis(at(date, 21, 10, utc), at(next, 5, 0, utc), utc, stepMinutes = 120) shouldBe listOf(
            AxisLabel(at(date, 22, 0, utc), TIME),
            AxisLabel(at(next, 0, 0, utc), DATE),
            AxisLabel(at(next, 2, 0, utc), TIME),
            AxisLabel(at(next, 4, 0, utc), TIME),
        )
    }

    @Test
    fun `a range within one date has no date label`() {
        val date = LocalDate.of(2026, 12, 10)

        val labels = rangeAxis(at(date, 9, 55, utc), at(date, 10, 35, utc), utc, stepMinutes = 15)

        labels shouldBe listOf(
            AxisLabel(at(date, 10, 0, utc), TIME),
            AxisLabel(at(date, 10, 15, utc), TIME),
            AxisLabel(at(date, 10, 30, utc), TIME),
        )
        labels.map { it.kind } shouldNotContain DATE
    }

    @Test
    fun `the range's end is not a tick, its start is`() {
        val date = LocalDate.of(2026, 12, 10)
        val next = date.plusDays(1)

        rangeAxis(at(date, 22, 0, utc), at(next, 0, 0, utc), utc, stepMinutes = 120) shouldBe listOf(
            AxisLabel(at(date, 22, 0, utc), TIME),
        )
    }

    // Spring forward in Berlin, 2026-03-29: 02:00 CET becomes 03:00 CEST, a 23 h day

    private val springDay = LocalDate.of(2026, 3, 29)
    private val springStart = at(springDay.minusDays(1), 22, 0, berlin)
    private val springEnd = at(springDay.plusDays(1), 1, 0, berlin)

    @Test
    fun `the spring day at 2 h skips 02, and its next midnight is a tick`() {
        val labels = rangeAxis(springStart, springEnd, berlin, stepMinutes = 120)

        labels shouldBe listOf(AxisLabel(springStart, TIME), AxisLabel(at(springDay, 0, 0, cet), DATE)) +
            times(springDay, berlin, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22) +
            AxisLabel(at(springDay.plusDays(1), 0, 0, cest), DATE)
        (labels.last().time - labels[1].time) shouldBe 23 * 3_600_000L
    }

    @Test
    fun `the spring day at 3 h has 03 CEST and its next midnight`() {
        val labels = rangeAxis(springStart, springEnd, berlin, stepMinutes = 180)

        labels shouldBe listOf(AxisLabel(at(springDay, 0, 0, cet), DATE)) +
            times(springDay, berlin, 3, 6, 9, 12, 15, 18, 21) +
            AxisLabel(at(springDay.plusDays(1), 0, 0, cest), DATE)
        labels[1].time shouldBe at(springDay, 3, 0, cest)
    }

    @Test
    fun `the spring day at 6 h has 06, 12, 18 and its next midnight`() {
        rangeAxis(springStart, springEnd, berlin, stepMinutes = 360) shouldBe
            listOf(AxisLabel(at(springDay, 0, 0, cet), DATE)) +
            times(springDay, berlin, 6, 12, 18) +
            AxisLabel(at(springDay.plusDays(1), 0, 0, cest), DATE)
    }

    // Fall back in Berlin, 2026-10-25: 03:00 CEST becomes 02:00 CET, 02:00 to 03:00 repeats, a 25 h day

    private val fallDay = LocalDate.of(2026, 10, 25)
    private val fallStart = at(fallDay.minusDays(1), 23, 0, berlin)
    private val fallEnd = at(fallDay.plusDays(1), 0, 30, berlin)

    @Test
    fun `the fall day at 2 h has 02 twice, at each of its instants, and its next midnight`() {
        val labels = rangeAxis(fallStart, fallEnd, berlin, stepMinutes = 120)

        labels shouldBe listOf(
            AxisLabel(at(fallDay, 0, 0, cest), DATE),
            AxisLabel(at(fallDay, 2, 0, cest), TIME),
            AxisLabel(at(fallDay, 2, 0, cet), TIME),
        ) + times(fallDay, berlin, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22) +
            AxisLabel(at(fallDay.plusDays(1), 0, 0, cet), DATE)
        (labels.last().time - labels.first().time) shouldBe 25 * 3_600_000L
    }

    @Test
    fun `the fall day at 3 h has 03 once and its next midnight`() {
        rangeAxis(fallStart, fallEnd, berlin, stepMinutes = 180) shouldBe
            listOf(AxisLabel(at(fallDay, 0, 0, cest), DATE)) +
            times(fallDay, berlin, 3, 6, 9, 12, 15, 18, 21) +
            AxisLabel(at(fallDay.plusDays(1), 0, 0, cet), DATE)
    }

    @Test
    fun `the fall day at 6 h has 06, 12, 18 and its next midnight`() {
        rangeAxis(fallStart, fallEnd, berlin, stepMinutes = 360) shouldBe
            listOf(AxisLabel(at(fallDay, 0, 0, cest), DATE)) +
            times(fallDay, berlin, 6, 12, 18) +
            AxisLabel(at(fallDay.plusDays(1), 0, 0, cet), DATE)
    }

    @Test
    fun `in a half-hour offset zone the ticks are local multiples, not UTC ones`() {
        val date = LocalDate.of(2026, 12, 10)
        val start = at(date.minusDays(1), 23, 0, kolkata)
        val end = at(date, 5, 0, kolkata)

        rangeAxis(start, end, kolkata, stepMinutes = 120) shouldBe listOf(
            AxisLabel(LocalDateTime.of(2026, 12, 9, 18, 30).toInstant(ZoneOffset.UTC).toEpochMilli(), DATE),
            AxisLabel(LocalDateTime.of(2026, 12, 9, 20, 30).toInstant(ZoneOffset.UTC).toEpochMilli(), TIME),
            AxisLabel(LocalDateTime.of(2026, 12, 9, 22, 30).toInstant(ZoneOffset.UTC).toEpochMilli(), TIME),
        )
    }

    // Step

    @Test
    fun `the step is the shortest at which the times don't touch`() {
        val day = 24 * 3_600_000L
        // 240 px over a day: 1 h is 10 px, 2 h 20 px, 3 h 30 px
        rangeAxisStepMinutes(day, width = 240f, labelWidth = 19f) shouldBe 120L
        rangeAxisStepMinutes(day, width = 240f, labelWidth = 25f) shouldBe 180L
        rangeAxisStepMinutes(3_600_000L, width = 1_000f, labelWidth = 50f) shouldBe 5L
    }

    @Test
    fun `where no step fits it is the longest`() {
        rangeAxisStepMinutes(24 * 3_600_000L, width = 240f, labelWidth = 500f) shouldBe 720L
    }

    // Placement

    private fun slot(anchor: Float, width: Float, kind: AxisLabel.Kind) = AxisSlot(anchor, width, kind)

    @Test
    fun `a date label wins over a time before it that it would touch`() {
        val slots = listOf(
            slot(40f, 30f, TIME), // 25 to 55
            slot(60f, 40f, DATE), // 40 to 80
            slot(120f, 30f, TIME), // 105 to 135
        )

        placeRangeAxisLabels(slots, available = 200f, gap = 4f) shouldBe listOf(null, 40f, 105f)
    }

    @Test
    fun `times touching each other keep the first, edges clamp`() {
        val slots = listOf(
            slot(0f, 30f, TIME), // 0 to 30
            slot(20f, 30f, TIME), // 5 to 35, over the one before
            slot(100f, 30f, TIME), // 70 to 100
        )

        placeRangeAxisLabels(slots, available = 100f, gap = 4f) shouldBe listOf(0f, null, 70f)
    }

    @Test
    fun `a time exactly the gap from a date is drawn`() {
        val slots = listOf(
            slot(50f, 20f, DATE), // 40 to 60
            slot(74f, 20f, TIME), // 64 to 84
        )

        placeRangeAxisLabels(slots, available = 200f, gap = 4f) shouldBe listOf(40f, 64f)
    }
}
