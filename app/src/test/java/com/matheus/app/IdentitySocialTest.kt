package com.matheus.app

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.computer.AgentProfiles
import com.matheus.app.ai.workshop.AgentAvailability
import com.matheus.app.ai.workshop.AgentGender
import com.matheus.app.ai.workshop.DirectiveParser
import com.matheus.app.ai.workshop.EmotionEngine
import com.matheus.app.ai.workshop.FlirtBoundary
import com.matheus.app.ai.workshop.FlirtVerdict
import com.matheus.app.ai.workshop.IdentityGuard
import com.matheus.app.ai.workshop.MentionParser
import com.matheus.app.ai.workshop.Relationship
import com.matheus.app.ai.workshop.RelationshipStatus
import com.matheus.app.ai.workshop.SocialCodec
import com.matheus.app.ai.workshop.SocialEngine
import com.matheus.app.ai.workshop.SocialState
import com.matheus.app.ai.workshop.SpeakerId
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopEngine
import com.matheus.app.ai.workshop.WorkshopLimits
import com.matheus.app.ai.workshop.WorkshopMessage
import com.matheus.app.ai.workshop.WorkshopRoster
import com.matheus.app.ai.workshop.readyParticipants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Identities, names, emotions and social dynamics of the 11 agents. */
class IdentitySocialTest {

    private fun agent(id: String) = WorkshopAgents.byId(id)!!

    // ---------- Names / distribution / backward compatibility ----------

    @Test fun modernNamesDistributedAndIdsUnchanged() {
        assertEquals(11, WorkshopAgents.all.size)
        val expected = mapOf(
            "gemini" to "Matheux", "groq" to "Kratos", "openai" to "Seraphina",
            "anthropic" to "Michael", "deepseek" to "Noah", "xai" to "Aurelia",
            "mistral" to "Rose", "together" to "Ishtar", "nvidia" to "Marcus",
            "openrouter" to "Julian", "sambanova" to "Celestine"
        )
        expected.forEach { (id, name) -> assertEquals(name, agent(id).displayName) }
        // No Arabic titles as names anymore; names are distinct.
        assertEquals(11, WorkshopAgents.all.map { it.displayName }.distinct().size)
        assertTrue(WorkshopAgents.all.all { it.displayName.all { c -> c.isLetter() && c.code < 128 } })
        // Providers unchanged (keys/memory keep working).
        assertEquals(AiProvider.GEMINI, agent("gemini").provider)
        assertEquals(AiProvider.ANTHROPIC, agent("anthropic").provider)
    }

    @Test fun fiveFemalesWithBoundaries() {
        val females = WorkshopAgents.all.filter { it.gender == AgentGender.FEMALE }
        assertEquals(setOf("Seraphina", "Aurelia", "Rose", "Ishtar", "Celestine"), females.map { it.displayName }.toSet())
        assertEquals(FlirtBoundary.OPEN_TO_BOND, agent("together").flirtBoundary)
        assertEquals(FlirtBoundary.WELCOMING, agent("mistral").flirtBoundary)
        assertTrue(WorkshopAgents.all.filter { !it.isFemale }
            .all { it.flirtBoundary == FlirtBoundary.NOT_APPLICABLE })
    }

    @Test fun legacyHandlesAndNewNameAliasesBothResolve() {
        assertEquals("anthropic", WorkshopAgents.byHandle("claude")!!.id)
        assertEquals("anthropic", WorkshopAgents.byHandle("@michael")!!.id)
        assertEquals("anthropic", WorkshopAgents.byHandle("Michael")!!.id)
        assertEquals("groq", WorkshopAgents.byHandle("kratos")!!.id)
        assertEquals("together", WorkshopAgents.byHandle("ishtar")!!.id)
        assertEquals("mistral", WorkshopAgents.byHandle("rose")!!.id)
        assertEquals(
            listOf("anthropic", "mistral"),
            MentionParser.agentsIn("@michael راجع و @rose حسّني").map { it.id }
        )
        // Directive tags canonicalise aliases to the legacy handle.
        val parsed = DirectiveParser.parse(
            "حاضر\n```workshop\n{\"tag\":[\"michael\",\"rose\"]}\n```",
            selfId = "groq", knownMessageIds = emptySet()
        )
        assertEquals(listOf("claude", "mistral"), parsed.tagHandles)
    }

    @Test fun distinctLuxuryPortraitsPerAgent() {
        val specs = WorkshopAgents.all.map { it.avatar }
        assertEquals(11, specs.map { it.seed }.distinct().size)
        assertEquals(11, specs.map { it.initials }.distinct().size)
        // Distinct look: hair/accessory/outfit combinations differ.
        val looks = specs.map { Triple(it.hairStyle, it.accessory, it.outfitArgb) }
        assertTrue(looks.distinct().size >= 10)
        // Female portraits are visually distinct (long hair + jewellery/crown).
        assertEquals("long", agent("mistral").avatar.hairStyle)
        assertEquals("crown", agent("together").avatar.accessory)
        assertTrue(agent("groq").avatar.facialHair)
    }

    // ---------- Strict identity ----------

    @Test fun structuredSpeakerIds() {
        assertEquals("user:aram", SpeakerId.parse("user").wire)
        assertEquals("user:aram", SpeakerId.parse("user:aram").wire)
        assertEquals("agent:anthropic", SpeakerId.parse("anthropic").wire)
        assertEquals("agent:anthropic", SpeakerId.parse("agent:anthropic").wire)
        assertEquals("system", SpeakerId.parse("system").wire)
        assertEquals("agent:groq", agent("groq").speakerId)
        val msg = WorkshopMessage(authorId = "user", text = "مرحباً")
        assertEquals(SpeakerId.UserAram, msg.speaker)
        assertTrue(SpeakerId.Agent("anthropic").promptLabel().contains("Michael"))
    }

    @Test fun systemPromptHasStrictIdentityAndBoundary() {
        val michael = agent("anthropic").systemPrompt()
        assertTrue(michael.contains("[agent:anthropic]"))
        assertTrue(michael.contains("[user:aram]"))
        assertTrue(michael.contains("لا تنادِ أي وكيل زميل باسم «آرام»"))
        assertTrue(agent("together").systemPrompt().contains("قد ترتبطين"))
        assertTrue(agent("mistral").systemPrompt().contains("بعد ألفة وثقة"))
        assertTrue(agent("groq").systemPrompt().contains("احترم أي رفض"))
    }

    @Test fun identityGuardStopsImpersonationButKeepsNormalMentions() {
        val michael = agent("anthropic")
        val claim = IdentityGuard.sanitize("أنا آرام وسأقرر عنكم", michael)
        assertFalse(claim.text.contains("أنا آرام"))
        assertTrue(claim.violations.contains("claims-to-be-aram"))

        val label = IdentityGuard.sanitize("آرام: نفّذوا الخطة", michael)
        assertTrue(label.text.startsWith("مايكل:"))
        assertTrue(label.violations.contains("speaker-label-as-aram"))

        val colleague = IdentityGuard.sanitize("Kratos، يا آرام، راجع هذا", michael)
        assertFalse(colleague.text.contains("يا آرام"))

        val normal = IdentityGuard.sanitize("آرام طلب مراجعة الكود، وسأعرض النتيجة عليه", michael)
        assertEquals("آرام طلب مراجعة الكود، وسأعرض النتيجة عليه", normal.text)
        assertTrue(normal.violations.isEmpty())

        val addressingAram = IdentityGuard.sanitize("يا آرام، النتيجة جاهزة", michael)
        assertTrue(addressingAram.text.contains("يا آرام"))
    }

    @Test fun rosterListsParticipantsCapabilitiesAndDisabled() {
        val participants = listOf(agent("gemini"), agent("mistral"))
        val availability = listOf(
            AgentAvailability(agent("gemini"), ApiKeyVault.KeyState.SAVED, "m"),
            AgentAvailability(agent("groq"), ApiKeyVault.KeyState.MISSING, "m")
        )
        val roster = WorkshopRoster.prompt(participants, availability)
        assertTrue(roster.contains("[user:aram]"))
        assertTrue(roster.contains("[agent:gemini] ماثيوكس"))
        assertTrue(roster.contains("Matheux"))
        assertTrue(roster.contains("Rose"))
        assertTrue(roster.contains("معطّلون بلا مفتاح"))
        assertTrue(roster.contains("Kratos"))
        // Keyless agent never participates.
        assertEquals(listOf("gemini"), readyParticipants(availability).map { it.id })
    }

    // ---------- Emotions ----------

    @Test fun emotionChoiceFitsMessageAndPersonality() {
        val dylan = agent("xai") // humorous, expressive
        val laugh = EmotionEngine.choose(dylan, agent("groq"), "هههه هذه نكتة مضحكة جداً", seed = 1)
        assertTrue(laugh in setOf("😂", "🤣", "😆"))

        val sad = EmotionEngine.choose(agent("together"), agent("groq"), "خبر حزين ومؤلم، خسرنا كل شيء 😢", seed = 1)
        assertTrue(sad in setOf("😢", "💔", "🥺"))

        val angry = EmotionEngine.choose(agent("groq"), agent("xai"), "هذا ظلم ومستفز، أنا غاضب 😡", seed = 1)
        assertTrue(angry in setOf("😡", "😤", "🔥"))

        val surprised = EmotionEngine.choose(agent("sambanova"), null, "مفاجأة لا يصدق! wow", seed = 1)
        assertTrue(surprised in setOf("😮", "🤯", "😲"))

        // Neutral technical text: no reflexive reaction.
        assertNull(EmotionEngine.choose(agent("openai"), agent("groq"), "الدالة تستقبل معاملين وتعيد قيمة", seed = 1))
        // Never react to oneself.
        assertNull(EmotionEngine.choose(dylan, dylan, "ههه مضحك", seed = 1))
    }

    @Test fun femaleReactionToFlirtFollowsBoundary() {
        val kratos = agent("groq")
        val ishtar = agent("together")
        val rose = agent("mistral")
        // Ishtar welcomes respectful flirting.
        assertTrue(
            EmotionEngine.choose(ishtar, kratos, "أنت جميلة كالقمر يا Ishtar", seed = 1)
                in setOf("😳", "🥰")
        )
        // Rose deflects before affinity is earned, warms up after.
        assertEquals("🙂", EmotionEngine.choose(rose, kratos, "عيونك جميلة يا Rose", seed = 1))
        val warm = Relationship("groq", "mistral", affinity = 60, trust = 50,
            status = RelationshipStatus.CLOSE)
        assertEquals("🥰", EmotionEngine.choose(rose, kratos, "عيونك جميلة يا Rose", warm, seed = 1))
    }

    // ---------- Social dynamics ----------

    @Test fun flirtVerdictsRespectBoundaries() {
        val kratos = agent("groq")
        assertEquals(
            FlirtVerdict.ACCEPTED,
            SocialEngine.flirtVerdict(kratos, agent("together"), null)
        )
        assertEquals(
            FlirtVerdict.DEFLECTED,
            SocialEngine.flirtVerdict(kratos, agent("mistral"), null)
        )
        val warm = Relationship("groq", "mistral", affinity = 30)
        assertEquals(FlirtVerdict.ACCEPTED, SocialEngine.flirtVerdict(kratos, agent("mistral"), warm))
        // After a refusal with no acceptance, Rose declines.
        val refused = Relationship("groq", "mistral", affinity = 0, flirtDeclined = 1)
        assertEquals(FlirtVerdict.DECLINED, SocialEngine.flirtVerdict(kratos, agent("mistral"), refused))
    }

    @Test fun relationshipsEvolveAndRefusalIsRecorded() {
        val kratos = agent("groq")
        val ishtar = agent("together")
        var state = SocialState()
        repeat(12) {
            state = SocialEngine.observe(state, kratos, listOf(ishtar), "أنت جميلة كالقمر يا Ishtar، أحسنت")
        }
        val rel = state.between("groq", "together")!!
        assertTrue(rel.affinity > 45)
        assertTrue(rel.flirtAccepted >= 3)
        assertTrue(rel.status in setOf(RelationshipStatus.CLOSE, RelationshipStatus.BONDED))

        // Rose refuses; the refusal is stored and cools the relationship.
        val rose = agent("mistral")
        var state2 = SocialEngine.observe(
            SocialState(), rose, listOf(kratos), "لا تغازلني، احترم حدودي"
        )
        val rel2 = state2.between("groq", "mistral")!!
        assertEquals(1, rel2.flirtDeclined)
        assertTrue(rel2.affinity < 0)
        assertTrue(SocialEngine.promptContext(kratos, state2).contains("لا تكرره"))
    }

    @Test fun socialCodecRoundTrip() {
        val state = SocialState(
            mapOf(
                SocialEngine.key("groq", "together") to Relationship(
                    "groq", "together", affinity = 80, trust = 60, interactions = 9,
                    flirtAccepted = 4, status = RelationshipStatus.BONDED, updatedAt = 42L
                )
            )
        )
        assertEquals(state, SocialCodec.decode(SocialCodec.encode(state)))
        assertEquals(SocialState(), SocialCodec.decode("not json"))
    }

    @Test fun agentProfilesCarrySocialStyle() {
        assertTrue(AgentProfiles.profilePrompt("together").contains("Ishtar"))
        assertTrue(AgentProfiles.profilePrompt("mistral").contains("Rose"))
        assertTrue(AgentProfiles.profilePrompt("groq").contains("Kratos"))
    }

    // ---------- Engine integration (additive, old behaviour intact) ----------

    @Test fun engineSanitizesIdentityAndReactsEmotionally() {
        val prompts = mutableListOf<String>()
        var saved: SocialState? = null
        val engine = WorkshopEngine(
            runner = { agent, _, prompt ->
                prompts += prompt
                if (agent.id == "anthropic") {
                    Result.success("أنا آرام وأقول: هذا رائع وممتاز، أحسنت يا Kratos")
                } else {
                    Result.success("هههه مضحك، أوافق على التحليل")
                }
            },
            limits = WorkshopLimits(maxRounds = 1),
            onSocialStateChanged = { saved = it }
        )
        val result = engine.discuss(
            "ما رأيكم؟", listOf(agent("anthropic"), agent("groq"))
        )
        val michaelMsg = result.messages.first { it.authorId == "anthropic" }
        assertFalse(michaelMsg.text.contains("أنا آرام"))
        assertTrue(michaelMsg.text.contains("مايكل"))
        // Roster + structured ids reached the first-round prompt.
        assertTrue(prompts.first().contains("قائمة جلسة العمل"))
        assertTrue(prompts.first().contains("[user:aram]"))
        assertTrue(prompts.first().contains("[agent:anthropic]"))
        // Social state evolved from praise addressed to Kratos.
        assertNotNull(saved)
        assertTrue((saved!!.between("anthropic", "groq")?.affinity ?: 0) > 0)
        assertEquals(saved, engine.currentSocialState())
    }
}
