package eu.darken.apl.watch.core.server

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncFiltersRefusedTest : SyncTestHarness() {

    @Test
    fun `one filter refused as unavailable stops the run's other filter uploads but not the legacy ones`() =
        runBlocking<Unit> {
            // The policy still lists filters while the server already stopped taking them
            accessState.value = access(filters = true)
            fake.filtersOn = false
            val first = filterWatchOf(SQUAWKS)
            val second = filterWatchOf(SQUAWK_AREA)
            val legacy = created { db.createAircraft("3C65A3", "") }

            val result = sync.run("test")

            upserts().map { it.first } shouldBe listOf(first.id, legacy.id)
            result shouldBe WatchListSync.Result.Done(moreWork = false)
        }
}
