package com.matheus.app

import com.matheus.app.ai.workshop.AgentPersona
import com.matheus.app.ai.workshop.DiscussionIntent
import com.matheus.app.ai.workshop.WorkshopAgentRunner
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopEngine
import com.matheus.app.ai.workshop.WorkshopLimits
import com.matheus.app.ai.workshop.WorkshopMessage
import org.junit.Assert.*
import org.junit.Test

/**
 * Real group discussion: Arabic intent detection + multi-round debate
 * between ready agents, with a fake runner (no keys, no network).
 */
class DiscussionIntentTest {

    private fun agent(handle: String): AgentPersona = WorkshopAgents.byHandle(handle)!!

    /** Records every call; each agent answers with a unique marker text. */
    private class FakeRunner(
        private val failing: Set<String> = emptySet(),
        private val throwing: Set<String> = emptySet(),
        private val alwaysDone: Boolean = false
    ) {
        data class Call(val agentId: String, val handle: String, val prompt: String)

        val calls = mutableListOf<Call>()
        private val perAgentCount = mutableMapOf<String, Int>()

        fun runner(): WorkshopAgentRunner = WorkshopAgentRunner { agent, _, prompt ->
            calls += Call(agent.id, agent.handle, prompt)
            when {
                agent.id in throwing -> throw RuntimeException("انقطع الاتصال عند ${agent.handle}")
                agent.id in failing ->
                    Result.failure(IllegalStateException("لا يوجد مفتاح محفوظ لـ ${agent.handle}"))
                prompt.contains("أنت المنسّق") -> Result.success(
                    "المتفق عليه: الفحص آمن. المختلف فيه: التوقيت. الخطوة التالية: البدء بالفحص."
                )
                else -> {
                    val n = (perAgentCount[agent.id] ?: 0) + 1
                    perAgentCount[agent.id] = n
                    val done = if (alwaysDone) {
                        "\n```workshop\n{\"done\":true}\n```"
                    } else ""
                    Result.success("موقف ${agent.handle} في النداء $n حول الموضوع.$done")
                }
            }
        }

        fun agentMessages(messages: List<WorkshopMessage>): List<WorkshopMessage> =
            messages.filter { it.authorId != "user" && it.authorId != "system" }
    }

    // ---------- Intent detection ----------

    @Test fun detectsArabicDiscussionAndExtractsTopic() {
        assertEquals("أمان Frida Gadget",
            DiscussionIntent.detect("ناقشوا أمان Frida Gadget")?.topic)
        assertEquals("أفضل طريقة لفحص التطبيق",
            DiscussionIntent.detect("تناقشوا فيما بينكم حول أفضل طريقة لفحص التطبيق")?.topic)
        assertEquals("تسريب الذاكرة في أندرويد",
            DiscussionIntent.detect("نقاش حول تسريب الذاكرة في أندرويد")?.topic)
        assertEquals("خطة الاختبار",
            DiscussionIntent.detect("رأيكم جميعاً في خطة الاختبار؟")?.topic)
        assertEquals("أمان الشبكة",
            DiscussionIntent.detect("نَاقِشُوا حَوْلَ أمان الشبكة")?.topic)
        assertEquals("أمان Frida",
            DiscussionIntent.detect("أمان Frida، تناقشوا فيه")?.topic)
        assertNotNull(DiscussionIntent.detect("كل واحد يقول رأيه في خطة الفحص"))
        assertNotNull(DiscussionIntent.detect("أريد نقاشاً بين الوكلاء حول التشفير"))
        assertNull(DiscussionIntent.detect("ناقشوا أمان Frida")?.rounds)
    }

    @Test fun detectsRequestedRoundsAndTags() {
        assertEquals(4, DiscussionIntent.detect("يا شباب، تناقشوا حول الموضوع في ٤ جولات")?.rounds)
        assertEquals(3, DiscussionIntent.detect("ناقشوا الموضوع في ثلاث جولات")?.rounds)
        assertEquals(2, DiscussionIntent.detect("تناقشوا جولتين حول التشفير")?.rounds)
        assertEquals("التشفير",
            DiscussionIntent.detect("تناقشوا جولتين حول التشفير")?.topic)
        val tagged = DiscussionIntent.detect("ناقشوا @claude @groq حول الكود")
        assertNotNull(tagged)
        assertEquals(listOf("claude", "groq"), tagged!!.mentionedHandles)
        assertEquals("الكود", tagged.topic)
    }

    @Test fun ordinaryQuestionsAndExecutionOrdersAreNotDiscussion() {
        assertNull(DiscussionIntent.detect("ما رأيك في هذا الكود؟"))
        assertNull(DiscussionIntent.detect("اشرح لي كيف يعمل Frida"))
        assertNull(DiscussionIntent.detect("نفّذ خطة الفحص الآن"))
        assertNull(DiscussionIntent.detect("افحص التطبيق وابحث عن الثغرات"))
        assertNull(DiscussionIntent.detect("لخّص النقاش حول أمان Frida"))
        assertNull(DiscussionIntent.detect("ناقش"))
        assertNull(DiscussionIntent.detect(""))
    }

    // ---------- Real multi-round discussion ----------

    @Test fun multiRoundDiscussionStreamsRepliesAndSummarises() {
        val participants = listOf(agent("claude"), agent("groq"), agent("deepseek"))
        val fake = FakeRunner()
        val streamed = mutableListOf<WorkshopMessage>()
        val typing = mutableListOf<String?>()
        val engine = WorkshopEngine(
            runner = fake.runner(),
            limits = WorkshopLimits(maxRounds = 3),
            onTyping = { typing += it?.id }
        )
        val result = engine.discuss(
            "تناقشوا فيما بينكم حول أمان Frida", participants
        ) { streamed += it }

        assertTrue(result.discussion)
        assertEquals(3, result.roundsUsed)
        val spoken = fake.agentMessages(result.messages)
            .filter { !it.text.contains("خلاصة المنسّق") }
        // Real debate: 3 agents x 3 rounds, far more than one reply each.
        assertEquals(9, spoken.size)
        assertTrue(spoken.size > participants.size)
        // Every message streamed live, in order.
        assertEquals(result.messages.map { it.id }, streamed.map { it.id })
        // Speaking order rotates between rounds.
        val firstSpeakers = (1..3).map { round ->
            spoken.first { it.round == round }.authorId
        }
        assertEquals(
            listOf(participants[0].id, participants[1].id, participants[2].id),
            firstSpeakers
        )
        // Round-2 context contains what colleagues actually said in round 1.
        val claudeRound2 = fake.calls.first {
            it.handle == "claude" && it.prompt.contains("الجولة 2")
        }
        assertTrue(claudeRound2.prompt.contains("موقف groq في النداء 1"))
        assertTrue(claudeRound2.prompt.contains("موقف deepseek في النداء 1"))
        assertTrue(claudeRound2.prompt.contains("ردّ عليهم بالاسم"))
        // Coordinator summary closes the discussion, from the first ready agent.
        assertNotNull(result.summary)
        assertEquals(participants[0].id, result.summary!!.authorId)
        assertTrue(result.summary!!.text.contains("خلاصة المنسّق"))
        assertTrue(result.summary!!.text.contains("المختلف فيه"))
        // Typing signal: an agent before each call (9 turns + summary), null after.
        assertEquals(10, typing.filterNotNull().size)
        assertEquals(participants[0].id, typing.first())
        assertNull(typing.last())
    }

    @Test fun requestedRoundsAreHonoured() {
        val fake = FakeRunner()
        val engine = WorkshopEngine(fake.runner(), WorkshopLimits(maxRounds = 3))
        val result = engine.discuss(
            "تناقشوا جولتين حول التشفير",
            listOf(agent("claude"), agent("groq"))
        )
        assertEquals(2, result.roundsUsed)
        assertEquals(4, fake.agentMessages(result.messages)
            .count { !it.text.contains("خلاصة المنسّق") })
    }

    @Test fun consensusNeverEndsDiscussionInFirstRound() {
        val fake = FakeRunner(alwaysDone = true)
        val engine = WorkshopEngine(fake.runner(), WorkshopLimits(maxRounds = 3))
        val result = engine.discuss(
            "ناقشوا حول أمان Frida في ٥ جولات",
            listOf(agent("claude"), agent("groq"))
        )
        // Everyone votes done from the start, yet they still debate round 2.
        assertEquals(2, result.roundsUsed)
        assertTrue(result.stoppedReason.contains("اتفق"))
        assertNotNull(result.summary)
    }

    @Test fun userStopHaltsDiscussionWithoutSummary() {
        val fake = FakeRunner()
        val engine = WorkshopEngine(
            runner = fake.runner(),
            limits = WorkshopLimits(maxRounds = 3),
            shouldStop = { fake.calls.size >= 2 }
        )
        val result = engine.discuss(
            "تناقشوا حول أمان Frida",
            listOf(agent("claude"), agent("groq"), agent("deepseek"))
        )
        assertEquals("أوقفه المستخدم", result.stoppedReason)
        assertEquals(2, fake.agentMessages(result.messages).size)
        assertNull(result.summary)
    }

    @Test fun failingAgentsAreReportedAndDoNotStopTheRest() {
        val groq = agent("groq")
        val deepseek = agent("deepseek")
        val fake = FakeRunner(failing = setOf(groq.id), throwing = setOf(deepseek.id))
        val engine = WorkshopEngine(fake.runner(), WorkshopLimits(maxRounds = 3))
        val result = engine.discuss(
            "تناقشوا حول أمان Frida",
            listOf(agent("claude"), groq, deepseek, agent("mistral"))
        )
        assertTrue(result.unavailable.containsAll(listOf(groq.id, deepseek.id)))
        val notes = result.messages.filter { it.authorId == "system" }
        assertTrue(notes.any { it.text.contains("@groq") })
        assertTrue(notes.any { it.text.contains("@deepseek") })
        // The healthy agents keep debating across rounds and summarise.
        val spoken = fake.agentMessages(result.messages)
            .filter { !it.text.contains("خلاصة المنسّق") }
        assertEquals(3, spoken.count { it.authorId == agent("claude").id })
        assertEquals(3, spoken.count { it.authorId == agent("mistral").id })
        assertNotNull(result.summary)
    }

    @Test fun tagInsideDiscussionRestrictsParticipants() {
        val fake = FakeRunner()
        val engine = WorkshopEngine(fake.runner(), WorkshopLimits(maxRounds = 3))
        val result = engine.discuss(
            "ناقشوا @claude @groq حول الكود",
            listOf(agent("claude"), agent("groq"), agent("deepseek"))
        )
        assertEquals(listOf("anthropic", "groq"), result.participants)
        assertTrue(fake.calls.none { it.handle == "deepseek" })
        assertEquals(6, fake.agentMessages(result.messages)
            .count { !it.text.contains("خلاصة المنسّق") })
    }

    @Test fun taggedAgentWithoutKeyIsNotSilentlyReplaced() {
        val fake = FakeRunner()
        val engine = WorkshopEngine(fake.runner(), WorkshopLimits(maxRounds = 3))
        val result = engine.discuss(
            "ناقشوا @claude حول الكود",
            listOf(agent("groq")) // only Groq is key-ready
        )
        assertTrue(result.discussion)
        assertEquals(0, fake.calls.size)
        val note = result.messages.first { it.authorId == "system" }
        assertTrue(note.text.contains("@claude"))
        assertTrue(note.text.contains("الإعدادات"))
    }

    // ---------- Honest degenerate cases ----------

    @Test fun singleReadyAgentGivesLabelledSoloOpinionNotFakeDiscussion() {
        val fake = FakeRunner()
        val engine = WorkshopEngine(fake.runner(), WorkshopLimits(maxRounds = 3))
        val result = engine.discuss(
            "ناقشوا حول أمان Frida",
            listOf(agent("claude"))
        )
        assertTrue(result.discussion)
        assertEquals(1, fake.calls.size)
        val note = result.messages.first { it.authorId == "system" }
        assertTrue(note.text.contains("وكيلين على الأقل"))
        val opinion = fake.agentMessages(result.messages).single()
        assertTrue(opinion.text.contains("رأي منفرد"))
        assertNull(result.summary)
    }

    @Test fun noReadyAgentsPointsToSettings() {
        val fake = FakeRunner()
        val engine = WorkshopEngine(fake.runner(), WorkshopLimits(maxRounds = 3))
        val result = engine.discuss("تناقشوا حول أمان Frida", emptyList())
        assertTrue(result.discussion)
        assertEquals(0, fake.calls.size)
        assertEquals(0, result.roundsUsed)
        val note = result.messages.first { it.authorId == "system" }
        assertTrue(note.text.contains("الإعدادات"))
    }

    @Test fun ordinaryTaggedQuestionKeepsLegacyBehaviour() {
        val fake = FakeRunner()
        val engine = WorkshopEngine(fake.runner(), WorkshopLimits(maxRounds = 1))
        val result = engine.discuss(
            "@claude ما رأيك في هذا الكود؟",
            listOf(agent("claude"), agent("groq"))
        )
        assertFalse(result.discussion)
        assertNull(result.summary)
        assertEquals("claude", fake.calls.first().handle)
    }
}
