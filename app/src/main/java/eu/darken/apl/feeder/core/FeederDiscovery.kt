package eu.darken.apl.feeder.core

import dagger.Reusable
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.feeder.core.api.FeederEndpoint
import eu.darken.apl.feeder.ui.add.DetectedFeeder
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/** Finds the feeders that report from the caller's own network via the public feed status. */
@Reusable
class FeederDiscovery @Inject constructor(
    private val feederEndpoint: FeederEndpoint,
    private val feederRepo: FeederRepo,
) {

    /** [host] is the address the feeders were looked for on, which is worth showing when none were. */
    data class Detection(
        val host: String?,
        val feeders: List<DetectedFeeder>,
    )

    /** Which monitored feeders this network could register, and the address that was asked about. */
    data class Registerable(
        val host: String?,
        val ids: Set<ReceiverId>,
    )

    suspend fun scan(): Detection {
        val feedStatus = feederEndpoint.getFeedStatus()
        log(TAG) { "scan(): got feed status" }

        val mlatWithUuid = feedStatus.mlatClients.filter { it.uuid != null }
        val mlatByUuid = mlatWithUuid.associateBy { it.uuid }
        // An entry without a usable uuid can't be added, linked or matched
        val feeders = feedStatus.beastClients.mapNotNull { beastClient ->
            val uuid = beastClient.uuid ?: return@mapNotNull null
            val mlatClient = mlatByUuid[uuid]
            DetectedFeeder(
                uuid = uuid,
                host = beastClient.host,
                label = mlatClient?.user?.takeIf { it.isNotBlank() },
                latitude = mlatClient?.latitude,
                longitude = mlatClient?.longitude,
            )
        }
        log(TAG) {
            "scan(): ${feedStatus.beastClients.size} beast clients, " +
                "${feedStatus.beastClients.size - feeders.size} skipped for an unusable uuid, " +
                "${feedStatus.mlatClients.size - mlatWithUuid.size} mlat clients without a usable uuid"
        }
        return Detection(host = feedStatus.host, feeders = feeders)
    }

    /**
     * Registration only succeeds for a feeder on the caller's network, so a feeder is offered for
     * registration only while this network is the one it reports from.
     *
     * Costs nothing while no feeder is monitored: there is nothing an answer could be about.
     */
    suspend fun findRegisterable(): Registerable {
        val monitored = feederRepo.feeders.first().map { it.id }
        if (monitored.isEmpty()) {
            log(TAG) { "findRegisterable(): no monitored feeders" }
            return Registerable(host = null, ids = emptySet())
        }

        val detection = scan()
        val detected = detection.feeders.map { it.uuid.toString() }.toSet()
        // A monitored id is whatever was typed or scanned into it, so it is matched, not trusted
        val ids = monitored.filter { monitoredId ->
            detected.any { it.equals(monitoredId, ignoreCase = true) }
        }.toSet()
        log(TAG) { "findRegisterable(): ${ids.size} of ${monitored.size} monitored feeders on ${detection.host}" }
        return Registerable(host = detection.host, ids = ids)
    }

    companion object {
        private val TAG = logTag("Feeder", "Discovery")
    }
}
