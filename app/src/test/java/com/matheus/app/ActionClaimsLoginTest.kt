package com.matheus.app

import com.matheus.app.ai.workshop.ActionClaimGuard
import com.matheus.app.ai.workshop.LoginRequestDetector
import com.matheus.app.ai.workshop.WorkshopAgentRunner
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopEngine
import com.matheus.app.ai.workshop.WorkshopLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionClaimsLoginTest {

    @Test fun talkOnlyClaimIsDetectedAndRewrittenAsProposal() {
        val claim = "سأقوم بفتح متصفح الورشة والانتقال إلى صفحة غيتهوب الآن"
        assertTrue(ActionClaimGuard.isUnbackedClaim(claim))
        val proposal = ActionClaimGuard.asProposal(claim)
        assertTrue(proposal.contains("لم تُنفَّذ بعد"))
        assertFalse(proposal.contains("الآن"))
        // A plan/question is fine; evidence-backed report is fine.
        assertFalse(
            ActionClaimGuard.isUnbackedClaim(
                "أقترح أن نفتح غيتهوب بعد تسجيل آرام دخوله، ما رأيكم؟"
            )
        )
        assertFalse(
            ActionClaimGuard.isUnbackedClaim(
                "فتحت الصفحة، الدليل: https://github.com حالة 200"
            )
        )
    }

    @Test fun engineNeverPostsUnbackedClaimAsAction() {
        val claude = WorkshopAgents.byHandle("claude")!!
        val groq = WorkshopAgents.byHandle("groq")!!
        var calls = 0
        val engine = WorkshopEngine(
            runner = WorkshopAgentRunner { agent, _, prompt ->
                calls++
                if (prompt.contains("أنت المنسّق")) {
                    Result.success("المتفق عليه: تسجيل آرام أولاً. الخطوة التالية: البطاقة.")
                } else {
                    // Always claims, never executes.
                    Result.success(
                        "سأفتح متصفح الورشة وأنشئ الحساب الآن يا ${agent.arabicName} " +
                            "محاولة $calls\n```workshop\n{\"done\":true}\n```"
                    )
                }
            },
            limits = WorkshopLimits(maxRounds = 4)
        )
        val result = engine.discuss("تناقشوا حول إنشاء حساب", listOf(claude, groq))
        val agentTexts = result.messages
            .filter { it.authorId != "user" && it.authorId != "system" }
            .map { it.text }
        assertTrue(agentTexts.isNotEmpty())
        assertTrue(agentTexts.all { !ActionClaimGuard.isUnbackedClaim(it) })
        assertTrue(agentTexts.any { it.contains("لم تُنفَّذ بعد") })
    }

    @Test fun loginCardDetectionAndResume() {
        val request = LoginRequestDetector.detect(
            "أنشئ لي حساباً في غيتهوب وارفع المشروع"
        )
        assertNotNull(request)
        assertEquals("GitHub", request!!.site.nameEn)
        assertEquals("https://github.com/login", request.site.loginUrl)
        val resume = LoginRequestDetector.resumeMessage(request)
        assertTrue(resume.contains("سجّلت دخولي"))
        assertTrue(resume.contains("استأنفوا"))
        // Resume message itself must not retrigger a card.
        assertNull(LoginRequestDetector.detect(resume))
        // Plain discussion about a site is not a login request.
        assertNull(LoginRequestDetector.detect("ما رأيك في غيتهوب؟"))
        // Any site by URL works too.
        val byUrl = LoginRequestDetector.detect(
            "سجل دخولي في https://example.com وأنشئ مشروعاً"
        )
        assertNotNull(byUrl)
        assertEquals("example.com", byUrl!!.site.nameEn)
    }
}
