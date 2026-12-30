package com.juice.ui.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.juice.RegisterComposeActivity
import com.juice.feedback.FeedbackEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShakeRewardTest {
    val compose = createComposeRule()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(RegisterComposeActivity()).around(compose)

    @Test fun onlyAMeterThatReadsAHundredIsFull() {
        assertTrue(shakeArmed(1f))
        assertTrue(shakeArmed(0.996f))
        assertFalse(shakeArmed(0.99f))
        assertFalse(shakeArmed(0.5f))
    }

    @Test fun aFullMeterPromptsToShakeAndNinetyNineDoesNot() {
        var fill by mutableStateOf(1f)
        compose.setContent { ShakeReward(Hud(fill = fill), reduceMotion = false, OverlayActions(), Modifier.size(300.dp)) }
        compose.onNodeWithTag(TAG_SHAKE_PROMPT).assertIsDisplayed()
        fill = 0.99f
        compose.waitForIdle()
        compose.onNodeWithTag(TAG_SHAKE_PROMPT).assertDoesNotExist()
    }

    @Test fun reduceMotionHidesThePrompt() {
        compose.setContent { ShakeReward(Hud(fill = 1f), reduceMotion = true, OverlayActions(), Modifier.size(300.dp)) }
        compose.onNodeWithTag(TAG_SHAKE_PROMPT).assertDoesNotExist()
    }

    @Test fun shakingHidesThePromptAndBurstsTheJuiceOnce() {
        var fill by mutableStateOf(1f)
        var shake = 0f
        var erupted = 0
        var airborne = false
        var drawn = 0
        val played = mutableListOf<FeedbackEvent>()
        val rumbles = mutableListOf<Float>()
        val actions = OverlayActions(
            feedback = { played += it }, shake = { shake }, onErupt = { erupted++; fill = 0f; airborne = true },
            rumble = { rumbles += it }, spraying = { airborne }, drawSpray = { drawn++ },
        )
        compose.mainClock.autoAdvance = false
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            ShakeReward(Hud(fill = fill), reduceMotion = false, actions, Modifier.size(300.dp))
        }
        // The test never draws a frame by itself.
        fun draw() = compose.runOnUiThread { view.draw(Canvas(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888))) }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag(TAG_SHAKE_PROMPT).assertExists()
        assertTrue(rumbles.isEmpty())

        shake = 3f
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithTag(TAG_SHAKE_PROMPT).assertDoesNotExist()
        assertEquals(0, erupted)
        draw()
        assertEquals(0, drawn)
        assertTrue(rumbles.isNotEmpty())

        compose.mainClock.advanceTimeBy(1500)
        assertEquals(1, erupted)
        assertEquals(listOf(FeedbackEvent.SATIATED_PEAK), played)

        // The meter is empty now, yet the explosion and its buzz go on, and nothing asks to shake again.
        val before = rumbles.size
        compose.mainClock.advanceTimeBy(1000)
        assertTrue(rumbles.size >= before + 4)
        draw()
        assertTrue(drawn > 0)
        airborne = false
        compose.mainClock.advanceTimeBy(3000)
        assertEquals(1, erupted)
        compose.onNodeWithTag(TAG_SHAKE_PROMPT).assertDoesNotExist()
        val after = rumbles.size
        compose.mainClock.advanceTimeBy(1000)
        assertEquals(after, rumbles.size)
    }
}
