package com.matheus.app.ai.catalog

/**
 * Structured, searchable catalogue of everything inside Matheus: screens,
 * sections, tools, buttons and routes, with where/how guidance. The agent
 * injects [contextForAgent] so it can answer "أين أجد…؟" and navigate the
 * user to the right place instead of guessing.
 */
enum class CatalogKind { SCREEN, SECTION, TOOL, BUTTON, ROUTE, AGENT }

data class CatalogEntry(
    val id: String,
    val kind: CatalogKind,
    val titleAr: String,
    val titleEn: String,
    /** Bottom-nav tab index when the entry lives on a tab, else null. */
    val tabIndex: Int?,
    /** Human route, e.g. "الأسفل ← Web/API ← فحص موقع". */
    val route: String,
    /** Where it is and how to use it, in Arabic. */
    val howTo: String,
    val keywords: List<String> = emptyList()
)

object AppCatalog {
    val entries: List<CatalogEntry> = listOf(
        CatalogEntry("screen.home", CatalogKind.SCREEN, "الرئيسية", "Home", 0,
            "الشريط السفلي ← الرئيسية",
            "نقطة البداية: مساحة التحليل وروابط سريعة للأدوات (تحليل APK، Web & API، Frida).",
            listOf("بداية", "لوحة", "dashboard", "أدوات")),
        CatalogEntry("screen.apk", CatalogKind.SCREEN, "فحص APK", "APK Analysis", 1,
            "الشريط السفلي ← فحص APK",
            "اختر ملف APK من «اختيار ملف APK» فيُحلَّل: الحزمة والصلاحيات وDEX والمكتبات والأسرار والتشفير والأدلة، مع إعادة بناء وتوقيع وتصدير.",
            listOf("apk", "تطبيق", "تحليل", "dex", "صلاحيات", "توقيع", "sign", "أسرار", "secrets")),
        CatalogEntry("screen.webapi", CatalogKind.SCREEN, "Web/API", "Web & API Intelligence", 2,
            "الشريط السفلي ← Web/API",
            "فحص موقع مصرّح: جلب الصفحة وJS واستخراج روابط API والأسرار الظاهرة وترويسات الأمان وTLS، وHTTP Workbench لطلبات HTTPS ضمن مضيف مصرّح، واستيراد HAR.",
            listOf("موقع", "website", "api", "http", "headers", "tls", "har", "روابط", "endpoints")),
        CatalogEntry("screen.frida", CatalogKind.SCREEN, "Frida", "Frida / Dynamic", 3,
            "الشريط السفلي ← Frida",
            "التشغيل والسكريبت، الخادم والأهداف، تنزيل Server/Gadget وتشغيله، وحقن Gadget في APK مصرّح ثم مراقبة الدوال.",
            listOf("فريدا", "gadget", "hook", "حقن", "inject", "server", "ديناميكي")),
        CatalogEntry("screen.matheux", CatalogKind.SCREEN, "Matheux", "Matheux Agent Chat", 4,
            "الشريط السفلي ← Matheux",
            "محادثة الوكيل: أوامر محلية حقيقية (افحص التطبيق، استخرج API، فك base64…) ونقاش حر مع مزود AI، إرفاق صور/ملفات، مهام مثبّتة، ووكيل إنترنت يبحث ويفتح الروابط وينزّل الملفات.",
            listOf("وكيل", "محادثة", "chat", "agent", "أوامر", "commands", "إنترنت", "internet")),
        CatalogEntry("screen.settings", CatalogKind.SCREEN, "الإعدادات", "Settings", 5,
            "الشريط السفلي ← الإعدادات",
            "صفحة مزودين مرتبة: بحث وبطاقات (نقطة خضراء للمربوط بمفتاح وحمراء لغير المربوط)، تفاصيل مزود واحد، قائمة نماذجه الحية كاملة من APIه قابلة للبحث والاختيار أو نموذج مخصص، حفظ مفاتيح API مشفرة في Android Keystore واختبار اتصال حقيقي لكل مزود.",
            listOf("مفتاح", "api key", "مزود", "provider", "نموذج", "model", "gemini", "groq", "claude", "openai")),
        CatalogEntry("section.workshop", CatalogKind.SECTION, "ورشة الوكلاء", "Agents Workshop", 4,
            "Matheux ← ورشة الوكلاء",
            "كل نماذج AI بمفاتيحها كوكلاء أسماء حساباتهم إنجليزية عصرية وصور فخمة (Matheux وIshtar وRose وKratos وMichael وغيرهم) وينادون بعضهم بأسماء عربية حين يكتبون بالعربية (ماثيوكس، عشتار، روز، كريتوس، مايكل…)؛ نقطة خضراء للمربوط بمفتاح وحمراء لغير المربوط الذي لا يشارك، لكل وكيل كمبيوتر خاص حقيقي وذاكرة طويلة ومشاعر وعلاقات اجتماعية: نقاش جماعي أو @tag وحديث تلقائي ذكي اختياري، سحب لليسار فقط للرد، تفاعلات إيموجي حديثة متنوعة، وحين يتفقون على مهمة يرسم القائد خطة العمل صورة حقيقية داخل المحادثة (هدف وخطوات ومسؤولون ومخاطر وتحقق) ويأمر بالتنفيذ فيبدأون، تقسيم مهام وعمل متوازٍ دون تضارب، إشعار حالة واحد أعلى المحادثة قابل للكتم، وشاشة عرض حي عند دخول كمبيوتر أي وكيل تُظهر صفحة الويب أو مكان عمله الحقيقي الآن مع التيرمنال والكود والملفات، وGitHub وSSH ومتصفح تسجيل دخول من قسم الحسابات.",
            listOf("ورشة", "workshop", "وكلاء", "agents", "نقاش", "tag", "منشن", "جماعي", "كمبيوتر", "computer", "تيرمنال", "terminal", "github", "ssh", "ذاكرة")),
        CatalogEntry("tool.internet", CatalogKind.TOOL, "وكيل الإنترنت", "Internet Agent", 4,
            "Matheux ← اطلب بحثاً أو افتح رابطاً أو نزّل ملفاً",
            "يبحث في الويب، يفتح URL، يتتبع الروابط ضمن النطاق، يستخرج API العامة من HTML/JS/OpenAPI، يحلل الترويسات/TLS/الكوكيز/CORS، وينزّل ملفات إلى مساحة التطبيق، مع مصادر وخطوات حقيقية. لا يتجاوز تسجيل دخول أو CAPTCHA أو حواجز مدفوعة، والفحص النشط الأعمق لنطاق مصرّح مؤكد فقط.",
            listOf("إنترنت", "بحث ويب", "web search", "تصفح", "browse", "تنزيل", "download", "openapi", "cors", "cookies")),
        CatalogEntry("tool.apk.summary", CatalogKind.TOOL, "ملخص APK", "APK Summary", 1,
            "فحص APK ← اختيار ملف، أو Matheux ← «افحص التطبيق»",
            "ملخص آخر تحليل: الحزمة والإصدار والصلاحيات وDEX والمكتبات الأصلية.",
            listOf("ملخص", "summary", "حزمة", "package")),
        CatalogEntry("tool.api.scan", CatalogKind.TOOL, "استخراج API من APK", "API Discovery", 1,
            "Matheux ← «استخرج API»",
            "إعادة فحص واجهات API وروابط الشبكة داخل APK المختار.",
            listOf("api", "endpoints", "روابط", "شبكة")),
        CatalogEntry("tool.secret.scan", CatalogKind.TOOL, "فحص الأسرار", "Secret Scan", 1,
            "Matheux ← «ابحث عن الأسرار»",
            "بحث مرشحات مفاتيح/أسرار في APK أو الصفحات، بقيمها الكاملة ومواضعها لبيئة الاختبار المصرّحة.",
            listOf("أسرار", "secrets", "مفاتيح", "keys", "tokens")),
        CatalogEntry("tool.crypto.scan", CatalogKind.TOOL, "فحص التشفير", "Crypto Scan", 1,
            "Matheux ← «فحص التشفير» أو «فك تشفير التطبيق»",
            "مؤشرات Crypto في DEX، تحليل حمايات وسلاسل مشفرة ومحاولة فكها.",
            listOf("تشفير", "crypto", "فك", "decrypt", "حماية")),
        CatalogEntry("tool.text.tools", CatalogKind.TOOL, "أدوات نصية", "Text Tools", 4,
            "Matheux ← «فك base64 …» / «ترميز hex …» / «sha256 …»",
            "ترميز وفك base64/hex/url وJWT (دون تحقق توقيع) وهاش sha256/sha1/md5 محلياً.",
            listOf("base64", "hex", "jwt", "hash", "هاش", "ترميز", "فك")),
        CatalogEntry("tool.frida.hook", CatalogKind.TOOL, "حقن Hook", "Frida Hook", 3,
            "Matheux ← «احقن com.example.Main.onCreate» أو شاشة Frida",
            "توليد وتشغيل Hook على دالة محددة ضمن تطبيق مصرّح، مع حالة محرك Frida الحقيقية من «حالة فريدا».",
            listOf("hook", "حقن", "دالة", "method", "مراقبة")),
        CatalogEntry("tool.sign", CatalogKind.TOOL, "إعادة بناء وتوقيع", "Rebuild & Sign", 1,
            "Matheux ← «وقّع التطبيق» أو «استبدل نص بـ نص» أو «ترجم التطبيق»",
            "تعديل/ترجمة نصوص APK وإعادة بنائه وتوقيعه بمفتاح التطبيق ثم تصديره.",
            listOf("توقيع", "sign", "بناء", "rebuild", "ترجمة", "translate", "استبدال")),
        CatalogEntry("tool.evidence", CatalogKind.TOOL, "الأدلة والتقرير", "Evidence & Report", 4,
            "Matheux ← «الأدلة» / «ملخص التقرير» / «ابحث في الأدلة عن …»",
            "أدلة ونتائج جلسة التحليل الحالية مع معرّفاتها، وبحث نصي فيها.",
            listOf("أدلة", "evidence", "تقرير", "report", "نتائج")),
        CatalogEntry("tool.security.catalog", CatalogKind.TOOL, "أدوات الأمن السيبراني", "Security Tools", 4,
            "Matheux ← «أدوات الأمن»",
            "عشر أدوات أمن سيبراني تعليمية مصرّحة مع شرحها وحدودها.",
            listOf("أمن", "security", "أدوات", "تعليم")),
        CatalogEntry("tool.memory", CatalogKind.TOOL, "ذاكرة الوكيل", "Agent Memory", 4,
            "Matheux ← «ذاكرتك» / «امسح الذاكرة»",
            "ذاكرة تفضيلات محلية يتحكم بها المستخدم: عرضها أو مسحها.",
            listOf("ذاكرة", "memory", "تفضيلات")),
        CatalogEntry("button.attach", CatalogKind.BUTTON, "زر الإرفاق", "Attach Button", 4,
            "Matheux ← أيقونة المشبك بجانب مربع الكتابة",
            "إرفاق صورة (تُقرأ OCR على الجهاز) أو ملف ليرتبط بالبحث والتحليل والحقن.",
            listOf("إرفاق", "attach", "صورة", "ملف", "ocr", "مشبك")),
        CatalogEntry("button.voice", CatalogKind.BUTTON, "المحادثة الصوتية", "Voice Talk", 4,
            "Matheux ← زر الميكروفون",
            "تحدث صوتياً مع الوكيل واسمع رده؛ يتطلب إذن الميكروفون.",
            listOf("صوت", "voice", "ميكروفون", "تحدث")),
        CatalogEntry("button.pin", CatalogKind.BUTTON, "تثبيت مهمة", "Pin Task", 4,
            "Matheux ← تثبيت على رسالة المهمة",
            "تثبيت رسالة مهمة أمرت بها أعلى المحادثة حتى تنتهي وتقرير نتيجتها.",
            listOf("تثبيت", "pin", "مهمة", "task")),
        CatalogEntry("route.provider.key", CatalogKind.ROUTE, "حفظ مفتاح مزود", "Save Provider Key", 5,
            "الإعدادات ← اختر المزود ← الصق المفتاح ← حفظ ← اختبار الاتصال",
            "يُحفظ المفتاح مشفراً بـ AES-GCM في Android Keystore ولا يظهر كاملاً أبداً؛ بدونه يظهر الوكيل بحالة «لا مفتاح» ولا يختلق ردوداً.",
            listOf("مفتاح", "حفظ", "keystore", "اختبار اتصال", "test connection")),
        CatalogEntry("route.authorized.scope", CatalogKind.ROUTE, "تأكيد نطاق مصرّح", "Confirm Authorized Scope", 2,
            "Web/API أو Matheux ← أكّد أن النطاق لك/مصرّح قبل الفحص النشط",
            "الفحص النشط الأعمق (طلبات غير GET ومسارات إضافية) يعمل فقط على مضيف أكّدت تصريحه؛ التصفح والقراءة العامة متاحان دون ذلك.",
            listOf("مصرّح", "authorized", "نطاق", "scope", "فحص نشط", "active"))
    )

    fun byId(id: String): CatalogEntry? = entries.firstOrNull { it.id == id }
    fun screens(): List<CatalogEntry> = entries.filter { it.kind == CatalogKind.SCREEN }
    fun tools(): List<CatalogEntry> = entries.filter { it.kind == CatalogKind.TOOL }

    /** Arabic-insensitive normalization: diacritics, ة/ه, ي/ى, hamza forms. */
    fun normalize(text: String): String = text.lowercase()
        .replace(Regex("[\\u064B-\\u0652\\u0640]"), "")
        .replace('ة', 'ه').replace('ى', 'ي')
        .replace('إ', 'ا').replace('أ', 'ا').replace('آ', 'ا').replace('ؤ', 'و').replace('ئ', 'ي')
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /**
     * Ranked search over titles, routes, how-to text and keywords.
     * Exact title/keyword hits outrank incidental mentions.
     */
    fun search(query: String, limit: Int = 8): List<CatalogEntry> {
        val tokens = normalize(query).split(' ').filter { it.length >= 2 }.distinct()
        if (tokens.isEmpty()) return emptyList()
        return entries.map { entry ->
            val title = normalize(entry.titleAr + " " + entry.titleEn)
            val keywords = entry.keywords.map(::normalize)
            val body = normalize(entry.route + " " + entry.howTo)
            var score = 0
            tokens.forEach { token ->
                if (title.split(' ').contains(token)) score += 6
                else if (title.contains(token)) score += 4
                if (keywords.any { it == token }) score += 5
                else if (keywords.any { it.contains(token) }) score += 3
                if (body.contains(token)) score += 1
            }
            entry to score
        }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<CatalogEntry, Int>> { it.second }.thenBy { it.first.titleAr })
            .take(limit).map { it.first }
    }

    /** Deterministic "where is X" answer, or null when nothing matches. */
    fun whereIs(query: String): String? = search(query, 3).takeIf { it.isNotEmpty() }?.joinToString("\n") { entry ->
        "• ${entry.titleAr} (${entry.titleEn}) — المسار: ${entry.route}. ${entry.howTo}"
    }

    /** Compact catalogue context injected into the agent prompt for navigation help. */
    fun contextForAgent(query: String? = null, limit: Int = 8): String {
        val selected = if (query.isNullOrBlank()) entries else search(query, limit).ifEmpty { screens() }
        return buildString {
            appendLine("كتالوج تطبيق Matheus (استخدمه للمساعدة والتنقل، واذكر المسار حرفياً):")
            selected.forEach { entry ->
                appendLine("- [${entry.id}] ${entry.titleAr} / ${entry.titleEn} | المسار: ${entry.route} | ${entry.howTo}")
            }
        }.trimEnd()
    }
}
