package eu.darken.apl.watch.core.db.server

import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.watch.core.db.WatchDatabase
import io.kotest.assertions.withClue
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
class WatchServerDaoNotComparableBlockTest {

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

    @Test
    fun `a stale filter refusal of a watch that is no longer filters_unavailable holds nothing back`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        val state = WatchServerStateEntity(
            watchId = watch.id,
            installationId = INSTALLATION,
            serverWatchId = "server-1",
            serverRevision = 2,
            uploadState = WatchServerStateEntity.UPLOAD_NOT_COMPARABLE,
            ackedDefinitionRevision = null,
            uploadBlockedAt = BLOCKED_AT,
            updatedAt = BLOCKED_AT,
        )
        db.server.upsertState(state)

        withClue("hasBlockedBefore for a not_comparable row with upload_blocked_at=$BLOCKED_AT, fetchedAt=$NEWER") {
            db.server.hasBlockedBefore(INSTALLATION, NEWER, filters = true, aircraftEvents = false) shouldBe false
        }
    }

    companion object {
        private const val INSTALLATION = "installation-a"
        private val BLOCKED_AT: Instant = Instant.parse("2026-10-18T12:00:00Z")
        private val NEWER: Instant = BLOCKED_AT.plusSeconds(60)
    }
}
