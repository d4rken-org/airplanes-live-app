package eu.darken.apl.watch.core

import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.WatchDefinition
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.filter.LegacyWatchFilter
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.types.Watch
import kotlinx.coroutines.flow.first

suspend fun WatchRepo.getStatus(id: WatchId): Watch.Status? = status.first().singleOrNull { it.id == id }

/** The stored filter when this build decodes it. */
val Watch.decodedFilter: WatchFilter?
    get() = (filter as? WatchFilterCodec.StoredResult.Decoded)?.filter

/** The watch as the server's watch endpoints take it, null for a filter only the filter shape can express. */
fun Watch.toDefinition(): WatchDefinition? = decodedFilter?.let { LegacyWatchFilter.definitionOf(it) }

/** Whether the watch takes one of the tier's active slots; the server pauses the others for the tier instead. */
fun AccessState.takesActiveSlot(definition: WatchDefinition): Boolean {
    if (!allowsWatchType(definition.type)) return false
    if (definition.type != "location") return true
    val maxRadius = maxLocationWatchRadiusKm ?: return true
    return (definition.radiusKm ?: 0.0) <= maxRadius
}

/** A filter without a legacy definition takes a slot as long as it decodes. */
fun AccessState.takesActiveSlot(watch: Watch): Boolean =
    watch.toDefinition()?.let { takesActiveSlot(it) } ?: (watch.decodedFilter != null)

/** Whether the watch uses up one of the server's active slots; a refused watch takes none. */
fun AccessState.countsAgainstActiveCap(
    watch: Watch,
    server: WatchServerStateEntity?,
): Boolean = takesActiveSlot(watch) && server?.uploadState !in WatchServerStateEntity.UPLOAD_REFUSED
