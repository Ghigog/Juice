package com.juice.core.character

/**
 * Keeps a coach's chat reply to a single question. The prompts ask for one question per reply, but the model sometimes
 * runs on and lists dozens; this cuts everything after the first question so the interview stays a conversation.
 */
object OneQuestion {
    /** Characters that may close a question right after its `?`, such as quotes, brackets or a doubled `?!`. */
    private const val CLOSERS = "\"'”’)]?!"

    /**
     * [reply] up to and including its first question mark (and any closing quotes or brackets after it), trimmed.
     * A reply with no question, or with nothing after its first one, is returned as it is.
     */
    fun trim(reply: String): String {
        val first = reply.indexOf('?')
        if (first < 0) return reply
        var end = first + 1
        while (end < reply.length && reply[end] in CLOSERS) end++
        return if (reply.substring(end).isBlank()) reply else reply.substring(0, end).trim()
    }
}
