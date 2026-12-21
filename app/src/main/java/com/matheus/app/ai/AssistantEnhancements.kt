package com.matheus.app.ai

/**
 * تحسينات مساعد Matheux كمنطق نقي قابل للاختبار على JVM.
 *
 * لا يعتمد هذا الملف على Android إطلاقاً: كل الواجهات هنا دوال نقية
 * (باستثناء الطابع الزمني الافتراضي في استخراج الذاكرة) حتى يمكن
 * اختبارها باختبارات وحدة عادية وإعادة استخدامها من أي طبقة.
 */

// ---------------------------------------------------------------------------
// أدوات مطابقة داخلية مشتركة
// ---------------------------------------------------------------------------

/**
 * تطبيع نص للمطابقة فقط (لا يُعرض للمستخدم): حروف صغيرة، إزالة التشكيل
 * والتطويل، توحيد صور الهمزة والألف المقصورة والتاء المربوطة، واستبدال
 * علامات الترقيم بمسافات. مثال: «طوّرك؟» تصبح «طورك»، و«الأدلة» تصبح «الادله».
 */
private fun normalizeForMatching(text: String): String {
    val mapped = text.lowercase().map { ch ->
        when (ch) {
            'أ', 'إ', 'آ', 'ٱ' -> 'ا'
            'ى' -> 'ي'
            'ة' -> 'ه'
            'ؤ' -> 'و'
            'ئ' -> 'ي'
            else -> ch
        }
    }.joinToString("")
    val withoutMarks = mapped.filterNot {
        it in 'ً'..'ْ' || it == 'ٰ' || it == 'ـ'
    }
    return withoutMarks
        .replace(Regex("""[^\p{L}\p{N}_]+"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
}

private fun normalizedTokens(text: String): List<String> =
    normalizeForMatching(text).split(' ').filter { it.isNotEmpty() }

/** كلمات وظيفية عربية/إنجليزية لا تحمل معنى بحثياً. */
private val STOP_WORDS: Set<String> = setOf(
    // عربية (بصورتها المطبّعة)
    "في", "من", "الي", "علي", "عن", "ما", "ماذا", "هل", "هو", "هي", "ان",
    "هذا", "هذه", "ذلك", "الذي", "التي", "يلي", "موجود", "قائمه", "قائمة", "فحص", "الحاليه", "الحالية", "الحالي", "ضمن", "عبر", "تلك", "مع", "او", "ثم", "لا", "لم", "لن", "كان", "يكون",
    "عند", "لدى", "بين", "غير", "كل", "اي", "أي", "بعد", "قبل", "عبر", "لدى",
    "انا", "انت", "نحن", "هم", "لي", "لك", "له", "لها", "به", "بها", "فيه", "فيها",
    "عليه", "عليها", "منه", "منها", "ذو", "ذات", "نحو", "لدى", "كي", "حتى", "اذا",
    "لو", "قد", "لقد", "سوف", "ايضا", "جدا", "فقط", "دون", "لدي", "لديك",
    // إنجليزية
    "the", "a", "an", "is", "are", "was", "were", "be", "been", "to", "of", "in",
    "on", "for", "with", "and", "or", "but", "if", "then", "than", "that", "this",
    "it", "its", "i", "you", "he", "she", "we", "they", "my", "your", "me", "him",
    "her", "us", "them", "at", "by", "from", "as", "do", "does", "did", "have",
    "has", "had", "will", "would", "can", "could", "should", "not", "no", "yes",
    "what", "when", "where", "who", "how", "why", "which", "there", "here",
)

// ---------------------------------------------------------------------------
// 1) تنظيف ردود المساعد من مقدمات إعادة التعريف المتكررة
// ---------------------------------------------------------------------------

/**
 * يزيل مقدمات إعادة التعريف القالبية المتكررة من بداية رد المساعد، مثل:
 * «أهلاً بك مجدداً. بصفتي Matheux داخل منصة Matheus، سأساعدك اليوم في...
 * بناءً على الأدلة المتاحة فقط في الجلسة، ودون اختراع أي أسماء Classes أو
 * Methods أو نتائج تنفيذ.»، وعنوان «تحليل الطلب والأدلة المتوفرة» القالبي.
 *
 * القواعد:
 * - لا يُقتطع النص أبداً: يُحذف فقط ما يطابق مقدمة قالبية في أول الرد،
 *   ويبقى كل ما بعدها كما هو حرفياً.
 * - مقدمة التعريف تُحذف فقط عندما لا تكون الرسالة الأولى
 *   ([isFirstAssistantMessage] = false)؛ في الرسالة الأولى التعريف مشروع.
 * - عنوان «تحليل الطلب والأدلة المتوفرة» القالبي يُحذف دائماً إن كان في
 *   المقدمة (عنواناً مستقلاً أو متبوعاً بنقطتين)، لكنه يبقى إن ورد داخل
 *   جملة ذات مضمون أو في وسط النص.
 * - إن كان الرد كله مقدمة قالبية، يُعاد كما هو بدل إعادة نص فارغ.
 */
object AssistantTextCleaner {

    private val headingPatterns: List<Regex> = listOf(
        Regex(
            """^\s*(?:#{1,6}\s*)?(?:\*\*|__)(?:تحليل\s+الطلب\s+والأدلة\s+(?:المتوفرة|المتاحة)|analysis\s+of\s+the\s+request\s+and\s+(?:the\s+)?available\s+evidence)[:：]?\s*(?:\*\*|__)\s*[:：]?\s+""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """^\s*(?:#{1,6}\s*)?(?:\*\*|__)?\s*(?:تحليل\s+الطلب\s+والأدلة\s+(?:المتوفرة|المتاحة)|analysis\s+of\s+the\s+request\s+and\s+(?:the\s+)?available\s+evidence)\s*[:：]?\s*(?:\*\*|__)?\s*(?:[:：]\s*|[.!؟]\s+|\n\s*|$)""",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val introPatterns: List<Regex> = listOf(
        // تحية عودة عربية: «أهلاً بك مجدداً.» / «مرحباً بعودتك،» / «أهلاً بك في Matheus.»
        Regex(
            """^\s*(?:[أإا]هلا[ًٌ]?|مرحبا[ًٌ]?|السلام\s+عليكم)(?:\s+وسهلا[ًٌ]?)?(?:\s+بك|\s+بعودتك)?(?:\s+(?:مجددا[ًٌ]?|من\s+جديد))?(?:\s+(?:في|داخل|على)\s+(?:منصة\s+)?(?:Matheus|ماتيوس|ماثيوس))?\s*(?:[.!؟،,]|\n)\s*""",
            RegexOption.IGNORE_CASE,
        ),
        // تحية عودة إنجليزية
        Regex(
            """^\s*(?:welcome\s+back|hello\s+again|hi\s+again|welcome\s+again)(?:\s+to\s+(?:the\s+)?Matheus(?:\s+platform)?)?\s*(?:[.!?,]|\n)\s*""",
            RegexOption.IGNORE_CASE,
        ),
        // تعريف بالنفس عربي: «بصفتي Matheux داخل منصة Matheus، سأساعدك اليوم في...»
        Regex(
            """^\s*بصفتي\s+(?:Matheux|ماتيوكس|ماثيوكس)[^\n]*?(?:(?=بناء[ًٌ]?\s+على\s+الأدلة)|[.!؟]\s*|\n\s*|$)""",
            RegexOption.IGNORE_CASE,
        ),
        // «أنا Matheux، مساعدك داخل منصة Matheus.» (بشرط ذكر المساعد/المنصة)
        Regex(
            """^\s*[أإا]نا\s+(?:Matheux|ماتيوكس|ماثيوكس)\s*[،,]?\s+(?:مساعدك|داخل\s+منصة|في\s+منصة|على\s+منصة)[^.!؟\n]*(?:[.!؟]\s*|\n\s*|$)""",
            RegexOption.IGNORE_CASE,
        ),
        // تعريف بالنفس إنجليزي: "As Matheux within the Matheus platform, ..."
        Regex(
            """^\s*as\s+Matheux\b[^\n]*?(?:(?=based\s+(?:only\s+)?on\s+the\s+evidence)|[.!?]\s*|\n\s*|$)""",
            RegexOption.IGNORE_CASE,
        ),
        // "I am Matheux, your assistant on the Matheus platform."
        Regex(
            """^\s*i(?:\s+am|'m)\s+Matheux\s*,?\s+(?:your\s+assistant|within\s+the\s+Matheus|on\s+the\s+Matheus|inside\s+the\s+Matheus)[^.!?\n]*(?:[.!?]\s*|\n\s*|$)""",
            RegexOption.IGNORE_CASE,
        ),
        // «سأساعدك اليوم في...» القالبية
        Regex(
            """^\s*سأساعدك\s+اليوم\s+في[^.!؟\n]*(?:\.\.\.|…|[.!؟])?\s*""",
        ),
        // «سأساعدك في ذلك.» العامة القصيرة
        Regex(
            """^\s*سأساعدك\s+في\s+(?:ذلك|هذا|طلبك|الأمر)\s*[.!؟]\s*""",
        ),
        // "I will help you today with..."
        Regex(
            """^\s*i(?:'ll|\s+will)\s+help\s+you\s+today\b[^.!?\n]*(?:\.\.\.|…|[.!?])?\s*""",
            RegexOption.IGNORE_CASE,
        ),
        // إخلاء المسؤولية القالبي عربياً
        Regex(
            """^\s*(?:\.{1,3}|…)?\s*بناء[ًٌ]?\s+على\s+الأدلة[^.!؟\n]*(?:فقط\s+في\s+الجلسة|دون\s+اختراع)[^.!؟\n]*(?:[.!؟]\s*|\n\s*|$)""",
        ),
        // «ودون اختراع أي أسماء Classes أو Methods أو نتائج تنفيذ.» مستقلة
        Regex(
            """^\s*و?دون\s+اختراع\s+أي\s+أسماء[^.!؟\n]*(?:[.!؟]\s*|\n\s*|$)""",
        ),
        // إخلاء المسؤولية القالبي إنجليزياً
        Regex(
            """^\s*(?:\.{1,3}|…)?\s*based\s+(?:only\s+)?on\s+the\s+evidence\s+available[^.!?\n]*(?:without\s+inventing|only)[^.!?\n]*(?:[.!?]\s*|\n\s*|$)""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """^\s*without\s+inventing\s+any\s+(?:class|method)[^.!?\n]*(?:[.!?]\s*|\n\s*|$)""",
            RegexOption.IGNORE_CASE,
        ),
    )

    /**
     * ينظّف [reply] من المقدمات القالبية في بدايته فقط.
     * [isFirstAssistantMessage] تعني أن هذه أول رسالة مساعد في الجلسة،
     * فتُبقى مقدمة التعريف (ويُحذف العنوان القالبي وحده).
     */
    fun clean(reply: String, isFirstAssistantMessage: Boolean): String {
        // Internal catalogue/route tokens never reach Aram (item 10).
        val original = reply
            .replace(Regex("""\[(?:section|route|screen|tab)\.[\w.-]+\]"""), "")
            .replace(Regex("""[ \t]{2,}"""), " ")
            .trim()
        if (original.isEmpty()) return original
        var result = original
        // حلقة محدودة: كل حذف يجب أن يقصّر النص، وإلا نتوقف.
        repeat(16) {
            val patterns = if (isFirstAssistantMessage) {
                headingPatterns
            } else {
                headingPatterns + introPatterns
            }
            var changed = false
            for (pattern in patterns) {
                val match = pattern.find(result) ?: continue
                if (match.range.first != 0) continue
                val stripped = result.substring(match.range.last + 1).trimStart()
                if (stripped.length < result.length) {
                    result = stripped
                    changed = true
                    break
                }
            }
            if (!changed) return if (result.isBlank()) original else result
        }
        return if (result.isBlank()) original else result
    }
}

// ---------------------------------------------------------------------------
// 2) هوية المطوّر
// ---------------------------------------------------------------------------

/**
 * التعرف على أسئلة «من طوّرك؟» بصيغها العربية والإنجليزية، وإجابتها الثابتة.
 * لا يتعرف على أسئلة عن مطوّري منتجات أخرى (مثل «من طوّر أندرويد؟»).
 */
object DeveloperIdentity {

    /** اسم المطوّر كما يجب أن يظهر بالضبط. */
    const val DEVELOPER_NAME: String = "Aram Aoyal"

    /** الإجابة الثابتة عن سؤال المطوّر. */
    fun answer(): String = DEVELOPER_NAME

    private val arabicPatterns: List<Regex> = listOf(
        // من طورك/صنعك/برمجك/أنشأك/صممك/مالكك/مطورك/المطور...
        Regex(
            """(?:من|مين)\s+(?:هو\s+|هي\s+)?(?:الذي\s+|اللي\s+)?(?:طورك|صنعك|برمجك|انشاك|صممك|مالكك|مطورك|صاحبك|بناك|اخترعك|المطور|المنشي|المصمم|المالك|الصانع)(?:\s|$)""",
        ),
        // من قام بتطويرك/بصنعك/ببرمجتك/بإنشائك/بتصميمك
        Regex(
            """(?:من|مين)\s+(?:هو\s+)?(?:قام\s+)?ب(?:تطويرك|صنعك|برمجتك|انشايك|تصميمك|بناءك)(?:\s|$)""",
        ),
        // ما اسم مطورك/المطور/مالكك
        Regex(
            """(?:ما|ماهو|ما\s+هو)\s+اسم\s+(?:مطورك|المطور|مالكك|صانعك|مصممك)(?:\s|$)""",
        ),
        // من مطور هذا التطبيق/المنصة/Matheux/Matheus
        Regex(
            """(?:من|مين)\s+(?:هو\s+)?مطور\s+(?:هذا\s+)?(?:التطبيق|المنصه|البرنامج|matheux|matheus)(?:\s|$)""",
        ),
        // مطورك من؟
        Regex("""مطورك\s+(?:من|مين)(?:\s|$)"""),
    )

    private val englishPatterns: List<Regex> = listOf(
        Regex(
            """who\s+(?:developed|created|made|built|designed|owns|programmed|authored|invented)\s+(?:you|matheux|matheus|this\s+(?:app|platform|application))(?:\s|$)""",
        ),
        Regex(
            """who\s+is\s+(?:your|the)\s+(?:developer|creator|owner|maker|designer|author)(?:\s|$)""",
        ),
        Regex(
            """your\s+(?:developer|creator|owner|maker|designer)(?:\s|$)""",
        ),
        Regex(
            """who\s+is\s+behind\s+(?:you|matheux|matheus)(?:\s|$)""",
        ),
    )

    // حرّاس ضد منتجات أخرى: «مطور واتساب» / "developer of WhatsApp"
    private val arabicOtherProduct = Regex(
        """(?:من|مين)\s+(?:هو\s+)?مطور\s+(?!هذا(?:\s|$)|التطبيق(?:\s|$)|المنصه(?:\s|$)|البرنامج(?:\s|$)|matheux(?:\s|$)|matheus(?:\s|$))""",
    )
    private val englishOtherProduct = Regex(
        """(?:developer|creator|owner|maker|designer)\s+of\s+(?!matheux(?:\s|$)|matheus(?:\s|$)|this(?:\s|$)|you(?:\s|$))""",
    )

    /** هل يسأل [text] عن مطوّر/صانع/مالك هذا المساعد أو منصته؟ */
    fun isDeveloperQuestion(text: String): Boolean {
        val normalized = normalizeForMatching(text)
        if (normalized.isEmpty()) return false
        if (arabicOtherProduct.containsMatchIn(normalized)) return false
        if (englishOtherProduct.containsMatchIn(normalized) &&
            !normalized.contains("your")
        ) {
            return false
        }
        return arabicPatterns.any { it.containsMatchIn(normalized) } ||
            englishPatterns.any { it.containsMatchIn(normalized) }
    }
}

// ---------------------------------------------------------------------------
// 3) محرك التفاعلات (emoji reactions)
// ---------------------------------------------------------------------------

/**
 * اختيار إيموجي تفاعل مناسب لرسالة المستخدم.
 *
 * الأولوية: طلب صريح (إيموجي مُمرَّر في [choose] أو «ضع قلب/😂...» في النص)
 * ثم الخطأ ⚠️، النجاح ✅، الحقن/Frida 🪝، الأخطاء البرمجية 🐛، أسئلة
 * البحث 🔍، الشكر ❤️، المضحك 😂، ثم الفهم العام 👀 للأسئلة و👍 لغيرها.
 * يعيد null إن لم يفهم المساعد الرسالة (ولم يكن فيها طلب صريح)، أو إن
 * كانت الرسالة فارغة.
 */
object ReactionEngine {

    // تسلسل إيموجي واحد مع معدّلاته (variation selector وZWJ)
    private val emojiRegex = Regex(
        """(?:\p{So}|❤|⭐|🔥)(?:️)?(?:‍(?:\p{So}|❤)(?:️)?)*""",
    )

    /** أسماء إيموجي منطوقة عربياً/إنجليزياً -> الإيموجي نفسه. */
    private val emojiWords: Map<String, String> = linkedMapOf(
        "قلب" to "❤️", "قلوب" to "❤️", "heart" to "❤️",
        "ضحك" to "😂", "ضحكه" to "😂", "laugh" to "😂", "laughing" to "😂",
        "اعجاب" to "👍", "لايك" to "👍", "like" to "👍", "thumbs" to "👍",
        "نار" to "🔥", "fire" to "🔥",
        "نجمه" to "⭐", "star" to "⭐",
        "عين" to "👀", "عيون" to "👀", "eyes" to "👀", "eye" to "👀",
        "صح" to "✅", "check" to "✅",
        "تحذير" to "⚠️", "warning" to "⚠️",
        "بحث" to "🔍", "search" to "🔍",
        "خطاف" to "🪝", "hook" to "🪝",
        "حشره" to "🐛", "bug" to "🐛",
        "تفكير" to "🤔", "thinking" to "🤔",
        "تصفيق" to "👏", "clap" to "👏",
        "احتفال" to "🎉", "party" to "🎉", "celebration" to "🎉",
        "حب" to "❤️", "love" to "❤️",
    )

    /** أفعال طلب صريح بصورتها المطبّعة، تُطابَق ككلمات كاملة لا أجزاء كلمات. */
    private val explicitTriggers: Set<String> = setOf(
        "ضع", "حط", "اضف", "تفاعل", "رياكت", "ايموجي", "استخدم",
        "put", "add", "react", "emoji", "use",
    )

    /**
     * يختار إيموجي التفاعل لرسالة [userText].
     * [assistantUnderstood] تعني أن المساعد فهم الرسالة فعلاً؛ بدونها لا
     * تفاعل (إلا لطلب صريح). [requestedEmoji] إيموجي طلبه المستخدم صراحة
     * (أو اسمه مثل «قلب») وله الأولوية القصوى.
     */
    fun choose(
        userText: String,
        assistantUnderstood: Boolean,
        requestedEmoji: String? = null,
    ): String? {
        // 1) طلب صريح مُمرَّر
        if (!requestedEmoji.isNullOrBlank()) {
            extractEmoji(requestedEmoji)?.let { return it }
            emojiWords[normalizeForMatching(requestedEmoji)]?.let { return it }
        }
        val text = userText.trim()
        if (text.isEmpty()) return null
        // 2) طلب صريح داخل النص: «ضع قلب» / «تفاعل بـ 😂» / «react with fire»
        explicitRequestIn(text)?.let { return it }
        if (!assistantUnderstood) return null

        val normalized = normalizeForMatching(text)
        val tokens = normalized.split(' ').filter { it.isNotEmpty() }

        fun has(vararg phrases: String): Boolean =
            phrases.any { normalized.contains(it) }

        // 3) خطأ / فشل
        if (has(
                "خطا", "فشل", "مشكله", "تعطل", "انهار", "لا يعمل", "ما اشتغل",
                "error", "failed", "failure", "crash", "broken", "exception",
            )
        ) return "⚠️"
        // 4) نجاح
        if (has(
                "نجح", "بنجاح", "اشتغل", "يعمل الان", "تم اصلاح", "احسنت",
                "success", "succeeded", "works now", "fixed", "completed", "done",
            ) || "تم" in tokens
        ) return "✅"
        // 5) حقن / Frida / hook
        if (has("حقن", "احقن", "frida", "فريدا", "hook", "هوك", "خطاف")) return "🪝"
        // 6) أخطاء برمجية / ثغرات
        if (has("bug", "حشره", "ثغره", "debug")) return "🐛"
        // 7) سؤال بحث
        if (has("ابحث", "بحث عن", "دور علي", "اين يقع", "search", "find", "lookup")) {
            return "🔍"
        }
        // 8) شكر
        if (has("شكرا", "مشكور", "يعطيك العافيه", "ممتن", "thank")) return "❤️"
        // 9) مضحك
        if (has("ههه", "مضحك", "نكته", "ضحك", "lol", "haha") ||
            text.contains("😂") || text.contains("🤣")
        ) return "😂"
        // 10) فهم عام: 👀 للأسئلة، 👍 لغيرها
        val questionStarts = setOf(
            "ما", "ماذا", "هل", "كيف", "لماذا", "متي", "اين", "من", "كم",
            "how", "what", "why", "when", "where", "who", "can", "could",
        )
        return if (text.contains('؟') || text.contains('?') ||
            tokens.firstOrNull() in questionStarts
        ) {
            "👀"
        } else {
            "👍"
        }
    }

    /** أول إيموجي في [text] إن وجد، مع تطبيع القلب/التحذير بصيغتهما الكاملة. */
    private fun extractEmoji(text: String): String? {
        val found = emojiRegex.find(text)?.value ?: return null
        return when (found) {
            "❤" -> "❤️"
            "⚠" -> "⚠️"
            else -> found
        }
    }

    /** طلب إيموجي صريح داخل النص، أو null. */
    private fun explicitRequestIn(text: String): String? {
        val normalized = normalizeForMatching(text)
        // النص كله اسم إيموجي: «قلب» / «قلب احمر» / «ضحك»
        emojiWords[normalized]?.let { return it }
        if (normalized == "قلب احمر") return "❤️"
        val tokens = normalized.split(' ').filter { it.isNotEmpty() }
        val triggerIndex = tokens.indexOfFirst { it in explicitTriggers }
        if (triggerIndex < 0) return null
        // اسم إيموجي منطوق بعد فعل الطلب: «ضع قلب» / «تفاعل بضحك»
        for (token in tokens.drop(triggerIndex + 1)) {
            emojiWords[token]?.let { return it }
            if (token.length > 1 && token.startsWith("ب")) {
                emojiWords[token.substring(1)]?.let { return it }
            }
        }
        // إيموجي فعلي في النص مع فعل طلب: «تفاعل بـ 😂»
        return extractEmoji(text)
    }
}

// ---------------------------------------------------------------------------
// 4) مخطط نوايا الوكيل (Agent intent planner)
// ---------------------------------------------------------------------------

/** مرحلة نية المستخدم كما يراها المخطط. */
enum class IntentStage {
    /** لا نية تنفيذية معروفة (سؤال عام أو نص غير مفهوم كأمر). */
    IDLE,

    /** النية معروفة لكن ينقصها توضيح (هدف الحقن أو التطبيق أو الرابط...). */
    NEEDS_CLARIFICATION,

    /** الهدف والتطبيق معروفان، والتنفيذ بانتظار تأكيد التصريح. */
    READY_FOR_AUTHORIZATION,

    /** جاهز للتنفيذ مباشرة (بحث، ترجمة، فحص موقع غير تدخلي، أدوات). */
    READY,
}

/**
 * حالة نية واحدة.
 *
 * [stage] المرحلة، [targetApp] التطبيق المستهدف إن عُرف، [goal] الهدف
 * بصياغة عربية موجزة، [needsClarification] هل يلزم سؤال المستخدم،
 * [clarificationQuestion] نص السؤال، [requiresAuthorization] هل يتطلب
 * التنفيذ تأكيد تصريح صريح قبل البدء، و[steps] خطوات تنفيذ حقيقية مرتبة.
 */
data class IntentState(
    val stage: IntentStage = IntentStage.IDLE,
    val targetApp: String? = null,
    val goal: String? = null,
    val needsClarification: Boolean = false,
    val clarificationQuestion: String? = null,
    val requiresAuthorization: Boolean = false,
    val steps: List<String> = emptyList(),
)

/**
 * يحوّل طلب المستخدم إلى [IntentState] قابلة للتنفيذ أو لسؤال توضيحي.
 *
 * أهم قاعدة: طلب حقن تطبيق مذكور أو موجود في قائمة الفحص دون هدف محدد
 * لا يُنفَّذ ولا يُخمَّن هدفه، بل يُسأل: «ما الذي تريده بالضبط من حقن X؟...».
 * وعندما يجيب المستخدم بالهدف (مراقبة، تتبع شبكة، تشفير، دوال، تسجيل
 * دخول ضمن اختبار مصرح...) في الرسالة التالية مع تمرير الحالة السابقة في
 * [plan]، تصبح الحالة [IntentStage.READY_FOR_AUTHORIZATION] بخطوات حقيقية
 * تبدأ بتأكيد التصريح. يتعرف المخطط أيضاً على بحث صورة/مكان، حقن مكان،
 * ترجمة تطبيق، فحص موقع، وطلب أدوات أمن.
 */
object AgentIntentPlanner {

    private val packageRegex = Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*){2,}""")
    private val urlRegex = Regex("""https?://[^\s]+""", RegexOption.IGNORE_CASE)
    private val domainRegex = Regex(
        """\b(?:[A-Za-z0-9-]+\.)+(?:com|net|org|io|dev|app|info|me|co|sa|eg|ae|kw|qa|jo|lb|ps|sy|iq|ye|om|bh)(?:/[^\s]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val quotedRegex = Regex("«([^»]{2,60})»|\"([^\"]{2,60})\"")

    /** كلمات لا يمكن أن تكون اسم تطبيق مستهدفاً بعد فعل الأمر. */
    private val nonAppTokens: Set<String> = setOf(
        "في", "من", "علي", "الي", "بهدف", "دون", "لكي", "عشان", "مكان",
        "موقع", "صوره", "صورة", "ادوات", "أدوات", "التطبيق", "تطبيق", "هذا",
        "هذه", "ذلك", "الذي", "التي", "يلي", "موجود", "قائمه", "قائمة", "فحص", "الحاليه", "الحالية", "الحالي", "ضمن", "عبر", "the", "a", "an", "app", "application", "to", "for",
        "into", "with", "location", "place", "image", "photo",
    )

    /**
     * يخطط لطلب [text]. [knownApps] أسماء/حزم التطبيقات في قائمة الفحص
     * الحالية. [previous] حالة النية السابقة إن كان المخطط بانتظار إجابة
     * توضيحية من المستخدم.
     */
    fun plan(
        text: String,
        knownApps: List<String> = emptyList(),
        previous: IntentState? = null,
    ): IntentState {
        val raw = text.trim()
        if (raw.isEmpty()) {
            return previous?.takeIf { it.needsClarification } ?: IntentState(
                stage = IntentStage.NEEDS_CLARIFICATION,
                needsClarification = true,
                clarificationQuestion = "ما الذي تريد أن أساعدك فيه؟",
            )
        }
        val normalized = normalizeForMatching(raw)

        // --- إجابة عن سؤال توضيحي سابق -----------------------------------
        if (previous != null && previous.needsClarification) {
            continuePrevious(raw, normalized, knownApps, previous)?.let { return it }
        }

        // --- حقن مكان/موقع -------------------------------------------------
        if (isLocationInjection(normalized)) {
            // «احقن هذا المكان» داخل سياق تطبيق مفحوص يعني ذلك التطبيق
            val target = extractTargetApp(raw, knownApps)
                ?: singleKnownApp(knownApps)
            return if (target != null) {
                readyForAuthorization(target, "حقن الموقع")
            } else {
                IntentState(
                    stage = IntentStage.NEEDS_CLARIFICATION,
                    goal = "حقن الموقع",
                    needsClarification = true,
                    clarificationQuestion = "في أي تطبيق تريد حقن الموقع؟ " +
                        "وما الموقع أو الهدف الذي تريد اختباره ضمن بيئة مصرّح بها؟",
                    requiresAuthorization = true,
                )
            }
        }

        // --- حقن تطبيق -----------------------------------------------------
        if (isInjectionRequest(normalized)) {
            val goal = detectGoal(normalized)
            val target = extractTargetApp(raw, knownApps)
                ?: genericAppReference(normalized, knownApps)
                ?: singleKnownApp(knownApps)
            if (target == null) {
                val displayApps = displayKnownApps(knownApps)
                val question = if (displayApps.size > 1 &&
                    mentionsGenericApp(normalized)
                ) {
                    "أي تطبيق تريد حقنه؟ التطبيقات في قائمة الفحص: " +
                        displayApps.joinToString("، ") + "."
                } else {
                    "أي تطبيق تريد حقنه؟ اذكر اسم التطبيق أو اختره من قائمة الفحص."
                }
                return IntentState(
                    stage = IntentStage.NEEDS_CLARIFICATION,
                    goal = goal,
                    needsClarification = true,
                    clarificationQuestion = question,
                    requiresAuthorization = true,
                )
            }
            if (goal == null) {
                return IntentState(
                    stage = IntentStage.NEEDS_CLARIFICATION,
                    targetApp = target,
                    needsClarification = true,
                    clarificationQuestion = "ما الذي تريده بالضبط من حقن $target؟ " +
                        "هل تريد مراقبة الدوال، تتبّع الشبكة، فحص التشفير، " +
                        "أم تتبّع تسجيل الدخول ضمن اختبار مصرّح به؟",
                    requiresAuthorization = true,
                )
            }
            return readyForAuthorization(target, goal)
        }

        // --- ترجمة تطبيق ---------------------------------------------------
        if (isAppTranslation(normalized, raw, knownApps)) {
            val language = detectTargetLanguage(normalized)
            val goal = if (language != null) {
                "ترجمة التطبيق إلى $language"
            } else {
                "ترجمة التطبيق"
            }
            val target = extractTargetApp(raw, knownApps)
                ?: genericAppReference(normalized, knownApps)
            if (target == null) {
                val displayApps = displayKnownApps(knownApps)
                val question = if (displayApps.size > 1 &&
                    mentionsGenericApp(normalized)
                ) {
                    "أي تطبيق تريد ترجمته؟ التطبيقات في قائمة الفحص: " +
                        displayApps.joinToString("، ") + "."
                } else {
                    "أي تطبيق تريد ترجمته؟ اذكر اسم التطبيق أو اختره من قائمة الفحص."
                }
                return IntentState(
                    stage = IntentStage.NEEDS_CLARIFICATION,
                    goal = goal,
                    needsClarification = true,
                    clarificationQuestion = question,
                )
            }
            return translationReady(target, goal)
        }

        // --- فحص موقع ------------------------------------------------------
        if (isWebsiteCheck(normalized)) {
            val url = urlRegex.find(raw)?.value ?: domainRegex.find(raw)?.value
            if (url == null) {
                return IntentState(
                    stage = IntentStage.NEEDS_CLARIFICATION,
                    goal = "فحص موقع",
                    needsClarification = true,
                    clarificationQuestion = "ما رابط الموقع الذي تريد فحصه؟",
                )
            }
            return IntentState(
                stage = IntentStage.READY,
                goal = "فحص موقع $url",
                steps = listOf(
                    "التحقق من الرابط $url وأنه الموقع المقصود فعلاً.",
                    "فحص غير تدخلي: شهادة HTTPS وإعدادات TLS وترويسات الأمان.",
                    "فحص سجلات DNS والخدمات الظاهرة من الخارج دون أي محاولة اختراق.",
                    "تلخيص النتائج بالأدلة المرصودة فقط، واقتراح إصلاحات إن وجدت ملاحظات.",
                ),
            )
        }

        // --- بحث صورة / مكان ----------------------------------------------
        searchKind(normalized)?.let { kind ->
            val subjectTokens = normalizedTokens(raw).filterNot {
                it in setOf(
                    "ابحث", "بحث", "دور", "عن", "صوره", "مكان", "موقع",
                    "search", "find", "for", "image", "photo", "place",
                    "location", "اين", "يقع", "where", "is",
                )
            }
            if (subjectTokens.isEmpty()) {
                return IntentState(
                    stage = IntentStage.NEEDS_CLARIFICATION,
                    goal = "بحث $kind",
                    needsClarification = true,
                    clarificationQuestion = if (kind == "صورة") {
                        "عن أي صورة تريد أن أبحث؟ صِفها أو أرفقها."
                    } else {
                        "عن أي مكان تريد أن أبحث؟ اذكر اسمه أو صِفه."
                    },
                )
            }
            val placeStep = if (kind == "مكان") {
                "عرض العنوان والإحداثيات وساعات العمل إن توفرت من المصدر."
            } else {
                "عرض الصور المطابقة مع روابط مصادرها للتحقق منها."
            }
            return IntentState(
                stage = IntentStage.READY,
                goal = "بحث $kind",
                steps = listOf(
                    "استخراج كلمات البحث من وصفك: ${subjectTokens.joinToString(" ")}.",
                    "البحث عن $kind مطابقة والتحقق من تطابق النتائج مع الوصف.",
                    placeStep,
                ),
            )
        }

        // --- أدوات أمن -----------------------------------------------------
        if (isSecurityToolsRequest(normalized)) {
            return IntentState(
                stage = IntentStage.READY,
                goal = "استعراض أدوات الأمن",
                steps = listOf(
                    "عرض أدوات الأمن المتاحة مصنّفة: فحص تطبيق، تتبّع شبكة، " +
                        "فحص موقع، وفحص تشفير.",
                    "سؤالك عن الهدف والتطبيق/الموقع المستهدف لاختيار الأداة المناسبة.",
                    "تشغيل الأداة المختارة فقط على هدف تملكه أو مصرّح لك باختباره.",
                ),
            )
        }

        // --- طلب مساعدة عام مبهم ------------------------------------------
        if (normalized in setOf("ساعدني", "مساعده", "help", "اريد مساعده")) {
            return IntentState(
                stage = IntentStage.NEEDS_CLARIFICATION,
                needsClarification = true,
                clarificationQuestion = "بماذا أساعدك؟ حقن تطبيق، ترجمة تطبيق، " +
                    "فحص موقع، بحث صورة/مكان، أم أدوات أمن؟",
            )
        }

        return IntentState(stage = IntentStage.IDLE)
    }

    // -- متابعة حالة سابقة بانتظار توضيح ------------------------------------

    /**
     * يحاول تفسير الرسالة الحالية إجابةً عن سؤال توضيحي سابق.
     * يعيد null إن كانت الرسالة نية جديدة مستقلة يجب تخطيطها من الصفر.
     */
    private fun continuePrevious(
        raw: String,
        normalized: String,
        knownApps: List<String>,
        previous: IntentState,
    ): IntentState? {
        // نية جديدة صريحة مختلفة تلغي الانتظار
        val startsNewIntent = isAppTranslation(normalized, raw, knownApps) ||
            isWebsiteCheck(normalized) ||
            searchKind(normalized) != null ||
            isSecurityToolsRequest(normalized) ||
            (isInjectionRequest(normalized) &&
                extractTargetApp(raw, knownApps) != null &&
                extractTargetApp(raw, knownApps) != previous.targetApp)
        if (startsNewIntent) return null

        val previousTarget = previous.targetApp
        val previousGoal = previous.goal

        // بانتظار هدف لحقن تطبيق معروف
        if (previousTarget != null && previousGoal == null) {
            val goal = detectGoal(normalized)
                ?: if (isLocationInjection(normalized)) "حقن الموقع" else null
            if (goal != null) return readyForAuthorization(previousTarget, goal)
            // إجابة مبهمة: أعد السؤال نفسه دون تخمين
            return previous.copy(stage = IntentStage.NEEDS_CLARIFICATION)
        }

        // بانتظار رابط موقع
        if (previousGoal == "فحص موقع") {
            val url = urlRegex.find(raw)?.value ?: domainRegex.find(raw)?.value
            if (url != null) {
                return plan("افحص موقع $url", knownApps, null)
            }
            return previous.copy(stage = IntentStage.NEEDS_CLARIFICATION)
        }

        // بانتظار اسم تطبيق وهدف معروف (حقن بهدف، حقن موقع، ترجمة)
        if (previousTarget == null && previousGoal != null) {
            val candidate = extractTargetApp(raw, knownApps)
                ?: raw.takeIf {
                    normalizedTokens(raw).size in 1..3 &&
                        !normalized.contains("لا اعرف") &&
                        !normalized.contains("مش عارف")
                }
            if (candidate != null) {
                return if (previousGoal.startsWith("ترجمة")) {
                    translationReady(candidate, previousGoal)
                } else {
                    readyForAuthorization(candidate, previousGoal)
                }
            }
            return previous.copy(stage = IntentStage.NEEDS_CLARIFICATION)
        }

        return null
    }

    // -- حالات جاهزة ---------------------------------------------------------

    private fun readyForAuthorization(targetApp: String, goal: String): IntentState =
        IntentState(
            stage = IntentStage.READY_FOR_AUTHORIZATION,
            targetApp = targetApp,
            goal = goal,
            needsClarification = false,
            clarificationQuestion = null,
            requiresAuthorization = true,
            steps = listOf(
                "تأكيد التصريح: تأكيد أن لديك إذناً صريحاً باختبار $targetApp " +
                    "على جهاز أو بيئة اختبار تملكها أو مصرّح لك بها، قبل أي تنفيذ.",
                "فحص الأدلة: مراجعة أدلة فحص $targetApp الحالية (الحزم والدوال " +
                    "والنتائج السابقة) لتحديد نقطة الحقن المناسبة لهدف «$goal» " +
                    "دون افتراض أسماء غير موثقة.",
                "توليد الـ hook: إنشاء سكربت Frida يستهدف «$goal» بناءً على " +
                    "الأدلة المؤكدة فقط.",
                "التشغيل: حقن السكربت في $targetApp وتشغيله داخل بيئة " +
                    "الاختبار المصرّح بها.",
                "التحقق من الأحداث: مراقبة أحداث الـ hook والتأكد من وصول " +
                    "نتائج فعلية قبل اعتبار الهدف محققاً.",
                "التوثيق: حفظ الأحداث والنتائج في تقرير الجلسة.",
            ),
        )

    private fun translationReady(targetApp: String, goal: String): IntentState =
        IntentState(
            stage = IntentStage.READY,
            targetApp = targetApp,
            goal = goal,
            steps = listOf(
                "استخراج موارد النصوص من $targetApp وحصرها قبل الترجمة.",
                "تنفيذ «$goal» مع الحفاظ على المتغيرات وصيغ التنسيق داخل النصوص.",
                "إعادة تطبيق الترجمة على موارد التطبيق وإعادة بنائه إن لزم.",
                "التحقق من الواجهة بعد الترجمة: عدم كسر التنسيق أو اقتطاع النصوص.",
            ),
        )

    // -- كشف الأنواع ---------------------------------------------------------

    private fun isLocationInjection(normalized: String): Boolean {
        if (normalized.contains("موقع وهمي") ||
            normalized.contains("fake gps") ||
            normalized.contains("gps spoof") ||
            normalized.contains("inject location")
        ) return true
        val inject = normalized.contains("حقن") || normalized.contains("احقن")
        val place = normalized.contains("موقع") || normalized.contains("مكان") ||
            normalized.contains("gps") || normalized.contains("location")
        return inject && place
    }

    private fun isInjectionRequest(normalized: String): Boolean {
        if (normalized.contains("حقن") || normalized.contains("احقن") ||
            normalized.contains("inject")
        ) return true
        val tool = normalized.contains("frida") || normalized.contains("فريدا") ||
            normalized.contains("hook") || normalized.contains("هوك")
        val tokens = normalized.split(' ')
        val action = listOf(
            "اريد", "استخدم", "شغل", "طبق", "use", "run", "apply",
        ).any { normalized.contains(it) } ||
            "علي" in tokens || "في" in tokens
        return tool && action
    }

    private fun isAppTranslation(
        normalized: String,
        raw: String,
        knownApps: List<String>,
    ): Boolean {
        val translate = normalized.contains("ترجم") ||
            normalized.contains("translate") || normalized.contains("translation")
        if (!translate) return false
        // «ترجم هذه الجملة» ترجمة نص لا تطبيق؛ يلزم ذكر تطبيق أو اسم معروف
        // أو اسم لاتيني مبدوء بحرف كبير بعد فعل الترجمة.
        val knownMentioned = knownApps.any { app ->
            app.isNotBlank() && raw.contains(app, ignoreCase = true)
        }
        return normalized.contains("تطبيق") || normalized.contains("app") ||
            knownMentioned ||
            Regex("""translate\s+(?:the\s+)?[A-Z]""").containsMatchIn(raw)
    }

    private fun isWebsiteCheck(normalized: String): Boolean {
        val check = normalized.contains("افحص") || normalized.contains("فحص") ||
            normalized.contains("scan") || normalized.contains("check")
        val site = normalized.contains("موقع") || normalized.contains("website") ||
            normalized.contains("site") || normalized.contains("رابط") ||
            normalized.contains("url")
        return check && site
    }

    /** «صورة» أو «مكان» إن كان الطلب بحثاً عن أحدهما، وإلا null. */
    private fun searchKind(normalized: String): String? {
        val searching = normalized.contains("ابحث") ||
            normalized.contains("بحث") || normalized.contains("دور") ||
            normalized.contains("search") || normalized.contains("find") ||
            normalized.contains("اين يقع") || normalized.contains("where is")
        if (!searching) return null
        return when {
            normalized.contains("صوره") || normalized.contains("image") ||
                normalized.contains("photo") || normalized.contains("picture") ->
                "صورة"
            normalized.contains("مكان") || normalized.contains("موقع") ||
                normalized.contains("place") || normalized.contains("location") ||
                normalized.contains("اين يقع") || normalized.contains("where is") ->
                "مكان"
            else -> null
        }
    }

    private fun isSecurityToolsRequest(normalized: String): Boolean =
        normalized.contains("ادوات امن") || normalized.contains("ادوات الامن") ||
            normalized.contains("security tools") ||
            normalized.contains("اداه فحص") ||
            (normalized.contains("الادوات") && normalized.contains("متاحه"))

    // -- الهدف والتطبيق المستهدف ---------------------------------------------

    /**
     * هدف حقن محدد من نص مطبّع، أو null إن لم يذكر المستخدم هدفاً.
     * الترتيب من الأكثر تحديداً إلى الأعم.
     */
    private fun detectGoal(rawNormalized: String): String? {
        // «قائمة الفحص» ليست هدف فحص
        val normalized = rawNormalized
            .replace("قايمه الفحص", " ")
            .replace("قايمه فحص", " ")
        return when {
        normalized.contains("تسجيل الدخول") || normalized.contains("تسجيل دخول") ||
            normalized.contains("login") || normalized.contains("sign in") ->
            "تتبع تسجيل الدخول"
        normalized.contains("ssl pinning") || normalized.contains("تثبيت الشهاده") ->
            "فحص تثبيت الشهادة (SSL pinning)"
        normalized.contains("شبكه") || normalized.contains("اتصالات") ||
            normalized.contains("network") || normalized.contains("طلبات http") ->
            "تتبع الشبكة"
        normalized.contains("تشفير") || normalized.contains("crypto") ||
            normalized.contains("encryption") || normalized.contains("decrypt") ->
            "فحص التشفير"
        normalized.contains("دوال") || normalized.contains("داله") ||
            normalized.contains("functions") || normalized.contains("methods") ||
            normalized.contains("function") || normalized.contains("method") ->
            "مراقبة الدوال"
        normalized.contains("ملفات") || normalized.contains("files") ->
            "مراقبة الملفات"
        normalized.contains("تخزين") || normalized.contains("storage") ||
            normalized.contains("sharedpreferences") ||
            normalized.contains("قاعده بيانات") || normalized.contains("database") ->
            "فحص التخزين"
        normalized.contains("واجهه") || normalized.contains("شاشات") ||
            normalized.contains(" ui ") || normalized.endsWith(" ui") ->
            "مراقبة الواجهة"
        normalized.contains("مراقبه") || normalized.contains("رصد") ||
            normalized.contains("تتبع") || normalized.contains("monitor") ||
            normalized.contains("track") || normalized.contains("trace") ||
            normalized.contains("observe") ->
            "مراقبة سلوك التطبيق"
        normalized.contains("فحص") || normalized.contains("تحليل") ||
            normalized.contains("analyze") || normalized.contains("inspect") ->
            "فحص سلوك التطبيق"
        else -> null
        }
    }

    private fun detectTargetLanguage(normalized: String): String? = when {
        normalized.contains("الانجليزيه") || normalized.contains("english") ->
            "الإنجليزية"
        normalized.contains("العربيه") || normalized.contains("arabic") ->
            "العربية"
        normalized.contains("الفرنسيه") || normalized.contains("french") ->
            "الفرنسية"
        normalized.contains("الاسبانيه") || normalized.contains("spanish") ->
            "الإسبانية"
        normalized.contains("الالمانيه") || normalized.contains("german") ->
            "الألمانية"
        normalized.contains("التركيه") || normalized.contains("turkish") ->
            "التركية"
        else -> null
    }

    private fun mentionsGenericApp(normalized: String): Boolean =
        normalized.contains("التطبيق") || normalized.contains("هذا التطبيق") ||
            normalized.contains("the app") || normalized.contains("this app")

    private fun isPackageName(value: String): Boolean =
        Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+""").matches(value)

    /**
     * أسماء العرض في قائمة الفحص دون أسماء الحزم؛ القائمة قد تحوي اسم
     * التطبيق وحزمته معاً وهما تطبيق واحد لا اثنان.
     */
    private fun displayKnownApps(knownApps: List<String>): List<String> =
        knownApps.filter { it.isNotBlank() && !isPackageName(it.trim()) }

    /** التطبيق الوحيد في قائمة الفحص إن كان واحداً فعلاً، وإلا null. */
    private fun singleKnownApp(knownApps: List<String>): String? {
        val displayApps = displayKnownApps(knownApps)
        if (displayApps.size == 1) return displayApps.single()
        val packages = knownApps.filter { isPackageName(it.trim()) }
        return if (displayApps.isEmpty() && packages.size == 1) {
            packages.single()
        } else {
            null
        }
    }

    /** «احقن التطبيق» مع تطبيق واحد في قائمة الفحص يعني ذلك التطبيق. */
    private fun genericAppReference(
        normalized: String,
        knownApps: List<String>,
    ): String? =
        if (mentionsGenericApp(normalized)) singleKnownApp(knownApps) else null

    /**
     * يستخرج اسم التطبيق المستهدف: من قائمة الفحص أولاً (الأطول تطابقاً)،
     * ثم اسم حزمة، ثم اسم مقتبس، ثم ما يلي «تطبيق» أو فعل الأمر.
     */
    private fun extractTargetApp(raw: String, knownApps: List<String>): String? {
        val normalizedRaw = normalizeForMatching(raw)
        knownApps
            .filter { it.isNotBlank() }
            .sortedByDescending { it.length }
            .firstOrNull { app ->
                raw.contains(app, ignoreCase = true) ||
                    normalizedRaw.contains(normalizeForMatching(app))
            }
            ?.let { return it }

        packageRegex.find(raw)?.value?.let { return it }

        quotedRegex.find(raw)?.let { match ->
            val quoted = (match.groupValues[1].ifEmpty { match.groupValues[2] }).trim()
            if (quoted.isNotEmpty() &&
                normalizeForMatching(quoted) !in nonAppTokens &&
                detectGoal(normalizeForMatching(quoted)) == null
            ) {
                return quoted
            }
        }

        // «تطبيق واتساب» / «في تطبيق خرائط»
        Regex("""تطبيق\s+([^\s،,.:؛؟?!]+)""").find(raw)?.groupValues?.get(1)
            ?.let { candidate -> validAppCandidate(candidate)?.let { return it } }

        // «احقن واتساب» / "inject WhatsApp" / «ترجم خرائط إلى...»
        Regex(
            """(?:حقن|احقن|inject(?:ion)?|ترجم(?:ة)?|translate)\s+(?:the\s+)?(?:تطبيق\s+|app\s+|application\s+)?([^\s،,.:؛؟?!]+(?:\s+[A-Z][A-Za-z0-9]+)?)""",
            RegexOption.IGNORE_CASE,
        ).find(raw)?.groupValues?.get(1)
            ?.let { candidate -> validAppCandidate(candidate)?.let { return it } }

        return null
    }

    /** يتحقق أن المرشح اسم تطبيق معقول لا حرف جر أو هدف أو كلمة عامة. */
    private fun validAppCandidate(candidate: String): String? {
        val cleaned = candidate.trim().trim('«', '»', '"', '\'', '(', ')')
        if (cleaned.isEmpty()) return null
        val firstToken = normalizeForMatching(cleaned).split(' ').firstOrNull()
            ?: return null
        if (firstToken in nonAppTokens) return null
        // «لمراقبة/لفحص/لتتبع...» هدف لا اسم تطبيق
        if (firstToken.startsWith("ل") &&
            detectGoal(firstToken.substring(1)) != null
        ) {
            return null
        }
        if (detectGoal(normalizeForMatching(cleaned)) != null &&
            normalizedTokens(cleaned).size == 1
        ) {
            return null
        }
        return cleaned
    }
}

// ---------------------------------------------------------------------------
// 5) الذاكرة الطويلة (حقائق آمنة عن المستخدم)
// ---------------------------------------------------------------------------

/**
 * حقيقة ذاكرة واحدة. [kind] نوعها (انظر ثوابت [MemoryFact])، [value]
 * قيمتها كما قالها المستخدم، و[updatedAt] وقت آخر تحديث (epoch millis).
 */
data class MemoryFact(
    val kind: String,
    val value: String,
    val updatedAt: Long = 0L,
) {
    companion object {
        const val KIND_NAME: String = "name"
        const val KIND_PREFERENCE: String = "preference"
        const val KIND_DISLIKE: String = "dislike"
        const val KIND_AVOID: String = "avoid"
        const val KIND_LANGUAGE: String = "language"
        const val KIND_PROJECT: String = "project"
    }
}

/**
 * استخراج تفضيلات صريحة آمنة فقط من كلام المستخدم: الاسم، ما يفضّله/يحبه،
 * لغته، مشروعه/ما يعمل عليه، وما لا يريده. لا تُستخرج أي أسرار: أي جملة
 * تذكر api key/password/token/كلمة مرور ونحوها تُتجاهل بالكامل، وكذلك أي
 * قيمة تبدو رمزاً سرياً طويلاً. الأسئلة لا تُستخرج كحقائق.
 */
object UserMemoryExtractor {

    /** أقصى طول لقيمة حقيقة واحدة؛ تُقص عند حد كلمة إن تجاوزته. */
    private const val MAX_VALUE_CHARS: Int = 160

    private val secretKeywords: List<String> = listOf(
        "api key", "apikey", "api_key", "password", "passwd", "token",
        "secret", "private key", "access key",
        "كلمه المرور", "كلمه السر", "مفتاح api", "رمز الدخول", "بيانات الدخول",
    )

    private val secretValueRegex = Regex(
        """(?:sk-[A-Za-z0-9]|ghp_[A-Za-z0-9]|github_pat_|AKIA[0-9A-Z]|xox[baprs]-)""" +
            """|(?=[A-Za-z0-9_\-]{24,})(?=[A-Za-z0-9_\-]*\d)(?=[A-Za-z0-9_\-]*[A-Za-z])""" +
            """[A-Za-z0-9_\-]{24,}""",
    )

    private data class PatternSpec(val kind: String, val regex: Regex)

    // الترتيب مهم: النفي قبل الإثبات حتى لا تلتقط «أحب» داخل «لا أحب»
    private val patterns: List<PatternSpec> = listOf(
        PatternSpec(
            MemoryFact.KIND_DISLIKE,
            Regex(
                """(?:لا\s+أحب|لا\s+احب|أكره|اكره)\s+(?:أن\s+|ان\s+)?([^.!؟?\n،,؛;]+)""",
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_DISLIKE,
            Regex(
                """\bi\s+(?:really\s+)?(?:dislike|hate)\s+([^.!?\n,;]+)""" +
                    """|\bi\s+(?:don'?t|do\s+not)\s+like\s+([^.!?\n,;]+)""",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_AVOID,
            Regex(
                """(?:لا\s+أريد|لا\s+اريد|لا\s+أرغب\s+في|لا\s+ارغب\s+في)\s+(?:أن\s+|ان\s+)?([^.!؟?\n،,؛;]+)""",
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_AVOID,
            Regex(
                """\bi\s+(?:don'?t|do\s+not)\s+want\s+(?:to\s+)?([^.!?\n,;]+)""",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_NAME,
            Regex(
                """(?:اسمي|نادني|ناديني)\s+(?:هو\s+)?([^\s.!؟?،,؛;]+(?:\s+(?!وأفضل|وافضل|وأحب|واحب|وأعمل|واعمل|ولغتي|ومشروعي)[^\s.!؟?،,؛;]+){0,2})""",
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_NAME,
            Regex(
                """\bmy\s+name\s+is\s+([A-Za-z][A-Za-z'\-]*(?:\s+[A-Z][A-Za-z'\-]*){0,2})""" +
                    """|\bcall\s+me\s+([A-Za-z][A-Za-z'\-]*(?:\s+[A-Z][A-Za-z'\-]*){0,2})""",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_LANGUAGE,
            Regex(
                """لغتي\s+(?:المفضلة\s+)?(?:هي\s+)?([^\s.!؟?،,؛;]+(?:\s+[^\s.!؟?،,؛;]+){0,1})""" +
                    """|أتحدث\s+([^\s.!؟?،,؛;]+(?:\s+[^\s.!؟?،,؛;]+){0,1})""" +
                    """|اتحدث\s+([^\s.!؟?،,؛;]+(?:\s+[^\s.!؟?،,؛;]+){0,1})""",
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_LANGUAGE,
            Regex(
                """\bmy\s+language\s+is\s+([A-Za-z]+(?:\s+and\s+[A-Za-z]+)?)""" +
                    """|\bi\s+speak\s+([A-Za-z]+(?:\s+and\s+[A-Za-z]+)?)""",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_PROJECT,
            Regex(
                """مشروعي\s+(?:هو\s+)?([^.!؟?\n،,؛;]+)""" +
                    """|(?:أعمل|اعمل)\s+على\s+([^.!؟?\n،,؛;]+)""",
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_PROJECT,
            Regex(
                """\bmy\s+project\s+is\s+([^.!?\n,;]+)""" +
                    """|\bi(?:'m|\s+am)\s+working\s+on\s+([^.!?\n,;]+)""" +
                    """|\bi\s+work\s+on\s+([^.!?\n,;]+)""",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_PREFERENCE,
            Regex(
                """(?:أفضل|افضل|أحب|احب|يعجبني)\s+(?:أن\s+|ان\s+)?([^.!؟?\n،,؛;]+)""",
            ),
        ),
        PatternSpec(
            MemoryFact.KIND_PREFERENCE,
            Regex(
                """\bi\s+(?:really\s+)?(?:prefer|like|love)\s+(?:to\s+)?([^.!?\n,;]+)""",
                RegexOption.IGNORE_CASE,
            ),
        ),
    )

    /** كلمات تقطع قيمة الاسم/اللغة إن ظهرت (بداية جملة جديدة بواو العطف). */
    private val valueCutTokens: Set<String> = setOf(
        "وأفضل", "وافضل", "وأحب", "واحب", "وأعمل", "واعمل", "ولغتي",
        "ومشروعي", "أفضل", "أحب", "أعمل", "افضل", "احب", "اعمل",
        "and", "but",
    )

    /**
     * يستخرج الحقائق الصريحة الآمنة من [userText]، مختومة بـ[now].
     * يعيد قائمة فارغة إن لم يقل المستخدم شيئاً قابلاً للحفظ بأمان.
     */
    fun extract(
        userText: String,
        now: Long = System.currentTimeMillis(),
    ): List<MemoryFact> {
        val text = userText.trim()
        if (text.isEmpty()) return emptyList()
        val facts = mutableListOf<MemoryFact>()
        val claimedRanges = mutableListOf<IntRange>()
        val seen = mutableSetOf<String>()

        for (spec in patterns) {
            for (match in spec.regex.findAll(text)) {
                val valueGroup = match.groups.drop(1)
                    .firstOrNull { !it?.value.isNullOrBlank() } ?: continue
                // الادعاء على نطاق القيمة فقط حتى لا يحجب حقيقة مجاورة
                if (claimedRanges.any { rangesOverlap(it, valueGroup.range) }) {
                    continue
                }
                val rawValue = valueGroup.value
                val sentence = sentenceAround(text, match.range)
                if (isSecretSentence(sentence)) continue
                if (isQuestionContext(text, match.range)) continue
                val value = cleanValue(rawValue, spec.kind) ?: continue
                if (secretValueRegex.containsMatchIn(value)) continue
                if (isSecretSentence(value)) continue
                // ادّعِ الجزء المستخدم فعلاً من القيمة فقط (قبل أي قطع)
                claimedRanges += valueGroup.range.first..
                    (valueGroup.range.first + value.length - 1)
                val key = spec.kind + "|" + normalizeForMatching(value)
                if (seen.add(key)) {
                    facts += MemoryFact(kind = spec.kind, value = value, updatedAt = now)
                }
            }
        }
        return facts
    }

    /** ترتيب الحقائق بحسب صلتها باستعلام؛ انظر [LongMemory.relevant]. */
    fun relevant(
        facts: List<MemoryFact>,
        query: String,
        limit: Int = 5,
    ): List<MemoryFact> = LongMemory.relevant(facts, query, limit)

    /** ملخص مضغوط للحقائق؛ انظر [LongMemory.summary]. */
    fun summary(facts: List<MemoryFact>): String = LongMemory.summary(facts)

    private fun rangesOverlap(a: IntRange, b: IntRange): Boolean =
        a.first <= b.last && b.first <= a.last

    /** الجملة المحيطة بمطابقة، لفحص الأسرار والأسئلة. */
    private fun sentenceAround(text: String, range: IntRange): String {
        var start = range.first
        while (start > 0 && text[start - 1] !in ".!؟?\n") start--
        var end = range.last + 1
        while (end < text.length && text[end] !in ".!؟?\n") end++
        return text.substring(start, end)
    }

    private fun isSecretSentence(sentence: String): Boolean {
        val normalized = normalizeForMatching(sentence)
        // التطبيع يحوّل api_key إلى api_key (الشرطة السفلية تبقى) وapi-key إلى api key
        return secretKeywords.any { keyword ->
            normalized.contains(normalizeForMatching(keyword)) ||
                sentence.lowercase().contains(keyword)
        }
    }

    /** هل المطابقة داخل سؤال («هل أحب القهوة؟») لا تصريح؟ */
    private fun isQuestionContext(text: String, range: IntRange): Boolean {
        val sentence = sentenceAround(text, range)
        var sentenceStart = range.first
        while (sentenceStart > 0 && text[sentenceStart - 1] !in ".!؟?\n") {
            sentenceStart--
        }
        val beforeMatch = text.substring(sentenceStart, range.first)
        val normalizedBefore = normalizeForMatching(beforeMatch)
        val questionWords = setOf(
            "هل", "ماذا", "ما", "كيف", "لماذا", "متي", "اين",
            "do", "does", "did", "what", "how", "why", "when", "where",
        )
        val tokens = normalizedBefore.split(' ').filter { it.isNotEmpty() }
        return tokens.any { it in questionWords } &&
            (text.getOrNull(range.last + 1) == '؟' ||
                sentence.trimEnd().endsWith('؟') ||
                sentence.trimEnd().endsWith('?') ||
                tokens.firstOrNull() in questionWords)
    }

    private fun cleanValue(raw: String, kind: String): String? {
        var value = raw.trim()
            .trim('«', '»', '"', '\'', '(', ')', ':', '：')
            .trim()
        if (value.isEmpty()) return null
        // قطع القيمة عند بداية حقيقة مجاورة بواو العطف («...وأفضل...»)
        val cutTokens = if (
            kind == MemoryFact.KIND_NAME || kind == MemoryFact.KIND_LANGUAGE
        ) {
            valueCutTokens
        } else {
            valueCutTokens - setOf("and", "but")
        }
        val tokens = value.split(Regex("""\s+"""))
        val cutIndex = tokens.indexOfFirst { it in cutTokens }
        if (cutIndex >= 0) {
            value = tokens.take(cutIndex).joinToString(" ").trim()
            if (value.isEmpty()) return null
        }
        // إزالة أدوات تعريف/ربط زائدة في بداية القيمة
        value = value.removePrefix("أن ").removePrefix("ان ").trim()
        if (value.length > MAX_VALUE_CHARS) {
            val cut = value.lastIndexOf(' ', MAX_VALUE_CHARS)
            value = value.substring(0, if (cut > 0) cut else MAX_VALUE_CHARS).trim()
        }
        return value.ifEmpty { null }
    }
}

/**
 * استرجاع الذاكرة الطويلة وتلخيصها. الحقائق نفسها تُحفظ في طبقة التخزين؛
 * هنا فقط الترتيب بالأهمية لاستعلام ما، وصياغة ملخص مضغوط لحقنه في سياق
 * المساعد.
 */
object LongMemory {

    /** كلمات استعلام تدل على نوع حقيقة بعينه. */
    private val kindSynonyms: Map<String, List<String>> = mapOf(
        MemoryFact.KIND_NAME to listOf("اسم", "اسمي", "name", "call"),
        MemoryFact.KIND_LANGUAGE to listOf("لغه", "لغتي", "language", "speak", "اتحدث"),
        MemoryFact.KIND_PROJECT to listOf("مشروع", "مشروعي", "project", "working", "اعمل"),
        MemoryFact.KIND_PREFERENCE to listOf("افضل", "احب", "prefer", "like", "تفضيل"),
        MemoryFact.KIND_DISLIKE to listOf("اكره", "dislike", "hate"),
        MemoryFact.KIND_AVOID to listOf("لا اريد", "avoid", "تجنب", "don t want"),
    )

    /**
     * يرتّب [facts] بحسب صلتها بـ[query] (تطابق كلمات القيمة + دلالة النوع)،
     * الأحدث أولاً عند التعادل، ويعيد أول [limit] منها. الحقائق بلا أي
     * تطابق تأتي أخيراً (الأحدث منها أولاً) بدل حذفها، حتى تبقى التفضيلات
     * العامة حاضرة في السياق؛ واستعلام فارغ يعني الأحدث أولاً.
     */
    fun relevant(
        facts: List<MemoryFact>,
        query: String,
        limit: Int = 5,
    ): List<MemoryFact> {
        if (limit <= 0 || facts.isEmpty()) return emptyList()
        val queryTokens = normalizedTokens(query)
            .filterNot { it in STOP_WORDS }
            .map { stem(it) }
            .toSet()
        val normalizedQuery = normalizeForMatching(query)
        return facts
            .map { fact -> fact to score(fact, queryTokens, normalizedQuery) }
            .sortedWith(
                compareByDescending<Pair<MemoryFact, Int>> { it.second }
                    .thenByDescending { it.first.updatedAt },
            )
            .take(limit)
            .map { it.first }
    }

    private fun score(
        fact: MemoryFact,
        queryTokens: Set<String>,
        normalizedQuery: String,
    ): Int {
        val valueTokens = normalizedTokens(fact.value)
            .filterNot { it in STOP_WORDS }
            .map { stem(it) }
            .toSet()
        var score = valueTokens.intersect(queryTokens).size * 2
        val synonyms = kindSynonyms[fact.kind].orEmpty()
        if (synonyms.any { normalizedQuery.contains(it) }) score += 3
        if (normalizedQuery.contains(normalizeForMatching(fact.value))) score += 2
        return score
    }

    /** جذع بسيط للمطابقة: إسقاط «ال» التعريف من أول الكلمة الطويلة. */
    private fun stem(token: String): String =
        if (token.length > 4 && token.startsWith("ال")) {
            token.substring(2)
        } else {
            token
        }

    /**
     * ملخص مضغوط للحقائق بصيغة `kind=value; kind=value`، الأحدث أولاً،
     * دون تكرار (kind+value). قائمة فارغة تعني نصاً فارغاً.
     */
    fun summary(facts: List<MemoryFact>): String {
        if (facts.isEmpty()) return ""
        val latestByKey = linkedMapOf<String, MemoryFact>()
        for (fact in facts) {
            val key = fact.kind + "|" + normalizeForMatching(fact.value)
            val existing = latestByKey[key]
            if (existing == null || fact.updatedAt >= existing.updatedAt) {
                latestByKey[key] = fact
            }
        }
        return latestByKey.values
            .sortedWith(
                compareByDescending<MemoryFact> { it.updatedAt }
                    .thenBy { it.kind }
                    .thenBy { it.value },
            )
            .joinToString("; ") { "${it.kind}=${it.value}" }
    }
}

// ---------------------------------------------------------------------------
// 6) سياق المرفقات
// ---------------------------------------------------------------------------

/**
 * معلومات مرفق واحد كما تُمرَّر للمساعد. [size] بالبايت، [sha256] بصمة
 * المحتوى إن حُسبت، [extractedText] النص المستخرج كاملاً، و[keywords]
 * كلمات مفتاحية (تُحسب من النص عند العرض إن كانت فارغة).
 */
data class AttachmentInfo(
    val name: String,
    val mime: String? = null,
    val size: Long = 0L,
    val sha256: String? = null,
    val extractedText: String = "",
    val keywords: List<String> = emptyList(),
)

/**
 * تحويل المرفقات إلى سياق نصي للمساعد دون اقتطاع تعسفي: النص المستخرج
 * يُعرض كاملاً، ولا يُقص إلا عند حد أمان كبير موثق ([MAX_RENDER_CHARS])
 * مع ملاحظة صريحة بعدد الأحرف المحذوفة.
 */
object AttachmentContext {

    /** حد أمان كبير لعرض النص المستخرج؛ ما دونه يُعرض النص كاملاً. */
    const val MAX_RENDER_CHARS: Int = 200_000

    private val tokenRegex = Regex(
        """[A-Za-z][A-Za-z0-9_.$\-]*|[\u0600-\u06FF]+""",
    )
    private val packageRegex = Regex(
        """[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*){2,}""",
    )
    private val urlRegex = Regex("""https?://[^\s]+""", RegexOption.IGNORE_CASE)
    private val fileNameRegex = Regex(
        """[\w.\-]+\.(?:apk|kt|java|json|xml|txt|png|jpe?g|pdf|zip|so|dex|smali)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val quotedRegex = Regex("""«([^»]{2,80})»|"([^"]{2,80})"|'([^']{2,80})'""")
    private val identifierRegex = Regex(
        """[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*""",
    )

    /**
     * كلمات مفتاحية من [text] مرتبة بالتردد ثم بترتيب أول ظهور، دون كلمات
     * وظيفية أو كلمات قصيرة جداً. تُحفظ صورة الكلمة كما ظهرت أول مرة
     * (مثل MainActivity) بينما تُطابَق بصورتها المطبّعة.
     */
    fun keywordsFrom(text: String, limit: Int = 24): List<String> {
        if (limit <= 0 || text.isBlank()) return emptyList()
        val counts = linkedMapOf<String, Int>()
        val display = linkedMapOf<String, String>()
        val firstIndex = linkedMapOf<String, Int>()
        var position = 0
        for (match in tokenRegex.findAll(text)) {
            position++
            val original = match.value
                .trim('.', '$', '-', '_', '،', '؟', '؛', ':', '(', ')')
            if (original.length < 3 || original.length > 64) continue
            val key = normalizeForMatching(original)
            if (key.length < 3 || key in STOP_WORDS) continue
            if (key.all { it.isDigit() }) continue
            counts[key] = (counts[key] ?: 0) + 1
            if (key !in display) {
                display[key] = original
                firstIndex[key] = position
            }
        }
        return counts.keys
            .sortedWith(
                compareByDescending<String> { counts[it] ?: 0 }
                    .thenBy { firstIndex[it] ?: Int.MAX_VALUE },
            )
            .take(limit)
            .mapNotNull { display[it] }
    }

    /**
     * يعرض [info] كنص سياق كامل للمساعد: الاسم والنوع والحجم والبصمة
     * والكلمات المفتاحية ثم النص المستخرج كاملاً (انظر [MAX_RENDER_CHARS]).
     */
    fun renderForAssistant(info: AttachmentInfo): String {
        val keywords = info.keywords.ifEmpty { keywordsFrom(info.extractedText) }
        val body = when {
            info.extractedText.isEmpty() -> "(لا يوجد نص مستخرج)"
            info.extractedText.length <= MAX_RENDER_CHARS -> info.extractedText
            else -> info.extractedText.substring(0, MAX_RENDER_CHARS) +
                "\n[ملاحظة أمان: اقتُطع النص المستخرج عند $MAX_RENDER_CHARS حرف، " +
                "وحُذف ${info.extractedText.length - MAX_RENDER_CHARS} حرفاً إضافياً.]"
        }
        return buildString {
            appendLine("[مرفق]")
            appendLine("الاسم: ${info.name}")
            appendLine("النوع: ${info.mime ?: "غير معروف"}")
            appendLine("الحجم: ${info.size} بايت")
            appendLine("SHA-256: ${info.sha256 ?: "غير متاح"}")
            appendLine(
                "الكلمات المفتاحية: " +
                    if (keywords.isEmpty()) "لا توجد" else keywords.joinToString("، "),
            )
            appendLine("النص المستخرج:")
            append(body)
        }
    }

    /**
     * يستخرج من نص لقطة شاشة (OCR) مصطلحات قابلة للبحث: روابط وحزم وأسماء
     * ملفات أولاً، ثم نصوص مقتبسة، ثم معرّفات برمجية (CamelCase/snake_case/
     * ثوابت/معرّفات منقّطة)، ثم عناوين واجهة قصيرة (سطور من كلمة إلى أربع
     * كلمات مثل «تسجيل الدخول» أو "Sign in"). دون تكرار، وبحد [limit].
     */
    fun searchTermsFromScreenshotText(text: String, limit: Int = 16): List<String> {
        if (limit <= 0 || text.isBlank()) return emptyList()
        val terms = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        fun add(term: String) {
            val cleaned = term.trim().trim('،', ',', ':', '：', ';', '؛')
            if (cleaned.length < 2) return
            val key = normalizeForMatching(cleaned).ifEmpty { cleaned.lowercase() }
            if (seen.add(key)) terms += cleaned
        }

        urlRegex.findAll(text).forEach { add(it.value) }
        packageRegex.findAll(text).forEach { add(it.value) }
        fileNameRegex.findAll(text).forEach { add(it.value) }

        quotedRegex.findAll(text).forEach { match ->
            val quoted = match.groupValues.drop(1)
                .firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (quoted.isNotEmpty() &&
                quoted.split(Regex("""\s+""")).size <= 6
            ) {
                add(quoted)
            }
        }

        identifierRegex.findAll(text).forEach { match ->
            val identifier = match.value
            if (isInterestingIdentifier(identifier)) add(identifier)
        }

        // عناوين واجهة: سطور قصيرة بلا علامات جمل
        for (line in text.lines()) {
            val label = line.trim()
                .trimStart('-', '•', '*', '·', ' ')
                .trim()
            if (label.length !in 2..40) continue
            if (label.any { it in ".!؟?؛;" }) continue
            if (label.none { it.isLetter() }) continue
            val words = label.split(Regex("""\s+""")).filter { it.isNotEmpty() }
            if (words.size !in 1..4) continue
            if (words.all { normalizeForMatching(it) in STOP_WORDS }) continue
            if (words.any { word -> word.all { it.isDigit() || it == ':' } }) {
                continue
            }
            add(label)
        }

        return terms.take(limit)
    }

    /** معرّف برمجي مميز: منقّط، snake_case، ثابت، فيه رقم، أو CamelCase داخلي. */
    private fun isInterestingIdentifier(identifier: String): Boolean {
        if (identifier.length < 3) return false
        if (identifier.contains('.') || identifier.contains('_')) return true
        if (identifier.any { it.isDigit() }) return true
        if (identifier.all { it.isUpperCase() }) return true
        // حرف كبير بعد الأول: MainActivity / onCreate
        return identifier.drop(1).any { it.isUpperCase() }
    }
}
