package eu.darken.apl.watch.core.filter

/**
 * A watch as a set of conditions: AND across fields, OR within a list.
 * `{"squawk":["7600","7700"],"area":{...}}` is either squawk inside the circle.
 */
data class WatchFilter(
    val hex: List<String> = emptyList(),
    val callsign: List<String> = emptyList(),
    val squawk: List<String> = emptyList(),
    val aircraftType: List<String> = emptyList(),
    val category: List<String> = emptyList(),
    val airline: List<String> = emptyList(),
    val military: Boolean? = null,
    val area: Area? = null,
    val altitudeFt: AltitudeBand? = null,
) {
    init {
        listOf(hex, callsign, squawk, aircraftType, category, airline).forEach {
            require(it == canonicalValues(it)) { "Not canonical: $it" }
        }
        require(military != false) { "military is only true or absent" }
    }

    data class Area(
        val latitude: Double,
        val longitude: Double,
        val radiusKm: Double,
    )

    data class AltitudeBand(
        val min: Int? = null,
        val max: Int? = null,
    ) {
        init {
            require(min != null || max != null) { "An altitude band needs at least one side" }
        }
    }

    companion object {
        /** `[" dlh", "DLH", "clh "]` is `["CLH", "DLH"]`. */
        fun canonicalValues(values: Iterable<String>): List<String> =
            values.map { it.trim().uppercase() }.distinct().sorted()
    }
}
