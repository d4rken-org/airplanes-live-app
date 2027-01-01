package eu.darken.apl.watch.core.alerts

import android.content.res.Resources
import eu.darken.apl.R
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.common.units.text
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.Registration
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import kotlin.math.abs

/**
 * The texts of one watch alert, e.g. for a squawk watch:
 * ```
 * title          Squawk 7700: DLH4AB
 * subText        Squawk 7700
 * text           A320 · D-AIBL · 35,000 ft · 451 kt
 * bigText        A320 · D-AIBL · Lufthansa
 *                35,000 ft, descending 1,200 ft/min
 *                451 kt · track 271° · Squawk 7700
 * pictureSummary Photo: Jane Doe · Squawk 7700
 *                A320 · D-AIBL · 35,000 ft · 451 kt
 * ```
 */
data class WatchAlertContent(
    val title: String,
    val subText: String,
    val text: String?,
    /** For an alert without a photo. */
    val bigText: String?,
    /** For an alert with a photo, null when built without a photo credit. */
    val pictureSummary: String?,
) {
    companion object {
        private const val SEPARATOR = " · "

        fun build(
            resources: Resources,
            units: UnitFormatter,
            watch: Watch,
            aircraftIds: List<String>,
            totalMatching: Int,
            firstCallsign: String?,
            aircraft: WatchAlertAircraft?,
            photoCredit: String? = null,
            /** See [subText]. */
            watchCardRegistration: Registration? = null,
        ): WatchAlertContent {
            val count = maxOf(totalMatching, aircraftIds.size)
            val hex = watch.alertHex(aircraftIds)
            val registration = watch.alertRegistration(aircraft)
            val callsign = firstCallsign?.trim()?.ifEmpty { null }
            // Only when the server named an aircraft, otherwise the title counts them
            val firstName = if (aircraftIds.isNotEmpty()) callsign ?: registration ?: hex else null

            val titleName: String?
            val title = when (watch) {
                is LocationWatch -> {
                    titleName = firstName
                    when {
                        firstName == null -> resources.getQuantityString(
                            R.plurals.watch_notification_alert_location_msg, count, count, watch.label
                        )

                        count <= 1 -> resources.getString(
                            R.string.watch_notification_alert_location_single_msg, firstName, watch.label
                        )

                        else -> resources.getQuantityString(
                            R.plurals.watch_notification_alert_location_more_msg,
                            count - 1, firstName, count - 1, watch.label
                        )
                    }
                }

                is AircraftWatch -> {
                    titleName = registration ?: hex ?: watch.hex
                    resources.getString(R.string.watch_notification_alert_aircraft_spotted_msg, titleName)
                }

                is FlightWatch -> {
                    titleName = watch.callsign.trim().uppercase()
                    resources.getString(R.string.watch_notification_alert_flight_msg, titleName)
                }

                is SquawkWatch -> {
                    titleName = firstName
                    when {
                        firstName == null -> resources.getQuantityString(
                            R.plurals.watch_notification_alert_squawk_count_msg, count, watch.code, count
                        )

                        count <= 1 -> resources.getString(
                            R.string.watch_notification_alert_squawk_single_msg, watch.code, firstName
                        )

                        else -> resources.getQuantityString(
                            R.plurals.watch_notification_alert_squawk_more_msg,
                            count - 1, watch.code, firstName, count - 1
                        )
                    }
                }

                is FilterWatch -> {
                    titleName = firstName
                    resources.getString(
                        R.string.watch_notification_alert_aircraft_spotted_msg,
                        firstName ?: watch.note.trim().ifEmpty { "?" },
                    )
                }
            }

            val secondary = when (watch) {
                is AircraftWatch -> callsign
                else -> registration
            }?.takeUnless { it.equals(titleName, ignoreCase = true) }

            return withDetails(
                resources = resources,
                units = units,
                title = title,
                subText = subText(resources, watch, watchCardRegistration),
                aircraft = aircraft,
                registration = registration,
                secondary = secondary,
                photoCredit = photoCredit,
            )
        }

        /**
         * One aircraft of a watch's aircraft events, named by its callsign, registration or hex, e.g.
         * `DLH4AB no longer matches`, with the sub text and details of the watch's other alerts.
         */
        fun buildAircraftEvent(
            resources: Resources,
            units: UnitFormatter,
            watch: Watch,
            event: WatchAlertSettings.AircraftEvent,
            aircraftId: String,
            callsign: String?,
            aircraft: WatchAlertAircraft?,
            /** The aircraft's, also when the [aircraft] snapshot has none. */
            registration: Registration? = aircraft?.registration,
            photoCredit: String? = null,
            watchCardRegistration: Registration? = null,
        ): WatchAlertContent {
            val shownRegistration = registration?.trim()?.ifEmpty { null }
            val name = callsign?.trim()?.ifEmpty { null } ?: shownRegistration ?: aircraftId.trim().uppercase()
            val title = resources.getString(
                when (event) {
                    WatchAlertSettings.AircraftEvent.MATCHED -> R.string.watch_notification_alert_aircraft_spotted_msg
                    WatchAlertSettings.AircraftEvent.LEFT -> R.string.watch_notification_alert_aircraft_left_msg
                    WatchAlertSettings.AircraftEvent.LOST -> R.string.watch_notification_alert_aircraft_lost_msg
                },
                name,
            )
            return withDetails(
                resources = resources,
                units = units,
                title = title,
                subText = subText(resources, watch, watchCardRegistration),
                aircraft = aircraft,
                registration = shownRegistration,
                secondary = shownRegistration?.takeUnless { it.equals(name, ignoreCase = true) },
                photoCredit = photoCredit,
            )
        }

        /** The watch's note, else what the watch list card shows as the watch's title. */
        fun subText(
            resources: Resources,
            watch: Watch,
            /** The registration an aircraft watch's card shows, counterpart: WatchListViewModel. */
            watchCardRegistration: Registration? = null,
        ): String {
            val note = watch.note.takeIf { it.isNotBlank() }
            return when (watch) {
                is LocationWatch -> watch.label
                is AircraftWatch -> note
                    ?: watchCardRegistration?.trim()?.ifEmpty { null }
                    ?: "#${watch.hex.trim().uppercase()}"
                is FlightWatch -> note ?: watch.callsign.trim().uppercase()
                is SquawkWatch -> note
                    ?: resources.getString(R.string.watch_list_item_squawk_title, watch.code.uppercase())
                is FilterWatch -> note ?: "?"
            }
        }

        private fun withDetails(
            resources: Resources,
            units: UnitFormatter,
            title: String,
            subText: String,
            aircraft: WatchAlertAircraft?,
            registration: Registration?,
            secondary: String?,
            photoCredit: String?,
        ): WatchAlertContent {
            val onGround = aircraft?.onGround == true
            val altitude = when {
                onGround -> resources.getString(R.string.units_altitude_ground_label)
                else -> aircraft?.altitudeFt?.let { units.altitude(it).text(resources) }
            }
            val speed = aircraft?.groundSpeedKt?.let { units.speed(it).text(resources) }
            val verticalRate = aircraft?.verticalRateFpm
                ?.takeIf { !onGround && it != 0 }
                ?.let { rate ->
                    val rateText = units.verticalRate(abs(rate), signed = false).text(resources)
                    resources.getString(
                        if (rate > 0) R.string.watch_notification_alert_climbing_msg
                        else R.string.watch_notification_alert_descending_msg,
                        rateText,
                    )
                }
            val track = aircraft?.trackDeg?.let {
                resources.getString(R.string.watch_notification_alert_track_msg, units.degrees(it).text(resources))
            }
            val squawk = aircraft?.squawk?.ifBlank { null }?.let {
                resources.getString(R.string.watch_notification_alert_squawk_detail_msg, it)
            }

            val text = joinParts(aircraft?.aircraftType, secondary, altitude, speed)

            val bigText = listOfNotNull(
                joinParts(aircraft?.aircraftType, registration, aircraft?.operator),
                listOfNotNull(altitude, verticalRate).joinToString(", ").ifEmpty { null },
                joinParts(speed, track, squawk),
            ).joinToString("\n").ifEmpty { null }

            val pictureSummary = photoCredit?.let { credit ->
                val creditLine = joinParts(
                    resources.getString(R.string.watch_notification_alert_photo_credit_msg, credit),
                    squawk,
                )
                listOfNotNull(creditLine, text).joinToString("\n")
            }

            return WatchAlertContent(
                title = title,
                subText = subText,
                text = text,
                bigText = bigText,
                pictureSummary = pictureSummary,
            )
        }

        private fun joinParts(vararg parts: String?): String? = parts
            .mapNotNull { it?.trim()?.ifEmpty { null } }
            .joinToString(SEPARATOR)
            .ifEmpty { null }
    }
}

/** The first matched aircraft, an aircraft watch falls back to its own hex. */
internal fun Watch.alertHex(aircraftIds: List<String>): AircraftHex? {
    val id = aircraftIds.firstOrNull() ?: (this as? AircraftWatch)?.hex
    return id?.trim()?.uppercase()?.ifEmpty { null }
}

/** The matched aircraft's registration wins over the one an aircraft watch last saw. */
internal fun Watch.alertRegistration(aircraft: WatchAlertAircraft?): Registration? =
    aircraft?.registration?.trim()?.ifEmpty { null }
        ?: (this as? AircraftWatch)?.lastRegistration?.trim()?.ifEmpty { null }
