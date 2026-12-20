package eu.darken.apl.server.datasource

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import eu.darken.apl.common.serialization.SerializationModule
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.DataSourceDto
import eu.darken.apl.server.api.DataSourcesResponse
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.datasource.DataSourcesRepo.RefreshResult
import eu.darken.apl.server.session.SessionState
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.io.File
import java.util.UUID

/** A real file backed DataStore, read again by a new repo like the app after a restart. */
class DataSourcesRepoStoreTest : BaseTest() {

    private val json = SerializationModule().json()

    private lateinit var storeFile: File
    private lateinit var storeScope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>

    private val access = MutableStateFlow<AccessState?>(dataSourcesAccess())
    private val session = MutableStateFlow<SessionState>(SessionState.Active(INSTALLATION_ID))
    private val compat = MutableStateFlow<CompatState>(CompatState.Ok)

    @BeforeEach
    fun setup() {
        storeFile = File(IO_TEST_BASEDIR, "data-sources-${UUID.randomUUID()}.preferences_pb").apply {
            parentFile?.mkdirs()
            delete()
        }
        storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        dataStore = PreferenceDataStoreFactory.create(scope = storeScope, produceFile = { storeFile })
    }

    @AfterEach
    fun teardown() {
        runBlocking { storeScope.coroutineContext.job.cancelAndJoin() }
        storeFile.delete()
    }

    private suspend fun reopenStore() {
        storeScope.coroutineContext.job.cancelAndJoin()
        storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        dataStore = PreferenceDataStoreFactory.create(scope = storeScope, produceFile = { storeFile })
    }

    private fun createRepo(fetch: suspend () -> DataSourcesResponse = { error("unexpected fetch") }) =
        DataSourcesRepo(
            dataStore = dataStore,
            json = json,
            accessState = access,
            sessionState = session,
            compatState = compat,
            fetch = fetch,
        )

    @Test
    fun `cached sources show while a refresh runs and survive restarts`() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            createRepo { DataSourcesResponse(listOf(A, B)) }.refresh() shouldBe RefreshResult.UPDATED

            val fetchStarted = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<DataSourcesResponse>()
            reopenStore()
            val restarted = createRepo {
                fetchStarted.complete(Unit)
                answer.await()
            }
            val refresh = async { restarted.refresh() }
            fetchStarted.await()

            val emissions = Channel<List<DataSourceDto>?>(Channel.UNLIMITED)
            val collector = launch { restarted.sources.collect { emissions.send(it) } }
            emissions.receive() shouldBe listOf(A, B)

            answer.complete(DataSourcesResponse(listOf(C, B)))
            refresh.await() shouldBe RefreshResult.UPDATED
            emissions.receive() shouldBe listOf(C, B)
            collector.cancelAndJoin()

            reopenStore()
            val again = createRepo { DataSourcesResponse(emptyList()) }
            again.sources.first() shouldBe listOf(C, B)

            again.refresh() shouldBe RefreshResult.UPDATED
            again.sources.first() shouldBe emptyList<DataSourceDto>()
            reopenStore()
            createRepo().sources.first() shouldBe emptyList<DataSourceDto>()
        }
    }

    @Test
    fun `nothing cached reads as null`() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            createRepo().sources.first().shouldBeNull()
        }
    }

    @Test
    fun `a corrupt cache reads as null`() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            dataStore.edit { it[stringPreferencesKey(DataSourcesRepo.KEY_CACHE)] = """[{"id":"a","name":""" }
            createRepo().sources.first().shouldBeNull()
        }
    }

    companion object {
        private const val TIMEOUT_MS = 10_000L
    }
}
