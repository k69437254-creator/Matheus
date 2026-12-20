package com.matheus.app

import com.matheus.app.ai.workshop.ArabicNames
import com.matheus.app.ai.workshop.DirectiveParser
import com.matheus.app.ai.workshop.EmojiStyle
import com.matheus.app.ai.workshop.IdentityGuard
import com.matheus.app.ai.workshop.PlanImageModel
import com.matheus.app.ai.workshop.PlanStep
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopCodec
import com.matheus.app.ai.workshop.WorkshopExecutionPlan
import com.matheus.app.ai.workshop.WorkshopMessage
import com.matheus.app.ai.workshop.WorkshopRoster
import com.matheus.app.ai.SystemReportSettings
import com.matheus.app.ui.SwipeReplyLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicNamesEmojiPlanTest {

    @Test fun everyAgentHasArabicNameAndEnglishAccount() {
        assertEquals(11, WorkshopAgents.all.size)
        WorkshopAgents.all.forEach { agent ->
            assertTrue(agent.arabicName.isNotBlank())
            assertTrue(agent.displayName.all { it.code < 128 })
        }
        assertEquals("ماثيوكس", WorkshopAgents.byId("gemini")!!.arabicName)
        assertEquals("كريتوس", WorkshopAgents.byId("groq")!!.arabicName)
        assertEquals("عشتار", WorkshopAgents.byId("together")!!.arabicName)
        assertEquals("روز", WorkshopAgents.byId("mistral")!!.arabicName)
        // Arabic name resolves for tagging; legacy handle still works.
        assertEquals("groq", WorkshopAgents.byHandle("كريتوس")!!.id)
        assertEquals("anthropic", WorkshopAgents.byHandle("claude")!!.id)
        assertEquals("anthropic", WorkshopAgents.byHandle("michael")!!.id)
    }

    @Test fun arabicTextLocalizesColleagueNamesOnly() {
        val text = "أحسنت يا Kratos، ويا Ishtar راجعي النتيجة مع Michael قبل التنفيذ النهائي"
        val out = ArabicNames.localize(text)
        assertTrue(out.contains("كريتوس"))
        assertTrue(out.contains("عشتار"))
        assertTrue(out.contains("مايكل"))
        assertFalse(out.contains("Kratos"))
    }

    @Test fun tagsCodeAndUrlsAreUntouched() {
        val text = "يا فريق، راجعوا @kratos والكود `val Kratos = 1` والرابط " +
            "https://example.com/Kratos ثم أكملوا العمل على المهمة الحالية بدقة"
        val out = ArabicNames.localize(text)
        assertTrue(out.contains("@kratos"))
        assertTrue(out.contains("`val Kratos = 1`"))
        assertTrue(out.contains("https://example.com/Kratos"))
    }

    @Test fun englishTextIsUntouched() {
        val text = "Kratos and Michael should review the plan before execution starts"
        assertEquals(text, ArabicNames.localize(text))
    }

    @Test fun identityGuardLocalizesAndRosterUsesArabicNames() {
        val self = WorkshopAgents.byId("gemini")!!
        val guarded = IdentityGuard.sanitize(
            "اتفقت مع Kratos وRose على خطة التنفيذ الكاملة للمهمة الحالية", self
        )
        assertTrue(guarded.text.contains("كريتوس"))
        assertTrue(guarded.text.contains("روز"))
        val roster = WorkshopRoster.prompt(WorkshopAgents.all.take(3))
        assertTrue(roster.contains("ماثيوكس"))
        assertTrue(roster.contains("Matheux"))
        assertTrue(self.systemPrompt().contains("ماثيوكس"))
    }

    @Test fun swipeReplyIsLeftOnly() {
        // Rightward drag never moves the bubble.
        assertEquals(80f, SwipeReplyLogic.clampOffset(0f, 80f, 200f), 0.001f)
        assertEquals(0f, SwipeReplyLogic.clampOffset(0f, -80f, 200f), 0.001f)
        // Leftward drag moves, capped.
        assertEquals(200f, SwipeReplyLogic.clampOffset(150f, 100f, 200f), 0.001f)
        assertTrue(SwipeReplyLogic.triggered(60f, 56f))
        assertFalse(SwipeReplyLogic.triggered(40f, 56f))
        assertFalse(SwipeReplyLogic.triggered(-80f, 56f))
        assertEquals(0f, SwipeReplyLogic.progress(-30f, 56f), 0.001f)
        assertEquals(1f, SwipeReplyLogic.progress(80f, 56f), 0.001f)
    }

    @Test fun emojiVocabularyRichAndSelectionDeterministic() {
        assertTrue(EmojiStyle.reactionVocabulary.size >= 60)
        // Legacy reactions remain allowed.
        listOf("👍", "❤️", "😂", "🔥", "🎉", "🥺").forEach {
            assertTrue(it in DirectiveParser.ALLOWED_EMOJI)
        }
        assertEquals(
            EmojiStyle.choose(EmojiStyle.Mood.LAUGH, 7),
            EmojiStyle.choose(EmojiStyle.Mood.LAUGH, 7)
        )
        // Gating: never decorate code or very long technical text.
        assertFalse(EmojiStyle.shouldUseInText(1.0, 0, "```code```"))
        assertFalse(EmojiStyle.shouldUseInText(1.0, 0, "x".repeat(1000)))
        // Reserved agents rarely decorate; expressive ones sometimes do.
        val reserved = (0 until 100).count {
            EmojiStyle.shouldUseInText(0.1, it, "نص قصير")
        }
        val expressive = (0 until 100).count {
            EmojiStyle.shouldUseInText(1.0, it, "نص قصير")
        }
        assertTrue(reserved < expressive)
        assertTrue(expressive <= 45)
        // At most one emoji appended, and not when already ending with one.
        val decorated = EmojiStyle.maybeDecorate("أحسنت يا فريق", EmojiStyle.Mood.JOY, 1.0, 0)
        assertTrue(decorated.length > "أحسنت يا فريق".length)
        assertEquals(
            "أحسنت 🎉",
            EmojiStyle.maybeDecorate("أحسنت 🎉", EmojiStyle.Mood.JOY, 1.0, 0)
        )
    }

    @Test fun planAssignmentOwnersDependenciesAndImageModel() {
        val ready = WorkshopAgents.all.take(3)
        val plan = WorkshopExecutionPlan(
            "فحص التطبيق وإصلاح الخطأ",
            listOf(
                PlanStep("افحص التطبيق الحالي واجمع الأدلة"),
                PlanStep("بعد الفحص أصلح الخطأ المكتشف"),
                PlanStep("تحقق من النتيجة النهائية")
            )
        ).assigned(ready)
        assertEquals("gemini", plan.steps[0].ownerAgentId)
        assertEquals("groq", plan.steps[1].ownerAgentId)
        assertEquals(listOf(0), plan.steps[1].dependsOn)
        assertTrue(plan.steps.all { it.risk.isNotBlank() })
        assertTrue(plan.steps.all { it.verification.isNotBlank() })
        assertEquals("gemini", plan.leader(ready)!!.id)

        val model = PlanImageModel.from(plan, plan.leader(ready), "بدأ التنفيذ الآن", 1234L)
        assertEquals("ماثيوكس", model.leaderArabicName)
        assertEquals("كريتوس", model.steps[1].ownerArabicName)
        assertEquals(listOf(1), model.steps[1].dependsOn)
        val text = model.renderText()
        assertTrue(text.contains("الهدف: فحص التطبيق"))
        assertTrue(text.contains("المسؤول: كريتوس"))
        assertTrue(text.contains("بدأ التنفيذ الآن"))
        // Plan render (text fallback in chat) carries owners too.
        assertTrue(plan.render().contains("المسؤول: ماثيوكس"))
    }

    @Test fun systemReportDisabledByDefaultAndToggleable() {
        assertFalse(SystemReportSettings.DEFAULT_ENABLED)
        val report = WorkshopMessage(authorId = "system", text = "ت".repeat(300))
        val note = WorkshopMessage(authorId = "system", text = "ملاحظة قصيرة")
        val agentMsg = WorkshopMessage(authorId = "gemini", text = "ر".repeat(300))
        assertTrue(SystemReportSettings.isSystemReport(report))
        assertFalse(SystemReportSettings.isSystemReport(note))
        assertFalse(SystemReportSettings.isSystemReport(agentMsg))
        // Disabled (default): report hidden, notes/agent messages shown.
        assertFalse(SystemReportSettings.shouldShow(report, enabled = false))
        assertTrue(SystemReportSettings.shouldShow(note, enabled = false))
        assertTrue(SystemReportSettings.shouldShow(agentMsg, enabled = false))
        // Enabled from Settings: report shows again, feature intact.
        assertTrue(SystemReportSettings.shouldShow(report, enabled = true))
    }

    @Test fun messageImagePathCodecRoundTripAndLegacyCompat() {
        val message = WorkshopMessage(
            authorId = "gemini", text = "خطة", imagePath = "/data/plans/plan-1.png"
        )
        val decoded = WorkshopCodec.decode(WorkshopCodec.encode(listOf(message)))
        assertEquals("/data/plans/plan-1.png", decoded.single().imagePath)
        // Legacy JSON without imagePath still decodes.
        val legacy = """[{"id":"1","authorId":"user","text":"مرحبا","round":0,"createdAt":5}]"""
        assertEquals(null, WorkshopCodec.decode(legacy).single().imagePath)
    }
}
