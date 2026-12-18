package eu.darken.apl.map.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.map.core.MapAircraftProvider
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class PinnedTruncatedTextTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun text(requested: Int, pinned: Int) =
        pinnedTruncatedText(context.resources, NativeMapEvents.PinnedTruncated(requested = requested, pinned = pinned))

    private val limit = MapAircraftProvider.MAX_PINNED

    @Test
    fun `none of the requested aircraft pinned`() {
        text(requested = 2, pinned = 0) shouldBe "0 of 2 requested aircraft are pinned. You can pin up to $limit."
    }

    @Test
    fun `some of the requested aircraft pinned`() {
        text(requested = 3, pinned = 1) shouldBe "1 of 3 requested aircraft are pinned. You can pin up to $limit."
    }

    @Test
    fun `more requested than can be pinned at all`() {
        text(requested = 101, pinned = 100) shouldBe "100 of 101 requested aircraft are pinned. You can pin up to $limit."
    }
}
