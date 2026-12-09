package com.juice.ui.overlay

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.unit.dp
import com.juice.feedback.FeedbackEvent
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.juice.RegisterComposeActivity
import com.juice.core.intake.ChipKind
import com.juice.core.intake.ItemType
import com.juice.core.intake.RulesFallback
import com.juice.core.model.Item
import com.juice.core.routine.Cadence
import com.juice.data.ItemRepository
import com.juice.data.JuiceDatabase
import java.time.DayOfWeek
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class ChipPickersTest {
    val compose = createComposeRule()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(RegisterComposeActivity()).around(compose)

    private lateinit var db: JuiceDatabase
    private lateinit var state: OverlayShellState
    private val events = mutableListOf<FeedbackEvent>()
    private val actions = OverlayActions(feedback = { events += it })
    private val today = LocalDate.of(2026, 10, 28) // a Wednesday

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), JuiceDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
    }

    @After
    fun tearDown() = db.close()

    private fun open(title: String, type: ItemType, kind: ChipKind) {
        val item = Item("i", type, title)
        state = OverlayShellState(ItemRepository(db.itemDao()), CoroutineScope(Dispatchers.Unconfined), listOf(item), today = today)
        state.openChipPicker(item, RulesFallback.spansOf(title, type).first { it.kind == kind })
        compose.setContent { ChipPickers(state, Hud(), actions, today, Locale.ENGLISH) }
    }

    @Test fun deadlinePickerListsTheNextSevenDays() {
        open("take out the trash on Tuesday", ItemType.Goal, ChipKind.Deadline)
        compose.onAllNodes(tagStartsWith("chipPickerDay")).assertCountEquals(7)
        listOf("Wednesday", "Thursday", "Friday", "Saturday", "Sunday", "Monday", "Tuesday").forEach {
            compose.onNodeWithText(it).assertExists()
        }
    }

    @Test fun choosingADayRewritesTheTitleAndCloses() {
        open("take out the trash on Tuesday", ItemType.Goal, ChipKind.Deadline)
        compose.onNodeWithTag("chipPickerDay1").performClick()
        assertEquals("take out the trash on Thursday", state.items.single().title)
        assertNull(state.chipPicker)
        compose.onAllNodes(tagStartsWith("chipPickerDay")).assertCountEquals(0)
        assertEquals(listOf(FeedbackEvent.SNAP), events)
    }

    @Test fun pickerIsDrawnInTheOverlayTreeNotInADialogWindow() {
        open("take out the trash on Tuesday", ItemType.Goal, ChipKind.Deadline)
        compose.onNodeWithTag("chipPickerDay0").assertExists()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
    }

    @Test fun clickingTheScrimDismissesWithoutChangingTheItem() {
        open("take out the trash on Tuesday", ItemType.Goal, ChipKind.Deadline)
        compose.onNodeWithTag(TAG_CHIP_PICKER_SCRIM).performTouchInput { click(Offset(2f, 2f)) }
        assertNull(state.chipPicker)
        assertEquals("take out the trash on Tuesday", state.items.single().title)
        compose.onAllNodes(tagStartsWith("chipPickerDay")).assertCountEquals(0)
    }

    @Test fun intervalPickerOffersOneToFourWeeks() {
        open("gym every 2 weeks on Mon", ItemType.Routine, ChipKind.Interval)
        listOf("1 week", "2 weeks", "3 weeks", "4 weeks").forEach { compose.onNodeWithText(it).assertExists() }
        compose.onAllNodes(tagStartsWith("chipPickerWeeks")).assertCountEquals(4)
        compose.onNodeWithTag("chipPickerWeeks3").performClick()
        assertEquals("gym every 3 weeks on Mon", state.items.single().title)
        assertNull(state.chipPicker)
    }

    @Test fun intervalPickerAlsoOffersTwoToSixDays() {
        open("gym every 2 weeks on Mon", ItemType.Routine, ChipKind.Interval)
        compose.onAllNodes(tagStartsWith("chipPickerDays")).assertCountEquals(5)
        compose.onNodeWithTag("chipPickerDays3").performClick()
        val item = state.items.single()
        assertEquals("gym every 3 days on Mon", item.title)
        assertEquals(3, item.cadence?.intervalDays)
    }

    @Test fun repeatPickerSetsTheCadenceAndLeavesTheTitle() {
        val item = Item("i", ItemType.Routine, "water tomatoes", cadence = Cadence(DayOfWeek.entries.toSet()), nextDueOn = today)
        state = OverlayShellState(ItemRepository(db.itemDao()), CoroutineScope(Dispatchers.Unconfined), listOf(item), today = today)
        state.openRepeatPicker(item)
        compose.setContent { ChipPickers(state, Hud(), actions, today, Locale.ENGLISH) }
        compose.onAllNodes(tagStartsWith("repeatPickerDays")).assertCountEquals(6)
        compose.onNodeWithText("Every week").assertExists()
        compose.onNodeWithTag("repeatPickerDays3").performClick()
        val saved = state.items.single()
        assertEquals("water tomatoes", saved.title)
        assertEquals(3, saved.cadence?.intervalDays)
        assertEquals("Every 3 days", saved.cadence?.label())
        assertEquals(today, saved.nextDueOn)
        assertNull(state.repeatPickerItemId)
        assertEquals(listOf(FeedbackEvent.SNAP), events)
    }

    @Test fun everyOptionIsAtLeast44dpTallAndTheTitleRenders() {
        open("gym every 2 weeks on Mon", ItemType.Routine, ChipKind.Interval)
        compose.onNodeWithTag(TAG_CHIP_PICKER_TITLE).assertTextEquals("Repeat every")
        compose.onAllNodes(tagStartsWith("chipPickerDays")).fetchSemanticsNodes().indices.forEach {
            compose.onAllNodes(tagStartsWith("chipPickerDays"))[it].assertHeightIsAtLeast(44.dp)
        }
        compose.onAllNodes(tagStartsWith("chipPickerWeeks"))[0].assertHeightIsAtLeast(44.dp)
    }

    @Test fun theTimePickerSetsAndClearsARoutinesTimeKeepingItsDays() {
        val days = setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SUNDAY)
        val item = Item("i", ItemType.Routine, "bins", cadence = Cadence(days), nextDueOn = today.plusDays(1))
        state = OverlayShellState(
            ItemRepository(db.itemDao()), CoroutineScope(Dispatchers.Unconfined), listOf(item), today = today,
            clock = Clock.fixed(Instant.parse("2026-10-28T12:00:00Z"), ZoneOffset.UTC),
        )
        state.openRepeatPicker(item)
        compose.setContent { ChipPickers(state, Hud(), actions, today, Locale.ENGLISH) }
        compose.onNodeWithTag(TAG_REPEAT_PICKER_TIME).performClick()
        assertNull(state.repeatPickerItemId)
        compose.onAllNodes(tagStartsWith("timePicker")).assertCountEquals(ROUTINE_TIMES.size + 1)
        compose.onNodeWithTag("timePicker19").performClick()
        val timed = state.items.single()
        assertEquals(Cadence(days, LocalTime.of(19, 0)), timed.cadence)
        assertEquals(Instant.parse("2026-10-29T19:00:00Z"), timed.deadline)
        assertNull(state.timePickerItemId)

        state.openTimePicker(timed)
        compose.onNodeWithTag(TAG_TIME_PICKER_NONE).performClick()
        assertEquals(Cadence(days), state.items.single().cadence)
        assertNull(state.items.single().deadline)
    }

    @Test fun aRepeatChoiceKeepsTheRoutinesTime() {
        val item = Item("i", ItemType.Routine, "bins", cadence = Cadence(DayOfWeek.entries.toSet(), LocalTime.of(19, 0)), nextDueOn = today)
        state = OverlayShellState(ItemRepository(db.itemDao()), CoroutineScope(Dispatchers.Unconfined), listOf(item), today = today)
        state.openRepeatPicker(item)
        compose.setContent { ChipPickers(state, Hud(), actions, today, Locale.ENGLISH) }
        compose.onNodeWithTag("repeatPickerDays2").performClick()
        assertEquals(LocalTime.of(19, 0), state.items.single().cadence?.time)
    }

    @Test fun weekdayPickerOffersSevenWeekdaysAndCloses() {
        open("gym every 2 weeks on Mon", ItemType.Routine, ChipKind.Weekday)
        compose.onAllNodes(tagStartsWith("chipPickerWeekday")).assertCountEquals(7)
        compose.onNodeWithTag("chipPickerWeekdayFRIDAY").performClick()
        assertEquals("gym every 2 weeks on Fri", state.items.single().title)
        assertNull(state.chipPicker)
    }
}

private fun tagStartsWith(prefix: String) =
    SemanticsMatcher("tag starts with $prefix") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true }
