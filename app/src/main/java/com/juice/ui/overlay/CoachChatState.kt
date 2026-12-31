package com.juice.ui.overlay

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.juice.coach.CoachConversation
import com.juice.coach.CoachReply
import com.juice.core.character.Character
import com.juice.core.character.Expression
import com.juice.core.character.CoachTask
import com.juice.core.model.Item
import com.juice.data.CharacterRepository
import com.juice.data.ChatMessage
import com.juice.feedback.Feedback
import com.juice.feedback.FeedbackEvent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock

/** One line of the chat as the screen draws it: the coach's ([fromCoach]) or the player's. */
data class CoachChatLine(val fromCoach: Boolean, val text: String, val expression: Expression = Expression.NEUTRAL)

/** Why a chat closed on its own: the coach needs cloud access, or could not be reached. */
enum class CoachNotice { CloudRequired, Unreachable }

/**
 * An open chat with [character]. Messages go through [conversation] off the main thread; a ready coach's
 * proposal, which Confirm applies through [characters] and Cancel drops. When the coach needs the cloud or fails,
 * the chat closes with a [notice] and calls [onFailed] so the coach card the player completed can stay. Cancel
 * calls [onFailed] too, without a notice.
 */
class CoachChatState(
    val character: Character,
    private val conversation: CoachConversation,
    private val characters: CharacterRepository,
    private val scope: CoroutineScope,
    /** The player's current coach tasks, for naming the ones a proposal changes or removes. */
    private val coachTasks: suspend () -> List<Item> = { emptyList() },
    private val onFailed: () -> Unit = {},
    private val onConfirmed: () -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Plays the coach's mutter as a reply types out. */
    val feedback: Feedback = SilentFeedback,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    /** The lines of the finished conversations before this one, for the history. */
    val earlier: List<CoachChatLine> = conversation.earlier.map(::line)

    /** The lines of this conversation; one left unfinished starts with what was said. */
    var messages by mutableStateOf(conversation.current.map(::line))
        private set

    /** The coach's expression: the saved conversation's last one at first, then each reply's; it stays put across proposals and errors. */
    var expression by mutableStateOf(conversation.lastExpression)
        private set

    /** Index in [messages] of the newest assistant reply, the only one that types out; -1 before any. */
    var typingIndex by mutableStateOf(-1)
        private set
    var proposal by mutableStateOf<List<CoachTask>?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    /** True while the coach is finding its first words for a check-in. */
    var greeting by mutableStateOf(conversation.coachOpens)
        private set
    var open by mutableStateOf(true)
        private set
    var notice by mutableStateOf<CoachNotice?>(null)
        private set

    /** Why the coach could not be reached, when [notice] is [CoachNotice.Unreachable]. */
    var reason by mutableStateOf("")
        private set

    /** Titles of the tasks the proposal changes or removes, by id. */
    var titles by mutableStateOf(emptyMap<String, String>())
        private set

    /** True when the coach's last proposal could not be used and the player can ask again. */
    var proposalRejected by mutableStateOf(false)
        private set

    /**
     * Closes the chat at once, without sending anything, if the coach cannot be reached from this device; in a new
     * check-in the coach then says its opening message.
     */
    fun start() {
        val opens = greeting
        if (opens) busy = true
        scope.launch {
            if (withContext(io) { conversation.cloudRequired() }) {
                fail(CoachNotice.CloudRequired)
            } else if (opens) {
                when (val reply = withContext(io) { conversation.open() }) {
                    is CoachReply.Reply -> {
                        expression = reply.expression
                        messages = messages + CoachChatLine(true, reply.text, reply.expression)
                        typingIndex = messages.lastIndex
                    }
                    is CoachReply.Error -> unreachable(reply)
                    else -> fail(CoachNotice.CloudRequired)
                }
            }
            if (opens) {
                greeting = false
                busy = false
            }
        }
    }

    private fun unreachable(error: CoachReply.Error) {
        Log.w("CoachChat", "Coach unreachable: ${error.message}")
        reason = error.message
        fail(CoachNotice.Unreachable)
    }

    fun send(text: String) {
        val said = text.trim()
        if (said.isEmpty() || busy || !open) return
        busy = true
        proposalRejected = false
        messages = messages + CoachChatLine(false, said)
        scope.launch {
            when (val reply = withContext(io) { conversation.send(said) }) {
                is CoachReply.Reply -> {
                    expression = reply.expression
                    messages = messages + CoachChatLine(true, reply.text, reply.expression)
                    typingIndex = messages.lastIndex
                }
                is CoachReply.Proposal -> {
                    expression = reply.expression
                    messages = messages + CoachChatLine(true, reply.text, reply.expression)
                    typingIndex = messages.lastIndex
                    titles = coachTasks().associate { it.id to it.title }
                    proposal = reply.tasks
                }
                is CoachReply.Rejected -> {
                    expression = reply.expression
                    messages = messages + CoachChatLine(true, reply.text, reply.expression)
                    typingIndex = messages.lastIndex
                    proposalRejected = true
                }
                CoachReply.CloudRequired -> fail(CoachNotice.CloudRequired)
                is CoachReply.Error -> unreachable(reply)
            }
            busy = false
        }
    }

    /** Applies the proposal to the player's regular tasks and records the conversation time. */
    fun confirm() {
        val tasks = proposal ?: return
        open = false
        scope.launch {
            withContext(io) { conversation.end() }
            characters.createTasks(character.id, tasks)
            characters.recordConversation(character.id, clock.instant())
            onConfirmed()
        }
    }

    /** Drops the proposal; nothing is created. The coach card comes back, with no notice. */
    fun cancel() {
        if (!open) return
        proposal = null
        open = false
        onFailed()
    }

    private fun fail(reason: CoachNotice) {
        if (!open) return
        notice = reason
        open = false
        onFailed()
    }
}

private fun line(message: ChatMessage) = CoachChatLine(message.role == "assistant", message.content, message.expression)

private object SilentFeedback : Feedback {
    override fun play(event: FeedbackEvent, boosted: Boolean) {}
}
