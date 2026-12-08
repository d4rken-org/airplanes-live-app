package eu.darken.apl.feeder.core.monitor

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationCompat.BigTextStyle
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.apl.R
import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.notifications.PendingIntentFlagCompat
import eu.darken.apl.common.time.durationText
import eu.darken.apl.feeder.core.server.feederProblemNameRes
import eu.darken.apl.main.ui.MainActivity
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FeederMonitorNotifications @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val notificationManager: NotificationManager,
) {

    init {
        NotificationChannelGroup(
            GROUP_ID,
            context.getString(R.string.feeder_notification_group_title),
        ).run { notificationManager.createNotificationChannelGroup(this) }
        NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.feeder_notification_channel_title),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            group = GROUP_ID
        }.run { notificationManager.createNotificationChannel(this) }
    }

    fun areEnabled(): Boolean = notificationManager.areNotificationsEnabled()

    /** Clears the untagged offline notifications that app versions checking the feeders themselves posted. */
    fun clearOfflineNotifications() {
        log(TAG) { "clearOfflineNotifications()" }
        for (id in BASE_NOTIFICATION_ID until (BASE_NOTIFICATION_ID + MAX_NOTIFICATION_OFFSET)) {
            notificationManager.cancel(id)
        }
    }

    /** [offlineSince] is epoch millis. */
    fun notifyServerOffline(feederId: String, label: String, offlineSince: Long?) {
        log(TAG) { "notifyServerOffline($feederId, $offlineSince)" }
        val message = if (offlineSince != null) {
            context.getString(R.string.feeder_monitor_server_offline_message, label, offlineTimeText(offlineSince))
        } else {
            context.getString(R.string.feeder_monitor_server_offline_message_no_time, label)
        }
        val tag = offlineTag(feederId)
        val notification = serverBuilder(
            title = context.getString(R.string.feeder_monitor_server_offline_title),
            message = message,
            open = openIntent(feederId, tag),
            snooze = snoozeIntent(feederId, KIND_OFFLINE),
        ).build()
        notificationManager.notify(tag, SERVER_OFFLINE_ID, notification)
    }

    fun notifyServerRecovered(feederId: String, label: String, offlineForMillis: Long?) {
        log(TAG) { "notifyServerRecovered($feederId, $offlineForMillis)" }
        val message = if (offlineForMillis != null) {
            val duration = durationText(Duration.ofMillis(offlineForMillis), context.resources.configuration.locales[0])
            context.getString(R.string.feeder_monitor_server_recovered_message, label, duration)
        } else {
            context.getString(R.string.feeder_monitor_server_recovered_message_no_time, label)
        }
        val tag = offlineTag(feederId)
        val notification = serverBuilder(
            title = context.getString(R.string.feeder_monitor_server_recovered_title),
            message = message,
            open = openIntent(feederId, tag),
            snooze = null,
        ).build()
        notificationManager.notify(tag, SERVER_OFFLINE_ID, notification)
    }

    /**
     * An [update] only replaces a problems notification of the feeder that is still shown, without alerting
     * again. With none shown, e.g. dismissed or never posted, it posts nothing.
     */
    fun notifyServerProblems(feederId: String, label: String, problems: List<String>, update: Boolean = false) {
        log(TAG) { "notifyServerProblems($feederId, $problems, update=$update)" }
        val tag = problemsTag(feederId)
        if (update && notificationManager.activeNotifications.none { it.tag == tag && it.id == SERVER_PROBLEMS_ID }) {
            log(TAG) { "notifyServerProblems($feederId): no notification shown to update" }
            return
        }
        val names = problems.map { problemName(it) }.distinct().joinToString(", ")
        val notification = serverBuilder(
            title = context.getString(R.string.feeder_monitor_server_problems_title),
            message = context.getString(R.string.feeder_monitor_server_problems_message, label, names),
            open = openIntent(feederId, tag),
            snooze = snoozeIntent(feederId, KIND_PROBLEMS),
        ).setOnlyAlertOnce(update).build()
        notificationManager.notify(tag, SERVER_PROBLEMS_ID, notification)
    }

    fun cancelServerOffline(feederId: String) {
        log(TAG) { "cancelServerOffline($feederId)" }
        notificationManager.cancel(offlineTag(feederId), SERVER_OFFLINE_ID)
    }

    fun cancelServerProblems(feederId: String) {
        log(TAG) { "cancelServerProblems($feederId)" }
        notificationManager.cancel(problemsTag(feederId), SERVER_PROBLEMS_ID)
    }

    fun cancelServer(feederId: String) {
        cancelServerOffline(feederId)
        cancelServerProblems(feederId)
    }

    /** The legacy offline notifications are untagged and stay. */
    fun cancelAllServer() {
        val server = notificationManager.activeNotifications.filter { it.tag?.startsWith(SERVER_TAG_PREFIX) == true }
        log(TAG) { "cancelAllServer(): ${server.map { it.tag }}" }
        server.forEach { notificationManager.cancel(it.tag, it.id) }
    }

    internal fun problemName(code: String): String = context.getString(feederProblemNameRes(code))

    private fun offlineTimeText(at: Long): String {
        val flags = if (DateUtils.isToday(at)) {
            DateUtils.FORMAT_SHOW_TIME
        } else {
            DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
        }
        return DateUtils.formatDateTime(context, at, flags)
    }

    private fun serverBuilder(title: String, message: String, open: PendingIntent, snooze: PendingIntent?) =
        NotificationCompat.Builder(context, CHANNEL_ID).apply {
            setChannelId(CHANNEL_ID)
            setContentIntent(open)
            setAutoCancel(true)
            priority = NotificationCompat.PRIORITY_DEFAULT
            setSmallIcon(R.drawable.ic_chili_alert_24)
            setContentTitle(title)
            setContentText(message)
            setStyle(BigTextStyle().bigText(message))
            if (snooze != null) {
                addAction(
                    R.drawable.ic_outline_snooze_24,
                    context.getString(R.string.feeder_notification_snooze_action),
                    snooze,
                )
            }
        }

    // Extras don't count for PendingIntent identity and request codes can collide,
    // the tag in the data keeps one intent per notification
    private fun openIntent(feederId: String, tag: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = FEEDER_SHOW_ACTION
            putExtra(ARG_FEEDER_ID, feederId)
            data = Uri.Builder().scheme("apl").authority("feeder-notification").appendPath(tag).build()
        }
        return PendingIntent.getActivity(
            context,
            tag.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntentFlagCompat.FLAG_IMMUTABLE,
        )
    }

    private fun snoozeIntent(feederId: String, kind: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        "$feederId:$kind".hashCode(),
        FeederMonitorIgnoreReceiver.createServerIntent(context, feederId),
        PendingIntentFlagCompat.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        val TAG = logTag("Feeder", "Monitor", "Notifications")
        internal val CHANNEL_ID = "${BuildConfigWrap.APPLICATION_ID}.notification.channel.feeder.monitor"
        internal val GROUP_ID = "${BuildConfigWrap.APPLICATION_ID}.notification.group.receivers"
        val FEEDER_SHOW_ACTION = "${BuildConfigWrap.APPLICATION_ID}.feeder.show"
        val ARG_FEEDER_ID = "${BuildConfigWrap.APPLICATION_ID}.feeder.show.feederid"
        internal const val BASE_NOTIFICATION_ID = 1000
        internal const val MAX_NOTIFICATION_OFFSET = 50

        /** Server notifications are told apart by their tag, see [offlineTag] and [problemsTag]. */
        internal const val SERVER_OFFLINE_ID = 2000
        internal const val SERVER_PROBLEMS_ID = 2001
        private const val KIND_OFFLINE = "offline"
        private const val KIND_PROBLEMS = "problems"

        private const val SERVER_TAG_PREFIX = "feeder:"

        internal fun offlineTag(feederId: String) = "$SERVER_TAG_PREFIX$feederId:$KIND_OFFLINE"
        internal fun problemsTag(feederId: String) = "$SERVER_TAG_PREFIX$feederId:$KIND_PROBLEMS"
    }
}
