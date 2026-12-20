package com.matheus.app

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.activation.FreeKeyCatalog
import com.matheus.app.ai.activation.FreeOfferKind
import com.matheus.app.ai.workshop.AgentAvailability
import com.matheus.app.ai.workshop.WorkshopAgents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * كتالوج تفعيل الوكلاء المعطّلين: مدخل رسمي لكل مزود من الـ11، صدق بشأن
 * من لا مجاني مضمون له، منطق المعطّلين، وترتيب الاقتراح (المجاني أولاً).
 */
class FreeKeyCatalogTest {

    private fun availability(keyStates: Map<String, ApiKeyVault.KeyState>): List<AgentAvailability> =
        WorkshopAgents.all.map { agent ->
            AgentAvailability(
                agent,
                keyStates[agent.id] ?: ApiKeyVault.KeyState.MISSING,
                agent.provider.defaultModel
            )
        }

    @Test
    fun `every provider has an entry with official https links`() {
        assertEquals(11, AiProvider.values().size)
        assertEquals(AiProvider.values().size, FreeKeyCatalog.entries.size)
        for (provider in AiProvider.values()) {
            val offer = FreeKeyCatalog.forProvider(provider)
            assertEquals(provider, offer.provider)
            for (url in listOf(offer.apiKeysUrl, offer.signInUrl, offer.officialSourceUrl)) {
                assertTrue("$provider url must be https: $url", url.startsWith("https://"))
                assertFalse("$provider url must not be blank", url.isBlank())
            }
            assertTrue("$provider needs an Arabic offer description", offer.freeOfferAr.isNotBlank())
            assertTrue("$provider needs Arabic limits", offer.limitsAr.isNotBlank())
            assertTrue("$provider needs numbered steps", offer.stepsAr.size >= 3)
            assertTrue(
                "$provider steps must end at pasting the key himself",
                offer.stepsAr.any { "الصق" in it || "الصقه" in it }
            )
            assertTrue("$provider needs an official source label", offer.officialSourceLabelAr.isNotBlank())
        }
        // روابط صفحات المفاتيح الرسمية المعروفة حرفياً.
        assertEquals("https://aistudio.google.com/apikey", FreeKeyCatalog.forProvider(AiProvider.GEMINI).apiKeysUrl)
        assertEquals("https://console.groq.com/keys", FreeKeyCatalog.forProvider(AiProvider.GROQ).apiKeysUrl)
        assertEquals("https://platform.openai.com/api-keys", FreeKeyCatalog.forProvider(AiProvider.OPENAI).apiKeysUrl)
        assertEquals("https://console.anthropic.com/settings/keys", FreeKeyCatalog.forProvider(AiProvider.ANTHROPIC).apiKeysUrl)
        assertEquals("https://platform.deepseek.com/api_keys", FreeKeyCatalog.forProvider(AiProvider.DEEPSEEK).apiKeysUrl)
        assertEquals("https://console.x.ai", FreeKeyCatalog.forProvider(AiProvider.XAI).apiKeysUrl)
        assertEquals("https://console.mistral.ai/api-keys", FreeKeyCatalog.forProvider(AiProvider.MISTRAL).apiKeysUrl)
        assertEquals("https://api.together.ai/settings/api-keys", FreeKeyCatalog.forProvider(AiProvider.TOGETHER).apiKeysUrl)
        assertEquals("https://build.nvidia.com", FreeKeyCatalog.forProvider(AiProvider.NVIDIA_NIM).apiKeysUrl)
        assertEquals("https://openrouter.ai/keys", FreeKeyCatalog.forProvider(AiProvider.OPENROUTER).apiKeysUrl)
        assertEquals("https://cloud.sambanova.ai/apis", FreeKeyCatalog.forProvider(AiProvider.SAMBANOVA).apiKeysUrl)
    }

    @Test
    fun `providers without guaranteed free tier say so explicitly`() {
        val paid = listOf(
            AiProvider.OPENAI, AiProvider.ANTHROPIC, AiProvider.DEEPSEEK,
            AiProvider.XAI, AiProvider.TOGETHER
        )
        for (provider in paid) {
            val offer = FreeKeyCatalog.forProvider(provider)
            assertEquals("$provider must not be sold as free", FreeOfferKind.NO_GUARANTEED_FREE, offer.kind)
            assertFalse(offer.hasGuaranteedFree)
            assertTrue(
                "$provider must state no guaranteed free offer in Arabic",
                "لا يوجد عرض مجاني مضمون" in offer.freeOfferAr
            )
        }
        // والمجاني الحقيقي مصنّف كذلك، وOpenRouter نماذج مجانية محددة لا طبقة كاملة.
        for (provider in listOf(
            AiProvider.GEMINI, AiProvider.GROQ, AiProvider.MISTRAL,
            AiProvider.NVIDIA_NIM, AiProvider.SAMBANOVA
        )) {
            assertEquals(provider.name, FreeOfferKind.FREE_TIER, FreeKeyCatalog.forProvider(provider).kind)
        }
        val openRouter = FreeKeyCatalog.forProvider(AiProvider.OPENROUTER)
        assertEquals(FreeOfferKind.FREE_MODELS, openRouter.kind)
        assertTrue("must warn default model is paid", "مدفوع" in openRouter.limitsAr)
        assertTrue("must mention :free models", ":free" in openRouter.freeOfferAr)
    }

    @Test
    fun `disabledAgents returns only agents without a usable saved key`() {
        val all = availability(
            mapOf(
                "gemini" to ApiKeyVault.KeyState.SAVED,
                "groq" to ApiKeyVault.KeyState.SAVED,
                "openai" to ApiKeyVault.KeyState.UNREADABLE
            )
        )
        val disabled = FreeKeyCatalog.disabledAgents(all)
        assertEquals(9, disabled.size)
        assertTrue(disabled.none { it.agent.id == "gemini" || it.agent.id == "groq" })
        assertTrue("unreadable key still needs activation", disabled.any { it.agent.id == "openai" })

        val noneDisabled = availability(
            WorkshopAgents.all.associate { it.id to ApiKeyVault.KeyState.SAVED }
        )
        assertTrue(FreeKeyCatalog.disabledAgents(noneDisabled).isEmpty())
        assertEquals(11, FreeKeyCatalog.disabledAgents(availability(emptyMap())).size)
    }

    @Test
    fun `suggestionFor maps each agent to its provider offer`() {
        for (agent in WorkshopAgents.all) {
            val offer = FreeKeyCatalog.suggestionFor(agent)
            assertEquals(agent.provider, offer.provider)
        }
        val ethan = WorkshopAgents.byId("openai")!!
        assertEquals("Seraphina", ethan.displayName)
        assertEquals(FreeOfferKind.NO_GUARANTEED_FREE, FreeKeyCatalog.suggestionFor(ethan).kind)
        val matheux = WorkshopAgents.byId("gemini")!!
        assertEquals("Matheux", matheux.displayName)
        assertEquals(FreeOfferKind.FREE_TIER, FreeKeyCatalog.suggestionFor(matheux).kind)
    }

    @Test
    fun `ranked suggestions put real free first and paid last`() {
        val ranked = FreeKeyCatalog.rankedDisabledAgents(availability(emptyMap()))
        assertEquals(11, ranked.size)
        val kinds = ranked.map { FreeKeyCatalog.suggestionFor(it).kind }
        // لا مدفوع قبل أي مجاني، ولا نماذج مجانية قبل طبقة مجانية.
        val firstPaid = kinds.indexOf(FreeOfferKind.NO_GUARANTEED_FREE)
        val lastFreeTier = kinds.lastIndexOf(FreeOfferKind.FREE_TIER)
        val freeModels = kinds.indexOf(FreeOfferKind.FREE_MODELS)
        assertTrue(lastFreeTier < freeModels)
        assertTrue(freeModels < firstPaid)
        assertEquals(
            listOf("gemini", "groq", "mistral", "nvidia", "sambanova"),
            ranked.take(5).map { it.agent.id }
        )
        assertEquals("openrouter", ranked[5].agent.id)
        assertEquals(
            setOf("openai", "anthropic", "deepseek", "xai", "together"),
            ranked.drop(6).map { it.agent.id }.toSet()
        )
        // ترتيب الكتالوج كله بنفس المنطق.
        val rankedEntries = FreeKeyCatalog.rankedEntries()
        assertEquals(11, rankedEntries.size)
        assertEquals(FreeOfferKind.FREE_TIER, rankedEntries.first().kind)
        assertEquals(FreeOfferKind.NO_GUARANTEED_FREE, rankedEntries.last().kind)
        // وكلاء لديهم مفاتيح لا يظهرون في الاقتراحات أصلاً.
        val partial = FreeKeyCatalog.rankedDisabledAgents(
            availability(mapOf("gemini" to ApiKeyVault.KeyState.SAVED))
        )
        assertEquals(10, partial.size)
        assertTrue(partial.none { it.agent.id == "gemini" })
        assertEquals("groq", partial.first().agent.id)
    }
}
