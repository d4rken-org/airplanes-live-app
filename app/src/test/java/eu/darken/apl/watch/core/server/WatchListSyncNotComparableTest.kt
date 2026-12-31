package eu.darken.apl.watch.core.server

import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.WATCHES_PATH
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncNotComparableTest : SyncTestHarness() {

    @Test
    fun `an edit that conflicts with a server copy this build can't decode leaves that copy alone`() = runBlocking<Unit> {
        val area = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
        sync.run("setup")
        db.server.getState(area.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED

        db.updateLocation(area.id, 51.0, 9.0, 5_000f, null, null, "Home")
        // Another client meanwhile rewrote the server copy in the filter shape, with a key this build doesn't know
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
            )
        }
        fake.revision++
        val newer = remoteOf(area.id)
        val before = fake.calls.size

        sync.run("edit")

        val mutations = fake.calls.drop(before)
            .filter { (it.method == "PUT" || it.method == "DELETE") && it.path == WATCHES_PATH + area.id }
            .map { "${it.method} ${it.body}" }
        withClue("mutations of the watch: $mutations") {
            mutations.size shouldBe 1
            fake.calls.drop(before).none { it.method == "DELETE" } shouldBe true
        }
        remoteOf(area.id) shouldBe newer
        db.server.getState(area.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_NOT_COMPARABLE
    }
}
