package eu.darken.apl.watch.core.alerts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.fetch.Fetcher
import eu.darken.apl.common.planespotters.PlanespottersMeta
import eu.darken.apl.common.planespotters.coil.AircraftThumbnailQuery
import eu.darken.apl.common.planespotters.coil.PlanespottersImage
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.coroutine.TestDispatcherProvider
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchAlertPhotoLoaderTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun meta(author: String?) = PlanespottersMeta(
        hex = "3C65A3",
        author = author,
        link = "https://www.planespotters.net",
    )

    private fun bitmap() = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

    @OptIn(DelicateCoilApi::class)
    @After
    fun resetImageLoader() {
        SingletonImageLoader.reset()
    }

    @Test
    fun `the placeholder for a missing photo gives no photo`() {
        PlanespottersImage(ColorDrawable(Color.GRAY), meta(author = null)).toAlertPhoto().shouldBeNull()
    }

    @Test
    fun `a photo without an author gives no photo`() {
        PlanespottersImage(BitmapDrawable(context.resources, bitmap()), meta(author = null)).toAlertPhoto().shouldBeNull()
    }

    @Test
    fun `a photo with an author gives its bitmap and credit`() {
        val bitmap = bitmap()

        PlanespottersImage(BitmapDrawable(context.resources, bitmap), meta(author = "Jane Doe")).toAlertPhoto() shouldBe
                WatchAlertPhoto(bitmap, "Jane Doe")
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun `a failed photo request fails the load`() {
        val unreachable = Fetcher.Factory<AircraftThumbnailQuery> { _, _, _ ->
            Fetcher { throw IOException("unreachable") }
        }
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(context).components { add(unreachable) }.build()
        )
        val loader = PlanespottersAlertPhotoLoader(context, TestDispatcherProvider())

        shouldThrow<IOException> {
            runBlocking { loader.load("3C65A3", "D-AIBL") }
        }.message shouldBe "unreachable"
    }
}
