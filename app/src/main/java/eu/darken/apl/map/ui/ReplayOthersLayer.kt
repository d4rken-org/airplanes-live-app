package eu.darken.apl.map.ui

import android.os.SystemClock
import com.google.gson.JsonObject
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplayOthers
import eu.darken.apl.map.core.ReplayTail
import eu.darken.apl.map.core.ReplayTailProgress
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
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.time.Instant
import java.time.LocalDate

/**
 * Draws the trails of every aircraft of a shown replay: with Whole day into two sources of their own, see
 * [ReplayOthers], else their recent tail into a third, see [ReplayTail]; a write empties the other mode's sources. The
 * highlighted aircraft is left out by the layers' filters, so a new highlight only changes layer properties. When the
 * sources are written follows [ReplayOthersWrites], how far back the tail shows follows [moveTail].
 */
internal class ReplayOthersLayer(now: () -> Long = SystemClock::elapsedRealtime) {

    /**
     * [playing] also while playback buffers or rests on a sighting. Whole day without a [tail]. [session] see [show].
     * [buffering], [windowSince] and [pauses] only time the writes, see [ReplayOthersWrites] and [ReplayOthersStamps], as
     * does [cursorHour], the start of the cursor's UTC hour with a [tail].
     */
    internal data class Input(
        val tracks: Map<AircraftHex, HistoryTimeline>,
        val date: LocalDate,
        val highlight: AircraftHex?,
        val playing: Boolean,
        val session: Long,
        val tail: Tail? = null,
        val buffering: Boolean = false,
        val windowSince: Long = 0,
        val pauses: Int = 0,
        val cursorHour: Long? = null,
    ) {
        val wholeDay: Boolean get() = tail == null

        /** What a drawing of this shows besides the tracks; one built for another key is not written. */
        val key: Key get() = Key(date, tail, session)
    }

    internal data class Key(val date: LocalDate, val tail: Tail?, val session: Long)

    /** The tail's hours on [day]. */
    internal data class Tail(val day: ReplayDay, val window: ReplayTail.Window)

    private class Built(
        val input: Input?,
        val lines: FeatureCollection,
        val dots: FeatureCollection,
        val policy: ReplayOthers.Policy?,
        val tail: FeatureCollection,
        val tailDrawing: ReplayTail.Drawing?,
    )

    private val input = MutableStateFlow<Input?>(null)

    // On the main thread only
    private val stamps = ReplayOthersStamps(now)

    // Built off the main thread; a drawing that outlives its collector can still be building
    private val lock = Any()
    private val others = ReplayOthers()
    private val converted = HashMap<Pair<AircraftHex, Long>, OthersFeatures>()
    private val tails = ReplayTail()
    private val tailConverted = HashMap<Pair<AircraftHex, Long>, TailFeatures>()

    // What the sources of writtenStyle hold, on the main thread only. Kept across draws of the same style, as a
    // return to the foreground must not write the whole day again.
    private var writtenStyle: Style? = null
    private val writes = ReplayOthersWrites(now)
    private var othersEmpty = true
    private var tailEmpty = true
    private var writtenTail: ReplayTail.Drawing? = null
    private val tailProgress = ReplayTailProgress()

    // Where the tail was last asked to reach, on the main thread only
    private var tailDate: LocalDate? = null
    private var tailCursor: Long? = null

    /**
     * What the newest frame shows, null outside a replay; [highlight] is left out. [session] tells the frames of one
     * replay session apart, see [MapAircraftProvider.Frame.producer].
     */
    fun show(replay: MapAircraftProvider.Replay?, highlight: AircraftHex?, session: Long) {
        input.value = stamps.stamp(
            replay?.let {
                val tail = if (it.wholeDay) null else Tail(it.sessionDay, ReplayTail.window(it.cursor, it.sessionDay))
                Input(
                    tracks = it.tracks,
                    date = it.sessionDay.date,
                    highlight = highlight,
                    playing = it.playback?.running?.get() == true,
                    session = session,
                    tail = tail,
                    buffering = it.buffering,
                    cursorHour = if (tail != null) ReplayLoad.hourOf(it.cursor) else null,
                )
            }
        )
    }

    /**
     * On the main thread: the tail shows what [ReplayTail.shows] allows at [cursor] on [date], nothing without them.
     * While playing, [cursor] is that of the aircraft written to the map last, so the tail never runs ahead of them.
     * [settle] see [ReplayTailProgress.next].
     */
    fun moveTail(style: Style, date: LocalDate?, cursor: Long?, settle: Boolean) {
        tailDate = date
        tailCursor = cursor
        // A style still waiting for its first write is settled by that write
        if (style !== writtenStyle || !style.isFullyLoaded) return
        style.showTail(tailProgress.next(date, cursor, settle))
    }

    /** Keeps [style]'s layers on what [show] was given until cancelled. */
    suspend fun draw(style: Style): Unit = coroutineScope {
        if (writtenStyle !== style) {
            // A new style starts with empty sources
            writtenStyle = style
            writes.reset()
            othersEmpty = true
            tailEmpty = true
            writtenTail = null
            tailProgress.written(null)
        }
        launch {
            input.map { (it != null) to it?.highlight }.distinctUntilChanged().collect { (shown, highlight) ->
                if (style.isFullyLoaded) style.showOthers(shown, highlight)
            }
        }
        writes.run(
            input = input,
            build = { next -> withContext(Dispatchers.Default) { collectionsOf(next) } },
            unchanged = { built -> built.tailDrawing?.let { drawing -> writtenTail?.let { drawing.sameAs(it) } } == true },
            drawsNothing = { built -> built.tailDrawing?.drawn?.isEmpty() == true },
            write = { built ->
                // The next style's drawing takes over
                if (!style.isFullyLoaded) awaitCancellation()
                val tailMode = built.input?.wholeDay == false
                if (!tailMode || !othersEmpty) {
                    style.getSourceAs<GeoJsonSource>(SOURCE_REPLAY_OTHERS)?.setGeoJson(built.lines)
                    style.getSourceAs<GeoJsonSource>(SOURCE_REPLAY_OTHER_DOTS)?.setGeoJson(built.dots)
                    othersEmpty = built.policy == null
                }
                if (tailMode || !tailEmpty) {
                    style.getSourceAs<GeoJsonSource>(SOURCE_REPLAY_TAIL)?.setGeoJson(built.tail)
                    tailEmpty = built.tailDrawing == null
                }
                writtenTail = built.tailDrawing
                if (tailMode) built.tailDrawing?.let { tails.written(it) }
                tailProgress.written(built.tailDrawing)
                style.showTail(tailProgress.next(tailDate, tailCursor, settle = true))
                log(TAG) { writeLog(built) }
            },
        )
    }

    private fun collectionsOf(input: Input?): Built = synchronized(lock) {
        val empty = FeatureCollection.fromFeatures(emptyList())
        val tail = input?.tail
        if (input != null && tail != null) {
            others.clear()
            converted.clear()
            val drawing = tails.build(input.tracks, tail.day, tail.window)
            val shown = HashSet<Pair<AircraftHex, Long>>()
            val collection = tailCollectionOf(drawing) { hour ->
                val key = hour.hex to hour.hour
                shown.add(key)
                tailConverted[key]?.takeIf { it.hour === hour } ?: tailFeaturesOf(hour).also { tailConverted[key] = it }
            }
            tailConverted.keys.retainAll(shown)
            return@synchronized Built(input, empty, empty, null, collection, drawing)
        }
        tails.clear()
        tailConverted.clear()
        if (input == null) {
            others.clear()
            converted.clear()
            return@synchronized Built(null, empty, empty, null, empty, null)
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
            tail = empty,
            tailDrawing = null,
        )
    }

    private fun writeLog(built: Built): String {
        val input = built.input ?: return "Wrote nothing, the replay ended"
        val tail = built.tailDrawing
        if (tail == null) {
            return "Wrote whole day: ${built.lines.features()?.size} line features, ${built.dots.features()?.size} dots, " +
                "oneColour=${built.policy?.oneColour}, step=${built.policy?.step}, playing=${input.playing}, date=${input.date}"
        }
        val features = built.tail.features().orEmpty()
        val dots = features.count { it.geometry() is Point }
        return "Wrote tail: ${features.size - dots} line features, $dots dots, " +
            "window=${Instant.ofEpochMilli(tail.window.from)}..${Instant.ofEpochMilli(tail.window.until)}, step=${tail.step}, " +
            "playing=${input.playing}, date=${input.date}"
    }
}

/**
 * Stamps what [ReplayOthersLayer.show] publishes, one input after another, with what [ReplayOthersWrites] times the
 * tail's writes by: since when on the [now] clock its window has been the same, and how many times a tail session
 * went from playing to paused. Whole day inputs pass unstamped.
 */
internal class ReplayOthersStamps(private val now: () -> Long) {

    private var previous: ReplayOthersLayer.Input? = null
    private var pauses = 0

    fun stamp(next: ReplayOthersLayer.Input?): ReplayOthersLayer.Input? {
        val tail = next?.tail
        val stamped = if (next == null || tail == null) {
            next
        } else {
            val before = previous?.takeIf { it.tail != null && it.session == next.session }
            if (before != null && before.playing && !next.playing) pauses++
            next.copy(
                windowSince = if (before != null && before.tail?.window == tail.window) before.windowSince else now(),
                pauses = pauses,
            )
        }
        previous = stamped
        return stamped
    }
}

/**
 * When the others' sources are written with what a replay shows. At once: another mode, day or session (the first write
 * counts as another day), the end of the replay, a pause while something waits to be written and, while playing with a
 * tail, a window when the one last written doesn't hold the cursor's hour, as the replay clock skips empty hours. A tail
 * built that way which draws nothing while playback buffers is not written: the hour it waits for is still loading, so
 * the tracks that bring it are written at once as well. Otherwise, with Whole day at most every [PLAYING_INTERVAL_MS]
 * while playing and every [PAUSED_INTERVAL_MS] while not. With a tail at most every [TAIL_PLAYING_INTERVAL_MS] while
 * playing; while not, new tracks at most every [PAUSED_INTERVAL_MS], and another window [TAIL_REST_MS] after it was first
 * shown or [PAUSED_INTERVAL_MS] after the write before, whichever comes first, so dragging writes the window it stops
 * at. The intervals count from the last write that reached the sources; a build unchanged from what they hold writes
 * nothing and leaves the interval as it was. When a window was shown, and the pauses, are stamped by
 * [ReplayOthersStamps]. What was written outlives [run], so a restart writes nothing new.
 */
internal class ReplayOthersWrites(private val now: () -> Long = SystemClock::elapsedRealtime) {

    // What was built last, whether written, found unchanged or not written for drawing nothing
    private var tracks: Map<AircraftHex, HistoryTimeline>? = null
    private var key: ReplayOthersLayer.Key? = null
    private var whilePlaying = false

    // The newest pause seen, built or with nothing to build
    private var pauses = 0

    // Of the last write that reached the sources
    private var writtenAt = 0L
    private var writtenKey: ReplayOthersLayer.Key? = null

    /** For sources that start empty. */
    fun reset() {
        tracks = null
        key = null
        whilePlaying = false
        writtenKey = null
    }

    /**
     * Builds and writes what [input] shows whenever that is due, until cancelled; recorded once [write] returns. A build
     * [unchanged] from what the sources hold is recorded without a write, as is a tail that [drawsNothing] while its hour
     * loads, see [ReplayOthersWrites].
     */
    suspend fun <T> run(
        input: StateFlow<ReplayOthersLayer.Input?>,
        build: suspend (ReplayOthersLayer.Input?) -> T,
        write: suspend (T) -> Unit,
        unchanged: (T) -> Boolean = { false },
        drawsNothing: (T) -> Boolean = { false },
    ): Nothing {
        while (true) {
            val next = due(input)
            val built = build(next)
            val latest = input.value
            val shown = when {
                // The replay ended during the build: with nothing written yet, its end would never be due
                next != null && latest == null -> {
                    write(build(null))
                    written(null)
                    null
                }
                // A finished clear always lands, so whatever is shown next is due at once
                next == null -> {
                    write(built)
                    written(null)
                    null
                }
                // Another day, mode, session or tail window, a play or pause, or nothing left to write came while the
                // drawing was built
                latest?.key != next.key || latest?.playing != next.playing || !pending(latest) -> continue
                // Leaves the window written last on the map, which keeps the next tracks due at once
                playedPastWhileLoading(next) && drawsNothing(built) -> next
                else -> {
                    if (!unchanged(built)) {
                        write(built)
                        written(next.key)
                    }
                    next
                }
            }
            tracks = shown?.tracks
            key = shown?.key
            whilePlaying = shown?.playing == true
            if (shown?.tail != null) pauses = shown.pauses
        }
    }

    private fun written(key: ReplayOthersLayer.Key?) {
        writtenAt = now()
        writtenKey = key
    }

    private fun pending(input: ReplayOthersLayer.Input?) = input?.tracks !== tracks || input?.key != key

    private fun unseenPause(input: ReplayOthersLayer.Input?) = input?.tail != null && input.pauses > pauses

    /** Playing a tail of the day and session written last, whose window doesn't hold the cursor's loading hour. */
    private fun playedPastWhileLoading(input: ReplayOthersLayer.Input): Boolean {
        val written = writtenKey ?: return false
        val window = written.tail?.window ?: return false
        val cursorHour = input.cursorHour ?: return false
        return input.tail != null && input.playing && input.buffering &&
            written.date == input.date && written.session == input.session && cursorHour !in window
    }

    private suspend fun due(input: StateFlow<ReplayOthersLayer.Input?>): ReplayOthersLayer.Input? {
        while (true) {
            val current = input.first { pending(it) || unseenPause(it) }
            if (current != null && !pending(current)) {
                // Paused over what was built: no write waits for this pause
                pauses = current.pauses
                continue
            }
            val built = key
            // Before the first write key is null, so the first input counts as another day
            if (current == null || built == null || current.date != built.date) return current
            // Another session or mode
            if (current.session != built.session || current.wholeDay != (built.tail == null)) return current
            val tail = current.tail
            // Paused after a build while playing
            if (tail == null && whilePlaying && !current.playing) return current
            // Paused while a window or tracks waited
            if (tail != null && !current.playing && current.pauses > pauses) return current
            // Played past the window on the map
            val cursorHour = current.cursorHour
            val written = writtenKey?.tail?.window
            if (tail != null && current.playing && cursorHour != null && (written == null || cursorHour !in written)) {
                return current
            }
            val dueAt = when {
                tail == null -> writtenAt + if (current.playing) PLAYING_INTERVAL_MS else PAUSED_INTERVAL_MS
                current.playing -> writtenAt + TAIL_PLAYING_INTERVAL_MS
                current.key != built -> minOf(current.windowSince + TAIL_REST_MS, writtenAt + PAUSED_INTERVAL_MS)
                else -> writtenAt + PAUSED_INTERVAL_MS
            }
            val wait = dueAt - now()
            if (wait <= 0) return current
            // A new highlight alone moves nothing
            withTimeoutOrNull(wait) {
                input.first {
                    it == null || it.tracks !== current.tracks || it.key != current.key || it.playing != current.playing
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

/** An hour of the tail as features without ids, see [tailFeaturesOf]. */
internal class TailFeatures(val hour: ReplayTail.HourPart, val features: List<Feature>)

/**
 * The features of [drawing]'s drawn hours, each converted by [featuresOf], with the ids [ReplayTailProgress] marks:
 * a feature's position in the collection after the drawing's prefix, see [ReplayTail.Timing].
 */
internal fun tailCollectionOf(drawing: ReplayTail.Drawing, featuresOf: (ReplayTail.HourPart) -> TailFeatures): FeatureCollection {
    val ids = drawing.timing.ids
    val features = ArrayList<Feature>(ids.size)
    drawing.drawn.forEach { hour ->
        featuresOf(hour).features.forEach { features.add(Feature.fromGeometry(it.geometry(), it.properties(), ids[features.size])) }
    }
    check(features.size == ids.size) { "${features.size} features, ${ids.size} ids" }
    return FeatureCollection.fromFeatures(features)
}

/** Lines, then dots of [part], timed for [tailVisible]. */
internal fun tailFeaturesOf(part: ReplayTail.HourPart) = TailFeatures(
    hour = part,
    features = part.lines.map { line ->
        Feature.fromGeometry(lineOf(line.latitudes.asList(), line.longitudes.asList())).apply {
            addStringProperty(PROP_HEX, line.hex)
            line.bandFeet?.let { addNumberProperty(PROP_ALTITUDE, it) }
            addBooleanProperty(PROP_GAP, line.gap)
            addNumberProperty(PROP_START, line.start.toDouble())
            addNumberProperty(PROP_END, line.end.toDouble())
        }
    } + part.dots.map { dot ->
        Feature.fromGeometry(Point.fromLngLat(dot.longitude, dot.latitude)).apply {
            addStringProperty(PROP_HEX, dot.hex)
            dot.altitudeFeet?.let { addNumberProperty(PROP_ALTITUDE, it) }
            addNumberProperty(PROP_START, dot.at.toDouble())
            addNumberProperty(PROP_END, dot.at.toDouble())
        }
    },
)

/** Below the highlighted aircraft's history, whose layers are added after these. Shows nothing until a replay does. */
internal fun installReplayOthers(style: Style) {
    style.addSource(GeoJsonSource(SOURCE_REPLAY_OTHERS))
    style.addSource(GeoJsonSource(SOURCE_REPLAY_OTHER_DOTS))
    // One feature per edge, see SOURCE_HISTORY in NativeMapView
    style.addSource(GeoJsonSource(SOURCE_REPLAY_TAIL, GeoJsonOptions().withTolerance(0f)))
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
    style.addLayer(
        gapLayer(LAYER_REPLAY_TAIL_GAPS, SOURCE_REPLAY_TAIL)
            .withFilter(Expression.literal(false))
            .withProperties(PropertyFactory.lineOpacity(0f))
    )
    style.addLayer(
        LineLayer(LAYER_REPLAY_TAIL, SOURCE_REPLAY_TAIL)
            .withFilter(Expression.literal(false))
            .withProperties(
                PropertyFactory.lineColor(altitudeColor()),
                PropertyFactory.lineWidth(OTHERS_LINE_WIDTH),
                PropertyFactory.lineOpacity(0f),
                PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
            )
    )
    style.addLayer(
        CircleLayer(LAYER_REPLAY_TAIL_DOTS, SOURCE_REPLAY_TAIL)
            .withFilter(Expression.literal(false))
            .withProperties(
                PropertyFactory.circleColor(altitudeColor()),
                PropertyFactory.circleRadius(OTHERS_DOT_RADIUS),
                PropertyFactory.circleOpacity(0f),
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

/** [othersLayerStyle] for the tail's layers, which share one source: lines only on the line layers, points on the dots. */
internal fun tailLayerStyle(shown: Boolean, highlight: AircraftHex?): OthersLayerStyle {
    val style = othersLayerStyle(shown, highlight)
    if (!shown) return style
    fun geometry(type: String) = Expression.eq(Expression.geometryType(), Expression.literal(type))
    return style.copy(
        lines = Expression.all(style.lines, geometry(GEOMETRY_LINE)),
        gaps = Expression.all(style.gaps, geometry(GEOMETRY_LINE)),
        dots = Expression.all(style.dots, geometry(GEOMETRY_POINT)),
    )
}

/**
 * Whether a tail feature shows with the cursor [at] ms after the day's start, settled in [epoch]: by [ReplayTail.shows],
 * unless a mark of that epoch says otherwise, see [ReplayTailProgress.Update.Mark].
 */
internal fun tailVisible(at: Long, epoch: Int): Expression {
    fun marked(state: Int) = Expression.all(
        Expression.eq(Expression.featureState(STATE_EPOCH), Expression.literal(epoch)),
        Expression.eq(Expression.featureState(STATE_TAIL), Expression.literal(state)),
    )
    val inTail = Expression.all(
        Expression.gte(Expression.get(PROP_START), Expression.literal((at - ReplayTail.TAIL_MS).toDouble())),
        Expression.lte(Expression.get(PROP_END), Expression.literal(at.toDouble())),
    )
    return Expression.any(marked(TAIL_SHOWN), Expression.all(Expression.not(marked(TAIL_HIDDEN)), inTail))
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
    val tail = tailLayerStyle(shown, highlight)
    getLayerAs<LineLayer>(LAYER_REPLAY_TAIL)?.apply {
        setFilter(tail.lines)
        setProperties(PropertyFactory.lineColor(tail.color))
    }
    getLayerAs<LineLayer>(LAYER_REPLAY_TAIL_GAPS)?.setFilter(tail.gaps)
    getLayerAs<CircleLayer>(LAYER_REPLAY_TAIL_DOTS)?.apply {
        setFilter(tail.dots)
        setProperties(PropertyFactory.circleColor(tail.color))
    }
}

/** Visibility of the tail's features is in the layers' opacity: MapLibre reads feature state only in paint properties. */
private fun Style.showTail(update: ReplayTailProgress.Update) {
    fun opacity(visible: Expression?, shown: Float) =
        visible?.let { Expression.switchCase(it, Expression.literal(shown), Expression.literal(0f)) } ?: Expression.literal(0f)
    fun setOpacity(visible: Expression?) {
        getLayerAs<LineLayer>(LAYER_REPLAY_TAIL)?.setProperties(PropertyFactory.lineOpacity(opacity(visible, OTHERS_OPACITY)))
        getLayerAs<LineLayer>(LAYER_REPLAY_TAIL_GAPS)?.setProperties(PropertyFactory.lineOpacity(opacity(visible, GAP_OPACITY)))
        getLayerAs<CircleLayer>(LAYER_REPLAY_TAIL_DOTS)?.setProperties(PropertyFactory.circleOpacity(opacity(visible, OTHERS_OPACITY)))
    }
    when (update) {
        ReplayTailProgress.Update.None -> Unit
        ReplayTailProgress.Update.Clear -> setOpacity(null)
        is ReplayTailProgress.Update.Settle -> setOpacity(tailVisible(update.at, update.epoch))
        is ReplayTailProgress.Update.Mark -> {
            val source = getSourceAs<GeoJsonSource>(SOURCE_REPLAY_TAIL) ?: return
            fun state(value: Int) = JsonObject().apply {
                addProperty(STATE_EPOCH, update.epoch)
                addProperty(STATE_TAIL, value)
            }
            update.shown.forEach { source.setFeatureState(it, state(TAIL_SHOWN)) }
            update.hidden.forEach { source.setFeatureState(it, state(TAIL_HIDDEN)) }
        }
    }
}

private const val SOURCE_REPLAY_OTHERS = "apl-replay-others"
private const val SOURCE_REPLAY_OTHER_DOTS = "apl-replay-other-dots"
private const val SOURCE_REPLAY_TAIL = "apl-replay-tail"
internal val REPLAY_OTHERS_SOURCES = setOf(SOURCE_REPLAY_OTHERS, SOURCE_REPLAY_OTHER_DOTS, SOURCE_REPLAY_TAIL)
private const val LAYER_REPLAY_OTHERS = "apl-replay-others-layer"
private const val LAYER_REPLAY_OTHER_GAPS = "apl-replay-other-gaps-layer"
private const val LAYER_REPLAY_OTHER_DOTS = "apl-replay-other-dots-layer"
private const val LAYER_REPLAY_TAIL = "apl-replay-tail-layer"
private const val LAYER_REPLAY_TAIL_GAPS = "apl-replay-tail-gaps-layer"
private const val LAYER_REPLAY_TAIL_DOTS = "apl-replay-tail-dots-layer"
internal const val PROP_GAP = "gap"
private const val GEOMETRY_LINE = "LineString"
private const val GEOMETRY_POINT = "Point"
internal const val STATE_TAIL = "tail"
internal const val TAIL_SHOWN = 1
internal const val TAIL_HIDDEN = 2
private const val OTHERS_LINE_WIDTH = 1.5f
private const val OTHERS_OPACITY = 0.8f
private const val OTHERS_DOT_RADIUS = 2.5f
private const val PLAYING_INTERVAL_MS = 8_000L
private const val PAUSED_INTERVAL_MS = 1_000L
private const val TAIL_PLAYING_INTERVAL_MS = 2_000L
private const val TAIL_REST_MS = 300L
private val TAG = logTag("Map", "Replay", "Others")
