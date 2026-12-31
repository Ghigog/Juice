package com.juice.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.juice.core.category.Category
import kotlinx.coroutines.flow.first
import com.juice.core.character.Availability
import com.juice.core.character.CharacterState
import java.io.File
import com.juice.core.character.Characters
import com.juice.core.character.CoachTask
import com.juice.core.character.Pace
import com.juice.core.character.TaskProgress
import com.juice.core.intake.ItemType
import com.juice.core.memory.Memory
import com.juice.core.model.Item
import com.juice.core.model.ItemStatus
import com.juice.core.routine.Cadence
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
class CharacterRepositoryTest {
    private lateinit var db: JuiceDatabase
    private lateinit var items: ItemRepository
    private lateinit var characters: CharacterRepository
    private lateinit var categories: CategoryRepository
    private val jim = Characters.Jim

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, JuiceDatabase::class.java).allowMainThreadQueries().build()
        items = ItemRepository(db.itemDao())
        categories = CategoryRepository(db.categoryDao()) { "c" }
        characters = CharacterRepository(
            CharacterStore(context.getSharedPreferences("characters-test", Context.MODE_PRIVATE)), items, categories = categories,
        )
    }

    @After
    fun tearDown() = db.close()

    private val daily = Cadence(DayOfWeek.entries.toSet())
    private val today = LocalDate.of(2026, 10, 21)

    @Test
    fun migrationSixToSevenKeepsItemsWithNoCharacter() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE items (id TEXT NOT NULL, type TEXT NOT NULL, title TEXT NOT NULL, deadlineMillis INTEGER, " +
                                "status TEXT NOT NULL, editedFields TEXT NOT NULL DEFAULT '', completionCondition TEXT, " +
                                "steps TEXT NOT NULL DEFAULT '[]', position INTEGER NOT NULL DEFAULT 0, cadence TEXT, nextDueOn INTEGER, PRIMARY KEY(id))",
                        )
                        db.execSQL("INSERT INTO items (id, type, title, status) VALUES ('a', 'Task', 'A', 'Active')")
                        db.execSQL("INSERT INTO items (id, type, title, status) VALUES ('b', 'Note', 'B', 'Active')")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        val db = helper.writableDatabase
        JuiceDatabase.addTimesAndCharacterId(Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)).migrate(db)
        db.query("SELECT id, characterId FROM items ORDER BY id").use {
            val rows = generateSequence { if (it.moveToNext()) it.getString(0) to it.isNull(1) else null }.toList()
            assertEquals(listOf("a" to true, "b" to true), rows)
        }
        helper.close()
    }

    @Test
    fun unlockingTwiceLeavesExactlyOneMeetCard() = runBlocking {
        characters.unlockAtLevel(jim, 5)
        characters.unlockAtLevel(jim, 6)
        val cards = items.byCharacter(jim.id)
        assertEquals(listOf("Meet Coach Humble Jumble Jim"), cards.map { it.title })
        assertEquals(ItemType.Task, cards.single().type)
        assertEquals(Availability.MetPending, characters.state(jim.id).availability)
    }

    @Test
    fun belowTheUnlockLevelNothingHappens() = runBlocking {
        characters.unlockAtLevel(jim, 4)
        assertEquals(emptyList(), items.byCharacter(jim.id))
    }

    @Test
    fun disablingKeepsTheCharactersItemsAndStopsNewCards() = runBlocking {
        val other = Item("mine", ItemType.Task, "Mine")
        items.save(other)
        characters.unlockAtLevel(jim, 5)
        characters.createTasks(jim.id, listOf(CoachTask.Add("Walk", daily), CoachTask.Add("Stretch", daily)), today)
        characters.dismiss(jim)
        characters.restore(jim)
        items.save(Item("checkin-jim", ItemType.Task, "Check in", characterId = jim.id))
        // Meet, check-in and chat cards, and the two tasks.
        assertEquals(5, items.byCharacter(jim.id).size)

        characters.disable(jim)
        characters.unlockAtLevel(jim, 9)

        assertEquals(5, items.byCharacter(jim.id).size)
        assertEquals(other.copy(createdAt = items.get("mine")?.createdAt), items.get("mine"))
        assertEquals(true, characters.state(jim.id).disabled)
    }

    @Test
    fun enablingBringsBackADisabledCharacterWithItsItemsAndConversation() = runBlocking {
        val conversations = ConversationStore(File.createTempFile("conv", ".json").also { it.delete() })
        val withChat = CharacterRepository(CharacterStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("enable-test", Context.MODE_PRIVATE)), items, conversations)
        withChat.unlockAtLevel(jim, 5)
        conversations.save(jim.id, listOf(ChatMessage("user", "hi")))
        withChat.disable(jim)
        withChat.enable(jim)
        assertFalse(withChat.state(jim.id).disabled)
        assertEquals(1, items.byCharacter(jim.id).size)
        assertEquals(listOf(ChatMessage("user", "hi")), conversations.load(jim.id))
    }

    @Test
    fun disablingDeletesTheCharactersNotesButKeepsSharedOnes() = runBlocking {
        val withMemory = withMemory(Memory(shared = listOf("likes tea"), characters = mapOf(jim.id to listOf("skips lunch"))))
        withMemory.disable(jim)
        assertEquals(Memory(shared = listOf("likes tea")), withMemory.memory())
    }

    @Test
    fun clearMemoryForgetsAllNotes() {
        val withMemory = withMemory(Memory(shared = listOf("likes tea"), characters = mapOf(jim.id to listOf("skips lunch"))))
        withMemory.clearMemory()
        assertEquals(Memory(), withMemory.memory())
    }

    private fun withMemory(memory: Memory): CharacterRepository {
        val store = MemoryStore(File.createTempFile("memory", ".json").also { it.delete() }).also { it.save(memory) }
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("memory-test", Context.MODE_PRIVATE)
        return CharacterRepository(CharacterStore(prefs), items, null, store)
    }

    @Test
    fun resetDeletesItemsAndConversationAndSavesAFreshState() = runBlocking {
        val conversations = ConversationStore(File.createTempFile("conv", ".json").also { it.delete() })
        val withChat = CharacterRepository(CharacterStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("reset-test", Context.MODE_PRIVATE)), items, conversations)
        withChat.unlockAtLevel(jim, 5)
        withChat.createTasks(jim.id, listOf(CoachTask.Add("Walk", daily)), today)
        withChat.recordConversation(jim.id, Instant.parse("2026-10-01T00:00:00Z"))
        conversations.save(jim.id, listOf(ChatMessage("user", "hi")))
        withChat.disable(jim)

        withChat.reset(jim, 5)

        assertEquals(listOf("Meet Coach Humble Jumble Jim"), items.byCharacter(jim.id).map { it.title })
        assertEquals(emptyList(), conversations.load(jim.id))
        assertEquals(Availability.MetPending, withChat.state(jim.id).availability)
        assertEquals(CharacterState(availability = Availability.MetPending), withChat.state(jim.id))
        withChat.unlockAtLevel(jim, 6)
        assertEquals(listOf("Meet Coach Humble Jumble Jim"), items.byCharacter(jim.id).map { it.title })
    }

    @Test
    fun resetDoesNothingWhileLocked() = runBlocking {
        items.save(Item("checkin-jim", ItemType.Task, "x", characterId = jim.id))
        characters.reset(jim, 5)
        assertEquals(1, items.byCharacter(jim.id).size)
    }

    @Test
    fun resetBelowTheUnlockLevelLeavesTheCharacterLocked() = runBlocking {
        characters.unlockAtLevel(jim, 5)
        characters.reset(jim, 0)
        assertEquals(Availability.Locked, characters.state(jim.id).availability)
        assertEquals(emptyList(), items.byCharacter(jim.id))
    }

    @Test
    fun restoringADismissedCharacterBringsBackTheMeetCard() = runBlocking {
        characters.unlockAtLevel(jim, 5)
        characters.dismiss(jim)
        assertEquals(emptyList(), items.byCharacter(jim.id))
        characters.restore(jim)
        assertEquals(listOf("Meet Coach Humble Jumble Jim"), items.byCharacter(jim.id).map { it.title })
        assertFalse(characters.state(jim.id).dismissed)
    }

    @Test
    fun aLostCharacterIsRestorableAndGetsAMeetCard() = runBlocking {
        characters.unlockAtLevel(jim, 5)
        items.delete("meet-jim")
        assertTrue(characters.canRestore(jim))
        characters.restore(jim)
        assertEquals(listOf("Meet Coach Humble Jumble Jim"), items.byCharacter(jim.id).map { it.title })
        assertFalse(characters.canRestore(jim))
    }

    @Test
    fun aCharacterWithACardAConversationOrLockedOrDisabledIsNotRestorable() = runBlocking {
        assertFalse(characters.canRestore(jim)) // locked
        characters.unlockAtLevel(jim, 5)
        assertFalse(characters.canRestore(jim)) // meet card
        items.delete("meet-jim")
        items.save(Item("checkin-jim", ItemType.Task, "Check in", characterId = jim.id))
        assertFalse(characters.canRestore(jim)) // check-in card
        items.delete("checkin-jim")
        characters.recordConversation(jim.id, Instant.parse("2026-10-01T00:00:00Z"))
        assertFalse(characters.canRestore(jim)) // conversation
        characters.restore(jim)
        assertEquals(emptyList(), items.byCharacter(jim.id))
    }

    @Test
    fun aDisabledCharacterIsNotRestorable() = runBlocking {
        characters.unlockAtLevel(jim, 5)
        characters.disable(jim)
        assertFalse(characters.canRestore(jim))
        characters.restore(jim)
        assertEquals(listOf("meet-jim"), items.byCharacter(jim.id).map { it.id })
    }

    @Test
    fun tasksFromAProposalAreRoutinesOfTheCharacter() = runBlocking {
        characters.createTasks(jim.id, listOf(CoachTask.Add("Walk", daily)), today, newId = { "w" })
        val walk = items.get("w")!!
        assertEquals(ItemType.Routine, walk.type)
        assertEquals(jim.id, walk.characterId)
        assertEquals(today, walk.nextDueOn)
        characters.createTasks(jim.id, listOf(CoachTask.Change("w", "Run", daily), CoachTask.Remove("w")), today)
        assertNull(items.get("w"))
    }

    @Test
    fun aCheckInCardIsCreatedOnceWhenDue() = runBlocking {
        characters.unlockAtLevel(jim, 5)
        val store = CharacterStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("characters-test", Context.MODE_PRIVATE))
        val met = Instant.parse("2026-10-01T00:00:00Z")
        store.save(jim.id, store.load(jim.id).copy(availability = Availability.Unlocked, lastConversationAt = met))
        assertFalse(characters.createCheckInIfDue(jim, met.plusSeconds(3600)))
        assertEquals(true, characters.createCheckInIfDue(jim, Instant.parse("2026-10-16T00:00:00Z")))
        assertFalse(characters.createCheckInIfDue(jim, Instant.parse("2026-10-17T00:00:00Z")))
        assertEquals(2, items.byCharacter(jim.id).size)
    }

    private val jimCategory = "coach-jim"

    @Test
    fun meetingTwiceMakesOneCategoryNamedJim() = runBlocking {
        characters.meet(jim)
        characters.meet(jim)
        assertEquals(listOf("main", jimCategory), categories.observe().first().map { it.id })
        assertEquals(jim.name, categories.observe().first().last().name)
    }

    @Test
    fun coachCardsAreSavedInTheCoachCategory() = runBlocking {
        characters.createTasks("jim", listOf(CoachTask.Add("Run", daily)), today) { "r1" }
        assertEquals(jimCategory, items.get("r1")!!.categoryId)
        val now = Instant.parse("2026-01-01T00:00:00Z")
        characters.recordConversation("jim", now)
        assertTrue(characters.createCheckInIfDue(jim, now.plusSeconds(30L * 24 * 3600)))
        assertEquals(jimCategory, items.get("checkin-jim")!!.categoryId)
    }

    @Test
    fun aDeletedCoachCategoryComesBackWithTheCoachsNextCard() = runBlocking {
        characters.meet(jim)
        categories.delete(jimCategory)
        characters.createTasks("jim", listOf(CoachTask.Add("Run", daily)), today) { "r1" }
        assertEquals(listOf("main", jimCategory), categories.observe().first().map { it.id })
        categories.delete(jimCategory)
        val now = Instant.parse("2026-01-01T00:00:00Z")
        characters.recordConversation("jim", now)
        assertTrue(characters.createCheckInIfDue(jim, now.plusSeconds(30L * 24 * 3600)))
        assertEquals(listOf("main", jimCategory), categories.observe().first().map { it.id })
    }

    @Test
    fun aOneOffIsSavedAsACadencelessTaskInTheCoachCategory() = runBlocking {
        val ids = listOf("t1", "r1").iterator()
        characters.createTasks("jim", listOf(CoachTask.Once("Buy running shoes"), CoachTask.Add("Run", daily)), today) { ids.next() }
        val once = items.get("t1")!!
        assertEquals(ItemType.Task, once.type)
        assertEquals(null, once.cadence)
        assertEquals("jim", once.characterId)
        assertEquals(jimCategory, once.categoryId)
        assertEquals(jimCategory, items.get("r1")!!.categoryId)
    }

    @Test
    fun aChangeKeepsAHandMovedCardWhereItIs() = runBlocking {
        characters.createTasks("jim", listOf(CoachTask.Add("Run", daily)), today) { "r1" }
        items.moveToCategory("r1", Category.MAIN_ID)
        characters.createTasks("jim", listOf(CoachTask.Change("r1", "Run more", daily)), today)
        assertEquals(Category.MAIN_ID, items.get("r1")!!.categoryId)
    }

    @Test
    fun moveCoachCardsOutOfMainRunsOnce() = runBlocking {
        items.save(Item("r1", ItemType.Routine, "Run", characterId = "jim"))
        items.save(Item("r2", ItemType.Routine, "Stretch", characterId = "jim"))
        items.save(Item("meet-jim", ItemType.Task, "Meet Jim", characterId = "jim"))
        characters.moveCoachCardsOutOfMain()
        assertEquals(jimCategory, items.get("r1")!!.categoryId)
        assertEquals(jimCategory, items.get("r2")!!.categoryId)
        assertEquals(Category.MAIN_ID, items.get("meet-jim")!!.categoryId)
        assertEquals(jim.name, categories.observe().first().last().name)
        items.moveToCategory("r1", Category.MAIN_ID)
        characters.moveCoachCardsOutOfMain()
        assertEquals(Category.MAIN_ID, items.get("r1")!!.categoryId)
    }

    @Test
    fun resetDeletesTheCoachCardsAndCategory() = runBlocking {
        characters.unlockAtLevel(jim, 100)
        characters.meet(jim)
        characters.createTasks("jim", listOf(CoachTask.Add("Run", daily)), today) { "r1" }
        characters.reset(jim, 100)
        assertNull(items.get("r1"))
        assertEquals(listOf("main"), categories.observe().first().map { it.id })
    }

    private val met = Instant.parse("2026-10-01T00:00:00Z")
    private fun cards() = runBlocking { items.byCharacter("jim").filter { it.status == ItemStatus.Active && characters.cardKind(it) != null }.map { it.id } }

    @Test
    fun aMetCoachAlwaysHasOneCardToTalkTo() = runBlocking {
        characters.ensureChatCard(jim)
        assertEquals(emptyList(), cards())
        characters.meet(jim)
        assertEquals(listOf("chat-jim"), cards())
        assertEquals(jimCategory, items.get("chat-jim")!!.categoryId)
        items.complete("chat-jim")
        characters.recordConversation("jim", met)
        assertEquals(listOf("chat-jim"), cards())
        assertTrue(characters.createCheckInIfDue(jim, met.plusSeconds(14L * 24 * 3600)))
        assertEquals(listOf("checkin-jim"), cards())
        items.archive("checkin-jim")
        characters.dismissCheckIn("jim", met.plusSeconds(14L * 24 * 3600))
        assertEquals(listOf("chat-jim"), cards())
        assertFalse(characters.createCheckInIfDue(jim, met.plusSeconds(15L * 24 * 3600)))
        assertTrue(characters.createCheckInIfDue(jim, met.plusSeconds(28L * 24 * 3600)))
    }

    @Test
    fun aUsedCheckInCardDoesNotStopTheNextOne() = runBlocking {
        characters.recordConversation("jim", met)
        assertTrue(characters.createCheckInIfDue(jim, met.plusSeconds(14L * 24 * 3600)))
        items.complete("checkin-jim")
        characters.recordConversation("jim", met.plusSeconds(14L * 24 * 3600))
        assertTrue(characters.createCheckInIfDue(jim, met.plusSeconds(28L * 24 * 3600)))
    }

    @Test
    fun theChatCardGoesWithADeletedCategoryAndStaysOutOfTheRecap() = runBlocking {
        characters.meet(jim)
        assertEquals(emptyList(), items.recapItems(met))
        categories.delete(jimCategory)
        characters.ensureChatCard(jim)
        assertEquals(emptyList(), cards())
    }

    @Test
    fun finishingAConversationTakesAwayTheMeetCardStillWaiting() = runBlocking {
        characters.unlockAtLevel(jim, 5)
        characters.meet(jim)
        assertEquals(setOf("meet-jim", "chat-jim"), cards().toSet())
        characters.recordConversation("jim", met)
        assertEquals(listOf("chat-jim"), cards())
    }

    @Test
    fun ticksAndMissesAreCountedAndAnUndoTakesTheTickBack() = runBlocking {
        val timed = ItemRepository(db.itemDao()) { met.plusSeconds(60) }
        val repo = CharacterRepository(CharacterStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("characters-test", Context.MODE_PRIVATE)), timed, categories = categories)
        repo.createTasks("jim", listOf(CoachTask.Add("Run", daily)), today) { "r1" }
        repo.recordConversation("jim", met)
        val run = timed.get("r1")!!
        timed.saveOccurrence(run, run.advance(today), done = true, today)
        assertEquals(1, repo.progress("jim").done)
        timed.saveUndone(run, today)
        assertEquals(0, repo.progress("jim").done)
        timed.saveOccurrence(run, run.advance(today), done = true, today)
        // Due the next three days, none ticked.
        timed.skipMissedRoutines(today.plusDays(4), ZoneOffset.UTC)
        val progress = repo.progress("jim")
        assertEquals(listOf(TaskProgress("Run", "Every day", 1, 3)), progress.tasks)
        assertEquals(Pace.Struggling, progress.pace)
        assertTrue(repo.createCheckInIfDue(jim, met.plusSeconds(4L * 24 * 3600)))
    }

    @Test
    fun aDisabledCoachKeepsNoCountOfMisses() = runBlocking {
        val hidden = ItemRepository(db.itemDao(), hiddenCharacterIds = { setOf("jim") }) { met.plusSeconds(60) }
        characters.createTasks("jim", listOf(CoachTask.Add("Run", daily)), today) { "r1" }
        hidden.skipMissedRoutines(today.plusDays(3), ZoneOffset.UTC)
        assertEquals(emptyList(), hidden.history())
    }

    @Test
    fun aFinishedOneOffCountsOnceAndDeletingTheCoachKeepsTheHistory() = runBlocking {
        characters.meet(jim)
        characters.recordConversation("jim", met)
        characters.createTasks("jim", listOf(CoachTask.Once("Buy shoes")), today) { "o1" }
        items.complete("o1")
        items.complete("chat-jim")
        val progress = characters.progress("jim")
        assertEquals(0, progress.done)
        assertEquals(listOf("Buy shoes"), progress.finishedOnce)
        characters.deleteCharacter("jim")
        assertEquals(listOf("Buy shoes"), items.history().map { it.title })
    }
}
