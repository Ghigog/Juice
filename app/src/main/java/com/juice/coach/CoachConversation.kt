package com.juice.coach

import com.juice.core.character.Character
import com.juice.core.character.Characters
import com.juice.core.character.CheckInPrompt
import com.juice.core.character.CoachProgress
import com.juice.core.character.CoachProposal
import com.juice.core.character.CoachProposalResult
import com.juice.core.character.CoachTask
import com.juice.core.character.CoachVoice
import com.juice.core.character.Expression
import com.juice.core.character.OneQuestion
import com.juice.core.memory.MemoryPrompt
import com.juice.core.memory.MemoryUpdate
import com.juice.core.memory.MemoryUpdateResult
import com.juice.core.model.Item
import com.juice.data.ChatMessage
import com.juice.data.ConversationStore
import com.juice.data.MemoryStore
import com.juice.groq.GroqTransport
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant

sealed interface CoachReply {
    data class Reply(val text: String, val expression: Expression = Expression.NEUTRAL) : CoachReply
    /** On-device only is on, or there is no key: nothing was sent. */
    data object CloudRequired : CoachReply
    /** The coach signalled [READY_TAG] and its proposal passed validation. */
    data class Proposal(val text: String, val expression: Expression, val tasks: List<CoachTask>) : CoachReply
    /** The coach signalled [READY_TAG] but its proposal failed validation; the conversation continues. */
    data class Rejected(val text: String, val expression: Expression, val reason: String) : CoachReply
    /** [message] says why, in words the player can read. */
    data class Error(val message: String) : CoachReply
}

/** The coach ends a reply with this when it understands the player well enough to propose tasks. */
private const val READY_TAG = "[ready]"

sealed interface CoachFinish {
    data class Proposal(val tasks: List<CoachTask>) : CoachFinish
    data object CloudRequired : CoachFinish
    data class Error(val message: String) : CoachFinish
    /** The coach's proposal failed validation; no tasks are returned. */
    data class Rejected(val reason: String) : CoachFinish
}

/** The turn that asks the coach for its proposal; it and the JSON after it are kept for the model but never shown. */
private const val PROPOSAL_REQUEST = "Please propose the tasks we agreed as JSON only."

/**
 * One conversation with [character]: the first interview, or a check-in once there has been one ([lastConversationAt]),
 * where the coach speaks first about the player's [progress]. One left unfinished is picked up where it stopped. What the characters remember (from [memoryStore]) and the player's current [coachTasks] go into the
 * system prompt, so a check-in builds on what was agreed. The conversation is saved to [store] after each successful
 * turn, after the finished ones before it, and the notes are updated once a proposal is accepted.
 */
class CoachConversation(
    private val character: Character,
    private val client: CoachClient?,
    private val store: ConversationStore,
    private val memoryStore: MemoryStore,
    private val onDeviceOnly: suspend () -> Boolean,
    private val coachTasks: suspend () -> List<Item>,
    private val lastConversationAt: Instant? = null,
    private val progress: suspend () -> CoachProgress = { CoachProgress() },
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val checkIn = lastConversationAt != null

    /** The finished conversations. */
    private val past: List<ChatMessage>

    /** This conversation, with what was already said if it was left unfinished. */
    private val messages: MutableList<ChatMessage>

    init {
        var saved = store.load(character.id)
        // A chat saved before the ends were marked: with a conversation on record, it is that finished one.
        if (checkIn && saved.isNotEmpty() && saved.none { it.ends }) saved = saved.dropLast(1) + saved.last().copy(ends = true)
        val open = saved.indexOfLast { it.ends } + 1
        past = saved.take(open)
        messages = saved.drop(open).toMutableList()
    }

    /** The turns of the finished conversations that the player saw. */
    val earlier: List<ChatMessage> get() = past.shown()

    /** The turns of this conversation that the player saw. */
    val current: List<ChatMessage> get() = messages.shown()

    /** The expression of the coach's last message in the saved history, neutral if there is none. */
    val lastExpression: Expression = (past + messages).lastOrNull { it.role == "assistant" }?.expression ?: Expression.NEUTRAL

    /** True when the coach should speak first: a check-in in which nothing has been said yet. */
    val coachOpens: Boolean get() = checkIn && messages.isEmpty()

    /** Asks the coach for its first words in a check-in. */
    suspend fun open(): CoachReply {
        if (client == null || onDeviceOnly()) return CoachReply.CloudRequired
        return try {
            val raw = client.chat(systemPrompt(), replayed()).trimEnd().removeSuffix(READY_TAG).trimEnd()
            val (expression, parsed) = Expression.parse(raw)
            val text = OneQuestion.trim(parsed)
            messages += ChatMessage("assistant", text, expression)
            save()
            CoachReply.Reply(text, expression)
        } catch (e: Exception) {
            CoachReply.Error(GroqTransport.reason(e))
        }
    }

    /** Marks this conversation finished, so the next one starts anew. Best effort: a failed write leaves it open. */
    fun end() {
        if (messages.isEmpty()) return
        messages[messages.lastIndex] = messages.last().copy(ends = true)
        try {
            save()
        } catch (e: IOException) {
            // It stays open in the file.
        } catch (e: IllegalStateException) {
            // ConversationStore.save could not replace the file.
        }
    }

    private fun save() = store.save(character.id, past + messages)

    private fun List<ChatMessage>.shown(): List<ChatMessage> = filterIndexed { i, m -> !isProposalRequest(m) && !isProposalReply(i) }

    private fun isProposalRequest(message: ChatMessage) = message.role == "user" && message.content == PROPOSAL_REQUEST

    private fun List<ChatMessage>.isProposalReply(index: Int) = index > 0 && this[index].role == "assistant" && isProposalRequest(this[index - 1])

    suspend fun cloudRequired(): Boolean = client == null || onDeviceOnly()

    suspend fun send(userText: String): CoachReply {
        if (client == null || onDeviceOnly()) return CoachReply.CloudRequired
        val turn = messages + ChatMessage("user", userText)
        return try {
            val raw = client.chat(systemPrompt(), replayed() + turn.last()).trimEnd()
            val ready = raw.endsWith(READY_TAG)
            val (expression, parsed) = Expression.parse(if (ready) raw.removeSuffix(READY_TAG).trimEnd() else raw)
            // A question-asking reply keeps only its first question, so a runaway list never reaches the player or the history.
            val text = if (ready) parsed else OneQuestion.trim(parsed)
            messages += turn.last()
            messages += ChatMessage("assistant", text, expression)
            save()
            if (!ready) return CoachReply.Reply(text, expression)
            when (val proposal = finish()) {
                is CoachFinish.Proposal -> CoachReply.Proposal(text, expression, proposal.tasks)
                is CoachFinish.Rejected -> CoachReply.Rejected(text, expression, proposal.reason)
                is CoachFinish.Error -> CoachReply.Error(proposal.message)
                CoachFinish.CloudRequired -> CoachReply.CloudRequired
            }
        } catch (e: Exception) {
            CoachReply.Error(GroqTransport.reason(e))
        }
    }

    suspend fun finish(): CoachFinish {
        if (client == null || onDeviceOnly()) return CoachFinish.CloudRequired
        val ask = ChatMessage("user", PROPOSAL_REQUEST)
        return try {
            val json = client.chat(systemPrompt(), replayed() + ask, jsonMode = true)
            when (val result = CoachProposal.validate(json, coachTasks().map { it.id }.toSet())) {
                is CoachProposalResult.Valid -> {
                    messages += ask
                    messages += ChatMessage("assistant", json)
                    save()
                    updateMemory()
                    CoachFinish.Proposal(result.tasks)
                }
                is CoachProposalResult.Rejected -> CoachFinish.Rejected(result.reason)
            }
        } catch (e: Exception) {
            CoachFinish.Error(GroqTransport.reason(e))
        }
    }

    /** [messages] as the client should see them, after the request that opened a check-in: each chat reply from the coach carries its tag, as the prompt tells the model to write it. */
    private fun replayed(): List<ChatMessage> =
        (if (checkIn) listOf(ChatMessage("user", CheckInPrompt.OPENING_REQUEST)) else emptyList()) + messages.mapIndexed { i, m ->
            if (m.role == "assistant" && !messages.isProposalReply(i)) m.copy(content = "${m.expression.tag} ${m.content}") else m
        }

    private suspend fun systemPrompt(): String = buildString {
        append(character.personaPrompt).append("\n\n").append(CoachVoice.PROMPT)
        val tasks = coachTasks()
        if (tasks.isNotEmpty()) {
            append("\n\nThe player's current coach tasks (use these ids to change or remove):\n")
            tasks.forEach { append("- [${it.id}] ${it.title}${it.cadence?.let { c -> " (${c.label()})" } ?: ""}\n") }
        }
        val memory = MemoryPrompt.promptSection(memoryStore.load(), character.id)
        if (memory.isNotEmpty()) append("\n").append(memory).append("\n")
        lastConversationAt?.let { append("\n\n").append(CheckInPrompt.section(progress(), Duration.between(it, clock.instant()).toDays())) }
    }.trimEnd()

    /** Best effort: a failed or invalid update leaves the stored notes as they were. */
    private fun updateMemory() {
        val current = memoryStore.load()
        val conversation = messages.joinToString("\n") { "${if (it.role == "user") "Player" else character.name}: ${it.content}" }
        try {
            val json = client!!.chat(
                "You keep short notes about the player for the characters.",
                listOf(ChatMessage("user", MemoryPrompt.updatePrompt(current, conversation))),
                jsonMode = true,
                retry = false,
            )
            val result = MemoryUpdate.validate(json, Characters.all.map { it.id }.toSet() + character.id)
            if (result is MemoryUpdateResult.Valid) memoryStore.save(result.memory)
        } catch (e: IOException) {
            // Notes stay unchanged.
        } catch (e: IllegalStateException) {
            // MemoryStore.save could not replace the file; notes stay unchanged.
        }
    }
}
