package eu.darken.apl.map.ui

import android.os.SystemClock
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.ReplayOthers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.time.LocalDate

/**
 * Draws the trails of every aircraft of a shown replay into two sources of their own, see [ReplayOthers]. The
 * highlighted aircraft is left out by the layers' filters, so a new highlight only changes layer properties. The
 * sources are written off the frames: at once for another day, else at most every [REWRITE_INTERVAL_MS].
 */
internal class ReplayOthersLayer {

    private data class Input(val tracks: Map<AircraftHex, HistoryTimeline>, val date: LocalDate, val highlight: AircraftHex?)

    private class Converted(val hour: ReplayOthers.HourPart, val lines: List<Feature>, val dots: List<Feature>)

    private val input = MutableStateFlow<Input?>(null)

    // Built off the main thread; a drawing that outlives its collector can still be building
    private val lock = Any()
    private val others = ReplayOthers()
    private val converted = HashMap<Pair<AircraftHex, Long>, Converted>()

    // What the sources of writtenStyle hold, on the main thread only
    private var writtenStyle: Style? = null
    private var writtenTracks: Map<AircraftHex, HistoryTimeline>? = null
    private var writtenDate: LocalDate? = null
    private var writtenAt = 0L

    /** What the newest frame shows, null outside a replay; [highlight] is left out. */
    fun show(replay: MapAircraftProvider.Replay?, highlight: AircraftHex?) {
        input.value = replay?.let { Input(it.tracks, it.sessionDay.date, highlight) }
    }

    /** Keeps [style]'s layers on what [show] was given until cancelled. */
    suspend fun draw(style: Style): Unit = coroutineScope {
        if (writtenStyle !== style) {
            // A new style starts with empty sources
            writtenStyle = style
            writtenTracks = null
            writtenDate = null
        }
        launch {
            input.map { (it != null) to it?.highlight }.distinctUntilChanged().collect { (shown, highlight) ->
                if (style.isFullyLoaded) style.showOthers(shown, highlight)
            }
        }
        while (true) {
            val next = input.first { it?.tracks !== writtenTracks || it?.date != writtenDate }
            if (next != null && writtenTracks != null && next.date == writtenDate) {
                val wait = writtenAt + REWRITE_INTERVAL_MS - SystemClock.elapsedRealtime()
                if (wait > 0) withTimeoutOrNull(wait) { input.first { it == null || it.date != next.date } }
            }
            val latest = input.value
            if (latest?.tracks === writtenTracks && latest?.date == writtenDate) continue
            val collections = withContext(Dispatchers.Default) { collectionsOf(latest) }
            // The next style's drawing takes over
            if (!style.isFullyLoaded) awaitCancellation()
            style.getSourceAs<GeoJsonSource>(SOURCE_REPLAY_OTHERS)?.setGeoJson(collections.first)
            style.getSourceAs<GeoJsonSource>(SOURCE_REPLAY_OTHER_DOTS)?.setGeoJson(collections.second)
            writtenTracks = latest?.tracks
            writtenDate = latest?.date
            writtenAt = SystemClock.elapsedRealtime()
        }
    }

    private fun collectionsOf(input: Input?): Pair<FeatureCollection, FeatureCollection> = synchronized(lock) {
        if (input == null) {
            others.clear()
            converted.clear()
            val empty = FeatureCollection.fromFeatures(emptyList())
            return@synchronized empty to empty
        }
        val drawing = others.build(input.tracks, input.date)
        val shown = HashSet<Pair<AircraftHex, Long>>()
        val hours = drawing.parts.flatMap { part ->
            part.hours.map { hour ->
                val key = part.hex to hour.hour
                shown.add(key)
                converted[key]?.takeIf { it.hour === hour } ?: convert(hour).also { converted[key] = it }
            }
        }
        converted.keys.retainAll(shown)
        FeatureCollection.fromFeatures(hours.flatMap { it.lines }) to FeatureCollection.fromFeatures(hours.flatMap { it.dots })
    }

    private fun convert(part: ReplayOthers.HourPart) = Converted(
        hour = part,
        lines = part.lines.map { line ->
            Feature.fromGeometry(lineOf(line.latitudes.asList(), line.longitudes.asList()), null, line.id).apply {
                addStringProperty(PROP_HEX, line.hex)
                line.bandFeet?.let { addNumberProperty(PROP_ALTITUDE, it) }
                addBooleanProperty(PROP_GAP, line.gap)
            }
        },
        dots = part.dots.map { dot ->
            Feature.fromGeometry(Point.fromLngLat(dot.longitude, dot.latitude), null, dot.id).apply {
                addStringProperty(PROP_HEX, dot.hex)
                dot.altitudeFeet?.let { addNumberProperty(PROP_ALTITUDE, it) }
            }
        },
    )
}

/** Below the highlighted aircraft's history, whose layers are added after these. Shows nothing until a replay does. */
internal fun installReplayOthers(style: Style) {
    // Like the highlighted history's edges: the tiler would drop short ones zoomed out
    style.addSource(GeoJsonSource(SOURCE_REPLAY_OTHERS, GeoJsonOptions().withTolerance(0f)))
    style.addSource(GeoJsonSource(SOURCE_REPLAY_OTHER_DOTS))
    style.addLayer(gapLayer(LAYER_REPLAY_OTHER_GAPS, SOURCE_REPLAY_OTHERS).withFilter(Expression.literal(false)))
    style.addLayer(
        LineLayer(LAYER_REPLAY_OTHERS, SOURCE_REPLAY_OTHERS)
            .withFilter(Expression.literal(false))
            .withProperties(
                PropertyFactory.lineColor(altitudeColor()),
                PropertyFactory.lineWidth(OTHERS_LINE_WIDTH),
                PropertyFactory.lineOpacity(OTHERS_OPACITY),
                // Round caps of see-through edges overlap at every point and draw it darker
                PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
            )
    )
    style.addLayer(
        CircleLayer(LAYER_REPLAY_OTHER_DOTS, SOURCE_REPLAY_OTHER_DOTS)
            .withFilter(Expression.literal(false))
            .withProperties(
                PropertyFactory.circleColor(altitudeColor()),
                PropertyFactory.circleRadius(OTHERS_DOT_RADIUS),
                PropertyFactory.circleOpacity(OTHERS_OPACITY),
            )
    )
}

/** The filters of the others' line, gap and dot layers, and the colour of their lines and dots. */
internal data class OthersLayerStyle(val lines: Expression, val gaps: Expression, val dots: Expression, val color: Expression)

/** With a [highlight] the others are grey and it is left out, without one all are in altitude colours. */
internal fun othersLayerStyle(shown: Boolean, highlight: AircraftHex?): OthersLayerStyle {
    val others = highlight?.let { Expression.neq(Expression.get(PROP_HEX), Expression.literal(it)) } ?: Expression.literal(true)
    val gap = Expression.eq(Expression.get(PROP_GAP), Expression.literal(true))
    fun filter(vararg conditions: Expression) = if (shown) Expression.all(others, *conditions) else Expression.literal(false)
    return OthersLayerStyle(
        lines = filter(Expression.not(gap)),
        gaps = filter(gap),
        dots = filter(),
        color = if (highlight == null) altitudeColor() else Expression.color(altitudeColor(GROUND_ALTITUDE)),
    )
}

private fun Style.showOthers(shown: Boolean, highlight: AircraftHex?) {
    val style = othersLayerStyle(shown, highlight)
    getLayerAs<LineLayer>(LAYER_REPLAY_OTHERS)?.apply {
        setFilter(style.lines)
        setProperties(PropertyFactory.lineColor(style.color))
    }
    getLayerAs<LineLayer>(LAYER_REPLAY_OTHER_GAPS)?.setFilter(style.gaps)
    getLayerAs<CircleLayer>(LAYER_REPLAY_OTHER_DOTS)?.apply {
        setFilter(style.dots)
        setProperties(PropertyFactory.circleColor(style.color))
    }
}

private const val SOURCE_REPLAY_OTHERS = "apl-replay-others"
private const val SOURCE_REPLAY_OTHER_DOTS = "apl-replay-other-dots"
internal val REPLAY_OTHERS_SOURCES = setOf(SOURCE_REPLAY_OTHERS, SOURCE_REPLAY_OTHER_DOTS)
private const val LAYER_REPLAY_OTHERS = "apl-replay-others-layer"
private const val LAYER_REPLAY_OTHER_GAPS = "apl-replay-other-gaps-layer"
private const val LAYER_REPLAY_OTHER_DOTS = "apl-replay-other-dots-layer"
internal const val PROP_GAP = "gap"
private const val OTHERS_LINE_WIDTH = 1.5f
private const val OTHERS_OPACITY = 0.8f
private const val OTHERS_DOT_RADIUS = 2.5f
private const val REWRITE_INTERVAL_MS = 1_000L
