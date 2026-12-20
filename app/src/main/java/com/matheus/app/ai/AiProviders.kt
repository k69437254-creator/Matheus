package com.matheus.app.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.Base64

/** Wire protocol a provider speaks. Anthropic and Gemini are native; the rest are OpenAI-compatible. */
enum class AiProtocol { GEMINI_NATIVE, OPENAI_COMPATIBLE, ANTHROPIC_NATIVE }

/** Provider metadata is intentionally separate from credentials; no key is bundled in the APK. */
enum class AiProvider(
    val title: String, val baseUrl: String, val defaultModel: String,
    val nativeGemini: Boolean = false,
    val protocol: AiProtocol = AiProtocol.OPENAI_COMPATIBLE
) {
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-3.5-flash-lite", true, AiProtocol.GEMINI_NATIVE),
    // Groq أوقف llama-3.3-70b-versatile وllama-3.1-8b-instant في 2026-08-16
    // (console.groq.com/docs/deprecations) والبديل الرسمي openai/gpt-oss-120b.
    GROQ("Groq", "https://api.groq.com/openai/v1", "openai/gpt-oss-120b"),
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
    ANTHROPIC("Anthropic Claude", "https://api.anthropic.com/v1", "claude-sonnet-4-5", false, AiProtocol.ANTHROPIC_NATIVE),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com", "deepseek-chat"),
    // xAI (docs.grok.com/developers/models، حُدّث 2026-12-07): النماذج الحالية
    // grok-4.7/4.6/4.5/4.3 وgrok-4.20-0309-*؛ «grok-4» و«grok-3» لم يعودا حاليين
    // (تُقاعدت عائلة grok-3 وgrok-4-0709 في 2026-05-15 وتُحوَّل إلى grok-4.3).
    // الافتراضي grok-4.3: هدف التحويل الرسمي ويدعم reasoning_effort=none.
    XAI("xAI Grok", "https://api.x.ai/v1", "grok-4.3"),
    MISTRAL("Mistral AI", "https://api.mistral.ai/v1", "mistral-large-latest"),
    TOGETHER("Together AI", "https://api.together.xyz/v1", "meta-llama/Llama-3.3-70B-Instruct-Turbo"),
    NVIDIA_NIM("NVIDIA NIM", "https://integrate.api.nvidia.com/v1", "meta/llama-3.3-70b-instruct"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini"),
    SAMBANOVA("SambaNova", "https://api.sambanova.ai/v1", "gpt-oss-120b")
}

/** نماذج بديلة تُجرَّب تلقائياً عند 404 (نموذج غير متاح لحساب المستخدم). */
val AiProvider.fallbackModels: List<String> get() = when (this) {
    AiProvider.GEMINI -> listOf("gemini-3.5-flash-lite", "gemini-3.5-flash", "gemini-2.0-flash")
    AiProvider.GROQ -> listOf("openai/gpt-oss-120b", "openai/gpt-oss-20b", "qwen/qwen3.8-27b")
    AiProvider.OPENAI -> listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini")
    AiProvider.ANTHROPIC -> listOf("claude-sonnet-4-5", "claude-haiku-4-5", "claude-3-5-haiku-latest")
    AiProvider.DEEPSEEK -> listOf("deepseek-chat", "deepseek-reasoner")
    AiProvider.XAI -> listOf("grok-4.3", "grok-4.7", "grok-4.6", "grok-4.5",
        "grok-4.20-0309-non-reasoning", "grok-4.20-0309-reasoning")
    AiProvider.MISTRAL -> listOf("mistral-large-latest", "mistral-medium-latest", "mistral-small-latest")
    AiProvider.TOGETHER -> listOf("meta-llama/Llama-3.3-70B-Instruct-Turbo", "meta-llama/Meta-Llama-3.1-8B-Instruct-Turbo")
    // NVIDIA: كلها مدرجة في docs.api.nvidia.com/nim/reference/llm-apis.
    AiProvider.NVIDIA_NIM -> listOf("meta/llama-3.3-70b-instruct", "openai/gpt-oss-120b", "meta/llama-3.1-70b-instruct", "meta/llama-3.1-8b-instruct")
    AiProvider.OPENROUTER -> listOf("openai/gpt-4o-mini", "meta-llama/llama-3.3-70b-instruct", "openrouter/auto")
    // SambaCloud أوقف Meta-Llama-3.3-70B-Instruct في 2026-11-17؛ النماذج الحالية
    // الأربعة (docs.sambanova.ai): gpt-oss-120b وMiniMax-M3.1-Flash وGLM-5.3 وgemma-4-31B-it.
    AiProvider.SAMBANOVA -> listOf("gpt-oss-120b", "MiniMax-M3.1-Flash", "GLM-5.3", "gemma-4-31B-it")
}

/**
 * استبدال النماذج المعروفة بأنها لم تعد متاحة لدى مزودها (ترحيل المحفوظ القديم
 * إلى الافتراضي الحالي بدل 404 كل مرة)، وتطبيع بادئة models/.
 * المفاتيح بأحرف صغيرة والمقارنة غير حساسة لحالة الأحرف.
 */
object AiModelResolver {
    private val deprecated = mapOf(
        AiProvider.GEMINI to setOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-1.5-flash", "gemini-1.5-pro", "gemini-pro"),
        // أُوقفت رسمياً 2026-08-16 (والباقي قبلها) — console.groq.com/docs/deprecations
        AiProvider.GROQ to setOf(
            "llama-3.3-70b-versatile", "llama-3.1-8b-instant", "llama-3.1-70b-versatile",
            "llama3-70b-8192", "llama3-8b-8192", "mixtral-8x7b-32768", "gemma2-9b-it",
            "deepseek-r1-distill-llama-70b", "qwen/qwen3-32b",
            "meta-llama/llama-4-scout-17b-16e-instruct", "meta-llama/llama-4-maverick-17b-128e-instruct",
            "moonshotai/kimi-k2-instruct-0905", "groq/compound", "groq/compound-mini"
        ),
        // xAI: أسماء متقاعدة/غير حالية (docs.grok.com/developers/migration/may-15-retirement)
        // تُرحَّل إلى grok-4.3 بدل إرسالها فتردّ بخطأ أو تُحوَّل بصمت وبسعر مختلف.
        AiProvider.XAI to setOf(
            "grok-4", "grok-4-0709", "grok-4-latest", "grok-3", "grok-3-mini",
            "grok-3-fast", "grok-3-mini-fast", "grok-3-latest",
            "grok-4-fast", "grok-4-fast-reasoning", "grok-4-fast-non-reasoning",
            "grok-4-1-fast", "grok-4-1-fast-reasoning", "grok-4-1-fast-non-reasoning",
            "grok-code-fast-1", "grok-2", "grok-2-latest", "grok-beta"
        ),
        // أُوقفت على SambaCloud (410 model_deprecated) — docs.sambanova.ai/docs/en/models/deprecations
        AiProvider.SAMBANOVA to setOf(
            "meta-llama-3.3-70b-instruct", "meta-llama-3.1-8b-instruct", "meta-llama-3.1-70b-instruct",
            "meta-llama-3.1-405b-instruct", "deepseek-r1-0528", "deepseek-r1-distill-llama-70b",
            "deepseek-v3-0324", "deepseek-v3.1", "deepseek-v3.2",
            "minimax-m2.5", "minimax-m2.7", "minimax-m3", "llama-4-maverick-17b-128e-instruct"
        )
    )

    fun isDeprecated(provider: AiProvider, saved: String?): Boolean {
        val clean = saved?.trim()?.removePrefix("models/")?.takeIf(String::isNotBlank) ?: return false
        return clean.lowercase() in deprecated[provider].orEmpty()
    }

    /**
     * Guard/classifier/embedding/audio models are not chat models (e.g.
     * Groq meta-llama/llama-prompt-guard-2-22m, max_tokens ≤ 512): never
     * use one as the conversation model — resolve to the chat default.
     */
    fun isNonChatModel(model: String?): Boolean {
        val clean = model?.trim()?.lowercase() ?: return false
        return listOf(
            "prompt-guard", "llama-guard", "safeguard", "moderation",
            "classifier", "embedding", "rerank", "whisper", "tts",
            "text-to-speech", "speech-to-text", "guard-"
        ).any { it in clean }
    }

    /** Known output-token ceiling for a model, or null when unknown. */
    fun maxOutputTokensCap(provider: AiProvider, model: String): Int? = when {
        "prompt-guard" in model.lowercase() -> 512
        isNonChatModel(model) -> 512
        else -> null
    }

    fun clampMaxTokens(provider: AiProvider, model: String, requested: Int): Int {
        val cap = maxOutputTokensCap(provider, model)
        return if (cap != null) minOf(requested, cap) else requested
    }

    /** Parse a provider 400 like «max_tokens must be <= 512». */
    fun tokenLimitFromError(body: String): Int? =
        Regex(
            "max_(?:completion_)?tokens[^0-9]{0,40}(?:<=|less than or equal to|max(?:imum)?(?: of)?)\\s*([0-9]{2,6})",
            RegexOption.IGNORE_CASE
        )
            .find(body)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in 16..1_000_000 }

    fun resolve(provider: AiProvider, saved: String?): String {
        val clean = saved?.trim()?.removePrefix("models/")?.takeIf(String::isNotBlank) ?: return provider.defaultModel
        return if (clean.lowercase() in deprecated[provider].orEmpty() ||
            isNonChatModel(clean)
        ) provider.defaultModel else clean
    }

    /** إبلاغ عربي عند ترحيل نموذج محفوظ مُوقف، أو null إن لم يحدث ترحيل. */
    fun migrationNotice(provider: AiProvider, saved: String?): String? = when {
        isNonChatModel(saved) ->
            "النموذج المحفوظ «${saved!!.trim()}» نموذج حماية/تصنيف لا محادثة؛ استُبدل تلقائياً بنموذج المحادثة «${provider.defaultModel}»."
        isDeprecated(provider, saved) ->
            "النموذج المحفوظ «${saved!!.trim()}» أوقفه ${provider.title} ولم يعد متاحاً؛ استُبدل تلقائياً بـ«${provider.defaultModel}»."
        else -> null
    }

    /** ترتيب المحاولة: النموذج المحلول ثم البدائل دون تكرار. */
    fun attemptOrder(provider: AiProvider, saved: String?): List<String> =
        (listOf(resolve(provider, saved)) + provider.fallbackModels).distinct()
}

/** تصنيف خطأ المزود لتمييز المفتاح الخاطئ من النموذج غير الموجود من حد المعدل. */
enum class ProviderErrorKind { INVALID_KEY, MODEL_NOT_FOUND, RATE_LIMITED, INSUFFICIENT_CREDIT, BAD_REQUEST, SERVER, NETWORK, UNKNOWN }

/**
 * تصنيف من رمز HTTP ونص الخطأ معاً: بعض المزودين يردّون على النموذج المُوقف
 * بـ410 (SambaNova: model_deprecated) أو 503 أو 400 أو 403 (Groq: نموذج محظور
 * بصلاحيات المؤسسة/المشروع) لا 404 فقط، وكلها تستحق تجربة النموذج البديل.
 */
fun classifyProviderError(code: Int, body: String = ""): ProviderErrorKind {
    val text = body.lowercase()
    val modelGone = listOf(
        "model_deprecated", "model not found", "model_not_found", "no such model",
        "does not exist", "not available", "currently not available", "unknown model",
        "invalid model", "blocked at the organization", "blocked at the project",
        "model is blocked", "not supported for this", "decommissioned", "deprecated"
    ).any { it in text }
    // xAI وGemini يردّان على المفتاح الخاطئ بـ400 لا 401
    // (docs.grok.com/developers/debugging: «400 … An incorrect API key was supplied»).
    val keyWrong = listOf(
        "incorrect api key", "invalid api key", "api key not valid", "api_key_invalid",
        "invalid_api_key", "no credentials", "unauthenticated"
    ).any { it in text }
    return when {
        code == 401 || (code == 400 && keyWrong) -> ProviderErrorKind.INVALID_KEY
        code == 403 && modelGone -> ProviderErrorKind.MODEL_NOT_FOUND
        code == 403 -> ProviderErrorKind.INVALID_KEY
        code == 404 || code == 410 -> ProviderErrorKind.MODEL_NOT_FOUND
        code == 429 -> ProviderErrorKind.RATE_LIMITED
        code == 402 -> ProviderErrorKind.INSUFFICIENT_CREDIT
        code == 400 && modelGone -> ProviderErrorKind.MODEL_NOT_FOUND
        code == 400 || code == 422 -> ProviderErrorKind.BAD_REQUEST
        code in 500..599 && modelGone -> ProviderErrorKind.MODEL_NOT_FOUND
        code in 500..599 -> ProviderErrorKind.SERVER
        else -> ProviderErrorKind.UNKNOWN
    }
}

/**
 * تفصيل خطأ المزود نصاً نظيفاً من صيغه المختلفة: xAI يرسل {"code":"invalid-argument",
 * "error":"..."} (error نص) أو نصاً JSON عارياً، وOpenAI/Anthropic يرسلان
 * {"error":{"message":"..."}}، وGemini {"error":{"message":...,"status":...}}.
 * تُحجب أي سلسلة تشبه مفتاحاً قبل العرض، ويُقصّ النص.
 */
fun providerErrorDetail(body: String): String? {
    val raw = body.trim().takeIf(String::isNotBlank) ?: return null
    val message = runCatching {
        if (raw.startsWith("\"")) org.json.JSONTokener(raw).nextValue() as? String
        else {
            val error = JSONObject(raw).opt("error")
            when (error) {
                is String -> error
                is JSONObject -> error.optString("message").takeIf(String::isNotBlank)
                    ?: error.optString("status").takeIf(String::isNotBlank)
                else -> JSONObject(raw).optString("message").takeIf(String::isNotBlank)
            }
        }
    }.getOrNull()?.trim()?.takeIf(String::isNotBlank) ?: return null
    return message
        .replace(Regex("(?i)(xai-|sk-[a-z]*-?|AIza|gsk_|nvapi-|hf_)[A-Za-z0-9_\\-]{8,}"), "[مفتاح محجوب]")
        .replace(Regex("(?i)bearer\\s+\\S+"), "Bearer [محجوب]")
        .take(300)
}

/** رسالة عربية قصيرة مميزة لكل نوع خطأ بدل JSON الخام من المزود. */
fun arabicProviderError(provider: AiProvider, code: Int, body: String = "", model: String? = null): String {
    val modelPart = if (model.isNullOrBlank()) "" else " «$model»"
    val detail = providerErrorDetail(body)?.let { " تفصيل ${provider.title}: $it" }.orEmpty()
    return when (classifyProviderError(code, body)) {
        ProviderErrorKind.INVALID_KEY ->
            "مفتاح ${provider.title} مرفوض ($code): المفتاح خاطئ أو منتهٍ أو لمزود آخر أو بلا صلاحية؛ " +
                "تأكد أنك لصقت مفتاح ${provider.title} نفسه كاملاً في الإعدادات ثم أعد الاختبار.$detail"
        ProviderErrorKind.MODEL_NOT_FOUND ->
            "النموذج$modelPart غير موجود أو أُوقف لدى ${provider.title} ($code)؛ غيّر النموذج من الإعدادات أو اختبر الاتصال ليُختار بديل صالح."
        ProviderErrorKind.RATE_LIMITED ->
            "تجاوزت حد طلبات ${provider.title} (429)؛ انتظر قليلاً ثم أعد المحاولة."
        ProviderErrorKind.INSUFFICIENT_CREDIT ->
            "رصيد ${provider.title} غير كافٍ (402)؛ اشحن الرصيد أو بدّل المزود من الإعدادات."
        ProviderErrorKind.BAD_REQUEST ->
            "طلب غير صالح إلى ${provider.title} ($code) بالنموذج$modelPart؛ " +
                "اختر نموذجاً من قائمة «جلب النماذج» في الإعدادات أو جرّب الافتراضي «${provider.defaultModel}».$detail"
        ProviderErrorKind.SERVER ->
            "خادم ${provider.title} غير متاح مؤقتاً ($code)؛ أعد المحاولة لاحقاً."
        else -> "تعذّر الاتصال بـ${provider.title} (HTTP $code)."
    }
}

/** رسالة خطأ الشبكة (لا ردّ من الخادم أصلاً). */
fun arabicNetworkError(provider: AiProvider, detail: String? = null): String =
    "تعذّر الوصول إلى ${provider.title} عبر الشبكة${if (detail.isNullOrBlank()) "" else " ($detail)"}؛ تحقق من اتصال الإنترنت ثم أعد المحاولة."

data class ProviderConfig(val provider: AiProvider, val model: String, val keyId: String = "default", val enabled: Boolean = true)

/**
 * نتيجة اختبار اتصال حقيقي (طلب completion صغير فعلي، لا مجرد وجود مفتاح).
 * [modelUsed] النموذج الذي ردّ فعلاً (قد يكون بديلاً عند 404 المطلوب)،
 * و[errorKind] تصنيف الفشل عند عدم النجاح.
 */
data class ProviderConnection(
    val ok: Boolean, val message: String, val models: List<String> = emptyList(),
    val modelUsed: String? = null, val errorKind: ProviderErrorKind? = null, val httpCode: Int? = null
)
data class AiReply(val provider: AiProvider?, val model: String?, val text: String, val groundedEvidenceIds: List<String>, val warning: String? = null)

/** One chat turn for [AiProviderClient.completeChat]; role is "user" or "assistant". */
data class AiChatMessage(val role: String, val content: String) {
    init { require(role == "user" || role == "assistant") { "role must be user/assistant" } }
}

/** Read-only key lookup so the client (and missing-key behaviour) is unit-testable without Android. */
fun interface ApiKeySource {
    fun get(provider: AiProvider, id: String): String?
}

/** Injectable HTTP transport; the default implementation is [DefaultAiHttpTransport]. */
fun interface AiHttpTransport {
    fun execute(method: String, url: String, headers: Map<String, String>, body: String?): AiHttpResponse
}
data class AiHttpResponse(val code: Int, val body: String)

object DefaultAiHttpTransport : AiHttpTransport {
    override fun execute(method: String, url: String, headers: Map<String, String>, body: String?): AiHttpResponse {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 12_000; readTimeout = 60_000; useCaches = false
            setRequestProperty("Accept", "application/json")
            headers.forEach { (name, value) -> setRequestProperty(name, value) }
            if (body != null) { doOutput = true; setRequestProperty("Content-Type", "application/json") }
        }
        return try {
            if (body != null) connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            AiHttpResponse(code, (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty())
        } finally { connection.disconnect() }
    }
}

/** رسالة غياب المفتاح الموحّدة: الوكيل لا يختلق رداً ولا ينهار. */
fun missingKeyMessage(provider: AiProvider): String =
    "لا يوجد مفتاح محفوظ لمزود ${provider.title}؛ أضفه من الإعدادات ← مزودو AI ثم أعد المحاولة."

/**
 * حالة جاهزية مزود. «جاهز» تعني فقط نجاح اختبار اتصال فعلي محفوظ لنفس
 * المفتاح والنموذج الحاليين؛ وجود مفتاح وحده = [SAVED_UNTESTED].
 * أي تغيير للمفتاح (بصمته) أو النموذج يعيد الحالة إلى [SAVED_UNTESTED].
 *
 * واجهة لشاشة الورشة وغيرها دون تعديلها هنا:
 * `ProviderReadinessStore(context).readiness(provider, model, keyId, ApiKeyVault(context))`
 * ثم `.isReady` و`.arabicLabel()`.
 */
enum class ProviderReadinessState { NO_KEY, KEY_UNREADABLE, SAVED_UNTESTED, READY, TEST_FAILED }

data class ProviderTestRecord(
    val ok: Boolean, val requestedModel: String, val modelUsed: String?,
    val keyFingerprint: String, val testedAtMillis: Long,
    val message: String, val errorKind: ProviderErrorKind? = null
)

data class ProviderReadiness(
    val state: ProviderReadinessState, val provider: AiProvider,
    val model: String, val keyId: String,
    val testedAtMillis: Long? = null, val testedModel: String? = null, val message: String = ""
) {
    val isReady: Boolean get() = state == ProviderReadinessState.READY
    fun arabicLabel(): String = when (state) {
        ProviderReadinessState.NO_KEY -> "لا يوجد مفتاح محفوظ"
        ProviderReadinessState.KEY_UNREADABLE -> "مفتاح محفوظ لكن تعذّر فك تشفيره"
        ProviderReadinessState.SAVED_UNTESTED -> "مفتاح محفوظ لم يُختبر — اضغط «اختبار الاتصال»"
        ProviderReadinessState.READY ->
            "جاهز ✓ اختُبر فعلياً بنموذج ${testedModel ?: model}" +
                if (testedAtMillis != null) " في ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(testedAtMillis))}" else ""
        ProviderReadinessState.TEST_FAILED ->
            "فشل آخر اختبار اتصال${if (message.isBlank()) "" else ": $message"}"
    }
}

/** بصمة غير كاشفة للمفتاح لربط نتيجة الاختبار بالمفتاح الحالي دون حفظه. */
fun apiKeyFingerprint(key: String?): String? = key?.trim()?.takeIf(String::isNotBlank)?.let { value ->
    java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }.take(24)
}

/** منطق الجاهزية النقي (قابل لاختبار الوحدة دون Android). */
object ProviderReadinessLogic {
    fun evaluate(
        provider: AiProvider, model: String, keyId: String,
        keyState: ApiKeyVault.KeyState, currentKeyFingerprint: String?,
        record: ProviderTestRecord?
    ): ProviderReadiness {
        val resolvedModel = AiModelResolver.resolve(provider, model)
        fun readiness(state: ProviderReadinessState, message: String = "") =
            ProviderReadiness(state, provider, resolvedModel, keyId, record?.testedAtMillis, record?.modelUsed, message)
        return when {
            keyState == ApiKeyVault.KeyState.MISSING ->
                ProviderReadiness(ProviderReadinessState.NO_KEY, provider, resolvedModel, keyId)
            keyState == ApiKeyVault.KeyState.UNREADABLE ->
                ProviderReadiness(ProviderReadinessState.KEY_UNREADABLE, provider, resolvedModel, keyId)
            // لا اختبار محفوظ، أو تغيّر المفتاح/النموذج منذ الاختبار: لم يُختبر الحالي.
            record == null || currentKeyFingerprint == null ||
                record.keyFingerprint != currentKeyFingerprint ||
                // النجاح ببديل يغطي النموذج المطلوب والبديل المحفوظ مكانه معاً.
                (AiModelResolver.resolve(provider, record.requestedModel) != resolvedModel &&
                    record.modelUsed != resolvedModel) ->
                readiness(ProviderReadinessState.SAVED_UNTESTED)
            record.ok -> readiness(ProviderReadinessState.READY, record.message)
            else -> readiness(ProviderReadinessState.TEST_FAILED, record.message)
        }
    }
}

/** حفظ نتائج اختبار الاتصال الفعلي لكل مزود/معرّف مفتاح (دون أي مفتاح نفسه). */
class ProviderReadinessStore(context: Context) {
    private val prefs = context.getSharedPreferences("matheux_provider_readiness", Context.MODE_PRIVATE)

    private fun slot(provider: AiProvider, keyId: String) = "${provider.name}:${keyId.ifBlank { "default" }}"

    fun record(config: ProviderConfig, key: String?, result: ProviderConnection, testedAtMillis: Long = System.currentTimeMillis()) {
        val fingerprint = apiKeyFingerprint(key) ?: return
        val value = JSONObject()
            .put("ok", result.ok)
            .put("requestedModel", AiModelResolver.resolve(config.provider, config.model))
            .put("modelUsed", result.modelUsed ?: "")
            .put("keyFingerprint", fingerprint)
            .put("testedAtMillis", testedAtMillis)
            .put("message", result.message.take(500))
            .put("errorKind", result.errorKind?.name ?: "")
            .toString()
        prefs.edit().putString(slot(config.provider, config.keyId), value).commit()
    }

    fun lastRecord(provider: AiProvider, keyId: String = "default"): ProviderTestRecord? =
        prefs.getString(slot(provider, keyId), null)?.let { raw ->
            runCatching {
                val json = JSONObject(raw)
                ProviderTestRecord(
                    ok = json.optBoolean("ok"),
                    requestedModel = json.optString("requestedModel"),
                    modelUsed = json.optString("modelUsed").takeIf(String::isNotBlank),
                    keyFingerprint = json.optString("keyFingerprint"),
                    testedAtMillis = json.optLong("testedAtMillis"),
                    message = json.optString("message"),
                    errorKind = runCatching { ProviderErrorKind.valueOf(json.optString("errorKind")) }.getOrNull()
                )
            }.getOrNull()
        }

    fun clear(provider: AiProvider, keyId: String = "default") {
        prefs.edit().remove(slot(provider, keyId)).commit()
    }

    /** حالة الجاهزية الحالية؛ هذه هي الواجهة التي تستعملها الإعدادات والورشة. */
    fun readiness(provider: AiProvider, model: String, keyId: String, vault: ApiKeyVault): ProviderReadiness {
        val id = keyId.ifBlank { "default" }
        return ProviderReadinessLogic.evaluate(
            provider, model, id,
            runCatching { vault.state(provider, id) }.getOrDefault(ApiKeyVault.KeyState.UNREADABLE),
            apiKeyFingerprint(runCatching { vault.get(provider, id) }.getOrNull()),
            lastRecord(provider, id)
        )
    }
}

class ApiKeyVault(context: Context) : ApiKeySource {
    private val prefs = context.getSharedPreferences("matheux_provider_keys", Context.MODE_PRIVATE)
    private val alias = "matheux-api-key-aes"
    private val versionPrefix = "v2:"
    private val key: SecretKey get() {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return generator.generateKey()
    }
    fun ids(provider: AiProvider): List<String> = prefs.all.keys.filter { it.startsWith("${provider.name}:") }.map { it.substringAfter(':') }.sorted()
    /** حالة مفتاح محفوظ دون كشف قيمته. */
    enum class KeyState { MISSING, SAVED, UNREADABLE }
    fun state(provider: AiProvider, id: String = "default"): KeyState {
        if (!prefs.contains("${provider.name}:$id")) return KeyState.MISSING
        return if (get(provider, id) != null) KeyState.SAVED else KeyState.UNREADABLE
    }
    fun has(provider: AiProvider, id: String = "default"): Boolean = state(provider, id) == KeyState.SAVED
    fun masked(provider: AiProvider, id: String = "default"): String = maskApiKey(get(provider, id))

    fun put(provider: AiProvider, id: String, value: String) {
        require(id.matches(Regex("[A-Za-z0-9_.-]{1,40}"))) { "معرّف المفتاح غير صالح" }
        val trimmed = value.trim()
        // لا نكتب قيمة فارغة/قصيرة فوق مفتاح محفوظ أبداً.
        require(trimmed.length in 8..4096) { "طول API Key غير صالح؛ لم يُغيَّر المفتاح المحفوظ" }
        // Android Keystore owns IV generation for GCM. Supplying an IV here is rejected
        // by real Keystore implementations with "Caller-provided IV not permitted".
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val blob = cipher.iv + cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        // commit متزامن: apply غير المتزامن كان يفقد المفتاح عند قتل العملية قبل الكتابة على القرص.
        val written = prefs.edit().putString("${provider.name}:$id", versionPrefix + Base64.getEncoder().encodeToString(blob)).commit()
        check(written) { "فشلت كتابة المفتاح على القرص" }
        check(get(provider, id) == trimmed) { "حُفظ المفتاح لكن تعذرت قراءته للتحقق" }
    }
    override fun get(provider: AiProvider, id: String): String? = prefs.getString("${provider.name}:$id", null)?.let { encoded ->
        runCatching {
            val versioned = encoded.startsWith(versionPrefix)
            val blob = Base64.getDecoder().decode(if (versioned) encoded.removePrefix(versionPrefix) else encoded)
            require(blob.size > 12)
            val plain = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.copyOfRange(0, 12))) }
                .doFinal(blob.copyOfRange(12, blob.size)).toString(Charsets.UTF_8)
            // Legacy entries used the same payload layout but lacked an explicit version.
            // Re-encrypt after a successful read so users keep their keys without data loss.
            if (!versioned) put(provider, id, plain)
            plain
        }.getOrNull()
    }
    fun delete(provider: AiProvider, id: String = "default"): Boolean = prefs.edit().remove("${provider.name}:$id").commit()
}

class AiProviderClient(
    private val vault: ApiKeySource,
    private val transport: AiHttpTransport = DefaultAiHttpTransport
) {
    /** True when a usable key is saved for this config; never exposes the key. */
    fun hasKey(config: ProviderConfig): Boolean = !vault.get(config.provider, config.keyId).isNullOrBlank()

    /**
     * اختبار اتصال حقيقي: طلب completion صغير فعلي بالنموذج المختار، لا GET
     * /models (عند OpenRouter عام بلا مفتاح أصلاً، ولا يثبت صلاحية النموذج).
     * عند نموذج غير موجود/مُوقف تُجرَّب البدائل بالترتيب ويُبلَّغ عن البديل الناجح.
     */
    fun test(config: ProviderConfig): ProviderConnection {
        val key = vault.get(config.provider, config.keyId)?.takeIf(String::isNotBlank)
            ?: return ProviderConnection(false, missingKeyMessage(config.provider), errorKind = ProviderErrorKind.INVALID_KEY)
        val requested = AiModelResolver.resolve(config.provider, config.model)
        val tried = mutableListOf<String>()
        var lastFailure: ProviderConnection? = null
        for (model in AiModelResolver.attemptOrder(config.provider, config.model)) {
            tried += model
            val response = try {
                val (url, body) = buildRequest(
                    config.provider, model, key,
                    "أنت مساعد اختبار اتصال. رد بكلمة واحدة فقط.",
                    listOf(AiChatMessage("user", "قل: تم")), maxTokens = TEST_MAX_TOKENS
                )
                transport.execute("POST", url, authHeaders(config.provider, key), body)
            } catch (error: java.io.IOException) {
                return ProviderConnection(false, arabicNetworkError(config.provider, error.message),
                    errorKind = ProviderErrorKind.NETWORK)
            } catch (error: Exception) {
                return ProviderConnection(false, arabicNetworkError(config.provider, error.message ?: error.javaClass.simpleName),
                    errorKind = ProviderErrorKind.NETWORK)
            }
            if (response.code in 200..299) {
                val notice = when {
                    model != requested ->
                        " النموذج المطلوب «$requested» غير متاح لدى ${config.provider.title}، فاستُخدم البديل «$model» وسيُحفظ مكانه."
                    AiModelResolver.isDeprecated(config.provider, config.model) ->
                        " ${AiModelResolver.migrationNotice(config.provider, config.model)}"
                    else -> ""
                }
                return ProviderConnection(
                    true,
                    "✓ الاتصال ناجح فعلياً: ردّ نموذج ${config.provider.title} «$model» على طلب اختبار حقيقي.$notice",
                    models = listOf(model), modelUsed = model, httpCode = response.code
                )
            }
            val kind = classifyProviderError(response.code, response.body)
            lastFailure = ProviderConnection(
                false, arabicProviderError(config.provider, response.code, response.body, model),
                errorKind = kind, httpCode = response.code
            )
            // المفتاح الخاطئ وحدّ المعدل والخادم لا يصلحها تبديل النموذج.
            if (kind != ProviderErrorKind.MODEL_NOT_FOUND) return lastFailure
        }
        val base = lastFailure ?: ProviderConnection(false,
            arabicProviderError(config.provider, 404, model = requested),
            errorKind = ProviderErrorKind.MODEL_NOT_FOUND, httpCode = 404)
        return base.copy(message = base.message +
            " جرّبت أيضاً البدائل (${tried.joinToString("، ")}) وكلها غير متاحة لحسابك.")
    }

    fun complete(config: ProviderConfig, system: String, user: String, onModelUsed: (String) -> Unit = {}): Result<String> =
        completeChat(config, system, listOf(AiChatMessage("user", user)), onModelUsed)

    /**
     * Multi-turn completion for every provider. Long answers are continued
     * automatically instead of being cut off: when the provider stops at its
     * output limit we ask it to continue exactly where it stopped and
     * concatenate every part in full.
     */
    /**
     * One bounded retry for transient failures only (timeout/network,
     * 408/429/5xx) so a single NVIDIA timeout does not kill a task.
     * Permanent errors (400/401/402/403/404) are never retried here;
     * the workshop covers the agent's role and reports honestly.
     */
    internal fun isTransientProviderFailure(code: Int): Boolean =
        code == 408 || code == 429 || code in 500..599

    private fun executeWithTransientRetry(
        provider: AiProvider, url: String,
        headers: Map<String, String>, body: String
    ): AiHttpResponse {
        var lastError: java.io.IOException? = null
        repeat(2) { attempt ->
            try {
                val response = transport.execute("POST", url, headers, body)
                if (!isTransientProviderFailure(response.code) || attempt == 1) {
                    return response
                }
            } catch (error: java.io.IOException) {
                lastError = error
                if (attempt == 1) {
                    error(arabicNetworkError(provider, error.message))
                }
            }
            Thread.sleep(1200L * (attempt + 1))
        }
        error(arabicNetworkError(provider, lastError?.message))
    }

    fun completeChat(
        config: ProviderConfig, system: String, messages: List<AiChatMessage>,
        onModelUsed: (String) -> Unit = {}
    ): Result<String> = runCatching {
        require(messages.isNotEmpty() && messages.any { it.role == "user" }) { "لا توجد رسالة مستخدم" }
        val key = vault.get(config.provider, config.keyId)?.takeIf(String::isNotBlank)
            ?: error(missingKeyMessage(config.provider))
        val tried = mutableListOf<String>()
        var lastModelError: String? = null
        for (model in AiModelResolver.attemptOrder(config.provider, config.model)) {
            tried += model
            val combined = StringBuilder()
            var turns = messages
            var modelUnavailable = false
            var tokenCapOverride: Int? = null
            for (round in 0 until MAX_CONTINUATION_ROUNDS) {
                val (url, body) = buildRequest(
                    config.provider, model, key, system, turns,
                    maxTokens = tokenCapOverride ?: MAX_OUTPUT_TOKENS
                )
                var response = executeWithTransientRetry(
                    config.provider, url, authHeaders(config.provider, key), body
                )
                // 400 because max_tokens exceeds the model limit (e.g.
                // guard models ≤512): one safe retry with the clamped
                // value the provider itself stated; error not hidden if
                // the retry also fails.
                if (response.code == 400 && tokenCapOverride == null) {
                    val limit = AiModelResolver.tokenLimitFromError(response.body)
                    if (limit != null) {
                        tokenCapOverride = limit
                        val (retryUrl, retryBody) = buildRequest(
                            config.provider, model, key, system, turns,
                            maxTokens = limit
                        )
                        response = executeWithTransientRetry(
                            config.provider, retryUrl,
                            authHeaders(config.provider, key), retryBody
                        )
                    }
                }
                if (response.code !in 200..299) {
                    // نموذج غير موجود/مُوقف (404/410/…) قبل أي نص: جرّب البديل التالي فعلياً.
                    if (combined.isEmpty() &&
                        classifyProviderError(response.code, response.body) == ProviderErrorKind.MODEL_NOT_FOUND) {
                        lastModelError = arabicProviderError(config.provider, response.code, response.body, model)
                        modelUnavailable = true; break
                    }
                    error(arabicProviderError(config.provider, response.code, response.body, model))
                }
                val (text, truncated) = parseReply(config.provider, response.body)
                if (text.isBlank() && combined.isEmpty()) error("استجابة ${config.provider.title} بلا نص")
                combined.append(text)
                if (!truncated) break
                turns = messages + AiChatMessage("assistant", combined.toString()) +
                    AiChatMessage("user", "[تابِع إجابتك السابقة من حيث توقفت تماماً دون إعادة أي جزء ودون مقدمة جديدة.]")
            }
            if (modelUnavailable) continue
            if (combined.isNotBlank()) { onModelUsed(model); return@runCatching combined.toString() }
        }
        error((lastModelError ?: arabicProviderError(config.provider, 404, model = tried.firstOrNull())) +
            " جرّبت البدائل (${tried.joinToString("، ")}) وكلها غير متاحة لحسابك؛ اختبر الاتصال من الإعدادات.")
    }

    /**
     * قائمة نماذج المزود الحية حرفياً من API (نهاية /models أو ما يعادلها)،
     * بمفتاح المستخدم المحفوظ؛ OpenRouter عامة بلا مفتاح. عند تعذّر الجلب
     * (لا مفتاح/خطأ) تُرجَع البدائل الموثقة مع [ModelListSource.FALLBACK]
     * ورسالة عربية تشرح السبب — لا تُقدَّم البدائل على أنها القائمة الحية.
     */
    fun listModels(config: ProviderConfig): ModelListResult {
        val key = vault.get(config.provider, config.keyId)?.takeIf(String::isNotBlank)
        if (key == null && !ProviderModelCatalog.publicWithoutKey(config.provider)) {
            return ModelListResult(
                config.provider.fallbackModels, ModelListSource.FALLBACK,
                "لا مفتاح محفوظاً لـ${config.provider.title} بعد؛ هذه نماذج موثقة مقترحة فقط. " +
                    "احفظ المفتاح ثم اضغط «جلب النماذج» للقائمة الحية الكاملة، أو أدخل نموذجاً مخصصاً."
            )
        }
        val (url, headers) = ProviderModelCatalog.endpoint(config.provider, key)
        val response = try {
            transport.execute("GET", url, headers, null)
        } catch (error: Exception) {
            return ModelListResult(config.provider.fallbackModels, ModelListSource.FALLBACK,
                arabicNetworkError(config.provider, error.message) +
                    " تُعرض النماذج الموثقة المقترحة مؤقتاً؛ يمكنك أيضاً إدخال نموذج مخصص.")
        }
        if (response.code !in 200..299) {
            return ModelListResult(config.provider.fallbackModels, ModelListSource.FALLBACK,
                arabicProviderError(config.provider, response.code, response.body) +
                    " تعذّر جلب قائمة النماذج الحية؛ تُعرض النماذج الموثقة المقترحة، أو أدخل نموذجاً مخصصاً.",
                httpCode = response.code)
        }
        val models = ProviderModelCatalog.parse(config.provider, response.body)
        if (models.isEmpty()) {
            return ModelListResult(config.provider.fallbackModels, ModelListSource.FALLBACK,
                "ردّ ${config.provider.title} على طلب النماذج دون قائمة مفهومة؛ تُعرض النماذج الموثقة المقترحة، أو أدخل نموذجاً مخصصاً.",
                httpCode = response.code)
        }
        return ModelListResult(models, ModelListSource.LIVE,
            "قائمة حية من ${config.provider.title}: ${models.size} نموذجاً متاحاً لمفتاحك.",
            httpCode = response.code)
    }

    companion object {
        const val MAX_OUTPUT_TOKENS = 8_192
        /** سقف اختبار الاتصال: صغير لكن يكفي نماذج الاستدلال (gpt-oss) لتردّ نصاً. */
        const val TEST_MAX_TOKENS = 256
        const val MAX_CONTINUATION_ROUNDS = 6
        const val ANTHROPIC_VERSION = "2023-06-01"

        /** Auth headers per protocol. Gemini carries the key in the URL instead. */
        fun authHeaders(provider: AiProvider, key: String): Map<String, String> = when (provider.protocol) {
            AiProtocol.GEMINI_NATIVE -> emptyMap()
            AiProtocol.ANTHROPIC_NATIVE -> mapOf("x-api-key" to key, "anthropic-version" to ANTHROPIC_VERSION)
            AiProtocol.OPENAI_COMPATIBLE -> buildMap {
                put("Authorization", "Bearer $key")
                if (provider == AiProvider.OPENROUTER) {
                    put("HTTP-Referer", "https://github.com/k69437254-creator/Matheus")
                    put("X-OpenRouter-Title", "Matheus Matheux")
                }
            }
        }

        /** (url, jsonBody) for one completion attempt; pure and unit-testable. */
        fun buildRequest(
            provider: AiProvider, model: String, key: String,
            system: String, messages: List<AiChatMessage>,
            maxTokens: Int = MAX_OUTPUT_TOKENS
        ): Pair<String, String> {
            // Never exceed a known model ceiling (guard models: 512).
            val maxTokens = AiModelResolver.clampMaxTokens(provider, model, maxTokens)
            return when (provider.protocol) {
            AiProtocol.GEMINI_NATIVE -> {
                val contents = JSONArray()
                messages.forEach { message ->
                    contents.put(JSONObject()
                        .put("role", if (message.role == "assistant") "model" else "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", message.content))))
                }
                val body = JSONObject().apply {
                    put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                    put("contents", contents)
                    put("generationConfig", JSONObject().put("temperature", 0.4).put("maxOutputTokens", maxTokens))
                }.toString()
                "${provider.baseUrl}/models/$model:generateContent?key=${enc(key)}" to body
            }
            AiProtocol.ANTHROPIC_NATIVE -> {
                val turns = JSONArray()
                // Anthropic requires the first turn to be from the user.
                val normalized = if (messages.first().role == "assistant")
                    listOf(AiChatMessage("user", "(تابع النقاش)")) + messages else messages
                normalized.forEach { message ->
                    turns.put(JSONObject().put("role", message.role).put("content", message.content))
                }
                val body = JSONObject().apply {
                    put("model", model); put("max_tokens", maxTokens); put("temperature", 0.4)
                    put("system", system); put("messages", turns)
                }.toString()
                "${provider.baseUrl}/messages" to body
            }
            AiProtocol.OPENAI_COMPATIBLE -> {
                val turns = JSONArray().put(JSONObject().put("role", "system").put("content", system))
                messages.forEach { message ->
                    turns.put(JSONObject().put("role", message.role).put("content", message.content))
                }
                val body = JSONObject().apply {
                    put("model", model); put("temperature", 0.4)
                    if (provider == AiProvider.XAI) {
                        // xAI: max_tokens مُهمَل (deprecated) لصالح max_completion_tokens
                        // الذي يحدّ الإخراج المرئي فقط (docs.grok.com …/chat-completions).
                        // ولا تُرسَل أبداً presence_penalty/frequency_penalty/stop/logprobs:
                        // غير مدعومة على نماذج Grok الحالية/الاستدلالية وتردّ 400.
                        put("max_completion_tokens", maxTokens)
                    } else put("max_tokens", maxTokens)
                    put("messages", turns)
                }.toString()
                "${provider.baseUrl}/chat/completions" to body
            }
            }
        }

        /** (text, truncatedAtOutputLimit) for one provider response body. */
        fun parseReply(provider: AiProvider, body: String): Pair<String, Boolean> {
            val json = JSONObject(body)
            return when (provider.protocol) {
                AiProtocol.GEMINI_NATIVE -> {
                    val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
                    val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
                    val joined = if (parts == null) "" else
                        (0 until parts.length()).joinToString("") { parts.optJSONObject(it)?.optString("text").orEmpty() }
                    joined to (candidate?.optString("finishReason") == "MAX_TOKENS")
                }
                AiProtocol.ANTHROPIC_NATIVE -> {
                    val blocks = json.optJSONArray("content")
                    val joined = if (blocks == null) "" else (0 until blocks.length())
                        .mapNotNull { blocks.optJSONObject(it) }
                        .filter { it.optString("type") == "text" }
                        .joinToString("") { it.optString("text") }
                    joined to (json.optString("stop_reason") == "max_tokens")
                }
                AiProtocol.OPENAI_COMPATIBLE -> {
                    val choice = json.optJSONArray("choices")?.optJSONObject(0)
                    val message = choice?.optJSONObject("message")
                    // نماذج الاستدلال قد تضع النص في reasoning_content عند فراغ content.
                    val content = message?.optString("content").orEmpty().ifBlank {
                        message?.optString("reasoning_content").orEmpty()
                            .ifBlank { message?.optString("reasoning").orEmpty() }
                    }
                    content to (choice?.optString("finish_reason") == "length")
                }
            }
        }

        fun parseModels(body: String): List<String> = ProviderModelCatalog.parse(null, body)

        private fun enc(value: String) = java.net.URLEncoder.encode(value, "UTF-8")
    }
}

/** مصدر قائمة النماذج المعروضة: حية من API، أو مخزنة مؤقتاً، أو بدائل موثقة. */
enum class ModelListSource { LIVE, CACHE, FALLBACK }

data class ModelListResult(
    val models: List<String>, val source: ModelListSource, val message: String,
    val fetchedAtMillis: Long = System.currentTimeMillis(), val httpCode: Int? = null
) {
    val isLive: Boolean get() = source == ModelListSource.LIVE
}

/**
 * كتالوج نماذج كل مزود من نهايته الرسمية:
 * - Gemini: GET /v1beta/models?key=… (حقل models[]، تُصفّى generateContent فقط).
 * - Anthropic: GET /v1/models بترويستي x-api-key وanthropic-version.
 * - xAI: GET /v1/language-models (نماذج اللغة فقط دون صورة/فيديو، مع aliases).
 * - الباقي OpenAI-compatible: GET {base}/models بـBearer (OpenRouter عامة بلا مفتاح،
 *   وTogether قد تردّ مصفوفة JSON جذرية بدل {"data":[…]}).
 */
object ProviderModelCatalog {
    const val MAX_MODELS = 2_000

    fun publicWithoutKey(provider: AiProvider): Boolean = provider == AiProvider.OPENROUTER

    /** (url, headers) لطلب قائمة النماذج؛ المفتاح لا يظهر إلا حيث يفرضه البروتوكول (Gemini). */
    fun endpoint(provider: AiProvider, key: String?): Pair<String, Map<String, String>> = when (provider) {
        AiProvider.GEMINI ->
            "${provider.baseUrl}/models?pageSize=1000&key=${java.net.URLEncoder.encode(key.orEmpty(), "UTF-8")}" to emptyMap()
        AiProvider.ANTHROPIC ->
            "${provider.baseUrl}/models?limit=1000" to
                mapOf("x-api-key" to key.orEmpty(), "anthropic-version" to AiProviderClient.ANTHROPIC_VERSION)
        AiProvider.XAI ->
            "${provider.baseUrl}/language-models" to mapOf("Authorization" to "Bearer ${key.orEmpty()}")
        AiProvider.OPENROUTER ->
            "${provider.baseUrl}/models" to
                if (key.isNullOrBlank()) emptyMap() else AiProviderClient.authHeaders(provider, key)
        else ->
            "${provider.baseUrl}/models" to mapOf("Authorization" to "Bearer ${key.orEmpty()}")
    }

    /**
     * تحليل قائمة النماذج بكل الصيغ المعروفة دون اقتطاع تعسفي (سقف أمان [MAX_MODELS] فقط):
     * {"data":[{"id":…}]}، {"models":[{"name":"models/…","supportedGenerationMethods":[…]}]}
     * (Gemini)، {"models":[{"id":…,"aliases":[…]}]} (xAI)، أو مصفوفة جذرية (Together).
     */
    fun parse(provider: AiProvider?, body: String): List<String> = runCatching {
        val trimmed = body.trim()
        val array: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            else -> JSONObject(trimmed).let { it.optJSONArray("data") ?: it.optJSONArray("models") ?: JSONArray() }
        }
        val ids = LinkedHashSet<String>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            // Gemini: نماذج التضمين/الصور لا تصلح للمحادثة؛ أبقِ generateContent فقط إن ذُكرت الطرق.
            val methods = item.optJSONArray("supportedGenerationMethods")
            if (methods != null && (0 until methods.length()).none { methods.optString(it) == "generateContent" }) continue
            val id = item.optString("id").takeIf(String::isNotBlank)
                ?: item.optString("name").removePrefix("models/").takeIf(String::isNotBlank)
            if (id != null) ids += id.trim()
            // xAI aliases أسماء قابلة للإرسال أيضاً (مثل grok-4.3-latest).
            item.optJSONArray("aliases")?.let { aliases ->
                for (i in 0 until aliases.length()) aliases.optString(i).takeIf(String::isNotBlank)?.let { ids += it.trim() }
            }
            if (ids.size >= MAX_MODELS) break
        }
        ids.take(MAX_MODELS)
    }.getOrDefault(emptyList())

    /** بحث فوري في القائمة: كل كلمات الاستعلام يجب أن تظهر في اسم النموذج (غير حساس لحالة الأحرف). */
    fun filter(models: List<String>, query: String): List<String> {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter(String::isNotBlank)
        if (terms.isEmpty()) return models
        return models.filter { model -> val lower = model.lowercase(); terms.all { it in lower } }
    }

    /** بحث في المزودين أنفسهم لصفحة الإعدادات (بالاسم أو المعرّف). */
    fun filterProviders(query: String): List<AiProvider> {
        val q = query.trim().lowercase()
        if (q.isBlank()) return AiProvider.values().toList()
        return AiProvider.values().filter { q in it.title.lowercase() || q in it.name.lowercase() }
    }
}

/**
 * تخزين مؤقت لقوائم النماذج الحية (دون أي مفتاح) حتى تظهر فوراً عند فتح
 * الإعدادات؛ تُحدَّث عند الطلب أو عند قدمها عن [TTL_MILLIS].
 */
class ProviderModelCacheStore(context: Context) {
    private val prefs = context.getSharedPreferences("matheux_provider_models", Context.MODE_PRIVATE)

    fun save(provider: AiProvider, result: ModelListResult) {
        if (!result.isLive || result.models.isEmpty()) return
        val value = JSONObject()
            .put("fetchedAtMillis", result.fetchedAtMillis)
            .put("models", JSONArray(result.models))
            .toString()
        prefs.edit().putString(provider.name, value).commit()
    }

    fun load(provider: AiProvider): ModelListResult? =
        prefs.getString(provider.name, null)?.let { raw ->
            runCatching {
                val json = JSONObject(raw)
                val array = json.getJSONArray("models")
                val models = (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
                if (models.isEmpty()) null else ModelListResult(
                    models, ModelListSource.CACHE,
                    "قائمة مخزنة مؤقتاً من آخر جلب حي (${models.size} نموذجاً)؛ اضغط «تحديث» لجلب الأحدث.",
                    fetchedAtMillis = json.optLong("fetchedAtMillis")
                )
            }.getOrNull()
        }

    fun isStale(provider: AiProvider, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val cached = load(provider) ?: return true
        return nowMillis - cached.fetchedAtMillis > TTL_MILLIS
    }

    companion object { const val TTL_MILLIS: Long = 24 * 60 * 60 * 1000L }
}
