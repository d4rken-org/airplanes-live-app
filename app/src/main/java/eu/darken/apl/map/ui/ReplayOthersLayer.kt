package eu.darken.apl.map.ui

import android.os.SystemClock
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.ReplayOthers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.time.LocalDate

/**
 * Draws the trails of every aircraft of a shown replay into two sources of their own, see [ReplayOthers]. The
 * highlighted aircraft is left out by the layers' filters, so a new highlight only changes layer properties. When the
 * sources are written follows [ReplayOthersWrites].
 */
internal class ReplayOthersLayer {

    /** [playing] also while playback buffers or rests on a sighting. */
    internal data class Input(
        val tracks: Map<AircraftHex, HistoryTimeline>,
        val date: LocalDate,
        val highlight: AircraftHex?,
        val playing: Boolean,
    )

    private class Built(val input: Input?, val lines: FeatureCollection, val dots: FeatureCollection, val policy: ReplayOthers.Policy?)

    private val input = MutableStateFlow<Input?>(null)

    // Built off the main thread; a drawing that outlives its collector can still be building
    private val lock = Any()
    private val others = ReplayOthers()
    private val converted = HashMap<Pair<AircraftHex, Long>, OthersFeatures>()

    // What the sources of writtenStyle hold, on the main thread only. Kept across draws of the same style, as a
    // return to the foreground must not write the whole day again.
    private var writtenStyle: Style? = null
    private val writes = ReplayOthersWrites()

    /** What the newest frame shows, null outside a replay; [highlight] is left out. */
    fun show(replay: MapAircraftProvider.Replay?, highlight: AircraftHex?) {
        input.value = replay?.let {
            Input(it.tracks, it.sessionDay.date, highlight, playing = it.playback?.running?.get() == true)
        }
    }

    /** Keeps [style]'s layers on what [show] was given until cancelled. */
    suspend fun draw(style: Style): Unit = coroutineScope {
        if (writtenStyle !== style) {
            // A new style starts with empty sources
            writtenStyle = style
            writes.reset()
        }
        launch {
            input.map { (it != null) to it?.highlight }.distinctUntilChanged().collect { (shown, highlight) ->
                if (style.isFullyLoaded) style.showOthers(shown, highlight)
            }
        }
        writes.run(
            input = input,
            build = { next -> withContext(Dispatchers.Default) { collectionsOf(next) } },
            write = { built ->
                // The next style's drawing takes over
                if (!style.isFullyLoaded) awaitCancellation()
                style.getSourceAs<GeoJsonSource>(SOURCE_REPLAY_OTHERS)?.setGeoJson(built.lines)
                style.getSourceAs<GeoJsonSource>(SOURCE_REPLAY_OTHER_DOTS)?.setGeoJson(built.dots)
                log(TAG) {
                    "Wrote ${built.lines.features()?.size} line features, ${built.dots.features()?.size} dots, " +
                        "oneColour=${built.policy?.oneColour}, step=${built.policy?.step}, " +
                        "playing=${built.input?.playing}, date=${built.input?.date}"
                }
            },
        )
    }

    private fun collectionsOf(input: Input?): Built = synchronized(lock) {
        if (input == null) {
            others.clear()
            converted.clear()
            val empty = FeatureCollection.fromFeatures(emptyList())
            return@synchronized Built(null, empty, empty, null)
        }
        val drawing = others.build(input.tracks, input.date)
        val shown = HashSet<Pair<AircraftHex, Long>>()
        val hours = drawing.parts.flatMap { part ->
            part.hours.map { hour ->
                val key = part.hex to hour.hour
                shown.add(key)
                converted[key]?.takeIf { it.hour === hour } ?: othersFeaturesOf(hour).also { converted[key] = it }
            }
        }
        converted.keys.retainAll(shown)
        Built(
            input = input,
            lines = FeatureCollection.fromFeatures(hours.flatMap { it.lines }),
            dots = FeatureCollection.fromFeatures(hours.flatMap { it.dots }),
            policy = drawing.policy,
        )
    }
}

/**
 * When the others' sources are written with what a replay shows: at once for the first write, another day, the end of
 * the replay and a pause after a write made while playing; else at most every [PLAYING_INTERVAL_MS] while playing and
 * every [PAUSED_INTERVAL_MS] while not. What was written outlives [run], so a restart writes nothing new.
 */
internal class ReplayOthersWrites(private val now: () -> Long = SystemClock::elapsedRealtime) {

    private var tracks: Map<AircraftHex, HistoryTimeline>? = null
    private var date: LocalDate? = null
    private var writtenAt = 0L
    private var whilePlaying = false

    /** For sources that start empty. */
    fun reset() {
        tracks = null
        date = null
        whilePlaying = false
    }

    /** Builds and writes what [input] shows whenever that is due, until cancelled; recorded once [write] returns. */
    suspend fun <T> run(
        input: StateFlow<ReplayOthersLayer.Input?>,
        build: suspend (ReplayOthersLayer.Input?) -> T,
        write: suspend (T) -> Unit,
    ): Nothing {
        while (true) {
            val next = due(input)
            val built = build(next)
            val latest = input.value
            val shown = when {
                // The replay ended during the build: with nothing written yet, its end would never be due
                next != null && latest == null -> {
                    write(build(null))
                    null
                }
                // A finished clear always lands, so whatever is shown next is due at once
                next == null -> {
                    write(built)
                    null
                }
                // Another day, a play or pause, or nothing left to write came while the drawing was built
                latest?.date != next?.date || latest?.playing != next?.playing || !pending(latest) -> continue
                else -> {
                    write(built)
                    next
                }
            }
            tracks = shown?.tracks
            date = shown?.date
            whilePlaying = shown?.playing == true
            writtenAt = now()
        }
    }

    private fun pending(input: ReplayOthersLayer.Input?) = input?.tracks !== tracks || input?.date != date

    private suspend fun due(input: StateFlow<ReplayOthersLayer.Input?>): ReplayOthersLayer.Input? {
        while (true) {
            val current = input.first { pending(it) }
            // Before the first write date is null, so the first input counts as another day
            if (current == null || current.date != date || (whilePlaying && !current.playing)) return current
            val wait = writtenAt + (if (current.playing) PLAYING_INTERVAL_MS else PAUSED_INTERVAL_MS) - now()
            if (wait <= 0) return current
            // A new highlight alone moves nothing
            withTimeoutOrNull(wait) {
                input.first {
                    it == null || it.tracks !== current.tracks || it.date != current.date || it.playing != current.playing
                }
            }
        }
    }
}

/** An hour of the others as features, see [othersFeaturesOf]. */
internal class OthersFeatures(val hour: ReplayOthers.HourPart, val lines: List<Feature>, val dots: List<Feature>)

internal fun othersFeaturesOf(part: ReplayOthers.HourPart) = OthersFeatures(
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

/** Below the highlighted aircraft's history, whose layers are added after these. Shows nothing until a replay does. */
internal fun installReplayOthers(style: Style) {
    style.addSource(GeoJsonSource(SOURCE_REPLAY_OTHERS))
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
private const val PLAYING_INTERVAL_MS = 8_000L
private const val PAUSED_INTERVAL_MS = 1_000L
private val TAG = logTag("Map", "Replay", "Others")
