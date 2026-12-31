package eu.darken.apl.watch.core.filter

import eu.darken.apl.server.api.WatchDefinition
import eu.darken.apl.watch.core.filter.WatchFilterError.Reason
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

object LegacyWatchFilter {

    private val json = Json

    private val LEGACY_KEYS = setOf(
        "type", "value", "latitude", "longitude", "radiusKm", "minAltitudeFt", "maxAltitudeFt",
    )

    sealed interface DefinitionResult {
        /** A legacy watch keeps [definition] as its identity; [filter] is what it matches. */
        data class Legacy(val definition: WatchDefinition, val filter: WatchFilter) : DefinitionResult
        data class Filter(val filter: WatchFilter) : DefinitionResult
        data class Invalid(val error: WatchFilterError) : DefinitionResult

        /** A legacy shape this build can't map, e.g. an unknown type or a location without a radius. */
        data object UnmappableLegacy : DefinitionResult
    }

    /** A whole definition: `{"type":"hex","value":"3C6444"}` or `{"filter":{...}}`. */
    fun decodeDefinition(element: JsonElement): DefinitionResult {
        if (element !is JsonObject) return DefinitionResult.Invalid(WatchFilterError(Reason.NOT_OBJECT))

        val filter = element["filter"]?.takeUnless { it is JsonNull }
        if (filter != null) {
            if (LEGACY_KEYS.any { element[it] != null && element[it] !is JsonNull }) {
                return DefinitionResult.Invalid(WatchFilterError(Reason.MIXED_SHAPE))
            }
            return when (val result = WatchFilterCodec.decodeStrict(filter)) {
                is WatchFilterCodec.StrictResult.Valid -> DefinitionResult.Filter(result.filter)
                is WatchFilterCodec.StrictResult.Invalid -> DefinitionResult.Invalid(result.error)
            }
        }

        val definition = try {
            val legacy = JsonObject(element.filterKeys { it in LEGACY_KEYS })
            json.decodeFromJsonElement(WatchDefinition.serializer(), legacy)
        } catch (e: IllegalArgumentException) {
            return DefinitionResult.UnmappableLegacy
        }
        val mapped = of(definition) ?: return DefinitionResult.UnmappableLegacy
        return DefinitionResult.Legacy(definition, mapped)
    }

    /** `{"type":" Hex ","value":" 3c6444 "}` is `{"hex":["3C6444"]}`; values are not validated. */
    fun of(definition: WatchDefinition): WatchFilter? {
        val value = definition.value?.trim()?.uppercase()
        return when (definition.type.trim().lowercase()) {
            "hex" -> WatchFilter(hex = listOf(value ?: return null))
            "callsign" -> WatchFilter(callsign = listOf(value ?: return null))
            "squawk" -> WatchFilter(squawk = listOf(value ?: return null))
            "location" -> {
                val min = definition.minAltitudeFt
                val max = definition.maxAltitudeFt
                WatchFilter(
                    area = WatchFilter.Area(
                        latitude = definition.latitude ?: return null,
                        longitude = definition.longitude ?: return null,
                        radiusKm = definition.radiusKm ?: return null,
                    ),
                    altitudeFt = if (min != null || max != null) WatchFilter.AltitudeBand(min, max) else null,
                )
            }

            else -> null
        }
    }

    /** The legacy definition expressing exactly [filter], or null when only the filter shape can. */
    fun definitionOf(filter: WatchFilter): WatchDefinition? {
        val refined = filter.aircraftType.isNotEmpty() || filter.category.isNotEmpty() ||
            filter.airline.isNotEmpty() || filter.military != null
        if (refined) return null

        val lists = listOf("hex" to filter.hex, "callsign" to filter.callsign, "squawk" to filter.squawk)
            .filter { (_, values) -> values.isNotEmpty() }
        val area = filter.area

        return when {
            area == null && filter.altitudeFt == null && lists.size == 1 && lists.single().second.size == 1 -> {
                val (type, values) = lists.single()
                WatchDefinition(type = type, value = values.single())
            }

            area != null && lists.isEmpty() -> WatchDefinition(
                type = "location",
                latitude = area.latitude,
                longitude = area.longitude,
                radiusKm = area.radiusKm,
                minAltitudeFt = filter.altitudeFt?.min,
                maxAltitudeFt = filter.altitudeFt?.max,
            )

            else -> null
        }
    }
}
