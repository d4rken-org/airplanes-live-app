package eu.darken.apl.watch.core.alerts

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.apl.R
import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.aircraft.Registration
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import javax.inject.Inject
import javax.inject.Singleton

/** Every alert goes to "Watch alerts", unless its watch has a channel of its own. */
@Singleton
class WatchAlertChannels @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val notificationManager: NotificationManager,
) {

    init {
        NotificationChannelGroup(
            GROUP_ID,
            context.getString(R.string.watch_notification_channel_title),
        ).run { notificationManager.createNotificationChannelGroup(this) }

        val alerts = notificationManager.getNotificationChannel(CHANNEL_ALERTS_ID)
        createChannel(
            CHANNEL_ALERTS_ID,
            context.getString(R.string.watch_notification_channel_alerts_title),
            alerts?.importance ?: inheritedImportance(),
        )
        val missed = notificationManager.getNotificationChannel(CHANNEL_MISSED_ID)
        createChannel(
            CHANNEL_MISSED_ID,
            context.getString(R.string.watch_notification_channel_missed_title),
            missed?.importance
                ?: minOf(NotificationManager.IMPORTANCE_LOW, legacyImportance() ?: NotificationManager.IMPORTANCE_DEFAULT),
        )

        (TYPE_CHANNEL_IDS + LEGACY_CHANNEL_ID).forEach { id ->
            if (notificationManager.getNotificationChannel(id) != null) notificationManager.deleteNotificationChannel(id)
        }
    }

    /**
     * A user who silenced or blocked the single channel of earlier versions keeps that. Its importance was
     * copied into all four type channels, so four equal ones carry it too; four that differ were set one by
     * one and have no one importance to keep.
     */
    private fun inheritedImportance(): Int {
        val legacy = notificationManager.getNotificationChannel(LEGACY_CHANNEL_ID)
        val importance = when {
            legacy != null -> legacy.importance
            else -> TYPE_CHANNEL_IDS.map { notificationManager.getNotificationChannel(it)?.importance }.distinct().singleOrNull()
        }
        return importance?.lowered() ?: NotificationManager.IMPORTANCE_DEFAULT
    }

    /** The type channels never fed "Missed alerts", only the single channel before them did. */
    private fun legacyImportance(): Int? = notificationManager.getNotificationChannel(LEGACY_CHANNEL_ID)?.importance?.lowered()

    private fun Int.lowered(): Int? =
        takeIf { it in NotificationManager.IMPORTANCE_NONE until NotificationManager.IMPORTANCE_DEFAULT }

    private fun createChannel(id: String, name: String, importance: Int) {
        NotificationChannel(id, name, importance).apply {
            group = GROUP_ID
        }.run { notificationManager.createNotificationChannel(this) }
    }

    /** A watch's own channel, also a blocked one; "Watch alerts" when it has none or its channel is gone. */
    fun channelFor(watch: Watch): String =
        watch.channelId?.takeIf { notificationManager.getNotificationChannel(it) != null } ?: CHANNEL_ALERTS_ID

    /**
     * Creates [watch]'s own channel, or renames it if it exists. Returns its id. [cardRegistration] is the one an
     * aircraft watch's card shows, the cache's before the last seen one.
     */
    fun createCustom(
        watch: Watch,
        cardRegistration: Registration? = (watch as? AircraftWatch)?.lastRegistration,
    ): String {
        val id = customChannelId(watch.id)
        log(TAG) { "createCustom(${watch.id}): $id" }
        val importance = notificationManager.getNotificationChannel(id)?.importance
            ?: NotificationManager.IMPORTANCE_DEFAULT
        createChannel(id, nameOf(watch, cardRegistration), importance)
        return id
    }

    /** Only renames, a watch's channel that is gone stays gone. */
    fun rename(watch: Watch, cardRegistration: Registration? = (watch as? AircraftWatch)?.lastRegistration) {
        val id = watch.channelId ?: return
        val existing = notificationManager.getNotificationChannel(id) ?: return
        val name = nameOf(watch, cardRegistration)
        if (existing.name?.toString() == name) return
        log(TAG) { "rename(${watch.id}): $id" }
        createChannel(id, name, existing.importance)
    }

    fun delete(channelIds: Collection<String>) {
        channelIds.forEach {
            log(TAG) { "delete($it)" }
            notificationManager.deleteNotificationChannel(it)
        }
    }

    /** The note, else e.g. `Berlin`, `D-AIBL` or `#3C65A3`, `DLH4AB`, `Squawk 7700`; never blank. */
    internal fun nameOf(watch: Watch, cardRegistration: Registration?): String {
        watch.note.takeIf { it.isNotBlank() }?.let { return it.trim() }
        return when (watch) {
            is LocationWatch -> watch.label.trim()
                .ifEmpty { LocationWatch.formatCoordinates(watch.latitude, watch.longitude) }

            is AircraftWatch -> cardRegistration?.trim()?.ifEmpty { null }
                ?: "#${watch.hex.trim().uppercase()}"

            is FlightWatch -> watch.callsign.trim().uppercase()
            is SquawkWatch -> context.getString(R.string.watch_list_item_squawk_title, watch.code.uppercase())
            is FilterWatch -> watch.name?.trim()?.ifEmpty { null }
                ?: context.getString(R.string.watch_notification_channel_filter_fallback_title)
        }
    }

    companion object {
        private val TAG = logTag("Watch", "Alert", "Channels")

        internal val GROUP_ID = "${BuildConfigWrap.APPLICATION_ID}.notification.group.watch"
        private val CHANNEL_PREFIX = "${BuildConfigWrap.APPLICATION_ID}.notification.channel.watch"
        internal val CHANNEL_ALERTS_ID = "$CHANNEL_PREFIX.alerts"
        internal val CHANNEL_MISSED_ID = "$CHANNEL_PREFIX.missed"

        internal fun customChannelId(watchId: WatchId) = "$CHANNEL_PREFIX.watch.$watchId"

        /** The channels per watch type that came before "Watch alerts". */
        private val TYPE_CHANNEL_IDS = listOf(
            "$CHANNEL_PREFIX.aircraft",
            "$CHANNEL_PREFIX.flight",
            "$CHANNEL_PREFIX.location",
            "$CHANNEL_PREFIX.squawk",
        )

        /** The one channel every alert used before the channels per watch type. */
        private val LEGACY_CHANNEL_ID = "$CHANNEL_PREFIX.monitor"
    }
}
