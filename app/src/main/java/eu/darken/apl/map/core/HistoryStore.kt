package eu.darken.apl.map.core

import eu.darken.apl.common.debug.logging.Logging.Priority.VERBOSE
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.server.ServerClock
import eu.darken.apl.watch.core.history.WatchServerIdentity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Final history hours in memory: one aircraft's hour, also known empty, and complete hours of a location watch's
 * area. Provisional hours never come here, they can still change. The least recently used hours go first once
 * [Limits] are exceeded; hours that started before the UTC hour 7 days back are dropped, and an hour whose `from` lies
 * more than 7 days back is not served.
 */
@Singleton
class HistoryStore internal constructor(
    private val serverClock: ServerClock,
    private val limits: Limits,
) {

    @Inject
    constructor(serverClock: ServerClock) : this(serverClock, Limits())

    /** [maxBytes] is an estimate of the heap the held hours take, in bytes. */
    data class Limits(
        val maxPoints: Int = MAX_POINTS,
        val maxBytes: Long = MAX_BYTES,
        val maxEntries: Int = MAX_ENTRIES,
    )

    private sealed interface Key {
        val hour: Long
    }

    private data class AircraftKey(val hex: AircraftHex, override val hour: Long) : Key

    private data class AreaKey(
        val installationId: String,
        val serverWatchId: String,
        val revision: Long,
        override val hour: Long,
    ) : Key

    /** [from] is where the held points start counting as the hour's own. */
    private class Entry(val value: Any, val from: Long, val points: Int, val bytes: Long)

    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
    private var points = 0L
    private var bytes = 0L
    private var sweptBefore = Long.MIN_VALUE

    /** False when [chunk] was not kept: not final, already out of retention, or larger than the whole store. */
    @Synchronized
    fun putAircraftHour(chunk: AircraftHourChunk): Boolean {
        if (!chunk.isFinal) return false
        return put(AircraftKey(chunk.hex.uppercase(), chunk.hour), chunk, chunk.from, chunk.pointCount, bytesOf(chunk))
    }

    @Synchronized
    fun aircraftHour(hex: AircraftHex, hour: Long): AircraftHourChunk? =
        get(AircraftKey(hex.uppercase(), ReplayLoad.hourOf(hour))) as AircraftHourChunk?

    /** The held hours of [hex] that overlap `[from, until)`, ascending, e.g. one day of it. */
    @Synchronized
    fun aircraftHours(hex: AircraftHex, from: Long, until: Long): List<AircraftHourChunk> {
        val upper = hex.uppercase()
        val result = mutableListOf<AircraftHourChunk>()
        var hour = ReplayLoad.hourOf(from)
        while (hour < until) {
            (get(AircraftKey(upper, hour)) as AircraftHourChunk?)?.let { result.add(it) }
            hour += HOUR_MS
        }
        return result
    }

    /** False when [area] was not kept: not final, already out of retention, or larger than the whole store. */
    @Synchronized
    fun putAreaHour(identity: WatchServerIdentity, area: AreaHourChunk): Boolean {
        if (!area.isFinal || area.aircraft.any { !it.isFinal }) return false
        return put(areaKey(identity, area.hour), area, area.from, area.pointCount, bytesOf(area))
    }

    @Synchronized
    fun areaHour(identity: WatchServerIdentity, hour: Long): AreaHourChunk? =
        get(areaKey(identity, ReplayLoad.hourOf(hour))) as AreaHourChunk?

    @Synchronized
    fun clear() {
        entries.clear()
        points = 0
        bytes = 0
    }

    private fun areaKey(identity: WatchServerIdentity, hour: Long) =
        AreaKey(identity.installationId, identity.serverWatchId, identity.revision, hour)

    private fun put(key: Key, value: Any, from: Long, pointCount: Int, size: Long): Boolean {
        val oldest = sweep()
        if (key.hour < oldest) return false
        if (pointCount > limits.maxPoints || size > limits.maxBytes || limits.maxEntries < 1) return false
        remove(key)
        entries[key] = Entry(value, from, pointCount, size)
        points += pointCount
        bytes += size
        val eldest = entries.entries.iterator()
        while (entries.size > limits.maxEntries || points > limits.maxPoints || bytes > limits.maxBytes) {
            val entry = eldest.next().value
            points -= entry.points
            bytes -= entry.bytes
            eldest.remove()
        }
        return true
    }

    private fun get(key: Key): Any? {
        if (key.hour < sweep()) return null
        val entry = entries[key] ?: return null
        // Once the cutoff passed into the oldest hour, it holds points a new answer would no longer have
        if (entry.from < serverClock.now().toEpochMilli() - RETENTION_MS) return null
        return entry.value
    }

    private fun remove(key: Key) {
        entries.remove(key)?.let {
            points -= it.points
            bytes -= it.bytes
        }
    }

    /** The start of the oldest hour still served; drops older ones the first time it moves on. */
    private fun sweep(): Long {
        val oldest = ReplayLoad.hourOf(serverClock.now().toEpochMilli() - RETENTION_MS)
        if (oldest > sweptBefore) {
            val stale = entries.keys.filter { it.hour < oldest }
            stale.forEach { remove(it) }
            if (stale.isNotEmpty()) log(TAG, VERBOSE) { "Dropped ${stale.size} hours before $oldest" }
            sweptBefore = oldest
        }
        return oldest
    }

    companion object {
        /** Together about the size [MAX_BYTES] allows, at [POINT_BYTES] each. */
        const val MAX_POINTS = 500_000
        const val MAX_BYTES = 48L * 1024 * 1024
        const val MAX_ENTRIES = 50_000

        private const val HOUR_MS = 3_600_000L
        private const val RETENTION_MS = 7 * 24 * HOUR_MS

        // Estimated heap per object as held here: a TrailPoint with its boxed altitude, the HistoryPoint and its list slot
        private const val POINT_BYTES = 96L
        private const val RUN_BYTES = 96L
        private const val SEGMENT_BYTES = 48L
        private const val CHUNK_BYTES = 256L

        private fun bytesOf(chunk: AircraftHourChunk): Long =
            CHUNK_BYTES + chunk.segments.size * SEGMENT_BYTES + chunk.pointCount * POINT_BYTES + chunk.runs.size * RUN_BYTES

        private fun bytesOf(area: AreaHourChunk): Long = CHUNK_BYTES + area.aircraft.sumOf { bytesOf(it) }

        private val TAG = logTag("Map", "History", "Store")
    }
}
