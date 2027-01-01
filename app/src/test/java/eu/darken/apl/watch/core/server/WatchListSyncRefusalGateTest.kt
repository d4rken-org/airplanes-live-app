package eu.darken.apl.watch.core.server

import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.LIST_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.SELECTION_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.WATCHES_PATH
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coVerify
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.watch.FILTER_WITHOUT_LEGACY

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncRefusalGateTest : SyncTestHarness() {

    /** A filter watch whose edit the server refused as unavailable while the policy still listed filters, still mapped. */
    private suspend fun blockedFilterWatch(): Watch {
        accessState.value = access(filters = true)
        fake.filtersOn = false
        val watch = filterWatchOf(SQUAWKS)
        val remote = fake.seedFilter(watch.id, obj("""{"squawk":["7500"]}"""), presence = "present")

        sync.run("refused") shouldBe WatchListSync.Result.Done(moreWork = false)

        rawUpserts() shouldBe listOf(watch.id to """{"filter":$SQUAWKS,"expectedWatchRevision":1}""")
        db.server.getState(watch.id)!!.apply {
            uploadState shouldBe WatchServerStateEntity.UPLOAD_FILTERS_UNAVAILABLE
            uploadBlockedAt shouldBe NOW
            serverWatchId shouldBe remote.watchId
        }
        return watch
    }

    @Test
    fun `a filters unavailable block survives a list read and a vanished server copy`() = runBlocking<Unit> {
        val watch = blockedFilterWatch()

        sync.requestReread()
        val second = fake.calls.size
        sync.run("reread") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(second) shouldBe listOf("GET" to LIST_PATH)
        db.server.getState(watch.id)!!.apply {
            uploadState shouldBe WatchServerStateEntity.UPLOAD_FILTERS_UNAVAILABLE
            uploadBlockedAt shouldBe NOW
            serverWatchId shouldBe remoteOf(watch.id).watchId
        }

        fake.watches.removeAll { it.localId == watch.id }
        fake.revision++
        sync.requestReread()
        val third = fake.calls.size
        sync.run("vanished") shouldBe WatchListSync.Result.Done(moreWork = false)

        mutations(third).shouldBeEmpty()
        db.server.getState(watch.id)!!.apply {
            uploadState shouldBe WatchServerStateEntity.UPLOAD_FILTERS_UNAVAILABLE
            uploadBlockedAt shouldBe NOW
            serverWatchId shouldBe null
        }
        db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
        db.snapshot().map { it.id } shouldBe listOf(watch.id)

        // A newer policy that offers filters lifts the block, the watch is created again
        accessState.value = access(filters = true, fetchedAt = NOW.plusSeconds(60))
        fake.filtersOn = true
        val fourth = fake.calls.size
        sync.run("newer policy") shouldBe WatchListSync.Result.Done(moreWork = false)

        rawUpserts(fourth) shouldBe listOf(watch.id to """{"filter":$SQUAWKS}""")
        db.server.getState(watch.id)!!.apply {
            uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
            uploadBlockedAt shouldBe null
            serverWatchId shouldBe remoteOf(watch.id).watchId
        }
        fake.calls.none { it.method == "DELETE" } shouldBe true
    }

    @Test
    fun `deleting a blocked filter watch still deletes its server copy`() = runBlocking<Unit> {
        val watch = blockedFilterWatch()

        db.deleteWatch(watch.id)
        val before = fake.calls.size
        sync.run("deleted") shouldBe WatchListSync.Result.Done(moreWork = false)

        mutations(before) shouldBe listOf("DELETE" to WATCHES_PATH + watch.id)
        fake.watches.shouldBeEmpty()
        db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
        db.server.getState(watch.id) shouldBe null
    }

    @Test
    fun `deleting a watch whose alert settings are refused as unavailable still deletes its server copy`() =
        runBlocking<Unit> {
            // The policy still lists aircraft events while the server already stopped serving them
            accessState.value = access(filters = true, aircraftEvents = true)
            fake.filtersOn = true
            val watch = filterWatchOf(SQUAWKS)
            sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
            db.updateAlertSettings(watch.id, MATCHED)

            sync.run("refused") shouldBe WatchListSync.Result.Done(moreWork = false)

            val remote = remoteOf(watch.id)
            db.server.getState(watch.id)!!.apply {
                settingsBlockedAt shouldBe NOW
                serverWatchId shouldBe remote.watchId
            }

            db.deleteWatch(watch.id)
            val before = fake.calls.size
            sync.run("deleted") shouldBe WatchListSync.Result.Done(moreWork = false)

            mutations(before) shouldBe listOf("DELETE" to WATCHES_PATH + watch.id)
            selections(before).shouldBeEmpty()
            fake.watches.shouldBeEmpty()
            db.server.getState(watch.id) shouldBe null
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
        }

    @Test
    fun `after one filter refused as unavailable the run sends no other filter upload, a create or an edit`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true)
            fake.filtersOn = false
            val first = filterWatchOf(SQUAWKS)
            val mapped = filterWatchOf(SQUAWK_AREA)
            val remoteMapped = fake.seedFilter(mapped.id, obj("""{"squawk":["7500"]}"""))
            val legacy = created { db.createAircraft("3C65A3", "") }
            val later = filterWatchOf(FILTER_WITHOUT_LEGACY)

            sync.run("refused") shouldBe WatchListSync.Result.Done(moreWork = false)

            upserts().map { it.first } shouldBe listOf(first.id, legacy.id)
            db.server.getState(first.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_FILTERS_UNAVAILABLE
            db.server.getState(mapped.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_PENDING
                serverWatchId shouldBe remoteMapped.watchId
            }
            db.server.getState(later.id) shouldBe null
            db.server.getState(legacy.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
            remoteOf(mapped.id) shouldBe remoteMapped
            fake.calls.none { it.method == "DELETE" } shouldBe true
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            coVerify(exactly = 1) { accessRepo.refreshThrottled(any()) }
        }

    @Test
    fun `alert settings refused as unavailable stay pending while the definition and other watches sync on`() =
        runBlocking<Unit> {
            // The policy still lists aircraft events while the server already stopped serving them
            accessState.value = access(filters = true, aircraftEvents = true)
            fake.filtersOn = true
            val watch = filterWatchOf(SQUAWK_AREA)
            sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)

            db.updateAlertSettings(watch.id, MATCHED)
            db.updateLocation(watch.id, 51.0, 8.5, 5_000f, null, null, "")
            val other = filterWatchOf(SQUAWKS)
            val before = fake.calls.size

            sync.run("refused") shouldBe WatchListSync.Result.Done(moreWork = false)

            requests(before) shouldBe listOf(
                "PUT" to WATCHES_PATH + watch.id,
                "PUT" to WATCHES_PATH + other.id,
                "GET" to LIST_PATH,
                "PUT" to SELECTION_PATH,
            )
            remoteOf(watch.id).filter shouldBe obj(MOVED)
            db.server.getState(watch.id)!!.apply {
                withClue("state after the refused selection: $this") {
                    uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                    ackedDefinitionRevision shouldBe 1L
                    settingsBlockedAt shouldBe NOW
                    ackedSettingsGeneration shouldBe null
                }
            }
            db.server.getState(other.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
            db.snapshot().single { it.id == watch.id }.alertSettings shouldBe MATCHED_SETTINGS
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.calls.none { it.method == "DELETE" } shouldBe true
            coVerify(exactly = 1) { accessRepo.refreshThrottled(any()) }

            // Created again on the server, the block stays with the watch
            val held = remoteOf(watch.id)
            fake.watches.removeAll { it.localId == watch.id }
            fake.revision++
            sync.requestReread()
            val second = fake.calls.size
            sync.run("vanished") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts(second) shouldBe listOf(watch.id to """{"filter":$MOVED}""")
            selections().size shouldBe 1
            remoteOf(watch.id).watchId shouldNotBe held.watchId
            db.server.getState(watch.id)!!.apply {
                serverWatchId shouldBe remoteOf(watch.id).watchId
                settingsBlockedAt shouldBe NOW
                ackedSettingsGeneration shouldBe null
            }

            accessState.value = access(filters = true, aircraftEvents = true, fetchedAt = NOW.plusSeconds(60))
            fake.aircraftEventsOn = true
            sync.run("newer policy") shouldBe WatchListSync.Result.Done(moreWork = false)

            selections().size shouldBe 2
            selections().last().watches.single { it.localId == watch.id }.alertSettings shouldBe obj(MATCHED_SETTINGS)
            db.server.getState(watch.id)!!.ackedSettingsGeneration shouldBe 1L
        }

    companion object {
        private const val MOVED = """{"squawk":["7700"],"area":{"latitude":51.0,"longitude":8.5,"radiusKm":5.0}}"""
    }
}
