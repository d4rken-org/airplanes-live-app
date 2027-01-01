package eu.darken.apl.watch.core.types

import android.location.Location
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.history.WatchCheck
import eu.darken.apl.watch.core.server.WatchServerStatus
import java.time.Instant
import java.util.Locale

/** Built by [Watch.from] for a filter of an area, optionally with an altitude band, and nothing else. */
data class LocationWatch(
    private val row: WatchEntity,
    private val decoded: WatchFilter,
) : Watch {
    override val id: WatchId
        get() = row.id
    override val addedAt: Instant
        get() = row.createdAt
    override val note: String
        get() = row.note
    override val isNotificationEnabled: Boolean
        get() = row.notificationEnabled

    override val definitionRevision: Long
        get() = row.definitionRevision
    override val localGeneration: Long
        get() = row.localGeneration

    override val name: String?
        get() = row.name
    override val filter: WatchFilterCodec.StoredResult
        get() = WatchFilterCodec.StoredResult.Decoded(decoded)
    override val alertSettings: String?
        get() = row.alertSettings
    override val settingsGeneration: Long
        get() = row.settingsGeneration
    override val channelId: String?
        get() = row.channelId

    val label: String
        get() = row.name ?: ""

    val latitude: Double
        get() = decoded.area!!.latitude

    val longitude: Double
        get() = decoded.area!!.longitude

    /** The Float the radius was created from: 3.333300048828125 km is 3333.3f m again. */
    val radiusInMeters: Float
        get() = (decoded.area!!.radiusKm * 1000).toFloat()

    /** Lower end of the altitude band, null for no lower limit. */
    val minAltitudeFt: Int?
        get() = decoded.altitudeFt?.min

    /** Upper end of the altitude band, null for no upper limit. */
    val maxAltitudeFt: Int?
        get() = decoded.altitudeFt?.max

    val center: Location
        get() = Location("watch").apply {
            latitude = this@LocationWatch.latitude
            longitude = this@LocationWatch.longitude
        }

    data class Status(
        override val watch: LocationWatch,
        override val lastHit: WatchCheck?,
        override val tracked: Set<Aircraft> = emptySet(),
        override val server: WatchServerStatus? = null,
    ) : Watch.Status {
        val label: String
            get() = watch.label
        val radiusInMeters: Float
            get() = watch.radiusInMeters
    }

    companion object {
        /** The radius limit when the server has not stated one. */
        const val DEFAULT_MAX_RADIUS_KM = 250
        const val MIN_RADIUS_KM = 2

        /** A new watch starts at the radius stop nearest to this. */
        const val DEFAULT_RADIUS_METERS = 25_000f

        /** Within the allowed range, give or take what converting a radius between units rounds off. */
        fun radiusAllowed(meters: Float, maxRadiusKm: Int): Boolean =
            meters >= MIN_RADIUS_KM * 1000f - RADIUS_TOLERANCE_METERS && meters <= maxRadiusKm * 1000f + RADIUS_TOLERANCE_METERS

        /** A radius already stored may be one an older, higher limit allowed. */
        fun radiusSaveAllowed(meters: Float, storedMeters: Float?, maxRadiusKm: Int): Boolean =
            meters == storedMeters || radiusAllowed(meters, maxRadiusKm)

        private const val RADIUS_TOLERANCE_METERS = 0.5f

        /** The highest altitude band bound the server takes. */
        const val MAX_ALTITUDE_FT = 60_000

        /** Each bound is open (null) or within 0..[MAX_ALTITUDE_FT]; with both set, `min <= max`. */
        fun altitudeBandAllowed(minFt: Int?, maxFt: Int?): Boolean {
            if (minFt != null && minFt !in 0..MAX_ALTITUDE_FT) return false
            if (maxFt != null && maxFt !in 0..MAX_ALTITUDE_FT) return false
            return minFt == null || maxFt == null || minFt <= maxFt
        }

        /** Locale independent, a decimal comma would make "50,81, 6,07". */
        fun formatCoordinates(latitude: Double, longitude: Double, decimals: Int = 2): String =
            "%.${decimals}f, %.${decimals}f".format(Locale.ROOT, latitude, longitude)
    }
}
