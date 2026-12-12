package eu.darken.apl.map.ui

import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.ReplayOthers
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** The features the others' layers filter and colour by. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ReplayOthersFeaturesTest {

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 10, 14)

    // Altitudes in the middle of two different bands
    private val bandA = 1_000.0
    private val bandB = 5_000.0

    private fun at(hour: Int, minute: Int): Long =
        LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(utc).toInstant().toEpochMilli()

    /** One point a minute from [start], one edge per entry of [bands], each ending at that altitude. */
    private fun banded(start: Long, bands: List<Double?>, lat: Double = 50.0) =
        (listOf(bands.first()) + bands).mapIndexed { i, altitude -> TrailPoint(lat + 0.01 * i, 8.0, altitude, start + i * 60_000L) }

    /** Northbound at 450 kt, one point a minute from [start]. */
    private fun flying(start: Long, lat: Double, count: Int = 3) =
        (0 until count).map { TrailPoint(lat + 0.125 * it, 8.0, 35_000.0, start + it * 60_000L) }

    private fun timeline(points: List<TrailPoint>) = HistoryTimeline(
        AircraftHistoryTracks.Track(points, 300_000L, at(0, 0), at(0, 0) + 86_400_000L),
        utc,
    )

    /** The only hour of AAAAAA drawn from [points], in one colour per line. */
    private fun oneColourHour(points: List<TrailPoint>): ReplayOthers.HourPart {
        val drawing = ReplayOthers(lineLimit = 0).build(mapOf("AAAAAA" to timeline(points)), date)
        drawing.policy.oneColour shouldBe true
        return drawing.parts.single().hours.single()
    }

    @Test
    fun `a one-colour line carries its hex, no gap and the band most of its run carries`() {
        val line = othersFeaturesOf(oneColourHour(banded(at(10, 0), listOf(bandA, bandB, bandB)))).lines.single()

        line.getStringProperty(PROP_HEX) shouldBe "AAAAAA"
        line.getBooleanProperty(PROP_GAP) shouldBe false
        line.getNumberProperty(PROP_ALTITUDE).toDouble() shouldBe bandB
    }

    @Test
    fun `a one-colour line of mostly unknown altitude has no altitude`() {
        val line = othersFeaturesOf(oneColourHour(banded(at(10, 0), listOf(null, bandA, null)))).lines.single()

        line.getBooleanProperty(PROP_GAP) shouldBe false
        line.hasProperty(PROP_ALTITUDE) shouldBe false
    }

    @Test
    fun `a reception gap is a gap line`() {
        val hour = ReplayOthers().build(mapOf("AAAAAA" to timeline(flying(at(10, 0), 50.0) + flying(at(10, 32), 54.0))), date)
            .parts.single().hours.single()

        val gaps = othersFeaturesOf(hour).lines.filter { it.getBooleanProperty(PROP_GAP) }

        gaps.single().getStringProperty(PROP_HEX) shouldBe "AAAAAA"
        gaps.single().hasProperty(PROP_ALTITUDE) shouldBe false
    }
}
