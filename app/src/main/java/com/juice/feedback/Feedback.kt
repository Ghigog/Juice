package com.juice.feedback

import com.juice.core.audio.Cue
import com.juice.feedback.SoundSet

/** Moments that produce audio and haptic feedback (design doc §9, plus the overlay's smaller moments). */
enum class FeedbackEvent { SNAP, CHECKMARK, DISMISS, SATIATED_PEAK, CAPTURE, NOT_RECOGNISED, UNDO, OPEN, LEVEL_UP, RECAP_OPEN, RECAP_REVEAL, CARD_POP }

/** What the UI calls. [boosted] raises the pitch, used while the meter is Satiated. */
interface Feedback {
    fun play(event: FeedbackEvent, boosted: Boolean = false)

    /** A buzz of [strength] (0..1) lasting [RUMBLE_MILLIS]; call it again before then to keep the phone buzzing. Haptic only, never a sound. */
    fun rumble(strength: Float) {}

    /** The completion cue, pitched up as the heat [multiplier] rises. */
    fun playCompletion(multiplier: Double) = play(FeedbackEvent.CHECKMARK, boosted = false)

    /** Switches to the sounds of the player's flavour. */
    fun useSoundSet(soundSet: SoundSet) {}

    /** A coach letter's blip; [rate] is its pitch, clamped to 0.5..2. Sound only, never a haptic. */
    fun mutter(rate: Float) {}

    /** A character's greeting; [seed] picks its sound, so each character is recognisable by ear. Sound only, never a haptic. */
    fun playGreeting(seed: Int) {}
}

/** How long one [Feedback.rumble] lasts. It ends by itself, so a buzz can never be left running. */
const val RUMBLE_MILLIS = 350L

/** Satiated completions and the peak play +4 semitones up. */
const val BOOSTED_RATE = 1.2599f

/** The completion cue never rises past this: BOOSTED_RATE plus 3 semitones (7 up from normal). */
const val MAX_COMPLETION_RATE = 1.4983f

/** Playback rate for a completion at [multiplier]: 1.0 at the base 1×, one semitone per extra point, capped. */
fun completionRate(multiplier: Double): Float =
    if (multiplier <= 1.0) 1f else minOf(Math.pow(2.0, (multiplier - 1.0) / 12.0).toFloat(), MAX_COMPLETION_RATE)

enum class Haptic { SELECTION_TICK, MEDIUM_IMPACT, DOUBLE_LOW_BUZZ, CONTINUOUS_LOW_RUMBLE, REJECT }

/** The comfort-setting switches. */
data class FeedbackSettings(val soundEnabled: Boolean = true, val hapticsEnabled: Boolean = true)

interface SoundOutput {
    fun play(cue: Cue, rate: Float = 1f)

    fun useSoundSet(soundSet: SoundSet) {}

    fun playGreeting(seed: Int) {}
}

interface HapticOutput {
    fun vibrate(haptic: Haptic)

    /** Buzzes at [strength] (0..1) for [RUMBLE_MILLIS], in place of whatever is buzzing now. */
    fun rumble(strength: Float) {}
}

/** Maps events to sound and haptic effects, honouring the switches. */
class FeedbackPlayer(
    private val sounds: SoundOutput,
    private val haptics: HapticOutput,
    private val settings: () -> FeedbackSettings,
) : Feedback {
    override fun useSoundSet(soundSet: SoundSet) = sounds.useSoundSet(soundSet)

    override fun mutter(rate: Float) {
        if (settings().soundEnabled) sounds.play(Cue.MUTTER, rate.coerceIn(0.5f, 2f))
    }

    override fun playGreeting(seed: Int) {
        if (settings().soundEnabled) sounds.playGreeting(seed)
    }

    override fun rumble(strength: Float) {
        if (strength > 0f && settings().hapticsEnabled) haptics.rumble(strength.coerceAtMost(1f))
    }

    override fun playCompletion(multiplier: Double) {
        val current = settings()
        if (current.soundEnabled) sounds.play(Cue.DONE, completionRate(multiplier))
        if (current.hapticsEnabled) haptics.vibrate(Haptic.MEDIUM_IMPACT)
    }

    override fun play(event: FeedbackEvent, boosted: Boolean) {
        val (cue, haptic: Haptic?) = when (event) {
            FeedbackEvent.SNAP -> Cue.TICK to Haptic.SELECTION_TICK
            FeedbackEvent.CHECKMARK -> Cue.DONE to Haptic.MEDIUM_IMPACT
            FeedbackEvent.DISMISS -> Cue.X to Haptic.DOUBLE_LOW_BUZZ
            FeedbackEvent.SATIATED_PEAK -> Cue.FIZZ to Haptic.CONTINUOUS_LOW_RUMBLE
            FeedbackEvent.CAPTURE -> Cue.POP to Haptic.SELECTION_TICK
            FeedbackEvent.NOT_RECOGNISED -> Cue.BAD to Haptic.REJECT
            FeedbackEvent.UNDO -> Cue.UNDO to Haptic.SELECTION_TICK
            FeedbackEvent.OPEN -> Cue.OPEN to Haptic.SELECTION_TICK
            FeedbackEvent.LEVEL_UP -> Cue.LEVEL to Haptic.MEDIUM_IMPACT
            FeedbackEvent.RECAP_OPEN -> Cue.RECAP_OPEN to Haptic.MEDIUM_IMPACT
            FeedbackEvent.RECAP_REVEAL -> Cue.RECAP_REVEAL to Haptic.SELECTION_TICK
            FeedbackEvent.CARD_POP -> Cue.POP to null
        }
        val rate = if (boosted || event == FeedbackEvent.SATIATED_PEAK) BOOSTED_RATE else 1f
        val current = settings()
        if (current.soundEnabled) sounds.play(cue, rate)
        if (haptic != null && current.hapticsEnabled) haptics.vibrate(haptic)
    }
}
