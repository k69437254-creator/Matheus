package com.matheus.app.ai.repair

import org.json.JSONArray
import org.json.JSONObject

/**
 * إصلاح ذاتي داخل المحادثة — المنطق النقي (دون Android) لاكتشاف النية
 * وتصنيف المشكلات واختيار الإصلاحات الآمنة وتنقيح الأسرار وتحليل ردود
 * GitHub/CI. التنفيذ الفعلي في [SelfRepairEngine].
 *
 * حدود الصدق: لا يمكن إصلاح كود داخل APK المثبت نفسه؛ الإصلاح الكودي
 * يصل كنسخة جديدة عبر فرع + PR + CI على GitHub ثم تثبيت بإذن آرام.
 */

enum class RepairRequestKind { DIAGNOSE, FIX, GITHUB_CONFIRM, GITHUB_STATUS, GITHUB_CANCEL }

data class RepairRequest(
    val kind: RepairRequestKind,
    /** نص المشكلة كما كتبه آرام (قد يكون فارغاً لطلب عام). */
    val problem: String,
    /** owner/repo إن ذكره آرام صراحة. */
    val repoSlug: String? = null
)

object SelfRepairIntent {
    private val questionStart = Regex(
        """(?i)^\s*(كيف|ما|ماذا|لماذا|متى|أين|اين|هل|من|كم|اشرح|فسّر|فسر|how|what|why|when|where|who|can you explain)(?=\s|$|[؟?،,.!])"""
    )
    private val repoSlugRegex = Regex(
        """(?i)(?:مستودع|repo|repository|github)\s+([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)"""
    )
    private val matheusSlugRegex = Regex("""(?i)\b([A-Za-z0-9_.-]+/matheus[A-Za-z0-9_.-]*)\b""")

    private val githubStatusPatterns = listOf(
        Regex("""حالة\s+(إصلاح|اصلاح|البناء|ci|github)""", RegexOption.IGNORE_CASE),
        Regex("""^\s*تابع\s+(ci|البناء|إصلاح|اصلاح)""", RegexOption.IGNORE_CASE),
        Regex("""هل\s+نجح\s+(البناء|ci)""", RegexOption.IGNORE_CASE),
        Regex("""(?i)\b(ci status|check ci|build status)\b""")
    )
    private val githubCancelPatterns = listOf(
        Regex("""^\s*(ألغِ|الغِ|ألغي|الغي|إلغاء)\s+(إصلاح|اصلاح)\s*(github)?""", RegexOption.IGNORE_CASE),
        Regex("""(?i)\bcancel\s+(the\s+)?(self[- ]?repair|repair)\b""")
    )
    private val githubConfirmPatterns = listOf(
        Regex("""^\s*(نفّذ|نفذ)\s+(الإصلاح|الاصلاح)\s*(على\s+github)?""", RegexOption.IGNORE_CASE),
        Regex("""^\s*(نفّذ|نفذ|افتح|تابع)(?=\s).*(?:^|\s)(github|غيتهب)(?=\s|$|[.!؟?])""", RegexOption.IGNORE_CASE),
        Regex("""^\s*افتح\s+(pr|طلب سحب)\s*(للإصلاح|لالاصلاح)?""", RegexOption.IGNORE_CASE),
        Regex("""(?i)\b(open the pr|push the fix|apply the fix on github)\b""")
    )
    private val diagnosePatterns = listOf(
        Regex("""(شخّص|شخص|تشخيص)\s*(التطبيق|المشكلة|المشكله|الحالة|نفسك)?"""),
        Regex("""افحص\s+حالة\s+التطبيق"""),
        Regex("""حالة\s+التطبيق\s+الصحية"""),
        Regex("""(?i)\b(diagnose|health check|self[- ]?diagnosis)\b""")
    )
    private val fixPatterns = listOf(
        // أصلح/صلّح/عالج + مرجع للمشكلة أو التطبيق نفسه
        Regex(
            """(أصلح|اصلح|صلّح|صلح|عالج)(?=\s|$).*(المشكلة|المشكله|الخطأ|الخطا|العطل|التطبيق|نفسك|الوكيل|المزود|النموذج|الاتصال|الإشعارات|الاشعارات|الميكروفون|الكاش|الخلفية|فريدا|gadget|frida|github)""",
            RegexOption.IGNORE_CASE
        ),
        // عندي مشكلة … أصلحها
        Regex("""(عندي|في|توجد|ظهر|يظهر|واجهت)\s+(مشكلة|مشكله|خطأ|خطا|عطل)(?=\s|$).*(أصلح|اصلح|صلّح|صلح|عالج)"""),
        Regex("""(مشكلة|مشكله|خطأ|خطا|عطل)(?=\s|$).*(أصلحها|اصلحها|صلّحها|صلحها|أصلحه|اصلحه|عالجها)"""),
        // أصلحها/أصلحه وحدها أو في نهاية جملة قصيرة
        Regex("""^\s*(أصلحها|اصلحها|صلّحها|صلحها|أصلحه|اصلحه)\s*[.!؟?]?\s*$"""),
        Regex("""^\s*(أصلح|اصلح|صلّح|صلح)\s*[.!؟?]?\s*$"""),
        Regex("""(?i)\b(fix|repair)\s+(the\s+)?(problem|bug|error|app|yourself|connection|provider|model)\b"""),
        Regex("""(?i)\bself[- ]?repair\b""")
    )

    /** يعيد null إذا لم يكن النص طلب إصلاح/تشخيص ذاتي صريحاً. */
    fun parse(raw: String): RepairRequest? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val slug = repoSlugRegex.find(text)?.groupValues?.get(1)
            ?: matheusSlugRegex.find(text)?.groupValues?.get(1)
        fun request(kind: RepairRequestKind) = RepairRequest(kind, text, slug)
        // أوامر GitHub الصريحة أولاً («هل نجح البناء» طلب حالة لا نقاش).
        if (githubStatusPatterns.any { it.containsMatchIn(text) }) return request(RepairRequestKind.GITHUB_STATUS)
        if (githubCancelPatterns.any { it.containsMatchIn(text) }) return request(RepairRequestKind.GITHUB_CANCEL)
        if (githubConfirmPatterns.any { it.containsMatchIn(text) }) return request(RepairRequestKind.GITHUB_CONFIRM)
        // أسئلة الشرح/النقاش تذهب للمزود، لا لمسار الإصلاح.
        if (questionStart.containsMatchIn(text)) return null
        // تحرير تطبيق مفحوص/مستهدف ليس إصلاحاً ذاتياً لـMatheus.
        if (text.contains("المفحوص") || text.contains("المستهدف")) return null
        // «شخّص» وحدها أو مع مرجع؛ لكن «شخص» قد تكون اسماً، لذا نشترط سياقاً.
        val diagnoseHit = diagnosePatterns.any { pattern ->
            val match = pattern.find(text) ?: return@any false
            // نمط التشخيص الأول: «شخص» بلا همزة/شدّة وبلا مرجع لاحق لا يكفي.
            if (pattern == diagnosePatterns[0]) {
                val word = match.value
                word.contains("شخّص") || word.contains("تشخيص") ||
                    listOf("التطبيق", "المشكلة", "المشكله", "الحالة", "نفسك").any { word.contains(it) } ||
                    text.trim() == "شخّص" || text.trim() == "شخص التطبيق"
            } else true
        }
        if (diagnoseHit) return request(RepairRequestKind.DIAGNOSE)
        if (fixPatterns.any { it.containsMatchIn(text) }) return request(RepairRequestKind.FIX)
        return null
    }
}

enum class ProblemCategory {
    PROVIDER, MODEL, PERMISSION, GADGET, STORAGE, BACKGROUND,
    SETTINGS_CORRUPT, NETWORK, CODE_BUG, GITHUB, UNKNOWN
}

object SelfRepairClassifier {
    private val keywords: Map<ProblemCategory, List<String>> = mapOf(
        ProblemCategory.PROVIDER to listOf(
            "مزود", "مزوّد", "provider", "مفتاح", "api key", "apikey", "لا يرد", "ما يرد",
            "لا يستجيب", "الوكيل لا", "المساعد لا", "matheux لا", "ماثيوكس لا"
        ),
        ProblemCategory.MODEL to listOf(
            "نموذج", "model", "404", "غير متاح", "model not found", "أوقف النموذج", "اوقف النموذج"
        ),
        ProblemCategory.PERMISSION to listOf(
            "إذن", "اذن", "أذونات", "اذونات", "permission", "إشعارات", "اشعارات", "notification",
            "ميكروفون", "microphone", "overlay", "فوق التطبيقات", "صوتي", "الصوت"
        ),
        ProblemCategory.GADGET to listOf(
            "gadget", "frida", "فريدا", "حقن", "hook"
        ),
        ProblemCategory.STORAGE to listOf(
            "كاش", "cache", "تخزين", "storage", "مساحة", "ممتلئ", "بطيء", "بطء"
        ),
        ProblemCategory.BACKGROUND to listOf(
            "خلفية", "الخلفية", "background", "لا تصلني", "ما توصلني", "يُقتل", "يقتل التطبيق"
        ),
        ProblemCategory.SETTINGS_CORRUPT to listOf(
            "إعدادات", "اعدادات", "settings", "تالفة", "خربت الإعدادات"
        ),
        ProblemCategory.NETWORK to listOf(
            "شبكة", "انترنت", "إنترنت", "network", "اتصال", "timeout", "مهلة"
        ),
        ProblemCategory.CODE_BUG to listOf(
            "انهيار", "ينهار", "يغلق", "يُغلق", "crash", "استثناء", "exception", "كود", "برمجي",
            "bug", "عطل برمجي", "شاشة بيضاء", "يتجمد", "تجمد"
        ),
        ProblemCategory.GITHUB to listOf(
            "github", "غيتهب", "pr", "مستودع", "ci", "بناء", "apk جديد"
        )
    )

    /** تصنيف من نص المشكلة فقط؛ فارغ يعني طلباً عاماً بلا تحديد. */
    fun classifyText(problem: String): Set<ProblemCategory> {
        val lower = problem.lowercase()
        return keywords.entries
            .filter { (_, words) -> words.any { lower.contains(it) } }
            .map { it.key }
            .toSet()
    }
}

enum class FindingSeverity { INFO, WARN, ERROR }

enum class SafeFixKind {
    RESET_CORRUPT_SETTINGS,
    RETEST_PROVIDER,
    SWITCH_PROVIDER,
    RESET_GADGET,
    ENSURE_GADGET,
    CLEAR_CACHE,
    RESTART_BACKGROUND,
    PERMISSION_GUIDANCE
}

data class Finding(
    val id: String,
    val category: ProblemCategory,
    val severity: FindingSeverity,
    val title: String,
    /** دليل حقيقي مقاس/مسجل، لا تخمين. */
    val evidence: String,
    val fix: SafeFixKind? = null
)

data class ProviderCandidate(
    val providerName: String,
    val title: String,
    val hasKey: Boolean,
    val ready: Boolean
)

object SafeFixPlanner {
    private val order = listOf(
        SafeFixKind.RESET_CORRUPT_SETTINGS,
        SafeFixKind.RETEST_PROVIDER,
        SafeFixKind.SWITCH_PROVIDER,
        SafeFixKind.RESET_GADGET,
        SafeFixKind.ENSURE_GADGET,
        SafeFixKind.CLEAR_CACHE,
        SafeFixKind.RESTART_BACKGROUND,
        SafeFixKind.PERMISSION_GUIDANCE
    )

    /**
     * خطة الإصلاحات الآمنة من النتائج: مرتبة ومزالة التكرار.
     * [problemCategories] فارغة = طلب عام فيُصلَح كل ما وُجد؛ وإلا تُقصر
     * الخطة على فئات المشكلة المذكورة (مع إبقاء إصلاح الإعدادات التالفة
     * دائماً لأنه قد يكون سبب أي عطل). تنزيل Gadget (ENSURE_GADGET) لا
     * يُخطَّط إلا إذا ذُكر Gadget صراحة أو كانت النتيجة خطأً فعلياً،
     * حتى لا ننزّل ملفاً كبيراً دون حاجة مؤكدة.
     */
    fun plan(findings: List<Finding>, problemCategories: Set<ProblemCategory>): List<SafeFixKind> {
        val relevant = findings.filter { finding ->
            finding.fix != null && finding.severity != FindingSeverity.INFO &&
                (problemCategories.isEmpty() ||
                    finding.category in problemCategories ||
                    finding.fix == SafeFixKind.RESET_CORRUPT_SETTINGS)
        }
        val fixes = relevant.mapNotNull { it.fix }.toMutableSet()
        val ensureFinding = relevant.firstOrNull { it.fix == SafeFixKind.ENSURE_GADGET }
        if (ensureFinding != null &&
            ProblemCategory.GADGET !in problemCategories &&
            ensureFinding.severity != FindingSeverity.ERROR
        ) {
            fixes.remove(SafeFixKind.ENSURE_GADGET)
        }
        // التبديل لمزود بديل لا معنى له قبل إعادة اختبار الحالي، إلا إن
        // كان الحالي بلا مفتاح أصلاً (عندها لا نتيجة RETEST في الخطة).
        return order.filter { it in fixes }
    }

    /** أول مزود بديل جاهز فعلاً (مفتاح + اختبار ناجح) غير الحالي. */
    fun chooseProviderFallback(currentName: String, candidates: List<ProviderCandidate>): ProviderCandidate? =
        candidates.firstOrNull { it.providerName != currentName && it.ready }
            ?: candidates.firstOrNull { it.providerName != currentName && it.hasKey }
}

/** تنقيح الأسرار من أي نص تشخيص/سجل قبل عرضه أو حفظه. */
object SecretRedactor {
    private val patterns: List<Pair<Regex, String>> = listOf(
        Regex("""(?i)\b(sk-[A-Za-z0-9_-]{8,}|sk-ant-[A-Za-z0-9_-]{8,}|gsk_[A-Za-z0-9_-]{8,}|xai-[A-Za-z0-9_-]{8,}|pplx-[A-Za-z0-9_-]{8,}|AIza[A-Za-z0-9_-]{8,})""") to "••••",
        Regex("""\b(ghp_[A-Za-z0-9]{8,}|gho_[A-Za-z0-9]{8,}|github_pat_[A-Za-z0-9_]{8,})""") to "••••",
        Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{8,}""") to "Bearer ••••",
        Regex("""(?i)\b(api[_-]?key|access[_-]?token|auth[_-]?token|token|secret|password|passwd)\s*[:=]\s*\S+""") to "$1=••••",
        Regex("""(?i)([?&](key|api_key|access_token|token)=)[^&\s]+""") to "$1••••"
    )

    fun redact(text: String): String =
        patterns.fold(text) { acc, (regex, replacement) -> regex.replace(acc, replacement) }
}

/** مقترح إصلاح كودي من النموذج: ملفات كاملة المحتوى تُكومَّت على فرع جديد. */
data class CodeFixProposal(
    val title: String,
    val summary: String,
    val files: Map<String, String>
)

object CodeFixProposalParser {
    private val allowedExtensions = setOf("kt", "kts", "xml", "md", "json", "properties", "gradle", "txt")
    const val MAX_FILES = 5
    const val MAX_FILE_CHARS = 80_000

    /**
     * تحليل صارم لرد النموذج: JSON فيه title وsummary وfiles
     * ([{path, content}] أو خريطة). أي مسار مشبوه أو محتوى يحوي سراً
     * ظاهراً يُرفض كلياً — لا نكومّت تخميناً غير متحقق منه.
     */
    fun parse(raw: String): Result<CodeFixProposal> = runCatching {
        val cleaned = raw.replace(Regex("```(?:json)?"), "").trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        require(start >= 0 && end > start) { "رد النموذج لا يحوي JSON صالحاً" }
        val json = JSONObject(cleaned.substring(start, end + 1))
        val title = json.optString("title").trim().take(120)
        require(title.isNotBlank()) { "المقترح بلا عنوان" }
        val summary = json.optString("summary").trim().take(2_000)
        val files = linkedMapOf<String, String>()
        when (val node = json.opt("files")) {
            is JSONArray -> for (i in 0 until node.length()) {
                val item = node.optJSONObject(i) ?: error("عنصر ملف غير صالح في المقترح")
                files[item.optString("path").trim()] = item.optString("content")
            }
            is JSONObject -> node.keys().forEach { key -> files[key.trim()] = node.optString(key) }
            else -> error("المقترح بلا قائمة ملفات")
        }
        require(files.isNotEmpty()) { "المقترح بلا ملفات" }
        require(files.size <= MAX_FILES) { "المقترح يمس ${files.size} ملفات؛ الحد الآمن $MAX_FILES" }
        files.forEach { (path, content) ->
            require(path.isNotBlank() && !path.startsWith("/") && !path.contains("..") && !path.contains("\\")) {
                "مسار ملف غير آمن في المقترح: $path"
            }
            require(path.substringAfterLast('.', "").lowercase() in allowedExtensions) {
                "امتداد ملف غير مسموح في مقترح الإصلاح: $path"
            }
            require(content.isNotBlank() && content.length <= MAX_FILE_CHARS) {
                "محتوى $path فارغ أو أكبر من الحد الآمن"
            }
            require(SecretRedactor.redact(content) == content) {
                "محتوى $path يحوي ما يبدو سراً؛ رُفض المقترح كلياً"
            }
        }
        CodeFixProposal(title, summary, files)
    }

    /** استخراج قائمة مسارات ملفات طلبها النموذج لقراءتها قبل المقترح. */
    fun parseFileSelection(raw: String, maxFiles: Int = 3): List<String> {
        val cleaned = raw.replace(Regex("```(?:json)?"), "").trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyList()
        val json = runCatching { JSONObject(cleaned.substring(start, end + 1)) }.getOrNull() ?: return emptyList()
        val array = json.optJSONArray("files") ?: return emptyList()
        return (0 until array.length())
            .mapNotNull { array.optString(it).trim().takeIf(String::isNotBlank) }
            .filter { !it.contains("..") && !it.startsWith("/") }
            .distinct()
            .take(maxFiles)
    }
}

enum class CiState { NONE, RUNNING, SUCCESS, FAILURE }

data class CheckRunInfo(
    val name: String,
    val status: String,
    val conclusion: String?,
    val htmlUrl: String?
)

data class CiSummary(val state: CiState, val runs: List<CheckRunInfo>) {
    fun renderArabic(): String = when (state) {
        CiState.NONE -> "لا توجد فحوصات CI مسجلة لهذا الكوميت بعد (قد لا يكون في المستودع Workflow، أو لم تبدأ بعد)."
        CiState.RUNNING -> buildString {
            appendLine("CI ما زال يعمل (${runs.count { it.status != "completed" }} من ${runs.size} لم يكتمل):")
            runs.forEach { appendLine("• ${it.name}: ${it.status}${it.conclusion?.let { c -> " / $c" } ?: ""}") }
        }.trimEnd()
        CiState.SUCCESS -> "CI نجح ✓ (${runs.size} فحصاً كلها ناجحة: ${runs.joinToString("، ") { it.name }})."
        CiState.FAILURE -> buildString {
            appendLine("CI فشل ✗:")
            runs.filter { it.conclusion !in setOf("success", "neutral", "skipped") }
                .forEach { appendLine("• ${it.name}: ${it.conclusion ?: it.status}${it.htmlUrl?.let { u -> "\n  $u" } ?: ""}") }
        }.trimEnd()
    }
}

data class WorkflowRunInfo(
    val id: Long,
    val name: String,
    val status: String,
    val conclusion: String?,
    val htmlUrl: String?,
    val headSha: String?
)

data class ArtifactInfo(
    val name: String,
    val sizeBytes: Long,
    val downloadUrl: String?,
    val expired: Boolean
)

/** تحليل ردود GitHub Actions/check-runs — نقي وقابل للاختبار. */
object GitHubCiParsing {
    fun checkRuns(body: String): CiSummary {
        val array = runCatching { JSONObject(body).optJSONArray("check_runs") }.getOrNull()
            ?: return CiSummary(CiState.NONE, emptyList())
        val runs = (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            CheckRunInfo(
                name = item.optString("name").ifBlank { "فحص" },
                status = item.optString("status").ifBlank { "unknown" },
                conclusion = item.optString("conclusion").takeIf { it.isNotBlank() && it != "null" },
                htmlUrl = item.optString("html_url").takeIf(String::isNotBlank)
            )
        }
        if (runs.isEmpty()) return CiSummary(CiState.NONE, runs)
        val state = when {
            runs.any { it.status != "completed" } -> CiState.RUNNING
            runs.all { it.conclusion in setOf("success", "neutral", "skipped") } -> CiState.SUCCESS
            else -> CiState.FAILURE
        }
        return CiSummary(state, runs)
    }

    fun workflowRuns(body: String): List<WorkflowRunInfo> {
        val array = runCatching { JSONObject(body).optJSONArray("workflow_runs") }.getOrNull()
            ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            WorkflowRunInfo(
                id = item.optLong("id", -1L),
                name = item.optString("name").ifBlank { "workflow" },
                status = item.optString("status"),
                conclusion = item.optString("conclusion").takeIf { it.isNotBlank() && it != "null" },
                htmlUrl = item.optString("html_url").takeIf(String::isNotBlank),
                headSha = item.optString("head_sha").takeIf(String::isNotBlank)
            )
        }.filter { it.id > 0 }
    }

    fun artifacts(body: String): List<ArtifactInfo> {
        val array = runCatching { JSONObject(body).optJSONArray("artifacts") }.getOrNull()
            ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            ArtifactInfo(
                name = item.optString("name").ifBlank { "artifact" },
                sizeBytes = item.optLong("size_in_bytes", 0L),
                downloadUrl = item.optString("archive_download_url").takeIf(String::isNotBlank),
                expired = item.optBoolean("expired", false)
            )
        }
    }
}

data class RepairStepResult(
    val fix: SafeFixKind?,
    val title: String,
    val ok: Boolean,
    /** ما فُعل فعلاً وكيف تُحقق منه، أو سبب الفشل الدقيق. */
    val detail: String
)

object RepairReportRenderer {
    fun findings(findings: List<Finding>): String =
        if (findings.isEmpty()) "لا مشكلات مكتشفة في الفحوصات التي أجريتها."
        else findings.joinToString("\n") { finding ->
            val mark = when (finding.severity) {
                FindingSeverity.ERROR -> "✗"
                FindingSeverity.WARN -> "⚠"
                FindingSeverity.INFO -> "•"
            }
            "$mark ${finding.title}\n  الدليل: ${finding.evidence}"
        }

    fun steps(steps: List<RepairStepResult>): String =
        if (steps.isEmpty()) "لم أنفّذ أي إصلاح فوري (لا إصلاح آمن منطبق على ما وجدته)."
        else steps.joinToString("\n") { step ->
            "${if (step.ok) "✓" else "✗"} ${step.title}: ${step.detail}"
        }
}
