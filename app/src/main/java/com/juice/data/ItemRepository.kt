package com.juice.data

import com.juice.core.card.toCard
import com.juice.core.category.Category
import com.juice.core.intake.IntakeCard
import com.juice.core.intake.IntakeField
import com.juice.core.intake.ItemType
import com.juice.core.intake.ParsedItem
import com.juice.core.intake.RulesFallback
import com.juice.core.intake.mergeParse
import com.juice.core.intake.rewriteRelativeDeadline
import com.juice.core.model.Item
import com.juice.core.model.ItemStatus
import com.juice.core.routine.Cadence
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Keeps scheduled reminders in step with saved Items. */
interface Reminders {
    /** Replaces the reminder for [item] with the one its saved state plans, or none. */
    fun sync(item: Item) {}

    /** Drops the reminder for the Item [id]. */
    fun cancel(id: String) {}
}

class ItemRepository(
    private val dao: ItemDao,
    /** Characters whose cards and tasks are left out of the lists (the disabled ones). */
    private val hiddenCharacterIds: () -> Set<String> = { emptySet() },
    /** Emits when [hiddenCharacterIds] may have changed, so observed lists are read again. */
    private val hiddenChanges: Flow<Unit> = emptyFlow(),
    private val reminders: Reminders = object : Reminders {},
    private val clock: () -> Instant = Instant::now,
) {
    /** Writes run one at a time, in the order they were asked for, so a quick complete then undo lands in order. */
    private val writes = Mutex()

    /**
     * Saves [item]; an item already stored keeps its place in the order, a new one goes last, and a star is never lost to a stale copy. Times are
     * stamped here: createdAt on first save, completedAt on completing (cleared by an undo; a Routine
     * keeps the one it carries), doneAt on a step newly ticked.
     */
    suspend fun save(item: Item) = writes.withLock { write(item) }

    /** Saves [advanced], the Routine [occurrence] moved on to its next due day, and logs whether it was [done] or crossed. */
    suspend fun saveOccurrence(occurrence: Item, advanced: Item, done: Boolean, today: LocalDate) = writes.withLock {
        write(advanced)
        if (occurrence.isAppCard) return@withLock
        val outcome = if (done) TaskOutcome.Ticked else TaskOutcome.Crossed
        dao.log(entry(occurrence, occurrence.nextDueOn ?: today, outcome))
    }

    /** Saves [item] as it was before it was finished, and forgets what was logged for that. */
    suspend fun saveUndone(item: Item, today: LocalDate) = writes.withLock {
        write(item)
        if (item.cadence != null) dao.unlog(item.id, (item.nextDueOn ?: today).toEpochDay())
    }

    /** What was logged for the Routines of [characterId] since [since]. */
    suspend fun routineHistory(characterId: String, since: Instant): List<TaskHistoryEntity> = dao.routineHistory(characterId, since.toEpochMilli())

    /** Every task ticked, crossed or missed, oldest first. */
    suspend fun history(): List<TaskHistoryEntity> = dao.history()

    /** The history line for [item], a Routine's occurrence of [day] or a one-off with none. */
    private suspend fun entry(item: Item, day: LocalDate?, outcome: TaskOutcome): TaskHistoryEntity {
        val now = clock().toEpochMilli()
        val deadline = if (day != null) item.cadence?.deadlineOn(day, ZoneId.systemDefault()) else item.deadline
        return TaskHistoryEntity(
            itemId = item.id, occurrenceDay = day?.toEpochDay(), title = item.title, type = item.type.name,
            categoryId = item.categoryId, categoryName = dao.categoryName(item.categoryId) ?: Category.MAIN_NAME,
            characterId = item.characterId, createdAtMillis = item.createdAt?.toEpochMilli(), deadlineMillis = deadline?.toEpochMilli(),
            status = outcome.name, finishedAtMillis = now.takeIf { outcome != TaskOutcome.Missed }, loggedAtMillis = now,
        )
    }

    /**
     * Logs a one-off being ticked or crossed, and forgets it when it is open again. A Routine ended for good is not an
     * occurrence: its ticks are logged by [saveOccurrence].
     */
    private suspend fun logStatusChange(before: Item?, saved: Item) {
        if (before == null || before.status == saved.status || saved.cadence != null || saved.isAppCard) return
        dao.unlog(saved.id, null)
        when (saved.status) {
            ItemStatus.Completed -> dao.log(entry(saved, null, TaskOutcome.Ticked))
            ItemStatus.Archived -> dao.log(entry(saved, null, TaskOutcome.Crossed))
            ItemStatus.Active -> Unit
        }
    }

    private suspend fun write(item: Item) {
        val stored = dao.get(item.id)
        val now = clock()
        val before = stored?.toItem()
        val completedAt = when {
            item.status == ItemStatus.Completed -> before?.completedAt?.takeIf { before.status == ItemStatus.Completed } ?: now
            item.cadence != null -> item.completedAt
            else -> null
        }
        val steps = item.steps.map { step ->
            val earlier = before?.steps?.firstOrNull { it.id == step.id }
            step.copy(doneAt = if (step.done) earlier?.doneAt?.takeIf { earlier.done } ?: step.doneAt ?: now else null)
        }
        val position = stored?.position ?: ((dao.minPosition() ?: 0) - 1)
        val createdAt = before?.createdAt ?: item.createdAt ?: now.takeIf { stored == null }
        val saved = item.copy(steps = steps, createdAt = createdAt, completedAt = completedAt, starredAt = before?.starredAt ?: item.starredAt)
        dao.upsert(saved.toEntity(position))
        logStatusChange(before, saved)
        reminders.sync(saved)
    }

    /** Stores the order the user chose: [ids] first to last. Only these cards are touched, so other categories keep their places. */
    suspend fun reorder(ids: List<String>) = writes.withLock {
        val base = (dao.maxPosition() ?: 0) + 1
        ids.forEachIndexed { index, id -> dao.setPosition(id, base + index) }
    }

    /** Stars [id]; one already starred keeps its original place in the order. */
    suspend fun star(id: String) = writes.withLock {
        val stored = dao.get(id) ?: return@withLock
        if (stored.starredAtMillis == null) dao.upsert(stored.copy(starredAtMillis = clock().toEpochMilli()))
    }

    /** Every card and regular task that belongs to [characterId], whatever its status. */
    suspend fun byCharacter(characterId: String): List<Item> = dao.byCharacter(characterId).map { it.toItem() }

    suspend fun deleteByCharacter(characterId: String) = writes.withLock { dao.deleteByCharacter(characterId) }

    suspend fun delete(id: String) = writes.withLock {
        dao.delete(id)
        reminders.cancel(id)
    }

    suspend fun get(id: String): Item? = dao.get(id)?.toItem()

    /** Sets the reminder of every Active item again, a Routine due on a later day included; alarms do not survive a reboot or an update. */
    suspend fun resyncReminders() {
        allActive().forEach(reminders::sync)
    }

    /** Every Active item, a Routine due on a later day included, hidden characters' ones too. */
    suspend fun allActive(): List<Item> = dao.allActive().map { it.toItem() }

    /** Sets the reminder of [id] again from its saved state; a Routine whose reminder just went off moves on to its next due day. */
    suspend fun resyncReminder(id: String) {
        get(id)?.let(reminders::sync)
    }

    /** Items still to do: completed and archived ones are left out. */
    suspend fun active(today: LocalDate = LocalDate.now()): List<Item> =
        dao.active(today.toEpochDay()).map { it.toItem() }.visible()

    /** Active items, re-emitted whenever they change. */
    fun observeActive(today: LocalDate = LocalDate.now()): Flow<List<Item>> =
        dao.observeActive(today.toEpochDay()).visible()

    /** Active items in the category [categoryId], re-emitted whenever they change. */
    fun observeActive(today: LocalDate = LocalDate.now(), categoryId: String): Flow<List<Item>> =
        dao.observeActive(today.toEpochDay(), categoryId).visible()

    /** Main's Active items plus every Routine due by [today] from the other categories, so none has to be looked for. */
    fun observeMain(today: LocalDate = LocalDate.now()): Flow<List<Item>> =
        dao.observeMain(today.toEpochDay(), Category.MAIN_ID).visible()

    /** Puts [id] first in [categoryId]; it leaves the list it was in. */
    suspend fun moveToCategory(id: String, categoryId: String) = writes.withLock {
        if (dao.get(id) == null) return@withLock
        dao.setCategory(id, categoryId, (dao.minPosition(categoryId) ?: 0) - 1)
    }

    /** Items for a Recap: not archived, and either still active or completed at or after [since]. */
    suspend fun recapItems(since: Instant): List<Item> =
        dao.recapItems(since.toEpochMilli()).map { it.toItem() }.visible().filterNot { it.isChatCard }

    /** Every Active Routine, whatever its next due day, re-emitted whenever they change. */
    fun observeRoutines(): Flow<List<Item>> = dao.observeRoutines().visible()

    fun observeRecapItems(since: Instant): Flow<List<Item>> =
        dao.observeRecapItems(since.toEpochMilli()).visible().map { list -> list.filterNot { it.isChatCard } }

    private fun List<Item>.visible(): List<Item> = hiddenCharacterIds().let { hidden -> filter { it.characterId !in hidden } }

    private fun Flow<List<ItemEntity>>.visible(): Flow<List<Item>> =
        combine(hiddenChanges.onStart { emit(Unit) }) { list, _ -> list.map { it.toItem() }.visible() }

    /** Marks [field] as changed by the user, so a later parse leaves it alone. */
    suspend fun markEdited(id: String, field: IntakeField) {
        get(id)?.let { save(it.copy(editedFields = it.editedFields + field)) }
    }

    /** Applies a parse to the saved item, keeping what the user edited (and always the title). */
    suspend fun applyParse(id: String, parsed: ParsedItem, today: LocalDate = LocalDate.now()) {
        val item = get(id) ?: return
        val card = IntakeCard(
            item.type, item.title, item.completionCondition, item.deadline, editedFields = item.editedFields,
        )
        val merged = card.mergeParse(parsed)
        // A relative deadline names its day once, and never over a title the user wrote.
        val title = if (IntakeField.Title !in item.editedFields && merged.type == ItemType.Goal) {
            rewriteRelativeDeadline(item.title, clock().atZone(ZoneId.systemDefault()))
        } else item.title
        // The notification is tied to the deadline the agent read, so a user-edited deadline keeps none.
        val notify = IntakeField.Deadline !in item.editedFields
        val landed = item.copy(
            title = title, type = merged.type, deadline = merged.deadline, completionCondition = merged.completionCondition,
            notifyAt = parsed.notifyAt.takeIf { notify }, notifyText = parsed.notifyText.takeIf { notify },
        )
        save(merged.cadence?.takeIf { merged.type == ItemType.Routine }?.let { landed.asRoutine(it, today) } ?: landed)
    }

    /**
     * Applies a landed parse to [id]'s card. Sub-items are not stored as steps: the card's own text is the list.
     */
    suspend fun land(
        id: String,
        parsed: ParsedItem,
        today: LocalDate = LocalDate.now(),
    ): Item? {
        applyParse(id, parsed, today)
        return get(id)
    }

    /** Completing or skipping a Routine's occurrence: it moves on to its next due day and stays Active. */
    suspend fun advanceRoutine(id: String, today: LocalDate = LocalDate.now()) {
        get(id)?.let { save(it.advance(today).copy(completedAt = clock())) }
    }

    /**
     * A Routine whose due day passed without a tick or a dismiss is let go for that day: it moves to its first due day on
     * or after [today], earning and costing nothing (it is logged as missed), so the next occurrence comes in instead of the missed one staying.
     */
    suspend fun skipMissedRoutines(today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()) {
        dao.routines().map { it.toItem() }.forEach { item ->
            val cadence = item.cadence ?: return@forEach
            val due = item.nextDueOn ?: return@forEach
            if (!due.isBefore(today)) return@forEach
            val next = cadence.catchUp(due, today)
            writes.withLock {
                write(item.copy(nextDueOn = next, deadline = cadence.deadlineOn(next, zone)))
                // A coach the person switched off is not keeping count.
                if (item.characterId !in hiddenCharacterIds()) {
                    generateSequence(due) { cadence.nextDueAfter(it) }.takeWhile { it.isBefore(today) }
                        .forEach { day -> dao.logIfAbsent(entry(item, day, TaskOutcome.Missed)) }
                }
            }
        }
    }

    /**
     * Routines saved before the title parser understood their cadence (e.g. "every two weeks on Friday" stored as daily) take the
     * cadence their title states now, first due on or after [today]. One whose cadence the user picked keeps it.
     */
    suspend fun repairCadences(today: LocalDate = LocalDate.now()) {
        dao.routines().map { it.toItem() }.forEach { item ->
            if (item.type != ItemType.Routine || IntakeField.Cadence in item.editedFields) return@forEach
            val stated = RulesFallback.classify(item.title, clock().atZone(ZoneId.systemDefault())).cadence ?: return@forEach
            if (stated != item.cadence) save(item.asRoutine(stated, today))
        }
    }

    /**
     * Lists saved when a clock time's colon split the title ("today at 19:00, is the dinner") are read again: one the rules now
     * take for something else becomes it, with its deadline and reminder. A List the person edited, or that is still a List, stays.
     */
    suspend fun repairClockTimeLists(today: LocalDate = LocalDate.now()) {
        dao.activeLists().map { it.toItem() }.forEach { item ->
            if (item.type != ItemType.List || item.editedFields.isNotEmpty() || !CLOCK_TIME.containsMatchIn(item.title)) return@forEach
            val read = RulesFallback.classify(item.title, (item.createdAt ?: clock()).atZone(ZoneId.systemDefault()))
            if (read.type != ItemType.List) applyParse(item.id, read, today)
        }
    }

    suspend fun complete(id: String) = setStatus(id, ItemStatus.Completed)

    suspend fun archive(id: String) = setStatus(id, ItemStatus.Archived)

    private suspend fun setStatus(id: String, status: ItemStatus) {
        get(id)?.let { save(it.copy(status = status)) }
    }
}

/** The item a landed parse produces, with no steps: sub-items only decided its type. */
fun ParsedItem.toItems(id: String, today: LocalDate = LocalDate.now()): List<Item> {
    val card = toCard(id)
    val item = Item(card.id, card.type, card.title, deadline = deadline.takeIf { card.type != ItemType.List }, completionCondition = completionCondition, notifyAt = notifyAt, notifyText = notifyText)
    return listOf(if (card.type == ItemType.Routine && cadence != null) item.asRoutine(cadence!!, today) else item)
}

/** This item as a Routine on [cadence], first due on or after [today], with the deadline of that day. */
internal fun Item.asRoutine(cadence: Cadence, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Item {
    val due = cadence.firstDueFrom(today)
    return copy(type = ItemType.Routine, cadence = cadence, nextDueOn = due, deadline = cadence.deadlineOn(due, zone))
}

/** A Routine moved to the first due day after [today] (or after its own due day if that is later), so a missed occurrence never piles up. */
fun Item.advance(today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Item {
    val cadence = cadence ?: return this
    val due = cadence.nextDueAfter(maxOf(nextDueOn ?: today, today))
    return copy(nextDueOn = due, deadline = cadence.deadlineOn(due, zone), status = ItemStatus.Active)
}

private val CLOCK_TIME = Regex("""\d{1,2}:\d{2}""")
