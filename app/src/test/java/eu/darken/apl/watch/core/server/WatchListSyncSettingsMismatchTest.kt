package eu.darken.apl.watch.core.server

import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.NO_SETTINGS
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncSettingsMismatchTest : SyncTestHarness() {

    @Test
    fun `acknowledged settings the server reports as none are sent again`() = runBlocking<Unit> {
        aircraftEventsOn()
        val watch = created { db.createAircraft("3C65A3", "") }
        sync.run("setup")
        db.updateAlertSettings(watch.id, MATCHED)
        sync.run("settings")
        selections().size shouldBe 1
        db.server.getState(watch.id)!!.apply {
            ackedSettingsGeneration shouldBe 1L
            serverAlertSettings shouldBe MATCHED_SETTINGS
        }

        // The server lost them, e.g. through a selection of another client
        replaceRemote(watch.id) { it.copy(alertSettings = obj(NO_SETTINGS)) }
        fake.revision++
        val before = fake.calls.size
        sync.requestReread()

        sync.run("reread")

        val sent = selections(before).map { selection ->
            selection.watches.mapNotNull { entry -> entry.alertSettings?.let { entry.localId to it.toString() } }.toMap()
        }
        withClue("state after the reread: ${db.server.getState(watch.id)}") {
            sent shouldBe listOf(mapOf(watch.id to MATCHED_SETTINGS))
        }
    }
}
