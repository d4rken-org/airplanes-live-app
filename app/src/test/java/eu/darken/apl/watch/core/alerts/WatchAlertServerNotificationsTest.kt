package eu.darken.apl.watch.core.alerts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnitSetting
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.GeneralSettings
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.db.types.AircraftWatchEntity
import eu.darken.apl.watch.core.db.types.BaseWatchEntity
import eu.darken.apl.watch.core.types.AircraftWatch
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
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
import java.io.IOException
import java.time.Duration
import java.time.Instant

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
    private val notifications by lazy { create() }

    private fun create() = WatchAlertNotifications(
        context = context,
        notificationManager = notificationManager,
        dispatcherProvider = TestDispatcherProvider(),
        aircraftRepo = aircraftRepo,
        generalSettings = generalSettings,
        photoLoader = photoLoader,
    )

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

    private val alertChannels = listOf(
        WatchAlertNotifications.CHANNEL_AIRCRAFT_ID,
        WatchAlertNotifications.CHANNEL_FLIGHT_ID,
        WatchAlertNotifications.CHANNEL_LOCATION_ID,
        WatchAlertNotifications.CHANNEL_SQUAWK_ID,
    )

    /** The id earlier versions created their one channel under. */
    private val legacyChannelId = "${BuildConfigWrap.APPLICATION_ID}.notification.channel.watch.monitor"

    private fun legacyChannel(importance: Int) {
        NotificationChannel(legacyChannelId, "Watchlist alerts", importance)
            .run { notificationManager.createNotificationChannel(this) }
    }

    private fun photo() = WatchAlertPhoto(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888), "Jane Doe")

    private fun aircraftWatch(hex: String = "3c65a3", lastRegistration: String? = null) = AircraftWatch(
        BaseWatchEntity(id = "aircraft", watchType = AircraftWatchEntity.TYPE_KEY),
        AircraftWatchEntity(id = "aircraft", hexCode = hex, lastRegistration = lastRegistration),
    )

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
    fun `the alert channels sit in the watchlist group`() {
        create()

        notificationManager.getNotificationChannelGroup(WatchAlertNotifications.GROUP_ID).name shouldBe "Watchlist alerts"
        notificationManager.notificationChannels
            .filter { it.group == WatchAlertNotifications.GROUP_ID }
            .map { it.id } shouldContainExactlyInAnyOrder alertChannels + WatchAlertNotifications.CHANNEL_MISSED_ID
        alertChannels.forEach { channel(it).importance shouldBe NotificationManager.IMPORTANCE_DEFAULT }
        channel(WatchAlertNotifications.CHANNEL_MISSED_ID).importance shouldBe NotificationManager.IMPORTANCE_LOW
        channel(WatchAlertNotifications.CHANNEL_AIRCRAFT_ID).name shouldBe "Aircraft alerts"
        channel(WatchAlertNotifications.CHANNEL_FLIGHT_ID).name shouldBe "Callsign alerts"
        channel(WatchAlertNotifications.CHANNEL_LOCATION_ID).name shouldBe "Location alerts"
        channel(WatchAlertNotifications.CHANNEL_SQUAWK_ID).name shouldBe "Squawk alerts"
        channel(WatchAlertNotifications.CHANNEL_MISSED_ID).name shouldBe "Missed alerts"
    }

    @Test
    fun `the channel of earlier versions is deleted`() {
        legacyChannel(NotificationManager.IMPORTANCE_DEFAULT)

        create()

        channel(legacyChannelId).shouldBeNull()
        shadowOf(notificationManager).isChannelDeleted(legacyChannelId) shouldBe true
        alertChannels.forEach { channel(it).importance shouldBe NotificationManager.IMPORTANCE_DEFAULT }
        channel(WatchAlertNotifications.CHANNEL_MISSED_ID).importance shouldBe NotificationManager.IMPORTANCE_LOW
    }

    @Test
    fun `a blocked channel of earlier versions keeps the alerts blocked`() {
        legacyChannel(NotificationManager.IMPORTANCE_NONE)

        create()

        alertChannels.forEach { channel(it).importance shouldBe NotificationManager.IMPORTANCE_NONE }
        channel(WatchAlertNotifications.CHANNEL_MISSED_ID).importance shouldBe NotificationManager.IMPORTANCE_NONE
        channel(legacyChannelId).shouldBeNull()
    }

    @Test
    fun `a silenced channel of earlier versions keeps the alerts silent`() {
        legacyChannel(NotificationManager.IMPORTANCE_LOW)

        create()

        alertChannels.forEach { channel(it).importance shouldBe NotificationManager.IMPORTANCE_LOW }
        channel(WatchAlertNotifications.CHANNEL_MISSED_ID).importance shouldBe NotificationManager.IMPORTANCE_LOW
    }

    @Test
    fun `a minimized channel of earlier versions also minimizes the missed alerts`() {
        legacyChannel(NotificationManager.IMPORTANCE_MIN)

        create()

        alertChannels.forEach { channel(it).importance shouldBe NotificationManager.IMPORTANCE_MIN }
        channel(WatchAlertNotifications.CHANNEL_MISSED_ID).importance shouldBe NotificationManager.IMPORTANCE_MIN
    }

    @Test
    fun `each alert posts on its watch type's channel, the summary on missed alerts`() = runBlocking<Unit> {
        val aircraft = db.createAircraft("3C65A3", "")
        val flight = db.createFlight("DLH4AB", "")
        val squawk = db.createSquawk("7700", "")
        val location = location()

        notifications.postAlert(aircraft, listOf("3c65a3"), 1, null, null, null)
        notifications.postAlert(flight, listOf("3c65a3"), 1, null, null, null)
        notifications.postAlert(squawk, listOf("3c65a3"), 1, null, null, null)
        notifications.postAlert(location, listOf("3c65a3"), 1, null, null, null)
        notifications.postSummary(sightings = 3, watches = 2)

        posted(aircraft.id).channelId shouldBe WatchAlertNotifications.CHANNEL_AIRCRAFT_ID
        posted(flight.id).channelId shouldBe WatchAlertNotifications.CHANNEL_FLIGHT_ID
        posted(squawk.id).channelId shouldBe WatchAlertNotifications.CHANNEL_SQUAWK_ID
        posted(location.id).channelId shouldBe WatchAlertNotifications.CHANNEL_LOCATION_ID
        posted(WatchAlertNotifications.SERVER_SUMMARY_TAG).channelId shouldBe WatchAlertNotifications.CHANNEL_MISSED_ID
    }

    @Test
    fun `a repeated alert of a watch replaces the one posted under its tag`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")

        notifications.postAlert(watch, listOf("3C65A3"), 1, null, null, null)
        notifications.postAlert(watch, listOf("3C65A3"), 1, null, null, null)

        val shadow = shadowOf(notificationManager)
        shadow.size() shouldBe 1
        shadow.getNotification(watch.id, WatchAlertNotifications.SERVER_ALERT_ID).title() shouldBe "3C65A3 spotted"
    }

    @Test
    fun `an alert without cached aircraft is posted with the server's count`() = runBlocking<Unit> {
        val watch = db.createSquawk("7700", "")

        notifications.postAlert(watch, emptyList(), 3, null, null, null)

        posted(watch.id).title() shouldBe "Squawk 7700: 3 aircraft"
    }

    @Test
    fun `an alert shows the server's details`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, "DLH4AB", details)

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

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null)

        posted(watch.id).apply {
            text() shouldBe "A320 · D-ABCD"
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString() shouldBe "A320 · D-ABCD · Lufthansa"
        }
    }

    @Test
    fun `server details win over the cached aircraft`() = runBlocking<Unit> {
        every { aircraftRepo.cachedByHex(any()) } returns flowOf(FakeAircraft(hex = "3C65A3"))
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, details)

        posted(watch.id).text() shouldBe "A319 · D-AIBL · 35,000 ft · 451 kt"
    }

    @Test
    fun `an alert without anything known has no text and no style`() = runBlocking<Unit> {
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null)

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

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, details)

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

        notifications.postAlert(watch, emptyList(), 1, null, null, null)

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

        notifications.postAlert(watch, listOf("3C65A3"), 1, null, null, WatchAlertAircraft(registration = "D-AIBL"))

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

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null)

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

        notifications.postAlert(watch, emptyList(), 1, null, null, null)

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
        )

        posted(watch.id).text() shouldBe "A319 · D-AIBL · 3,200 ft · 180 kt"
    }

    @Test
    fun `an aircraft alert's sub text is the cached registration of the watch's own aircraft`() = runBlocking<Unit> {
        every { aircraftRepo.cachedByHex("3C65A3") } returns flowOf(FakeAircraft(hex = "3C65A3", registration = "D-ACARD"))
        val watch = aircraftWatch(hex = "3c65a3", lastRegistration = "D-AOLD")

        notifications.postAlert(watch, listOf("3C65A3"), 1, null, null, WatchAlertAircraft(registration = "D-AIBL"))

        posted(watch.id).apply {
            title() shouldBe "D-AIBL spotted"
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString() shouldBe "D-ACARD"
        }
    }

    @Test
    fun `an alert without an aircraft looks up no photo`() = runBlocking<Unit> {
        val watch = db.createSquawk("7700", "")

        notifications.postAlert(watch, emptyList(), 2, null, null, null)

        coVerify(exactly = 0) { photoLoader.load(any(), any()) }
        posted(watch.id).title() shouldBe "Squawk 7700: 2 aircraft"
    }

    @Test
    fun `a failing photo lookup still posts the alert`() = runBlocking<Unit> {
        coEvery { photoLoader.load(any(), any()) } throws IOException("offline")
        val watch = db.createFlight("DLH4AB", "")

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, details)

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

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, details)

        testScheduler.currentTime - start shouldBe 10_000L
        posted(watch.id).apply {
            template() shouldBe Notification.BigTextStyle::class.java.name
            getLargeIcon().shouldBeNull()
        }
    }

    @Test
    fun `after a photo lookup times out the next alerts skip the lookup for a while`() = runTest {
        coEvery { photoLoader.load(any(), any()) } coAnswers { awaitCancellation() }
        val first = db.createFlight("DLH4AB", "")
        val second = db.createFlight("BAW123", "")
        val third = db.createFlight("AFR456", "")

        val firstStart = testScheduler.currentTime
        notifications.postAlert(first, listOf("3c65a3"), 1, null, null, details)
        testScheduler.currentTime - firstStart shouldBe 10_000L
        posted(first.id).getLargeIcon().shouldBeNull()

        val secondStart = testScheduler.currentTime
        notifications.postAlert(second, listOf("4b1814"), 1, null, null, details)
        withClue("second alert's virtual time") { testScheduler.currentTime - secondStart shouldBe 0L }
        coVerify(exactly = 1) { photoLoader.load(any(), any()) }
        posted(second.id).getLargeIcon().shouldBeNull()

        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        notifications.postAlert(third, listOf("3c65a3"), 1, null, null, details)
        coVerify(exactly = 2) { photoLoader.load(any(), any()) }
        posted(third.id).getLargeIcon().shouldBeNull()
    }

    @Test
    fun `after a photo lookup fails the next alerts skip the lookup for a while`() = runBlocking<Unit> {
        coEvery { photoLoader.load(any(), any()) } throws IOException("offline")
        val first = db.createFlight("DLH4AB", "")
        val second = db.createFlight("BAW123", "")
        val third = db.createFlight("AFR456", "")

        notifications.postAlert(first, listOf("3c65a3"), 1, null, null, details)
        notifications.postAlert(second, listOf("4b1814"), 1, null, null, details)
        coVerify(exactly = 1) { photoLoader.load(any(), any()) }
        posted(second.id).getLargeIcon().shouldBeNull()

        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        notifications.postAlert(third, listOf("3c65a3"), 1, null, null, details)
        coVerify(exactly = 2) { photoLoader.load(any(), any()) }
    }

    @Test
    fun `an aircraft without a photo does not pause the next lookup`() = runBlocking<Unit> {
        val first = db.createFlight("DLH4AB", "")
        val second = db.createFlight("BAW123", "")

        notifications.postAlert(first, listOf("3c65a3"), 1, null, null, details)
        notifications.postAlert(second, listOf("4b1814"), 1, null, null, details)

        coVerify(exactly = 2) { photoLoader.load(any(), any()) }
    }

    @Test
    fun `the summary is posted under a tag of its own`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        notifications.postAlert(watch, listOf("3C65A3"), 1, null, null, null)

        notifications.postSummary(sightings = 3, watches = 2)

        val shadow = shadowOf(notificationManager)
        shadow.size() shouldBe 2
        shadow.getNotification(WatchAlertNotifications.SERVER_SUMMARY_TAG, WatchAlertNotifications.SERVER_ALERT_ID).text() shouldBe
                "3 sightings across 2 watches"
    }

    @Test
    fun `a location alert names its aircraft by the uppercase hex`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null)

        posted(watch.id).title() shouldBe "3C65A3 near Berlin"
    }

    @Test
    fun `a location alert with several aircraft names the first and counts the rest`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, listOf("3c65a3", "4b1814"), 4, null, null, null)

        posted(watch.id).title() shouldBe "3C65A3 and 3 more near Berlin"
    }

    @Test
    fun `a location alert names its aircraft by the callsign the server gave`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, "DLH4AB", null)

        posted(watch.id).title() shouldBe "DLH4AB near Berlin"
    }

    @Test
    fun `a location alert with several aircraft names the first by its callsign`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, listOf("3c65a3", "4b1814"), 4, null, "DLH4AB", null)

        posted(watch.id).title() shouldBe "DLH4AB and 3 more near Berlin"
    }

    @Test
    fun `a location alert named by callsign still opens the aircraft by its hex`() = runBlocking<Unit> {
        val watch = location()
        val observedAt = Instant.parse("2026-11-18T10:15:30Z")

        notifications.postAlert(watch, listOf("3c65a3"), 1, observedAt, "DLH4AB", null)

        posted(watch.id).openIntent().apply {
            getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX) shouldBe "3C65A3"
            getLongExtra(WatchAlertNotifications.ARG_OBSERVED_AT, -1L) shouldBe observedAt.toEpochMilli()
        }
    }

    @Test
    fun `a location alert without aircraft ids keeps the count`() = runBlocking<Unit> {
        val watch = location()

        notifications.postAlert(watch, emptyList(), 2, null, null, null)

        posted(watch.id).title() shouldBe "2 aircraft near Berlin"
    }

    @Test
    fun `a location alert opens its first aircraft at the time it was seen`() = runBlocking<Unit> {
        val watch = location()
        val observedAt = Instant.parse("2026-11-18T10:15:30Z")

        notifications.postAlert(watch, listOf("3c65a3", "4b1814"), 2, observedAt, null, null)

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

        notifications.postAlert(watch, listOf("3c65a3"), 1, null, null, null)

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
            notifications.postAlert(watch, listOf("3c65a3"), 1, observedAt, null, null)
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

        notifications.postAlert(watch, emptyList(), 1, observedAt, null, null)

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

        notifications.postAlert(squawk, emptyList(), 2, observedAt, null, null)
        notifications.postAlert(location, emptyList(), 2, observedAt, null, null)

        listOf(squawk.id, location.id).forEach { tag ->
            posted(tag).openIntent().apply {
                getStringExtra(WatchAlertNotifications.ARG_WATCHID) shouldBe tag
                getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX).shouldBeNull()
            }
        }
    }
}
