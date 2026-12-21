package com.matheus.app

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.workshop.AgentAvailability
import com.matheus.app.ai.workshop.AgentGender
import com.matheus.app.ai.workshop.DirectiveParser
import com.matheus.app.ai.workshop.SmartKeyIntake
import com.matheus.app.ai.workshop.WorkshopAgents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Batch12Test {

    @Test fun fiveGirlsSixBoysLeaderStays() {
        assertEquals(11, WorkshopAgents.all.size)
        assertEquals(5, WorkshopAgents.all.count { it.gender == AgentGender.FEMALE })
        assertEquals(6, WorkshopAgents.all.count { it.gender == AgentGender.MALE })
        assertEquals("Matheux", WorkshopAgents.all.first { it.isLeader }.displayName)
        // Old names remain aliases so tags/memory never break.
        assertEquals("Seraphina", WorkshopAgents.byHandle("ethan")?.displayName)
        assertEquals("Aurelia", WorkshopAgents.byHandle("dylan")?.displayName)
        assertEquals("Celestine", WorkshopAgents.byHandle("lucas")?.displayName)
        // Ids/handles preserved.
        assertEquals("openai", WorkshopAgents.byHandle("ethan")?.id)
        assertEquals("xai", WorkshopAgents.byHandle("dylan")?.id)
        assertEquals("sambanova", WorkshopAgents.byHandle("lucas")?.id)
    }

    @Test fun smartKeyDetectsProviderByFormat() {
        assertEquals(AiProvider.GEMINI,
            SmartKeyIntake.detect("AIzaSyExampleKey123456").first().provider)
        assertEquals(AiProvider.ANTHROPIC,
            SmartKeyIntake.detect("sk-ant-api03-example123").first().provider)
        assertEquals(AiProvider.OPENROUTER,
            SmartKeyIntake.detect("sk-or-v1-example12345").first().provider)
        assertEquals(AiProvider.GROQ,
            SmartKeyIntake.detect("gsk_example123456789").first().provider)
        assertEquals(AiProvider.XAI,
            SmartKeyIntake.detect("xai-example123456789").first().provider)
        assertEquals(AiProvider.NVIDIA_NIM,
            SmartKeyIntake.detect("nvapi-example1234567").first().provider)
        assertEquals(AiProvider.OPENAI,
            SmartKeyIntake.detect("sk-proj-example123456").first().provider)
        assertTrue(SmartKeyIntake.detect("short").isEmpty())
    }

    @Test fun sharedKeyMakesAgentReadyHonestly() {
        val agent = WorkshopAgents.all.first { it.id == "anthropic" }
        val shared = AgentAvailability(
            agent, ApiKeyVault.KeyState.MISSING, "model",
            sharedProviderTitle = "Groq"
        )
        assertTrue(shared.ready)
        assertFalse(shared.ownKey)
        assertTrue(shared.statusAr.contains("مشترك"))
        val alone = AgentAvailability(
            agent, ApiKeyVault.KeyState.MISSING, "model"
        )
        assertFalse(alone.ready)
    }

    @Test fun leaderDirectivesParse() {
        val reply = "سأكتمه مؤقتاً.\n```workshop\n" +
            "{\"mute\":\"@claude\",\"muteMinutes\":5,\"muteReason\":\"تكرار\"}\n```"
        val directives = DirectiveParser.parse(reply, "gemini", emptySet())
        assertEquals("claude", directives.muteHandle)
        assertEquals(5, directives.muteMinutes)
        assertEquals("تكرار", directives.muteReason)
        val priv = DirectiveParser.parse(
            "خاص.\n```workshop\n{\"privateWith\":\"aram\",\"privateReason\":\"فكرة\"}\n```",
            "groq", emptySet()
        )
        assertEquals("aram", priv.privateChatWith)
    }

    @Test fun activationWizardHasNoNestedVerticalScroll() {
        // Regression for the «تفعيل الوكلاء» crash: the wizard is an
        // item inside the providers LazyColumn, so it must not measure
        // a vertically scrolling fillMaxSize column (infinite height).
        val candidates = listOf(
            File("src/main/java/com/matheus/app/ai/activation/ActivationWizard.kt"),
            File("app/src/main/java/com/matheus/app/ai/activation/ActivationWizard.kt")
        )
        val file = candidates.firstOrNull { it.exists() } ?: return
        val source = file.readText()
        // Only the bounded-height steps column may scroll; the wizard
        // root must never be a fillMaxSize vertical scroll again.
        assertEquals(1, source.split("verticalScroll(rememberScrollState())").size - 1)
        assertTrue(source.contains("heightIn(max = 170.dp)"))
    }
}
