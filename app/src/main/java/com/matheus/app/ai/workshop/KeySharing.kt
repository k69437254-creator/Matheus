package com.matheus.app.ai.workshop

import com.matheus.app.ai.AiModelResolver
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ProviderErrorKind
import com.matheus.app.ai.classifyProviderError
import com.matheus.app.ai.fallbackModels
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * مشاركة مفاتيح API المتوفرة بين الوكلاء الـ11 بعدالة، وتعرّف ذكي على مزود
 * مفتاح ملصوق من صيغته. منطق نقي تماماً: لا Android ولا شبكة ولا حفظ،
 * ولا يُخزَّن أي مفتاح خام هنا أبداً — فقط (مزود، معرّف مفتاح) كما في
 * [com.matheus.app.ai.ProviderConfig]، فلا يمكن أن يتسرب مفتاح من لقطة أو سجل.
 *
 * طريقة دمج المنسّق:
 * 1. ابنِ [SharedKeySlot] لكل مفتاح محفوظ فعلاً (من الخزنة/الإعدادات) ومرّرها
 *    إلى [KeyShareScheduler]، وحدّثها بـ[KeyShareScheduler.updateSlots] عند تغيّرها.
 * 2. قبل كل طلب نموذج: [KeyShareScheduler.acquire] — إن مُنح عقد [KeyLease]
 *    نفّذ الطلب بمزود/نموذج/معرّف مفتاح العقد، ثم
 *    [KeyShareScheduler.recordUsage] بالتوكنز الفعلية و[KeyShareScheduler.release].
 * 3. عند 429: [KeyShareScheduler.recordRateLimit] (مع Retry-After إن وُجد)
 *    فيدخل المفتاح تراجعاً أسياً ويُوجَّه الباقون لمفاتيح أخرى تلقائياً.
 * 4. للعرض: [KeyShareScheduler.snapshot] تُظهر من يعمل بأي مزود وحصص العدالة
 *    دون أي مفتاح.
 */

// ---------------------------------------------------------------------------
// 1) مشاركة المفاتيح بعدالة
// ---------------------------------------------------------------------------

/** أولوية الطلب: مهمة آرام الصريحة أولاً، ثم القائد، ثم العادي، ثم الخلفي. */
enum class KeySharePriority(val weight: Double) {
    ARAM_EXPLICIT(4.0), LEADER(3.0), NORMAL(1.0), BACKGROUND(0.5)
}

/**
 * مفتاح متوفر واحد قابل للمشاركة. [ownerAgentId] الوكيل صاحب المزود أصلاً
 * (مثلاً "groq" لكريتوس)؛ يُفضَّل مفتاح الوكيل نفسه ويُستعار غيره عند غيابه
 * أو انشغاله أو تبريده. لا قيمة مفتاح هنا إطلاقاً.
 */
data class SharedKeySlot(
    val provider: AiProvider,
    val keyId: String = "default",
    val ownerAgentId: String? = null,
    val model: String = provider.defaultModel,
    val maxConcurrent: Int = 2,
    /** سقف طلبات هذا المفتاح في النافذة (null = بلا سقف محلي). */
    val requestBudgetPerWindow: Int? = null,
    /** سقف توكنز هذا المفتاح في النافذة (null = بلا سقف محلي). */
    val tokenBudgetPerWindow: Long? = null,
    val enabled: Boolean = true
) {
    val slotId: String get() = "${provider.name}:$keyId"
    init {
        require(maxConcurrent >= 1) { "maxConcurrent يجب أن يكون 1 على الأقل" }
        require(keyId.isNotBlank()) { "keyId فارغ" }
    }
}

/** طلب وكيل لاستعمال مفتاح (مفتاحه أو مستعاراً). */
data class KeyShareRequest(
    val agentId: String,
    val priority: KeySharePriority = KeySharePriority.NORMAL,
    val estimatedTokens: Long = 1_000,
    /** مزود الوكيل الأصلي إن عُرف (يُفضَّل مفتاحه حتى لو لم يُسمَّ مالك). */
    val ownProvider: AiProvider? = null,
    /** مزود مفضّل لهذه المهمة تحديداً (تفضيل لا إلزام). */
    val preferredProvider: AiProvider? = null,
    val allowBorrowing: Boolean = true,
    val taskId: String? = null
) {
    init { require(agentId.isNotBlank()) { "agentId فارغ" } }
}

/** عقد استعمال ممنوح: نفّذ به ثم حرّره. لا يحمل أي مفتاح خام. */
data class KeyLease(
    val leaseId: String,
    val agentId: String,
    val provider: AiProvider,
    val keyId: String,
    val model: String,
    /** true إن كان المفتاح لغير هذا الوكيل (مستعار من زميل). */
    val borrowed: Boolean,
    val priority: KeySharePriority,
    val acquiredAtMillis: Long,
    val taskId: String? = null
) {
    val slotId: String get() = "${provider.name}:$keyId"
    /** وصف عربي آمن للعرض: من يعمل بأي مزود، دون مفتاح. */
    fun displayArabic(agentDisplayName: String = agentId): String =
        "$agentDisplayName يعمل عبر ${provider.title} بنموذج $model" +
            if (borrowed) " (مفتاح مستعار من زميل)" else " (مفتاحه الخاص)"
}

enum class KeyShareDenial {
    NO_KEYS, BORROWING_DISABLED, ALL_COOLING_DOWN,
    CONCURRENCY_LIMIT, BUDGET_EXHAUSTED, MONOPOLY_CAP
}

/** نتيجة [KeyShareScheduler.acquire]: عقد أو رفض مفسَّر مع موعد إعادة مقترح. */
data class KeyShareDecision(
    val lease: KeyLease?,
    val denial: KeyShareDenial? = null,
    val retryAfterMillis: Long? = null,
    val reasonArabic: String = ""
) {
    val granted: Boolean get() = lease != null
}

data class KeyShareConfig(
    /** نافذة العدالة والميزانيات المتدحرجة. */
    val windowMillis: Long = 60_000,
    /** سقف حصة الوكيل العادي من كلفة النافذة (0.4 = 40٪ كحد أقصى). */
    val maxSharePerAgent: Double = 0.4,
    /** لا يُفعَّل سقف الاحتكار قبل هذا العدد من طلبات النافذة (عيّنة صغيرة). */
    val minRequestsBeforeCap: Int = 10,
    /**
     * true: لا يُحجب وكيل يعمل وحده (لا منافس طلب مفتاحاً في النافذة) حتى
     * لا تتعطل مهمة وحيدة؛ يُفعَّل السقف فور ظهور منافس. false: سقف صارم دائماً.
     */
    val capOnlyWhenContended: Boolean = true,
    /** معرّف القائد (Matheux)؛ طلباته العادية تُرفع لأولوية القائد تلقائياً. */
    val leaderAgentId: String = "gemini",
    /** أسماء عرض اختيارية للوكلاء في اللقطات (معرّف ← اسم عربي). */
    val agentDisplayNames: Map<String, String> = emptyMap(),
    val baseBackoffMillis: Long = 5_000,
    val maxBackoffMillis: Long = 300_000
) {
    init {
        require(windowMillis > 0 && maxSharePerAgent in 0.05..1.0) { "إعدادات مشاركة غير صالحة" }
        require(baseBackoffMillis > 0 && maxBackoffMillis >= baseBackoffMillis) { "تراجع 429 غير صالح" }
    }
}

/** حصة وكيل في النافذة الحالية وإجماليه، وحالته الآن. */
data class AgentKeyUsage(
    val agentId: String,
    val displayName: String,
    val windowRequests: Int,
    val windowTokens: Long,
    /** حصة الوكيل من كلفة النافذة 0..1 (كلفة = توكنز + طلبات×1000). */
    val windowShare: Double,
    val totalRequests: Long,
    val totalTokens: Long,
    val activeLeases: Int,
    /** المزود الذي يعمل عبره الآن إن كان لديه عقد نشط. */
    val currentProvider: AiProvider?,
    val currentModel: String?,
    val borrowingNow: Boolean
)

/** حالة مفتاح واحد دون قيمته: حمل، تبريد 429، ومن يعمل عبره الآن. */
data class KeySlotStatus(
    val provider: AiProvider,
    val keyId: String,
    val ownerAgentId: String?,
    val model: String,
    val activeLeases: Int,
    val maxConcurrent: Int,
    val windowRequests: Int,
    val windowTokens: Long,
    /** نهاية تبريد 429 إن كان المفتاح مبرّداً الآن. */
    val coolingDownUntilMillis: Long?,
    val consecutiveRateLimits: Int,
    /** درجة حمل نسبية (الأقل يُختار أولاً). */
    val loadScore: Double,
    /** الوكلاء العاملون عبر هذا المفتاح الآن (معرّفات فقط). */
    val workingAgentIds: List<String>
)

/**
 * لقطة عدالة قابلة للقياس: حصص كل وكيل، مؤشر جاين للعدالة (1 = عدالة تامة
 * بين من استعملوا النافذة)، وأكبر حصة وكيل واحد.
 */
data class KeyShareSnapshot(
    val atMillis: Long,
    val agents: List<AgentKeyUsage>,
    val slots: List<KeySlotStatus>,
    val totalWindowRequests: Int,
    val totalWindowTokens: Long,
    val fairnessIndex: Double,
    val maxAgentShare: Double
) {
    /** ملخص عربي آمن للعرض في الورشة: من يعمل بأي مزود + العدالة، بلا مفاتيح. */
    fun arabicSummary(): String {
        val working = agents.filter { it.activeLeases > 0 }
        val lines = mutableListOf<String>()
        if (working.isEmpty()) lines += "لا وكيل يعمل عبر أي مزود الآن."
        else working.forEach { agent ->
            lines += "${agent.displayName} يعمل عبر ${agent.currentProvider?.title ?: "—"}" +
                (agent.currentModel?.let { " بنموذج $it" } ?: "") +
                if (agent.borrowingNow) " (مفتاح مستعار)" else ""
        }
        slots.filter { it.coolingDownUntilMillis != null }.forEach {
            lines += "مفتاح ${it.provider.title} مبرّد مؤقتاً بعد حد معدل (429)."
        }
        lines += "عدالة النافذة: مؤشر جاين ${"%.2f".format(fairnessIndex)}، " +
            "أكبر حصة وكيل ${"%.0f".format(maxAgentShare * 100)}٪، " +
            "طلبات النافذة $totalWindowRequests."
        return lines.joinToString("\n")
    }
}

/**
 * مجدول مشاركة مفاتيح عادل بين الوكلاء الـ11. آمن للخيوط، والساعة قابلة
 * للحقن للاختبار. الكلفة الموحّدة للعدالة: توكنز + طلبات×[REQUEST_COST_TOKENS]
 * حتى تُحسب الطلبات الكثيرة الصغيرة والتوكنز الكبيرة معاً.
 */
class KeyShareScheduler(
    slots: List<SharedKeySlot>,
    private val config: KeyShareConfig = KeyShareConfig(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    companion object { const val REQUEST_COST_TOKENS: Long = 1_000 }

    private data class UsageEvent(
        val atMillis: Long, val agentId: String, val slotId: String,
        val requests: Int, val tokens: Long
    ) { val cost: Long get() = tokens + requests * REQUEST_COST_TOKENS }

    private class SlotState {
        var cooldownUntilMillis: Long = 0
        var consecutiveRateLimits: Int = 0
        var totalRequests: Long = 0
        var totalTokens: Long = 0
        var lastUsedAtMillis: Long = 0
    }

    private class LeaseState(val lease: KeyLease, val estimatedTokens: Long) {
        var released: Boolean = false
        var usageRecorded: Boolean = false
    }

    private var slots: List<SharedKeySlot> = slots.distinctBy { it.slotId }
    private val slotStates = mutableMapOf<String, SlotState>()
    private val leases = mutableMapOf<String, LeaseState>()
    private val events = ArrayDeque<UsageEvent>()
    private val lastAttemptByAgent = mutableMapOf<String, Long>()
    private val agentTotals = mutableMapOf<String, LongArray>() // [requests, tokens]
    private var leaseSequence = 0L

    /** استبدل مجموعة المفاتيح المتوفرة (حُفظ مفتاح جديد/حُذف) مع إبقاء حالة الباقي. */
    @Synchronized
    fun updateSlots(newSlots: List<SharedKeySlot>) {
        slots = newSlots.distinctBy { it.slotId }
        slotStates.keys.retainAll(slots.map { it.slotId }.toSet())
    }

    private fun stateOf(slot: SharedKeySlot): SlotState =
        slotStates.getOrPut(slot.slotId) { SlotState() }

    private fun prune(now: Long) {
        val cutoff = now - config.windowMillis
        while (events.isNotEmpty() && events.first().atMillis <= cutoff) events.removeFirst()
        // عقود محررة ومسجلة الاستعمال وأقدم من النافذة لا حاجة لبقائها.
        leases.entries.removeAll {
            it.value.released && it.value.usageRecorded &&
                it.value.lease.acquiredAtMillis <= cutoff
        }
    }

    private fun isOwn(slot: SharedKeySlot, request: KeyShareRequest): Boolean =
        slot.ownerAgentId == request.agentId ||
            (slot.ownerAgentId == null && request.ownProvider != null && slot.provider == request.ownProvider)

    private fun effectivePriority(request: KeyShareRequest): KeySharePriority =
        if (request.priority == KeySharePriority.NORMAL && request.agentId == config.leaderAgentId)
            KeySharePriority.LEADER else request.priority

    /** سقف الحصة حسب الأولوية: مهمة آرام الصريحة لا تُحجب بالاحتكار أبداً. */
    private fun shareCap(priority: KeySharePriority): Double = when (priority) {
        KeySharePriority.ARAM_EXPLICIT -> 1.0
        KeySharePriority.LEADER -> min(0.75, config.maxSharePerAgent * 1.5)
        KeySharePriority.NORMAL -> config.maxSharePerAgent
        KeySharePriority.BACKGROUND -> config.maxSharePerAgent * 0.6
    }

    private fun activeLeasesOn(slotId: String): Int =
        leases.values.count { !it.released && it.lease.slotId == slotId }

    private fun loadScore(slot: SharedKeySlot, request: KeyShareRequest?): Double {
        val slotEvents = events.filter { it.slotId == slot.slotId }
        var score = activeLeasesOn(slot.slotId).toDouble() / slot.maxConcurrent * 3.0 +
            slotEvents.sumOf { it.cost } / 20_000.0
        if (request != null) {
            if (!isOwn(slot, request)) score += 0.35 // تفضيل مفتاح الوكيل نفسه
            if (request.preferredProvider == slot.provider) score -= 0.5
        }
        return score
    }

    /**
     * اطلب مفتاحاً لوكيل: يُفضَّل مفتاحه، ثم الأقل حملاً من مفاتيح الزملاء،
     * مع احترام تبريد 429 والسعة المتزامنة وميزانية المفتاح وسقف الاحتكار.
     * تُحجز الكلفة التقديرية فوراً حتى لا تتجاوز دفعة متزامنة السقف.
     */
    @Synchronized
    fun acquire(request: KeyShareRequest): KeyShareDecision {
        val now = clock()
        prune(now)
        lastAttemptByAgent[request.agentId] = now
        val priority = effectivePriority(request)
        val enabled = slots.filter { it.enabled }
        if (enabled.isEmpty()) return KeyShareDecision(
            null, KeyShareDenial.NO_KEYS, null,
            "لا يوجد أي مفتاح API متوفر للمشاركة؛ أضف مفتاحاً واحداً على الأقل من الإعدادات."
        )
        val reachable = if (request.allowBorrowing) enabled else enabled.filter { isOwn(it, request) }
        if (reachable.isEmpty()) return KeyShareDecision(
            null, KeyShareDenial.BORROWING_DISABLED, null,
            "لا مفتاح خاصاً بهذا الوكيل والاستعارة ممنوعة لهذا الطلب."
        )
        val notCooling = reachable.filter { stateOf(it).cooldownUntilMillis <= now }
        if (notCooling.isEmpty()) {
            val retry = reachable.minOf { stateOf(it).cooldownUntilMillis } - now
            return KeyShareDecision(
                null, KeyShareDenial.ALL_COOLING_DOWN, max(1, retry),
                "كل المفاتيح المتوفرة مبرّدة بعد حد معدل (429)؛ أعد المحاولة بعد ${max(1, retry / 1000)} ثانية تقريباً."
            )
        }
        val withCapacity = notCooling.filter { activeLeasesOn(it.slotId) < it.maxConcurrent }
        if (withCapacity.isEmpty()) return KeyShareDecision(
            null, KeyShareDenial.CONCURRENCY_LIMIT, null,
            "كل المفاتيح المتوفرة مشغولة بسعتها المتزامنة القصوى؛ انتظر تحرر عقد."
        )
        val withinBudget = withCapacity.filter { slot ->
            val slotEvents = events.filter { it.slotId == slot.slotId }
            (slot.requestBudgetPerWindow == null ||
                slotEvents.sumOf { it.requests } + 1 <= slot.requestBudgetPerWindow) &&
                (slot.tokenBudgetPerWindow == null ||
                    slotEvents.sumOf { it.tokens } + request.estimatedTokens <= slot.tokenBudgetPerWindow)
        }
        if (withinBudget.isEmpty()) {
            val oldest = events.filter { e -> withCapacity.any { it.slotId == e.slotId } }
                .minOfOrNull { it.atMillis }
            return KeyShareDecision(
                null, KeyShareDenial.BUDGET_EXHAUSTED,
                oldest?.let { max(1, it + config.windowMillis - now) },
                "استُنفدت ميزانية طلبات/توكنز المفاتيح المتوفرة في هذه النافذة."
            )
        }
        // منع الاحتكار: حصة الوكيل من كلفة النافذة بعد هذا الطلب لا تتجاوز سقفه.
        val windowTotalRequests = events.sumOf { it.requests }
        val contended = !config.capOnlyWhenContended ||
            lastAttemptByAgent.any { (agent, at) -> agent != request.agentId && now - at < config.windowMillis } ||
            events.any { it.agentId != request.agentId }
        if (contended && windowTotalRequests >= config.minRequestsBeforeCap) {
            val agentCost = events.filter { it.agentId == request.agentId }.sumOf { it.cost }
            val totalCost = events.sumOf { it.cost }
            val prospective = request.estimatedTokens.coerceAtLeast(0) + REQUEST_COST_TOKENS
            val shareAfter = (agentCost + prospective).toDouble() / (totalCost + prospective)
            val cap = shareCap(priority)
            if (shareAfter > cap) {
                val oldestOwn = events.filter { it.agentId == request.agentId }.minOfOrNull { it.atMillis }
                return KeyShareDecision(
                    null, KeyShareDenial.MONOPOLY_CAP,
                    oldestOwn?.let { max(1, it + config.windowMillis - now) },
                    "بلغ هذا الوكيل سقف حصته العادلة (${"%.0f".format(cap * 100)}٪ من نافذة المفاتيح المشتركة)؛ " +
                        "يُترك الدور لزملائه حتى تنزلق النافذة."
                )
            }
        }
        // المفتاح الأقل حملاً (مع تفضيل مفتاح الوكيل والمزود المفضّل).
        val chosen = withinBudget.minWithOrNull(
            compareBy<SharedKeySlot> { loadScore(it, request) }
                .thenBy { it.provider.ordinal }.thenBy { it.keyId }
        )!!
        val lease = KeyLease(
            leaseId = "lease-${++leaseSequence}",
            agentId = request.agentId,
            provider = chosen.provider,
            keyId = chosen.keyId,
            model = chosen.model,
            borrowed = !isOwn(chosen, request),
            priority = priority,
            acquiredAtMillis = now,
            taskId = request.taskId
        )
        leases[lease.leaseId] = LeaseState(lease, request.estimatedTokens.coerceAtLeast(0))
        // حجز فوري للكلفة التقديرية: العدالة تُحسب من لحظة المنح لا الإنهاء.
        events.addLast(UsageEvent(now, request.agentId, chosen.slotId, 1, request.estimatedTokens.coerceAtLeast(0)))
        val totals = agentTotals.getOrPut(request.agentId) { longArrayOf(0, 0) }
        totals[0] += 1
        stateOf(chosen).apply { totalRequests += 1; lastUsedAtMillis = now }
        return KeyShareDecision(
            lease, null, null,
            if (lease.borrowed) "مُنح مفتاح ${chosen.provider.title} مستعاراً (الأقل حملاً)."
            else "مُنح مفتاح الوكيل الخاص عبر ${chosen.provider.title}."
        )
    }

    /** حرّر عقداً بعد انتهاء الطلب (يحرر السعة المتزامنة). */
    @Synchronized
    fun release(leaseId: String): Boolean {
        val state = leases[leaseId] ?: return false
        if (state.released) return false
        state.released = true
        return true
    }

    @Synchronized
    fun release(lease: KeyLease): Boolean = release(lease.leaseId)

    /**
     * سجّل التوكنز الفعلية لعقد: أول تسجيل يصحّح الحجز التقديري بالفرق فقط،
     * وأي تسجيل لاحق يُضاف كاملاً. النجاح يصفّر سلسلة 429 للمفتاح (دون رفع
     * تبريد قائم — رفعه بـ[recordSuccess] الصريح فقط).
     */
    @Synchronized
    fun recordUsage(lease: KeyLease, actualTokens: Long, success: Boolean = true) {
        val now = clock()
        prune(now)
        val state = leases[lease.leaseId]
        val tokens = actualTokens.coerceAtLeast(0)
        val delta = if (state != null && !state.usageRecorded) tokens - state.estimatedTokens else tokens
        if (state != null) state.usageRecorded = true
        events.addLast(UsageEvent(now, lease.agentId, lease.slotId, 0, delta))
        val totals = agentTotals.getOrPut(lease.agentId) { longArrayOf(0, 0) }
        totals[1] += delta
        slots.firstOrNull { it.slotId == lease.slotId }?.let { slot ->
            stateOf(slot).apply {
                totalTokens += delta; lastUsedAtMillis = now
                if (success) consecutiveRateLimits = 0
            }
        }
    }

    /** تسجيل استعمال مباشر دون عقد (لمنسّق نفّذ خارج المجدول). */
    @Synchronized
    fun recordUsage(agentId: String, provider: AiProvider, tokens: Long, keyId: String = "default") {
        val now = clock()
        prune(now)
        val slotId = "${provider.name}:$keyId"
        events.addLast(UsageEvent(now, agentId, slotId, 1, tokens.coerceAtLeast(0)))
        val totals = agentTotals.getOrPut(agentId) { longArrayOf(0, 0) }
        totals[0] += 1; totals[1] += tokens.coerceAtLeast(0)
        slots.firstOrNull { it.slotId == slotId }?.let {
            stateOf(it).apply { totalRequests += 1; totalTokens += tokens.coerceAtLeast(0); lastUsedAtMillis = now }
        }
    }

    /**
     * سجّل 429 على مفتاح: تراجع أسي لكل مفتاح/مزود على حدة
     * (base × 2^(n-1) بسقف)، وRetry-After من المزود يغلب إن كان أطول.
     * يُرجع مدة التبريد المطبقة بالميلي ثانية.
     */
    @Synchronized
    fun recordRateLimit(
        provider: AiProvider, keyId: String = "default", retryAfterMillis: Long? = null
    ): Long {
        val now = clock()
        prune(now)
        val slot = slots.firstOrNull { it.provider == provider && it.keyId == keyId }
            ?: SharedKeySlot(provider, keyId)
        val state = stateOf(slot)
        state.consecutiveRateLimits += 1
        val exponential = (config.baseBackoffMillis *
            2.0.pow((state.consecutiveRateLimits - 1).coerceAtMost(20))).toLong()
        val backoff = max(min(exponential, config.maxBackoffMillis), retryAfterMillis ?: 0)
            .coerceAtMost(max(config.maxBackoffMillis, retryAfterMillis ?: 0))
        state.cooldownUntilMillis = max(state.cooldownUntilMillis, now + backoff)
        return backoff
    }

    /** نجاح مؤكد على مفتاح: يصفّر سلسلة 429 ويرفع التبريد. */
    @Synchronized
    fun recordSuccess(provider: AiProvider, keyId: String = "default") {
        slots.firstOrNull { it.provider == provider && it.keyId == keyId }?.let {
            stateOf(it).apply { consecutiveRateLimits = 0; cooldownUntilMillis = 0 }
        }
    }

    /** لقطة العدالة والحالة الآن، دون أي قيمة مفتاح. */
    @Synchronized
    fun snapshot(): KeyShareSnapshot {
        val now = clock()
        prune(now)
        val totalCost = events.sumOf { it.cost }
        val agentIds = (agentTotals.keys + leases.values.map { it.lease.agentId } +
            slots.mapNotNull { it.ownerAgentId }).distinct()
        val agents = agentIds.map { agentId ->
            val own = events.filter { it.agentId == agentId }
            val active = leases.values.filter { !it.released && it.lease.agentId == agentId }
                .map { it.lease }
            val totals = agentTotals[agentId] ?: longArrayOf(0, 0)
            AgentKeyUsage(
                agentId = agentId,
                displayName = config.agentDisplayNames[agentId] ?: agentId,
                windowRequests = own.sumOf { it.requests },
                windowTokens = own.sumOf { it.tokens },
                windowShare = if (totalCost > 0) own.sumOf { it.cost }.toDouble() / totalCost else 0.0,
                totalRequests = totals[0],
                totalTokens = totals[1],
                activeLeases = active.size,
                currentProvider = active.firstOrNull()?.provider,
                currentModel = active.firstOrNull()?.model,
                borrowingNow = active.any { it.borrowed }
            )
        }.sortedByDescending { it.windowShare }
        val slotStatuses = slots.map { slot ->
            val slotEvents = events.filter { it.slotId == slot.slotId }
            val state = stateOf(slot)
            KeySlotStatus(
                provider = slot.provider,
                keyId = slot.keyId,
                ownerAgentId = slot.ownerAgentId,
                model = slot.model,
                activeLeases = activeLeasesOn(slot.slotId),
                maxConcurrent = slot.maxConcurrent,
                windowRequests = slotEvents.sumOf { it.requests },
                windowTokens = slotEvents.sumOf { it.tokens },
                coolingDownUntilMillis = state.cooldownUntilMillis.takeIf { it > now },
                consecutiveRateLimits = state.consecutiveRateLimits,
                loadScore = loadScore(slot, null),
                workingAgentIds = leases.values
                    .filter { !it.released && it.lease.slotId == slot.slotId }
                    .map { it.lease.agentId }.distinct()
            )
        }
        // مؤشر جاين بين من استعملوا النافذة فعلاً: 1 عدالة تامة، يقترب من 1/n عند الاحتكار.
        val costs = agents.map { it.windowShare }.filter { it > 0 }
        val fairness = if (costs.size <= 1) 1.0 else {
            val sum = costs.sum()
            (sum * sum) / (costs.size * costs.sumOf { it * it })
        }
        return KeyShareSnapshot(
            atMillis = now,
            agents = agents,
            slots = slotStatuses,
            totalWindowRequests = events.sumOf { it.requests },
            totalWindowTokens = events.sumOf { it.tokens },
            fairnessIndex = fairness,
            maxAgentShare = agents.maxOfOrNull { it.windowShare } ?: 0.0
        )
    }
}

// ---------------------------------------------------------------------------
// 2) التعرّف الذكي على مزود مفتاح ملصوق + خطة تحقق خفيفة + تصنيف النتائج
// ---------------------------------------------------------------------------

enum class KeyConfidence { HIGH, MEDIUM, LOW, UNKNOWN }

/** مرشح مزود لمفتاح ملصوق مع درجة وسبب؛ الدرجة ليست يقيناً أبداً. */
data class ProviderKeyCandidate(
    val provider: AiProvider,
    val score: Int,
    val confidence: KeyConfidence,
    val reasonArabic: String,
    val matchedPrefix: String? = null
)

/**
 * نتيجة التعرّف على صيغة مفتاح ملصوق. [ambiguous] تعني أن الصيغة وحدها لا
 * تحسم المزود (مثل sk- العامة) فلا يُدّعى يقين؛ الحسم بخطة التحقق فقط.
 * [maskedKey] مقنّع دائماً ولا يحتوي المفتاح الكامل.
 */
data class KeyRecognition(
    val candidates: List<ProviderKeyCandidate>,
    val ambiguous: Boolean,
    val maskedKey: String,
    val extractedFromText: Boolean,
    /** تلميح مزود معروف غير مدعوم في التطبيق (مثل Hugging Face) إن وُجد. */
    val unsupportedProviderHintArabic: String? = null,
    val noteArabic: String
) {
    val best: ProviderKeyCandidate? get() = candidates.firstOrNull()
}

enum class ProbeStepKind { LIST_MODELS, CHAT_COMPLETION }

/** خطوة تحقق واحدة خفيفة؛ لا تحمل المفتاح (يضيفه المنفّذ من الخزنة/الإدخال). */
data class ProbeStep(
    val order: Int,
    val kind: ProbeStepKind,
    val provider: AiProvider,
    val method: String,
    val url: String,
    val model: String?,
    val maxTokens: Int?,
    val purposeArabic: String
)

/** خطة تحقق مرتبة: نماذج كل مرشح أولاً ثم محادثة صغيرة واحدة بنموذج مرشح. */
data class KeyVerificationPlan(
    val steps: List<ProbeStep>,
    val noteArabic: String
)

enum class ProbeOutcome {
    WORKING, INSUFFICIENT_CREDIT, INVALID_KEY, RATE_LIMITED,
    NETWORK_ERROR, MODEL_UNAVAILABLE, SERVER_ERROR, UNKNOWN
}

/** تصنيف نتيجة فحص فعلي واحد مع الخطوة التالية المقترحة. */
data class ProbeResult(
    val provider: AiProvider,
    val model: String?,
    val outcome: ProbeOutcome,
    val httpCode: Int?,
    val messageArabic: String,
    /** هل يبدو المفتاح نفسه صالحاً لدى هذا المزود؟ null = لا دليل بعد. */
    val keyLikelyValid: Boolean?,
    val nextActionArabic: String
)

/**
 * تعرّف على مزود مفتاح ملصوق من بادئته/صيغته فقط، بمرشحين مرتبين وأسباب،
 * دون ادعاء يقين عند الغموض، مع خطة تحقق خفيفة وتصنيف نتائجها واختيار
 * أفضل نموذج عامل. لا شبكة هنا: المنسّق ينفّذ الخطوات بأدواته الحالية.
 */
object PastedKeyRecognizer {

    private data class PrefixRule(
        val prefix: String, val provider: AiProvider, val score: Int, val reason: String
    )

    // بادئات مميزة معروفة؛ تُفحص الأطول أولاً (sk-ant-/sk-or- قبل sk- العامة).
    private val prefixRules = listOf(
        PrefixRule("sk-ant-", AiProvider.ANTHROPIC, 95, "بادئة sk-ant- خاصة بمفاتيح Anthropic Claude"),
        PrefixRule("sk-or-", AiProvider.OPENROUTER, 95, "بادئة sk-or- خاصة بمفاتيح OpenRouter"),
        PrefixRule("sk-proj-", AiProvider.OPENAI, 92, "بادئة sk-proj- لمفاتيح مشاريع OpenAI"),
        PrefixRule("sk-svcacct-", AiProvider.OPENAI, 92, "بادئة sk-svcacct- لحسابات خدمة OpenAI"),
        PrefixRule("gsk_", AiProvider.GROQ, 95, "بادئة gsk_ خاصة بمفاتيح Groq"),
        PrefixRule("nvapi-", AiProvider.NVIDIA_NIM, 95, "بادئة nvapi- خاصة بمفاتيح NVIDIA NIM"),
        PrefixRule("xai-", AiProvider.XAI, 95, "بادئة xai- خاصة بمفاتيح xAI Grok"),
        PrefixRule("AIza", AiProvider.GEMINI, 80,
            "بادئة AIza لمفاتيح Google API؛ غالباً Gemini لكنها عامة لخدمات Google فيلزم التحقق"),
        PrefixRule("AQ.", AiProvider.GEMINI, 70,
            "بادئة AQ. لصيغة مفاتيح Google الحديثة؛ يرجّح Gemini ويلزم التحقق")
    ).sortedByDescending { it.prefix.length }

    // بادئات معروفة لمزودين غير موجودين في AiProvider: نسمّيها ولا نخمّن بديلاً.
    private val unsupportedPrefixes = listOf(
        "hf_" to "يبدو مفتاح Hugging Face (hf_)، وهو غير مدعوم حالياً في مزودي التطبيق.",
        "csk-" to "يبدو مفتاح Cerebras (csk-)، وهو غير مدعوم حالياً في مزودي التطبيق.",
        "pplx-" to "يبدو مفتاح Perplexity (pplx-)، وهو غير مدعوم حالياً في مزودي التطبيق.",
        "r8_" to "يبدو مفتاح Replicate (r8_)، وهو غير مدعوم حالياً في مزودي التطبيق."
    )

    private val extractRegex = Regex(
        """(sk-ant-|sk-or-|sk-proj-|sk-svcacct-|gsk_|nvapi-|xai-|AIza|AQ\.|hf_|csk-|pplx-|sk-)[A-Za-z0-9_\-\.]{6,}"""
    )
    private val uuidRegex = Regex(
        """(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"""
    )

    private fun confidenceOf(score: Int): KeyConfidence = when {
        score >= 85 -> KeyConfidence.HIGH
        score >= 65 -> KeyConfidence.MEDIUM
        score >= 35 -> KeyConfidence.LOW
        else -> KeyConfidence.UNKNOWN
    }

    private fun candidate(
        provider: AiProvider, score: Int, reason: String, prefix: String? = null
    ): ProviderKeyCandidate {
        val bounded = score.coerceIn(0, 100)
        return ProviderKeyCandidate(provider, bounded, confidenceOf(bounded), reason, prefix)
    }

    /** تقنيع آمن للعرض: بادئة قصيرة وآخر 4 أحرف فقط، أبداً المفتاح الكامل. */
    fun mask(key: String): String {
        val clean = key.trim()
        return if (clean.length <= 12) "••••" else clean.take(4) + "••••" + clean.takeLast(4)
    }

    /**
     * تعرّف على المفتاح الملصوق. يقبل لصقاً فوضوياً معقولاً: علامات اقتباس،
     * Bearer، أو سطر إعدادات مثل API_KEY=... فيُستخرج الرمز المشابه لمفتاح.
     */
    fun recognize(raw: String?): KeyRecognition {
        val original = raw?.trim().orEmpty()
        if (original.isBlank()) return KeyRecognition(
            emptyList(), ambiguous = true, maskedKey = "••••", extractedFromText = false,
            noteArabic = "لا يوجد مفتاح ملصوق أصلاً."
        )
        var cleaned = original.trim('"', '\'', '`', ' ', '\n', '\r', '\t')
        if (cleaned.startsWith("Bearer ", ignoreCase = true)) {
            cleaned = cleaned.substring(7).trim().trim('"', '\'', '`')
        }
        var extracted = false
        if (cleaned.any { it.isWhitespace() } || cleaned.contains('=')) {
            extractRegex.find(cleaned)?.let { cleaned = it.value; extracted = true }
        }
        val masked = mask(cleaned)
        if (cleaned.length < 8) return KeyRecognition(
            emptyList(), ambiguous = true, maskedKey = masked, extractedFromText = extracted,
            noteArabic = "النص الملصوق أقصر من أن يكون مفتاح API؛ تأكد من نسخ المفتاح كاملاً."
        )
        unsupportedPrefixes.firstOrNull { cleaned.startsWith(it.first) }?.let { (_, hint) ->
            return KeyRecognition(
                emptyList(), ambiguous = false, maskedKey = masked,
                extractedFromText = extracted, unsupportedProviderHintArabic = hint,
                noteArabic = hint
            )
        }
        val shortPenalty = if (cleaned.length < 20) 20 else 0
        val shortNote = if (shortPenalty > 0) " لكنه قصير بشكل مريب، ربما نُسخ ناقصاً" else ""
        prefixRules.firstOrNull { cleaned.startsWith(it.prefix) }?.let { rule ->
            val best = candidate(rule.provider, rule.score - shortPenalty, rule.reason + shortNote, rule.prefix)
            return KeyRecognition(
                listOf(best),
                ambiguous = best.confidence != KeyConfidence.HIGH,
                maskedKey = masked, extractedFromText = extracted,
                noteArabic = if (best.confidence == KeyConfidence.HIGH)
                    "يرجّح بقوة أنه مفتاح ${rule.provider.title} من بادئته؛ يبقى التحقق الفعلي هو الحسم."
                else "يرجّح أنه مفتاح ${rule.provider.title} لكن الصيغة ليست حاسمة؛ يلزم التحقق الفعلي."
            )
        }
        // sk- العامة: OpenAI أصلها لكن مزودين آخرين يستعملونها (DeepSeek خصوصاً).
        if (cleaned.startsWith("sk-")) {
            val candidates = listOf(
                candidate(AiProvider.OPENAI, 55 - shortPenalty,
                    "بادئة sk- العامة أصلها OpenAI لكنها ليست حصرية له", "sk-"),
                candidate(AiProvider.DEEPSEEK, 50 - shortPenalty,
                    "مفاتيح DeepSeek تبدأ أيضاً بـsk- العامة", "sk-")
            )
            return KeyRecognition(
                candidates, ambiguous = true, maskedKey = masked, extractedFromText = extracted,
                noteArabic = "بادئة sk- غامضة بين أكثر من مزود؛ لا يقين من الصيغة وحدها، " +
                    "وتحقق خفيف من كل مرشح بالترتيب يحسم الأمر."
            )
        }
        if (uuidRegex.matches(cleaned)) {
            return KeyRecognition(
                listOf(candidate(AiProvider.SAMBANOVA, 45,
                    "صيغة UUID تطابق مفاتيح SambaNova، لكن خدمات كثيرة تستعمل UUID")),
                ambiguous = true, maskedKey = masked, extractedFromText = extracted,
                noteArabic = "صيغة UUID غامضة؛ SambaNova مرشح محتمل فقط ويلزم التحقق."
            )
        }
        if (cleaned.length == 64 && cleaned.all { it in "0123456789abcdefABCDEF" }) {
            return KeyRecognition(
                listOf(candidate(AiProvider.TOGETHER, 50,
                    "64 حرفاً سداسياً عشرياً يطابق صيغة مفاتيح Together AI")),
                ambiguous = true, maskedKey = masked, extractedFromText = extracted,
                noteArabic = "صيغة سداسية طويلة ترجّح Together AI دون يقين؛ يلزم التحقق."
            )
        }
        if (cleaned.length in 28..36 && cleaned.all { it.isLetterOrDigit() }) {
            return KeyRecognition(
                listOf(
                    candidate(AiProvider.MISTRAL, 40,
                        "رمز أبجدي رقمي بطول يقارب مفاتيح Mistral AI (نحو 32 حرفاً)"),
                    candidate(AiProvider.SAMBANOVA, 25,
                        "طول محتمل أيضاً لبعض صيغ مفاتيح SambaNova")
                ),
                ambiguous = true, maskedKey = masked, extractedFromText = extracted,
                noteArabic = "صيغة بلا بادئة مميزة؛ الترجيح ضعيف ويلزم التحقق أو اختيار المزود يدوياً."
            )
        }
        return KeyRecognition(
            emptyList(), ambiguous = true, maskedKey = masked, extractedFromText = extracted,
            noteArabic = "لم تُعرف صيغة هذا المفتاح؛ اختر المزود يدوياً ثم تحقق فعلياً قبل الحفظ."
        )
    }

    /**
     * خطة تحقق خفيفة مرتبة لكل مرشح (حتى [maxCandidates]): أولاً نهاية النماذج
     * (رخيصة وتكشف المفتاح الخاطئ مبكراً عند أغلب المزودين)، ثم محادثة صغيرة
     * واحدة بنموذج مرشح واحد فقط لأنها الدليل الحاسم أن المفتاح يعمل فعلاً.
     * ملاحظة: نماذج OpenRouter عامة بلا مفتاح، فنجاحها وحده لا يثبت شيئاً.
     */
    fun verificationPlan(
        recognition: KeyRecognition,
        maxCandidates: Int = 3,
        preferredModel: String? = null
    ): KeyVerificationPlan {
        val steps = mutableListOf<ProbeStep>()
        var order = 0
        recognition.candidates.take(maxCandidates.coerceAtLeast(1)).forEach { cand ->
            val provider = cand.provider
            val modelsPath = if (provider == AiProvider.XAI) "/language-models" else "/models"
            steps += ProbeStep(
                order = ++order, kind = ProbeStepKind.LIST_MODELS, provider = provider,
                method = "GET", url = provider.baseUrl + modelsPath, model = null, maxTokens = null,
                purposeArabic = if (provider == AiProvider.OPENROUTER)
                    "قائمة نماذج OpenRouter عامة بلا مفتاح؛ نجاحها لا يثبت صحة المفتاح، والمحادثة التالية هي الحاسمة."
                else "فحص رخيص: رفض المصادقة هنا يعني غالباً مفتاحاً خاطئاً لهذا المزود، ونجاحه يعطي النماذج المتاحة فعلياً."
            )
            val model = preferredModel?.takeIf { it.isNotBlank() && cand == recognition.best }
                ?: provider.defaultModel
            val chatPath = when (provider) {
                AiProvider.GEMINI -> "/models/$model:generateContent"
                AiProvider.ANTHROPIC -> "/messages"
                else -> "/chat/completions"
            }
            steps += ProbeStep(
                order = ++order, kind = ProbeStepKind.CHAT_COMPLETION, provider = provider,
                method = "POST", url = provider.baseUrl + chatPath, model = model,
                // صغير لكن يكفي نماذج الاستدلال لتردّ نصاً (كما في اختبار الاتصال الحالي).
                maxTokens = 256,
                purposeArabic = "محادثة اختبار صغيرة واحدة بنموذج مرشح واحد ($model): نجاحها دليل حاسم أن المفتاح يعمل لدى ${provider.title}."
            )
        }
        return KeyVerificationPlan(
            steps,
            noteArabic = "نفّذ بالترتيب وتوقف عند أول «يعمل». إن كان المفتاح خاطئاً لدى مرشح انتقل للتالي؛ " +
                "أما الرصيد/حد المعدل/النموذج غير المتاح فيعني أن المفتاح عُرّف لدى هذا المزود فلا تجرّب غيره."
        )
    }

    /**
     * صنّف نتيجة فحص فعلي: يعمل/رصيد/مفتاح خاطئ/حد معدل/شبكة/نموذج غير متاح.
     * تنبيه مهم: بعض المزودين يردّون 429 عند نفاد الرصيد/الحصة، فيُفحص نص
     * الخطأ قبل اعتبارها حد معدل عابراً.
     */
    fun classifyProbe(
        provider: AiProvider,
        model: String? = null,
        httpCode: Int? = null,
        body: String = "",
        networkError: Boolean = false
    ): ProbeResult {
        fun result(outcome: ProbeOutcome, message: String, valid: Boolean?, next: String) =
            ProbeResult(provider, model, outcome, httpCode, message, valid, next)
        if (networkError || httpCode == null) return result(
            ProbeOutcome.NETWORK_ERROR,
            "تعذّر الوصول إلى ${provider.title} عبر الشبكة؛ لا دليل بعد على صحة المفتاح أو خطئه.",
            null, "تحقق من الاتصال ثم أعد الفحص نفسه؛ لا تغيّر المزود بسبب فشل شبكة."
        )
        if (httpCode in 200..299) return result(
            ProbeOutcome.WORKING,
            "المفتاح يعمل فعلياً لدى ${provider.title}" +
                (model?.let { " بنموذج $it" } ?: "") + ".",
            true, "احفظ المفتاح لهذا المزود وفعّل الوكيل."
        )
        val text = body.lowercase()
        val creditText = listOf(
            "insufficient_quota", "insufficient quota", "exceeded your current quota",
            "insufficient balance", "insufficient credit", "out of credits",
            "billing", "payment required", "quota exceeded", "credit balance"
        ).any { it in text }
        if (httpCode == 402 || creditText) return result(
            ProbeOutcome.INSUFFICIENT_CREDIT,
            "المفتاح معروف لدى ${provider.title} لكن الرصيد/الحصة غير كافٍ ($httpCode).",
            true, "المزود صحيح؛ اشحن الرصيد أو انتظر تجدد الحصة، ولا تجرّب مزوداً آخر بهذا المفتاح."
        )
        return when (classifyProviderError(httpCode, body)) {
            ProviderErrorKind.INVALID_KEY -> result(
                ProbeOutcome.INVALID_KEY,
                "مفتاح مرفوض لدى ${provider.title} ($httpCode): خاطئ أو منتهٍ أو لمزود آخر.",
                false, "جرّب المرشح التالي في الخطة إن وُجد، وإلا تأكد من نسخ المفتاح كاملاً."
            )
            ProviderErrorKind.RATE_LIMITED -> result(
                ProbeOutcome.RATE_LIMITED,
                "المفتاح معروف لدى ${provider.title} لكنه عند حد المعدل الآن (429).",
                true, "المزود صحيح؛ انتظر وتراجع أسياً، ولا تجرّب مزوداً آخر بهذا المفتاح."
            )
            ProviderErrorKind.MODEL_NOT_FOUND -> result(
                ProbeOutcome.MODEL_UNAVAILABLE,
                "المفتاح مقبول لدى ${provider.title} لكن النموذج${model?.let { " $it" } ?: ""} غير متاح لحسابك ($httpCode).",
                true, "المزود صحيح؛ اختر نموذجاً آخر من قائمة النماذج الحية وجرّبه."
            )
            ProviderErrorKind.INSUFFICIENT_CREDIT -> result(
                ProbeOutcome.INSUFFICIENT_CREDIT,
                "رصيد ${provider.title} غير كافٍ ($httpCode).",
                true, "اشحن الرصيد أو انتظر تجدد الحصة."
            )
            ProviderErrorKind.SERVER -> result(
                ProbeOutcome.SERVER_ERROR,
                "خادم ${provider.title} غير متاح مؤقتاً ($httpCode)؛ لا حكم على المفتاح بعد.",
                null, "أعد الفحص لاحقاً؛ لا تغيّر المزود بسبب عطل خادم."
            )
            else -> result(
                ProbeOutcome.UNKNOWN,
                "ردّ غير مصنّف من ${provider.title} ($httpCode)؛ لا حكم مؤكد على المفتاح.",
                null, "أعد الفحص أو اختر المزود يدوياً مع إظهار رمز الخطأ لآرام."
            )
        }
    }

    /**
     * المرشح التالي للتجربة بعد نتائج سابقة، أو null إن حُسم المزود
     * (يعمل/رصيد/حد معدل/نموذج غير متاح كلها تعني أن المفتاح عُرّف هناك)
     * أو نفد المرشحون. فشل الشبكة/الخادم لا يستبعد مرشحاً ولا يقدّم غيره.
     */
    fun nextCandidateAfter(
        recognition: KeyRecognition, results: List<ProbeResult>
    ): ProviderKeyCandidate? {
        val identified = results.any {
            it.outcome in setOf(
                ProbeOutcome.WORKING, ProbeOutcome.INSUFFICIENT_CREDIT,
                ProbeOutcome.RATE_LIMITED, ProbeOutcome.MODEL_UNAVAILABLE
            )
        }
        if (identified) return null
        val rejected = results.filter { it.outcome == ProbeOutcome.INVALID_KEY }
            .map { it.provider }.toSet()
        return recognition.candidates.firstOrNull { it.provider !in rejected }
    }

    /**
     * أفضل نموذج عامل: نموذج أثبت فحصٌ أنه يعمل أولاً، ثم تفضيل آرام إن كان
     * متاحاً، ثم افتراضي المزود وبدائله الموثقة بترتيبها، ثم تقييم أسماء
     * القائمة الحية (يستبعد نماذج الحماية/التضمين/الموقفة والتجريبية).
     * بلا أي دليل يُرجع افتراضي المزود كمرشح للتجربة لا كحقيقة.
     */
    fun chooseBestModel(
        provider: AiProvider,
        availableModels: List<String> = emptyList(),
        probeResults: List<ProbeResult> = emptyList(),
        preferredModel: String? = null
    ): String {
        probeResults.firstOrNull {
            it.provider == provider && it.outcome == ProbeOutcome.WORKING && !it.model.isNullOrBlank()
        }?.let { return it.model!! }
        val usable = availableModels.map { it.trim().removePrefix("models/") }
            .filter { it.isNotBlank() && !AiModelResolver.isNonChatModel(it) &&
                !AiModelResolver.isDeprecated(provider, it) }
            .distinct()
        preferredModel?.trim()?.removePrefix("models/")
            ?.takeIf { it.isNotBlank() && it in usable }?.let { return it }
        if (usable.isEmpty()) {
            return AiModelResolver.resolve(provider, preferredModel)
        }
        val knownOrder = (listOf(provider.defaultModel) + provider.fallbackModels).distinct()
        knownOrder.firstOrNull { it in usable }?.let { return it }
        fun score(model: String): Int {
            val lower = model.lowercase()
            var value = 0
            if (lower.endsWith("latest")) value += 30
            if ("instruct" in lower || "chat" in lower) value += 20
            if (listOf("preview", "experimental", "beta", "alpha").any { it in lower }) value -= 40
            Regex("""(\d{1,3})b\b""").find(lower)?.groupValues?.get(1)?.toIntOrNull()
                ?.let { value += min(it, 100) / 5 }
            return value
        }
        return usable.maxWithOrNull(compareBy<String> { score(it) }.thenBy { it })!!
    }
}
