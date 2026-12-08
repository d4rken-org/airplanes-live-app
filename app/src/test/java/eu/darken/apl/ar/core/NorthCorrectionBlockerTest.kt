package eu.darken.apl.ar.core

import android.hardware.SensorManager
import eu.darken.apl.ar.core.DeviceOrientationProvider.Companion.northCorrectionBlocker
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class NorthCorrectionBlockerTest : BaseTest() {

    private val tilted = 0.5f

    @Test
    fun `runs with medium or high compass accuracy while the phone is tilted`() {
        northCorrectionBlocker(true, SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM, tilted) shouldBe null
        northCorrectionBlocker(true, SensorManager.SENSOR_STATUS_ACCURACY_HIGH, tilted) shouldBe null
        northCorrectionBlocker(true, SensorManager.SENSOR_STATUS_ACCURACY_HIGH, 0.96f) shouldBe null
    }

    @Test
    fun `pauses on low compass accuracy`() {
        northCorrectionBlocker(true, SensorManager.SENSOR_STATUS_ACCURACY_LOW, tilted) shouldBe "compass accuracy LOW"
        northCorrectionBlocker(true, SensorManager.SENSOR_STATUS_UNRELIABLE, tilted) shouldBe
            "compass accuracy UNRELIABLE"
    }

    @Test
    fun `pauses while the phone lies flat, screen up or down`() {
        northCorrectionBlocker(true, SensorManager.SENSOR_STATUS_ACCURACY_HIGH, 0.99f) shouldBe "phone lying flat"
        northCorrectionBlocker(true, SensorManager.SENSOR_STATUS_ACCURACY_HIGH, -0.99f) shouldBe "phone lying flat"
    }

    @Test
    fun `pauses until the gyro has delivered a sample`() {
        northCorrectionBlocker(false, SensorManager.SENSOR_STATUS_ACCURACY_HIGH, tilted) shouldBe "no gyro sample yet"
    }
}
