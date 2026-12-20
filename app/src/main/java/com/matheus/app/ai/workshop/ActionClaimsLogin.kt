package com.matheus.app.ai.workshop

/**
 * No talk-only execution (Aram's fix): an agent claim like «سأفتح
 * المتصفح الآن» / «سأنشئ الحساب» must be backed by a real tool call in
 * the same step with evidence, otherwise it is not posted as an action
 * — it is regenerated as a plan/question, and if it still claims, it is
 * rewritten explicitly as an unexecuted proposal. Completion may only
 * be announced after verification (execution reports carry evidence).
 */
object ActionClaimGuard {
    private val claimPatterns = listOf(
        Regex("""(?<![\p{L}])سأ(?:فتح|نشئ|أنشئ|فحص|أفحص|دخل|أدخل|بدأ|أبدأ|نفّذ|نفذ|أنفّذ|أنفذ|قوم|أقوم|ذهب|أذهب|نتقل|أنتقل|بحث|أبحث|حمّل|أحمّل|نزّل|أنزّل|ثبّت|أثبّت|شغّل|أشغّل|كتب|أكتب|عدّل|أعدّل|رفع|أرفع|رسل|أرسل|تحقق|أتحقق|راجع|أراجع|صلح|أصلح|سجّل|أسجّل|سجل|أسجل)(?![\p{L}])"""),
        Regex("""(?i)\bI(?:'ll| will| am going to)\s+(?:open|create|check|enter|start|execute|run|go|navigate|search|download|install|write|edit|push|send|verify|fix|register|log ?in|sign ?up)\b"""),
        Regex("""(?<![\p{L}])(?:فتحت|أنشأت|فحصت|دخلت|نفّذت|نفذت|أنجزت|أكملت|سجّلت|سجلت)\s+(?:الآن|فعلاً|بنجاح)""")
    )

    /** Evidence markers that a real tool actually ran in this step. */
    private val evidenceMarkers = listOf(
        "```workshop", "مخرجات", "نتيجة الأداة", "http", "SHA-256",
        "exit code", "رمز الخروج", "تم التحقق", "الدليل:"
    )

    fun isActionClaim(text: String): Boolean =
        claimPatterns.any { it.containsMatchIn(text) }

    fun hasToolEvidence(text: String): Boolean =
        evidenceMarkers.any { text.contains(it, ignoreCase = true) }

    /** True when the message claims an action with no tool evidence. */
    fun isUnbackedClaim(text: String): Boolean =
        !text.startsWith("خطة مقترحة") &&
            isActionClaim(text) && !hasToolEvidence(text)

    /**
     * Rewrite an unbacked claim as an explicit unexecuted proposal, so
     * chat never presents talk as execution.
     */
    fun asProposal(text: String): String {
        val cleaned = text
            .replace(Regex("""\s*الآن(?=[\s.،!؟]|$)"""), "")
            .trim()
        return "خطة مقترحة (لم تُنفَّذ بعد — بلا أداة): $cleaned"
    }

    fun promptRule(): String =
        "قاعدة تنفيذ صارمة: لا تقل «سأفتح/سأنشئ/سأفحص/سأقوم بذلك الآن» ولا تعلن إنجازاً " +
            "إلا إذا نفّذت فعلاً بأداة حقيقية في نفس الخطوة وعرضت نتيجتها ودليل التحقق. " +
            "إن لم تنفّذ بعد فاعرضها كخطة مقترحة أو اطلب ما ينقصك (مثل تسجيل دخول آرام) صراحة."
}

/** A site Aram may need to log into / register on for a task. */
data class LoginSite(
    val nameAr: String,
    val nameEn: String,
    val loginUrl: String,
    val keywords: List<String>
)

data class LoginRequest(
    val site: LoginSite,
    val reasonAr: String,
    val originalTask: String,
    val requestedAtMs: Long = System.currentTimeMillis()
)

/**
 * Detects when a task needs Aram to log in / register on a site, so the
 * workshop shows ONE clear in-chat login card (not a system report):
 * site name, why, «تسجيل الدخول» opening the official page in the app
 * WebView, cancel/later, and resume-after-login. Aram always logs in
 * himself; no passwords stored, no CAPTCHA/verification bypass.
 */
object LoginRequestDetector {
    val knownSites: List<LoginSite> = listOf(
        LoginSite("غيتهوب", "GitHub", "https://github.com/login",
            listOf("github", "غيتهوب", "قيتهوب", "جيت هب")),
        LoginSite("غيتلاب", "GitLab", "https://gitlab.com/users/sign_in",
            listOf("gitlab", "غيتلاب")),
        LoginSite("جوجل", "Google", "https://accounts.google.com/",
            listOf("google", "جوجل", "gmail", "جيميل")),
        LoginSite("أوبن راوتر", "OpenRouter", "https://openrouter.ai/sign-in",
            listOf("openrouter", "اوبن راوتر", "أوبن راوتر")),
        LoginSite("غروك", "Groq", "https://console.groq.com/login",
            listOf("groq", "غروك")),
        LoginSite("أوبن إي آي", "OpenAI", "https://platform.openai.com/login",
            listOf("openai", "اوبن اي اي", "أوبن إي آي")),
        LoginSite("إنفيديا", "NVIDIA", "https://build.nvidia.com/",
            listOf("nvidia", "انفيديا", "إنفيديا")),
        LoginSite("سامبانوفا", "SambaNova", "https://cloud.sambanova.ai/",
            listOf("sambanova", "سامبانوفا")),
        LoginSite("هاغينغ فيس", "Hugging Face", "https://huggingface.co/login",
            listOf("hugging face", "huggingface", "هاغينغ")),
        LoginSite("كلاودفلير", "Cloudflare", "https://dash.cloudflare.com/login",
            listOf("cloudflare", "كلاودفلير")),
        LoginSite("فيرسل", "Vercel", "https://vercel.com/login",
            listOf("vercel", "فيرسل")),
        LoginSite("نيتليفاي", "Netlify", "https://app.netlify.com/login",
            listOf("netlify", "نيتليفاي"))
    )

    private val loginIntent = listOf(
        "سجل دخول", "سجّل دخول", "تسجيل الدخول", "تسجيل دخول",
        "انشئ حساب", "أنشئ حساب", "إنشاء حساب", "انشاء حساب",
        "افتح حساب", "حساب جديد", "سجلني", "سجّلني",
        "log in", "login", "sign in", "sign up", "register", "create account"
    )

    private val siteTaskIntent = listOf(
        "افتح", "ادخل", "أنشئ", "انشئ", "ارفع", "انشر", "فعّل", "فعل",
        "اربط", "مفتاح", "api", "مستودع", "repo", "مشروع"
    )

    fun siteIn(text: String): LoginSite? {
        val lower = text.lowercase()
        // Explicit URL wins: build a site from its host.
        Regex("""https?://([A-Za-z0-9.-]+)""").find(text)?.let { match ->
            val host = match.groupValues[1].lowercase()
            knownSites.firstOrNull { site ->
                site.loginUrl.contains(host) || host.contains(site.nameEn.lowercase())
            }?.let { return it }
            return LoginSite(host, host, "https://$host/", listOf(host))
        }
        return knownSites.firstOrNull { site ->
            site.keywords.any { it in lower || it in text }
        }
    }

    /**
     * A login card is needed when Aram asks to log in/register, or asks
     * for a site task that plainly requires his account (create repo,
     * get API key, publish…) on a known site.
     */
    fun detect(text: String): LoginRequest? {
        if (text.startsWith("سجّلت دخولي")) return null
        val site = siteIn(text) ?: return null
        val lower = text.lowercase()
        val explicit = loginIntent.any { it in lower || it in text }
        val accountTask = siteTaskIntent.any { it in lower || it in text }
        if (!explicit && !accountTask) return null
        return LoginRequest(
            site = site,
            reasonAr = if (explicit) {
                "طلبت تسجيل الدخول/إنشاء حساب في ${site.nameAr} (${site.nameEn})؛ " +
                    "سجّل بنفسك في الصفحة الرسمية ثم أكمل الوكلاء المهمة من حيث توقفت."
            } else {
                "هذه المهمة على ${site.nameAr} (${site.nameEn}) تحتاج حسابك؛ " +
                    "سجّل دخولك بنفسك في الصفحة الرسمية ثم يستأنف الوكلاء التنفيذ الحقيقي."
            },
            originalTask = text
        )
    }

    /** Message sent to agents after Aram confirms he logged in. */
    fun resumeMessage(request: LoginRequest): String =
        "سجّلت دخولي بنفسي في ${request.site.nameAr} (${request.site.nameEn}). " +
            "استأنفوا المهمة الأصلية الآن من حيث توقفتم ونفّذوها بأدوات حقيقية مع التحقق من الجلسة: " +
            request.originalTask
}
