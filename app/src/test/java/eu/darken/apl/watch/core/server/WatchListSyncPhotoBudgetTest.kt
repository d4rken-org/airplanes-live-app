package eu.darken.apl.watch.core.server

import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.alerts.WatchAlertPhotoBudget
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.EVENTS_PATH
import eu.darken.apl.watch.core.types.Watch
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import io.mockk.coEvery
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncPhotoBudgetTest : SyncTestHarness() {

    @Test
    fun `the alerts of both outbox flushes of a run share its photo time, the next run has its own`() = runBlocking<Unit> {
        accessState.value = access(filters = true)
        fake.filtersOn = true
        val first = filterWatchOf(SQUAWKS)
        val second = filterWatchOf(SQUAWK_AREA)
        db.updateNotification(first.id, true)
        db.updateNotification(second.id, true)
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)

        val posts = mutableListOf<Pair<WatchId, WatchAlertPhotoBudget>>()
        coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            posts += firstArg<Watch>().id to arg<WatchAlertPhotoBudget>(6)
            // Kept in the outbox, the next run posts it in its first flush
            if (posts.size == 1) throw IllegalStateException("killed while posting")
        }

        fake.event("matched", remoteOf(first.id), aircraftIds = listOf("3C65A3"))
        sync.run("first")
        fake.event("matched", remoteOf(second.id), aircraftIds = listOf("4B1805"))
        sync.run("second")

        posts.map { it.first } shouldBe listOf(first.id, first.id, second.id)
        val (firstRun, secondRunFirstFlush, secondRunSecondFlush) = posts.map { it.second }
        secondRunFirstFlush shouldBeSameInstanceAs secondRunSecondFlush
        firstRun shouldNotBeSameInstanceAs secondRunFirstFlush
    }

    @Test
    fun `a run's photo time ends with the deadline it was given, for presence and aircraft alerts alike`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val plain = created { db.createAircraft("3C65A1", "") }
            val perAircraft = created { db.createAircraft("3C65A2", "") }
            db.updateNotification(plain.id, true)
            db.updateNotification(perAircraft.id, true)
            db.updateAlertSettings(perAircraft.id, MATCHED)
            sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)

            fun eventPolls() = fake.calls.count { it.path.startsWith(EVENTS_PATH) }
            var presenceFails = true
            var presence: Pair<Int, WatchAlertPhotoBudget>? = null
            var aircraft: Pair<Int, WatchAlertPhotoBudget>? = null
            coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                // Kept in the outbox, the next run posts it in its first flush
                if (presenceFails) {
                    presenceFails = false
                    throw IllegalStateException("killed while posting")
                }
                presence = eventPolls() to arg<WatchAlertPhotoBudget>(6)
            }
            coEvery { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                aircraft = eventPolls() to arg<WatchAlertPhotoBudget>(7)
            }
            fake.event("matched", remoteOf(plain.id))
            sync.run("retained") shouldBe WatchListSync.Result.Done(moreWork = false)
            fake.aircraftEvent("aircraft_matched", remoteOf(perAircraft.id))
            val pollsBefore = eventPolls()

            // The harness's clock stands at 0: 6 s to the deadline leave 1 s after the margin, below a lookup's minimum
            sync.run("deadline", deadlineElapsed = 6_000L) shouldBe WatchListSync.Result.Done(moreWork = false)

            val (presencePolls, presenceBudget) = presence.shouldNotBeNull()
            val (aircraftPolls, aircraftBudget) = aircraft.shouldNotBeNull()
            presencePolls shouldBe pollsBefore
            aircraftPolls shouldBe pollsBefore + 1
            presenceBudget shouldBeSameInstanceAs aircraftBudget
            presenceBudget.grant() shouldBe null
        }
}
