package eu.darken.apl.main.core.db

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.apl.backup.core.SystemRestoreMarker
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.debug.logging.Logging.Priority.ERROR
import eu.darken.apl.common.debug.logging.Logging.Priority.INFO
import eu.darken.apl.common.debug.logging.Logging.Priority.VERBOSE
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AircraftDatabase @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dispatcherProvider: DispatcherProvider,
) {

    private val database by lazy {
        Room.databaseBuilder(
            context,
            AircraftRoomDb::class.java, "aircraft"
        )
            .addMigrations(
                AircraftRoomDb.MIGRATION_1_2,
                AircraftRoomDb.MIGRATION_2_3,
                AircraftRoomDb.MIGRATION_3_4,
                AircraftRoomDb.MIGRATION_4_5,
                AircraftRoomDb.MIGRATION_5_6,
            )
            .addCallback(object : RoomDatabase.Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) = consumeSystemRestore(db)
            })
            .build()
    }

    /** Operations from before a restore were sent by another installation, their results are no current check. */
    private fun consumeSystemRestore(db: SupportSQLiteDatabase) {
        val marker = SystemRestoreMarker.PENDING_OPERATIONS
        if (!marker.isSet(context)) return
        log(TAG, INFO) { "consumeSystemRestore(): dropping restored pending operations" }
        db.execSQL("DELETE FROM pending_operations")
        if (!marker.clear(context)) log(TAG, ERROR) { "consumeSystemRestore(): marker not removed" }
    }

    private val aircraftDao: CachedAircraftDao
        get() = database.aircraft()

    val pendingOperations: PendingOperationDao
        get() = database.pendingOperations()

    @VisibleForTesting
    internal fun close() = database.close()

    fun byHex(hex: AircraftHex): Flow<CachedAircraftEntity?> {
        log(TAG, VERBOSE) { "byHex($hex)" }
        return aircraftDao.byHex(hex).flowOn(dispatcherProvider.IO).onEach {
            log(TAG, VERBOSE) { "byHex($hex) -> $it" }
        }
    }

    fun current(): Flow<List<CachedAircraftEntity>> {
        log(TAG, VERBOSE) { "current()" }
        return aircraftDao.current().flowOn(dispatcherProvider.IO).onEach {
            log(TAG, VERBOSE) { "current() -> ${it.size} aircraft" }
        }
    }

    suspend fun update(toUpdate: Collection<Aircraft>) = withContext(dispatcherProvider.IO) {
        log(TAG, VERBOSE) { "update(size=${toUpdate.size})" }
        if (toUpdate.isEmpty()) return@withContext
        aircraftDao.upsertNewerWins(toUpdate.map { it.toEntity() })
    }

    suspend fun updateKeepingReference(toUpdate: Collection<Aircraft>) = withContext(dispatcherProvider.IO) {
        log(TAG, VERBOSE) { "updateKeepingReference(size=${toUpdate.size})" }
        if (toUpdate.isEmpty()) return@withContext
        aircraftDao.upsertKeepingReference(toUpdate.map { it.toEntity() })
    }

    suspend fun delete(hex: AircraftHex): Int = withContext(dispatcherProvider.IO) {
        log(TAG, VERBOSE) { "delete($hex)" }
        aircraftDao.delete(hex)
    }

    suspend fun evict(olderThan: Duration, now: Instant = Instant.now()): Int = withContext(dispatcherProvider.IO) {
        log(TAG, VERBOSE) { "evict(olderThan=$olderThan)" }
        aircraftDao.deleteFetchedBefore(now.minus(olderThan).toEpochMilli())
    }

    companion object {
        internal val TAG = logTag("Aircraft", "Database")
    }
}
