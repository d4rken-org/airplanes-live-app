package eu.darken.apl.watch.core.alerts

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.apl.R
import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.notifications.PendingIntentFlagCompat
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.GeneralSettings
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.Registration
import eu.darken.apl.main.ui.MainActivity
import eu.darken.apl.watch.core.server.WatchServerAlerts
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Singleton
class WatchAlertNotifications @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val notificationManager: NotificationManager,
    private val dispatcherProvider: DispatcherProvider,
    private val aircraftRepo: AircraftRepo,
    private val generalSettings: GeneralSettings,
    private val photoLoader: WatchAlertPhotoLoader,
) : WatchServerAlerts {

    init {
        NotificationChannelGroup(
            GROUP_ID,
            context.getString(R.string.watch_notification_channel_title),
        ).run { notificationManager.createNotificationChannelGroup(this) }

        // A user who silenced or blocked the single channel of earlier versions keeps that on its successors
        val legacy = notificationManager.getNotificationChannel(LEGACY_CHANNEL_ID)
        val alertImportance = legacy?.importance
            ?.takeIf { it in NotificationManager.IMPORTANCE_NONE until NotificationManager.IMPORTANCE_DEFAULT }
            ?: NotificationManager.IMPORTANCE_DEFAULT
        val missedImportance = minOf(NotificationManager.IMPORTANCE_LOW, alertImportance)

        createChannel(CHANNEL_AIRCRAFT_ID, R.string.watch_notification_channel_aircraft_title, alertImportance)
        createChannel(CHANNEL_FLIGHT_ID, R.string.watch_notification_channel_flight_title, alertImportance)
        createChannel(CHANNEL_LOCATION_ID, R.string.watch_notification_channel_location_title, alertImportance)
        createChannel(CHANNEL_SQUAWK_ID, R.string.watch_notification_channel_squawk_title, alertImportance)
        createChannel(CHANNEL_MISSED_ID, R.string.watch_notification_channel_missed_title, missedImportance)

        if (legacy != null) notificationManager.deleteNotificationChannel(LEGACY_CHANNEL_ID)
    }

    private fun createChannel(id: String, @StringRes name: Int, importance: Int) {
        NotificationChannel(id, context.getString(name), importance).apply {
            group = GROUP_ID
        }.run { notificationManager.createNotificationChannel(this) }
    }

    private val Watch.channelId: String
        get() = when (this) {
            is AircraftWatch -> CHANNEL_AIRCRAFT_ID
            is FlightWatch -> CHANNEL_FLIGHT_ID
            is LocationWatch -> CHANNEL_LOCATION_ID
            is SquawkWatch -> CHANNEL_SQUAWK_ID
            // Like a location watch, it matches whichever aircraft meet it
            is FilterWatch -> CHANNEL_LOCATION_ID
        }

    private fun getBuilder(channelId: String) = NotificationCompat.Builder(context, channelId).apply {
        val openIntent = Intent(context, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntentFlagCompat.FLAG_IMMUTABLE
        )

        setChannelId(channelId)
        setContentIntent(openPi)
        priority = NotificationCompat.PRIORITY_DEFAULT
        setSmallIcon(R.drawable.ic_watchlist_24)
        setAutoCancel(true)
    }

    /** The cache only makes the alert nicer, it is posted without it as well. */
    private suspend fun cachedAircraft(hex: String?): Aircraft? {
        if (hex == null) return null
        return try {
            aircraftRepo.cachedByHex(hex).first()
                ?: hex.uppercase().takeIf { it != hex }?.let { aircraftRepo.cachedByHex(it).first() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TAG, WARN) { "Aircraft cache unavailable: ${e.asLog()}" }
            null
        }
    }

    /** Elapsed-realtime millis until which no photo is looked up. */
    @Volatile private var photosPausedUntil = 0L

    private class PhotoLookup(val photo: WatchAlertPhoto?)

    private fun pausePhotos() {
        log(TAG, WARN) { "Pausing photo lookups for $PHOTO_PAUSE" }
        photosPausedUntil = SystemClock.elapsedRealtime() + PHOTO_PAUSE.inWholeMilliseconds
    }

    /**
     * Outbox rows post one by one inside the sync run, so a slow photo must not hold up the alerts behind it.
     * One lookup that times out or fails pauses lookups, so the remaining alerts don't each wait.
     */
    private suspend fun photoOrNull(hex: AircraftHex, registration: Registration?): WatchAlertPhoto? {
        if (SystemClock.elapsedRealtime() < photosPausedUntil) {
            log(TAG) { "Photo lookups paused, skipping $hex" }
            return null
        }
        return try {
            val lookup = withTimeoutOrNull(PHOTO_TIMEOUT) { PhotoLookup(photoLoader.load(hex, registration)) }
            if (lookup == null) {
                log(TAG, WARN) { "Photo lookup for $hex timed out" }
                pausePhotos()
            }
            lookup?.photo
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TAG, WARN) { "No photo for $hex: ${e.asLog()}" }
            pausePhotos()
            null
        }
    }

    private suspend fun unitFormatter(): UnitFormatter {
        // The system's region, the app's own locale says which language, not which roads
        val region = Resources.getSystem().configuration.locales[0].country
        return UnitFormatter(
            generalSettings.aircraftUnits.flow.first(),
            generalSettings.distanceUnit.flow.first().resolve(region),
            context.resources.configuration.locales[0],
        )
    }

    override suspend fun postAlert(
        watch: Watch,
        aircraftIds: List<String>,
        totalMatching: Int,
        observedAt: Instant?,
        firstCallsign: String?,
        aircraft: WatchAlertAircraft?,
    ) {
        log(TAG) {
            "postAlert(watch=${watch.id}, aircraft=$aircraftIds, total=$totalMatching, observedAt=$observedAt, " +
                    "callsign=$firstCallsign, details=${aircraft != null})"
        }
        val hex = watch.alertHex(aircraftIds)
        val serverRegistration = aircraft?.registration?.trim()?.ifEmpty { null }
        val cached = if (serverRegistration == null) cachedAircraft(hex) else null
        // Only the cache's identity, never its flight state
        val snapshot = when {
            aircraft == null -> cached?.toAlertAircraft()
            serverRegistration == null -> cached?.registration?.trim()?.ifEmpty { null }
                ?.let { aircraft.copy(registration = it) }
                ?: aircraft

            else -> aircraft
        }
        val photo = hex?.let { photoOrNull(it, watch.alertRegistration(snapshot)) }
        val watchCardRegistration = (watch as? AircraftWatch)?.let { aircraftWatch ->
            val ownCached = when {
                serverRegistration == null && aircraftWatch.hex.trim().uppercase() == hex -> cached
                else -> cachedAircraft(aircraftWatch.hex)
            }
            ownCached?.registration?.trim()?.ifEmpty { null }
                ?: aircraftWatch.lastRegistration?.trim()?.ifEmpty { null }
        }

        val content = WatchAlertContent.build(
            resources = context.resources,
            units = unitFormatter(),
            watch = watch,
            aircraftIds = aircraftIds,
            totalMatching = totalMatching,
            firstCallsign = firstCallsign,
            aircraft = snapshot,
            photoCredit = photo?.author,
            watchCardRegistration = watchCardRegistration,
        )

        val notification = getBuilder(watch.channelId).apply {
            val pendingIntent = PendingIntent.getActivity(
                context,
                watch.id.hashCode(),
                Intent(context, MainActivity::class.java).apply {
                    setAction(ALERT_SHOW_ACTION)
                    putExtra(ARG_WATCHID, watch.id)
                    if (hex != null) {
                        putExtra(ARG_AIRCRAFT_HEX, hex)
                        observedAt?.let { putExtra(ARG_OBSERVED_AT, it.toEpochMilli()) }
                    }
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntentFlagCompat.FLAG_IMMUTABLE
            )
            setContentIntent(pendingIntent)

            setContentTitle(content.title)
            setSubText(content.subText)
            content.text?.let { setContentText(it) }

            when {
                photo != null -> {
                    setLargeIcon(photo.bitmap)
                    setStyle(
                        NotificationCompat.BigPictureStyle()
                            .bigPicture(photo.bitmap)
                            .bigLargeIcon(null as Bitmap?)
                            .setSummaryText(content.pictureSummary)
                    )
                }

                content.bigText != null -> setStyle(NotificationCompat.BigTextStyle().bigText(content.bigText))
            }
        }.build()
        withContext(dispatcherProvider.Main) {
            notificationManager.notify(watch.id, SERVER_ALERT_ID, notification)
        }
    }

    override suspend fun postSummary(sightings: Int, watches: Int) {
        log(TAG) { "postSummary(sightings=$sightings, watches=$watches)" }
        val notification = getBuilder(CHANNEL_MISSED_ID).apply {
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply { setAction(WATCH_LIST_SHOW_ACTION) },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntentFlagCompat.FLAG_IMMUTABLE
            )
            setContentIntent(pendingIntent)
            setContentTitle(context.getString(R.string.watch_notification_summary_title))
            setContentText(
                context.getString(
                    R.string.watch_notification_summary_msg,
                    context.resources.getQuantityString(R.plurals.watch_notification_summary_sightings, sightings, sightings),
                    context.resources.getQuantityString(R.plurals.watch_notification_summary_watches, watches, watches),
                )
            )
        }.build()
        withContext(dispatcherProvider.Main) {
            notificationManager.notify(SERVER_SUMMARY_TAG, SERVER_ALERT_ID, notification)
        }
    }

    companion object {
        val TAG = logTag("Watch", "Monitor", "Notifications")
        internal val PHOTO_TIMEOUT = 10.seconds
        internal val PHOTO_PAUSE = 10.minutes

        internal val GROUP_ID = "${BuildConfigWrap.APPLICATION_ID}.notification.group.watch"
        private val CHANNEL_PREFIX = "${BuildConfigWrap.APPLICATION_ID}.notification.channel.watch"
        internal val CHANNEL_AIRCRAFT_ID = "$CHANNEL_PREFIX.aircraft"
        internal val CHANNEL_FLIGHT_ID = "$CHANNEL_PREFIX.flight"
        internal val CHANNEL_LOCATION_ID = "$CHANNEL_PREFIX.location"
        internal val CHANNEL_SQUAWK_ID = "$CHANNEL_PREFIX.squawk"
        internal val CHANNEL_MISSED_ID = "$CHANNEL_PREFIX.missed"

        /** The one channel every alert used before they got a channel per watch type. */
        internal val LEGACY_CHANNEL_ID = "$CHANNEL_PREFIX.monitor"

        /** Server alerts are told apart by their tag, the watch id or [SERVER_SUMMARY_TAG]. */
        internal const val SERVER_ALERT_ID = 200
        internal const val SERVER_SUMMARY_TAG = "watch.server.summary"
        val ALERT_SHOW_ACTION = "${BuildConfigWrap.APPLICATION_ID}.watch.alert.show"
        val ARG_WATCHID = "${BuildConfigWrap.APPLICATION_ID}.watch.alert.show.watchid"
        val ARG_AIRCRAFT_HEX = "${BuildConfigWrap.APPLICATION_ID}.watch.alert.show.aircrafthex"

        /** Server epoch ms. */
        val ARG_OBSERVED_AT = "${BuildConfigWrap.APPLICATION_ID}.watch.alert.show.observedat"
        val WATCH_LIST_SHOW_ACTION = "${BuildConfigWrap.APPLICATION_ID}.watch.list.show"
    }
}
