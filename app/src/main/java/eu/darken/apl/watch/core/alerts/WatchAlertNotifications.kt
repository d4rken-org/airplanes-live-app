package eu.darken.apl.watch.core.alerts

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.apl.R
import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.MonotonicClock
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
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.server.WatchServerAlerts
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.Watch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes

@Singleton
class WatchAlertNotifications @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val notificationManager: NotificationManager,
    private val dispatcherProvider: DispatcherProvider,
    private val aircraftRepo: AircraftRepo,
    private val generalSettings: GeneralSettings,
    private val photoLoader: WatchAlertPhotoLoader,
    private val channels: WatchAlertChannels,
    private val clock: MonotonicClock,
) : WatchServerAlerts {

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

    /** What an alert shows of the aircraft [hex]: the server's [snapshot], completed from the cache. */
    private class AlertIdentity(
        val hex: AircraftHex?,
        val serverRegistration: Registration?,
        /** Only read when the server sent no registration. */
        val cached: Aircraft?,
        val snapshot: WatchAlertAircraft?,
    )

    private suspend fun identify(hex: AircraftHex?, aircraft: WatchAlertAircraft?): AlertIdentity {
        val serverRegistration = aircraft?.registration?.trim()?.ifEmpty { null }
        val cached = if (serverRegistration == null && hex != null) aircraftRepo.cachedOrNull(hex) else null
        // Only the cache's identity, never its flight state
        val snapshot = when {
            aircraft == null -> cached?.toAlertAircraft()
            serverRegistration == null -> cached?.registration?.trim()?.ifEmpty { null }
                ?.let { aircraft.copy(registration = it) }
                ?: aircraft

            else -> aircraft
        }
        return AlertIdentity(hex, serverRegistration, cached, snapshot)
    }

    /** The registration an aircraft watch's card shows, [known] saves reading the cache again for the same aircraft. */
    private suspend fun watchCardRegistration(watch: Watch, known: AlertIdentity?): Registration? {
        val aircraftWatch = watch as? AircraftWatch ?: return null
        val ownCached = when {
            known != null && known.serverRegistration == null && aircraftWatch.hex.trim().uppercase() == known.hex -> known.cached
            else -> aircraftRepo.cachedOrNull(aircraftWatch.hex)
        }
        return aircraftWatch.cardRegistration(ownCached?.registration)
    }

    /** [MonotonicClock] millis until which no photo is looked up. */
    @Volatile private var photosPausedUntil = 0L

    private class PhotoLookup(val photo: WatchAlertPhoto?)

    private fun pausePhotos() {
        log(TAG, WARN) { "Pausing photo lookups for $PHOTO_PAUSE" }
        photosPausedUntil = clock.elapsed() + PHOTO_PAUSE.inWholeMilliseconds
    }

    /**
     * Outbox rows post one by one inside the sync run, so a slow photo must not hold up the alerts behind it.
     * One lookup that fails, or times out with the full time, pauses lookups, so the remaining alerts don't each wait.
     */
    private suspend fun photoOrNull(
        hex: AircraftHex,
        registration: Registration?,
        budget: WatchAlertPhotoBudget,
    ): WatchAlertPhoto? {
        if (clock.elapsed() < photosPausedUntil) {
            log(TAG) { "Photo lookups paused, skipping $hex" }
            return null
        }
        val timeout = budget.grant()
        if (timeout == null) {
            log(TAG) { "No photo time left in this run, skipping $hex" }
            return null
        }
        return try {
            val lookup = budget.spend {
                withTimeoutOrNull(timeout) { PhotoLookup(photoLoader.load(hex, registration)) }
            }
            if (lookup == null) {
                log(TAG, WARN) { "Photo lookup for $hex timed out after $timeout" }
                // A lookup the run's budget cut short tells nothing about the photo source
                if (timeout >= WatchAlertPhotoBudget.LOOKUP_TIMEOUT) pausePhotos()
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

    private fun NotificationCompat.Builder.show(content: WatchAlertContent, photo: WatchAlertPhoto?) {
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
    }

    override suspend fun postAlert(
        watch: Watch,
        aircraftIds: List<String>,
        totalMatching: Int,
        observedAt: Instant?,
        firstCallsign: String?,
        aircraft: WatchAlertAircraft?,
        photos: WatchAlertPhotoBudget,
    ) {
        log(TAG) {
            "postAlert(watch=${watch.id}, aircraft=$aircraftIds, total=$totalMatching, observedAt=$observedAt, " +
                    "callsign=$firstCallsign, details=${aircraft != null})"
        }
        val hex = watch.alertHex(aircraftIds)
        val identity = identify(hex, aircraft)
        val photo = hex?.let { photoOrNull(it, watch.alertRegistration(identity.snapshot), photos) }

        val content = WatchAlertContent.build(
            resources = context.resources,
            units = unitFormatter(),
            watch = watch,
            aircraftIds = aircraftIds,
            totalMatching = totalMatching,
            firstCallsign = firstCallsign,
            aircraft = identity.snapshot,
            photoCredit = photo?.author,
            watchCardRegistration = watchCardRegistration(watch, identity),
        )

        val notification = getBuilder(channels.channelFor(watch)).apply {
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
            show(content, photo)
        }.build()
        withContext(dispatcherProvider.Main) {
            notificationManager.notify(watch.id, SERVER_ALERT_ID, notification)
        }
    }

    override suspend fun postAircraftAlert(
        watch: Watch,
        eventSeq: Long,
        event: WatchAlertSettings.AircraftEvent,
        aircraftId: String,
        callsign: String?,
        observedAt: Instant?,
        aircraft: WatchAlertAircraft?,
        photos: WatchAlertPhotoBudget,
    ) {
        log(TAG) {
            "postAircraftAlert(watch=${watch.id}, seq=$eventSeq, event=$event, aircraft=$aircraftId, " +
                    "observedAt=$observedAt, callsign=$callsign, details=${aircraft != null})"
        }
        val hex = aircraftId.trim().uppercase().ifEmpty { null }
        val identity = identify(hex, aircraft)
        val ownRegistration = (watch as? AircraftWatch)
            ?.takeIf { hex != null && it.hex.trim().uppercase() == hex }
            ?.lastRegistration?.trim()?.ifEmpty { null }
        val registration = identity.snapshot?.registration?.trim()?.ifEmpty { null } ?: ownRegistration
        val photo = hex?.let { photoOrNull(it, registration, photos) }

        val content = WatchAlertContent.buildAircraftEvent(
            resources = context.resources,
            units = unitFormatter(),
            watch = watch,
            event = event,
            aircraftId = aircraftId,
            callsign = callsign,
            aircraft = identity.snapshot,
            registration = registration,
            photoCredit = photo?.author,
            watchCardRegistration = watchCardRegistration(watch, identity),
        )

        val tag = eventTag(eventSeq)
        val channelId = channels.channelFor(watch)
        val notification = getBuilder(channelId).apply {
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    setAction(ALERT_SHOW_ACTION)
                    // Extras don't tell pending intents apart, without its own data every alert would open the last
                    setData(Uri.parse("$ALERT_URI_SCHEME://event/$eventSeq"))
                    putExtra(ARG_WATCHID, watch.id)
                    if (hex != null) {
                        putExtra(ARG_AIRCRAFT_HEX, hex)
                        observedAt?.let { putExtra(ARG_OBSERVED_AT, it.toEpochMilli()) }
                    }
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntentFlagCompat.FLAG_IMMUTABLE
            )
            setContentIntent(pendingIntent)
            // The same event posted again, after a crash before its outbox row was removed
            setOnlyAlertOnce(true)
            show(content, photo)
        }.build()
        withContext(dispatcherProvider.Main) {
            if (isShown(channelId)) {
                trimAircraftAlerts(posting = tag)
            } else {
                log(TAG) { "postAircraftAlert(): $channelId is blocked, keeping the live aircraft alerts" }
            }
            notificationManager.notify(tag, SERVER_EVENT_ID, notification)
        }
    }

    /** False when Android drops a post to [channelId]: notifications are off, or the channel or its group is blocked. */
    private fun isShown(channelId: String): Boolean {
        if (!notificationManager.areNotificationsEnabled()) return false
        val channel = notificationManager.getNotificationChannel(channelId)
        if (channel?.importance == NotificationManager.IMPORTANCE_NONE) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (notificationManager.getNotificationChannelGroup(WatchAlertChannels.GROUP_ID)?.isBlocked == true) return false
        }
        return true
    }

    /** Leaves room for one more aircraft alert by cancelling the oldest, other notifications stay. */
    private fun trimAircraftAlerts(posting: String) {
        val active = try {
            notificationManager.activeNotifications
        } catch (e: Exception) {
            log(TAG, WARN) { "Active notifications unavailable: ${e.asLog()}" }
            return
        }
        val live = active.filter {
            it.id == SERVER_EVENT_ID && it.tag?.startsWith(SERVER_EVENT_TAG_PREFIX) == true && it.tag != posting
        }
        val excess = live.size - (MAX_AIRCRAFT_ALERTS - 1)
        if (excess <= 0) return
        val oldest = live.sortedBy { it.postTime }.take(excess)
        log(TAG) { "trimAircraftAlerts(): cancelling ${oldest.map { it.tag }}" }
        oldest.forEach { notificationManager.cancel(it.tag, it.id) }
    }

    override suspend fun postWatchSummary(watch: Watch, count: Int, capReached: Boolean) {
        log(TAG) { "postWatchSummary(watch=${watch.id}, count=$count, capReached=$capReached)" }
        val lines = listOfNotNull(
            count.takeIf { it > 0 }?.let {
                context.resources.getQuantityString(R.plurals.watch_notification_watch_summary_more_msg, it, it)
            },
            context.getString(R.string.watch_notification_watch_summary_cap_msg).takeIf { capReached },
        )
        if (lines.isEmpty()) return

        val title = WatchAlertContent.subText(context.resources, watch, watchCardRegistration(watch, null))
        val notification = getBuilder(WatchAlertChannels.CHANNEL_MISSED_ID).apply {
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    setAction(ALERT_SHOW_ACTION)
                    // Keeps it apart from the pending intent of the watch's own alert, which names an aircraft
                    setData(Uri.Builder().scheme(ALERT_URI_SCHEME).authority("summary").appendPath(watch.id).build())
                    putExtra(ARG_WATCHID, watch.id)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntentFlagCompat.FLAG_IMMUTABLE
            )
            setContentIntent(pendingIntent)
            setContentTitle(title)
            setContentText(lines.joinToString(SEPARATOR))
            if (lines.size > 1) setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
        }.build()
        withContext(dispatcherProvider.Main) {
            notificationManager.notify(watch.id, SERVER_WATCH_SUMMARY_ID, notification)
        }
    }

    override suspend fun postSummary(sightings: Int, watches: Int) {
        log(TAG) { "postSummary(sightings=$sightings, watches=$watches)" }
        val notification = getBuilder(WatchAlertChannels.CHANNEL_MISSED_ID).apply {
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
        internal val PHOTO_PAUSE = 10.minutes
        private const val SEPARATOR = " · "

        /** Server alerts are told apart by their tag, the watch id or [SERVER_SUMMARY_TAG]. */
        internal const val SERVER_ALERT_ID = 200

        /** Aircraft alerts, tagged [eventTag]. */
        internal const val SERVER_EVENT_ID = 201

        /** A watch's missed aircraft alerts, tagged with the watch id. */
        internal const val SERVER_WATCH_SUMMARY_ID = 202
        internal const val SERVER_SUMMARY_TAG = "watch.server.summary"
        internal const val SERVER_EVENT_TAG_PREFIX = "watch.server.event:"
        internal const val MAX_AIRCRAFT_ALERTS = 10
        private const val ALERT_URI_SCHEME = "apl-watch-alert"

        internal fun eventTag(eventSeq: Long) = "$SERVER_EVENT_TAG_PREFIX$eventSeq"

        val ALERT_SHOW_ACTION = "${BuildConfigWrap.APPLICATION_ID}.watch.alert.show"
        val ARG_WATCHID = "${BuildConfigWrap.APPLICATION_ID}.watch.alert.show.watchid"
        val ARG_AIRCRAFT_HEX = "${BuildConfigWrap.APPLICATION_ID}.watch.alert.show.aircrafthex"

        /** Server epoch ms. */
        val ARG_OBSERVED_AT = "${BuildConfigWrap.APPLICATION_ID}.watch.alert.show.observedat"
        val WATCH_LIST_SHOW_ACTION = "${BuildConfigWrap.APPLICATION_ID}.watch.list.show"
    }
}
