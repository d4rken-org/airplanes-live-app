package eu.darken.apl.map.ui

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.FakeTracksServer
import eu.darken.apl.map.core.HistoryStore
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import io.mockk.every
import io.mockk.mockk

/**
 * History through history tracks for a [NativeMapViewModel]: hand it [serverClock] and [aircraftSources], and access
 * from [offering]. The sources it makes are real ones answered by [server] and kept in [sources]. The history window
 * ends at [now].
 */
class HistoryTracksFixture(accessRepo: AccessRepo, val now: Long) {

    val serverClock = ServerClock(object : MonotonicClock {
        override fun elapsed(): Long = 0L
    }).apply { noteServerTime(now) }

    val server = FakeTracksServer()
    val sources = mutableListOf<AircraftSource>()

    private val realSources = AircraftSource.Factory(server.repo, HistoryStore(serverClock), accessRepo, serverClock)

    val aircraftSources = mockk<AircraftSource.Factory> {
        every { create(any(), any(), any(), any(), any()) } answers {
            realSources.create(firstArg(), secondArg(), thirdArg(), arg(3), arg(4)).also { sources += it }
        }
    }

    /** History tracks exist, [offered] says whether the tier has them. */
    fun offering(offered: Boolean = true): AccessState = mockk(relaxed = true) {
        every { hasHistoryTracks } returns true
        every { offersHistoryTracks } returns offered
    }
}
