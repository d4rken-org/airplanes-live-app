package eu.darken.apl.server.datasource

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import eu.darken.apl.common.serialization.SerializationModule
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.DataSourceDto
import eu.darken.apl.server.api.DataSourcesResponse
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.datasource.DataSourcesRepo.RefreshResult
import eu.darken.apl.server.session.SessionRevokedException
import eu.darken.apl.server.session.SessionState
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.io.IOException

/** The refresh runs in the test's coroutine, so its retry delays run in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class DataSourcesRepoRefreshTest : BaseTest() {

    private val access = MutableStateFlow<AccessState?>(dataSourcesAccess())
    private val session = MutableStateFlow<SessionState>(SessionState.Active(INSTALLATION_ID))
    private val compat = MutableStateFlow<CompatState>(CompatState.Ok)
    private val dataStore = FakeDataStore()

    /** Virtual time of each fetch. */
    private val calls = mutableListOf<Long>()
    private val answers = ArrayDeque<() -> DataSourcesResponse>()

    private fun TestScope.createRepo() = DataSourcesRepo(
        dataStore = dataStore,
        json = SerializationModule().json(),
        accessState = access,
        sessionState = session,
        compatState = compat,
        fetch = {
            calls += testScheduler.currentTime
            answers.removeFirst()()
        },
    )

    private fun answer(vararg sources: DataSourceDto) {
        answers += { DataSourcesResponse(sources.toList()) }
    }

    private fun failWith(error: Throwable) {
        answers += { throw error }
    }

    private suspend fun DataSourcesRepo.cached() = sources.first()

    @Test
    fun `no access policy is not eligible`() = runTest {
        access.value = null
        createRepo().refresh() shouldBe RefreshResult.NOT_ELIGIBLE
        calls.size shouldBe 0
    }

    @Test
    fun `access without the operation is not eligible`() = runTest {
        access.value = dataSourcesAccess(operations = listOf("search", "map"))
        createRepo().refresh() shouldBe RefreshResult.NOT_ELIGIBLE
        calls.size shouldBe 0
    }

    @Test
    fun `a revoked session is not eligible`() = runTest {
        session.value = SessionState.Revoked
        createRepo().refresh() shouldBe RefreshResult.NOT_ELIGIBLE
        calls.size shouldBe 0
    }

    @Test
    fun `a required update is not eligible`() = runTest {
        compat.value = CompatState.UpdateRequired
        createRepo().refresh() shouldBe RefreshResult.NOT_ELIGIBLE
        calls.size shouldBe 0
    }

    @Test
    fun `a restricted installation with the operation fetches`() = runTest {
        access.value = dataSourcesAccess(restricted = true)
        answer(A, B)
        val repo = createRepo()

        repo.refresh() shouldBe RefreshResult.UPDATED
        calls.size shouldBe 1
        repo.cached() shouldBe listOf(A, B)
    }

    @Test
    fun `a success replaces the cache whole`() = runTest {
        val repo = createRepo()
        answer(A, B)
        answer(C)

        repo.refresh() shouldBe RefreshResult.UPDATED
        repo.refresh() shouldBe RefreshResult.UPDATED
        repo.cached() shouldBe listOf(C)
    }

    @Test
    fun `an empty list is cached as empty`() = runTest {
        val repo = createRepo()
        answer()

        repo.refresh() shouldBe RefreshResult.UPDATED
        repo.cached() shouldBe emptyList<DataSourceDto>()
    }

    @Test
    fun `a 429 waits for its retry hint`() = runTest {
        val repo = createRepo()
        failWith(ServerApiException(code = ServerCodes.INSTALLATION_RATE_EXCEEDED, status = 429, retryAfterSeconds = 30))
        answer(A)

        val result = async { repo.refresh() }
        runCurrent()
        calls shouldBe listOf(0L)

        advanceTimeBy(29_999)
        runCurrent()
        calls shouldBe listOf(0L)

        advanceTimeBy(1)
        runCurrent()
        calls shouldBe listOf(0L, 30_000L)

        result.await() shouldBe RefreshResult.UPDATED
        repo.cached() shouldBe listOf(A)
    }

    @Test
    fun `a 503 without a hint backs off and gives up after four attempts`() = runTest {
        val repo = createRepo()
        answer(A)
        repo.refresh() shouldBe RefreshResult.UPDATED
        calls.clear()

        val start = testScheduler.currentTime
        repeat(4) { failWith(ServerApiException(code = "http_503", status = 503)) }

        repo.refresh() shouldBe RefreshResult.FAILED
        calls.map { it - start } shouldBe listOf(0L, 2_000L, 6_000L, 14_000L)
        repo.cached() shouldBe listOf(A)
    }

    @Test
    fun `a 403 for a revoked installation fails once`() = runTest {
        failsOnce(ServerApiException(code = ServerCodes.INSTALLATION_REVOKED, status = 403))
    }

    @Test
    fun `a 403 for a required update fails once`() = runTest {
        failsOnce(ServerApiException(code = ServerCodes.APP_UPDATE_REQUIRED, status = 403))
    }

    @Test
    fun `a 500 fails once`() = runTest {
        failsOnce(ServerApiException(code = ServerCodes.INTERNAL, status = 500))
    }

    @Test
    fun `a network error fails once`() = runTest {
        failsOnce(IOException("offline"))
    }

    @Test
    fun `a malformed body fails once`() = runTest {
        failsOnce(SerializationException("malformed"))
    }

    @Test
    fun `a revoked session fails once`() = runTest {
        failsOnce(SessionRevokedException())
    }

    private suspend fun TestScope.failsOnce(error: Throwable) {
        val repo = createRepo()
        answer(A)
        repo.refresh() shouldBe RefreshResult.UPDATED
        calls.clear()

        failWith(error)
        repo.refresh() shouldBe RefreshResult.FAILED
        advanceUntilIdle()
        calls.size shouldBe 1
        repo.cached() shouldBe listOf(A)
    }

    @Test
    fun `a failing cache write fails without crashing`() = runTest {
        val repo = createRepo()
        dataStore.failWrites = true
        answer(A)

        repo.refresh() shouldBe RefreshResult.FAILED
        calls.size shouldBe 1
        repo.cached().shouldBeNull()
    }

    @Test
    fun `losing the operation during a backoff stops retrying`() = runTest {
        val repo = createRepo()
        failWith(ServerApiException(code = "http_503", status = 503))
        answer(A)

        val result = async { repo.refresh() }
        runCurrent()
        calls.size shouldBe 1

        access.value = dataSourcesAccess(operations = listOf("search", "map"))
        advanceUntilIdle()

        result.await() shouldBe RefreshResult.FAILED
        calls.size shouldBe 1
        repo.cached().shouldBeNull()
    }

    @Test
    fun `cancelling the caller during a backoff stops retrying`() = runTest {
        val repo = createRepo()
        failWith(ServerApiException(code = "http_503", status = 503))
        answer(A)

        val job = launch { repo.refresh() }
        runCurrent()
        calls.size shouldBe 1

        job.cancel()
        advanceUntilIdle()

        job.isCancelled shouldBe true
        calls.size shouldBe 1
        repo.cached().shouldBeNull()
    }

    @Test
    fun `a failing cache read emits null`() = runTest {
        dataStore.failReads = true
        createRepo().sources.toList() shouldBe listOf(null)
    }

    private class FakeDataStore : DataStore<Preferences> {
        var failReads = false
        var failWrites = false
        private val prefs = MutableStateFlow(emptyPreferences())

        override val data: Flow<Preferences> = flow {
            if (failReads) throw IOException("read failed")
            emitAll(prefs)
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (failWrites) throw IOException("write failed")
            return transform(prefs.value).also { prefs.value = it }
        }
    }
}
