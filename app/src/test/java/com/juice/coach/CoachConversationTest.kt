package com.juice.coach

import com.juice.core.character.Characters
import com.juice.core.character.CoachProgress
import com.juice.core.character.CoachTask
import com.juice.core.character.TaskProgress
import com.juice.core.character.CoachVoice
import com.juice.core.character.Expression
import com.juice.core.intake.ItemType
import com.juice.core.memory.Memory
import com.juice.core.model.Item
import com.juice.core.routine.Cadence
import com.juice.data.ChatMessage
import com.juice.data.ConversationStore
import com.juice.data.MemoryStore
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.DayOfWeek
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import okhttp3.mockwebserver.MockResponse
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer

class CoachConversationTest {
    private val server = MockWebServer().apply { start() }
    private val dir = kotlin.io.path.createTempDirectory("coach-test-").toFile()
    private val storeFile = File(dir, "conversations.json")
    private val store = ConversationStore(storeFile)
    private val memoryStore = MemoryStore(File(dir, "memory.json"))
    private val walk = Item("t1", ItemType.Routine, "Walk 20 minutes", cadence = Cadence(setOf(DayOfWeek.MONDAY)))

    @AfterTest fun stop() {
        server.shutdown()
        dir.deleteRecursively()
    }

    private fun reply(content: String, status: Int = 200) {
        val escaped = content.replace("\\", "\\\\").replace("\"", "\\\"")
        server.enqueue(MockResponse().setResponseCode(status).setBody("""{"choices":[{"message":{"content":"$escaped"}}]}"""))
    }

    private fun conversation(
        onDeviceOnly: Boolean = false,
        client: CoachClient? = CoachClient("key-1", server.url("/").toString().trimEnd('/')),
        tasks: List<Item> = emptyList(),
        lastConversationAt: Instant? = null,
        progress: CoachProgress = CoachProgress(),
    ) = CoachConversation(Characters.Jim, client, store, memoryStore, { onDeviceOnly }, { tasks }, lastConversationAt, { progress }, clock)

    private val clock = Clock.fixed(Instant.parse("2026-01-08T00:00:00Z"), ZoneOffset.UTC)
    private val met = Instant.parse("2026-01-01T00:00:00Z")

    @Test fun sendPostsPersonaAndMessagesWithoutJsonMode() = runTest {
        reply("Hi, what do you do now?")
        val result = conversation().send("I want to get fit")
        assertEquals(CoachReply.Reply("Hi, what do you do now?"), result)
        val request = server.takeRequest()
        assertEquals("Bearer key-1", request.getHeader("Authorization"))
        val body = request.body.readUtf8()
        assertTrue("Coach Humble Jumble Jim" in body)
        assertTrue("I want to get fit" in body)
        assertTrue("json_object" !in body)
    }

    @Test fun sendSystemPromptHasCoachVoiceAfterPersonaAndKeepsContract() = runTest {
        reply("Hi")
        conversation().send("I want to get fit")
        val system = systemPromptOf(server.takeRequest().body.readUtf8())
        val persona = system.indexOf(Characters.Jim.personaPrompt.lines().first())
        val voice = system.indexOf(CoachVoice.PROMPT.lines().first())
        assertTrue(persona >= 0 && voice > persona)
        assertTrue("[ready]" in system)
        assertTrue("\"tasks\"" in system)
    }

    @Test fun finishSendsCoachVoiceToo() = runTest {
        reply("""{"tasks":[{"action":"add","title":"Walk","cadence":{"days":"daily"}}]}""")
        conversation().finish()
        assertTrue(CoachVoice.PROMPT.lines().first() in systemPromptOf(server.takeRequest().body.readUtf8()))
    }

    private fun systemPromptOf(body: String): String =
        kotlinx.serialization.json.Json.parseToJsonElement(body).let { it as kotlinx.serialization.json.JsonObject }
            .getValue("messages").let { it as kotlinx.serialization.json.JsonArray }[0]
            .let { it as kotlinx.serialization.json.JsonObject }.getValue("content")
            .let { (it as kotlinx.serialization.json.JsonPrimitive).content }

    @Test fun onDeviceOnlyOrNoKeyIsCloudRequiredWithoutARequest() = runTest {
        assertEquals(CoachReply.CloudRequired, conversation(onDeviceOnly = true).send("hi"))
        assertEquals(CoachFinish.CloudRequired, conversation(onDeviceOnly = true).finish())
        assertEquals(CoachReply.CloudRequired, conversation(client = null).send("hi"))
        assertEquals(0, server.requestCount)
    }

    @Test fun unreachableGroqIsAnErrorAndHistoryIsUnchanged() = runTest {
        reply("ok")
        val chat = conversation()
        chat.send("first")
        reply("", status = 401)
        assertEquals(CoachReply.Error("Groq rejected the API key (401)."), chat.send("second"))
        assertEquals(listOf(ChatMessage("user", "first"), ChatMessage("assistant", "ok")), store.load(Characters.JIM_ID))
        reply("fine")
        chat.send("third")
        server.takeRequest(); server.takeRequest()
        val body = server.takeRequest().body.readUtf8()
        assertTrue("second" !in body)
    }

    @Test fun finishUsesJsonModeAndReturnsValidatedTasks() = runTest {
        reply("""{"tasks":[{"action":"add","title":"Walk","cadence":{"days":"daily"}}]}""")
        val result = conversation().finish()
        assertTrue(result is CoachFinish.Proposal)
        assertEquals(CoachTask.Add("Walk", Cadence(DayOfWeek.entries.toSet())), result.tasks.single())
        assertTrue("json_object" in server.takeRequest().body.readUtf8())
    }

    @Test fun malformedOrInvalidProposalReturnsNoTasks() = runTest {
        reply("not json")
        assertTrue(conversation().finish() is CoachFinish.Rejected)
        reply("""{"tasks":[{"action":"remove","id":"nope"}]}""")
        assertTrue(conversation(tasks = listOf(walk)).finish() is CoachFinish.Rejected)
    }

    @Test fun clearForgetsOnlyThatCharactersConversation() = runTest {
        store.save("jim", listOf(ChatMessage("user", "hi")))
        store.save("other", listOf(ChatMessage("user", "yo")))
        store.clear("jim")
        assertEquals(emptyList(), ConversationStore(storeFile).load("jim"))
        assertEquals(listOf(ChatMessage("user", "yo")), ConversationStore(storeFile).load("other"))
    }

    private val validProposal = """{"tasks":[]}"""
    private val url get() = server.url("/").toString().trimEnd('/')

    @Test fun checkInPromptIncludesCurrentCoachTasksButNotTheRawTranscript() = runTest {
        store.save("jim", listOf(ChatMessage("user", "I will walk on Mondays")))
        reply("Welcome back")
        conversation(tasks = listOf(walk), lastConversationAt = met).send("how am I doing")
        val body = server.takeRequest().body.readUtf8()
        assertTrue("I will walk on Mondays" !in body)
        assertTrue("Walk 20 minutes" in body && "t1" in body)
    }

    @Test fun aFactFromAFinishedConversationIsInALaterPromptForAnyCharacter() = runTest {
        reply("Nice")
        val chat = conversation()
        chat.send("I am vegetarian")
        reply(validProposal)
        reply("""{"shared":["Player is vegetarian"],"characters":{}}""")
        assertTrue(chat.finish() is CoachFinish.Proposal)
        repeat(3) { server.takeRequest() }
        reply("Hello")
        CoachConversation(Characters.Nutritionist, CoachClient("key-1", url), store, memoryStore, { false }, { emptyList() }).send("hi")
        assertTrue("Player is vegetarian" in server.takeRequest().body.readUtf8())
    }

    @Test fun aCharactersNoteIsAbsentFromAnotherCharactersPrompt() = runTest {
        memoryStore.save(Memory(characters = mapOf("jim" to listOf("Jim-only secret"))))
        reply("Hello")
        CoachConversation(Characters.Nutritionist, CoachClient("key-1", url), store, memoryStore, { false }, { emptyList() }).send("hi")
        assertTrue("Jim-only secret" !in server.takeRequest().body.readUtf8())
        reply("Hello")
        conversation().send("hi")
        assertTrue("Jim-only secret" in server.takeRequest().body.readUtf8())
    }

    @Test fun invalidOrFailingMemoryUpdateLeavesNotesAndProposalAlone() = runTest {
        val notes = Memory(shared = listOf("old"))
        memoryStore.save(notes)
        reply(validProposal)
        reply("not json")
        assertTrue(conversation().finish() is CoachFinish.Proposal)
        assertEquals(notes, memoryStore.load())
        reply(validProposal)
        reply("", status = 503)
        assertTrue(conversation().finish() is CoachFinish.Proposal)
        assertEquals(notes, memoryStore.load())
    }

    @Test fun onDeviceOnlySendsNoMemoryCall() = runTest {
        val notes = Memory(shared = listOf("old"))
        memoryStore.save(notes)
        assertEquals(CoachFinish.CloudRequired, conversation(onDeviceOnly = true).finish())
        assertEquals(0, server.requestCount)
        assertEquals(notes, memoryStore.load())
    }

    @Test fun taggedReplyIsStrippedAndSavedWithItsExpression() = runTest {
        reply("[sad] Tough week")
        assertEquals(CoachReply.Reply("Tough week", Expression.SAD), conversation().send("hi"))
        assertEquals(
            listOf(ChatMessage("user", "hi"), ChatMessage("assistant", "Tough week", Expression.SAD)),
            ConversationStore(storeFile).load(Characters.JIM_ID),
        )
    }

    @Test fun tagsAfterSentencesAreStrippedAndTheLastOneIsTheExpression() = runTest {
        reply("Good on ya.[neutral] What's driving you to get moving now?[stern]")
        val text = "Good on ya. What's driving you to get moving now?"
        assertEquals(CoachReply.Reply(text, Expression.STERN), conversation().send("hi"))
        assertEquals(ChatMessage("assistant", text, Expression.STERN), ConversationStore(storeFile).load(Characters.JIM_ID).last())
    }

    @Test fun aReplyListingManyQuestionsKeepsOnlyTheFirst() = runTest {
        reply("[thinking] What's the main reason you'd like fun food tasks? What would success look like? Do you shop yourself?")
        val text = "What's the main reason you'd like fun food tasks?"
        assertEquals(CoachReply.Reply(text, Expression.THINKING), conversation().send("hi"))
        assertEquals(ChatMessage("assistant", text, Expression.THINKING), ConversationStore(storeFile).load(Characters.JIM_ID).last())
    }

    @Test fun theSystemPromptForbidsListingQuestions() = runTest {
        reply("Hi, what do you do now?")
        conversation().send("hi")
        assertTrue("never list several questions" in server.takeRequest().body.readUtf8())
    }

    @Test fun earlierCoachRepliesAreReplayedWithTheirTagButProposalJsonIsNot() = runTest {
        reply("[stern] Why now?")
        val convo = conversation()
        convo.send("I want to start")
        server.takeRequest()
        reply("[happy] Great")
        convo.send("Because health")
        val second = server.takeRequest().body.readUtf8()
        assertTrue("[stern] Why now?" in second)
        assertEquals("Why now?", ConversationStore(storeFile).load(Characters.JIM_ID)[1].content)
        reply(validProposal)
        reply("""{"shared":[],"characters":{}}""")
        convo.finish()
        server.takeRequest()
        server.takeRequest()
        reply("[sad] Anything else?")
        convo.send("more")
        val later = server.takeRequest().body.readUtf8()
        assertTrue("""\"tasks\":[]""" in later && """[neutral] {""" !in later && "[happy] Great" in later)
    }

    @Test fun untaggedReplyIsNeutralWithFullText() = runTest {
        reply("Plain answer")
        assertEquals(CoachReply.Reply("Plain answer", Expression.NEUTRAL), conversation().send("hi"))
    }

    @Test fun legacyHistoryWithoutExpressionLoadsAsNeutral() = runTest {
        storeFile.writeText("""{"jim":[{"role":"user","content":"hi"},{"role":"assistant","content":"yo","expression":"bogus"}]}""")
        assertEquals(Expression.NEUTRAL, conversation().lastExpression)
        assertEquals(ChatMessage("assistant", "yo"), store.load("jim").last())
    }

    @Test fun historySavedWithAnOldExpressionNameLoadsAsItsMergedOne() = runTest {
        storeFile.writeText("""{"jim":[{"role":"assistant","content":"grr","expression":"angry"},{"role":"assistant","content":"eek","expression":"scared"}]}""")
        assertEquals(listOf(Expression.STERN, Expression.WORRIED), store.load("jim").map { it.expression })
    }

    @Test fun lastExpressionIsTheLastCoachMessagesSavedExpression() = runTest {
        store.save("jim", listOf(ChatMessage("assistant", "grr", Expression.STERN), ChatMessage("user", "sorry")))
        assertEquals(Expression.STERN, conversation().lastExpression)
    }

    @Test fun storeSaveFailureIsAnErrorNotAThrow() = runTest {
        reply("Hello")
        val chat = conversation()
        storeFile.delete()
        storeFile.mkdirs()
        File(storeFile, "blocker").writeText("x")
        assertTrue(chat.send("hi") is CoachReply.Error)
    }

    @Test fun nonIoClientFailureIsAnError() = runTest {
        server.enqueue(MockResponse().setBody("""{"choices":[]}"""))
        assertTrue(conversation().send("hi") is CoachReply.Error)
    }

    @Test fun readyReplyWithValidProposalIsAProposalWithoutTheTag() = runTest {
        reply("[happy] Let's do it [ready]")
        reply("""{"tasks":[{"action":"add","title":"Walk","cadence":{"days":"daily"}}]}""")
        reply("""{"shared":[],"characters":{}}""")
        val result = conversation().send("walking daily")
        assertEquals(
            CoachReply.Proposal("Let's do it", Expression.HAPPY, listOf(CoachTask.Add("Walk", Cadence(DayOfWeek.entries.toSet())))),
            result,
        )
        assertEquals("Let's do it", store.load(Characters.JIM_ID).first { it.role == "assistant" }.content)
    }

    @Test fun readyReplyWithInvalidProposalIsRejectedAndChatContinues() = runTest {
        reply("Ready [ready]")
        reply("not json")
        val chat = conversation()
        val result = chat.send("hi")
        assertTrue(result is CoachReply.Rejected)
        assertEquals("Ready", result.text)
        reply("Go on")
        assertEquals(CoachReply.Reply("Go on"), chat.send("more"))
    }

    @Test fun aCheckInOpensWithTheCoachReactingToTheRecord() = runTest {
        val chat = conversation(lastConversationAt = met, progress = CoachProgress(5, 1, listOf(TaskProgress("Walk", "Every day", 5, 1))))
        assertTrue(chat.coachOpens)
        reply("[happy] Five walks! How did they feel?")
        assertEquals(CoachReply.Reply("Five walks! How did they feel?", Expression.HAPPY), chat.open())
        val system = systemPromptOf(server.takeRequest().body.readUtf8())
        assertTrue("This chat is a check-in" in system && "7 days ago" in system && "Walk (Every day): done 5, missed 1" in system)
        assertEquals(listOf("Five walks! How did they feel?"), store.load("jim").map { it.content })
        assertTrue(!chat.coachOpens)
    }

    @Test fun aFirstMeetingIsNotACheckIn() = runTest {
        reply("Hi")
        val chat = conversation()
        assertTrue(!chat.coachOpens)
        chat.send("hey")
        assertTrue("This chat is a check-in" !in server.takeRequest().body.readUtf8())
    }

    @Test fun aFinishedConversationStaysInTheHistoryAfterANewOne() = runTest {
        reply("[happy] Let's go [ready]")
        reply(validProposal)
        reply("""{"shared":[],"characters":{}}""")
        conversation().run { send("I walk"); end() }
        repeat(3) { server.takeRequest() }
        val next = conversation(lastConversationAt = met)
        assertEquals(listOf("I walk", "Let's go"), next.earlier.map { it.content })
        reply("Back again?")
        next.open()
        assertTrue("I walk" !in server.takeRequest().body.readUtf8())
        val reopened = conversation(lastConversationAt = met)
        assertEquals(listOf("I walk", "Let's go"), reopened.earlier.map { it.content })
        assertEquals(listOf("Back again?"), reopened.current.map { it.content })
    }

    @Test fun anUnfinishedConversationIsPickedUpWhereItStopped() = runTest {
        reply("How often?")
        conversation().send("I walk")
        server.takeRequest()
        val again = conversation()
        assertEquals(listOf("I walk", "How often?"), again.current.map { it.content })
        reply("Good")
        again.send("Daily")
        assertTrue("How often?" in server.takeRequest().body.readUtf8())
    }

    @Test fun aFinishedChatSavedBeforeEndsWereMarkedIsHistoryInACheckIn() {
        store.save("jim", listOf(ChatMessage("user", "old"), ChatMessage("assistant", "chat")))
        val chat = conversation(lastConversationAt = met)
        assertEquals(listOf("old", "chat"), chat.earlier.map { it.content })
        assertTrue(chat.coachOpens)
    }

    @Test fun openingWithoutTheCloudOrWithAFailureSaysSo() = runTest {
        assertEquals(CoachReply.CloudRequired, conversation(onDeviceOnly = true, lastConversationAt = met).open())
        reply("", status = 401)
        assertTrue(conversation(lastConversationAt = met).open() is CoachReply.Error)
        assertEquals(emptyList(), store.load("jim"))
    }
}
