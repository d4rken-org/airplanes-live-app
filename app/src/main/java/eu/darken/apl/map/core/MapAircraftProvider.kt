package eu.darken.apl.map.core

import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.debug.logging.Logging.Priority.VERBOSE
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.query.MapSnapshot
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.api.MapAircraft
import eu.darken.apl.server.api.TrailPoint
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlin.math.cos
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Turns map answers into frames to draw.
 *
 * Fetching and drawing are independent, like in AR: requests follow the tier's pace and the
 * viewport, frames follow a steady tick. Handing the map every aircraft again costs it long frames,
 * so the traffic is rebuilt only for the first answer to a new request, other filters or pins, a
 * view that left the drawn area, or once aircraft have visibly moved, see [moveInterval]. Fading
 * needs no rebuild, it travels in [Frame.fades], and the selected aircraft moves on every tick.
 */
class MapAircraftProvider @Inject constructor(
    private val aircraftRepo: AircraftRepo,
    private val serverClock: ServerClock,
    private val dispatcherProvider: DispatcherProvider,
) {

    /** [militaryOnly] and [kinds] never hide the selected or pinned aircraft. */
    data class Filter(
        val militaryOnly: Boolean = false,
        /** Only these aircraft are shown when set. */
        val isolated: Set<AircraftHex>? = null,
        /** The list's search, trimmed, blank for none. */
        val query: String = "",
        /** Only aircraft these watches match are shown when set. */
        val watches: MapWatches? = null,
        /** Only aircraft of these kinds are shown, empty shows all. */
        val kinds: Set<AircraftKind> = emptySet(),
        /** Wire values of the label data the server is asked for, in [MapLabelField] order. */
        val labelFields: List<String> = emptyList(),
    )

    data class Frame(
        /** The aircraft around the view, not all of the answer. */
        val traffic: List<MapPlane>,
        /** Changes only when the drawn [traffic] changed, so the layer can skip identical updates. */
        val trafficVersion: Long,
        /** Opacity of the [traffic] aircraft that faded since, 0 for those past hiding. */
        val fades: Map<AircraftHex, Float>,
        val selectedHex: AircraftHex?,
        val selected: MapPlane?,
        val selectedDetails: Aircraft?,
        /** The selection whose newest answer did not include it, e.g. it landed or is out of reception. */
        val selectedMissing: AircraftHex?,
        val selectedTrail: List<List<TrailPoint>>,
        /** The newest trail point, when it is recent enough to be joined to [selected]. */
        val selectedTrailHead: TrailPoint?,
        /** Built with [traffic], each ends where its plane is drawn; null while tracks are off. */
        val tracks: List<Track>?,
        val viewport: MapViewport?,
        /** Without the list's own [Filter.query] and [Filter.watches], so the list applies them without waiting for a frame. */
        val onScreen: List<MapPlane>,
        /** The newest answer's aircraft inside the area it was asked for, the selected one can be answered from outside it. */
        val shownCount: Int,
        val capped: Boolean,
        val totalMatching: Int?,
        val cutoffAltitudeFeet: Double? = null,
        /** The newest answer was asked for another filter, the one for the current filter is still out. */
        val filterPending: Boolean = false,
        /** For [VIEW_PENDING_DELAY] the view has been outside the newest answer's area, or this collection has had no answer yet. */
        val viewPending: Boolean = false,
        /** Which collection made this frame, a new one starts its versions over, see [MapFrames]. */
        val producer: Long = 0,
        /** Set while a day of the selection's history is shown instead of the live map. */
        val replay: Replay? = null,
        /** When the live aircraft were placed, on [ServerClock.elapsed]; null for history frames. */
        val sampledAt: Long? = null,
        /** The server time at [sampledAt], from the same [ServerClock.read]. */
        val sampledServerTime: Long? = null,
        /** What [selected] is placed from, so it can be placed again at any moment. */
        val selectedAircraft: MapAircraft? = null,
        val selectedRememberedBearing: Float? = null,
        /** The selection's newest trail point, also one [selectedTrail] leaves out for having no neighbour. */
        val selectedTrailNewest: TrailPoint? = null,
        val selectedTrailGaps: List<TrailGap> = emptyList(),
        /** Where the server last knew the selection to be, while its answers leave it out. Never live. */
        val selectedLastSeen: Sighting? = null,
        /** The map's filters [onScreen] was filtered by. */
        val mapFilters: List<MapSidebarData.MapFilter> = emptyList(),
        /** Which [select] call [selectedHex] and [selectedMissing] belong to, as it returned; 0 for history frames. */
        val selectionGeneration: Long = 0,
        /** An answer for [selectionGeneration] arrived, until then [selected] can still be drawn from earlier traffic. */
        val selectionAnswered: Boolean = false,
        /** [selected] lies inside the area [traffic] was last built for, false without [selected]. */
        val selectedInDrawnArea: Boolean = false,
    )

    /**
     * [day] is the highlighted aircraft's, its identity changes only with the day or the highlight, [cursor]
     * with every step. [Frame.selected] is the highlighted aircraft, [planes] the others at [cursor]. While
     * [playback] runs, [cursorAt] moves the cursor on from the step it was sent with; while [buffering] it
     * waits for an hour to load.
     */
    data class Replay(
        val day: HistoryTimeline.Day,
        val cursor: Long,
        val playback: Playback? = null,
        val sessionDay: ReplayDay = ReplayDay(day.date, day.start, day.end),
        val planes: List<MapPlane> = emptyList(),
        val buffering: Boolean = false,
        /** Playback rests on a sighting from here, no frame follows until the rest ends. */
        val holding: Boolean = false,
        /** Every aircraft of the session by uppercase hex, the highlighted one too. */
        val tracks: Map<AircraftHex, HistoryTimeline> = emptyMap(),
        /** See [MapFrames.Replay.drawsWholeDay]. */
        val wholeDay: Boolean = false,
    ) {
        /** The time shown at [now], on the elapsed clock. */
        fun cursorAt(now: Long): Long {
            val playback = playback ?: return cursor
            if (!playback.running.get()) return cursor
            val from = maxOf(playback.at, playback.holdUntil)
            if (now <= from) return cursor
            return playback.clock.advance(sessionDay, cursor, (now - from) * playback.speed).cursor
        }

        /** The highlighted aircraft, null without [playback]. */
        fun planeAt(cursor: Long): MapPlane? = playback?.snapshot?.planeAt(cursor)

        /** Every aircraft, the highlighted one too; empty without [playback]. */
        fun planesAt(cursor: Long): List<MapPlane> = playback?.snapshot?.planesAt(cursor).orEmpty()
    }

    /**
     * Playing at [speed] from the cursor as it was at [at], resting on a sighting until [holdUntil]. Only
     * ever over [snapshot] and its [clock], what the session learns later is for later frames.
     * [running] turns false once the frames it was sent with stop, a frame kept from then stays put.
     */
    data class Playback(
        val snapshot: ReplaySnapshot,
        val clock: ReplayClock,
        val speed: Int,
        val at: Long,
        val holdUntil: Long,
        val running: AtomicBoolean,
    )

    /** [plane]'s recent positions, oldest first, then where it is drawn. */
    data class Track(val plane: MapPlane, val latitudes: List<Double>, val longitudes: List<Double>)

    private data class Selection(val hex: AircraftHex?, val generation: Long)

    private data class QueryInputs(
        val viewport: MapViewport,
        val selection: Selection,
        val pinned: List<AircraftHex>,
        val militaryOnly: Boolean,
        val kinds: List<String>,
        val labelFields: List<String>,
    )

    private val viewport = MutableStateFlow<MapViewport?>(null)
    private val selection = MutableStateFlow(Selection(null, 0))
    private val pinned = MutableStateFlow<List<AircraftHex>>(emptyList())
    private val filter = MutableStateFlow(Filter())
    private val tracksEnabled = MutableStateFlow(false)

    private val _state = MutableStateFlow<AircraftRepo.MapViewingState?>(null)
    val state: StateFlow<AircraftRepo.MapViewingState?> = _state

    // Answers arrive on the polling coroutine while frames are built on the ticker
    private val lock = Any()
    private val traffic = MapTraffic()
    private val trail = SelectedTrail()
    private val history = AircraftHistoryTracks()
    private val recentTracks = RecentTracks()
    private var latest: MapSnapshot? = null
    private var latestShownCount = 0
    // What a collection before this one answered can be far out of date
    private var answeredThisVisit = false
    private var selectedDetails: Aircraft? = null
    private var selectedMissing: AircraftHex? = null
    private var selectedLastSeen: Sighting? = null
    // A new selection's generation is never equal to it, so selecting resets it
    private var answeredGeneration = -1L
    private var drawnHexes: Set<AircraftHex> = emptySet()

    fun onViewport(value: MapViewport) {
        viewport.value = value
    }

    /** Every call is a new selection, also for the aircraft that is already selected; returns its [Frame.selectionGeneration]. */
    fun select(hex: AircraftHex?): Long = synchronized(lock) {
        val next = Selection(hex?.uppercase(), selection.value.generation + 1)
        trail.select(next.generation)
        selectedDetails = null
        selectedMissing = null
        selectedLastSeen = null
        selection.value = next
        next.generation
    }

    /** The server takes at most [MAX_PINNED], the first ones in order win. */
    fun pin(hexes: List<AircraftHex>) {
        pinned.value = hexes.map { it.uppercase() }.distinct().take(MAX_PINNED)
    }

    fun setFilter(value: Filter) {
        filter.value = value
    }

    /** Loads [hex]'s history since [historyRetentionStart]. Null while an earlier load is still out, a failed one throws. */
    suspend fun loadHistory(hex: AircraftHex): AircraftHistoryTracks.Track? {
        val key = hex.uppercase()
        val request = synchronized(lock) { history.begin(key) } ?: return null
        try {
            val now = serverClock.now()
            val from = Instant.ofEpochMilli(historyRetentionStart(now.toEpochMilli()))
            val response = aircraftRepo.historyAircraft(key, from, now)
            val track = history.prepare(response)
            log(TAG) { "History of $key: ${response.points.size} points, ${track.points.size} kept" }
            synchronized(lock) { history.complete(key, request) }
            return track
        } catch (e: Throwable) {
            synchronized(lock) { history.fail(key, request) }
            throw e
        }
    }

    /**
     * Called before collecting [frames] again after something else was shown. What was kept from
     * before is out of date: tracks would join across the time away and the trail misses it, so
     * both start over, and no aircraft is drawn until the first new answer. The selection and its
     * details stay.
     */
    fun prepareResume() = synchronized(lock) {
        recentTracks.clear()
        trail.select(selection.value.generation)
        latest = null
        latestShownCount = 0
        traffic.clear()
        _state.value = null
    }

    fun setTracksEnabled(enabled: Boolean) {
        tracksEnabled.value = enabled
        if (!enabled) synchronized(lock) { recentTracks.clear() }
    }

    val frames: Flow<Frame> = channelFlow {
        synchronized(lock) { answeredThisVisit = false }
        val poller = launch {
            aircraftRepo.mapViewing(
                queries(),
                trailCursor = { query -> synchronized(lock) { trail.cursor(query) } },
                // Far out a second of flight moves nothing visibly, unless one aircraft is watched closely
                pace = { if (selection.value.hex != null) Duration.ZERO else moveInterval(viewport.value) },
            )
                .collect { state ->
                    if (state is AircraftRepo.MapViewingState.Snapshot) apply(state.value)
                    _state.value = state
                }
        }

        var seen: MapSnapshot? = null
        var built: Frame? = null
        var builtFor: Any? = null
        var trafficBuiltAt = Long.MIN_VALUE
        var fadedAt = Long.MIN_VALUE
        var drawnArea: MapViewport? = null
        var drawnAll = false
        var inArea: List<MapPlane> = emptyList()
        var shown: List<MapPlane> = emptyList()
        var version = 0L
        var viewPendingSince: Long? = null

        while (currentCoroutineContext().isActive) {
            val reading = serverClock.read()
            val now = reading.serverTimeMillis
            val elapsed = reading.elapsed
            val currentViewport = viewport.value
            val currentFilter = filter.value
            val currentPinned = pinned.value
            val withTracks = tracksEnabled.value
            val glide = glides(currentViewport)

            val frame = synchronized(lock) {
                // Read with what is held for it, a last-seen position carries no hex to tell selections apart
                val currentSelection = selection.value
                val snapshot = latest
                val inputs = listOf(currentFilter, currentSelection, currentPinned, withTracks, glide)
                val previous = built
                // With nothing of the answer left out, a view that moved on has nothing more to show
                val leftDrawnArea = currentViewport != null &&
                        drawnArea?.let { currentViewport !in it && !drawnAll } != false
                // A newer answer to the same question waits like movement does, the selected aircraft
                // is drawn from every answer anyway
                val rebuild = previous == null ||
                        (snapshot !== seen && snapshot?.query != seen?.query) ||
                        inputs != builtFor ||
                        leftDrawnArea ||
                        elapsed - trafficBuiltAt >= moveInterval(currentViewport).inWholeMilliseconds

                currentSelection.hex?.let { traffic.endGlide(it) }
                if (rebuild) {
                    seen = snapshot
                    builtFor = inputs
                    trafficBuiltAt = elapsed
                    drawnArea = currentViewport?.padded()
                    val area = drawnArea
                    val selectedAndPinned = buildSet {
                        addAll(currentPinned)
                        currentSelection.hex?.let { add(it) }
                    }
                    val matching = traffic.planes(now, elapsed, glide)
                        .filter { it.matches(currentFilter, selectedAndPinned) }
                    inArea = matching.filter { area == null || area.containsPoint(it.latitude, it.longitude) }
                    drawnAll = inArea.size == matching.size
                    shown = inArea.filter { it.matchesList(currentFilter) }
                    drawnHexes = if (withTracks) shown.mapTo(HashSet()) { it.hex } else emptySet()
                }
                val trafficNow = if (rebuild) {
                    val rebuilt = shown.filter { it.hex != currentSelection.hex }
                    if (previous != null && rebuilt == previous.traffic) {
                        previous.traffic
                    } else {
                        version++
                        rebuilt
                    }
                } else {
                    previous.traffic
                }
                val fades = if (rebuild || elapsed - fadedAt >= FADE_TICK_MS) {
                    fadedAt = elapsed
                    traffic.fades(trafficNow.map { it.hex }, now)
                } else {
                    previous.fades
                }
                val tracks = when {
                    !withTracks -> null
                    rebuild -> {
                        val rebuilt = trafficNow.mapNotNull { track(it, elapsed, glide) }
                        previous?.tracks?.takeIf { it == rebuilt } ?: rebuilt
                    }
                    else -> previous.tracks
                }
                // Selections, pins and zooming in ask again with nothing missing from view, so what counts is the area answered
                val viewUnanswered = currentViewport != null &&
                        (!answeredThisVisit || snapshot == null || currentViewport !in snapshot.query.fetchedArea())
                viewPendingSince = if (viewUnanswered) viewPendingSince ?: elapsed else null
                val viewPending = viewPendingSince?.let { elapsed - it >= VIEW_PENDING_DELAY.inWholeMilliseconds } == true
                val onScreen = if (rebuild || currentViewport != previous.viewport) {
                    currentViewport?.let { vp -> inArea.filter { vp.containsPoint(it.latitude, it.longitude) } } ?: inArea
                } else {
                    previous.onScreen
                }
                val selectedPlane = currentSelection.hex?.let { traffic.plane(it, now) }

                Frame(
                    traffic = trafficNow,
                    trafficVersion = version,
                    fades = fades,
                    selectedHex = currentSelection.hex,
                    selected = selectedPlane,
                    selectedDetails = selectedDetails,
                    selectedMissing = selectedMissing,
                    selectedTrail = trail.segments(),
                    selectedTrailHead = currentSelection.hex?.let { trailHead(it) },
                    tracks = tracks,
                    viewport = currentViewport,
                    onScreen = onScreen,
                    shownCount = latestShownCount,
                    capped = snapshot?.capped == true,
                    totalMatching = snapshot?.totalMatching,
                    cutoffAltitudeFeet = snapshot?.cutoffAltitudeFeet?.takeIf { snapshot.capped },
                    filterPending = snapshot != null &&
                            (snapshot.query.militaryOnly != currentFilter.militaryOnly || snapshot.query.kinds != currentFilter.kinds.toWire()),
                    viewPending = viewPending,
                    sampledAt = elapsed,
                    sampledServerTime = now,
                    selectedAircraft = currentSelection.hex?.let { traffic.aircraft[it] },
                    selectedRememberedBearing = currentSelection.hex?.let { traffic.rememberedBearing(it) },
                    selectedTrailNewest = currentSelection.hex?.let { trail.points.lastOrNull() },
                    selectedTrailGaps = trail.gaps(),
                    selectedLastSeen = selectedLastSeen,
                    mapFilters = MapSidebarData.activeFilters(
                        isolating = currentFilter.isolated != null,
                        militaryOnly = currentFilter.militaryOnly,
                        kinds = currentFilter.kinds,
                    ),
                    selectionGeneration = currentSelection.generation,
                    selectionAnswered = answeredGeneration == currentSelection.generation,
                    selectedInDrawnArea = selectedPlane != null &&
                            drawnArea?.containsPoint(selectedPlane.latitude, selectedPlane.longitude) != false,
                )
            }
            built = frame
            send(frame)
            delay(TICK)
        }

        poller.cancel()
    }.flowOn(dispatcherProvider.Default)

    /**
     * Only positions up to the one [plane] is drawn from: an answer can carry an older position than
     * one already recorded, and a gliding aircraft has not reached its newest one yet; the line would
     * then end in a step back. Call with [lock] held.
     */
    private fun track(plane: MapPlane, elapsed: Long, glide: Boolean): Track? {
        val observedAt = traffic.drawnObservedAt(plane.hex, elapsed, glide) ?: return null
        val history = recentTracks.points(plane.hex)?.filter { it.observedAt <= observedAt }
        if (history.isNullOrEmpty()) return null
        return Track(
            plane = plane,
            latitudes = history.map { it.latitude } + plane.latitude,
            longitudes = history.map { it.longitude } + plane.longitude,
        )
    }

    /** Across a gap the aircraft was not seen, a joining line would be made up; call with [lock] held. */
    private fun trailHead(hex: AircraftHex): TrailPoint? {
        val observedAt = traffic.aircraft[hex]?.position?.observedAt ?: return null
        val newest = trail.points.lastOrNull() ?: return null
        return newest.takeIf { observedAt - it.observedAt in 0..SelectedTrail.MAX_GAP_MS }
    }

    private fun apply(snapshot: MapSnapshot) = synchronized(lock) {
        latest = snapshot
        val answeredArea = snapshot.query.fetchedArea()
        latestShownCount = snapshot.aircraft.count { answeredArea.containsPoint(it.position.latitude, it.position.longitude) }
        answeredThisVisit = true
        traffic.replace(snapshot.aircraft, snapshot.snapshot.serverTime.toEpochMilli(), snapshot.snapshot.receivedAtElapsed)
        if (tracksEnabled.value) recentTracks.record(traffic.aircraft, preferred = drawnHexes)
        trail.apply(snapshot)
        val current = selection.value
        if (snapshot.query.selectionGeneration == current.generation) answeredGeneration = current.generation
        if (snapshot.query.selectionGeneration == current.generation && current.hex != null) {
            if (snapshot.selected != null) selectedDetails = snapshot.selected
            selectedMissing = current.hex.takeIf { snapshot.selected == null }
            selectedLastSeen = if (snapshot.selected != null) null else newestLastSeen(snapshot)
        }
        log(TAG, VERBOSE) { "Answer: ${snapshot.aircraft.size} aircraft, capped=${snapshot.capped}" }
    }

    /**
     * An answer can bring an older last-seen position than the one before, or none for a while; neither
     * replaces the held one, the marker would step back or flicker. Call with [lock] held.
     */
    private fun newestLastSeen(snapshot: MapSnapshot): Sighting? {
        val held = selectedLastSeen
        val answered = snapshot.selectedLastSeen
            ?.let { Sighting(it.latitude, it.longitude, it.observedAt, it.trackDegrees?.toFloat()) }
            ?: return held
        return if (held != null && held.observedAt > answered.observedAt) held else answered
    }

    /**
     * A new request only when what is asked for changed, the view left what was fetched, zoomed in
     * on a capped answer, where a smaller area can bring aircraft the cap left out, or zoomed in far
     * enough that most of the fetched area is out of sight.
     */
    private fun queries(): Flow<AircraftRepo.ViewingQuery.Map> =
        combine(
            viewport.filterNotNull(),
            selection,
            pinned,
            filter.map { Triple(it.militaryOnly, it.kinds.toWire(), it.labelFields) }.distinctUntilChanged(),
        ) { vp, sel, pins, (militaryOnly, kinds, labelFields) -> QueryInputs(vp, sel, pins, militaryOnly, kinds, labelFields) }
            .scan<QueryInputs, Pair<AircraftRepo.ViewingQuery.Map, MapViewport>?>(null) { previous, (vp, sel, pins, militaryOnly, kinds, labelFields) ->
                val selected = sel.hex?.lowercase()
                val pinnedIds = pins.map { it.lowercase() }
                if (previous != null) {
                    val (query, fetched) = previous
                    val sameInputs = query.selected == selected &&
                            query.selectionGeneration == sel.generation &&
                            query.pinned == pinnedIds &&
                            query.militaryOnly == militaryOnly &&
                            query.kinds == kinds &&
                            query.labelFields == labelFields
                    val zoomedIntoCapped = synchronized(lock) { latest?.capped == true } &&
                            vp.zoom >= fetched.zoom + CAPPED_REFETCH_ZOOM
                    // Zoomed far in, the old area would keep bringing aircraft nobody sees
                    val tooWide = fetched.area > vp.padded().area * MAX_FETCHED_AREA_RATIO
                    if (sameInputs && vp in fetched && !zoomedIntoCapped && !tooWide) return@scan previous
                }
                val area = vp.padded()
                AircraftRepo.ViewingQuery.Map(
                    south = area.south,
                    north = area.north,
                    west = area.west,
                    east = area.east,
                    selected = selected,
                    pinned = pinnedIds,
                    selectionGeneration = sel.generation,
                    militaryOnly = militaryOnly,
                    kinds = kinds,
                    labelFields = labelFields,
                ) to area
            }
            .filterNotNull()
            .map { it.first }
            .distinctUntilChanged()

    private fun AircraftRepo.ViewingQuery.Map.fetchedArea() = MapViewport(south, north, west, east, zoom = 0.0)

    private fun MapPlane.matches(filter: Filter, selectedAndPinned: Set<AircraftHex>): Boolean {
        filter.isolated?.let { return hex in it }
        if (hex in selectedAndPinned) return true
        if (filter.militaryOnly && !military) return false
        if (filter.kinds.isNotEmpty() && kind !in filter.kinds) return false
        return true
    }

    private fun MapPlane.matchesList(filter: Filter): Boolean {
        if (filter.query.isNotBlank() && !matchesQuery(filter.query)) return false
        filter.watches?.let { if (!it.matches(this)) return false }
        return true
    }

    companion object {
        const val MAX_PINNED = 100
        val HISTORY_WINDOW: java.time.Duration = java.time.Duration.ofDays(7)

        /** The start of the UTC hour [HISTORY_WINDOW] before [now], the oldest time the history keeps. */
        internal fun historyRetentionStart(now: Long): Long = ReplayLoad.hourOf(now - HISTORY_WINDOW.toMillis())
        private const val CAPPED_REFETCH_ZOOM = 1.0
        private const val MAX_FETCHED_AREA_RATIO = 4.0
        private const val FADE_TICK_MS = 1_000L
        private val TICK = 100.milliseconds
        private val MAX_MOVE_INTERVAL = 5.seconds

        // An answer that arrives quickly would only make the note blink
        private val VIEW_PENDING_DELAY = 500.milliseconds

        /** tar1090's zoom 0: one 256 px tile, here one dp, spans the equator. */
        private const val EQUATOR_METERS_PER_DP = 156_543.03
        private const val AIRLINER_METERS_PER_SECOND = 231.5

        /**
         * Rebuilt less often, a glide would only show a step or two; an answer arriving just before
         * a rebuild would also keep the held position for another interval.
         */
        private val MAX_GLIDE_INTERVAL = 250.milliseconds

        private fun glides(viewport: MapViewport?): Boolean = moveInterval(viewport) <= MAX_GLIDE_INTERVAL

        /**
         * How long aircraft can keep their drawn position: until an airliner at 450 kt has moved
         * about one dp. At 50 degrees north that is 1.7 s at zoom 8 and 0.1 s at zoom 12.
         */
        internal fun moveInterval(viewport: MapViewport?): Duration {
            viewport ?: return MAX_MOVE_INTERVAL
            val latitude = Math.toRadians((viewport.south + viewport.north) / 2)
            val metersPerDp = EQUATOR_METERS_PER_DP * cos(latitude) / 2.0.pow(viewport.zoom)
            return (metersPerDp / AIRLINER_METERS_PER_SECOND).seconds.coerceIn(TICK, MAX_MOVE_INTERVAL)
        }
        private val TAG = logTag("Map", "AircraftProvider")
    }
}
