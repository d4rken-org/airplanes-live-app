package eu.darken.apl.map.core

import eu.darken.apl.common.flagEmoji
import eu.darken.apl.main.core.aircraft.IcaoCountries
import eu.darken.apl.server.access.AccessState

/** Entry order is the order of the switches in the map's options. [wire] is the server's name for a Pro field. */
enum class MapLabelField(val isPro: Boolean = false, val wire: String? = null) {
    CALLSIGN,
    TYPE,
    ALTITUDE,
    SPEED,
    FLAG(isPro = true, wire = AccessState.LABEL_FIELD_FLAG),
    REGISTRATION(isPro = true, wire = AccessState.LABEL_FIELD_REGISTRATION),
    AIRLINE(isPro = true, wire = AccessState.LABEL_FIELD_AIRLINE),
    ;

    companion object {
        /** ["flag", "airline", "newer"] gives {FLAG, AIRLINE}; null, a server without the list, stays null. */
        fun fromWire(allowed: Set<String>?): Set<MapLabelField>? = allowed?.let { wires ->
            entries.filter { it.wire != null && it.wire in wires }.toSet()
        }
    }
}

/** What an aircraft's map label shows. With no field on, only the selected aircraft gets a label. */
data class MapLabelFields(
    val callsign: Boolean = false,
    val type: Boolean = false,
    val altitude: Boolean = false,
    val speed: Boolean = false,
    val flag: Boolean = false,
    val registration: Boolean = false,
    val airline: Boolean = false,
) {

    fun isEnabled(field: MapLabelField): Boolean = when (field) {
        MapLabelField.CALLSIGN -> callsign
        MapLabelField.TYPE -> type
        MapLabelField.ALTITUDE -> altitude
        MapLabelField.SPEED -> speed
        MapLabelField.FLAG -> flag
        MapLabelField.REGISTRATION -> registration
        MapLabelField.AIRLINE -> airline
    }

    fun with(field: MapLabelField, enabled: Boolean): MapLabelFields = when (field) {
        MapLabelField.CALLSIGN -> copy(callsign = enabled)
        MapLabelField.TYPE -> copy(type = enabled)
        MapLabelField.ALTITUDE -> copy(altitude = enabled)
        MapLabelField.SPEED -> copy(speed = enabled)
        MapLabelField.FLAG -> copy(flag = enabled)
        MapLabelField.REGISTRATION -> copy(registration = enabled)
        MapLabelField.AIRLINE -> copy(airline = enabled)
    }

    /** Pro fields stay on only if [allowed] lists them, a missing list allows none. */
    fun restrictedTo(allowed: Set<MapLabelField>?): MapLabelFields = MapLabelField.entries
        .filter { it.isPro && allowed?.contains(it) != true }
        .fold(this) { fields, field -> fields.with(field, false) }

    /** The label text changes while an aircraft stays in view. */
    val hasMotion: Boolean
        get() = altitude || speed

    val hasAny: Boolean
        get() = MapLabelField.entries.any { isEnabled(it) }
}

/** [flag] is the ISO alpha-2 code of the aircraft's registration country, e.g. "de". */
data class MapLabel(val flag: String?, val text: String) {

    /** The flag goes before the first line: "🇩🇪 DLH4TK\nA320", or alone without text. */
    val display: String
        get() {
            val emoji = flagEmoji(flag) ?: return text
            return if (text.isEmpty()) emoji else "$emoji $text"
        }
}

class MapLabelText(
    private val fields: MapLabelFields,
    private val altitudeText: (feet: Int) -> String,
    private val groundText: String,
    private val speedText: (knots: Int) -> String,
) {

    fun label(plane: MapPlane, selected: Boolean): MapLabel {
        if (!fields.hasAny) return MapLabel(flag = null, text = if (selected) plane.callsign ?: plane.hex else "")
        val flag = if (fields.flag) IcaoCountries.countryCode(plane.hex) else null
        return MapLabel(flag = flag, text = lines(plane, selected))
    }

    private fun lines(plane: MapPlane, selected: Boolean): String = buildList {
        if (fields.callsign) add(plane.callsign ?: plane.hex)
        if (fields.airline) normalized(plane.airlineName)?.let { add(it.cut(AIRLINE_MAX_CODE_POINTS)) }
        typeLine(plane)?.let { add(it) }
        motionLine(plane, selected)?.let { add(it) }
    }.joinToString("\n")

    private fun typeLine(plane: MapPlane): String? {
        val type = if (fields.type) plane.aircraftType?.takeIf { it.isNotBlank() } else null
        val registration = if (fields.registration) normalized(plane.registration) else null
        return listOfNotNull(type, registration).joinToString(" ").ifEmpty { null }
    }

    private fun motionLine(plane: MapPlane, selected: Boolean): String? {
        // Slow aircraft on the ground crowd airports, they only get this line once selected
        val stationary = plane.onGround && (plane.groundSpeedKnots == null || plane.groundSpeedKnots <= GROUND_MOVING_KNOTS)
        if (stationary && !selected) return null

        val altitude = when {
            !fields.altitude -> null
            plane.onGround -> groundText
            else -> plane.altitudeFt?.let(altitudeText)
        }
        val speed = if (fields.speed) plane.groundSpeedKnots?.let(speedText) else null
        return listOfNotNull(altitude, speed).joinToString("  ").ifEmpty { null }
    }

    /** " Lufthansa\n CityLine " becomes "Lufthansa CityLine", blank becomes null. */
    private fun normalized(value: String?): String? = value
        ?.let { raw ->
            buildString {
                raw.forEach { c ->
                    when {
                        !c.isWhitespace() -> append(c)
                        isNotEmpty() && last() != ' ' -> append(' ')
                    }
                }
            }
        }
        ?.trimEnd()
        ?.ifEmpty { null }

    /** Counts code points, so a character outside the BMP is never split. */
    private fun String.cut(max: Int): String {
        if (codePointCount(0, length) <= max) return this
        return substring(0, offsetByCodePoints(0, max)) + "…"
    }

    companion object {
        private const val GROUND_MOVING_KNOTS = 18
        private const val AIRLINE_MAX_CODE_POINTS = 16
    }
}
