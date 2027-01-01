package eu.darken.apl.watch.core.server

import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.WATCHES_PATH
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncNotComparableRevisionTest : SyncTestHarness() {

    @Test
    fun `a newer server revision this build can't read withdraws the acknowledgement, its match is neither applied nor alerted`() =
        runBlocking<Unit> {
            val posted = mutableListOf<String>()
            coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } answers {
                posted += firstArg<Watch>().id
            }
            val area = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
            db.updateNotification(area.id, true)
            sync.run("setup").shouldBeInstanceOf<WatchListSync.Result.Done>()
            val synced = db.server.getState(area.id)!!
            withClue("precondition, state after setup: $synced") {
                synced.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                synced.ackedDefinitionRevision shouldBe db.serverTransaction { watches() }.single { it.id == area.id }.definitionRevision
            }

            // Another client rewrote the server copy in the filter shape, with a key this build doesn't know
            replaceRemote(area.id) {
                it.copy(
                    type = "filter",
                    value = null,
                    latitude = null,
                    longitude = null,
                    radiusKm = null,
                    minAltitudeFt = null,
                    maxAltitudeFt = null,
                    filter = obj("""{"hex":["3C6444"],"groundSpeed":{"min":100}}"""),
                    revision = it.revision + 1,
                    presence = "absent",
                    eventSeq = 0,
                )
            }
            fake.revision++
            val newer = remoteOf(area.id)
            val before = fake.calls.size

            sync.requestReread()
            sync.run("reread").shouldBeInstanceOf<WatchListSync.Result.Done>()
            val reread = db.server.getState(area.id)!!

            fake.event("matched", newer, aircraftIds = listOf("3C6444"))
            sync.run("poll").shouldBeInstanceOf<WatchListSync.Result.Done>()

            val after = db.server.getState(area.id)!!
            val mutations = fake.calls.drop(before)
                .filter { (it.method == "PUT" || it.method == "DELETE") && it.path.startsWith(WATCHES_PATH) }
                .map { "${it.method} ${it.path} ${it.body}" }
            assertSoftly {
                withClue("state after the reread of revision ${newer.revision}: $reread") {
                    reread.serverRevision shouldBe newer.revision.toLong()
                    reread.ackedDefinitionRevision shouldBe null
                    reread.uploadState shouldBe WatchServerStateEntity.UPLOAD_NOT_COMPARABLE
                }
                withClue("state after the matched event of the unreadable revision: $after") {
                    after.presence shouldBe reread.presence
                    after.eventSeq shouldBe reread.eventSeq
                    after.lastMatchSeq shouldBe null
                    after.lastMatchAt shouldBe null
                    after.lastMatchAircraftIds shouldBe null
                    after.ackedDefinitionRevision shouldBe null
                    after.uploadState shouldBe WatchServerStateEntity.UPLOAD_NOT_COMPARABLE
                }
                withClue("alerts posted for the watch") { posted.count { it == area.id } shouldBe 0 }
                withClue("watch mutations sent after the server copy changed: $mutations") { mutations shouldBe emptyList() }
                withClue("server copy") { remoteOf(area.id) shouldBe newer }
            }
        }
}
