package eu.darken.apl.watch.core.db.server

import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchServerDaoBlockedTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var db: WatchDatabase

    @Before
    fun setup() {
        context.deleteDatabase("watch")
        db = WatchDatabase(context)
    }

    @After
    fun teardown() {
        context.deleteDatabase("watch")
    }

    private fun state(watchId: String) = WatchServerStateEntity(
        watchId = watchId,
        installationId = INSTALLATION,
        serverWatchId = "server-1",
        serverRevision = 1,
        uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
        ackedDefinitionRevision = 0,
        updatedAt = BLOCKED_AT,
    )

    private suspend fun blocked(fetchedAt: Instant, filters: Boolean = true, aircraftEvents: Boolean = true) =
        db.server.hasBlockedBefore(INSTALLATION, fetchedAt, filters = filters, aircraftEvents = aircraftEvents)

    @Test
    fun `a filter upload refusal holds until a newer policy, and not once it is cleared`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        db.server.upsertState(
            state(watch.id).copy(uploadState = WatchServerStateEntity.UPLOAD_FILTERS_UNAVAILABLE, uploadBlockedAt = BLOCKED_AT)
        )

        blocked(BLOCKED_AT) shouldBe false
        blocked(NEWER, filters = false) shouldBe false
        blocked(NEWER) shouldBe true
        blocked(NEWER, aircraftEvents = false) shouldBe true
        db.server.hasBlockedBefore("other-installation", NEWER, filters = true, aircraftEvents = true) shouldBe false

        db.server.upsertState(state(watch.id))

        blocked(NEWER) shouldBe false
    }

    @Test
    fun `an alert settings refusal holds only while the settings are pending`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        db.updateAlertSettings(watch.id, WatchAlertSettings(setOf(WatchAlertSettings.AircraftEvent.MATCHED)))
        db.server.upsertState(state(watch.id).copy(settingsBlockedAt = BLOCKED_AT, ackedSettingsGeneration = 0))

        blocked(BLOCKED_AT) shouldBe false
        blocked(NEWER, aircraftEvents = false) shouldBe false
        blocked(NEWER) shouldBe true

        // Acknowledged by a later run, the stored refusal no longer holds anything back
        db.server.upsertState(db.server.getState(watch.id)!!.copy(ackedSettingsGeneration = 1))

        blocked(NEWER) shouldBe false
    }

    companion object {
        private const val INSTALLATION = "installation-a"
        private val BLOCKED_AT: Instant = Instant.parse("2026-10-18T12:00:00Z")
        private val NEWER: Instant = BLOCKED_AT.plusSeconds(60)
    }
}
