package com.matheus.app

import com.matheus.app.ai.AiChatMessage
import com.matheus.app.ai.AiHttpResponse
import com.matheus.app.ai.AiHttpTransport
import com.matheus.app.ai.AiModelResolver
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ApiKeySource
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.ProviderConfig
import com.matheus.app.ai.ProviderErrorKind
import com.matheus.app.ai.ProviderReadinessLogic
import com.matheus.app.ai.ProviderReadinessState
import com.matheus.app.ai.ProviderTestRecord
import com.matheus.app.ai.apiKeyFingerprint
import com.matheus.app.ai.arabicProviderError
import com.matheus.app.ai.classifyProviderError
import com.matheus.app.ai.fallbackModels
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * إصلاح مزودي Groq وSambaNova وOpenRouter وNVIDIA NIM:
 * نماذج حية رسمياً، بدائل عند 404، تصنيف أخطاء، اختبار فعلي، وحالة جاهزية.
 */
class ProviderFixTest {

    private val four = listOf(AiProvider.GROQ, AiProvider.SAMBANOVA, AiProvider.OPENROUTER, AiProvider.NVIDIA_NIM)
    private val okBody = """{"choices":[{"message":{"content":"تم"},"finish_reason":"stop"}]}"""

    // ---------- بناء الطلبات: URL / headers / body ----------
    @Test fun fourProvidersBuildOfficialChatRequests() {
        val expectedUrls = mapOf(
            AiProvider.GROQ to "https://api.groq.com/openai/v1/chat/completions",
            AiProvider.SAMBANOVA to "https://api.sambanova.ai/v1/chat/completions",
            AiProvider.OPENROUTER to "https://openrouter.ai/api/v1/chat/completions",
            AiProvider.NVIDIA_NIM to "https://integrate.api.nvidia.com/v1/chat/completions"
        )
        four.forEach { provider ->
            val (url, body) = AiProviderClient.buildRequest(
                provider, provider.defaultModel, "key-123456", "نظام",
                listOf(AiChatMessage("user", "سلام"))
            )
            assertEquals(expectedUrls[provider], url)
            val json = JSONObject(body)
            assertEquals(provider.defaultModel, json.getString("model"))
            assertEquals("system", json.getJSONArray("messages").getJSONObject(0).getString("role"))
            assertEquals("سلام", json.getJSONArray("messages").getJSONObject(1).getString("content"))
            val headers = AiProviderClient.authHeaders(provider, "key-123456")
            assertEquals("Bearer key-123456", headers["Authorization"])
        }
        // ترويسات الإسناد المستحبة رسمياً عند OpenRouter فقط.
        val openRouter = AiProviderClient.authHeaders(AiProvider.OPENROUTER, "k")
        assertTrue(openRouter["HTTP-Referer"]!!.startsWith("https://"))
        assertEquals("Matheus Matheux", openRouter["X-OpenRouter-Title"])
        assertNull(AiProviderClient.authHeaders(AiProvider.GROQ, "k")["HTTP-Referer"])
    }

    @Test fun defaultsAndFallbacksAreLiveOfficialModels() {
        // Groq أوقف llama-3.3-70b-versatile وllama-3.1-8b-instant في 2026-08-16.
        assertEquals("openai/gpt-oss-120b", AiProvider.GROQ.defaultModel)
        assertEquals(
            listOf("openai/gpt-oss-120b", "openai/gpt-oss-20b", "qwen/qwen3.8-27b"),
            AiProvider.GROQ.fallbackModels
        )
        // SambaCloud أوقف Meta-Llama-3.3-70B-Instruct في 2026-11-17.
        assertEquals("gpt-oss-120b", AiProvider.SAMBANOVA.defaultModel)
        assertFalse(AiProvider.SAMBANOVA.fallbackModels.contains("Meta-Llama-3.3-70B-Instruct"))
        assertTrue(AiProvider.SAMBANOVA.fallbackModels.contains("MiniMax-M3.1-Flash"))
        assertEquals("openai/gpt-4o-mini", AiProvider.OPENROUTER.defaultModel)
        assertEquals("meta/llama-3.3-70b-instruct", AiProvider.NVIDIA_NIM.defaultModel)
        four.forEach { provider ->
            assertTrue(provider.fallbackModels.size >= 2)
            assertEquals(provider.defaultModel, provider.fallbackModels.first())
            assertEquals(provider.fallbackModels.distinct(), provider.fallbackModels)
        }
    }

    // ---------- ترحيل المحفوظ القديم ----------
    @Test fun savedDeprecatedModelsMigrateToDefaultWithNotice() {
        assertEquals("openai/gpt-oss-120b", AiModelResolver.resolve(AiProvider.GROQ, "llama-3.3-70b-versatile"))
        assertEquals("openai/gpt-oss-120b", AiModelResolver.resolve(AiProvider.GROQ, "llama-3.1-8b-instant"))
        assertEquals("gpt-oss-120b", AiModelResolver.resolve(AiProvider.SAMBANOVA, "Meta-Llama-3.3-70B-Instruct"))
        assertNotNull(AiModelResolver.migrationNotice(AiProvider.GROQ, "llama-3.3-70b-versatile"))
        assertTrue(AiModelResolver.migrationNotice(AiProvider.GROQ, "llama-3.3-70b-versatile")!!.contains("openai/gpt-oss-120b"))
        assertNull(AiModelResolver.migrationNotice(AiProvider.GROQ, "openai/gpt-oss-120b"))
        // نموذج مخصص غير معروف لا يُمسّ، لكنه أول محاولة ثم البدائل.
        assertEquals("my-model", AiModelResolver.resolve(AiProvider.GROQ, "my-model"))
        assertEquals(
            listOf("my-model", "openai/gpt-oss-120b", "openai/gpt-oss-20b", "qwen/qwen3.8-27b"),
            AiModelResolver.attemptOrder(AiProvider.GROQ, "my-model")
        )
    }

    // ---------- البدائل عند 404 فعلياً ----------
    @Test fun completeTriesNextFallbackOn404() {
        val seenModels = mutableListOf<String>()
        val transport = AiHttpTransport { _, _, _, body ->
            val model = JSONObject(body!!).getString("model")
            seenModels += model
            if (model == "dead-model") AiHttpResponse(404, """{"error":{"message":"model not found"}}""")
            else AiHttpResponse(200, okBody)
        }
        val client = AiProviderClient(ApiKeySource { _, _ -> "key-123456" }, transport)
        var used: String? = null
        val reply = client.complete(ProviderConfig(AiProvider.GROQ, "dead-model"), "s", "u") { used = it }
        assertEquals("تم", reply.getOrThrow())
        assertEquals(listOf("dead-model", "openai/gpt-oss-120b"), seenModels)
        assertEquals("openai/gpt-oss-120b", used)
    }

    @Test fun completeTriesFallbackOn410DeprecatedAndStopsOn401And429() {
        // SambaNova يرد 410 model_deprecated على المُوقف.
        val seen = mutableListOf<String>()
        val deprecated = AiHttpTransport { _, _, _, body ->
            val model = JSONObject(body!!).getString("model"); seen += model
            if (model == "old") AiHttpResponse(410, """{"error":"model_deprecated"}""")
            else AiHttpResponse(200, okBody)
        }
        val client = AiProviderClient(ApiKeySource { _, _ -> "k12345678" }, deprecated)
        assertEquals("تم", client.complete(ProviderConfig(AiProvider.SAMBANOVA, "old"), "s", "u").getOrThrow())
        assertEquals(listOf("old", "gpt-oss-120b"), seen)

        listOf(401 to "مفتاح", 429 to "حد طلبات").forEach { (code, word) ->
            var calls = 0
            val failing = AiHttpTransport { _, _, _, _ -> calls++; AiHttpResponse(code, "{}") }
            val result = AiProviderClient(ApiKeySource { _, _ -> "k12345678" }, failing)
                .complete(ProviderConfig(AiProvider.GROQ, "openai/gpt-oss-120b"), "s", "u")
            assertTrue(result.isFailure)
            assertEquals("لا بدائل عند $code", if (code == 429) 2 else 1, calls) // 429: one bounded transient retry
            assertTrue(result.exceptionOrNull()!!.message!!.contains(word))
        }
    }

    @Test fun completeNetworkFailureIsArabicNetworkError() {
        val transport = AiHttpTransport { _, _, _, _ -> throw IOException("Unable to resolve host") }
        val result = AiProviderClient(ApiKeySource { _, _ -> "k12345678" }, transport)
            .complete(ProviderConfig(AiProvider.NVIDIA_NIM, AiProvider.NVIDIA_NIM.defaultModel), "s", "u")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("الشبكة"))
    }

    // ---------- تصنيف الأخطاء ----------
    @Test fun errorClassificationDistinguishesKinds() {
        assertEquals(ProviderErrorKind.INVALID_KEY, classifyProviderError(401))
        assertEquals(ProviderErrorKind.INVALID_KEY, classifyProviderError(403, "invalid api key"))
        assertEquals(ProviderErrorKind.MODEL_NOT_FOUND, classifyProviderError(403, "model openai/gpt-oss-120b is blocked at the organization level"))
        assertEquals(ProviderErrorKind.MODEL_NOT_FOUND, classifyProviderError(404))
        assertEquals(ProviderErrorKind.MODEL_NOT_FOUND, classifyProviderError(410, "model_deprecated"))
        assertEquals(ProviderErrorKind.MODEL_NOT_FOUND, classifyProviderError(503, "model currently not available"))
        assertEquals(ProviderErrorKind.MODEL_NOT_FOUND, classifyProviderError(400, "unknown model"))
        assertEquals(ProviderErrorKind.RATE_LIMITED, classifyProviderError(429))
        assertEquals(ProviderErrorKind.INSUFFICIENT_CREDIT, classifyProviderError(402))
        assertEquals(ProviderErrorKind.BAD_REQUEST, classifyProviderError(400, "messages required"))
        assertEquals(ProviderErrorKind.SERVER, classifyProviderError(500))
        assertTrue(arabicProviderError(AiProvider.GROQ, 401).contains("المفتاح خاطئ"))
        assertTrue(arabicProviderError(AiProvider.GROQ, 404, model = "x").contains("غير موجود"))
        assertTrue(arabicProviderError(AiProvider.GROQ, 429).contains("حد طلبات"))
        assertTrue(arabicProviderError(AiProvider.GROQ, 503).contains("غير متاح مؤقتاً"))
    }

    // ---------- اختبار اتصال حقيقي ----------
    @Test fun testPerformsRealCompletionNotModelsListing() {
        four.forEach { provider ->
            var seenMethod = ""; var seenUrl = ""; var seenBody = ""
            val transport = AiHttpTransport { method, url, _, body ->
                seenMethod = method; seenUrl = url; seenBody = body.orEmpty()
                AiHttpResponse(200, okBody)
            }
            val result = AiProviderClient(ApiKeySource { _, _ -> "key-123456" }, transport)
                .test(ProviderConfig(provider, provider.defaultModel))
            assertTrue(provider.name, result.ok)
            assertEquals("POST", seenMethod)
            assertTrue(seenUrl.endsWith("/chat/completions"))
            assertEquals(provider.defaultModel, result.modelUsed)
            assertEquals(AiProviderClient.TEST_MAX_TOKENS, JSONObject(seenBody).getInt("max_tokens"))
            assertTrue(result.message.contains("ناجح فعلياً"))
        }
    }

    @Test fun testDistinguishesWrongKeyMissingModelAndRateLimit() {
        fun clientReturning(code: Int, body: String = "{}") = AiProviderClient(
            ApiKeySource { _, _ -> "key-123456" },
            AiHttpTransport { _, _, _, _ -> AiHttpResponse(code, body) }
        )
        val config = ProviderConfig(AiProvider.OPENROUTER, "openai/gpt-4o-mini")
        val wrongKey = clientReturning(401).test(config)
        assertFalse(wrongKey.ok); assertEquals(ProviderErrorKind.INVALID_KEY, wrongKey.errorKind)
        val limited = clientReturning(429).test(config)
        assertFalse(limited.ok); assertEquals(ProviderErrorKind.RATE_LIMITED, limited.errorKind)
        // كل البدائل 404: فشل نموذج غير موجود مع ذكر ما جُرّب.
        val missing = clientReturning(404, """{"error":{"message":"model not found"}}""").test(config)
        assertFalse(missing.ok); assertEquals(ProviderErrorKind.MODEL_NOT_FOUND, missing.errorKind)
        assertTrue(missing.message.contains("openrouter/auto"))
    }

    @Test fun testFallsBackAndReportsWorkingModel() {
        val transport = AiHttpTransport { _, _, _, body ->
            val model = JSONObject(body!!).getString("model")
            if (model == "dead-model") AiHttpResponse(404, "{}") else AiHttpResponse(200, okBody)
        }
        val result = AiProviderClient(ApiKeySource { _, _ -> "key-123456" }, transport)
            .test(ProviderConfig(AiProvider.GROQ, "dead-model"))
        assertTrue(result.ok)
        assertEquals("openai/gpt-oss-120b", result.modelUsed)
        assertTrue(result.message.contains("dead-model"))
        assertTrue(result.message.contains("سيُحفظ مكانه"))
    }

    // ---------- حالة الجاهزية ----------
    @Test fun readinessRequiresSuccessfulTestForSameKeyAndModel() {
        val provider = AiProvider.GROQ
        val fingerprint = apiKeyFingerprint("key-123456")
        fun evaluate(state: ApiKeyVault.KeyState, fp: String?, record: ProviderTestRecord?, model: String = "openai/gpt-oss-120b") =
            ProviderReadinessLogic.evaluate(provider, model, "default", state, fp, record)
        val success = ProviderTestRecord(true, "openai/gpt-oss-120b", "openai/gpt-oss-120b", fingerprint!!, 1_700_000_000_000, "ok")

        assertEquals(ProviderReadinessState.NO_KEY, evaluate(ApiKeyVault.KeyState.MISSING, null, success).state)
        assertEquals(ProviderReadinessState.KEY_UNREADABLE, evaluate(ApiKeyVault.KeyState.UNREADABLE, null, success).state)
        // مفتاح محفوظ بلا اختبار: ليس جاهزاً.
        val untested = evaluate(ApiKeyVault.KeyState.SAVED, fingerprint, null)
        assertEquals(ProviderReadinessState.SAVED_UNTESTED, untested.state)
        assertFalse(untested.isReady)
        assertTrue(untested.arabicLabel().contains("مفتاح محفوظ لم يُختبر"))
        // نجاح لنفس المفتاح والنموذج: جاهز مع وقت ونموذج.
        val ready = evaluate(ApiKeyVault.KeyState.SAVED, fingerprint, success)
        assertEquals(ProviderReadinessState.READY, ready.state)
        assertTrue(ready.isReady)
        assertTrue(ready.arabicLabel().contains("جاهز"))
        assertTrue(ready.arabicLabel().contains("openai/gpt-oss-120b"))
        // تغيير المفتاح أو النموذج يعيد «لم يُختبر».
        assertEquals(
            ProviderReadinessState.SAVED_UNTESTED,
            evaluate(ApiKeyVault.KeyState.SAVED, apiKeyFingerprint("other-key-99"), success).state
        )
        assertEquals(
            ProviderReadinessState.SAVED_UNTESTED,
            evaluate(ApiKeyVault.KeyState.SAVED, fingerprint, success, model = "openai/gpt-oss-20b").state
        )
        // فشل محفوظ يظهر فشلاً لا جاهزية.
        val failed = success.copy(ok = false, modelUsed = null, message = "مفتاح مرفوض", errorKind = ProviderErrorKind.INVALID_KEY)
        val failedState = evaluate(ApiKeyVault.KeyState.SAVED, fingerprint, failed)
        assertEquals(ProviderReadinessState.TEST_FAILED, failedState.state)
        assertFalse(failedState.isReady)
        // نجاح ببديل يغطي حفظ البديل مكان المطلوب.
        val viaFallback = success.copy(requestedModel = "dead-model")
        assertEquals(ProviderReadinessState.READY, evaluate(ApiKeyVault.KeyState.SAVED, fingerprint, viaFallback).state)
    }
}
