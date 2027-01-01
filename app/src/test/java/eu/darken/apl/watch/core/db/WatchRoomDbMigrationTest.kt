package eu.darken.apl.watch.core.db

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchRoomDbMigrationTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    /** Writes the old database with [setup], at [version], and returns what [snapshot] read from it. */
    private fun <T> writeOld(version: Int, setup: (SQLiteDatabase) -> Unit, snapshot: (SQLiteDatabase) -> T): T {
        context.deleteDatabase(TEST_DB)
        val dbPath = context.getDatabasePath(TEST_DB)
        dbPath.parentFile?.mkdirs()
        return SQLiteDatabase.openOrCreateDatabase(dbPath, null).use { db ->
            setup(db)
            db.version = version
            snapshot(db)
        }
    }

    private fun writeOld(version: Int, setup: (SQLiteDatabase) -> Unit) = writeOld(version, setup) { }

    private fun <T> migrated(vararg migrations: Migration, check: (SupportSQLiteDatabase) -> T): T {
        val roomDb = Room.databaseBuilder(context, WatchRoomDb::class.java, TEST_DB)
            .addMigrations(*migrations)
            .build()
        return try {
            check(roomDb.openHelper.writableDatabase)
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun `migrate 3 to 13`() {
        writeOld(3, { db ->
            db.execSQL(V3_CREATE_WATCH_BASE)
            db.execSQL(V3_CREATE_WATCH_AIRCRAFT)
            db.execSQL(V3_CREATE_WATCH_FLIGHT)
            db.execSQL(V3_CREATE_WATCH_SQUAWK)
            db.execSQL(V3_CREATE_WATCH_LOCATION)
            db.execSQL(V3_CREATE_WATCH_CHECKS)
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_watch_checks_watch_id_checked_at` ON `watch_checks` (`watch_id`, `checked_at`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_watch_checks_checked_at` ON `watch_checks` (`checked_at`)")
            db.execSQL(CREATE_ROOM_MASTER)
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$V3_IDENTITY_HASH')")
            db.execSQL(
                """
                INSERT INTO watch_base (id, created_at, type, notification_enabled, user_note)
                VALUES ('watch-1', 1710000000, 'aircraft', 1, 'note')
                """.trimIndent()
            )
            db.execSQL("INSERT INTO watch_aircraft (id, hex_code) VALUES ('watch-1', '3C65A3')")
            db.execSQL(
                """
                INSERT INTO watch_checks (id, checked_at, watch_id, aircraft_count, seen_hexes)
                VALUES ('check-1', 1710000001, 'watch-1', 1, '3C65A3')
                """.trimIndent()
            )
        })

        migrated(*ALL_MIGRATIONS) { db ->
            // Every existing watch starts at the revision unedited watches have
            db.watchRows() shouldBe mapOf(
                "watch-1" to watchRow(
                    id = "watch-1",
                    createdAt = 1710000000,
                    note = "note",
                    notify = 1,
                    filter = """{"hex":["3C65A3"]}""",
                ),
            )
            db.columnsOf("watch").intersect(DROPPED_BASE_COLUMNS + DROPPED_CHECK_COLUMNS) shouldBe emptySet()
            db.columnsOf("watch_server_state") shouldContain "sent_generation"
            db.columnsOf("watch_server_state").intersect(DROPPED_SERVER_STATE_COLUMNS) shouldBe emptySet()

            SERVER_TABLES.forEach { table -> db.count(table) shouldBe 0 }
            db.tables().intersect((LEGACY_TABLES + V11_WATCH_TABLES).toSet()).shouldBeEmpty()
        }
    }

    @Test
    fun `migrate 6 to 13`() {
        writeOld(6, { db ->
            V6_SCHEMA.forEach { db.execSQL(it) }
            db.execSQL(CREATE_ROOM_MASTER)
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$V6_IDENTITY_HASH')")
            db.execSQL(
                """
                INSERT INTO watch_base (id, created_at, type, notification_enabled, user_note, definition_revision)
                VALUES
                    ('watch-c', 3000, 'aircraft', 0, 'newest', 0),
                    ('watch-a', 1000, 'aircraft', 1, 'oldest', 0),
                    ('watch-z', 2000, 'squawk', 0, '', 3),
                    ('watch-b', 2000, 'squawk', 0, '', 0)
                """.trimIndent()
            )
            db.execSQL("INSERT INTO watch_aircraft (id, hex_code, last_registration) VALUES ('watch-a', '3C65A3', 'D-AIMA')")
            db.execSQL("INSERT INTO watch_aircraft (id, hex_code) VALUES ('watch-c', '4B1805')")
            db.execSQL("INSERT INTO watch_squawk (id, code) VALUES ('watch-z', '7700')")
            db.execSQL("INSERT INTO watch_squawk (id, code) VALUES ('watch-b', '7600')")
            db.execSQL(
                """
                INSERT INTO watch_checks (id, checked_at, watch_id, aircraft_count, seen_hexes, operation_id)
                VALUES ('check-1', 1500, 'watch-a', 1, '3C65A3', 'op-1')
                """.trimIndent()
            )
        })

        migrated(*ALL_MIGRATIONS) { db ->
            val rows = db.watchRows()
            rows.values.sortedBy { it["id"] as String }.map {
                it["local_generation"] shouldBe 0L
                listOf(it["id"], it["note"], it["definition_revision"])
            } shouldBe listOf(
                listOf("watch-a", "oldest", 0L),
                listOf("watch-b", "", 0L),
                listOf("watch-c", "newest", 0L),
                listOf("watch-z", "", 3L),
            )
            db.columnsOf("watch").intersect(DROPPED_BASE_COLUMNS + DROPPED_CHECK_COLUMNS) shouldBe emptySet()
            db.columnsOf("watch_server_state") shouldContain "sent_generation"
            db.columnsOf("watch_server_state").intersect(DROPPED_SERVER_STATE_COLUMNS) shouldBe emptySet()

            rows.getValue("watch-a").apply {
                get("filter") shouldBe """{"hex":["3C65A3"]}"""
                get("last_registration") shouldBe "D-AIMA"
            }
            rows.getValue("watch-b")["filter"] shouldBe """{"squawk":["7600"]}"""

            db.tables().intersect((LEGACY_TABLES + V11_WATCH_TABLES).toSet()).shouldBeEmpty()
            SERVER_TABLES.forEach { table -> db.count(table) shouldBe 0 }
        }
    }

    @Test
    fun `migrate 8 to 13 drops the app's own history and keeps every watch`() {
        val before = writeOld(8, { db ->
            V8_SCHEMA.forEach { db.execSQL(it) }
            db.execSQL(CREATE_ROOM_MASTER)
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$V8_IDENTITY_HASH')")
            db.execSQL(
                """
                INSERT INTO watch_base (id, created_at, type, notification_enabled, user_note, location_latitude,
                    location_longitude, location_radius, last_check_at, last_check_outcome, last_check_reason,
                    definition_revision, local_generation)
                VALUES
                    ('watch-a', 1000, 'aircraft', 1, 'plane', NULL, NULL, NULL, 1500, 'matched', NULL, 2, 5),
                    ('watch-f', 2000, 'flight', 0, '', NULL, NULL, NULL, NULL, NULL, NULL, 0, 1),
                    ('watch-s', 3000, 'squawk', 1, 'emergency', NULL, NULL, NULL, 3500, 'failed', 'IOException', 1, 0),
                    ('watch-l', 4000, 'location', 0, 'home', 50.11, 8.68, 2500.5, 4500, 'absent', NULL, 4, 7)
                """.trimIndent()
            )
            db.execSQL("INSERT INTO watch_aircraft (id, hex_code, last_registration) VALUES ('watch-a', '3C65A3', 'D-AIMA')")
            db.execSQL("INSERT INTO watch_flight (id, callsign) VALUES ('watch-f', 'DLH453')")
            db.execSQL("INSERT INTO watch_squawk (id, code) VALUES ('watch-s', '7700')")
            db.execSQL("INSERT INTO watch_location (id, label) VALUES ('watch-l', 'Frankfurt')")
            db.execSQL(
                "INSERT INTO watch_checks (id, checked_at, watch_id, aircraft_count, seen_hexes, operation_id, imported) " +
                        "VALUES ('check-1', 1500, 'watch-a', 1, '3C65A3', 'op-1', 0)"
            )
            db.execSQL(
                "INSERT INTO watch_history_hours (watch_id, hour, aircraft_count, coverage, is_final) " +
                        "VALUES ('watch-l', 3600000, 2, 'full', 1)"
            )
            db.execSQL(
                "INSERT INTO watch_history_sync (watch_id, definition_revision, next_eligible_at, backoff_step, updated_at) " +
                        "VALUES ('watch-l', 4, 5000, 0, 5000)"
            )
            db.execSQL("INSERT INTO watch_history_applied (operation_id, applied_at) VALUES ('history-1', 5000)")
            db.execSQL(
                "INSERT INTO watch_server_state (watch_id, installation_id, server_watch_id, server_revision, upload_state, " +
                        "sent_generation, acked_definition_revision, status, presence, event_seq, last_seen_at, " +
                        "last_match_at, last_match_aircraft_ids, last_match_total, updated_at) " +
                        "VALUES ('watch-l', 'installation-a', 'server-l', 3, 'synced', 7, 4, 'active', 'present', 9, " +
                        "4400, 4300, '3c65a3', 1, 4600)"
            )
            db.execSQL(
                "INSERT INTO watch_notification_outbox (id, installation_id, kind, watch_id, event_seq, aircraft_ids, " +
                        "total_matching, observed_at, created_at) " +
                        "VALUES ('individual-9', 'installation-a', 'individual', 'watch-l', 9, '3c65a3', 1, 4300, 4600)"
            )
            db.execSQL(
                "INSERT INTO watch_server_rollups (server_watch_id, revision, hour, source, watch_id, installation_id, seq, " +
                        "evaluation_basis, aircraft_count, coverage, covered_minutes, is_final, last_seen_at) " +
                        "VALUES ('server-l', 3, 3600000, 'live', 'watch-l', 'installation-a', 2, 'recent_messages', 1, " +
                        "'partial', 30, 0, 4400)"
            )
        }) { db -> KEPT_SERVER_TABLES.associateWith { table -> db.rawQuery("SELECT * FROM `$table` ORDER BY 1", null).use { it.rows() } } }

        migrated(*ALL_MIGRATIONS) { db ->
            db.tables().intersect((LEGACY_TABLES + V11_WATCH_TABLES).toSet()).shouldBeEmpty()
            ("_new_watch_base" in db.tables()) shouldBe false
            db.columnsOf("watch") shouldBe V12_WATCH_COLUMNS

            KEPT_SERVER_TABLES.forEach { table ->
                before.getValue(table).size shouldBe 1
                val expected = before.getValue(table).map { row ->
                    row + NO_CALLSIGNS[table].orEmpty() + NO_AIRCRAFT[table].orEmpty() + SERVER_ADDITIONS.getValue(table)
                }
                db.query("SELECT * FROM `$table` ORDER BY 1").use { it.rows() } shouldBe expected
            }

            // No watch had an altitude band before
            db.watchRows() shouldBe mapOf(
                "watch-a" to watchRow(
                    id = "watch-a",
                    createdAt = 1000,
                    note = "plane",
                    notify = 1,
                    filter = """{"hex":["3C65A3"]}""",
                    revision = 2,
                    generation = 5,
                    registration = "D-AIMA",
                ),
                "watch-f" to watchRow(
                    id = "watch-f",
                    createdAt = 2000,
                    note = "",
                    notify = 0,
                    filter = """{"callsign":["DLH453"]}""",
                    generation = 1,
                ),
                "watch-s" to watchRow(
                    id = "watch-s",
                    createdAt = 3000,
                    note = "emergency",
                    notify = 1,
                    filter = """{"squawk":["7700"]}""",
                    revision = 1,
                ),
                "watch-l" to watchRow(
                    id = "watch-l",
                    createdAt = 4000,
                    note = "home",
                    notify = 0,
                    filter = WatchFilterCodec.encodeCanonical(WatchFilter(area = WatchFilter.Area(50.11, 8.68, 2.5005))),
                    name = "Frankfurt",
                    revision = 4,
                    generation = 7,
                ),
            )

            db.query("PRAGMA foreign_key_check").use { it.count } shouldBe 0
        }
    }

    @Test
    fun `migrate 9 to 13 keeps every row and knows no callsign yet`() {
        val before = writeOld(9, { db ->
            V9_SCHEMA.forEach { db.execSQL(it) }
            db.execSQL(CREATE_ROOM_MASTER)
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$V9_IDENTITY_HASH')")
            db.execSQL(
                "INSERT INTO watch_base (id, created_at, type, notification_enabled, user_note, location_latitude, " +
                        "location_longitude, location_radius, location_min_altitude_ft, location_max_altitude_ft, " +
                        "definition_revision, local_generation) " +
                        "VALUES ('watch-l', 4000, 'location', 1, 'home', 50.11, 8.68, 2500.5, 1000, NULL, 4, 7)"
            )
            db.execSQL("INSERT INTO watch_location (id, label) VALUES ('watch-l', 'Frankfurt')")
            db.execSQL(
                "INSERT INTO watch_server_state (watch_id, installation_id, server_watch_id, server_revision, upload_state, " +
                        "sent_generation, acked_definition_revision, status, presence, event_seq, last_seen_at, " +
                        "last_seen_aircraft_id, last_match_seq, last_match_at, last_match_aircraft_ids, last_match_total, " +
                        "updated_at) " +
                        "VALUES ('watch-l', 'installation-a', 'server-l', 3, 'synced', 7, 4, 'active', 'present', 9, " +
                        "4400, '3c65a3', 9, 4300, '3c65a3', 1, 4600)"
            )
            db.execSQL(
                "INSERT INTO watch_notification_outbox (id, installation_id, kind, watch_id, event_seq, aircraft_ids, " +
                        "total_matching, observed_at, created_at) " +
                        "VALUES ('event:9', 'installation-a', 'individual', 'watch-l', 9, '3c65a3', 1, 4300, 4600)"
            )
            db.execSQL(
                "INSERT INTO watch_server_rollups (server_watch_id, revision, hour, source, watch_id, installation_id, seq, " +
                        "evaluation_basis, aircraft_count, coverage, covered_minutes, is_final, last_seen_at, " +
                        "last_seen_aircraft_id) " +
                        "VALUES ('server-l', 3, 3600000, 'live', 'watch-l', 'installation-a', 2, 'recent_messages', 1, " +
                        "'partial', 30, 0, 4400, '3c65a3')"
            )
        }) { db -> KEPT_SERVER_TABLES.associateWith { table -> db.rawQuery("SELECT * FROM `$table` ORDER BY 1", null).use { it.rows() } } }

        migrated(
            WatchDatabase.MIGRATION_9_10,
            WatchDatabase.MIGRATION_10_11,
            WatchDatabase.MIGRATION_11_12,
            WatchDatabase.MIGRATION_12_13,
        ) { db ->
            NO_CALLSIGNS.forEach { (table, columns) ->
                db.columnsOf(table) shouldContain columns.keys.single()
            }
            KEPT_SERVER_TABLES.forEach { table ->
                before.getValue(table).size shouldBe 1
                val expected = before.getValue(table).map {
                    it + NO_CALLSIGNS[table].orEmpty() + NO_AIRCRAFT[table].orEmpty() + SERVER_ADDITIONS.getValue(table)
                }
                db.query("SELECT * FROM `$table` ORDER BY 1").use { it.rows() } shouldBe expected
            }
            db.watchRows() shouldBe mapOf(
                "watch-l" to watchRow(
                    id = "watch-l",
                    createdAt = 4000,
                    note = "home",
                    notify = 1,
                    filter = WatchFilterCodec.encodeCanonical(
                        WatchFilter(
                            area = WatchFilter.Area(50.11, 8.68, 2.5005),
                            altitudeFt = WatchFilter.AltitudeBand(min = 1000),
                        )
                    ),
                    name = "Frankfurt",
                    revision = 4,
                    generation = 7,
                ),
            )
        }
    }

    @Test
    fun `migrate 10 to 13 keeps every row and knows no aircraft snapshot yet`() {
        val before = writeOld(10, { db ->
            V10_SCHEMA.forEach { db.execSQL(it) }
            db.execSQL(CREATE_ROOM_MASTER)
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$V10_IDENTITY_HASH')")
            db.execSQL(
                "INSERT INTO watch_base (id, created_at, type, notification_enabled, user_note, location_latitude, " +
                        "location_longitude, location_radius, location_min_altitude_ft, location_max_altitude_ft, " +
                        "definition_revision, local_generation) " +
                        "VALUES ('watch-l', 4000, 'location', 1, 'home', 50.11, 8.68, 2500.5, 1000, NULL, 4, 7)"
            )
            db.execSQL("INSERT INTO watch_location (id, label) VALUES ('watch-l', 'Frankfurt')")
            db.execSQL(
                "INSERT INTO watch_server_state (watch_id, installation_id, server_watch_id, server_revision, upload_state, " +
                        "sent_generation, acked_definition_revision, status, presence, event_seq, last_seen_at, " +
                        "last_seen_aircraft_id, last_seen_callsign, last_match_seq, last_match_at, " +
                        "last_match_aircraft_ids, last_match_total, updated_at) " +
                        "VALUES ('watch-l', 'installation-a', 'server-l', 3, 'synced', 7, 4, 'active', 'present', 9, " +
                        "4400, '3c65a3', 'DLH4AB', 9, 4300, '3c65a3', 1, 4600)"
            )
            db.execSQL(
                "INSERT INTO watch_notification_outbox (id, installation_id, kind, watch_id, event_seq, aircraft_ids, " +
                        "total_matching, observed_at, callsign, created_at) " +
                        "VALUES ('event:9', 'installation-a', 'individual', 'watch-l', 9, '3c65a3,4b1805', 2, 4300, " +
                        "'DLH4AB', 4600)"
            )
            db.execSQL(
                "INSERT INTO watch_notification_outbox (id, installation_id, kind, observed_at, summary_count, " +
                        "summary_watch_ids, created_at) " +
                        "VALUES ('summary:run-1', 'installation-a', 'summary', 4200, 3, 'watch-l', 4500)"
            )
            db.execSQL(
                "INSERT INTO watch_server_rollups (server_watch_id, revision, hour, source, watch_id, installation_id, seq, " +
                        "evaluation_basis, aircraft_count, coverage, covered_minutes, is_final, last_seen_at, " +
                        "last_seen_aircraft_id, last_seen_callsign) " +
                        "VALUES ('server-l', 3, 3600000, 'live', 'watch-l', 'installation-a', 2, 'recent_messages', 1, " +
                        "'partial', 30, 0, 4400, '3c65a3', 'DLH4AB')"
            )
        }) { db -> KEPT_SERVER_TABLES.associateWith { table -> db.rawQuery("SELECT * FROM `$table` ORDER BY 1", null).use { it.rows() } } }

        migrated(WatchDatabase.MIGRATION_10_11, WatchDatabase.MIGRATION_11_12, WatchDatabase.MIGRATION_12_13) { db ->
            db.columnsOf("watch_notification_outbox") shouldContain "aircraft"
            before.getValue("watch_notification_outbox").size shouldBe 2
            KEPT_SERVER_TABLES.forEach { table ->
                before.getValue(table).isNotEmpty() shouldBe true
                val expected = before.getValue(table).map {
                    it + NO_AIRCRAFT[table].orEmpty() + SERVER_ADDITIONS.getValue(table)
                }
                db.query("SELECT * FROM `$table` ORDER BY 1").use { it.rows() } shouldBe expected
            }
            db.query("SELECT aircraft FROM watch_notification_outbox").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.isNull(0)) }
            } shouldBe listOf(true, true)
            db.watchRows().keys shouldBe setOf("watch-l")
        }
    }

    @Test
    fun `migrate 11 to 13 moves every watch into one table under its id`() {
        val before = writeOld(11, { db ->
            V11_SCHEMA.forEach { db.execSQL(it) }
            db.execSQL(CREATE_ROOM_MASTER)
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$V11_IDENTITY_HASH')")
            db.execSQL(
                "INSERT INTO watch_base (id, created_at, type, notification_enabled, user_note, location_latitude, " +
                        "location_longitude, location_radius, location_min_altitude_ft, location_max_altitude_ft, " +
                        "definition_revision, local_generation) VALUES " +
                        "('w-hex', 1000, 'aircraft', 1, 'plane', NULL, NULL, NULL, NULL, NULL, 2, 5), " +
                        "('w-flight', 2000, 'flight', 0, '', NULL, NULL, NULL, NULL, NULL, 0, 1), " +
                        "('w-squawk', 3000, 'squawk', 1, 'emergency', NULL, NULL, NULL, NULL, NULL, 1, 0), " +
                        "('w-area-min', 4000, 'location', 0, 'home', 50.11, 8.68, 3333.3, 1000, NULL, 4, 7), " +
                        "('w-area-max', 5000, 'location', 1, '', 48.1, 11.5, 2500.7, NULL, 10000, 0, 0), " +
                        "('w-orphan', 6000, 'aircraft', 0, 'lost', NULL, NULL, NULL, NULL, NULL, 3, 3), " +
                        "('w-unknown', 7000, 'airline', 0, '', NULL, NULL, NULL, NULL, NULL, 0, 0), " +
                        "('w-no-radius', 8000, 'location', 1, 'broken', 50.0, 8.0, NULL, NULL, 5000, 1, 2)"
            )
            db.execSQL("INSERT INTO watch_aircraft (id, hex_code, last_registration) VALUES ('w-hex', ' 3c65a3 ', 'D-AIMA')")
            db.execSQL("INSERT INTO watch_flight (id, callsign) VALUES ('w-flight', 'dlh453 ')")
            db.execSQL("INSERT INTO watch_squawk (id, code) VALUES ('w-squawk', '7700')")
            db.execSQL("INSERT INTO watch_location (id, label) VALUES ('w-area-min', 'Frankfurt')")
            db.execSQL("INSERT INTO watch_location (id, label) VALUES ('w-area-max', 'Munich')")
            db.execSQL("INSERT INTO watch_location (id, label) VALUES ('w-no-radius', 'Broken')")
            db.execSQL(
                "INSERT INTO watch_server_state (watch_id, installation_id, server_watch_id, server_revision, upload_state, " +
                        "sent_generation, acked_definition_revision, status, pause_reason, presence, event_seq, " +
                        "last_seen_at, last_seen_aircraft_id, last_seen_callsign, backfill, last_match_seq, last_match_at, " +
                        "last_match_aircraft_ids, last_match_total, updated_at) VALUES " +
                        "('w-hex', 'installation-a', 'server-hex', 3, 'synced', 5, 2, 'paused', 'over_limit', 'present', " +
                        "9, 4400, '3c65a3', 'DLH4AB', 'done', 9, 4300, '3c65a3', 1, 4600), " +
                        "('w-flight', 'installation-a', NULL, NULL, 'pending', 1, NULL, NULL, NULL, NULL, " +
                        "0, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, 4700), " +
                        "('w-no-radius', 'installation-a', 'server-no-radius', 1, 'synced', 2, 1, 'active', NULL, 'absent', " +
                        "4, NULL, NULL, NULL, 'pending', NULL, NULL, NULL, NULL, 4800)"
            )
            db.execSQL(
                "INSERT INTO watch_server_tombstones (watch_id, installation_id, deleted_at) " +
                        "VALUES ('w-gone', 'installation-a', 3900)"
            )
            db.execSQL(
                "INSERT INTO watch_server_sync (installation_id, list_revision, list_state, event_cursor, rollup_cursor, " +
                        "phase, poll_run_individual, updated_at) " +
                        "VALUES ('installation-a', 12, 'active', 9, 2, 'live', 0, 4900)"
            )
            db.execSQL(
                "INSERT INTO watch_notification_outbox (id, installation_id, kind, watch_id, event_seq, aircraft_ids, " +
                        "total_matching, observed_at, callsign, created_at, aircraft) " +
                        "VALUES ('event:9', 'installation-a', 'individual', 'w-hex', 9, '3c65a3', 1, 4300, 'DLH4AB', " +
                        "4600, '{\"registration\":\"D-AIMA\"}')"
            )
            db.execSQL(
                "INSERT INTO watch_server_rollups (server_watch_id, revision, hour, source, watch_id, installation_id, seq, " +
                        "evaluation_basis, aircraft_count, coverage, covered_minutes, is_final, last_seen_at, " +
                        "last_seen_aircraft_id, last_seen_callsign) " +
                        "VALUES ('server-hex', 3, 3600000, 'live', 'w-hex', 'installation-a', 2, 'recent_messages', 1, " +
                        "'partial', 30, 0, 4400, '3c65a3', 'DLH4AB')"
            )
        }) { db ->
            V12_KEPT_TABLES.associateWith { table -> db.rawQuery("SELECT * FROM `$table` ORDER BY 1", null).use { it.rows() } }
        }

        migrated(WatchDatabase.MIGRATION_11_12, WatchDatabase.MIGRATION_12_13) { db ->
            db.tables().intersect(V11_WATCH_TABLES.toSet()).shouldBeEmpty()
            db.query("PRAGMA foreign_key_check").use { it.count } shouldBe 0

            val rows = db.watchRows()
            rows.keys shouldBe setOf(
                "w-hex", "w-flight", "w-squawk", "w-area-min", "w-area-max", "w-orphan", "w-unknown", "w-no-radius",
            )

            // Trimmed and uppercased, the values stored are canonical only
            rows.getValue("w-hex") shouldBe watchRow(
                id = "w-hex",
                createdAt = 1000,
                note = "plane",
                notify = 1,
                filter = """{"hex":["3C65A3"]}""",
                revision = 2,
                generation = 5,
                registration = "D-AIMA",
            )
            rows.getValue("w-flight") shouldBe watchRow(
                id = "w-flight",
                createdAt = 2000,
                note = "",
                notify = 0,
                filter = """{"callsign":["DLH453"]}""",
                generation = 1,
            )
            rows.getValue("w-squawk") shouldBe watchRow(
                id = "w-squawk",
                createdAt = 3000,
                note = "emergency",
                notify = 1,
                filter = """{"squawk":["7700"]}""",
                revision = 1,
            )

            val watches = rows.mapValues { (_, row) -> Watch.from(row.toEntity()) }
            watches.getValue("w-hex").shouldBeInstanceOf<AircraftWatch>().apply {
                hex shouldBe "3C65A3"
                lastRegistration shouldBe "D-AIMA"
            }
            watches.getValue("w-flight").shouldBeInstanceOf<FlightWatch>().callsign shouldBe "DLH453"
            watches.getValue("w-squawk").shouldBeInstanceOf<SquawkWatch>().code shouldBe "7700"

            // The radius the server knows, and the Float the editors show again
            rows.getValue("w-area-min").apply {
                storedFilter() shouldBe WatchFilterCodec.StoredResult.Decoded(
                    WatchFilter(
                        area = WatchFilter.Area(50.11, 8.68, 3.333300048828125),
                        altitudeFt = WatchFilter.AltitudeBand(min = 1000),
                    )
                )
                get("filter_format") shouldBe 1L
                get("name") shouldBe "Frankfurt"
                get("note") shouldBe "home"
                get("definition_revision") shouldBe 4L
                get("local_generation") shouldBe 7L
            }
            watches.getValue("w-area-min").shouldBeInstanceOf<LocationWatch>().apply {
                label shouldBe "Frankfurt"
                latitude shouldBe 50.11
                longitude shouldBe 8.68
                radiusInMeters shouldBe 3333.3f
                minAltitudeFt shouldBe 1000
                maxAltitudeFt shouldBe null
            }
            rows.getValue("w-area-max").storedFilter() shouldBe WatchFilterCodec.StoredResult.Decoded(
                WatchFilter(
                    area = WatchFilter.Area(48.1, 11.5, 2.500699951171875),
                    altitudeFt = WatchFilter.AltitudeBand(max = 10000),
                )
            )
            watches.getValue("w-area-max").shouldBeInstanceOf<LocationWatch>().apply {
                label shouldBe "Munich"
                radiusInMeters shouldBe 2500.7f
                minAltitudeFt shouldBe null
                maxAltitudeFt shouldBe 10000
            }

            // Kept with what it had, never uploaded
            rows.getValue("w-orphan").apply {
                get("filter_format") shouldBe 0L
                get("note") shouldBe "lost"
                get("definition_revision") shouldBe 3L
                get("local_generation") shouldBe 3L
                Json.parseToJsonElement(get("filter") as String) shouldBe buildJsonObject {
                    put("type", "aircraft")
                    put("hexCode", JsonNull)
                    put("callsign", JsonNull)
                    put("code", JsonNull)
                    put("latitude", JsonNull)
                    put("longitude", JsonNull)
                    put("radius", JsonNull)
                    put("minAltitudeFt", JsonNull)
                    put("maxAltitudeFt", JsonNull)
                }
            }
            rows.getValue("w-unknown").apply {
                get("filter_format") shouldBe 0L
                Json.parseToJsonElement(get("filter") as String).let { it as kotlinx.serialization.json.JsonObject }
                    .getValue("type") shouldBe JsonPrimitive("airline")
            }
            rows.getValue("w-no-radius").apply {
                get("filter_format") shouldBe 0L
                get("name") shouldBe "Broken"
                get("notification_enabled") shouldBe 1L
                get("definition_revision") shouldBe 1L
                get("local_generation") shouldBe 2L
                Json.parseToJsonElement(get("filter") as String) shouldBe buildJsonObject {
                    put("type", "location")
                    put("hexCode", JsonNull)
                    put("callsign", JsonNull)
                    put("code", JsonNull)
                    put("latitude", 50.0)
                    put("longitude", 8.0)
                    put("radius", JsonNull)
                    put("minAltitudeFt", JsonNull)
                    put("maxAltitudeFt", 5000)
                }
            }
            listOf("w-orphan", "w-unknown", "w-no-radius").forEach { id ->
                watches.getValue(id).shouldBeInstanceOf<FilterWatch>().filter
                    .shouldBeInstanceOf<WatchFilterCodec.StoredResult.Opaque>()
            }

            V12_KEPT_TABLES.forEach { table ->
                val expected = before.getValue(table).map { it + SERVER_ADDITIONS[table].orEmpty() }
                db.query("SELECT * FROM `$table` ORDER BY 1").use { it.rows() } shouldBe expected
            }
            // The pending upload keeps its generation, a pending alert is a match
            before.getValue("watch_server_state").single { it["watch_id"] == "w-flight" }.apply {
                get("upload_state") shouldBe "pending"
                get("sent_generation") shouldBe 1L
            }
            db.query("SELECT event_kind, reason, cap_reached FROM watch_notification_outbox").use { it.rows() } shouldBe
                    listOf(mapOf("event_kind" to "matched", "reason" to null, "cap_reached" to 0L))
            db.query("SELECT count_capped FROM watch_server_rollups").use { it.rows() } shouldBe
                    listOf(mapOf("count_capped" to 0L))
        }
    }

    @Test
    fun `migrate 12 to 13 keeps an unfinished poll run's presence alerts and starts its aircraft alerts at zero`() {
        val before = writeOld(12, { db ->
            V12_SCHEMA.forEach { db.execSQL(it) }
            db.execSQL(CREATE_ROOM_MASTER)
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$V12_IDENTITY_HASH')")
            db.execSQL(
                "INSERT INTO `watch` (id, created_at, name, note, notification_enabled, channel_id, filter, filter_format, " +
                        "definition_revision, local_generation, last_registration, alert_settings, settings_generation) " +
                        "VALUES ('w-hex', 1000, NULL, 'plane', 1, NULL, '{\"hex\":[\"3C65A3\"]}', 1, 2, 5, NULL, " +
                        "'{\"aircraftEvents\":[\"matched\"]}', 1)"
            )
            db.execSQL(
                "INSERT INTO watch_server_state (watch_id, installation_id, server_watch_id, server_revision, upload_state, " +
                        "sent_generation, acked_definition_revision, status, presence, event_seq, updated_at, " +
                        "server_alert_settings, acked_settings_generation) " +
                        "VALUES ('w-hex', 'installation-a', 'server-hex', 3, 'synced', 5, 2, 'active', 'present', 9, 4600, " +
                        "'{\"aircraftEvents\":[\"matched\"]}', 1)"
            )
            db.execSQL(
                "INSERT INTO watch_server_sync (installation_id, list_revision, list_state, event_cursor, rollup_cursor, " +
                        "phase, last_poll_at, poll_run_id, poll_run_individual, updated_at) " +
                        "VALUES ('installation-a', 12, 'active', 9, 2, 'live', 4000, 'run-1', 4, 4900)"
            )
            db.execSQL(
                "INSERT INTO watch_notification_outbox (id, installation_id, kind, observed_at, summary_count, " +
                        "summary_watch_ids, created_at) " +
                        "VALUES ('summary:run-1', 'installation-a', 'summary', 4200, 3, 'w-hex', 4500)"
            )
        }) { db ->
            V12_KEPT_TABLES.associateWith { table -> db.rawQuery("SELECT * FROM `$table` ORDER BY 1", null).use { it.rows() } }
        }

        migrated(WatchDatabase.MIGRATION_12_13) { db ->
            V12_KEPT_TABLES.forEach { table ->
                val expected = before.getValue(table).map { it + V13_SERVER_ADDITIONS[table].orEmpty() }
                db.query("SELECT * FROM `$table` ORDER BY 1").use { it.rows() } shouldBe expected
            }
            db.query(
                "SELECT poll_run_id, poll_run_individual, poll_run_aircraft, poll_run_aircraft_per_watch FROM watch_server_sync"
            ).use { it.rows() } shouldBe listOf(
                mapOf(
                    "poll_run_id" to "run-1",
                    "poll_run_individual" to 4L,
                    "poll_run_aircraft" to 0L,
                    "poll_run_aircraft_per_watch" to null,
                )
            )
            db.query("SELECT aircraft_alerts_from_seq, pending_aircraft_alerts_from_seq FROM watch_server_state")
                .use { it.rows() } shouldBe
                    listOf(mapOf("aircraft_alerts_from_seq" to null, "pending_aircraft_alerts_from_seq" to null))
            db.watchRows().keys shouldBe setOf("w-hex")
        }
    }

    private fun watchRow(
        id: String,
        createdAt: Long,
        note: String,
        notify: Long,
        filter: String,
        name: String? = null,
        revision: Long = 0,
        generation: Long = 0,
        registration: String? = null,
    ) = mapOf(
        "id" to id,
        "created_at" to createdAt,
        "name" to name,
        "note" to note,
        "notification_enabled" to notify,
        "channel_id" to null,
        "filter" to filter,
        "filter_format" to 1L,
        "definition_revision" to revision,
        "local_generation" to generation,
        "last_registration" to registration,
        "alert_settings" to null,
        "settings_generation" to 0L,
    )

    private fun SupportSQLiteDatabase.watchRows(): Map<String, Map<String, Any?>> =
        query("SELECT * FROM `watch`").use { it.rows() }.associateBy { it["id"] as String }

    private fun Map<String, Any?>.storedFilter() =
        WatchFilterCodec.decodeStored(get("filter") as String, (get("filter_format") as Long).toInt())

    private fun Map<String, Any?>.toEntity() = WatchEntity(
        id = get("id") as String,
        createdAt = Instant.ofEpochMilli(get("created_at") as Long),
        name = get("name") as String?,
        note = get("note") as String,
        notificationEnabled = get("notification_enabled") == 1L,
        filter = get("filter") as String,
        filterFormat = (get("filter_format") as Long).toInt(),
        definitionRevision = get("definition_revision") as Long,
        localGeneration = get("local_generation") as Long,
        lastRegistration = get("last_registration") as String?,
    )

    private fun SupportSQLiteDatabase.count(table: String): Int =
        query("SELECT COUNT(*) FROM `$table`").use { cursor ->
            cursor.moveToFirst() shouldBe true
            cursor.getInt(0)
        }

    private fun SupportSQLiteDatabase.columnsOf(table: String): List<String> =
        query("SELECT * FROM `$table` LIMIT 0").use { it.columnNames.toList() }

    private fun SupportSQLiteDatabase.tables(): Set<String> =
        query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }

    private fun Cursor.rows(): List<Map<String, Any?>> = buildList {
        while (moveToNext()) {
            add(
                columnNames.indices.associate { index ->
                    columnNames[index] to when (getType(index)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> getLong(index)
                        Cursor.FIELD_TYPE_FLOAT -> getDouble(index)
                        else -> getString(index)
                    }
                }
            )
        }
    }

    companion object {
        private const val TEST_DB = "test-watch-db"
        private const val V3_IDENTITY_HASH = "3225db9d7db98f47ad811dd938ef7587"
        private const val V6_IDENTITY_HASH = "ee67f457dbf58f9800697d7194c0186f"
        private const val V8_IDENTITY_HASH = "f087fd37c6800d077203e4dc6a2cf3b2"
        private const val V9_IDENTITY_HASH = "93292f23f7372e952431ddcee1487061"
        private const val V10_IDENTITY_HASH = "a961cb432ad4a89777f17de67f08601f"
        private const val V11_IDENTITY_HASH = "d22fa2a848eaaf4486ac247fd02c0156"
        private const val V12_IDENTITY_HASH = "ff24cb452a2c285c158069a1b7031e1b"

        private val ALL_MIGRATIONS = arrayOf(
            WatchDatabase.MIGRATION_1_2,
            WatchDatabase.MIGRATION_2_3,
            WatchDatabase.MIGRATION_3_4,
            WatchDatabase.MIGRATION_4_5,
            WatchDatabase.MIGRATION_5_6,
            WatchDatabase.MIGRATION_6_7,
            WatchDatabase.MIGRATION_7_8,
            WatchDatabase.MIGRATION_8_9,
            WatchDatabase.MIGRATION_9_10,
            WatchDatabase.MIGRATION_10_11,
            WatchDatabase.MIGRATION_11_12,
            WatchDatabase.MIGRATION_12_13,
        )

        private val DROPPED_BASE_COLUMNS = listOf("priority", "enabled", "paused_over_limit")
        private val NO_CALLSIGNS = mapOf(
            "watch_server_state" to mapOf("last_seen_callsign" to null),
            "watch_server_rollups" to mapOf("last_seen_callsign" to null),
            "watch_notification_outbox" to mapOf("callsign" to null),
        )
        private val NO_AIRCRAFT = mapOf("watch_notification_outbox" to mapOf("aircraft" to null))
        private val V12_SERVER_ADDITIONS = mapOf(
            "watch_server_state" to listOf(
                "breadth_state", "breadth_cause", "breadth_candidates", "breadth_candidate_limit", "breadth_day",
                "breadth_hours_over_limit", "breadth_too_broad_hours", "breadth_match_limit", "server_alert_settings",
                "sent_alert_settings", "sent_settings_generation", "acked_settings_generation", "upload_blocked_at",
                "settings_blocked_at",
            ).associateWith { null },
            "watch_notification_outbox" to mapOf("event_kind" to "matched", "reason" to null, "cap_reached" to 0L),
            "watch_server_rollups" to mapOf("count_capped" to 0L),
        )
        private val V13_SERVER_ADDITIONS = mapOf(
            "watch_server_state" to mapOf("aircraft_alerts_from_seq" to null, "pending_aircraft_alerts_from_seq" to null),
            "watch_server_sync" to mapOf("poll_run_aircraft" to 0L, "poll_run_aircraft_per_watch" to null),
        )

        /** What the migrations from v11 on add to a kept server row. */
        private val SERVER_ADDITIONS = (V12_SERVER_ADDITIONS.keys + V13_SERVER_ADDITIONS.keys).associateWith { table ->
            V12_SERVER_ADDITIONS[table].orEmpty() + V13_SERVER_ADDITIONS[table].orEmpty()
        }
        private val V12_WATCH_COLUMNS = listOf(
            "id", "created_at", "name", "note", "notification_enabled", "channel_id", "filter", "filter_format",
            "definition_revision", "local_generation", "last_registration", "alert_settings", "settings_generation",
        )
        private val DROPPED_SERVER_STATE_COLUMNS = listOf("server_priority", "server_enabled", "acked_generation")

        private val LEGACY_TABLES = listOf("watch_checks", "watch_history_hours", "watch_history_sync", "watch_history_applied")
        private val DROPPED_CHECK_COLUMNS = listOf("last_check_at", "last_check_outcome", "last_check_reason")
        private val V11_WATCH_TABLES = listOf("watch_base", "watch_aircraft", "watch_flight", "watch_squawk", "watch_location")
        private val KEPT_SERVER_TABLES = listOf("watch_server_state", "watch_notification_outbox", "watch_server_rollups")
        private val V12_KEPT_TABLES = KEPT_SERVER_TABLES + listOf("watch_server_tombstones", "watch_server_sync")

        private val SERVER_TABLES = listOf(
            "watch_server_state",
            "watch_server_tombstones",
            "watch_server_sync",
            "watch_server_events",
            "watch_notification_outbox",
            "watch_server_rollups",
        )

        /** As Room created it, copied from schemas/.../WatchRoomDb/12.json. */
        private val V12_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `watch` (`id` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `name` TEXT, `note` TEXT NOT NULL, `notification_enabled` INTEGER NOT NULL, `channel_id` TEXT, `filter` TEXT NOT NULL, `filter_format` INTEGER NOT NULL, `definition_revision` INTEGER NOT NULL DEFAULT 0, `local_generation` INTEGER NOT NULL DEFAULT 0, `last_registration` TEXT, `alert_settings` TEXT, `settings_generation` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_state` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `server_watch_id` TEXT, `server_revision` INTEGER, `upload_state` TEXT NOT NULL, `sent_generation` INTEGER, `acked_definition_revision` INTEGER, `status` TEXT, `pause_reason` TEXT, `presence` TEXT, `event_seq` INTEGER NOT NULL DEFAULT 0, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `last_seen_callsign` TEXT, `backfill` TEXT, `last_match_seq` INTEGER, `last_match_at` INTEGER, `last_match_aircraft_ids` TEXT, `last_match_total` INTEGER, `updated_at` INTEGER NOT NULL, `breadth_state` TEXT, `breadth_cause` TEXT, `breadth_candidates` INTEGER, `breadth_candidate_limit` INTEGER, `breadth_day` INTEGER, `breadth_hours_over_limit` INTEGER, `breadth_too_broad_hours` INTEGER, `breadth_match_limit` INTEGER, `server_alert_settings` TEXT, `sent_alert_settings` TEXT, `sent_settings_generation` INTEGER, `acked_settings_generation` INTEGER, `upload_blocked_at` INTEGER, `settings_blocked_at` INTEGER, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_tombstones` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `deleted_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_sync` (`installation_id` TEXT NOT NULL, `list_revision` INTEGER, `list_state` TEXT, `event_cursor` INTEGER, `rollup_cursor` INTEGER, `phase` TEXT NOT NULL, `last_poll_at` INTEGER, `uploads_not_before` INTEGER, `events_not_before` INTEGER, `rollups_not_before` INTEGER, `poll_run_id` TEXT, `poll_run_individual` INTEGER NOT NULL DEFAULT 0, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`installation_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_events` (`seq` INTEGER NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `observed_at` INTEGER NOT NULL, `server_watch_id` TEXT, `watch_id` TEXT, `revision` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `gap_from` INTEGER, `gap_until` INTEGER, `received_at` INTEGER NOT NULL, PRIMARY KEY(`seq`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_observed_at` ON `watch_server_events` (`observed_at`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_server_watch_id_revision` ON `watch_server_events` (`server_watch_id`, `revision`)",
            "CREATE TABLE IF NOT EXISTS `watch_notification_outbox` (`id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `watch_id` TEXT, `event_seq` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `observed_at` INTEGER, `callsign` TEXT, `summary_count` INTEGER NOT NULL DEFAULT 0, `summary_watch_ids` TEXT, `created_at` INTEGER NOT NULL, `aircraft` TEXT, `event_kind` TEXT NOT NULL DEFAULT 'matched', `reason` TEXT, `cap_reached` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_rollups` (`server_watch_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, `hour` INTEGER NOT NULL, `source` TEXT NOT NULL, `watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `evaluation_basis` TEXT NOT NULL, `aircraft_count` INTEGER NOT NULL, `coverage` TEXT NOT NULL, `covered_minutes` INTEGER, `is_final` INTEGER NOT NULL, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `last_seen_callsign` TEXT, `count_capped` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`server_watch_id`, `revision`, `hour`, `source`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_watch_id_hour` ON `watch_server_rollups` (`watch_id`, `hour`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_hour` ON `watch_server_rollups` (`hour`)",
        )

        /** As Room created it, copied from schemas/.../WatchRoomDb/11.json. */
        private val V11_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `watch_base` (`id` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `type` TEXT NOT NULL, `notification_enabled` INTEGER NOT NULL, `user_note` TEXT NOT NULL, `location_latitude` REAL, `location_longitude` REAL, `location_radius` REAL, `location_min_altitude_ft` INTEGER, `location_max_altitude_ft` INTEGER, `definition_revision` INTEGER NOT NULL DEFAULT 0, `local_generation` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_flight` (`id` TEXT NOT NULL, `callsign` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_squawk` (`id` TEXT NOT NULL, `code` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_aircraft` (`id` TEXT NOT NULL, `hex_code` TEXT NOT NULL, `last_registration` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_location` (`id` TEXT NOT NULL, `label` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_server_state` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `server_watch_id` TEXT, `server_revision` INTEGER, `upload_state` TEXT NOT NULL, `sent_generation` INTEGER, `acked_definition_revision` INTEGER, `status` TEXT, `pause_reason` TEXT, `presence` TEXT, `event_seq` INTEGER NOT NULL DEFAULT 0, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `last_seen_callsign` TEXT, `backfill` TEXT, `last_match_seq` INTEGER, `last_match_at` INTEGER, `last_match_aircraft_ids` TEXT, `last_match_total` INTEGER, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_tombstones` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `deleted_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_sync` (`installation_id` TEXT NOT NULL, `list_revision` INTEGER, `list_state` TEXT, `event_cursor` INTEGER, `rollup_cursor` INTEGER, `phase` TEXT NOT NULL, `last_poll_at` INTEGER, `uploads_not_before` INTEGER, `events_not_before` INTEGER, `rollups_not_before` INTEGER, `poll_run_id` TEXT, `poll_run_individual` INTEGER NOT NULL DEFAULT 0, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`installation_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_events` (`seq` INTEGER NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `observed_at` INTEGER NOT NULL, `server_watch_id` TEXT, `watch_id` TEXT, `revision` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `gap_from` INTEGER, `gap_until` INTEGER, `received_at` INTEGER NOT NULL, PRIMARY KEY(`seq`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_observed_at` ON `watch_server_events` (`observed_at`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_server_watch_id_revision` ON `watch_server_events` (`server_watch_id`, `revision`)",
            "CREATE TABLE IF NOT EXISTS `watch_notification_outbox` (`id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `watch_id` TEXT, `event_seq` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `observed_at` INTEGER, `callsign` TEXT, `summary_count` INTEGER NOT NULL DEFAULT 0, `summary_watch_ids` TEXT, `created_at` INTEGER NOT NULL, `aircraft` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_rollups` (`server_watch_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, `hour` INTEGER NOT NULL, `source` TEXT NOT NULL, `watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `evaluation_basis` TEXT NOT NULL, `aircraft_count` INTEGER NOT NULL, `coverage` TEXT NOT NULL, `covered_minutes` INTEGER, `is_final` INTEGER NOT NULL, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `last_seen_callsign` TEXT, PRIMARY KEY(`server_watch_id`, `revision`, `hour`, `source`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_watch_id_hour` ON `watch_server_rollups` (`watch_id`, `hour`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_hour` ON `watch_server_rollups` (`hour`)",
        )

        /** As Room created it, copied from schemas/.../WatchRoomDb/6.json. */
        private val V6_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `watch_base` (`id` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `type` TEXT NOT NULL, `notification_enabled` INTEGER NOT NULL, `user_note` TEXT NOT NULL, `location_latitude` REAL, `location_longitude` REAL, `location_radius` REAL, `last_check_at` INTEGER, `last_check_outcome` TEXT, `last_check_reason` TEXT, `definition_revision` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_flight` (`id` TEXT NOT NULL, `callsign` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_squawk` (`id` TEXT NOT NULL, `code` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_aircraft` (`id` TEXT NOT NULL, `hex_code` TEXT NOT NULL, `last_registration` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_location` (`id` TEXT NOT NULL, `label` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_checks` (`id` TEXT NOT NULL, `checked_at` INTEGER NOT NULL, `watch_id` TEXT NOT NULL, `aircraft_count` INTEGER NOT NULL, `seen_hexes` TEXT, `operation_id` TEXT, PRIMARY KEY(`id`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_checks_watch_id_checked_at` ON `watch_checks` (`watch_id`, `checked_at`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_checks_checked_at` ON `watch_checks` (`checked_at`)",
            "CREATE TABLE IF NOT EXISTS `watch_history_hours` (`watch_id` TEXT NOT NULL, `hour` INTEGER NOT NULL, `aircraft_count` INTEGER NOT NULL, `coverage` TEXT NOT NULL, `is_final` INTEGER NOT NULL, PRIMARY KEY(`watch_id`, `hour`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_history_hours_hour` ON `watch_history_hours` (`hour`)",
            "CREATE TABLE IF NOT EXISTS `watch_history_sync` (`watch_id` TEXT NOT NULL, `definition_revision` INTEGER NOT NULL, `window_from` INTEGER, `window_until` INTEGER, `cursor_json` TEXT, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `evaluation_basis` TEXT, `restricted_tier` TEXT, `next_eligible_at` INTEGER NOT NULL, `backoff_step` INTEGER NOT NULL, `last_pass_at` INTEGER, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_history_applied` (`operation_id` TEXT NOT NULL, `applied_at` INTEGER NOT NULL, PRIMARY KEY(`operation_id`))",
        )

        /** As Room created it, copied from schemas/.../WatchRoomDb/8.json. */
        private val V8_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `watch_base` (`id` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `type` TEXT NOT NULL, `notification_enabled` INTEGER NOT NULL, `user_note` TEXT NOT NULL, `location_latitude` REAL, `location_longitude` REAL, `location_radius` REAL, `last_check_at` INTEGER, `last_check_outcome` TEXT, `last_check_reason` TEXT, `definition_revision` INTEGER NOT NULL DEFAULT 0, `local_generation` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_flight` (`id` TEXT NOT NULL, `callsign` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_squawk` (`id` TEXT NOT NULL, `code` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_aircraft` (`id` TEXT NOT NULL, `hex_code` TEXT NOT NULL, `last_registration` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_location` (`id` TEXT NOT NULL, `label` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_checks` (`id` TEXT NOT NULL, `checked_at` INTEGER NOT NULL, `watch_id` TEXT NOT NULL, `aircraft_count` INTEGER NOT NULL, `seen_hexes` TEXT, `operation_id` TEXT, `imported` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_checks_watch_id_checked_at` ON `watch_checks` (`watch_id`, `checked_at`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_checks_checked_at` ON `watch_checks` (`checked_at`)",
            "CREATE TABLE IF NOT EXISTS `watch_history_hours` (`watch_id` TEXT NOT NULL, `hour` INTEGER NOT NULL, `aircraft_count` INTEGER NOT NULL, `coverage` TEXT NOT NULL, `is_final` INTEGER NOT NULL, PRIMARY KEY(`watch_id`, `hour`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_history_hours_hour` ON `watch_history_hours` (`hour`)",
            "CREATE TABLE IF NOT EXISTS `watch_history_sync` (`watch_id` TEXT NOT NULL, `definition_revision` INTEGER NOT NULL, `window_from` INTEGER, `window_until` INTEGER, `cursor_json` TEXT, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `evaluation_basis` TEXT, `restricted_tier` TEXT, `next_eligible_at` INTEGER NOT NULL, `backoff_step` INTEGER NOT NULL, `last_pass_at` INTEGER, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_history_applied` (`operation_id` TEXT NOT NULL, `applied_at` INTEGER NOT NULL, PRIMARY KEY(`operation_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_state` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `server_watch_id` TEXT, `server_revision` INTEGER, `upload_state` TEXT NOT NULL, `sent_generation` INTEGER, `acked_definition_revision` INTEGER, `status` TEXT, `pause_reason` TEXT, `presence` TEXT, `event_seq` INTEGER NOT NULL DEFAULT 0, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `backfill` TEXT, `last_match_seq` INTEGER, `last_match_at` INTEGER, `last_match_aircraft_ids` TEXT, `last_match_total` INTEGER, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_tombstones` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `deleted_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_sync` (`installation_id` TEXT NOT NULL, `list_revision` INTEGER, `list_state` TEXT, `event_cursor` INTEGER, `rollup_cursor` INTEGER, `phase` TEXT NOT NULL, `last_poll_at` INTEGER, `uploads_not_before` INTEGER, `events_not_before` INTEGER, `rollups_not_before` INTEGER, `poll_run_id` TEXT, `poll_run_individual` INTEGER NOT NULL DEFAULT 0, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`installation_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_events` (`seq` INTEGER NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `observed_at` INTEGER NOT NULL, `server_watch_id` TEXT, `watch_id` TEXT, `revision` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `gap_from` INTEGER, `gap_until` INTEGER, `received_at` INTEGER NOT NULL, PRIMARY KEY(`seq`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_observed_at` ON `watch_server_events` (`observed_at`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_server_watch_id_revision` ON `watch_server_events` (`server_watch_id`, `revision`)",
            "CREATE TABLE IF NOT EXISTS `watch_notification_outbox` (`id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `watch_id` TEXT, `event_seq` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `observed_at` INTEGER, `summary_count` INTEGER NOT NULL DEFAULT 0, `summary_watch_ids` TEXT, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_rollups` (`server_watch_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, `hour` INTEGER NOT NULL, `source` TEXT NOT NULL, `watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `evaluation_basis` TEXT NOT NULL, `aircraft_count` INTEGER NOT NULL, `coverage` TEXT NOT NULL, `covered_minutes` INTEGER, `is_final` INTEGER NOT NULL, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, PRIMARY KEY(`server_watch_id`, `revision`, `hour`, `source`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_watch_id_hour` ON `watch_server_rollups` (`watch_id`, `hour`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_hour` ON `watch_server_rollups` (`hour`)",
        )

        /** As Room created it, copied from schemas/.../WatchRoomDb/9.json. */
        private val V9_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `watch_base` (`id` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `type` TEXT NOT NULL, `notification_enabled` INTEGER NOT NULL, `user_note` TEXT NOT NULL, `location_latitude` REAL, `location_longitude` REAL, `location_radius` REAL, `location_min_altitude_ft` INTEGER, `location_max_altitude_ft` INTEGER, `definition_revision` INTEGER NOT NULL DEFAULT 0, `local_generation` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_flight` (`id` TEXT NOT NULL, `callsign` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_squawk` (`id` TEXT NOT NULL, `code` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_aircraft` (`id` TEXT NOT NULL, `hex_code` TEXT NOT NULL, `last_registration` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_location` (`id` TEXT NOT NULL, `label` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_server_state` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `server_watch_id` TEXT, `server_revision` INTEGER, `upload_state` TEXT NOT NULL, `sent_generation` INTEGER, `acked_definition_revision` INTEGER, `status` TEXT, `pause_reason` TEXT, `presence` TEXT, `event_seq` INTEGER NOT NULL DEFAULT 0, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `backfill` TEXT, `last_match_seq` INTEGER, `last_match_at` INTEGER, `last_match_aircraft_ids` TEXT, `last_match_total` INTEGER, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_tombstones` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `deleted_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_sync` (`installation_id` TEXT NOT NULL, `list_revision` INTEGER, `list_state` TEXT, `event_cursor` INTEGER, `rollup_cursor` INTEGER, `phase` TEXT NOT NULL, `last_poll_at` INTEGER, `uploads_not_before` INTEGER, `events_not_before` INTEGER, `rollups_not_before` INTEGER, `poll_run_id` TEXT, `poll_run_individual` INTEGER NOT NULL DEFAULT 0, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`installation_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_events` (`seq` INTEGER NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `observed_at` INTEGER NOT NULL, `server_watch_id` TEXT, `watch_id` TEXT, `revision` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `gap_from` INTEGER, `gap_until` INTEGER, `received_at` INTEGER NOT NULL, PRIMARY KEY(`seq`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_observed_at` ON `watch_server_events` (`observed_at`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_server_watch_id_revision` ON `watch_server_events` (`server_watch_id`, `revision`)",
            "CREATE TABLE IF NOT EXISTS `watch_notification_outbox` (`id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `watch_id` TEXT, `event_seq` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `observed_at` INTEGER, `summary_count` INTEGER NOT NULL DEFAULT 0, `summary_watch_ids` TEXT, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_rollups` (`server_watch_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, `hour` INTEGER NOT NULL, `source` TEXT NOT NULL, `watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `evaluation_basis` TEXT NOT NULL, `aircraft_count` INTEGER NOT NULL, `coverage` TEXT NOT NULL, `covered_minutes` INTEGER, `is_final` INTEGER NOT NULL, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, PRIMARY KEY(`server_watch_id`, `revision`, `hour`, `source`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_watch_id_hour` ON `watch_server_rollups` (`watch_id`, `hour`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_hour` ON `watch_server_rollups` (`hour`)",
        )

        /** As Room created it, copied from schemas/.../WatchRoomDb/10.json. */
        private val V10_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `watch_base` (`id` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `type` TEXT NOT NULL, `notification_enabled` INTEGER NOT NULL, `user_note` TEXT NOT NULL, `location_latitude` REAL, `location_longitude` REAL, `location_radius` REAL, `location_min_altitude_ft` INTEGER, `location_max_altitude_ft` INTEGER, `definition_revision` INTEGER NOT NULL DEFAULT 0, `local_generation` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_flight` (`id` TEXT NOT NULL, `callsign` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_squawk` (`id` TEXT NOT NULL, `code` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_aircraft` (`id` TEXT NOT NULL, `hex_code` TEXT NOT NULL, `last_registration` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_location` (`id` TEXT NOT NULL, `label` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_server_state` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `server_watch_id` TEXT, `server_revision` INTEGER, `upload_state` TEXT NOT NULL, `sent_generation` INTEGER, `acked_definition_revision` INTEGER, `status` TEXT, `pause_reason` TEXT, `presence` TEXT, `event_seq` INTEGER NOT NULL DEFAULT 0, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `last_seen_callsign` TEXT, `backfill` TEXT, `last_match_seq` INTEGER, `last_match_at` INTEGER, `last_match_aircraft_ids` TEXT, `last_match_total` INTEGER, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_tombstones` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `deleted_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_sync` (`installation_id` TEXT NOT NULL, `list_revision` INTEGER, `list_state` TEXT, `event_cursor` INTEGER, `rollup_cursor` INTEGER, `phase` TEXT NOT NULL, `last_poll_at` INTEGER, `uploads_not_before` INTEGER, `events_not_before` INTEGER, `rollups_not_before` INTEGER, `poll_run_id` TEXT, `poll_run_individual` INTEGER NOT NULL DEFAULT 0, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`installation_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_events` (`seq` INTEGER NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `observed_at` INTEGER NOT NULL, `server_watch_id` TEXT, `watch_id` TEXT, `revision` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `gap_from` INTEGER, `gap_until` INTEGER, `received_at` INTEGER NOT NULL, PRIMARY KEY(`seq`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_observed_at` ON `watch_server_events` (`observed_at`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_server_watch_id_revision` ON `watch_server_events` (`server_watch_id`, `revision`)",
            "CREATE TABLE IF NOT EXISTS `watch_notification_outbox` (`id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `watch_id` TEXT, `event_seq` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `observed_at` INTEGER, `callsign` TEXT, `summary_count` INTEGER NOT NULL DEFAULT 0, `summary_watch_ids` TEXT, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_rollups` (`server_watch_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, `hour` INTEGER NOT NULL, `source` TEXT NOT NULL, `watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `evaluation_basis` TEXT NOT NULL, `aircraft_count` INTEGER NOT NULL, `coverage` TEXT NOT NULL, `covered_minutes` INTEGER, `is_final` INTEGER NOT NULL, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `last_seen_callsign` TEXT, PRIMARY KEY(`server_watch_id`, `revision`, `hour`, `source`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_watch_id_hour` ON `watch_server_rollups` (`watch_id`, `hour`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_hour` ON `watch_server_rollups` (`hour`)",
        )

        private const val CREATE_ROOM_MASTER = """
            CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)
        """

        private const val V3_CREATE_WATCH_BASE = """
            CREATE TABLE IF NOT EXISTS `watch_base` (
                `id` TEXT NOT NULL,
                `created_at` INTEGER NOT NULL,
                `type` TEXT NOT NULL,
                `notification_enabled` INTEGER NOT NULL,
                `user_note` TEXT NOT NULL,
                `location_latitude` REAL,
                `location_longitude` REAL,
                `location_radius` REAL,
                PRIMARY KEY(`id`)
            )
        """

        private const val V3_CREATE_WATCH_AIRCRAFT = """
            CREATE TABLE IF NOT EXISTS `watch_aircraft` (
                `id` TEXT NOT NULL,
                `hex_code` TEXT NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """

        private const val V3_CREATE_WATCH_FLIGHT = """
            CREATE TABLE IF NOT EXISTS `watch_flight` (
                `id` TEXT NOT NULL,
                `callsign` TEXT NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """

        private const val V3_CREATE_WATCH_SQUAWK = """
            CREATE TABLE IF NOT EXISTS `watch_squawk` (
                `id` TEXT NOT NULL,
                `code` TEXT NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """

        private const val V3_CREATE_WATCH_LOCATION = """
            CREATE TABLE IF NOT EXISTS `watch_location` (
                `id` TEXT NOT NULL,
                `label` TEXT NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """

        private const val V3_CREATE_WATCH_CHECKS = """
            CREATE TABLE IF NOT EXISTS `watch_checks` (
                `id` TEXT NOT NULL,
                `checked_at` INTEGER NOT NULL,
                `watch_id` TEXT NOT NULL,
                `aircraft_count` INTEGER NOT NULL,
                `seen_hexes` TEXT,
                PRIMARY KEY(`id`)
            )
        """
    }
}
