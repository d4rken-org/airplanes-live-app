package eu.darken.apl.watch.core.types

import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.SquawkCode
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.history.WatchCheck
import eu.darken.apl.watch.core.server.WatchServerStatus
import java.time.Instant

/** Built by [Watch.from] for a filter of exactly one squawk. */
data class SquawkWatch(
    private val row: WatchEntity,
    private val decoded: WatchFilter,
) : Watch {
    override val id: WatchId
        get() = row.id
    override val addedAt: Instant
        get() = row.createdAt
    override val note: String
        get() = row.note
    override val isNotificationEnabled: Boolean
        get() = row.notificationEnabled

    override val definitionRevision: Long
        get() = row.definitionRevision
    override val localGeneration: Long
        get() = row.localGeneration

    override val name: String?
        get() = row.name
    override val filter: WatchFilterCodec.StoredResult
        get() = WatchFilterCodec.StoredResult.Decoded(decoded)
    override val alertSettings: String?
        get() = row.alertSettings
    override val settingsGeneration: Long
        get() = row.settingsGeneration
    override val channelId: String?
        get() = row.channelId

    val code: SquawkCode
        get() = decoded.squawk.single()

    data class Status(
        override val watch: SquawkWatch,
        override val lastHit: WatchCheck?,
        override val tracked: Set<Aircraft> = emptySet(),
        override val server: WatchServerStatus? = null,
    ) : Watch.Status {
        val squawk: SquawkCode
            get() = watch.code
    }
}
