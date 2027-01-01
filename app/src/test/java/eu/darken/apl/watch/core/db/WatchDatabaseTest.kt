package eu.darken.apl.watch.core.db

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.watch.core.LocationWatchChangedException
import eu.darken.apl.main.core.aircraft.Registration
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity
import eu.darken.apl.watch.core.db.server.WatchServerEventEntity
import eu.darken.apl.watch.core.db.server.WatchServerRollupEntity
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.server.WatchServerSyncEntity
import eu.darken.apl.watch.core.db.server.WatchServerTombstoneEntity
import eu.darken.apl.watch.core.db.types.LegacyWatchTypes
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.decodedFilter
import eu.darken.apl.watch.core.filter.LegacyWatchFilter
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.LocationWatch
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.watch.FILTER_WITHOUT_LEGACY
import testhelper.watch.OPAQUE_FILTER
import testhelper.watch.filterWatchRow
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchDatabaseTest {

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

    private suspend fun location(minAltitudeFt: Int? = null, maxAltitudeFt: Int? = null): LocationWatch =
        db.createLocation(
            latitude = 50.0,
            longitude = 8.5,
            radiusInMeters = 5000f,
            minAltitudeFt = minAltitudeFt,
            maxAltitudeFt = maxAltitudeFt,
            label = "FRA",
            note = "",
        )

    private suspend fun revisionOf(id: String) = db.watches.first().single { it.id == id }.definitionRevision

    @Test
    fun `the backfill fills a gap but never replaces a stored registration`() = runBlocking<Unit> {
        val stored = importAircraft("3C6752", registration = "D-AIMA")
        val missing = db.createAircraft("4B1805", note = "")

        db.backfillRegistrations(mapOf(stored to "D-OLD", missing.id to "HB-CQE"))

        val registrations = db.watches.first().filterIsInstance<AircraftWatch>().associate { it.id to it.lastRegistration }
        registrations shouldBe mapOf(stored to "D-AIMA", missing.id to "HB-CQE")
    }

    @Test
    fun `a blank registration fills nothing`() = runBlocking<Unit> {
        val first = db.createAircraft("3C6752", note = "")
        val second = db.createAircraft("4B1805", note = "")

        db.backfillRegistrations(mapOf(first.id to null, second.id to " "))

        db.watches.first().filterIsInstance<AircraftWatch>().map { it.lastRegistration } shouldBe listOf(null, null)
    }

    @Test
    fun `a backfilled registration reaches the watch list`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C6752", note = "")
        val emissions = Channel<Registration?>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.Default) {
            db.watches.collect { emissions.send((it.single() as AircraftWatch).lastRegistration) }
        }
        emissions.receive() shouldBe null

        db.backfillRegistrations(mapOf(watch.id to "D-AIMA"))

        withTimeout(5_000) { while (emissions.receive() != "D-AIMA") Unit }
        collector.cancel()
    }

    @Test
    fun `moving a location watch starts a new definition`() = runBlocking<Unit> {
        val watch = location()

        db.updateLocation(
            watch.id,
            latitude = 51.0,
            longitude = 8.5,
            radiusInMeters = 5000f,
            minAltitudeFt = null,
            maxAltitudeFt = null,
            label = "FRA",
        )

        revisionOf(watch.id) shouldBe 1
        (db.watches.first().single() as LocationWatch).latitude shouldBe 51.0
    }

    @Test
    fun `an edit begun before the area changed saves nothing`() = runBlocking<Unit> {
        val watch = location()
        db.updateLocation(
            watch.id,
            latitude = 51.0,
            longitude = 8.5,
            radiusInMeters = 5000f,
            minAltitudeFt = null,
            maxAltitudeFt = null,
            label = "FRA",
        )

        shouldThrow<LocationWatchChangedException> {
            db.updateLocation(
                watch.id,
                latitude = 52.0,
                longitude = 8.5,
                radiusInMeters = 5000f,
                minAltitudeFt = null,
                maxAltitudeFt = null,
                label = "X",
                expectedRevision = 0,
            )
        }

        revisionOf(watch.id) shouldBe 1
        (db.watches.first().single() as LocationWatch).apply {
            latitude shouldBe 51.0
            label shouldBe "FRA"
        }
    }

    @Test
    fun `an edit of the current area saves`() = runBlocking<Unit> {
        val watch = location()

        db.updateLocation(
            watch.id,
            latitude = 51.0,
            longitude = 8.5,
            radiusInMeters = 5000f,
            minAltitudeFt = null,
            maxAltitudeFt = null,
            label = "FRA",
            expectedRevision = 0,
        )

        revisionOf(watch.id) shouldBe 1
    }

    @Test
    fun `renaming a location watch keeps its definition`() = runBlocking<Unit> {
        val watch = location()

        db.updateLocation(
            watch.id,
            latitude = 50.0,
            longitude = 8.5,
            radiusInMeters = 5000f,
            minAltitudeFt = null,
            maxAltitudeFt = null,
            label = "Frankfurt",
        )

        revisionOf(watch.id) shouldBe 0
        (db.watches.first().single() as LocationWatch).label shouldBe "Frankfurt"
    }

    @Test
    fun `moving back to the old area is still a new definition`() = runBlocking<Unit> {
        val watch = location()
        db.updateLocation(
            watch.id,
            latitude = 51.0,
            longitude = 8.5,
            radiusInMeters = 5000f,
            minAltitudeFt = null,
            maxAltitudeFt = null,
            label = "FRA",
        )
        db.updateLocation(
            watch.id,
            latitude = 50.0,
            longitude = 8.5,
            radiusInMeters = 5000f,
            minAltitudeFt = null,
            maxAltitudeFt = null,
            label = "FRA",
        )

        revisionOf(watch.id) shouldBe 2
    }

    @Test
    fun `changing only the altitude band starts a new definition`() = runBlocking<Unit> {
        val watch = location(minAltitudeFt = 1_000, maxAltitudeFt = 10_000)

        db.updateLocation(watch.id, 50.0, 8.5, 5000f, minAltitudeFt = 1_000, maxAltitudeFt = 20_000, label = "FRA")

        (stored(watch.id) as LocationWatch).apply {
            definitionRevision shouldBe 1
            localGeneration shouldBe 1
            minAltitudeFt shouldBe 1_000
            maxAltitudeFt shouldBe 20_000
        }

        db.updateLocation(watch.id, 50.0, 8.5, 5000f, minAltitudeFt = null, maxAltitudeFt = 20_000, label = "FRA")

        (stored(watch.id) as LocationWatch).apply {
            definitionRevision shouldBe 2
            localGeneration shouldBe 2
            minAltitudeFt shouldBe null
        }
    }

    @Test
    fun `renaming a location watch keeps its altitude band and definition`() = runBlocking<Unit> {
        val watch = location(minAltitudeFt = 0, maxAltitudeFt = 5_000)

        db.updateLocation(watch.id, 50.0, 8.5, 5000f, minAltitudeFt = 0, maxAltitudeFt = 5_000, label = "Frankfurt")

        (stored(watch.id) as LocationWatch).apply {
            definitionRevision shouldBe 0
            localGeneration shouldBe 0
            label shouldBe "Frankfurt"
            minAltitudeFt shouldBe 0
            maxAltitudeFt shouldBe 5_000
        }
    }

    @Test
    fun `an invalid altitude band is not created`() = runBlocking<Unit> {
        shouldThrow<IllegalArgumentException> { location(minAltitudeFt = 10_000, maxAltitudeFt = 5_000) }
        shouldThrow<IllegalArgumentException> { location(minAltitudeFt = -1) }
        shouldThrow<IllegalArgumentException> { location(maxAltitudeFt = 60_001) }

        db.watches.first() shouldBe emptyList()
    }

    @Test
    fun `an invalid altitude band is not saved over the stored one`() = runBlocking<Unit> {
        val watch = location(minAltitudeFt = 1_000)

        shouldThrow<IllegalArgumentException> {
            db.updateLocation(watch.id, 50.0, 8.5, 5000f, minAltitudeFt = 1_000, maxAltitudeFt = 500, label = "FRA")
        }

        (stored(watch.id) as LocationWatch).apply {
            definitionRevision shouldBe 0
            minAltitudeFt shouldBe 1_000
            maxAltitudeFt shouldBe null
        }
    }

    @Test
    fun `an invalid altitude band is not imported`() = runBlocking<Unit> {
        val row = WatchEntity.legacy(
            LegacyWatchTypes.location(50.0, 8.5, 5000f, minAltitudeFt = 70_000, maxAltitudeFt = null),
            name = "FRA",
        )

        shouldThrow<IllegalArgumentException> {
            db.importing { insert(row) }
        }

        db.watches.first() shouldBe emptyList()
    }

    @Test
    fun `an area with another altitude band is another location watch`() = runBlocking<Unit> {
        location()
        location(minAltitudeFt = 0, maxAltitudeFt = 10_000)

        val filters = db.snapshot().map { it.filter }.toSet()
        fun area(min: Int?, max: Int?) = WatchFilterCodec.StoredResult.Decoded(
            LegacyWatchFilter.of(LegacyWatchTypes.location(50.0, 8.5, 5000f, min, max))!!
        )

        filters.size shouldBe 2
        (area(null, null) in filters) shouldBe true
        (area(0, 10_000) in filters) shouldBe true
        (area(null, 10_000) in filters) shouldBe false
        (area(0, null) in filters) shouldBe false
    }

    @Test
    fun `note, alerts, label and registration updates leave the stored filter text as it is`() = runBlocking<Unit> {
        // Decodes as {"hex":["3C65A3"]}, re-encoding it would change the text
        val decoded = filterWatchRow(filter = """{"hex": [" 3c65a3"]}""")
        val area = filterWatchRow(filter = """{"area": {"latitude": 50, "longitude": 8.5, "radiusKm": 5}}""")
        val opaque = filterWatchRow(filter = OPAQUE_FILTER, filterFormat = WatchEntity.FORMAT_UNCONVERTED)
        db.importing { listOf(decoded, area, opaque).forEach { insert(it) } }
        val before = storedFilters()

        listOf(decoded, area, opaque).forEach {
            db.updateNote(it.id, "changed")
            db.updateNotification(it.id, true)
        }
        db.updateLocation(area.id, 50.0, 8.5, 5000f, minAltitudeFt = null, maxAltitudeFt = null, label = "Home")
        db.backfillRegistrations(mapOf(decoded.id to "D-AIBL", opaque.id to "D-AIBL"))

        storedFilters() shouldBe before
        before.getValue(decoded.id) shouldBe ("""{"hex": [" 3c65a3"]}""" to 1)
        before.getValue(opaque.id) shouldBe (OPAQUE_FILTER to WatchEntity.FORMAT_UNCONVERTED)
        db.snapshot().associateBy { it.id }.apply {
            getValue(decoded.id).apply {
                note shouldBe "changed"
                isNotificationEnabled shouldBe true
                (this as AircraftWatch).lastRegistration shouldBe "D-AIBL"
            }
            (getValue(area.id) as LocationWatch).apply {
                label shouldBe "Home"
                definitionRevision shouldBe 0
            }
            (getValue(opaque.id) as FilterWatch).apply {
                note shouldBe "changed"
                isNotificationEnabled shouldBe true
                filter shouldBe WatchFilterCodec.StoredResult.Opaque(
                    OPAQUE_FILTER,
                    WatchFilterCodec.StoredResult.Cause.UNSUPPORTED_FORMAT,
                )
            }
        }
    }

    @Test
    fun `an area edit of an opaque watch is refused and keeps it as it is`() = runBlocking<Unit> {
        val opaque = filterWatchRow(filter = OPAQUE_FILTER, filterFormat = WatchEntity.FORMAT_UNCONVERTED)
        db.importing { insert(opaque) }
        val before = storedFilters()

        shouldThrow<IllegalStateException> {
            db.updateLocation(opaque.id, 50.0, 8.0, 5000f, minAltitudeFt = null, maxAltitudeFt = null, label = "Home")
        }

        storedFilters() shouldBe before
        stored(opaque.id).apply {
            definitionRevision shouldBe 0
            localGeneration shouldBe 0
            name shouldBe null
        }
    }

    @Test
    fun `an area edit of a filter that is not an area is refused`() = runBlocking<Unit> {
        val squawks = filterWatchRow()
        db.importing { insert(squawks) }

        shouldThrow<IllegalStateException> {
            db.updateLocation(squawks.id, 50.0, 8.0, 5000f, minAltitudeFt = null, maxAltitudeFt = null, label = "Home")
        }

        stored(squawks.id).filter shouldBe WatchFilterCodec.decodeStored(FILTER_WITHOUT_LEGACY, 1)
    }

    private suspend fun squawkArea(name: String? = "Coast"): String {
        val row = filterWatchRow(
            filter = """{"squawk":["7700"],"area":{"latitude":50.0,"longitude":8.5,"radiusKm":5.0}}""",
            name = name,
        )
        db.importing { insert(row) }
        return row.id
    }

    @Test
    fun `moving the area of a compound filter keeps its other fields`() = runBlocking<Unit> {
        val id = squawkArea()

        db.updateLocation(id, 51.0, 8.5, 5000f, minAltitudeFt = 1_000, maxAltitudeFt = null, label = "Coast", expectedRevision = 0)

        stored(id).apply {
            (this as FilterWatch).decodedFilter shouldBe WatchFilter(
                squawk = listOf("7700"),
                area = WatchFilter.Area(latitude = 51.0, longitude = 8.5, radiusKm = 5.0),
                altitudeFt = WatchFilter.AltitudeBand(min = 1_000),
            )
            definitionRevision shouldBe 1
            name shouldBe "Coast"
        }
    }

    @Test
    fun `an edit of a compound filter begun before its area changed saves nothing`() = runBlocking<Unit> {
        val id = squawkArea()
        db.updateLocation(id, 51.0, 8.5, 5000f, minAltitudeFt = null, maxAltitudeFt = null, label = "Coast")
        val before = storedFilters()

        shouldThrow<LocationWatchChangedException> {
            db.updateLocation(id, 52.0, 8.5, 5000f, minAltitudeFt = null, maxAltitudeFt = null, label = "X", expectedRevision = 0)
        }

        storedFilters() shouldBe before
        stored(id).apply {
            definitionRevision shouldBe 1
            name shouldBe "Coast"
        }
    }

    @Test
    fun `without a label an unnamed compound filter stays unnamed`() = runBlocking<Unit> {
        val id = squawkArea(name = null)

        db.updateLocation(id, 51.0, 8.5, 5000f, minAltitudeFt = null, maxAltitudeFt = null, label = null, expectedRevision = 0)

        stored(id).apply {
            name shouldBe null
            definitionRevision shouldBe 1
            decodedFilter!!.squawk shouldBe listOf("7700")
        }
    }

    @Test
    fun `without a label a named watch keeps its name`() = runBlocking<Unit> {
        val watch = location()

        db.updateLocation(watch.id, 50.0, 8.5, 5000f, minAltitudeFt = null, maxAltitudeFt = null, label = null)

        (stored(watch.id) as LocationWatch).label shouldBe "FRA"
    }

    /** The filter text and format of every row, read past Room. */
    private fun storedFilters(): Map<String, Pair<String, Int>> =
        SQLiteDatabase.openDatabase(context.getDatabasePath("watch").path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            raw.rawQuery("SELECT id, filter, filter_format FROM watch", null).use { cursor ->
                buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1) to cursor.getInt(2)) }
            }
        }

    @Test
    fun `a snapshot holds every watch with its subtype`() = runBlocking<Unit> {
        location()
        db.createAircraft("3C6752", note = "")

        val watches = db.snapshot()

        watches.size shouldBe 2
        watches.filterIsInstance<LocationWatch>().single().label shouldBe "FRA"
        watches.filterIsInstance<AircraftWatch>().single().hex shouldBe "3C6752"
    }

    @Test
    fun `an import waits for a running allocation`() = runBlocking<Unit> {
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val allocation = launch(Dispatchers.Default) {
            db.withAllocation {
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()

        val importing = async(Dispatchers.Default) { importAircraft("3C65A3") }

        withTimeoutOrNull(500) { importing.await() } shouldBe null
        importing.isActive shouldBe true
        db.watches.first() shouldBe emptyList()

        release.complete(Unit)
        val imported = withTimeout(5_000) { importing.await() }
        allocation.join()

        db.watches.first().map { it.id } shouldBe listOf(imported)
    }

    @Test
    fun `only a move of the area raises the generation`() = runBlocking<Unit> {
        val watch = location()

        db.updateNote(watch.id, "home")
        db.updateNotification(watch.id, true)
        db.updateLocation(
            watch.id,
            latitude = 50.0,
            longitude = 8.5,
            radiusInMeters = 5000f,
            minAltitudeFt = null,
            maxAltitudeFt = null,
            label = "Frankfurt",
        )
        stored(watch.id).localGeneration shouldBe 0

        db.updateLocation(
            watch.id,
            latitude = 51.0,
            longitude = 8.5,
            radiusInMeters = 5000f,
            minAltitudeFt = null,
            maxAltitudeFt = null,
            label = "Frankfurt",
        )
        stored(watch.id).localGeneration shouldBe 1
    }

    @Test
    fun `alert settings are stored canonical with a new settings generation and leave the definition alone`() =
        runBlocking<Unit> {
            val decoded = filterWatchRow(filter = """{"hex": [" 3c65a3"]}""")
            db.importing { insert(decoded) }
            val before = storedFilters()
            val all = WatchAlertSettings(WatchAlertSettings.AircraftEvent.entries.toSet())

            db.updateAlertSettings(decoded.id, all)

            stored(decoded.id).apply {
                alertSettings shouldBe """{"aircraftEvents":["left","lost","matched"]}"""
                settingsGeneration shouldBe 1
                definitionRevision shouldBe 0
                localGeneration shouldBe 0
            }
            storedFilters() shouldBe before

            db.updateAlertSettings(decoded.id, WatchAlertSettings())

            stored(decoded.id).apply {
                alertSettings shouldBe null
                settingsGeneration shouldBe 2
                definitionRevision shouldBe 0
                localGeneration shouldBe 0
            }
            storedFilters() shouldBe before
        }

    @Test
    fun `a note for a removed watch is dropped`() = runBlocking<Unit> {
        val watch = location()
        db.deleteWatch(watch.id)

        db.updateNote(watch.id, "home")

        db.watches.first() shouldBe emptyList()
    }

    @Test
    fun `deleting a sent watch leaves a tombstone and removes its server data`() = runBlocking<Unit> {
        val sent = location()
        val other = db.createAircraft("3C6752", note = "")
        db.server.upsertState(state(sent.id, installationId = "installation-old"))
        db.server.upsertState(state(other.id))
        db.server.upsertRollups(listOf(rollup(sent.id), rollup(other.id)))
        db.server.upsertOutbox(listOf(outbox(sent.id, seq = 1), outbox(other.id, seq = 2)))

        db.deleteWatch(sent.id)

        db.server.getTombstones("installation-old").map { it.watchId } shouldBe listOf(sent.id)
        db.server.getTombstones(INSTALLATION) shouldBe emptyList()
        db.server.getState(sent.id) shouldBe null
        db.server.rollupsSince(sent.id, Instant.EPOCH).first() shouldBe emptyList()
        db.server.getOutbox().map { it.watchId } shouldBe listOf(other.id)
        db.server.getState(other.id) shouldNotBe null
        db.server.rollupsSince(other.id, Instant.EPOCH).first().size shouldBe 1
    }

    @Test
    fun `deleting a watch the server never heard of leaves no tombstone`() = runBlocking<Unit> {
        val sent = location()
        val unsent = db.createAircraft("3C6752", note = "")
        val alsoUnsent = db.createSquawk("7700", note = "")
        db.server.upsertState(state(sent.id))

        db.deleteWatch(unsent.id)
        db.server.getTombstones(INSTALLATION) shouldBe emptyList()

        db.deleteBatch(setOf(sent.id, alsoUnsent.id))
        db.server.getTombstones(INSTALLATION).map { it.watchId } shouldBe listOf(sent.id)
        db.server.getAllStates() shouldBe emptyList()
    }

    @Test
    fun `wiping server state keeps the watches`() = runBlocking<Unit> {
        val watch = location()
        db.server.upsertState(state(watch.id))
        db.server.insertTombstones(listOf(WatchServerTombstoneEntity("gone", INSTALLATION, AT)))
        db.server.upsertSync(WatchServerSyncEntity(INSTALLATION, phase = WatchServerSyncEntity.PHASE_LIVE, updatedAt = AT))
        db.server.insertEvents(listOf(event(1)))
        db.server.upsertOutbox(listOf(outbox(watch.id, seq = 1)))
        db.server.upsertRollups(listOf(rollup(watch.id)))

        db.wipeServerState()

        db.server.getAllStates() shouldBe emptyList()
        db.server.getTombstones(INSTALLATION) shouldBe emptyList()
        db.server.getSync(INSTALLATION) shouldBe null
        db.server.getEvents() shouldBe emptyList()
        db.server.getOutbox() shouldBe emptyList()
        db.server.rollupsSince(watch.id, Instant.EPOCH).first() shouldBe emptyList()
        db.watches.first().single().id shouldBe watch.id
    }

    @Test
    fun `an event stored before is not stored again`() = runBlocking<Unit> {
        db.server.insertEvents(listOf(event(1, kind = "matched")))

        val rowIds = db.server.insertEvents(listOf(event(1, kind = "cleared"), event(2, kind = "cleared")))

        rowIds.first() shouldBe -1L
        db.server.getEvents().map { it.seq to it.kind } shouldBe listOf(1L to "matched", 2L to "cleared")
    }

    @Test
    fun `a rollup replaces the one for the same revision, hour and source`() = runBlocking<Unit> {
        val watch = location()
        db.server.upsertRollups(listOf(rollup(watch.id, count = 1, final = false)))

        db.server.upsertRollups(
            listOf(
                rollup(watch.id, count = 3, final = true),
                rollup(watch.id, count = 5, final = false, source = "other"),
            )
        )

        db.server.rollupsSince(watch.id, Instant.EPOCH).first()
            .map { Triple(it.source, it.aircraftCount, it.isFinal) }
            .sortedBy { it.first } shouldBe listOf(Triple("live", 3, true), Triple("other", 5, false))
    }

    private suspend fun stored(id: String) = db.watches.first().single { it.id == id }

    private suspend fun importAircraft(hex: String, registration: Registration? = null): String {
        val row = WatchEntity.legacy(LegacyWatchTypes.aircraft(hex), lastRegistration = registration)
        db.importing { insert(row) }
        return row.id
    }

    private fun state(watchId: String, installationId: String = INSTALLATION) = WatchServerStateEntity(
        watchId = watchId,
        installationId = installationId,
        serverWatchId = "server-$watchId",
        uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
        updatedAt = AT,
    )

    private fun rollup(watchId: String, count: Int = 1, final: Boolean = false, source: String = "live") =
        WatchServerRollupEntity(
            serverWatchId = "server-$watchId",
            revision = 1,
            hour = AT,
            source = source,
            watchId = watchId,
            installationId = INSTALLATION,
            seq = 1,
            evaluationBasis = "observed",
            aircraftCount = count,
            coverage = "full",
            isFinal = final,
        )

    private fun outbox(watchId: String, seq: Long) = WatchNotificationOutboxEntity(
        id = WatchNotificationOutboxEntity.individualId(seq),
        installationId = INSTALLATION,
        kind = WatchNotificationOutboxEntity.KIND_INDIVIDUAL,
        watchId = watchId,
        eventSeq = seq,
        createdAt = AT,
    )

    private fun event(seq: Long, kind: String = "matched") = WatchServerEventEntity(
        seq = seq,
        installationId = INSTALLATION,
        kind = kind,
        observedAt = AT,
        receivedAt = AT,
    )

    companion object {
        private val AT = Instant.parse("2026-10-13T10:00:00Z")
        private const val INSTALLATION = "installation-1"
    }
}
