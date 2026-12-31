package com.juice.data

import com.juice.core.category.Category
import com.juice.core.category.coachCategoryId
import com.juice.core.character.Availability
import com.juice.core.character.Character
import com.juice.core.character.CharacterRegistry
import com.juice.core.character.CharacterState
import com.juice.core.character.Characters
import com.juice.core.character.CharacterTransitions
import com.juice.core.character.CoachProgress
import com.juice.core.character.CoachTask
import com.juice.core.character.TaskProgress
import com.juice.core.intake.ItemType
import com.juice.core.memory.Memory
import com.juice.core.model.Item
import com.juice.core.model.ItemStatus
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Which of a character's cards an item is. */
enum class CoachCardKind { Meet, CheckIn, Chat }

private const val CHAT_CARD_PREFIX = "chat-"

/** True for the cards Juice makes itself, to meet, chat or check in with a coach or to create one; they are not tasks. */
val Item.isAppCard: Boolean
    get() = id == CREATOR_CARD_ID || characterId != null && (id == "meet-$characterId" || id == "checkin-$characterId" || isChatCard)

/** True for the card that always waits in a coach's category to start a chat; it is not something to do. */
val Item.isChatCard: Boolean get() = characterId != null && id == CHAT_CARD_PREFIX + characterId

sealed interface CreateResult {
    data class Created(val character: Character) : CreateResult
    data class Failed(val message: String) : CreateResult
    data object LimitReached : CreateResult
}

const val CREATOR_CARD_ID = "creator"

/** A character's saved state together with the cards that belong to it. */
class CharacterRepository(
    private val store: CharacterStore,
    private val items: ItemRepository,
    private val conversations: ConversationStore? = null,
    private val memory: MemoryStore? = null,
    private val created: CreatedCharacterStore? = null,
    private val generator: PersonaGenerator? = null,
    private val categories: CategoryRepository? = null,
) {
    /** Every built-in character plus the ones the player created. */
    fun registry(): CharacterRegistry = CharacterRegistry { created?.list().orEmpty() }

    /** Generates a character for [hobby], saves it and adds its meet card; saves nothing and returns the error when refused or failed. */
    suspend fun createCharacter(hobby: String): CreateResult {
        val store = created ?: return CreateResult.Failed("Creating characters is not available")
        val gen = generator ?: return CreateResult.Failed("Creating characters is not available")
        if (store.list().size >= Characters.MAX_CREATED_CHARACTERS) return CreateResult.LimitReached
        return when (val result = gen.generate(hobby)) {
            is GenerationResult.Failure -> CreateResult.Failed(result.message)
            is GenerationResult.Success -> {
                store.add(result.character)
                this.store.save(result.character.id, CharacterState(availability = Availability.MetPending))
                categories?.ensureCoach(result.character.id, result.character.name)
                items.save(meetCard(result.character))
                CreateResult.Created(result.character)
            }
        }
    }

    /**
     * Adds the one creator card once [level] reaches [Characters.CREATOR_UNLOCK_LEVEL] and the cap is not reached.
     * It is made once: after it is used or dismissed it stays archived or completed and is never made again.
     * Below that level an unused creator card, handed out early by an older build, is taken back until then.
     */
    suspend fun createCreatorCardIfDue(level: Int) {
        if (level < Characters.CREATOR_UNLOCK_LEVEL) {
            if (items.get(CREATOR_CARD_ID)?.status == ItemStatus.Active) items.delete(CREATOR_CARD_ID)
            return
        }
        if ((created?.list()?.size ?: return) >= Characters.MAX_CREATED_CHARACTERS) return
        if (items.get(CREATOR_CARD_ID) != null) return
        items.save(Item(CREATOR_CARD_ID, ItemType.Task, "Summon a new coach"))
    }

    /** The creator card is used up: it leaves the deck for good. */
    suspend fun consumeCreatorCard() = items.archive(CREATOR_CARD_ID)

    /** The meet card of [characterId], if it is still there. */
    suspend fun meetCard(characterId: String): Item? = items.get("meet-$characterId")

    /** Removes a created character with its cards, routines, chat, notes and saved state. */
    suspend fun deleteCharacter(id: String) {
        items.deleteByCharacter(id)
        conversations?.clear(id)
        memory?.deleteCharacter(id)
        store.clear(id)
        created?.remove(id)
        categories?.delete(coachCategoryId(id))
    }

    fun state(characterId: String): CharacterState = store.load(characterId)

    /** Unlocks [character] once [level] is high enough and adds its meet card; asking again adds nothing. */
    suspend fun unlockAtLevel(character: Character, level: Int) {
        val before = state(character.id)
        val after = CharacterTransitions.onLevel(before, character, level)
        if (after == before) return
        store.save(character.id, after)
        items.save(meetCard(character))
    }

    /** Makes the category of [character], where its routines and cards live, with its chat card; meeting again changes nothing. */
    suspend fun meet(character: Character) {
        categories?.ensureCoach(character.id, character.name)
        ensureChatCard(character)
    }

    /**
     * Keeps one card to talk to [character] last in its category: the check-in card while one is due, else the chat card.
     * With no category (not met yet, or deleted by the person) or the character turned away, there is none.
     */
    suspend fun ensureChatCard(character: Character) {
        val id = chatCardId(character)
        val existing = items.get(id)
        val state = state(character.id)
        if (state.disabled) return
        val wanted = !state.dismissed && categories?.get(coachCategoryId(character.id)) != null &&
            items.get(checkInCardId(character))?.status != ItemStatus.Active
        if (!wanted) {
            if (existing?.status == ItemStatus.Active) items.delete(id)
            return
        }
        if (existing?.status == ItemStatus.Active) return
        // A used card is replaced, not reopened, so it is a new card with its own time.
        if (existing != null) items.delete(id)
        items.save(Item(id, ItemType.Task, "Chat with ${character.name}", characterId = character.id, categoryId = coachCategoryId(character.id)))
        items.reorder(listOf(id))
    }

    /**
     * Once per install, moves the coaches' cards (not meet or creator cards) that sit in Main into their coach's category;
     * coaches no longer in the registry are skipped. Later runs move nothing, so a card the person moves back stays.
     */
    suspend fun moveCoachCardsOutOfMain() {
        if (store.coachCardsMoved()) return
        registry().all().forEach { coach ->
            items.byCharacter(coach.id).filter { it.categoryId == Category.MAIN_ID && cardKind(it) != CoachCardKind.Meet }.forEach { item ->
                categories?.ensureCoach(coach.id, coach.name)
                items.moveToCategory(item.id, coachCategoryId(coach.id))
            }
        }
        store.markCoachCardsMoved()
    }

    /** The player turned the meet card away; it goes, and can come back with [restore]. */
    suspend fun dismiss(character: Character) {
        store.save(character.id, CharacterTransitions.dismiss(state(character.id)))
        items.delete(meetCardId(character))
    }

    /** Whether [character] can be restored: dismissed, or lost (unlocked with no card and no conversation). */
    suspend fun canRestore(character: Character): Boolean = state(character.id).let { it.dismissed || isLost(character, it) }

    /** Brings a dismissed or lost character back with a fresh meet card. */
    suspend fun restore(character: Character) {
        val before = state(character.id)
        if (!before.dismissed) {
            if (isLost(character, before)) {
                store.save(character.id, before.copy(availability = Availability.MetPending))
                items.save(meetCard(character))
            }
            return
        }
        val restored = CharacterTransitions.restore(before)
        if (restored.availability == Availability.Locked) {
            store.save(character.id, restored)
            return
        }
        store.save(character.id, restored.copy(availability = Availability.MetPending))
        items.save(meetCard(character))
    }

    /** Hides [character]: its cards, tasks and chat go from the lists and no new card is made, but all it has stays stored, except its notes. */
    suspend fun disable(character: Character) {
        store.save(character.id, CharacterTransitions.disable(state(character.id)))
        memory?.deleteCharacter(character.id)
    }

    /** Everything the characters remember about the player. */
    fun memory(): Memory = memory?.load() ?: Memory()

    /** Forgets every note, shared and per character. */
    fun clearMemory() {
        memory?.clearAll()
    }

    /** Shows a disabled [character] again, with everything it had. */
    suspend fun enable(character: Character) {
        store.save(character.id, CharacterTransitions.enable(state(character.id)))
    }

    /** Starts [character] over: its items and saved conversation are deleted and it is enabled and new, with a fresh meet card when [level] unlocks it. Not for a locked one. */
    suspend fun reset(character: Character, level: Int) {
        if (state(character.id).availability == Availability.Locked) return
        items.deleteByCharacter(character.id)
        categories?.delete(coachCategoryId(character.id))
        conversations?.clear(character.id)
        store.save(character.id, CharacterState())
        unlockAtLevel(character, level)
    }

    /** Applies a validated proposal: new Routines and one-off Tasks are added, changed ones updated, removed ones deleted. */
    suspend fun createTasks(
        characterId: String,
        tasks: List<CoachTask>,
        today: LocalDate = LocalDate.now(),
        newId: () -> String = { UUID.randomUUID().toString() },
    ) {
        // The person may have deleted the coach's category; new cards need it back to be seen.
        if (tasks.any { it is CoachTask.Add || it is CoachTask.Once }) registry().byId(characterId)?.let { meet(it) }
        tasks.forEach { task ->
            when (task) {
                is CoachTask.Add ->
                    items.save(Item(newId(), ItemType.Routine, task.title, characterId = characterId, categoryId = coachCategoryId(characterId)).asRoutine(task.cadence, today))
                is CoachTask.Once ->
                    items.save(Item(newId(), ItemType.Task, task.title, characterId = characterId, categoryId = coachCategoryId(characterId)))
                is CoachTask.Change -> items.get(task.id)?.takeIf { it.characterId == characterId }?.let {
                    items.save(it.copy(title = task.title).asRoutine(task.cadence, today))
                }
                is CoachTask.Remove -> if (items.get(task.id)?.characterId == characterId) items.delete(task.id)
            }
        }
    }

    /**
     * Notes that the player finished a conversation with [characterId] at [at]; the next check-in counts from here. Any
     * card still asking for that conversation goes, and the chat card is back for the next one.
     */
    suspend fun recordConversation(characterId: String, at: Instant) {
        store.save(characterId, CharacterTransitions.conversationFinished(state(characterId), at))
        val character = registry().byId(characterId) ?: return
        listOf(meetCardId(character), checkInCardId(character)).forEach { id ->
            if (items.get(id)?.status == ItemStatus.Active) items.delete(id)
        }
        ensureChatCard(character)
    }

    /** The player turned a due check-in away: the wait for the next one starts over at [at], and the chat card takes its place. */
    suspend fun dismissCheckIn(characterId: String, at: Instant) {
        store.save(characterId, CharacterTransitions.checkInDismissed(state(characterId), at))
        registry().byId(characterId)?.let { ensureChatCard(it) }
    }

    /** What the player did with the tasks of [characterId] since their last conversation; nothing before the first one. */
    suspend fun progress(characterId: String): CoachProgress {
        val since = state(characterId).lastConversationAt ?: return CoachProgress()
        val log = items.routineHistory(characterId, since)
        val byItem = log.groupBy { it.itemId }
        val own = items.byCharacter(characterId).filter { cardKind(it) == null }
        return CoachProgress(
            done = log.count { it.ticked },
            missed = log.count { !it.ticked },
            tasks = own.filter { it.type == ItemType.Routine && it.status == ItemStatus.Active }.map { item ->
                val entries = byItem[item.id].orEmpty()
                TaskProgress(item.title, item.cadence?.label(), entries.count { it.ticked }, entries.count { !it.ticked })
            },
            finishedOnce = own.filter { it.type != ItemType.Routine && it.status == ItemStatus.Completed && it.completedAt?.isBefore(since) == false }.map { it.title },
            openOnce = own.filter { it.type != ItemType.Routine && it.status == ItemStatus.Active }.map { it.title },
        )
    }

    /** Swaps the chat card for the check-in card when one is due and not already there; returns whether it was added. */
    suspend fun createCheckInIfDue(character: Character, now: Instant): Boolean {
        if (!CharacterTransitions.checkInDue(state(character.id), character, now, progress(character.id).pace)) return false
        val earlier = items.get(checkInCardId(character))
        if (earlier?.status == ItemStatus.Active) return false
        // The last check-in's card is used up; it must not stop this one.
        if (earlier != null) items.delete(earlier.id)
        meet(character)
        items.delete(chatCardId(character))
        items.save(Item(checkInCardId(character), ItemType.Task, "Check in with ${character.name}", characterId = character.id, categoryId = coachCategoryId(character.id)))
        return true
    }

    /** The kind of coach card [item] is, or null for a normal card. */
    fun cardKind(item: Item): CoachCardKind? = when {
        item.characterId == null -> null
        item.id.startsWith("meet-") -> CoachCardKind.Meet
        item.id.startsWith("checkin-") -> CoachCardKind.CheckIn
        item.isChatCard -> CoachCardKind.Chat
        else -> null
    }

    private suspend fun isLost(character: Character, state: CharacterState) =
        state.availability != Availability.Locked && !state.disabled && state.lastConversationAt == null &&
            items.get(meetCardId(character)) == null && items.get(checkInCardId(character)) == null

    private fun meetCard(character: Character) =
        Item(meetCardId(character), ItemType.Task, "Meet ${character.name}", characterId = character.id)

    private fun meetCardId(character: Character) = "meet-${character.id}"

    private fun chatCardId(character: Character) = CHAT_CARD_PREFIX + character.id

    private fun checkInCardId(character: Character) = "checkin-${character.id}"
}
