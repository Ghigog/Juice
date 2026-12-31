package com.juice.core.character

import java.time.Duration
import java.time.Instant

enum class Availability { Locked, Unlocked, MetPending }

/** Where the player stands with one character. [MetPending] is an unlocked character whose meet card is not yet answered. */
data class CharacterState(
    val availability: Availability = Availability.Locked,
    val dismissed: Boolean = false,
    val disabled: Boolean = false,
    val lastConversationAt: Instant? = null,
    /** When the player last turned a due check-in away; the wait for the next one starts over from here. */
    val checkInDismissedAt: Instant? = null,
)

object CharacterTransitions {
    /** Unlocks a locked, not dismissed or disabled character once [level] reaches its unlock level, with a pending meet card. */
    fun onLevel(state: CharacterState, character: Character, level: Int): CharacterState =
        if (state.availability == Availability.Locked && !state.dismissed && !state.disabled && level >= character.unlockLevel) {
            state.copy(availability = Availability.MetPending)
        } else {
            state
        }

    fun dismiss(state: CharacterState): CharacterState = state.copy(dismissed = true)

    /** Brings a dismissed character back as a pending meet card, if it had been unlocked. */
    fun restore(state: CharacterState): CharacterState =
        if (!state.dismissed) state else state.copy(dismissed = false)

    fun disable(state: CharacterState): CharacterState = state.copy(disabled = true)

    fun enable(state: CharacterState): CharacterState = state.copy(disabled = false)

    fun conversationFinished(state: CharacterState, at: Instant): CharacterState =
        state.copy(availability = Availability.Unlocked, lastConversationAt = at, checkInDismissedAt = null)

    fun checkInDismissed(state: CharacterState, at: Instant): CharacterState = state.copy(checkInDismissedAt = at)

    /**
     * True once enough days have passed since the last conversation or dismissed check-in: [STRUGGLING_DAYS] when the
     * player is [Pace.Struggling], [GOING_WELL_DAYS] when it is [Pace.GoingWell], and never more than
     * [Character.checkInIntervalDays]. Never when dismissed or disabled.
     */
    fun checkInDue(state: CharacterState, character: Character, now: Instant, pace: Pace = Pace.Unknown): Boolean {
        val last = state.lastConversationAt ?: return false
        if (state.dismissed || state.disabled || state.availability == Availability.Locked) return false
        val from = state.checkInDismissedAt?.let { maxOf(it, last) } ?: last
        val days = when (pace) {
            Pace.Struggling -> minOf(STRUGGLING_DAYS, character.checkInIntervalDays)
            Pace.GoingWell -> minOf(GOING_WELL_DAYS, character.checkInIntervalDays)
            Pace.Mixed, Pace.Unknown -> character.checkInIntervalDays
        }
        return Duration.between(from, now) >= Duration.ofDays(days.toLong())
    }

    const val STRUGGLING_DAYS = 4
    const val GOING_WELL_DAYS = 7
}
