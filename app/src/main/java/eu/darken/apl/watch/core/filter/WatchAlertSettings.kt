package eu.darken.apl.watch.core.filter

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray

/** Per-aircraft events a watch subscribes to; none by default. */
data class WatchAlertSettings(
    val aircraftEvents: Set<AircraftEvent> = emptySet(),
) {
    enum class AircraftEvent(val wire: String) {
        MATCHED("matched"),
        LEFT("left"),
        LOST("lost"),
    }

    /** `{"aircraftEvents":["left","matched"]}`, `{"aircraftEvents":[]}` for none. */
    fun encode(): String = json.encodeToString(
        JsonElement.serializer(),
        buildJsonObject {
            putJsonArray(KEY) { aircraftEvents.map { it.wire }.sorted().forEach { add(it) } }
        },
    )

    companion object {
        private val json = Json
        private const val KEY = "aircraftEvents"

        /** Null for anything but the exact wire spelling: `["Matched"]`, `[" matched"]`, unknown keys. */
        fun decode(text: String): WatchAlertSettings? {
            val element = try {
                json.parseToJsonElement(text)
            } catch (e: SerializationException) {
                return null
            }
            if (element !is JsonObject || element.keys.any { it != KEY }) return null

            val events = when (val raw = element[KEY]) {
                null, JsonNull -> emptySet()
                is JsonArray -> raw.map { value ->
                    if (value !is JsonPrimitive || !value.isString) return null
                    AircraftEvent.entries.firstOrNull { it.wire == value.content } ?: return null
                }.toSet()

                else -> return null
            }
            return WatchAlertSettings(events)
        }
    }
}
