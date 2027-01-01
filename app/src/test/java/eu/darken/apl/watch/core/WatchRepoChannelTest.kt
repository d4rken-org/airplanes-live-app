package eu.darken.apl.watch.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.watch.core.alerts.WatchAlertChannels
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.db.types.LegacyWatchTypes
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.watch.filterWatchRow

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchRepoChannelTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val notificationManager = context.getSystemService(NotificationManager::class.java)
    private val aircraftRepo = mockk<AircraftRepo>(relaxed = true).apply {
        every { cache } returns flowOf(emptyMap())
    }
    private val accessRepo = mockk<AccessRepo>(relaxed = true).apply {
        every { state } returns MutableStateFlow(null)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private lateinit var db: WatchDatabase
    private lateinit var repo: WatchRepo

    @Before
    fun setup() {
        context.deleteDatabase("watch")
        db = WatchDatabase(context)
        repo = WatchRepo(
            appScope = scope,
            db = db,
            aircraftRepo = aircraftRepo,
            serverMode = WatchServerMode(accessRepo, db),
            syncScheduler = mockk(relaxed = true),
            alertChannels = WatchAlertChannels(context, notificationManager),
        )
    }

    @After
    fun teardown() {
        scope.cancel()
        context.deleteDatabase("watch")
    }

    private fun channel(id: String?) = id?.let { notificationManager.getNotificationChannel(it) }

    private suspend fun withCustomChannel(watch: Watch): NotificationChannel {
        repo.setCustomChannel(watch.id, true)
        val stored = db.get(watch.id)!!.channelId
        stored shouldBe WatchAlertChannels.customChannelId(watch.id)
        return channel(stored)!!
    }

    private suspend fun location(label: String, note: String = "") = db.createLocation(
        latitude = 52.5,
        longitude = 13.4,
        radiusInMeters = 25_000f,
        minAltitudeFt = null,
        maxAltitudeFt = null,
        label = label,
        note = note,
    )

    private fun block(channelId: String) {
        NotificationChannel(channelId, "Blocked", NotificationManager.IMPORTANCE_NONE)
            .run { notificationManager.createNotificationChannel(this) }
    }

    @Test
    fun `a watch's custom channel sits in the watchlist group at the default importance`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")

        withCustomChannel(watch).apply {
            group shouldBe WatchAlertChannels.GROUP_ID
            importance shouldBe NotificationManager.IMPORTANCE_DEFAULT
        }
    }

    @Test
    fun `a watch's custom channel is named like the watch`() = runBlocking<Unit> {
        val named = mapOf(
            db.createAircraft("3c65a3", "") to "#3C65A3",
            db.importing {
                insert(WatchEntity.legacy(LegacyWatchTypes.aircraft("4B1814"), lastRegistration = "HB-JCA"))
            } to "HB-JCA",
            db.createFlight("dlh4ab", "") to "DLH4AB",
            db.createSquawk("7700", "") to "Squawk 7700",
            location(label = "Berlin") to "Berlin",
            location(label = "") to "52.50, 13.40",
            location(label = "Berlin", note = "Home") to "Home",
            db.importing { insert(filterWatchRow()) } to "Filter watch",
            db.importing { insert(filterWatchRow(name = "Military")) } to "Military",
            db.importing { insert(filterWatchRow(note = " Emergencies ")) } to "Emergencies",
            db.createSquawk("7600", "Radio failure") to "Radio failure",
        )

        named.forEach { (watch, name) ->
            withClue(watch) { withCustomChannel(watch).name shouldBe name }
        }
    }

    @Test
    fun `a note change renames the channel and keeps its settings`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")
        val channelId = withCustomChannel(watch).id
        block(channelId)

        repo.updateNote(watch.id, "Evening flight")

        channel(channelId)!!.apply {
            name shouldBe "Evening flight"
            importance shouldBe NotificationManager.IMPORTANCE_NONE
        }

        repo.updateNote(watch.id, "")

        channel(channelId)!!.name shouldBe "DLH4AB"
    }

    @Test
    fun `an aircraft watch's channel takes the cached registration over an older saved one`() = runBlocking<Unit> {
        val cached = FakeAircraft(hex = "4B1814", registration = "HB-JCB")
        every { aircraftRepo.cachedByHex(any()) } answers {
            flowOf(cached.takeIf { firstArg<String>().uppercase() == "4B1814" })
        }
        val watch = db.importing {
            insert(WatchEntity.legacy(LegacyWatchTypes.aircraft("4B1814"), lastRegistration = "HB-JCA"))
        }
        val channelId = withCustomChannel(watch).apply { name shouldBe "HB-JCB" }.id

        repo.updateNote(watch.id, "Swiss")
        repo.updateNote(watch.id, "")

        channel(channelId)!!.name shouldBe "HB-JCB"
    }

    @Test
    fun `an aircraft watch's custom channel is named by the cached registration`() = runBlocking<Unit> {
        val cached = FakeAircraft(hex = "3C65A3", registration = "D-AIBL")
        every { aircraftRepo.cachedByHex(any()) } answers {
            flowOf(cached.takeIf { firstArg<String>().uppercase() == "3C65A3" })
        }
        val watch = db.createAircraft("3c65a3", "")
        (watch as eu.darken.apl.watch.core.types.AircraftWatch).lastRegistration shouldBe null

        repo.setCustomChannel(watch.id, true)

        val channelId = db.get(watch.id)!!.channelId!!
        notificationManager.getNotificationChannel(channelId).name shouldBe "D-AIBL"
    }

    @Test
    fun `a location label change renames the channel`() = runBlocking<Unit> {
        val watch = location(label = "Berlin")
        val channelId = withCustomChannel(watch).id

        repo.updateLocation(watch.id, 52.5, 13.4, 25_000f, null, null, "Potsdam")

        channel(channelId)!!.name shouldBe "Potsdam"
    }

    @Test
    fun `a rename does not bring back a channel that is gone`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")
        val channelId = withCustomChannel(watch).id
        notificationManager.deleteNotificationChannel(channelId)

        repo.updateNote(watch.id, "Evening flight")

        channel(channelId).shouldBeNull()
    }

    @Test
    fun `switching the custom channel off deletes it`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")
        val channelId = withCustomChannel(watch).id

        repo.setCustomChannel(watch.id, false)

        channel(channelId).shouldBeNull()
        db.get(watch.id)!!.channelId.shouldBeNull()
    }

    @Test
    fun `deleting a watch deletes its channel`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")
        val channelId = withCustomChannel(watch).id

        repo.delete(watch.id)

        channel(channelId).shouldBeNull()
    }

    @Test
    fun `deleting watches in a batch deletes their channels`() = runBlocking<Unit> {
        val first = db.createFlight("DLH4AB", "")
        val second = db.createSquawk("7700", "")
        val withoutChannel = db.createAircraft("3C65A3", "")
        val kept = db.createFlight("BAW123", "")
        val firstChannel = withCustomChannel(first).id
        val secondChannel = withCustomChannel(second).id
        val keptChannel = withCustomChannel(kept).id

        repo.deleteBatch(setOf(first.id, second.id, withoutChannel.id))

        channel(firstChannel).shouldBeNull()
        channel(secondChannel).shouldBeNull()
        channel(keptChannel)!!.name shouldBe "BAW123"
    }
}
