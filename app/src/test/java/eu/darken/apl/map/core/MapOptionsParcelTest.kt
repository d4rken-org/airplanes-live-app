package eu.darken.apl.map.core

import android.os.Parcel
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class MapOptionsParcelTest {

    @Test
    fun `a flight row's replay survives a parcel`() {
        val options = MapOptions.focus("3C6444").copy(
            replayLeg = MapOptions.ReplayLeg(
                hex = "3C6444",
                revision = "r7",
                firstAt = 1_793_062_860_000L,
                lastAt = 1_793_066_400_000L,
                pointCount = 118,
                departureAt = 1_793_062_800_000L,
            )
        )

        roundTrip(options) shouldBe options
    }

    private fun roundTrip(options: MapOptions): MapOptions? {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeParcelable(options, 0)
            parcel.setDataPosition(0)
            @Suppress("DEPRECATION")
            parcel.readParcelable<MapOptions>(MapOptions::class.java.classLoader)
        } finally {
            parcel.recycle()
        }
    }
}
