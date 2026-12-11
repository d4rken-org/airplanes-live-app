package eu.darken.apl.map.core

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import eu.darken.apl.common.datastore.value
import eu.darken.apl.common.serialization.SerializationModule
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.io.File

class MapPredictedPathSettingsTest : BaseTest() {

    private val json = SerializationModule().json()

    private lateinit var storeFile: File
    private val storeScopes = mutableListOf<CoroutineScope>()

    @BeforeEach
    fun setup() {
        storeFile = File(IO_TEST_BASEDIR, "map-predicted-path-settings-${storeCounter++}.preferences_pb")
        storeFile.parentFile?.mkdirs()
        storeFile.delete()
    }

    @AfterEach
    fun teardown() {
        runBlocking { storeScopes.forEach { it.coroutineContext.job.cancelAndJoin() } }
        storeScopes.clear()
        storeFile.delete()
    }

    private fun openStore(): DataStore<Preferences> {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { storeScopes.add(it) }
        return PreferenceDataStoreFactory.create(scope = scope, produceFile = { storeFile })
    }

    @Test
    fun `predicted path is off by default`() = runBlocking<Unit> {
        val settings = MapSettings(openStore(), json)

        settings.isPredictedPathEnabled.value() shouldBe false
    }

    @Test
    fun `switching it on survives a new settings instance`() = runBlocking<Unit> {
        val store = openStore()
        MapSettings(store, json).isPredictedPathEnabled.value(true)

        MapSettings(store, json).isPredictedPathEnabled.value() shouldBe true
        store.data.first()[booleanPreferencesKey("map.native.predicted.path.enabled")] shouldBe true
    }

    companion object {
        private var storeCounter = 0
    }
}
