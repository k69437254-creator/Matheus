package com.matheus.app.ai.workshop

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.ProviderReadinessStore

/**
 * لصق مفاتيح كثيرة دفعة واحدة (بند 6): آرام يلصق أكثر من 10 مفاتيح
 * في رسالة/حقل واحد فوضوي، فيستخرجها التطبيق كلها، يتعرّف على مزوّد
 * كلٍّ، يزيل المكرر، يختبر كل مفتاح رسمياً واحداً واحداً (تسلسلياً
 * حتى لا يُغرق المزودين)، يدمج الناجح في مجمّعات المفاتيح القائمة
 * فيتوزع بعدالة على الوكلاء عبر KeyPoolSlots/KeyShareScheduler
 * الحاليين، وينقّي النص المعروض من المفاتيح. التقرير لكل مفتاح:
 * مزوّد/حالة فقط — لا يُعرض أي جزء من أي مفتاح أبداً.
 *
 * خطاف الورشة (ملفات الورشة لمسارات متوازية، لا تُعدَّل هنا):
 * قبل حفظ/عرض رسالة آرام في الورشة، على Dispatchers.IO:
 *   val bulk = BulkKeyIntake.handleWorkshopMessage(text, vault, settings, readiness, pool)
 *   val shownText = bulk.cleanText   // بدل النص الخام دائماً
 *   if (bulk.handled) اعرض bulk.reportAr كرسالة نظام/وكيل
 * [BulkKeyIntake.handleWorkshopMessage] دالة نقية الاستدعاء بهذا
 * المعنى: لا تعتمد على واجهة الورشة، وتعيد النص المنقّى والتقرير.
 */

enum class BulkExtractMode {
    /** حقل إعدادات مخصص للمفاتيح: تُقبل أيضاً الرموز العارية في أسطر مستقلة. */
    SETTINGS_FIELD,
    /** رسالة محادثة: مفاتيح ذات بادئة مميزة أو إسنادات KEY= فقط، حتى لا تلتقط كلاماً عادياً. */
    CHAT_MESSAGE
}

data class BulkExtraction(
    /** مفاتيح فريدة بترتيب ظهورها، بسقف [BulkKeyExtractor.MAX_KEYS]. */
    val keys: List<String>,
    val duplicateCount: Int,
    /** مفاتيح فريدة فوق السقف لم تُعالج. */
    val overflowCount: Int,
    /** مفاتيح معروفة الصيغة لمزوّدين غير مدعومين (تُبلَّغ ولا تُحفظ). */
    val unsupportedCount: Int
)

object BulkKeyExtractor {
    const val MAX_KEYS = 50

    // بادئات مميزة لمزوّدي التطبيق؛ الأطول أولاً حتى لا تبتلع sk- العامة غيرها.
    private val prefixed = Regex(
        """(?<![A-Za-z0-9_\-])(sk-ant-|sk-or-|sk-proj-|sk-svcacct-|gsk_|nvapi-|xai-|AIza|AQ\.|sk-)[A-Za-z0-9_\-\.]{10,}"""
    )
    private val unsupported = Regex(
        """(?<![A-Za-z0-9_\-])(hf_|csk-|pplx-|r8_|ghp_|github_pat_)[A-Za-z0-9_\-]{10,}"""
    )
    private val assignment = Regex(
        """(?i)(?:api[_-]?key|access[_-]?token|token|secret|key)\s*[:=]\s*["'`]?([A-Za-z0-9_\-\.]{16,})"""
    )
    private val bareToken = Regex("""^[A-Za-z0-9_\-\.]{20,}$""")
    private val uuid = Regex(
        """(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"""
    )

    private fun normalize(candidate: String): String =
        candidate.trim().trim('"', '\'', '`', ',', ';', '(', ')', '[', ']', '<', '>')
            .trimEnd('.')

    private fun plausibleBare(token: String): Boolean {
        if (uuid.matches(token)) return true
        if (token.length == 64 && token.all { it in "0123456789abcdefABCDEF" }) return true
        // رمز عارٍ مقنع: حروف وأرقام معاً، بلا مسافات، وليس رابطاً/بريداً/كلمة.
        return token.any { it.isDigit() } && token.any { it.isLetter() } &&
            !token.contains("..")
    }

    /**
     * استخراج كل المفاتيح من نص فوضوي: أسطر، فواصل، اقتباسات،
     * Bearer، إسنادات KEY=، نص عربي حولها. نقي وقابل للاختبار.
     */
    fun extract(text: String, mode: BulkExtractMode): BulkExtraction {
        val found = mutableListOf<String>()
        fun offer(raw: String) {
            val key = normalize(raw)
            // رموز مزوّدين غير مدعومين تُعدّ وتُبلَّغ، لا تدخل قائمة المعالجة.
            if (key.length >= 16 && !unsupported.matches(key)) found += key
        }
        prefixed.findAll(text).forEach { offer(it.value) }
        assignment.findAll(text).forEach { match ->
            // قيمة الإسناد قد تكون مفتاحاً ذا بادئة التُقط أصلاً؛ التكرار يُزال لاحقاً.
            offer(match.groupValues[1])
        }
        if (mode == BulkExtractMode.SETTINGS_FIELD) {
            text.split(Regex("""[\s,;|]+""")).forEach { piece ->
                val token = normalize(piece.removePrefix("Bearer").trim())
                if (bareToken.matches(token) && plausibleBare(token)) offer(token)
            }
        }
        val unsupportedCount = unsupported.findAll(text)
            .map { normalize(it.value) }.distinct().count()
        val unique = found.distinct()
        return BulkExtraction(
            keys = unique.take(MAX_KEYS),
            duplicateCount = found.size - unique.size,
            overflowCount = (unique.size - MAX_KEYS).coerceAtLeast(0),
            unsupportedCount = unsupportedCount
        )
    }

    /**
     * تنقية نص من كل المفاتيح المستخرجة وأي سلسلة تشبه مفتاحاً،
     * ليُعرض/يُحفظ بدل النص الخام. لا يبقى أي جزء من مفتاح.
     */
    fun redact(text: String, knownKeys: Collection<String> = emptyList()): String {
        var out = text
        knownKeys.filter { it.length >= 8 }
            .sortedByDescending { it.length }
            .forEach { out = out.replace(it, "[مفتاح محجوب]") }
        out = out.replace(prefixed, "[مفتاح محجوب]")
        out = out.replace(unsupported, "[رمز محجوب]")
        out = out.replace(Regex("""(?i)bearer\s+\S+"""), "Bearer [محجوب]")
        out = out.replace(assignment) { match ->
            match.value.substringBefore(match.groupValues[1]) + "[مفتاح محجوب]"
        }
        return out
    }

    /** هل يحمل النص مفاتيح تستحق المعالجة/التنقية في المحادثة؟ */
    fun looksLikeKeys(text: String): Boolean =
        extract(text, BulkExtractMode.CHAT_MESSAGE).keys.isNotEmpty() ||
            unsupported.containsMatchIn(text)
}

data class BulkKeyLine(
    val index: Int,
    val provider: AiProvider?,
    val ok: Boolean,
    val alreadySaved: Boolean,
    val statusAr: String
)

data class BulkKeyReport(
    val lines: List<BulkKeyLine>,
    val duplicateCount: Int,
    val overflowCount: Int,
    val unsupportedCount: Int,
    /** عدد المفاتيح الناجحة/الموجودة لكل مزوّد بعد الدمج. */
    val installedByProvider: Map<AiProvider, Int>,
    val cleanText: String
) {
    val handled: Boolean get() = lines.isNotEmpty() || unsupportedCount > 0
    val successCount: Int get() = lines.count { it.ok }

    /** تقرير عربي لكل مفتاح: مزوّد/حالة فقط، بلا أي جزء من مفتاح. */
    fun reportAr(): String = buildString {
        if (lines.isEmpty() && unsupportedCount == 0) {
            append("لم أجد مفاتيح API في النص الملصوق؛ لم يُحفظ شيء.")
            return@buildString
        }
        appendLine(
            "🔑 عالجت ${lines.size} مفتاحاً: نجح/موجود $successCount، " +
                "وفشل ${lines.size - successCount} (لم يُحفظ الفاشل)."
        )
        lines.forEach { line ->
            appendLine(
                "${line.index}. ${line.provider?.title ?: "مزود غير معروف"} — ${line.statusAr}"
            )
        }
        if (duplicateCount > 0) appendLine("أزلت $duplicateCount نسخة مكررة قبل الاختبار.")
        if (unsupportedCount > 0) appendLine(
            "$unsupportedCount رمزاً بصيغة مزوّد غير مدعوم في مزوّدي التطبيق " +
                "(مثل Hugging Face/GitHub PAT)؛ لم يُحفظ هنا — رموز GitHub مكانها موصّل GitHub في الإعدادات."
        )
        if (overflowCount > 0) appendLine(
            "تجاوز النص سقف ${BulkKeyExtractor.MAX_KEYS} مفتاحاً في الدفعة؛ " +
                "$overflowCount مفتاحاً إضافياً لم يُعالج — الصقه في دفعة ثانية."
        )
        if (installedByProvider.isNotEmpty()) {
            appendLine(
                "التوزيع على المجمّعات: " + installedByProvider.entries
                    .joinToString("، ") { "${it.key.title}: ${it.value}" } +
                    ". تُدوَّر المفاتيح بعدالة على الوكلاء الأحد عشر " +
                    "(مفتاح الوكيل نفسه أولاً، والاستعارة العادلة عند غيابه/حدّه، " +
                    "وتجاوز تلقائي عند 429/نفاد رصيد)."
            )
        }
        append("نُقّي النص المعروض من المفاتيح؛ لا يظهر أي جزء منها هنا أو في المحادثة.")
    }.trimEnd()
}

/** معاينة توزيع عادلة نقية: مفاتيح كل مزوّد على وكلائه بالتناوب. */
object BulkKeyDistribution {
    /**
     * يعيد لكل وكيل عدد المفاتيح التي يملك مزوّدها بعد الدمج
     * (المالك أولاً في جدولة المشاركة القائمة) — للعرض والاختبار.
     */
    fun ownerCounts(
        installedByProvider: Map<AiProvider, Int>,
        agents: List<AgentPersona> = WorkshopAgents.all
    ): Map<String, Int> = agents.associate { agent ->
        agent.id to (installedByProvider[agent.provider] ?: 0)
    }

    /** تناوب عادل بسيط لمعاينة إسناد N مفتاحاً على الوكلاء بالترتيب. */
    fun roundRobin(keyCount: Int, agentIds: List<String>): Map<String, Int> {
        if (agentIds.isEmpty() || keyCount <= 0) return emptyMap()
        val counts = agentIds.associateWith { 0 }.toMutableMap()
        repeat(keyCount) { i ->
            val id = agentIds[i % agentIds.size]
            counts[id] = (counts[id] ?: 0) + 1
        }
        return counts
    }
}

object BulkKeyIntake {

    /**
     * معالجة دفعة كاملة تسلسلياً (مفتاح واحد في كل مرة + مهلة قصيرة
     * بين الاختبارات حتى لا يُغرق أي مزوّد). [installOne] قابل للحقن
     * للاختبار؛ الافتراضي [SmartKeyIntake.probeAndInstallStructured].
     * مفتاح موجود أصلاً في الخزنة لا يُختبر مجدداً ولا يُكرَّر.
     * دالة حاجبة — تُستدعى من Dispatchers.IO.
     */
    fun installAll(
        text: String,
        mode: BulkExtractMode,
        vault: ApiKeyVault,
        settings: MatheuxSettingsStore,
        readiness: ProviderReadinessStore,
        pool: KeyPoolStore? = null,
        pauseMs: Long = 350,
        sleeper: (Long) -> Unit = { Thread.sleep(it) },
        installOne: (String) -> SmartKeyIntake.Outcome = { key ->
            SmartKeyIntake.probeAndInstallStructured(
                key, vault, settings, readiness, pool
            )
        },
        alreadySavedProvider: (String) -> AiProvider? = { key ->
            AiProvider.values().firstOrNull { provider ->
                vault.ids(provider).any { id -> vault.get(provider, id) == key }
            }
        }
    ): BulkKeyReport = installExtracted(
        text, mode, pauseMs, sleeper, installOne, alreadySavedProvider
    )

    /** نواة المعالجة بلا Android (قابلة لاختبار الوحدة بحقن المثبّت). */
    fun installExtracted(
        text: String,
        mode: BulkExtractMode,
        pauseMs: Long = 350,
        sleeper: (Long) -> Unit = { Thread.sleep(it) },
        installOne: (String) -> SmartKeyIntake.Outcome,
        alreadySavedProvider: (String) -> AiProvider? = { null }
    ): BulkKeyReport {
        val extraction = BulkKeyExtractor.extract(text, mode)
        val lines = mutableListOf<BulkKeyLine>()
        val installed = mutableMapOf<AiProvider, Int>()
        extraction.keys.forEachIndexed { i, key ->
            if (i > 0 && pauseMs > 0) sleeper(pauseMs)
            val existing = runCatching { alreadySavedProvider(key) }.getOrNull()
            if (existing != null) {
                lines += BulkKeyLine(
                    i + 1, existing, ok = true, alreadySaved = true,
                    statusAr = "موجود أصلاً في مجمّع ${existing.title}؛ لم يُكرَّر ولم يُختبر مجدداً ✓"
                )
                installed[existing] = (installed[existing] ?: 0) + 1
                return@forEachIndexed
            }
            val outcome = runCatching { installOne(key) }.getOrElse { error ->
                SmartKeyIntake.Outcome(
                    false, null,
                    "تعذّرت معالجة المفتاح: ${error.message ?: error.javaClass.simpleName}"
                )
            }
            val provider = outcome.provider
                ?: SmartKeyIntake.detect(key).firstOrNull()
                    ?.takeIf { !it.reasonAr.startsWith("احتمال إضافي") }?.provider
            lines += BulkKeyLine(
                index = i + 1,
                provider = provider,
                ok = outcome.ok,
                alreadySaved = false,
                statusAr = if (outcome.ok) {
                    "اختُبر رسمياً وحُفظ مشفراً في مجمّع ${provider?.title ?: ""} وفُعّل ✓"
                } else {
                    "لم يُحفظ — ${shortFailureAr(outcome)}"
                }
            )
            if (outcome.ok && provider != null) {
                installed[provider] = (installed[provider] ?: 0) + 1
            }
        }
        return BulkKeyReport(
            lines = lines,
            duplicateCount = extraction.duplicateCount,
            overflowCount = extraction.overflowCount,
            unsupportedCount = extraction.unsupportedCount,
            installedByProvider = installed,
            cleanText = BulkKeyExtractor.redact(text, extraction.keys)
        )
    }

    private fun shortFailureAr(outcome: SmartKeyIntake.Outcome): String =
        when (outcome.errorKind) {
            com.matheus.app.ai.ProviderErrorKind.RATE_LIMITED ->
                "المفتاح معروف لدى مزوّده لكنه عند حد المعدل الآن؛ الصقه لاحقاً"
            com.matheus.app.ai.ProviderErrorKind.INSUFFICIENT_CREDIT ->
                "المفتاح معروف لدى مزوّده لكن رصيده/حصته غير كافٍ"
            com.matheus.app.ai.ProviderErrorKind.INVALID_KEY ->
                "مفتاح غير صالح أو منتهٍ لدى مرشحيه"
            com.matheus.app.ai.ProviderErrorKind.NETWORK ->
                "تعذّر الوصول عبر الشبكة؛ لا حكم على المفتاح"
            else -> outcome.messageAr.lineSequence().firstOrNull()
                ?.take(160) ?: "رفضه المزوّد"
        }

    data class WorkshopMessageResult(
        /** النص الذي يُحفظ/يُعرض بدل الخام — منقّى دائماً من المفاتيح. */
        val cleanText: String,
        val handled: Boolean,
        val reportAr: String?
    )

    /**
     * خطاف رسالة الورشة (انظر تعليق الملف لطريقة الدمج): إن حملت
     * الرسالة مفاتيح عالجها وأعد نصاً منقّى + تقريراً؛ وإلا أعدها
     * منقّاة احترازياً بلا معالجة. حاجبة — Dispatchers.IO.
     */
    fun handleWorkshopMessage(
        text: String,
        vault: ApiKeyVault,
        settings: MatheuxSettingsStore,
        readiness: ProviderReadinessStore,
        pool: KeyPoolStore? = null
    ): WorkshopMessageResult {
        if (!BulkKeyExtractor.looksLikeKeys(text)) {
            return WorkshopMessageResult(
                BulkKeyExtractor.redact(text), handled = false, reportAr = null
            )
        }
        val report = installAll(
            text, BulkExtractMode.CHAT_MESSAGE, vault, settings, readiness, pool
        )
        return WorkshopMessageResult(
            cleanText = report.cleanText,
            handled = report.handled,
            reportAr = report.reportAr()
        )
    }
}
