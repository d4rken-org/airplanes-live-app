package eu.darken.apl.map.ui

import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class ReplayLegsTest : BaseTest() {

    private val leg = MapOptions.ReplayLeg(
        hex = "3C6444",
        revision = "r1",
        firstAt = 1_000L,
        lastAt = 4_000L,
        pointCount = 4,
        departureAt = 900L,
    )

    private fun point(at: Long, onGround: Boolean? = false) = TrailPoint(50.0, 8.0, 35_000.0, at, onGround)

    private val flight = listOf(point(1_000), point(2_000), point(3_000), point(4_000))

    @Test
    fun `the row's count, first and last time match`() {
        legMatches(flight, leg) shouldBe true
    }

    @Test
    fun `positions on the ground don't count, unknown ones do`() {
        val points = listOf(
            point(500, onGround = true),
            point(1_000, onGround = null),
            point(2_000),
            point(2_500, onGround = true),
            point(3_000, onGround = null),
            point(4_000),
            point(4_500, onGround = true),
        )

        legMatches(points, leg) shouldBe true
        legMatches(points.map { it.copy(onGround = false) }, leg) shouldBe false
    }

    @Test
    fun `another count doesn't match`() {
        legMatches(flight - point(3_000), leg) shouldBe false
        legMatches(flight + point(3_500), leg) shouldBe false
    }

    @Test
    fun `another first or last time doesn't match`() {
        legMatches(listOf(point(1_001), point(2_000), point(3_000), point(4_000)), leg) shouldBe false
        legMatches(listOf(point(1_000), point(2_000), point(3_000), point(3_999)), leg) shouldBe false
    }

    @Test
    fun `no positions don't match, also for a flight of none`() {
        legMatches(emptyList(), leg) shouldBe false
        legMatches(emptyList(), leg.copy(pointCount = 0)) shouldBe false
        legMatches(listOf(point(1_000, onGround = true), point(4_000, onGround = true)), leg) shouldBe false
    }
}
