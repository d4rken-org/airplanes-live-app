package eu.darken.apl.watch.ui.details

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.chart.ChartPoint
import eu.darken.apl.common.chart.ChartState
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.Quantity
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.common.units.text
import eu.darken.apl.watch.core.history.HistoryFill
import eu.darken.apl.watch.core.history.HourAircraft
import eu.darken.apl.watch.core.history.HourAircraftState
import eu.darken.apl.watch.core.history.HourCoverage
import eu.darken.apl.watch.core.history.WatchActivityGrid
import eu.darken.apl.watch.core.history.WatchCountChartData
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.Watch
import eu.darken.apl.watch.ui.AltitudeBand
import eu.darken.apl.watch.ui.AltitudeBandUnit
import eu.darken.apl.watch.ui.preview.mockAircraftWatchStatus
import eu.darken.apl.watch.ui.preview.mockLocationWatchStatus
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import testhelper.watch.locationWatch
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

class WatchDetailsScreenTest : BaseComposeTest() {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val baseStatus = mockLocationWatchStatus()
    private val bands = mutableListOf<AltitudeBand>()
    private val pickedSlots = mutableListOf<WatchActivityGrid.Slot>()
    private val replayedSlots = mutableListOf<WatchActivityGrid.Slot>()
    private val openedAircraft = mutableListOf<HourAircraft>()
    private var retries = 0
    private var replayAlls = 0
    private var pickedReplays = 0

    /** Seven UTC days up to [NOW], each hour a slot holding that UTC hour, later hours today not yet there. */
    private val grid = WatchActivityGrid(
        days = (6 downTo 0).map { back ->
            val date = NOW.atZone(ZoneOffset.UTC).toLocalDate().minusDays(back.toLong())
            WatchActivityGrid.Day(
                date = date,
                slots = List(24) { hour ->
                    if (back == 0 && hour > 12) {
                        WatchActivityGrid.Slot(WatchActivityGrid.State.NOT_YET)
                    } else {
                        WatchActivityGrid.Slot(
                            WatchActivityGrid.State.INACTIVE,
                            hours = listOf(date.atTime(hour, 0).toInstant(ZoneOffset.UTC)),
                        )
                    }
                },
            )
        },
    )

    private fun hourState(
        selected: List<Instant> = emptyList(),
        aircraft: HourAircraftState? = null,
        available: Boolean = true,
    ) = detailsState(baseStatus).copy(
        activityState = ChartState.Ready(grid),
        hourSelection = if (available) {
            WatchDetailsViewModel.HourSelection(
                range = WatchDetailsViewModel.HourSelection.rangeAt(NOW),
                selected = selected,
                aircraft = aircraft,
            )
        } else {
            null
        },
    )

    private fun picked(aircraft: HourAircraftState) = hourState(selected = listOf(PICKED), aircraft = aircraft)

    /** [grid] with the aircraft seen at 07:00 two days before [NOW]. */
    private val seenGrid = grid.copy(
        days = grid.days.mapIndexed { index, day ->
            if (index != 5) return@mapIndexed day
            day.copy(
                slots = day.slots.mapIndexed { hour, slot ->
                    if (hour == 7) slot.copy(state = WatchActivityGrid.State.ACTIVE, count = 1) else slot
                },
            )
        },
    )

    private fun replayState(activity: WatchActivityGrid = seenGrid, hourReplay: Boolean = true) =
        detailsState(mockAircraftWatchStatus(aircraft = null)).copy(
            activityState = ChartState.Ready(activity),
            hourReplay = hourReplay,
        )

    private fun hasClickLabel(label: String) = SemanticsMatcher("click label is $label") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    private fun row(date: LocalDate) = composeRule.onNodeWithContentDescription(
        DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).format(date),
        substring = true,
    )

    private fun clickHour(date: LocalDate, hour: Int) {
        row(date).performScrollTo().performTouchInput {
            val label = 40.dp.toPx()
            val cell = (width - label) / 24f
            click(Offset(label + cell * (hour + 0.5f), height / 2f))
        }
    }

    private fun seen(callsign: String, minute: Long) = HourAircraft(
        hex = "3C65A3",
        lastSeenAt = PICKED.plusSeconds(minute * 60),
        callsign = callsign,
        registration = "D-AIBC",
    )

    private fun withBand(minFt: Int?, maxFt: Int?): LocationWatch.Status {
        val watch = baseStatus.watch
        return baseStatus.copy(
            watch = locationWatch(
                id = watch.id,
                latitude = watch.latitude,
                longitude = watch.longitude,
                radiusInMeters = watch.radiusInMeters,
                minAltitudeFt = minFt,
                maxAltitudeFt = maxFt,
                label = watch.label,
            ),
        )
    }

    private fun detailsState(status: Watch.Status) = WatchDetailsViewModel.State(
        status = status,
        now = Instant.parse("2026-11-09T12:00:00Z"),
        aircraft = null,
        registration = null,
        liveCount = 0,
        distanceInMeter = null,
    )

    private fun setScreen(
        progress: () -> Float = { 1f },
        onCopy: (String) -> Unit = {},
        state: () -> WatchDetailsViewModel.State,
    ) = composeRule.setContent {
        PreviewWrapper {
            CompositionLocalProvider(
                LocalUnitFormatter provides UnitFormatter(AircraftUnits.METRIC, DistanceUnit.KILOMETERS, Locale.US)
            ) {
                WatchDetailsContent(
                    state = state(),
                    progress = progress,
                    maxPhotoHeight = 0,
                    onPhotoClick = {},
                    onNoteChanged = {},
                    onNotificationsChanged = {},
                    onShowOnMap = {},
                    onShowInSearch = {},
                    onRemove = {},
                    onThumbnailClick = {},
                    onAircraftClick = {},
                    onLocationSaved = { _, band, _, onDone ->
                        bands.add(band)
                        onDone(true)
                    },
                    onExpand = {},
                    onHourSlotClick = { pickedSlots.add(it) },
                    onHourReplayClick = { replayedSlots.add(it) },
                    onRetryHour = { retries++ },
                    onHourAircraftClick = { openedAircraft.add(it) },
                    onReplayAllHour = { replayAlls++ },
                    onReplayPickedHours = { pickedReplays++ },
                    onCopy = onCopy,
                )
            }
        }
    }

    private fun openEditor() {
        composeRule.onNodeWithText(context.getString(R.string.watch_details_area_edit_action))
            .performScrollTo()
            .performClick()
    }

    private fun save() {
        composeRule.onNodeWithText("Save").performScrollTo().performClick()
    }

    private fun titleMaxLines(): Int {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText("London Heathrow", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().layoutInput.maxLines
    }

    @Test
    fun `the title keeps to one line while the sheet is partially expanded`() {
        setScreen(progress = { 0f }) { detailsState(baseStatus) }

        titleMaxLines() shouldBe 1
    }

    @Test
    fun `the title may take two lines once the sheet is fully expanded`() {
        setScreen(progress = { 1f }) { detailsState(baseStatus) }

        titleMaxLines() shouldBe 2
    }

    @Test
    fun `a new label alone keeps the stored band exactly`() {
        val state = detailsState(withBand(1_000, 59_999))
        setScreen { state }

        openEditor()
        composeRule.onNodeWithText("Label").performScrollTo().performTextReplacement("Heathrow Airport")
        save()

        bands shouldBe listOf(AltitudeBand(1_000, 59_999))
    }

    @Test
    fun `a stored band changed while editing saves the new one`() {
        val state = mutableStateOf(detailsState(withBand(1_000, 59_999)))
        setScreen { state.value }

        openEditor()
        composeRule.onNodeWithText(AltitudeBandUnit.METERS.fromFeet(1_000).toString()).assertExists()
        composeRule.onNodeWithText(AltitudeBandUnit.METERS.fromFeet(59_999).toString()).assertExists()
        composeRule.runOnIdle { state.value = detailsState(withBand(2_000, 30_000)) }
        composeRule.waitForIdle()
        save()

        bands shouldBe listOf(AltitudeBand(2_000, 30_000))
    }

    @Test
    fun `a typed max in meters saves in feet and keeps the untouched min`() {
        val state = detailsState(withBand(1_000, 59_999))
        setScreen { state }

        openEditor()
        val maxField = hasSetTextAction() and hasText(context.getString(R.string.watch_location_altitude_max_label))
        composeRule.onNode(maxField).performScrollTo().performTextClearance()
        composeRule.onNode(maxField).performTextInput("3000")
        composeRule.waitForIdle()
        save()

        bands.size shouldBe 1
        bands.single().minFt shouldBe 1_000
        bands.single().maxFt shouldBe AltitudeBandUnit.METERS.toFeet(3000)
    }

    private val resetWarning get() = context.getString(R.string.watch_location_edit_recalc_warning)

    private val coordinatesText
        get() = LocationWatch.formatCoordinates(baseStatus.watch.latitude, baseStatus.watch.longitude, decimals = 4)

    @Test
    fun `the area of a watch without a band shows any altitude`() {
        setScreen { detailsState(baseStatus) }

        composeRule.onNodeWithText(context.getString(R.string.watch_location_altitude_any)).assertExists()
    }

    @Test
    fun `the area of a watch with a band shows it capitalized`() {
        setScreen { detailsState(withBand(null, 10_000)) }

        val units = UnitFormatter(AircraftUnits.METRIC, DistanceUnit.KILOMETERS, Locale.US)
        val maxText = Quantity(units.number(AltitudeBandUnit.METERS.fromFeet(10_000)), AltitudeBandUnit.METERS.symbol)
            .text(context.resources)
        val expected = context.getString(R.string.watch_location_altitude_band_below_x, maxText)
            .replaceFirstChar { it.titlecase(Locale.US) }
        composeRule.onNodeWithText(expected).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_location_altitude_any)).assertDoesNotExist()
    }

    @Test
    fun `tapping edit turns the area into the editor`() {
        setScreen { detailsState(baseStatus) }

        openEditor()

        composeRule.onNodeWithText("Label").assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_location_edit_action)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_area_center_label)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_area_edit_action)).assertDoesNotExist()
    }

    @Test
    fun `the reset warning shows only after the band changes`() {
        setScreen { detailsState(baseStatus) }

        openEditor()
        composeRule.onNodeWithText(resetWarning).assertDoesNotExist()
        val maxField = hasSetTextAction() and hasText(context.getString(R.string.watch_location_altitude_max_label))
        composeRule.onNode(maxField).performScrollTo().performTextInput("3000")
        composeRule.waitForIdle()

        composeRule.onNodeWithText(resetWarning).assertExists()
    }

    @Test
    fun `the reset warning shows after the radius changes`() {
        setScreen { detailsState(baseStatus) }

        openEditor()
        composeRule.onNodeWithText(resetWarning).assertDoesNotExist()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(resetWarning).assertExists()
    }

    @Test
    fun `the copy button copies the center coordinates`() {
        val copied = mutableListOf<String>()
        setScreen(onCopy = { copied.add(it) }) { detailsState(baseStatus) }

        composeRule.onNodeWithContentDescription(context.getString(R.string.common_copy_action))
            .performScrollTo()
            .performClick()

        copied shouldBe listOf(coordinatesText)
    }

    @Test
    fun `the coordinates show only in the area, not in the header`() {
        setScreen { detailsState(baseStatus) }

        composeRule.onAllNodesWithText(coordinatesText).assertCountEquals(1)
    }

    @Test
    fun `a check refused by the daily limit says so and keeps the earlier matches`() {
        val state = detailsState(baseStatus).copy(
            matches = WatchDetailsViewModel.Matches(
                aircraft = listOf(WatchDetailsViewModel.Match(FakeAircraft(callsign = "DLH123"), distanceInMeter = null)),
                checkAt = Instant.parse("2026-11-09T11:50:00Z"),
                total = 1,
                fromWatchCenter = true,
                sortedByDistance = false,
                checkLimitReached = true,
            ),
        )
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_matches_check_limit_reached)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_matches_check_failed)).assertDoesNotExist()
        composeRule.onNodeWithText("DLH123").assertExists()
    }

    private fun matchesState(
        aircraft: List<WatchDetailsViewModel.Match> = emptyList(),
        checkAt: Instant? = CHECK_AT,
        total: Int? = aircraft.size,
        fromWatchCenter: Boolean = false,
        sortedByDistance: Boolean = false,
        checkFailed: Boolean = false,
    ) = detailsState(baseStatus).copy(
        matches = WatchDetailsViewModel.Matches(
            aircraft = aircraft,
            checkAt = checkAt,
            total = total,
            fromWatchCenter = fromWatchCenter,
            sortedByDistance = sortedByDistance,
            checkFailed = checkFailed,
        ),
    )

    private fun relativeText(at: Instant) = DateUtils.getRelativeTimeSpanString(
        at.toEpochMilli(),
        NOW.toEpochMilli(),
        DateUtils.MINUTE_IN_MILLIS,
    ).toString()

    private val fromCheckText get() = context.getString(R.string.watch_details_matches_from_check_x, relativeText(CHECK_AT))

    @Test
    fun `no matches at a check say so in one line`() {
        val state = matchesState(total = 0)
        setScreen { state }

        composeRule.onNodeWithText(
            context.getString(R.string.watch_details_matches_none_at_check_x, relativeText(CHECK_AT))
        ).assertExists()
        composeRule.onNodeWithText(fromCheckText).assertDoesNotExist()
    }

    @Test
    fun `no matches in recent data say so without a source caption`() {
        val state = matchesState(checkAt = null, total = null)
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_matches_none_recent)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_matches_from_cache)).assertDoesNotExist()
    }

    @Test
    fun `counted matches without details keep their source caption`() {
        val state = matchesState(total = 3)
        setScreen { state }

        composeRule.onNodeWithText(fromCheckText).assertExists()
        composeRule.onNodeWithText(
            context.resources.getQuantityString(R.plurals.watch_details_matches_no_details_x, 3, 3)
        ).assertExists()
    }

    @Test
    fun `matches sorted by distance name source and order in one caption`() {
        val state = matchesState(
            aircraft = listOf(WatchDetailsViewModel.Match(FakeAircraft(callsign = "DLH123"), distanceInMeter = null)),
            sortedByDistance = true,
        )
        setScreen { state }

        composeRule.onNodeWithText(
            context.getString(
                R.string.watch_details_matches_caption_x_y,
                fromCheckText,
                context.getString(R.string.watch_details_matches_sorted_you_inline),
            )
        ).assertExists()
        composeRule.onNodeWithText(fromCheckText).assertDoesNotExist()
    }

    @Test
    fun `a failed check's matches sorted by distance name both in one caption`() {
        val state = matchesState(
            aircraft = listOf(WatchDetailsViewModel.Match(FakeAircraft(callsign = "DLH123"), distanceInMeter = null)),
            fromWatchCenter = true,
            sortedByDistance = true,
            checkFailed = true,
        )
        setScreen { state }

        composeRule.onNodeWithText(
            context.getString(
                R.string.watch_details_matches_caption_x_y,
                context.getString(R.string.watch_details_matches_check_failed),
                context.getString(R.string.watch_details_matches_sorted_center_inline),
            )
        ).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_matches_check_failed)).assertDoesNotExist()
    }

    @Test
    fun `a tap in a day row picks the hour under it`() {
        val state = hourState()
        setScreen { state }

        clickHour(grid.days[5].date, 7)

        pickedSlots shouldBe listOf(grid.days[5].slots[7])
    }

    @Test
    fun `a tap on an hour not there yet picks nothing`() {
        val state = hourState()
        setScreen { state }

        clickHour(grid.days[6].date, 20)

        pickedSlots shouldBe emptyList()
    }

    @Test
    fun `a screen reader's click on a row picks the day's newest hour`() {
        val state = hourState()
        setScreen { state }

        row(grid.days[6].date).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

        pickedSlots shouldBe listOf(grid.days[6].slots[12])
    }

    @Test
    fun `without hour lists a row can't be clicked`() {
        val state = hourState(available = false)
        setScreen { state }

        row(grid.days[5].date).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        clickHour(grid.days[5].date, 7)

        pickedSlots shouldBe emptyList()
    }

    @Test
    fun `a tap on a seen hour of an aircraft watch replays it`() {
        val state = replayState()
        setScreen { state }

        clickHour(seenGrid.days[5].date, 7)

        replayedSlots shouldBe listOf(seenGrid.days[5].slots[7])
        pickedSlots shouldBe emptyList()
    }

    @Test
    fun `a tap on a quiet hour of an aircraft watch replays nothing`() {
        val state = replayState()
        setScreen { state }

        clickHour(seenGrid.days[5].date, 6)

        replayedSlots shouldBe emptyList()
    }

    @Test
    fun `an aircraft watch with a seen hour says hours replay on the map`() {
        val state = replayState()
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_replay_hint)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_hint)).assertDoesNotExist()
    }

    @Test
    fun `an aircraft watch without a seen hour has no replay hint`() {
        val state = replayState(activity = grid)
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_replay_hint)).assertDoesNotExist()
    }

    @Test
    fun `an aircraft watch without replay has no replay hint`() {
        val state = replayState(hourReplay = false)
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_replay_hint)).assertDoesNotExist()
    }

    @Test
    fun `a location watch keeps its hour hint`() {
        val state = hourState()
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_hint)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_replay_hint)).assertDoesNotExist()
    }

    @Test
    fun `a screen reader's click on a row with a seen hour is named for the replay`() {
        val state = replayState()
        setScreen { state }

        row(seenGrid.days[5].date).assert(hasClickLabel(context.getString(R.string.watch_details_hour_replay_action)))
    }

    private val seenHour: WatchActivityGrid.Slot get() = seenGrid.days[5].slots[7]

    /** An aircraft watch whose hours are listed and replay, [selected] picked. */
    private fun listedReplayState(
        selected: WatchActivityGrid.Slot? = null,
        aircraft: List<HourAircraft> = listOf(seen("DLH4AB", 10)),
    ) = replayState().copy(
        hourSelection = WatchDetailsViewModel.HourSelection(
            range = WatchDetailsViewModel.HourSelection.rangeAt(NOW),
            selected = selected?.hours.orEmpty(),
            selectedSlot = selected,
            aircraft = HourAircraftState.Complete(aircraft, provisional = false, coverage = HourCoverage.FULL)
                .takeIf { selected != null },
            replayHours = true,
        ),
    )

    @Test
    fun `with the hour list a tap on a seen hour of an aircraft watch picks it instead of replaying`() {
        val state = listedReplayState()
        setScreen { state }

        clickHour(seenGrid.days[5].date, 7)

        pickedSlots shouldBe listOf(seenHour)
        replayedSlots shouldBe emptyList()
    }

    @Test
    fun `with the hour list an aircraft watch has the list hint and the select click label`() {
        val state = listedReplayState()
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_hint)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_replay_hint)).assertDoesNotExist()
        row(seenGrid.days[5].date).assert(hasClickLabel(context.getString(R.string.watch_details_hour_select_action)))
    }

    @Test
    fun `with the hour list a picked seen hour's Map button replays the picked hours`() {
        val state = listedReplayState(selected = seenHour)
        setScreen { state }

        composeRule.onNodeWithText("DLH4AB").assertExists()
        composeRule.onNodeWithContentDescription(context.getString(R.string.watch_details_hour_map_action))
            .performScrollTo()
            .assertIsEnabled()
            .performClick()

        pickedReplays shouldBe 1
        replayedSlots shouldBe emptyList()
        replayAlls shouldBe 0
    }

    @Test
    fun `with the hour list a picked quiet hour's Map button is disabled`() {
        val state = listedReplayState(selected = seenGrid.days[5].slots[6], aircraft = emptyList())
        setScreen { state }

        composeRule.onNodeWithContentDescription(context.getString(R.string.watch_details_hour_map_action))
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun `with the hour list a picked quiet hour whose list names the aircraft still replays`() {
        val state = listedReplayState(selected = seenGrid.days[5].slots[6])
        setScreen { state }

        composeRule.onNodeWithContentDescription(context.getString(R.string.watch_details_hour_map_action))
            .performScrollTo()
            .assertIsEnabled()
            .performClick()

        pickedReplays shouldBe 1
    }

    @Test
    fun `a screen reader's click on a location watch's row keeps its name`() {
        val state = hourState()
        setScreen { state }

        row(grid.days[5].date).assert(hasClickLabel(context.getString(R.string.watch_details_hour_select_action)))
    }

    @Test
    fun `the hour list shows its hour, what it is and its aircraft`() {
        val aircraft = seen("DLH4AB", minute = 10)
        val state = picked(HourAircraftState.Complete(listOf(aircraft), provisional = false, coverage = HourCoverage.FULL))
        setScreen { state }

        composeRule.onNodeWithText(hourRangeText(context, PICKED, PICKED, ZoneId.systemDefault())).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_note)).assertExists()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.watch_details_hour_count_x, 1, 1))
            .assertExists()
        composeRule.onNodeWithText("DLH4AB").performScrollTo().performClick()

        openedAircraft shouldBe listOf(aircraft)
    }

    @Test
    fun `a loading hour shows how many were found so far`() {
        val state = picked(
            HourAircraftState.Loading(
                listOf(seen("DLH4AB", 10), seen("BAW12", 20), seen("RYR3", 30)),
                provisional = false,
                coverage = HourCoverage.FULL,
            )
        )
        setScreen { state }

        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.watch_details_hour_loading_x, 3, 3))
            .assertExists()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.watch_details_hour_count_x, 3, 3))
            .assertDoesNotExist()
        composeRule.onNodeWithText("BAW12").assertExists()
    }

    @Test
    fun `more than 50 aircraft show 50 more at a time`() {
        val aircraft = List(60) { index -> seen("AC%02d".format(index), minute = index / 2L) }
        val state = picked(HourAircraftState.Complete(aircraft, provisional = false, coverage = HourCoverage.FULL))
        setScreen { state }

        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.watch_details_hour_count_x, 60, 60))
            .assertExists()
        composeRule.onNodeWithText("AC49").assertExists()
        composeRule.onNodeWithText("AC50").assertDoesNotExist()

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_show_more_action))
            .performScrollTo()
            .performClick()

        composeRule.onNodeWithText("AC59").assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_show_more_action)).assertDoesNotExist()
    }

    @Test
    fun `a provisional hour with gaps says both`() {
        val state = picked(
            HourAircraftState.Complete(listOf(seen("DLH4AB", 10)), provisional = true, coverage = HourCoverage.PARTIAL)
        )
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_provisional)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_coverage_incomplete)).assertExists()
    }

    @Test
    fun `an empty fully covered hour says no aircraft passed`() {
        val state = picked(HourAircraftState.Complete(emptyList(), provisional = false, coverage = HourCoverage.FULL))
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_empty)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_empty_incomplete)).assertDoesNotExist()
    }

    @Test
    fun `an empty hour with gaps says its history is incomplete`() {
        val state = picked(HourAircraftState.Complete(emptyList(), provisional = false, coverage = HourCoverage.NONE))
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_empty_incomplete)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_empty)).assertDoesNotExist()
    }

    @Test
    fun `a changed watch says so and can be retried`() {
        val state = picked(HourAircraftState.Changed)
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_changed)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_retry_action))
            .performScrollTo()
            .performClick()

        retries shouldBe 1
    }

    @Test
    fun `an hour outside the kept history says so`() {
        val state = picked(HourAircraftState.NotAvailable(HourAircraftState.NotAvailable.Reason.OUT_OF_RANGE))
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_out_of_range)).assertExists()
    }

    @Test
    fun `a failed hour says so and can be retried`() {
        val state = picked(HourAircraftState.Failed(IOException("offline")))
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_failed)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_retry_action))
            .performScrollTo()
            .performClick()

        retries shouldBe 1
    }

    private fun replayAllState(selected: Instant = PICKED, lists: Boolean = false) = hourState().let { state ->
        state.copy(
            hourSelection = state.hourSelection!!.copy(
                selected = listOf(selected),
                aircraft = HourAircraftState.Complete(emptyList(), provisional = false, coverage = HourCoverage.FULL)
                    .takeIf { lists },
                listsAircraft = lists,
                replayAll = true,
            ),
        )
    }

    @Test
    fun `an hour picked for its area replay alone shows the hour and the Map button, no aircraft list`() {
        val state = replayAllState()
        setScreen { state }

        composeRule.onNodeWithText(hourRangeText(context, PICKED, PICKED, ZoneId.systemDefault())).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_note)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(R.string.watch_details_hour_map_action))
            .performScrollTo()
            .assertIsEnabled()
            .performClick()

        replayAlls shouldBe 1
    }

    @Test
    fun `an hour listed and offered for its area replay shows both`() {
        val state = replayAllState(lists = true)
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_empty)).assertExists()
        composeRule.onNodeWithContentDescription(context.getString(R.string.watch_details_hour_map_action))
            .assertExists()
    }

    @Test
    fun `the Map button for an hour no longer kept is disabled`() {
        val state = replayAllState(selected = WatchDetailsViewModel.HourSelection.rangeAt(NOW).start.minusSeconds(3_600))
        setScreen { state }

        composeRule.onNodeWithContentDescription(context.getString(R.string.watch_details_hour_map_action))
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun `without hour lists the hint says hours replay`() {
        val state = hourState().let { it.copy(hourSelection = it.hourSelection!!.copy(listsAircraft = false, replayAll = true)) }
        setScreen { state }

        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_replay_hint)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.watch_details_hour_hint)).assertDoesNotExist()
    }

    /** [grid] without any data: its past hours unknown, the later hours today not yet there. */
    private val emptyGrid = grid.copy(
        days = grid.days.map { day ->
            day.copy(
                slots = day.slots.map { slot ->
                    if (slot.state == WatchActivityGrid.State.NOT_YET) slot else slot.copy(state = WatchActivityGrid.State.UNKNOWN)
                },
            )
        },
    )

    /** [emptyGrid] with aircraft seen at 07:00 two days before [NOW]. */
    private val partialGrid = emptyGrid.copy(
        days = emptyGrid.days.mapIndexed { index, day ->
            if (index != 5) return@mapIndexed day
            day.copy(
                slots = day.slots.mapIndexed { hour, slot ->
                    if (hour == 7) slot.copy(state = WatchActivityGrid.State.ACTIVE, count = 1) else slot
                },
            )
        },
    )

    private val counts = WatchCountChartData(
        listOf(ChartPoint(NOW.minusSeconds(3 * 3_600), 37.0), ChartPoint(NOW.minusSeconds(2 * 3_600), 12.0))
    )

    private fun fillState(
        activity: WatchActivityGrid,
        countState: ChartState<WatchCountChartData>,
        fill: HistoryFill?,
    ) = hourState().copy(
        activityState = ChartState.Ready(activity),
        countState = countState,
        historyFill = fill,
    )

    private val recalculatingText get() = context.getString(R.string.watch_details_activity_recalculating)
    private val loadingText get() = context.getString(R.string.watch_details_activity_loading)
    private val emptyText get() = context.getString(R.string.watch_details_activity_empty)
    private val noDataText get() = context.getString(R.string.watch_chart_no_data)
    private val countsTitle get() = context.getString(R.string.watch_details_counts_title)
    private val spinner = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)

    @Test
    fun `an empty history being recalculated says so and the count chart waits`() {
        val state = fillState(emptyGrid, ChartState.NoData, HistoryFill.RECALCULATING)
        setScreen { state }

        composeRule.onNodeWithText(recalculatingText).assertExists()
        composeRule.onNodeWithText(countsTitle).assertExists()
        composeRule.onNode(spinner).assertExists()
        composeRule.onNodeWithText(emptyText).assertDoesNotExist()
        composeRule.onNodeWithText(noDataText).assertDoesNotExist()
    }

    @Test
    fun `a new watch's history being loaded says so`() {
        val state = fillState(emptyGrid, ChartState.NoData, HistoryFill.LOADING)
        setScreen { state }

        composeRule.onNodeWithText(loadingText).assertExists()
        composeRule.onNodeWithText(recalculatingText).assertDoesNotExist()
        composeRule.onNodeWithText(emptyText).assertDoesNotExist()
    }

    @Test
    fun `a partly filled history being recalculated shows the caption, the chart and picks hours`() {
        val state = fillState(partialGrid, ChartState.Ready(counts), HistoryFill.RECALCULATING)
        setScreen { state }

        composeRule.onNodeWithText(recalculatingText).assertExists()
        composeRule.onNodeWithText(countsTitle).assertExists()
        composeRule.onNodeWithText("37").assertExists()
        composeRule.onNode(spinner).assertDoesNotExist()
        composeRule.onNodeWithText(noDataText).assertDoesNotExist()

        clickHour(partialGrid.days[5].date, 7)

        pickedSlots shouldBe listOf(partialGrid.days[5].slots[7])
    }

    @Test
    fun `a filled history has no caption and a chart without data says so`() {
        val state = fillState(partialGrid, ChartState.NoData, fill = null)
        setScreen { state }

        composeRule.onNodeWithText(recalculatingText).assertDoesNotExist()
        composeRule.onNodeWithText(loadingText).assertDoesNotExist()
        composeRule.onNodeWithText(noDataText).assertExists()
        composeRule.onNode(spinner).assertDoesNotExist()
    }

    companion object {
        private val NOW = Instant.parse("2026-11-09T12:00:00Z")
        private val PICKED = Instant.parse("2026-11-09T09:00:00Z")
        private val CHECK_AT = Instant.parse("2026-11-09T11:50:00Z")
    }
}
