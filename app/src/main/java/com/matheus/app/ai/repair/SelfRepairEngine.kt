package com.matheus.app.ai.repair

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import com.matheus.app.ai.AiModelResolver
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.DefaultAiHttpTransport
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.ProviderConfig
import com.matheus.app.ai.ProviderReadinessStore
import com.matheus.app.ai.computer.AgentActivityBus
import com.matheus.app.ai.computer.EventStatus
import com.matheus.app.ai.workshop.GitHubClient
import com.matheus.app.ai.workshop.GitHubRequests
import com.matheus.app.ai.workshop.GitHubTokenVault
import com.matheus.app.ai.workshop.PermissionGate
import com.matheus.app.background.AssistantNotifications
import com.matheus.app.background.MatheusBackgroundService
import com.matheus.app.frida.FridaEventStore
import com.matheus.app.frida.LocalGadgetRuntime
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * محرك الإصلاح الذاتي: تشخيص حقيقي من حالة التطبيق الفعلية، إصلاحات
 * آمنة فورية تُنفَّذ ويُتحقق منها، ومسار كودي عبر GitHub (فرع + PR +
 * متابعة CI + تنزيل أرتيفاكت) بعد إذن آرام عبر [PermissionGate].
 *
 * افتراضات الواجهات (عامل المزودين يطوّرها بالتوازي): أعتمد فقط على
 * AiProviderClient.test وProviderReadinessStore.readiness/record و
 * ApiKeyVault.state/masked وMatheuxSettingsStore — وكلها ملفوفة بـ
 * runCatching حتى لا ينهار المسار إن تغيّرت تفاصيلها.
 */
class SelfRepairEngine(context: Context) {
    private val app = context.applicationContext
    private val vault = ApiKeyVault(app)
    private val settings = MatheuxSettingsStore(app)
    private val readinessStore = ProviderReadinessStore(app)
    private val githubVault = GitHubTokenVault(app)
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val logDir = File(app.filesDir, "self-repair").apply { mkdirs() }

    data class RepairOutcome(
        val text: String,
        val suggestions: List<String> = emptyList(),
        val awaitingGitHubConfirm: Boolean = false,
        val navToSettings: Boolean = false
    )

    private data class ProviderDiag(
        val provider: AiProvider,
        val keyState: ApiKeyVault.KeyState,
        val masked: String,
        val keyIds: List<String>,
        val savedModelRaw: String?,
        val resolvedModel: String,
        val readinessLabel: String,
        val ready: Boolean,
        val connectionNote: String?
    )

    private data class Diagnosis(
        val findings: List<Finding>,
        val providers: List<ProviderDiag>,
        val selected: AiProvider,
        val sections: String,
        val corruptSettings: List<String>
    )

    suspend fun handle(
        request: RepairRequest,
        onStep: (String) -> Unit = {}
    ): RepairOutcome {
        val outcome = when (request.kind) {
            RepairRequestKind.DIAGNOSE -> diagnoseOnly(request, onStep)
            RepairRequestKind.FIX -> fix(request, onStep)
            RepairRequestKind.GITHUB_CONFIRM -> confirmGitHub(onStep)
            RepairRequestKind.GITHUB_STATUS -> githubStatus(onStep)
            RepairRequestKind.GITHUB_CANCEL -> {
                val had = prefs.contains(KEY_PENDING_PROPOSAL)
                prefs.edit().remove(KEY_PENDING_PROPOSAL).remove(KEY_PENDING_META).apply()
                RepairOutcome(
                    if (had) "أُلغي مقترح إصلاح GitHub المعلّق؛ لم يُنشأ أي فرع أو PR."
                    else "لا يوجد مقترح إصلاح GitHub معلّق لإلغائه.",
                    suggestions = listOf("شخّص التطبيق", "مساعدة")
                )
            }
        }
        return outcome.copy(text = SecretRedactor.redact(outcome.text))
    }

    // ------------------------------------------------------------------
    // التشخيص
    // ------------------------------------------------------------------

    private fun diagnoseOnly(request: RepairRequest, onStep: (String) -> Unit): RepairOutcome {
        onStep("أجمع حالة التطبيق الحقيقية…")
        val diagnosis = diagnose()
        log("diagnose", true, "findings=${diagnosis.findings.size}")
        return RepairOutcome(
            buildString {
                appendLine("تشخيص Matheus (أدلة حقيقية من حالة التطبيق الآن):")
                appendLine()
                appendLine(diagnosis.sections)
                appendLine()
                appendLine("النتائج:")
                appendLine(RepairReportRenderer.findings(diagnosis.findings))
                appendLine()
                appendLine("لم أنفّذ أي إصلاح في وضع التشخيص. قل «أصلح المشكلة» وسأنفّذ الإصلاحات الآمنة وأتحقق منها، أو حدّد المشكلة بالضبط.")
            }.trimEnd(),
            suggestions = listOf("أصلح المشكلة", "مساعدة"),
            navToSettings = diagnosis.findings.any { it.category == ProblemCategory.PERMISSION }
        )
    }

    private fun diagnose(): Diagnosis {
        val findings = mutableListOf<Finding>()
        val sections = StringBuilder()

        // التطبيق والجهاز
        val pkg = runCatching { app.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
        val versionCode = pkg?.let {
            if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
        }
        sections.appendLine("التطبيق والجهاز:")
        sections.appendLine(
            "• Matheus ${pkg?.versionName ?: "?"} (code ${versionCode ?: "?"}) على ${Build.MANUFACTURER} ${Build.MODEL}، " +
                "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})، ABI: ${Build.SUPPORTED_ABIS.joinToString()}"
        )

        // إعدادات تالفة (تُقرأ الخام قبل أي ترحيل/إعادة كتابة)
        val corrupt = corruptSettingsEntries()
        if (corrupt.isNotEmpty()) {
            findings += Finding(
                "settings-corrupt", ProblemCategory.SETTINGS_CORRUPT, FindingSeverity.ERROR,
                "إعدادات محفوظة تالفة/غير صالحة",
                corrupt.joinToString("؛ "),
                SafeFixKind.RESET_CORRUPT_SETTINGS
            )
        }

        // المزودون والمفاتيح والنماذج والجاهزية (وجود المفتاح فقط، لا قيمته)
        val selected = settings.provider()
        val rawPrefs = app.getSharedPreferences("matheux_settings", Context.MODE_PRIVATE)
        val providers = AiProvider.values().map { provider ->
            val keyId = settings.keyId(provider)
            val state = runCatching { vault.state(provider, keyId) }
                .getOrDefault(ApiKeyVault.KeyState.UNREADABLE)
            val savedRaw = rawPrefs.getString("model:${provider.name}", null)
            val readiness = runCatching {
                readinessStore.readiness(provider, settings.model(provider), keyId, vault)
            }.getOrNull()
            ProviderDiag(
                provider = provider,
                keyState = state,
                masked = runCatching { vault.masked(provider, keyId) }.getOrDefault("غير معروف"),
                keyIds = runCatching { vault.ids(provider) }.getOrDefault(emptyList()),
                savedModelRaw = savedRaw,
                resolvedModel = settings.model(provider),
                readinessLabel = readiness?.arabicLabel() ?: "حالة الجاهزية غير متاحة",
                ready = readiness?.isReady == true,
                connectionNote = settings.connection(provider)
            )
        }
        sections.appendLine()
        sections.appendLine("المزودون (المختار: ${selected.title}):")
        providers.filter { it.provider == selected || it.keyState != ApiKeyVault.KeyState.MISSING }
            .forEach { diag ->
                sections.appendLine(
                    "• ${diag.provider.title}${if (diag.provider == selected) " (المختار)" else ""}: " +
                        "المفتاح ${diag.masked}، النموذج المحفوظ «${diag.savedModelRaw ?: "—"}» ← المستخدم «${diag.resolvedModel}»، " +
                        diag.readinessLabel +
                        (diag.connectionNote?.let { "، آخر اتصال مسجل: $it" } ?: "")
                )
            }
        val noKeyCount = providers.count { it.keyState == ApiKeyVault.KeyState.MISSING && it.provider != selected }
        if (noKeyCount > 0) sections.appendLine("• $noKeyCount مزوداً آخر بلا مفتاح محفوظ.")

        val selectedDiag = providers.first { it.provider == selected }
        val fallback = SafeFixPlanner.chooseProviderFallback(
            selected.name,
            providers.map { ProviderCandidate(it.provider.name, it.provider.title, it.keyState == ApiKeyVault.KeyState.SAVED, it.ready) }
        )
        when (selectedDiag.keyState) {
            ApiKeyVault.KeyState.MISSING -> findings += Finding(
                "provider-no-key", ProblemCategory.PROVIDER, FindingSeverity.ERROR,
                "لا مفتاح محفوظ للمزود المختار ${selected.title}",
                "حالة الخزنة: غير محفوظ (معرّفات محفوظة: ${selectedDiag.keyIds.joinToString().ifBlank { "لا شيء" }})",
                if (fallback != null) SafeFixKind.SWITCH_PROVIDER else null
            )
            ApiKeyVault.KeyState.UNREADABLE -> findings += Finding(
                "provider-key-unreadable", ProblemCategory.PROVIDER, FindingSeverity.ERROR,
                "مفتاح ${selected.title} محفوظ لكن تعذّر فك تشفيره",
                "حالة الخزنة: غير قابل للقراءة (تغيّر Keystore؟)؛ المفتاح لم يُحذف",
                if (fallback != null) SafeFixKind.SWITCH_PROVIDER else null
            )
            ApiKeyVault.KeyState.SAVED -> {
                if (!selectedDiag.ready) {
                    val failed = selectedDiag.readinessLabel.contains("فشل")
                    findings += Finding(
                        "provider-untested", ProblemCategory.PROVIDER,
                        if (failed) FindingSeverity.ERROR else FindingSeverity.WARN,
                        if (failed) "آخر اختبار اتصال لـ${selected.title} فشل" else "${selected.title} لم يُختبر اتصاله فعلياً بعد",
                        selectedDiag.readinessLabel,
                        SafeFixKind.RETEST_PROVIDER
                    )
                }
            }
        }
        AiModelResolver.migrationNotice(selected, selectedDiag.savedModelRaw)?.let { notice ->
            findings += Finding(
                "model-deprecated", ProblemCategory.MODEL, FindingSeverity.INFO,
                "نموذج محفوظ مُوقف لدى ${selected.title}", notice, null
            )
        }

        // GitHub
        sections.appendLine()
        sections.appendLine(
            "GitHub: " + if (runCatching { githubVault.hasToken() }.getOrDefault(false)) {
                "متصل (${runCatching { githubVault.source() }.getOrDefault("توكن")}، ${runCatching { githubVault.masked() }.getOrDefault("••••")})"
            } else "غير متصل (لا PAT ولا توكن OAuth محفوظ)"
        )

        // Gadget / Frida
        val gadget = runCatching { LocalGadgetRuntime(app).status() }.getOrNull()
        sections.appendLine()
        if (gadget != null) {
            sections.appendLine(
                "Frida Gadget: الحالة ${gadget.state}، جاهز=${gadget.ready}، محمّل=${gadget.loaded}، " +
                    "الإصدار ${gadget.gadgetVersion}، ABI ${gadget.abi ?: "?"}، أحداث مسجلة ${gadget.eventCount}"
            )
            sections.appendLine("• ${gadget.message}")
            when {
                gadget.state.name in setOf("DOWNLOAD_FAILED", "INVALID_PACKAGE", "EXTRACTION_FAILED", "SCRIPT_FAILED") ->
                    findings += Finding(
                        "gadget-failed", ProblemCategory.GADGET, FindingSeverity.ERROR,
                        "حالة Gadget عالقة/فاشلة (${gadget.state})", gadget.message,
                        SafeFixKind.RESET_GADGET
                    )
                gadget.state.name == "ABI_MISMATCH" ->
                    findings += Finding(
                        "gadget-abi", ProblemCategory.GADGET, FindingSeverity.ERROR,
                        "ABI الجهاز غير متوافق مع Gadget", gadget.message, null
                    )
                !gadget.ready && !gadget.loaded ->
                    findings += Finding(
                        "gadget-not-ready", ProblemCategory.GADGET, FindingSeverity.WARN,
                        "Gadget غير جاهز بعد", gadget.message, SafeFixKind.ENSURE_GADGET
                    )
            }
        } else {
            sections.appendLine("Frida Gadget: تعذّرت قراءة الحالة.")
        }

        // الأذونات
        val notifications = Build.VERSION.SDK_INT < 33 ||
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val mic = app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val overlay = runCatching { AssistantNotifications.canOverlay(app) }.getOrDefault(false)
        sections.appendLine()
        sections.appendLine(
            "الأذونات: إشعارات=${yesNo(notifications)}، ميكروفون=${yesNo(mic)}، ظهور فوق التطبيقات=${yesNo(overlay)}"
        )
        if (!notifications) findings += Finding(
            "perm-notifications", ProblemCategory.PERMISSION, FindingSeverity.WARN,
            "إذن الإشعارات غير ممنوح", "POST_NOTIFICATIONS مرفوض؛ رسائل Matheux لن تظهر كإشعارات هاتف",
            SafeFixKind.PERMISSION_GUIDANCE
        )
        if (!mic) findings += Finding(
            "perm-mic", ProblemCategory.PERMISSION, FindingSeverity.INFO,
            "إذن الميكروفون غير ممنوح", "RECORD_AUDIO مرفوض؛ المحادثة الصوتية لن تعمل حتى يُمنح",
            SafeFixKind.PERMISSION_GUIDANCE
        )
        if (!overlay) findings += Finding(
            "perm-overlay", ProblemCategory.PERMISSION, FindingSeverity.INFO,
            "إذن الظهور فوق التطبيقات غير ممنوح (اختياري)",
            "البانر المنبثق فوق التطبيقات الأخرى معطّل؛ الإشعارات العادية تعمل بدونه",
            SafeFixKind.PERMISSION_GUIDANCE
        )

        // خدمة الخلفية
        val backgroundRunning = isBackgroundRunning()
        sections.appendLine("خدمة الخلفية: ${if (backgroundRunning == true) "تعمل" else if (backgroundRunning == false) "لا تعمل" else "تعذّر التحقق من حالتها"}")
        if (backgroundRunning == false) findings += Finding(
            "background-down", ProblemCategory.BACKGROUND, FindingSeverity.WARN,
            "خدمة الخلفية لا تعمل", "MatheusBackgroundService غير موجودة في الخدمات الجارية",
            SafeFixKind.RESTART_BACKGROUND
        )

        // التخزين والكاش
        val cacheBytes = dirSize(app.cacheDir) + (app.externalCacheDir?.let { dirSize(it) } ?: 0L)
        val filesBytes = dirSize(app.filesDir)
        val freeBytes = runCatching { StatFs(app.filesDir.path).availableBytes }.getOrDefault(-1L)
        sections.appendLine()
        sections.appendLine(
            "التخزين: كاش مؤقت ${formatBytes(cacheBytes)}، بيانات التطبيق ${formatBytes(filesBytes)}، " +
                "مساحة حرة ${if (freeBytes >= 0) formatBytes(freeBytes) else "غير معروفة"}"
        )
        if (cacheBytes > 200L * 1024 * 1024) findings += Finding(
            "cache-large", ProblemCategory.STORAGE, FindingSeverity.WARN,
            "الكاش المؤقت كبير", formatBytes(cacheBytes), SafeFixKind.CLEAR_CACHE
        ) else if (cacheBytes > 20L * 1024 * 1024) findings += Finding(
            "cache-medium", ProblemCategory.STORAGE, FindingSeverity.INFO,
            "يوجد كاش مؤقت قابل للمسح", formatBytes(cacheBytes), SafeFixKind.CLEAR_CACHE
        )
        if (freeBytes in 0 until 200L * 1024 * 1024) findings += Finding(
            "storage-low", ProblemCategory.STORAGE, FindingSeverity.ERROR,
            "مساحة التخزين الحرة منخفضة جداً", formatBytes(freeBytes), SafeFixKind.CLEAR_CACHE
        )

        // آخر الأخطاء المسجلة فعلياً
        val busErrors = AgentActivityBus.events.value
            .filter { it.status == EventStatus.FAILED }
            .takeLast(5)
        val fridaErrors = runCatching {
            FridaEventStore.configure(app)
            FridaEventStore.list().filter { entry ->
                val kind = entry.kind.lowercase()
                val message = entry.message.lowercase()
                kind.contains("error") || kind.contains("fail") || kind.contains("storage-limit") ||
                    message.contains("فشل") || message.contains("exception") || message.contains("error")
            }.takeLast(5)
        }.getOrDefault(emptyList())
        val lastCrashMs = app.getSharedPreferences("matheus_crash_guard", Context.MODE_PRIVATE)
            .getLong("last_crash_ms", 0L)
        sections.appendLine()
        sections.appendLine("آخر الأخطاء المسجلة:")
        if (busErrors.isEmpty() && fridaErrors.isEmpty() && lastCrashMs == 0L) {
            sections.appendLine("• لا أخطاء مسجلة في سجل نشاط الوكلاء ولا أحداث Frida ولا حارس الانهيار.")
        }
        busErrors.forEach {
            sections.appendLine("• [وكيل ${it.agentId} ${formatTime(it.timestampMs)}] ${it.detail.take(300)}")
        }
        fridaErrors.forEach {
            sections.appendLine("• [Frida/${it.kind} ${formatTime(it.time)}] ${it.message.take(300)}")
        }
        if (lastCrashMs > 0L) {
            sections.appendLine("• آخر انهيار مسجل بحارس الانهيار: ${formatTime(lastCrashMs)}")
            if (System.currentTimeMillis() - lastCrashMs < 24L * 60 * 60 * 1000) {
                findings += Finding(
                    "recent-crash", ProblemCategory.CODE_BUG, FindingSeverity.WARN,
                    "انهيار حديث للتطبيق", "آخر انهيار ${formatTime(lastCrashMs)} (خلال 24 ساعة)", null
                )
            }
        }
        if (busErrors.isNotEmpty()) findings += Finding(
            "agent-errors", ProblemCategory.CODE_BUG, FindingSeverity.WARN,
            "أخطاء وكلاء مسجلة حديثاً",
            "${busErrors.size} حدث فشل في سجل النشاط، آخرها: ${busErrors.last().detail.take(200)}", null
        )

        return Diagnosis(findings, providers, selected, sections.toString().trimEnd(), corrupt)
    }

    /** مدخلات إعدادات غير صالحة فعلاً (نوع/قيمة)، بصيغة وصفية بلا أسرار. */
    private fun corruptSettingsEntries(): List<String> {
        val prefs = app.getSharedPreferences("matheux_settings", Context.MODE_PRIVATE)
        val corrupt = mutableListOf<String>()
        prefs.all.forEach { (key, value) ->
            when {
                key == "provider" -> {
                    val name = value as? String
                    if (name == null || AiProvider.values().none { it.name == name }) {
                        corrupt += "provider=«$value» ليس مزوداً معروفاً"
                    }
                }
                key.startsWith("model:") -> {
                    val model = value as? String
                    if (model.isNullOrBlank() || model.length > 160 || model.any { it.isWhitespace() || it.isISOControl() }) {
                        corrupt += "$key=«${model?.take(40)}» نموذج غير صالح"
                    }
                }
                key.startsWith("key:") -> {
                    val keyId = value as? String
                    if (keyId.isNullOrBlank() || keyId.length > 40) {
                        corrupt += "$key معرّف مفتاح غير صالح"
                    }
                }
                key.startsWith("connection:") && value !is String ->
                    corrupt += "$key نوعه غير نصي"
            }
        }
        return corrupt
    }

    // ------------------------------------------------------------------
    // الإصلاح الفوري الآمن
    // ------------------------------------------------------------------

    private suspend fun fix(request: RepairRequest, onStep: (String) -> Unit): RepairOutcome {
        onStep("أشخّص أولاً من حالة التطبيق الحقيقية…")
        val before = diagnose()
        val categories = SelfRepairClassifier.classifyText(request.problem)
        val plan = SafeFixPlanner.plan(before.findings, categories).toMutableList()
        // مشكلة تخزين مذكورة صراحة: مسح الكاش آمن حتى لو كان صغيراً.
        if (ProblemCategory.STORAGE in categories && SafeFixKind.CLEAR_CACHE !in plan) {
            plan += SafeFixKind.CLEAR_CACHE
        }
        // مشكلة خلفية/إشعارات مذكورة: إعادة تشغيل الخدمة آمنة.
        if ((ProblemCategory.BACKGROUND in categories || ProblemCategory.PERMISSION in categories) &&
            SafeFixKind.RESTART_BACKGROUND !in plan
        ) {
            plan += SafeFixKind.RESTART_BACKGROUND
        }

        val steps = mutableListOf<RepairStepResult>()
        var providerTestFailed = false
        for (fixKind in plan) {
            onStep("أنفّذ: ${fixTitle(fixKind)}…")
            val step = runCatching { executeFix(fixKind, before, categories) }
                .getOrElse { error ->
                    RepairStepResult(fixKind, fixTitle(fixKind), false,
                        "فشل التنفيذ: ${error.message ?: error.javaClass.simpleName}")
                }
            steps += step
            log("fix:${fixKind.name}", step.ok, step.detail)
            if (fixKind == SafeFixKind.RETEST_PROVIDER && !step.ok) providerTestFailed = true
            // اختبار المختار فشل وهناك بديل: جرّب التبديل حتى لو لم يكن مخططاً.
            if (providerTestFailed && SafeFixKind.SWITCH_PROVIDER !in plan) {
                onStep("أجرّب مزوداً بديلاً جاهزاً…")
                val switchStep = runCatching { executeFix(SafeFixKind.SWITCH_PROVIDER, before, categories) }
                    .getOrElse { RepairStepResult(SafeFixKind.SWITCH_PROVIDER, fixTitle(SafeFixKind.SWITCH_PROVIDER), false, it.message ?: "فشل") }
                steps += switchStep
                log("fix:SWITCH_PROVIDER", switchStep.ok, switchStep.detail)
                providerTestFailed = false
            }
        }

        onStep("أعيد التشخيص للتحقق من النتيجة…")
        val after = diagnose()
        val remaining = after.findings.filter { it.severity != FindingSeverity.INFO }
        val resolvedIds = before.findings.map { it.id }.toSet() - after.findings.map { it.id }.toSet()

        val wantsCodeFix = ProblemCategory.CODE_BUG in categories ||
            ProblemCategory.GITHUB in categories ||
            request.problem.contains("كود") || request.repoSlug != null
        val unexplainedErrors = remaining.any { it.category == ProblemCategory.CODE_BUG }
        var githubSection = ""
        var awaitingConfirm = false
        if (wantsCodeFix || unexplainedErrors) {
            onStep("أجهّز مسار الإصلاح الكودي عبر GitHub…")
            val prepared = prepareGitHubProposal(request, after, onStep)
            githubSection = prepared.first
            awaitingConfirm = prepared.second
        }

        val navSettings = remaining.any {
            it.category == ProblemCategory.PERMISSION ||
                (it.category == ProblemCategory.PROVIDER && it.fix == null)
        }
        return RepairOutcome(
            buildString {
                appendLine("نتيجة الإصلاح الذاتي:")
                appendLine()
                appendLine("ما وجدته (تشخيص بأدلة):")
                appendLine(RepairReportRenderer.findings(before.findings))
                appendLine()
                appendLine("ما نفّذته فعلاً وتحققت منه:")
                appendLine(RepairReportRenderer.steps(steps))
                if (resolvedIds.isNotEmpty()) {
                    appendLine()
                    appendLine("زالت بعد الإصلاح (بإعادة التشخيص): ${resolvedIds.size} نتيجة.")
                }
                appendLine()
                if (remaining.isEmpty()) {
                    appendLine("إعادة التشخيص بعد الإصلاح: لا مشكلات متبقية في الفحوصات التي أجريتها ✓")
                } else {
                    appendLine("ما تبقّى بعد إعادة التشخيص:")
                    appendLine(RepairReportRenderer.findings(remaining))
                }
                if (githubSection.isNotBlank()) {
                    appendLine()
                    appendLine(githubSection)
                }
                appendLine()
                appendLine(
                    "حدود الصدق: أصلح داخل التطبيق ما يمكن إصلاحه (إعدادات/كاش/خدمة/مزود/Gadget). " +
                        "أي عطل كودي في Matheus نفسه لا يُصلَح داخل APK المثبت؛ يصل كنسخة جديدة عبر فرع وPR وCI على GitHub ثم تثبّتها بإذنك."
                )
            }.trimEnd(),
            suggestions = buildList {
                if (awaitingConfirm) add("نفّذ الإصلاح على GitHub")
                add("شخّص التطبيق")
                add("مساعدة")
            },
            awaitingGitHubConfirm = awaitingConfirm,
            navToSettings = navSettings
        )
    }

    private fun fixTitle(kind: SafeFixKind): String = when (kind) {
        SafeFixKind.RESET_CORRUPT_SETTINGS -> "إصلاح الإعدادات التالفة"
        SafeFixKind.RETEST_PROVIDER -> "إعادة اختبار اتصال المزود"
        SafeFixKind.SWITCH_PROVIDER -> "التبديل لمزود بديل"
        SafeFixKind.RESET_GADGET -> "إعادة تهيئة حالة Gadget العالقة"
        SafeFixKind.ENSURE_GADGET -> "تجهيز Gadget والتحقق منه"
        SafeFixKind.CLEAR_CACHE -> "مسح الكاش المؤقت"
        SafeFixKind.RESTART_BACKGROUND -> "إعادة تشغيل خدمة الخلفية"
        SafeFixKind.PERMISSION_GUIDANCE -> "معالجة الأذونات الناقصة"
    }

    private suspend fun executeFix(
        kind: SafeFixKind,
        diagnosis: Diagnosis,
        categories: Set<ProblemCategory>
    ): RepairStepResult = when (kind) {
        SafeFixKind.RESET_CORRUPT_SETTINGS -> resetCorruptSettings(diagnosis)
        SafeFixKind.RETEST_PROVIDER -> retestProvider(diagnosis.selected)
        SafeFixKind.SWITCH_PROVIDER -> switchProvider(diagnosis)
        SafeFixKind.RESET_GADGET -> resetGadget()
        SafeFixKind.ENSURE_GADGET -> ensureGadget()
        SafeFixKind.CLEAR_CACHE -> clearCache()
        SafeFixKind.RESTART_BACKGROUND -> restartBackground()
        SafeFixKind.PERMISSION_GUIDANCE -> permissionGuidance(categories)
    }

    private fun resetCorruptSettings(diagnosis: Diagnosis): RepairStepResult {
        val prefs = app.getSharedPreferences("matheux_settings", Context.MODE_PRIVATE)
        // نسخة احتياطية من القيم التالفة قبل أي تعديل (ليست أسراراً، لكن للاسترجاع).
        val backup = JSONObject()
        prefs.all.forEach { (key, value) -> backup.put(key, value?.toString()) }
        val backupFile = File(logDir, "settings-backup-${System.currentTimeMillis()}.json")
        backupFile.writeText(SecretRedactor.redact(backup.toString(2)), Charsets.UTF_8)

        val editor = prefs.edit()
        val providerRaw = prefs.all["provider"] as? String
        val providerValid = providerRaw != null && AiProvider.values().any { it.name == providerRaw }
        if (!providerValid) editor.putString("provider", AiProvider.GEMINI.name)
        prefs.all.keys.filter { it.startsWith("model:") }.forEach { key ->
            val model = prefs.all[key] as? String
            if (model.isNullOrBlank() || model.length > 160 || model.any { it.isWhitespace() || it.isISOControl() }) {
                val provider = runCatching { AiProvider.valueOf(key.removePrefix("model:")) }.getOrNull()
                if (provider != null) editor.putString(key, provider.defaultModel) else editor.remove(key)
            }
        }
        prefs.all.keys.filter { it.startsWith("key:") }.forEach { key ->
            val keyId = prefs.all[key] as? String
            if (keyId.isNullOrBlank() || keyId.length > 40) editor.putString(key, "default")
        }
        prefs.all.keys.filter { it.startsWith("connection:") && prefs.all[it] !is String }
            .forEach { editor.remove(it) }
        val committed = editor.commit()
        val stillCorrupt = corruptSettingsEntries()
        val ok = committed && stillCorrupt.isEmpty()
        return RepairStepResult(
            SafeFixKind.RESET_CORRUPT_SETTINGS, fixTitle(SafeFixKind.RESET_CORRUPT_SETTINGS), ok,
            if (ok) "أعدت ${diagnosis.corruptSettings.size} قيمة تالفة لافتراضي آمن بعد نسخة احتياطية (${backupFile.name})، " +
                "وتحققت بإعادة القراءة: لا قيم تالفة متبقية. مفاتيح API لم تُمس."
            else "تعذّر إكمال الإصلاح؛ المتبقي: ${stillCorrupt.joinToString("؛ ")} (النسخة الاحتياطية: ${backupFile.name})"
        )
    }

    private fun retestProvider(provider: AiProvider): RepairStepResult {
        val keyId = settings.keyId(provider)
        val config = ProviderConfig(provider, settings.model(provider), keyId)
        val result = AiProviderClient(vault).test(config)
        runCatching { readinessStore.record(config, vault.get(provider, keyId), result) }
        runCatching { settings.setConnection(provider, result.message) }
        if (result.ok) {
            val used = result.modelUsed
            var note = result.message
            if (used != null && used != config.model) {
                settings.select(provider, used, keyId)
                val verified = settings.model(provider) == used
                note += if (verified) " حُفظ النموذج البديل «$used» وتحققت من قراءته."
                else " تنبيه: تعذّر التحقق من حفظ النموذج البديل."
            }
            return RepairStepResult(SafeFixKind.RETEST_PROVIDER, fixTitle(SafeFixKind.RETEST_PROVIDER), true, note)
        }
        return RepairStepResult(
            SafeFixKind.RETEST_PROVIDER, fixTitle(SafeFixKind.RETEST_PROVIDER), false,
            "اختبار حقيقي فشل: ${result.message}" +
                (result.errorKind?.let { " (تصنيف: $it${result.httpCode?.let { code -> "، HTTP $code" } ?: ""})" } ?: "")
        )
    }

    private fun switchProvider(diagnosis: Diagnosis): RepairStepResult {
        val current = diagnosis.selected
        val fallback = SafeFixPlanner.chooseProviderFallback(
            current.name,
            diagnosis.providers.map {
                ProviderCandidate(it.provider.name, it.provider.title, it.keyState == ApiKeyVault.KeyState.SAVED, it.ready)
            }
        ) ?: return RepairStepResult(
            SafeFixKind.SWITCH_PROVIDER, fixTitle(SafeFixKind.SWITCH_PROVIDER), false,
            "لا مزود بديل بمفتاح محفوظ للتبديل إليه؛ أضف مفتاح مزود آخر من الإعدادات ← مزودو AI."
        )
        val target = AiProvider.valueOf(fallback.providerName)
        val keyId = settings.keyId(target)
        val config = ProviderConfig(target, settings.model(target), keyId)
        val result = AiProviderClient(vault).test(config)
        runCatching { readinessStore.record(config, vault.get(target, keyId), result) }
        if (!result.ok) {
            return RepairStepResult(
                SafeFixKind.SWITCH_PROVIDER, fixTitle(SafeFixKind.SWITCH_PROVIDER), false,
                "اختبرت البديل ${target.title} فعلياً قبل التبديل وفشل أيضاً: ${result.message} لم أبدّل شيئاً."
            )
        }
        val model = result.modelUsed ?: config.model
        settings.select(target, model, keyId)
        val verified = settings.provider() == target && settings.model(target) == model
        return RepairStepResult(
            SafeFixKind.SWITCH_PROVIDER, fixTitle(SafeFixKind.SWITCH_PROVIDER), verified,
            if (verified) "بدّلت من ${current.title} إلى ${target.title} بنموذج «$model» بعد اختبار اتصال ناجح فعلي، وتحققت من حفظ الاختيار."
            else "نجح اختبار ${target.title} لكن تعذّر التحقق من حفظ التبديل."
        )
    }

    private fun resetGadget(): RepairStepResult {
        val runtime = LocalGadgetRuntime(app)
        val beforeStatus = runtime.status()
        if (beforeStatus.loaded) {
            return RepairStepResult(
                SafeFixKind.RESET_GADGET, fixTitle(SafeFixKind.RESET_GADGET), false,
                "Gadget محمّل حالياً داخل العملية؛ لا أوقفه قسراً حتى لا أكسر الجلسة. أوقفه من شاشة Frida ثم أعد طلب الإصلاح."
            )
        }
        val failureFile = File(app.filesDir, "frida/local-gadget/download-failure.txt")
        val removed = if (failureFile.isFile) failureFile.delete() else false
        val afterStatus = LocalGadgetRuntime(app).status()
        val ok = afterStatus.state.name !in setOf("DOWNLOAD_FAILED", "INVALID_PACKAGE", "EXTRACTION_FAILED", "SCRIPT_FAILED")
        return RepairStepResult(
            SafeFixKind.RESET_GADGET, fixTitle(SafeFixKind.RESET_GADGET), ok,
            "كانت الحالة ${beforeStatus.state}؛ ${if (removed) "حذفت علامة الفشل العالقة" else "لا علامة فشل محفوظة"} " +
                "وأعدت التهيئة: الحالة الآن ${afterStatus.state}، جاهز=${afterStatus.ready}. ${afterStatus.message}"
        )
    }

    private fun ensureGadget(): RepairStepResult {
        val runtime = LocalGadgetRuntime(app)
        val result = runtime.ensureReady()
        return result.fold(
            { status ->
                RepairStepResult(
                    SafeFixKind.ENSURE_GADGET, fixTitle(SafeFixKind.ENSURE_GADGET), status.ready,
                    "جهّزت Gadget (المدمج أولاً، والتنزيل الرسمي عند الحاجة فقط): الحالة ${status.state}، " +
                        "جاهز=${status.ready}، الإصدار ${status.gadgetVersion}. ${status.message}"
                )
            },
            { error ->
                RepairStepResult(
                    SafeFixKind.ENSURE_GADGET, fixTitle(SafeFixKind.ENSURE_GADGET), false,
                    "فشل تجهيز Gadget: ${error.message ?: error.javaClass.simpleName}"
                )
            }
        )
    }

    private fun clearCache(): RepairStepResult {
        val before = dirSize(app.cacheDir) + (app.externalCacheDir?.let { dirSize(it) } ?: 0L)
        var deleted = 0
        listOfNotNull(app.cacheDir, app.externalCacheDir).forEach { dir ->
            dir.listFiles()?.forEach { child -> if (deleteRecursively(child)) deleted++ }
        }
        val after = dirSize(app.cacheDir) + (app.externalCacheDir?.let { dirSize(it) } ?: 0L)
        val ok = after < before || before == 0L
        return RepairStepResult(
            SafeFixKind.CLEAR_CACHE, fixTitle(SafeFixKind.CLEAR_CACHE), ok,
            "مسحت الكاش المؤقت فقط (لا بيانات ولا مفاتيح): كان ${formatBytes(before)} وأصبح ${formatBytes(after)} " +
                "بعد حذف $deleted عنصراً، وتحققت بإعادة القياس."
        )
    }

    private suspend fun restartBackground(): RepairStepResult {
        MatheusBackgroundService.stop(app)
        delay(600)
        MatheusBackgroundService.start(app)
        delay(900)
        val running = isBackgroundRunning()
        return RepairStepResult(
            SafeFixKind.RESTART_BACKGROUND, fixTitle(SafeFixKind.RESTART_BACKGROUND), running != false,
            when (running) {
                true -> "أوقفت خدمة الخلفية وأعدت تشغيلها، وتحققت أنها موجودة في الخدمات الجارية."
                false -> "أعدت تشغيل خدمة الخلفية لكنها غير ظاهرة في الخدمات الجارية؛ قد تكون قيود بطارية الشركة المصنّعة توقفها — " +
                    "استثنِ Matheus من تحسين البطارية من إعدادات الهاتف ← التطبيقات ← Matheus ← البطارية."
                null -> "أوقفت خدمة الخلفية وأعدت تشغيلها؛ تعذّر التحقق الآلي من حالتها على هذا الجهاز."
            }
        )
    }

    private fun permissionGuidance(categories: Set<ProblemCategory>): RepairStepResult {
        val notes = mutableListOf<String>()
        val notifications = Build.VERSION.SDK_INT < 33 ||
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val mic = app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val overlay = runCatching { AssistantNotifications.canOverlay(app) }.getOrDefault(false)
        if (!notifications) notes += "الإشعارات: افتح إعدادات الهاتف ← التطبيقات ← Matheus ← الإشعارات وفعّلها (لا أستطيع منحها بنفسي؛ النظام يشترط موافقتك)."
        if (!mic) notes += "الميكروفون: اضغط أيقونة الميكروفون في المحادثة واسمح عند ظهور طلب النظام، أو من إعدادات الهاتف ← التطبيقات ← Matheus ← الأذونات ← الميكروفون."
        if (!overlay) {
            val opened = runCatching {
                app.startActivity(AssistantNotifications.overlayPermissionIntent(app)); true
            }.getOrDefault(false)
            notes += if (opened) "الظهور فوق التطبيقات (اختياري للبانر المنبثق): فتحت لك شاشة إذن النظام الآن؛ فعّل «السماح بالظهور فوق التطبيقات الأخرى» لـMatheus ثم عد."
            else "الظهور فوق التطبيقات (اختياري): من إعدادات Matheus داخل التطبيق ← زر «إذن الإشعار المنبثق فوق التطبيقات»."
        }
        if (notes.isEmpty()) {
            return RepairStepResult(
                SafeFixKind.PERMISSION_GUIDANCE, fixTitle(SafeFixKind.PERMISSION_GUIDANCE), true,
                "كل الأذونات ذات الصلة ممنوحة فعلاً (إشعارات/ميكروفون/ظهور فوق التطبيقات)؛ تحققت منها مباشرة."
            )
        }
        return RepairStepResult(
            SafeFixKind.PERMISSION_GUIDANCE, fixTitle(SafeFixKind.PERMISSION_GUIDANCE), false,
            notes.joinToString("\n") + "\nلا أدّعي إصلاحها حتى تمنحها أنت؛ بعد المنح قل «شخّص التطبيق» للتحقق."
        )
    }

    // ------------------------------------------------------------------
    // المسار الكودي عبر GitHub
    // ------------------------------------------------------------------

    /**
     * تجهيز مقترح إصلاح كودي وحفظه معلّقاً بانتظار تأكيد آرام.
     * يعيد (نص القسم، هل ينتظر تأكيداً).
     */
    private suspend fun prepareGitHubProposal(
        request: RepairRequest,
        diagnosis: Diagnosis,
        onStep: (String) -> Unit
    ): Pair<String, Boolean> {
        if (!runCatching { githubVault.hasToken() }.getOrDefault(false)) {
            return ("مسار الإصلاح الكودي عبر GitHub متعذر الآن: GitHub غير متصل (لا PAT ولا توكن OAuth محفوظ).\n" +
                "المطلوب منك: أنشئ Personal Access Token من GitHub ← Settings ← Developer settings ← Personal access tokens " +
                "بصلاحية repo (أو fine-grained بصلاحيات Contents وPull requests وActions: قراءة/كتابة على مستودع Matheus)، " +
                "ثم الصقه في إعدادات Matheus ← GitHub (يُحفظ مشفراً). بعدها قل «أصلح المشكلة» مجدداً وسأجهّز فرعاً وPR.") to false
        }
        val provider = settings.provider()
        val keyId = settings.keyId(provider)
        if (!vault.has(provider, keyId)) {
            return ("مسار الإصلاح الكودي متعذر: تجهيز مقترح الكود يحتاج نموذجاً يعمل، ولا مفتاح محفوظاً لـ${provider.title}. " +
                "أضف مفتاحاً من الإعدادات ← مزودو AI أو بدّل لمزود بمفتاح، ثم أعد الطلب.") to false
        }
        val client = GitHubClient.fromVault(githubVault)
        onStep("أتحقق من حساب GitHub والمستودع…")
        val account = client.verifyAccount().getOrElse { error ->
            return ("مسار GitHub متعذر: فشل التحقق من التوكن المحفوظ: ${error.message}\n" +
                "تحقق من PAT وصلاحيته (repo) في إعدادات Matheus ← GitHub.") to false
        }
        val repoRef = resolveRepo(client, request.repoSlug)
            ?: return ("مسار GitHub متعذر: لم أحدّد مستودع Matheus تلقائياً من حساب ${account.login}. " +
                "حدّده صراحة في طلبك مثل: «أصلح المشكلة في مستودع ${account.login}/Matheus».") to false
        val (owner, repo, baseBranch) = repoRef

        onStep("أقرأ شجرة ملفات $owner/$repo@$baseBranch…")
        val tree = client.listTree(owner, repo, baseBranch).getOrElse { error ->
            return ("مسار GitHub متعذر: فشل قراءة شجرة $owner/$repo@$baseBranch: ${error.message}") to false
        }
        val modelClient = AiProviderClient(vault)
        val config = ProviderConfig(provider, settings.model(provider), keyId)
        val diagnosisSummary = buildString {
            appendLine("مشكلة المستخدم: ${request.problem}")
            appendLine("نتائج التشخيص:")
            appendLine(RepairReportRenderer.findings(diagnosis.findings))
        }

        // خطوة 1: النموذج يختار الملفات ذات الصلة من الشجرة الحقيقية.
        onStep("أطلب من ${provider.title} تحديد الملفات ذات الصلة…")
        val selectionPrompt = """
            أنت مهندس إصلاح في مشروع Matheus (Android/Kotlin). اختر حتى 3 ملفات من الشجرة التالية يُحتمل أنها سبب المشكلة وتحتاج تعديلاً.
            رد بـJSON فقط: {"files":["path1","path2"]}
            $diagnosisSummary
            شجرة الملفات:
            ${tree.take(400).joinToString("\n")}
        """.trimIndent()
        val selectionReply = modelClient.complete(config, "رد بـJSON فقط دون شرح.", selectionPrompt)
            .getOrElse { error ->
                return ("مسار GitHub متعذر: فشل طلب النموذج ${provider.title}: ${error.message}") to false
            }
        val chosenPaths = CodeFixProposalParser.parseFileSelection(selectionReply)
            .filter { it in tree }
        if (chosenPaths.isEmpty()) {
            return ("مسار GitHub متوقف بصدق: النموذج لم يحدّد ملفات موجودة فعلاً في الشجرة، فلن أختلق إصلاحاً. " +
                "جرّب وصف المشكلة بدقة أكبر (اسم الشاشة/الميزة ورسالة الخطأ كما ظهرت).") to false
        }

        // خطوة 2: قراءة الملفات الحقيقية ثم مقترح بمحتوى كامل.
        val fileContents = linkedMapOf<String, String>()
        for (path in chosenPaths) {
            onStep("أقرأ $path من GitHub…")
            val content = client.readFile(owner, repo, path, baseBranch).getOrElse { error ->
                return ("مسار GitHub متعذر: فشل قراءة $path: ${error.message}") to false
            }
            if (content.length > 30_000) {
                return ("مسار GitHub متوقف بصدق: الملف $path كبير (${content.length} حرفاً) واستبداله الكامل من النموذج مخاطرة؛ " +
                    "هذا الإصلاح يحتاج ورشة الوكلاء أو تعديلاً يدوياً على فرع.") to false
            }
            fileContents[path] = content
        }
        onStep("أطلب مقترح الإصلاح الكامل من ${provider.title}…")
        val proposalPrompt = buildString {
            appendLine("أنت مهندس إصلاح في مشروع Matheus (Android/Kotlin). أصلح المشكلة التالية بأصغر تغيير آمن.")
            appendLine(diagnosisSummary)
            appendLine("الملفات الحالية كاملة:")
            fileContents.forEach { (path, content) ->
                appendLine("=== $path ===")
                appendLine(content)
            }
            appendLine(
                "رد بـJSON فقط بهذا الشكل: {\"title\":\"عنوان قصير\",\"summary\":\"شرح الإصلاح بالعربية\",\"files\":[{\"path\":\"...\",\"content\":\"المحتوى الكامل الجديد للملف\"}]}. " +
                    "لا تعدّل إلا الملفات المعروضة، ولا تحذف وظائف قائمة، ولا تضع أي أسرار."
            )
        }
        var proposal: CodeFixProposal? = null
        var lastError = ""
        repeat(2) { attempt ->
            if (proposal != null) return@repeat
            val prompt = if (attempt == 0) proposalPrompt
            else proposalPrompt + "\nمحاولتك السابقة رُفضت: $lastError. أعد JSON صالحاً فقط."
            val reply = modelClient.complete(config, "رد بـJSON فقط دون شرح.", prompt).getOrElse { error ->
                return ("مسار GitHub متعذر: فشل طلب النموذج: ${error.message}") to false
            }
            CodeFixProposalParser.parse(reply).fold(
                { parsed ->
                    val outside = parsed.files.keys.filter { it !in fileContents.keys }
                    if (outside.isNotEmpty()) {
                        lastError = "ملفات خارج ما قُرئ فعلاً: ${outside.joinToString()}"
                    } else proposal = parsed
                },
                { error -> lastError = error.message ?: "JSON غير صالح" }
            )
        }
        val finalProposal = proposal
            ?: return ("مسار GitHub متوقف بصدق: مقترح النموذج لم يجتز التحقق الصارم ($lastError)، فلن أكومّت شيئاً. " +
                "أعد الطلب بوصف أدق أو جرّب مزوداً/نموذجاً أقوى.") to false

        val meta = JSONObject()
            .put("owner", owner).put("repo", repo).put("base", baseBranch)
            .put("problem", request.problem)
        val proposalJson = JSONObject()
            .put("title", finalProposal.title)
            .put("summary", finalProposal.summary)
            .put("files", org.json.JSONArray().apply {
                finalProposal.files.forEach { (path, content) ->
                    put(JSONObject().put("path", path).put("content", content))
                }
            })
        prefs.edit()
            .putString(KEY_PENDING_PROPOSAL, proposalJson.toString())
            .putString(KEY_PENDING_META, meta.toString())
            .apply()
        log("github:proposal", true, "$owner/$repo files=${finalProposal.files.keys.joinToString()}")
        return (buildString {
            appendLine("مقترح إصلاح كودي جاهز (لم يُكتب شيء على GitHub بعد):")
            appendLine("• المستودع: $owner/$repo (الأساس $baseBranch)، الحساب ${account.login}")
            appendLine("• العنوان: ${finalProposal.title}")
            if (finalProposal.summary.isNotBlank()) appendLine("• الشرح: ${finalProposal.summary}")
            appendLine("• الملفات المعدّلة: ${finalProposal.files.keys.joinToString("، ")}")
            appendLine(
                "إن وافقت قل «نفّذ الإصلاح على GitHub»: سأطلب إذنك عبر بوابة الأذونات (بطاقة موافقة في شاشة حاسوب الوكيل/الورشة)، " +
                    "ثم أنشئ فرعاً جديداً وأكومّت وأفتح PR وأتابع CI. قل «ألغِ إصلاح GitHub» للتراجع."
            )
        }.trimEnd()) to true
    }

    private suspend fun resolveRepo(client: GitHubClient, slug: String?): Triple<String, String, String>? {
        if (slug != null) {
            val owner = slug.substringBefore('/')
            val repo = slug.substringAfter('/')
            val repos = client.listRepos().getOrNull().orEmpty()
            val match = repos.firstOrNull { it.fullName.equals(slug, ignoreCase = true) }
            return Triple(owner, repo, match?.defaultBranch ?: "main")
        }
        val repos = client.listRepos().getOrNull().orEmpty()
        val matches = repos.filter { it.fullName.substringAfter('/').contains("matheus", ignoreCase = true) }
        if (matches.size != 1) return null
        val match = matches.first()
        return Triple(
            match.fullName.substringBefore('/'),
            match.fullName.substringAfter('/'),
            match.defaultBranch
        )
    }

    private suspend fun confirmGitHub(onStep: (String) -> Unit): RepairOutcome {
        val proposalRaw = prefs.getString(KEY_PENDING_PROPOSAL, null)
        val metaRaw = prefs.getString(KEY_PENDING_META, null)
        if (proposalRaw == null || metaRaw == null) {
            return RepairOutcome(
                "لا يوجد مقترح إصلاح كودي معلّق. قل «أصلح المشكلة» مع وصفها أولاً وسأجهّز المقترح ثم أطلب تأكيدك.",
                suggestions = listOf("أصلح المشكلة", "شخّص التطبيق")
            )
        }
        val proposal = CodeFixProposalParser.parse(proposalRaw).getOrElse { error ->
            return RepairOutcome("المقترح المعلّق تالف (${error.message})؛ ألغيتُه. أعد طلب الإصلاح من جديد.")
                .also { prefs.edit().remove(KEY_PENDING_PROPOSAL).remove(KEY_PENDING_META).apply() }
        }
        val meta = JSONObject(metaRaw)
        val owner = meta.optString("owner")
        val repo = meta.optString("repo")
        val base = meta.optString("base", "main")
        val branch = "self-repair-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

        onStep("بانتظار موافقتك في بوابة الأذونات (شاشة حاسوب الوكيل)…")
        val approved = PermissionGate.shared.requestPermission(
            AGENT_ID,
            "github_self_repair",
            "إصلاح ذاتي: إنشاء فرع $branch في $owner/$repo، كوميت ${proposal.files.size} ملف " +
                "(${proposal.files.keys.joinToString("، ")})، وفتح PR إلى $base: ${proposal.title}",
            timeoutMs = 180_000L
        )
        if (!approved) {
            log("github:confirm", false, "permission denied/timeout")
            return RepairOutcome(
                "لم تصل موافقة بوابة الأذونات (رفض أو انتهاء مهلة 3 دقائق)؛ لم يُكتب أي شيء على GitHub. " +
                    "المقترح ما زال محفوظاً: قل «نفّذ الإصلاح على GitHub» مجدداً ووافق على البطاقة في شاشة حاسوب الوكيل، أو «ألغِ إصلاح GitHub».",
                suggestions = listOf("نفّذ الإصلاح على GitHub", "ألغِ إصلاح GitHub"),
                awaitingGitHubConfirm = true
            )
        }
        // الموافقة الواحدة عبر PermissionGate تغطي حزمة الكتابة كلها؛
        // عميل GitHub هنا لا يعيد السؤال لكل خطوة.
        val client = GitHubClient(
            tokenProvider = { githubVault.token() },
            permission = { _, _, _ -> true }
        )
        onStep("أنشئ الفرع $branch…")
        client.createBranch(AGENT_ID, owner, repo, branch, base).getOrElse { error ->
            log("github:branch", false, error.message ?: "")
            return RepairOutcome(
                "فشل إنشاء الفرع $branch في $owner/$repo: ${error.message}\n" +
                    "تحقق أن التوكن بصلاحية repo/Contents كتابة على هذا المستودع. المقترح ما زال محفوظاً لإعادة المحاولة.",
                suggestions = listOf("نفّذ الإصلاح على GitHub", "ألغِ إصلاح GitHub"),
                awaitingGitHubConfirm = true
            )
        }
        onStep("أكومّت الملفات على $branch…")
        val commitMessage = client.commitFiles(
            AGENT_ID, owner, repo, branch, proposal.files,
            "fix: ${proposal.title}\n\n${proposal.summary}\n\nSelf-repair requested by Aram in Matheux chat."
        ).getOrElse { error ->
            log("github:commit", false, error.message ?: "")
            return RepairOutcome(
                "أُنشئ الفرع $branch لكن فشل الكوميت: ${error.message}\nلم يُفتح PR. المقترح ما زال محفوظاً.",
                suggestions = listOf("نفّذ الإصلاح على GitHub", "ألغِ إصلاح GitHub"),
                awaitingGitHubConfirm = true
            )
        }
        onStep("أفتح PR إلى $base…")
        val pull = client.openPullRequest(
            AGENT_ID, owner, repo,
            "إصلاح ذاتي: ${proposal.title}", branch, base,
            buildString {
                appendLine(proposal.summary)
                appendLine()
                appendLine("مشكلة آرام كما وصفها: ${meta.optString("problem")}")
                appendLine("الملفات: ${proposal.files.keys.joinToString("، ")}")
                appendLine("جهّزه عامل الإصلاح الذاتي في Matheux بعد إذن آرام عبر PermissionGate.")
            }
        ).getOrElse { error ->
            log("github:pr", false, error.message ?: "")
            return RepairOutcome(
                "تم الكوميت على $branch ($commitMessage) لكن فشل فتح PR: ${error.message}\n" +
                    "افتح PR يدوياً من GitHub: $owner/$repo ← Compare & pull request للفرع $branch.",
                suggestions = listOf("حالة إصلاح GitHub")
            )
        }
        prefs.edit()
            .remove(KEY_PENDING_PROPOSAL).remove(KEY_PENDING_META)
            .putString(KEY_LAST_OWNER, owner).putString(KEY_LAST_REPO, repo)
            .putString(KEY_LAST_BRANCH, branch)
            .putInt(KEY_LAST_PR, pull.number)
            .putString(KEY_LAST_PR_URL, pull.htmlUrl ?: "")
            .apply()
        log("github:pr", true, "$owner/$repo#$pull.number $branch")
        onStep("أتحقق من حالة CI الأولى…")
        val ci = fetchCi(owner, repo, branch)
        return RepairOutcome(
            buildString {
                appendLine("نُفّذ الإصلاح الكودي على GitHub ✓")
                appendLine("• الفرع: $branch في $owner/$repo")
                appendLine("• $commitMessage")
                appendLine("• PR #${pull.number}: ${pull.htmlUrl ?: "افتحه من صفحة المستودع"}")
                appendLine()
                appendLine(ci.renderArabic())
                appendLine()
                appendLine(
                    "قل «حالة إصلاح GitHub» في أي وقت لمتابعة CI؛ عند نجاحه سأنزّل أرتيفاكت APK وأرشدك لتثبيته بإذنك (لا تثبيت صامت). " +
                        "الإصلاح يصلك كنسخة جديدة بعد دمج PR وبناء CI، لا داخل النسخة المثبتة حالياً."
                )
            }.trimEnd(),
            suggestions = listOf("حالة إصلاح GitHub", "شخّص التطبيق")
        )
    }

    private suspend fun githubStatus(onStep: (String) -> Unit): RepairOutcome {
        val owner = prefs.getString(KEY_LAST_OWNER, null)
        val repo = prefs.getString(KEY_LAST_REPO, null)
        val branch = prefs.getString(KEY_LAST_BRANCH, null)
        if (owner == null || repo == null || branch == null) {
            return RepairOutcome(
                "لا إصلاح GitHub سابقاً أتابعه. قل «أصلح المشكلة» مع وصف عطل كودي وسأجهّز فرعاً وPR بعد إذنك.",
                suggestions = listOf("أصلح المشكلة", "شخّص التطبيق")
            )
        }
        if (!runCatching { githubVault.hasToken() }.getOrDefault(false)) {
            return RepairOutcome(
                "متابعة CI متعذرة: GitHub غير متصل حالياً (لا توكن محفوظ). أعد إضافة PAT بصلاحية repo من الإعدادات ← GitHub، " +
                    "أو تابع يدوياً: PR #${prefs.getInt(KEY_LAST_PR, 0)} ${prefs.getString(KEY_LAST_PR_URL, "")}."
            )
        }
        onStep("أقرأ حالة CI للفرع $branch…")
        val ci = fetchCi(owner, repo, branch)
        val runsBody = githubGet("/repos/$owner/$repo/actions/runs?branch=${enc(branch)}&per_page=10")
            .getOrNull()
        val runs = runsBody?.let { GitHubCiParsing.workflowRuns(it) }.orEmpty()
        val latestRun = runs.firstOrNull()
        val text = buildString {
            appendLine("حالة إصلاح GitHub ($owner/$repo، الفرع $branch، PR #${prefs.getInt(KEY_LAST_PR, 0)}):")
            appendLine(prefs.getString(KEY_LAST_PR_URL, "")?.takeIf { it.isNotBlank() } ?: "")
            appendLine()
            appendLine(ci.renderArabic())
            if (latestRun != null) {
                appendLine("• آخر Workflow: ${latestRun.name} — ${latestRun.status}${latestRun.conclusion?.let { " / $it" } ?: ""}")
                latestRun.htmlUrl?.let { appendLine("• صفحة التشغيل: $it") }
            }
            if (ci.state == CiState.SUCCESS && latestRun != null && latestRun.conclusion == "success") {
                appendLine()
                appendLine(downloadArtifacts(owner, repo, latestRun, onStep))
            } else if (ci.state == CiState.RUNNING) {
                appendLine()
                appendLine("ما زال البناء يعمل؛ قل «حالة إصلاح GitHub» بعد دقائق.")
            } else if (ci.state == CiState.FAILURE) {
                appendLine()
                appendLine("البناء فشل؛ افتح رابط الفحص الفاشل أعلاه لقراءة السجل، ثم صِف الخطأ وقل «أصلح المشكلة» لجولة إصلاح جديدة على فرع آخر.")
            }
        }.trimEnd()
        log("github:status", ci.state == CiState.SUCCESS, ci.state.name)
        return RepairOutcome(text, suggestions = listOf("حالة إصلاح GitHub", "شخّص التطبيق"))
    }

    private fun fetchCi(owner: String, repo: String, branch: String): CiSummary {
        val body = githubGet("/repos/$owner/$repo/commits/${enc(branch)}/check-runs?per_page=50")
            .getOrElse { error ->
                return CiSummary(
                    CiState.NONE,
                    listOf(CheckRunInfo("تعذّرت قراءة CI: ${error.message}", "unknown", null, null))
                )
            }
        return GitHubCiParsing.checkRuns(body)
    }

    private fun githubGet(path: String): Result<String> = runCatching {
        val token = githubVault.token()?.takeIf(String::isNotBlank)
            ?: error("GitHub غير متصل: لا توكن محفوظ")
        val response = DefaultAiHttpTransport.execute(
            "GET", "https://api.github.com$path", GitHubRequests.headers(token), null
        )
        if (response.code in 200..299) response.body
        else error(GitHubClient.arabicGitHubError(response.code, response.body, token))
    }

    /** تنزيل أرتيفاكتات التشغيل الناجح وفك APK منها محلياً؛ التثبيت بإذن آرام. */
    private fun downloadArtifacts(
        owner: String,
        repo: String,
        run: WorkflowRunInfo,
        onStep: (String) -> Unit
    ): String {
        val body = githubGet("/repos/$owner/$repo/actions/runs/${run.id}/artifacts").getOrElse { error ->
            return "نجح CI لكن تعذّرت قراءة الأرتيفاكتات: ${error.message}\nنزّل APK يدوياً من صفحة التشغيل: ${run.htmlUrl ?: ""}"
        }
        val artifacts = GitHubCiParsing.artifacts(body).filter { !it.expired && it.downloadUrl != null }
        if (artifacts.isEmpty()) {
            return "نجح CI لكن لا أرتيفاكتات غير منتهية في هذا التشغيل؛ نزّل من صفحة التشغيل: ${run.htmlUrl ?: ""}"
        }
        val downloadDir = File(logDir, "downloads").apply { mkdirs() }
        val lines = mutableListOf("أرتيفاكتات البناء الناجح:")
        for (artifact in artifacts) {
            onStep("أنزّل الأرتيفاكت ${artifact.name}…")
            val zipFile = File(downloadDir, "${artifact.name.replace(Regex("[^A-Za-z0-9_.-]"), "_")}.zip")
            val downloaded = downloadBinary(artifact.downloadUrl!!, zipFile)
            if (downloaded.isFailure) {
                lines += "• ${artifact.name} (${formatBytes(artifact.sizeBytes)}): فشل التنزيل: ${downloaded.exceptionOrNull()?.message}. " +
                    "نزّله يدوياً من ${run.htmlUrl ?: "صفحة التشغيل"}."
                continue
            }
            val apk = extractApk(zipFile, downloadDir)
            if (apk != null) {
                lines += "• ${artifact.name}: نُزّل وفُكّ إلى ${apk.absolutePath} (${formatBytes(apk.length())}، SHA-256 ${sha256(apk).take(16)}…)."
                lines += "  للتثبيت بإذنك: افتح الملف من مدير ملفات الهاتف ووافق على التثبيت. لا أثبّت صامتاً. " +
                    "إن رفض النظام بسبب اختلاف مفتاح التوقيع فالنسخة الجديدة موقعة بمفتاح مختلف؛ عندها يلزم إلغاء تثبيت القديمة أولاً (تفقد بياناتها) — قرّر بنفسك."
            } else {
                lines += "• ${artifact.name}: نُزّل إلى ${zipFile.absolutePath} (${formatBytes(zipFile.length())})؛ لا APK داخله مباشرة، افتحه من مدير الملفات."
            }
        }
        return lines.joinToString("\n")
    }

    private fun downloadBinary(url: String, dest: File): Result<File> = runCatching {
        var current = url
        var sendAuth = true
        repeat(6) {
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 120_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/vnd.github+json")
                if (sendAuth) {
                    githubVault.token()?.let { setRequestProperty("Authorization", "Bearer $it") }
                }
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                        ?: error("إعادة توجيه بلا عنوان")
                    current = location
                    sendAuth = false // الرابط الموقّع لا يحتاج التوكن ولا نسرّبه لمضيف آخر
                    return@repeat
                }
                if (code !in 200..299) error("HTTP $code أثناء تنزيل الأرتيفاكت")
                connection.inputStream.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                require(dest.length() > 0) { "الأرتيفاكت المنزّل فارغ" }
                return@runCatching dest
            } finally {
                connection.disconnect()
            }
        }
        error("إعادات توجيه كثيرة أثناء تنزيل الأرتيفاكت")
    }

    private fun extractApk(zipFile: File, destDir: File): File? = runCatching {
        ZipInputStream(zipFile.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = File(entry.name).name
                if (!entry.isDirectory && name.endsWith(".apk", ignoreCase = true)) {
                    val apk = File(destDir, name)
                    apk.outputStream().use { output -> zip.copyTo(output) }
                    return@runCatching apk.takeIf { it.length() > 0 }
                }
                entry = zip.nextEntry
            }
        }
        null
    }.getOrNull()

    // ------------------------------------------------------------------
    // أدوات داخلية
    // ------------------------------------------------------------------

    private fun isBackgroundRunning(): Boolean? = runCatching {
        val manager = app.getSystemService(ActivityManager::class.java) ?: return@runCatching null
        @Suppress("DEPRECATION")
        manager.getRunningServices(50)?.any {
            it.service.className == MatheusBackgroundService::class.java.name
        }
    }.getOrNull()

    private fun log(action: String, ok: Boolean, detail: String) {
        runCatching {
            val file = File(logDir, "repair-log.jsonl")
            if (file.length() > 512 * 1024) {
                val old = File(logDir, "repair-log.old.jsonl")
                old.delete()
                file.renameTo(old)
            }
            val line = JSONObject()
                .put("time", System.currentTimeMillis())
                .put("action", action)
                .put("ok", ok)
                .put("detail", SecretRedactor.redact(detail).take(1_000))
                .toString() + "\n"
            file.appendText(line, Charsets.UTF_8)
        }
    }

    private fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var total = 0L
        var count = 0
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty() && count < 20_000) {
            val file = stack.removeLast()
            count++
            if (file.isDirectory) file.listFiles()?.forEach { stack.add(it) }
            else total += file.length()
        }
        return total
    }

    private fun deleteRecursively(file: File): Boolean {
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursively(it) }
        return file.delete()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(Locale.US, bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(Locale.US, bytes / (1024.0 * 1024))
        else -> "%.2f GB".format(Locale.US, bytes / (1024.0 * 1024 * 1024))
    }

    private fun formatTime(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

    private fun yesNo(value: Boolean): String = if (value) "ممنوح ✓" else "غير ممنوح ✗"

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        const val AGENT_ID = "self-repair"
        private const val PREFS = "matheus_self_repair"
        private const val KEY_PENDING_PROPOSAL = "pending_proposal"
        private const val KEY_PENDING_META = "pending_meta"
        private const val KEY_LAST_OWNER = "last_owner"
        private const val KEY_LAST_REPO = "last_repo"
        private const val KEY_LAST_BRANCH = "last_branch"
        private const val KEY_LAST_PR = "last_pr"
        private const val KEY_LAST_PR_URL = "last_pr_url"

        /**
         * أداة موثقة للمنسّق لربطها بورشة الوكلاء دون لمس ملفاتها:
         * أضف [TOOL_SPEC] إلى موجه المنسّق ووجّه اسم الأداة إلى
         * [executeTool]. الكتابات على GitHub تبقى خلف PermissionGate.
         */
        const val TOOL_SPEC: String = """
            أداة الإصلاح الذاتي:
            - self_repair {"problem":"وصف المشكلة"} تشخيص حقيقي لحالة Matheus وإصلاحات آمنة فورية متحقق منها، ومقترح إصلاح كودي عبر GitHub عند الحاجة (بإذن آرام)
            - self_repair_status {} حالة CI لأحدث إصلاح GitHub وتنزيل أرتيفاكت APK عند النجاح
        """

        suspend fun executeTool(context: Context, tool: String, args: Map<String, String>): String {
            val engine = SelfRepairEngine(context)
            return when (tool) {
                "self_repair" -> engine.handle(
                    RepairRequest(
                        RepairRequestKind.FIX,
                        args["problem"]?.takeIf(String::isNotBlank) ?: "أصلح المشكلة",
                        args["repo"]?.takeIf(String::isNotBlank)
                    )
                ).text
                "self_repair_status" -> engine.handle(
                    RepairRequest(RepairRequestKind.GITHUB_STATUS, "حالة إصلاح GitHub")
                ).text
                else -> "أداة إصلاح ذاتي غير معروفة: $tool"
            }
        }
    }
}
