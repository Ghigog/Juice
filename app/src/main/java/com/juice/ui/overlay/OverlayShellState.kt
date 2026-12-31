package com.juice.ui.overlay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.juice.core.card.CardFilter
import com.juice.core.card.CardOrder
import com.juice.core.card.filteredBy
import com.juice.core.card.sortedFor
import com.juice.core.card.withRoutinesFirst
import com.juice.core.category.Categories
import com.juice.core.category.Category
import com.juice.core.category.PaletteColour
import com.juice.core.category.categoryName
import com.juice.core.gesture.GesturePoint
import com.juice.core.intake.DATE_ONLY_TIME
import com.juice.core.intake.IntakeField
import com.juice.core.intake.ChipSpan
import com.juice.core.intake.ItemType
import com.juice.core.intake.ParsedItem
import com.juice.core.intake.RulesFallback
import com.juice.core.intake.reminderFor
import com.juice.core.intake.rewriteRelativeDeadline
import com.juice.core.intake.withDeadlineDay
import com.juice.core.intake.withInterval
import com.juice.core.intake.withIntervalDays
import com.juice.core.intake.withWeekday
import com.juice.core.model.Item
import com.juice.core.model.ItemStatus
import com.juice.core.routine.Cadence
import com.juice.core.character.CharacterRegistry
import com.juice.core.category.coachCategoryId
import com.juice.core.character.Character
import com.juice.data.CategoryRepository
import com.juice.data.CharacterRepository
import com.juice.data.CREATOR_CARD_ID
import com.juice.data.CoachCardKind
import com.juice.data.CreateResult
import com.juice.data.ItemRepository
import com.juice.data.PendingCoachCardStore
import com.juice.data.advance
import com.juice.data.asRoutine
import com.juice.data.toItems
import java.time.DayOfWeek
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The last ✓/✗, kept for [OverlayShellState.UNDO_WINDOW_MILLIS] so it can be taken back. */
data class Undo(val item: Item, val dismissed: Boolean)

/** The title being edited: which card, and the text typed so far. */
data class TitleEdit(val itemId: String, val text: String)

/** The chip whose picker is open: which card, and the [span] of its title the pick will replace. */
data class ChipPicker(val itemId: String, val span: ChipSpan)

/** The name field being open: for a new category, or for renaming [renaming]. */
data class CategoryNaming(val renaming: Category? = null, val colour: PaletteColour? = null)

/** State of the overlay: the Active items shown in the carousel and the pending undo. */
class OverlayShellState(
    private val repository: ItemRepository,
    private val scope: CoroutineScope,
    initial: List<Item> = emptyList(),
    private val onCompleted: (Item) -> Unit = {},
    private val onCompletionUndone: () -> Unit = {},
    /** Hands a saved capture to intake; true means a cloud parse is on its way. */
    private val onCaptured: suspend (Item) -> Boolean = { false },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /** The day the overlay opened; Routines due later stay out of the carousel. */
    val today: LocalDate = LocalDate.now(),
    /** Where coach cards are told apart and a dismissed meet card turns its character away; null when there are no characters. */
    private val characters: CharacterRepository? = null,
    /** Fires when a coach card is completed; the chat opens from here in a later ticket. */
    private val onCoachCardCompleted: (characterId: String, cardKind: CoachCardKind) -> Unit = { _, _ -> },
    /** Opens a chat with the character when its card is completed; [onFailed] is for the chat to call when the card should stay. */
    private val coachChatFor: (characterId: String, onFailed: () -> Unit, onConfirmed: () -> Unit) -> CoachChatState? = { _, _, _ -> null },
    /** Marks a coach card while its chat is open, so [restorePending] can bring it back after the process dies. */
    private val pendingCards: PendingCoachCardStore? = null,
    /** Every character, built-in and created, for finding the one a coach card belongs to. */
    private val registry: CharacterRegistry = CharacterRegistry { emptyList() },
    /** Where the character is generated, which calls the network. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** True for the Routines view's list: every Active Routine, finished for good by ✓/✗ instead of moving on. */
    private val listsRoutines: Boolean = false,
    /** The time a title is read against: "tomorrow" in an edited title, "next week" in a landed one. */
    private val clock: Clock = Clock.systemDefaultZone(),
    /** How the carousel is ordered; Custom keeps the dragged `position` order. */
    cardOrder: CardOrder = CardOrder.Custom,
    /** Called when a drag switches the order to Custom, so the setting can be saved. */
    private val onCustomOrder: () -> Unit = {},
    /** The person's categories; null keeps the overlay on Main alone. */
    private val categoryRepository: CategoryRepository? = null,
) {
    /** Every category, Main first. */
    var categories by mutableStateOf(Categories(listOf(MAIN)))
        private set

    /** The category whose cards are shown; always Main when the overlay opens. */
    var category by mutableStateOf(MAIN)
        private set

    private val categoryId = MutableStateFlow(Category.MAIN_ID)

    /** The name field, when open. */
    var categoryNaming by mutableStateOf<CategoryNaming?>(null)
        private set

    private fun show(target: Category) {
        category = target
        items = emptyList()
        categoryId.value = target.id
    }

    /** Moves to the next category; false on the last. */
    fun nextCategory(): Boolean {
        val next = categories.next(category.id) ?: return false
        show(next)
        return true
    }

    /** Moves to the previous category; false on Main. */
    fun previousCategory(): Boolean {
        val previous = categories.previous(category.id) ?: return false
        show(previous)
        return true
    }

    fun beginNewCategory() {
        categoryNaming = CategoryNaming()
    }

    /** Opens the sheet on the current category; Main's name is read-only but its colour can be chosen. */
    fun beginRename() {
        categoryNaming = CategoryNaming(category, categories.colourOf(category.id))
    }

    fun cancelNaming() {
        categoryNaming = null
    }

    /**
     * Creates or renames with [text] and applies [colour] (a palette accent) to the renamed category; a blank name
     * changes no name. Main keeps its name. A new category is opened, empty.
     */
    fun saveNaming(text: String, colour: Int? = null) {
        val naming = categoryNaming ?: return
        categoryNaming = null
        val repo = categoryRepository ?: return
        val renaming = naming.renaming
        if (renaming != null) {
            val name = if (renaming.id == Category.MAIN_ID) null else categoryName(text)
            val renamed = renaming.copy(name = name ?: renaming.name, colour = colour ?: renaming.colour)
            categories = Categories(categories.list.map { if (it.id == renamed.id) renamed else it })
            if (category.id == renamed.id) category = renamed
            scope.launch {
                if (name != null) repo.rename(renamed.id, name)
                if (colour != null) repo.setColour(renamed.id, colour)
            }
        } else {
            val name = categoryName(text) ?: return
            scope.launch {
                val created = repo.create(name) ?: return@launch
                if (categories.indexOf(created.id) < 0) categories = Categories(categories.list + created)
                show(created)
            }
        }
    }

    /** Deletes the category the sheet is open on and goes to Main, where its cards move; Main itself is never deleted. */
    fun deleteNaming() {
        val id = categoryNaming?.renaming?.id ?: return
        if (id == Category.MAIN_ID) return
        categoryNaming = null
        val repo = categoryRepository ?: return
        held = null
        categories = Categories(categories.list.filterNot { it.id == id })
        moveUndoToMain(id)
        if (routinesState.isInitialized()) routines.moveUndoToMain(id)
        if (category.id == id) show(categories.list.first())
        scope.launch { repo.delete(id) }
    }

    /** An undo after its category [id] is deleted brings the card back on Main instead of nowhere. */
    private fun moveUndoToMain(id: String) {
        undo = undo?.let { if (it.item.categoryId == id) it.copy(item = it.item.copy(categoryId = Category.MAIN_ID)) else it }
    }

    /** Moves [id] to [toIndex] (never before Main) and saves the order; false when the order did not change. */
    fun moveCategory(id: String, toIndex: Int): Boolean = apply(categories.move(id, toIndex))

    /** One place earlier, for accessibility actions; false when already as early as it goes. */
    fun moveCategoryEarlier(id: String): Boolean = apply(categories.moveEarlier(id))

    /** One place later, for accessibility actions; false when already last. */
    fun moveCategoryLater(id: String): Boolean = apply(categories.moveLater(id))

    private fun apply(moved: Categories): Boolean {
        if (moved == categories) return false
        categories = moved
        categoryRepository?.let { repo -> scope.launch { repo.reorder(moved.list.map { it.id }) } }
        return true
    }

    /** Moves the held card to the top of the neighbouring category and goes there; false when nothing is held or there is no neighbour. */
    fun carryHeld(forward: Boolean): Boolean {
        val card = items.firstOrNull { it.id == held } ?: return false
        val neighbour = (if (forward) categories.next(category.id) else categories.previous(category.id)) ?: return false
        held = null
        show(neighbour)
        items = listOf(card.copy(categoryId = neighbour.id))
        scope.launch { repository.moveToCategory(card.id, neighbour.id) }
        return true
    }

    private var currentOrder by mutableStateOf(cardOrder)
    val cardOrder: CardOrder get() = currentOrder
    var items by mutableStateOf(initial.arranged())
        private set

    /** [sortedFor] the order; on Main, due Routines from every category are then put first so they are seen at once. */
    private fun List<Item>.arranged(): List<Item> =
        sortedFor(currentOrder).routinesFirstOnMain()

    private fun List<Item>.routinesFirstOnMain(): List<Item> =
        if (!listsRoutines && category.id == Category.MAIN_ID) withRoutinesFirst() else this

    /** The narrowing in force; only the types the person floated, and never saved between overlay sessions. */
    var filter by mutableStateOf(CardFilter())
        private set

    /** The cards the carousel shows: [items] narrowed by [filter]. Every carousel index refers to this list. */
    val shown: List<Item> get() = items.filteredBy(filter)

    /** Narrows the carousel to titles containing [query]; a blank query clears the search. */
    fun search(query: String) {
        filter = filter.copy(query = query.trim().ifEmpty { null })
    }

    /** Stops searching; false when no search was active. */
    fun clearSearch(): Boolean {
        if (filter.query == null) return false
        filter = filter.copy(query = null)
        return true
    }

    /** Floats [type] to the filter, beside any already floating; false when it already floats. */
    fun floatType(type: ItemType): Boolean {
        if (type in filter.types) return false
        filter = filter.copy(types = filter.types + type)
        return true
    }

    /** Lets [type] sink back and stops filtering by it; false when it was not floating. */
    fun releaseType(type: ItemType): Boolean {
        if (type !in filter.types) return false
        filter = filter.copy(types = filter.types - type)
        return true
    }

    /** Switches the order and re-sorts the cards on screen at once. */
    fun setCardOrder(order: CardOrder) {
        if (order == cardOrder) return
        currentOrder = order
        items = items.arranged()
        if (routinesState.isInitialized()) routines.setCardOrder(order)
    }
    var undo by mutableStateOf<Undo?>(null)
        private set

    /** The open title editor, if any; held here so a tap outside the card can save it. */
    var titleEdit by mutableStateOf<TitleEdit?>(null)
        private set

    fun beginTitleEdit(item: Item) {
        titleEdit = TitleEdit(item.id, item.title)
    }

    fun changeTitleEdit(text: String) {
        titleEdit = titleEdit?.copy(text = text)
    }

    fun endTitleEdit() {
        titleEdit = null
    }

    /** Saves the open title edit and ends it; false when no title is being edited. */
    fun commitTitleEdit(): Boolean {
        val edit = titleEdit ?: return false
        items.firstOrNull { it.id == edit.itemId }?.let { setTitle(it, edit.text) }
        titleEdit = null
        return true
    }

    /** The open chip picker, if any. */
    var chipPicker by mutableStateOf<ChipPicker?>(null)
        private set

    fun openChipPicker(item: Item, span: ChipSpan) {
        chipPicker = ChipPicker(item.id, span)
    }

    fun dismissChipPicker() {
        chipPicker = null
    }

    /** The id of the Routine whose Repeat picker is open, if any. */
    var repeatPickerItemId by mutableStateOf<String?>(null)
        private set

    fun openRepeatPicker(item: Item) {
        repeatPickerItemId = item.id
    }

    /** The id of the Routine whose time picker is open, if any. */
    var timePickerItemId by mutableStateOf<String?>(null)
        private set

    /** Swaps the Repeat picker for the time picker of [item]. */
    fun openTimePicker(item: Item) {
        repeatPickerItemId = null
        timePickerItemId = item.id
    }

    fun dismissTimePicker() {
        timePickerItemId = null
    }

    fun dismissRepeatPicker() {
        repeatPickerItemId = null
    }

    /** True while a chip, Repeat or time picker is open. */
    val pickerOpen: Boolean get() = chipPicker != null || repeatPickerItemId != null || timePickerItemId != null

    /** Closes whichever picker is open. */
    fun dismissPickers() {
        chipPicker = null
        repeatPickerItemId = null
        timePickerItemId = null
    }

    /** True while a card's title is being edited; the shell hides the capture field meanwhile. */
    val editingTitle: Boolean get() = titleEdit != null

    /** The coach chat shown over the carousel, if one is open. */
    var coachChat by mutableStateOf<CoachChatState?>(null)
        private set

    /** The creator flow shown over the carousel, if the creator card is open. */
    var creator by mutableStateOf<CreatorState?>(null)
        private set

    /** Id of the card picked up to be moved, if any. */
    var held by mutableStateOf<String?>(null)
        private set

    /** Index the held card would take if dropped now: that of the card at the focal dot. */
    var target by mutableStateOf(0)
        private set

    /** Ids of captured cards whose cloud parse has not landed yet. */
    var parsing by mutableStateOf(emptySet<String>())
        private set

    /** The Routine card that just left the carousel because it is not due today, while it drains into the Routines button. */
    var draining by mutableStateOf<Item?>(null)
        private set

    fun drainDone() {
        draining = null
    }

    /** [items] with a new [card] at its sorted place in Newest and Oldest, and at the top in Custom (below Main's due Routines). */
    private fun placed(card: Item): List<Item> = (listOf(card) + items).arranged()

    /** Shows a new Note card at once (first in the carousel) and saves it in the background. */
    fun capture(text: String): Item? {
        val title = text.trim()
        if (title.isEmpty()) return null
        val note = Item(newId(), ItemType.Note, title, categoryId = category.id, createdAt = clock.instant())
        items = placed(note)
        scope.launch {
            repository.save(note)
            if (onCaptured(note)) {
                parsing = parsing + note.id
                delay(PARSE_PATIENCE_MILLIS)
                parsing = parsing - note.id
            }
        }
        return note
    }

    /** The Routines view's list, over the same repository; the carousel's own list is not touched by it. */
    private val routinesState = lazy {
        OverlayShellState(
            repository, scope, onCompleted = onCompleted, onCompletionUndone = onCompletionUndone,
            today = today, clock = clock, io = io, listsRoutines = true, cardOrder = cardOrder,
        )
    }
    val routines: OverlayShellState by routinesState

    private var observingRoutines = false

    /** Keeps the cards in step with the repository, so a parse landing later updates an open card. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe() {
        // The Routines view calls this each time it opens; one collector is enough.
        if (listsRoutines) {
            if (observingRoutines) return
            observingRoutines = true
        }
        if (!listsRoutines) categoryRepository?.let { repo ->
            scope.launch {
                repo.observe().collect { list ->
                    categories = Categories(list)
                    list.firstOrNull { it.id == category.id }?.let { category = it }
                }
            }
        }
        scope.launch {
            (if (listsRoutines) repository.observeRoutines() else categoryId.flatMapLatest { if (it == Category.MAIN_ID) repository.observeMain(today) else repository.observeActive(today, it) }).collect { saved ->
                val flowOpen = creator != null
                val byId = saved.filterNot { flowOpen && it.id == CREATOR_CARD_ID }.associateBy { it.id }
                val landed = parsing.filter { id ->
                    val before = items.firstOrNull { it.id == id }
                    val after = byId[id]
                    after != null && (after.type != before?.type || after.deadline != before.deadline)
                }
                if (landed.isNotEmpty()) parsing = parsing - landed.toSet()
                // A Routine that left only because it is not due today drains into the Routines button; finish() has already taken its card out of items.
                if (!listsRoutines) {
                    items.firstOrNull { it.id !in byId && it.type == ItemType.Routine && it.cadence != null && it.nextDueOn?.isAfter(today) == true }
                        ?.let { draining = it }
                }
                val known = items.mapNotNull { byId[it.id] }
                val added = byId.values.filter { s -> items.none { it.id == s.id } }
                items = (known + added).arranged()
            }
        }
    }

    /** Picks [item] up to move it; the list keeps scrolling while it is held. */
    fun pickUp(item: Item, at: Int = items.indexOfFirst { it.id == item.id }) {
        // Indices of the shown list would move hidden cards, so a filter turns reordering off.
        if (at < 0 || filter.isActive) return
        held = item.id
        target = at
    }

    /** Where the held card would land: the index of the card at the focal dot. */
    fun moveTarget(index: Int) {
        target = index.coerceIn(0, items.lastIndex.coerceAtLeast(0))
    }

    /** Puts the held card down without moving it. */
    fun cancelHold() {
        held = null
    }

    /** Moves the held card to the target index and saves the order. False when the order is unchanged. */
    fun drop(): Boolean {
        val card = items.firstOrNull { it.id == held }
        held = null
        card ?: return false
        val rest = items.filterNot { it.id == card.id }
        val reordered = rest.take(target) + card + rest.drop(target)
        if (reordered == items) return false
        items = reordered
        if (cardOrder != CardOrder.Custom) {
            currentOrder = CardOrder.Custom
            onCustomOrder()
        }
        scope.launch { repository.reorder(reordered.map { it.id }) }
        return true
    }

    /** The user picks a type; a late parse will not change it. */
    fun setType(item: Item, type: ItemType) = edit(item.id, IntakeField.Type) {
        when {
            // A List has no deadline or cadence.
            type == ItemType.List -> it.copy(type = type, cadence = null, nextDueOn = null, deadline = null)
            // Leaving Routine ends the recurrence.
            type != ItemType.Routine -> it.copy(type = type, cadence = null, nextDueOn = null)
            // A new Routine keeps the cadence its title states, else recurs daily from today.
            it.cadence == null -> RulesFallback.classify(it.title, now()).cadence?.let { cadence -> it.asRoutine(cadence, today) }
                ?: it.copy(type = type, cadence = Cadence(DayOfWeek.values().toSet()), nextDueOn = today)
            else -> it.copy(type = type)
        }
    }

    private fun now() = clock.instant().atZone(ZoneId.systemDefault())

    /** The user rewrites a title; it is saved as typed, the card is sorted again by what it now says, and a late parse never changes it. */
    fun setTitle(item: Item, title: String) {
        val edited = title.trim()
        if (edited.isEmpty() || edited == item.title) return
        val parsed = RulesFallback.classify(edited, now())
        edit(item.id, IntakeField.Title) {
            val retitled = it.copy(title = edited, type = parsed.type, deadline = parsed.deadline, cadence = null, nextDueOn = null)
            parsed.cadence?.takeIf { parsed.type == ItemType.Routine }?.let { cadence -> retitled.asRoutine(cadence, today) } ?: retitled
        }
    }

    /** The user picks a new deadline [day] on the deadline chip [span]; the title says it and a late parse will not change it. */
    fun setDeadlineDay(item: Item, span: ChipSpan, day: LocalDate) =
        rewriteChip(item, span, IntakeField.Deadline) { withDeadlineDay(it, span, day, now()) }

    /** The user picks the interval [weeks] on the interval chip [span]. */
    fun setCadenceInterval(item: Item, span: ChipSpan, weeks: Int) =
        rewriteChip(item, span, IntakeField.Cadence) { withInterval(it, span, weeks) }

    /** The user picks the interval [days] on the interval chip [span]. */
    fun setCadenceIntervalDays(item: Item, span: ChipSpan, days: Int) =
        rewriteChip(item, span, IntakeField.Cadence) { withIntervalDays(it, span, days) }

    /** The user picks a [cadence] for a Routine from its Repeat picker; the title is untouched and a late parse will not undo it. */
    fun setCadence(item: Item, cadence: Cadence) {
        repeatPickerItemId = null
        edit(item.id, IntakeField.Cadence) { it.asRoutine(cadence, today) }
    }

    /**
     * The user picks the [time] of day a Routine is due, or none; it keeps its days and due day, and its reminder and the
     * handle's turning follow the new time.
     */
    fun setCadenceTime(item: Item, time: LocalTime?) {
        timePickerItemId = null
        val cadence = items.firstOrNull { it.id == item.id }?.cadence ?: return
        edit(item.id, IntakeField.Cadence) {
            val timed = cadence.copy(time = time)
            it.copy(cadence = timed, deadline = it.nextDueOn?.let { due -> timed.deadlineOn(due, clock.zone) })
        }
    }

    /** The user picks the weekday [to] on the weekday chip [span]. */
    fun setCadenceWeekday(item: Item, span: ChipSpan, to: DayOfWeek) =
        rewriteChip(item, span, IntakeField.Cadence) { withWeekday(it, span, to) }

    /** Rewrites the title of [item] and sorts it again by what it now says; marks [field], not Title, as the user's. */
    private fun rewriteChip(item: Item, span: ChipSpan, field: IntakeField, rewrite: (String) -> String) {
        chipPicker = null
        val current = items.firstOrNull { it.id == item.id } ?: return
        // The title may have changed since the chip was tapped; a span past its end no longer names a word in it.
        if (span.range.last >= current.title.length) return
        val title = rewrite(current.title)
        val parsed = RulesFallback.classify(title, now())
        edit(item.id, field) {
            val retitled = it.copy(title = title, type = parsed.type, deadline = parsed.deadline, cadence = null, nextDueOn = null)
            parsed.cadence?.takeIf { parsed.type == ItemType.Routine }?.let { cadence -> retitled.asRoutine(cadence, today) } ?: retitled
        }
    }

    /** Applies a user edit on screen and saves the whole card in one write, so quick edits land in order. */
    private fun edit(id: String, field: IntakeField, change: (Item) -> Item) {
        val edited = items.firstOrNull { it.id == id }?.let {
            // Re-timing an item cancels the agent's reminder for the old time; it is not asked again.
            val changed = change(it).copy(editedFields = it.editedFields + field)
            when {
                field == IntakeField.Cadence -> changed.copy(notifyAt = null, notifyText = null)
                field == IntakeField.Deadline || changed.deadline != it.deadline -> changed.withReminderForDeadline()
                else -> changed
            }
        } ?: return
        items = items.map { if (it.id == id) edited else it }.arranged()
        scope.launch { repository.save(edited) }
    }

    /** A new reminder for the card's deadline, none when it has no deadline or the reminder time has passed. */
    private fun Item.withReminderForDeadline(): Item {
        val zoned = deadline?.atZone(ZoneId.systemDefault())
        val at = zoned?.let { reminderFor(it, now(), it.toLocalTime() != DATE_ONLY_TIME, type) }?.toInstant()
        return copy(notifyAt = at, notifyText = if (at != null) title else null)
    }

    /** Swaps the captured card [id] for what its parse produced: the card as the parse built it. */
    fun land(id: String, parsed: ParsedItem) {
        val at = items.indexOfFirst { it.id == id }
        if (at < 0) return
        val old = items[at]
        val built = parsed.toItems(id, today).first()
        val landed = when {
            IntakeField.Title in old.editedFields -> built.copy(title = old.title)
            built.type == ItemType.Goal -> built.copy(title = rewriteRelativeDeadline(built.title, now()))
            else -> built
        }
        val placed = landed.copy(createdAt = landed.createdAt ?: old.createdAt, starredAt = landed.starredAt ?: old.starredAt)
        items = (items.take(at) + placed + items.drop(at + 1)).arranged()
        scope.launch { repository.save(placed) }
    }

    /** Pins [item] after the cards starred before it and before the rest; one already starred keeps its place. */
    fun star(item: Item) {
        val current = items.firstOrNull { it.id == item.id } ?: return
        if (current.starredAt != null) return
        val starred = current.copy(starredAt = clock.instant())
        items = (items.map { if (it.id == item.id) starred else it })
            .sortedWith(compareBy({ it.starredAt == null }, { it.starredAt })).routinesFirstOnMain()
        scope.launch { repository.star(item.id) }
    }

    /** Completes a card; always does. */
    fun complete(item: Item): Boolean {
        if (item.id == CREATOR_CARD_ID) {
            items = items.filterNot { it.id == item.id }
            creator = CreatorState()
            return true
        }
        finish(item, ItemStatus.Completed, dismissed = false)
        onCompleted(item)
        coachCard(item)?.let { (id, kind) ->
            onCoachCardCompleted(id, kind)
            if (kind == CoachCardKind.Meet) registry.byId(id)?.let { coach -> meetCoach(coach) }
            pendingCards?.add(item.id)
            coachChat = coachChatFor(
                id,
                { pendingCards?.remove(item.id); putBack(item, completed = true) },
                {
                    pendingCards?.remove(item.id)
                    showCoachCategory(id)
                },
            )?.also { it.start() } ?: run { pendingCards?.remove(item.id); null }
        }
        return true
    }

    /** Makes the coach's category and adds it after the last one, staying on the current category. */
    private fun meetCoach(coach: Character) {
        val repo = characters ?: return
        scope.launch {
            withContext(io) { repo.meet(coach) }
            addCoachCategory(coach.id)
        }
    }

    /** Adds the coach's category to [categories] when the saved list has not already brought it. */
    private suspend fun addCoachCategory(characterId: String) {
        if (categories.indexOf(coachCategoryId(characterId)) >= 0) return
        val created = withContext(io) { categoryRepository?.get(coachCategoryId(characterId)) } ?: return
        if (categories.indexOf(created.id) < 0) categories = Categories(categories.list + created)
    }

    /** After Confirm, moves to the coach's category so the new cards are seen landing there. */
    private fun showCoachCategory(characterId: String) {
        val id = coachCategoryId(characterId)
        if (category.id == id) return
        scope.launch {
            addCoachCategory(characterId)
            categories.list.firstOrNull { it.id == id }?.let { show(it) }
        }
    }

    /** Generates a coach for [hobby]; its meet card joins the carousel and the creator card is used up. On failure the error shows and nothing is saved. */
    fun createCharacter(hobby: String) {
        val flow = creator ?: return
        val repo = characters ?: return
        if (flow.busy || hobby.isBlank()) return
        flow.busy = true
        flow.error = null
        flow.limitReached = false
        scope.launch {
            val result = withContext(io) { repo.createCharacter(hobby.trim()) }
            flow.busy = false
            when (result) {
                is CreateResult.Created -> {
                    repo.consumeCreatorCard()
                    addCoachCategory(result.character.id)
                    repo.meetCard(result.character.id)?.let { card -> if (items.none { it.id == card.id }) items = placed(card) }
                    creator = null
                }
                is CreateResult.Failed -> flow.error = result.message
                CreateResult.LimitReached -> flow.limitReached = true
            }
        }
    }

    /** Closes the creator; the creator card comes back to the carousel. */
    fun cancelCreator() {
        if (creator == null) return
        creator = null
        scope.launch { repository.get(CREATOR_CARD_ID)?.let { putBack(it, completed = false) } }
    }

    private fun coachCard(item: Item): Pair<String, CoachCardKind>? {
        val id = item.characterId ?: return null
        return characters?.cardKind(item)?.let { id to it }
    }

    /** A dismissed Routine skips this occurrence, a check-in card waits for its next turn, a coach meet card dismisses its character; any other item is archived. */
    fun dismiss(item: Item) {
        val coach = coachCard(item)
        if (coach?.second != CoachCardKind.Meet) {
            finish(item, ItemStatus.Archived, dismissed = true)
            if (coach?.second == CoachCardKind.CheckIn) scope.launch { characters?.dismissCheckIn(coach.first, clock.instant()) }
            return
        }
        val character = registry.byId(coach.first)
        if (character == null) return finish(item, ItemStatus.Archived, dismissed = true)
        items = items.filterNot { it.id == item.id }
        scope.launch { characters?.dismiss(character) }
    }

    /** Brings back every coach card whose chat was open when the overlay last stopped, and clears the markers. */
    fun restorePending() {
        val ids = pendingCards?.ids().orEmpty()
        if (ids.isEmpty()) return
        scope.launch {
            ids.forEach { id ->
                repository.get(id)?.let { repository.save(it.copy(status = ItemStatus.Active)) }
                pendingCards?.remove(id)
            }
        }
    }

    /** Puts the undone item back where it was in the carousel. */
    fun undoLast() {
        val pending = undo ?: return
        putBack(pending.item, completed = !pending.dismissed)
    }

    /** Returns [item] to the carousel and the repository, taking back the Juice it earned if it was [completed]. */
    private fun putBack(item: Item, completed: Boolean) {
        if (undo?.item?.id == item.id) undo = null
        if (completed) onCompletionUndone()
        items = (items.filterNot { it.id == item.id } + item).sortedBy { order[it.id] ?: Int.MAX_VALUE }
        // Undispatched, so it queues for the write lock right after the save it undoes.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { repository.saveUndone(item, today) }
    }

    fun expireUndo(expired: Undo) {
        if (undo == expired) undo = null
    }

    private val order = HashMap<String, Int>()

    private fun finish(item: Item, status: ItemStatus, dismissed: Boolean, restore: Item = item) {
        items.forEachIndexed { index, it -> order[it.id] = index }
        items = items.filterNot { it.id == item.id }
        undo = Undo(restore, dismissed)
        // A Routine moves on to its next due day and stays Active instead of finishing, except in the Routines view.
        val recurs = !listsRoutines && item.type == ItemType.Routine && item.cadence != null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (recurs) repository.saveOccurrence(item, item.advance(today), done = !dismissed, today) else repository.save(item.copy(status = status))
        }
    }

    companion object {
        private val MAIN = Category(Category.MAIN_ID, Category.MAIN_NAME)

        const val UNDO_WINDOW_MILLIS = 10_000L

        /** How long a card shows that a cloud parse is running before giving up on showing it. */
        const val PARSE_PATIENCE_MILLIS = 15_000L
    }
}

enum class Swipe { LEFT, RIGHT }

/**
 * The direction of a mostly-horizontal swipe, or null when [stroke] is too short or too tall to be one
 * (a drawn ✓ or ✗ is as high as it is wide). [minDistance] is the least sideways travel.
 */
fun swipeOf(stroke: List<GesturePoint>, minDistance: Double): Swipe? {
    if (stroke.size < 2) return null
    val dx = stroke.last().x - stroke.first().x
    val height = stroke.maxOf { it.y } - stroke.minOf { it.y }
    if (abs(dx) < minDistance || height > abs(dx) * 0.35) return null
    return if (dx > 0) Swipe.RIGHT else Swipe.LEFT
}

/** The creator card opened: [busy] while a coach is being made, [error] when that failed. */
class CreatorState {
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    /** The person already keeps as many coaches as they can; the card shows the limit copy. */
    var limitReached by mutableStateOf(false)
}
