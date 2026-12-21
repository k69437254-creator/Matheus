package com.matheus.app.ai.workshop

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ApiKeySource
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.ProviderConfig
import com.matheus.app.ai.ProviderErrorKind
import com.matheus.app.ai.ProviderReadinessStore

/**
 * Smart key intake (batch item 11): Aram pastes ONE key; the app
 * recognizes its provider from the key format, verifies it with a
 * light official test, tries candidate models, picks the best working
 * model, and saves the key encrypted only after success. The key is
 * never displayed, logged, or saved on failure.
 */
object SmartKeyIntake {

    data class Candidate(val provider: AiProvider, val reasonAr: String)

    /**
     * Structured result of a probe+install (bulk intake item 6 and
     * per-agent key item 3 report per key from this). Never carries
     * any part of the key itself.
     */
    data class Outcome(
        val ok: Boolean,
        val provider: AiProvider?,
        val messageAr: String,
        val savedKeyId: String? = null,
        val modelUsed: String? = null,
        val errorKind: ProviderErrorKind? = null,
        /** True when the key was already saved (bulk intake skips re-testing). */
        val alreadySaved: Boolean = false
    )

    /** Provider candidates ordered by format confidence. Pure. */
    fun detect(rawKey: String): List<Candidate> {
        val key = rawKey.trim()
        if (key.length < 12) return emptyList()
        val out = mutableListOf<Candidate>()
        fun add(p: AiProvider, r: String) {
            if (out.none { it.provider == p }) out += Candidate(p, r)
        }
        when {
            key.startsWith("AIza") ->
                add(AiProvider.GEMINI, "صيغة مفاتيح Google AI (AIza…)")
            key.startsWith("sk-ant-") ->
                add(AiProvider.ANTHROPIC, "صيغة مفاتيح Anthropic (sk-ant-…)")
            key.startsWith("sk-or-") ->
                add(AiProvider.OPENROUTER, "صيغة مفاتيح OpenRouter (sk-or-…)")
            key.startsWith("gsk_") ->
                add(AiProvider.GROQ, "صيغة مفاتيح Groq (gsk_…)")
            key.startsWith("xai-") ->
                add(AiProvider.XAI, "صيغة مفاتيح xAI (xai-…)")
            key.startsWith("nvapi-") ->
                add(AiProvider.NVIDIA_NIM, "صيغة مفاتيح NVIDIA (nvapi-…)")
            key.startsWith("sk-") -> {
                add(AiProvider.OPENAI, "صيغة sk-… الشائعة لدى OpenAI")
                add(AiProvider.DEEPSEEK, "صيغة sk-… يستخدمها DeepSeek أيضاً")
                add(AiProvider.TOGETHER, "صيغة sk-… قد تكون Together")
            }
        }
        // Ambiguous formats (Mistral/SambaNova plain tokens): try the
        // remaining providers as low-confidence candidates, light test
        // first, never a flood.
        AiProvider.values().forEach { provider ->
            add(provider, "احتمال إضافي يُتحقق منه بطلب خفيف رسمي")
        }
        return out
    }

    /**
     * Probe candidates (format-matched first; ambiguous ones only when
     * nothing matched), install on first real success. Returns an
     * Arabic report; never includes the key.
     */
    fun probeAndInstall(
        rawKey: String,
        vault: ApiKeyVault,
        settings: MatheuxSettingsStore,
        readiness: ProviderReadinessStore,
        pool: KeyPoolStore? = null,
        clientFactory: (ApiKeySource) -> AiProviderClient = { AiProviderClient(it) }
    ): String = probeAndInstallStructured(
        rawKey, vault, settings, readiness, pool, clientFactory
    ).messageAr

    /**
     * Item 3: add a key from one agent's own settings. The key is
     * probed ONLY against that agent's provider and, on real success,
     * joins that provider's pool (or becomes its primary) and
     * activates immediately. A key belonging to another provider is
     * reported honestly and saved nowhere.
     */
    fun probeAndInstallForAgent(
        rawKey: String,
        agentId: String,
        vault: ApiKeyVault,
        settings: MatheuxSettingsStore,
        readiness: ProviderReadinessStore,
        pool: KeyPoolStore? = null,
        clientFactory: (ApiKeySource) -> AiProviderClient = { AiProviderClient(it) }
    ): Outcome {
        val agent = WorkshopAgents.byId(agentId)
            ?: return Outcome(false, null, "وكيل غير معروف: $agentId؛ لم يُحفظ شيء.")
        val outcome = probeAndInstallStructured(
            rawKey, vault, settings, readiness, pool, clientFactory,
            onlyProvider = agent.provider
        )
        return if (outcome.ok) outcome.copy(
            messageAr = outcome.messageAr +
                " فُعّل ${agent.arabicName.ifBlank { agent.displayName }} فوراً بمفتاح ${agent.provider.title} هذا."
        ) else outcome
    }

    fun probeAndInstallStructured(
        rawKey: String,
        vault: ApiKeyVault,
        settings: MatheuxSettingsStore,
        readiness: ProviderReadinessStore,
        pool: KeyPoolStore? = null,
        clientFactory: (ApiKeySource) -> AiProviderClient = { AiProviderClient(it) },
        onlyProvider: AiProvider? = null
    ): Outcome {
        val key = rawKey.trim()
        if (key.length < 12) return Outcome(
            false, onlyProvider, "المفتاح قصير جداً؛ الصق المفتاح كاملاً."
        )
        val candidates = detect(key)
        val formatMatched = candidates.takeWhile {
            !it.reasonAr.startsWith("احتمال إضافي")
        }
        val toTry = when {
            onlyProvider != null -> listOf(
                Candidate(onlyProvider, "مزود الوكيل المختار ${onlyProvider.title}")
            )
            formatMatched.isNotEmpty() -> formatMatched
            else -> candidates
        }
        val attempts = mutableListOf<String>()
        for (candidate in toTry) {
            val provider = candidate.provider
            val tempSource = ApiKeySource { p, _ -> if (p == provider) key else null }
            val client = clientFactory(tempSource)
            val model = settings.model(provider)
            val result = runCatching {
                client.test(ProviderConfig(provider, model, "default"))
            }.getOrNull() ?: continue
            if (result.ok) {
                val bestModel = result.modelUsed ?: model
                // Live model list for full coverage; best working stays.
                val live = runCatching {
                    client.listModels(ProviderConfig(provider, bestModel, "default"))
                }.getOrNull()
                // Multi-key pool: if a primary key already exists,
                // the new key joins the pool (rotation/failover)
                // instead of overwriting it.
                val primaryId = settings.keyId(provider)
                val primaryExists = vault.has(provider, primaryId)
                val savedKeyId = if (primaryExists && pool != null) {
                    val entry = pool.add(provider, "")
                    vault.put(provider, entry.keyId, key)
                    entry.keyId
                } else {
                    vault.put(provider, primaryId, key)
                    primaryId
                }
                settings.select(provider, bestModel, primaryId)
                readiness.record(
                    ProviderConfig(provider, bestModel, savedKeyId),
                    key, result
                )
                settings.setConnection(provider, result.message)
                val liveNote = if (live?.isLive == true)
                    " القائمة الحية: ${live.models.size} نموذجاً متاحاً لمفتاحك، " +
                        "وكلها قابلة للاختيار من بطاقة المزود (مع نموذج مخصص)."
                else " (تعذّر جلب القائمة الحية الآن؛ النماذج الموثقة معروضة في البطاقة.)"
                return Outcome(
                    ok = true,
                    provider = provider,
                    messageAr = "✓ تعرّف التطبيق على المفتاح: ${provider.title} " +
                        "(${candidate.reasonAr}). ${result.message} " +
                        "حُفظ المفتاح مشفراً" + (if (savedKeyId != primaryId) " في مجمّع مفاتيح ${provider.title} للتدوير والتجاوز التلقائي" else "") + " وفُعّل وكيل ${provider.title}، " +
                        "وسيشارك بقية الوكلاء هذا المفتاح بعدالة إن لم تكن لديهم مفاتيح." +
                        liveNote,
                    savedKeyId = savedKeyId,
                    modelUsed = bestModel
                )
            }
            attempts += "${provider.title}: ${classifyAr(result.errorKind)}"
            // A format-matched key that is rate-limited/billing still
            // belongs to that provider: save nothing, report honestly.
            if ((formatMatched.isNotEmpty() || onlyProvider != null) &&
                result.errorKind in listOf(
                    ProviderErrorKind.RATE_LIMITED, ProviderErrorKind.INSUFFICIENT_CREDIT
                )
            ) {
                return Outcome(
                    ok = false,
                    provider = provider,
                    messageAr = "المفتاح يبدو لمزود ${provider.title} (${candidate.reasonAr}) " +
                        "لكن التحقق لم ينجح: ${result.message} " +
                        "لم يُحفظ شيء؛ عالج الرصيد/الحد ثم الصقه مجدداً.",
                    errorKind = result.errorKind
                )
            }
        }
        return Outcome(
            ok = false,
            provider = onlyProvider ?: formatMatched.firstOrNull()?.provider,
            messageAr = if (onlyProvider != null) {
                "لم يعمل المفتاح مع مزود الوكيل المختار ${onlyProvider.title}، ولم يُحفظ. " +
                    "النتائج: ${attempts.joinToString("؛ ")}. " +
                    "إن كان المفتاح لمزود آخر فالصقه في «إضافة مفتاح ذكية» العامة ليتعرّف عليه."
            } else {
                "لم يعمل المفتاح مع أي مزود مرشح، ولم يُحفظ. النتائج: " +
                    attempts.joinToString("؛ ") +
                    ". تأكد من نسخ المفتاح كاملاً وأنه مفتاح API رسمي فعّال."
            }
        )
    }

    fun classifyAr(kind: ProviderErrorKind?): String = when (kind) {
        ProviderErrorKind.INVALID_KEY -> "مفتاح غير صالح لهذا المزود"
        ProviderErrorKind.RATE_LIMITED -> "حد معدل/حصة"
        ProviderErrorKind.INSUFFICIENT_CREDIT -> "رصيد/فوترة"
        ProviderErrorKind.MODEL_NOT_FOUND -> "نموذج غير متاح"
        ProviderErrorKind.NETWORK -> "شبكة"
        ProviderErrorKind.BAD_REQUEST -> "طلب مرفوض"
        ProviderErrorKind.SERVER -> "خطأ خادم المزود"
        ProviderErrorKind.UNKNOWN, null -> "رفض المزود"
    }
}
