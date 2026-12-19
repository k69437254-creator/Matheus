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

/** Provider metadata is intentionally separate from credentials; no key is bundled in the APK. */
enum class AiProvider(val title: String, val baseUrl: String, val defaultModel: String, val nativeGemini: Boolean = false) {
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-3.5-flash-lite", true),
    GROQ("Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
    NVIDIA_NIM("NVIDIA NIM", "https://integrate.api.nvidia.com/v1", "meta/llama-3.3-70b-instruct"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini"),
    SAMBANOVA("SambaNova", "https://api.sambanova.ai/v1", "gpt-oss-120b")
}

/** نماذج بديلة تُجرَّب تلقائياً عند 404 (نموذج غير متاح لحساب المستخدم). */
val AiProvider.fallbackModels: List<String> get() = when (this) {
    AiProvider.GEMINI -> listOf("gemini-3.5-flash-lite", "gemini-3.5-flash", "gemini-2.0-flash")
    AiProvider.GROQ -> listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant")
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

class ApiKeyVault(context: Context) {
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
    fun get(provider: AiProvider, id: String = "default"): String? = prefs.getString("${provider.name}:$id", null)?.let { encoded ->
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

class AiProviderClient(private val vault: ApiKeyVault) {
    fun test(config: ProviderConfig): ProviderConnection = runCatching {
        val key = vault.get(config.provider, config.keyId) ?: return ProviderConnection(false, "لم يُحفظ مفتاح لهذا المزود")
        val url = if (config.provider.nativeGemini) "${config.provider.baseUrl}/models?key=${enc(key)}" else "${config.provider.baseUrl}/models"
        val response = request("GET", url, key, null)
        if (response.code !in 200..299) ProviderConnection(false, arabicProviderError(config.provider, response.code))
        else ProviderConnection(true, "الاتصال ناجح؛ تم التحقق من endpoint", parseModels(response.body))
    }.getOrElse { ProviderConnection(false, "فشل الاتصال: ${it.message ?: it.javaClass.simpleName}") }

    fun complete(config: ProviderConfig, system: String, user: String, onModelUsed: (String) -> Unit = {}): Result<String> = runCatching {
        val key = vault.get(config.provider, config.keyId) ?: error("لم يُحفظ مفتاح للمزود المحدد")
        var lastCode = 0
        for (model in AiModelResolver.attemptOrder(config.provider, config.model)) {
            // Long answers are continued automatically instead of being cut off:
            // when the provider stops at its output limit we ask it to continue
            // exactly where it stopped and concatenate every part in full.
            val combined = StringBuilder()
            var prompt = user
            var modelFailed404 = false
            for (round in 0 until MAX_CONTINUATION_ROUNDS) {
                val body = if (config.provider.nativeGemini) JSONObject().apply {
                    put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                    put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                    put("generationConfig", JSONObject().put("temperature", 0.4).put("maxOutputTokens", MAX_OUTPUT_TOKENS))
                }.toString() else JSONObject().apply {
                    put("model", model); put("temperature", 0.4); put("max_tokens", MAX_OUTPUT_TOKENS)
                    put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", system)).put(JSONObject().put("role", "user").put("content", prompt)))
                }.toString()
                val url = if (config.provider.nativeGemini) "${config.provider.baseUrl}/models/$model:generateContent?key=${enc(key)}" else "${config.provider.baseUrl}/chat/completions"
                val response = request("POST", url, key, body)
                if (response.code == 404 && combined.isEmpty()) { lastCode = 404; modelFailed404 = true; break }
                require(response.code in 200..299) { arabicProviderError(config.provider, response.code) }
                val json = JSONObject(response.body)
                val (text, truncated) = if (config.provider.nativeGemini) {
                    val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
                    val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
                    val joined = if (parts == null) "" else (0 until parts.length()).joinToString("") { parts.optJSONObject(it)?.optString("text").orEmpty() }
                    joined to (candidate?.optString("finishReason") == "MAX_TOKENS")
                } else {
                    val choice = json.optJSONArray("choices")?.optJSONObject(0)
                    val content = choice?.optJSONObject("message")?.optString("content").orEmpty()
                    content to (choice?.optString("finish_reason") == "length")
                }
                if (text.isBlank() && combined.isEmpty()) error("استجابة ${config.provider.title} بلا نص")
                combined.append(text)
                if (!truncated) break
                prompt = user + "\n\n[تابِع إجابتك السابقة من حيث توقفت تماماً دون إعادة أي جزء ودون مقدمة جديدة. آخر ما كتبتَه:\n" +
                    combined.takeLast(2_000) + "\n]"
            }
            if (modelFailed404) continue
            if (combined.isNotBlank()) { onModelUsed(model); return@runCatching combined.toString() }
        }
        error(arabicProviderError(config.provider, if (lastCode == 404) 404 else 0))
    }

    companion object {
        const val MAX_OUTPUT_TOKENS = 8_192
        const val MAX_CONTINUATION_ROUNDS = 6
    }

    private data class Response(val code: Int, val body: String)
    private fun request(method: String, rawUrl: String, key: String, body: String?): Response {
        val connection = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 12_000; readTimeout = 30_000; useCaches = false
            setRequestProperty("Accept", "application/json")
            if (!rawUrl.contains("key=")) setRequestProperty("Authorization", "Bearer $key")
            if (body != null) { doOutput = true; setRequestProperty("Content-Type", "application/json") }
            if (rawUrl.contains("openrouter.ai")) { setRequestProperty("HTTP-Referer", "https://github.com/k69437254-creator/Matheus"); setRequestProperty("X-OpenRouter-Title", "Matheus Matheux") }
        }
        return try { if (body != null) connection.outputStream.use { it.write(body.toByteArray()) }; Response(connection.responseCode, (if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()) } finally { connection.disconnect() }
    }
    private fun parseModels(body: String): List<String> = runCatching { val a = JSONObject(body).optJSONArray("data") ?: JSONObject(body).optJSONArray("models") ?: JSONArray(); (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) }.take(100) }.getOrDefault(emptyList())
    private fun enc(value: String) = java.net.URLEncoder.encode(value, "UTF-8")
}
