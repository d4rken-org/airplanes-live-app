package eu.darken.apl.watch.core.filter

import eu.darken.apl.watch.core.filter.WatchFilterError.Reason
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.math.BigDecimal

object WatchFilterCodec {

    const val FORMAT_VERSION = 1

    // Strict on purpose: an instance that ignores unknown keys would silently drop filter fields.
    private val json = Json

    sealed interface StrictResult {
        data class Valid(val filter: WatchFilter) : StrictResult
        data class Invalid(val error: WatchFilterError) : StrictResult
    }

    sealed interface StoredResult {
        data class Decoded(val filter: WatchFilter) : StoredResult

        /** Keep [raw] verbatim; re-encoding would lose what this build can't represent. */
        data class Opaque(val raw: String, val cause: Cause) : StoredResult

        enum class Cause { UNSUPPORTED_FORMAT, MALFORMED_JSON, NOT_REPRESENTABLE }
    }

    private const val HEX = "hex"
    private const val CALLSIGN = "callsign"
    private const val SQUAWK = "squawk"
    private const val AIRCRAFT_TYPE = "aircraftType"
    private const val CATEGORY = "category"
    private const val AIRLINE = "airline"
    private const val MILITARY = "military"
    private const val AREA = "area"
    private const val ALTITUDE = "altitudeFt"

    private val FIELDS = setOf(HEX, CALLSIGN, SQUAWK, AIRCRAFT_TYPE, CATEGORY, AIRLINE, MILITARY, AREA, ALTITUDE)
    private val AREA_MEMBERS = listOf("latitude", "longitude", "radiusKm")
    private val ALTITUDE_MEMBERS = listOf("min", "max")

    private val PATTERNS = mapOf(
        HEX to Regex("~?[0-9A-F]{6}"),
        CALLSIGN to Regex("[A-Z0-9]{1,8}"),
        SQUAWK to Regex("[0-7]{4}"),
        AIRCRAFT_TYPE to Regex("[A-Z0-9]{2,4}"),
        CATEGORY to Regex("[A-D][0-7]"),
        AIRLINE to Regex("[A-Z]{3}"),
    )

    private const val MAX_VALUES_PER_FIELD = 50
    private const val MAX_RADIUS_KM = 250.0
    private val ALTITUDE_RANGE = 0..60000

    private val JSON_NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    private val JSON_INTEGER = Regex("-?(0|[1-9][0-9]*)")

    fun decodeStrict(text: String): StrictResult {
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            return StrictResult.Invalid(WatchFilterError(Reason.INVALID_TOKEN))
        }
        return decodeStrict(element)
    }

    fun decodeStrict(element: JsonElement): StrictResult = try {
        StrictResult.Valid(strict(element))
    } catch (e: Rejected) {
        StrictResult.Invalid(e.error)
    }

    /** The canonical filter object, e.g. `{"squawk":["7600","7700"],"area":{"latitude":50.03,...}}`. */
    fun encodeCanonical(filter: WatchFilter): String = json.encodeToString(JsonElement.serializer(), toElement(filter))

    /** The object [encodeCanonical] writes. */
    fun canonicalObject(filter: WatchFilter): JsonObject = toElement(filter)

    /** The canonical definition, `{"filter":{...}}`. */
    fun encodeDefinition(filter: WatchFilter): String = json.encodeToString(
        JsonElement.serializer(),
        buildJsonObject { put("filter", toElement(filter)) },
    )

    /**
     * For filters this app stored or the server sent: checks JSON shapes only, not values, so a filter the
     * server accepted under newer rules still decodes.
     */
    fun decodeStored(text: String, formatVersion: Int): StoredResult {
        if (formatVersion !in 1..FORMAT_VERSION) {
            return StoredResult.Opaque(text, StoredResult.Cause.UNSUPPORTED_FORMAT)
        }
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            return StoredResult.Opaque(text, StoredResult.Cause.MALFORMED_JSON)
        }
        val filter = structural(element)
        if (filter == null || !sameJson(normalizedLists(element as JsonObject), toElement(filter))) {
            return StoredResult.Opaque(text, StoredResult.Cause.NOT_REPRESENTABLE)
        }
        return StoredResult.Decoded(filter)
    }

    private class Rejected(val error: WatchFilterError) : Exception()

    private fun reject(reason: Reason, field: String? = null): Nothing = throw Rejected(WatchFilterError(reason, field))

    private fun strict(element: JsonElement): WatchFilter {
        if (element !is JsonObject) reject(Reason.NOT_OBJECT)

        element.keys.filter { it !in FIELDS }.minOrNull()?.let { reject(Reason.UNKNOWN_KEY, it) }
        (element[AREA] as? JsonObject)?.keys?.filter { it !in AREA_MEMBERS }?.minOrNull()
            ?.let { reject(Reason.UNKNOWN_KEY, "$AREA.$it") }
        (element[ALTITUDE] as? JsonObject)?.keys?.filter { it !in ALTITUDE_MEMBERS }?.minOrNull()
            ?.let { reject(Reason.UNKNOWN_KEY, "$ALTITUDE.$it") }

        val filter = WatchFilter(
            hex = strictList(element, HEX),
            callsign = strictList(element, CALLSIGN),
            squawk = strictList(element, SQUAWK),
            aircraftType = strictList(element, AIRCRAFT_TYPE),
            category = strictList(element, CATEGORY),
            airline = strictList(element, AIRLINE),
            military = strictMilitary(element[MILITARY]),
            area = strictArea(element[AREA]),
            altitudeFt = strictAltitude(element[ALTITUDE]),
        )

        val indexable = with(filter) {
            hex.isNotEmpty() || callsign.isNotEmpty() || squawk.isNotEmpty() || aircraftType.isNotEmpty() ||
                airline.isNotEmpty() || military == true || area != null
        }
        if (!indexable) reject(Reason.NO_INDEXABLE_FIELD)
        return filter
    }

    private fun strictList(obj: JsonObject, field: String): List<String> {
        val raw = obj[field]
        if (raw == null || raw is JsonNull) return emptyList()
        if (raw !is JsonArray || raw.any { it !is JsonPrimitive || !it.isString }) reject(Reason.INVALID_TOKEN, field)

        val values = WatchFilter.canonicalValues(raw.map { (it as JsonPrimitive).content })
        val pattern = PATTERNS.getValue(field)
        if (values.any { !pattern.matches(it) }) reject(Reason.INVALID_VALUE, field)
        if (values.isEmpty()) reject(Reason.EMPTY, field)
        if (values.size > MAX_VALUES_PER_FIELD) reject(Reason.TOO_MANY_VALUES, field)
        return values
    }

    private fun strictMilitary(raw: JsonElement?): Boolean? {
        if (raw == null || raw is JsonNull) return null
        return when (raw.booleanToken()) {
            true -> true
            false -> reject(Reason.INVALID_VALUE, MILITARY)
            null -> reject(Reason.INVALID_TOKEN, MILITARY)
        }
    }

    private fun strictArea(raw: JsonElement?): WatchFilter.Area? {
        if (raw == null || raw is JsonNull) return null
        if (raw !is JsonObject) reject(Reason.INVALID_TOKEN, AREA)

        val members = AREA_MEMBERS.map { raw[it].takeUnless { value -> value is JsonNull } }
        AREA_MEMBERS.zip(members).forEach { (name, value) ->
            if (value != null && value.numberToken() == null) reject(Reason.INVALID_TOKEN, "$AREA.$name")
        }
        AREA_MEMBERS.zip(members).forEach { (name, value) ->
            if (value == null) reject(Reason.MISSING_MEMBER, "$AREA.$name")
        }
        val (latitude, longitude, radiusKm) = members.map { it!!.numberToken()!! }
        if (latitude !in -90.0..90.0) reject(Reason.INVALID_VALUE, "$AREA.latitude")
        if (longitude !in -180.0..180.0) reject(Reason.INVALID_VALUE, "$AREA.longitude")
        if (!(radiusKm > 0.0 && radiusKm <= MAX_RADIUS_KM)) reject(Reason.INVALID_VALUE, "$AREA.radiusKm")
        return WatchFilter.Area(latitude, longitude, radiusKm)
    }

    private fun strictAltitude(raw: JsonElement?): WatchFilter.AltitudeBand? {
        if (raw == null || raw is JsonNull) return null
        if (raw !is JsonObject) reject(Reason.INVALID_TOKEN, ALTITUDE)

        val members = ALTITUDE_MEMBERS.map { raw[it].takeUnless { value -> value is JsonNull } }
        ALTITUDE_MEMBERS.zip(members).forEach { (name, value) ->
            if (value != null && !value.isIntegerToken()) reject(Reason.INVALID_TOKEN, "$ALTITUDE.$name")
        }
        val (min, max) = ALTITUDE_MEMBERS.zip(members).map { (name, value) ->
            value?.let {
                val feet = (it as JsonPrimitive).content.toIntOrNull()
                if (feet == null || feet !in ALTITUDE_RANGE) reject(Reason.INVALID_VALUE, "$ALTITUDE.$name")
                feet
            }
        }
        if (min != null && max != null && min > max) reject(Reason.INVALID_VALUE, ALTITUDE)
        if (min == null && max == null) reject(Reason.EMPTY, ALTITUDE)
        return WatchFilter.AltitudeBand(min, max)
    }

    private fun structural(element: JsonElement): WatchFilter? {
        if (element !is JsonObject || element.keys.any { it !in FIELDS }) return null

        fun list(field: String): List<String>? {
            val raw = element[field]
            if (raw == null || raw is JsonNull) return emptyList()
            if (raw !is JsonArray) return null
            val values = raw.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }
            return WatchFilter.canonicalValues(values)
        }

        val military = when (val raw = element[MILITARY]) {
            null, JsonNull -> null
            else -> if (raw.booleanToken() == true) true else return null
        }

        val area = when (val raw = element[AREA]) {
            null, JsonNull -> null
            is JsonObject -> {
                if (raw.keys.any { it !in AREA_MEMBERS }) return null
                val (latitude, longitude, radiusKm) = AREA_MEMBERS.map {
                    raw[it]?.numberToken()?.takeIf { value -> value.isFinite() } ?: return null
                }
                WatchFilter.Area(latitude, longitude, radiusKm)
            }

            else -> return null
        }

        val altitude = when (val raw = element[ALTITUDE]) {
            null, JsonNull -> null
            is JsonObject -> {
                if (raw.keys.any { it !in ALTITUDE_MEMBERS }) return null
                val (min, max) = ALTITUDE_MEMBERS.map {
                    when (val value = raw[it]) {
                        null, JsonNull -> null
                        else -> value.takeIf { v -> v.isIntegerToken() }
                            ?.let { v -> (v as JsonPrimitive).content.toIntOrNull() }
                            ?: return null
                    }
                }
                if (min == null && max == null) return null
                WatchFilter.AltitudeBand(min, max)
            }

            else -> return null
        }

        return WatchFilter(
            hex = list(HEX) ?: return null,
            callsign = list(CALLSIGN) ?: return null,
            squawk = list(SQUAWK) ?: return null,
            aircraftType = list(AIRCRAFT_TYPE) ?: return null,
            category = list(CATEGORY) ?: return null,
            airline = list(AIRLINE) ?: return null,
            military = military,
            area = area,
            altitudeFt = altitude,
        )
    }

    private fun normalizedLists(obj: JsonObject): JsonObject = JsonObject(
        obj.mapValues { (_, value) ->
            val strings = (value as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            if (strings == null || strings.any { it == null }) {
                value
            } else {
                JsonArray(WatchFilter.canonicalValues(strings.filterNotNull()).map { JsonPrimitive(it) })
            }
        }
    )

    /** Null members count as absent and numbers compare by value: `{"radiusKm":25,"x":null}` is `{"radiusKm":25.0}`. */
    private fun sameJson(a: JsonElement, b: JsonElement): Boolean = when {
        a is JsonObject && b is JsonObject -> {
            val aPresent = a.filterValues { it != JsonNull }
            val bPresent = b.filterValues { it != JsonNull }
            aPresent.keys == bPresent.keys && aPresent.all { (key, value) -> sameJson(value, bPresent.getValue(key)) }
        }

        a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { sameJson(a[it], b[it]) }
        a is JsonPrimitive && b is JsonPrimitive && a !is JsonNull && b !is JsonNull -> when {
            a.isString || b.isString -> a.isString == b.isString && a.content == b.content
            a.content == b.content -> true
            else -> sameNumber(a.content, b.content)
        }

        else -> false
    }

    // Exact decimal values: as Doubles, 50.030000000000001 and 50.03 (or 1e-400 and 0.0) would compare equal.
    private fun sameNumber(a: String, b: String): Boolean {
        if (!JSON_NUMBER.matches(a) || !JSON_NUMBER.matches(b)) return false
        return try {
            BigDecimal(a).compareTo(BigDecimal(b)) == 0
        } catch (e: NumberFormatException) {
            false
        }
    }

    private fun JsonElement.booleanToken(): Boolean? {
        if (this !is JsonPrimitive || this is JsonNull || isString) return null
        return content.toBooleanStrictOrNull()
    }

    private fun JsonElement.numberToken(): Double? {
        if (this !is JsonPrimitive || this is JsonNull || isString || !JSON_NUMBER.matches(content)) return null
        return content.toDouble()
    }

    private fun JsonElement.isIntegerToken(): Boolean =
        this is JsonPrimitive && this !is JsonNull && !isString && JSON_INTEGER.matches(content)

    private fun toElement(filter: WatchFilter): JsonObject = buildJsonObject {
        fun list(field: String, values: List<String>) {
            if (values.isNotEmpty()) put(field, buildJsonArray { values.forEach { add(it) } })
        }
        list(HEX, filter.hex)
        list(CALLSIGN, filter.callsign)
        list(SQUAWK, filter.squawk)
        list(AIRCRAFT_TYPE, filter.aircraftType)
        list(CATEGORY, filter.category)
        list(AIRLINE, filter.airline)
        if (filter.military == true) put(MILITARY, true)
        filter.area?.let {
            put(AREA, buildJsonObject {
                put("latitude", it.latitude)
                put("longitude", it.longitude)
                put("radiusKm", it.radiusKm)
            })
        }
        filter.altitudeFt?.let {
            put(ALTITUDE, buildJsonObject {
                it.min?.let { min -> put("min", min) }
                it.max?.let { max -> put("max", max) }
            })
        }
    }
}
