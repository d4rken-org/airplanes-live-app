package eu.darken.apl.legs.ui

import android.content.Context
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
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

@Config(qualifiers = "en-rUS")
class RecentFlightsSectionTest : BaseComposeTest() {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.of("Europe/Berlin")
    private val today = LocalDate.of(2026, 12, 16)

    private var state by mutableStateOf<RecentFlightsUiState>(RecentFlightsUiState.Hidden)
    private var allFlights = 0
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

    private val flown = FlightLeg(
        firstAt = at(today, 11, 0),
        lastAt = at(today, 12, 30),
        pointCount = 80,
        ongoing = false,
        departure = LegEnd(LegEvidence.OBSERVED, at(today, 11, 5), airport("LHR")),
        arrival = LegEnd(LegEvidence.OBSERVED, at(today, 12, 20), airport("FRA")),
        censoredStart = false,
        provisional = false,
        callsign = "DLH4AB",
    )

    private val seen = FlightLeg(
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

    private val censoredSeenUntil = FlightLeg(
        firstAt = at(earlier, 0, 0),
        lastAt = at(earlier, 1, 10),
        pointCount = 30,
        ongoing = false,
        departure = LegEnd(LegEvidence.UNOBSERVED, at(earlier, 0, 0), null),
        arrival = LegEnd(LegEvidence.UNOBSERVED, at(earlier, 1, 10), null),
        censoredStart = true,
        provisional = false,
        callsign = "DLH4AE",
    )

    private val flights = RecentFlightsUiState.Flights(HEX, listOf(ongoing, flown, seen), revision = "r1", hasMore = true)

    @Before
    fun use24Hour() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        DateFormat.is24HourFormat(context) shouldBe true
    }

    @After
    fun restore() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, null)
    }

    private fun setSection(initial: RecentFlightsUiState) {
        state = initial
        composeRule.setContent {
            PreviewWrapper {
                RecentFlightsSection(
                    state = state,
                    actions = RecentFlightsActions(
                        onAllFlights = { allFlights++ },
                        onOpenFlight = { opened += it },
                        onRetry = { retries++ },
                        onUpgrade = { upgrades++ },
                    ),
                    zone = zone,
                    today = today,
                )
            }
        }
    }

    private fun string(id: Int) = context.getString(id)

    private fun text(text: String, substring: Boolean = false) =
        composeRule.onNode(hasText(text, substring = substring), useUnmergedTree = true)

    private val title get() = string(R.string.aircraft_flights_section_title)

    @Test
    fun `hidden shows nothing`() {
        setSection(RecentFlightsUiState.Hidden)

        composeRule.onAllNodesWithText(title).assertCountEquals(0)
    }

    @Test
    fun `each state says what it is`() {
        setSection(RecentFlightsUiState.Loading)
        text(title).assertExists()
        text(string(R.string.aircraft_flights_loading)).assertExists()
        composeRule.onAllNodesWithText(string(R.string.aircraft_flights_all_action)).assertCountEquals(0)

        state = RecentFlightsUiState.Empty
        text(string(R.string.aircraft_flights_empty)).assertExists()

        state = RecentFlightsUiState.NotReady
        text(string(R.string.aircraft_flights_not_ready)).assertExists()

        state = RecentFlightsUiState.AllowanceExhausted
        text(string(R.string.server_error_allowance_exhausted_msg)).assertExists()

        state = RecentFlightsUiState.Failed(retryable = false)
        text(string(R.string.aircraft_flights_failed)).assertExists()
        composeRule.onAllNodesWithText(string(R.string.aircraft_flights_retry_action)).assertCountEquals(0)

        state = RecentFlightsUiState.Locked(1)
        text("1 flight in the last 7 days").assertExists()
        composeRule.onNodeWithText("Requires upgrade, PRO", useUnmergedTree = true).assertExists()

        state = RecentFlightsUiState.Locked(12)
        text("12 flights in the last 7 days").assertExists()
    }

    @Test
    fun `the rows show the flights`() {
        setSection(flights)

        text("DLH4AC").assertExists()
        text("from FRA").assertExists()
        text("In flight since 16:40").assertExists()
        // The current flight has no day
        composeRule.onAllNodes(hasText("Today In flight", substring = true), useUnmergedTree = true).assertCountEquals(0)

        text("DLH4AB").assertExists()
        text("LHR → FRA").assertExists()
        text("Today ", substring = true).assertExists()
        text("1 h 15 min", substring = true).assertExists()

        text(string(R.string.aircraft_flights_no_callsign)).assertExists()
        text("near MUC → ?").assertExists()
        text("Yesterday, seen ", substring = true).assertExists()
        text("2 h 56 min", substring = true).assertExists()
    }

    @Test
    fun `airports read their code after their country's flag`() {
        val withFlags = flown.copy(
            departure = flown.departure.copy(airport = airport("LHR", "London Heathrow Airport", "GB")),
            arrival = flown.arrival!!.copy(airport = airport("FRA", "Frankfurt am Main Airport", "DE")),
        )
        val ongoingFrom = ongoing.copy(departure = ongoing.departure.copy(airport = airport("FRA", country = "DE")))
        setSection(RecentFlightsUiState.Flights(HEX, listOf(ongoingFrom, withFlags), revision = "r1", hasMore = false))

        text("\uD83C\uDDEC\uD83C\uDDE7 LHR → \uD83C\uDDE9\uD83C\uDDEA FRA").assertExists()
        text("from \uD83C\uDDE9\uD83C\uDDEA FRA").assertExists()
        composeRule.onAllNodes(hasText("Heathrow", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `an observed flight reads its day before the times`() {
        setSection(flights)

        text("Today 11:05 – 12:20 · 1 h 15 min").assertExists()
    }

    @Test
    fun `a seen flight reads its day, then seen`() {
        setSection(flights)

        text("Yesterday, seen 10:02 – 12:58 · 2 h 56 min").assertExists()
    }

    @Test
    fun `a landed flight without its start reads its date first`() {
        setSection(RecentFlightsUiState.Flights(HEX, listOf(censoredLanded), revision = "r1", hasMore = false))

        text("Wed, Dec 9, earlier history not kept · landed 01:10").assertExists()
    }

    @Test
    fun `a seen-until flight without its start reads its date first`() {
        setSection(RecentFlightsUiState.Flights(HEX, listOf(censoredSeenUntil), revision = "r1", hasMore = false))

        text("Wed, Dec 9, earlier history not kept · seen until 01:10").assertExists()
    }

    @Test
    fun `without the day the rows read only their times`() {
        composeRule.setContent {
            PreviewWrapper {
                Column {
                    listOf(flown, seen, censoredLanded, censoredSeenUntil).forEach {
                        FlightRow(row = it.toFlightRow(zone, today), onClick = {}, showDay = false)
                    }
                }
            }
        }

        text("11:05 – 12:20 · 1 h 15 min").assertExists()
        text("Seen 10:02 – 12:58 · 2 h 56 min").assertExists()
        text("Earlier history not kept · landed 01:10").assertExists()
        text("Earlier history not kept · seen until 01:10").assertExists()
    }

    @Test
    fun `all flights is offered with flights`() {
        setSection(flights)

        composeRule.onNodeWithText(string(R.string.aircraft_flights_all_action), useUnmergedTree = true).performClick()

        allFlights shouldBe 1
    }

    @Test
    fun `a row opens its flight`() {
        setSection(flights)

        text("DLH4AB").performClick()

        opened shouldBe listOf(
            MapOptions.ReplayLeg(
                hex = HEX,
                revision = "r1",
                firstAt = flown.firstAt,
                lastAt = flown.lastAt,
                pointCount = flown.pointCount,
                departureAt = flown.departure.at,
            )
        )
    }

    @Test
    fun `a row shown from a newer state opens with that state's aircraft and revision`() {
        setSection(flights)

        state = RecentFlightsUiState.Flights("4CA2B1", listOf(flown), revision = "r2", hasMore = false)
        text("DLH4AB").performClick()

        opened shouldBe listOf(MapOptions.ReplayLeg.of("4CA2B1", "r2", flown))
    }

    @Test
    fun `retry asks again`() {
        setSection(RecentFlightsUiState.Failed(retryable = true))

        composeRule.onNodeWithText(string(R.string.aircraft_flights_retry_action), useUnmergedTree = true).performClick()

        retries shouldBe 1
    }

    @Test
    fun `the locked row opens the upgrade`() {
        setSection(RecentFlightsUiState.Locked(4))

        text("4 flights in the last 7 days").performClick()

        upgrades shouldBe 1
    }

    companion object {
        private const val HEX = "3C6444"
    }
}
