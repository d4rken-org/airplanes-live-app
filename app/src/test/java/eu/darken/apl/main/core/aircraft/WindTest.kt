package eu.darken.apl.main.core.aircraft

import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import kotlin.math.cos

class WindTest : BaseTest() {

    @Test
    fun `wind from ahead is a full headwind`() {
        headwindKnots(windFromDegrees = 90.0, windSpeedKnots = 40.0, trackDegrees = 90.0) shouldBe (40.0 plusOrMinus 1e-9)
    }

    @Test
    fun `wind from behind is a full tailwind`() {
        headwindKnots(windFromDegrees = 270.0, windSpeedKnots = 40.0, trackDegrees = 90.0) shouldBe (-40.0 plusOrMinus 1e-9)
    }

    @Test
    fun `wind from the side has no head or tail component`() {
        headwindKnots(windFromDegrees = 180.0, windSpeedKnots = 40.0, trackDegrees = 90.0) shouldBe (0.0 plusOrMinus 1e-9)
    }

    @Test
    fun `angles wrap around north`() {
        val expected = 40.0 * cos(Math.toRadians(20.0))

        headwindKnots(windFromDegrees = 10.0, windSpeedKnots = 40.0, trackDegrees = 350.0) shouldBe (expected plusOrMinus 1e-9)
        headwindKnots(windFromDegrees = 350.0, windSpeedKnots = 40.0, trackDegrees = 10.0) shouldBe (expected plusOrMinus 1e-9)
    }

    @Test
    fun `a quartering wind from behind is mostly tailwind`() {
        headwindKnots(windFromDegrees = 322.0, windSpeedKnots = 75.0, trackDegrees = 173.0) shouldBe (-64.3 plusOrMinus 0.05)
    }
}
