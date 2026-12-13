package eu.darken.apl.watch.core.server

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import eu.darken.apl.common.datastore.createValue
import eu.darken.apl.common.serialization.SerializationModule
import eu.darken.apl.watch.core.WatchSettings
import eu.darken.apl.watch.core.server.WatchListSync.PendingBackfill
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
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
import java.time.Instant
import java.util.UUID

class WatchBackfillFollowUpTest : BaseTest() {

    private val json = SerializationModule().json()

    private lateinit var storeFile: File
    private val storeScopes = mutableListOf<CoroutineScope>()

    private val keyA = PendingBackfill(watchId = "watch-a", serverWatchId = "srv-a", revision = 1)
    private val keyB = PendingBackfill(watchId = "watch-b", serverWatchId = "srv-b", revision = 3)
    private val keyC = PendingBackfill(watchId = "watch-c", serverWatchId = "srv-c", revision = 2)

    private fun at(time: String): Instant = Instant.parse("2026-12-08T${time}Z")

    @BeforeEach
    fun setup() {
        storeFile = File(IO_TEST_BASEDIR, "watch-backfill-followup-${UUID.randomUUID()}.preferences_pb")
        storeFile.parentFile?.mkdirs()
        storeFile.delete()
    }

    @AfterEach
    fun teardown() {
        runBlocking { closeStores() }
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

    private fun followUpOver(store: DataStore<Preferences>): WatchBackfillFollowUp {
        val value = store.createValue<BackfillFollowUpPeriod?>(
            WatchSettings.KEY_BACKFILL_FOLLOW_UP,
            null,
            json,
            onErrorFallbackToDefault = true,
        )
        val settings = mockk<WatchSettings>()
        every { settings.backfillFollowUp } returns value
        return WatchBackfillFollowUp(settings)
    }

    @Test
    fun `slots follow the period start and restart only for new keys`() = runBlocking<Unit> {
        val followUp = followUpOver(openStore())

        followUp.wakeAt(setOf(keyA), null, at("12:00:00")) shouldBe at("12:00:30")
        followUp.wakeAt(setOf(keyA), null, at("12:00:10")) shouldBe at("12:00:30")
        followUp.wakeAt(setOf(keyA), null, at("12:00:30")) shouldBe at("12:01:30")
        followUp.wakeAt(setOf(keyA), null, at("12:01:30")) shouldBe at("12:03:30")
        followUp.wakeAt(setOf(keyA), null, at("12:03:30")) shouldBe at("12:08:30")
        followUp.wakeAt(setOf(keyA), null, at("12:08:30")) shouldBe at("12:13:30")
        followUp.wakeAt(setOf(keyA), null, at("12:13:30")) shouldBe null
        followUp.wakeAt(setOf(keyA), null, at("12:13:50")) shouldBe null

        followUp.wakeAt(setOf(keyA, keyB), null, at("12:14:00")) shouldBe at("12:14:30")
    }

    @Test
    fun `a dropped key keeps the period and its return restarts it`() = runBlocking<Unit> {
        val followUp = followUpOver(openStore())

        followUp.wakeAt(setOf(keyA, keyB), null, at("12:00:00")) shouldBe at("12:00:30")
        followUp.wakeAt(setOf(keyA), null, at("12:00:40")) shouldBe at("12:01:30")
        followUp.wakeAt(setOf(keyB), null, at("12:01:40")) shouldBe at("12:02:10")
    }

    @Test
    fun `a hold pushes the wake-up up to the period end`() = runBlocking<Unit> {
        val followUp = followUpOver(openStore())

        followUp.wakeAt(setOf(keyA), null, at("12:00:00")) shouldBe at("12:00:30")
        followUp.wakeAt(setOf(keyA), at("12:05:00"), at("12:00:40")) shouldBe at("12:05:00")
        followUp.wakeAt(setOf(keyA), at("12:01:00"), at("12:00:40")) shouldBe at("12:01:30")
        followUp.wakeAt(setOf(keyA), at("12:13:30"), at("12:00:40")) shouldBe at("12:13:30")
        followUp.wakeAt(setOf(keyA), at("12:20:00"), at("12:00:40")) shouldBe null
    }

    @Test
    fun `no pending keys clears the period`() = runBlocking<Unit> {
        val followUp = followUpOver(openStore())

        followUp.wakeAt(setOf(keyA), null, at("12:00:00")) shouldBe at("12:00:30")
        followUp.wakeAt(emptySet(), null, at("12:00:40")) shouldBe null
        followUp.isOpen(at("12:00:40")) shouldBe false

        followUp.wakeAt(setOf(keyA), null, at("12:00:50")) shouldBe at("12:01:20")
    }

    @Test
    fun `owed rollups keep the stored period and its slots`() = runBlocking<Unit> {
        val store = openStore()
        val followUp = followUpOver(store)

        followUp.wakeAt(setOf(keyA), null, at("12:00:00")) shouldBe at("12:00:30")
        followUp.wakeAt(emptySet(), null, at("12:00:40"), rollupsOwed = true) shouldBe at("12:01:30")
        followUp.wakeAt(emptySet(), at("12:05:00"), at("12:01:40"), rollupsOwed = true) shouldBe at("12:05:00")

        val raw = store.data.first()[stringPreferencesKey(WatchSettings.KEY_BACKFILL_FOLLOW_UP)]!!
        json.decodeFromString(BackfillFollowUpPeriod.serializer(), raw) shouldBe BackfillFollowUpPeriod(
            keys = setOf(keyA),
            since = at("12:00:00"),
        )
        followUp.isOpen(at("12:01:40")) shouldBe true
    }

    @Test
    fun `owed rollups without a stored period wake nothing and store nothing`() = runBlocking<Unit> {
        val store = openStore()
        val followUp = followUpOver(store)

        followUp.wakeAt(emptySet(), null, at("12:00:00"), rollupsOwed = true) shouldBe null

        store.data.first()[stringPreferencesKey(WatchSettings.KEY_BACKFILL_FOLLOW_UP)] shouldBe null
        followUp.isOpen(at("12:00:00")) shouldBe false
    }

    @Test
    fun `owed rollups past the last slot wake nothing`() = runBlocking<Unit> {
        val followUp = followUpOver(openStore())

        followUp.wakeAt(setOf(keyA), null, at("12:00:00")) shouldBe at("12:00:30")
        followUp.wakeAt(emptySet(), null, at("12:13:30"), rollupsOwed = true) shouldBe null
        followUp.isOpen(at("12:13:30")) shouldBe true
    }

    @Test
    fun `no pending keys and no owed rollups clear a period kept for owed rollups`() = runBlocking<Unit> {
        val store = openStore()
        val followUp = followUpOver(store)

        followUp.wakeAt(setOf(keyA), null, at("12:00:00")) shouldBe at("12:00:30")
        followUp.wakeAt(emptySet(), null, at("12:00:40"), rollupsOwed = true) shouldBe at("12:01:30")
        followUp.wakeAt(emptySet(), null, at("12:01:40")) shouldBe null

        store.data.first()[stringPreferencesKey(WatchSettings.KEY_BACKFILL_FOLLOW_UP)] shouldBe null
        followUp.isOpen(at("12:01:40")) shouldBe false
    }

    @Test
    fun `isOpen covers the last slot plus grace`() = runBlocking<Unit> {
        val followUp = followUpOver(openStore())

        followUp.isOpen(at("12:00:00")) shouldBe false

        followUp.wakeAt(setOf(keyA), null, at("12:00:00"))
        followUp.isOpen(at("12:00:00")) shouldBe true
        followUp.isOpen(at("12:13:30")) shouldBe true
        followUp.isOpen(at("12:14:30")) shouldBe true
        followUp.isOpen(at("12:14:31")) shouldBe false
    }

    @Test
    fun `companion isOpen ends right after the last slot plus grace`() {
        val period = BackfillFollowUpPeriod(keys = setOf(keyA), since = at("12:00:00"))

        WatchBackfillFollowUp.isOpen(period, at("12:00:00")) shouldBe true
        WatchBackfillFollowUp.isOpen(period, at("12:14:30")) shouldBe true
        WatchBackfillFollowUp.isOpen(period, at("12:14:30.001")) shouldBe false
    }

    @Test
    fun `owed rollups keep a finished key while another one is pending`() = runBlocking<Unit> {
        val followUp = followUpOver(openStore())

        followUp.wakeAt(setOf(keyA, keyB), null, at("12:00:00")) shouldBe at("12:00:30")
        followUp.wakeAt(setOf(keyB), null, at("12:00:40"), rollupsOwed = true) shouldBe at("12:01:30")
        followUp.period.first() shouldBe BackfillFollowUpPeriod(keys = setOf(keyA, keyB), since = at("12:00:00"))

        followUp.wakeAt(setOf(keyB), null, at("12:01:40")) shouldBe at("12:03:30")
        followUp.period.first() shouldBe BackfillFollowUpPeriod(keys = setOf(keyB), since = at("12:00:00"))
    }

    @Test
    fun `owed rollups without pending keys keep all stored keys`() = runBlocking<Unit> {
        val followUp = followUpOver(openStore())

        followUp.wakeAt(setOf(keyA, keyB), null, at("12:00:00")) shouldBe at("12:00:30")
        followUp.wakeAt(emptySet(), null, at("12:00:40"), rollupsOwed = true) shouldBe at("12:01:30")
        followUp.period.first() shouldBe BackfillFollowUpPeriod(keys = setOf(keyA, keyB), since = at("12:00:00"))
    }

    @Test
    fun `a new key while rollups are owed starts a new period that keeps the owed key`() = runBlocking<Unit> {
        val followUp = followUpOver(openStore())

        followUp.wakeAt(setOf(keyA, keyB), null, at("12:00:00")) shouldBe at("12:00:30")
        followUp.wakeAt(setOf(keyB), null, at("12:00:40"), rollupsOwed = true) shouldBe at("12:01:30")
        followUp.wakeAt(setOf(keyB, keyC), null, at("12:01:40"), rollupsOwed = true) shouldBe at("12:02:10")
        followUp.period.first() shouldBe BackfillFollowUpPeriod(
            keys = setOf(keyA, keyB, keyC),
            since = at("12:01:40"),
        )
    }

    @Test
    fun `a new instance continues the stored period`() = runBlocking<Unit> {
        followUpOver(openStore()).wakeAt(setOf(keyA), null, at("12:00:00")) shouldBe at("12:00:30")
        closeStores()

        val restarted = followUpOver(openStore())
        restarted.isOpen(at("12:02:00")) shouldBe true
        restarted.wakeAt(setOf(keyA), null, at("12:02:00")) shouldBe at("12:03:30")
    }

    @Test
    fun `stored period round trips through the app Json`() = runBlocking<Unit> {
        val store = openStore()
        followUpOver(store).wakeAt(setOf(keyA, keyB), null, at("12:00:00"))

        val raw = store.data.first()[stringPreferencesKey(WatchSettings.KEY_BACKFILL_FOLLOW_UP)]!!
        json.decodeFromString(BackfillFollowUpPeriod.serializer(), raw) shouldBe BackfillFollowUpPeriod(
            keys = setOf(keyA, keyB),
            since = at("12:00:00"),
        )

        val period = BackfillFollowUpPeriod(keys = setOf(keyB), since = at("08:15:42.123"))
        val encoded = json.encodeToString(BackfillFollowUpPeriod.serializer(), period)
        json.decodeFromString(BackfillFollowUpPeriod.serializer(), encoded) shouldBe period
    }

    @Test
    fun `a corrupt stored value reads as no period`() = runBlocking<Unit> {
        val store = openStore()
        store.edit { it[stringPreferencesKey(WatchSettings.KEY_BACKFILL_FOLLOW_UP)] = "{\"keys\":42}" }
        val followUp = followUpOver(store)

        followUp.isOpen(at("12:00:00")) shouldBe false
        followUp.wakeAt(setOf(keyA), null, at("12:00:00")) shouldBe at("12:00:30")
    }

    @Test
    fun `cleared period removes the stored value`() = runBlocking<Unit> {
        val store = openStore()
        val followUp = followUpOver(store)

        followUp.wakeAt(setOf(keyA), null, at("12:00:00"))
        followUp.wakeAt(emptySet(), null, at("12:00:10"))

        store.data.first()[stringPreferencesKey(WatchSettings.KEY_BACKFILL_FOLLOW_UP)] shouldBe null
        followUpOver(store).isOpen(at("12:00:20")) shouldBe false
    }
}
