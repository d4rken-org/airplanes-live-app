package eu.darken.apl.server.access

import eu.darken.apl.server.api.Allowance
import eu.darken.apl.server.api.RequestLimits
import eu.darken.apl.server.api.RequestRate
import eu.darken.apl.server.api.TierPolicy
import eu.darken.apl.server.api.Usage
import java.time.Instant

/** A real policy with history replay in the tier that lists exactly [operations]. */
fun replayPolicy(vararg operations: String, installationId: String = "install-1"): AccessState {
    val rate = RequestRate(perSecond = 10.0, burst = 10)
    return AccessState(
        installationId = installationId,
        fetchedAt = Instant.EPOCH,
        tier = AccessState.Tier.SUBSCRIBER,
        restricted = false,
        allowanceScope = "principal",
        limits = TierPolicy(viewingIntervalSeconds = 1, maxRadiusNm = 250, watchTypes = emptyList(), historyReplay = true),
        usage = Usage(
            resetsAt = 0L,
            viewing = Allowance(used = 0, remaining = 100),
            search = Allowance(used = 0, remaining = 100),
            watch = Allowance(used = 0, remaining = 100),
        ),
        installationRequests = RequestLimits(viewing = rate, search = rate, watch = rate, concurrency = 3),
        aircraftOperations = operations.toList(),
    )
}
