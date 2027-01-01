package eu.darken.apl.watch.core.db

import android.content.Context
import android.database.Cursor
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.Callsign
import eu.darken.apl.main.core.aircraft.Registration
import eu.darken.apl.main.core.aircraft.SquawkCode
import eu.darken.apl.server.api.WatchDefinition
import eu.darken.apl.watch.core.LocationWatchChangedException
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.db.server.WatchServerDao
import eu.darken.apl.watch.core.db.server.WatchServerTombstoneEntity
import eu.darken.apl.watch.core.db.types.LegacyWatchTypes
import eu.darken.apl.watch.core.db.types.WatchDao
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.filter.LegacyWatchFilter
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WatchDatabase @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val database by lazy {
        Room.databaseBuilder(
            context,
            WatchRoomDb::class.java, "watch"
        ).addMigrations(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
        ).build()
    }

    private val watchDao: WatchDao
        get() = database.watches()

    private val allocationLock = Mutex()

    /** Two writers checking the caps at once could both take the last slot. Not reentrant, [block] must not import. */
    suspend fun <T> withAllocation(block: suspend () -> T): T = allocationLock.withLock { block() }

    val watches: Flow<List<Watch>>
        get() = watchDao.current().map { rows -> rows.map { Watch.from(it) } }

    val definitionRevisions: Flow<Map<WatchId, Long>>
        get() = watchDao.current()
            .map { rows -> rows.associate { it.id to it.definitionRevision } }
            .distinctUntilChanged()

    /** All watches as of one moment. */
    suspend fun snapshot(): List<Watch> = watchDao.getAll().map { Watch.from(it) }

    suspend fun createAircraft(hex: AircraftHex, note: String): AircraftWatch =
        create(WatchEntity.legacy(LegacyWatchTypes.aircraft(hex), note = note)) as AircraftWatch

    suspend fun createFlight(callsign: Callsign, note: String): FlightWatch =
        create(WatchEntity.legacy(LegacyWatchTypes.flight(callsign), note = note)) as FlightWatch

    suspend fun createSquawk(code: SquawkCode, note: String): SquawkWatch =
        create(WatchEntity.legacy(LegacyWatchTypes.squawk(code), note = note)) as SquawkWatch

    suspend fun createLocation(
        latitude: Double,
        longitude: Double,
        radiusInMeters: Float,
        minAltitudeFt: Int?,
        maxAltitudeFt: Int?,
        label: String,
        note: String,
    ): LocationWatch {
        log(TAG) { "createLocation($latitude, $longitude, $radiusInMeters, $minAltitudeFt..$maxAltitudeFt, $label, $note)" }
        requireAltitudeBand(minAltitudeFt, maxAltitudeFt)
        val definition = LegacyWatchTypes.location(latitude, longitude, radiusInMeters, minAltitudeFt, maxAltitudeFt)
        return create(WatchEntity.legacy(definition, name = label, note = note)) as LocationWatch
    }

    private suspend fun create(row: WatchEntity): Watch = withContext(NonCancellable) {
        log(TAG) { "create(${row.id}, ${row.filter}, ${row.note})" }
        watchDao.insert(row)
        Watch.from(row)
    }

    suspend fun get(id: WatchId): Watch? = watchDao.get(id)?.let { Watch.from(it) }

    /** Returns the notification channels the deleted watches had. */
    suspend fun deleteWatch(id: WatchId): Set<String> = withContext(NonCancellable) {
        log(TAG) { "deleteWatch($id)" }
        database.withTransaction {
            val channelIds = watchDao.channelIds(setOf(id)).toSet()
            removeServerState(setOf(id))
            watchDao.delete(id)
            channelIds
        }
    }

    /** Returns the notification channels the deleted watches had. */
    suspend fun deleteBatch(ids: Set<WatchId>): Set<String> = withContext(NonCancellable) {
        log(TAG) { "deleteBatch(${ids.size} ids)" }
        database.withTransaction {
            val channelIds = watchDao.channelIds(ids).toSet()
            removeServerState(ids)
            watchDao.deleteAll(ids)
            channelIds
        }
    }

    /** Only a watch the server has heard of leaves a tombstone, for the installation that sent it. */
    private suspend fun removeServerState(ids: Set<WatchId>) {
        val server = database.server()
        val deletedAt = Instant.now()
        val tombstones = server.getStates(ids).map { WatchServerTombstoneEntity(it.watchId, it.installationId, deletedAt) }
        if (tombstones.isNotEmpty()) server.insertTombstones(tombstones)
        server.deleteStates(ids)
        server.deleteRollupsFor(ids)
        server.deleteOutboxFor(ids)
    }

    suspend fun updateNote(id: WatchId, note: String) {
        log(TAG) { "updateNote($id, $note)" }
        watchDao.updateNoteIfDifferent(id, note)
    }

    suspend fun updateChannelId(id: WatchId, channelId: String?) {
        log(TAG) { "updateChannelId($id, $channelId)" }
        watchDao.updateChannelId(id, channelId)
    }

    suspend fun updateNotification(id: WatchId, enabled: Boolean) {
        log(TAG) { "updateNotification($id, $enabled)" }
        watchDao.updateNotification(id, enabled)
    }

    /**
     * Every call is a new generation the server has to learn about, the definition stays as it is. Aircraft
     * alerts not shown yet were queued for the old settings and go with the change.
     */
    suspend fun updateAlertSettings(id: WatchId, settings: WatchAlertSettings) {
        log(TAG) { "updateAlertSettings($id, ${settings.encode()})" }
        withContext(NonCancellable) {
            database.withTransaction {
                watchDao.updateAlertSettings(id, settings.takeIf { it.aircraftEvents.isNotEmpty() }?.encode())
                database.server().deleteAircraftOutboxFor(id)
            }
        }
    }

    /**
     * Moving or resizing the area, or changing its altitude band, makes it a different watch: what was
     * seen in the old area is removed with the change, and every answer still on its way for the old
     * area is refused by the revision. A new label alone keeps everything, a null [label] keeps the stored name.
     * Every other field of the filter stays as it is.
     *
     * With [expectedRevision] nothing is saved over an area that changed since, see [LocationWatchChangedException].
     * A watch without a decodable area is refused with an [IllegalStateException], its filter stays as it is.
     */
    suspend fun updateLocation(
        id: WatchId,
        latitude: Double,
        longitude: Double,
        radiusInMeters: Float,
        minAltitudeFt: Int?,
        maxAltitudeFt: Int?,
        label: String?,
        expectedRevision: Long? = null,
    ) = withContext(NonCancellable) {
        log(TAG) {
            "updateLocation($id, $latitude, $longitude, $radiusInMeters, $minAltitudeFt..$maxAltitudeFt, $label, $expectedRevision)"
        }
        requireAltitudeBand(minAltitudeFt, maxAltitudeFt)
        val area = LegacyWatchFilter.of(
            LegacyWatchTypes.location(latitude, longitude, radiusInMeters, minAltitudeFt, maxAltitudeFt)
        )!!
        database.withTransaction {
            val row = watchDao.get(id) ?: return@withTransaction
            if (expectedRevision != null && row.definitionRevision != expectedRevision) {
                throw LocationWatchChangedException(id)
            }
            val stored = row.decodedFilter()?.takeIf { it.area != null }
                ?: throw IllegalStateException("$id has no area to edit")
            val storedArea = stored.area!!
            // The editor holds the radius as Float metres: radiusKm 3.3333 comes back as 3333.3f, not as a change
            val editedArea = if ((storedArea.radiusKm * 1000.0).toFloat() == radiusInMeters) {
                area.area!!.copy(radiusKm = storedArea.radiusKm)
            } else {
                area.area
            }
            val edited = stored.copy(area = editedArea, altitudeFt = area.altitudeFt)
            if (label != null) watchDao.updateName(id, label)
            if (edited == stored) return@withTransaction
            log(TAG) { "updateLocation($id): area or altitude band changed, starting over" }
            watchDao.updateFilter(id, WatchFilterCodec.encodeCanonical(edited), WatchFilterCodec.FORMAT_VERSION)
            startNewDefinition(id)
        }
    }

    /** Caller holds a transaction. The server's breadth and the aircraft alerts not shown yet were about the old definition. */
    private suspend fun startNewDefinition(id: WatchId) {
        watchDao.startNewDefinition(id)
        database.server().clearBreadth(id)
        database.server().deleteAircraftOutboxFor(id)
    }

    interface Importer {
        /** The watches as of the start of this import, without what it inserted since. */
        suspend fun watches(): List<Watch>

        /** Commits [row] on its own, an insert that fails leaves the others. */
        suspend fun insert(row: WatchEntity): Watch
    }

    /** Runs a whole import as one allocation, see [withAllocation]: [block] inserts through the [Importer] only. */
    suspend fun <T> importing(block: suspend Importer.() -> T): T = withAllocation {
        val importer = object : Importer {
            override suspend fun watches(): List<Watch> = snapshot()

            override suspend fun insert(row: WatchEntity): Watch = withContext(NonCancellable) {
                log(TAG) { "import(${row.id}, ${row.filter})" }
                row.decodedFilter()?.altitudeFt?.let { requireAltitudeBand(it.min, it.max) }
                database.withTransaction { watchDao.insert(row) }
                Watch.from(row)
            }
        }
        importer.block()
    }

    private fun WatchEntity.decodedFilter(): WatchFilter? =
        (WatchFilterCodec.decodeStored(filter, filterFormat) as? WatchFilterCodec.StoredResult.Decoded)?.filter

    private fun requireAltitudeBand(minAltitudeFt: Int?, maxAltitudeFt: Int?) {
        require(LocationWatch.altitudeBandAllowed(minAltitudeFt, maxAltitudeFt)) {
            "Altitude band $minAltitudeFt..$maxAltitudeFt ft is invalid"
        }
    }

    suspend fun watchCount(): Int = watchDao.count()

    val server: WatchServerDao
        get() = database.server()

    interface ServerWriter {
        val server: WatchServerDao
        suspend fun watches(): List<Watch>
    }

    /** Runs [block] as one transaction, the watches it reads cannot change under it. */
    suspend fun <T> serverTransaction(block: suspend ServerWriter.() -> T): T = withContext(NonCancellable) {
        database.withTransaction {
            val writer = object : ServerWriter {
                override val server: WatchServerDao = database.server()
                override suspend fun watches(): List<Watch> = watchDao.getAll().map { Watch.from(it) }
            }
            writer.block()
        }
    }

    /** For a new identity, whose server knows nothing of what was synced before. */
    suspend fun wipeServerState() = withContext(NonCancellable) {
        log(TAG) { "wipeServerState()" }
        database.withTransaction {
            val server = database.server()
            server.deleteAllStates()
            server.deleteAllTombstones()
            server.deleteAllSync()
            server.deleteAllEvents()
            server.deleteAllOutbox()
            server.deleteAllRollups()
        }
    }

    /** Only fills in watches without one, a stored registration is never replaced by a cache copy. */
    suspend fun backfillRegistrations(registrations: Map<WatchId, Registration?>) = withContext(NonCancellable) {
        database.withTransaction {
            registrations.forEach { (watchId, registration) ->
                if (!registration.isNullOrBlank()) watchDao.fillMissingRegistration(watchId, registration)
            }
        }
    }

    companion object {
        internal val TAG = logTag("Watch", "Database")

        /** An unfinished poll run keeps its presence alert count and starts its aircraft alert counts at zero. */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `watch_server_sync` ADD COLUMN `poll_run_aircraft` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `watch_server_sync` ADD COLUMN `poll_run_aircraft_per_watch` TEXT")
                db.execSQL("ALTER TABLE `watch_server_state` ADD COLUMN `aircraft_alerts_from_seq` INTEGER")
                db.execSQL("ALTER TABLE `watch_server_state` ADD COLUMN `pending_aircraft_alerts_from_seq` INTEGER")
            }
        }

        /**
         * Moves every watch into the one `watch` table under its id, with the canonical filter of the
         * definition it had: a v11 aircraft watch of `3c65a3 ` becomes `{"hex":["3C65A3"]}`.
         *
         * A watch that can't be mapped keeps its id, server state and the values it had, as an opaque
         * filter of format [WatchEntity.FORMAT_UNCONVERTED] that is never uploaded. A location without a
         * radius becomes `{"type":"location","latitude":50.0,"longitude":8.0,"radius":null,...}`, likewise a
         * watch of an unknown type or one whose subtype row is missing.
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch` (`id` TEXT NOT NULL, `created_at` INTEGER NOT NULL, " +
                            "`name` TEXT, `note` TEXT NOT NULL, `notification_enabled` INTEGER NOT NULL, " +
                            "`channel_id` TEXT, `filter` TEXT NOT NULL, `filter_format` INTEGER NOT NULL, " +
                            "`definition_revision` INTEGER NOT NULL DEFAULT 0, " +
                            "`local_generation` INTEGER NOT NULL DEFAULT 0, `last_registration` TEXT, " +
                            "`alert_settings` TEXT, `settings_generation` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"
                )

                val rows = db.query(V11_WATCHES).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(V11Watch.read(cursor)) }
                }
                rows.forEach { watch ->
                    val (filter, format) = watch.canonicalFilter()?.let { it to WatchFilterCodec.FORMAT_VERSION }
                        ?: (watch.opaqueFilter() to WatchEntity.FORMAT_UNCONVERTED)
                    if (format == WatchEntity.FORMAT_UNCONVERTED) {
                        log(TAG, WARN) { "MIGRATION_11_12: ${watch.id} (${watch.type}) kept unconverted" }
                    }
                    db.execSQL(
                        "INSERT INTO `watch` (`id`, `created_at`, `name`, `note`, `notification_enabled`, " +
                                "`channel_id`, `filter`, `filter_format`, `definition_revision`, `local_generation`, " +
                                "`last_registration`, `alert_settings`, `settings_generation`) " +
                                "VALUES (?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, NULL, 0)",
                        arrayOf<Any?>(
                            watch.id,
                            watch.createdAt,
                            watch.label,
                            watch.note,
                            watch.notificationEnabled,
                            filter,
                            format,
                            watch.definitionRevision,
                            watch.localGeneration,
                            watch.lastRegistration,
                        ),
                    )
                }

                val baseIds = db.query("SELECT `id` FROM `watch_base`").use { it.ids() }
                val movedIds = db.query("SELECT `id` FROM `watch`").use { it.ids() }
                check(movedIds == baseIds) {
                    "MIGRATION_11_12: ${baseIds.size} watches, ${movedIds.size} moved, " +
                            "missing ${baseIds - movedIds}, extra ${movedIds - baseIds}"
                }

                // The subtype tables hold foreign keys to watch_base
                db.execSQL("DROP TABLE `watch_aircraft`")
                db.execSQL("DROP TABLE `watch_flight`")
                db.execSQL("DROP TABLE `watch_squawk`")
                db.execSQL("DROP TABLE `watch_location`")
                db.execSQL("DROP TABLE `watch_base`")

                listOf(
                    "`breadth_state` TEXT",
                    "`breadth_cause` TEXT",
                    "`breadth_candidates` INTEGER",
                    "`breadth_candidate_limit` INTEGER",
                    "`breadth_day` INTEGER",
                    "`breadth_hours_over_limit` INTEGER",
                    "`breadth_too_broad_hours` INTEGER",
                    "`breadth_match_limit` INTEGER",
                    "`server_alert_settings` TEXT",
                    "`sent_alert_settings` TEXT",
                    "`sent_settings_generation` INTEGER",
                    "`acked_settings_generation` INTEGER",
                    "`upload_blocked_at` INTEGER",
                    "`settings_blocked_at` INTEGER",
                ).forEach { db.execSQL("ALTER TABLE `watch_server_state` ADD COLUMN $it") }
                db.execSQL("ALTER TABLE `watch_server_rollups` ADD COLUMN `count_capped` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `watch_notification_outbox` ADD COLUMN `event_kind` TEXT NOT NULL DEFAULT 'matched'")
                db.execSQL("ALTER TABLE `watch_notification_outbox` ADD COLUMN `reason` TEXT")
                db.execSQL("ALTER TABLE `watch_notification_outbox` ADD COLUMN `cap_reached` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Never an inner join: a base row without its subtype row is moved too. */
        private const val V11_WATCHES = "SELECT b.`id`, b.`created_at`, b.`type`, b.`notification_enabled`, " +
                "b.`user_note`, b.`location_latitude`, b.`location_longitude`, b.`location_radius`, " +
                "b.`location_min_altitude_ft`, b.`location_max_altitude_ft`, b.`definition_revision`, " +
                "b.`local_generation`, a.`hex_code`, a.`last_registration`, f.`callsign`, s.`code`, l.`label` " +
                "FROM `watch_base` b " +
                "LEFT JOIN `watch_aircraft` a ON a.`id` = b.`id` " +
                "LEFT JOIN `watch_flight` f ON f.`id` = b.`id` " +
                "LEFT JOIN `watch_squawk` s ON s.`id` = b.`id` " +
                "LEFT JOIN `watch_location` l ON l.`id` = b.`id`"

        /** One row of [V11_WATCHES]; every subtype column is null without its subtype row, they are NOT NULL in it. */
        private class V11Watch(
            val id: String,
            val createdAt: Long,
            val type: String,
            val notificationEnabled: Long,
            val note: String,
            val latitude: Double?,
            val longitude: Double?,
            val radius: Float?,
            /** [radius] as SQLite holds it. */
            val storedRadius: Double?,
            val minAltitudeFt: Int?,
            val maxAltitudeFt: Int?,
            val definitionRevision: Long,
            val localGeneration: Long,
            val hexCode: String?,
            val lastRegistration: String?,
            val callsign: String?,
            val code: String?,
            val label: String?,
        ) {
            /** The definition v11 sent the server for this watch, null where it had none. */
            private fun definition(): WatchDefinition? = when (type) {
                LegacyWatchTypes.AIRCRAFT -> hexCode?.let { LegacyWatchTypes.aircraft(it) }
                LegacyWatchTypes.FLIGHT -> callsign?.let { LegacyWatchTypes.flight(it) }
                LegacyWatchTypes.SQUAWK -> code?.let { LegacyWatchTypes.squawk(it) }
                LegacyWatchTypes.LOCATION -> if (label != null && latitude != null && longitude != null && radius != null) {
                    LegacyWatchTypes.location(latitude, longitude, radius, minAltitudeFt, maxAltitudeFt)
                } else {
                    null
                }

                else -> null
            }

            fun canonicalFilter(): String? {
                val filter = definition()?.let { LegacyWatchFilter.of(it) } ?: return null
                val encoded = WatchFilterCodec.encodeCanonical(filter)
                val stored = WatchFilterCodec.decodeStored(encoded, WatchFilterCodec.FORMAT_VERSION)
                return encoded.takeIf { stored == WatchFilterCodec.StoredResult.Decoded(filter) }
            }

            fun opaqueFilter(): String = MIGRATION_JSON.encodeToString(
                JsonElement.serializer(),
                buildJsonObject {
                    put("type", type)
                    put("hexCode", hexCode)
                    put("callsign", callsign)
                    put("code", code)
                    put("latitude", latitude)
                    put("longitude", longitude)
                    put("radius", storedRadius)
                    put("minAltitudeFt", minAltitudeFt)
                    put("maxAltitudeFt", maxAltitudeFt)
                },
            )

            companion object {
                fun read(cursor: Cursor) = with(cursor) {
                    V11Watch(
                        id = getString(getColumnIndexOrThrow("id")),
                        createdAt = getLong(getColumnIndexOrThrow("created_at")),
                        type = getString(getColumnIndexOrThrow("type")),
                        notificationEnabled = getLong(getColumnIndexOrThrow("notification_enabled")),
                        note = getString(getColumnIndexOrThrow("user_note")),
                        latitude = doubleOrNull("location_latitude"),
                        longitude = doubleOrNull("location_longitude"),
                        // Room read the column as a Float before v12
                        radius = floatOrNull("location_radius"),
                        storedRadius = doubleOrNull("location_radius"),
                        minAltitudeFt = intOrNull("location_min_altitude_ft"),
                        maxAltitudeFt = intOrNull("location_max_altitude_ft"),
                        definitionRevision = getLong(getColumnIndexOrThrow("definition_revision")),
                        localGeneration = getLong(getColumnIndexOrThrow("local_generation")),
                        hexCode = stringOrNull("hex_code"),
                        lastRegistration = stringOrNull("last_registration"),
                        callsign = stringOrNull("callsign"),
                        code = stringOrNull("code"),
                        label = stringOrNull("label"),
                    )
                }
            }
        }

        private val MIGRATION_JSON = Json

        private fun Cursor.ids(): Set<String> = buildSet { while (moveToNext()) add(getString(0)) }

        private fun Cursor.stringOrNull(column: String): String? =
            getColumnIndexOrThrow(column).let { if (isNull(it)) null else getString(it) }

        private fun Cursor.doubleOrNull(column: String): Double? =
            getColumnIndexOrThrow(column).let { if (isNull(it)) null else getDouble(it) }

        private fun Cursor.floatOrNull(column: String): Float? =
            getColumnIndexOrThrow(column).let { if (isNull(it)) null else getFloat(it) }

        private fun Cursor.intOrNull(column: String): Int? =
            getColumnIndexOrThrow(column).let { if (isNull(it)) null else getInt(it) }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `watch_notification_outbox` ADD COLUMN `aircraft` TEXT")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `watch_server_state` ADD COLUMN `last_seen_callsign` TEXT")
                db.execSQL("ALTER TABLE `watch_server_rollups` ADD COLUMN `last_seen_callsign` TEXT")
                db.execSQL("ALTER TABLE `watch_notification_outbox` ADD COLUMN `callsign` TEXT")
            }
        }

        /**
         * Drops the app's own check history and the server history it paged in, and adds the location
         * watches' altitude band (none for every existing watch). `watch_base` is rebuilt
         * under a new name and renamed back, never renamed away first: SQLite 3.26+ would then point
         * the subtype tables' foreign keys at the old table.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `watch_checks`")
                db.execSQL("DROP TABLE IF EXISTS `watch_history_hours`")
                db.execSQL("DROP TABLE IF EXISTS `watch_history_sync`")
                db.execSQL("DROP TABLE IF EXISTS `watch_history_applied`")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `_new_watch_base` (`id` TEXT NOT NULL, `created_at` INTEGER NOT NULL, " +
                            "`type` TEXT NOT NULL, `notification_enabled` INTEGER NOT NULL, `user_note` TEXT NOT NULL, " +
                            "`location_latitude` REAL, `location_longitude` REAL, `location_radius` REAL, " +
                            "`location_min_altitude_ft` INTEGER, `location_max_altitude_ft` INTEGER, " +
                            "`definition_revision` INTEGER NOT NULL DEFAULT 0, " +
                            "`local_generation` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"
                )
                val columns = "`id`, `created_at`, `type`, `notification_enabled`, `user_note`, " +
                        "`location_latitude`, `location_longitude`, `location_radius`, " +
                        "`definition_revision`, `local_generation`"
                db.execSQL("INSERT INTO `_new_watch_base` ($columns) SELECT $columns FROM `watch_base`")
                db.execSQL("DROP TABLE `watch_base`")
                db.execSQL("ALTER TABLE `_new_watch_base` RENAME TO `watch_base`")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `watch_checks` ADD COLUMN `imported` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `watch_base` ADD COLUMN `local_generation` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_server_state` (`watch_id` TEXT NOT NULL, " +
                            "`installation_id` TEXT NOT NULL, `server_watch_id` TEXT, `server_revision` INTEGER, " +
                            "`upload_state` TEXT NOT NULL, `sent_generation` INTEGER, " +
                            "`acked_definition_revision` INTEGER, `status` TEXT, `pause_reason` TEXT, `presence` TEXT, " +
                            "`event_seq` INTEGER NOT NULL DEFAULT 0, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, " +
                            "`backfill` TEXT, `last_match_seq` INTEGER, " +
                            "`last_match_at` INTEGER, `last_match_aircraft_ids` TEXT, `last_match_total` INTEGER, " +
                            "`updated_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_server_tombstones` (`watch_id` TEXT NOT NULL, " +
                            "`installation_id` TEXT NOT NULL, `deleted_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_server_sync` (`installation_id` TEXT NOT NULL, " +
                            "`list_revision` INTEGER, `list_state` TEXT, `event_cursor` INTEGER, `rollup_cursor` INTEGER, " +
                            "`phase` TEXT NOT NULL, `last_poll_at` INTEGER, `uploads_not_before` INTEGER, " +
                            "`events_not_before` INTEGER, `rollups_not_before` INTEGER, `poll_run_id` TEXT, " +
                            "`poll_run_individual` INTEGER NOT NULL DEFAULT 0, `updated_at` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`installation_id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_server_events` (`seq` INTEGER NOT NULL, " +
                            "`installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `observed_at` INTEGER NOT NULL, " +
                            "`server_watch_id` TEXT, `watch_id` TEXT, `revision` INTEGER, `aircraft_ids` TEXT, " +
                            "`total_matching` INTEGER, `gap_from` INTEGER, `gap_until` INTEGER, " +
                            "`received_at` INTEGER NOT NULL, PRIMARY KEY(`seq`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_watch_server_events_observed_at` " +
                            "ON `watch_server_events` (`observed_at`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_watch_server_events_server_watch_id_revision` " +
                            "ON `watch_server_events` (`server_watch_id`, `revision`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_notification_outbox` (`id` TEXT NOT NULL, " +
                            "`installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `watch_id` TEXT, `event_seq` INTEGER, " +
                            "`aircraft_ids` TEXT, `total_matching` INTEGER, `observed_at` INTEGER, " +
                            "`summary_count` INTEGER NOT NULL DEFAULT 0, `summary_watch_ids` TEXT, " +
                            "`created_at` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_server_rollups` (`server_watch_id` TEXT NOT NULL, " +
                            "`revision` INTEGER NOT NULL, `hour` INTEGER NOT NULL, `source` TEXT NOT NULL, " +
                            "`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, " +
                            "`evaluation_basis` TEXT NOT NULL, `aircraft_count` INTEGER NOT NULL, `coverage` TEXT NOT NULL, " +
                            "`covered_minutes` INTEGER, `is_final` INTEGER NOT NULL, `last_seen_at` INTEGER, " +
                            "`last_seen_aircraft_id` TEXT, PRIMARY KEY(`server_watch_id`, `revision`, `hour`, `source`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_watch_id_hour` " +
                            "ON `watch_server_rollups` (`watch_id`, `hour`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_hour` ON `watch_server_rollups` (`hour`)"
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `watch_aircraft` ADD COLUMN `last_registration` TEXT")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `watch_base` ADD COLUMN `definition_revision` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_history_hours` (`watch_id` TEXT NOT NULL, " +
                            "`hour` INTEGER NOT NULL, `aircraft_count` INTEGER NOT NULL, `coverage` TEXT NOT NULL, " +
                            "`is_final` INTEGER NOT NULL, PRIMARY KEY(`watch_id`, `hour`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_watch_history_hours_hour` ON `watch_history_hours` (`hour`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_history_sync` (`watch_id` TEXT NOT NULL, " +
                            "`definition_revision` INTEGER NOT NULL, `window_from` INTEGER, `window_until` INTEGER, " +
                            "`cursor_json` TEXT, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, " +
                            "`evaluation_basis` TEXT, `restricted_tier` TEXT, `next_eligible_at` INTEGER NOT NULL, " +
                            "`backoff_step` INTEGER NOT NULL, `last_pass_at` INTEGER, `updated_at` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`watch_id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `watch_history_applied` (`operation_id` TEXT NOT NULL, " +
                            "`applied_at` INTEGER NOT NULL, PRIMARY KEY(`operation_id`))"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `watch_base` ADD COLUMN `last_check_at` INTEGER")
                db.execSQL("ALTER TABLE `watch_base` ADD COLUMN `last_check_outcome` TEXT")
                db.execSQL("ALTER TABLE `watch_base` ADD COLUMN `last_check_reason` TEXT")
                db.execSQL("ALTER TABLE `watch_checks` ADD COLUMN `operation_id` TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_watch_checks_watch_id_checked_at` ON `watch_checks` (`watch_id`, `checked_at`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_watch_checks_checked_at` ON `watch_checks` (`checked_at`)")
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `watch_location` (
                        `id` TEXT NOT NULL,
                        `label` TEXT NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )"""
                )
                db.execSQL("ALTER TABLE `watch_checks` ADD COLUMN `seen_hexes` TEXT")
            }
        }
    }
}
