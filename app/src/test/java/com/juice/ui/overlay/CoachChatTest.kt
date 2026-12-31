package com.juice.ui.overlay

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.platform.testTag
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.juice.RegisterComposeActivity
import com.juice.coach.CoachClient
import com.juice.coach.CoachConversation
import com.juice.core.character.Characters
import com.juice.core.character.Expression
import com.juice.core.intake.ItemType
import com.juice.core.model.Item
import com.juice.core.model.ItemStatus
import com.juice.core.routine.Cadence
import com.juice.data.CharacterRepository
import com.juice.data.CharacterStore
import com.juice.data.ChatMessage
import com.juice.data.ConversationStore
import com.juice.data.ItemRepository
import com.juice.data.JuiceDatabase
import com.juice.data.MemoryStore
import com.juice.feedback.Feedback
import com.juice.feedback.FeedbackEvent
import java.io.File
import java.time.DayOfWeek
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class CoachChatTest {
    val compose = createComposeRule()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(RegisterComposeActivity()).around(compose)

    private val jim = Characters.Jim
    private val server = MockWebServer().apply { start() }
    private val dir = kotlin.io.path.createTempDirectory("coach-chat-").toFile()
    private lateinit var db: JuiceDatabase
    private lateinit var repository: ItemRepository
    private lateinit var characters: CharacterRepository
    private lateinit var state: OverlayShellState
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, JuiceDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        repository = ItemRepository(db.itemDao())
        characters = CharacterRepository(CharacterStore(context.getSharedPreferences("chat-test", Context.MODE_PRIVATE)), repository)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        server.shutdown()
        dir.deleteRecursively()
    }

    private val meet = Item("meet-jim", ItemType.Task, "Meet Coach Humble Jumble Jim", characterId = "jim")
    private val checkIn = Item("checkin-jim", ItemType.Task, "Check in with Coach Humble Jumble Jim", characterId = "jim")

    private fun reply(content: String) {
        val escaped = content.replace("\\", "\\\\").replace("\"", "\\\"")
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"$escaped"}}]}"""))
    }

    private fun show(card: Item, onDeviceOnly: Boolean = false) {
        runBlocking { repository.save(card) }
        val coachTasks = { runBlocking { repository.byCharacter("jim").filter { it.type == ItemType.Routine } } }
        state = OverlayShellState(
            repository, scope, listOf(card),
            characters = characters,
            coachChatFor = { id, onFailed, onConfirmed ->
                val conversation = CoachConversation(
                    jim, CoachClient("key", server.url("/").toString().trimEnd('/')),
                    ConversationStore(File(dir, "conversations.json")), MemoryStore(File(dir, "memory.json")), { onDeviceOnly }, coachTasks,
                )
                CoachChatState(jim, conversation, characters, scope, coachTasks, onFailed, onConfirmed)
            },
        )
        val effects = OverlayEffects()
        compose.setContent { OverlayShell(state, effects = effects) }
        compose.waitForIdle()
        compose.runOnIdle { state.complete(card) }
    }

    /** Waits for [done], letting the main looper run between looks so launched work gets its turn. */
    private fun waitFor(done: () -> Boolean) = compose.waitUntil(5_000) { compose.waitForIdle(); done() }

    private fun waitForText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun routines() = runBlocking { repository.byCharacter("jim").filter { it.type == ItemType.Routine } }

    private fun propose(vararg tasks: String) {
        reply("Ready [ready]")
        reply("""{"tasks":[${tasks.joinToString(",")}]}""")
        reply("""{"shared":[],"characters":{}}""")
        compose.onNodeWithTag(TAG_COACH_INPUT).performTextInput("That sounds right")
        compose.onNodeWithTag(TAG_COACH_SEND).performClick()
        waitForText("Proposed regular tasks")
    }

    private fun add(title: String) = """{"action":"add","title":"$title","cadence":{"days":"daily"}}"""

    @Test
    fun completingTheMeetCardOpensTheChatWithTheCoachsOpeningLine() {
        show(meet)
        compose.onNodeWithTag(TAG_COACH_CHAT).assertIsDisplayed()
        waitForText(jim.openingLine)
    }

    @Test
    fun theChatReplacesTheMainViewAndClosingItBringsTheMainViewBack() {
        show(meet)
        compose.onNodeWithTag(TAG_COACH_CHAT).assertIsDisplayed()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).assertDoesNotExist()
        compose.onNodeWithTag(TAG_SETTINGS).assertDoesNotExist()
        compose.runOnIdle { state.coachChat!!.cancel() }
        compose.waitForIdle()
        compose.onNodeWithTag(TAG_CAPTURE_FIELD).assertIsDisplayed()
        compose.onNodeWithTag(TAG_SETTINGS).assertIsDisplayed()
    }

    @Test
    fun confirmingTheProposalCreatesRoutineCardsForTheCoachAndRecordsTheConversation() {
        show(meet)
        compose.onNodeWithTag(TAG_COACH_INPUT).performTextInput("I walk a little")
        reply("Sounds good")
        compose.onNodeWithTag(TAG_COACH_SEND).performClick()
        waitForText("Sounds good")
        propose(add("Walk 20 minutes"), add("Stretch"), add("Drink water"))
        compose.onNodeWithTag(TAG_COACH_CONFIRM).performClick()
        waitFor { routines().size == 3 }
        assertEquals(setOf("Walk 20 minutes", "Stretch", "Drink water"), routines().map { it.title }.toSet())
        assertEquals(true, routines().all { it.characterId == "jim" })
        assertNotNull(characters.state("jim").lastConversationAt)
        assertEquals(0, compose.onAllNodesWithTagCount(TAG_COACH_CHAT))
    }

    @Test
    fun theProposalListsAOneOffAsOnceAndARoutineWithItsCadence() {
        show(meet)
        propose("""{"action":"once","title":"Buy running shoes"}""", add("Run"))
        waitForText("Once: Buy running shoes")
        waitForText("Every day: Run")
    }

    @Test
    fun cancellingTheProposalCreatesNothing() {
        show(meet)
        propose(add("Walk 20 minutes"))
        compose.onNodeWithTag(TAG_COACH_CANCEL).performClick()
        compose.waitForIdle()
        assertEquals(emptyList<Item>(), routines())
        assertNull(characters.state("jim").lastConversationAt)
        assertEquals(0, compose.onAllNodesWithTagCount(TAG_COACH_CHAT))
    }

    @Test
    fun onDeviceOnlySendsNothingTellsThePlayerAndKeepsTheCard() {
        show(meet, onDeviceOnly = true)
        waitForText("needs a Groq key")
        waitFor { compose.onAllNodesWithTagCount(TAG_COACH_CHAT) == 0 }
        assertEquals(0, server.requestCount)
        assertEquals(ItemStatus.Active, runBlocking { repository.get("meet-jim")?.status })
        assertEquals(listOf("meet-jim"), state.items.map { it.id })
    }

    @Test
    fun anUnreachableCoachClosesTheChatAndKeepsTheCheckInCard() {
        show(checkIn)
        server.enqueue(MockResponse().setResponseCode(429).setHeader("retry-after", "60"))
        compose.onNodeWithTag(TAG_COACH_INPUT).performTextInput("hello")
        compose.onNodeWithTag(TAG_COACH_SEND).performClick()
        waitForText("${jim.name} could not be reached. Groq's rate limit was hit (429).")
        assertEquals(ItemStatus.Active, runBlocking { repository.get("checkin-jim")?.status })
        assertEquals(listOf("checkin-jim"), state.items.map { it.id })
    }

    @Test
    fun aCheckInProposalRemovingOneTaskAndAddingAnotherUpdatesTheCoachsTasks() {
        val walk = Item("t1", ItemType.Routine, "Walk 20 minutes", characterId = "jim", cadence = Cadence(setOf(DayOfWeek.MONDAY)))
        val swim = Item("t2", ItemType.Routine, "Swim", characterId = "jim", cadence = Cadence(setOf(DayOfWeek.FRIDAY)))
        runBlocking { repository.save(walk); repository.save(swim) }
        show(checkIn)
        propose("""{"action":"remove","id":"t2"}""", add("Yoga"))
        waitForText("Remove: Swim")
        compose.onNodeWithTag(TAG_COACH_CONFIRM).performClick()
        waitFor { routines().map { it.title }.toSet() == setOf("Walk 20 minutes", "Yoga") }
        assertNull(runBlocking { repository.get("t2") })
    }

    private fun chat(onFailed: () -> Unit): CoachChatState {
        val conversation = CoachConversation(
            jim, CoachClient("key", server.url("/").toString().trimEnd('/')),
            ConversationStore(File(dir, "conversations.json")), MemoryStore(File(dir, "memory.json")), { false }, { emptyList() },
        )
        return CoachChatState(jim, conversation, characters, scope, onFailed = onFailed)
    }

    private fun sendAndWait(chat: CoachChatState, content: String, text: String = "hi") {
        reply(content)
        chat.send(text)
        waitFor { !chat.busy }
    }

    @Test
    fun aTaggedReplySetsTheExpressionAndLosesTheTag() {
        val chat = chat {}
        assertEquals(Expression.NEUTRAL, chat.expression)
        sendAndWait(chat, "[happy] Nice work")
        assertEquals(Expression.HAPPY, chat.expression)
        assertEquals("Nice work", chat.messages.last().text)
        assertEquals(Expression.HAPPY, chat.messages.last().expression)
    }

    @Test
    fun theChatKeepsPlayerAndCoachLinesInOrderWithTheirSides() {
        val chat = chat {}
        sendAndWait(chat, "[happy] Nice work")
        assertEquals(listOf("hi", "Nice work"), chat.messages.map { it.text })
        assertEquals(listOf(false, true), chat.messages.map { it.fromCoach })
    }

    @Test
    fun anUnknownTagFallsBackToNeutralAndKeepsTheFullText() {
        val chat = chat {}
        sendAndWait(chat, "[happy] Nice")
        sendAndWait(chat, "[confused] Huh")
        assertEquals(Expression.NEUTRAL, chat.expression)
        assertEquals("[confused] Huh", chat.messages.last().text)
    }

    @Test
    fun anErrorLeavesTheExpressionUnchanged() {
        val chat = chat {}
        sendAndWait(chat, "[happy] Nice")
        server.enqueue(MockResponse().setResponseCode(401))
        chat.send("again")
        waitFor { !chat.busy }
        assertEquals(Expression.HAPPY, chat.expression)
    }

    @Test
    fun aReopenedChatStartsWithTheSavedExpression() {
        ConversationStore(File(dir, "conversations.json")).save(
            jim.id, listOf(ChatMessage("user", "hi"), ChatMessage("assistant", "Grr", Expression.STERN)),
        )
        assertEquals(Expression.STERN, chat {}.expression)
    }

    @Test
    fun theProposalReplyShowsItsExpression() {
        val chat = chat {}
        sendAndWait(chat, "[happy] Nice")
        reply("[angry] Ready [ready]")
        reply("""{"tasks":[${add("Walk")}]}""")
        reply("""{"shared":[],"characters":{}}""")
        chat.send("go")
        waitFor { chat.proposal != null }
        assertEquals(Expression.STERN, chat.expression)
    }

    @Test
    fun theChatHasSendButNoFinish() {
        compose.setContent { CoachChat(chat {}, Hud()) }
        compose.onNodeWithTag(TAG_COACH_INPUT).assertIsDisplayed()
        compose.onNodeWithTag(TAG_COACH_SEND).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTagCount("coach_finish"))
    }

    @Test
    fun aReadyReplyShowsTheProposalWithConfirmAndCancel() {
        val chat = chat {}
        compose.setContent { CoachChat(chat, Hud()) }
        reply("Ready [ready]")
        reply("""{"tasks":[${add("Walk")}]}""")
        reply("""{"shared":[],"characters":{}}""")
        compose.onNodeWithTag(TAG_COACH_INPUT).performTextInput("go")
        compose.onNodeWithTag(TAG_COACH_SEND).performClick()
        waitFor { chat.proposal != null }
        compose.onNodeWithTag(TAG_COACH_CONFIRM).assertIsDisplayed()
        compose.onNodeWithTag(TAG_COACH_CANCEL).assertIsDisplayed()
    }

    @Test
    fun aRejectedProposalShowsTheNoticeAndKeepsTheInput() {
        val chat = chat {}
        compose.setContent { CoachChat(chat, Hud()) }
        reply("Ready [ready]")
        reply("""{"nope":1}""")
        compose.onNodeWithTag(TAG_COACH_INPUT).performTextInput("go")
        compose.onNodeWithTag(TAG_COACH_SEND).performClick()
        waitFor { chat.proposalRejected }
        waitForText("Tell me more")
        compose.onNodeWithTag(TAG_COACH_INPUT).assertIsDisplayed()
        compose.onNodeWithTag(TAG_COACH_SEND).assertIsDisplayed()
        assertNull(chat.proposal)
    }

    @Test
    fun theHeaderShowsTheCoachsFaceAndName() {
        val chat = chat {}
        compose.setContent { CoachChat(chat, Hud()) }
        compose.onNodeWithTag(TAG_COACH_FACE).assertIsDisplayed()
        waitForText(jim.name)
    }

    @Test
    fun theNutritionistsChatOpensWithHerOwnLine() {
        val nora = Characters.Nutritionist
        val conversation = CoachConversation(
            nora, CoachClient("key", server.url("/").toString().trimEnd('/')),
            ConversationStore(File(dir, "conversations.json")), MemoryStore(File(dir, "memory.json")), { false }, { emptyList() },
        )
        val chat = CoachChatState(nora, conversation, characters, scope)
        compose.setContent { CoachChat(chat, Hud()) }
        waitForText(nora.openingLine)
    }

    @Test
    fun aNewReplyTypesOutWithAMutterPerLetterAtTheCharactersPitch() {
        val rates = mutableListOf<Float>()
        val feedback = object : Feedback {
            override fun play(event: FeedbackEvent, boosted: Boolean) {}
            override fun mutter(rate: Float) { rates += rate }
        }
        val conversation = CoachConversation(
            jim, CoachClient("key", server.url("/").toString().trimEnd('/')),
            ConversationStore(File(dir, "conversations.json")), MemoryStore(File(dir, "memory.json")), { false }, { emptyList() },
        )
        val chat = CoachChatState(jim, conversation, characters, scope, feedback = feedback)
        compose.setContent { CoachChat(chat, Hud()) }
        sendAndWait(chat, "Hey")
        waitForText("Hey")
        waitFor { rates.size == 3 }
        assertEquals(listOf(jim.mutterPitch, jim.mutterPitch, jim.mutterPitch), rates)
    }

    @Test
    fun historyShowsTheWholeConversationAndCloses() {
        val chat = chat {}
        compose.setContent { CoachChat(chat, Hud()) }
        sendAndWait(chat, "[happy] First reply", text = "my first message")
        sendAndWait(chat, "[stern] Second reply", text = "my second message")
        waitForText("Second reply")
        compose.onNodeWithTag(TAG_COACH_HISTORY).assertDoesNotExist()
        compose.onNodeWithTag(TAG_COACH_HISTORY_BUTTON).performClick()
        compose.onNodeWithTag(TAG_COACH_HISTORY).assertIsDisplayed()
        listOf(jim.openingLine, "my first message", "First reply", "my second message").forEach { waitForText(it) }
        compose.onNodeWithContentDescription("Close history").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(TAG_COACH_HISTORY).assertDoesNotExist()
    }

    @Test
    fun theBoxShowsOnlyTheLatestLine() {
        val chat = chat {}
        compose.setContent { CoachChat(chat, Hud()) }
        sendAndWait(chat, "[happy] First reply")
        sendAndWait(chat, "[sad] Second reply")
        waitForText("Second reply")
        assertEquals(0, compose.onAllNodes(hasText("First reply", substring = true)).fetchSemanticsNodes().size)
        assertEquals(Expression.SAD, chat.expression)
    }

    @Test
    fun cancellingCallsOnFailedWithoutANotice() {
        var failed = 0
        val chat = chat { failed++ }
        chat.cancel()
        assertEquals(1, failed)
        assertEquals(false, chat.open)
        assertNull(chat.notice)
    }

    @Test
    fun confirmingDoesNotCallOnFailed() {
        var failed = 0
        show(meet)
        propose(add("Walk 20 minutes"))
        val chat = chat { failed++ }
        chat.confirm()
        assertEquals(0, failed)
    }

    @Test
    fun cancellingAfterAFailureCallsOnFailedOnlyOnce() {
        var failed = 0
        val chat = chat { failed++ }
        chat.start()
        server.enqueue(MockResponse().setResponseCode(401))
        chat.send("hi")
        waitFor { !chat.open }
        chat.cancel()
        assertEquals(1, failed)
    }

    private fun showShort(chat: CoachChatState) {
        compose.setContent { Box(Modifier.width(360.dp).height(360.dp).testTag("short_box")) { CoachChat(chat, Hud(), animate = false) } }
    }

    private fun assertInsideBox(tag: String) {
        compose.onNodeWithTag(tag).assertIsDisplayed()
        val box = compose.onNodeWithTag("short_box").getUnclippedBoundsInRoot()
        val b = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        assertTrue("$tag $b not inside $box", b.top >= box.top && b.bottom <= box.bottom && b.left >= box.left && b.right <= box.right)
    }

    @Test
    fun inAShortChatTheInputAndTheLineStayInsideTheBoxAndTakeTyping() {
        showShort(chat {})
        listOf(TAG_COACH_INPUT, TAG_COACH_SEND, TAG_COACH_LINE).forEach { assertInsideBox(it) }
        assertTrue(compose.onNodeWithTag(TAG_COACH_LINE).getUnclippedBoundsInRoot().let { it.bottom - it.top } > 0.dp)
        compose.onNodeWithTag(TAG_COACH_INPUT).performTextInput("typing")
        compose.onNodeWithTag(TAG_COACH_INPUT).assertTextContains("typing")
        assertEquals(0, compose.onAllNodesWithTagCount(TAG_COACH_HISTORY_BUTTON))
    }

    @Test
    fun inAShortChatTheProposalButtonsStayInsideTheBox() {
        val chat = chat {}
        showShort(chat)
        reply("Ready [ready]")
        reply("""{"tasks":[${add("Walk")}]}""")
        reply("""{"shared":[],"characters":{}}""")
        compose.onNodeWithTag(TAG_COACH_INPUT).performTextInput("go")
        compose.onNodeWithTag(TAG_COACH_SEND).performClick()
        waitFor { chat.proposal != null }
        listOf(TAG_COACH_CONFIRM, TAG_COACH_CANCEL).forEach { assertInsideBox(it) }
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String) =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size

    @Test
    fun aCheckInOpensWithTheCoachsWordsAndHistoryKeepsTheLastChat() {
        ConversationStore(File(dir, "conversations.json")).save(jim.id, listOf(ChatMessage("user", "I jog"), ChatMessage("assistant", "Deal", ends = true)))
        val conversation = CoachConversation(
            jim, CoachClient("key", server.url("/").toString().trimEnd('/')),
            ConversationStore(File(dir, "conversations.json")), MemoryStore(File(dir, "memory.json")), { false }, { emptyList() },
            lastConversationAt = java.time.Instant.parse("2026-01-01T00:00:00Z"),
        )
        val chat = CoachChatState(jim, conversation, characters, scope)
        reply("[happy] Look at you go")
        compose.setContent { CoachChat(chat, Hud(), animate = false, contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp)) }
        chat.start()
        waitFor { !chat.busy }
        waitForText("Look at you go")
        assertEquals(0, compose.onAllNodes(hasText(jim.openingLine)).fetchSemanticsNodes().size)
        compose.onNodeWithTag(TAG_COACH_HISTORY_BUTTON).performClick()
        listOf("I jog", "Deal").forEach { waitForText(it) }
        val whole = compose.onNodeWithTag(TAG_COACH_CHAT).getUnclippedBoundsInRoot()
        assertEquals(whole, compose.onNodeWithTag(TAG_COACH_HISTORY_SCRIM).getUnclippedBoundsInRoot())
        // The sheet's own padding (16 at the sides, 20 below) is all that is between its content and the edges.
        val sheet = compose.onNodeWithTag(TAG_COACH_HISTORY).getUnclippedBoundsInRoot()
        assertEquals(listOf(whole.left + 16.dp, whole.right - 16.dp, whole.bottom - 20.dp), listOf(sheet.left, sheet.right, sheet.bottom))
    }
}
