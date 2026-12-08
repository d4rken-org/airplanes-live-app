package eu.darken.apl.watch.core.alerts

import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.server.api.WatchEventAircraft
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/** What an alert can show about the matched aircraft; stored with pending alerts, so the serial names are fixed. */
@Serializable
data class WatchAlertAircraft(
    @SerialName("registration") val registration: String? = null,
    @SerialName("aircraftType") val aircraftType: String? = null,
    @SerialName("operator") val operator: String? = null,
    @SerialName("squawk") val squawk: String? = null,
    @SerialName("emergency") val emergency: String? = null,
    @SerialName("altitudeFt") val altitudeFt: Int? = null,
    @SerialName("onGround") val onGround: Boolean? = null,
    @SerialName("groundSpeedKt") val groundSpeedKt: Double? = null,
    @SerialName("verticalRateFpm") val verticalRateFpm: Int? = null,
    @SerialName("trackDeg") val trackDeg: Double? = null,
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val TAG = logTag("Watch", "Alerts", "Aircraft")
        private val json = Json { ignoreUnknownKeys = true }

        /** Null for anything that doesn't decode, a pending alert is still shown without its details. */
        fun decodeOrNull(raw: String): WatchAlertAircraft? = try {
            json.decodeFromString(serializer(), raw)
        } catch (e: Exception) {
            log(TAG, WARN) { "Undecodable aircraft snapshot: ${e.asLog()}" }
            null
        }
    }
}

fun WatchEventAircraft.toAlertAircraft() = WatchAlertAircraft(
    registration = registration?.ifBlank { null },
    aircraftType = aircraftType?.ifBlank { null },
    operator = operator?.ifBlank { null },
    squawk = squawk?.ifBlank { null },
    emergency = emergency?.ifBlank { null },
    altitudeFt = altitudeFeet?.roundToInt(),
    onGround = onGround,
    groundSpeedKt = groundSpeedKnots,
    verticalRateFpm = verticalRateFeetPerMinute?.roundToInt(),
    trackDeg = trackDegrees,
)

/** Identity only: a cached entry can be days older than the match, its flight state would be wrong. */
fun Aircraft.toAlertAircraft() = WatchAlertAircraft(
    registration = registration?.ifBlank { null },
    aircraftType = airframe?.ifBlank { null },
    operator = operator?.ifBlank { null },
)
