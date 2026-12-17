package eu.darken.apl.map.core

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.query.MapSnapshot
import eu.darken.apl.main.core.query.QuerySnapshot
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.api.AircraftPosition
import eu.darken.apl.server.api.Allowance
import eu.darken.apl.server.api.HistoryAircraftResponse
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.MapAircraft
import eu.darken.apl.server.api.SelectedLastSeen
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.server.api.UsageUpdate
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.io.IOException
import java.time.Instant

/** The provider's ticker, the clock and the answers all run on the test scheduler's virtual time. */
class MapAircraftProviderAnswerTest : BaseTest() {

    private val aircraftRepo = mockk<AircraftRepo>()
    private lateinit var serverClock: ServerClock
    private val queries = mutableListOf<AircraftRepo.ViewingQuery.Map>()
    private val answers = MutableSharedFlow<AircraftRepo.MapViewingState>(extraBufferCapacity = 16)
    private var latest: MapAircraftProvider.Frame? = null
    private val viewPendings = mutableListOf<Boolean>()
    private var trailCursor: ((AircraftRepo.ViewingQuery.Map) -> AircraftRepo.TrailCursor?)? = null

    private fun TestScope.provider(): MapAircraftProvider {
        serverClock = ServerClock(object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        }).apply { noteServerTime(SERVER_TIME) }
        every { aircraftRepo.mapViewing(any(), any(), any()) } answers {
            val source = firstArg<Flow<AircraftRepo.ViewingQuery.Map>>()
            trailCursor = secondArg()
            channelFlow {
                launch { source.collect { synchronized(queries) { queries.add(it) } } }
                answers.collect { send(it) }
            }
        }
        return MapAircraftProvider(aircraftRepo, serverClock, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
    }

    private fun TestScope.start(provider: MapAircraftProvider): Job = backgroundScope.launch {
        provider.frames.collect {
            latest = it
            viewPendings.add(it.viewPending)
        }
    }

    /** Whether any frame while [block] ran was view pending. */
    private inline fun TestScope.anyViewPending(block: TestScope.() -> Unit): Boolean {
        val from = viewPendings.size
        block()
        return viewPendings.drop(from).any { it }
    }

    private fun TestScope.settle(millis: Long = 350) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun view(zoom: Double = 8.0) = MapViewport(south = 50.0, north = 52.0, west = 8.0, east = 12.0, zoom = zoom)

    // One level closer shows half the span, well inside what the wider view fetched
    private fun zoomedIn() = MapViewport(south = 50.5, north = 51.5, west = 9.0, east = 11.0, zoom = 9.0)

    private fun answer(
        query: AircraftRepo.ViewingQuery.Map,
        capped: Boolean = false,
        trail: List<TrailPoint>? = null,
        farAway: Boolean = false,
        age: Long = 0,
        cutoffAltitudeFeet: Double? = null,
    ): AircraftRepo.MapViewingState {
        val now = serverClock.now().toEpochMilli()
        return answerWith(
            query,
            aircraft = listOfNotNull(
                MapAircraft(id = "3c65a3", position = AircraftPosition(51.0, 10.0, now - age), callsign = "DLH453"),
                MapAircraft(id = "4b1805", position = AircraftPosition(51.0, 16.0, now)).takeIf { farAway },
            ),
            capped = capped,
            trail = trail,
            cutoffAltitudeFeet = cutoffAltitudeFeet,
        )
    }

    private fun answerWith(
        query: AircraftRepo.ViewingQuery.Map,
        aircraft: List<MapAircraft>,
        capped: Boolean = false,
        trail: List<TrailPoint>? = null,
        withSelected: Boolean = true,
        cutoffAltitudeFeet: Double? = null,
        lastSeen: SelectedLastSeen? = null,
        totalMatching: Int? = null,
        /** Set, [trail] is a delta since this cursor instead of the whole trail. */
        trailSince: Long? = null,
    ): AircraftRepo.MapViewingState {
        val now = serverClock.now().toEpochMilli()
        return AircraftRepo.MapViewingState.Snapshot(
            MapSnapshot(
                query = query,
                trailSince = trailSince ?: if (query.selected != null) 0L else null,
                aircraft = aircraft,
                selected = query.selected
                    ?.takeIf { withSelected }
                    ?.let { FakeAircraft(hex = it.uppercase(), callsign = "gen${query.selectionGeneration}") },
                trail = trail,
                trailReset = trail != null && trailSince == null,
                complete = true,
                capped = capped,
                totalMatching = totalMatching,
                snapshot = QuerySnapshot(
                    serverTime = Instant.ofEpochMilli(now),
                    receivedAtElapsed = serverClock.elapsed(),
                    sourceTime = Instant.ofEpochMilli(now),
                    fetchedAt = Instant.ofEpochMilli(now),
                    expiresAt = Instant.ofEpochMilli(now + 120_000),
                    complete = true,
                    stale = false,
                    unpositionedAircraft = 0,
                ),
                usage = UsageUpdate("principal", "VIEWING", 0, Allowance(1, 0, 0, 1)),
                cutoffAltitudeFeet = cutoffAltitudeFeet,
                selectedLastSeen = lastSeen,
            )
        )
    }

    private fun lastQuery() = synchronized(queries) { queries.last() }

    private fun queryCount() = synchronized(queries) { queries.size }

    @Test
    fun `an answer is drawn, a capped one is asked again when zooming in`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 8.0))
        settle()

        answers.emit(answer(lastQuery(), capped = true))
        settle()
        latest?.traffic?.map { it.hex } shouldBe listOf("3C65A3")
        latest?.capped shouldBe true

        // Still inside what was fetched, but a capped answer may have left aircraft out
        val before = queryCount()
        provider.onViewport(zoomedIn())
        settle()
        (queryCount() > before) shouldBe true
    }

    @Test
    fun `a capped answer's cutoff altitude reaches the frame, an uncapped one's does not`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        settle()

        answers.emit(answer(lastQuery(), capped = true, cutoffAltitudeFeet = 24_125.0))
        settle()
        latest?.capped shouldBe true
        latest?.cutoffAltitudeFeet shouldBe 24_125.0

        answers.emit(answer(lastQuery(), capped = false, cutoffAltitudeFeet = 24_125.0))
        settle()
        latest?.capped shouldBe false
        latest?.cutoffAltitudeFeet shouldBe null
    }

    @Test
    fun `an answer for the other military filter is pending until the matching one arrives`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        settle()
        answers.emit(answer(lastQuery(), capped = true))
        settle()
        latest?.filterPending shouldBe false

        provider.setFilter(MapAircraftProvider.Filter(militaryOnly = true))
        settle()
        latest?.filterPending shouldBe true

        answers.emit(answer(lastQuery()))
        settle()
        latest?.filterPending shouldBe false
        lastQuery().militaryOnly shouldBe true
    }

    @Test
    fun `an answer for other kinds is pending until the matching one arrives`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        settle()
        answers.emit(answer(lastQuery()))
        settle()
        latest?.filterPending shouldBe false

        provider.setFilter(MapAircraftProvider.Filter(kinds = setOf(AircraftKind.HELICOPTER)))
        settle()
        latest?.filterPending shouldBe true

        answers.emit(answer(lastQuery()))
        settle()
        latest?.filterPending shouldBe false
        lastQuery().kinds shouldBe listOf("helicopter")
    }

    private fun ofKind(id: String, kind: String, lat: Double = 51.0, military: Boolean = false) =
        MapAircraft(id = id, position = AircraftPosition(lat, 10.0, now()), military = military, kind = kind)

    private fun mixedKinds() = listOf(
        ofKind("3c65a3", "plane"),
        ofKind("4b1805", "plane", lat = 51.2),
        ofKind("3c0001", "helicopter", lat = 51.4),
        ofKind("ae1234", "glider", lat = 51.6, military = true),
    )

    @Test
    fun `an answer asked for all kinds is filtered by kind until the matching one arrives`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        settle()
        answers.emit(answerWith(lastQuery(), mixedKinds()))
        settle()
        latest!!.traffic.size shouldBe 4

        provider.setFilter(MapAircraftProvider.Filter(kinds = setOf(AircraftKind.HELICOPTER)))
        settle()
        latest!!.filterPending shouldBe true
        latest!!.traffic.map { it.hex } shouldBe listOf("3C0001")
        latest!!.onScreen.map { it.hex } shouldBe listOf("3C0001")
    }

    @Test
    fun `selected and pinned aircraft stay visible under military only and a kind filter`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.pin(listOf("3c65a3"))
        provider.select("4b1805")
        provider.setFilter(MapAircraftProvider.Filter(militaryOnly = true, kinds = setOf(AircraftKind.GLIDER)))
        settle()
        answers.emit(answerWith(lastQuery(), mixedKinds()))
        settle()

        latest!!.filterPending shouldBe false
        latest!!.traffic.map { it.hex }.sorted() shouldBe listOf("3C65A3", "AE1234")
        latest!!.selected?.hex shouldBe "4B1805"
        latest!!.onScreen.map { it.hex }.sorted() shouldBe listOf("3C65A3", "4B1805", "AE1234")
    }

    @Test
    fun `isolation draws only the isolated aircraft, whatever their kind`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        settle()
        answers.emit(answerWith(lastQuery(), mixedKinds()))
        settle()

        provider.setFilter(MapAircraftProvider.Filter(kinds = setOf(AircraftKind.HELICOPTER), isolated = setOf("3C65A3")))
        settle()

        latest!!.traffic.map { it.hex } shouldBe listOf("3C65A3")
        latest!!.onScreen.map { it.hex } shouldBe listOf("3C65A3")
    }

    @Test
    fun `pinning and selecting redraw the current answer without waiting for a new one`() = runTest {
        val provider = provider()
        start(provider)
        // Far out the traffic is redrawn every 5 s at most, so only pins and the selection redraw it here
        provider.onViewport(view(zoom = 5.0))
        provider.setFilter(MapAircraftProvider.Filter(kinds = setOf(AircraftKind.HELICOPTER)))
        settle()
        answers.emit(answerWith(lastQuery(), mixedKinds()))
        settle()
        latest!!.traffic.map { it.hex } shouldBe listOf("3C0001")

        provider.pin(listOf("3C65A3"))
        settle()
        latest!!.traffic.map { it.hex }.sorted() shouldBe listOf("3C0001", "3C65A3")
        latest!!.onScreen.map { it.hex }.sorted() shouldBe listOf("3C0001", "3C65A3")

        provider.pin(emptyList())
        settle()
        latest!!.traffic.map { it.hex } shouldBe listOf("3C0001")
        latest!!.onScreen.map { it.hex } shouldBe listOf("3C0001")

        provider.select("3C65A3")
        settle()
        latest!!.selected?.hex shouldBe "3C65A3"
        latest!!.traffic.map { it.hex } shouldBe listOf("3C0001")
        latest!!.onScreen.map { it.hex }.sorted() shouldBe listOf("3C0001", "3C65A3")

        provider.select(null)
        settle()
        latest!!.onScreen.map { it.hex } shouldBe listOf("3C0001")
    }

    // Far out the traffic is redrawn every 5 s at most, so only the view decides within these tests
    @Test
    fun `a view change inside the drawn area keeps the traffic, leaving it rebuilds`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 5.0))
        settle()
        // The one at 16 east is beyond the drawn area until the view moves east
        answers.emit(answer(lastQuery(), farAway = true))
        settle()
        val drawn = latest!!.trafficVersion
        latest?.traffic?.map { it.hex } shouldBe listOf("3C65A3")
        latest?.onScreen?.map { it.hex } shouldBe listOf("3C65A3")

        // The aircraft at 10 east is now just out of sight, but still around the view
        provider.onViewport(MapViewport(south = 50.0, north = 52.0, west = 10.2, east = 12.9, zoom = 5.0))
        settle()
        latest?.trafficVersion shouldBe drawn
        latest?.traffic?.map { it.hex } shouldBe listOf("3C65A3")
        latest?.onScreen shouldBe emptyList()

        provider.onViewport(MapViewport(south = 50.0, north = 52.0, west = 12.0, east = 16.0, zoom = 5.0))
        settle()
        (latest!!.trafficVersion > drawn) shouldBe true
        latest?.traffic?.map { it.hex } shouldBe listOf("4B1805")
    }

    @Test
    fun `leaving the drawn area rebuilds nothing when nothing was left out`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 5.0))
        settle()
        answers.emit(answer(lastQuery()))
        settle()
        val drawn = latest!!.trafficVersion

        provider.onViewport(MapViewport(south = 50.0, north = 52.0, west = 12.0, east = 16.0, zoom = 5.0))
        settle()

        latest?.trafficVersion shouldBe drawn
        latest?.traffic?.map { it.hex } shouldBe listOf("3C65A3")
        latest?.onScreen shouldBe emptyList()
    }

    @Test
    fun `a newer answer to the same request waits until aircraft have visibly moved`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 5.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now(), track = 0.0, speed = 400.0).copy(callsign = "DLH453"))))
        settle()
        val drawn = latest!!.trafficVersion

        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now(), track = 0.0, speed = 400.0).copy(callsign = "DLH454"))))
        settle()
        latest?.trafficVersion shouldBe drawn
        latest!!.traffic.single().callsign shouldBe "DLH453"

        settle(5_000)
        (latest!!.trafficVersion > drawn) shouldBe true
        latest!!.traffic.single().callsign shouldBe "DLH454"
    }

    @Test
    fun `fading moves on between rebuilds without resending the traffic`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 5.0))
        settle()
        // 22 s old, drawn at 0.9, the next step to 0.85 comes just past 23 s
        answers.emit(answer(lastQuery(), age = 22_000))
        settle()
        val drawn = latest!!.trafficVersion
        latest?.fades shouldBe mapOf("3C65A3" to 0.9f)

        settle(2_100)

        latest?.trafficVersion shouldBe drawn
        latest?.fades shouldBe mapOf("3C65A3" to 0.85f)
    }

    // Close in the traffic is rebuilt on every tick, it is only redrawn when what it draws changed
    @Test
    fun `a parked aircraft is not redrawn, also not for a newer answer at the same spot`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()))))
        settle()
        val drawn = latest!!
        drawn.traffic.map { it.hex } shouldBe listOf("3C65A3")

        settle(3_000)
        latest!!.trafficVersion shouldBe drawn.trafficVersion
        latest!!.traffic shouldBeSameInstanceAs drawn.traffic

        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()))))
        settle(1_000)
        latest!!.trafficVersion shouldBe drawn.trafficVersion
        latest!!.traffic shouldBeSameInstanceAs drawn.traffic
    }

    @Test
    fun `a held aircraft is redrawn when it fades by a step`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        // 22 s old, drawn at 0.9, the next step to 0.85 comes just past 23 s
        answers.emit(answer(lastQuery(), age = 22_000))
        settle()
        val drawn = latest!!
        drawn.traffic.single().opacity shouldBe 0.9f

        settle(300)
        latest!!.trafficVersion shouldBe drawn.trafficVersion
        latest!!.traffic shouldBeSameInstanceAs drawn.traffic

        settle(1_000)
        (latest!!.trafficVersion > drawn.trafficVersion) shouldBe true
        latest!!.traffic.single().opacity shouldBe 0.85f
    }

    @Test
    fun `a moving aircraft is redrawn between rebuilds`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now(), track = 0.0, speed = 400.0))))
        settle()
        val drawn = latest!!

        settle(200)
        (latest!!.trafficVersion > drawn.trafficVersion) shouldBe true
        (latest!!.traffic.single().latitude > drawn.traffic.single().latitude) shouldBe true
    }

    /** One frame per tick, [count] ticks on. */
    private fun TestScope.ticks(count: Int): List<MapAircraftProvider.Frame> = (1..count).map {
        settle(100)
        latest!!
    }

    private fun predicted(ac: MapAircraft, frame: MapAircraftProvider.Frame) =
        MapTraffic.place("3C65A3", ac, frame.sampledServerTime!!)!!.latitude

    private fun glided(from: MapAircraft, to: MapAircraft, start: Long, frame: MapAircraftProvider.Frame): Double {
        val progress = (frame.sampledAt!! - start) / 1_000f
        if (progress >= 1f) return predicted(to, frame)
        val held = MapTraffic.place("3C65A3", from, frame.sampledServerTime!!)!!
        val target = MapTraffic.place("3C65A3", to, frame.sampledServerTime!!)!!
        return SelectedMotion.between(held, target, SelectedMotion.ease(progress)).latitude
    }

    private fun heldStill() = seen(51.0, now() - 20_000, track = 0.0, speed = 400.0)

    // 20 s on along its track, about 1 km beyond where it is held after 15 s
    private fun caughtUp20s() = seen(51.037, now(), track = 0.0, speed = 400.0)

    @Test
    fun `close in, an aircraft held still glides to its new position over a second`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        val held = heldStill()
        answers.emit(answerWith(lastQuery(), listOf(held)))
        settle()
        val start = serverClock.elapsed()
        val fresh = caughtUp20s()
        answers.emit(answerWith(lastQuery(), listOf(fresh)))

        val frames = ticks(12)

        val gliding = frames.filter { it.sampledAt!! - start in 1L until 1_000L }
        (gliding.size >= 8) shouldBe true
        gliding.forEach { frame ->
            val latitude = frame.traffic.single().latitude
            latitude shouldBe (glided(held, fresh, start, frame) plusOrMinus 1e-9)
            (latitude < predicted(fresh, frame)) shouldBe true
        }
        val done = frames.filter { it.sampledAt!! - start >= 1_000 }
        done.isEmpty() shouldBe false
        done.forEach { it.traffic.single().latitude shouldBe (predicted(fresh, it) plusOrMinus 1e-9) }
    }

    @Test
    fun `an aircraft deselected while its answer would glide is drawn at its prediction`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        provider.select("3c65a3")
        settle()
        lastQuery().selected shouldBe "3c65a3"
        val held = heldStill()
        answers.emit(answerWith(lastQuery(), listOf(held)))
        settle()
        val start = serverClock.elapsed()
        val fresh = caughtUp20s()
        answers.emit(answerWith(lastQuery(), listOf(fresh)))
        ticks(3).forEach { it.traffic shouldBe emptyList() }

        provider.select(null)
        val frames = ticks(5)

        frames.forEach { frame ->
            (frame.sampledAt!! - start < 1_000) shouldBe true
            val latitude = frame.traffic.single().latitude
            val heldAt = MapTraffic.place("3C65A3", held, frame.sampledServerTime!!)!!.latitude
            withClue("at ${frame.sampledAt!! - start} ms: lat $latitude, held lat $heldAt, prediction lat ${predicted(fresh, frame)}") {
                latitude shouldBe (predicted(fresh, frame) plusOrMinus 1e-9)
            }
        }
    }

    @Test
    fun `an aircraft deselected between rebuilds after its answer would glide is drawn at its prediction`() = runTest {
        val viewport = view(zoom = 11.0)
        val interval = MapAircraftProvider.moveInterval(viewport).inWholeMilliseconds
        withClue("moveInterval $interval ms") { (interval in 101L..250L) shouldBe true }
        val provider = provider()
        start(provider)
        provider.onViewport(viewport)
        settle()
        provider.select("3c65a3")
        settle()
        lastQuery().selected shouldBe "3c65a3"
        val held = heldStill()
        answers.emit(answerWith(lastQuery(), listOf(held)))
        settle()

        // A rebuild recomputes onScreen, between rebuilds the previous list is kept
        var before = latest!!
        var rebuilt = ticks(1).single()
        var guard = 0
        while (rebuilt.onScreen === before.onScreen) {
            before = rebuilt
            rebuilt = ticks(1).single()
            check(++guard < 10) { "no rebuild seen" }
        }
        val fresh = caughtUp20s()
        answers.emit(answerWith(lastQuery(), listOf(fresh)))

        val between = ticks(1).single()
        withClue("tick ${between.sampledAt!! - rebuilt.sampledAt!!} ms after the rebuild is not one") {
            (between.onScreen === rebuilt.onScreen) shouldBe true
        }
        between.selected!!.latitude shouldBe (predicted(fresh, between) plusOrMinus 1e-9)

        provider.select(null)
        val frame = ticks(1).single()

        val latitude = frame.traffic.single().latitude
        val heldAt = MapTraffic.place("3C65A3", held, frame.sampledServerTime!!)!!.latitude
        withClue("${frame.sampledAt!! - rebuilt.sampledAt!!} ms after the rebuild: lat $latitude, held lat $heldAt, prediction lat ${predicted(fresh, frame)}, selected lat before deselecting ${between.selected!!.latitude}") {
            latitude shouldBe (predicted(fresh, frame) plusOrMinus 1e-9)
        }
    }

    @Test
    fun `a glide ends on time when the server time is anchored anew during it`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        val held = heldStill()
        answers.emit(answerWith(lastQuery(), listOf(held)))
        settle()
        val start = serverClock.elapsed()
        val fresh = caughtUp20s()
        answers.emit(answerWith(lastQuery(), listOf(fresh)))
        ticks(3)

        serverClock.noteServerTime(now() + 5_000)
        val frames = ticks(9)

        val gliding = frames.filter { it.sampledAt!! - start < 1_000 }
        gliding.map { it.sampledAt!! - start }.max() shouldBe 900L
        gliding.forEach { frame ->
            val latitude = frame.traffic.single().latitude
            latitude shouldBe (glided(held, fresh, start, frame) plusOrMinus 1e-9)
            (latitude < predicted(fresh, frame)) shouldBe true
        }
        frames.last().traffic.single().latitude shouldBe (predicted(fresh, frames.last()) plusOrMinus 1e-9)
        frames.first { it.sampledAt!! - start >= 1_000 }.let {
            it.traffic.single().latitude shouldBe (predicted(fresh, it) plusOrMinus 1e-9)
        }
    }

    @Test
    fun `far out, an aircraft held still is drawn at its new position at the next rebuild`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 8.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(heldStill())))
        // Rebuilt for the answer, the next rebuild is due about 1.7 s later
        settle(1_500)
        val heldAt = latest!!.traffic.single().latitude
        val start = serverClock.elapsed()
        val fresh = caughtUp20s()
        answers.emit(answerWith(lastQuery(), listOf(fresh)))

        val rebuilt = ticks(12).first { it.traffic.single().latitude != heldAt }

        (rebuilt.sampledAt!! - start < 1_000) shouldBe true
        rebuilt.traffic.single().latitude shouldBe (predicted(fresh, rebuilt) plusOrMinus 1e-9)
    }

    @Test
    fun `a glide is timed from when its answer arrived, not from when it was taken up`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        val held = heldStill()
        answers.emit(answerWith(lastQuery(), listOf(held)))
        settle()
        val receipt = serverClock.elapsed()
        val fresh = caughtUp20s()
        val late = answerWith(lastQuery(), listOf(fresh))
        settle(400)
        val delivered = serverClock.elapsed()
        answers.emit(late)

        val frames = ticks(12)

        val first = frames.first { it.sampledAt!! > delivered }
        first.traffic.single().latitude shouldBe (glided(held, fresh, receipt, first) plusOrMinus 1e-9)
        (first.traffic.single().latitude < predicted(fresh, first)) shouldBe true
        val done = frames.filter { it.sampledAt!! - receipt >= 1_000 }
        done.any { it.sampledAt!! - delivered < 1_000 } shouldBe true
        done.forEach { it.traffic.single().latitude shouldBe (predicted(fresh, it) plusOrMinus 1e-9) }
    }

    @Test
    fun `zooming in right after a direct draw does not glide the aircraft back`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 8.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(heldStill())))
        // Rebuilt for the answer, the next rebuild is due about 1.7 s later
        settle(1_500)
        val heldAt = latest!!.traffic.single().latitude
        val start = serverClock.elapsed()
        val fresh = caughtUp20s()
        answers.emit(answerWith(lastQuery(), listOf(fresh)))
        val rebuilt = generateSequence { ticks(1).single() }.take(12).first { it.traffic.single().latitude != heldAt }
        rebuilt.traffic.single().latitude shouldBe (predicted(fresh, rebuilt) plusOrMinus 1e-9)

        provider.onViewport(view(zoom = 13.0))
        val frames = ticks(8)

        (frames.first().sampledAt!! - start < 1_000) shouldBe true
        (frames.first().trafficVersion > rebuilt.trafficVersion) shouldBe true
        frames.forEach { it.traffic.single().latitude shouldBe (predicted(fresh, it) plusOrMinus 1e-9) }
    }

    @Test
    fun `zooming out during a glide draws the aircraft at its new position on the next frame`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(heldStill())))
        settle()
        val start = serverClock.elapsed()
        val fresh = caughtUp20s()
        answers.emit(answerWith(lastQuery(), listOf(fresh)))
        val gliding = ticks(3).last()

        // Same area further out: no new request, and far out the traffic is rebuilt about every 1.7 s
        provider.onViewport(view(zoom = 8.0))
        val next = ticks(1).single()

        (next.sampledAt!! - start < 1_000) shouldBe true
        (next.trafficVersion > gliding.trafficVersion) shouldBe true
        next.traffic.single().latitude shouldBe (predicted(fresh, next) plusOrMinus 1e-9)
    }

    @Test
    fun `a gliding aircraft's track ends at its icon, without the position it glides to until it arrives`() = runTest {
        val provider = provider()
        provider.setTracksEnabled(true)
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(heldStill())))
        settle()
        val start = serverClock.elapsed()
        answers.emit(answerWith(lastQuery(), listOf(caughtUp20s())))

        val frames = ticks(12)

        val gliding = frames.filter { it.sampledAt!! - start in 1L until 1_000L }
        gliding.isEmpty() shouldBe false
        gliding.forEach { frame ->
            frame.tracks!!.single().latitudes shouldBe listOf(51.0, frame.traffic.single().latitude)
        }
        val arrived = frames.last()
        arrived.tracks!!.single().latitudes shouldBe listOf(51.0, 51.037, arrived.traffic.single().latitude)
    }

    @Test
    fun `an answer adding an aircraft redraws the traffic`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()))))
        settle()
        val drawn = latest!!.trafficVersion

        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()), ofKind("4b1805", "plane", lat = 51.2))))
        settle()

        (latest!!.trafficVersion > drawn) shouldBe true
        latest!!.trafficHexes() shouldBe listOf("3C65A3", "4B1805")
    }

    @Test
    fun `a filter hiding an aircraft redraws the traffic`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()), seen(51.5, now(), military = true))))
        settle()
        val drawn = latest!!.trafficVersion
        latest!!.trafficHexes() shouldBe listOf("3C65A3", "AE1234")

        provider.setFilter(MapAircraftProvider.Filter(militaryOnly = true))
        settle()

        (latest!!.trafficVersion > drawn) shouldBe true
        latest!!.trafficHexes() shouldBe listOf("AE1234")
    }

    @Test
    fun `pinning an aircraft the filter hides redraws the traffic`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        provider.setFilter(MapAircraftProvider.Filter(militaryOnly = true))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()), seen(51.5, now(), military = true))))
        settle()
        val drawn = latest!!.trafficVersion
        latest!!.trafficHexes() shouldBe listOf("AE1234")

        provider.pin(listOf("3C65A3"))
        settle()

        (latest!!.trafficVersion > drawn) shouldBe true
        latest!!.trafficHexes() shouldBe listOf("3C65A3", "AE1234")
    }

    @Test
    fun `a newer position at the same spot extends the track without redrawing the aircraft`() = runTest {
        val provider = provider()
        provider.setTracksEnabled(true)
        start(provider)
        provider.onViewport(view(zoom = 13.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()))))
        settle()
        val drawn = latest!!
        drawn.tracks!!.single().latitudes shouldBe listOf(51.0, 51.0)

        settle(1_000)
        latest!!.tracks shouldBeSameInstanceAs drawn.tracks
        latest!!.trafficVersion shouldBe drawn.trafficVersion

        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()))))
        settle()
        latest!!.traffic shouldBeSameInstanceAs drawn.traffic
        latest!!.trafficVersion shouldBe drawn.trafficVersion
        latest!!.tracks!!.single().latitudes shouldBe listOf(51.0, 51.0, 51.0)
    }

    @Test
    fun `zooming back out after a smaller request asks for and draws the wider area`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 5.0))
        settle()
        answers.emit(answer(lastQuery(), farAway = true))
        settle()

        // Far enough in that only the smaller area is asked for
        provider.onViewport(MapViewport(south = 50.9, north = 51.1, west = 9.8, east = 10.2, zoom = 11.0))
        settle()
        val zoomedIn = lastQuery()
        answers.emit(answer(zoomedIn))
        settle()
        latest?.traffic?.map { it.hex } shouldBe listOf("3C65A3")

        provider.onViewport(MapViewport(south = 50.0, north = 52.0, west = 8.0, east = 17.0, zoom = 5.0))
        settle()
        val zoomedOut = lastQuery()
        (zoomedOut != zoomedIn) shouldBe true
        answers.emit(answer(zoomedOut, farAway = true))
        settle()
        latest?.traffic?.map { it.hex }?.sorted() shouldBe listOf("3C65A3", "4B1805")
    }

    @Test
    fun `an uncapped answer is not asked again when zooming in`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 8.0))
        settle()

        answers.emit(answer(lastQuery(), capped = false))
        settle()
        val before = queryCount()
        provider.onViewport(zoomedIn())
        settle()

        queryCount() shouldBe before
    }

    @Test
    fun `a late answer for an earlier selection of the same aircraft is ignored`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        val first = lastQuery()

        provider.select("3C65A3")
        settle()
        val second = lastQuery()
        (second.selectionGeneration > first.selectionGeneration) shouldBe true
        val base = now()

        answers.emit(answer(first, trail = listOf(TrailPoint(50.0, 9.0, null, base - 60_000))))
        settle()
        latest?.selectedDetails shouldBe null
        latest?.selectedTrail shouldBe emptyList()

        answers.emit(answer(second, trail = listOf(TrailPoint(50.0, 9.0, null, base - 60_000), TrailPoint(50.1, 9.1, null, base - 55_000))))
        settle()
        latest?.selectedDetails?.callsign shouldBe "gen${second.selectionGeneration}"
        latest?.selectedTrail?.single()?.size shouldBe 2
    }

    @Test
    fun `an earlier selection's answer arriving after the current one changes nothing`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        val first = lastQuery()
        provider.select("3C65A3")
        settle()
        val second = lastQuery()
        val base = now()

        answers.emit(answer(second, trail = listOf(TrailPoint(50.0, 9.0, null, base - 60_000), TrailPoint(50.1, 9.1, null, base - 55_000))))
        settle()
        answers.emit(answer(first, trail = listOf(TrailPoint(40.0, 5.0, null, base - 80_000), TrailPoint(40.1, 5.1, null, base - 70_000))))
        settle()

        latest?.selectedDetails?.callsign shouldBe "gen${second.selectionGeneration}"
        latest?.selectedTrail?.single()?.map { it.observedAt } shouldBe listOf(base - 60_000, base - 55_000)
    }

    @Test
    fun `a selection counts as answered only once an answer for it arrived, a new selection starts over`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        settle()
        answers.emit(answer(lastQuery()))
        settle()

        val first = provider.select("3C65A3")
        settle()
        // The earlier answer's traffic still draws the aircraft
        latest?.selectionGeneration shouldBe first
        latest?.selected?.hex shouldBe "3C65A3"
        latest?.selectionAnswered shouldBe false

        answers.emit(answer(lastQuery()))
        settle()
        latest?.selectionAnswered shouldBe true

        val second = provider.select("3C65A3")
        settle()
        latest?.selectionGeneration shouldBe second
        latest?.selected?.hex shouldBe "3C65A3"
        latest?.selectionAnswered shouldBe false

        answers.emit(answer(lastQuery()))
        settle()
        latest?.selectionAnswered shouldBe true
    }

    private fun now() = serverClock.now().toEpochMilli()

    private fun seen(lat: Double, observedAt: Long, track: Double? = null, speed: Double? = null, military: Boolean = false) =
        MapAircraft(
            id = if (military) "ae1234" else "3c65a3",
            position = AircraftPosition(lat, 10.0, observedAt),
            trackDegrees = track,
            groundSpeedKnots = speed,
            military = military,
        )

    @Test
    fun `a track ends where its aircraft is drawn, ahead of the newest position`() = runTest {
        val provider = provider()
        provider.setTracksEnabled(true)
        start(provider)
        provider.onViewport(view(zoom = 5.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()))))
        settle()

        // Heading north at speed, the drawn position runs ahead of the observed one until the next answer
        answers.emit(answerWith(lastQuery(), listOf(seen(51.1, now(), track = 0.0, speed = 400.0))))
        settle(5_000)

        val plane = latest!!.traffic.single()
        val track = latest!!.tracks!!.single()
        (plane.latitude > 51.1) shouldBe true
        track.latitudes shouldBe listOf(51.0, 51.1, plane.latitude)
        track.longitudes.last() shouldBe plane.longitude
    }

    @Test
    fun `a track leaves out positions newer than the one its aircraft is drawn from`() = runTest {
        val provider = provider()
        provider.setTracksEnabled(true)
        start(provider)
        provider.onViewport(view(zoom = 5.0))
        settle()
        val base = now()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, base - 10_000))))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.2, base - 5_000))))
        settle()

        // An older position than the last one, the aircraft is drawn back there
        answers.emit(answerWith(lastQuery(), listOf(seen(51.1, base - 8_000))))
        settle(5_000)

        latest!!.tracks!!.single().latitudes shouldBe listOf(51.0, 51.1)
    }

    @Test
    fun `filtered out and selected aircraft get no track`() = runTest {
        val provider = provider()
        provider.setTracksEnabled(true)
        start(provider)
        provider.onViewport(view(zoom = 5.0))
        settle()
        val aircraft = listOf(seen(51.0, now()), seen(51.5, now(), military = true))
        answers.emit(answerWith(lastQuery(), aircraft))
        settle()
        latest!!.tracks!!.map { it.plane.hex }.sorted() shouldBe listOf("3C65A3", "AE1234")

        provider.setFilter(MapAircraftProvider.Filter(militaryOnly = true))
        settle()
        latest!!.tracks!!.map { it.plane.hex } shouldBe listOf("AE1234")

        provider.select("AE1234")
        settle()
        answers.emit(answerWith(lastQuery(), aircraft))
        settle()
        latest!!.tracks shouldBe emptyList()
    }

    @Test
    fun `tracks are only built while they are on`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view(zoom = 5.0))
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()))))
        settle()

        latest!!.tracks shouldBe null
    }

    @Test
    fun `the trail is joined to the aircraft only from a recent point that is not ahead of it`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        val seenAt = now()
        fun trailTo(observedAt: Long) = listOf(TrailPoint(50.0, 9.0, null, observedAt - 60_000), TrailPoint(50.1, 9.1, null, observedAt))

        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, seenAt)), trail = trailTo(seenAt - 100_000)))
        settle()
        latest!!.selectedTrailHead?.observedAt shouldBe seenAt - 100_000

        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, seenAt)), trail = trailTo(seenAt - 200_000)))
        settle()
        latest!!.selectedTrailHead shouldBe null

        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, seenAt)), trail = trailTo(seenAt + 1_000)))
        settle()
        latest!!.selectedTrailHead shouldBe null
    }

    @Test
    fun `the newest trail point is kept, also one too far from the others to be drawn`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        val seenAt = now()
        // Ten minutes apart, too far to be joined, so the drawn trail has no segment at all
        val trail = listOf(TrailPoint(50.0, 9.0, null, seenAt - 700_000), TrailPoint(50.1, 9.1, null, seenAt - 100_000))

        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, seenAt)), trail = trail))
        settle()
        latest!!.selectedTrail shouldBe emptyList()
        latest!!.selectedTrailNewest shouldBe trail.last()

        provider.select(null)
        settle()
        latest!!.selectedTrailNewest shouldBe null
    }

    @Test
    fun `a selection the answer leaves out is missing until an answer brings it back`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()

        answers.emit(answerWith(lastQuery(), emptyList(), withSelected = false))
        settle()
        latest!!.selectedMissing shouldBe "3C65A3"
        latest!!.selectedDetails shouldBe null

        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()))))
        settle()
        latest!!.selectedMissing shouldBe null
        latest!!.selectedDetails?.hex shouldBe "3C65A3"

        // A new selection starts out waiting, not missing
        answers.emit(answerWith(lastQuery(), emptyList(), withSelected = false))
        settle()
        provider.select("4B1805")
        settle()
        latest!!.selectedMissing shouldBe null
    }

    private fun missingWith(query: AircraftRepo.ViewingQuery.Map, lastSeen: SelectedLastSeen?) =
        answerWith(query, emptyList(), withSelected = false, lastSeen = lastSeen)

    @Test
    fun `an answer without the selection hands on where the server last saw it`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        val at = now() - 600_000

        answers.emit(missingWith(lastQuery(), SelectedLastSeen(52.5, 13.4, at, trackDegrees = 95.0)))
        settle()

        latest!!.selectedLastSeen shouldBe Sighting(52.5, 13.4, at, 95f)
        latest!!.selected shouldBe null
        latest!!.selectedMissing shouldBe "3C65A3"
    }

    @Test
    fun `a last seen position answered for an earlier selection is ignored`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        val first = lastQuery()
        provider.select("3C65A3")
        settle()
        val second = lastQuery()
        val at = now() - 600_000

        answers.emit(missingWith(first, SelectedLastSeen(52.5, 13.4, at)))
        settle()
        latest!!.selectedLastSeen shouldBe null

        answers.emit(missingWith(second, SelectedLastSeen(48.1, 11.6, at)))
        settle()
        latest!!.selectedLastSeen shouldBe Sighting(48.1, 11.6, at)
    }

    @Test
    fun `an answer with the selection ignores a last seen position and drops the held one`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        val at = now() - 600_000

        answers.emit(answerWith(lastQuery(), emptyList(), lastSeen = SelectedLastSeen(52.5, 13.4, at)))
        settle()
        latest!!.selectedLastSeen shouldBe null

        answers.emit(missingWith(lastQuery(), SelectedLastSeen(52.5, 13.4, at)))
        settle()
        latest!!.selectedLastSeen shouldBe Sighting(52.5, 13.4, at)

        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()))))
        settle()
        latest!!.selectedLastSeen shouldBe null
        latest!!.selectedDetails?.hex shouldBe "3C65A3"
    }

    @Test
    fun `a held last seen position gives way only to a newer one`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        val base = now()

        answers.emit(missingWith(lastQuery(), SelectedLastSeen(52.5, 13.4, base - 60_000)))
        settle()
        latest!!.selectedLastSeen?.observedAt shouldBe base - 60_000

        // Older than the one held
        answers.emit(missingWith(lastQuery(), SelectedLastSeen(48.1, 11.6, base - 600_000)))
        settle()
        latest!!.selectedLastSeen shouldBe Sighting(52.5, 13.4, base - 60_000)

        answers.emit(missingWith(lastQuery(), null))
        settle()
        latest!!.selectedLastSeen shouldBe Sighting(52.5, 13.4, base - 60_000)

        answers.emit(missingWith(lastQuery(), SelectedLastSeen(52.6, 13.5, base - 30_000, trackDegrees = 10.0)))
        settle()
        latest!!.selectedLastSeen shouldBe Sighting(52.6, 13.5, base - 30_000, 10f)
    }

    @Test
    fun `a new selection drops the held last seen position`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()

        answers.emit(missingWith(lastQuery(), SelectedLastSeen(52.5, 13.4, now() - 600_000)))
        settle()
        latest!!.selectedLastSeen?.latitude shouldBe 52.5

        provider.select("4B1805")
        settle()
        latest!!.selectedLastSeen shouldBe null

        answers.emit(missingWith(lastQuery(), SelectedLastSeen(48.1, 11.6, now() - 600_000)))
        settle()
        latest!!.selectedLastSeen?.latitude shouldBe 48.1

        provider.select(null)
        settle()
        latest!!.selectedLastSeen shouldBe null
    }

    private fun listed(): List<MapAircraft> {
        fun at(id: String, callsign: String, lat: Double) =
            MapAircraft(id = id, position = AircraftPosition(lat, 10.0, now()), callsign = callsign)
        return listOf(
            at("3c65a3", "DLH453", 51.0),
            at("4ca123", "RYR1AB", 51.1),
            at("4ca456", "EIN22", 51.2),
            at("4ca789", "RYR2CD", 51.3),
        )
    }

    private fun MapAircraftProvider.Frame.trafficHexes() = traffic.map { it.hex }.sorted()

    private fun MapAircraftProvider.Frame.onScreenHexes() = onScreen.map { it.hex }.sorted()

    @Test
    fun `the list's search and watched filter narrow the drawn aircraft, not those in view`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        settle()
        answers.emit(answerWith(lastQuery(), listed()))
        settle()

        provider.setFilter(MapAircraftProvider.Filter(query = "ryr"))
        settle()
        latest!!.trafficHexes() shouldBe listOf("4CA123", "4CA789")
        latest!!.onScreenHexes() shouldBe listOf("3C65A3", "4CA123", "4CA456", "4CA789")

        provider.setFilter(MapAircraftProvider.Filter(watches = MapWatches(hexes = setOf("3C65A3"))))
        settle()
        latest!!.trafficHexes() shouldBe listOf("3C65A3")
        latest!!.onScreenHexes() shouldBe listOf("3C65A3", "4CA123", "4CA456", "4CA789")

        // Moved within the drawn area, only what is in view is worked out again
        provider.onViewport(MapViewport(south = 50.0, north = 52.0, west = 8.1, east = 12.1, zoom = 8.0))
        settle()
        latest!!.trafficHexes() shouldBe listOf("3C65A3")
        latest!!.onScreenHexes() shouldBe listOf("3C65A3", "4CA123", "4CA456", "4CA789")
    }

    @Test
    fun `the list's filters and isolation all have to match`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        settle()
        answers.emit(answerWith(lastQuery(), listed()))
        settle()

        provider.setFilter(
            MapAircraftProvider.Filter(
                isolated = setOf("3C65A3", "4CA123", "4CA789"),
                query = "4ca",
                watches = MapWatches(hexes = setOf("3C65A3", "4CA123", "4CA456")),
            )
        )
        settle()

        latest!!.trafficHexes() shouldBe listOf("4CA123")
        latest!!.onScreenHexes() shouldBe listOf("3C65A3", "4CA123", "4CA789")
    }

    @Test
    fun `the selected aircraft stays drawn when the list's filters leave it out`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        answers.emit(answerWith(lastQuery(), listed()))
        settle()

        provider.setFilter(MapAircraftProvider.Filter(query = "ryr", watches = MapWatches(hexes = setOf("4CA123"))))
        settle()

        latest!!.selected?.hex shouldBe "3C65A3"
        latest!!.trafficHexes() shouldBe listOf("4CA123")
    }

    private fun history(points: List<TrailPoint>) = HistoryAircraftResponse(
        serverTime = SERVER_TIME,
        aircraftId = "3c65a3",
        from = 0,
        until = SERVER_TIME,
        maxGapMs = 300_000,
        points = points,
        runs = listOf(HistoryRunSpan("callsign", "DLH453", 0, SERVER_TIME)),
        registration = "D-AIZZ",
        usage = UsageUpdate("principal", "VIEWING", 0, Allowance(1, 0, 0, 1)),
    )

    @Test
    fun `a loaded history carries the answer's range and names, a failed one throws`() = runTest {
        val provider = provider()
        val at = SERVER_TIME - 600_000
        coEvery { aircraftRepo.historyAircraft("3C65A3", any(), any()) } returns
                history(listOf(TrailPoint(50.0, 9.0, null, at), TrailPoint(50.1, 9.1, null, at + 60_000)))
        // Off the hour, so the request's start differs from exactly 7 days back
        advanceTimeBy(37 * 60_000L + 12_345)
        val now = serverClock.now()

        val track = provider.loadHistory("3c65a3")!!
        coVerify(exactly = 1) {
            aircraftRepo.historyAircraft(
                "3C65A3",
                Instant.ofEpochMilli(MapAircraftProvider.historyRetentionStart(now.toEpochMilli())),
                now,
            )
        }
        track.until shouldBe SERVER_TIME
        track.points.size shouldBe 2
        track.registration shouldBe "D-AIZZ"
        track.runs.single().value shouldBe "DLH453"

        coEvery { aircraftRepo.historyAircraft(any(), any(), any()) } throws IOException("offline")
        shouldThrow<IOException> { provider.loadHistory("3C65A3") }
        // A failed load is no longer out, the next one goes ahead
        coEvery { aircraftRepo.historyAircraft(any(), any(), any()) } returns history(emptyList())
        provider.loadHistory("3C65A3")!!.points shouldBe emptyList()
    }

    @Test
    fun `back from the history, nothing of before is drawn until the first new answer`() = runTest {
        val provider = provider()
        provider.setTracksEnabled(true)
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now())), trail = listOf(TrailPoint(50.0, 9.0, null, now() - 120_000), TrailPoint(50.1, 9.1, null, now() - 60_000))))
        settle()
        latest!!.selectedTrail.isEmpty() shouldBe false

        provider.prepareResume()
        settle()

        latest!!.traffic shouldBe emptyList()
        latest!!.selected shouldBe null
        latest!!.selectedTrail shouldBe emptyList()
        provider.state.value shouldBe null
        // The selection stays, the trail is asked for in full again
        latest!!.selectedHex shouldBe "3C65A3"
        latest!!.selectedDetails?.hex shouldBe "3C65A3"
        trailCursor!!(lastQuery()) shouldBe AircraftRepo.TrailCursor(0L)
    }

    @Test
    fun `back from the history, aircraft keep the direction they were drawn by`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now(), track = 90.0))))
        settle()

        provider.prepareResume()
        settle()
        answers.emit(answerWith(lastQuery(), listOf(seen(51.0, now()))))
        settle()

        latest!!.selected?.bearingDegrees shouldBe 90f
        latest!!.selectedRememberedBearing shouldBe 90f
    }

    private fun east(west: Double) = MapViewport(south = 50.0, north = 52.0, west = west, east = west + 4.0, zoom = 8.0)

    // The ticker notices a change on its next tick, so 500 ms after it the note is due within one more
    private fun TestScope.untilJustBeforeDue() = settle(400)

    private fun TestScope.untilDue() = settle(200)

    private suspend fun TestScope.answered(provider: MapAircraftProvider, capped: Boolean = false): MapAircraftProvider {
        start(provider)
        provider.onViewport(view())
        settle()
        answers.emit(answer(lastQuery(), capped = capped))
        settle()
        latest!!.viewPending shouldBe false
        return provider
    }

    @Test
    fun `a view that left the answered area is pending after a while, until its answer arrives`() = runTest {
        val provider = answered(provider())

        provider.onViewport(east(14.0))
        settle(100)
        latest!!.viewPending shouldBe false
        untilJustBeforeDue()
        latest!!.viewPending shouldBe false
        untilDue()
        latest!!.viewPending shouldBe true

        answers.emit(answer(lastQuery()))
        settle(100)
        latest!!.viewPending shouldBe false
    }

    @Test
    fun `an answer for a view already left behind keeps the view pending, only the current one's clears it`() = runTest {
        val provider = answered(provider())

        provider.onViewport(east(14.0))
        settle(100)
        val passed = lastQuery()
        // Beyond what was asked for the view before
        provider.onViewport(east(22.0))
        settle(100)
        val current = lastQuery()
        (current != passed) shouldBe true

        answers.emit(answer(passed))
        settle(600)
        latest!!.viewPending shouldBe true

        answers.emit(answer(current))
        settle(100)
        latest!!.viewPending shouldBe false
    }

    @Test
    fun `a view that keeps moving is pending after a while from its first move`() = runTest {
        val provider = answered(provider())

        provider.onViewport(east(14.0))
        settle(200)
        provider.onViewport(east(20.0))
        settle(200)
        latest!!.viewPending shouldBe false
        provider.onViewport(east(26.0))
        settle(200)
        latest!!.viewPending shouldBe true
    }

    @Test
    fun `a view back in the answered area before the delay is never pending, leaving again waits anew`() = runTest {
        val provider = answered(provider())

        anyViewPending {
            provider.onViewport(east(14.0))
            settle(300)
            provider.onViewport(view())
            settle()
        } shouldBe false

        provider.onViewport(east(14.0))
        untilJustBeforeDue()
        latest!!.viewPending shouldBe false
        untilDue()
        latest!!.viewPending shouldBe true
    }

    @Test
    fun `a view whose answer arrives within the delay is never pending`() = runTest {
        val provider = answered(provider())

        anyViewPending {
            provider.onViewport(east(14.0))
            settle(200)
            answers.emit(answer(lastQuery()))
            settle(1_000)
        } shouldBe false
    }

    @Test
    fun `newer answers to the same request never make the view pending`() = runTest {
        answered(provider())

        anyViewPending {
            repeat(3) {
                answers.emit(answer(lastQuery()))
                settle(1_000)
            }
        } shouldBe false
    }

    @Test
    fun `a pan inside the answered area, a selection and a pin never make the view pending`() = runTest {
        val provider = answered(provider())

        anyViewPending {
            val before = queryCount()
            // Inside what was fetched, nothing is asked
            provider.onViewport(MapViewport(south = 50.1, north = 52.1, west = 8.2, east = 12.2, zoom = 8.0))
            settle(1_000)
            queryCount() shouldBe before

            provider.select("3C65A3")
            settle(1_000)
            queryCount() shouldBe before + 1

            provider.pin(listOf("4B1805"))
            settle(1_000)
            queryCount() shouldBe before + 2
        } shouldBe false
    }

    @Test
    fun `zooming in on a capped answer asks again without the view being pending`() = runTest {
        val provider = answered(provider(), capped = true)

        anyViewPending {
            val before = queryCount()
            provider.onViewport(zoomedIn())
            settle(1_000)
            (queryCount() > before) shouldBe true
        } shouldBe false
    }

    @Test
    fun `without a viewport nothing is pending`() = runTest {
        val provider = provider()

        anyViewPending {
            start(provider)
            settle(2_000)
        } shouldBe false
    }

    @Test
    fun `a view is pending after a while until the first answer, also after the history and a return`() = runTest {
        val provider = provider()
        val collecting = start(provider)
        provider.onViewport(view())
        untilJustBeforeDue()
        latest!!.viewPending shouldBe false
        untilDue()
        latest!!.viewPending shouldBe true
        answers.emit(answer(lastQuery()))
        settle(100)
        latest!!.viewPending shouldBe false

        // Back from the history
        provider.prepareResume()
        untilJustBeforeDue()
        latest!!.viewPending shouldBe false
        untilDue()
        latest!!.viewPending shouldBe true
        answers.emit(answer(lastQuery()))
        settle(100)
        latest!!.viewPending shouldBe false

        // Back on the map tab, the answer from before is kept and covers the view
        collecting.cancel()
        runCurrent()
        start(provider)
        untilJustBeforeDue()
        latest!!.viewPending shouldBe false
        untilDue()
        latest!!.viewPending shouldBe true
        answers.emit(answer(lastQuery()))
        settle(100)
        latest!!.viewPending shouldBe false
    }

    private fun at(id: String, lat: Double, lon: Double, observedAt: Long = now()) =
        MapAircraft(id = id, position = AircraftPosition(lat, lon, observedAt))

    // The answered area of view() is 49.5..52.5 north, 7..13 east
    private fun selectedAnd(lat: Double, lon: Double) = listOf(
        at("3c65a3", lat, lon),
        at("4ca123", 51.1, 10.0),
        at("4ca456", 51.2, 10.5),
    )

    @Test
    fun `a selected aircraft answered from outside the answered area is drawn live but not counted`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        answers.emit(answerWith(lastQuery(), selectedAnd(51.0, 14.0)))
        settle()

        val frame = latest!!
        frame.shownCount shouldBe 2
        frame.selected?.hex shouldBe "3C65A3"
        (frame.selectedAircraft != null) shouldBe true
        frame.selectedDetails?.hex shouldBe "3C65A3"
        frame.selectedMissing shouldBe null
        frame.selectedLastSeen shouldBe null
        frame.onScreenHexes() shouldBe listOf("4CA123", "4CA456")
        frame.selectedInDrawnArea shouldBe false
    }

    @Test
    fun `a selected aircraft inside the answered area is counted and lies in the drawn area`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        answers.emit(answerWith(lastQuery(), selectedAnd(51.0, 10.0)))
        settle()

        latest!!.shownCount shouldBe 3
        latest!!.selectedInDrawnArea shouldBe true
    }

    @Test
    fun `a capped answer keeps its cutoff and total while the selected aircraft outside is not counted`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        answers.emit(
            answerWith(lastQuery(), selectedAnd(51.0, 14.0), capped = true, totalMatching = 500, cutoffAltitudeFeet = 24_125.0)
        )
        settle()

        latest!!.capped shouldBe true
        latest!!.cutoffAltitudeFeet shouldBe 24_125.0
        latest!!.shownCount shouldBe 2
        latest!!.totalMatching shouldBe 500
    }

    @Test
    fun `zoomed in on an answered area, the selected aircraft outside the drawn area is still counted`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        // 12.5 east is answered but beyond the drawn area once zoomed in, 52 north too
        answers.emit(
            answerWith(lastQuery(), listOf(at("3c65a3", 51.0, 12.5), at("4ca123", 51.0, 10.0), at("4ca456", 52.0, 10.0)))
        )
        settle()
        latest!!.trafficHexes() shouldBe listOf("4CA123", "4CA456")
        latest!!.selectedInDrawnArea shouldBe true

        val before = queryCount()
        provider.onViewport(zoomedIn())
        settle(MapAircraftProvider.moveInterval(zoomedIn()).inWholeMilliseconds + 200)

        queryCount() shouldBe before
        // Rebuilt for the smaller drawn area
        latest!!.trafficHexes() shouldBe listOf("4CA123")
        latest!!.shownCount shouldBe 3
        latest!!.selectedInDrawnArea shouldBe false
    }

    @Test
    fun `whether the selected aircraft lies in the drawn area follows every answer, also between rebuilds`() = runTest {
        val provider = provider()
        start(provider)
        // Far out the traffic is rebuilt every 5 s at most
        provider.onViewport(view(zoom = 5.0))
        provider.select("3C65A3")
        settle()
        answers.emit(answerWith(lastQuery(), listOf(at("3c65a3", 51.0, 10.0), at("4ca123", 51.1, 10.0))))
        settle()
        val drawn = latest!!.trafficVersion
        latest!!.selectedInDrawnArea shouldBe true

        answers.emit(answerWith(lastQuery(), listOf(at("3c65a3", 51.0, 14.0), at("4ca123", 51.1, 10.0))))
        settle()
        latest!!.trafficVersion shouldBe drawn
        latest!!.selected?.hex shouldBe "3C65A3"
        latest!!.selectedInDrawnArea shouldBe false

        answers.emit(answerWith(lastQuery(), listOf(at("4ca123", 51.1, 10.0)), withSelected = false))
        settle()
        latest!!.trafficVersion shouldBe drawn
        latest!!.selected shouldBe null
        latest!!.selectedInDrawnArea shouldBe false
    }

    @Test
    fun `a pan keeps the selection's trail, a delta answered from outside the new area extends it`() = runTest {
        val provider = provider()
        start(provider)
        provider.onViewport(view())
        provider.select("3C65A3")
        settle()
        val base = now()
        val first = TrailPoint(50.9, 9.9, null, base - 60_000)
        val second = TrailPoint(50.95, 9.95, null, base - 30_000)
        answers.emit(answerWith(lastQuery(), listOf(at("3c65a3", 51.0, 10.0, base)), trail = listOf(first, second)))
        settle()
        latest!!.selectedTrailHead shouldBe second
        val generation = lastQuery().selectionGeneration

        provider.onViewport(east(14.0))
        settle()
        val panned = lastQuery()
        panned.selectionGeneration shouldBe generation
        trailCursor!!(panned) shouldBe AircraftRepo.TrailCursor(second.observedAt)

        val freshAt = now()
        val newest = TrailPoint(51.0, 10.3, null, freshAt)
        answers.emit(
            answerWith(
                panned,
                listOf(at("3c65a3", 51.0, 10.3, freshAt), at("4ca123", 51.0, 15.0)),
                trail = listOf(newest),
                trailSince = second.observedAt,
            )
        )
        settle()

        latest!!.selectedTrail shouldBe listOf(listOf(first, second, newest))
        latest!!.selectedTrailNewest shouldBe newest
        latest!!.selectedTrailHead shouldBe newest
        latest!!.selected?.latitude shouldBe 51.0
        latest!!.selected?.longitude shouldBe 10.3
        latest!!.shownCount shouldBe 1
        latest!!.selectedInDrawnArea shouldBe false
    }

    companion object {
        private const val SERVER_TIME = 1_710_000_000_000L
    }
}
