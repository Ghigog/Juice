package com.juice.feedback

import com.juice.core.audio.Cue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FeedbackPlayerTest {
    private val sounds = mutableListOf<Pair<Cue, Float>>()
    private val greetings = mutableListOf<Int>()
    private val haptics = mutableListOf<Haptic>()
    private val rumbles = mutableListOf<Float>()

    private fun player(settings: FeedbackSettings) = FeedbackPlayer(
        sounds = object : SoundOutput { override fun play(cue: Cue, rate: Float) { sounds += cue to rate }

            override fun playGreeting(seed: Int) { greetings += seed }
        },
        haptics = object : HapticOutput {
            override fun vibrate(haptic: Haptic) { haptics += haptic }
            override fun rumble(strength: Float) { rumbles += strength }
        },
        settings = { settings },
    )

    @Test fun checkmarkPlaysSqueezeWithMediumImpact() {
        player(FeedbackSettings()).play(FeedbackEvent.CHECKMARK)
        assertEquals(listOf(Cue.DONE to 1f), sounds)
        assertEquals(listOf(Haptic.MEDIUM_IMPACT), haptics)
    }

    @Test fun satiatedCompletionAndPeakArePitchedUp() {
        val p = player(FeedbackSettings())
        p.play(FeedbackEvent.CHECKMARK, boosted = true)
        p.play(FeedbackEvent.SATIATED_PEAK)
        assertEquals(listOf(Cue.DONE to BOOSTED_RATE, Cue.FIZZ to BOOSTED_RATE), sounds)
    }

    @Test fun hapticsOffNeverVibrates() {
        val p = player(FeedbackSettings(hapticsEnabled = false))
        FeedbackEvent.entries.forEach { p.play(it) }
        assertTrue(haptics.isEmpty())
        assertEquals(FeedbackEvent.entries.size, sounds.size)
    }

    @Test fun aRumbleBuzzesWithoutASoundAndOnlyWithHapticsOn() {
        player(FeedbackSettings()).apply { rumble(0.5f); rumble(2f); rumble(0f) }
        player(FeedbackSettings(hapticsEnabled = false)).rumble(1f)
        assertEquals(listOf(0.5f, 1f), rumbles)
        assertTrue(sounds.isEmpty())
    }

    @Test fun soundOffStaysSilent() {
        val p = player(FeedbackSettings(soundEnabled = false))
        FeedbackEvent.entries.forEach { p.play(it) }
        assertTrue(sounds.isEmpty())
        assertEquals((FeedbackEvent.entries - FeedbackEvent.CARD_POP).size, haptics.size)
    }

    @Test fun documentedMomentsHaveTheirDocumentedEffects() {
        val p = player(FeedbackSettings())
        listOf(FeedbackEvent.SNAP, FeedbackEvent.CHECKMARK, FeedbackEvent.DISMISS, FeedbackEvent.SATIATED_PEAK).forEach { p.play(it) }
        assertEquals(listOf(Cue.TICK, Cue.DONE, Cue.X, Cue.FIZZ), sounds.map { it.first })
        assertEquals(
            listOf(Haptic.SELECTION_TICK, Haptic.MEDIUM_IMPACT, Haptic.DOUBLE_LOW_BUZZ, Haptic.CONTINUOUS_LOW_RUMBLE),
            haptics,
        )
    }

    @Test fun recapOpenPlaysItsCueAndHaptic() {
        player(FeedbackSettings()).play(FeedbackEvent.RECAP_OPEN)
        assertEquals(listOf(Cue.RECAP_OPEN to 1f), sounds)
        assertEquals(listOf(Haptic.MEDIUM_IMPACT), haptics)
    }

    @Test fun recapRevealWithSoundOffOnlyVibrates() {
        player(FeedbackSettings(soundEnabled = false)).play(FeedbackEvent.RECAP_REVEAL)
        assertTrue(sounds.isEmpty())
        assertEquals(listOf(Haptic.SELECTION_TICK), haptics)
    }

    @Test fun cardPopPlaysThePopWithoutVibrating() {
        player(FeedbackSettings()).play(FeedbackEvent.CARD_POP)
        assertEquals(listOf(Cue.POP to 1f), sounds)
        assertTrue(haptics.isEmpty())
    }

    @Test fun cardPopWithSoundOffIsSilent() {
        player(FeedbackSettings(soundEnabled = false)).play(FeedbackEvent.CARD_POP)
        assertTrue(sounds.isEmpty())
        assertTrue(haptics.isEmpty())
    }

    @Test fun mutterPlaysAtItsRateWithoutVibrating() {
        player(FeedbackSettings()).mutter(1.3f)
        assertEquals(listOf(Cue.MUTTER to 1.3f), sounds)
        assertTrue(haptics.isEmpty())
    }

    @Test fun mutterIsSilentWithSoundOff() {
        player(FeedbackSettings(soundEnabled = false)).mutter(1.3f)
        assertTrue(sounds.isEmpty())
        assertTrue(haptics.isEmpty())
    }

    @Test fun mutterClampsTheRate() {
        val p = player(FeedbackSettings())
        p.mutter(0.1f)
        p.mutter(5f)
        assertEquals(listOf(Cue.MUTTER to 0.5f, Cue.MUTTER to 2f), sounds)
    }

    @Test fun recapOpenWithHapticsOffOnlySounds() {
        player(FeedbackSettings(hapticsEnabled = false)).play(FeedbackEvent.RECAP_OPEN)
        assertEquals(listOf(Cue.RECAP_OPEN to 1f), sounds)
        assertTrue(haptics.isEmpty())
    }

    @Test fun greetingReachesTheSoundOutputWithItsSeedAndNoHaptic() {
        player(FeedbackSettings()).playGreeting(42)
        assertEquals(listOf(42), greetings)
        assertTrue(haptics.isEmpty())
    }

    @Test fun greetingIsSilentWithSoundOff() {
        player(FeedbackSettings(soundEnabled = false)).playGreeting(42)
        assertTrue(greetings.isEmpty())
        assertTrue(sounds.isEmpty())
    }

    @Test fun completionRateIsOneAtBaseRisesMonotonicallyAndCaps() {
        assertEquals(1f, completionRate(1.0))
        val rates = listOf(1.0, 2.0, 3.0, 4.0, 6.0, 8.0).map { completionRate(it) }
        assertEquals(rates.sorted(), rates)
        assertTrue(rates[1] > rates[0])
        assertEquals(MAX_COMPLETION_RATE, completionRate(100.0))
    }

    @Test fun completionPlaysAtTheMultiplierRateWithHaptic() {
        player(FeedbackSettings()).playCompletion(3.0)
        assertEquals(listOf(Cue.DONE to completionRate(3.0)), sounds)
        assertEquals(listOf(Haptic.MEDIUM_IMPACT), haptics)
    }

    @Test fun completionWithSoundOffStillVibrates() {
        player(FeedbackSettings(soundEnabled = false)).playCompletion(8.0)
        assertTrue(sounds.isEmpty())
        assertEquals(listOf(Haptic.MEDIUM_IMPACT), haptics)
    }

    @Test fun completionWithHapticsOffStillSounds() {
        player(FeedbackSettings(hapticsEnabled = false)).playCompletion(1.0)
        assertEquals(listOf(Cue.DONE to 1f), sounds)
        assertTrue(haptics.isEmpty())
    }
}
