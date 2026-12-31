package eu.darken.apl.watch.core.filter

/** [field] is a dotted path inside the filter object (`area.radiusKm`), null for whole-filter reasons. */
data class WatchFilterError(
    val reason: Reason,
    val field: String? = null,
) {
    enum class Reason(val wire: String) {
        NOT_OBJECT("not_object"),
        UNKNOWN_KEY("unknown_key"),
        INVALID_TOKEN("invalid_token"),
        MISSING_MEMBER("missing_member"),
        INVALID_VALUE("invalid_value"),
        EMPTY("empty"),
        TOO_MANY_VALUES("too_many_values"),
        NO_INDEXABLE_FIELD("no_indexable_field"),
        MIXED_SHAPE("mixed_shape"),
    }
}
