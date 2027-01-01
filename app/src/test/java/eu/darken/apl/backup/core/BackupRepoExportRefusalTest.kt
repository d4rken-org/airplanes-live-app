package eu.darken.apl.backup.core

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
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.server.WatchListSyncScheduler
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.LocationWatch
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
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
import testhelper.watch.OPAQUE_FILTER
import testhelper.watch.filterWatchRow
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class BackupRepoExportRefusalTest {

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

    private val archive = ByteArrayOutputStream()

    private suspend fun export(): ByteArray {
        val exportUri = Uri.parse("content://eu.darken.apl.test/export.zip")
        shadowOf(context.contentResolver).registerOutputStream(exportUri, archive)
        repo.createBackup(exportUri, BackupRepo.BackupOptions(includeWatches = true, includeFeeders = false))
        return archive.toByteArray()
    }

    private fun exportedJson(archive: ByteArray): JsonObject =
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            zip.nextEntry!!.name shouldBe "backup.json"
            json.parseToJsonElement(zip.readBytes().decodeToString()).jsonObject
        }

    private fun JsonObject.items() = getValue("watches").jsonObject.getValue("items").jsonArray.map { it.jsonObject }

    /** Refused before the file is opened, with the watches as they were. */
    private suspend fun exportRefused() {
        val before = db.snapshot()

        shouldThrow<IllegalStateException> { export() }

        archive.size() shouldBe 0
        db.snapshot() shouldBe before
    }

    @Test
    fun `an aircraft watch with alert settings exports in version 3, the settings on its aircraft item`() =
        runBlocking<Unit> {
            val aircraft = db.createAircraft("3C65A3", "")
            db.updateAlertSettings(aircraft.id, WatchAlertSettings(setOf(WatchAlertSettings.AircraftEvent.MATCHED)))
            db.snapshot().single().alertSettings shouldBe """{"aircraftEvents":["matched"]}"""

            exportedJson(export()).apply {
                getValue("version").jsonPrimitive.int shouldBe 3
                items().single().apply {
                    getValue("type").jsonPrimitive.content shouldBe "aircraft"
                    getValue("hexCode").jsonPrimitive.content shouldBe "3C65A3"
                    getValue("alertSettings") shouldBe json.parseToJsonElement("""{"aircraftEvents":["matched"]}""")
                    keys shouldNotContain "filter"
                }
            }
        }

    @Test
    fun `a location radius the backup's Float can't hold exports in version 3 as a filter item`() = runBlocking<Unit> {
        db.importing {
            insert(
                WatchEntity(
                    name = "Home",
                    filter = """{"area":{"latitude":50.03,"longitude":8.57,"radiusKm":3.3333}}""",
                    filterFormat = 1,
                )
            )
        }
        db.snapshot().single().shouldBeInstanceOf<LocationWatch>()

        exportedJson(export()).apply {
            getValue("version").jsonPrimitive.int shouldBe 3
            items().single().apply {
                getValue("type").jsonPrimitive.content shouldBe "filter"
                getValue("name").jsonPrimitive.content shouldBe "Home"
                getValue("filter") shouldBe json.parseToJsonElement(
                    """{"area":{"latitude":50.03,"longitude":8.57,"radiusKm":3.3333}}"""
                )
                keys shouldNotContain "radiusInMeters"
            }
        }
    }

    @Test
    fun `an export keeps a location watch whose radius came from Float metres`() = runBlocking<Unit> {
        db.createLocation(50.03, 8.57, 3333.3f, null, null, "Home", "")

        exportedJson(export()).getValue("version").jsonPrimitive.int shouldBe 1
    }

    @Test
    fun `an export fails while a watch's filter can't be decoded`() = runBlocking<Unit> {
        db.createAircraft("3C65A3", "")
        db.importing { insert(filterWatchRow(filter = OPAQUE_FILTER)) }
        db.snapshot().single { it !is AircraftWatch }.filter.shouldBeInstanceOf<WatchFilterCodec.StoredResult.Opaque>()

        exportRefused()
    }

    @Test
    fun `an export fails while a watch's alert settings can't be decoded`() = runBlocking<Unit> {
        db.createAircraft("3C65A4", "")
        db.importing {
            insert(
                WatchEntity.legacy(
                    LegacyWatchTypes.aircraft("3C65A3"),
                    alertSettings = """{"aircraftEvents":["Matched"]}""",
                    settingsGeneration = 1,
                )
            )
        }

        exportRefused()
    }

    @Test
    fun `an export fails while a filter watch fails the checks a restore applies`() = runBlocking<Unit> {
        db.createAircraft("3C65A4", "")
        // Decodes as stored, a restore refuses ZZZZZZ
        db.importing { insert(filterWatchRow(filter = """{"hex":["3C65A3","ZZZZZZ"]}""")) }
        db.snapshot().single { it !is AircraftWatch }.shouldBeInstanceOf<FilterWatch>()

        exportRefused()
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
    }
}
