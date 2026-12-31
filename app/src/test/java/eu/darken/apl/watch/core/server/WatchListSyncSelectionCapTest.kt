package eu.darken.apl.watch.core.server

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncSelectionCapTest : SyncTestHarness() {

    @Test
    fun `a selection the mutation cap holds back is not marked as sent`() = runBlocking<Unit> {
        val settings = created { db.createAircraft("3C65FF", "") }
        sync.run("setup")
        aircraftEventsOn()
        db.updateAlertSettings(settings.id, MATCHED)
        // As many pending creates as one run may send, see MAX_MUTATIONS_PER_RUN in WatchListSync
        val creates = (0 until 40).map { index -> created { db.createAircraft("3C65%02X".format(index), "") } }
        val before = fake.calls.size

        sync.run("capped")

        upserts(before).map { it.first } shouldBe creates.map { it.id }
        selections(before).shouldBeEmpty()
        db.server.getState(settings.id)!!.apply {
            withClue("state of the watch whose selection was held back: $this") {
                sentSettingsGeneration shouldBe null
                sentAlertSettings shouldBe null
            }
        }
    }
}
