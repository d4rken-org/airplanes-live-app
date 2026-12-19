package eu.darken.apl.map.ui

import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import androidx.appcompat.content.res.AppCompatResources
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import eu.darken.apl.R
import eu.darken.apl.airport.core.AirportTarget
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.text
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.AircraftShapes
import eu.darken.apl.map.core.HistoryProgress
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapLabelText
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.core.MapPlane
import eu.darken.apl.map.core.MapViewport
import eu.darken.apl.map.core.MapWatches
import eu.darken.apl.map.core.PredictedLine
import eu.darken.apl.map.core.SelectedMotion
import eu.darken.apl.map.core.TrailGap
import eu.darken.apl.map.core.overlay.OverlayLayers
import eu.darken.apl.map.core.overlay.OverlayOp
import eu.darken.apl.map.core.overlay.OverlaySpec
import eu.darken.apl.map.core.overlay.OverlayTileClient
import eu.darken.apl.map.core.tileAirportRef
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.watch.core.WatchId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.Source
import org.maplibre.android.style.sources.TileSet
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val TAG = logTag("Map", "Native", "View")

/**
 * Commands for the map that come from outside it. Zoom levels are on tar1090's scale, MapLibre's
 * 512 px tiles put the same view one zoom level lower.
 */
@Stable
class NativeMapController {
    private var ready: MapLibreMap? by mutableStateOf(null)

    // A command sent while the map is still loading applies once it is ready, only the newest counts
    private var pending: ((MapLibreMap) -> Unit)? = null

    private var moveGeneration = 0

    /** While a move of this controller's own is under way, following leaves the camera to it. */
    internal var animating by mutableStateOf(false)
        private set

    internal var map: MapLibreMap?
        get() = ready
        set(value) {
            // Another map never reports the end of this one's move
            moveGeneration++
            animating = false
            ready = value
            if (value != null) pending?.invoke(value)
            pending = null
        }

    private fun run(command: (MapLibreMap) -> Unit) {
        val current = ready
        if (current != null) command(current) else pending = command
    }

    /**
     * With [bottomInset] the position lands in the middle of the map above that many pixels at its bottom, with
     * [zoomAtLeast] a map zoomed in further keeps its zoom.
     */
    fun moveTo(
        camera: MapOptions.Camera,
        keepZoom: Boolean = false,
        bottomInset: Int = 0,
        zoomAtLeast: Boolean = false,
    ) = run { map ->
        val requested = camera.zoom.toMapLibreZoom()
        val zoom = if (zoomAtLeast) max(requested, map.cameraPosition.zoom) else requested
        // How far the inset reaches depends on the zoom the map ends at
        val zoomIn = if (keepZoom) 0.0 else zoom.coerceIn(map.minZoomLevel, map.maxZoomLevel) - map.cameraPosition.zoom
        val target = if (bottomInset > 0) {
            map.followCenter(camera.lat, camera.lon, bottomInset, zoomIn)
        } else {
            LatLng(camera.lat, camera.lon)
        }
        val update = if (keepZoom) {
            CameraUpdateFactory.newLatLng(target)
        } else {
            CameraUpdateFactory.newLatLngZoom(target, zoom)
        }
        map.animate(update)
    }

    /** Where the map is now, null while it isn't ready. */
    fun camera(): MapOptions.Camera? {
        val position = ready?.cameraPosition ?: return null
        val target = position.target ?: return null
        return MapOptions.Camera(target.latitude, MapViewport.normalizeLongitude(target.longitude), position.zoom.toTar1090Zoom())
    }

    /** [padding] keeps the bounds clear of what covers the map's edges. */
    fun fitBounds(south: Double, west: Double, north: Double, east: Double, padding: Padding) = run { map ->
        // A single point has no extent to fit, a small area around it lands at about the focus zoom
        val margin = if (south == north && west == east) POINT_MARGIN_DEG else 0.0
        // An east past 180 is kept as given, it spans the antimeridian in one piece
        val bounds = LatLngBounds.from(
            (north + margin).coerceAtMost(90.0),
            east + margin,
            (south - margin).coerceAtLeast(-90.0),
            west - margin,
        )
        map.animate(CameraUpdateFactory.newLatLngBounds(bounds, padding.left, padding.top, padding.right, padding.bottom))
    }

    private fun MapLibreMap.animate(update: CameraUpdate) {
        val generation = ++moveGeneration
        animating = true
        // Reported after a newer move started, too, so only the newest one ends it
        val ended: () -> Unit = { if (generation == moveGeneration) animating = false }
        animateCamera(update, object : MapLibreMap.CancelableCallback {
            override fun onCancel() = ended()
            override fun onFinish() = ended()
        })
    }

    data class Padding(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        constructor(all: Int) : this(all, all, all, all)
    }

    companion object {
        private const val POINT_MARGIN_DEG = 0.05
    }
}

internal fun Double.toMapLibreZoom(): Double = this - 1.0
internal fun Double.toTar1090Zoom(): Double = this + 1.0

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface NativeMapEntryPoint {
    fun overlayTileClient(): OverlayTileClient
}

/** Call before creating a [MapView]. */
internal fun initMapLibre(context: Context) {
    MapLibre.getInstance(context.applicationContext)
    // Not earlier: MapLibre Android 13.6.1, HttpRequestImpl's static init reads MapLibre's application context
    EntryPointAccessors.fromApplication(context.applicationContext, NativeMapEntryPoint::class.java)
        .overlayTileClient()
        .install()
}

@Composable
internal fun NativeMapView(
    controller: NativeMapController,
    styleUrl: String,
    startCamera: MapOptions.Camera,
    frames: Flow<MapAircraftProvider.Frame>,
    shapes: AircraftShapes?,
    labelFields: MapLabelFields,
    militaryHighlight: Boolean,
    /** The factors of [MapScales]. */
    textScale: Float,
    iconScale: Float,
    radarOpacity: Float,
    /** Null draws no watch badges. */
    watches: MapWatches?,
    pinned: List<AircraftHex>,
    follow: Boolean,
    /** The pixels at the map's bottom that following keeps the aircraft above, read on every move. */
    followInset: () -> Int,
    myLocation: Pair<Double, Double>?,
    lastSeen: NativeMapViewModel.LastSeenMark?,
    /** Drawn from the selected aircraft while its live position is shown and its hex matches. */
    predictedLine: PredictedLine?,
    airport: AirportTarget?,
    /** The areas of location watches. */
    zones: List<WatchZone>,
    area: AreaCircle?,
    /** Drawn below everything of the app's own, in this order. */
    overlays: List<OverlaySpec>,
    onCameraIdle: (MapViewport, MapOptions.Camera) -> Unit,
    onAircraftTapped: (String) -> Unit,
    onAirportTapped: (AirportTarget) -> Unit,
    /** The watch whose area center or label was tapped. */
    onWatchZoneTapped: (WatchId) -> Unit,
    onMapTapped: () -> Unit,
    /** [zone] is the watch whose area center was pressed. */
    onMapLongPressed: (latitude: Double, longitude: Double, zone: WatchId?) -> Unit,
    /**
     * The attributions (HTML) of the base map's sources, then of the overlays', for the style loaded from [styleUrl].
     * Null and empty while no style is in use, which is also where it starts. Called again only on a change.
     */
    onCreditsChanged: (styleUrl: String?, credits: List<String>) -> Unit,
    /** When a touch on the map starts, before MapLibre handles it. */
    onMapTouched: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val mapView = remember {
        initMapLibre(context)
        MapView(context).apply { onCreate(null) }
    }

    val currentOnCameraIdle by rememberUpdatedState(onCameraIdle)
    val currentOnAircraftTapped by rememberUpdatedState(onAircraftTapped)
    val currentOnAirportTapped by rememberUpdatedState(onAirportTapped)
    val currentOnWatchZoneTapped by rememberUpdatedState(onWatchZoneTapped)
    val currentAirport by rememberUpdatedState(airport)
    val currentOnMapTapped by rememberUpdatedState(onMapTapped)
    val currentOnMapLongPressed by rememberUpdatedState(onMapLongPressed)
    val currentOnCreditsChanged by rememberUpdatedState(onCreditsChanged)
    val currentOnMapTouched by rememberUpdatedState(onMapTouched)
    val currentFollow by rememberUpdatedState(follow)
    val currentPredictedLine by rememberUpdatedState(predictedLine)
    val currentFollowInset by rememberUpdatedState(followInset)
    val currentMilitaryHighlight by rememberUpdatedState(militaryHighlight)
    val currentWatches by rememberUpdatedState(watches)
    val formatter = LocalUnitFormatter.current
    val configuration = LocalConfiguration.current
    val labelText = remember(labelFields, formatter, context, configuration) {
        val resources = context.resources
        MapLabelText(
            fields = labelFields,
            altitudeText = { formatter.altitude(it).text(resources) },
            groundText = resources.getString(R.string.units_altitude_ground_label),
            speedText = { formatter.speed(it.toDouble()).text(resources) },
        )
    }
    // Read where labels are built, so new label text does not restart drawing the frames
    val currentLabelText by rememberUpdatedState(labelText)
    // Outlives the setup effect, which is done once the listeners are in place
    val viewScope = rememberCoroutineScope()

    // Only a style that finished loading and carries our layers accepts updates
    var style by remember { mutableStateOf<Style?>(null) }
    var loadedStyleUrl by remember { mutableStateOf<String?>(null) }

    val fadeStates = remember { FadeStates() }
    val historyProgress = remember { HistoryProgress() }
    val replayOthers = remember { ReplayOthersLayer() }
    val appliedOverlays = remember { AppliedOverlays() }
    val baseMapSizes = remember { BaseMapSizes() }
    val reportedCredits = remember { ReportedCredits() }
    fun reportCredits() {
        // MapLibre Android 13.6.1, a style that is no longer fully loaded throws on reading its sources
        val current = style?.takeIf { it.isFullyLoaded }
        val url = loadedStyleUrl.takeIf { current != null }
        val credits = current?.let { styleCredits(it, appliedOverlays.specsOn(it)) }.orEmpty()
        if (url == reportedCredits.styleUrl && credits == reportedCredits.credits) return
        reportedCredits.styleUrl = url
        reportedCredits.credits = credits
        currentOnCreditsChanged(url, credits)
    }
    val motion = remember { SelectedMotion() }
    val moving = remember { MutableStateFlow(false) }
    val gesture = remember { MapGesture() }
    var gesturing by remember { mutableStateOf(false) }
    val followedMark = remember { mutableStateOf<FollowedMark?>(null) }
    // A paused history sends no frames, turning Follow on or the end of a move made meanwhile has to move the camera
    val followed = remember { Followed() }
    LaunchedEffect(follow, controller.map, controller.animating) {
        val plane = followed.plane ?: return@LaunchedEffect
        val map = controller.map ?: return@LaunchedEffect
        if (!follow || controller.animating) return@LaunchedEffect
        map.moveCamera(CameraUpdateFactory.newLatLng(map.followCenter(plane.latitude, plane.longitude, currentFollowInset())))
    }

    val density = LocalDensity.current.density
    val silhouettes = remember(density, shapes) { HashMap<String, ImageBitmap>() }
    val flagImages = remember(density) { FlagImages(density) }
    val militaryBadge = remember(context) { militaryBadge(context).asImageBitmap() }
    val watchBadge = remember(context) { watchBadge(context).asImageBitmap() }
    val shapeImages by produceState<ShapeImages?>(null, shapes, density) {
        value = shapes?.let { withContext(Dispatchers.Default) { renderShapeImages(it, density) } }
    }
    val genericReach = remember(context, density) { aircraftIcon(context).farthestOpaqueDp(density) }
    // The same as the frame effect's keys, so the images it adds and the halos sized here always match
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
    // Read where the followed mark, new layers and label flags are built, so a size change does not restart drawing the frames
    val currentScales by rememberUpdatedState(scales)
    // Read where overlay layers are built, so an opacity change does not re-add the overlays
    val currentRadarOpacity by rememberUpdatedState(radarOpacity)
    val windWanted = overlays.any { it.drawing is OverlaySpec.Wind }
    var barbImages by remember(density) { mutableStateOf<Map<String, Bitmap>?>(null) }
    LaunchedEffect(windWanted, density) {
        if (windWanted && barbImages == null) {
            barbImages = withContext(Dispatchers.Default) { WindBarbs.mapImages(density) }
        }
    }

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
        // Adding the observer replays the events up to the current state
        lifecycleOwner.lifecycle.addObserver(observer)
        context.registerComponentCallbacks(memory)
        onDispose {
            context.unregisterComponentCallbacks(memory)
            lifecycleOwner.lifecycle.removeObserver(observer)
            val current = lifecycleOwner.lifecycle.currentState
            if (current.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (current.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
            controller.map = null
        }
    }

    LaunchedEffect(mapView) {
        val map = suspendCancellableCoroutine { cont -> mapView.getMapAsync { cont.resume(it) } }
        map.uiSettings.apply {
            isRotateGesturesEnabled = false
            isTiltGesturesEnabled = false
            isCompassEnabled = false
            isLogoEnabled = false
            // MapLibre's default margins leave room for the logo hidden above
            val margin = (ATTRIBUTION_MARGIN_DP * density).roundToInt()
            setAttributionMargins(margin, margin, margin, margin)
        }
        map.setMaxZoomPreference(MAX_ZOOM)
        map.moveCamera(
            CameraUpdateFactory.newLatLngZoom(LatLng(startCamera.lat, startCamera.lon), startCamera.zoom.toMapLibreZoom())
        )
        var reported: MapViewport? = null
        var reportedAt: Long? = null
        var trailing: Job? = null
        fun report() {
            trailing?.cancel()
            reportedAt = SystemClock.elapsedRealtime()
            val (viewport, center) = map.currentView()
            reported = viewport
            currentOnCameraIdle(viewport, center)
        }
        // MapLibre does not send the idle event after every gesture, some pinches out end without one,
        // so a camera that stopped changing counts as idle too
        var settling: Job? = null
        fun reportOnceSettled(reason: String) {
            settling?.cancel()
            settling = viewScope.launch {
                delay(CAMERA_SETTLE_DELAY)
                if (map.currentView().first == reported) return@launch
                log(TAG) { reason }
                report()
            }
        }
        mapView.addOnCameraDidChangeListener { reportOnceSettled("Camera settled without an idle event") }
        // A resized map, e.g. beside the aircraft list, shows another area without the camera moving
        mapView.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                reportOnceSettled("Map resized")
            }
        }
        map.addOnCameraIdleListener {
            settling?.cancel()
            // Every camera move ends idle, and following moves it on every display frame
            val wait = reportedAt?.let { it + REPORT_INTERVAL.inWholeMilliseconds - SystemClock.elapsedRealtime() } ?: 0L
            when {
                wait <= 0 -> report()
                trailing?.isActive != true -> trailing = viewScope.launch {
                    delay(wait)
                    report()
                }
            }
        }
        var gestureSettling: Job? = null
        map.addOnCameraMoveStartedListener { reason ->
            gesture.onMoveStarted(reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE)
            gesturing = gesture.active
        }
        // A gesture may end without an idle event, see reportOnceSettled
        mapView.addOnCameraDidChangeListener {
            gesture.onCameraChanged()
            gesturing = gesture.active
            gestureSettling?.cancel()
            if (gesture.active) {
                gestureSettling = viewScope.launch {
                    delay(CAMERA_SETTLE_DELAY)
                    gesture.onSettled()
                    gesturing = gesture.active
                }
            }
        }
        map.addOnCameraIdleListener {
            gestureSettling?.cancel()
            gesture.onIdle()
            gesturing = gesture.active
        }
        // Not a click handler: false leaves the touch to MapLibre's gestures
        @SuppressLint("ClickableViewAccessibility")
        mapView.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) currentOnMapTouched()
            false
        }
        fun List<Feature>.zones(from: PointF): List<TapCandidate<WatchId>> = mapNotNull { feature ->
            val id = feature.getStringProperty(PROP_WATCH_ID) ?: return@mapNotNull null
            val position = (feature.geometry() as? Point) ?: return@mapNotNull null
            val at = map.projection.toScreenLocation(LatLng(position.latitude(), position.longitude()))
            TapCandidate(id, hypot(at.x - from.x, at.y - from.y))
        }
        map.addOnMapClickListener { point ->
            val screen = map.projection.toScreenLocation(point)
            val slop = TAP_SLOP_DP * context.resources.displayMetrics.density
            val box = RectF(screen.x - slop, screen.y - slop, screen.x + slop, screen.y + slop)
            val mark = followedMark.value
            fun distanceTo(position: Point): Float {
                val at = map.projection.toScreenLocation(LatLng(position.latitude(), position.longitude()))
                return hypot(at.x - screen.x, at.y - screen.y)
            }

            // MapLibre's order is not the distance, a neighbour can come before the aircraft under the finger
            fun List<Feature>.aircraft(): List<TapCandidate<String>> = mapNotNull { feature ->
                val hex = feature.getStringProperty(PROP_HEX) ?: return@mapNotNull null
                val position = (feature.geometry() as? Point) ?: return@mapNotNull null
                TapCandidate(hex, distanceTo(position))
            }

            fun List<Feature>.shown(): List<Feature> = filter { feature ->
                fadeStates.shown[feature.getStringProperty(PROP_HEX)] != 0f
            }

            fun List<Feature>.airports(): List<TapCandidate<AirportTarget>> = mapNotNull { feature ->
                val position = (feature.geometry() as? Point) ?: return@mapNotNull null
                val ref = tileAirportRef(
                    icao = feature.tileString(TILE_ICAO),
                    iata = feature.tileString(TILE_IATA),
                    nameLatin = feature.tileString(TILE_NAME_LATIN),
                    nameEn = feature.tileString(TILE_NAME_EN),
                    name = feature.tileString(TILE_NAME),
                    latitude = position.latitude(),
                    longitude = position.longitude(),
                ) ?: return@mapNotNull null
                TapCandidate(AirportTarget.Partial(ref), distanceTo(position))
            }
            // The selected aircraft is drawn enlarged, so it only takes taps on its icon, ring or badge
            val selected = if (mark != null) {
                emptyList()
            } else {
                map.queryRenderedFeatures(
                    screen,
                    LAYER_SELECTED,
                    LAYER_SELECTED_RING,
                    LAYER_SELECTED_MILITARY,
                    LAYER_SELECTED_WATCH,
                    LAYER_LAST_SEEN,
                    LAYER_LAST_SEEN_RING,
                )
            }
            val aircraftAtPoint = (selected + map.queryRenderedFeatures(screen, LAYER_TRAFFIC).shown()).aircraft().toMutableList()
            if (mark != null) {
                val distance = hypot(mark.center.x - screen.x, mark.center.y - screen.y)
                if (distance <= mark.reach || mark.badges.any { it.hit(mark.center, screen.x, screen.y) }) {
                    aircraftAtPoint.add(TapCandidate(mark.hex, distance))
                }
            }
            val selectedAirport = currentAirport
            val selectedLabelAtPoint = selectedAirport?.let {
                map.queryRenderedFeatures(screen, LAYER_AIRPORT_NAME)
                    .firstNotNullOfOrNull { feature -> (feature.geometry() as? Point)?.let(::distanceTo) }
                    ?.let { distance -> TapCandidate(selectedAirport, distance) }
            }
            val selectedIconAtPoint = selectedAirport?.let {
                map.queryRenderedFeatures(screen, LAYER_AIRPORT)
                    .firstNotNullOfOrNull { feature -> (feature.geometry() as? Point)?.let(::distanceTo) }
                    ?.let { distance -> TapCandidate(selectedAirport, distance) }
            }
            val target = mapTapTarget(
                aircraftAtPoint = aircraftAtPoint,
                airportLabelsAtPoint = map.queryRenderedFeatures(screen, LAYER_WORLD_AIRPORT_NAMES, LAYER_WORLD_AIRPORT_NAMES_ICAO)
                    .airports() + listOfNotNull(selectedLabelAtPoint),
                aircraftNearby = map.queryRenderedFeatures(box, LAYER_TRAFFIC).shown().aircraft(),
                selectedAirportNearby = selectedAirport?.takeIf {
                    map.queryRenderedFeatures(box, LAYER_AIRPORT, LAYER_AIRPORT_NAME).isNotEmpty()
                },
                airportsNearby = map.queryRenderedFeatures(
                    box,
                    LAYER_WORLD_AIRPORTS,
                    LAYER_WORLD_AIRPORTS_ICAO,
                    LAYER_WORLD_AIRPORT_NAMES,
                    LAYER_WORLD_AIRPORT_NAMES_ICAO,
                ).airports(),
                zoneLabelsAtPoint = map.queryRenderedFeatures(screen, LAYER_WATCH_ZONE_LABEL).zones(screen),
                airportIconsAtPoint = map.queryRenderedFeatures(screen, LAYER_WORLD_AIRPORTS, LAYER_WORLD_AIRPORTS_ICAO)
                    .airports() + listOfNotNull(selectedIconAtPoint),
                zoneDotsNearby = map.queryRenderedFeatures(box, LAYER_WATCH_ZONE_CENTER).zones(screen),
            )
            when (target) {
                is MapTapTarget.Aircraft -> currentOnAircraftTapped(target.hex)
                is MapTapTarget.Airport -> currentOnAirportTapped(target.target)
                is MapTapTarget.Watch -> currentOnWatchZoneTapped(target.id)
                MapTapTarget.Map -> currentOnMapTapped()
            }
            true
        }
        map.addOnMapLongClickListener { point ->
            val screen = map.projection.toScreenLocation(point)
            val slop = TAP_SLOP_DP * context.resources.displayMetrics.density
            val box = RectF(screen.x - slop, screen.y - slop, screen.x + slop, screen.y + slop)
            // What is drawn, so a center in a world copy past ±180 counts too
            val zone = map.queryRenderedFeatures(box, LAYER_WATCH_ZONE_CENTER).zones(screen)
                .minByOrNull { it.distance }
                ?.value
            // Past ±180 where the world repeats sideways
            val wrapped = point.wrap()
            currentOnMapLongPressed(wrapped.latitude, wrapped.longitude, zone)
            true
        }
        // The base map's attribution arrives with its TileJSON, after the style loaded
        mapView.addOnSourceChangedListener { id ->
            // The app's own sources change up to every display frame
            if (id in APP_SOURCES || appliedOverlays.specs.any { id in it.sourceIds }) return@addOnSourceChangedListener
            reportCredits()
        }
        // Queued commands like fitting bounds need a view that has a size
        mapView.doOnLayout { controller.map = map }
    }

    val map = controller.map
    LaunchedEffect(map, styleUrl) {
        if (map == null) return@LaunchedEffect
        // Retrying a failed style load stops with the screen, like everything else here
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (loadedStyleUrl == styleUrl) return@repeatOnLifecycle
            style = null
            // A load interrupted by a switch back must not count the old style as loaded
            loadedStyleUrl = null
            reportCredits()
            while (true) {
                val loaded = loadStyle(mapView, map, styleUrl)
                if (loaded != null) {
                    installLayers(context, loaded, currentReach, currentScales)
                    style = loaded
                    loadedStyleUrl = styleUrl
                    reportCredits()
                    // The first idle may have passed before anything listened
                    val (viewport, center) = map.currentView()
                    currentOnCameraIdle(viewport, center)
                    break
                }
                log(TAG) { "Style failed to load, retrying" }
                delay(STYLE_RETRY_DELAY)
            }
        }
    }

    LaunchedEffect(style, labelFields) {
        style?.getLayer(LAYER_LABELS)?.setProperties(
            PropertyFactory.visibility(if (labelFields.hasAny) Property.VISIBLE else Property.NONE)
        )
    }

    LaunchedEffect(style, labelFields, gesturing) {
        val current = style ?: return@LaunchedEffect
        val fade = labelFade(labelFields, gesturing)
        if (current.transition.isEnablePlacementTransitions != fade) {
            current.transition = TransitionOptions(STYLE_TRANSITION_MS, 0, fade)
        }
        log(TAG) { "Placement transitions: $fade" }
    }

    LaunchedEffect(style, militaryHighlight) {
        val filter = if (militaryHighlight) Expression.eq(Expression.get(PROP_MILITARY), true) else Expression.literal(false)
        listOf(LAYER_MILITARY, LAYER_SELECTED_MILITARY).forEach { style?.getLayerAs<SymbolLayer>(it)?.setFilter(filter) }
    }

    LaunchedEffect(style, watches) {
        val filter = watchFilter(watches)
        listOf(LAYER_WATCH, LAYER_SELECTED_WATCH).forEach { style?.getLayerAs<SymbolLayer>(it)?.setFilter(filter) }
    }

    LaunchedEffect(style, pinned) {
        val filter = if (pinned.isEmpty()) {
            Expression.literal(false)
        } else {
            Expression.`in`(Expression.get(PROP_HEX), Expression.literal(pinned.toTypedArray()))
        }
        listOf(LAYER_PINNED_EDGE, LAYER_PINNED_RING).forEach { style?.getLayerAs<CircleLayer>(it)?.setFilter(filter) }
    }

    LaunchedEffect(style, myLocation) {
        val current = style ?: return@LaunchedEffect
        val features = myLocation
            ?.let { (lat, lon) -> FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(lon, lat))) }
            ?: FeatureCollection.fromFeatures(emptyList())
        current.getSourceAs<GeoJsonSource>(SOURCE_ME)?.setGeoJson(features)
    }

    LaunchedEffect(style, lastSeen) {
        val current = style ?: return@LaunchedEffect
        current.getSourceAs<GeoJsonSource>(SOURCE_LAST_SEEN)?.setGeoJson(lastSeenFeatures(lastSeen))
    }

    LaunchedEffect(style, airport) {
        val current = style ?: return@LaunchedEffect
        current.getSourceAs<GeoJsonSource>(SOURCE_AIRPORT)?.setGeoJson(airportFeatures(airport))
        // Without a position its own layer draws nothing, the world's layers keep showing it
        val highlight = airport?.takeIf { it.latitude != null && it.longitude != null }
        listOf(LAYER_WORLD_AIRPORTS, LAYER_WORLD_AIRPORT_NAMES).forEach {
            current.getLayerAs<SymbolLayer>(it)?.setFilter(worldAirportFilter(iataLayer = true, highlight))
        }
        listOf(LAYER_WORLD_AIRPORTS_ICAO, LAYER_WORLD_AIRPORT_NAMES_ICAO).forEach {
            current.getLayerAs<SymbolLayer>(it)?.setFilter(worldAirportFilter(iataLayer = false, highlight))
        }
    }

    LaunchedEffect(style, zones) {
        val current = style ?: return@LaunchedEffect
        current.getSourceAs<GeoJsonSource>(SOURCE_WATCH_ZONES)
            ?.setGeoJson(FeatureCollection.fromFeatures(zones.map { areaFeature(it.area) }))
        val centers = zones.map { zone ->
            Feature.fromGeometry(Point.fromLngLat(zone.area.longitude, zone.area.latitude)).apply {
                addStringProperty(PROP_WATCH_ID, zone.watchId)
                if (zone.label.isNotBlank()) addStringProperty(PROP_ZONE_LABEL, zone.label)
            }
        }
        current.getSourceAs<GeoJsonSource>(SOURCE_WATCH_ZONE_CENTERS)?.setGeoJson(FeatureCollection.fromFeatures(centers))
    }

    LaunchedEffect(style, area) {
        val current = style ?: return@LaunchedEffect
        current.getSourceAs<GeoJsonSource>(SOURCE_AREA)?.setGeoJson(areaFeatures(area))
        val center = area
            ?.let { FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude))) }
            ?: FeatureCollection.fromFeatures(emptyList())
        current.getSourceAs<GeoJsonSource>(SOURCE_AREA_CENTER)?.setGeoJson(center)
    }

    LaunchedEffect(style, overlays, barbImages) {
        val current = style ?: return@LaunchedEffect
        // A new style starts without overlays and without their images
        if (appliedOverlays.style !== current) {
            appliedOverlays.style = current
            appliedOverlays.specs = emptyList()
            appliedOverlays.barbImages = null
        }
        val images = barbImages
        // Barbs can't go in before their images, this effect runs again once they are ready
        val wanted = if (images != null) overlays else overlays.filter { it.drawing !is OverlaySpec.Wind }
        if (images != null && images !== appliedOverlays.barbImages && wanted.any { it.drawing is OverlaySpec.Wind }) {
            current.addImages(HashMap(images), true)
            appliedOverlays.barbImages = images
        }
        val failed = applyOverlayOps(
            current,
            OverlayLayers.reconcile(appliedOverlays.specs, wanted),
            currentScales,
            currentRadarOpacity,
        )
        // Treated as new next time, so a later change tries them again
        appliedOverlays.specs = wanted.filter { it.id !in failed }
        reportCredits()
    }

    LaunchedEffect(style, reach, scales) {
        val current = style ?: return@LaunchedEffect
        if (!current.isFullyLoaded) return@LaunchedEffect
        current.applyScales(reach, scales)
        current.applyBaseMapScales(scales, baseMapSizes)
        current.applyOverlayScales(appliedOverlays.specsOn(current), scales)
    }

    LaunchedEffect(style, radarOpacity) {
        val current = style ?: return@LaunchedEffect
        if (!current.isFullyLoaded) return@LaunchedEffect
        appliedOverlays.specsOn(current).filter { it.drawing is OverlaySpec.Raster }.forEach { spec ->
            current.getLayer(spec.rasterLayerId)?.setProperties(
                PropertyFactory.rasterOpacity(OverlayLayers.rasterOpacity(spec.id, radarOpacity)),
            )
        }
    }

    LaunchedEffect(style, shapes, shapeImages, genericReach) {
        val current = style ?: return@LaunchedEffect
        val target = map ?: return@LaunchedEffect
        val rendered = shapeImages
        val drawn = if (shapes != null && rendered != null) {
            current.addImages(HashMap(rendered.images), true)
            DrawnShapes(shapes, rendered.images.keys)
        } else {
            null
        }
        // A new style starts with fresh sources that carry no state, new shapes on the same one do not
        if (fadeStates.style !== current) {
            fadeStates.style = current
            fadeStates.shown.clear()
            fadeStates.departed = emptySet()
            fadeStates.retiring = emptySet()
        }
        // Not collecting while stopped is what lets the view model stop polling the server
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // What the display-frame loop last wrote, null once something else wrote the selection
            var movedPlane: MapPlane? = null
            var headPlane: MapPlane? = null
            var movedHead: TrailPoint? = null
            var liveHead: TrailPoint? = null
            var liveCleared = false
            val predictedFeatures = PredictedLineFeatures()
            var writtenAt = Long.MIN_VALUE / 2
            // A playing history is drawn by the display-frame loop, between the steps it is sent in
            var playingReplay: MapAircraftProvider.Replay? = null
            var marked = false
            var handoffEnd: Long? = null
            var markHandoff: Job? = null
            fun dropMark() {
                markHandoff?.cancel()
                markHandoff = null
                if (marked && current.isFullyLoaded) current.showSelectedLayers(true)
                marked = false
                handoffEnd = null
                followedMark.value = null
            }

            fun markOf(plane: MapPlane): FollowedMark {
                val zoom = target.cameraPosition.zoom
                val iconFactor = currentScales.icon
                val size = zoomScale(zoom, SELECTED_ICON_FACTOR, iconFactor)
                val icon = plane.icon(drawn)
                val silhouette = silhouettes.getOrPut(icon.image) {
                    (icon.shape?.let { renderShapeSilhouette(it, density) } ?: aircraftIcon(context)).asImageBitmap()
                }
                val center = target.projection.toScreenLocation(LatLng(plane.latitude, plane.longitude))
                val radius = reach.radius(icon.image, icon.scale)
                val ringRadius = size * radius
                val badgeScale = zoomScale(zoom, SELECTED_ICON_FACTOR, iconFactor) { badgeSize(it, iconFactor) }
                val badgeOffset = SELECTED_BADGE_OFFSET_PER_RADIUS * ringRadius * density
                fun badge(image: ImageBitmap, side: Float) = FollowedMark.Badge(
                    image = image,
                    width = image.width * badgeScale,
                    height = image.height * badgeScale,
                    offset = Offset(side * badgeOffset, -badgeOffset),
                )
                return FollowedMark(
                    hex = plane.hex,
                    center = Offset(center.x, center.y),
                    ringRadius = ringRadius * density,
                    shadowRadius = (ringRadius + SELECTED_SHADOW_WIDTH) * density,
                    shadowBlur = zoomScale(zoom, SELECTED_ICON_FACTOR, iconFactor) { selectedShadowBlur(it * radius) },
                    silhouette = silhouette,
                    iconWidth = silhouette.width * size * icon.scale,
                    iconHeight = silhouette.height * size * icon.scale,
                    rotation = if (icon.rotates) (plane.bearingDegrees ?: 0f) - target.cameraPosition.bearing.toFloat() else 0f,
                    color = altitudeColor(plane.drawnAltitude),
                    iconAlpha = plane.opacity,
                    label = currentLabelText.label(plane, selected = true).display,
                    labelTop = (ringRadius + SELECTED_LABEL_GAP) * density,
                    badges = listOfNotNull(
                        badge(militaryBadge, MILITARY_BADGE_SIDE).takeIf { plane.military && currentMilitaryHighlight },
                        badge(watchBadge, WATCH_BADGE_SIDE).takeIf { currentWatches?.matches(plane) == true },
                    ),
                )
            }

            fun selectedFeature(plane: MapPlane, labels: MapLabelText): Feature {
                val flagPx = flagImagePx(currentScales.textSize(SELECTED_LABEL_SIZE), density)
                val label = labelProperties(labels.label(plane, selected = true), flagPx)
                label.flagImage?.let { flagImages.addTo(current, it) }
                return plane.toFeature(drawn, label)
            }
            // Kept while stopped, the positions from before are out of date by now
            motion.clear()
            moving.value = false
            // The layers outlive this collector, a mark it had is gone
            marked = true
            dropMark()
            launch {
                try {
                    while (true) {
                        // first() ends its collection by throwing, too costly to do every frame
                        if (!moving.value) moving.first { it }
                        val frameNanos = withFrameNanos { it }
                        // Stopped while waiting, whatever stopped it has drawn the selection already
                        if (!moving.value) continue
                        // A style switch drops our sources, the next style's effect takes over
                        if (!current.isFullyLoaded) continue
                        // Frame times are on System.nanoTime, the aircraft are placed on elapsedRealtime
                        val now = (frameNanos + SystemClock.elapsedRealtimeNanos() - System.nanoTime()) / 1_000_000.0
                        val replay = playingReplay
                        val plane = if (replay != null) {
                            val cursor = replay.cursorAt(now.toLong())
                            current.showHistoryCursor(historyProgress, replay.day, cursor, settle = false)
                            replay.planeAt(cursor)
                        } else {
                            motion.planeAt(now)
                        }
                        if (plane == null) {
                            // Its newest answer got too old to show while no frame came
                            if (movedPlane != null || headPlane != null) {
                                current.getSourceAs<GeoJsonSource>(SOURCE_SELECTED)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
                                current.getSourceAs<GeoJsonSource>(SOURCE_TRAIL_HEAD)?.setGeoJson(trailHeadFeatures(null, null))
                                movedPlane = null
                                headPlane = null
                                predictedFeatures.written = null
                                followed.plane = null
                            }
                            dropMark()
                            continue
                        }
                        val following = currentFollow
                        // The map draws its own marker some frames after each write, too late for a playing history
                        val marking = following || replay != null
                        if (marking) {
                            if (following && !controller.animating) {
                                // Also when the aircraft holds still, the map may have been dragged away from it
                                val at = target.cameraPosition.target
                                val wanted = target.followCenter(plane.latitude, plane.longitude, currentFollowInset())
                                if (at == null || abs(at.latitude - wanted.latitude) > CAMERA_EPSILON || abs(at.longitude - wanted.longitude) > CAMERA_EPSILON) {
                                    target.moveCamera(CameraUpdateFactory.newLatLng(wanted))
                                }
                            }
                            if (!marked) {
                                current.showSelectedLayers(false)
                                marked = true
                            }
                            handoffEnd = null
                        } else if (marked && handoffEnd == null) {
                            // The map draws its own marker some frames after it is written, the mark covers until then
                            handoffEnd = frameNanos + MARK_HANDOFF.inWholeNanoseconds
                            movedPlane = null
                            writtenAt = Long.MIN_VALUE / 2
                        }
                        handoffEnd?.let { if (frameNanos >= it) dropMark() }
                        if (marked) followedMark.value = markOf(plane)
                        // Every write redraws the map. Hidden under the mark or out of view, a few a second keep it current enough
                        val sparse = frameNanos - writtenAt < SPARSE_WRITE_INTERVAL.inWholeNanoseconds
                        val offscreen = !marked && sparse && run {
                            val at = target.projection.toScreenLocation(LatLng(plane.latitude, plane.longitude))
                            val margin = OFFSCREEN_MARGIN_DP * density
                            at.x <= -margin || at.y <= -margin || at.x >= mapView.width + margin || at.y >= mapView.height + margin
                        }
                        if (!offscreen && !(marking && sparse)) {
                            if (plane != movedPlane) {
                                current.getSourceAs<GeoJsonSource>(SOURCE_SELECTED)?.setGeoJson(
                                    FeatureCollection.fromFeature(selectedFeature(plane, currentLabelText))
                                )
                            }
                            movedPlane = plane
                            writtenAt = frameNanos
                        }
                        // The trail reaches the mark too. The predicted line rides on the same write, which follows
                        // the aircraft anyway: a source of its own would add a write of its own on every frame.
                        val predicted = currentPredictedLine?.takeIf { replay == null && it.hex.equals(plane.hex, ignoreCase = true) }
                        val headDue = liveHead != movedHead || headPlane == null || (liveHead != null && plane != headPlane)
                        if (!offscreen && (headDue || predictedFeatures.isDue(predicted, moved = plane != headPlane))) {
                            val predictedShown = predicted?.let { predictedFeatures.features(it, plane.latitude, plane.longitude) }
                            current.getSourceAs<GeoJsonSource>(SOURCE_TRAIL_HEAD)?.setGeoJson(
                                trailHeadFeatures(liveHead, plane, predictedShown.orEmpty())
                            )
                            predictedFeatures.written = predicted
                            headPlane = plane
                            movedHead = liveHead
                        }
                        followed.plane = plane
                    }
                } finally {
                    // A style switch or a stop ends this loop, its mark must not stay behind
                    dropMark()
                }
            }
            var trafficVersion = -1L
            var drawnHexes: Set<String> = emptySet()
            var fades: Map<String, Float>? = null
            val fadeQueue = LinkedHashMap<String, Float>()
            var trail: List<List<TrailPoint>>? = null
            var trailGaps: List<TrailGap>? = null
            var tracks: List<MapAircraftProvider.Track>? = null
            var tracksWritten = false
            var selectedShown: MapPlane? = null
            var headShown: TrailPoint? = null
            var selectedSet = false
            // The sources outlive this collector, its first frame writes them whatever they hold
            var replayDay: HistoryTimeline.Day? = null
            var replayWritten = false
            var producer: Long? = null
            // The labels of the frame being drawn
            var planeLabels = currentLabelText
            val replayPlanes = ReplayPlanes(label = { planeLabels.label(it, selected = false).display })
            var trailingPlanes: Job? = null
            launch { replayOthers.draw(current) }

            val labelRefresh = MapLabelRefresh()
            val labelled = combine(frames, snapshotFlow { currentLabelText }) { frame, text -> frame to text }
            // Frames are complete, when drawing falls behind only the newest one matters
            labelled.conflate().collect { (frame, frameLabels) ->
                planeLabels = frameLabels
                val step = labelRefresh.next(frame, frameLabels)
                if (step.relabel) {
                    trafficVersion = -1L
                    replayPlanes.reset()
                    selectedSet = false
                    movedPlane = null
                }
                // Another producer counts its versions from scratch and knows nothing of what the last one drew
                if (frame.producer != producer) {
                    producer = frame.producer
                    trafficVersion = -1L
                    fades = null
                    fadeQueue.clear()
                    trail = null
                    trailGaps = null
                    tracks = null
                    tracksWritten = false
                    selectedSet = false
                    replayWritten = false
                    replayPlanes.reset()
                    playingReplay = null
                    motion.clear()
                    moving.value = false
                    dropMark()
                    if (current.isFullyLoaded) {
                        val trafficSource = current.getSourceAs<GeoJsonSource>(SOURCE_TRAFFIC)
                        fadeStates.shown.keys.forEach { trafficSource?.removeFeatureState(it) }
                    }
                    fadeStates.shown.clear()
                    fadeStates.departed = emptySet()
                    fadeStates.retiring = emptySet()
                }
                // A replay's aircraft take the traffic's place, paced while it plays
                val trafficUpdate = if (frame.replay == null && frame.trafficVersion != trafficVersion) {
                    val flagPx = flagImagePx(currentScales.textSize(LABEL_SIZE), density)
                    withContext(Dispatchers.Default) { trafficFeatures(frame.traffic, drawn, frameLabels, flagPx, flagImages) }
                } else {
                    null
                }
                val replayPlanesUpdate = frame.replay?.let { replay ->
                    val dpMeters = target.cameraPosition.let { position ->
                        metersPerDp(position.target?.latitude ?: 0.0, position.zoom.toTar1090Zoom())
                    }
                    replayPlanes.next(replay, SystemClock.elapsedRealtime(), dpMeters)
                }?.let { planes ->
                    val flagPx = flagImagePx(currentScales.textSize(LABEL_SIZE), density)
                    withContext(Dispatchers.Default) { trafficFeatures(planes, drawn, frameLabels, flagPx, flagImages) }
                }
                // A frame held back while paused is written once the interval is over, also when no other one follows.
                // Until none is held back: frames arriving during a conversion find this writer still running.
                if (replayPlanes.trailingAt() != null && trailingPlanes?.isActive != true) {
                    trailingPlanes = launch {
                        while (true) {
                            val at = replayPlanes.trailingAt() ?: return@launch
                            val wait = at - SystemClock.elapsedRealtime()
                            if (wait > 0) {
                                delay(wait)
                                continue
                            }
                            val planes = replayPlanes.flush(SystemClock.elapsedRealtime()) ?: return@launch
                            val flagPx = flagImagePx(currentScales.textSize(LABEL_SIZE), density)
                            val update = withContext(Dispatchers.Default) {
                                trafficFeatures(planes, drawn, frameLabels, flagPx, flagImages)
                            }
                            if (!current.isFullyLoaded) return@launch
                            // A frame written since, or playback, has newer planes
                            if (replayPlanes.isLatest(planes)) {
                                flagImages.addTo(current, update.flags)
                                current.getSourceAs<GeoJsonSource>(SOURCE_TRAFFIC)?.setGeoJson(update.features)
                                replayPlanes.commit(planes)
                            }
                        }
                    }
                }
                // A highlight without a track of its own leaves the others in altitude colours, as nothing is highlighted
                replayOthers.show(
                    frame.replay,
                    frame.selectedHex?.takeIf { frame.replay?.tracks?.containsKey(it) == true },
                    session = frame.producer,
                )
                val trailUpdate = if (frame.selectedTrail !== trail) {
                    withContext(Dispatchers.Default) { trailFeatures(frame.selectedTrail) }
                } else {
                    null
                }
                val trailGapsUpdate = if (frame.selectedTrailGaps !== trailGaps) {
                    withContext(Dispatchers.Default) { gapFeatures(frame.selectedTrailGaps) }
                } else {
                    null
                }
                // Null is a value too: no tracks still has to clear what another producer drew
                val tracksUpdate = if (frame.tracks !== tracks || !tracksWritten) {
                    withContext(Dispatchers.Default) { trackFeatures(frame.tracks) }
                } else {
                    null
                }
                val replay = frame.replay
                val replayUpdate = if (replay?.day !== replayDay || !replayWritten) {
                    withContext(Dispatchers.Default) { replayFeatures(replay?.day) }
                } else {
                    null
                }

                // A style switch drops our sources, the next style's effect takes over
                if (!current.isFullyLoaded) return@collect

                val trafficSource = current.getSourceAs<GeoJsonSource>(SOURCE_TRAFFIC)
                trafficUpdate?.let {
                    flagImages.addTo(current, it.flags)
                    trafficSource?.setGeoJson(it.features)
                    drawnHexes = frame.traffic.mapTo(HashSet()) { plane -> plane.hex }
                    // The old data keeps drawing until the new one is laid out, so states are only ever
                    // overwritten, and those of aircraft that left go one rebuild later
                    fadeStates.retiring = fadeStates.departed.filterTo(HashSet()) { hex -> hex !in drawnHexes }
                    fadeStates.departed = fadeStates.shown.keys.filterTo(HashSet()) { hex ->
                        hex !in drawnHexes && hex !in fadeStates.retiring
                    }
                    trafficVersion = frame.trafficVersion
                }
                replayPlanesUpdate?.let {
                    flagImages.addTo(current, it.flags)
                    trafficSource?.setGeoJson(it.features)
                }
                // The others' tails move in the steps of their aircraft on the traffic layer, never ahead of them.
                // Paused, the tail settles below at the frame's cursor.
                if (frame.replay?.playback != null) {
                    replayOthers.moveTail(current, replayPlanes.writtenDay?.date, replayPlanes.writtenCursor, settle = false)
                }
                if (frame.fades !== fades || trafficUpdate != null) {
                    fades = frame.fades
                    val wanted = HashMap<String, Float>()
                    frame.fades.forEach { (hex, opacity) -> if (fadeStates.shown[hex] != opacity) wanted[hex] = opacity }
                    fadeStates.shown.keys.forEach { hex ->
                        // Fresh again after a new answer, or gone from the traffic for good
                        if (hex !in frame.fades && (hex in drawnHexes || hex in fadeStates.retiring)) wanted[hex] = 1f
                    }
                    // Updates keep their place in line, so those still waiting are not overtaken again
                    fadeQueue.keys.retainAll(wanted.keys)
                    wanted.forEach { (hex, opacity) -> fadeQueue[hex] = opacity }
                }
                // Every state update is a call on this thread, hundreds at once stall it
                val pending = fadeQueue.entries.iterator()
                repeat(MAX_FADES_PER_FRAME) {
                    if (!pending.hasNext()) return@repeat
                    val (hex, opacity) = pending.next()
                    pending.remove()
                    if (opacity == 1f) {
                        trafficSource?.removeFeatureState(hex)
                        fadeStates.shown.remove(hex)
                    } else {
                        trafficSource?.setFeatureState(hex, JsonObject().apply { addProperty(PROP_OPACITY, opacity) })
                        fadeStates.shown[hex] = opacity
                    }
                }
                trailUpdate?.let {
                    current.getSourceAs<GeoJsonSource>(SOURCE_TRAIL)?.setGeoJson(it)
                    trail = frame.selectedTrail
                }
                trailGapsUpdate?.let {
                    current.getSourceAs<GeoJsonSource>(SOURCE_TRAIL_GAPS)?.setGeoJson(it)
                    trailGaps = frame.selectedTrailGaps
                }
                tracksUpdate?.let {
                    current.getSourceAs<GeoJsonSource>(SOURCE_TRACKS)?.setGeoJson(it)
                    tracks = frame.tracks
                    tracksWritten = true
                }
                replayUpdate?.let { (edges, dots, gaps) ->
                    current.getSourceAs<GeoJsonSource>(SOURCE_HISTORY)?.setGeoJson(edges)
                    current.getSourceAs<GeoJsonSource>(SOURCE_HISTORY_DOTS)?.setGeoJson(dots)
                    current.getSourceAs<GeoJsonSource>(SOURCE_HISTORY_GAPS)?.setGeoJson(gaps)
                    replayDay = replay?.day
                    replayWritten = true
                    historyProgress.reset()
                }
                playingReplay = replay?.takeIf { it.playback != null }
                if (playingReplay == null) {
                    current.showHistoryCursor(historyProgress, replay?.day, replay?.cursor, settle = true)
                    replayOthers.moveTail(current, replay?.sessionDay?.date, replay?.cursor, settle = true)
                }
                val sampledAt = frame.sampledAt
                val selected = frame.selected
                if (frame.replay == null && sampledAt != null) {
                    // So that a history frame redraws its aircraft over what the loop drew
                    selectedSet = false
                    liveHead = frame.selectedTrailHead
                    val aircraft = frame.selectedAircraft
                    val serverTime = frame.sampledServerTime
                    if (selected != null && aircraft != null && serverTime != null) {
                        // The same sample placed again later would move the aircraft, on a repeat the display loop writes the new label
                        if (step.newFrame) {
                            motion.update(
                                SystemClock.elapsedRealtime().toDouble(), selected.hex, aircraft, serverTime - sampledAt,
                                frame.selectedRememberedBearing,
                            )
                        }
                        moving.value = true
                        liveCleared = false
                    } else if (!liveCleared) {
                        motion.clear()
                        moving.value = false
                        current.getSourceAs<GeoJsonSource>(SOURCE_SELECTED)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
                        current.getSourceAs<GeoJsonSource>(SOURCE_TRAIL_HEAD)?.setGeoJson(trailHeadFeatures(null, null))
                        movedPlane = null
                        headPlane = null
                        predictedFeatures.written = null
                        followed.plane = null
                        dropMark()
                        liveCleared = true
                    }
                    return@collect
                }
                if (playingReplay != null) {
                    // The display-frame loop writes it, and what it drew last is gone once the playback stops
                    markHandoff?.cancel()
                    selectedSet = false
                    liveHead = null
                    motion.clear()
                    liveCleared = false
                    moving.value = true
                    return@collect
                }

                motion.clear()
                moving.value = false
                liveCleared = false
                // Stopped playback, the map draws its marker some frames after the write below
                val handOff = marked && replay != null && selected != null
                if (!handOff) dropMark()
                if (!selectedSet || selected != selectedShown || frame.selectedTrailHead != headShown) {
                    current.getSourceAs<GeoJsonSource>(SOURCE_SELECTED)?.setGeoJson(
                        FeatureCollection.fromFeatures(
                            listOfNotNull(selected?.let { plane -> selectedFeature(plane, frameLabels) })
                        )
                    )
                    current.getSourceAs<GeoJsonSource>(SOURCE_TRAIL_HEAD)?.setGeoJson(
                        trailHeadFeatures(frame.selectedTrailHead, selected)
                    )
                    selectedShown = selected
                    headShown = frame.selectedTrailHead
                    selectedSet = true
                    movedPlane = null
                    headPlane = null
                    predictedFeatures.written = null
                }

                followed.plane = selected
                if (currentFollow && selected != null && !controller.animating) {
                    val wanted = target.followCenter(selected.latitude, selected.longitude, currentFollowInset())
                    target.moveCamera(CameraUpdateFactory.newLatLng(wanted))
                }
                if (handOff && selected != null) {
                    // Where it stopped, which a seek or another day moves it away from
                    followedMark.value = markOf(selected)
                    markHandoff?.cancel()
                    markHandoff = launch {
                        delay(MARK_HANDOFF)
                        dropMark()
                    }
                }
            }
        }
    }

    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        FollowedMarkOverlay(followedMark, scales, Modifier.fillMaxSize())
    }
}

/** Null when MapLibre reports the load failed, e.g. without a connection at start. */
internal suspend fun loadStyle(mapView: MapView, map: MapLibreMap, url: String): Style? =
    suspendCancellableCoroutine { cont ->
        lateinit var failure: MapView.OnDidFailLoadingMapListener
        failure = MapView.OnDidFailLoadingMapListener {
            mapView.removeOnDidFailLoadingMapListener(failure)
            if (cont.isActive) cont.resume(null)
        }
        mapView.addOnDidFailLoadingMapListener(failure)
        cont.invokeOnCancellation { mapView.removeOnDidFailLoadingMapListener(failure) }
        map.setStyle(Style.Builder().fromUri(url)) { loaded ->
            mapView.removeOnDidFailLoadingMapListener(failure)
            if (cont.isActive) cont.resume(loaded)
        }
    }

/**
 * Longitudes along one line, continued past ±180 so that crossing the antimeridian stays a short
 * segment: 179.5, -179.5 becomes 179.5, 180.5.
 */
private fun unwrapLongitudes(longitudes: List<Double>): List<Double> {
    var previous = longitudes.firstOrNull() ?: return emptyList()
    return longitudes.map { longitude ->
        var value = longitude
        while (value - previous > 180.0) value -= 360.0
        while (value - previous < -180.0) value += 360.0
        previous = value
        value
    }
}

internal fun lineOf(latitudes: List<Double>, longitudes: List<Double>): LineString =
    LineString.fromLngLats(unwrapLongitudes(longitudes).zip(latitudes) { lon, lat -> Point.fromLngLat(lon, lat) })

/**
 * The camera center that shows [latitude]/[longitude] in the middle of the map above [bottomInset] pixels at its bottom,
 * at a zoom [zoomIn] levels deeper than now. The step is taken on the screen, from that middle to wherever the camera
 * center is drawn, so a rotated map or padding a fit left behind frames it the same.
 */
private fun MapLibreMap.followCenter(latitude: Double, longitude: Double, bottomInset: Int, zoomIn: Double = 0.0): LatLng {
    val center = cameraPosition.target
    if (center == null || width <= 0f || height <= 0f) return LatLng(latitude, longitude)
    val landing = projection.fromScreenLocation(PointF(width / 2f, (height - bottomInset) / 2f))
    val spot = shiftedOnMap(
        target = MapSpot(latitude, longitude),
        from = MapSpot(landing.latitude, landing.longitude),
        to = MapSpot(center.latitude, center.longitude),
        zoomIn = zoomIn,
    )
    return LatLng(spot.latitude, spot.longitude)
}

private fun MapLibreMap.currentView(): Pair<MapViewport, MapOptions.Camera> {
    val region = projection.visibleRegion
    val corners = listOf(region.farLeft, region.farRight, region.nearLeft, region.nearRight).filterNotNull()
    val zoom = cameraPosition.zoom.toTar1090Zoom()
    val viewport = MapViewport.fromVisibleRegion(
        south = corners.minOf { it.latitude },
        north = corners.maxOf { it.latitude },
        west = minOf(region.farLeft?.longitude ?: 0.0, region.nearLeft?.longitude ?: 0.0),
        east = maxOf(region.farRight?.longitude ?: 0.0, region.nearRight?.longitude ?: 0.0),
        zoom = zoom,
    )
    val target = cameraPosition.target ?: LatLng(0.0, 0.0)
    return viewport to MapOptions.Camera(target.latitude, MapViewport.normalizeLongitude(target.longitude), zoom)
}

/** The app's own layers on a freshly loaded [style]. Their sizes are left to [applyScales]. */
internal fun installLayers(context: Context, style: Style, halo: HaloReach, scales: MapScales) {
    style.addImage(IMAGE_AIRCRAFT, aircraftIcon(context).toDistanceField(), true)
    style.addImage(IMAGE_MILITARY, militaryBadge(context))
    style.addImage(IMAGE_WATCH, watchBadge(context))
    style.addImage(IMAGE_AIRPORT, airportIcon(context))

    style.addSource(GeoJsonSource(SOURCE_WATCH_ZONES))
    style.addSource(GeoJsonSource(SOURCE_WATCH_ZONE_CENTERS))
    style.addSource(GeoJsonSource(SOURCE_AREA))
    style.addSource(GeoJsonSource(SOURCE_AREA_CENTER))
    style.addSource(GeoJsonSource(SOURCE_TRACKS))
    // One feature per edge, and the tiler drops lines no longer than its tolerance, about a third of a
    // pixel by default: zoomed out, a trail's points seconds apart would vanish (MapLibre Android
    // 13.6.1, geojson-vt-cpp tile.hpp `line.dist > tolerance`)
    val everyEdge = GeoJsonOptions().withTolerance(0f)
    style.addSource(GeoJsonSource(SOURCE_HISTORY, everyEdge))
    style.addSource(GeoJsonSource(SOURCE_HISTORY_DOTS))
    style.addSource(GeoJsonSource(SOURCE_HISTORY_CURSOR))
    style.addSource(GeoJsonSource(SOURCE_HISTORY_GAPS))
    style.addSource(GeoJsonSource(SOURCE_TRAIL_GAPS))
    style.addSource(GeoJsonSource(SOURCE_TRAIL, everyEdge))
    style.addSource(GeoJsonSource(SOURCE_TRAIL_HEAD))
    style.addSource(GeoJsonSource(SOURCE_AIRPORT))
    style.addSource(GeoJsonSource(SOURCE_TRAFFIC))
    style.addSource(GeoJsonSource(SOURCE_SELECTED))
    style.addSource(GeoJsonSource(SOURCE_LAST_SEEN))
    style.addSource(GeoJsonSource(SOURCE_ME))

    // Under the area being set up, which may overlap them
    style.addLayer(
        FillLayer(LAYER_WATCH_ZONE_FILL, SOURCE_WATCH_ZONES).withProperties(
            PropertyFactory.fillColor(WATCH_ZONE_COLOR),
            PropertyFactory.fillOpacity(WATCH_ZONE_FILL_OPACITY),
        )
    )
    style.addLayer(
        LineLayer(LAYER_WATCH_ZONE_OUTLINE, SOURCE_WATCH_ZONES).withProperties(
            PropertyFactory.lineColor(WATCH_ZONE_COLOR),
            PropertyFactory.lineWidth(WATCH_ZONE_OUTLINE_WIDTH),
            PropertyFactory.lineDasharray(WATCH_ZONE_DASH.toTypedArray()),
        )
    )
    // Where a long-press edits the watch and a tap opens it
    style.addLayer(
        CircleLayer(LAYER_WATCH_ZONE_CENTER, SOURCE_WATCH_ZONE_CENTERS).withProperties(
            PropertyFactory.circleColor(WATCH_ZONE_COLOR),
            PropertyFactory.circleStrokeColor(Color.WHITE),
            PropertyFactory.circleStrokeWidth(WATCH_ZONE_CENTER_STROKE_WIDTH),
        )
    )
    // MapLibre places symbols from the top layer down: the app's later symbol layers go first, aircraft labels win.
    // Variable anchors move a label blocked below the dot (e.g. by an aircraft label) to another side instead of
    // dropping it.
    style.addLayer(
        SymbolLayer(LAYER_WATCH_ZONE_LABEL, SOURCE_WATCH_ZONE_CENTERS)
            .withFilter(Expression.has(PROP_ZONE_LABEL))
            .withProperties(
                PropertyFactory.textField(Expression.get(PROP_ZONE_LABEL)),
                PropertyFactory.textFont(arrayOf(LABEL_FONT)),
                PropertyFactory.textVariableAnchor(
                    arrayOf(
                        Property.TEXT_ANCHOR_TOP,
                        Property.TEXT_ANCHOR_BOTTOM,
                        Property.TEXT_ANCHOR_LEFT,
                        Property.TEXT_ANCHOR_RIGHT,
                    )
                ),
                PropertyFactory.textJustify(Property.TEXT_JUSTIFY_AUTO),
                PropertyFactory.textMaxWidth(LABEL_MAX_WIDTH),
                PropertyFactory.textAllowOverlap(false),
                PropertyFactory.textIgnorePlacement(false),
                PropertyFactory.textColor(WATCH_ZONE_COLOR),
                PropertyFactory.textHaloColor(Color.WHITE),
                PropertyFactory.textHaloWidth(1.5f),
            )
    )
    // The area a location watch is being set up for, under all traffic
    style.addLayer(
        FillLayer(LAYER_AREA_FILL, SOURCE_AREA).withProperties(
            PropertyFactory.fillColor(AREA_COLOR),
            PropertyFactory.fillOpacity(AREA_FILL_OPACITY),
        )
    )
    style.addLayer(
        LineLayer(LAYER_AREA_OUTLINE, SOURCE_AREA).withProperties(
            PropertyFactory.lineColor(AREA_COLOR),
            PropertyFactory.lineWidth(2f),
        )
    )
    style.addLayer(
        CircleLayer(LAYER_AREA_CENTER, SOURCE_AREA_CENTER).withProperties(
            PropertyFactory.circleRadius(5f),
            PropertyFactory.circleColor(AREA_COLOR),
            PropertyFactory.circleStrokeColor(Color.WHITE),
            PropertyFactory.circleStrokeWidth(2f),
        )
    )
    style.addLayer(
        LineLayer(LAYER_TRACKS, SOURCE_TRACKS).withProperties(
            PropertyFactory.lineColor(altitudeColor()),
            PropertyFactory.lineWidth(1.5f),
            PropertyFactory.lineOpacity(Expression.product(Expression.literal(0.6f), Expression.get(PROP_OPACITY))),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
    )
    installReplayOthers(style)
    // A day of history: what is still to come dimmed, what was flown up to the cursor solid
    style.addLayer(gapLayer(LAYER_HISTORY_GAPS, SOURCE_HISTORY_GAPS).withFilter(Expression.literal(false)))
    style.addLayer(
        LineLayer(LAYER_HISTORY_FUTURE, SOURCE_HISTORY)
            .withFilter(Expression.literal(false))
            .withProperties(
                PropertyFactory.lineColor(altitudeColor()),
                PropertyFactory.lineWidth(2f),
                PropertyFactory.lineOpacity(HISTORY_FUTURE_OPACITY),
                // Round caps of see-through edges overlap at every point and draw it darker
                PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
            )
    )
    style.addLayer(
        LineLayer(LAYER_HISTORY_PAST, SOURCE_HISTORY)
            .withFilter(Expression.literal(false))
            .withProperties(
                PropertyFactory.lineColor(altitudeColor()),
                PropertyFactory.lineWidth(TRAIL_LINE_WIDTH),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            )
    )
    style.addLayer(
        LineLayer(LAYER_HISTORY_CURSOR, SOURCE_HISTORY_CURSOR).withProperties(
            PropertyFactory.lineColor(altitudeColor()),
            PropertyFactory.lineWidth(Expression.get(PROP_WIDTH)),
            PropertyFactory.lineOpacity(Expression.get(PROP_OPACITY)),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        )
    )
    style.addLayer(
        CircleLayer(LAYER_HISTORY_DOTS, SOURCE_HISTORY_DOTS)
            .withFilter(Expression.literal(false))
            .withProperties(
                PropertyFactory.circleColor(altitudeColor()),
                PropertyFactory.circleRadius(3.5f),
            )
    )
    // Under the trail and the aircraft it leads away from
    style.addLayer(
        LineLayer(LAYER_PREDICTED, SOURCE_TRAIL_HEAD)
            .withFilter(Expression.eq(Expression.get(PROP_KIND), KIND_PREDICTED))
            .withProperties(
                PropertyFactory.lineColor(PREDICTED_PATH_COLOR),
                PropertyFactory.lineWidth(PREDICTED_PATH_WIDTH),
                PropertyFactory.lineOpacity(PREDICTED_PATH_OPACITY),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineDasharray(PREDICTED_PATH_DASH.toTypedArray()),
            )
    )
    style.addLayer(
        CircleLayer(LAYER_PREDICTED_END, SOURCE_TRAIL_HEAD)
            .withFilter(Expression.eq(Expression.get(PROP_KIND), KIND_PREDICTED_END))
            .withProperties(
                PropertyFactory.circleRadius(PREDICTED_END_RADIUS),
                PropertyFactory.circleColor(Color.WHITE),
                PropertyFactory.circleStrokeColor(PREDICTED_PATH_COLOR),
                PropertyFactory.circleStrokeWidth(PREDICTED_END_STROKE_WIDTH),
            )
    )
    style.addLayer(gapLayer(LAYER_TRAIL_GAPS, SOURCE_TRAIL_GAPS))
    style.addLayer(
        LineLayer(LAYER_TRAIL, SOURCE_TRAIL).withProperties(
            PropertyFactory.lineColor(altitudeColor()),
            PropertyFactory.lineWidth(TRAIL_LINE_WIDTH),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
    )
    style.addLayer(
        LineLayer(LAYER_TRAIL_HEAD, SOURCE_TRAIL_HEAD)
            .withFilter(Expression.eq(Expression.get(PROP_KIND), KIND_HEAD))
            .withProperties(
                PropertyFactory.lineColor(altitudeColor()),
                PropertyFactory.lineWidth(TRAIL_LINE_WIDTH),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            )
    )
    installWorldAirports(style)
    // Over the trails that lead to it, under all aircraft, which keep their taps.
    // The base map's names make room for it.
    style.addLayer(
        SymbolLayer(LAYER_AIRPORT, SOURCE_AIRPORT).apply { setMaxZoom(CLOSE_ZOOM) }.withProperties(
            PropertyFactory.iconImage(IMAGE_AIRPORT),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(false),
            PropertyFactory.textField(
                Expression.concat(Expression.get(PROP_CODE), Expression.literal("\n"), Expression.get(PROP_NAME))
            ),
            PropertyFactory.textFont(arrayOf(LABEL_FONT)),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textMaxWidth(AIRPORT_LABEL_MAX_WIDTH),
            PropertyFactory.textLineHeight(LABEL_LINE_HEIGHT),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(false),
            PropertyFactory.textColor(Color.BLACK),
            PropertyFactory.textHaloColor(Color.WHITE),
            PropertyFactory.textHaloWidth(SELECTED_LABEL_HALO),
        )
    )
    // Fades out from the ring's edge, so it lifts the ring off light and dark maps alike
    style.addLayer(
        CircleLayer(LAYER_SELECTED_SHADOW, SOURCE_SELECTED).withProperties(
            PropertyFactory.circleColor(Color.BLACK),
            PropertyFactory.circleOpacity(SELECTED_SHADOW_OPACITY),
        )
    )
    // Like the selected aircraft, dimmed and grey: the selection where it was last seen
    style.addLayer(
        CircleLayer(LAYER_LAST_SEEN_RING, SOURCE_LAST_SEEN).withProperties(
            PropertyFactory.circleColor(Color.WHITE),
            PropertyFactory.circleOpacity(SELECTED_RING_OPACITY * LAST_SEEN_OPACITY),
        )
    )
    style.addLayer(
        SymbolLayer(LAYER_LAST_SEEN, SOURCE_LAST_SEEN).withProperties(
            PropertyFactory.iconImage(Expression.get(PROP_ICON)),
            PropertyFactory.iconRotate(Expression.coalesce(Expression.get(PROP_TRACK), Expression.literal(0))),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconColor(altitudeColor()),
            PropertyFactory.iconOpacity(LAST_SEEN_OPACITY),
        )
    )
    style.addLayer(
        SymbolLayer(LAYER_LAST_SEEN_LABEL, SOURCE_LAST_SEEN).withProperties(
            PropertyFactory.textField(Expression.get(PROP_LABEL)),
            PropertyFactory.textFont(arrayOf(LABEL_FONT)),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true),
            PropertyFactory.textColor(Color.BLACK),
            PropertyFactory.textHaloColor(Color.WHITE),
            PropertyFactory.textHaloWidth(SELECTED_LABEL_HALO),
            PropertyFactory.textOpacity(LAST_SEEN_OPACITY),
        )
    )
    style.addLayer(
        CircleLayer(LAYER_SELECTED_RING, SOURCE_SELECTED).withProperties(
            PropertyFactory.circleColor(Color.WHITE),
            PropertyFactory.circleOpacity(SELECTED_RING_OPACITY),
        )
    )
    // MapLibre strokes a circle outside its radius, so the edge starts where the ring's stroke ends
    style.addLayer(
        CircleLayer(LAYER_PINNED_EDGE, SOURCE_TRAFFIC).withProperties(
            PropertyFactory.circleOpacity(0f),
            PropertyFactory.circleStrokeWidth(PINNED_EDGE_WIDTH),
            PropertyFactory.circleStrokeColor(Color.BLACK),
            PropertyFactory.circleStrokeOpacity(Expression.product(Expression.literal(PINNED_EDGE_OPACITY), fadeOpacity())),
        ).withFilter(Expression.literal(false))
    )
    style.addLayer(
        CircleLayer(LAYER_PINNED_RING, SOURCE_TRAFFIC).withProperties(
            PropertyFactory.circleOpacity(0f),
            PropertyFactory.circleStrokeWidth(PINNED_RING_WIDTH),
            PropertyFactory.circleStrokeColor(Color.WHITE),
            PropertyFactory.circleStrokeOpacity(fadeOpacity()),
        ).withFilter(Expression.literal(false))
    )
    style.addLayer(
        SymbolLayer(LAYER_TRAFFIC, SOURCE_TRAFFIC).withProperties(
            PropertyFactory.iconImage(Expression.get(PROP_ICON)),
            PropertyFactory.iconRotate(Expression.coalesce(Expression.get(PROP_TRACK), Expression.literal(0))),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconColor(altitudeColor()),
            PropertyFactory.iconOpacity(fadeOpacity()),
        )
    )
    style.addLayer(badgeLayer(LAYER_MILITARY, SOURCE_TRAFFIC, IMAGE_MILITARY, fadeOpacity()))
    style.addLayer(badgeLayer(LAYER_WATCH, SOURCE_TRAFFIC, IMAGE_WATCH, fadeOpacity()))
    style.addLayer(
        SymbolLayer(LAYER_LABELS, SOURCE_TRAFFIC).apply { setMinZoom(LABELS_MIN_ZOOM) }.withProperties(
            PropertyFactory.textField(flagLabelField()),
            PropertyFactory.textFont(arrayOf(LABEL_FONT)),
            // More lines go downwards, the first one stays where it is
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textMaxWidth(LABEL_MAX_WIDTH),
            PropertyFactory.textLineHeight(LABEL_LINE_HEIGHT),
            PropertyFactory.textAllowOverlap(false),
            PropertyFactory.textOptional(true),
            PropertyFactory.textColor(Color.BLACK),
            PropertyFactory.textHaloColor(Color.WHITE),
            PropertyFactory.textHaloWidth(1.5f),
            PropertyFactory.textOpacity(fadeOpacity()),
        )
    )
    style.addLayer(
        SymbolLayer(LAYER_SELECTED, SOURCE_SELECTED).withProperties(
            PropertyFactory.iconImage(Expression.get(PROP_ICON)),
            PropertyFactory.iconRotate(Expression.coalesce(Expression.get(PROP_TRACK), Expression.literal(0))),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconColor(altitudeColor()),
            PropertyFactory.iconOpacity(Expression.get(PROP_OPACITY)),
        )
    )
    style.addLayer(badgeLayer(LAYER_SELECTED_MILITARY, SOURCE_SELECTED, IMAGE_MILITARY, Expression.get(PROP_OPACITY)))
    style.addLayer(badgeLayer(LAYER_SELECTED_WATCH, SOURCE_SELECTED, IMAGE_WATCH, Expression.get(PROP_OPACITY)))
    // Its own layer, so tapping the label does not count as tapping the aircraft
    style.addLayer(
        SymbolLayer(LAYER_SELECTED_LABEL, SOURCE_SELECTED).withProperties(
            PropertyFactory.textField(flagLabelField()),
            PropertyFactory.textFont(arrayOf(LABEL_FONT)),
            // Just below the ring, which shrinks with the zoom
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textMaxWidth(LABEL_MAX_WIDTH),
            PropertyFactory.textLineHeight(LABEL_LINE_HEIGHT),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textColor(Color.BLACK),
            PropertyFactory.textHaloColor(Color.WHITE),
            PropertyFactory.textHaloWidth(SELECTED_LABEL_HALO),
        )
    )
    installCloseAirportNames(style)
    style.addLayer(
        closeAirportNameLayer(
            SymbolLayer(LAYER_AIRPORT_NAME, SOURCE_AIRPORT),
            closeAirportLabel(names = listOf(PROP_NAME), codes = listOf(PROP_CODE)),
        ).withProperties(
            PropertyFactory.textFont(arrayOf(SELECTED_AIRPORT_NAME_FONT)),
            PropertyFactory.textHaloWidth(SELECTED_LABEL_HALO),
        )
    )
    style.addLayer(
        CircleLayer(LAYER_ME, SOURCE_ME).withProperties(
            PropertyFactory.circleColor(Color.parseColor("#1E88E5")),
            PropertyFactory.circleStrokeColor(Color.WHITE),
            PropertyFactory.circleStrokeWidth(2.5f),
        )
    )
    style.applyScales(halo, scales)
    log(TAG) { "Layers installed" }
}

/** Returns the ids of the overlays that failed, what they had on the map is removed again. */
private fun applyOverlayOps(style: Style, ops: List<OverlayOp>, scales: MapScales, radarOpacity: Float): Set<String> {
    val failed = mutableSetOf<String>()
    ops.forEach { op ->
        val spec = op.spec
        if (spec.id in failed) return@forEach
        try {
            when (op) {
                is OverlayOp.RemoveLayers -> spec.layerIds.forEach { style.removeLayer(it) }
                is OverlayOp.RemoveSource -> spec.sourceIds.forEach { style.removeSource(it) }
                is OverlayOp.AddSource -> overlaySources(spec).forEach { style.addSource(it) }
                is OverlayOp.AddLayers -> {
                    // The overlay to go below may have failed and left no layer
                    val below = op.belowLayerId?.takeIf { style.getLayer(it) != null } ?: LAYER_WATCH_ZONE_FILL
                    overlayLayers(spec, scales, radarOpacity).forEach { style.addLayerBelow(it, below) }
                    jetLayer(spec)?.let { style.addLayerBelow(it, jetBelowLayerId(style)) }
                }
            }
        } catch (e: Exception) {
            log(TAG, WARN) { "Overlay ${spec.id} failed at ${op::class.simpleName}: ${e.asLog()}" }
            failed += spec.id
            // One failing removal must not leave the rest of a partial install behind
            val removals = spec.layerIds.map { id -> { style.removeLayer(id) } } +
                spec.sourceIds.map { id -> { style.removeSource(id) } }
            removals.forEach { remove ->
                try {
                    remove()
                } catch (cleanup: Exception) {
                    log(TAG, WARN) { "Removing overlay ${spec.id} failed: ${cleanup.asLog()}" }
                }
            }
        }
    }
    return failed
}

private fun overlaySources(spec: OverlaySpec): List<Source> {
    val tileSet = overlayTileSet(spec, spec.tiles, spec.minZoom, spec.maxZoom).apply {
        if (spec.attribution.isNotEmpty()) attribution = spec.attribution
    }
    return when (val drawing = spec.drawing) {
        is OverlaySpec.Raster -> listOf(RasterSource(spec.sourceId, tileSet, drawing.tileSize))
        is OverlaySpec.Vector -> listOf(VectorSource(spec.sourceId, tileSet))
        is OverlaySpec.Wind -> listOfNotNull(
            VectorSource(spec.sourceId, tileSet),
            // No attribution, the barb source's already goes into the credits
            drawing.jet?.let { jet ->
                RasterSource(spec.jetSourceId, overlayTileSet(spec, jet.tiles, jet.minZoom, jet.maxZoom), jet.tileSize)
            },
        )
    }
}

private fun overlayTileSet(spec: OverlaySpec, tiles: String, minZoom: Int, maxZoom: Int) =
    TileSet(TILEJSON_VERSION, tiles).apply {
        setMinZoom(minZoom.toFloat())
        setMaxZoom(maxZoom.toFloat())
        spec.bounds?.let { setBounds(it.west.toFloat(), it.south.toFloat(), it.east.toFloat(), it.north.toFloat()) }
    }

/** Bottom to top, as [OverlaySpec.layerIds]. */
private fun overlayLayers(spec: OverlaySpec, scales: MapScales, radarOpacity: Float): List<Layer> = when (val drawing = spec.drawing) {
    is OverlaySpec.Raster -> listOf(
        RasterLayer(spec.rasterLayerId, spec.sourceId)
            .withProperties(PropertyFactory.rasterOpacity(OverlayLayers.rasterOpacity(spec.id, radarOpacity))),
    )
    is OverlaySpec.Vector -> {
        val lineColor = overlayColor(drawing.lineColor, drawing.colorProperty)
        listOfNotNull<Layer>(
            // Line features would otherwise be filled as if closed
            FillLayer(spec.fillLayerId, spec.sourceId)
                .withSourceLayer(drawing.sourceLayer)
                .withFilter(Expression.eq(Expression.geometryType(), Expression.literal("Polygon")))
                .withProperties(
                    PropertyFactory.fillColor(overlayColor(drawing.fillColor, drawing.colorProperty)),
                    PropertyFactory.fillOpacity(drawing.fillOpacity.toFloat()),
                ),
            LineLayer(spec.lineLayerId, spec.sourceId)
                .withSourceLayer(drawing.sourceLayer)
                .withProperties(
                    PropertyFactory.lineColor(lineColor),
                    PropertyFactory.lineWidth(drawing.lineWidth.toFloat()),
                ),
            drawing.labelProperty?.let { property ->
                SymbolLayer(spec.labelLayerId, spec.sourceId)
                    .withSourceLayer(drawing.sourceLayer)
                    .apply { setMinZoom(OVERLAY_LABELS_MIN_ZOOM) }
                    .withProperties(
                        PropertyFactory.textField(Expression.get(property)),
                        PropertyFactory.textFont(arrayOf(LABEL_FONT)),
                        overlayLabelSize(scales),
                        PropertyFactory.textLineHeight(LABEL_LINE_HEIGHT),
                        PropertyFactory.textColor(lineColor),
                        PropertyFactory.textHaloColor(Color.WHITE),
                        PropertyFactory.textHaloWidth(SELECTED_LABEL_HALO),
                    )
            },
        )
    }
    is OverlaySpec.Wind -> listOf(
        SymbolLayer(spec.barbLayerId, spec.sourceId)
            .withSourceLayer(drawing.sourceLayer)
            .withProperties(*WindBarbs.layerProperties(drawing)),
    )
}

/** The jet's tiles carry their colours and opacity, it only fades out when zooming in. */
private fun jetLayer(spec: OverlaySpec): Layer? {
    if ((spec.drawing as? OverlaySpec.Wind)?.jet == null) return null
    return RasterLayer(spec.jetLayerId, spec.jetSourceId)
        // Fully faded, so MapLibre neither draws nor fetches it
        .apply { setMaxZoom(JET_FADED_ZOOM) }
        .withProperties(
            PropertyFactory.rasterOpacity(
                Expression.interpolate(
                    Expression.linear(),
                    Expression.zoom(),
                    Expression.stop(JET_FADE_START_ZOOM, 1f),
                    Expression.stop(JET_FADED_ZOOM, 0f),
                )
            ),
            PropertyFactory.rasterFadeDuration(0f),
            PropertyFactory.rasterResampling(Property.RASTER_RESAMPLING_LINEAR),
        )
}

private fun jetBelowLayerId(style: Style): String {
    val layers = style.layers
    val symbols = layers.filterIsInstance<SymbolLayer>().mapTo(HashSet()) { it.id }
    return OverlayLayers.jetBelowLayerId(layers.map { it.id }, symbols) ?: LAYER_WATCH_ZONE_FILL
}

private fun overlayLabelSize(scales: MapScales) = PropertyFactory.textSize(
    Expression.interpolate(
        Expression.linear(),
        Expression.zoom(),
        Expression.stop(OVERLAY_LABELS_MIN_ZOOM, scales.textSize(OVERLAY_LABEL_MIN_SIZE)),
        Expression.stop(OVERLAY_LABELS_FULL_SIZE_ZOOM, scales.textSize(OVERLAY_LABEL_SIZE)),
    )
)

/** For the overlays already on the map, those added later are built at the current sizes. */
private fun Style.applyOverlayScales(overlays: List<OverlaySpec>, scales: MapScales) {
    overlays.filter { it.drawing is OverlaySpec.Vector }.forEach { spec ->
        getLayer(spec.labelLayerId)?.setProperties(overlayLabelSize(scales))
    }
}

/**
 * `to-color` takes the first of its values that is a colour, so a feature without a valid [property]
 * keeps [color] (MapLibre style spec; the Android `Expression.toColor()` takes only one value).
 */
private fun overlayColor(color: String, property: String?): Expression = if (property == null) {
    Expression.toColor(Expression.literal(color))
} else {
    Expression("to-color", Expression.get(property), Expression.literal(color))
}

/** The flag image before the label's text, the plain label without a flag. */
private fun flagLabelField(): Expression {
    val flag = Expression.formatEntry(Expression.image(Expression.get(PROP_FLAG_IMAGE)))
    return Expression.switchCase(
        Expression.all(Expression.has(PROP_FLAG_IMAGE), Expression.has(PROP_FLAG_TEXT)),
        Expression.format(flag, Expression.formatEntry(Expression.get(PROP_FLAG_TEXT))),
        Expression.has(PROP_FLAG_IMAGE),
        Expression.format(flag),
        Expression.format(Expression.formatEntry(Expression.get(PROP_LABEL))),
    )
}

internal fun aircraftIcon(context: Context): Bitmap =
    AppCompatResources.getDrawable(context, R.drawable.ic_map_aircraft)!!.toBitmap()

private fun militaryBadge(context: Context): Bitmap =
    AppCompatResources.getDrawable(context, R.drawable.ic_map_military_badge)!!.toBitmap()

private fun watchBadge(context: Context): Bitmap =
    AppCompatResources.getDrawable(context, R.drawable.ic_map_watch_badge)!!.toBitmap()

private fun airportIcon(context: Context): Bitmap =
    AppCompatResources.getDrawable(context, R.drawable.ic_map_airport)!!.toBitmap()

private fun airportFeatures(airport: AirportTarget?): FeatureCollection {
    val lat = airport?.latitude
    val lon = airport?.longitude
    if (airport == null || lat == null || lon == null) return FeatureCollection.fromFeatures(emptyList())
    val feature = Feature.fromGeometry(Point.fromLngLat(lon, lat)).apply {
        addStringProperty(PROP_CODE, airport.code)
        addStringProperty(PROP_NAME, airport.name)
    }
    return FeatureCollection.fromFeature(feature)
}

/**
 * Every airport the base map's tiles carry, drawn the same in every style and tappable. Airports with an IATA
 * code show from [WORLD_AIRPORTS_MIN_ZOOM], the many small ones with only an ICAO code from
 * [WORLD_AIRPORTS_ICAO_MIN_ZOOM].
 */
private fun installWorldAirports(style: Style) {
    if (style.getSource(SOURCE_BASE_MAP) == null) return
    // Some styles draw these airports themselves, some not at all; ours replace theirs, or each would show twice
    style.layers
        .filterIsInstance<SymbolLayer>()
        .filter { it.sourceLayer == SOURCE_LAYER_AERODROMES }
        .forEach { it.setProperties(PropertyFactory.visibility(Property.NONE)) }
    val layers = listOf(
        worldAirportLayer(LAYER_WORLD_AIRPORTS_ICAO, TILE_ICAO, WORLD_AIRPORTS_ICAO_MIN_ZOOM, iataLayer = false),
        worldAirportLayer(LAYER_WORLD_AIRPORTS, TILE_IATA, WORLD_AIRPORTS_MIN_ZOOM, iataLayer = true),
    )
    // Below the place labels, as the styles' own airport layer sits: where they collide, city and town names win
    // over airport codes, and the IATA layer, added last, sits on top so airports with an IATA code win over
    // ICAO-only airfields
    val firstPlaceLabel = style.layers
        .filterIsInstance<SymbolLayer>()
        .firstOrNull { it.sourceLayer == SOURCE_LAYER_PLACES }
    layers.forEach { layer ->
        if (firstPlaceLabel != null) style.addLayerBelow(layer, firstPlaceLabel.id) else style.addLayer(layer)
    }
}

private fun worldAirportLayer(id: String, codeProperty: String, minZoom: Float, iataLayer: Boolean): SymbolLayer =
    SymbolLayer(id, SOURCE_BASE_MAP)
        .withSourceLayer(SOURCE_LAYER_AERODROMES)
        .withFilter(worldAirportFilter(iataLayer, highlight = null))
        .apply {
            setMinZoom(minZoom)
            setMaxZoom(CLOSE_ZOOM)
        }
        .withProperties(
            PropertyFactory.iconImage(IMAGE_AIRPORT),
            // Aircraft labels are placed before these layers and would otherwise hide airports with ground traffic
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.textField(Expression.get(codeProperty)),
            PropertyFactory.textFont(arrayOf(LABEL_FONT)),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            // A crowded spot still shows the airport, without its code
            PropertyFactory.textOptional(true),
            PropertyFactory.textColor(Color.BLACK),
            PropertyFactory.textHaloColor(Color.WHITE),
            PropertyFactory.textHaloWidth(WORLD_AIRPORT_LABEL_HALO),
        )

/**
 * From [CLOSE_ZOOM] the base map draws runways and aprons and the airports' icons give way to their names, above
 * the aircraft parked there.
 */
private fun installCloseAirportNames(style: Style) {
    if (style.getSource(SOURCE_BASE_MAP) == null) return
    val text = closeAirportLabel(names = listOf(TILE_NAME_LATIN, TILE_NAME_EN, TILE_NAME), codes = listOf(TILE_IATA, TILE_ICAO))
    listOf(LAYER_WORLD_AIRPORT_NAMES_ICAO to false, LAYER_WORLD_AIRPORT_NAMES to true).forEach { (id, iataLayer) ->
        style.addLayer(
            closeAirportNameLayer(
                SymbolLayer(id, SOURCE_BASE_MAP)
                    .withSourceLayer(SOURCE_LAYER_AERODROMES)
                    .withFilter(worldAirportFilter(iataLayer, highlight = null)),
                text,
            )
        )
    }
}

private fun closeAirportNameLayer(layer: SymbolLayer, text: Expression): SymbolLayer = layer
    .apply { setMinZoom(CLOSE_ZOOM) }
    .withProperties(
        PropertyFactory.textField(text),
        PropertyFactory.textFont(arrayOf(LABEL_FONT)),
        PropertyFactory.textMaxWidth(AIRPORT_LABEL_MAX_WIDTH),
        PropertyFactory.textLineHeight(LABEL_LINE_HEIGHT),
        // Neither hides the aircraft labels nor is hidden by them
        PropertyFactory.textAllowOverlap(true),
        PropertyFactory.textIgnorePlacement(true),
        PropertyFactory.textColor(Color.BLACK),
        PropertyFactory.textHaloColor(Color.WHITE),
        PropertyFactory.textHaloWidth(WORLD_AIRPORT_LABEL_HALO),
    )

/** The first present of [names], else of [codes]; without [CLOSE_AIRPORT_LABEL_NAMES] only the codes. */
private fun closeAirportLabel(names: List<String>, codes: List<String>): Expression {
    val properties = if (CLOSE_AIRPORT_LABEL_NAMES) names + codes else codes
    val cases = properties.dropLast(1).flatMap { listOf(tileCodePresent(it), Expression.get(it)) }
    val fallback = Expression.get(properties.last())
    return if (cases.isEmpty()) fallback else Expression.switchCase(*cases.toTypedArray(), fallback)
}

/**
 * The IATA layer takes airports with an IATA code, the ICAO layer those with only an ICAO code. [highlight] is
 * left to its own layer.
 */
private fun worldAirportFilter(iataLayer: Boolean, highlight: AirportTarget?): Expression {
    // counterpart: tileAirportRef
    val codes = if (iataLayer) {
        tileCodePresent(TILE_IATA)
    } else {
        Expression.all(Expression.not(tileCodePresent(TILE_IATA)), tileCodePresent(TILE_ICAO))
    }
    val notHighlight = listOfNotNull(
        highlight?.iataCode?.let { tileCodeOtherThan(TILE_IATA, it) },
        highlight?.icaoCode?.let { tileCodeOtherThan(TILE_ICAO, it) },
    )
    return Expression.all(codes, *notHighlight.toTypedArray())
}

// Expressions have no trim (MapLibre Android 13.6.1), whitespace up to an ICAO code's length stands in for blank
private fun tileCodePresent(property: String): Expression = Expression.not(
    Expression.`in`(
        Expression.coalesce(Expression.get(property), Expression.literal("")),
        Expression.literal(arrayOf("", " ", "  ", "   ", "    ")),
    )
)

private fun tileCodeOtherThan(property: String, code: String): Expression =
    Expression.neq(Expression.coalesce(Expression.get(property), Expression.literal("")), Expression.literal(code))

private val AirportTarget.iataCode: String?
    get() = when (this) {
        is AirportTarget.Full -> airport.iata
        is AirportTarget.Partial -> ref.iata
    }

private val AirportTarget.icaoCode: String?
    get() = when (this) {
        is AirportTarget.Full -> airport.icao
        is AirportTarget.Partial -> ref.icao
    }

/** Null unless a string or number, tile properties carry no type. */
private fun Feature.tileString(property: String): String? = (getProperty(property) as? JsonPrimitive)
    ?.takeIf { it.isString || it.isNumber }
    ?.asString

/**
 * Every size of the app's own layers that follows [scales], and the halos, which follow each aircraft's image and
 * icon scale and are set again when the shape images load. A layer the style lacks is skipped.
 */
internal fun Style.applyScales(halo: HaloReach, scales: MapScales) {
    val icon = scales.icon
    fun size(id: String, vararg properties: PropertyValue<*>) {
        getLayer(id)?.setProperties(*properties)
    }
    val selectedLabelSize = PropertyFactory.textSize(scales.textSize(SELECTED_LABEL_SIZE))

    size(LAYER_WATCH_ZONE_CENTER, PropertyFactory.circleRadius(WATCH_ZONE_CENTER_RADIUS * icon))
    size(
        LAYER_WATCH_ZONE_LABEL,
        PropertyFactory.textSize(scales.textSize(LABEL_SIZE)),
        PropertyFactory.textRadialOffset(scales.em(WATCH_ZONE_LABEL_OFFSET, LABEL_SIZE)),
    )
    listOf(LAYER_WORLD_AIRPORTS, LAYER_WORLD_AIRPORTS_ICAO).forEach {
        size(
            it,
            PropertyFactory.iconSize(WORLD_AIRPORT_ICON_SIZE * icon),
            PropertyFactory.textSize(scales.textSize(WORLD_AIRPORT_LABEL_SIZE)),
            PropertyFactory.textOffset(arrayOf(0f, scales.em(WORLD_AIRPORT_LABEL_OFFSET, WORLD_AIRPORT_LABEL_SIZE))),
        )
    }
    listOf(LAYER_WORLD_AIRPORT_NAMES, LAYER_WORLD_AIRPORT_NAMES_ICAO, LAYER_AIRPORT_NAME).forEach {
        size(it, PropertyFactory.textSize(scales.textSize(CLOSE_AIRPORT_LABEL_SIZE)))
    }
    size(
        LAYER_AIRPORT,
        PropertyFactory.iconSize(icon),
        selectedLabelSize,
        PropertyFactory.textOffset(arrayOf(0f, scales.em(AIRPORT_LABEL_OFFSET, SELECTED_LABEL_SIZE))),
    )
    size(LAYER_SELECTED_SHADOW, *haloShadow(halo, icon))
    size(LAYER_LAST_SEEN_RING, haloRing(halo, icon))
    size(LAYER_LAST_SEEN, PropertyFactory.iconSize(aircraftIconSize(SELECTED_ICON_FACTOR, icon)))
    size(LAYER_LAST_SEEN_LABEL, selectedLabelSize, haloLabelOffset(halo, scales))
    size(LAYER_SELECTED_RING, haloRing(halo, icon))
    size(LAYER_PINNED_EDGE, pinnedEdge(halo, icon))
    size(LAYER_PINNED_RING, pinnedRing(halo, icon))
    size(LAYER_TRAFFIC, PropertyFactory.iconSize(aircraftIconSize(1f, icon)))
    size(LAYER_MILITARY, badgeIconSize(1f, icon), *trafficBadgeOffset(MILITARY_BADGE_SIDE, icon))
    size(LAYER_WATCH, badgeIconSize(1f, icon), *trafficBadgeOffset(WATCH_BADGE_SIDE, icon))
    size(LAYER_LABELS, labelTextSize(scales), labelTextOffset(scales))
    size(LAYER_SELECTED, PropertyFactory.iconSize(aircraftIconSize(SELECTED_ICON_FACTOR, icon)))
    size(
        LAYER_SELECTED_MILITARY,
        badgeIconSize(SELECTED_ICON_FACTOR, icon),
        selectedBadgeOffset(halo, MILITARY_BADGE_SIDE, icon),
    )
    size(
        LAYER_SELECTED_WATCH,
        badgeIconSize(SELECTED_ICON_FACTOR, icon),
        selectedBadgeOffset(halo, WATCH_BADGE_SIDE, icon),
    )
    size(LAYER_SELECTED_LABEL, selectedLabelSize, haloLabelOffset(halo, scales))
    size(LAYER_ME, PropertyFactory.circleRadius(ME_RADIUS * icon))
}

/** The base map's symbol sizes as its style set them, so sizing the same style again starts from those. */
internal class BaseMapSizes {
    var style: Style? = null
    val layers = mutableMapOf<String, BaseSymbolSizes>()
}

/**
 * Sizes the base map's own labels by [scales], and the icons their text sits on (road shields). Other base map
 * icons keep their size. [sizes] keeps the style's original sizes, one holder per map.
 */
internal fun Style.applyBaseMapScales(scales: MapScales, sizes: BaseMapSizes) {
    if (sizes.style !== this) {
        sizes.style = this
        sizes.layers.clear()
    }
    layers.filterIsInstance<SymbolLayer>().filterNot { isAppLayer(it.id) }.forEach { layer ->
        try {
            val original = sizes.layers[layer.id]
                ?: layer.baseSymbolSizes()?.also { sizes.layers[layer.id] = it }
                ?: return@forEach
            val scaled = original.scaled(scales)
            val properties = listOfNotNull(
                scaled.textSize?.toSizeProperty({ PropertyFactory.textSize(it) }, { PropertyFactory.textSize(it) }),
                scaled.iconSize?.toSizeProperty({ PropertyFactory.iconSize(it) }, { PropertyFactory.iconSize(it) }),
            )
            if (properties.isNotEmpty()) layer.setProperties(*properties.toTypedArray())
        } catch (e: Exception) {
            log(TAG, WARN) { "Base map layer ${layer.id} keeps its sizes: ${e.asLog()}" }
        }
    }
}

/** Null without text. */
private fun SymbolLayer.baseSymbolSizes(): BaseSymbolSizes? {
    val text = textField.raw ?: return null
    return BaseSymbolSizes(
        textSize = textSize.raw,
        iconSize = iconSize.raw,
        textOnIcon = isTextOnIcon(
            iconImage = iconImage.raw,
            textField = text,
            textAnchor = textAnchor.raw,
            textOffset = textOffset.raw,
        ),
    )
}

/** An expression arrives as JSON whatever the property's type, so the value is read untyped. */
private val PropertyValue<*>.raw: Any?
    get() = value

private fun JsonElement.toSizeProperty(
    constant: (Float) -> PropertyValue<Float>,
    expression: (Expression) -> PropertyValue<Expression>,
): PropertyValue<*>? = when {
    this is JsonPrimitive && isNumber -> constant(asFloat)
    this is JsonArray -> expression(Expression.Converter.convert(this))
    else -> null
}

/** The aircraft labels' size, which shrinks further out. */
private fun labelTextSize(scales: MapScales) = PropertyFactory.textSize(
    // MapLibre takes a zoom interpolation only at the top of an expression, so each stop is scaled on its own
    Expression.interpolate(
        Expression.linear(),
        Expression.zoom(),
        Expression.stop(LABELS_MIN_ZOOM, scales.textSize(LABEL_MIN_SIZE)),
        Expression.stop(LABELS_FULL_SIZE_ZOOM, scales.textSize(LABEL_SIZE)),
    )
)

private fun labelTextOffset(scales: MapScales) = PropertyFactory.textOffset(arrayOf(0f, aircraftLabelOffsetEm(scales)))

/**
 * Upright above the aircraft whatever its heading, sized and placed by [applyScales]. The settings hide it by filter,
 * visibility is what hides the selected layers under the follow mark.
 */
private fun badgeLayer(id: String, source: String, image: String, opacity: Expression): SymbolLayer = SymbolLayer(id, source)
    .withFilter(Expression.literal(false))
    .withProperties(
        PropertyFactory.iconImage(image),
        PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconIgnorePlacement(true),
        PropertyFactory.iconOpacity(opacity),
    )

private fun badgeIconSize(factor: Float, icon: Float) =
    PropertyFactory.iconSize(zoomScaled(factor, icon) { Expression.literal(badgeSize(it, icon)) })

/** On the right for [side] 1 and the left for -1. */
private fun trafficBadgeOffset(side: Float, icon: Float): Array<PropertyValue<*>> = arrayOf(
    PropertyFactory.iconTranslate(
        zoomScaled(1f, icon) { Expression.literal(arrayOf(side * trafficBadgeShift(it), -trafficBadgeShift(it))) }
    ),
    PropertyFactory.iconTranslateAnchor(Property.ICON_TRANSLATE_ANCHOR_VIEWPORT),
)

/** On the right for [side] 1 and the left for -1, at the halo's edge. icon-translate takes no feature data. */
private fun selectedBadgeOffset(halo: HaloReach, side: Float, icon: Float) = PropertyFactory.iconOffset(
    zoomScaled(SELECTED_ICON_FACTOR, icon) { size ->
        halo.offsets { radius ->
            val offset = selectedBadgeIconOffset(size, icon, radius)
            arrayOf(side * offset, -offset)
        }
    }
)

private fun selectedShadowBlur(radius: Float): Float = SELECTED_SHADOW_WIDTH / (radius + SELECTED_SHADOW_WIDTH)

/**
 * How far the aircraft images reach from their centres in dp: the generic image, and the shape images by
 * name. [maxScale] is the largest icon scale the shape images are drawn at.
 */
internal class HaloReach(val generic: Float, val shapes: Map<String, Float> = emptyMap(), val maxScale: Float = 1f) {
    fun radius(image: String, iconScale: Float): Float = haloRadius(shapes[image] ?: generic, iconScale)
}

private fun haloRing(halo: HaloReach, icon: Float) =
    PropertyFactory.circleRadius(zoomScaled(SELECTED_ICON_FACTOR, icon) { halo.radiusAt(it) })

private fun pinnedRing(halo: HaloReach, icon: Float) = PropertyFactory.circleRadius(zoomScaled(1f, icon) { halo.radiusAt(it) })

private fun pinnedEdge(halo: HaloReach, icon: Float) = PropertyFactory.circleRadius(
    zoomScaled(1f, icon) { Expression.sum(halo.radiusAt(it), Expression.literal(PINNED_RING_WIDTH)) }
)

// counterpart: selectedShadowBlur
private fun haloShadow(halo: HaloReach, icon: Float): Array<PropertyValue<*>> {
    fun shadowRadius(size: Float) = Expression.sum(halo.radiusAt(size), Expression.literal(SELECTED_SHADOW_WIDTH))
    return arrayOf(
        PropertyFactory.circleRadius(zoomScaled(SELECTED_ICON_FACTOR, icon) { shadowRadius(it) }),
        PropertyFactory.circleBlur(
            zoomScaled(SELECTED_ICON_FACTOR, icon) {
                Expression.division(Expression.literal(SELECTED_SHADOW_WIDTH), shadowRadius(it))
            }
        ),
    )
}

private fun haloLabelOffset(halo: HaloReach, scales: MapScales): PropertyValue<*> {
    val labelSize = scales.textSize(SELECTED_LABEL_SIZE)
    return PropertyFactory.textOffset(
        zoomScaled(SELECTED_ICON_FACTOR, scales.icon) { size ->
            halo.offsets { radius -> arrayOf(0f, haloLabelOffsetEm(size, radius, labelSize)) }
        }
    )
}

/** Each feature's halo radius at icon [size]. */
// counterpart: haloRadius
private fun HaloReach.radiusAt(size: Float): Expression {
    val farthest = if (shapes.isEmpty()) {
        Expression.literal(generic)
    } else {
        Expression.match(
            Expression.get(PROP_ICON),
            Expression.literal(generic),
            *shapes.map { (image, dp) -> Expression.stop(image, Expression.literal(dp)) }.toTypedArray(),
        )
    }
    return Expression.product(
        Expression.literal(size),
        Expression.sum(Expression.product(farthest, Expression.get(PROP_ICON_SCALE)), Expression.literal(HALO_PADDING)),
    )
}

/**
 * [offset] for each feature's halo radius at icon size 1. Expressions can't build an array from feature data,
 * but the offsets are linear in the icon scale, so interpolating literal arrays between scale 0 and
 * [HaloReach.maxScale] is exact. Without shape images every aircraft is the generic one at scale 1.
 */
private fun HaloReach.offsets(offset: (radius: Float) -> Array<Float>): Expression {
    if (shapes.isEmpty()) return Expression.literal(offset(haloRadius(generic, 1f)))
    fun scaled(farthest: Float) = Expression.interpolate(
        Expression.linear(),
        Expression.get(PROP_ICON_SCALE),
        Expression.stop(0f, Expression.literal(offset(haloRadius(farthest, 0f)))),
        Expression.stop(maxScale, Expression.literal(offset(haloRadius(farthest, maxScale)))),
    )
    return Expression.match(
        Expression.get(PROP_ICON),
        scaled(generic),
        *shapes.map { (image, dp) -> Expression.stop(image, scaled(dp)) }.toTypedArray(),
    )
}

// counterpart: MapWatches.matches, for the followed mark
private fun watchFilter(watches: MapWatches?): Expression {
    if (watches == null || watches.isEmpty) return Expression.literal(false)
    fun member(value: Expression, values: Collection<String>) =
        values.takeIf { it.isNotEmpty() }?.let { Expression.`in`(value, Expression.literal(it.toTypedArray())) }
    // toFeature leaves out what the aircraft doesn't send
    val terms = listOfNotNull(
        member(Expression.coalesce(Expression.get(PROP_WATCH_HEX), Expression.literal("")), watches.hexes),
        member(Expression.coalesce(Expression.get(PROP_CALLSIGN), Expression.literal("")), watches.callsigns.keys),
        member(Expression.coalesce(Expression.get(PROP_SQUAWK), Expression.literal("")), watches.squawks.keys),
    )
    return Expression.any(*terms.toTypedArray())
}

/** Whole continents at once need small icons, or they merge into one surface. */
private fun aircraftIconSize(factor: Float, icon: Float): Expression =
    zoomScaled(factor, icon) { Expression.product(Expression.literal(it), Expression.get(PROP_ICON_SCALE)) }

// counterpart: zoomScale, for drawing outside the map
private fun zoomScaled(factor: Float, icon: Float, value: (Float) -> Expression): Expression = Expression.interpolate(
    Expression.linear(),
    Expression.zoom(),
    *zoomStops(factor, icon).map { (zoom, size) -> Expression.stop(zoom, value(size)) }.toTypedArray(),
)

/** Fading reaches the traffic layer as feature state between rebuilds, see [MapAircraftProvider.Frame.fades]. */
private fun fadeOpacity(): Expression = Expression.coalesce(
    Expression.featureState(PROP_OPACITY),
    Expression.get(PROP_OPACITY),
)

/**
 * Grey on the ground or without an altitude, then from orange near the ground through green and
 * blue to magenta at cruise altitudes, close to tar1090's colours.
 */
internal fun altitudeColor(): Expression = Expression.interpolate(
    Expression.linear(),
    Expression.coalesce(Expression.get(PROP_ALTITUDE), Expression.literal(GROUND_ALTITUDE)),
    *ALTITUDE_COLORS.map { (altitude, color) -> Expression.stop(altitude, Expression.color(color)) }.toTypedArray(),
)

/** Grey like an unknown altitude, which is what it is in a gap. */
internal fun gapLayer(id: String, source: String): LineLayer = LineLayer(id, source).withProperties(
    PropertyFactory.lineColor(altitudeColor(GROUND_ALTITUDE)),
    PropertyFactory.lineWidth(GAP_LINE_WIDTH),
    PropertyFactory.lineOpacity(GAP_OPACITY),
    PropertyFactory.lineDasharray(GAP_DASH.toTypedArray()),
    PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
)

/** The fade state set on each aircraft of a style's traffic layer, 0 once hidden. */
private class AppliedOverlays {
    var style: Style? = null
    var specs: List<OverlaySpec> = emptyList()
    var barbImages: Map<String, Bitmap>? = null

    fun specsOn(current: Style): List<OverlaySpec> = if (style === current) specs else emptyList()
}

private class ReportedCredits {
    var styleUrl: String? = null
    var credits: List<String> = emptyList()
}

/** The base map's sources in the style's order, then the overlays in [overlays]' order. */
private fun styleCredits(style: Style, overlays: List<OverlaySpec>): List<String> {
    val overlaySources = overlays.flatMapTo(HashSet()) { it.sourceIds }
    val base = style.sources
        .filter { it.id !in APP_SOURCES && it.id !in overlaySources }
        .mapNotNull { it.attribution.takeIf(String::isNotEmpty) }
    val overlay = overlays.mapNotNull { style.getSource(it.sourceId)?.attribution?.takeIf(String::isNotEmpty) }
    return base + overlay
}

private class FadeStates {
    var style: Style? = null
    val shown = mutableMapOf<String, Float>()
    var departed: Set<String> = emptySet()
    var retiring: Set<String> = emptySet()
}

/** The selected aircraft as last drawn. */
private class Followed {
    var plane: MapPlane? = null
}

/** The silhouettes the current style has images for. */
internal class DrawnShapes(val shapes: AircraftShapes, val images: Set<String>)

/** [shape] is null for the generic aircraft image. */
private class AircraftIcon(val image: String, val shape: AircraftShapes.Shape?, val scale: Float, val rotates: Boolean)

private fun MapPlane.icon(drawn: DrawnShapes?): AircraftIcon {
    val ref = drawn?.shapes?.refOrUnknown(aircraftType, category, kind)?.takeIf { shapeImageName(it.shape) in drawn.images }
    val shape = ref?.let { drawn.shapes.shapes[it.shape] }
    if (ref == null || shape == null) return AircraftIcon(IMAGE_AIRCRAFT, null, 1f, true)
    return AircraftIcon(shapeImageName(ref.shape), shape, ref.scale, shape.rotates)
}

private val MapPlane.drawnAltitude: Int get() = if (onGround) GROUND_ALTITUDE else altitudeFt ?: GROUND_ALTITUDE

private fun MapPlane.toFeature(drawn: DrawnShapes?, label: LabelProperties): Feature = Feature.fromGeometry(Point.fromLngLat(longitude, latitude), null, hex).apply {
    val icon = icon(drawn)
    addStringProperty(PROP_HEX, hex)
    addStringProperty(PROP_ICON, icon.image)
    addNumberProperty(PROP_ICON_SCALE, icon.scale)
    // Balloons and ground markers look the same from every direction
    if (icon.rotates) bearingDegrees?.let { addNumberProperty(PROP_TRACK, it) }
    addNumberProperty(PROP_ALTITUDE, drawnAltitude)
    addNumberProperty(PROP_OPACITY, opacity)
    addBooleanProperty(PROP_MILITARY, military)
    // Matching has its own hex, the one in PROP_HEX is what a tap reports
    MapWatches.normalize(hex)?.let { addStringProperty(PROP_WATCH_HEX, it) }
    MapWatches.normalize(callsign)?.let { addStringProperty(PROP_CALLSIGN, it) }
    MapWatches.normalize(squawk)?.let { addStringProperty(PROP_SQUAWK, it) }
    addStringProperty(PROP_LABEL, label.text)
    label.flagImage?.let { addStringProperty(PROP_FLAG_IMAGE, it.id) }
    label.flagText?.let { addStringProperty(PROP_FLAG_TEXT, it) }
}

/** The generic icon without an altitude, so grey: how it looked then is no longer current. */
private fun lastSeenFeatures(mark: NativeMapViewModel.LastSeenMark?): FeatureCollection {
    mark ?: return FeatureCollection.fromFeatures(emptyList())
    val feature = Feature.fromGeometry(Point.fromLngLat(mark.longitude, mark.latitude), null, mark.hex).apply {
        addStringProperty(PROP_HEX, mark.hex)
        addStringProperty(PROP_ICON, IMAGE_AIRCRAFT)
        addNumberProperty(PROP_ICON_SCALE, 1f)
        mark.trackDegrees?.let { addNumberProperty(PROP_TRACK, it) }
        addStringProperty(PROP_LABEL, mark.label)
    }
    return FeatureCollection.fromFeature(feature)
}

private fun areaFeatures(area: AreaCircle?): FeatureCollection =
    area?.let { FeatureCollection.fromFeature(areaFeature(it)) } ?: FeatureCollection.fromFeatures(emptyList())

private fun areaFeature(area: AreaCircle): Feature {
    val ring = areaRing(area.latitude, area.longitude, area.radiusMeters.toDouble())
    val points = ring.longitudes.zip(ring.latitudes) { lon, lat -> Point.fromLngLat(lon, lat) }
    return Feature.fromGeometry(Polygon.fromLngLats(listOf(points)))
}

internal class TrafficFeatures(val features: FeatureCollection, val flags: Set<FlagImage>)

/** Also renders the flags the labels show, so the main thread only has to add them. */
internal fun trafficFeatures(
    planes: List<MapPlane>,
    drawn: DrawnShapes?,
    labels: MapLabelText,
    flagPx: Int,
    flagImages: FlagImages,
): TrafficFeatures {
    val flags = HashSet<FlagImage>()
    val features = planes.map { plane ->
        val label = labelProperties(labels.label(plane, selected = false), flagPx)
        label.flagImage?.let { flags.add(it) }
        plane.toFeature(drawn, label)
    }
    flagImages.render(flags)
    return TrafficFeatures(FeatureCollection.fromFeatures(features), flags)
}

/** One feature per segment, a line can only have one colour per feature. */
private fun trailFeatures(segments: List<List<TrailPoint>>): FeatureCollection {
    val features = mutableListOf<Feature>()
    segments.forEach { segment ->
        segment.zipWithNext { from, to ->
            features.add(
                Feature.fromGeometry(
                    lineOf(listOf(from.latitude, to.latitude), listOf(from.longitude, to.longitude))
                ).apply { to.altitudeFeet?.let { addNumberProperty(PROP_ALTITUDE, it) } }
            )
        }
    }
    return FeatureCollection.fromFeatures(features)
}

/** One feature per gap, so its dashes run on along the whole great circle. [dayStart] times them for [showHistoryCursor]. */
private fun gapFeatures(gaps: List<TrailGap>, dayStart: Long? = null): FeatureCollection =
    FeatureCollection.fromFeatures(
        gaps.mapIndexed { index, gap ->
            val path = gap.path()
            Feature.fromGeometry(lineOf(path.map { it.first }, path.map { it.second }), null, index.toString()).apply {
                dayStart?.let { addNumberProperty(PROP_END, (gap.to.observedAt - it).toDouble()) }
            }
        }
    )

/**
 * Every edge, sighting and gap of [day], timed relative to the day's start and numbered by their
 * index there, see [showHistoryCursor]. Empty without a day.
 */
private fun replayFeatures(day: HistoryTimeline.Day?): Triple<FeatureCollection, FeatureCollection, FeatureCollection> {
    if (day == null) {
        val empty = FeatureCollection.fromFeatures(emptyList())
        return Triple(empty, empty, empty)
    }
    val edges = day.edges.mapIndexed { index, edge ->
        val from = edge.startPoint
        val to = edge.endPoint
        Feature.fromGeometry(lineOf(listOf(from.latitude, to.latitude), listOf(from.longitude, to.longitude)), null, index.toString()).apply {
            edge.bandFeet?.let { addNumberProperty(PROP_ALTITUDE, it) }
            addNumberProperty(PROP_START, (edge.start - day.start).toDouble())
            addNumberProperty(PROP_END, (edge.end - day.start).toDouble())
        }
    }
    val dots = day.sightings.mapIndexed { index, point ->
        Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude), null, index.toString()).apply {
            point.altitudeFeet?.let { addNumberProperty(PROP_ALTITUDE, it) }
            addNumberProperty(PROP_START, (point.observedAt - day.start).toDouble())
        }
    }
    return Triple(FeatureCollection.fromFeatures(edges), FeatureCollection.fromFeatures(dots), gapFeatures(day.gaps, day.start))
}

/**
 * Edges that ended by the cursor are solid, those that start after it dimmed, and the one it is on
 * is drawn in two pieces from its own source. Gaps are dimmed until the cursor has passed them.
 * Settling lays out the whole day again, so playback marks what it passes as feature state instead.
 */
private fun Style.showHistoryCursor(progress: HistoryProgress, day: HistoryTimeline.Day?, cursor: Long?, settle: Boolean) {
    when (val update = progress.next(day, cursor, settle)) {
        HistoryProgress.Update.None -> return
        HistoryProgress.Update.Clear -> {
            settleLayers(this, null, 0L, 0)
            getSourceAs<GeoJsonSource>(SOURCE_HISTORY_CURSOR)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            return
        }

        is HistoryProgress.Update.Settle -> settleLayers(this, day ?: return, cursor ?: return, update.epoch)
        is HistoryProgress.Update.Mark -> markPassed(this, update)
    }
    val pieces = (day ?: return).cursorPieces(cursor ?: return).map { piece ->
        Feature.fromGeometry(
            lineOf(listOf(piece.from.latitude, piece.to.latitude), listOf(piece.from.longitude, piece.to.longitude))
        ).apply {
            piece.bandFeet?.let { addNumberProperty(PROP_ALTITUDE, it) }
            addNumberProperty(PROP_WIDTH, if (piece.done) TRAIL_LINE_WIDTH else 2f)
            addNumberProperty(PROP_OPACITY, if (piece.done) 1f else HISTORY_FUTURE_OPACITY)
        }
    }
    getSourceAs<GeoJsonSource>(SOURCE_HISTORY_CURSOR)?.setGeoJson(FeatureCollection.fromFeatures(pieces))
}

private fun markPassed(style: Style, mark: HistoryProgress.Update.Mark) {
    fun state(progress: Int) = JsonObject().apply {
        addProperty(STATE_EPOCH, mark.epoch)
        addProperty(STATE_PROGRESS, progress)
    }
    val passed = mark.passed
    val edges = style.getSourceAs<GeoJsonSource>(SOURCE_HISTORY)
    passed.edgeEntered?.let { edges?.setFeatureState(it.toString(), state(PROGRESS_ENTERED)) }
    passed.edgesDone.forEach { edges?.setFeatureState(it.toString(), state(PROGRESS_DONE)) }
    val dots = style.getSourceAs<GeoJsonSource>(SOURCE_HISTORY_DOTS)
    passed.sightings.forEach { dots?.setFeatureState(it.toString(), state(PROGRESS_DONE)) }
    val gaps = style.getSourceAs<GeoJsonSource>(SOURCE_HISTORY_GAPS)
    passed.gaps.forEach { gaps?.setFeatureState(it.toString(), state(PROGRESS_DONE)) }
}

/** Splits the history layers at [cursor]; feature state of an older [epoch] no longer counts. */
private fun settleLayers(style: Style, day: HistoryTimeline.Day?, cursor: Long, epoch: Int) {
    val shown = Expression.literal(day != null)
    listOf(LAYER_HISTORY_PAST, LAYER_HISTORY_FUTURE, LAYER_HISTORY_GAPS).forEach { style.getLayerAs<LineLayer>(it)?.setFilter(shown) }
    style.getLayerAs<CircleLayer>(LAYER_HISTORY_DOTS)?.setFilter(shown)
    if (day == null) return
    val at = Expression.literal((cursor - day.start).toDouble())
    fun marked(progress: Int) = Expression.all(
        Expression.eq(Expression.featureState(STATE_EPOCH), Expression.literal(epoch)),
        Expression.eq(Expression.featureState(STATE_PROGRESS), Expression.literal(progress)),
    )
    val ended = Expression.any(marked(PROGRESS_DONE), Expression.lte(Expression.get(PROP_END), at))
    val cut = Expression.any(
        marked(PROGRESS_ENTERED),
        Expression.all(Expression.lt(Expression.get(PROP_START), at), Expression.gt(Expression.get(PROP_END), at)),
    )
    fun opacity(condition: Expression, then: Float, otherwise: Float) =
        Expression.switchCase(condition, Expression.literal(then), Expression.literal(otherwise))
    style.getLayerAs<LineLayer>(LAYER_HISTORY_PAST)?.setProperties(PropertyFactory.lineOpacity(opacity(ended, 1f, 0f)))
    style.getLayerAs<LineLayer>(LAYER_HISTORY_FUTURE)?.setProperties(
        PropertyFactory.lineOpacity(opacity(Expression.any(ended, cut), 0f, HISTORY_FUTURE_OPACITY))
    )
    style.getLayerAs<CircleLayer>(LAYER_HISTORY_DOTS)?.setProperties(
        PropertyFactory.circleOpacity(
            opacity(Expression.any(marked(PROGRESS_DONE), Expression.lte(Expression.get(PROP_START), at)), 1f, HISTORY_FUTURE_OPACITY)
        )
    )
    style.getLayerAs<LineLayer>(LAYER_HISTORY_GAPS)?.setProperties(PropertyFactory.lineOpacity(opacity(ended, GAP_OPACITY, HISTORY_FUTURE_OPACITY)))
}

private fun Style.showSelectedLayers(visible: Boolean) {
    val visibility = PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE)
    listOf(LAYER_SELECTED, LAYER_SELECTED_SHADOW, LAYER_SELECTED_RING, LAYER_SELECTED_MILITARY, LAYER_SELECTED_WATCH, LAYER_SELECTED_LABEL)
        .forEach { getLayer(it)?.setProperties(visibility) }
}

/** Joins the trail to where the aircraft is drawn now, which moves on every frame unlike the trail. [predicted] goes along. */
private fun trailHeadFeatures(head: TrailPoint?, selected: MapPlane?, predicted: List<Feature> = emptyList()): FeatureCollection {
    if (head == null || selected == null) return FeatureCollection.fromFeatures(predicted)
    val line = Feature.fromGeometry(
        lineOf(listOf(head.latitude, selected.latitude), listOf(head.longitude, selected.longitude))
    ).apply {
        addStringProperty(PROP_KIND, KIND_HEAD)
        selected.altitudeFt?.let { addNumberProperty(PROP_ALTITUDE, it) }
    }
    if (predicted.isEmpty()) return FeatureCollection.fromFeature(line)
    return FeatureCollection.fromFeatures(listOf(line) + predicted)
}

private fun trackFeatures(tracks: List<MapAircraftProvider.Track>?): FeatureCollection {
    if (tracks == null) return FeatureCollection.fromFeatures(emptyList())
    val features = tracks.map { track ->
        val plane = track.plane
        Feature.fromGeometry(lineOf(track.latitudes, track.longitudes)).apply {
            addNumberProperty(PROP_ALTITUDE, if (plane.onGround) GROUND_ALTITUDE else plane.altitudeFt ?: GROUND_ALTITUDE)
            addNumberProperty(PROP_OPACITY, plane.opacity)
        }
    }
    return FeatureCollection.fromFeatures(features)
}

private const val IMAGE_AIRCRAFT = "apl-aircraft"
private const val IMAGE_MILITARY = "apl-military"
private const val IMAGE_WATCH = "apl-watch"
private const val IMAGE_AIRPORT = "apl-airport-icon"
internal const val SOURCE_TRAFFIC = "apl-traffic"
private const val SOURCE_SELECTED = "apl-selected"
private const val SOURCE_TRAIL = "apl-trail"
private const val SOURCE_TRAIL_HEAD = "apl-trail-head"
private const val SOURCE_TRAIL_GAPS = "apl-trail-gaps"
private const val SOURCE_HISTORY_GAPS = "apl-history-gaps"
private const val SOURCE_HISTORY = "apl-history"
private const val SOURCE_HISTORY_DOTS = "apl-history-dots"
private const val SOURCE_HISTORY_CURSOR = "apl-history-cursor"
private const val SOURCE_TRACKS = "apl-tracks"
private const val SOURCE_ME = "apl-me"
private const val SOURCE_LAST_SEEN = "apl-last-seen"
private const val SOURCE_AREA = "apl-area"
private const val SOURCE_AREA_CENTER = "apl-area-center"
private const val SOURCE_WATCH_ZONES = "apl-watch-zones"
private const val SOURCE_WATCH_ZONE_CENTERS = "apl-watch-zone-centers"
private const val SOURCE_AIRPORT = "apl-airport"
private val APP_SOURCES = setOf(
    SOURCE_TRAFFIC,
    SOURCE_SELECTED,
    SOURCE_TRAIL,
    SOURCE_TRAIL_HEAD,
    SOURCE_TRAIL_GAPS,
    SOURCE_HISTORY_GAPS,
    SOURCE_HISTORY,
    SOURCE_HISTORY_DOTS,
    SOURCE_HISTORY_CURSOR,
    SOURCE_TRACKS,
    SOURCE_ME,
    SOURCE_LAST_SEEN,
    SOURCE_AREA,
    SOURCE_AREA_CENTER,
    SOURCE_WATCH_ZONES,
    SOURCE_WATCH_ZONE_CENTERS,
    SOURCE_AIRPORT,
) + REPLAY_OTHERS_SOURCES
private const val LAYER_TRAFFIC = "apl-traffic-layer"
private const val LAYER_MILITARY = "apl-military-layer"
private const val LAYER_SELECTED_MILITARY = "apl-selected-military-layer"
private const val LAYER_WATCH = "apl-watch-layer"
private const val LAYER_SELECTED_WATCH = "apl-selected-watch-layer"
private const val LAYER_SELECTED_SHADOW = "apl-selected-shadow-layer"
private const val LAYER_SELECTED_RING = "apl-selected-ring-layer"
private const val LAYER_PINNED_RING = "apl-pinned-ring-layer"
private const val LAYER_PINNED_EDGE = "apl-pinned-edge-layer"
private const val LAYER_SELECTED_LABEL = "apl-selected-label-layer"
private const val LAYER_LABELS = "apl-labels-layer"
private const val LAYER_SELECTED = "apl-selected-layer"
private const val LAYER_TRAIL = "apl-trail-layer"
private const val LAYER_TRAIL_HEAD = "apl-trail-head-layer"
private const val LAYER_TRAIL_GAPS = "apl-trail-gaps-layer"
private const val LAYER_PREDICTED = "apl-predicted-layer"
private const val LAYER_PREDICTED_END = "apl-predicted-end-layer"
private const val LAYER_HISTORY_GAPS = "apl-history-gaps-layer"
private const val LAYER_HISTORY_PAST = "apl-history-past-layer"
private const val LAYER_HISTORY_FUTURE = "apl-history-future-layer"
private const val LAYER_HISTORY_CURSOR = "apl-history-cursor-layer"
private const val LAYER_HISTORY_DOTS = "apl-history-dots-layer"
private const val LAYER_TRACKS = "apl-tracks-layer"
private const val LAYER_ME = "apl-me-layer"
private const val LAYER_LAST_SEEN = "apl-last-seen-layer"
private const val LAYER_LAST_SEEN_RING = "apl-last-seen-ring-layer"
private const val LAYER_LAST_SEEN_LABEL = "apl-last-seen-label-layer"
private const val LAYER_AREA_FILL = "apl-area-fill-layer"
internal const val LAYER_WATCH_ZONE_FILL = "apl-watch-zone-fill-layer"
private const val LAYER_WATCH_ZONE_OUTLINE = "apl-watch-zone-outline-layer"
private const val LAYER_WATCH_ZONE_CENTER = "apl-watch-zone-center-layer"
private const val LAYER_WATCH_ZONE_LABEL = "apl-watch-zone-label-layer"
private const val LAYER_AREA_OUTLINE = "apl-area-outline-layer"
private const val LAYER_AREA_CENTER = "apl-area-center-layer"
private const val LAYER_AIRPORT = "apl-airport-layer"
private const val LAYER_WORLD_AIRPORTS = "apl-world-airports-layer"
private const val LAYER_WORLD_AIRPORTS_ICAO = "apl-world-airports-icao-layer"
private const val LAYER_WORLD_AIRPORT_NAMES = "apl-world-airport-names-layer"
private const val LAYER_WORLD_AIRPORT_NAMES_ICAO = "apl-world-airport-names-icao-layer"
private const val LAYER_AIRPORT_NAME = "apl-airport-name-layer"

/** The OpenMapTiles vector source of the OpenFreeMap styles, its layer of airport points and of place labels. */
private const val SOURCE_BASE_MAP = "openmaptiles"
private const val SOURCE_LAYER_AERODROMES = "aerodrome_label"
private const val SOURCE_LAYER_PLACES = "place"
private const val TILE_IATA = "iata"
private const val TILE_ICAO = "icao"
private const val TILE_NAME_LATIN = "name:latin"
private const val TILE_NAME_EN = "name_en"
private const val TILE_NAME = "name"
internal const val PROP_HEX = "hex"
private const val PROP_WATCH_ID = "watch_id"
private const val PROP_ZONE_LABEL = "zone_label"
internal const val PROP_TRACK = "track"
internal const val PROP_ICON = "icon"
internal const val PROP_ICON_SCALE = "icon-scale"
internal const val PROP_ALTITUDE = "alt"
private const val PROP_OPACITY = "opacity"
internal const val STATE_EPOCH = "epoch"
private const val STATE_PROGRESS = "progress"
private const val PROGRESS_ENTERED = 1
private const val PROGRESS_DONE = 2
private const val PROP_MILITARY = "mil"
private const val PROP_WATCH_HEX = "watch-hex"
private const val PROP_CALLSIGN = "callsign"
private const val PROP_SQUAWK = "squawk"
private const val PROP_LABEL = "label"
private const val PROP_FLAG_IMAGE = "flag-image"
private const val PROP_FLAG_TEXT = "flag-text"
internal const val PROP_START = "start"
internal const val PROP_END = "end"
private const val PROP_WIDTH = "width"
private const val PROP_CODE = "code"
private const val PROP_NAME = "name"

/** What a feature on the trail head's source is. */
internal const val PROP_KIND = "kind"
internal const val KIND_HEAD = "head"
internal const val KIND_PREDICTED = "predicted"
internal const val KIND_PREDICTED_END = "predicted-end"

private const val HISTORY_FUTURE_OPACITY = 0.35f
private const val LAST_SEEN_OPACITY = 0.5f
private val AREA_COLOR = Color.parseColor("#FB8C00")
private const val AREA_FILL_OPACITY = 0.15f

// Ems from the center, clear of the airport icon of a zone centered on an airport, so a tap on the icon isn't
// taken by the label
private const val WATCH_ZONE_LABEL_OFFSET = 1.0f
private const val LABEL_FONT = "Noto Sans Regular"
private const val TILEJSON_VERSION = "2.2.0"

/** Ems, so MapLibre never wraps a label line. Its default of 10 splits "35,000 ft  450 kt" (MapLibre Android 13.6.1). */
private const val LABEL_MAX_WIDTH = 30f

/** Ems, long airport names wrap below their code. */
private const val AIRPORT_LABEL_MAX_WIDTH = 12f

// Ems below the airport's centre, half the icon and a small gap; counterpart: ic_map_airport
private const val AIRPORT_LABEL_OFFSET = 1.2f
private const val WORLD_AIRPORT_ICON_SIZE = 0.7f
private const val WORLD_AIRPORT_LABEL_SIZE = 10f
private const val WORLD_AIRPORT_LABEL_HALO = 1.5f

// Ems, half the smaller icon and a small gap; counterpart: ic_map_airport
private const val WORLD_AIRPORT_LABEL_OFFSET = 1.0f

/** MapLibre scale. */
private const val WORLD_AIRPORTS_MIN_ZOOM = 8f
private const val WORLD_AIRPORTS_ICAO_MIN_ZOOM = 10f

/** MapLibre scale, where the base maps start drawing runways. */
private const val CLOSE_ZOOM = 12f
private const val CLOSE_AIRPORT_LABEL_SIZE = 12f

/** Whether airports are named close up, else they show their code. */
private const val CLOSE_AIRPORT_LABEL_NAMES = true

// Every OpenFreeMap style loads its glyphs from the same server, which has this stack also for those that use only the
// regular one (tiles.openfreemap.org, 2026-11)
private const val SELECTED_AIRPORT_NAME_FONT = "Noto Sans Bold"
private const val TAP_SLOP_DP = 16
internal const val ATTRIBUTION_MARGIN_DP = 8
private const val SELECTED_SHADOW_WIDTH = 4f
private const val PINNED_RING_WIDTH = 1.5f
private const val PINNED_EDGE_WIDTH = 1f
private const val PINNED_EDGE_OPACITY = 0.5f
private const val ME_RADIUS = 7f
private const val MILITARY_BADGE_SIDE = 1f
private const val WATCH_BADGE_SIDE = -1f
private const val MAX_FADES_PER_FRAME = 30
private val CAMERA_SETTLE_DELAY = 300.milliseconds
private val REPORT_INTERVAL = 250.milliseconds

private const val OFFSCREEN_MARGIN_DP = 48f
private val SPARSE_WRITE_INTERVAL = 100.milliseconds
private val MARK_HANDOFF = 200.milliseconds

/** Degrees, well below a pixel at the closest zoom. */
private const val CAMERA_EPSILON = 1e-7
internal val STYLE_RETRY_DELAY = 5.seconds

/**
 * MapLibre's default label fade. Its API can't leave the duration unset once transition options are written
 * (MapLibre Android 13.6.1).
 */
private const val STYLE_TRANSITION_MS = 300L

/** MapLibre scale; below this a label per aircraft covers the map, even in small text. */
private const val LABELS_MIN_ZOOM = 5.5f

/** MapLibre scale. */
private const val LABELS_FULL_SIZE_ZOOM = 6.5f

/** MapLibre scale; below this overlay labels cover the base map's place names. */
private const val OVERLAY_LABELS_MIN_ZOOM = 5.5f

/** MapLibre scale. */
private const val OVERLAY_LABELS_FULL_SIZE_ZOOM = 7.5f
private const val OVERLAY_LABEL_MIN_SIZE = 9f
private const val OVERLAY_LABEL_SIZE = 11f

/** MapLibre scale; the jet stream shading fades out between these, closer in barbs show the wind. */
private const val JET_FADE_START_ZOOM = 4.5f
private const val JET_FADED_ZOOM = 5.5f

/** MapLibre scale, about an airport's apron. Closer, positions are less exact than the map shows them. */
private const val MAX_ZOOM = 14.4
