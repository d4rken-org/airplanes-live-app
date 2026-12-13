package eu.darken.apl.watch.ui.details

import androidx.lifecycle.viewModelScope
import eu.darken.apl.common.location.LocationManager2
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.types.BaseWatchEntity
import eu.darken.apl.watch.core.db.types.LocationWatchEntity
import eu.darken.apl.watch.core.history.HistoryFill
import eu.darken.apl.watch.core.server.BackfillFollowUpPeriod
import eu.darken.apl.watch.core.server.WatchBackfillFollowUp
import eu.darken.apl.watch.core.server.WatchListSync.PendingBackfill
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.Watch
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.coroutine.TestDispatcherProvider
import java.time.Instant

// Location watches carry android.location.Location
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchDetailsViewModelHistoryFillTest {

    private val statuses = MutableStateFlow<List<Watch.Status>>(emptyList())
    private val watchRepo = mockk<WatchRepo>(relaxed = true) { every { status } returns statuses }
    private val mode = MutableStateFlow(WatchServerMode.State(access = null, isActive = true))
    private val period = MutableStateFlow<BackfillFollowUpPeriod?>(null)

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    private val viewModels = mutableListOf<WatchDetailsViewModel>()

    /** The ViewModel's clock ticks forever on the test's scheduler, it ends with the test. */
    private fun vmTest(body: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            body()
        } finally {
            viewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    /** The server clock follows virtual time, so a follow-up period can close. */
    private fun TestScope.createViewModel() = WatchDetailsViewModel(
        dispatcherProvider = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)),
        watchRepo = watchRepo,
        searchRepo = mockk(relaxed = true),
        aircraftRepo = mockk(relaxed = true),
        locationManager2 = mockk { every { state } returns MutableStateFlow<LocationManager2.State>(LocationManager2.State.Waiting) },
        flightRepo = mockk(relaxed = true),
        historyRepo = mockk(relaxed = true),
        webpageTool = mockk(relaxed = true),
        serverClock = mockk<ServerClock> { every { now() } answers { NOW.plusMillis(testScheduler.currentTime) } },
        liveCheck = mockk(relaxed = true),
        hourAircraftRepo = mockk(relaxed = true),
        accessRepo = mockk<AccessRepo> { every { state } returns MutableStateFlow(null) },
        serverMode = mockk { every { state } returns mode },
        backfillFollowUp = mockk<WatchBackfillFollowUp> { every { period } returns this@WatchDetailsViewModelHistoryFillTest.period },
    ).apply {
        init(WATCH_ID)
        viewModels.add(this)
    }

    /** Keeps the state collected while virtual time advances, returns the latest one. */
    private fun TestScope.collectState(vm: WatchDetailsViewModel): () -> WatchDetailsViewModel.State? {
        var latest: WatchDetailsViewModel.State? = null
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { latest = it } }
        return { latest }
    }

    @Test
    fun `an edited watch whose backfill is pending is recalculating`() = vmTest {
        statuses.value = listOf(status(revision = 2))
        mode.value = active(row(revision = 2, backfill = WatchServerStateEntity.BACKFILL_PENDING))
        period.value = BackfillFollowUpPeriod(keys = setOf(key(2)), since = NOW)

        val latest = collectState(createViewModel())

        latest()!!.historyFill shouldBe HistoryFill.RECALCULATING
    }

    @Test
    fun `a finished backfill stays recalculating until the period lets go of its key`() = vmTest {
        statuses.value = listOf(status(revision = 2))
        mode.value = active(row(revision = 2, backfill = WatchServerStateEntity.BACKFILL_PENDING))
        period.value = BackfillFollowUpPeriod(keys = setOf(key(2)), since = NOW)
        val latest = collectState(createViewModel())
        latest()!!.historyFill shouldBe HistoryFill.RECALCULATING

        mode.value = active(row(revision = 2, backfill = DONE))
        latest()!!.historyFill shouldBe HistoryFill.RECALCULATING

        period.value = BackfillFollowUpPeriod(keys = emptySet(), since = NOW)
        latest()!!.historyFill shouldBe null
    }

    @Test
    fun `the state ends with the follow-up period without anything else changing`() = vmTest {
        statuses.value = listOf(status(revision = 2))
        mode.value = active(row(revision = 2, backfill = WatchServerStateEntity.BACKFILL_PENDING))
        period.value = BackfillFollowUpPeriod(keys = setOf(key(2)), since = NOW)
        val latest = collectState(createViewModel())

        advanceTimeBy(870_000)
        runCurrent()
        latest()!!.now shouldBe NOW.plusSeconds(870)
        latest()!!.historyFill shouldBe HistoryFill.RECALCULATING

        advanceTimeBy(30_000)
        runCurrent()
        latest()!!.now shouldBe NOW.plusSeconds(900)
        latest()!!.historyFill shouldBe null
    }

    @Test
    fun `a new watch whose backfill is pending is loading`() = vmTest {
        statuses.value = listOf(status(revision = 1))
        mode.value = active(row(revision = 1, backfill = WatchServerStateEntity.BACKFILL_PENDING))
        period.value = BackfillFollowUpPeriod(keys = setOf(key(1)), since = NOW)

        val latest = collectState(createViewModel())

        latest()!!.historyFill shouldBe HistoryFill.LOADING
    }

    private fun status(revision: Long) = LocationWatch.Status(
        watch = LocationWatch(
            BaseWatchEntity(
                id = WATCH_ID,
                watchType = LocationWatchEntity.TYPE_KEY,
                latitude = 52.5,
                longitude = 13.4,
                radius = 25_000f,
                definitionRevision = revision,
            ),
            LocationWatchEntity(id = WATCH_ID, label = "Berlin"),
        ),
        lastHit = null,
    )

    /** The server acked local definition [revision] as its own revision of the same number. */
    private fun row(revision: Long, backfill: String) = WatchServerStateEntity(
        watchId = WATCH_ID,
        installationId = "installation",
        serverWatchId = SERVER_WATCH_ID,
        serverRevision = revision,
        uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
        ackedDefinitionRevision = revision,
        backfill = backfill,
        updatedAt = Instant.EPOCH,
    )

    private fun active(row: WatchServerStateEntity) =
        WatchServerMode.State(access = null, isActive = true, states = mapOf(row.watchId to row))

    private fun key(revision: Long) = PendingBackfill(WATCH_ID, SERVER_WATCH_ID, revision)

    companion object {
        private const val WATCH_ID = "location-1"
        private const val SERVER_WATCH_ID = "server-1"
        private const val DONE = "done"
        private val NOW = Instant.ofEpochSecond(1_700_000_000)
    }
}
