package com.matheus.app

import com.matheus.app.ai.AiChatMessage
import com.matheus.app.ai.AiHttpResponse
import com.matheus.app.ai.AiModelResolver
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ApiKeySource
import com.matheus.app.ai.ModelListSource
import com.matheus.app.ai.ProviderConfig
import com.matheus.app.ai.ProviderErrorKind
import com.matheus.app.ai.ProviderModelCatalog
import com.matheus.app.ai.arabicProviderError
import com.matheus.app.ai.classifyProviderError
import com.matheus.app.ai.fallbackModels
import com.matheus.app.ai.providerErrorDetail
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * كتالوج النماذج الحي لكل مزود + إصلاح xAI Grok 400:
 * بناء طلب xAI الصحيح، تحليل قوائم النماذج بكل الصيغ، والبحث/التصفية.
 */
class ProviderCatalogTest {

    private val okChat = """{"choices":[{"message":{"content":"تم"},"finish_reason":"stop"}]}"""

    // ---------- xAI: بناء الطلب ----------
    @Test fun xaiRequestUsesMaxCompletionTokensAndNoUnsupportedParams() {
        val (url, body) = AiProviderClient.buildRequest(
            AiProvider.XAI, AiProvider.XAI.defaultModel, "key-123456", "نظام",
            listOf(AiChatMessage("user", "سلام")), maxTokens = 256
        )
        assertEquals("https://api.x.ai/v1/chat/completions", url)
        val json = JSONObject(body)
        assertEquals("grok-4.3", json.getString("model"))
        // max_tokens مُهمَل عند xAI؛ البديل الرسمي max_completion_tokens.
        assertEquals(256, json.getInt("max_completion_tokens"))
        assertFalse(json.has("max_tokens"))
        // غير مدعومة على نماذج Grok الحالية/الاستدلالية وتردّ 400 إن أُرسلت.
        listOf("presence_penalty", "frequency_penalty", "stop", "logprobs", "reasoning_effort")
            .forEach { assertFalse("يجب ألا يُرسل $it إلى xAI", json.has(it)) }
        assertEquals("system", json.getJSONArray("messages").getJSONObject(0).getString("role"))
        assertEquals("Bearer key-123456", AiProviderClient.authHeaders(AiProvider.XAI, "key-123456")["Authorization"])
    }

    @Test fun otherOpenAiCompatibleProvidersKeepMaxTokens() {
        val (_, body) = AiProviderClient.buildRequest(
            AiProvider.GROQ, AiProvider.GROQ.defaultModel, "k", "نظام",
            listOf(AiChatMessage("user", "سلام"))
        )
        assertTrue(JSONObject(body).has("max_tokens"))
    }

    @Test fun retiredGrokNamesMigrateToCurrentDefault() {
        listOf("grok-4", "grok-3", "grok-3-mini", "grok-4-0709", "grok-4-fast-reasoning",
            "grok-4-1-fast-non-reasoning", "grok-code-fast-1")
            .forEach { retired ->
                assertTrue("$retired يجب أن يُرحَّل", AiModelResolver.isDeprecated(AiProvider.XAI, retired))
                assertEquals("grok-4.3", AiModelResolver.resolve(AiProvider.XAI, retired))
            }
        // النماذج الحالية والمخصصة لا تُمسّ (توافق خلفي مع اختيار آرام).
        listOf("grok-4.7", "grok-4.3", "grok-4.20-0309-reasoning", "grok-custom-x")
            .forEach { assertEquals(it, AiModelResolver.resolve(AiProvider.XAI, it)) }
        assertEquals(
            listOf("grok-4.3", "grok-4.7", "grok-4.6", "grok-4.5",
                "grok-4.20-0309-non-reasoning", "grok-4.20-0309-reasoning"),
            AiProvider.XAI.fallbackModels
        )
    }

    // ---------- xAI: تصنيف 400 ----------
    @Test fun xai400WithIncorrectKeyIsInvalidKeyNotBadRequest() {
        // docs.grok.com/developers/debugging: 400 قد تعني مفتاحاً خاطئاً عند xAI.
        val body = """{"code":"invalid-argument","error":"Incorrect API key provided. You can obtain an API key from https://console.x.ai."}"""
        assertEquals(ProviderErrorKind.INVALID_KEY, classifyProviderError(400, body))
        val message = arabicProviderError(AiProvider.XAI, 400, body, "grok-4.3")
        assertTrue(message.contains("مفتاح xAI Grok مرفوض"))
        assertTrue(message.contains("Incorrect API key"))
    }

    @Test fun xai404UnknownModelAnd400UnsupportedParamClassified() {
        val notFound = """{"code":"not-found","error":"The model grok-4 does not exist or your team does not have access to it."}"""
        assertEquals(ProviderErrorKind.MODEL_NOT_FOUND, classifyProviderError(404, notFound))
        val unsupported = """{"code":"invalid-argument","error":"Model grok-4.3 does not support parameter presencePenalty."}"""
        assertEquals(ProviderErrorKind.BAD_REQUEST, classifyProviderError(400, unsupported))
        assertTrue(arabicProviderError(AiProvider.XAI, 400, unsupported, "grok-4.3")
            .contains("does not support parameter"))
    }

    @Test fun providerErrorDetailParsesAllShapesAndRedactsKeys() {
        assertEquals("Incorrect API key provided.",
            providerErrorDetail("""{"code":"invalid-argument","error":"Incorrect API key provided."}"""))
        assertEquals("bad model",
            providerErrorDetail("""{"error":{"message":"bad model","type":"invalid_request_error"}}"""))
        assertEquals("Multi Agent requests are not allowed on chat completions",
            providerErrorDetail("\"Multi Agent requests are not allowed on chat completions\""))
        val redacted = providerErrorDetail("""{"error":"key xai-ABCDEFGHIJKLMNOP1234 rejected"}""")!!
        assertFalse(redacted.contains("ABCDEFGHIJKLMNOP"))
        assertEquals(null, providerErrorDetail(""))
        assertEquals(null, providerErrorDetail("not json"))
    }

    @Test fun xaiConnectionTestSucceedsWithCurrentModel() {
        val seen = mutableListOf<Pair<String, String>>()
        val client = AiProviderClient(ApiKeySource { _, _ -> "key-123456" }) { method, url, _, body ->
            seen += method to url
            assertTrue(JSONObject(body!!).has("max_completion_tokens"))
            AiHttpResponse(200, okChat)
        }
        // نموذج محفوظ قديم grok-4 يُرحَّل قبل الإرسال فلا يردّ 400/404.
        val result = client.test(ProviderConfig(AiProvider.XAI, "grok-4"))
        assertTrue(result.message, result.ok)
        assertEquals("grok-4.3", result.modelUsed)
        assertEquals(listOf("POST" to "https://api.x.ai/v1/chat/completions"), seen)
    }

    // ---------- نهايات قائمة النماذج لكل مزود ----------
    @Test fun modelListEndpointsPerProvider() {
        fun url(provider: AiProvider, key: String? = "key-123456") =
            ProviderModelCatalog.endpoint(provider, key).first
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000&key=key-123456",
            url(AiProvider.GEMINI))
        assertEquals("https://api.groq.com/openai/v1/models", url(AiProvider.GROQ))
        assertEquals("https://api.openai.com/v1/models", url(AiProvider.OPENAI))
        assertEquals("https://api.anthropic.com/v1/models?limit=1000", url(AiProvider.ANTHROPIC))
        assertEquals("https://api.deepseek.com/models", url(AiProvider.DEEPSEEK))
        assertEquals("https://api.x.ai/v1/language-models", url(AiProvider.XAI))
        assertEquals("https://api.mistral.ai/v1/models", url(AiProvider.MISTRAL))
        assertEquals("https://api.together.xyz/v1/models", url(AiProvider.TOGETHER))
        assertEquals("https://integrate.api.nvidia.com/v1/models", url(AiProvider.NVIDIA_NIM))
        assertEquals("https://openrouter.ai/api/v1/models", url(AiProvider.OPENROUTER))
        assertEquals("https://api.sambanova.ai/v1/models", url(AiProvider.SAMBANOVA))
        // ترويسات المصادقة الصحيحة لكل بروتوكول، وOpenRouter عامة بلا مفتاح.
        assertEquals("x-api-key", ProviderModelCatalog.endpoint(AiProvider.ANTHROPIC, "k").second.keys.first())
        assertEquals("Bearer k", ProviderModelCatalog.endpoint(AiProvider.XAI, "k").second["Authorization"])
        assertTrue(ProviderModelCatalog.endpoint(AiProvider.OPENROUTER, null).second.isEmpty())
        assertTrue(ProviderModelCatalog.publicWithoutKey(AiProvider.OPENROUTER))
        assertFalse(ProviderModelCatalog.publicWithoutKey(AiProvider.GROQ))
    }

    // ---------- تحليل قوائم النماذج ----------
    @Test fun parseOpenAiCompatibleDataListWithoutTruncation() {
        val many = (1..350).joinToString(",") { """{"id":"model-$it"}""" }
        val parsed = ProviderModelCatalog.parse(AiProvider.OPENROUTER, """{"data":[$many]}""")
        assertEquals(350, parsed.size)
        assertEquals("model-1", parsed.first())
        // تكرارات تُزال والفارغ يُتجاهل.
        assertEquals(listOf("a", "b"), ProviderModelCatalog.parse(
            AiProvider.GROQ, """{"data":[{"id":"a"},{"id":"a"},{"id":""},{"id":"b"}]}"""))
    }

    @Test fun parseGeminiListFiltersNonChatModels() {
        val body = """{"models":[
            {"name":"models/gemini-3.5-flash","supportedGenerationMethods":["generateContent","countTokens"]},
            {"name":"models/text-embedding-004","supportedGenerationMethods":["embedContent"]},
            {"name":"models/gemini-3.5-flash-lite","supportedGenerationMethods":["generateContent"]}
        ]}"""
        assertEquals(listOf("gemini-3.5-flash", "gemini-3.5-flash-lite"),
            ProviderModelCatalog.parse(AiProvider.GEMINI, body))
    }

    @Test fun parseXaiLanguageModelsIncludesAliases() {
        val body = """{"models":[
            {"id":"grok-4.3","aliases":["grok-4.3-latest"]},
            {"id":"grok-4.7","aliases":[]}
        ]}"""
        assertEquals(listOf("grok-4.3", "grok-4.3-latest", "grok-4.7"),
            ProviderModelCatalog.parse(AiProvider.XAI, body))
    }

    @Test fun parseTogetherRootArrayAndGarbage() {
        assertEquals(listOf("meta-llama/Llama-3.3-70B-Instruct-Turbo"),
            ProviderModelCatalog.parse(AiProvider.TOGETHER,
                """[{"id":"meta-llama/Llama-3.3-70B-Instruct-Turbo","type":"chat"}]"""))
        assertEquals(emptyList<String>(), ProviderModelCatalog.parse(AiProvider.GROQ, "not json"))
        assertEquals(emptyList<String>(), ProviderModelCatalog.parse(AiProvider.GROQ, """{"data":[]}"""))
    }

    // ---------- جلب القائمة: حي / بدائل موثقة ----------
    @Test fun listModelsLiveForKeyedProvider() {
        val client = AiProviderClient(ApiKeySource { _, _ -> "key-123456" }) { method, url, headers, _ ->
            assertEquals("GET", method)
            assertEquals("https://api.groq.com/openai/v1/models", url)
            assertEquals("Bearer key-123456", headers["Authorization"])
            AiHttpResponse(200, """{"data":[{"id":"openai/gpt-oss-120b"},{"id":"qwen/qwen3.8-27b"}]}""")
        }
        val result = client.listModels(ProviderConfig(AiProvider.GROQ, AiProvider.GROQ.defaultModel))
        assertEquals(ModelListSource.LIVE, result.source)
        assertEquals(listOf("openai/gpt-oss-120b", "qwen/qwen3.8-27b"), result.models)
    }

    @Test fun listModelsWithoutKeyFallsBackWithHonestNoticeExceptOpenRouter() {
        var called = false
        val noKey = AiProviderClient(ApiKeySource { _, _ -> null }) { _, _, _, _ ->
            called = true; AiHttpResponse(200, """{"data":[{"id":"openai/gpt-4o-mini"}]}""")
        }
        val groq = noKey.listModels(ProviderConfig(AiProvider.GROQ, AiProvider.GROQ.defaultModel))
        assertFalse(called)
        assertEquals(ModelListSource.FALLBACK, groq.source)
        assertEquals(AiProvider.GROQ.fallbackModels, groq.models)
        assertTrue(groq.message.contains("لا مفتاح"))
        // OpenRouter قائمتها عامة: تُجلب حياً حتى بلا مفتاح.
        val openRouter = noKey.listModels(ProviderConfig(AiProvider.OPENROUTER, AiProvider.OPENROUTER.defaultModel))
        assertTrue(called)
        assertEquals(ModelListSource.LIVE, openRouter.source)
        assertEquals(listOf("openai/gpt-4o-mini"), openRouter.models)
    }

    @Test fun listModelsHttpErrorFallsBackWithArabicReason() {
        val client = AiProviderClient(ApiKeySource { _, _ -> "key-123456" }) { _, _, _, _ ->
            AiHttpResponse(401, """{"error":{"message":"Invalid API Key"}}""")
        }
        val result = client.listModels(ProviderConfig(AiProvider.NVIDIA_NIM, AiProvider.NVIDIA_NIM.defaultModel))
        assertEquals(ModelListSource.FALLBACK, result.source)
        assertEquals(AiProvider.NVIDIA_NIM.fallbackModels, result.models)
        assertTrue(result.message.contains("مرفوض"))
        assertEquals(401, result.httpCode)
    }

    // ---------- بحث وتصفية ----------
    @Test fun filterModelsByAllTermsCaseInsensitive() {
        val models = listOf("openai/gpt-oss-120b", "openai/gpt-oss-20b", "qwen/qwen3.8-27b", "grok-4.3")
        assertEquals(models, ProviderModelCatalog.filter(models, ""))
        assertEquals(listOf("openai/gpt-oss-120b", "openai/gpt-oss-20b"),
            ProviderModelCatalog.filter(models, "GPT-OSS"))
        assertEquals(listOf("openai/gpt-oss-120b"),
            ProviderModelCatalog.filter(models, "gpt 120b"))
        assertEquals(emptyList<String>(), ProviderModelCatalog.filter(models, "claude"))
    }

    @Test fun filterProvidersByTitleOrId() {
        assertEquals(AiProvider.values().size, ProviderModelCatalog.filterProviders("").size)
        assertEquals(listOf(AiProvider.XAI), ProviderModelCatalog.filterProviders("grok"))
        assertEquals(listOf(AiProvider.NVIDIA_NIM), ProviderModelCatalog.filterProviders("nvidia"))
        assertEquals(emptyList<AiProvider>(), ProviderModelCatalog.filterProviders("لا يوجد"))
    }
}
