package eu.darken.apl.backup.core

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.common.serialization.SerializationModule
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.Allowance
import eu.darken.apl.server.api.RequestLimits
import eu.darken.apl.server.api.RequestRate
import eu.darken.apl.server.api.TierPolicy
import eu.darken.apl.server.api.Usage
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.db.types.LegacyWatchTypes
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.decodedFilter
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.server.WatchListSyncScheduler
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.Watch
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import testhelper.coroutine.TestDispatcherProvider
import testhelper.watch.filterWatchRow
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class BackupVersionRoundTripTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val json = SerializationModule().json()
    private val accessState = MutableStateFlow<AccessState?>(null)
    private val accessRepo = mockk<AccessRepo>(relaxed = true).apply {
        every { state } returns accessState
    }

    private lateinit var db: WatchDatabase
    private lateinit var repo: BackupRepo

    @Before
    fun setup() {
        context.deleteDatabase("watch")
        db = WatchDatabase(context)
        repo = BackupRepo(
            context = context,
            watchDatabase = db,
            feederSettings = mockk(relaxed = true),
            json = json,
            dispatcherProvider = TestDispatcherProvider(),
            serverMode = WatchServerMode(accessRepo, db),
            syncScheduler = mockk<WatchListSyncScheduler>(relaxed = true),
        )
        accessState.value = access()
    }

    @After
    fun teardown() {
        context.deleteDatabase("watch")
    }

    private suspend fun insert(row: WatchEntity): Watch = db.importing { insert(row) }

    private suspend fun legacyWatches(bandOnLocation: Boolean) {
        insert(
            WatchEntity.legacy(
                LegacyWatchTypes.aircraft("3C65A3"),
                id = "a",
                createdAt = AT,
                note = "Favourite",
                notificationEnabled = true,
                lastRegistration = "D-AIBL",
            )
        )
        insert(WatchEntity.legacy(LegacyWatchTypes.flight("DLH123"), id = "b", createdAt = AT.plusSeconds(1)))
        insert(WatchEntity.legacy(LegacyWatchTypes.squawk("7700"), id = "c", createdAt = AT.plusSeconds(2)))
        val band = if (bandOnLocation) 1_000 to 10_000 else null to null
        insert(
            WatchEntity.legacy(
                LegacyWatchTypes.location(52.52, 13.405, 5000f, band.first, band.second),
                id = "d",
                createdAt = AT.plusSeconds(3),
                name = "Berlin",
            )
        )
    }

    @Test
    fun `legacy watches are written in version 1, byte for byte as before`() = runBlocking<Unit> {
        legacyWatches(bandOnLocation = false)

        val text = exportedText(export())

        text shouldStartWith """{"version":1,"createdAt":""""
        text.substringAfter(""","watches":""") shouldBe """{"items":[""" +
            """{"type":"aircraft","createdAt":"2026-10-13T10:00:00Z","notificationEnabled":true,"userNote":"Favourite",""" +
            """"hexCode":"3C65A3","lastRegistration":"D-AIBL"},""" +
            """{"type":"flight","createdAt":"2026-10-13T10:00:01Z","notificationEnabled":false,"userNote":"",""" +
            """"callsign":"DLH123"},""" +
            """{"type":"squawk","createdAt":"2026-10-13T10:00:02Z","notificationEnabled":false,"userNote":"",""" +
            """"squawkCode":"7700"},""" +
            """{"type":"location","createdAt":"2026-10-13T10:00:03Z","notificationEnabled":false,"userNote":"",""" +
            """"locationLabel":"Berlin","latitude":52.52,"longitude":13.405,"radiusInMeters":5000.0}""" +
            """],"checks":[]}}"""
    }

    @Test
    fun `legacy watches with an altitude band are written in version 2, byte for byte as before`() = runBlocking<Unit> {
        legacyWatches(bandOnLocation = true)

        val text = exportedText(export())

        text shouldStartWith """{"version":2,"createdAt":""""
        text.substringAfter(""","watches":""") shouldBe """{"items":[""" +
            """{"type":"aircraft","createdAt":"2026-10-13T10:00:00Z","notificationEnabled":true,"userNote":"Favourite",""" +
            """"hexCode":"3C65A3","lastRegistration":"D-AIBL"},""" +
            """{"type":"flight","createdAt":"2026-10-13T10:00:01Z","notificationEnabled":false,"userNote":"",""" +
            """"callsign":"DLH123"},""" +
            """{"type":"squawk","createdAt":"2026-10-13T10:00:02Z","notificationEnabled":false,"userNote":"",""" +
            """"squawkCode":"7700"},""" +
            """{"type":"location","createdAt":"2026-10-13T10:00:03Z","notificationEnabled":false,"userNote":"",""" +
            """"locationLabel":"Berlin","latitude":52.52,"longitude":13.405,"radiusInMeters":5000.0,""" +
            """"minAltitudeFt":1000,"maxAltitudeFt":10000}""" +
            """],"checks":[]}}"""
    }

    @Test
    fun `a filter watch makes it version 3, written as a filter item next to the legacy items`() = runBlocking<Unit> {
        insert(WatchEntity.legacy(LegacyWatchTypes.aircraft("3C65A3"), id = "a", createdAt = AT))
        insert(
            filterWatchRow(
                id = "b",
                createdAt = AT.plusSeconds(1),
                note = "Military emergencies",
                notificationEnabled = true,
            )
        )

        val text = exportedText(export())

        text shouldStartWith """{"version":3,"createdAt":""""
        text.substringAfter(""","watches":""") shouldBe """{"items":[""" +
            """{"type":"aircraft","createdAt":"2026-10-13T10:00:00Z","notificationEnabled":false,"userNote":"",""" +
            """"hexCode":"3C65A3"},""" +
            """{"type":"filter","createdAt":"2026-10-13T10:00:01Z","notificationEnabled":true,""" +
            """"userNote":"Military emergencies","filter":{"squawk":["7700"],"military":true}}""" +
            """],"checks":[]}}"""
    }

    @Test
    fun `a name on a watch other than a location makes it version 3, on the legacy item`() = runBlocking<Unit> {
        insert(WatchEntity.legacy(LegacyWatchTypes.aircraft("3C65A3"), createdAt = AT, name = "Lufthansa"))

        exportedJson(export()).apply {
            getValue("version").jsonPrimitive.int shouldBe 3
            items().single().apply {
                getValue("type").jsonPrimitive.content shouldBe "aircraft"
                getValue("name").jsonPrimitive.content shouldBe "Lufthansa"
                keys shouldNotContain "filter"
                keys shouldNotContain "alertSettings"
            }
        }
    }

    @Test
    fun `a location watch keeps its name in the label, default alert settings are not written`() = runBlocking<Unit> {
        insert(
            WatchEntity.legacy(
                LegacyWatchTypes.location(52.52, 13.405, 5000f, null, null),
                createdAt = AT,
                name = "Berlin",
                alertSettings = NO_EVENTS,
            )
        )
        insert(WatchEntity.legacy(LegacyWatchTypes.aircraft("3C65A3"), createdAt = AT, alertSettings = MATCHED))

        exportedJson(export()).apply {
            getValue("version").jsonPrimitive.int shouldBe 3
            items().single { it.getValue("type").jsonPrimitive.content == "location" }.apply {
                getValue("locationLabel").jsonPrimitive.content shouldBe "Berlin"
                keys shouldNotContain "name"
                keys shouldNotContain "alertSettings"
            }
        }
    }

    @Test
    fun `an exported version 3 backup restores every watch as it was, oldest first`() = runBlocking<Unit> {
        insert(
            WatchEntity.legacy(
                LegacyWatchTypes.aircraft("3C65A3"),
                id = "a",
                createdAt = AT.plusSeconds(4),
                note = "Favourite",
                notificationEnabled = true,
                lastRegistration = "D-AIBL",
                alertSettings = MATCHED,
                settingsGeneration = 3,
            )
        )
        insert(WatchEntity.legacy(LegacyWatchTypes.flight("DLH123"), id = "b", createdAt = AT, name = "Frankfurt shuttle"))
        insert(
            WatchEntity(
                id = "c",
                createdAt = AT.plusSeconds(2),
                name = "Home",
                notificationEnabled = true,
                filter = """{"area":{"latitude":50.03,"longitude":8.57,"radiusKm":3.3333}}""",
                filterFormat = 1,
            )
        )
        insert(
            filterWatchRow(id = "d", createdAt = AT.plusSeconds(1), note = "Military emergencies").copy(
                name = "Military",
                alertSettings = LEFT_MATCHED,
                settingsGeneration = 2,
            )
        )
        insert(WatchEntity.legacy(LegacyWatchTypes.squawk("7600"), id = "e", createdAt = AT.plusSeconds(3)))
        val before = db.snapshot().map { it.content() }.toSet()

        val archive = export()

        exportedJson(archive).apply {
            getValue("version").jsonPrimitive.int shouldBe 3
            items().map { it.getValue("type").jsonPrimitive.content } shouldBe
                listOf("aircraft", "flight", "filter", "filter", "squawk")
        }
        db.deleteBatch(db.snapshot().map { it.id }.toSet())

        val result = restoreArchive(archive)

        result.watchesImported shouldBe 5
        result.watchesFailed shouldBe 0
        val restored = db.snapshot()
        restored.map { it.content() }.toSet() shouldBe before
        restored.associate { it.decodedFilter!!.let(WatchFilterCodec::encodeCanonical) to it.settingsGeneration } shouldBe mapOf(
            """{"hex":["3C65A3"]}""" to 1L,
            """{"callsign":["DLH123"]}""" to 0L,
            """{"area":{"latitude":50.03,"longitude":8.57,"radiusKm":3.3333}}""" to 0L,
            """{"squawk":["7700"],"military":true}""" to 1L,
            """{"squawk":["7600"]}""" to 0L,
        )
        restored.single { it is LocationWatch }.shouldBeInstanceOf<LocationWatch>().decodedFilter!!.area!!.radiusKm shouldBe 3.3333
        val createdAtById = restored.associate { it.id to it.addedAt }
        insertionOrder().map { createdAtById.getValue(it) } shouldBe (0L..4L).map { AT.plusSeconds(it) }
    }

    @Test
    fun `a malformed item in a version 3 backup fails alone`() = runBlocking<Unit> {
        val archive = archiveOf(
            """{"type":"aircraft","createdAt":"2026-10-13T10:00:00Z","hexCode":"3C65A3"}""",
            // Not a list of values
            """{"type":"filter","createdAt":"2026-10-13T10:00:01Z","filter":{"hex":"3C65A4"}}""",
            """{"type":"filter","createdAt":"2026-10-13T10:00:02Z","filter":{"squawk":["7700"],"military":true}}""",
            // Not the wire spelling
            """{"type":"aircraft","createdAt":"2026-10-13T10:00:03Z","hexCode":"3C65A5","alertSettings":{"aircraftEvents":["Matched"]}}""",
            """{"type":"squawk","createdAt":"2026-10-13T10:00:04Z","squawkCode":"7600"}""",
        )

        val result = restoreArchive(archive)

        result.watchesImported shouldBe 3
        result.watchesFailed shouldBe 2
        db.snapshot().map { WatchFilterCodec.encodeCanonical(it.decodedFilter!!) }.toSet() shouldBe setOf(
            """{"hex":["3C65A3"]}""",
            """{"squawk":["7700"],"military":true}""",
            """{"squawk":["7600"]}""",
        )
    }

    @Test
    fun `an item's filter wins over its legacy fields, also when the filter is invalid`() = runBlocking<Unit> {
        val archive = archiveOf(
            """{"type":"aircraft","createdAt":"2026-10-13T10:00:00Z","hexCode":"3C65A3",""" +
                """"filter":{"hex":["3C65A4"],"squawk":["7700"]}}""",
            // Structurally a filter, but no hex code
            """{"type":"aircraft","createdAt":"2026-10-13T10:00:01Z","hexCode":"3C65A5","filter":{"hex":["ZZZZZZ"]}}""",
            """{"type":"squawk","createdAt":"2026-10-13T10:00:02Z","squawkCode":"7600"}""",
        )

        val result = restoreArchive(archive)

        result.watchesImported shouldBe 2
        result.watchesFailed shouldBe 1
        val stored = db.snapshot().map { it.decodedFilter }
        stored.toSet() shouldBe setOf(
            WatchFilter(hex = listOf("3C65A4"), squawk = listOf("7700")),
            WatchFilter(squawk = listOf("7600")),
        )
        stored shouldNotContain WatchFilter(hex = listOf("3C65A3"))
        stored shouldNotContain WatchFilter(hex = listOf("3C65A5"))
    }

    @Test
    fun `a filter item is the same watch as a stored or archived one of the same filter`() = runBlocking<Unit> {
        db.createAircraft("3C65A3", "")
        val archive = archiveOf(
            """{"type":"filter","createdAt":"2026-10-13T10:00:00Z","filter":{"hex":["3c65a3"]}}""",
            """{"type":"squawk","createdAt":"2026-10-13T10:00:01Z","squawkCode":"7700"}""",
            """{"type":"filter","createdAt":"2026-10-13T10:00:02Z","filter":{"squawk":["7700"]}}""",
            """{"type":"filter","createdAt":"2026-10-13T10:00:03Z","filter":{"military":true,"squawk":["7700"]}}""",
            """{"type":"filter","createdAt":"2026-10-13T10:00:04Z","filter":{"squawk":["7700"],"military":true}}""",
        )

        val result = restoreArchive(archive)

        result.watchesImported shouldBe 2
        result.watchesExisted shouldBe 3
        db.snapshot().size shouldBe 3
    }

    @Test
    fun `legacy and filter items are restored oldest first, ties in archive order`() = runBlocking<Unit> {
        val archive = archiveOf(
            """{"type":"filter","createdAt":"2026-10-13T10:00:02Z","filter":{"squawk":["7700"],"military":true}}""",
            """{"type":"aircraft","createdAt":"2026-10-13T10:00:00Z","hexCode":"3C65A3"}""",
            """{"type":"filter","createdAt":"2026-10-13T10:00:01Z","filter":{"hex":["3C65A4","3C65A5"]}}""",
            """{"type":"squawk","createdAt":"2026-10-13T10:00:01Z","squawkCode":"7600"}""",
        )

        restoreArchive(archive).watchesImported shouldBe 4

        val filterById = db.snapshot().associate { it.id to WatchFilterCodec.encodeCanonical(it.decodedFilter!!) }
        insertionOrder().map { filterById.getValue(it) } shouldBe listOf(
            """{"hex":["3C65A3"]}""",
            """{"hex":["3C65A4","3C65A5"]}""",
            """{"squawk":["7600"]}""",
            """{"squawk":["7700"],"military":true}""",
        )
    }

    @Test
    fun `restored names, settings and registrations`() = runBlocking<Unit> {
        val archive = archiveOf(
            """{"type":"location","createdAt":"2026-10-13T10:00:00Z","locationLabel":"Old","name":"New",""" +
                """"latitude":52.52,"longitude":13.405,"radiusInMeters":5000.0}""",
            """{"type":"squawk","createdAt":"2026-10-13T10:00:01Z","squawkCode":"7600","alertSettings":{"aircraftEvents":[]}}""",
            """{"type":"filter","createdAt":"2026-10-13T10:00:02Z","filter":{"hex":["3C65A3"]}}""",
            """{"type":"filter","createdAt":"2026-10-13T10:00:03Z","filter":{"hex":["3C65A4"]},"lastRegistration":"D-AIBB"}""",
            aircraftCache = """{"items":[{"hex":"3c65a3","registration":"D-AIBL"},{"hex":"3C65A4","registration":"D-AIXX"}]}""",
        )

        restoreArchive(archive).watchesImported shouldBe 4

        val watches = db.snapshot()
        watches.single { it is LocationWatch }.name shouldBe "New"
        watches.single { it.decodedFilter?.squawk == listOf("7600") }.apply {
            alertSettings shouldBe null
            settingsGeneration shouldBe 0L
        }
        watches.filterIsInstance<AircraftWatch>().associate { it.hex to it.lastRegistration } shouldBe mapOf(
            "3C65A3" to "D-AIBL",
            "3C65A4" to "D-AIBB",
        )
        watches.none { it is FilterWatch } shouldBe true
    }

    @Test
    fun `a filter item of more than one hex keeps no registration`() = runBlocking<Unit> {
        val archive = archiveOf(
            """{"type":"filter","createdAt":"2026-10-13T10:00:00Z","filter":{"hex":["3C6444"],"squawk":["7700"]},""" +
                """"lastRegistration":"D-AIBA"}""",
        )

        restoreArchive(archive).watchesImported shouldBe 1
        db.snapshot().single().shouldBeInstanceOf<FilterWatch>()

        storedRegistrations() shouldBe listOf(null)
    }

    /** What a backup has to bring back of a watch. */
    private fun Watch.content() = listOf(
        WatchFilterCodec.encodeCanonical(decodedFilter!!),
        name,
        note,
        isNotificationEnabled,
        alertSettings,
        (this as? AircraftWatch)?.lastRegistration,
        addedAt,
    )

    private suspend fun export(): ByteArray {
        val archive = ByteArrayOutputStream()
        val exportUri = Uri.parse("content://eu.darken.apl.test/export.zip")
        shadowOf(context.contentResolver).registerOutputStream(exportUri, archive)
        repo.createBackup(exportUri, BackupRepo.BackupOptions(includeWatches = true, includeFeeders = false))
        return archive.toByteArray()
    }

    private fun exportedText(archive: ByteArray): String =
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            zip.nextEntry!!.name shouldBe "backup.json"
            zip.readBytes().decodeToString()
        }

    private fun exportedJson(archive: ByteArray): JsonObject = json.parseToJsonElement(exportedText(archive)).jsonObject

    private fun JsonObject.items() = getValue("watches").jsonObject.getValue("items").jsonArray.map { it.jsonObject }

    private fun archiveOf(vararg items: String, aircraftCache: String? = null): ByteArray {
        val cache = aircraftCache?.let { ""","aircraftCache":$it""" }.orEmpty()
        val text = """{"version":3,"createdAt":"2026-10-13T10:00:00Z","appVersion":"test","appVersionCode":1,""" +
            """"watches":{"items":[${items.joinToString(",")}]}$cache}"""
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { out ->
                out.putNextEntry(ZipEntry("backup.json"))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }.toByteArray()
    }

    private suspend fun restoreArchive(zip: ByteArray): BackupRepo.RestoreResult {
        val uri = Uri.parse("content://eu.darken.apl.test/backup.zip")
        shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(zip))
        repo.readBackup(uri)
        return repo.restoreBackup(BackupRepo.RestoreOptions(includeWatches = true, includeFeeders = false))
    }

    private fun insertionOrder(): List<String> = SQLiteDatabase.openDatabase(
        context.getDatabasePath("watch").path,
        null,
        SQLiteDatabase.OPEN_READWRITE,
    ).use { raw ->
        raw.rawQuery("SELECT id FROM watch ORDER BY rowid", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    /** The watch rows' `last_registration` column, which a [FilterWatch] doesn't expose. */
    private fun storedRegistrations(): List<String?> = SQLiteDatabase.openDatabase(
        context.getDatabasePath("watch").path,
        null,
        SQLiteDatabase.OPEN_READWRITE,
    ).use { raw ->
        raw.rawQuery("SELECT last_registration FROM watch ORDER BY rowid", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(if (cursor.isNull(0)) null else cursor.getString(0)) }
        }
    }

    private fun access() = AccessState(
        installationId = "installation",
        fetchedAt = AT,
        tier = AccessState.Tier.FREE,
        restricted = false,
        allowanceScope = "principal",
        limits = TierPolicy(
            viewingIntervalSeconds = 5, viewingBurst = 3, viewingPerDay = 25000, searchesPerDay = 25,
            watchesPerDay = 1000, maxRadiusNm = 25, watchTypes = listOf("hex", "callsign"),
            maxActiveWatches = 10, maxStoredWatches = 50,
        ),
        usage = Usage(
            resetsAt = 3_600_000,
            viewing = Allowance(25000, 0, 0, 25000),
            search = Allowance(25, 0, 0, 25),
            watch = Allowance(1000, 0, 0, 1000),
        ),
        installationRequests = RequestLimits(
            viewing = RequestRate(perSecond = 0.2, burst = 3),
            search = RequestRate(perSecond = 1.0, burst = 3),
            watch = RequestRate(perSecond = 1.0, burst = 3),
            concurrency = 3,
        ),
        aircraftOperations = emptyList(),
    )

    companion object {
        private val AT = Instant.parse("2026-10-13T10:00:00Z")
        private const val MATCHED = """{"aircraftEvents":["matched"]}"""
        private const val LEFT_MATCHED = """{"aircraftEvents":["left","matched"]}"""
        private const val NO_EVENTS = """{"aircraftEvents":[]}"""
    }
}
