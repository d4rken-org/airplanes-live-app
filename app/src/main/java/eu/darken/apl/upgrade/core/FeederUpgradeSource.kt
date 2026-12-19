package eu.darken.apl.upgrade.core

import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.upgrade.UpgradeRepo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The tier the server derived from a verified entitlement, a receiver link or a subscription.
 * Shared by both flavors: the server's answer is the only thing that makes an installation Pro.
 */
@Singleton
class FeederUpgradeSource @Inject constructor(
    private val accessRepo: AccessRepo,
) {

    data class Info(
        override val type: UpgradeRepo.Type,
        override val isPro: Boolean,
        override val isSettled: Boolean,
        override val source: UpgradeRepo.Source?,
        override val error: Throwable? = null,
    ) : UpgradeRepo.Info

    /** [UpgradeRepo.Info.type] names the flavor, which only the flavor's repo knows. */
    fun state(type: UpgradeRepo.Type): Flow<UpgradeRepo.Info> = flow {
        // The stored answer, not the empty state before it is read, so a Pro user doesn't start as free
        accessRepo.awaitLoaded()
        emitAll(accessRepo.state.map { access -> info(type, access) })
    }

    private fun info(type: UpgradeRepo.Type, access: AccessState?): UpgradeRepo.Info = when (access?.tier) {
        // Nothing fetched or stored, this says nothing about the entitlement
        null -> Info(type = type, isPro = false, isSettled = false, source = null)
        AccessState.Tier.FEEDER -> Info(
            type = type,
            isPro = true,
            isSettled = true,
            source = UpgradeRepo.Source.FEEDER,
        )

        AccessState.Tier.SUBSCRIBER -> Info(
            type = type,
            isPro = true,
            isSettled = true,
            source = UpgradeRepo.Source.SUBSCRIPTION,
        )

        AccessState.Tier.FREE -> Info(type = type, isPro = false, isSettled = true, source = null)
    }

    suspend fun refresh() = accessRepo.refresh("upgrade")
}
