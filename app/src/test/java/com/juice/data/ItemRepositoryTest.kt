package com.juice.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.juice.core.intake.IntakeField
import com.juice.core.intake.IntakeValidator
import com.juice.core.intake.ItemType
import com.juice.core.intake.ParsedItem
import com.juice.core.model.Step
import com.juice.core.model.Item
import com.juice.core.model.ItemStatus
import com.juice.core.routine.Cadence
import java.time.DayOfWeek
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
class ItemRepositoryTest {
    private lateinit var db: JuiceDatabase
    private lateinit var repository: ItemRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, JuiceDatabase::class.java).allowMainThreadQueries().build()
        repository = ItemRepository(db.itemDao()) { now }
    }

    private var now = Instant.ofEpochMilli(1_000)

    @After
    fun tearDown() = db.close()

    private fun item(id: String, status: ItemStatus = ItemStatus.Active) =
        Item(id, ItemType.Task, "Title $id", Instant.ofEpochMilli(1_800_000_000_000), status)

    private class FakeReminders : Reminders {
        val synced = mutableListOf<Item>()
        val cancelled = mutableListOf<String>()
        override fun sync(item: Item) { synced += item }
        override fun cancel(id: String) { cancelled += id }
    }

    private fun withReminders() = FakeReminders().also { repository = ItemRepository(db.itemDao(), reminders = it, clock = { now }) }

    @Test
    fun aNewCardGetsAPositionAboveEveryOtherCardAndAStoredCardKeepsItsOwn() = runBlocking {
        repository.save(item("a"))
        repository.save(item("b"))
        repository.save(item("c"))
        repository.reorder(listOf("c", "b", "a"))
        repository.save(item("d"))
        repository.save(item("b"))

        assertEquals(listOf("d", "c", "b", "a"), repository.active(LocalDate.of(2026, 1, 1)).map { it.id })
    }

    private val today = LocalDate.of(2026, 1, 1)

    @Test
    fun theScopedQueryListsOnlyThatCategoriesCards() = runBlocking {
        repository.save(item("a"))
        repository.save(item("w").copy(categoryId = "work"))
        assertEquals(listOf("w"), repository.observeActive(today, "work").first().map { it.id })
        assertEquals(listOf("a"), repository.observeActive(today, "main").first().map { it.id })
        assertEquals(setOf("a", "w"), repository.observeActive(today).first().map { it.id }.toSet())
    }

    @Test
    fun reorderingOneCategoryLeavesTheOthersInTheirOrder() = runBlocking {
        listOf("m1" to "main", "m2" to "main", "w1" to "work", "w2" to "work").forEach { (id, category) ->
            repository.save(item(id).copy(categoryId = category))
        }
        val mainBefore = repository.observeActive(today, "main").first().map { it.id }
        repository.reorder(listOf("w1", "w2"))
        assertEquals(listOf("w1", "w2"), repository.observeActive(today, "work").first().map { it.id })
        assertEquals(mainBefore, repository.observeActive(today, "main").first().map { it.id })
    }

    @Test
    fun movingACardPutsItFirstInTheNewCategoryAndOutOfTheOld() = runBlocking {
        repository.save(item("w1").copy(categoryId = "work"))
        repository.save(item("a"))
        repository.moveToCategory("a", "work")
        assertEquals(listOf("a", "w1"), repository.observeActive(today, "work").first().map { it.id })
        assertEquals(emptyList(), repository.observeActive(today, "main").first())
        assertEquals("work", repository.get("a")?.categoryId)
    }

    @Test
    fun savingSyncsTheReminderAndCompletingOrArchivingLeavesItNoActiveItem() = runBlocking {
        val reminders = withReminders()
        repository.save(item("a"))
        repository.complete("a")
        repository.save(item("b"))
        repository.archive("b")
        assertEquals(listOf(ItemStatus.Active, ItemStatus.Completed, ItemStatus.Active, ItemStatus.Archived), reminders.synced.map { it.status })
    }

    @Test
    fun resyncingSetsEveryActiveItemsReminderAgainARoutineDueLaterIncluded() = runBlocking {
        val reminders = withReminders()
        repository.save(item("a"))
        repository.save(item("done", ItemStatus.Completed))
        repository.save(Item("r", ItemType.Routine, "Bins", cadence = Cadence(setOf(DayOfWeek.SUNDAY)), nextDueOn = today.plusDays(3)))
        reminders.synced.clear()
        repository.resyncReminders()
        assertEquals(setOf("a", "r"), reminders.synced.map { it.id }.toSet())
        reminders.synced.clear()
        repository.resyncReminder("r")
        repository.resyncReminder("gone")
        assertEquals(listOf("r"), reminders.synced.map { it.id })
    }

    @Test
    fun deletingCancelsTheReminder() = runBlocking {
        val reminders = withReminders()
        repository.save(item("a"))
        repository.delete("a")
        assertEquals(listOf("a"), reminders.cancelled)
    }

    @Test
    fun advancingARoutineSyncsItWithTheNewDueDay() = runBlocking {
        val reminders = withReminders()
        val monday = LocalDate.of(2026, 10, 19)
        repository.save(Item("r", ItemType.Routine, "Water plants", cadence = Cadence(setOf(DayOfWeek.MONDAY)), nextDueOn = monday))
        repository.advanceRoutine("r", monday)
        assertEquals(monday.plusWeeks(1), reminders.synced.last().nextDueOn)
        assertEquals(ItemStatus.Active, reminders.synced.last().status)
    }

    @Test
    fun anOldDailyRoutineTakesTheCadenceItsTitleStates() = runBlocking {
        val thursday = LocalDate.of(2026, 10, 29)
        val daily = Cadence(DayOfWeek.entries.toSet())
        repository.save(Item("r", ItemType.Routine, "every two weeks on Friday, change towels and sheets", cadence = daily, nextDueOn = thursday))
        repository.repairCadences(thursday)
        val repaired = repository.get("r")!!
        assertEquals(Cadence(setOf(DayOfWeek.FRIDAY), intervalWeeks = 2), repaired.cadence)
        assertEquals(thursday.plusDays(1), repaired.nextDueOn)
        assertEquals(emptyList<String>(), repository.active(thursday).map { it.id })
    }

    @Test
    fun aCadenceTheUserPickedIsNotRepaired() = runBlocking {
        val thursday = LocalDate.of(2026, 10, 29)
        val daily = Cadence(DayOfWeek.entries.toSet())
        repository.save(Item("r", ItemType.Routine, "every Friday, towels", cadence = daily, nextDueOn = thursday, editedFields = setOf(IntakeField.Cadence)))
        repository.repairCadences(thursday)
        assertEquals(daily, repository.get("r")!!.cadence)
    }

    private val nineAm = Instant.parse("2026-11-21T09:00:00Z")

    private suspend fun clockTimeList(id: String, title: String, edited: Set<IntakeField> = emptySet()): ItemRepositoryTest {
        now = nineAm
        repository.save(Item(id, ItemType.List, title, editedFields = edited))
        return this
    }

    @Test
    fun aListSplitOnAClockTimeBecomesAGoalWithItsReminder() = runBlocking {
        val reminders = withReminders()
        val title = "today at 19:00, is the Christmas dinner"
        clockTimeList("c", title)
        repository.repairClockTimeLists(LocalDate.of(2026, 11, 21))
        val repaired = repository.get("c")!!
        val zone = ZoneId.systemDefault()
        assertEquals(ItemType.Goal, repaired.type)
        assertEquals(title, repaired.title)
        assertEquals(LocalDate.of(2026, 11, 21).atTime(19, 0).atZone(zone).toInstant(), repaired.deadline)
        assertEquals(LocalDate.of(2026, 11, 21).atTime(17, 0).atZone(zone).toInstant(), repaired.notifyAt)
        assertEquals(repaired.notifyAt, reminders.synced.last().notifyAt)
    }

    @Test
    fun aListThatIsStillAListAfterRereadingIsLeftAlone() = runBlocking {
        val title = "Launch: write copy, record demo and ship"
        clockTimeList("m", title)
        repository.repairClockTimeLists(LocalDate.of(2026, 11, 21))
        assertEquals(ItemType.List, repository.get("m")!!.type)
    }

    @Test
    fun anEditedClockTimeListIsNotRepaired() = runBlocking {
        clockTimeList("e", "today at 19:00, is the Christmas dinner", setOf(IntakeField.Type))
        repository.repairClockTimeLists(LocalDate.of(2026, 11, 21))
        assertEquals(ItemType.List, repository.get("e")!!.type)
    }

    @Test
    fun repairingClockTimeListsTwiceChangesNothingTheSecondTime() = runBlocking {
        clockTimeList("c", "today at 19:00, is the Christmas dinner")
        repository.repairClockTimeLists(LocalDate.of(2026, 11, 21))
        val once = repository.get("c")!!
        repository.repairClockTimeLists(LocalDate.of(2026, 11, 21))
        assertEquals(once, repository.get("c"))
    }

    @Test
    fun aLandedParseSyncsItsNotifyAt() = runBlocking {
        val reminders = withReminders()
        repository.save(Item("n", ItemType.Note, "Call mum"))
        val at = Instant.ofEpochMilli(1_800_000_000_000)
        repository.land("n", ParsedItem(ItemType.Task, "Call mum", notifyAt = at, notifyText = "Ring"))
        assertEquals(at, reminders.synced.last().notifyAt)
    }

    @Test
    fun aLandedProjectIsStoredWithNoStepsAndNoExtraCards() = runBlocking {
        repository.save(Item("p", ItemType.Note, "Move"))
        val subItems = (1..IntakeValidator.MAX_SUB_ITEMS + 2).map { "step $it" }
        repository.land("p", ParsedItem(ItemType.Project, "Move", subItems = subItems))
        val active = repository.active()
        assertEquals(listOf("p"), active.map { it.id })
        assertEquals(emptyList(), active.single().steps)
    }

    @Test
    fun aLandedListIsStoredWithNoStepsAndNoDeadline() = runBlocking {
        repository.save(Item("l", ItemType.Note, "Chores"))
        repository.land("l", ParsedItem(ItemType.List, "Chores", deadline = Instant.parse("2026-10-28T12:00:00Z"), subItems = listOf("a", "b", "c")))
        val list = repository.get("l")!!
        assertEquals(ItemType.List, list.type)
        assertEquals(null, list.deadline)
        assertEquals(emptyList(), list.steps)
    }

    @Test
    fun toItemsBuildsAListWithNoSteps() {
        val item = ParsedItem(ItemType.List, "Chores", subItems = listOf("a", "b")).toItems("l").single()
        assertEquals(emptyList(), item.steps)
    }

    @Test
    fun migrationTurnsChildTaskCardsIntoStepsOfTheirProject() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE items (id TEXT NOT NULL PRIMARY KEY, type TEXT NOT NULL, title TEXT NOT NULL, " +
                                "deadlineMillis INTEGER, status TEXT NOT NULL, parentId TEXT, " +
                                "editedFields TEXT NOT NULL DEFAULT '', completionCondition TEXT)",
                        )
                        fun row(id: String, type: String, status: String, parent: String?) = db.execSQL(
                            "INSERT INTO items (id, type, title, status, parentId) VALUES (?, ?, ?, ?, ?)",
                            arrayOf(id, type, "Title $id", status, parent),
                        )
                        row("p", "Project", "Active", null)
                        row("a", "Task", "Active", "p")
                        row("b", "Task", "Completed", "p")
                        row("c", "Task", "Archived", "p")
                        row("solo", "Task", "Active", null)
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        val db = helper.writableDatabase
        JuiceDatabase.stepsInsideProjects.migrate(db)
        val ids = db.query("SELECT id FROM items ORDER BY rowid").use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList() }
        assertEquals(listOf("p", "solo"), ids)
        val steps = db.query("SELECT steps FROM items WHERE id = 'p'").use { it.moveToFirst(); it.getString(0).decodeSteps() }
        assertEquals(listOf(Step("a", "Title a", false), Step("b", "Title b", true)), steps)
        helper.close()
    }

    @Test
    fun itemsOfHiddenCharactersAreLeftOutOfTheLists() = runBlocking {
        var hidden = setOf("jim")
        val changes = MutableSharedFlow<Unit>()
        val filtered = ItemRepository(db.itemDao(), { hidden }, changes) { now }
        filtered.save(item("a"))
        filtered.save(item("b").copy(characterId = "jim"))
        assertEquals(listOf("a"), filtered.active().map { it.id })
        assertEquals(listOf("a"), filtered.recapItems(now.minusSeconds(60)).map { it.id })
        assertEquals(listOf("a"), filtered.observeRecapItems(now.minusSeconds(60)).first().map { it.id })

        val seen = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val firstEmission = CompletableDeferred<Unit>()
        val emissions = async(Dispatchers.Default) {
            filtered.observeActive().map { list -> list.map { it.id }.sorted() }.onEach { firstEmission.complete(Unit) }.take(2).toList(seen)
        }
        withTimeout(10_000) { firstEmission.await() }
        changes.subscriptionCount.first { it > 0 }
        hidden = emptySet()
        changes.emit(Unit)
        withTimeout(10_000) { emissions.await() }
        assertEquals(listOf(listOf("a"), listOf("a", "b")), seen.toList())
    }

    @Test
    fun savedItemIsLoadedWithTheSameFields() = runBlocking {
        val saved = item("a")
        repository.save(saved)
        assertEquals(saved.copy(createdAt = now), repository.get("a"))
    }

    @Test
    fun nullableFieldsRoundTrip() = runBlocking {
        val saved = Item("n", ItemType.Note, "Just a note")
        repository.save(saved)
        assertEquals(saved.copy(createdAt = now), repository.get("n"))
        assertNull(repository.get("missing"))
    }

    @Test
    fun completedAndArchivedItemsAreNotActive() = runBlocking {
        repository.save(item("a"))
        repository.save(item("b"))
        repository.save(item("c"))
        repository.complete("b")
        repository.archive("c")
        assertEquals(listOf("a"), repository.active(LocalDate.of(2026, 1, 1)).map { it.id })
        assertEquals(ItemStatus.Completed, repository.get("b")?.status)
        assertEquals(ItemStatus.Archived, repository.get("c")?.status)
    }

    @Test
    fun reorderedItemsComeBackInTheChosenOrderAndKeepItAfterAnEdit() = runBlocking {
        listOf("a", "b", "c").forEach { repository.save(item(it)) }
        repository.reorder(listOf("c", "a", "b"))
        assertEquals(listOf("c", "a", "b"), repository.active(LocalDate.of(2026, 1, 1)).map { it.id })
        repository.save(item("c").copy(title = "Edited"))
        assertEquals(listOf("c", "a", "b"), repository.active(LocalDate.of(2026, 1, 1)).map { it.id })
    }

    @Test
    fun aNewItemGoesBeforeTheReorderedOnes() = runBlocking {
        listOf("a", "b").forEach { repository.save(item(it)) }
        repository.reorder(listOf("b", "a"))
        repository.save(item("z"))
        assertEquals(listOf("z", "b", "a"), repository.active(LocalDate.of(2026, 1, 1)).map { it.id })
    }

    @Test
    fun concurrentSavesOfOneItemLandInTheOrderAsked() = runBlocking {
        repository.save(item("a"))
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        repeat(20) {
            val jobs = listOf(ItemStatus.Completed, ItemStatus.Active).map { status ->
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { repository.save(item("a", status)) }
            }
            jobs.joinAll()
            assertEquals(ItemStatus.Active, repository.get("a")?.status)
        }
    }

    private val wednesday = LocalDate.of(2026, 10, 21)
    private val sunday = LocalDate.of(2026, 10, 25)
    private val sundays = Cadence(setOf(DayOfWeek.SUNDAY))

    @Test
    fun migrationFiveToSixKeepsItemsWithoutCadence() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE items (id TEXT NOT NULL, type TEXT NOT NULL, title TEXT NOT NULL, deadlineMillis INTEGER, " +
                                "status TEXT NOT NULL, editedFields TEXT NOT NULL DEFAULT '', completionCondition TEXT, " +
                                "steps TEXT NOT NULL DEFAULT '[]', position INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(id))",
                        )
                        db.execSQL("INSERT INTO items (id, type, title, deadlineMillis, status) VALUES ('a', 'Task', 'A', 5, 'Active')")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        val db = helper.writableDatabase
        JuiceDatabase.addCadence.migrate(db)
        db.query("SELECT id, title, deadlineMillis, cadence, nextDueOn FROM items").use {
            assertEquals(true, it.moveToFirst())
            assertEquals(listOf("a", "A", "5"), (0..2).map { i -> it.getString(i) })
            assertEquals(true, it.isNull(3) && it.isNull(4))
        }
        helper.close()
    }

    @Test
    fun migrationSixToSevenKeepsItemsWithNullTimes() {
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
                        db.execSQL("INSERT INTO items (id, type, title, deadlineMillis, status) VALUES ('a', 'Task', 'A', 5, 'Active')")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        val db = helper.writableDatabase
        JuiceDatabase.addTimesAndCharacterId(Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)).migrate(db)
        db.query("SELECT id, createdAtMillis, completedAtMillis FROM items").use {
            assertEquals(true, it.moveToFirst())
            assertEquals("a", it.getString(0))
            assertEquals(true, it.isNull(1) && it.isNull(2))
        }
        helper.close()
    }

    @Test
    fun createdAtIsStampedOnFirstSaveAndKeptAfter() = runBlocking {
        repository.save(item("a"))
        now = Instant.ofEpochMilli(2_000)
        repository.save(repository.get("a")!!.copy(title = "New"))
        repository.save(item("a"))
        assertEquals(Instant.ofEpochMilli(1_000), repository.get("a")!!.createdAt)
    }

    @Test
    fun completingStampsCompletedAtAndUndoClearsIt() = runBlocking {
        repository.save(item("a"))
        now = Instant.ofEpochMilli(2_000)
        repository.complete("a")
        assertEquals(Instant.ofEpochMilli(2_000), repository.get("a")!!.completedAt)
        now = Instant.ofEpochMilli(3_000)
        repository.save(repository.get("a")!!)
        assertEquals(Instant.ofEpochMilli(2_000), repository.get("a")!!.completedAt)
        repository.save(repository.get("a")!!.copy(status = ItemStatus.Active))
        assertNull(repository.get("a")!!.completedAt)
    }

    @Test
    fun advancingARoutineStampsItsLatestOccurrenceAndKeepsItAcrossLaterSaves() = runBlocking {
        repository.save(Item("r", ItemType.Routine, "Review", cadence = sundays, nextDueOn = sunday))
        now = Instant.ofEpochMilli(2_000)
        repository.advanceRoutine("r", wednesday)
        now = Instant.ofEpochMilli(3_000)
        repository.save(repository.get("r")!!.copy(title = "Weekly review"))
        assertEquals(Instant.ofEpochMilli(2_000), repository.get("r")!!.completedAt)
        assertEquals(ItemStatus.Active, repository.get("r")!!.status)
    }

    @Test
    fun oldStepJsonDecodesAndATickedStepGetsDoneAt() = runBlocking {
        db.itemDao().upsert(
            ItemEntity("p", "Project", "P", null, "Active", steps = """[{"id":"s1","title":"One","done":false},{"id":"s2","title":"Two","done":true}]"""),
        )
        val loaded = repository.get("p")!!
        assertEquals(listOf(null, null), loaded.steps.map { it.doneAt })
        now = Instant.ofEpochMilli(2_000)
        repository.save(loaded.copy(steps = loaded.steps.map { if (it.id == "s1") it.copy(done = true) else it }))
        assertEquals(listOf(Instant.ofEpochMilli(2_000), Instant.ofEpochMilli(2_000)), repository.get("p")!!.steps.map { it.doneAt })
        now = Instant.ofEpochMilli(3_000)
        val ticked = repository.get("p")!!
        repository.save(ticked.copy(steps = ticked.steps.map { if (it.id == "s2") it.copy(done = false) else it }))
        assertEquals(listOf(Instant.ofEpochMilli(2_000), null), repository.get("p")!!.steps.map { it.doneAt })
    }

    @Test
    fun recapItemsAreActiveOnesAndThoseCompletedSinceExcludingArchived() = runBlocking {
        listOf("active", "old", "recent", "gone").forEach { repository.save(item(it)) }
        now = Instant.ofEpochMilli(5_000)
        repository.complete("old")
        now = Instant.ofEpochMilli(9_000)
        repository.complete("recent")
        repository.archive("gone")
        assertEquals(listOf("recent", "active"), repository.recapItems(Instant.ofEpochMilli(8_000)).map { it.id })
    }

    @Test
    fun aRoutineIsOnlyActiveOnItsDueDays() = runBlocking {
        repository.save(Item("r", ItemType.Routine, "Review", cadence = sundays, nextDueOn = sunday))
        repository.save(item("t"))
        assertEquals(listOf("t"), repository.active(wednesday).map { it.id })
        assertEquals(listOf("t", "r"), repository.active(sunday).map { it.id })
        assertEquals(Item("r", ItemType.Routine, "Review", cadence = sundays, nextDueOn = sunday, createdAt = now), repository.get("r"))
    }

    @Test
    fun observedRoutinesAreEveryActiveRoutineWhateverItsDueDay() = runBlocking {
        val friday = LocalDate.of(2026, 10, 23)
        val tueThuSat = Cadence(setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY))
        repository.save(Item("r", ItemType.Routine, "Review", cadence = tueThuSat, nextDueOn = friday.plusDays(1)))
        repository.save(Item("done", ItemType.Routine, "Done", cadence = sundays, nextDueOn = sunday, status = ItemStatus.Completed))
        repository.save(Item("old", ItemType.Routine, "Old", cadence = sundays, nextDueOn = sunday, status = ItemStatus.Archived))
        repository.save(item("t"))
        assertEquals(listOf("r"), repository.observeRoutines().first().map { it.id })
        assertEquals(emptyList(), repository.active(friday).map { it.id }.filter { it == "r" })
    }

    @Test
    fun aRoutineArchivedWhileObservedLeavesTheList() = runBlocking {
        repository.save(Item("r", ItemType.Routine, "Review", cadence = sundays, nextDueOn = sunday))
        val firstEmission = CompletableDeferred<Unit>()
        val seen = async { repository.observeRoutines().onEach { firstEmission.complete(Unit) }.take(2).toList().map { list -> list.map { it.id } } }
        withTimeout(5_000) { firstEmission.await() }
        repository.archive("r")
        assertEquals(listOf(listOf("r"), emptyList()), withTimeout(5_000) { seen.await() })
    }

    @Test
    fun advancingAMissedRoutineSkipsToTheFirstDayAfterToday() {
        val missed = Item("r", ItemType.Routine, "Review", cadence = sundays, nextDueOn = sunday.minusWeeks(2))
        assertEquals(sunday, missed.advance(wednesday).nextDueOn)
        val ontime = missed.copy(nextDueOn = sunday)
        assertEquals(sunday.plusWeeks(1), ontime.advance(wednesday).nextDueOn)
    }

    @Test
    fun aMissedRoutineMovesToItsNextDueDayAndOneDueTodayOrLaterStays() = runBlocking {
        val zone = ZoneOffset.UTC
        val timed = Cadence(setOf(DayOfWeek.SUNDAY), LocalTime.of(19, 0))
        repository.save(Item("missed", ItemType.Routine, "Bins", cadence = timed, nextDueOn = sunday.minusWeeks(2), completedAt = null))
        repository.save(Item("today", ItemType.Routine, "Stretch", cadence = sundays, nextDueOn = wednesday))
        repository.skipMissedRoutines(wednesday, zone)
        val moved = repository.get("missed")!!
        assertEquals(sunday, moved.nextDueOn)
        assertEquals(sunday.atTime(19, 0).toInstant(zone), moved.deadline)
        assertEquals(ItemStatus.Active, moved.status)
        assertNull(moved.completedAt)
        assertEquals(wednesday, repository.get("today")!!.nextDueOn)
        assertEquals(emptyList(), repository.active(wednesday).map { it.id }.filter { it == "missed" })
    }

    @Test
    fun advancingARoutineKeepsOneRowAndSetsTheDeadline() = runBlocking {
        val zone = ZoneId.systemDefault()
        val timed = Cadence(setOf(DayOfWeek.SUNDAY), LocalTime.of(9, 0))
        repository.save(Item("r", ItemType.Routine, "Review", cadence = timed, nextDueOn = sunday.minusWeeks(2), status = ItemStatus.Completed))
        repository.advanceRoutine("r", wednesday)
        val advanced = repository.get("r")!!
        assertEquals(sunday, advanced.nextDueOn)
        assertEquals(ItemStatus.Active, advanced.status)
        assertEquals(sunday.atTime(9, 0).atZone(zone).toInstant(), advanced.deadline)
        assertEquals(1, repository.active(sunday).size)
    }

    @Test
    fun aDailyRoutineLandingFromAParseIsDueTodayWithItsDeadline() = runBlocking {
        repository.save(Item("r", ItemType.Note, "Stretch"))
        val daily = Cadence(DayOfWeek.entries.toSet(), LocalTime.of(9, 0))
        repository.land("r", ParsedItem(ItemType.Routine, "Stretch", cadence = daily), today = wednesday)
        val saved = repository.get("r")!!
        assertEquals(wednesday, saved.nextDueOn)
        assertEquals(daily, saved.cadence)
        assertEquals(wednesday.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant(), saved.deadline)
    }

    @Test
    fun starredCardsComeFirstEarliestStarredFirst() = runBlocking {
        listOf("c", "b", "a").forEach { repository.save(item(it)) }
        now = Instant.ofEpochMilli(2_000)
        repository.star("a")
        now = Instant.ofEpochMilli(3_000)
        repository.star("b")
        assertEquals(listOf("a", "b", "c"), repository.active(LocalDate.of(2026, 1, 1)).map { it.id })
        assertEquals(listOf("a", "b", "c"), repository.observeActive().first().map { it.id })
        assertEquals(listOf("a", "b", "c"), repository.recapItems(Instant.EPOCH).map { it.id })
    }

    @Test
    fun starringAgainKeepsTheOriginalPlace() = runBlocking {
        listOf("a", "b").forEach { repository.save(item(it)) }
        now = Instant.ofEpochMilli(2_000)
        repository.star("a")
        now = Instant.ofEpochMilli(3_000)
        repository.star("b")
        now = Instant.ofEpochMilli(4_000)
        repository.star("a")
        assertEquals(Instant.ofEpochMilli(2_000), repository.get("a")?.starredAt)
        assertEquals(listOf("a", "b"), repository.active(LocalDate.of(2026, 1, 1)).map { it.id })
    }

    @Test
    fun savingAnOlderCopyKeepsTheStar() = runBlocking {
        repository.save(item("a"))
        repository.star("a")
        repository.save(item("a"))
        assertEquals(now, repository.get("a")?.starredAt)
    }

    @Test
    fun aLandedGoalNamesTheDayOfItsRelativeDeadlineUnlessTheTitleWasEdited() = runBlocking {
        val now = Instant.parse("2026-10-28T12:00:00Z")
        val clocked = ItemRepository(db.itemDao(), clock = { now })
        val parsed = ParsedItem(ItemType.Goal, "take out the trash next week", deadline = now.plusSeconds(86_400))
        clocked.save(Item("a", ItemType.Note, "take out the trash next week"))
        clocked.applyParse("a", parsed)
        assertEquals(true, clocked.get("a")!!.title.startsWith("take out the trash on "))

        clocked.save(Item("b", ItemType.Note, "take out the trash next week", editedFields = setOf(com.juice.core.intake.IntakeField.Title)))
        clocked.applyParse("b", parsed)
        assertEquals("take out the trash next week", clocked.get("b")!!.title)
    }

    @Test
    fun aSavedNotificationReadsBackEqual() = runBlocking {
        val at = Instant.parse("2026-10-28T18:00:00Z")
        repository.save(Item("a", ItemType.Task, "Call", notifyAt = at, notifyText = "Call the plumber"))
        assertEquals(at, repository.get("a")?.notifyAt)
        assertEquals("Call the plumber", repository.get("a")?.notifyText)
    }

    @Test
    fun aLandedParseCarriesItsNotification() = runBlocking {
        val at = Instant.parse("2026-10-28T18:00:00Z")
        repository.save(Item("a", ItemType.Note, "call the plumber"))
        val landed = repository.land("a", ParsedItem(ItemType.Task, "call the plumber", notifyAt = at, notifyText = "Call the plumber"))
        assertEquals(at, landed?.notifyAt)
        assertEquals(at, repository.get("a")?.notifyAt)
        assertEquals("Call the plumber", repository.get("a")?.notifyText)
    }

    @Test
    fun aLandedParseKeepsNoNotificationOnceTheDeadlineWasEdited() = runBlocking {
        val at = Instant.parse("2026-10-28T18:00:00Z")
        val edited = setOf(com.juice.core.intake.IntakeField.Deadline)
        repository.save(Item("a", ItemType.Task, "call the plumber", editedFields = edited))
        repository.land("a", ParsedItem(ItemType.Task, "call the plumber", notifyAt = at, notifyText = "Call the plumber"))
        assertNull(repository.get("a")?.notifyAt)
        assertNull(repository.get("a")?.notifyText)
    }

    private suspend fun historyLines() = repository.history().map { Triple(it.title, it.status, it.finishedAtMillis) }

    @Test
    fun tickingOrCrossingAOneOffIsLoggedAndAnUndoForgetsIt() = runBlocking {
        db.categoryDao().upsert(CategoryEntity("g", "Games", 1))
        val item = Item("a", ItemType.Task, "Chess", categoryId = "g")
        repository.save(item)
        now = Instant.ofEpochMilli(5_000)
        repository.complete("a")
        val line = repository.history().single()
        assertEquals(listOf("a", "Chess", "Task", "Games", "Ticked"), listOf(line.itemId, line.title, line.type, line.categoryName, line.status))
        assertEquals(listOf<Long?>(1_000, 5_000, null), listOf(line.createdAtMillis, line.finishedAtMillis, line.occurrenceDay))
        repository.saveUndone(item, LocalDate.of(2026, 1, 5))
        assertEquals(emptyList(), repository.history())
        repository.archive("a")
        repository.delete("a")
        assertEquals(listOf(Triple("Chess", "Crossed", 5_000L)), historyLines())
    }

    @Test
    fun everyOccurrenceOfARoutineIsLoggedAsTickedCrossedOrMissed() = runBlocking {
        val day = LocalDate.of(2026, 1, 5)
        val routine = Item("r", ItemType.Routine, "Stretch").asRoutine(Cadence(DayOfWeek.entries.toSet()), day, ZoneOffset.UTC)
        repository.save(routine)
        repository.saveOccurrence(routine, routine.advance(day), done = true, day)
        val second = repository.get("r")!!
        repository.saveOccurrence(second, second.advance(day.plusDays(1)), done = false, day.plusDays(1))
        repository.skipMissedRoutines(day.plusDays(3), ZoneOffset.UTC)
        assertEquals(listOf(Triple("Stretch", "Ticked", 1_000L), Triple("Stretch", "Crossed", 1_000L), Triple("Stretch", "Missed", null)), historyLines())
        assertEquals((0L..2L).map { day.toEpochDay() + it }, repository.history().map { it.occurrenceDay })
        // Undoing the crossing leaves the other days alone.
        repository.saveUndone(second, day.plusDays(1))
        assertEquals(listOf("Ticked", "Missed"), repository.history().map { it.status })
    }

    @Test
    fun endingARoutineForGoodIsNotAnOccurrence() = runBlocking {
        val day = LocalDate.of(2026, 1, 5)
        repository.save(Item("r", ItemType.Routine, "Stretch").asRoutine(Cadence(DayOfWeek.entries.toSet()), day, ZoneOffset.UTC))
        repository.archive("r")
        assertEquals(emptyList(), repository.history())
    }
}
