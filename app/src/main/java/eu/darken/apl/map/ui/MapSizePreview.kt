package eu.darken.apl.map.ui

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import eu.darken.apl.R
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.text
import eu.darken.apl.map.core.AircraftShapes
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapLabelText
import eu.darken.apl.map.core.MapPlane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private val TAG = logTag("Map", "SizePreview")

/**
 * A still map at Frankfurt airport with a few aircraft, drawn by the real map's layer and size code.
 *
 * [textScale] and [iconScale] are the factors of [MapScales]. Without [shapes] every aircraft gets the generic icon.
 */
@Composable
internal fun MapSizePreview(
    textScale: Float,
    iconScale: Float,
    styleUrl: String,
    shapes: AircraftShapes?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current.density

    val mapView = remember {
        initMapLibre(context)
        // A SurfaceView ignores the rounded clip and draws over the scrolling list
        val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true)
        MapView(context, options).apply { onCreate(null) }
    }

    val shapeImages by produceState<ShapeImages?>(null, shapes, density) {
        value = shapes?.let { withContext(Dispatchers.Default) { renderShapeImages(it, density) } }
    }
    val genericReach = remember(context, density) { aircraftIcon(context).farthestOpaqueDp(density) }
    val reach = remember(shapes, shapeImages, genericReach) {
        val rendered = shapeImages
        if (shapes != null && rendered != null) {
            HaloReach(genericReach, rendered.farthestDp, shapes.maxScale())
        } else {
            HaloReach(genericReach)
        }
    }
    val currentReach by rememberUpdatedState(reach)
    val scales = rememberMapScales(textScale, iconScale)
    val currentScales by rememberUpdatedState(scales)
    val formatter = LocalUnitFormatter.current
    val configuration = LocalConfiguration.current
    val labels = remember(formatter, context, configuration) {
        val resources = context.resources
        MapLabelText(
            fields = MapLabelFields(callsign = true),
            altitudeText = { formatter.altitude(it).text(resources) },
            groundText = resources.getString(R.string.units_altitude_ground_label),
            speedText = { formatter.speed(it.toDouble()).text(resources) },
        )
    }

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    // Only a style that finished loading and carries our layers accepts updates
    var style by remember { mutableStateOf<Style?>(null) }
    var loadedStyleUrl by remember { mutableStateOf<String?>(null) }
    val baseMapSizes = remember { BaseMapSizes() }
    val flagImages = remember(density) { FlagImages(density) }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> {}
            }
        }
        val memory = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) {}

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = mapView.onLowMemory()

            override fun onTrimMemory(level: Int) {}
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        context.registerComponentCallbacks(memory)
        onDispose {
            context.unregisterComponentCallbacks(memory)
            lifecycleOwner.lifecycle.removeObserver(observer)
            val current = lifecycleOwner.lifecycle.currentState
            if (current.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (current.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        val loaded = suspendCancellableCoroutine { cont -> mapView.getMapAsync { cont.resume(it) } }
        loaded.uiSettings.apply {
            setAllGesturesEnabled(false)
            isCompassEnabled = false
            isLogoEnabled = false
            val margin = (ATTRIBUTION_MARGIN_DP * density).roundToInt()
            setAttributionMargins(margin, margin, margin, margin)
        }
        loaded.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(PREVIEW_LAT, PREVIEW_LON), PREVIEW_ZOOM))
        map = loaded
    }

    LaunchedEffect(map, styleUrl) {
        val target = map ?: return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (loadedStyleUrl == styleUrl && style?.isFullyLoaded == true) return@repeatOnLifecycle
            style = null
            loadedStyleUrl = null
            while (true) {
                val loaded = loadStyle(mapView, target, styleUrl)
                if (loaded != null) {
                    installLayers(context, loaded, currentReach, currentScales)
                    style = loaded
                    loadedStyleUrl = styleUrl
                    break
                }
                log(TAG) { "Style failed to load, retrying" }
                delay(STYLE_RETRY_DELAY)
            }
        }
    }

    LaunchedEffect(style, reach, scales) {
        val current = style ?: return@LaunchedEffect
        if (!current.isFullyLoaded) return@LaunchedEffect
        current.applyScales(reach, scales)
        current.applyBaseMapScales(scales, baseMapSizes)
    }

    LaunchedEffect(style, shapes, shapeImages, labels) {
        val current = style ?: return@LaunchedEffect
        val rendered = shapeImages
        val drawn = if (shapes != null && rendered != null) {
            current.addImages(HashMap(rendered.images), true)
            DrawnShapes(shapes, rendered.images.keys)
        } else {
            null
        }
        val flagPx = flagImagePx(currentScales.textSize(LABEL_SIZE), density, 1f)
        val result = trafficFeatures(PREVIEW_PLANES, drawn, labels, flagPx, flagImages)
        flagImages.addTo(current, result.flags)
        current.getSourceAs<GeoJsonSource>(SOURCE_TRAFFIC)?.setGeoJson(result.features)
    }

    val description = stringResource(R.string.map_settings_size_preview_description)
    AndroidView(
        factory = { mapView },
        modifier = modifier.semantics { contentDescription = description },
    )
}

private const val PREVIEW_LAT = 50.037
private const val PREVIEW_LON = 8.562
private const val PREVIEW_ZOOM = 10.5

private val PREVIEW_PLANES = listOf(
    MapPlane(
        hex = "3c4b2a",
        latitude = 50.046,
        longitude = 8.505,
        trackDegrees = 250f,
        altitudeFt = 4000,
        groundSpeedKnots = 190,
        onGround = false,
        callsign = "DLH4AB",
        squawk = null,
        aircraftType = "A320",
        category = "A3",
        military = false,
        opacity = 1f,
        bearingDegrees = 250f,
    ),
    MapPlane(
        hex = "3d2b1e",
        latitude = 50.018,
        longitude = 8.600,
        trackDegrees = 70f,
        altitudeFt = 2000,
        groundSpeedKnots = 95,
        onGround = false,
        callsign = "DEABC",
        squawk = null,
        aircraftType = "C172",
        category = "A1",
        military = false,
        opacity = 1f,
        bearingDegrees = 70f,
    ),
    MapPlane(
        hex = "896180",
        latitude = 50.058,
        longitude = 8.625,
        trackDegrees = 250f,
        altitudeFt = 9000,
        groundSpeedKnots = 250,
        onGround = false,
        callsign = "UAE45",
        squawk = null,
        aircraftType = "B77W",
        category = "A5",
        military = false,
        opacity = 1f,
        bearingDegrees = 250f,
    ),
)
