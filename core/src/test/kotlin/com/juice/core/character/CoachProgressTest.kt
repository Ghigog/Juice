package com.juice.core.character

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CoachProgressTest {
    @Test fun paceFollowsTheShareOfOccurrencesDone() {
        assertEquals(Pace.Unknown, CoachProgress(done = 2).pace)
        assertEquals(Pace.GoingWell, CoachProgress(done = 4, missed = 1).pace)
        assertEquals(Pace.Mixed, CoachProgress(done = 3, missed = 3).pace)
        assertEquals(Pace.Struggling, CoachProgress(done = 1, missed = 2).pace)
        assertEquals(Pace.GoingWell, CoachProgress(finishedOnce = listOf("a", "b", "c")).pace)
    }

    private val met = Instant.parse("2026-01-01T00:00:00Z")
    private val state = CharacterState(Availability.Unlocked, lastConversationAt = met)
    private fun due(days: Long, pace: Pace, state: CharacterState = this.state) =
        CharacterTransitions.checkInDue(state, Characters.Jim, met + Duration.ofDays(days), pace)

    @Test fun checkInsComeSoonerWhenItGoesWellOrBadly() {
        listOf(Pace.Struggling to 4L, Pace.GoingWell to 7L, Pace.Mixed to 14L, Pace.Unknown to 14L).forEach { (pace, days) ->
            assertFalse(due(days - 1, pace), "$pace")
            assertTrue(due(days, pace), "$pace")
        }
    }

    @Test fun aDismissedCheckInStartsTheWaitOverAndAConversationClearsIt() {
        val dismissed = CharacterTransitions.checkInDismissed(state, met + Duration.ofDays(4))
        assertFalse(due(7, Pace.Struggling, dismissed))
        assertTrue(due(8, Pace.Struggling, dismissed))
        assertEquals(null, CharacterTransitions.conversationFinished(dismissed, met).checkInDismissedAt)
    }

    @Test fun theCheckInPromptReportsEachTaskAndFitsItsToneToThePace() {
        val section = CheckInPrompt.section(
            CoachProgress(1, 4, listOf(TaskProgress("Walk", "Every day", 1, 4), TaskProgress("Swim", null, 0, 0)), listOf("Buy shoes"), listOf("Find a gym")), 4,
        )
        listOf("4 days ago", "done 1, missed or skipped 4", "Walk (Every day): done 1, missed 4", "Swim: nothing on record", "finished: Buy shoes", "still open: Find a gym", "They are struggling", "fresh task idea")
            .forEach { assertTrue(it in section, it) }
        assertTrue("do not praise or scold" in CheckInPrompt.section(CoachProgress(), 0))
        assertTrue("celebrate it" in CheckInPrompt.section(CoachProgress(done = 5), 1))
        assertTrue("It is mixed" in CheckInPrompt.section(CoachProgress(done = 3, missed = 2), 1))
    }
}
