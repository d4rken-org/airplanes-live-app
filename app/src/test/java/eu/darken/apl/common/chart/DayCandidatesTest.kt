package eu.darken.apl.common.chart

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class DayCandidatesTest : BaseTest() {

    private fun candidates(start: String, end: String, zone: ZoneId = ZoneOffset.UTC) =
        dayStartCandidates(Instant.parse(start), Instant.parse(end), zone)

    @Test
    fun `two or more Mondays give only the Mondays`() {
        // Mondays 2026-10-26 and 2026-11-02
        candidates("2026-10-25T12:00:00Z", "2026-11-04T12:00:00Z") shouldBe listOf(12.0, 180.0)
    }

    @Test
    fun `a single Monday gives every day`() {
        candidates("2026-10-30T12:00:00Z", "2026-11-04T06:00:00Z") shouldBe listOf(12.0, 36.0, 60.0, 84.0, 108.0)
    }

    @Test
    fun `a window without a midnight gives nothing`() {
        candidates("2026-11-04T10:00:00Z", "2026-11-04T13:00:00Z").shouldBeEmpty()
    }

    @Test
    fun `a window starting at a local Monday midnight includes it`() {
        candidates(
            start = "2026-11-01T23:00:00Z",
            end = "2026-11-03T23:00:00Z",
            zone = ZoneId.of("Europe/Berlin"),
        ) shouldBe listOf(0.0, 24.0, 48.0)
    }

    @Test
    fun `the day the clocks go back is 25 hours long`() {
        candidates(
            start = "2026-10-24T12:00:00Z",
            end = "2026-10-26T12:00:00Z",
            zone = ZoneId.of("Europe/Berlin"),
        ) shouldBe listOf(10.0, 35.0)
    }

    @Test
    fun `half-hour zones give fractional positions`() {
        candidates(
            start = "2026-11-03T12:00:00Z",
            end = "2026-11-04T12:00:00Z",
            zone = ZoneId.of("Asia/Kolkata"),
        ) shouldBe listOf(6.5)
    }
}
