package eu.darken.apl.watch.core.server

import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.LIST_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.WATCHES_PATH
import eu.darken.apl.watch.core.types.Watch
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncFilterConflictTest : SyncTestHarness() {

    /** A filter watch without a legacy form on the server at revision 1, then moved locally to [MOVED]. */
    private suspend fun editedFilterWatch(): Watch {
        accessState.value = access(filters = true)
        fake.filtersOn = true
        val watch = filterWatchOf(SQUAWK_AREA)
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
        remoteOf(watch.id).revision shouldBe 1
        db.updateLocation(watch.id, 51.0, 8.5, 5_000f, null, null, "")
        return watch
    }

    private fun isPutOf(call: FakeWatchListServer.Call, watch: Watch) =
        call.method == "PUT" && call.path == WATCHES_PATH + watch.id

    @Test
    fun `a conflicting filter edit whose reread copy is the local filter is acknowledged without another PUT`() =
        runBlocking<Unit> {
            val watch = editedFilterWatch()
            // The server already holds the edit, as after an answer lost on the way back
            fake.intercept = { call ->
                if (isPutOf(call, watch)) {
                    fake.intercept = { null }
                    replaceRemote(watch.id) { it.copy(filter = obj(MOVED), revision = 2) }
                    fake.revision++
                    problem(409, "revision_conflict")
                } else {
                    null
                }
            }
            val before = fake.calls.size

            sync.run("conflict") shouldBe WatchListSync.Result.Done(moreWork = false)

            requests(before) shouldBe listOf("PUT" to WATCHES_PATH + watch.id, "GET" to LIST_PATH)
            rawUpserts(before) shouldBe listOf(watch.id to """{"filter":$MOVED,"expectedWatchRevision":1}""")
            db.server.getState(watch.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                serverRevision shouldBe 2L
                ackedDefinitionRevision shouldBe 1L
            }
        }

    @Test
    fun `a conflicting filter edit whose reread copy differs is sent once more against the new revision`() =
        runBlocking<Unit> {
            val watch = editedFilterWatch()
            fake.intercept = { call ->
                if (isPutOf(call, watch)) {
                    fake.intercept = { null }
                    replaceRemote(watch.id) { it.copy(filter = obj(OTHER), revision = 2) }
                    fake.revision++
                    problem(409, "revision_conflict")
                } else {
                    null
                }
            }
            val before = fake.calls.size

            sync.run("conflict") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts(before) shouldBe listOf(
                watch.id to """{"filter":$MOVED,"expectedWatchRevision":1}""",
                watch.id to """{"filter":$MOVED,"expectedWatchRevision":2}""",
            )
            remoteOf(watch.id).apply {
                filter shouldBe obj(MOVED)
                revision shouldBe 3
            }
            db.server.getState(watch.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                serverRevision shouldBe 3L
                ackedDefinitionRevision shouldBe 1L
            }
        }

    @Test
    fun `a filter edit of a watch the server no longer has creates it again in the filter shape`() =
        runBlocking<Unit> {
            val watch = editedFilterWatch()
            val held = remoteOf(watch.id)
            fake.intercept = { call ->
                if (isPutOf(call, watch)) {
                    fake.intercept = { null }
                    fake.watches.removeAll { it.localId == watch.id }
                    fake.revision++
                }
                null
            }
            val before = fake.calls.size

            sync.run("not found") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts(before) shouldBe listOf(
                watch.id to """{"filter":$MOVED,"expectedWatchRevision":1}""",
                watch.id to """{"filter":$MOVED}""",
            )
            val recreated = remoteOf(watch.id)
            recreated.watchId shouldNotBe held.watchId
            recreated.filter shouldBe obj(MOVED)
            db.server.getState(watch.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                serverWatchId shouldBe recreated.watchId
                ackedDefinitionRevision shouldBe 1L
            }
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.calls.none { it.method == "DELETE" } shouldBe true
        }

    @Test
    fun `a filter re-create refused as unavailable keeps the watch local and blocked without deleting anything`() =
        runBlocking<Unit> {
            val watch = editedFilterWatch()
            fake.intercept = { call ->
                if (isPutOf(call, watch)) {
                    fake.intercept = { null }
                    fake.watches.removeAll { it.localId == watch.id }
                    fake.revision++
                    // From here on the server takes no filter watches
                    fake.filtersOn = false
                    problem(404, "watch_not_found")
                } else {
                    null
                }
            }
            val before = fake.calls.size

            sync.run("refused") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts(before) shouldBe listOf(
                watch.id to """{"filter":$MOVED,"expectedWatchRevision":1}""",
                watch.id to """{"filter":$MOVED}""",
            )
            db.snapshot().map { it.id } shouldBe listOf(watch.id)
            db.server.getState(watch.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_FILTERS_UNAVAILABLE
                uploadBlockedAt shouldBe NOW
                serverWatchId shouldBe null
            }
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.calls.none { it.method == "DELETE" } shouldBe true
            fake.watches.shouldBeEmpty()

            val second = fake.calls.size
            sync.requestReread()
            sync.run("same policy") shouldBe WatchListSync.Result.Done(moreWork = false)

            mutations(second).shouldBeEmpty()
            db.server.getState(watch.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_FILTERS_UNAVAILABLE
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
        }

    @Test
    fun `a filter edit the server refuses as invalid has its server copy deleted until the watch changes again`() =
        runBlocking<Unit> {
            val watch = editedFilterWatch()
            val held = remoteOf(watch.id)
            fake.intercept = { call ->
                if (isPutOf(call, watch) && call.body.contains(""""latitude":51.0""")) {
                    problem(400, "invalid_request")
                } else {
                    null
                }
            }

            sync.run("refused") shouldBe WatchListSync.Result.Done(moreWork = true)

            rawUpserts().last() shouldBe (watch.id to """{"filter":$MOVED,"expectedWatchRevision":1}""")
            db.server.getTombstones(INSTALLATION_A).map { it.watchId } shouldBe listOf(watch.id)
            db.server.getState(watch.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_REJECTED_INVALID
                serverWatchId shouldBe null
                serverRevision shouldBe null
            }

            val before = fake.calls.size
            sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)

            // Unchanged, the refused definition is not sent again
            requests(before) shouldBe listOf(
                "DELETE" to WATCHES_PATH + watch.id,
                "GET" to LIST_PATH,
            )
            fake.watches.none { it.localId == watch.id } shouldBe true
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            db.server.getState(watch.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_REJECTED_INVALID
                serverWatchId shouldBe null
                serverRevision shouldBe null
            }

            db.updateLocation(watch.id, 52.0, 8.5, 5_000f, null, null, "")
            sync.run("corrected") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts().last() shouldBe (watch.id to """{"filter":$CORRECTED}""")
            val recreated = remoteOf(watch.id)
            recreated.watchId shouldNotBe held.watchId
            db.server.getState(watch.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                serverWatchId shouldBe recreated.watchId
            }
        }

    companion object {
        private const val MOVED = """{"squawk":["7700"],"area":{"latitude":51.0,"longitude":8.5,"radiusKm":5.0}}"""
        private const val CORRECTED = """{"squawk":["7700"],"area":{"latitude":52.0,"longitude":8.5,"radiusKm":5.0}}"""
        private const val OTHER = """{"squawk":["7500"],"area":{"latitude":50.0,"longitude":8.5,"radiusKm":5.0}}"""
    }
}
