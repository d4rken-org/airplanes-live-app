package eu.darken.apl.watch.core.server

import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.WatchEvent
import eu.darken.apl.server.api.WatchEventAircraft
import eu.darken.apl.watch.core.alerts.WatchAlertAircraft
import eu.darken.apl.watch.core.alerts.toAlertAircraft
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity.Companion.KIND_INDIVIDUAL
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity.Companion.KIND_SUMMARY
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity.Companion.individualId
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity.Companion.watchSummaryId
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.filter.WatchAlertSettings.AircraftEvent
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.EVENTS_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.LIST_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.SELECTION_PATH
import eu.darken.apl.watch.core.server.WatchListSync.Result.Done
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.just
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Duration
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncAircraftAlertTest : SyncTestHarness() {

    /** Creates aircraft watches wanting [events] and brings them and their settings onto the server. */
    private suspend fun watching(
        vararg hexes: String,
        events: Set<AircraftEvent> = setOf(AircraftEvent.MATCHED),
        notify: Boolean = true,
    ): List<Watch> {
        val ids = hexes.map { hex ->
            val watch = created { db.createAircraft(hex, "") }
            if (notify) db.updateNotification(watch.id, true)
            if (events.isNotEmpty()) db.updateAlertSettings(watch.id, WatchAlertSettings(events))
            watch.id
        }
        sync.run("setup") shouldBe Done(moreWork = false)
        val local = db.snapshot().associateBy { it.id }
        return ids.map { local.getValue(it) }
    }

    private fun remoteOf(watch: Watch) = remoteOf(watch.id)

    private suspend fun syncState() = db.server.getSync(INSTALLATION_A)!!

    private suspend fun outboxIds() = db.server.getOutbox().map { it.id }.toSet()

    private fun aircraftIds(count: Int) = List(count) { "AA%04X".format(it) }

    private fun verifyAircraftAlerts(watch: Watch, seqs: List<Long>) {
        seqs.forEach { seq ->
            coVerify(exactly = 1) {
                alerts.postAircraftAlert(match { it.id == watch.id }, seq, any(), any(), any(), any(), any(), any())
            }
        }
        coVerify(exactly = seqs.size) {
            alerts.postAircraftAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any(), any())
        }
    }

    private val posted = mutableListOf<Instant?>()

    private fun recordPresenceAlerts() {
        coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            posted += arg<Instant?>(3)
        }
    }

    @Test
    fun `each aircraft event a watch wants alerts once with its aircraft and never moves the presence`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (watch) = watching("3C65A3", events = AircraftEvent.entries.toSet())
            val before = db.server.getState(watch.id)!!
            val snapshot = WatchEventAircraft(registration = "D-AIBL", altitudeFeet = 35_012.6)
            val matched = fake.aircraftEvent(
                "aircraft_matched",
                remoteOf(watch),
                aircraftId = "4B1805",
                callsign = "DLH4AB",
                aircraft = snapshot,
            )
            val left = fake.aircraftEvent("aircraft_unmatched", remoteOf(watch), aircraftId = "4B1805")
            // No earlier aircraft_matched for this one
            val lost = fake.aircraftEvent("aircraft_unmatched", remoteOf(watch), aircraftId = "3C6DD8", reason = "lost")

            sync.run("poll") shouldBe Done(moreWork = false)
            sync.run("next") shouldBe Done(moreWork = false)

            coVerify(exactly = 1) {
                alerts.postAircraftAlert(
                    match { it.id == watch.id },
                    matched.seq,
                    AircraftEvent.MATCHED,
                    "4B1805",
                    "DLH4AB",
                    NOW,
                    snapshot.toAlertAircraft(),
                    any(),
                )
            }
            coVerify(exactly = 1) {
                alerts.postAircraftAlert(
                    match { it.id == watch.id }, left.seq, AircraftEvent.LEFT, "4B1805", null, NOW, null, any(),
                )
            }
            coVerify(exactly = 1) {
                alerts.postAircraftAlert(
                    match { it.id == watch.id }, lost.seq, AircraftEvent.LOST, "3C6DD8", null, NOW, null, any(),
                )
            }
            coVerify(exactly = 3) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { alerts.postWatchSummary(any(), any(), any()) }
            db.server.getState(watch.id)!!.apply {
                presence shouldBe before.presence
                eventSeq shouldBe before.eventSeq
                lastMatchSeq shouldBe null
            }
            db.server.getOutbox().shouldBeEmpty()
            syncState().eventCursor shouldBe lost.seq
        }

    @Test
    fun `an aircraft event the watch can't take stays quiet`() = runBlocking<Unit> {
        aircraftEventsOn()
        val all = AircraftEvent.entries.toSet()
        val (everything) = watching("3C65A1", events = all)
        val (matchedOnly) = watching("3C65A2")
        val (muted) = watching("3C65A3", events = all, notify = false)
        val states = listOf(everything, matchedOnly, muted).associate { it.id to db.server.getState(it.id)!! }

        fake.aircraftEvent("aircraft_matched", remoteOf(everything), revision = remoteOf(everything).revision + 1)
        fake.aircraftEvent("aircraft_unmatched", remoteOf(matchedOnly))
        fake.aircraftEvent("aircraft_unmatched", remoteOf(everything), reason = "teleported")
        fake.aircraftEvent("aircraft_unmatched", remoteOf(everything), reason = null)
        fake.aircraftEvent("aircraft_teleported", remoteOf(everything))
        fake.aircraftEvent("aircraft_matched", remoteOf(muted))
        val last = fake.aircraftEvent("aircraft_matched", remoteOf(everything), aircraftId = null)

        sync.run("poll") shouldBe Done(moreWork = false)

        coVerify(exactly = 0) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { alerts.postWatchSummary(any(), any(), any()) }
        coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
        states.forEach { (id, before) ->
            db.server.getState(id)!!.apply {
                presence shouldBe before.presence
                eventSeq shouldBe before.eventSeq
            }
        }
        syncState().eventCursor shouldBe last.seq
    }

    @Test
    fun `a watch alerts only the reason of unmatched aircraft it asks for`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (leftOnly) = watching("3C65A1", events = setOf(AircraftEvent.LEFT))
        val (lostOnly) = watching("3C65A2", events = setOf(AircraftEvent.LOST))
        // None of these aircraft matched before
        val left = fake.aircraftEvent("aircraft_unmatched", remoteOf(leftOnly), aircraftId = "4B1801", reason = "left")
        fake.aircraftEvent("aircraft_unmatched", remoteOf(leftOnly), aircraftId = "4B1802", reason = "lost")
        fake.aircraftEvent("aircraft_unmatched", remoteOf(lostOnly), aircraftId = "4B1803", reason = "left")
        val lost = fake.aircraftEvent("aircraft_unmatched", remoteOf(lostOnly), aircraftId = "4B1804", reason = "lost")

        sync.run("poll") shouldBe Done(moreWork = false)

        coVerify(exactly = 1) {
            alerts.postAircraftAlert(
                match { it.id == leftOnly.id }, left.seq, AircraftEvent.LEFT, "4B1801", any(), any(), any(), any(),
            )
        }
        coVerify(exactly = 1) {
            alerts.postAircraftAlert(
                match { it.id == lostOnly.id }, lost.seq, AircraftEvent.LOST, "4B1804", any(), any(), any(), any(),
            )
        }
        coVerify(exactly = 2) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { alerts.postWatchSummary(any(), any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
        syncState().eventCursor shouldBe lost.seq
    }

    @Test
    fun `the same page applied twice alerts its aircraft event once`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = watching("3C65A3")
        val cursor = syncState().eventCursor!!
        val event = fake.aircraftEvent("aircraft_matched", remoteOf(watch))

        sync.run("poll") shouldBe Done(moreWork = false)

        db.server.getOutbox().shouldBeEmpty()
        db.server.upsertSync(syncState().copy(eventCursor = cursor))

        sync.run("replay") shouldBe Done(moreWork = false)

        verifyAircraftAlerts(watch, listOf(event.seq))
        coVerify(exactly = 1) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { alerts.postWatchSummary(any(), any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
        syncState().eventCursor shouldBe event.seq
    }

    @Test
    fun `an aircraft alert whose post failed waits in the outbox with its event until a later run posts it`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (watch) = watching("3C65A3")
            var failures = 1
            coEvery { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                if (failures-- > 0) throw IllegalStateException("killed while posting")
            }
            val event = fake.aircraftEvent("aircraft_matched", remoteOf(watch))

            sync.run("poll") shouldBe Done(moreWork = false)

            db.server.getOutbox().single().apply {
                id shouldBe individualId(event.seq)
                kind shouldBe KIND_INDIVIDUAL
                watchId shouldBe watch.id
                eventSeq shouldBe event.seq
                eventKind shouldBe "aircraft_matched"
                reason shouldBe null
                aircraftIds shouldBe "3C65A3"
                observedAt shouldBe NOW
            }
            syncState().apply {
                eventCursor shouldBe event.seq
                pollRunAircraft shouldBe 0
                pollRunAircraftPerWatch shouldBe null
            }

            sync.run("again") shouldBe Done(moreWork = false)

            coVerify(exactly = 2) {
                alerts.postAircraftAlert(match { it.id == watch.id }, event.seq, any(), any(), any(), any(), any(), any())
            }
            coVerify(exactly = 2) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
            db.server.getOutbox().shouldBeEmpty()
        }

    @Test
    fun `an aircraft alert posted right before the process died is posted again under the same event`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (watch) = watching("3C65A3", events = setOf(AircraftEvent.MATCHED, AircraftEvent.LOST))
            val posted = mutableListOf<Long>()
            var dies = true
            // Shown, then the process dies before the outbox row is deleted
            coEvery { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                posted += secondArg<Long>()
                if (dies) {
                    dies = false
                    throw CancellationException("process died after posting")
                }
            }
            val event = fake.aircraftEvent("aircraft_unmatched", remoteOf(watch), reason = "lost")

            shouldThrow<CancellationException> { sync.run("dies") }

            posted shouldBe listOf(event.seq)
            outboxIds() shouldBe setOf(individualId(event.seq))

            newSync().run("restarted") shouldBe Done(moreWork = false)

            posted shouldBe listOf(event.seq, event.seq)
            coVerify(exactly = 2) {
                alerts.postAircraftAlert(match { it.id == watch.id }, event.seq, AircraftEvent.LOST, "3C65A3", any(), any(), any(), any())
            }
            db.server.getOutbox().shouldBeEmpty()
        }

    @Test
    fun `an aircraft event behind the watch's presence still alerts and leaves the presence alone`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (watch) = watching("3C65A3")
            val cursor = syncState().eventCursor!!
            val event = fake.aircraftEvent("aircraft_matched", remoteOf(watch), aircraftId = "4B1805")
            val ahead = event.seq + 5
            db.server.upsertState(
                db.server.getState(watch.id)!!.copy(
                    presence = "present",
                    eventSeq = ahead,
                    lastMatchSeq = ahead,
                    lastMatchAt = NOW.minusSeconds(60),
                    lastMatchAircraftIds = "3C65A3",
                    lastMatchTotal = 1,
                )
            )
            val before = db.server.getState(watch.id)!!
            (cursor < event.seq && event.seq < before.eventSeq) shouldBe true

            sync.run("poll") shouldBe Done(moreWork = false)

            verifyAircraftAlerts(watch, listOf(event.seq))
            db.server.getState(watch.id)!!.apply {
                presence shouldBe before.presence
                eventSeq shouldBe before.eventSeq
                lastMatchSeq shouldBe before.lastMatchSeq
                lastMatchAt shouldBe before.lastMatchAt
                lastMatchAircraftIds shouldBe before.lastMatchAircraftIds
                lastMatchTotal shouldBe before.lastMatchTotal
            }
            syncState().eventCursor shouldBe event.seq
        }

    @Test
    fun `one busy watch alerts three aircraft on their own and summarizes the rest`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = watching("3C65A3")
        val events = aircraftIds(5).map { fake.aircraftEvent("aircraft_matched", remoteOf(watch), aircraftId = it) }

        sync.run("poll") shouldBe Done(moreWork = false)

        verifyAircraftAlerts(watch, events.take(3).map { it.seq })
        coVerify(exactly = 1) { alerts.postWatchSummary(match { it.id == watch.id }, 2, false) }
        coVerify(exactly = 1) { alerts.postWatchSummary(any(), any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
    }

    @Test
    fun `two busy watches share the aircraft budget and leave a third watch's presence alert alone`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (first, second) = watching("3C65A1", "3C65A2")
            val (plain) = watching("3C65A3", events = emptySet())
            val ids = aircraftIds(8)
            val firstEvents = ids.take(4).map { fake.aircraftEvent("aircraft_matched", remoteOf(first), aircraftId = it) }
            val secondEvents = ids.drop(4).map { fake.aircraftEvent("aircraft_matched", remoteOf(second), aircraftId = it) }
            val presence = fake.event("matched", remoteOf(plain))

            sync.run("poll") shouldBe Done(moreWork = false)

            verifyAircraftAlerts(first, firstEvents.take(3).map { it.seq })
            verifyAircraftAlerts(second, secondEvents.take(2).map { it.seq })
            coVerify(exactly = 1) { alerts.postWatchSummary(match { it.id == first.id }, 1, false) }
            coVerify(exactly = 1) { alerts.postWatchSummary(match { it.id == second.id }, 2, false) }
            coVerify(exactly = 2) { alerts.postWatchSummary(any(), any(), any()) }
            coVerify(exactly = 1) {
                alerts.postAlert(match { it.id == plain.id }, listOf("3C65A3"), 1, NOW, any(), any(), any())
            }
            coVerify(exactly = 1) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { alerts.postSummary(any(), any()) }
            db.server.getState(plain.id)!!.lastMatchSeq shouldBe presence.seq
        }

    @Test
    fun `an event that reached the cap only shows in the watch's summary, even with budget left`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (watch) = watching("3C65A3")
            fake.aircraftEvent("aircraft_matched", remoteOf(watch), capReached = true)

            sync.run("poll") shouldBe Done(moreWork = false)

            coVerify(exactly = 0) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) { alerts.postWatchSummary(match { it.id == watch.id }, 0, true) }
            coVerify(exactly = 1) { alerts.postWatchSummary(any(), any(), any()) }
        }

    @Test
    fun `a capped event after summarized ones adds the cap to their summary without counting`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = watching("3C65A3")
        val ids = aircraftIds(5)
        val events = ids.take(4).map { fake.aircraftEvent("aircraft_matched", remoteOf(watch), aircraftId = it) }
        fake.aircraftEvent("aircraft_matched", remoteOf(watch), aircraftId = ids[4], capReached = true)

        sync.run("poll") shouldBe Done(moreWork = false)

        verifyAircraftAlerts(watch, events.take(3).map { it.seq })
        coVerify(exactly = 1) { alerts.postWatchSummary(match { it.id == watch.id }, 1, true) }
        coVerify(exactly = 1) { alerts.postWatchSummary(any(), any(), any()) }
    }

    @Test
    fun `a capped event the watch doesn't ask for adds no cap to its summary`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = watching("3C65A3")
        val last = fake.aircraftEvent("aircraft_unmatched", remoteOf(watch), capReached = true)

        sync.run("poll") shouldBe Done(moreWork = false)

        coVerify(exactly = 0) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { alerts.postWatchSummary(any(), any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
        syncState().eventCursor shouldBe last.seq
    }

    @Test
    fun `after a long gap old aircraft events go into the watch's summary and recent ones alert`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = watching("3C65A3")
        db.server.upsertSync(syncState().copy(lastPollAt = NOW.minus(Duration.ofHours(5))))
        // The expected gap is 60 min + 10 min flex + 15 min grace
        fake.aircraftEvent("aircraft_matched", remoteOf(watch), aircraftId = "AA0001", observedAt = NOW.minus(Duration.ofHours(4)))
        val recent = fake.aircraftEvent(
            "aircraft_matched",
            remoteOf(watch),
            aircraftId = "AA0002",
            observedAt = NOW.minus(Duration.ofMinutes(10)),
        )

        sync.run("poll") shouldBe Done(moreWork = false)

        verifyAircraftAlerts(watch, listOf(recent.seq))
        coVerify(exactly = 1) { alerts.postWatchSummary(match { it.id == watch.id }, 1, false) }
    }

    @Test
    fun `a poll run cut short resumes on a new instance with every alert count it used`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (busy, other) = watching("3C65A1", "3C65A2")
        val plain = watching("3C65B1", "3C65B2", "3C65B3", "3C65B4", "3C65B5", "3C65B6", events = emptySet())
        val ids = aircraftIds(7)
        // Pages of four: busy's three slots and one presence alert, then the ones that need the stored counts
        val busyEvents = ids.take(3).map { fake.aircraftEvent("aircraft_matched", remoteOf(busy), aircraftId = it) }
        val firstPresence = fake.event("matched", remoteOf(plain[0]))
        val busyExtra = fake.aircraftEvent("aircraft_matched", remoteOf(busy), aircraftId = ids[3])
        val otherEvents = ids.drop(4).map { fake.aircraftEvent("aircraft_matched", remoteOf(other), aircraftId = it) }
        plain.drop(1).forEach { fake.event("matched", remoteOf(it)) }
        fake.eventPageSize = 4
        var polls = 0
        fake.intercept = { call ->
            if (call.path.startsWith(EVENTS_PATH) && ++polls == 2) problem(500, "internal_error") else null
        }

        shouldThrow<ServerApiException> { sync.run("cut short") }

        syncState().apply {
            eventCursor shouldBe firstPresence.seq
            pollRunIndividual shouldBe 1
            pollRunAircraft shouldBe 3
            pollRunAircraftPerWatch shouldBe """{"${busy.id}":3}"""
            pollRunId.shouldNotBeNull()
        }
        outboxIds() shouldBe busyEvents.map { individualId(it.seq) }.toSet() + individualId(firstPresence.seq)
        fake.intercept = { null }

        newSync().run("resume") shouldBe Done(moreWork = false)

        verifyAircraftAlerts(busy, busyEvents.map { it.seq })
        verifyAircraftAlerts(other, otherEvents.take(2).map { it.seq })
        coVerify(exactly = 0) {
            alerts.postAircraftAlert(any(), busyExtra.seq, any(), any(), any(), any(), any(), any())
        }
        coVerify(exactly = 1) { alerts.postWatchSummary(match { it.id == busy.id }, 1, false) }
        coVerify(exactly = 1) { alerts.postWatchSummary(match { it.id == other.id }, 1, false) }
        coVerify(exactly = 2) { alerts.postWatchSummary(any(), any(), any()) }
        plain.take(5).forEach { watch ->
            coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any()) }
        }
        coVerify(exactly = 5) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { alerts.postSummary(sightings = 1, watches = 1) }
        syncState().apply {
            pollRunId shouldBe null
            pollRunIndividual shouldBe 0
            pollRunAircraft shouldBe 0
            pollRunAircraftPerWatch shouldBe null
        }
        db.server.getOutbox().shouldBeEmpty()
    }

    @Test
    fun `a watch's aircraft summary waits until its poll run caught up`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = watching("3C65A3")
        fake.eventPageSize = 1
        val events = aircraftIds(4).map { fake.aircraftEvent("aircraft_matched", remoteOf(watch), aircraftId = it) }
        repeat(7) { fake.gap() }

        sync.run("capped") shouldBe Done(moreWork = true)

        verifyAircraftAlerts(watch, events.take(3).map { it.seq })
        coVerify(exactly = 0) { alerts.postWatchSummary(any(), any(), any()) }
        val runId = syncState().pollRunId.shouldNotBeNull()
        db.server.getOutbox().single().apply {
            id shouldBe watchSummaryId(runId, watch.id)
            kind shouldBe KIND_SUMMARY
            watchId shouldBe watch.id
            summaryCount shouldBe 1
            capReached shouldBe false
        }

        sync.run("resume") shouldBe Done(moreWork = false)

        coVerify(exactly = 1) { alerts.postWatchSummary(match { it.id == watch.id }, 1, false) }
        coVerify(exactly = 1) { alerts.postWatchSummary(any(), any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
    }

    @Test
    fun `a presence match stays quiet once the server reports the watch's matches per aircraft`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = watching("3C65A3")
        db.server.getState(watch.id)!!.aircraftAlertsFromSeq shouldBe 0L
        val match = fake.event("matched", remoteOf(watch))
        val aircraft = fake.aircraftEvent("aircraft_matched", remoteOf(watch))

        sync.run("poll") shouldBe Done(moreWork = false)

        coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        verifyAircraftAlerts(watch, listOf(aircraft.seq))
        db.server.getState(watch.id)!!.apply {
            presence shouldBe "present"
            eventSeq shouldBe match.seq
            lastMatchSeq shouldBe match.seq
            aircraftAlertsFromSeq shouldBe 0L
        }
    }

    @Test
    fun `a presence match from before the settings took effect alerts, a later one on another page stays quiet`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (watch) = watching("3C65A3", events = emptySet())
            val early = fake.event("matched", remoteOf(watch))
            db.updateAlertSettings(watch.id, SyncTestHarness.MATCHED)
            var later = emptyList<WatchEvent>()
            // The server answers the selection, then reports per aircraft
            fake.intercept = { call ->
                if (call.path == SELECTION_PATH) {
                    fake.intercept = { null }
                    fake.select(call).also {
                        later = listOf(
                            fake.event("cleared", remoteOf(watch)),
                            fake.event("matched", remoteOf(watch)),
                            fake.aircraftEvent("aircraft_matched", remoteOf(watch)),
                        )
                    }
                } else {
                    null
                }
            }
            fake.eventPageSize = 1

            sync.run("select") shouldBe Done(moreWork = false)

            coVerify(exactly = 1) {
                alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, NOW, any(), any(), any())
            }
            coVerify(exactly = 1) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
            verifyAircraftAlerts(watch, listOf(later[2].seq))
            db.server.getState(watch.id)!!.apply {
                aircraftAlertsFromSeq shouldBe early.seq
                ackedSettingsGeneration shouldBe 1L
                presence shouldBe "present"
                eventSeq shouldBe later[1].seq
                lastMatchSeq shouldBe later[1].seq
            }
        }

    @Test
    fun `a presence match alerts again once the server stops serving aircraft events`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = watching("3C65A3")
        db.server.getState(watch.id)!!.aircraftAlertsFromSeq shouldBe 0L
        accessState.value = access(aircraftEvents = false, fetchedAt = NOW.plusSeconds(60))
        fake.aircraftEventsOn = false
        sync.requestReread()
        val matched = fake.event("matched", remoteOf(watch))

        sync.run("lost") shouldBe Done(moreWork = false)

        db.server.getState(watch.id)!!.apply {
            serverAlertSettings shouldBe null
            aircraftAlertsFromSeq shouldBe null
            lastMatchSeq shouldBe matched.seq
        }
        coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a presence match alerts again once the watch no longer wants matched aircraft`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = watching("3C65A3")
        db.server.getState(watch.id)!!.aircraftAlertsFromSeq.shouldNotBeNull()
        // The server still holds matched: the change is not sent yet
        val heldUntil = NOW.plus(Duration.ofDays(1))
        db.server.upsertSync(syncState().copy(uploadsNotBefore = heldUntil))
        db.updateAlertSettings(watch.id, WatchAlertSettings(setOf(AircraftEvent.LEFT)))
        val matched = fake.event("matched", remoteOf(watch))
        val callsBefore = fake.calls.size

        sync.run("switched off", periodic = true) shouldBe Done(moreWork = false, resumeAt = heldUntil)

        selections(callsBefore).shouldBeEmpty()
        accessState.value!!.offersWatchAircraftEvents shouldBe true
        db.server.getState(watch.id)!!.apply {
            serverAlertSettings shouldBe MATCHED_SETTINGS
            aircraftAlertsFromSeq shouldBe null
            lastMatchSeq shouldBe matched.seq
        }
        coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a settings change drops the watch's pending aircraft alerts and keeps its presence alert`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = watching("3C65A3", events = setOf(AircraftEvent.LEFT))
        coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } throws
                IllegalStateException("killed while posting")
        coEvery { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) } throws
                IllegalStateException("killed while posting")
        coEvery { alerts.postWatchSummary(any(), any(), any()) } throws IllegalStateException("killed while posting")
        val presence = fake.event("matched", remoteOf(watch))
        val left = fake.aircraftEvent("aircraft_unmatched", remoteOf(watch))
        fake.aircraftEvent("aircraft_unmatched", remoteOf(watch), aircraftId = "4B1805", capReached = true)

        sync.run("failing") shouldBe Done(moreWork = false)

        val summary = db.server.getOutbox().single { it.kind == KIND_SUMMARY }
        summary.watchId shouldBe watch.id
        outboxIds() shouldBe setOf(individualId(presence.seq), individualId(left.seq), summary.id)

        // Still wants left aircraft: only the change itself drops them
        db.updateAlertSettings(watch.id, WatchAlertSettings(setOf(AircraftEvent.LEFT, AircraftEvent.LOST)))

        outboxIds() shouldBe setOf(individualId(presence.seq))
        coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } just Runs
        coEvery { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) } just Runs
        coEvery { alerts.postWatchSummary(any(), any(), any()) } just Runs

        sync.run("next") shouldBe Done(moreWork = false)

        coVerify(exactly = 1) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { alerts.postWatchSummary(any(), any(), any()) }
        coVerify(exactly = 2) { alerts.postAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
    }

    @Test
    fun `an edit after a failed post drops the aircraft alert of the old definition`() = runBlocking<Unit> {
        aircraftEventsOn()
        val watch = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
        db.updateNotification(watch.id, true)
        db.updateAlertSettings(watch.id, SyncTestHarness.MATCHED)
        sync.run("setup") shouldBe Done(moreWork = false)
        coEvery { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) } throws
                IllegalStateException("killed while posting")
        val event = fake.aircraftEvent("aircraft_matched", remoteOf(watch))

        sync.run("failing") shouldBe Done(moreWork = false)

        outboxIds() shouldBe setOf(individualId(event.seq))

        db.updateLocation(watch.id, 51.0, 9.0, 5_000f, null, null, "Home")

        db.server.getOutbox().shouldBeEmpty()
        coEvery { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) } just Runs

        sync.run("edited") shouldBe Done(moreWork = false)

        coVerify(exactly = 1) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `the flush drops aircraft alerts the watch no longer wants and summaries of a quiet watch`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (watch) = watching("3C65A3")
            val (quiet) = watching("3C65A4", notify = false)
            val (leftOnly) = watching("3C65A5", events = setOf(AircraftEvent.LEFT))
            val (lostOnly) = watching("3C65A6", events = setOf(AircraftEvent.LOST))
            val snapshot = WatchAlertAircraft(registration = "D-AIBL", altitudeFt = 35_000)
            fun aircraftRow(seq: Long, kind: String, reason: String?, of: Watch = watch) = WatchNotificationOutboxEntity(
                id = individualId(seq),
                installationId = INSTALLATION_A,
                kind = KIND_INDIVIDUAL,
                watchId = of.id,
                eventSeq = seq,
                aircraftIds = "4B1805",
                observedAt = NOW,
                callsign = "DLH4AB",
                createdAt = NOW,
                aircraft = snapshot.encode(),
                eventKind = kind,
                reason = reason,
            )
            fun summaryRow(runId: String, of: Watch, count: Int, cap: Boolean) = WatchNotificationOutboxEntity(
                id = watchSummaryId(runId, of.id),
                installationId = INSTALLATION_A,
                kind = KIND_SUMMARY,
                watchId = of.id,
                observedAt = NOW,
                summaryCount = count,
                capReached = cap,
                createdAt = NOW,
            )
            db.server.upsertOutbox(
                listOf(
                    aircraftRow(101, "aircraft_unmatched", "lost"),
                    aircraftRow(102, "aircraft_matched", null),
                    aircraftRow(103, "aircraft_unmatched", "lost", of = leftOnly),
                    aircraftRow(104, "aircraft_unmatched", "left", of = lostOnly),
                    summaryRow("run-x", quiet, count = 2, cap = false),
                    summaryRow("run-y", watch, count = 0, cap = true),
                )
            )

            sync.run("flush") shouldBe Done(moreWork = false)

            coVerify(exactly = 1) {
                alerts.postAircraftAlert(
                    match { it.id == watch.id }, 102, AircraftEvent.MATCHED, "4B1805", "DLH4AB", NOW, snapshot, any(),
                )
            }
            coVerify(exactly = 1) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) { alerts.postWatchSummary(match { it.id == watch.id }, 0, true) }
            coVerify(exactly = 1) { alerts.postWatchSummary(any(), any(), any()) }
            db.server.getOutbox().shouldBeEmpty()
        }

    @Test
    fun `a flush skips the aircraft alert and summary of a watch whose definition changed while it was posting`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (first) = watching("3C65A1")
            val edited = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
            db.updateNotification(edited.id, true)
            db.updateAlertSettings(edited.id, SyncTestHarness.MATCHED)
            sync.run("setup") shouldBe Done(moreWork = false)
            fun aircraftRow(seq: Long, of: Watch) = WatchNotificationOutboxEntity(
                id = individualId(seq),
                installationId = INSTALLATION_A,
                kind = KIND_INDIVIDUAL,
                watchId = of.id,
                eventSeq = seq,
                aircraftIds = "4B1805",
                observedAt = NOW,
                createdAt = NOW,
                eventKind = "aircraft_matched",
            )
            // Posted in id order: event:101, event:102, then the summary
            db.server.upsertOutbox(
                listOf(
                    aircraftRow(101, first),
                    aircraftRow(102, edited),
                    WatchNotificationOutboxEntity(
                        id = watchSummaryId("run-x", edited.id),
                        installationId = INSTALLATION_A,
                        kind = KIND_SUMMARY,
                        watchId = edited.id,
                        observedAt = NOW,
                        summaryCount = 2,
                        createdAt = NOW,
                    ),
                )
            )
            coEvery { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                if (firstArg<Watch>().id == first.id) db.updateLocation(edited.id, 51.0, 9.0, 5_000f, null, null, "Home")
            }

            sync.run("flush") shouldBe Done(moreWork = false)

            coVerify(exactly = 1) {
                alerts.postAircraftAlert(match { it.id == first.id }, 101, any(), any(), any(), any(), any(), any())
            }
            coVerify(exactly = 1) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { alerts.postWatchSummary(any(), any(), any()) }
            db.server.getOutbox().shouldBeEmpty()
        }

    @Test
    fun `a selection whose answer was lost takes its boundary from the list it was built from`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (watch) = watching("3C65A3", events = emptySet())
            db.updateAlertSettings(watch.id, SyncTestHarness.MATCHED)
            var builtFrom: Long? = null
            // Committed, then the connection drops before the answer arrives
            fake.intercept = { call ->
                when {
                    call.method == "GET" && call.path == LIST_PATH -> {
                        if (builtFrom == null) builtFrom = fake.cursor
                        null
                    }

                    call.path == SELECTION_PATH -> {
                        fake.intercept = { null }
                        fake.select(call).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                    }

                    else -> null
                }
            }

            shouldThrow<IOException> { sync.run("lost") }

            val boundary = builtFrom.shouldNotBeNull()
            remoteOf(watch).alertSettings shouldBe obj(MATCHED_SETTINGS)
            db.server.getState(watch.id)!!.apply {
                aircraftAlertsFromSeq shouldBe null
                pendingAircraftAlertsFromSeq shouldBe boundary
            }
            val presenceAt = NOW.minusSeconds(90)
            val quiet = fake.event("matched", remoteOf(watch), observedAt = presenceAt)
            val aircraft = fake.aircraftEvent("aircraft_matched", remoteOf(watch), observedAt = NOW.minusSeconds(30))
            sync.requestReread()

            sync.run("recovery") shouldBe Done(moreWork = false)

            (quiet.seq > boundary && quiet.seq < fake.cursor) shouldBe true
            db.server.getState(watch.id)!!.apply {
                ackedSettingsGeneration shouldBe 1L
                aircraftAlertsFromSeq shouldBe boundary
                pendingAircraftAlertsFromSeq shouldBe null
                lastMatchSeq shouldBe quiet.seq
            }
            coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), presenceAt, any(), any(), any()) }
            coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) {
                alerts.postAircraftAlert(
                    match { it.id == watch.id }, aircraft.seq, any(), any(), any(), NOW.minusSeconds(30), any(), any(),
                )
            }
            selections().size shouldBe 1
        }

    @Test
    fun `the boundary is the cursor of the list the selection was built from`() = runBlocking<Unit> {
        aircraftEventsOn()
        val watch = created { db.createAircraft("3C65A3", "") }
        db.updateNotification(watch.id, true)
        sync.run("setup") shouldBe Done(moreWork = false)
        db.server.getState(watch.id)!!.aircraftAlertsFromSeq shouldBe null
        db.updateAlertSettings(watch.id, MATCHED)

        var getCursor: Long? = null
        var between: WatchEvent? = null
        var aircraft: WatchEvent? = null
        // The server's cursor moves between the list read for the selection and the selection's answer
        fake.intercept = { call ->
            when {
                call.method == "GET" && call.path == LIST_PATH -> {
                    if (between == null) getCursor = fake.cursor
                    null
                }

                call.method == "PUT" && call.path == SELECTION_PATH -> {
                    fake.intercept = { null }
                    between = fake.event("matched", remoteOf(watch.id))
                    fake.select(call).also {
                        aircraft = fake.aircraftEvent("aircraft_matched", remoteOf(watch.id))
                    }
                }

                else -> null
            }
        }

        sync.run("select") shouldBe Done(moreWork = false)

        val preSelectionCursor = getCursor.shouldNotBeNull()
        between.shouldNotBeNull().seq shouldBe preSelectionCursor + 1
        db.server.getState(watch.id)!!.aircraftAlertsFromSeq shouldBe preSelectionCursor
        coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) {
            alerts.postAircraftAlert(
                match { it.id == watch.id }, aircraft!!.seq, any(), any(), any(), any(), any(), any(),
            )
        }
    }

    @Test
    fun `an unrelated settings change not sent yet keeps the boundary while both sides still want matched`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val watch = created { db.createAircraft("3C65A3", "") }
            db.updateNotification(watch.id, true)
            db.updateAlertSettings(watch.id, MATCHED)
            sync.run("setup") shouldBe Done(moreWork = false)
            val boundary = db.server.getState(watch.id)!!.aircraftAlertsFromSeq.shouldNotBeNull()

            db.updateAlertSettings(watch.id, WatchAlertSettings(setOf(AircraftEvent.MATCHED, AircraftEvent.LEFT)))
            val sync0 = db.server.getSync(INSTALLATION_A)!!
            val heldUntil = NOW.plus(Duration.ofDays(1))
            db.server.upsertSync(sync0.copy(uploadsNotBefore = heldUntil))
            val callsBefore = fake.calls.size

            // A periodic run reads the list without sending the selection
            sync.run("periodic", periodic = true) shouldBe Done(moreWork = false, resumeAt = heldUntil)

            selections(callsBefore).shouldBeEmpty()
            db.server.getState(watch.id)!!.apply {
                serverAlertSettings shouldBe MATCHED_SETTINGS
                aircraftAlertsFromSeq shouldBe boundary
            }

            val match = fake.event("matched", remoteOf(watch.id))
            fake.aircraftEvent("aircraft_matched", remoteOf(watch.id))

            sync.run("poll") shouldBe Done(moreWork = false, resumeAt = heldUntil)

            (match.seq > boundary) shouldBe true
            coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `a presence match alerts when the access stopped offering aircraft events during the run`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val watch = created { db.createAircraft("3C65A3", "") }
            db.updateNotification(watch.id, true)
            db.updateAlertSettings(watch.id, MATCHED)
            sync.run("setup") shouldBe Done(moreWork = false)
            db.server.getState(watch.id)!!.aircraftAlertsFromSeq shouldBe 0L

            val matched = fake.event("matched", remoteOf(watch.id))
            // The access refreshes while the run is under way, before the events page is applied
            fake.intercept = { call ->
                if (call.path.startsWith(EVENTS_PATH)) {
                    fake.intercept = { null }
                    accessState.value = access(aircraftEvents = false, fetchedAt = NOW.plusSeconds(60))
                }
                null
            }

            sync.run("poll") shouldBe Done(moreWork = false)

            accessState.value!!.offersWatchAircraftEvents shouldBe false
            db.server.getState(watch.id)!!.lastMatchSeq shouldBe matched.seq
            coVerify(exactly = 1) {
                alerts.postAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any())
            }
        }

    @Test
    fun `a flush skips an aircraft alert an edit deleted while the flush was posting`() = runBlocking<Unit> {
        aircraftEventsOn()
        val watches = listOf("3C65A1", "3C65A2").map { hex ->
            created { db.createAircraft(hex, "") }.also {
                db.updateNotification(it.id, true)
                db.updateAlertSettings(it.id, MATCHED)
            }
        }
        sync.run("setup") shouldBe Done(moreWork = false)
        val (first, second) = watches

        fun aircraftRow(seq: Long, watch: Watch) = WatchNotificationOutboxEntity(
            id = individualId(seq),
            installationId = INSTALLATION_A,
            kind = KIND_INDIVIDUAL,
            watchId = watch.id,
            eventSeq = seq,
            aircraftIds = "4B1805",
            observedAt = NOW,
            createdAt = NOW,
            eventKind = "aircraft_matched",
        )
        db.server.upsertOutbox(listOf(aircraftRow(101, first), aircraftRow(102, second)))

        var edited: Watch? = null
        // Whichever row posts first, the user edits the other watch meanwhile; the edit still asks for matched
        coEvery { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            val posted = firstArg<Watch>()
            if (edited == null) {
                val other = if (posted.id == first.id) second else first
                edited = other
                db.updateAlertSettings(other.id, WatchAlertSettings(setOf(AircraftEvent.MATCHED, AircraftEvent.LEFT)))
            }
        }

        sync.run("flush") shouldBe Done(moreWork = false)

        val other = edited!!
        coVerify(exactly = 0) {
            alerts.postAircraftAlert(match { it.id == other.id }, any(), any(), any(), any(), any(), any(), any())
        }
        coVerify(exactly = 1) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
    }

    @Test
    fun `route A - a pending cursor left by an unrelated settings change does not become the restored boundary`() =
        runBlocking<Unit> {
            recordPresenceAlerts()
            aircraftEventsOn()
            val watch = created { db.createAircraft("3C65A3", "") }
            db.updateNotification(watch.id, true)
            db.updateAlertSettings(watch.id, MATCHED)
            sync.run("setup")
            val boundary = db.server.getState(watch.id)!!.aircraftAlertsFromSeq.shouldNotBeNull()

            // Moves the cursor past the boundary without a presence alert
            fake.event("cleared", remoteOf(watch.id))
            val selectionCursor = fake.cursor
            db.updateAlertSettings(watch.id, WatchAlertSettings(setOf(AircraftEvent.MATCHED, AircraftEvent.LEFT)))
            sync.run("unrelated settings change")

            selections().size shouldBe 2
            val afterAck = db.server.getState(watch.id)!!
            afterAck.aircraftAlertsFromSeq shouldBe boundary
            val pendingAfterAck = afterAck.pendingAircraftAlertsFromSeq

            // The server stops serving aircraft events, the access still offers them
            fake.aircraftEventsOn = false
            sync.run("periodic without aircraft events", periodic = true)
            db.server.getState(watch.id)!!.aircraftAlertsFromSeq shouldBe null

            val presenceAt = NOW.minusSeconds(30)
            val presence = fake.event("matched", remoteOf(watch.id), observedAt = presenceAt)

            // Back again: the run's reread restores the boundary before its events poll reads the match
            fake.aircraftEventsOn = true
            sync.requestReread()
            var restoringCursor: Long? = null
            fake.intercept = { call ->
                if (call.method == "GET" && call.path == LIST_PATH && restoringCursor == null) {
                    restoringCursor = fake.cursor
                }
                null
            }
            sync.run("restored")

            val restoredFrom = restoringCursor.shouldNotBeNull()
            (selectionCursor < presence.seq && presence.seq <= restoredFrom) shouldBe true
            selections().size shouldBe 2
            val restored = db.server.getState(watch.id)!!
            restored.lastMatchSeq shouldBe presence.seq
            assertSoftly {
                withClue("restored boundary (stale selection cursor was $selectionCursor)") {
                    restored.aircraftAlertsFromSeq shouldBe restoredFrom
                }
                withClue("presence alerts posted") { posted shouldBe listOf(presenceAt) }
                withClue("pending cursor right after the unrelated selection's acknowledgement") {
                    pendingAfterAck shouldBe null
                }
            }
        }

    @Test
    fun `route B - a lost selection's pending cursor does not outlive a capability loss`() = runBlocking<Unit> {
        recordPresenceAlerts()
        aircraftEventsOn()
        val watch = created { db.createAircraft("3C65A3", "") }
        db.updateNotification(watch.id, true)
        sync.run("setup")
        db.server.getState(watch.id)!!.aircraftAlertsFromSeq shouldBe null

        // Moves the cursor off 0, polled only after the lost run
        fake.event("cleared", remoteOf(watch.id))
        db.updateAlertSettings(watch.id, MATCHED)
        var builtFrom: Long? = null
        // Committed, then the connection drops before the answer arrives
        fake.intercept = { call ->
            when {
                call.method == "GET" && call.path == LIST_PATH -> {
                    if (builtFrom == null) builtFrom = fake.cursor
                    null
                }

                call.path == SELECTION_PATH -> {
                    fake.intercept = { null }
                    fake.select(call).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                }

                else -> null
            }
        }
        shouldThrow<IOException> { sync.run("lost") }
        val selectionCursor = builtFrom.shouldNotBeNull()
        remoteOf(watch.id).alertSettings shouldBe obj(MATCHED_SETTINGS)
        db.server.getState(watch.id)!!.aircraftAlertsFromSeq shouldBe null

        // Before the next successful list the server stops serving aircraft events, and the access follows
        accessState.value = access(aircraftEvents = false)
        fake.aircraftEventsOn = false
        sync.requestReread()
        sync.run("without aircraft events")
        selections().size shouldBe 1
        db.server.getState(watch.id)!!.aircraftAlertsFromSeq shouldBe null

        val presenceAt = NOW.minusSeconds(30)
        val presence = fake.event("matched", remoteOf(watch.id), observedAt = presenceAt)

        // Back again: the run's reread restores the boundary before its events poll reads the match
        aircraftEventsOn()
        sync.requestReread()
        var restoringCursor: Long? = null
        fake.intercept = { call ->
            if (call.method == "GET" && call.path == LIST_PATH && restoringCursor == null) {
                restoringCursor = fake.cursor
            }
            null
        }
        sync.run("recovery")

        val restoredFrom = restoringCursor.shouldNotBeNull()
        (selectionCursor < presence.seq && presence.seq <= restoredFrom) shouldBe true
        selections().size shouldBe 1
        val restored = db.server.getState(watch.id)!!
        restored.lastMatchSeq shouldBe presence.seq
        restored.ackedSettingsGeneration shouldBe db.snapshot().single { it.id == watch.id }.settingsGeneration
        assertSoftly {
            withClue("restored boundary (stale selection cursor was $selectionCursor)") {
                restored.aircraftAlertsFromSeq shouldBe restoredFrom
            }
            withClue("presence alerts posted") { posted shouldBe listOf(presenceAt) }
        }
    }
}
