package com.juice.core.character

import kotlin.test.Test
import kotlin.test.assertEquals

class OneQuestionTest {
    @Test fun aRunawayListKeepsOnlyItsFirstQuestion() {
        val reply = "What's the main reason you'd like some fun food tasks right now? What would success look like? " +
            "Do you do your own grocery shopping?"
        assertEquals("What's the main reason you'd like some fun food tasks right now?", OneQuestion.trim(reply))
    }

    @Test fun theReactionBeforeTheQuestionStays() {
        assertEquals("Love that, kale yeah! How often do you cook?", OneQuestion.trim("Love that, kale yeah! How often do you cook? And who shops?"))
    }

    @Test fun closingQuotesAndBracketsStayWithTheQuestion() {
        assertEquals("Fancy a \"veggie selfie?\"", OneQuestion.trim("Fancy a \"veggie selfie?\" Or a postcard?"))
        assertEquals("Really?!", OneQuestion.trim("Really?! What happened next?"))
        assertEquals("(Any allergies?)", OneQuestion.trim("(Any allergies?) What about budget?"))
    }

    @Test fun aSingleQuestionIsUnchanged() {
        assertEquals("Hi there, what do you eat now?  ", OneQuestion.trim("Hi there, what do you eat now?  "))
    }

    @Test fun aReplyWithNoQuestionIsUnchanged() {
        assertEquals("Sounds great. Let's do it.", OneQuestion.trim("Sounds great. Let's do it."))
        assertEquals("", OneQuestion.trim(""))
    }
}
