package eu.darken.apl.watch.core.alerts

import android.content.Context
import android.graphics.Bitmap
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.planespotters.coil.AircraftThumbnailQuery
import eu.darken.apl.common.planespotters.coil.PlanespottersImage
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.Registration
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class WatchAlertPhoto(
    val bitmap: Bitmap,
    val author: String,
)

interface WatchAlertPhotoLoader {
    /** Throws when the lookup fails. Null when there is no photo to show, or no photographer to credit. */
    suspend fun load(hex: AircraftHex, registration: Registration?): WatchAlertPhoto?
}

class PlanespottersAlertPhotoLoader @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dispatcherProvider: DispatcherProvider,
) : WatchAlertPhotoLoader {

    override suspend fun load(hex: AircraftHex, registration: Registration?): WatchAlertPhoto? =
        withContext(dispatcherProvider.IO) {
            val request = ImageRequest.Builder(context)
                .data(AircraftThumbnailQuery(hex = hex, registration = registration, large = true))
                .build()
            val result = when (val result = context.imageLoader.execute(request)) {
                is ErrorResult -> throw result.throwable
                is SuccessResult -> result
            }
            val image = result.image.asDrawable(context.resources) as? PlanespottersImage ?: return@withContext null
            image.toAlertPhoto()
        }
}

internal fun PlanespottersImage.toAlertPhoto(): WatchAlertPhoto? {
    // Without a photo the result is a placeholder, and that has no author
    val author = meta.author ?: return null
    val bitmap = raw ?: return null
    return WatchAlertPhoto(bitmap = bitmap, author = author)
}
