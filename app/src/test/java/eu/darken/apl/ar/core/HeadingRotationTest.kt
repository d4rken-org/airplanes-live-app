package eu.darken.apl.ar.core

import eu.darken.apl.ar.core.DeviceOrientationProvider.Companion.rotateHeading
import eu.darken.apl.common.geo.Spherical
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class HeadingRotationTest : BaseTest() {

    /**
     * Row-major 4x4 device-to-world matrix (rows: world East, North, Up; columns: device X, Y, Z)
     * for a camera (device -Z) looking at [headingDeg] with [pitchDeg] above the horizon and [rollDeg] roll.
     */
    private fun cameraMatrix(headingDeg: Double, pitchDeg: Double = 0.0, rollDeg: Double = 0.0): FloatArray {
        val h = Math.toRadians(headingDeg)
        val p = Math.toRadians(pitchDeg)
        val r = Math.toRadians(rollDeg)
        val forward = doubleArrayOf(sin(h) * cos(p), cos(h) * cos(p), sin(p))
        val right0 = doubleArrayOf(cos(h), -sin(h), 0.0)
        val up0 = cross(right0, forward)
        val x = DoubleArray(3) { cos(r) * right0[it] + sin(r) * up0[it] }
        val y = DoubleArray(3) { -sin(r) * right0[it] + cos(r) * up0[it] }
        val z = DoubleArray(3) { -forward[it] }
        return floatArrayOf(
            x[0].toFloat(), y[0].toFloat(), z[0].toFloat(), 0f,
            x[1].toFloat(), y[1].toFloat(), z[1].toFloat(), 0f,
            x[2].toFloat(), y[2].toFloat(), z[2].toFloat(), 0f,
            0f, 0f, 0f, 1f,
        )
    }

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )

    private fun headingDeg(m: FloatArray): Double = Math.toDegrees(atan2(-m[2].toDouble(), -m[6].toDouble()))

    private fun pitchDeg(m: FloatArray): Double =
        Math.toDegrees(atan2(-m[10].toDouble(), sqrt((m[2] * m[2] + m[6] * m[6]).toDouble())))

    private fun rollDeg(m: FloatArray): Double = Math.toDegrees(atan2(m[8].toDouble(), m[9].toDouble()))

    private fun rad(deg: Double): Float = Math.toRadians(deg).toFloat()

    private fun circularDiffDeg(a: Double, b: Double): Double {
        val d = ((a - b) % 360.0 + 360.0) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }

    private fun Double.shouldBeHeading(expectedDeg: Double) {
        circularDiffDeg(this, expectedDeg) shouldBeLessThan TOLERANCE_DEG
    }

    @Test
    fun `camera matrix helper produces the requested angles`() {
        val m = cameraMatrix(headingDeg = 120.0, pitchDeg = 20.0, rollDeg = -10.0)
        headingDeg(m).shouldBeHeading(120.0)
        abs(pitchDeg(m) - 20.0) shouldBeLessThan TOLERANCE_DEG
        abs(rollDeg(m) - -10.0) shouldBeLessThan TOLERANCE_DEG
    }

    @Test
    fun `rotating by r turns heading h into h plus r`() {
        val headings = listOf(0.0, 45.0, 89.0, 170.0, -170.0, 270.0)
        val rotations = listOf(10.0, -10.0, 68.0, -68.0, 90.0, 150.0, -150.0)
        for (h in headings) {
            for (r in rotations) {
                val m = cameraMatrix(h, pitchDeg = 15.0, rollDeg = 5.0)
                rotateHeading(m, rad(r))
                headingDeg(m).shouldBeHeading(h + r)
            }
        }
    }

    @Test
    fun `gyro heading rotated by the north offset gives the compass heading`() {
        val gyro = 89.0
        val compass = 157.0
        val fusion = HeadingFusion()
        fusion.update(rad(gyro), rad(compass), 1_000_000_000L)

        val m = cameraMatrix(gyro, pitchDeg = 10.0)
        rotateHeading(m, fusion.smoothedOffsetRad)

        headingDeg(m).shouldBeHeading(compass)
    }

    @Test
    fun `north offset and then declination give the compass heading plus declination`() {
        val compassHeadings = listOf(0.0, 157.0, 200.0, -30.0)
        val gyroZeros = listOf(0.0, 68.0, -120.0, 179.0, 250.0)
        val declinations = listOf(3.5, -12.0, 25.0)
        for (compass in compassHeadings) {
            for (zero in gyroZeros) {
                for (declination in declinations) {
                    val gyro = compass - zero
                    val fusion = HeadingFusion()
                    fusion.update(rad(gyro), rad(compass), 1_000_000_000L)

                    val m = cameraMatrix(gyro, pitchDeg = -5.0, rollDeg = 3.0)
                    rotateHeading(m, fusion.smoothedOffsetRad)
                    rotateHeading(m, rad(declination))

                    headingDeg(m).shouldBeHeading(compass + declination)
                }
            }
        }
    }

    @Test
    fun `rotating a raw heading by filtered minus raw gives the filtered heading`() {
        val cases = listOf(10.0 to 20.0, 20.0 to 10.0, 175.0 to -175.0, -175.0 to 175.0, 90.0 to 90.0)
        for ((raw, filtered) in cases) {
            val m = cameraMatrix(raw, pitchDeg = 30.0)
            rotateHeading(m, rad(filtered) - rad(raw))
            headingDeg(m).shouldBeHeading(filtered)
        }
    }

    @Test
    fun `rotation leaves the world up row, pitch and roll unchanged`() {
        val m = cameraMatrix(headingDeg = 40.0, pitchDeg = 25.0, rollDeg = -15.0)
        val upBefore = m.copyOfRange(8, 11)
        val pitchBefore = pitchDeg(m)
        val rollBefore = rollDeg(m)

        rotateHeading(m, rad(68.0))

        m.copyOfRange(8, 11).toList() shouldBe upBefore.toList()
        abs(pitchDeg(m) - pitchBefore) shouldBeLessThan TOLERANCE_DEG
        abs(rollDeg(m) - rollBefore) shouldBeLessThan TOLERANCE_DEG
    }

    @Test
    fun `aircraft along the corrected heading projects to the screen centre`() {
        val gyro = 89.0
        val compass = 157.0
        val declination = 4.0
        val corrected = compass + declination

        val fusion = HeadingFusion()
        fusion.update(rad(gyro), rad(compass), 1_000_000_000L)
        val m = cameraMatrix(gyro)
        rotateHeading(m, fusion.smoothedOffsetRad)
        rotateHeading(m, rad(declination))

        val userLat = 48.137
        val userLon = 11.575
        val userAltM = 520.0
        val (acLat, acLon) = destination(userLat, userLon, corrected, 5_000.0)

        val result = ScreenProjection.project(
            userLat = userLat,
            userLon = userLon,
            userAltM = userAltM,
            acLat = acLat,
            acLon = acLon,
            acAltM = userAltM,
            rotationMatrix = m,
        )

        result.shouldNotBeNull()
        result.isVisible shouldBe true
        abs(result.screenXNorm - 0.5f) shouldBeLessThan 0.01f
        abs(result.screenYNorm - 0.5f) shouldBeLessThan 0.01f
    }

    private fun destination(lat: Double, lon: Double, bearingDeg: Double, distM: Double): Pair<Double, Double> {
        val lat1 = Math.toRadians(lat)
        val lon1 = Math.toRadians(lon)
        val brg = Math.toRadians(bearingDeg)
        val d = distM / Spherical.EARTH_RADIUS_M
        val lat2 = asin(sin(lat1) * cos(d) + cos(lat1) * sin(d) * cos(brg))
        val lon2 = lon1 + atan2(sin(brg) * sin(d) * cos(lat1), cos(d) - sin(lat1) * sin(lat2))
        return Math.toDegrees(lat2) to Math.toDegrees(lon2)
    }

    companion object {
        private const val TOLERANCE_DEG = 0.01
    }
}
