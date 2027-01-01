package eu.darken.apl.watch.core.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import eu.darken.apl.common.room.InstantConverter
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity
import eu.darken.apl.watch.core.db.server.WatchServerDao
import eu.darken.apl.watch.core.db.server.WatchServerEventEntity
import eu.darken.apl.watch.core.db.server.WatchServerRollupEntity
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.server.WatchServerSyncEntity
import eu.darken.apl.watch.core.db.server.WatchServerTombstoneEntity
import eu.darken.apl.watch.core.db.types.WatchDao
import eu.darken.apl.watch.core.db.types.WatchEntity

@Database(
    entities = [
        WatchEntity::class,
        WatchServerStateEntity::class,
        WatchServerTombstoneEntity::class,
        WatchServerSyncEntity::class,
        WatchServerEventEntity::class,
        WatchNotificationOutboxEntity::class,
        WatchServerRollupEntity::class,
    ],
    version = 13,
    exportSchema = true,
)
@TypeConverters(InstantConverter::class)
abstract class WatchRoomDb : RoomDatabase() {
    abstract fun watches(): WatchDao
    abstract fun server(): WatchServerDao
}
