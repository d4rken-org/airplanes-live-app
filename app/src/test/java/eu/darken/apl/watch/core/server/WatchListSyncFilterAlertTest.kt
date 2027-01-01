package eu.darken.apl.watch.core.server

import io.kotest.matchers.shouldBe
import io.mockk.coVerify
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncFilterAlertTest : SyncTestHarness() {

    @Test
    fun `a presence match of a synced filter watch alerts once whatever its alert settings, later aircraft events alert none`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true)
            fake.filtersOn = true
            val default = filterWatchOf(SQUAWKS)
            val pending = filterWatchOf(SQUAWK_AREA)
            db.updateNotification(default.id, true)
            db.updateNotification(pending.id, true)
            // Never sent, the server offers no aircraft events
            db.updateAlertSettings(pending.id, MATCHED)
            sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
            fake.watches.map { it.type }.toSet() shouldBe setOf("filter")

            val defaultSeenAt = NOW.minusSeconds(30)
            val pendingSeenAt = NOW.minusSeconds(20)
            val defaultMatch = fake.event(
                "matched",
                remoteOf(default.id),
                observedAt = defaultSeenAt,
                aircraftIds = listOf("3C65A3", "3C65A4"),
            )
            val pendingMatch = fake.event(
                "matched",
                remoteOf(pending.id),
                observedAt = pendingSeenAt,
                aircraftIds = listOf("4B1805"),
            )

            sync.run("presence") shouldBe WatchListSync.Result.Done(moreWork = false)

            coVerify(exactly = 1) {
                alerts.postAlert(match { it.id == default.id }, listOf("3C65A3", "3C65A4"), 2, defaultSeenAt, any(), any())
            }
            coVerify(exactly = 1) {
                alerts.postAlert(match { it.id == pending.id }, listOf("4B1805"), 1, pendingSeenAt, any(), any())
            }
            coVerify(exactly = 2) { alerts.postAlert(any(), any(), any(), any(), any(), any()) }
            db.server.getState(default.id)!!.ackedSettingsGeneration shouldBe null
            db.server.getState(pending.id)!!.ackedSettingsGeneration shouldBe null

            fake.event("aircraft_matched", remoteOf(default.id))
            fake.event("aircraft_matched", remoteOf(pending.id))
            fake.event("aircraft_unmatched", remoteOf(pending.id))

            sync.run("aircraft events") shouldBe WatchListSync.Result.Done(moreWork = false)

            db.server.getState(default.id)!!.apply {
                ackedSettingsGeneration shouldBe null
                presence shouldBe "present"
                eventSeq shouldBe defaultMatch.seq
                lastMatchSeq shouldBe defaultMatch.seq
            }
            db.server.getState(pending.id)!!.apply {
                ackedSettingsGeneration shouldBe null
                presence shouldBe "present"
                eventSeq shouldBe pendingMatch.seq
                lastMatchSeq shouldBe pendingMatch.seq
            }
            coVerify(exactly = 2) { alerts.postAlert(any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { alerts.postSummary(any(), any()) }
            selections().size shouldBe 0
        }
}
