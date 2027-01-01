package eu.darken.apl.watch.core.db.types

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.main.core.aircraft.Registration
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.db.WatchDatabase
import kotlinx.coroutines.flow.Flow

/** Updates touch only their own column, a stored filter is never written back re-encoded. */
@Dao
interface WatchDao {
    @Query("SELECT * FROM watch WHERE id = :watchId")
    suspend fun get(watchId: WatchId): WatchEntity?

    @Query("SELECT * FROM watch ORDER BY id")
    fun current(): Flow<List<WatchEntity>>

    @Query("SELECT * FROM watch ORDER BY id")
    suspend fun getAll(): List<WatchEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(watch: WatchEntity): Long

    @Query("DELETE FROM watch WHERE id = :watchId")
    suspend fun delete(watchId: WatchId): Int

    @Query("DELETE FROM watch WHERE id IN (:watchIds)")
    suspend fun deleteAll(watchIds: Set<WatchId>): Int

    @Query("SELECT channel_id FROM watch WHERE id IN (:watchIds) AND channel_id IS NOT NULL")
    suspend fun channelIds(watchIds: Set<WatchId>): List<String>

    @Query("UPDATE watch SET channel_id = :channelId WHERE id = :watchId")
    suspend fun updateChannelId(watchId: WatchId, channelId: String?)

    @Query("UPDATE watch SET note = :note WHERE id = :watchId")
    suspend fun updateNote(watchId: WatchId, note: String): Int

    @Transaction
    suspend fun updateNoteIfDifferent(watchId: WatchId, newNote: String) {
        // Removed while its details were open
        val entity = get(watchId) ?: run {
            log(WatchDatabase.TAG) { "updateNoteIfDifferent(): $watchId is gone, not updating." }
            return
        }

        if (entity.note == newNote) {
            log(WatchDatabase.TAG) { "updateNoteIfDifferent(): $watchId note is the same, not updating." }
            return
        }

        updateNote(watchId, newNote)
    }

    @Query("UPDATE watch SET notification_enabled = :enabled WHERE id = :watchId")
    suspend fun updateNotification(watchId: WatchId, enabled: Boolean)

    @Query("UPDATE watch SET name = :name WHERE id = :watchId")
    suspend fun updateName(watchId: WatchId, name: String?)

    @Query("UPDATE watch SET filter = :filter, filter_format = :filterFormat WHERE id = :watchId")
    suspend fun updateFilter(watchId: WatchId, filter: String, filterFormat: Int)

    @Query("UPDATE watch SET last_registration = :registration WHERE id = :watchId AND last_registration IS NULL")
    suspend fun fillMissingRegistration(watchId: WatchId, registration: Registration): Int

    @Query("UPDATE watch SET definition_revision = definition_revision + 1, local_generation = local_generation + 1 WHERE id = :watchId")
    suspend fun startNewDefinition(watchId: WatchId)

    @Query("UPDATE watch SET alert_settings = :alertSettings, settings_generation = settings_generation + 1 WHERE id = :watchId")
    suspend fun updateAlertSettings(watchId: WatchId, alertSettings: String?): Int

    @Query("SELECT COUNT(*) FROM watch")
    suspend fun count(): Int
}
