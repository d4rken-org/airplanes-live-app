package eu.darken.apl.legs.ui

import android.content.Context
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.LegAirport
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.map.core.MapOptions
import io.kotest.matchers.shouldBe
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.robolectric.annotation.Config
import testhelper.BaseComposeTest
import java.time.LocalDate
import java.time.ZoneId

// Tall, so every row of the lazy list is composed
@Config(qualifiers = "en-rUS-w411dp-h1600dp")
class AircraftFlightsScreenTest : BaseComposeTest() {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.of("Europe/Berlin")
    private val today = LocalDate.of(2026, 12, 16)

    private var state by mutableStateOf(AircraftFlightsViewModel.State(RecentFlightsUiState.Loading, canUpgrade = false))
    private var label by mutableStateOf<String?>("D-AIUA")
    private var backs = 0
    private var retries = 0
    private var upgrades = 0
    private val opened = mutableListOf<MapOptions.ReplayLeg>()

    private fun at(date: LocalDate, hour: Int, minute: Int): Long =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun airport(code: String, name: String = code, country: String? = null) = LegAirport(
        id = "oa:$code",
        name = name,
        iata = code,
        icao = null,
        ident = code,
        municipality = null,
        country = country,
        isHeliport = false,
    )

    private fun flown(date: LocalDate, callsign: String, from: Pair<Int, Int>, to: Pair<Int, Int>, toDate: LocalDate = date) =
        FlightLeg(
            firstAt = at(date, from.first, from.second) - 5 * 60_000,
            lastAt = at(toDate, to.first, to.second) + 5 * 60_000,
            pointCount = 80,
            ongoing = false,
            departure = LegEnd(LegEvidence.OBSERVED, at(date, from.first, from.second), airport("LHR")),
            arrival = LegEnd(LegEvidence.OBSERVED, at(toDate, to.first, to.second), airport("FRA")),
            censoredStart = false,
            provisional = false,
            callsign = callsign,
        )

    private val ongoing = FlightLeg(
        firstAt = at(today, 16, 30),
        lastAt = at(today, 17, 30),
        pointCount = 50,
        ongoing = true,
        departure = LegEnd(LegEvidence.OBSERVED, at(today, 16, 40), airport("FRA")),
        arrival = null,
        censoredStart = false,
        provisional = true,
        callsign = "DLH4AC",
    )

    private val flownToday = flown(today, "DLH4AB", from = 11 to 5, to = 12 to 20)

    private val seenYesterday = FlightLeg(
        firstAt = at(today.minusDays(1), 10, 2),
        lastAt = at(today.minusDays(1), 12, 58),
        pointCount = 80,
        ongoing = false,
        departure = LegEnd(LegEvidence.INFERRED, at(today.minusDays(1), 10, 2), airport("MUC")),
        arrival = LegEnd(LegEvidence.UNOBSERVED, at(today.minusDays(1), 12, 58), null),
        censoredStart = false,
        provisional = false,
        callsign = null,
    )

    private val overnight = flown(
        LocalDate.of(2026, 12, 12),
        "DLH4AF",
        from = 23 to 30,
        to = 1 to 10,
        toDate = LocalDate.of(2026, 12, 13),
    )

    private val earlier = LocalDate.of(2026, 12, 9)

    private val censoredLanded = FlightLeg(
        firstAt = at(earlier, 0, 0),
        lastAt = at(earlier, 1, 20),
        pointCount = 30,
        ongoing = false,
        departure = LegEnd(LegEvidence.UNOBSERVED, at(earlier, 0, 0), null),
        arrival = LegEnd(LegEvidence.OBSERVED, at(earlier, 1, 10), airport("FRA")),
        censoredStart = true,
        provisional = false,
        callsign = "DLH4AD",
    )

    private val allLegs = listOf(ongoing, flownToday, seenYesterday, overnight, censoredLanded)

    private fun flightsState(legs: List<FlightLeg> = allLegs) = AircraftFlightsViewModel.State(
        flights = RecentFlightsUiState.Flights(HEX, legs, revision = "r1", hasMore = false),
        canUpgrade = false,
    )

    @Before
    fun use24Hour() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        DateFormat.is24HourFormat(context) shouldBe true
    }

    @After
    fun restore() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, null)
    }

    private fun setScreen(initial: AircraftFlightsViewModel.State, today: LocalDate = this.today) {
        state = initial
        composeRule.setContent {
            PreviewWrapper {
                AircraftFlightsScreen(
                    state = state,
                    label = label,
                    hex = HEX,
                    zone = zone,
                    today = today,
                    onBack = { backs++ },
                    onFlight = { opened += it },
                    onRetry = { retries++ },
                    onUpgrade = { upgrades++ },
                )
            }
        }
    }

    private fun string(id: Int) = context.getString(id)

    private fun text(text: String, substring: Boolean = false) =
        composeRule.onNode(hasText(text, substring = substring), useUnmergedTree = true)

    private fun top(text: String, substring: Boolean = false): Float =
        text(text, substring).fetchSemanticsNode().positionInRoot.y

    private fun noNode(text: String) =
        composeRule.onAllNodesWithText(text, useUnmergedTree = true).assertCountEquals(0)

    @Test
    fun `the title names the aircraft by its label, else by its hex`() {
        setScreen(flightsState())

        text(string(R.string.aircraft_flights_all_title)).assertExists()
        text("D-AIUA").assertExists()

        label = null
        text(HEX).assertExists()
    }

    @Test
    fun `back goes back`() {
        setScreen(flightsState())

        composeRule.onNodeWithContentDescription(string(R.string.common_back_action)).performClick()

        backs shouldBe 1
    }

    @Test
    fun `flights are grouped under their dates, newest first, the ongoing one on top`() {
        // Shuffled, the screen orders them itself
        setScreen(flightsState(listOf(seenYesterday, censoredLanded, flownToday, overnight, ongoing)))

        val order = listOf(
            top("Today"),
            top("DLH4AC"),
            top("DLH4AB"),
            top("Yesterday"),
            top(string(R.string.aircraft_flights_no_callsign)),
            top("Saturday, December 12"),
            top("DLH4AF"),
            top("Wednesday, December 9"),
            top("DLH4AD"),
            top(string(R.string.aircraft_flights_all_footer)),
        )
        order shouldBe order.sorted()

        text("In flight since 16:40").assertExists()
        text("11:05 – 12:20 · 1 h 15 min").assertExists()
        text("Seen 10:02 – 12:58 · 2 h 56 min").assertExists()
        text("Earlier history not kept · landed 01:10").assertExists()
    }

    @Test
    fun `rows name each airport on its own line, after its flag and with its code`() {
        val named = flownToday.copy(
            departure = flownToday.departure.copy(airport = airport("LHR", "London Heathrow Airport", "GB")),
            arrival = LegEnd(LegEvidence.INFERRED, flownToday.arrival!!.at, airport("FRA", "Frankfurt am Main Airport", "DE")),
        )
        val ongoingFrom = ongoing.copy(departure = ongoing.departure.copy(airport = airport("FRA", "Frankfurt am Main Airport", "DE")))
        setScreen(flightsState(listOf(ongoingFrom, named, seenYesterday)))

        val heathrow = "\uD83C\uDDEC\uD83C\uDDE7 London Heathrow Airport (LHR)"
        val frankfurtNear = "near \uD83C\uDDE9\uD83C\uDDEA Frankfurt am Main Airport (FRA)"
        text(heathrow).assertExists()
        text(frankfurtNear).assertExists()
        (top(heathrow) < top(frankfurtNear)) shouldBe true
        // The ongoing flight only knows where it took off
        text("\uD83C\uDDE9\uD83C\uDDEA Frankfurt am Main Airport (FRA)").assertExists()
        text(string(R.string.aircraft_flights_unknown_airport_full)).assertExists()
        composeRule.onAllNodes(hasText("→", substring = true), useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodes(hasText("from ", substring = true), useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription(string(R.string.aircraft_flights_departure_label), useUnmergedTree = true)
            .assertCountEquals(3)
        composeRule.onAllNodesWithContentDescription(string(R.string.aircraft_flights_arrival_label), useUnmergedTree = true)
            .assertCountEquals(2)
    }

    @Test
    fun `rows read no day of their own`() {
        setScreen(flightsState())

        noNode("Today 11:05 – 12:20 · 1 h 15 min")
        composeRule.onAllNodes(hasText("Yesterday,", substring = true), useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodes(hasText("Wed, Dec 9", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `a flight landing the next day is under its departure date, marked +1`() {
        setScreen(flightsState())

        text("23:30 – 01:10 +1 · 1 h 40 min").assertExists()
        noNode("Sunday, December 13")
        val header = top("Saturday, December 12")
        val row = top("23:30 – 01:10 +1 · 1 h 40 min")
        (row > header) shouldBe true
        (row < top("Wednesday, December 9")) shouldBe true
    }

    @Test
    fun `a flight first seen after midnight is under its departure date, both times marked +1`() {
        val yesterday = today.minusDays(1)
        val afterMidnight = FlightLeg(
            firstAt = at(today, 0, 5),
            lastAt = at(today, 1, 30),
            pointCount = 40,
            ongoing = false,
            departure = LegEnd(LegEvidence.OBSERVED, at(yesterday, 23, 55), airport("LHR")),
            arrival = LegEnd(LegEvidence.INFERRED, at(today, 1, 30), airport("FRA")),
            censoredStart = false,
            provisional = false,
            callsign = "DLH4AJ",
        )
        setScreen(flightsState(listOf(flownToday, afterMidnight)))

        text("Seen 00:05 +1 – 01:30 +1 · 1 h 25 min").assertExists()
        val order = listOf(
            top("Today"),
            top("DLH4AB"),
            top("Yesterday"),
            top("DLH4AJ"),
            top("Seen 00:05 +1 – 01:30 +1 · 1 h 25 min"),
        )
        order shouldBe order.sorted()
    }

    @Test
    fun `a date of another year reads its year`() {
        val newYear = LocalDate.of(2027, 1, 2)
        setScreen(
            flightsState(
                listOf(
                    flown(LocalDate.of(2027, 1, 1), "DLH4AG", from = 9 to 0, to = 10 to 0),
                    flown(LocalDate.of(2026, 12, 30), "DLH4AH", from = 9 to 0, to = 10 to 0),
                ),
            ),
            today = newYear,
        )

        text("Yesterday").assertExists()
        text("Wednesday, December 30, 2026").assertExists()
        (top("Yesterday") < top("Wednesday, December 30, 2026")) shouldBe true
    }

    @Test
    fun `the footer says how far back the list goes`() {
        setScreen(flightsState())

        text("Flights of the last 7 days").assertExists()
    }

    @Test
    fun `a row opens its flight`() {
        setScreen(flightsState())

        text("DLH4AB").performClick()

        opened shouldBe listOf(MapOptions.ReplayLeg.of(HEX, "r1", flownToday))
    }

    @Test
    fun `each state says what it is`() {
        setScreen(AircraftFlightsViewModel.State(RecentFlightsUiState.Loading, canUpgrade = false))
        text(string(R.string.aircraft_flights_loading)).assertExists()

        state = AircraftFlightsViewModel.State(RecentFlightsUiState.Empty, canUpgrade = false)
        text("No flights in the last 7 days").assertExists()

        state = AircraftFlightsViewModel.State(RecentFlightsUiState.NotReady, canUpgrade = false)
        text(string(R.string.aircraft_flights_not_ready)).assertExists()

        state = AircraftFlightsViewModel.State(RecentFlightsUiState.AllowanceExhausted, canUpgrade = false)
        text(string(R.string.server_error_allowance_exhausted_msg)).assertExists()

        state = AircraftFlightsViewModel.State(RecentFlightsUiState.Failed(retryable = false), canUpgrade = false)
        text(string(R.string.aircraft_flights_failed)).assertExists()
        noNode(string(R.string.aircraft_flights_retry_action))

        noNode(string(R.string.aircraft_flights_all_footer))
    }

    @Test
    fun `retry asks again`() {
        setScreen(AircraftFlightsViewModel.State(RecentFlightsUiState.Failed(retryable = true), canUpgrade = false))

        composeRule.onNodeWithText(string(R.string.aircraft_flights_retry_action), useUnmergedTree = true).performClick()

        retries shouldBe 1
    }

    @Test
    fun `without the list for this tier the screen offers the upgrade`() {
        setScreen(AircraftFlightsViewModel.State(RecentFlightsUiState.Hidden, canUpgrade = true))

        text("Past flights are part of Pro.").assertExists()
        composeRule.onNodeWithText(string(R.string.common_upgrade_action), useUnmergedTree = true).performClick()

        upgrades shouldBe 1
    }

    @Test
    fun `a locked list reads the same and offers the upgrade`() {
        setScreen(AircraftFlightsViewModel.State(RecentFlightsUiState.Locked(4), canUpgrade = true))

        text("Past flights are part of Pro.").assertExists()
        composeRule.onNodeWithText(string(R.string.common_upgrade_action), useUnmergedTree = true).performClick()

        upgrades shouldBe 1
    }

    @Test
    fun `without the operation there is nothing to upgrade`() {
        setScreen(AircraftFlightsViewModel.State(RecentFlightsUiState.Hidden, canUpgrade = false))

        text("Past flights are part of Pro.").assertExists()
        noNode(string(R.string.common_upgrade_action))
    }

    @Test
    fun `an ongoing flight's date comes first, also before a newer date`() {
        val sinceYesterday = ongoing.copy(
            firstAt = at(today.minusDays(1), 23, 0),
            departure = LegEnd(LegEvidence.OBSERVED, at(today.minusDays(1), 23, 0), airport("FRA")),
        )

        val days = listOf(flownToday, sinceYesterday).toFlightDays(zone, today)

        days.map { it.date } shouldBe listOf(today.minusDays(1), today)
        days.first().rows.first().leg shouldBe sinceYesterday
    }

    companion object {
        private const val HEX = "3C6444"
    }
}
