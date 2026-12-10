package eu.darken.apl.map.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34], fontScale = 2f)
class MapScalesConverterTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `system font scale reaches the production converter`() {
        val scales = mapScales(text = 1f, icon = 1f, resources = context.resources)

        scales.fontScale shouldBe 2f
        scales.textSize(10f) shouldBe (20f plusOrMinus 0.01f)
    }

    @Test
    fun `large text grows less than the font scale on Android 14`() {
        val scales = mapScales(text = 1f, icon = 1f, resources = context.resources)

        scales.textSize(24f) shouldBeLessThan 48f
    }

    @Test
    fun `text factor applies on top of the converter`() {
        val scales = mapScales(text = 1.5f, icon = 1f, resources = context.resources)

        scales.textSize(10f) shouldBe (30f plusOrMinus 0.01f)
    }
}
