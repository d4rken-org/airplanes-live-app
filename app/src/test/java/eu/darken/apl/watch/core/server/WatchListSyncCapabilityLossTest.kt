package eu.darken.apl.watch.core.server

import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.WatchListBreadth
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.WATCHES_PATH
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coVerify
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.watch.FILTER_WITHOUT_LEGACY

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncCapabilityLossTest : SyncTestHarness() {

    /** (status, pauseReason) as stored for the watch. */
    private suspend fun statusOf(watch: Watch): Pair<String?, String?> =
        db.server.getState(watch.id)!!.run { status to pauseReason }

    @Test
    fun `filter watches synced before the server stopped offering filters stay synced, alert and take deletes and legacy edits`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true)
            fake.filtersOn = true
            val alerting = filterWatchOf(SQUAWKS)
            db.updateNotification(alerting.id, true)
            val toLegacy = filterWatchOf(SQUAWK_AREA)
            val deleted = filterWatchOf(FILTER_WITHOUT_LEGACY)
            val pending = filterWatchOf(AREA_B)
            sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
            fake.watches.map { it.type }.toSet() shouldBe setOf("filter")

            accessState.value = access(filters = false, fetchedAt = NOW.plusSeconds(60))
            fake.filtersOn = false
            val matched = fake.event("matched", remoteOf(alerting.id))
            sync.requestReread()
            val lost = fake.calls.size

            sync.run("lost") shouldBe WatchListSync.Result.Done(moreWork = false)

            mutations(lost).shouldBeEmpty()
            fake.watches.map { it.localId }.toSet() shouldBe setOf(alerting.id, toLegacy.id, deleted.id, pending.id)
            listOf(alerting, toLegacy, deleted, pending).forEach { watch ->
                db.server.getState(watch.id)!!.apply {
                    withClue("${watch.id}: $this") {
                        uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                        ackedDefinitionRevision shouldBe 0L
                        serverWatchId shouldBe remoteOf(watch.id).watchId
                    }
                }
            }
            db.server.getState(alerting.id)!!.apply {
                presence shouldBe "present"
                lastMatchSeq shouldBe matched.seq
            }
            coVerify(exactly = 1) { alerts.postAlert(match { it.id == alerting.id }, any(), any(), any(), any(), any(), any()) }

            db.deleteWatch(deleted.id)
            editFilter(toLegacy.id, """{"squawk":["7700"]}""")
            db.updateLocation(pending.id, 49.0, 11.5, 5_000f, null, null, "")
            val changes = fake.calls.size

            sync.run("changes") shouldBe WatchListSync.Result.Done(moreWork = false)

            mutations(changes) shouldBe listOf(
                "DELETE" to WATCHES_PATH + deleted.id,
                "PUT" to WATCHES_PATH + toLegacy.id,
            )
            rawUpserts(changes) shouldBe listOf(
                toLegacy.id to """{"type":"squawk","value":"7700","expectedWatchRevision":1}""",
            )
            fake.watches.map { it.localId }.toSet() shouldBe setOf(alerting.id, toLegacy.id, pending.id)
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            remoteOf(toLegacy.id).apply {
                type shouldBe "squawk"
                value shouldBe "7700"
                filter shouldBe null
            }
            db.server.getState(toLegacy.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                ackedDefinitionRevision shouldBe 1L
            }
            remoteOf(pending.id).filter shouldBe obj(AREA_B)
            db.server.getState(pending.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_PENDING
                serverWatchId shouldBe remoteOf(pending.id).watchId
                ackedDefinitionRevision shouldBe null
            }

            val again = fake.calls.size
            sync.run("held", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)
            mutations(again).shouldBeEmpty()
        }

    @Test
    fun `alert settings pending when the server stops offering aircraft events are held, acknowledged ones kept`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true, aircraftEvents = true)
            fake.filtersOn = true
            fake.aircraftEventsOn = true
            val acknowledged = filterWatchOf(SQUAWKS)
            val pending = filterWatchOf(SQUAWK_AREA)
            sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
            db.updateAlertSettings(acknowledged.id, MATCHED)
            sync.run("acknowledge") shouldBe WatchListSync.Result.Done(moreWork = false)
            selections().size shouldBe 1
            db.server.getState(acknowledged.id)!!.ackedSettingsGeneration shouldBe 1L

            accessState.value = access(filters = true, aircraftEvents = false, fetchedAt = NOW.plusSeconds(60))
            fake.aircraftEventsOn = false
            db.updateAlertSettings(pending.id, MATCHED)
            sync.requestReread()
            val lost = fake.calls.size

            sync.run("lost") shouldBe WatchListSync.Result.Done(moreWork = false)
            sync.run("again", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)

            mutations(lost).shouldBeEmpty()
            db.server.getState(acknowledged.id)!!.apply {
                serverAlertSettings shouldBe null
                ackedSettingsGeneration shouldBe 1L
            }
            db.server.getState(pending.id)!!.ackedSettingsGeneration shouldBe 0L
            db.snapshot().single { it.id == pending.id }.alertSettings shouldBe MATCHED_SETTINGS

            accessState.value = access(filters = true, aircraftEvents = true, fetchedAt = NOW.plusSeconds(120))
            fake.aircraftEventsOn = true
            sync.run("back") shouldBe WatchListSync.Result.Done(moreWork = false)

            selections().size shouldBe 2
            selections().last().watches.mapNotNull { entry -> entry.alertSettings?.let { entry.localId } } shouldBe
                    listOf(pending.id)
            db.server.getState(pending.id)!!.ackedSettingsGeneration shouldBe 1L
        }

    @Test
    fun `a downgrade to a tier without the watches' fields stores the tier pauses and sends nothing`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true, aircraftEvents = true)
            fake.filtersOn = true
            fake.aircraftEventsOn = true
            val military = filterWatchOf(FILTER_WITHOUT_LEGACY)
            val squawkArea = filterWatchOf(SQUAWK_AREA)
            val squawk = created { db.createSquawk("7700", "") }
            val hex = created { db.createAircraft("3C65A3", "") }
            val freeFilter = filterWatchOf(FREE_FILTER)
            sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
            db.updateAlertSettings(military.id, MATCHED)
            sync.run("settings") shouldBe WatchListSync.Result.Done(moreWork = false)
            db.server.getState(military.id)!!.ackedSettingsGeneration shouldBe 1L
            listOf(military, squawkArea, squawk, hex, freeFilter).forEach { statusOf(it) shouldBe ("active" to null) }
            val local = db.snapshot()

            accessState.value = access(
                filters = true,
                aircraftEvents = true,
                fetchedAt = NOW.plusSeconds(60),
                tier = AccessState.Tier.FREE,
                watchTypes = FREE_TYPES.toList(),
            )
            fake.allowedTypes = FREE_TYPES
            fake.allowedFilterFields = FREE_TYPES
            val downgrade = fake.calls.size

            sync.run("downgrade") shouldBe WatchListSync.Result.Done(moreWork = false)
            sync.run("periodic", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)

            listOf(military, squawkArea, squawk).forEach { statusOf(it) shouldBe ("paused" to "tier") }
            listOf(hex, freeFilter).forEach { statusOf(it) shouldBe ("active" to null) }
            mutations(downgrade).shouldBeEmpty()
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            db.snapshot() shouldBe local
            db.server.getAllStates().forEach { state ->
                withClue(state.watchId) { state.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED }
            }
        }

    @Test
    fun `a filter watch the server finds too broad is stored paused as too broad and frees its slot`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true)
            fake.filtersOn = true
            fake.pausesTooBroad = true
            fake.maxActive = 1
            val broad = filterWatchOf(SQUAWK_AREA)
            val next = created { db.createAircraft("3C65A3", "") }
            sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
            statusOf(broad) shouldBe ("active" to null)
            statusOf(next) shouldBe ("paused" to "over_limit")

            fake.setBreadth(broad.id, CANDIDATES_BREADTH)
            sync.requestReread()
            val before = fake.calls.size
            sync.run("too broad") shouldBe WatchListSync.Result.Done(moreWork = false)

            statusOf(broad) shouldBe ("paused" to "too_broad")
            db.server.getState(broad.id)!!.breadthState shouldBe "too_broad"
            statusOf(next) shouldBe ("active" to null)

            fake.setBreadth(broad.id, WatchListBreadth(state = "ok"))
            sync.requestReread()
            sync.run("ok again") shouldBe WatchListSync.Result.Done(moreWork = false)

            statusOf(broad) shouldBe ("active" to null)
            statusOf(next) shouldBe ("paused" to "over_limit")
            mutations(before).shouldBeEmpty()
        }

    companion object {
        /** A filter without a legacy form whose area is not [SQUAWK_AREA]'s. */
        private const val AREA_B = """{"squawk":["7600"],"area":{"latitude":48.0,"longitude":11.5,"radiusKm":5.0}}"""

        /** Fields Free allows, without a legacy form. */
        private const val FREE_FILTER = """{"hex":["3C65A4"],"callsign":["DLH123"]}"""

        private val FREE_TYPES = setOf("hex", "callsign")
    }
}
