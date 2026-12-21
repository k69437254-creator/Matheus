package com.matheus.app

import com.matheus.app.ai.AiModelResolver
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.workshop.WorkshopAgentRunner
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopEngine
import com.matheus.app.ai.workshop.WorkshopLimits
import com.matheus.app.ai.workshop.WorkshopMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InterjectionGuardModelTest {

    @Test fun aramCanTalkWhileAgentsWriteAndTaggedAgentAnswersNext() {
        val claude = WorkshopAgents.byHandle("claude")!!
        val groq = WorkshopAgents.byHandle("groq")!!
        val router = WorkshopAgents.byHandle("router")!!
        val calls = mutableListOf<Pair<String, String>>()
        var interjected = false
        val engine = WorkshopEngine(
            runner = WorkshopAgentRunner { agent, _, prompt ->
                calls += agent.id to prompt
                if (prompt.contains("أنت المنسّق")) {
                    Result.success("المتفق عليه: نكمل. الخطوة التالية: التنفيذ.")
                } else {
                    Result.success(
                        "مساهمة جديدة من ${agent.arabicName} برقم ${calls.size} " +
                            "حول زاوية مختلفة تماماً ${agent.id}${calls.size}\n" +
                            "```workshop\n{\"done\":true}\n```"
                    )
                }
            },
            limits = WorkshopLimits(maxRounds = 6),
            interjections = {
                // Aram sends this while the first agent is writing.
                if (!interjected && calls.isNotEmpty()) {
                    interjected = true
                    listOf(
                        WorkshopMessage(
                            authorId = "user",
                            text = "لقد سألت جوليان وليس أنت @router"
                        )
                    )
                } else emptyList()
            }
        )
        val result = engine.discuss(
            "تناقشوا حول خطة الفحص",
            listOf(claude, groq, router)
        )
        // His message is in the conversation, not lost.
        assertTrue(result.messages.any {
            it.isUser && it.text.contains("لقد سألت جوليان")
        })
        // Julian (router) was pulled to answer next after the interjection:
        // the call right after the first one is his, and his prompt
        // contains Aram's correction.
        assertEquals(claude.id, calls[0].first)
        assertEquals(router.id, calls[1].first)
        assertTrue(calls[1].second.contains("لقد سألت جوليان"))
        // Work was not cancelled by the interjection.
        assertFalse(result.stoppedReason.contains("أوقفه"))
    }

    @Test fun guardModelNeverUsedAsChatModel() {
        val guard = "meta-llama/llama-prompt-guard-2-22m"
        assertTrue(AiModelResolver.isNonChatModel(guard))
        assertEquals(
            AiProvider.GROQ.defaultModel,
            AiModelResolver.resolve(AiProvider.GROQ, guard)
        )
        assertTrue(
            AiModelResolver.migrationNotice(AiProvider.GROQ, guard)!!
                .contains("تصنيف")
        )
        assertFalse(AiModelResolver.isNonChatModel("openai/gpt-oss-120b"))
    }

    @Test fun maxTokensClampedToModelCeiling() {
        assertEquals(
            512,
            AiModelResolver.clampMaxTokens(
                AiProvider.GROQ, "meta-llama/llama-prompt-guard-2-22m", 8192
            )
        )
        assertEquals(
            8192,
            AiModelResolver.clampMaxTokens(
                AiProvider.GROQ, "openai/gpt-oss-120b", 8192
            )
        )
        // Provider 400 stating the limit is parsed for one safe retry.
        assertEquals(
            512,
            AiModelResolver.tokenLimitFromError(
                """{"error":{"message":"max_tokens must be <= 512 for this model"}}"""
            )
        )
        assertEquals(
            null,
            AiModelResolver.tokenLimitFromError("invalid api key")
        )
    }
}
