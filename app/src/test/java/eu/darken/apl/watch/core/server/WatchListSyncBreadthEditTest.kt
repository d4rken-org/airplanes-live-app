package eu.darken.apl.watch.core.server

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncBreadthEditTest : SyncTestHarness() {

    @Test
    fun `the breadth of the old definition is not taken for a watch whose edit is pending`() = runBlocking<Unit> {
        accessState.value = access(filters = true)
        fake.filtersOn = true
        fake.newBreadth = CANDIDATES_BREADTH
        val watch = filterWatchOf(SQUAWK_AREA)
        sync.run("setup")
        db.server.getState(watch.id)!!.breadthState shouldBe "too_broad"

        db.updateLocation(watch.id, 51.0, 8.5, 5_000f, null, null, "")
        db.server.getState(watch.id)!!.breadthState shouldBe null
        // Keeps the edit pending, the server still holds and reports the old definition
        fake.intercept = { call ->
            if (call.method == "PUT") problem(503, "watchlist_unavailable", retryAfterHeader = "3600") else null
        }
        sync.requestReread()

        sync.run("reread")

        remoteOf(watch.id).breadth shouldBe CANDIDATES_BREADTH
        db.server.getState(watch.id)!!.apply {
            withClue("state after the reread: $this") {
                ackedDefinitionRevision shouldBe null
                breadthState shouldBe null
                breadthCause shouldBe null
                breadthCandidates shouldBe null
                breadthCandidateLimit shouldBe null
            }
        }
    }

    @Test
    fun `the breadth an answer reports for a definition edited while its upload was in flight is not taken`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true)
            fake.filtersOn = true
            fake.newBreadth = CANDIDATES_BREADTH
            val watch = filterWatchOf(SQUAWK_AREA)
            sync.run("setup")
            db.server.getState(watch.id)!!.breadthState shouldBe "too_broad"

            db.updateLocation(watch.id, 51.0, 8.5, 5_000f, null, null, "")
            val sentRevision = db.serverTransaction { watches() }.single { it.id == watch.id }.definitionRevision
            var puts = 0
            fake.intercept = { call ->
                if (call.method == "GET" && call.path == FakeWatchListServer.LIST_PATH) {
                    // The reread after the acknowledgement would compare against the second edit
                    problem(429, "installation_rate_exceeded", retryAfterHeader = "30")
                } else if (call.method != "PUT" || !call.path.startsWith(FakeWatchListServer.WATCHES_PATH)) {
                    null
                } else if (puts++ == 0) {
                    // Edited again before the server answers the upload of the first edit
                    runBlocking { db.updateLocation(watch.id, 52.0, 8.5, 5_000f, null, null, "") }
                    null
                } else {
                    // Keeps the second edit pending, so only the answer for the first one is in play
                    problem(503, "watchlist_unavailable", retryAfterHeader = "3600")
                }
            }

            val before = fake.calls.size

            sync.run("edit")

            val sent = fake.calls.drop(before).map { it.method to it.path }
            val firstPut = sent.indexOf("PUT" to FakeWatchListServer.WATCHES_PATH + watch.id)
            withClue("requests of the edit run: $sent") {
                (firstPut >= 0) shouldBe true
                sent.drop(firstPut + 1).contains("GET" to FakeWatchListServer.LIST_PATH) shouldBe true
            }
            val local = db.serverTransaction { watches() }.single { it.id == watch.id }
            withClue("precondition, edited while in flight: sent $sentRevision, local ${local.definitionRevision}") {
                (local.definitionRevision != sentRevision) shouldBe true
            }
            remoteOf(watch.id).breadth shouldBe CANDIDATES_BREADTH
            db.server.getState(watch.id)!!.apply {
                withClue("state after the answer for the first edit: $this") {
                    ackedDefinitionRevision shouldBe sentRevision
                    breadthState shouldBe null
                    breadthCause shouldBe null
                    breadthCandidates shouldBe null
                    breadthCandidateLimit shouldBe null
                    breadthDay shouldBe null
                    breadthHoursOverLimit shouldBe null
                    breadthTooBroadHours shouldBe null
                    breadthMatchLimit shouldBe null
                }
            }
        }
}
