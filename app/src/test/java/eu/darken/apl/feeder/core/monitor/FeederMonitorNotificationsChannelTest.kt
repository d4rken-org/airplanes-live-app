package eu.darken.apl.feeder.core.monitor

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class FeederMonitorNotificationsChannelTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val notificationManager = context.getSystemService(NotificationManager::class.java)

    @Test
    fun `the receiver monitor channel sits in the receivers group`() {
        FeederMonitorNotifications(context, notificationManager)

        notificationManager.getNotificationChannelGroup(FeederMonitorNotifications.GROUP_ID).name shouldBe "Receivers"
        notificationManager.getNotificationChannel(FeederMonitorNotifications.CHANNEL_ID).apply {
            name shouldBe "Receiver monitor"
            group shouldBe FeederMonitorNotifications.GROUP_ID
        }
    }

    @Test
    fun `an existing ungrouped receiver monitor channel moves into the receivers group`() {
        NotificationChannel(FeederMonitorNotifications.CHANNEL_ID, "Receiver monitor", NotificationManager.IMPORTANCE_LOW)
            .run { notificationManager.createNotificationChannel(this) }

        FeederMonitorNotifications(context, notificationManager)

        notificationManager.getNotificationChannel(FeederMonitorNotifications.CHANNEL_ID).apply {
            group shouldBe FeederMonitorNotifications.GROUP_ID
            importance shouldBe NotificationManager.IMPORTANCE_LOW
        }
    }
}
