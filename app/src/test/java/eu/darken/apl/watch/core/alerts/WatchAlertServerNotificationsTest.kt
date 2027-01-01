package eu.darken.apl.watch.core.alerts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnitSetting
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.GeneralSettings
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.filter.WatchAlertSettings.AircraftEvent
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldStartWith
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import testhelper.coroutine.TestDispatcherProvider
import testhelper.watch.filterWatchRow
import testhelper.watch.aircraftWatch as testAircraftWatch
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchAlertServerNotificationsTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val notificationManager = context.getSystemService(NotificationManager::class.java)
    private val aircraftRepo = mockk<AircraftRepo>().apply {
        every { cachedByHex(any()) } returns flowOf(null)
    }
    private val generalSettings = mockk<GeneralSettings>().apply {
        val aircraftUnits = mockk<DataStoreValue<AircraftUnits>>()
        every { aircraftUnits.flow } returns flowOf(AircraftUnits.AVIATION)
        every { this@apply.aircraftUnits } returns aircraftUnits
        val distanceUnit = mockk<DataStoreValue<DistanceUnitSetting>>()
        every { distanceUnit.flow } returns flowOf(DistanceUnitSetting.KILOMETERS)
        every { this@apply.distanceUnit } returns distanceUnit
    }
    private val photoLoader = mockk<WatchAlertPhotoLoader>().apply {
        coEvery { load(any(), any()) } returns null
    }

    private val details = WatchAlertAircraft(
        registration = "D-AIBL",
        aircraftType = "A319",
        operator = "Lufthansa",
        squawk = "7700",
        altitudeFt = 35_000,
        onGround = false,
        groundSpeedKt = 451.0,
        verticalRateFpm = -1_200,
        trackDeg = 271.0,
    )

    private lateinit var db: WatchDatabase

    /** Created on first use, so a test can set up channels of an earlier version first. */
    private val channels by lazy { WatchAlertChannels(context, notificationManager) }
    private val notifications by lazy { create() }

    private fun create() = WatchAlertNotifications(
        context = context,
        notificationManager = notificationManager,
        dispatcherProvider = TestDispatcherProvider(),
        aircraftRepo = aircraftRepo,
        generalSettings = generalSettings,
        photoLoader = photoLoader,
        channels = channels,
        clock = clock,
    )

    private var manualElapsedMs = 0L

    /** Moved by hand, or the test scheduler's virtual time after [useVirtualTime]. */
    private var elapsedMs: () -> Long = { manualElapsedMs }
    private val clock = object : MonotonicClock {
        override fun elapsed(): Long = elapsedMs()
    }

    private fun TestScope.useVirtualTime() {
        elapsedMs = { testScheduler.currentTime }
    }

    private fun budget(deadlineElapsed: Long? = null) = WatchAlertPhotoBudget(clock, deadlineElapsed)

    @Before
    fun setup() {
        context.deleteDatabase("watch")
        db = WatchDatabase(context)
    }

    @After
    fun teardown() {
        context.deleteDatabase("watch")
    }

    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private fun Notification.template() = extras.getString(Notification.EXTRA_TEMPLATE)

    private fun Notification.openIntent() = shadowOf(contentIntent).savedIntent

    private fun posted(tag: String) = shadowOf(notificationManager).getNotification(tag, WatchAlertNotifications.SERVER_ALERT_ID)

    private fun channel(id: String) = notificationManager.getNotificationChannel(id)

    private val alertsId = WatchAlertChannels.CHANNEL_ALERTS_ID
    private val missedId = WatchAlertChannels.CHANNEL_MISSED_ID

    /** The ids earlier versions created their channels under: one for all, later one per watch type. */
    private val oldPrefix = "${BuildConfigWrap.APPLICATION_ID}.notification.channel.watch"
    private val legacyChannelId = "$oldPrefix.monitor"
    private val typeChannelIds = listOf("aircraft", "flight", "location", "squawk").map { "$oldPrefix.$it" }

    private fun oldChannel(id: String, importance: Int) {
        NotificationChannel(id, "Old", importance)
            .run { notificationManager.createNotificationChannel(this) }
    }

    private fun legacyChannel(importance: Int) = oldChannel(legacyChannelId, importance)

    private fun typeChannels(vararg importance: Int) {
        typeChannelIds.zip(importance.toList()).forEach { (id, value) -> oldChannel(id, value) }
    }

    private fun groupChannelIds() = notificationManager.notificationChannels
        .filter { it.group == WatchAlertChannels.GROUP_ID }
        .map { it.id }

    private fun importances() = channel(alertsId).importance to channel(missedId).importance

    private fun photo() = WatchAlertPhoto(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888), "Jane Doe")

    private fun aircraftWatch(hex: String = "3c65a3", lastRegistration: String? = null) = testAircraftWatch(id = "aircraft", hex = hex, lastRegistration = lastRegistration)

    private suspend fun location() = db.createLocation(
        latitude = 52.5,
        longitude = 13.4,
        radiusInMeters = 25_000f,
        minAltitudeFt = null,
        maxAltitudeFt = null,
        label = "Berlin",
        note = "",
    )

    @Test
    fun `a fresh install has watch alerts and missed alerts in the watchlist group`() {
        create()

        notificationManager.getNotificationChannelGroup(WatchAlertChannels.GROUP_ID).name shouldBe "Watchlist alerts"
        groupChannelIds() shouldContainExactlyInAnyOrder listOf(alertsId, missedId)
        channel(alertsId).name shouldBe "Watch alerts"
        channel(missedId).name shouldBe "Missed alerts"
        importances() shouldBe (NotificationManager.IMPORTANCE_DEFAULT to NotificationManager.IMPORTANCE_LOW)
        (typeChannelIds + legacyChannelId).forEach { channel(it).shouldBeNull() }
    }

    @Test
    fun `the channels per watch type are deleted`() {
        typeChannels(
            NotificationManager.IMPORTANCE_DEFAULT,
            NotificationManager.IMPORTANCE_DEFAULT,
            NotificationManager.IMPORTANCE_DEFAULT,
            NotificationManager.IMPORTANCE_DEFAULT,
        )

        create()

        typeChannelIds.forEach {
            channel(it).shouldBeNull()
            shadowOf(notificationManager).isChannelDeleted(it) shouldBe true
        }
        groupChannelIds() shouldContainExactlyInAnyOrder listOf(alertsId, missedId)
        importances() shouldBe (NotificationManager.IMPORTANCE_DEFAULT to NotificationManager.IMPORTANCE_LOW)
    }

    @Test
    fun `four silenced channels per watch type keep the alerts silent`() {
        typeChannels(
            NotificationManager.IMPORTANCE_LOW,
            NotificationManager.IMPORTANCE_LOW,
            NotificationManager.IMPORTANCE_LOW,
            NotificationManager.IMPORTANCE_LOW,
        )

        create()

        importances() shouldBe (NotificationManager.IMPORTANCE_LOW to NotificationManager.IMPORTANCE_LOW)
        typeChannelIds.forEach { channel(it).shouldBeNull() }
    }

    @Test
    fun `four blocked channels per watch type keep watch alerts blocked, missed alerts at low`() {
        typeChannels(
            NotificationManager.IMPORTANCE_NONE,
            NotificationManager.IMPORTANCE_NONE,
            NotificationManager.IMPORTANCE_NONE,
            NotificationManager.IMPORTANCE_NONE,
        )

        create()

        importances() shouldBe (NotificationManager.IMPORTANCE_NONE to NotificationManager.IMPORTANCE_LOW)
        typeChannelIds.forEach { channel(it).shouldBeNull() }
    }

    @Test
    fun `channels per watch type set one by one leave watch alerts at the default`() {
        typeChannels(
            NotificationManager.IMPORTANCE_DEFAULT,
            NotificationManager.IMPORTANCE_LOW,
            NotificationManager.IMPORTANCE_NONE,
            NotificationManager.IMPORTANCE_HIGH,
        )

        create()

        importances() shouldBe (NotificationManager.IMPORTANCE_DEFAULT to NotificationManager.IMPORTANCE_LOW)
        typeChannelIds.forEach { channel(it).shouldBeNull() }
    }

    @Test
    fun `three silenced channels per watch type leave watch alerts at the default`() {
        typeChannels(
            NotificationManager.IMPORTANCE_LOW,
            NotificationManager.IMPORTANCE_LOW,
            NotificationManager.IMPORTANCE_LOW,
        )

        create()

        importances() shouldBe (NotificationManager.IMPORTANCE_DEFAULT to NotificationManager.IMPORTANCE_LOW)
    }

    @Test
    fun `an existing watch alerts channel keeps its importance`() {
        oldChannel(alertsId, NotificationManager.IMPORTANCE_DEFAULT)
        typeChannels(
            NotificationManager.IMPORTANCE_NONE,
            NotificationManager.IMPORTANCE_NONE,
            NotificationManager.IMPORTANCE_NONE,
            NotificationManager.IMPORTANCE_NONE,
        )

        create()

        channel(alertsId).importance shouldBe NotificationManager.IMPORTANCE_DEFAULT
        typeChannelIds.forEach { channel(it).shouldBeNull() }
    }

    @Test
    fun `an existing missed alerts channel keeps its importance when four blocked type channels are inherited`() {
        listOf("aircraft", "flight", "location", "squawk").forEach {
            oldChannel("$oldPrefix.$it", NotificationManager.IMPORTANCE_NONE)
        }
        oldChannel("$oldPrefix.missed", NotificationManager.IMPORTANCE_LOW)
        WatchAlertChannels.CHANNEL_MISSED_ID shouldBe "$oldPrefix.missed"

        WatchAlertChannels(context, notificationManager)

        notificationManager.getNotificationChannel(WatchAlertChannels.CHANNEL_ALERTS_ID).importance shouldBe
                NotificationManager.IMPORTANCE_NONE
        notificationManager.getNotificationChannel(WatchAlertChannels.CHANNEL_MISSED_ID).importance shouldBe
                NotificationManager.IMPORTANCE_LOW
    }

    @Test
    fun `the channel of earlier versions is deleted`() {
        legacyChannel(NotificationManager.IMPORTANCE_DEFAULT)

        create()

        channel(legacyChannelId).shouldBeNull()
        shadowOf(notificationManager).isChannelDeleted(legacyChannelId) shouldBe true
        groupChannelIds() shouldContainExactlyInAnyOrder listOf(alertsId, missedId)
        importances() shouldBe (NotificationManager.IMPORTANCE_DEFAULT to NotificationManager.IMPORTANCE_LOW)
    }

    @Test
    fun `a blocked channel of earlier versions keeps the alerts blocked`() {
        legacyChannel(NotificationManager.IMPORTANCE_NONE)

        create()

        importances() shouldBe (NotificationManager.IMPORTANCE_NONE to NotificationManager.IMPORTANCE_NONE)
        channel(legacyChannelId).shouldBeNull()
    }

    @Test
    fun `a silenced channel of earlier versions keeps the alerts silent`() {
        legacyChannel(NotificationManager.IMPORTANCE_LOW)

        create()

        importances() shouldBe (NotificationManager.IMPORTANCE_LOW to NotificationManager.IMPORTANCE_LOW)
        channel(legacyChannelId).shouldBeNull()
    }

    @Test
    fun `a minimized channel of earlier versions also minimizes the missed alerts`() {
        legacyChannel(NotificationManager.IMPORTANCE_MIN)

        create()

        importances() shouldBe (NotificationManager.IMPORTANCE_MIN to NotificationManager.IMPORTANCE_MIN)
    }

    @Test
    fun `every watch's alert posts on watch alerts, the summary on missed alerts`() = runBlocking<Unit> {
        val aircraft = db.createAircraft("3C65A3", "")
        val flight = db.createFlight("DLH4AB", "")
        val squawk = db.createSquawk("7700", "")
        val location = location()
        val filter = db.importing { insert(filterWatchRow(id = "filter")) }

        listOf(aircraft, flight, squawk, location, filter).forEach { watch ->
            notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())
        }
        notifications.postSummary(sightings = 3, watches = 2)

        listOf(aircraft, flight, squawk, location, filter).forEach { watch ->
            withClue(watch.id) { posted(watch.id).channelId shouldBe alertsId }
        }
        posted(WatchAlertNotifications.SERVER_SUMMARY_TAG).channelId shouldBe missedId
    }

    @Test
    fun `a watch with a channel of its own posts there`() = runBlocking<Unit> {
        val created = db.createFlight("DLH4AB", "")
        val channelId = channels.createCustom(created)
        db.updateChannelId(created.id, channelId)
        val watch = db.get(created.id)!!

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())

        posted(watch.id).channelId shouldBe channelId
    }

    @Test
    fun `a watch whose own channel is blocked still posts there`() = runBlocking<Unit> {
        val created = db.createFlight("DLH4AB", "")
        val channelId = channels.createCustom(created)
        db.updateChannelId(created.id, channelId)
        // As the user blocking it in the system settings
        oldChannel(channelId, NotificationManager.IMPORTANCE_NONE)
        channel(channelId).importance shouldBe NotificationManager.IMPORTANCE_NONE
        val watch = db.get(created.id)!!

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())

        posted(watch.id).channelId shouldBe channelId
    }

    @Test
    fun `a watch whose own channel is gone posts on watch alerts`() = runBlocking<Unit> {
        val created = db.createFlight("DLH4AB", "")
        db.updateChannelId(created.id, WatchAlertChannels.customChannelId(created.id))
        val watch = db.get(created.id)!!

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())

        watch.channelId shouldBe WatchAlertChannels.customChannelId(created.id)
        posted(watch.id).channelId shouldBe alertsId
    }

    @Test
    fun `a repeated alert of a watch replaces the one posted under its tag`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")

        notifications.postAlert(watch, listOf("3C65A3"), 1, null, null, null, budget())
        notifications.postAlert(watch, listOf("3C65A3"), 1, null, null, null, budget())

        val shadow = shadowOf(notificationManager)
        shadow.size() shouldBe 1
        shadow.getNotification(watch.id, WatchAlertNotifications.SERVER_ALERT_ID).title() shouldBe "3C65A3 spotted"
    }

    @Test
    fun `an alert without cached aircraft is posted with the server's count`() = runBlocking<Unit> {
        val watch = db.createSquawk("7700", "")

        notifications.postAlert(watch, emptyList(), 3, null, null, null, budget())

        posted(watch.id).title() shouldBe "Squawk 7700: 3 aircraft"
    }

    @Test
    fun `an alert shows the server's details`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, "DLH4AB", details, budget())

        posted(watch.id).apply {
            title() shouldBe "DLH4AB is airborne"
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString() shouldBe "DLH4AB"
            text() shouldBe "A319 · D-AIBL · 35,000 ft · 451 kt"
            template() shouldBe Notification.BigTextStyle::class.java.name
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString() shouldBe """
                A319 · D-AIBL · Lufthansa
                35,000 ft, descending 1,200 ft/min
                451 kt · track 271° · Squawk 7700
            """.trimIndent()
            getLargeIcon().shouldBeNull()
        }
    }

    @Test
    fun `without server details a cached aircraft names the aircraft but tells nothing of its flight`() = runBlocking<Unit> {
        every { aircraftRepo.cachedByHex("3C65A3") } returns flowOf(FakeAircraft(hex = "3C65A3"))
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())

        posted(watch.id).apply {
            text() shouldBe "A320 · D-ABCD"
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString() shouldBe "A320 · D-ABCD · Lufthansa"
        }
    }

    @Test
    fun `server details win over the cached aircraft`() = runBlocking<Unit> {
        every { aircraftRepo.cachedByHex(any()) } returns flowOf(FakeAircraft(hex = "3C65A3"))
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, details, budget())

        posted(watch.id).text() shouldBe "A319 · D-AIBL · 35,000 ft · 451 kt"
    }

    @Test
    fun `an alert without anything known has no text and no style`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())

        posted(watch.id).apply {
            title() shouldBe "DLH4AB is airborne"
            text().shouldBeNull()
            template().shouldBeNull()
        }
    }

    @Test
    fun `an alert with a photo shows it with the credit first`() = runBlocking<Unit> {
        coEvery { photoLoader.load(any(), any()) } returns photo()
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, details, budget())

        coVerify { photoLoader.load("3C65A3", "D-AIBL") }
        posted(watch.id).apply {
            template() shouldBe Notification.BigPictureStyle::class.java.name
            getLargeIcon().shouldNotBeNull()
            extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT).toString() shouldStartWith "Photo: Jane Doe"
            text() shouldBe "A319 · D-AIBL · 35,000 ft · 451 kt"
        }
    }

    @Test
    fun `an aircraft watch looks up its photo by its own hex and last registration`() = runBlocking<Unit> {
        val watch = aircraftWatch(hex = "3c65a3", lastRegistration = "D-AOLD")

        notifications.postAlert(watch, emptyList(), 1, null, null, null, budget())

        coVerify(exactly = 1) { photoLoader.load("3C65A3", "D-AOLD") }
        posted(watch.id).title() shouldBe "D-AOLD spotted"
    }

    @Test
    fun `a server snapshot without a registration takes the cached aircraft's registration`() = runBlocking<Unit> {
        every { aircraftRepo.cachedByHex("3C65A3") } returns flowOf(FakeAircraft(hex = "3C65A3", registration = "D-AIBL"))
        val photoCalls = mutableListOf<Pair<String, String?>>()
        coEvery { photoLoader.load(any(), any()) } answers {
            photoCalls += firstArg<String>() to secondArg<String?>()
            null
        }
        val watch = location()

        notifications.postAlert(
            watch,
            listOf("3C65A3"),
            1,
            null,
            null,
            WatchAlertAircraft(registration = null, aircraftType = "A320", altitudeFt = 3_200),
            budget(),
        )

        assertSoftly {
            photoCalls shouldBe listOf("3C65A3" to "D-AIBL")
            posted(watch.id).title() shouldBe "D-AIBL near Berlin"
        }
    }

    @Test
    fun `the server snapshot's registration wins over a different cached one`() = runBlocking<Unit> {
        every { aircraftRepo.cachedByHex(any()) } returns flowOf(FakeAircraft(hex = "3C65A3", registration = "D-ACACHE"))
        val photoCalls = mutableListOf<Pair<String, String?>>()
        coEvery { photoLoader.load(any(), any()) } answers {
            photoCalls += firstArg<String>() to secondArg<String?>()
            null
        }
        val watch = location()

        notifications.postAlert(watch, listOf("3C65A3"), 1, null, null, WatchAlertAircraft(registration = "D-AIBL"), budget())

        assertSoftly {
            photoCalls shouldBe listOf("3C65A3" to "D-AIBL")
            posted(watch.id).title() shouldBe "D-AIBL near Berlin"
        }
    }

    @Test
    fun `without a cached aircraft an aircraft watch uses the registration it last saw`() = runBlocking<Unit> {
        val photoCalls = mutableListOf<Pair<String, String?>>()
        coEvery { photoLoader.load(any(), any()) } answers {
            photoCalls += firstArg<String>() to secondArg<String?>()
            null
        }
        val watch = aircraftWatch(hex = "3c65a3", lastRegistration = "D-AOLD")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())

        assertSoftly {
            photoCalls shouldBe listOf("3C65A3" to "D-AOLD")
            posted(watch.id).title() shouldBe "D-AOLD spotted"
        }
    }

    @Test
    fun `an aircraft alert without aircraft ids looks up the cache by the watch's hex`() = runBlocking<Unit> {
        every { aircraftRepo.cachedByHex("3C65A3") } returns flowOf(FakeAircraft(hex = "3C65A3", registration = "D-AIBL"))
        val photoCalls = mutableListOf<Pair<String, String?>>()
        coEvery { photoLoader.load(any(), any()) } answers {
            photoCalls += firstArg<String>() to secondArg<String?>()
            null
        }
        val watch = aircraftWatch(hex = "3c65a3")

        notifications.postAlert(watch, emptyList(), 1, null, null, null, budget())

        assertSoftly {
            coVerify { aircraftRepo.cachedByHex("3C65A3") }
            photoCalls shouldBe listOf("3C65A3" to "D-AIBL")
            posted(watch.id).title() shouldBe "D-AIBL spotted"
        }
    }

    @Test
    fun `a server snapshot without a registration keeps its own flight state`() = runBlocking<Unit> {
        every { aircraftRepo.cachedByHex("3C65A3") } returns flowOf(
            FakeAircraft(hex = "3C65A3", registration = "D-AIBL", airframe = "A320", altitudeFt = 35_000, groundSpeed = 450f)
        )
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(
            watch,
            listOf("3c65a3"),
            1,
            null,
            null,
            WatchAlertAircraft(registration = " ", aircraftType = "A319", altitudeFt = 3_200, groundSpeedKt = 180.0),
            budget(),
        )

        posted(watch.id).text() shouldBe "A319 · D-AIBL · 3,200 ft · 180 kt"
    }

    @Test
    fun `an aircraft alert's sub text is the cached registration of the watch's own aircraft`() = runBlocking<Unit> {
        every { aircraftRepo.cachedByHex("3C65A3") } returns flowOf(FakeAircraft(hex = "3C65A3", registration = "D-ACARD"))
        val watch = aircraftWatch(hex = "3c65a3", lastRegistration = "D-AOLD")

        notifications.postAlert(watch, listOf("3C65A3"), 1, null, null, WatchAlertAircraft(registration = "D-AIBL"), budget())

        posted(watch.id).apply {
            title() shouldBe "D-AIBL spotted"
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString() shouldBe "D-ACARD"
        }
    }

    @Test
    fun `an alert without an aircraft looks up no photo`() = runBlocking<Unit> {
        val watch = db.createSquawk("7700", "")

        notifications.postAlert(watch, emptyList(), 2, null, null, null, budget())

        coVerify(exactly = 0) { photoLoader.load(any(), any()) }
        posted(watch.id).title() shouldBe "Squawk 7700: 2 aircraft"
    }

    @Test
    fun `a failing photo lookup still posts the alert`() = runBlocking<Unit> {
        coEvery { photoLoader.load(any(), any()) } throws IOException("offline")
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, details, budget())

        posted(watch.id).apply {
            template() shouldBe Notification.BigTextStyle::class.java.name
            getLargeIcon().shouldBeNull()
        }
    }

    @Test
    fun `a photo lookup that never answers is given up on`() = runTest {
        coEvery { photoLoader.load(any(), any()) } coAnswers { awaitCancellation() }
        val watch = db.createFlight("DLH4AB", "")
        val start = testScheduler.currentTime

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, details, budget())

        testScheduler.currentTime - start shouldBe 10_000L
        posted(watch.id).apply {
            template() shouldBe Notification.BigTextStyle::class.java.name
            getLargeIcon().shouldBeNull()
        }
    }

    @Test
    fun `after a photo lookup times out the next alerts skip the lookup for a while`() = runTest {
        useVirtualTime()
        coEvery { photoLoader.load(any(), any()) } coAnswers { awaitCancellation() }
        val first = db.createFlight("DLH4AB", "")
        val second = db.createFlight("BAW123", "")
        val third = db.createFlight("AFR456", "")

        val firstStart = testScheduler.currentTime
        notifications.postAlert(first, listOf("3c65a3"), 1, null, null, details, budget())
        testScheduler.currentTime - firstStart shouldBe 10_000L
        posted(first.id).getLargeIcon().shouldBeNull()

        val secondStart = testScheduler.currentTime
        notifications.postAlert(second, listOf("4b1814"), 1, null, null, details, budget())
        withClue("second alert's virtual time") { testScheduler.currentTime - secondStart shouldBe 0L }
        coVerify(exactly = 1) { photoLoader.load(any(), any()) }
        posted(second.id).getLargeIcon().shouldBeNull()

        testScheduler.advanceTimeBy(10.minutes)
        notifications.postAlert(third, listOf("3c65a3"), 1, null, null, details, budget())
        coVerify(exactly = 2) { photoLoader.load(any(), any()) }
        posted(third.id).getLargeIcon().shouldBeNull()
    }

    @Test
    fun `after a photo lookup fails the next alerts skip the lookup for a while`() = runBlocking<Unit> {
        coEvery { photoLoader.load(any(), any()) } throws IOException("offline")
        val first = db.createFlight("DLH4AB", "")
        val second = db.createFlight("BAW123", "")
        val third = db.createFlight("AFR456", "")

        notifications.postAlert(first, listOf("3c65a3"), 1, null, null, details, budget())
        notifications.postAlert(second, listOf("4b1814"), 1, null, null, details, budget())
        coVerify(exactly = 1) { photoLoader.load(any(), any()) }
        posted(second.id).getLargeIcon().shouldBeNull()

        manualElapsedMs += 10.minutes.inWholeMilliseconds
        notifications.postAlert(third, listOf("3c65a3"), 1, null, null, details, budget())
        coVerify(exactly = 2) { photoLoader.load(any(), any()) }
    }

    @Test
    fun `an aircraft without a photo does not pause the next lookup`() = runBlocking<Unit> {
        val first = db.createFlight("DLH4AB", "")
        val second = db.createFlight("BAW123", "")

        notifications.postAlert(first, listOf("3c65a3"), 1, null, null, details, budget())
        notifications.postAlert(second, listOf("4b1814"), 1, null, null, details, budget())

        coVerify(exactly = 2) { photoLoader.load(any(), any()) }
    }

    @Test
    fun `the summary is posted under a tag of its own`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        notifications.postAlert(watch, listOf("3C65A3"), 1, null, null, null, budget())

        notifications.postSummary(sightings = 3, watches = 2)

        val shadow = shadowOf(notificationManager)
        shadow.size() shouldBe 2
        shadow.getNotification(WatchAlertNotifications.SERVER_SUMMARY_TAG, WatchAlertNotifications.SERVER_ALERT_ID).text() shouldBe
                "3 sightings across 2 watches"
    }

    @Test
    fun `a location alert names its aircraft by the uppercase hex`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())

        posted(watch.id).title() shouldBe "3C65A3 near Berlin"
    }

    @Test
    fun `a location alert with several aircraft names the first and counts the rest`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, listOf("3c65a3", "4b1814"), 4, null, null, null, budget())

        posted(watch.id).title() shouldBe "3C65A3 and 3 more near Berlin"
    }

    @Test
    fun `a location alert names its aircraft by the callsign the server gave`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, "DLH4AB", null, budget())

        posted(watch.id).title() shouldBe "DLH4AB near Berlin"
    }

    @Test
    fun `a location alert with several aircraft names the first by its callsign`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, listOf("3c65a3", "4b1814"), 4, null, "DLH4AB", null, budget())

        posted(watch.id).title() shouldBe "DLH4AB and 3 more near Berlin"
    }

    @Test
    fun `a location alert named by callsign still opens the aircraft by its hex`() = runBlocking<Unit> {
        val watch = location()
        val observedAt = Instant.parse("2026-11-18T10:15:30Z")

        notifications.postAlert(watch, listOf("3c65a3"), 1, observedAt, "DLH4AB", null, budget())

        posted(watch.id).openIntent().apply {
            getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX) shouldBe "3C65A3"
            getLongExtra(WatchAlertNotifications.ARG_OBSERVED_AT, -1L) shouldBe observedAt.toEpochMilli()
        }
    }

    @Test
    fun `a location alert without aircraft ids keeps the count`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, emptyList(), 2, null, null, null, budget())

        posted(watch.id).title() shouldBe "2 aircraft near Berlin"
    }

    @Test
    fun `a location alert opens its first aircraft at the time it was seen`() = runBlocking<Unit> {
        val watch = location()
        val observedAt = Instant.parse("2026-11-18T10:15:30Z")

        notifications.postAlert(watch, listOf("3c65a3", "4b1814"), 2, observedAt, null, null, budget())

        posted(watch.id).openIntent().apply {
            action shouldBe WatchAlertNotifications.ALERT_SHOW_ACTION
            getStringExtra(WatchAlertNotifications.ARG_WATCHID) shouldBe watch.id
            getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX) shouldBe "3C65A3"
            getLongExtra(WatchAlertNotifications.ARG_OBSERVED_AT, -1L) shouldBe observedAt.toEpochMilli()
        }
    }

    @Test
    fun `a location alert without a known time carries no time`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())

        posted(watch.id).openIntent().apply {
            getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX) shouldBe "3C65A3"
            hasExtra(WatchAlertNotifications.ARG_OBSERVED_AT) shouldBe false
        }
    }

    @Test
    fun `every alert opens its matched aircraft at the time it was seen`() = runBlocking<Unit> {
        val aircraft = db.createAircraft("3C65A3", "")
        val flight = db.createFlight("DLH4AB", "")
        val squawk = db.createSquawk("7700", "")
        val location = location()
        val observedAt = Instant.parse("2026-11-18T10:15:30Z")

        listOf(aircraft, flight, squawk, location).forEach { watch ->
            notifications.postAlert(watch, listOf("3c65a3"), 1, observedAt, null, null, budget())
        }

        listOf(aircraft.id, flight.id, squawk.id, location.id).forEach { tag ->
            posted(tag).openIntent().apply {
                action shouldBe WatchAlertNotifications.ALERT_SHOW_ACTION
                getStringExtra(WatchAlertNotifications.ARG_WATCHID) shouldBe tag
                getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX) shouldBe "3C65A3"
                getLongExtra(WatchAlertNotifications.ARG_OBSERVED_AT, -1L) shouldBe observedAt.toEpochMilli()
            }
        }
    }

    @Test
    fun `an aircraft alert without aircraft ids opens the watch's own aircraft`() = runBlocking<Unit> {
        val watch = db.createAircraft("3c65a3", "")
        val observedAt = Instant.parse("2026-11-18T10:15:30Z")

        notifications.postAlert(watch, emptyList(), 1, observedAt, null, null, budget())

        posted(watch.id).openIntent().apply {
            getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX) shouldBe "3C65A3"
            getLongExtra(WatchAlertNotifications.ARG_OBSERVED_AT, -1L) shouldBe observedAt.toEpochMilli()
        }
    }

    @Test
    fun `location and squawk alerts without aircraft ids carry no aircraft to open`() = runBlocking<Unit> {
        val squawk = db.createSquawk("7700", "")
        val location = location()
        val observedAt = Instant.parse("2026-11-18T10:15:30Z")

        notifications.postAlert(squawk, emptyList(), 2, observedAt, null, null, budget())
        notifications.postAlert(location, emptyList(), 2, observedAt, null, null, budget())

        listOf(squawk.id, location.id).forEach { tag ->
            posted(tag).openIntent().apply {
                getStringExtra(WatchAlertNotifications.ARG_WATCHID) shouldBe tag
                getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX).shouldBeNull()
            }
        }
    }

    private fun postedEvent(seq: Long) =
        shadowOf(notificationManager).getNotification(WatchAlertNotifications.eventTag(seq), WatchAlertNotifications.SERVER_EVENT_ID)

    private fun postedWatchSummary(watchId: String) =
        shadowOf(notificationManager).getNotification(watchId, WatchAlertNotifications.SERVER_WATCH_SUMMARY_ID)

    private fun liveEventSeqs() = notificationManager.activeNotifications
        .filter { it.id == WatchAlertNotifications.SERVER_EVENT_ID }
        .map { it.tag.removePrefix(WatchAlertNotifications.SERVER_EVENT_TAG_PREFIX).toLong() }

    private var createdFilterWatch: Watch? = null

    private suspend fun filterWatch(): Watch = createdFilterWatch
        ?: db.importing { insert(filterWatchRow(id = "filter", note = "Heavies")) }.also { createdFilterWatch = it }

    private suspend fun postEvent(
        seq: Long,
        event: AircraftEvent = AircraftEvent.MATCHED,
        aircraftId: String = "3c65a3",
        callsign: String? = null,
        aircraft: WatchAlertAircraft? = null,
        observedAt: Instant? = null,
        photos: WatchAlertPhotoBudget = budget(),
    ) = notifications.postAircraftAlert(filterWatch(), seq, event, aircraftId, callsign, observedAt, aircraft, photos)

    @Test
    fun `an aircraft alert says what happened to the aircraft the server named`() = runBlocking<Unit> {
        postEvent(1, AircraftEvent.MATCHED, callsign = " DLH4AB ", aircraft = details)
        postEvent(2, AircraftEvent.LEFT, callsign = "DLH4AB", aircraft = details)
        postEvent(3, AircraftEvent.LOST, callsign = "DLH4AB", aircraft = details)

        assertSoftly {
            postedEvent(1).title() shouldBe "DLH4AB spotted"
            postedEvent(2).title() shouldBe "DLH4AB no longer matches"
            postedEvent(3).title() shouldBe "Lost contact with DLH4AB"
            listOf(1L, 2L, 3L).forEach { seq ->
                postedEvent(seq).apply {
                    channelId shouldBe alertsId
                    extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString() shouldBe "Heavies"
                    text() shouldBe "A319 · D-AIBL · 35,000 ft · 451 kt"
                    template() shouldBe Notification.BigTextStyle::class.java.name
                    extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString() shouldBe """
                        A319 · D-AIBL · Lufthansa
                        35,000 ft, descending 1,200 ft/min
                        451 kt · track 271° · Squawk 7700
                    """.trimIndent()
                }
            }
        }
    }

    @Test
    fun `an aircraft alert without a callsign names the aircraft by the registration the server sent`() = runBlocking<Unit> {
        postEvent(1, AircraftEvent.LEFT, aircraft = details)

        postedEvent(1).apply {
            title() shouldBe "D-AIBL no longer matches"
            text() shouldBe "A319 · 35,000 ft · 451 kt"
        }
    }

    @Test
    fun `an aircraft alert without any registration from the server names the aircraft by the cached one`() = runBlocking<Unit> {
        every { aircraftRepo.cachedByHex("3C65A3") } returns flowOf(FakeAircraft(hex = "3C65A3", registration = "D-ACACHE"))
        val photoCalls = mutableListOf<Pair<String, String?>>()
        coEvery { photoLoader.load(any(), any()) } answers {
            photoCalls += firstArg<String>() to secondArg<String?>()
            null
        }

        postEvent(1, AircraftEvent.MATCHED, aircraft = WatchAlertAircraft(aircraftType = "A319", altitudeFt = 3_200))

        assertSoftly {
            postedEvent(1).title() shouldBe "D-ACACHE spotted"
            postedEvent(1).text() shouldBe "A319 · 3,200 ft"
            photoCalls shouldBe listOf("3C65A3" to "D-ACACHE")
        }
    }

    @Test
    fun `an aircraft alert with nothing known names the aircraft by its uppercase hex`() = runBlocking<Unit> {
        postEvent(1, AircraftEvent.MATCHED, aircraftId = "3c65a3")

        postedEvent(1).title() shouldBe "3C65A3 spotted"
        coVerify { photoLoader.load("3C65A3", null) }
    }

    @Test
    fun `a lost aircraft without callsign and snapshot is named by its hex and has no text`() = runBlocking<Unit> {
        postEvent(1, AircraftEvent.LOST, aircraftId = "4b1814")

        postedEvent(1).apply {
            title() shouldBe "Lost contact with 4B1814"
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString() shouldBe "Heavies"
            text().shouldBeNull()
            template().shouldBeNull()
        }
    }

    @Test
    fun `an aircraft watch's alert of another aircraft is not named by the watch's last registration`() =
        runBlocking<Unit> {
            val photoCalls = mutableListOf<Pair<String, String?>>()
            coEvery { photoLoader.load(any(), any()) } answers {
                photoCalls += firstArg<String>() to secondArg<String?>()
                null
            }
            val watch = aircraftWatch(hex = "3c65a3", lastRegistration = "D-AIBL")

            notifications.postAircraftAlert(watch, 1L, AircraftEvent.LOST, "4b1814", null, null, null, budget())
            notifications.postAircraftAlert(watch, 2L, AircraftEvent.LOST, "3c65a3", null, null, null, budget())

            assertSoftly {
                postedEvent(1).title() shouldBe "Lost contact with 4B1814"
                postedEvent(2).title() shouldBe "Lost contact with D-AIBL"
                photoCalls shouldBe listOf("4B1814" to null, "3C65A3" to "D-AIBL")
            }
        }

    @Test
    fun `a lost alert of an aircraft watch's own aircraft is named by the registration it last saw`() =
        runBlocking<Unit> {
            val watch = aircraftWatch(hex = "3c65a3", lastRegistration = "D-AIBL")

            notifications.postAircraftAlert(
                watch, 1L, AircraftEvent.LOST, "3C65A3", null, null, null, WatchAlertPhotoBudget(clock, null),
            )

            val posted = shadowOf(notificationManager)
                .getNotification(WatchAlertNotifications.eventTag(1L), WatchAlertNotifications.SERVER_EVENT_ID)
            posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString() shouldBe "Lost contact with D-AIBL"
        }

    @Test
    fun `an aircraft alert opens its aircraft at the time it was seen`() = runBlocking<Unit> {
        val observedAt = Instant.parse("2026-11-18T10:15:30Z")

        postEvent(1, aircraftId = "3c65a3", observedAt = observedAt)
        postEvent(2, aircraftId = "4b1814")

        assertSoftly {
            postedEvent(1).openIntent().apply {
                action shouldBe WatchAlertNotifications.ALERT_SHOW_ACTION
                getStringExtra(WatchAlertNotifications.ARG_WATCHID) shouldBe "filter"
                getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX) shouldBe "3C65A3"
                getLongExtra(WatchAlertNotifications.ARG_OBSERVED_AT, -1L) shouldBe observedAt.toEpochMilli()
            }
            postedEvent(2).openIntent().apply {
                getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX) shouldBe "4B1814"
                hasExtra(WatchAlertNotifications.ARG_OBSERVED_AT) shouldBe false
            }
            postedEvent(1).contentIntent shouldNotBe postedEvent(2).contentIntent
        }
    }

    @Test
    fun `aircraft alerts of one watch stay side by side, next to its alert`() = runBlocking<Unit> {
        val watch = filterWatch()
        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())

        postEvent(1, aircraftId = "3c65a3")
        postEvent(2, aircraftId = "4b1814")

        shadowOf(notificationManager).size() shouldBe 3
        liveEventSeqs() shouldContainExactlyInAnyOrder listOf(1L, 2L)
        posted(watch.id).title() shouldBe "3C65A3 spotted"
    }

    @Test
    fun `an aircraft alert posted again replaces itself without alerting again`() = runBlocking<Unit> {
        postEvent(1, aircraftId = "3c65a3")
        postEvent(1, aircraftId = "3c65a3")

        shadowOf(notificationManager).size() shouldBe 1
        (postedEvent(1).flags and Notification.FLAG_ONLY_ALERT_ONCE) shouldBe Notification.FLAG_ONLY_ALERT_ONCE
    }

    @Test
    fun `the eleventh aircraft alert replaces the one posted first only`() = runBlocking<Unit> {
        val watch = filterWatch()
        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null, budget())
        notifications.postWatchSummary(watch, count = 2, capReached = false)
        notifications.postSummary(sightings = 3, watches = 2)

        // Posted first, not the lowest seq
        (listOf(8L) + (1L..7L) + listOf(9L, 10L, 11L)).forEach { seq ->
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            postEvent(seq)
        }

        liveEventSeqs() shouldContainExactlyInAnyOrder (1L..7L) + (9L..11L)
        posted(watch.id).shouldNotBeNull()
        postedWatchSummary(watch.id).shouldNotBeNull()
        posted(WatchAlertNotifications.SERVER_SUMMARY_TAG).shouldNotBeNull()
    }

    @Test
    fun `reposting a live aircraft alert cancels none of the others`() = runBlocking<Unit> {
        (1L..10L).forEach { seq ->
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            postEvent(seq)
        }

        postEvent(1)

        liveEventSeqs() shouldContainExactlyInAnyOrder (1L..10L).toList()
    }

    @Test
    fun `an aircraft alert on a blocked channel evicts none of the live aircraft alerts`() = runBlocking<Unit> {
        val watchA = db.importing { insert(filterWatchRow(id = "filter", note = "Heavies")) }
        (1L..10L).forEach { seq ->
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            notifications.postAircraftAlert(watchA, seq, AircraftEvent.MATCHED, "3c65a3", null, null, null, budget())
        }
        liveEventSeqs().sorted() shouldBe (1L..10L).toList()

        val created = db.createFlight("DLH4AB", "")
        val channelId = channels.createCustom(created)
        db.updateChannelId(created.id, channelId)
        // As the user blocking it in the system settings
        NotificationChannel(channelId, "Blocked", NotificationManager.IMPORTANCE_NONE)
            .run { notificationManager.createNotificationChannel(this) }
        notificationManager.getNotificationChannel(channelId).importance shouldBe NotificationManager.IMPORTANCE_NONE
        val watchB = db.get(created.id)!!

        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        notifications.postAircraftAlert(watchB, 11L, AircraftEvent.MATCHED, "4b1814", null, null, null, budget())

        liveEventSeqs() shouldContainAll (1L..10L).toList()
    }

    @Test
    fun `a watch's missed aircraft alerts are counted on missed alerts under the watch's tag`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")

        notifications.postWatchSummary(watch, count = 3, capReached = false)

        postedWatchSummary(watch.id).apply {
            channelId shouldBe missedId
            title() shouldBe "DLH4AB"
            text() shouldBe "3 more aircraft alerts"
        }
    }

    @Test
    fun `a watch that reached its hourly limit says so`() = runBlocking<Unit> {
        val watch = filterWatch()

        notifications.postWatchSummary(watch, count = 0, capReached = true)

        postedWatchSummary(watch.id).apply {
            title() shouldBe "Heavies"
            text() shouldBe "Hourly alert limit reached, later aircraft weren't reported"
        }
    }

    @Test
    fun `a watch's missed alerts and its hourly limit are told together, the newest replacing the last`() =
        runBlocking<Unit> {
            val watch = filterWatch()

            notifications.postWatchSummary(watch, count = 1, capReached = false)
            notifications.postWatchSummary(watch, count = 2, capReached = true)

            shadowOf(notificationManager).size() shouldBe 1
            postedWatchSummary(watch.id).apply {
                text() shouldBe "2 more aircraft alerts · Hourly alert limit reached, later aircraft weren't reported"
                extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString() shouldBe
                        "2 more aircraft alerts\nHourly alert limit reached, later aircraft weren't reported"
            }
        }

    @Test
    fun `a watch without missed alerts and below its limit posts nothing`() = runBlocking<Unit> {
        notifications.postWatchSummary(filterWatch(), count = 0, capReached = false)

        shadowOf(notificationManager).size() shouldBe 0
    }

    @Test
    fun `each watch's summary opens its own watch, and its alert keeps its own extras`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")
        val other = db.createSquawk("7700", "")
        val observedAt = Instant.parse("2026-11-18T10:15:30Z")

        notifications.postAlert(watch, listOf("3c65a3"), 1, observedAt, null, null, budget())
        notifications.postWatchSummary(watch, count = 2, capReached = false)
        notifications.postWatchSummary(other, count = 1, capReached = false)

        val summaries = listOf(watch, other).associate { it.id to postedWatchSummary(it.id) }
        assertSoftly {
            summaries.forEach { (id, summary) ->
                withClue(id) {
                    summary.openIntent().apply {
                        action shouldBe WatchAlertNotifications.ALERT_SHOW_ACTION
                        data.shouldNotBeNull().toString() shouldEndWith "/$id"
                        getStringExtra(WatchAlertNotifications.ARG_WATCHID) shouldBe id
                        hasExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX) shouldBe false
                        hasExtra(WatchAlertNotifications.ARG_OBSERVED_AT) shouldBe false
                    }
                }
            }
            summaries.getValue(watch.id).openIntent().data shouldNotBe summaries.getValue(other.id).openIntent().data
            summaries.getValue(watch.id).contentIntent shouldNotBe summaries.getValue(other.id).contentIntent
            posted(watch.id).contentIntent shouldNotBe summaries.getValue(watch.id).contentIntent
            posted(watch.id).openIntent().apply {
                getStringExtra(WatchAlertNotifications.ARG_WATCHID) shouldBe watch.id
                getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX) shouldBe "3C65A3"
                getLongExtra(WatchAlertNotifications.ARG_OBSERVED_AT, -1L) shouldBe observedAt.toEpochMilli()
            }
        }
    }

    @Test
    fun `alerts stop looking up photos once the run spent its photo time`() = runTest {
        useVirtualTime()
        coEvery { photoLoader.load(any(), any()) } coAnswers {
            delay(9_000)
            photo()
        }
        val watch = db.createFlight("DLH4AB", "")
        val photos = budget()

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, details, photos)
        posted(watch.id).getLargeIcon().shouldNotBeNull()
        postEvent(1, photos = photos)
        postedEvent(1).getLargeIcon().shouldNotBeNull()

        // 2 s left, too little for the lookup
        val shortened = testScheduler.currentTime
        postEvent(2, photos = photos)
        withClue("shortened lookup's virtual time") { testScheduler.currentTime - shortened shouldBe 2_000L }
        postedEvent(2).getLargeIcon().shouldBeNull()

        val spent = testScheduler.currentTime
        postEvent(3, photos = photos)
        withClue("spent budget's virtual time") { testScheduler.currentTime - spent shouldBe 0L }
        coVerify(exactly = 3) { photoLoader.load(any(), any()) }
        postedEvent(3).getLargeIcon().shouldBeNull()

        // The shortened lookup paused nothing, the next run looks up again
        postEvent(4, photos = budget())
        coVerify(exactly = 4) { photoLoader.load(any(), any()) }
        postedEvent(4).getLargeIcon().shouldNotBeNull()
    }

    @Test
    fun `a lookup too close to the run's deadline is skipped`() = runTest {
        useVirtualTime()
        coEvery { photoLoader.load(any(), any()) } returns photo()

        postEvent(1, photos = budget(deadlineElapsed = testScheduler.currentTime + 6_000))

        coVerify(exactly = 0) { photoLoader.load(any(), any()) }
        postedEvent(1).getLargeIcon().shouldBeNull()
    }

    @Test
    fun `a lookup before the run's deadline gets the time left before it, and timing out then pauses nothing`() = runTest {
        useVirtualTime()
        coEvery { photoLoader.load(any(), any()) } coAnswers { awaitCancellation() }

        val start = testScheduler.currentTime
        postEvent(1, photos = budget(deadlineElapsed = start + 12_000))
        testScheduler.currentTime - start shouldBe 7_000L

        postEvent(2, photos = budget())
        coVerify(exactly = 2) { photoLoader.load(any(), any()) }
    }

    @Test
    fun `an aircraft alert's lookup that times out with the full time pauses the next lookups`() = runTest {
        useVirtualTime()
        coEvery { photoLoader.load(any(), any()) } coAnswers { awaitCancellation() }

        val start = testScheduler.currentTime
        postEvent(1, photos = budget())
        testScheduler.currentTime - start shouldBe 10_000L

        postEvent(2, photos = budget())
        coVerify(exactly = 1) { photoLoader.load(any(), any()) }
    }
}
