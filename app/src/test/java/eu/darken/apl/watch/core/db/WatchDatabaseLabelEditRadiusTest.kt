package eu.darken.apl.watch.core.db

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.types.LocationWatch
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchDatabaseLabelEditRadiusTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var db: WatchDatabase

    @Before
    fun setup() {
        context.deleteDatabase("watch")
        db = WatchDatabase(context)
    }

    @After
    fun teardown() {
        context.deleteDatabase("watch")
    }

    private data class Stored(
        val filter: String,
        val filterFormat: Int,
        val definitionRevision: Long,
        val localGeneration: Long,
    )

    private fun stored(id: String): Stored = SQLiteDatabase.openDatabase(
        context.getDatabasePath("watch").path,
        null,
        SQLiteDatabase.OPEN_READONLY,
    ).use { raw ->
        raw.rawQuery(
            "SELECT filter, filter_format, definition_revision, local_generation FROM watch WHERE id = ?",
            arrayOf(id),
        ).use { cursor ->
            cursor.moveToFirst() shouldBe true
            Stored(cursor.getString(0), cursor.getInt(1), cursor.getLong(2), cursor.getLong(3))
        }
    }

    private fun WatchServerStateEntity.breadth() = listOf(
        breadthState,
        breadthCause,
        breadthCandidates,
        breadthCandidateLimit,
        breadthDay,
        breadthHoursOverLimit,
        breadthTooBroadHours,
        breadthMatchLimit,
    )

    @Test
    fun `a label-only edit with the adapter's own values keeps a radius the Float can't hold`() = runBlocking<Unit> {
        val raw = """{"area":{"latitude":50.03,"longitude":8.57,"radiusKm":3.3333}}"""
        val row = WatchEntity(name = "Home", filter = raw, filterFormat = 1)
        db.importing { insert(row) }
        val watch = db.snapshot().single() as LocationWatch
        val state = WatchServerStateEntity(
            watchId = row.id,
            installationId = "installation-a",
            serverWatchId = "server-1",
            serverRevision = 1,
            uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
            ackedDefinitionRevision = row.definitionRevision,
            updatedAt = Instant.parse("2026-10-18T12:00:00Z"),
            breadthState = "too_broad",
            breadthCause = "candidates",
            breadthCandidates = 1_200,
            breadthCandidateLimit = 1_000,
            breadthDay = 20_379,
            breadthHoursOverLimit = 3,
            breadthTooBroadHours = 2,
            breadthMatchLimit = 50,
        )
        db.server.upsertState(state)
        val before = stored(row.id)
        before.filter shouldBe raw
        before.filterFormat shouldBe 1

        // What the edit dialog passes back for an unchanged area
        db.updateLocation(
            id = watch.id,
            latitude = watch.latitude,
            longitude = watch.longitude,
            radiusInMeters = watch.radiusInMeters,
            minAltitudeFt = watch.minAltitudeFt,
            maxAltitudeFt = watch.maxAltitudeFt,
            label = "Office",
        )

        (db.snapshot().single() as LocationWatch).label shouldBe "Office"
        val after = stored(row.id)
        withClue("radiusInMeters=${watch.radiusInMeters}, stored after the label edit: $after") {
            after shouldBe before
        }
        val stateAfter = db.server.getState(row.id)!!
        withClue("server state after the label edit: $stateAfter") {
            stateAfter.breadth() shouldBe state.breadth()
        }
    }
}
