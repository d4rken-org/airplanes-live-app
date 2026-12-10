package eu.darken.apl.map.core

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.floatPreferencesKey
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

class MapSizeSettingsTest : BaseTest() {

    private val json = SerializationModule().json()

    private lateinit var storeFile: File
    private val storeScopes = mutableListOf<CoroutineScope>()

    @BeforeEach
    fun setup() {
        storeFile = File(IO_TEST_BASEDIR, "map-size-settings-${storeCounter++}.preferences_pb")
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

    private suspend fun closeStores() {
        storeScopes.forEach { it.coroutineContext.job.cancelAndJoin() }
        storeScopes.clear()
    }

    @Test
    fun `defaults are 1`() = runBlocking<Unit> {
        val settings = MapSettings(openStore(), json)

        settings.mapTextScale.value() shouldBe 1f
        settings.mapIconScale.value() shouldBe 1f
    }

    @Test
    fun `stored factors survive a new settings instance`() = runBlocking<Unit> {
        val first = MapSettings(openStore(), json)
        first.mapTextScale.value(1.25f)
        first.mapIconScale.value(0.8f)
        closeStores()

        val store = openStore()
        val second = MapSettings(store, json)

        second.mapTextScale.value() shouldBe 1.25f
        second.mapIconScale.value() shouldBe 0.8f
        store.data.first().apply {
            this[floatPreferencesKey("map.native.text.scale")] shouldBe 1.25f
            this[floatPreferencesKey("map.native.icon.scale")] shouldBe 0.8f
        }
    }

    companion object {
        private var storeCounter = 0
    }
}
