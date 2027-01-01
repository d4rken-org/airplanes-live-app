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

/** `{"hex":["3C6444"]}` watches that aircraft; `{"hex":["3C6444"],"squawk":["7700"]}` only at times, so null. */
val WatchFilter.singletonHex: String?
    get() = hex.singleOrNull()?.takeIf { this == WatchFilter(hex = hex) }

/** The watch as the server's watch endpoints take it, null for a filter only the filter shape can express. */
fun Watch.toDefinition(): WatchDefinition? = decodedFilter?.let { LegacyWatchFilter.definitionOf(it) }

/** Whether the watch takes one of the tier's active slots; the server pauses the others for the tier instead. */
fun AccessState.takesActiveSlot(watch: Watch): Boolean = watch.decodedFilter?.let { allowsFilter(it) } ?: false

/**
 * Whether the watch uses up one of the server's active slots; a refused watch takes none, and neither does one
 * the server found too broad in the revision it holds.
 */
fun AccessState.countsAgainstActiveCap(
    watch: Watch,
    server: WatchServerStateEntity?,
): Boolean {
    if (!takesActiveSlot(watch)) return false
    if (server == null) return true
    if (server.uploadState in WatchServerStateEntity.UPLOAD_REFUSED) return false
    val tooBroad = server.breadthState == WatchServerStateEntity.BREADTH_TOO_BROAD &&
        server.ackedDefinitionRevision == watch.definitionRevision
    return !tooBroad
}
