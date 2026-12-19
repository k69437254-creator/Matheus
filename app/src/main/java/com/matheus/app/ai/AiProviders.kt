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
    GROQ("Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
    ANTHROPIC("Anthropic Claude", "https://api.anthropic.com/v1", "claude-sonnet-4-5", false, AiProtocol.ANTHROPIC_NATIVE),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com", "deepseek-chat"),
    XAI("xAI Grok", "https://api.x.ai/v1", "grok-4"),
    MISTRAL("Mistral AI", "https://api.mistral.ai/v1", "mistral-large-latest"),
    TOGETHER("Together AI", "https://api.together.xyz/v1", "meta-llama/Llama-3.3-70B-Instruct-Turbo"),
    NVIDIA_NIM("NVIDIA NIM", "https://integrate.api.nvidia.com/v1", "meta/llama-3.3-70b-instruct"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini"),
    SAMBANOVA("SambaNova", "https://api.sambanova.ai/v1", "gpt-oss-120b")
}

/** نماذج بديلة تُجرَّب تلقائياً عند 404 (نموذج غير متاح لحساب المستخدم). */
val AiProvider.fallbackModels: List<String> get() = when (this) {
    AiProvider.GEMINI -> listOf("gemini-3.5-flash-lite", "gemini-3.5-flash", "gemini-2.0-flash")
    AiProvider.GROQ -> listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant")
    AiProvider.OPENAI -> listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini")
    AiProvider.ANTHROPIC -> listOf("claude-sonnet-4-5", "claude-haiku-4-5", "claude-3-5-haiku-latest")
    AiProvider.DEEPSEEK -> listOf("deepseek-chat", "deepseek-reasoner")
    AiProvider.XAI -> listOf("grok-4", "grok-3", "grok-3-mini")
    AiProvider.MISTRAL -> listOf("mistral-large-latest", "mistral-medium-latest", "mistral-small-latest")
    AiProvider.TOGETHER -> listOf("meta-llama/Llama-3.3-70B-Instruct-Turbo", "meta-llama/Meta-Llama-3.1-8B-Instruct-Turbo")
    AiProvider.NVIDIA_NIM -> listOf("meta/llama-3.3-70b-instruct", "meta/llama-3.1-8b-instruct")
    AiProvider.OPENROUTER -> listOf("openai/gpt-4o-mini", "meta-llama/llama-3.3-70b-instruct")
    AiProvider.SAMBANOVA -> listOf("gpt-oss-120b", "Meta-Llama-3.3-70B-Instruct")
}

/** استبدال النماذج المعروفة بأنها لم تعد متاحة، وتطبيع بادئة models/. */
object AiModelResolver {
    private val deprecated = mapOf(
        AiProvider.GEMINI to setOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-1.5-flash", "gemini-1.5-pro", "gemini-pro")
    )
    fun resolve(provider: AiProvider, saved: String?): String {
        val clean = saved?.trim()?.removePrefix("models/")?.takeIf(String::isNotBlank) ?: return provider.defaultModel
        return if (clean.lowercase() in deprecated[provider].orEmpty()) provider.defaultModel else clean
    }
    /** ترتيب المحاولة: النموذج المحلول ثم البدائل دون تكرار. */
    fun attemptOrder(provider: AiProvider, saved: String?): List<String> =
        (listOf(resolve(provider, saved)) + provider.fallbackModels).distinct()
}

/** رسالة عربية قصيرة بدل JSON الخام من المزود. */
fun arabicProviderError(provider: AiProvider, code: Int): String = when (code) {
    400 -> "طلب غير صالح إلى ${provider.title} (400)؛ تحقق من النموذج المختار في الإعدادات."
    401, 403 -> "مفتاح ${provider.title} مرفوض ($code)؛ تحقق من المفتاح المحفوظ في الإعدادات."
    404 -> "النموذج غير متاح لدى ${provider.title} (404)؛ جرّبت البدائل المتاحة ولم تنجح، غيّر النموذج من الإعدادات."
    429 -> "تجاوزت حد طلبات ${provider.title} (429)؛ انتظر قليلاً ثم أعد المحاولة."
    in 500..599 -> "خادم ${provider.title} غير متاح مؤقتاً ($code)؛ أعد المحاولة لاحقاً."
    else -> "تعذّر الاتصال بـ${provider.title} (HTTP $code)."
}

data class ProviderConfig(val provider: AiProvider, val model: String, val keyId: String = "default", val enabled: Boolean = true)
data class ProviderConnection(val ok: Boolean, val message: String, val models: List<String> = emptyList())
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

    fun test(config: ProviderConfig): ProviderConnection = runCatching {
        val key = vault.get(config.provider, config.keyId)?.takeIf(String::isNotBlank)
            ?: return ProviderConnection(false, missingKeyMessage(config.provider))
        val url = when (config.provider.protocol) {
            AiProtocol.GEMINI_NATIVE -> "${config.provider.baseUrl}/models?key=${enc(key)}"
            else -> "${config.provider.baseUrl}/models"
        }
        val response = transport.execute("GET", url, authHeaders(config.provider, key), null)
        if (response.code !in 200..299) ProviderConnection(false, arabicProviderError(config.provider, response.code))
        else ProviderConnection(true, "الاتصال ناجح؛ تم التحقق من endpoint", parseModels(response.body))
    }.getOrElse { ProviderConnection(false, "فشل الاتصال: ${it.message ?: it.javaClass.simpleName}") }

    fun complete(config: ProviderConfig, system: String, user: String, onModelUsed: (String) -> Unit = {}): Result<String> =
        completeChat(config, system, listOf(AiChatMessage("user", user)), onModelUsed)

    /**
     * Multi-turn completion for every provider. Long answers are continued
     * automatically instead of being cut off: when the provider stops at its
     * output limit we ask it to continue exactly where it stopped and
     * concatenate every part in full.
     */
    fun completeChat(
        config: ProviderConfig, system: String, messages: List<AiChatMessage>,
        onModelUsed: (String) -> Unit = {}
    ): Result<String> = runCatching {
        require(messages.isNotEmpty() && messages.any { it.role == "user" }) { "لا توجد رسالة مستخدم" }
        val key = vault.get(config.provider, config.keyId)?.takeIf(String::isNotBlank)
            ?: error(missingKeyMessage(config.provider))
        var lastCode = 0
        for (model in AiModelResolver.attemptOrder(config.provider, config.model)) {
            val combined = StringBuilder()
            var turns = messages
            var modelFailed404 = false
            for (round in 0 until MAX_CONTINUATION_ROUNDS) {
                val (url, body) = buildRequest(config.provider, model, key, system, turns)
                val response = transport.execute("POST", url, authHeaders(config.provider, key), body)
                if (response.code == 404 && combined.isEmpty()) { lastCode = 404; modelFailed404 = true; break }
                require(response.code in 200..299) { arabicProviderError(config.provider, response.code) }
                val (text, truncated) = parseReply(config.provider, response.body)
                if (text.isBlank() && combined.isEmpty()) error("استجابة ${config.provider.title} بلا نص")
                combined.append(text)
                if (!truncated) break
                turns = messages + AiChatMessage("assistant", combined.toString()) +
                    AiChatMessage("user", "[تابِع إجابتك السابقة من حيث توقفت تماماً دون إعادة أي جزء ودون مقدمة جديدة.]")
            }
            if (modelFailed404) continue
            if (combined.isNotBlank()) { onModelUsed(model); return@runCatching combined.toString() }
        }
        error(arabicProviderError(config.provider, if (lastCode == 404) 404 else 0))
    }

    companion object {
        const val MAX_OUTPUT_TOKENS = 8_192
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
            system: String, messages: List<AiChatMessage>
        ): Pair<String, String> = when (provider.protocol) {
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
                    put("generationConfig", JSONObject().put("temperature", 0.4).put("maxOutputTokens", MAX_OUTPUT_TOKENS))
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
                    put("model", model); put("max_tokens", MAX_OUTPUT_TOKENS); put("temperature", 0.4)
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
                    put("model", model); put("temperature", 0.4); put("max_tokens", MAX_OUTPUT_TOKENS)
                    put("messages", turns)
                }.toString()
                "${provider.baseUrl}/chat/completions" to body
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
                    val content = choice?.optJSONObject("message")?.optString("content").orEmpty()
                    content to (choice?.optString("finish_reason") == "length")
                }
            }
        }

        fun parseModels(body: String): List<String> = runCatching {
            val root = JSONObject(body)
            val array = root.optJSONArray("data") ?: root.optJSONArray("models") ?: JSONArray()
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                item.optString("id").takeIf(String::isNotBlank)
                    ?: item.optString("name").removePrefix("models/").takeIf(String::isNotBlank)
            }.take(100)
        }.getOrDefault(emptyList())

        private fun enc(value: String) = java.net.URLEncoder.encode(value, "UTF-8")
    }
}
