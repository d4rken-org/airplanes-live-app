package eu.darken.apl.watch.core.alerts

import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.Registration
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.Watch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

private val TAG = logTag("Watch", "Alert", "Registration")

/** The cache only makes alerts and names nicer, they go without it as well. */
internal suspend fun AircraftRepo.cachedOrNull(hex: AircraftHex): Aircraft? = try {
    cachedByHex(hex).first() ?: hex.uppercase().takeIf { it != hex }?.let { cachedByHex(it).first() }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    log(TAG, WARN) { "Aircraft cache unavailable: ${e.asLog()}" }
    null
}

/**
 * The registration an aircraft watch's card shows, counterpart: WatchListViewModel. [cached] is the cache's for
 * the watch's hex, it wins over the one the watch last saw.
 */
internal fun AircraftWatch.cardRegistration(cached: Registration?): Registration? =
    cached?.trim()?.ifEmpty { null } ?: lastRegistration?.trim()?.ifEmpty { null }

/** Null for every other type of watch. */
internal suspend fun Watch.cardRegistration(aircraftRepo: AircraftRepo): Registration? {
    val watch = this as? AircraftWatch ?: return null
    return watch.cardRegistration(aircraftRepo.cachedOrNull(watch.hex)?.registration)
}
