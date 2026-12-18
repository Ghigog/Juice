package com.juice.ui.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.juice.RegisterComposeActivity
import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.click
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.room.Room
import com.juice.core.intake.ChipKind
import com.juice.core.intake.ItemType
import com.juice.core.intake.RulesFallback
import com.juice.core.intake.reminderFor
import com.juice.core.model.Item
import com.juice.core.model.ItemStatus
import com.juice.core.model.Step
import com.juice.core.routine.Cadence
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import com.juice.data.ItemRepository
import com.juice.data.JuiceDatabase
import com.juice.settings.JuiceSettings
import com.juice.ui.Tier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.test.onRoot

private val TODAY = LocalDate.of(2026, 10, 28)
private val CLOCK = Clock.fixed(Instant.parse("2026-10-28T12:00:00Z"), ZoneOffset.UTC)

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class OverlayShellTest {
    val compose = createComposeRule()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(RegisterComposeActivity()).around(compose)

    private lateinit var db: JuiceDatabase
    private lateinit var repository: ItemRepository
    private lateinit var state: OverlayShellState
    private val writingBack = WritingBack()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, JuiceDatabase::class.java)
            // Run queries where they are called, so a save has finished before the test looks.
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        repository = ItemRepository(db.itemDao())
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun show(
        vararg items: Item,
        hud: Hud = Hud(),
        actions: OverlayActions = OverlayActions(),
        reduceMotion: Boolean = true,
        onRevealProgress: (Float) -> Unit = {},
        sliceShown: () -> Boolean = { true },
        reservoir: @Composable (Modifier) -> Unit = { PlainReservoir(hud, it) },
    ) {
        state = OverlayShellState(repository, scope, items.toList(), today = TODAY, clock = CLOCK)
        // The clock only moves when a test moves it, so the 10 second undo window holds until then.
        compose.mainClock.autoAdvance = false
        compose.setContent { OverlayShell(state, clock = CLOCK, settings = JuiceSettings(reduceMotion = reduceMotion), hud = hud, actions = actions, writingBack = writingBack, onRevealProgress = onRevealProgress, sliceShown = sliceShown(), reservoir = reservoir) }
        idle()
    }

    private fun juiceBoxTop() = compose.onNodeWithTag(TAG_JUICE_BOX).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun withMotionOnTheContentRisesInAfterTheReveal() {
        show(Item("a", ItemType.Task, "Call Sam"), reduceMotion = false)
        val beforeEntrance = juiceBoxTop()
        compose.mainClock.advanceTimeBy(REVEAL_MILLIS.toLong() + ENTRANCE_TOTAL_MILLIS + 100)
        compose.waitForIdle()
        assertTrue(beforeEntrance > juiceBoxTop())
    }

    @Test
    fun withMotionOnTheRevealReportsRisingProgressFromZeroToOne() {
        val reported = mutableListOf<Float>()
        show(Item("a", ItemType.Task, "Call Sam"), reduceMotion = false, onRevealProgress = { reported += it })
        compose.mainClock.advanceTimeBy(REVEAL_MILLIS.toLong() + 100)
        compose.waitForIdle()
        assertEquals(0f, reported.first(), 0.001f)
        assertEquals(1f, reported.last(), 0.001f)
        assertTrue(reported.size > 2)
        assertEquals(reported.sorted(), reported)
    }

    private fun backdropState() = compose.onNodeWithTag(TAG_BACKDROP_SLICE).fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    @Test
    fun theBackdropSliceFollowsTheHostNotTheReveal() {
        var shown by mutableStateOf(false)
        show(Item("a", ItemType.Task, "Call Sam"), reduceMotion = false, sliceShown = { shown })
        assertEquals(BACKDROP_HIDDEN, backdropState())
        shown = true
        compose.mainClock.advanceTimeBy(16)
        compose.waitForIdle()
        // Shown while the reveal is still growing.
        assertEquals(BACKDROP_SHOWN, backdropState())
        shown = false
        compose.mainClock.advanceTimeBy(16)
        compose.waitForIdle()
        assertEquals(BACKDROP_HIDDEN, backdropState())
    }

    @Test
    fun theBackdropSliceHasNoBlurEffectOfItsOwn() {
        show(Item("a", ItemType.Task, "Call Sam"), reduceMotion = true)
        val modifiers = compose.onNodeWithTag(TAG_BACKDROP_SLICE).fetchSemanticsNode().layoutInfo.getModifierInfo()
        assertTrue(modifiers.none { it.modifier.toString().contains("renderEffect=BlurEffect") })
    }

    @Test
    fun withReducedMotionTheBackdropSliceIsShownAtOnce() {
        show(Item("a", ItemType.Task, "Call Sam"), reduceMotion = true)
        assertEquals(BACKDROP_SHOWN, backdropState())
    }

    @Test
    fun withReducedMotionTheRevealReportsOneAtOnce() {
        val reported = mutableListOf<Float>()
        show(Item("a", ItemType.Task, "Call Sam"), reduceMotion = true, onRevealProgress = { reported += it })
        assertEquals(listOf(1f), reported)
    }

    @Test
    fun theCardsAreClippedRoundAtEveryFrameOfTheEntrance() {
        show(Item("a", ItemType.Task, "Call Sam"), Item("b", ItemType.Task, "Email Lee"), reduceMotion = false)
        val clipped = SemanticsMatcher.keyIsDefined(ClippedShape)
        for (step in listOf(0L, 150L, REVEAL_MILLIS.toLong(), ENTRANCE_TOTAL_MILLIS.toLong())) {
            compose.mainClock.advanceTimeBy(step)
            val cards = compose.onAllNodes(clipped, useUnmergedTree = true)
            cards.assertCountEquals(3)
            cards.fetchSemanticsNodes().forEach { assertTrue(it.config[ClippedShape] is RoundedCornerShape) }
        }
    }

    @Test
    fun withReducedMotionTheContentIsAtRestAtOnce() {
        show(Item("a", ItemType.Task, "Call Sam"), reduceMotion = true)
        val first = juiceBoxTop()
        compose.mainClock.advanceTimeBy(REVEAL_MILLIS.toLong() + ENTRANCE_TOTAL_MILLIS + 100)
        compose.waitForIdle()
        assertEquals(first, juiceBoxTop(), 0.5f)
    }

    @Test
    fun tappingAndDraggingTheCentreCardReportsLiquidTouches() {
        val touches = mutableListOf<LiquidTouch>()
        show(Item("a", ItemType.Task, "Call Sam"), actions = OverlayActions(onLiquidTouch = { touches += it }))
        compose.onNodeWithTag(TAG_CENTRE_CARD).performTouchInput {
            down(Offset(width * 0.2f, height * 0.5f))
            moveTo(Offset(width * 0.8f, height * 0.5f))
            up()
        }
        idle()
        assertEquals(listOf(LiquidTouchPhase.DOWN, LiquidTouchPhase.MOVE, LiquidTouchPhase.UP), touches.map { it.phase }.distinct())
        assertEquals(touches.first().size.width * 0.2f, touches.first().position.x, 1f)
        assertTrue(touches.first { it.phase == LiquidTouchPhase.MOVE }.position.x > touches.first().position.x)
    }

    @Test
    fun drawingStillCompletesAndDismissesWhileLiquidTouchesAreReported() {
        val item = Item("a", ItemType.Task, "Call Sam")
        runBlocking { repository.save(item) }
        show(item, actions = OverlayActions(onLiquidTouch = {}))
        drawCheckmark()
        assertEquals(ItemStatus.Completed, statusOf("a"))
    }

    @Test
    fun aCrossStillDismissesWhileLiquidTouchesAreReported() {
        val item = Item("a", ItemType.Task, "Call Sam")
        runBlocking { repository.save(item) }
        show(item, actions = OverlayActions(onLiquidTouch = {}))
        drawCross()
        assertEquals(ItemStatus.Archived, statusOf("a"))
    }

    @Test
    fun aRoutineCardShowsItsTypeAndCadence() {
        show(Item("r", ItemType.Routine, "Water plants", cadence = Cadence(setOf(DayOfWeek.SUNDAY))))
        compose.onAllNodesWithText("Every Sun").onFirst().assertIsDisplayed()
        compose.onAllNodesWithText("Routine", ignoreCase = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun theRoutinesButtonListsARoutineNotDueTodayAndBackReturns() {
        val later = Item(
            "l", ItemType.Routine, "Stretch",
            cadence = Cadence(setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY)), nextDueOn = TODAY.plusDays(3),
        )
        runBlocking { repository.save(later) }
        show()
        compose.onAllNodesWithTag(TAG_ROUTINES_SCREEN).assertCountEquals(0)
        compose.onNodeWithTag(TAG_ROUTINES).performClick()
        idle()
        idle()
        compose.onNodeWithTag(TAG_ROUTINES_SCREEN).assertIsDisplayed()
        compose.onAllNodesWithText("Stretch").onFirst().assertIsDisplayed()

        var closedOverlay = false
        compose.runOnIdle { writingBack.back { closedOverlay = true } }
        idle()
        idle()
        compose.onAllNodesWithTag(TAG_ROUTINES_SCREEN).assertCountEquals(0)
        assertEquals(false, closedOverlay)
    }

    @Test
    fun theRoutinesButtonOpensWhenOneReservoirViewIsHostedByEveryCentreCard() {
        // The service has a single reservoir View; two AndroidViews hosting it at once crash with "already has a parent".
        val shared = android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        show(Item("a", ItemType.Task, "Call Sam"), reservoir = { modifier ->
            androidx.compose.ui.viewinterop.AndroidView(factory = { shared }, modifier = modifier)
        })
        compose.onNodeWithTag(TAG_ROUTINES).performClick()
        idle()
        idle()
        compose.onNodeWithTag(TAG_ROUTINES_SCREEN).assertIsDisplayed()
        compose.onNodeWithTag(TAG_ROUTINES_CLOSE).performClick()
        idle()
        idle()
        compose.onAllNodesWithTag(TAG_ROUTINES_SCREEN).assertCountEquals(0)
    }

    @Test
    fun theCaptureFieldIsHiddenWhileTheRoutinesViewIsOpenAndReturnsAfter() {
        show()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).assertIsDisplayed()
        compose.onNodeWithTag(TAG_ROUTINES).performClick()
        idle()
        idle()
        compose.onAllNodesWithTag(TAG_CAPTURE_FIELD).assertCountEquals(0)
        compose.onNodeWithTag(TAG_ROUTINES_CLOSE).performClick()
        idle()
        idle()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).assertIsDisplayed()
    }

    @Test
    fun theRoutinesButtonWithNoRoutinesShowsTheEmptyMessage() {
        show()
        compose.onNodeWithTag(TAG_ROUTINES).performClick()
        idle()
        idle()
        compose.onNodeWithTag(TAG_ROUTINES_SCREEN).assertIsDisplayed()
        compose.onNodeWithTag(TAG_ROUTINES_EMPTY).assertIsDisplayed()
    }

    @Test
    fun reopeningTheRoutinesViewShowsEachRoutineOnce() {
        runBlocking {
            repository.save(Item("a", ItemType.Routine, "Stretch", cadence = Cadence(setOf(DayOfWeek.TUESDAY)), nextDueOn = TODAY.plusDays(3)))
        }
        show()
        repeat(2) {
            compose.onNodeWithTag(TAG_ROUTINES).performClick()
            idle()
            idle()
            compose.onNodeWithTag(TAG_ROUTINES_SCREEN).assertIsDisplayed()
            assertEquals(listOf("a"), state.routines.items.map { it.id })
            compose.onNodeWithTag(TAG_ROUTINES_CLOSE).performClick()
            idle()
            idle()
            compose.onAllNodesWithTag(TAG_ROUTINES_SCREEN).assertCountEquals(0)
        }
    }

    private fun idle() {
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
    }

    private fun statusOf(id: String) = runBlocking { repository.get(id)?.status }

    /** Lets the stroke pause and the card's fly-off run, so the drawing has been acted on. */
    private fun settle() {
        compose.mainClock.advanceTimeBy(STROKE_PAUSE_MILLIS + FLY_MILLIS + 200L)
        idle()
    }

    private fun drawCheckmark() {
        compose.onNodeWithTag(TAG_CENTRE_CARD).performTouchInput {
            down(Offset(width * 0.2f, height * 0.5f))
            moveTo(Offset(width * 0.4f, height * 0.7f))
            moveTo(Offset(width * 0.8f, height * 0.3f))
            up()
        }
        settle()
    }

    /** Two strokes, as people draw an X. */
    private fun drawCross() {
        compose.onNodeWithTag(TAG_CENTRE_CARD).performTouchInput {
            down(Offset(width * 0.2f, height * 0.2f))
            moveTo(Offset(width * 0.8f, height * 0.8f))
            up()
            down(Offset(width * 0.8f, height * 0.2f))
            moveTo(Offset(width * 0.2f, height * 0.8f))
            up()
        }
        settle()
    }

    @Test
    fun reservoirIsBehindTheCentreCard() {
        show(Item("a", ItemType.Task, "Call Sam"))
        compose.onNodeWithTag(TAG_RESERVOIR, useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasTestTag(TAG_RESERVOIR) and hasAnyAncestor(hasTestTag(TAG_CENTRE_CARD)), useUnmergedTree = true).assertExists()
    }

    @Test
    fun emptyCardStillShowsTheReservoir() {
        show()
        compose.onNode(hasTestTag(TAG_RESERVOIR) and hasAnyAncestor(hasTestTag(TAG_CENTRE_CARD)), useUnmergedTree = true).assertExists()
    }

    @Test
    fun multiplierBadgeSharesALineWithTheHydrationLabel() {
        show(hud = Hud(multiplier = 1.5))
        compose.onNodeWithTag(TAG_MULTIPLIER).assertIsDisplayed()
        val badge = compose.onNodeWithTag(TAG_MULTIPLIER).fetchSemanticsNode().boundsInRoot
        val label = compose.onNodeWithTag(TAG_HYDRATION).fetchSemanticsNode().boundsInRoot
        assertEquals(label.center.y, badge.center.y, 2f)
        assertTrue(badge.left >= label.right)
        compose.onNode(hasText("1.5x") and hasAnyAncestor(hasTestTag(TAG_MULTIPLIER)), useUnmergedTree = true).assertExists()
    }

    @Test
    fun hydrationLabelShowsTierAndPercent() {
        show(hud = Hud(fill = 0.37f, tier = Tier.HYDRATED))
        compose.onNodeWithTag(TAG_HYDRATION).assertTextEquals("HYDRATED: 37%")
    }

    @Test
    fun juiceBoxFillsTheContentWidthWithNoCards() {
        show()
        val box = compose.onNodeWithTag(TAG_JUICE_BOX).fetchSemanticsNode().boundsInRoot
        val label = compose.onNodeWithTag(TAG_HYDRATION).fetchSemanticsNode().boundsInRoot
        assertEquals(label.left, box.left, 0.5f)
        assertTrue(label.bottom <= box.top + 0.5f)
        // Content has 14dp padding each side, so the box starts at the padding and nothing sits before it.
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertEquals(root.width - 2 * box.left, box.width, 0.5f)
    }

    @Test
    fun hydrationLabelAlignsToJuiceBoxWithCards() {
        show(Item("a", ItemType.Task, "Call Sam"))
        val box = compose.onNodeWithTag(TAG_JUICE_BOX).fetchSemanticsNode().boundsInRoot
        val label = compose.onNodeWithTag(TAG_HYDRATION).fetchSemanticsNode().boundsInRoot
        assertEquals(box.left, label.left, 0.5f)
        assertTrue(box.left > 14f)
    }

    @Test
    fun capturedTextAppearsAsSavedNote() {
        show()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).performTextInput("Buy milk")
        compose.onNodeWithTag(TAG_ADD).performClick()
        idle()
        compose.onAllNodesWithText("Buy milk").onFirst().assertIsDisplayed()
        idle()
        val saved = runBlocking { repository.active() }
        assertEquals(listOf("Buy milk"), saved.map { it.title })
        assertEquals(ItemType.Note, saved.single().type)
    }

    @Test
    fun focusingCaptureFieldEntersWritingModeAndSubmitLeavesIt() {
        show(Item("a", ItemType.Task, "Call Sam"))
        compose.onNodeWithTag(TAG_CENTRE_CARD).assertIsDisplayed()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).performClick()
        idle()
        compose.onNodeWithTag(TAG_CENTRE_CARD).assertDoesNotExist()
        compose.onNodeWithTag(TAG_RESERVOIR).assertDoesNotExist()
        compose.onNodeWithTag(TAG_HYDRATION).assertDoesNotExist()
        compose.onNodeWithTag(TAG_ADD).assertIsDisplayed()
        compose.onNodeWithTag(TAG_CLOSE).assertIsDisplayed()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).performTextInput("line one\nline two")
        idle()
        compose.onNodeWithTag(TAG_CENTRE_CARD).assertDoesNotExist()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).assertTextContains("line one\nline two")
        compose.onNodeWithTag(TAG_ADD).performClick()
        idle()
        compose.onNodeWithTag(TAG_CENTRE_CARD).assertIsDisplayed()
        compose.onNodeWithTag(TAG_RESERVOIR).assertIsDisplayed()
        compose.onNodeWithTag(TAG_HYDRATION).assertIsDisplayed()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).assertTextEquals("Enter new note or task…", includeEditableText = false)
    }

    @Test
    fun tappingOutsideTheFieldLeavesWritingModeAndKeepsDraft() {
        show(Item("a", ItemType.Task, "Call Sam"))
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).performTextInput("draft")
        idle()
        compose.onNodeWithTag(TAG_CENTRE_CARD).assertDoesNotExist()
        compose.onRoot().performTouchInput { click(Offset(width / 2f, 40f)) }
        idle()
        compose.onNodeWithTag(TAG_CENTRE_CARD).assertIsDisplayed()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).assertTextContains("draft")
    }

    @Test
    fun backLeavesWritingModeAndKeepsDraft() {
        show(Item("a", ItemType.Task, "Call Sam"))
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).performTextInput("draft")
        idle()
        var closed = false
        compose.runOnUiThread { writingBack.back { closed = true } }
        idle()
        assertEquals(false, closed)
        compose.onNodeWithTag(TAG_CENTRE_CARD).assertIsDisplayed()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).assertTextContains("draft")
    }

    @Test
    fun tappingEmptyBackgroundCloses() {
        var closed = 0
        show(Item("a", ItemType.Task, "Call Sam"), actions = OverlayActions(onClose = { closed++ }))
        compose.onNodeWithTag(TAG_CLOSE).performTouchInput { click(Offset(width * 0.5f, height - 2f)) }
        idle()
        assertEquals(1, closed)
    }

    @Test
    fun tappingBackgroundWhileEditingTheTitleSavesItAndKeepsTheOverlayOpen() {
        var closed = 0
        val item = Item("a", ItemType.Note, "cal sam")
        runBlocking { repository.save(item) }
        show(item, actions = OverlayActions(onClose = { closed++ }))
        compose.onAllNodesWithText("cal sam").onLast().performTouchInput { click() }
        idle()
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextClearance()
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextInput("Call Sam")
        compose.onNodeWithTag(TAG_CLOSE).performTouchInput { click(Offset(width * 0.5f, height - 2f)) }
        idle()
        assertEquals(0, closed)
        compose.onAllNodesWithTag(TAG_TITLE_FIELD).assertCountEquals(0)
        assertEquals("Call Sam", runBlocking { repository.get("a")?.title })
    }

    private fun threeItems() = arrayOf(
        Item("a", ItemType.Task, "Call Sam"), Item("b", ItemType.Task, "Buy milk"), Item("c", ItemType.Task, "Pay rent"),
    )

    @Test
    fun tappingCarouselPaddingAboveAndBelowTheCardsCloses() {
        var closed = 0
        show(*threeItems(), actions = OverlayActions(onClose = { closed++ }))
        compose.onNodeWithTag(TAG_CAROUSEL).performTouchInput { click(Offset(56.dp.toPx(), 4f)) }
        idle()
        assertEquals(1, closed)
        compose.onNodeWithTag(TAG_CAROUSEL).performTouchInput { click(Offset(56.dp.toPx(), height - 4f)) }
        idle()
        assertEquals(2, closed)
    }

    @Test
    fun tappingTheGapBetweenCarouselCardsKeepsOverlayOpen() {
        var closed = 0
        show(*threeItems(), actions = OverlayActions(onClose = { closed++ }))
        // The focal card is centred, 56dp tall; the gap to the next card is 8dp below it.
        compose.onNodeWithTag(TAG_CAROUSEL).performTouchInput { click(Offset(56.dp.toPx(), height / 2f + 32.dp.toPx())) }
        idle()
        assertEquals(0, closed)
    }

    @Test
    fun gapCheckOnlyCoversTheSpaceBetweenItems() {
        val spans = listOf(10..50, 60..100)
        assertTrue(tapIsInCarouselGap(55f, spans))
        assertEquals(false, tapIsInCarouselGap(30f, spans))
        assertEquals(false, tapIsInCarouselGap(5f, spans))
        assertEquals(false, tapIsInCarouselGap(120f, spans))
        assertEquals(false, tapIsInCarouselGap(5f, emptyList()))
    }

    @Test
    fun tappingACarouselCardKeepsOverlayOpen() {
        var closed = 0
        show(*threeItems(), actions = OverlayActions(onClose = { closed++ }))
        compose.onNodeWithTag(TAG_CAROUSEL).performTouchInput { click(Offset(56.dp.toPx(), height / 2f)) }
        idle()
        assertEquals(0, closed)
    }

    @Test
    fun tappingACardKeepsOverlayOpen() {
        var closed = 0
        show(Item("a", ItemType.Task, "Call Sam"), actions = OverlayActions(onClose = { closed++ }))
        compose.onNodeWithTag(TAG_CENTRE_CARD).performClick()
        idle()
        assertEquals(0, closed)
    }

    @Test
    fun backOutsideWritingModeCloses() {
        show(Item("a", ItemType.Task, "Call Sam"))
        var closed = false
        compose.runOnUiThread { writingBack.back { closed = true } }
        assertEquals(true, closed)
    }

    @Test
    fun blankDraftStaysInWritingMode() {
        show(Item("a", ItemType.Task, "Call Sam"))
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).performTextInput("  ")
        compose.onNodeWithTag(TAG_ADD).performClick()
        idle()
        compose.onNodeWithTag(TAG_CENTRE_CARD).assertDoesNotExist()
        assertEquals(listOf("Call Sam"), state.items.map { it.title })
    }

    @Test
    fun checkmarkCompletesItemAndOffersUndo() {
        show(Item("a", ItemType.Task, "Call Sam"))
        drawCheckmark()
        idle()
        compose.onNodeWithTag(TAG_UNDO).assertIsDisplayed()
        assertEquals(ItemStatus.Completed, statusOf("a"))
    }

    private val list = Item("l", ItemType.List, "Deploy:\n- copy setup.sh\n- run it\n- add secrets")

    @Test
    fun aListShowsItsLinesAsTypedAndNoTaskCount() {
        show(list)
        compose.onNodeWithTag(TAG_CARD_TITLE).assertTextEquals("Deploy:")
        compose.onNodeWithTag(TAG_CARD_BODY, useUnmergedTree = true).assertTextEquals("- copy setup.sh\n- run it\n- add secrets")
        compose.onAllNodesWithText("No deadline.").onFirst().assertIsDisplayed()
    }

    @Test
    fun checkOverTheBodyOfAListCompletesTheCard() {
        runBlocking { repository.save(list) }
        show(list)
        // The check starts over the list lines, in the card's lower-left.
        drawCheckmark()
        idle()
        assertEquals(ItemStatus.Completed, statusOf("l"))
    }

    @Test
    fun oldStepsOnAListAreNotShown() {
        val old = Item("p", ItemType.List, "Chores", steps = listOf(Step("a", "Pack"), Step("b", "Book van")))
        runBlocking { repository.save(old) }
        show(old)
        compose.onNodeWithTag(TAG_CARD_BODY, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag(TAG_CARD_TITLE, useUnmergedTree = true).assertTextEquals("Chores")
    }

    @Test
    fun crossDismissesAndUndoRestores() {
        val item = Item("a", ItemType.Task, "Call Sam")
        runBlocking { repository.save(item) }
        show(item)
        drawCross()
        idle()
        assertEquals(ItemStatus.Archived, statusOf("a"))
        compose.onNodeWithTag(TAG_UNDO).performClick()
        idle()
        compose.onAllNodesWithText("Call Sam").onFirst().assertIsDisplayed()
        assertEquals(ItemStatus.Active, statusOf("a"))
    }

    @Test
    fun undoDisappearsAfterTenSeconds() {
        val item = Item("a", ItemType.Task, "Call Sam")
        show(item)
        drawCross()
        idle()
        compose.mainClock.advanceTimeBy(OverlayShellState.UNDO_WINDOW_MILLIS + 100)
        compose.onNodeWithTag(TAG_UNDO).assertDoesNotExist()
    }

    @Test
    fun pickingATypeFromThePillMenuChangesTheCardAndSavesIt() {
        val item = Item("a", ItemType.Note, "Call Sam")
        runBlocking { repository.save(item) }
        show(item)
        compose.onNodeWithTag(TAG_TYPE_PILL).performClick()
        // The pill holds a single tap until the double-tap timeout has passed.
        compose.mainClock.advanceTimeBy(1_000)
        idle()
        ItemType.entries.forEach { compose.onNodeWithTag(TAG_TYPE_OPTION_PREFIX + it.name).assertExists() }
        compose.onNodeWithTag(TAG_TYPE_OPTION_PREFIX + "Note").assertIsSelected()
        listOf("Task", "Goal", "Project", "Routine").forEach { compose.onNodeWithTag(TAG_TYPE_OPTION_PREFIX + it).assertIsNotSelected() }
        assertEquals(ItemType.Note, state.items.single().type)
        compose.onNodeWithTag(TAG_TYPE_OPTION_PREFIX + "Goal").performClick()
        idle()
        compose.onNodeWithTag(TAG_TYPE_PILL).assertTextEquals("GOAL")
        assertEquals(ItemType.Goal, state.items.single().type)
        assertEquals(ItemType.Goal, runBlocking { repository.get("a")?.type })
    }

    @Test
    fun editingTheTitleOnTheCardSavesIt() {
        val item = Item("a", ItemType.Note, "cal sam")
        runBlocking { repository.save(item) }
        show(item)
        // The card's copy of the title comes after the carousel's.
        compose.onAllNodesWithText("cal sam").onLast().performTouchInput { click() }
        idle()
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextClearance()
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextInput("Call Sam")
        compose.onNodeWithTag(TAG_TITLE_DONE).performClick()
        idle()
        compose.onAllNodesWithText("Call Sam").onFirst().assertIsDisplayed()
        assertEquals("Call Sam", runBlocking { repository.get("a")?.title })
    }

    @Test
    fun editingTheTitleKeepsEnterForNewLinesAndHidesTheOtherDetails() {
        val item = Item("a", ItemType.Note, "regulars fb:", createdAt = Instant.parse("2026-01-01T00:00:00Z"))
        runBlocking { repository.save(item) }
        show(item)
        compose.onNodeWithTag(TAG_TYPE_PILL).assertExists()
        compose.onAllNodesWithTag(TAG_TITLE_DONE).assertCountEquals(0)
        compose.onAllNodesWithText("regulars fb:").onLast().performTouchInput { click() }
        idle()
        val ime = compose.onNodeWithTag(TAG_TITLE_FIELD).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ImeAction)
        assertEquals(androidx.compose.ui.text.input.ImeAction.Default, ime)
        compose.onAllNodesWithTag(TAG_TYPE_PILL).assertCountEquals(0)
        compose.onAllNodesWithTag(TAG_CREATED_STAMP).assertCountEquals(0)
        compose.onAllNodesWithText("No deadline. Notes are quick catches.").assertCountEquals(0)
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextClearance()
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextInput("regulars fb:\nmilk\neggs")
        compose.onNodeWithTag(TAG_TITLE_DONE).performClick()
        idle()
        compose.onAllNodesWithTag(TAG_TITLE_FIELD).assertCountEquals(0)
        compose.onNodeWithTag(TAG_TYPE_PILL).assertExists()
        assertEquals("regulars fb:\nmilk\neggs", runBlocking { repository.get("a")?.title })
    }

    private fun cardTitle() = compose.onNodeWithTag(TAG_CARD_TITLE)

    /** The words shown as chips in the centre card's title. */
    private fun chipWords(): List<String> {
        val text = cardTitle().fetchSemanticsNode().config[SemanticsProperties.Text].first()
        return text.spanStyles.filter { it.item.background != androidx.compose.ui.graphics.Color.Unspecified }
            .map { text.text.substring(it.start, it.end) }
    }

    private fun tapChip(word: String) {
        val node = cardTitle().fetchSemanticsNode()
        val text = node.config[SemanticsProperties.Text].first().text
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(results)
        val start = text.indexOf(word)
        val at = results.first().getPathForRange(start, start + word.length).getBounds().center
        cardTitle().performTouchInput { click(at) }
        idle()
    }

    @Test
    fun aTaskTitleShowsItsVerbAsAChipAndTheRestPlain() {
        show(Item("a", ItemType.Task, "call the dentist"))
        assertEquals(listOf("call"), chipWords())
    }

    @Test
    fun aNoteTitleHasNoChips() {
        show(Item("a", ItemType.Note, "call the dentist maybe someday"))
        assertEquals(emptyList<String>(), chipWords())
    }

    @Test
    fun aRoutineTitleShowsEveryAndTheWeekdayAsSeparateChips() {
        show(Item("a", ItemType.Routine, "water plants every Friday", cadence = Cadence(setOf(DayOfWeek.FRIDAY))))
        assertEquals(listOf("every", "Friday"), chipWords())
    }

    @Test
    fun tappingTheVerbChipOpensTheTitleEditor() {
        show(Item("a", ItemType.Task, "call the dentist"))
        tapChip("call")
        compose.onNodeWithTag(TAG_TITLE_FIELD).assertIsDisplayed()
    }

    @Test
    fun changingADeadlineSetsTheReminderReminderForGivesForTheNewDate() {
        val title = "take out the trash on Friday"
        val old = Instant.parse("2026-10-30T08:00:00Z")
        val item = Item("a", ItemType.Goal, title, deadline = old, notifyAt = Instant.parse("2026-10-30T07:00:00Z"), notifyText = title)
        runBlocking { repository.save(item) }
        show(item)
        val span = RulesFallback.spansOf(title, ItemType.Goal).single { it.kind == ChipKind.Deadline }
        val day = LocalDate.of(2026, 12, 12)
        state.setDeadlineDay(item, span, day)
        idle()
        val saved = runBlocking { repository.get("a")!! }
        val zone = java.time.ZoneId.systemDefault()
        val deadline = checkNotNull(saved.deadline).atZone(zone)
        assertEquals(day, deadline.toLocalDate())
        val expected = reminderFor(deadline, CLOCK.instant().atZone(zone), hasTime = false, type = saved.type)?.toInstant()
        assertEquals(expected, saved.notifyAt)
        assertEquals(saved.title, saved.notifyText)
    }

    @Test
    fun tappingTheDeadlineChipAndPickingADayRewritesIt() {
        show(Item("a", ItemType.Goal, "take out the trash on Tuesday"))
        tapChip("Tuesday")
        compose.onNodeWithTag("chipPickerDay${(DayOfWeek.THURSDAY.value - TODAY.dayOfWeek.value + 7) % 7}").performClick()
        idle()
        assertEquals(listOf("Thursday"), chipWords())
    }

    @Test
    fun tappingAChipOpensThePickerInTheShellAndBackClosesItFirst() {
        var closed = 0
        show(Item("a", ItemType.Goal, "Call mum Tuesday"), actions = OverlayActions(onClose = { closed++ }))
        tapChip("Tuesday")
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.onNodeWithTag("chipPickerDay0").assertIsDisplayed()
        writingBack.back { closed++ }
        idle()
        compose.onAllNodesWithTag("chipPickerDay0").assertCountEquals(0)
        assertEquals(0, closed)
        assertEquals(listOf("Tuesday"), chipWords())
        writingBack.back { closed++ }
        assertEquals(1, closed)
    }

    private val bins = Item(
        "bins", ItemType.Routine, "Take out the trash every Tuesday, Thursday and Sunday",
        cadence = Cadence(setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SUNDAY)), nextDueOn = TODAY.plusDays(1),
    )

    /** Saves [bins] (due tomorrow, so only in the Routines view) and opens the Routines view on it. */
    private fun showBinsInTheRoutinesView() {
        runBlocking { repository.save(bins) }
        show()
        compose.onNodeWithTag(TAG_ROUTINES).performClick()
        idle()
        idle()
        compose.onNodeWithTag(TAG_ROUTINES_SCREEN).assertIsDisplayed()
    }

    @Test
    fun inTheRoutinesViewTappingTheThursdayChipOpensItsPickerAndPickingADayRewritesIt() {
        showBinsInTheRoutinesView()
        tapChip("Thursday")
        compose.onNodeWithTag("chipPickerWeekday${DayOfWeek.MONDAY.name}").performClick()
        idle()
        val saved = runBlocking { repository.get("bins")!! }
        assertEquals("Take out the trash every Tuesday, Monday and Sunday", saved.title)
        assertEquals(setOf(DayOfWeek.TUESDAY, DayOfWeek.MONDAY, DayOfWeek.SUNDAY), saved.cadence?.days)
        compose.onNodeWithTag(TAG_ROUTINES_SCREEN).assertIsDisplayed()
    }

    @Test
    fun inTheRoutinesViewBackClosesAnOpenPickerBeforeTheView() {
        showBinsInTheRoutinesView()
        tapChip("Thursday")
        compose.onNodeWithTag("chipPickerWeekday${DayOfWeek.MONDAY.name}").assertIsDisplayed()
        writingBack.back { }
        idle()
        compose.onAllNodesWithTag("chipPickerWeekday${DayOfWeek.MONDAY.name}").assertCountEquals(0)
        compose.onNodeWithTag(TAG_ROUTINES_SCREEN).assertIsDisplayed()
    }

    @Test
    fun inTheRoutinesViewTheTitleEditorSavesTheEdit() {
        showBinsInTheRoutinesView()
        // Robolectric lays text out too narrow to aim a tap at one word, so the edit is started as a tap on the title starts it.
        compose.runOnIdle { state.routines.beginTitleEdit(bins) }
        idle()
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextClearance()
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextInput("Take out the trash every Tuesday, Thursday and Sunday at 7pm")
        compose.onNodeWithTag(TAG_TITLE_DONE).performClick()
        idle()
        val saved = runBlocking { repository.get("bins")!! }
        assertEquals(java.time.LocalTime.of(19, 0), saved.cadence?.time)
        assertEquals(setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SUNDAY), saved.cadence?.days)
    }

    @Test
    fun inTheRoutinesViewTappingTheReminderLineOpensTheTimePicker() {
        showBinsInTheRoutinesView()
        compose.onNodeWithTag(TAG_REMINDER_LINE).performClick()
        idle()
        compose.onNodeWithTag("timePicker19").performClick()
        idle()
        assertEquals(java.time.LocalTime.of(19, 0), runBlocking { repository.get("bins")!! }.cadence?.time)
    }

    @Test
    fun inTheRoutinesViewTheRepeatLineSetsATimeThatTheReminderFollows() {
        showBinsInTheRoutinesView()
        compose.onNodeWithTag("cadenceLine").performClick()
        idle()
        compose.onNodeWithTag(TAG_REPEAT_PICKER_TIME).performClick()
        idle()
        compose.onNodeWithTag("timePicker19").performClick()
        idle()
        val saved = runBlocking { repository.get("bins")!! }
        assertEquals(java.time.LocalTime.of(19, 0), saved.cadence?.time)
        assertEquals(setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SUNDAY), saved.cadence?.days)
        assertEquals(TODAY.plusDays(1), saved.nextDueOn)
        assertEquals(Instant.parse("2026-10-29T19:00:00Z"), saved.deadline)
        compose.onAllNodesWithTag("timePicker19").assertCountEquals(0)
    }

    @Test
    fun tappingTheTitleOutsideAChipStillEditsIt() {
        show(Item("a", ItemType.Task, "call the dentist"))
        tapChip("dentist")
        compose.onNodeWithTag(TAG_TITLE_FIELD).assertIsDisplayed()
    }

    @Test
    fun tappingTheTitleOnTheCardEditsIt() {
        val item = Item("a", ItemType.Note, "cal sam")
        runBlocking { repository.save(item) }
        show(item)
        compose.onAllNodesWithText("cal sam").onLast().performTouchInput { click() }
        idle()
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextClearance()
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextInput("Call Sam")
        compose.onNodeWithTag(TAG_TITLE_DONE).performClick()
        idle()
        compose.onAllNodesWithText("Call Sam").onFirst().assertIsDisplayed()
        assertEquals("Call Sam", runBlocking { repository.get("a")?.title })
    }

    @Test
    fun captureFieldIsHiddenWhileTheTitleIsEdited() {
        val item = Item("a", ItemType.Note, "cal sam")
        runBlocking { repository.save(item) }
        show(item)
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).assertExists()
        compose.onAllNodesWithText("cal sam").onLast().performTouchInput { click() }
        idle()
        compose.onAllNodesWithTag(TAG_CAPTURE_FIELD).assertCountEquals(0)
        compose.onNodeWithTag(TAG_TITLE_DONE).performClick()
        idle()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).assertExists()
    }

    @Test
    fun editingATitleHidesTheCarouselAndConfirmingBringsItBackWithTheSameNoteCentred() {
        val items = arrayOf(Item("a", ItemType.Note, "cal sam"), Item("b", ItemType.Note, "Buy milk"), Item("c", ItemType.Note, "Pay rent"))
        items.forEach { runBlocking { repository.save(it) } }
        show(*items)
        val carouselWidth = { compose.onNodeWithTag(TAG_CAROUSEL).fetchSemanticsNode().boundsInRoot.width }
        assertTrue(carouselWidth() > 0f)
        compose.onAllNodesWithText("cal sam").onLast().performTouchInput { click() }
        idle()
        assertEquals(0f, carouselWidth())
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextClearance()
        compose.onNodeWithTag(TAG_TITLE_FIELD).performTextInput("Call Sam")
        compose.onNodeWithTag(TAG_TITLE_DONE).performClick()
        idle()
        assertTrue(carouselWidth() > 0f)
        compose.onNodeWithTag(TAG_CENTRE_CARD).assertIsDisplayed()
        assertEquals("Call Sam", state.items.first().title)
        compose.onAllNodesWithText("Call Sam").onLast().assertIsDisplayed()
        compose.onAllNodesWithText("Buy milk").onFirst().assertIsDisplayed()
    }

    @Test
    fun draggingFromTheTitleDoesNotEditIt() {
        val item = Item("a", ItemType.Note, "cal sam")
        runBlocking { repository.save(item) }
        show(item)
        compose.onAllNodesWithText("cal sam").onLast().performTouchInput {
            down(center)
            moveBy(Offset(0f, 150f))
            up()
        }
        idle()
        compose.onAllNodesWithTag(TAG_TITLE_FIELD).assertCountEquals(0)
    }

    @Test
    fun drawingACheckWhileNothingIsHeldStillCompletes() {
        show(Item("a", ItemType.Task, "A"), Item("b", ItemType.Task, "B"))
        drawCheckmark()
        assertEquals(ItemStatus.Completed, statusOf("a"))
        assertEquals(null, state.held)
    }

    @Test
    fun groundIsLighterThanBeforeInBothModes() {
        assertTrue(overlayGroundAlpha(blurred = true) < 0.55f)
        assertTrue(overlayGroundAlpha(blurred = false) < 0.97f)
        assertTrue(overlayGroundAlpha(blurred = true) < overlayGroundAlpha(blurred = false))
    }

    private val LANDING_MAX_STEPS = 50

    private fun landsNotDueToday(reduceMotion: Boolean) {
        val note = Item("n", ItemType.Note, "water plants every week")
        runBlocking { repository.save(note) }
        show(note, reduceMotion = reduceMotion)
        state.observe()
        val notToday = DayOfWeek.values().first { it != TODAY.dayOfWeek }
        state.land("n", com.juice.core.intake.ParsedItem(ItemType.Routine, "water plants", cadence = Cadence(setOf(notToday))))
        // The repository's emission reaches the state on the main looper, then the shell reacts to it.
        // The main clock is paused here, so waitUntil would never move it: advance it in steps until the landing has reached the shell.
        // Landed once the card has left the carousel and the shell has reacted: the ghost is up, or with reduce motion it is already cleared.
        val reached = {
            state.items.none { it.id == "n" } &&
                if (reduceMotion) state.draining == null
                else compose.onAllNodesWithTag(TAG_DRAIN_GHOST).fetchSemanticsNodes().isNotEmpty()
        }
        var steps = 0
        while (!reached() && steps++ < LANDING_MAX_STEPS) idle()
        assertTrue("the landing never reached the shell", reached())
    }

    @Test
    fun aRoutineNotDueTodayDrainsIntoTheRoutinesButtonThenIsGone() {
        landsNotDueToday(reduceMotion = false)
        compose.onNodeWithTag(TAG_DRAIN_GHOST).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(DRAIN_MILLIS + 200L)
        compose.waitForIdle()
        compose.onAllNodesWithTag(TAG_DRAIN_GHOST).assertCountEquals(0)
        assertEquals(null, state.draining)
    }

    @Test
    fun withReduceMotionARoutineNotDueTodayJustDisappears() {
        landsNotDueToday(reduceMotion = true)
        compose.onAllNodesWithTag(TAG_DRAIN_GHOST).assertCountEquals(0)
        assertEquals(null, state.draining)
    }
}
