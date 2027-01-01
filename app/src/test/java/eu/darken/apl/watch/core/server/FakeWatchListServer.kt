package eu.darken.apl.watch.core.server

import eu.darken.apl.server.api.SelectionRequest
import eu.darken.apl.server.api.WatchEvent
import eu.darken.apl.server.api.WatchEventAircraft
import eu.darken.apl.server.api.WatchEventsResponse
import eu.darken.apl.server.api.WatchListBreadth
import eu.darken.apl.server.api.WatchListLimits
import eu.darken.apl.server.api.WatchListResponse
import eu.darken.apl.server.api.WatchListWatch
import eu.darken.apl.server.api.WatchMutationResponse
import eu.darken.apl.server.api.WatchRollup
import eu.darken.apl.server.api.WatchRollupsResponse
import eu.darken.apl.server.api.WatchUpsertRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

internal fun problem(status: Int, code: String, retryAfterHeader: String? = null) = MockResponse()
    .setResponseCode(status)
    .setHeader("Content-Type", "application/problem+json")
    .apply { retryAfterHeader?.let { setHeader("Retry-After", it) } }
    .setBody("""{"type":"about:blank","title":"x","status":$status,"detail":"detail","code":"$code"}""")

/** A watch list server that keeps its state in memory and answers by the API rules. */
internal class FakeWatchListServer(private val json: Json, private val now: Instant) : Dispatcher() {

    inner class Call(val method: String, val path: String, val body: String)

    val calls = CopyOnWriteArrayList<Call>()
    var revision = 0L
    var state = "active"
    var cursor = 0L
    /** The first this many watches that take a slot are active, in creation order; the others are paused. */
    var maxActive = 10
    var maxStored = 50

    /** The legacy watch types the tier allows, a watch of another type is paused `tier`. */
    var allowedTypes = setOf("hex", "callsign", "squawk", "location")

    /**
     * The filter keys the tier allows, e.g. `hex` and `callsign` for Free: a filter watch with any other
     * key is paused `tier`. Null allows every key.
     */
    var allowedFilterFields: Set<String>? = null

    /** Wider areas take no slot, like the access's maximum location radius; for a filter's `area` too. */
    var maxRadiusKm = 250.0

    /** Whether a filter watch whose breadth is `too_broad` is paused `too_broad`, taking no slot. */
    var pausesTooBroad = false

    /** The backfill a create or a definition change answers with. */
    var newBackfill = "done"

    /** Whether a PUT may carry a filter, as `watch_filters` in the access policy says. */
    var filtersOn = false

    /** The breadth a create or a definition change in the filter shape answers with. */
    var newBreadth: WatchListBreadth? = null

    /**
     * Whether the server serves aircraft events: only then do its answers carry each watch's alert
     * settings, and only then does a selection take them.
     */
    var aircraftEventsOn = false

    /** In creation order. */
    val watches = mutableListOf<WatchListWatch>()

    /** Runs before the regular handling, a non-null answer replaces it. */
    var intercept: (Call) -> MockResponse? = { null }
    private var nextWatchId = 1

    val events = mutableListOf<WatchEvent>()
    var eventPageSize = Int.MAX_VALUE

    /** Polls from before this seq are answered as an expired cursor. */
    var expiredBefore: Long? = null

    val rollups = mutableListOf<WatchRollup>()
    var rollupSeq = 0L
    var rollupPageSize = Int.MAX_VALUE

    /** Rollup polls from before this seq, except from the start, are answered as an expired cursor. */
    var rollupsExpiredBefore: Long? = null

    /** Stores the next copy of a rollup hour; it replaces an earlier copy with the same identity. */
    fun rollup(
        remote: WatchListWatch,
        hour: Instant,
        count: Int,
        coverage: String,
        source: String = "live",
        final: Boolean = true,
        lastSeenAt: Instant? = null,
        lastSeenCallsign: String? = null,
        countCapped: Boolean = false,
    ): WatchRollup {
        val rollup = WatchRollup(
            seq = ++rollupSeq,
            watchId = remote.watchId,
            localId = remote.localId,
            revision = remote.revision,
            hour = hour.toEpochMilli(),
            source = source,
            evaluationBasis = "recent_messages",
            aircraftCount = count,
            coverage = coverage,
            coveredMinutes = if (coverage == "full") 60 else null,
            isFinal = final,
            lastSeenAt = lastSeenAt?.toEpochMilli(),
            lastSeenAircraftId = lastSeenAt?.let { remote.value },
            lastSeenCallsign = lastSeenCallsign,
            countCapped = countCapped,
        )
        rollups.removeAll {
            it.watchId == rollup.watchId && it.revision == rollup.revision &&
                    it.hour == rollup.hour && it.source == rollup.source
        }
        rollups += rollup
        return rollup
    }

    /** Adds the next event; the list's cursor follows it. */
    fun event(
        kind: String,
        remote: WatchListWatch,
        observedAt: Instant = now,
        revision: Int = remote.revision,
        aircraftIds: List<String> = listOf(remote.value ?: "3C65A3"),
        callsign: String? = null,
        aircraft: WatchEventAircraft? = null,
    ): WatchEvent {
        val event = WatchEvent(
            seq = cursor + 1,
            kind = kind,
            observedAt = observedAt.toEpochMilli(),
            watchId = remote.watchId,
            localId = remote.localId,
            revision = revision,
            aircraftIds = if (kind == "matched") aircraftIds else null,
            totalMatching = if (kind == "matched") aircraftIds.size else null,
            callsign = if (kind == "matched") callsign else null,
            aircraft = if (kind == "matched") aircraft else null,
        )
        events += event
        cursor = event.seq
        return event
    }

    /**
     * Adds the next aircraft event, `aircraft_matched` or `aircraft_unmatched` as the server sends them: an
     * unmatched one is `left` unless [reason] says otherwise. The list's cursor follows it.
     */
    fun aircraftEvent(
        kind: String,
        remote: WatchListWatch,
        aircraftId: String? = remote.value ?: "3C65A3",
        reason: String? = if (kind == "aircraft_unmatched") "left" else null,
        capReached: Boolean = false,
        observedAt: Instant = now,
        revision: Int = remote.revision,
        callsign: String? = null,
        aircraft: WatchEventAircraft? = null,
    ): WatchEvent {
        val event = WatchEvent(
            seq = cursor + 1,
            kind = kind,
            observedAt = observedAt.toEpochMilli(),
            watchId = remote.watchId,
            localId = remote.localId,
            revision = revision,
            callsign = callsign,
            aircraft = aircraft,
            aircraftId = aircraftId,
            reason = reason,
            capReached = capReached.takeIf { it },
        )
        events += event
        cursor = event.seq
        return event
    }

    fun gap(): WatchEvent {
        val event = WatchEvent(
            seq = cursor + 1,
            kind = "coverage_gap",
            observedAt = now.toEpochMilli(),
            gapFrom = now.minus(Duration.ofMinutes(5)).toEpochMilli(),
            gapUntil = now.toEpochMilli(),
        )
        events += event
        cursor = event.seq
        return event
    }

    fun seedLocation(
        localId: String,
        latitude: Double,
        longitude: Double,
        radiusKm: Double,
        minAltitudeFt: Int?,
        maxAltitudeFt: Int?,
    ): WatchListWatch {
        watches += WatchListWatch(
            localId = localId,
            watchId = "server-${nextWatchId++}",
            type = "location",
            latitude = latitude,
            longitude = longitude,
            radiusKm = radiusKm,
            minAltitudeFt = minAltitudeFt,
            maxAltitudeFt = maxAltitudeFt,
            revision = 1,
            status = "active",
            createdAt = now.toEpochMilli(),
            updatedAt = now.toEpochMilli(),
            presence = "unknown",
            eventSeq = 0,
            backfill = "done",
        )
        restatus()
        revision++
        return watches.last()
    }

    fun seedFilter(localId: String, filter: JsonObject, presence: String = "absent"): WatchListWatch {
        watches += WatchListWatch(
            localId = localId,
            watchId = "server-${nextWatchId++}",
            type = "filter",
            filter = filter,
            revision = 1,
            status = "active",
            createdAt = now.toEpochMilli(),
            updatedAt = now.toEpochMilli(),
            presence = presence,
            eventSeq = 0,
            backfill = "done",
        )
        restatus()
        revision++
        return watches.last()
    }

    /** Replaces a watch's breadth as the server's assessment changes, without a revision change. */
    fun setBreadth(localId: String, breadth: WatchListBreadth?) {
        val index = watches.indexOfFirst { it.localId == localId }
        watches[index] = watches[index].copy(breadth = breadth)
    }

    fun seed(localId: String, hex: String, presence: String): WatchListWatch {
        val watch = WatchListWatch(
            localId = localId,
            watchId = "server-${nextWatchId++}",
            type = "hex",
            value = hex,
            revision = 1,
            status = "active",
            createdAt = now.toEpochMilli(),
            updatedAt = now.toEpochMilli(),
            presence = presence,
            eventSeq = 0,
            backfill = "done",
        )
        watches += watch
        restatus()
        revision++
        return watches.last()
    }

    @Synchronized
    override fun dispatch(request: RecordedRequest): MockResponse {
        val call = Call(request.method!!, request.path!!, request.body.readUtf8())
        calls += call
        intercept(call)?.let { return it }
        return when {
            call.method == "GET" && call.path == LIST_PATH -> ok(list())
            call.method == "GET" && call.path.startsWith(EVENTS_PATH) -> pollEvents(call.path)
            call.method == "GET" && call.path.startsWith(ROLLUPS_PATH) -> pollRollups(call.path)
            call.method == "PUT" && call.path == SELECTION_PATH -> select(call)
            call.method == "PUT" && call.path.startsWith(WATCHES_PATH) -> {
                upsert(call.path.removePrefix(WATCHES_PATH), json.decodeFromString(call.body))
            }

            call.method == "DELETE" && call.path.startsWith(WATCHES_PATH) -> {
                if (watches.removeAll { it.localId == call.path.removePrefix(WATCHES_PATH) }) {
                    restatus()
                    revision++
                }
                MockResponse().setResponseCode(204)
            }

            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun WatchListWatch.withinTier(): Boolean {
        if (type != "filter") return type in allowedTypes && (type != "location" || (radiusKm ?: 0.0) <= maxRadiusKm)
        val keys = filter?.keys.orEmpty()
        val areaRadiusKm = ((filter?.get("area") as? JsonObject)?.get("radiusKm") as? JsonPrimitive)?.doubleOrNull
        return allowedFilterFields.let { allowed -> allowed == null || keys.all { it in allowed } } &&
                (areaRadiusKm ?: 0.0) <= maxRadiusKm
    }

    private fun WatchListWatch.isTooBroad(): Boolean =
        pausesTooBroad && type == "filter" && breadth?.state == TOO_BROAD

    /**
     * Derives the active and the tier, breadth and limit paused statuses, in that precedence; a watch
     * paused for another reason is left alone.
     */
    private fun restatus(): Boolean {
        val derived = if (pausesTooBroad) DERIVED_PAUSES + TOO_BROAD else DERIVED_PAUSES
        var active = 0
        var changed = false
        watches.indices.forEach { index ->
            val watch = watches[index]
            if (watch.status != "active" && watch.pauseReason !in derived) return@forEach
            val pauseReason = when {
                !watch.withinTier() -> "tier"
                watch.isTooBroad() -> TOO_BROAD
                active < maxActive -> {
                    active++
                    null
                }

                else -> "over_limit"
            }
            val status = if (pauseReason == null) "active" else "paused"
            if (watch.status != status || watch.pauseReason != pauseReason) {
                watches[index] = watch.copy(status = status, pauseReason = pauseReason)
                changed = true
            }
        }
        return changed
    }

    /** A status change no mutation announced, e.g. after a lower [maxActive], raises the revision too. */
    private fun settle() {
        if (restatus()) revision++
    }

    private fun list(): WatchListResponse {
        settle()
        return WatchListResponse(
            serverTime = now.toEpochMilli(),
            revision = revision,
            state = state,
            limits = WatchListLimits(maxActiveWatches = maxActive, maxStoredWatches = maxStored),
            watches = if (state == "expired") emptyList() else watches.map { it.served() },
            cursor = cursor,
        )
    }

    /** As answered: every watch with its enabled state, and its alert settings while aircraft events are on. */
    private fun WatchListWatch.served() = copy(
        enabled = enabled ?: true,
        alertSettings = if (aircraftEventsOn) alertSettings ?: Json.parseToJsonElement(NO_SETTINGS).jsonObject else null,
    )

    /** Commits a selection by the API rules and answers with the list. */
    fun select(call: Call): MockResponse {
        val body = json.decodeFromString<SelectionRequest>(call.body)
        if (body.expectedListRevision != revision) return problem(409, "revision_conflict")
        val named = body.watches.map { it.localId }
        if (named.size != named.toSet().size || named.toSet() != watches.map { it.localId }.toSet()) {
            return problem(400, "invalid_request")
        }
        if (!aircraftEventsOn && body.watches.any { it.alertSettings != null }) {
            return problem(403, "watch_aircraft_events_unavailable")
        }
        val byId = watches.associateBy { it.localId }
        val selected = body.watches.map { entry ->
            val watch = byId.getValue(entry.localId)
            val paused = when {
                !entry.enabled -> "paused" to "user"
                watch.pauseReason == "user" -> "active" to null
                else -> watch.status to watch.pauseReason
            }
            watch.copy(
                enabled = entry.enabled,
                status = paused.first,
                pauseReason = paused.second,
                alertSettings = entry.alertSettings ?: watch.alertSettings,
            )
        }
        watches.clear()
        watches += selected
        restatus()
        revision++
        return ok(list())
    }

    private fun pollEvents(path: String): MockResponse {
        settle()
        val url = "http://fake$path".toHttpUrl()
        val after = url.queryParameter("after")!!.toLong()
        val limit = url.queryParameter("limit")?.toInt() ?: 200
        expiredBefore?.let { if (after < it) return problem(410, "cursor_expired") }
        val pending = events.filter { it.seq > after }.sortedBy { it.seq }
        val page = pending.take(minOf(limit, eventPageSize))
        val body = WatchEventsResponse(
            serverTime = now.toEpochMilli(),
            events = page,
            cursor = page.lastOrNull()?.seq ?: after,
            hasMore = pending.size > page.size,
            listRevision = revision,
        )
        return MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody(json.encodeToString(WatchEventsResponse.serializer(), body))
    }

    private fun pollRollups(path: String): MockResponse {
        val url = "http://fake$path".toHttpUrl()
        val after = url.queryParameter("after")!!.toLong()
        val limit = url.queryParameter("limit")?.toInt() ?: 500
        rollupsExpiredBefore?.let { if (after != 0L && after < it) return problem(410, "cursor_expired") }
        val pending = rollups.filter { it.seq > after }.sortedBy { it.seq }
        val page = pending.take(minOf(limit, rollupPageSize))
        val body = WatchRollupsResponse(
            serverTime = now.toEpochMilli(),
            rollups = page,
            cursor = page.lastOrNull()?.seq ?: after,
            hasMore = pending.size > page.size,
        )
        return MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody(json.encodeToString(WatchRollupsResponse.serializer(), body))
    }

    private fun WatchListWatch.sameDefinition(body: WatchUpsertRequest): Boolean {
        if (body.filter != null) return type == "filter" && filter == body.filter
        if (type != body.type) return false
        return if (type == "location") {
            latitude == body.latitude && longitude == body.longitude && radiusKm == body.radiusKm &&
                    minAltitudeFt == body.minAltitudeFt && maxAltitudeFt == body.maxAltitudeFt
        } else {
            value?.trim()?.uppercase() == body.value?.trim()?.uppercase()
        }
    }

    private fun upsert(localId: String, body: WatchUpsertRequest): MockResponse {
        if (body.filter != null && !filtersOn) return problem(403, "watch_filters_unavailable")
        if (state == "expired") {
            watches.clear()
            state = "active"
        }
        val index = watches.indexOfFirst { it.localId == localId }
        if (index >= 0) {
            if (watches[index].sameDefinition(body)) {
                settle()
                return ok(WatchMutationResponse(revision, watches[index]))
            }
            val existing = watches[index]
            if (body.expectedWatchRevision != existing.revision) return problem(409, "revision_conflict")
            val updated = existing.copy(
                type = body.type ?: "filter",
                value = body.value,
                latitude = body.latitude,
                longitude = body.longitude,
                radiusKm = body.radiusKm,
                minAltitudeFt = body.minAltitudeFt,
                maxAltitudeFt = body.maxAltitudeFt,
                filter = body.filter,
                breadth = newBreadth.takeIf { body.filter != null },
                revision = existing.revision + 1,
                presence = "unknown",
                eventSeq = 0,
                backfill = newBackfill,
            )
            watches[index] = updated
            restatus()
            revision++
            return ok(WatchMutationResponse(revision, watches[index]))
        }
        if (body.expectedWatchRevision != null) return problem(404, "watch_not_found")
        if (watches.size >= maxStored) return problem(409, "stored_watch_limit")
        val created = WatchListWatch(
            localId = localId,
            watchId = "server-${nextWatchId++}",
            type = body.type ?: "filter",
            value = body.value,
            latitude = body.latitude,
            longitude = body.longitude,
            radiusKm = body.radiusKm,
            minAltitudeFt = body.minAltitudeFt,
            maxAltitudeFt = body.maxAltitudeFt,
            filter = body.filter,
            breadth = newBreadth.takeIf { body.filter != null },
            revision = 1,
            status = "active",
            createdAt = now.toEpochMilli(),
            updatedAt = now.toEpochMilli(),
            presence = body.baseline ?: "unknown",
            eventSeq = 0,
            backfill = newBackfill,
        )
        watches += created
        restatus()
        revision++
        return ok(WatchMutationResponse(revision, watches.last()), status = 201)
    }

    private fun ok(body: WatchListResponse) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(json.encodeToString(WatchListResponse.serializer(), body))

    private fun ok(body: WatchMutationResponse, status: Int = 200) = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody(json.encodeToString(WatchMutationResponse.serializer(), body.copy(watch = body.watch.served())))

    companion object {
        const val LIST_PATH = "/api/v1/watchlist"
        const val WATCHES_PATH = "/api/v1/watchlist/watches/"
        const val EVENTS_PATH = "/api/v1/watchlist/events"
        const val ROLLUPS_PATH = "/api/v1/watchlist/rollups"
        const val SELECTION_PATH = "/api/v1/watchlist/selection"

        const val NO_SETTINGS = """{"aircraftEvents":[]}"""

        /** The pause reasons the fake derives from the slots itself, see [pausesTooBroad] for the breadth. */
        private val DERIVED_PAUSES = setOf("over_limit", "tier")
        private const val TOO_BROAD = "too_broad"
    }
}
