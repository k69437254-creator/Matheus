package com.matheus.app

import com.matheus.app.ai.workshop.MessageQuality
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopEngine
import com.matheus.app.ai.workshop.WorkshopLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageQualityTest {

    @Test fun verbatimAndParaphraseDuplicatesAreCaught() {
        val original = "أقترح فحص توقيع APK قبل أي حقن لأن التوقيع يكشف التعديل فوراً"
        assertTrue(MessageQuality.isDuplicate(original, listOf(original)))
        assertTrue(
            MessageQuality.isDuplicate(
                "أقترح فحص توقيع APK قبل الحقن لأن التوقيع يكشف أي تعديل فوراً",
                listOf(original)
            )
        )
        assertFalse(
            MessageQuality.isDuplicate(
                "بديل مختلف: راقب حركة الشبكة أولاً لاكتشاف نقاط النهاية المخفية",
                listOf(original)
            )
        )
        assertFalse(MessageQuality.isDuplicate("تمام", listOf("تمام")))
    }

    @Test fun repeatedGreetingsAreStrippedButContentKept() {
        val cleaned = MessageQuality.stripRepeatedGreeting(
            "مرحباً بالجميع! يسعدني الانضمام إليكم اليوم. النقطة الأساسية: افحص التوقيع أولاً."
        )
        assertTrue(cleaned.startsWith("النقطة الأساسية"))
        assertEquals("مرحباً", MessageQuality.stripRepeatedGreeting("مرحباً"))
    }

    @Test fun lengthCapCutsAtSentenceBoundary() {
        val long = ("جملة واضحة ومباشرة عن الفحص. ").repeat(200)
        val capped = MessageQuality.capLength(long, discussion = true, hardLimit = 6_000)
        assertTrue(capped.length <= 2_400)
        assertTrue(capped.endsWith("."))
        assertEquals("قصير", MessageQuality.capLength("قصير", true, 6_000))
    }

    @Test fun duplicateAgentMessageIsRegeneratedNotPostedTwice() {
        val claude = WorkshopAgents.byHandle("claude")!!
        val groq = WorkshopAgents.byHandle("groq")!!
        var groqCalls = 0
        val engine = WorkshopEngine(
            runner = { agent, _, _ ->
                when (agent.id) {
                    claude.id -> Result.success(
                        "أقترح فحص توقيع APK قبل أي حقن لأن التوقيع يكشف التعديل فوراً"
                    )
                    else -> {
                        groqCalls++
                        if (groqCalls == 1) Result.success(
                            "مرحباً! أقترح فحص توقيع APK قبل الحقن لأن التوقيع يكشف أي تعديل فوراً"
                        ) else Result.success(
                            "أعترض جزئياً: ابدأ بمراقبة الشبكة، فهي تكشف نقاط النهاية قبل لمس التوقيع"
                        )
                    }
                }
            },
            limits = WorkshopLimits(maxRounds = 1)
        )
        val result = engine.discuss(
            "تناقشوا حول فحص التطبيق", listOf(claude, groq)
        )
        val groqMessages = result.messages.filter { it.authorId == groq.id }
        assertEquals(1, groqMessages.size)
        assertTrue(groqMessages.single().text.contains("أعترض"))
        assertFalse(groqMessages.single().text.contains("مرحباً"))
    }

    @Test fun promptRulesDemandDirectnessAndObjection() {
        val rules = MessageQuality.promptRules()
        assertTrue(rules.contains("لا ترحيب"))
        assertTrue(rules.contains("اعترض"))
        assertTrue(rules.contains("أكملوا دوره"))
    }
}
