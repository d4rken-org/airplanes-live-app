package eu.darken.apl.map.core

import android.os.Parcelable
import eu.darken.apl.airport.core.AirportTarget
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable

@Parcelize
@Serializable
data class MapOptions(
    val feeds: Set<MapFeedId> = emptySet(),
    val filter: Filter = Filter(),
    val rendering: Rendering = Rendering(),
    val toggles: Toggles = Toggles(),
    val camera: Camera? = null,
    /** Highlighted on the map, the website gets no such highlight. */
    val airport: AirportTarget? = null,
    /** Follows the aircraft [filter] selects, with its sheet at the peek. The website gets no follow. */
    val follow: Boolean = false,
    /**
     * Server epoch ms. With [follow], opens the selected aircraft's history at this time when the map's answer says
     * it is not live. The website gets no history.
     */
    val replayAt: Long? = null,
    /**
     * With [follow], opens the selected aircraft's history at its first position in this window, also while it is
     * live, or at the position closest to it. Says so when the history can't be shown. The website gets no history.
     */
    val replayWindow: ReplayWindow? = null,
    /**
     * Replays a location watch's area over the kept days, opened on the local day of [AreaReplay.at], keeping what
     * the map selected and pinned. The website gets no history.
     */
    val areaReplay: AreaReplay? = null,
    /**
     * Opens [ReplayLeg.hex]'s history paused at the flight's departure, only once its positions still match the flight
     * row it came from; says so when they don't or the history can't be shown. The website gets no history.
     */
    val replayLeg: ReplayLeg? = null,
) : Parcelable {

    /** Server epoch ms, `[from, until)`. */
    @Parcelize
    @Serializable
    data class ReplayWindow(
        val from: Long,
        val until: Long,
    ) : Parcelable

    /**
     * One flight of [hex] as the list answer of [revision] had it, server epoch ms: [pointCount] airborne positions
     * from [firstAt] through [lastAt], the replay opens at [departureAt].
     */
    @Parcelize
    @Serializable
    data class ReplayLeg(
        val hex: AircraftHex,
        val revision: String,
        val firstAt: Long,
        val lastAt: Long,
        val pointCount: Int,
        val departureAt: Long,
    ) : Parcelable {
        companion object {
            fun of(hex: AircraftHex, revision: String, leg: FlightLeg) = ReplayLeg(
                hex = hex,
                revision = revision,
                firstAt = leg.firstAt,
                lastAt = leg.lastAt,
                pointCount = leg.pointCount,
                departureAt = leg.departure.at,
            )
        }
    }

    /**
     * [hours] are the picked UTC hours (epoch ms), two for the repeated hour of a clock change; the replay opens at
     * [at], one of them. The watch fields identify the server watch and revision the hours belong to, [zone] is the
     * zone id whose local days the replay shows and steps through, and the circle is that revision's area.
     */
    @Parcelize
    @Serializable
    data class AreaReplay(
        val hours: List<Long>,
        val at: Long,
        val localId: String,
        val serverWatchId: String,
        val revision: Long,
        val installationId: String,
        val zone: String,
        val latitude: Double,
        val longitude: Double,
        val radiusMeters: Float,
    ) : Parcelable

    @Parcelize
    @Serializable
    data class Camera(
        val lat: Double,
        val lon: Double,
        val zoom: Double,
    ) : Parcelable

    @Parcelize
    @Serializable
    data class Filter(
        val selected: Set<AircraftHex> = emptySet(),
        val filtered: Set<AircraftHex> = emptySet(),
        val noIsolation: Boolean? = null,
    ) : Parcelable

    @Parcelize
    @Serializable
    data class Rendering(
        val scale: Float? = null,
        val iconScale: Float? = null,
        val labelScale: Float? = null,
        val sidebarWidth: Int? = null,
    ) : Parcelable

    @Parcelize
    @Serializable
    data class Toggles(
        val mobile: Boolean? = true,
    ) : Parcelable

    fun createUrl(baseUrl: String = AirplanesLive.URL_GLOBE): String {
        val urlExtra = StringBuilder()

        camera?.apply {
            urlExtra.append("&lat=$lat")
            urlExtra.append("&lon=$lon")
            urlExtra.append("&zoom=$zoom")
        }

        feeds
            .takeIf { it.isNotEmpty() }
            ?.joinToString(",")
            // TODO: Revert to "&feed=$it" once server-side is fixed
            ?.let { urlExtra.append("&uuid=$it") }

        filter.apply {
            selected
                .takeIf { it.isNotEmpty() }
                ?.joinToString(",")
                ?.let {
                    urlExtra.append("&icao=$it")
                    if (noIsolation == true) urlExtra.append("&noIsolation")
                }
            filtered
                .takeIf { it.isNotEmpty() }
                ?.joinToString(",")
                ?.let { urlExtra.append("&icaoFilter=$it") }
        }

        rendering.apply {
            scale?.let { urlExtra.append("&scale=$it") }
            iconScale?.let { urlExtra.append("&iconScale=$it") }
            labelScale?.let { urlExtra.append("&labelScale=$it") }
            sidebarWidth?.let { urlExtra.append("&sidebarWidth=$it") }
        }

        toggles.apply {

        }

        if (urlExtra.isNotEmpty()) urlExtra.replace(0, 1, "?")

        return if (urlExtra.isEmpty()) baseUrl else "$baseUrl$urlExtra"
    }

    companion object {
        fun focus(aircraft: Aircraft): MapOptions = focus(listOf(aircraft.hex))

        fun focusAircraft(aircraft: Collection<Aircraft>): MapOptions = focus(aircraft.map { it.hex })

        fun focus(hex: AircraftHex): MapOptions = focus(listOf(hex))

        fun focus(hexes: Collection<AircraftHex>): MapOptions = MapOptions(
            filter = when {
                hexes.size == 1 -> Filter(
                    selected = setOf(hexes.first())
                )

                else -> Filter(
                    filtered = hexes.toSet()
                )
            }
        )
    }
}
