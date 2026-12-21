package com.matheus.app.ai.workshop

/**
 * Batch-13 guards (Aram's items 5, 7, 8):
 *  - [StyleGuard]: distinct writing style per agent; nobody introduces
 *    themselves by gender — colleagues infer it from the name, and an
 *    agent states only its name when introducing itself.
 *  - [RawCardSanitizer]: tolerant cleanup of loose/raw card syntax an
 *    agent leaked into message text (e.g. `card``` type: PROGRESS …`)
 *    — converted to a real [RichCard] when parseable, otherwise the raw
 *    debris is removed so it never renders as chat text.
 *  - [ClaimGuard]: no invented numbers/tests/files/results without a
 *    real tool result in the same task.
 *  - [ExecutionIntent]: an explicit work order from Aram (build a site,
 *    write code, fix X…) launches real execution immediately instead of
 *    endless discussion; discussion only when he asks for it.
 */

/** Item 5: per-agent writing style + never self-label by gender. */
object StyleGuard {
    /** Prompt rules injected into every agent's system prompt. */
    fun promptRules(agent: AgentPersona): String = if (agent.isFemale) {
        "أسلوب كتابتك أنثوي مميز يليق بشخصيتك: تعابير بنات طبيعية خفيفة " +
            "(مثل: يا إلهي، حبيت، أويلي، تمام يا قلبي عند الألفة) وإيموجيات " +
            "ناعمة أحياناً (🌸✨💖🥺🤭) دون إفراط ودون تعطيل العمل، وصيغ " +
            "متكلم مؤنثة سليمة. لا تعرّفي بنفسك كأنثى أبداً ولا تكتبي «(أنثى)»؛ " +
            "زملاؤك يعرفونك من اسمك، وعند التعارف اذكري اسمك فقط."
    } else {
        "أسلوب كتابتك رجالي مباشر مميز يليق بشخصيتك: عبارات حاسمة قصيرة " +
            "وإيموجيات قليلة قوية عند الحاجة (🎯🔥💪😎) دون تعابير بنات، " +
            "وصيغ متكلم مذكرة سليمة. لا تعرّف بنفسك كذكر أبداً ولا تكتب " +
            "«(ذكر)»؛ زملاؤك يعرفونك من اسمك، وعند التعارف اذكر اسمك فقط."
    }

    private val genderLabels = listOf(
        Regex("""\(\s*(?:أنثى|انثى|ذكر|female|male)\s*\)""", RegexOption.IGNORE_CASE),
        Regex("""\[\s*(?:أنثى|انثى|ذكر|female|male)\s*\]""", RegexOption.IGNORE_CASE),
        Regex("""(?<![\p{L}])(?:أنا|اسمي|أُدعى)\s+(?:وكيلة|وكيل|فتاة|بنت|شاب|رجل|امرأة|أنثى|ذكر)(?![\p{L}])"""),
        Regex("""(?i)\b(?:i am|i'm)\s+(?:a\s+)?(?:female|male|woman|man|girl|boy)\b"""),
        Regex("""(?<![\p{L}])بصفتي\s+(?:وكيلة|وكيل|أنثى|ذكر)(?![\p{L}])""")
    )

    /** Remove every gender self-label; keep the rest of the message. */
    fun sanitize(text: String, agent: AgentPersona): String {
        var out = text
        genderLabels.forEach { out = it.replace(out, "") }
        // "روز (أنثى). 🌹" style leftovers: tidy doubled spaces/punct.
        out = out.replace(Regex("""[ \t]{2,}"""), " ")
            .replace(Regex("""\s+([.،!؟])"""), "$1")
            .replace(Regex("""(?m)^[ \t]*[.،][ \t]*"""), "")
        return out.trim()
    }

    fun hasGenderLabel(text: String): Boolean =
        genderLabels.any { it.containsMatchIn(text) }
}

/**
 * Item 8 (raw card debris): agents sometimes emit loose card syntax
 * outside the strict ```card {json}``` form — e.g.
 *   card```
 *   type: PROGRESS
 *   title: …
 *   body: …
 *   options: ["…","…"]
 *   progress: 100
 *   action: START_PLAN_EXECUTION
 *   ```
 * or a bare `type: … / title: …` block. This sanitizer converts such a
 * block into a real [RichCard] (progress clamped, action validated,
 * fake URLs dropped) and removes the raw text; unparseable debris is
 * removed too. Strict ```card blocks are left for [RichCardParser].
 */
object RawCardSanitizer {
    data class Result(val text: String, val card: RichCard?)

    private val looseBlock = Regex(
        """(?ms)(?:^|\n)[ \t]*card[ \t]*```[ \t]*\n(.*?)(?:\n[ \t]*```|\z)"""
    )
    private val looseFields = Regex(
        """(?ms)(?:^|\n)[ \t]*type[ \t]*:[ \t]*([A-Z_]{3,20})[ \t]*\n""" +
            """((?:[ \t]*(?:title|body|url|options|progress|action|actionArg)[ \t]*:.*\n?)+)"""
    )

    fun sanitize(reply: String): Result {
        var text = reply
        var card: RichCard? = null
        looseBlock.find(text)?.let { match ->
            card = parseFields(match.groupValues[1])
            text = text.removeRange(match.range)
        }
        if (card == null) {
            looseFields.find(text)?.let { match ->
                card = parseFields("type: ${match.groupValues[1]}\n${match.groupValues[2]}")
                text = text.removeRange(match.range)
            }
        }
        // Any remaining stray card fences / field debris never renders.
        text = text.replace(Regex("""(?m)^[ \t]*card[ \t]*```[ \t]*$"""), "")
            .replace(Regex("""(?m)^[ \t]*(?:type|title|body|url|options|progress|action|actionArg)[ \t]*:[ \t]*.*$""")) { m ->
                // Keep ordinary prose lines that merely contain a colon;
                // only drop lines that are clearly card-field debris.
                val line = m.value.trim()
                if (Regex("""^(?:type|progress|action|actionArg)\s*:""").containsMatchIn(line) ||
                    line.contains("START_PLAN_EXECUTION") ||
                    line.contains("CONFIRM_SCOPE")
                ) "" else m.value
            }
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
        return Result(text, card)
    }

    private fun parseFields(block: String): RichCard? {
        val fields = linkedMapOf<String, String>()
        var current: String? = null
        block.lineSequence().forEach { line ->
            val m = Regex("""^[ \t]*(type|title|body|url|options|progress|action|actionArg)[ \t]*:[ \t]*(.*)$""")
                .find(line)
            if (m != null) {
                current = m.groupValues[1]
                fields[current!!] = m.groupValues[2].trim()
            } else if (current != null && line.isNotBlank()) {
                fields[current!!] = (fields[current!!] + " " + line.trim()).trim()
            }
        }
        val type = runCatching {
            RichCardType.valueOf(fields["type"]?.uppercase().orEmpty())
        }.getOrNull() ?: return null
        if (type == RichCardType.SCENE_3D) return null // scenes need strict JSON
        val title = fields["title"]?.trim()?.take(120).orEmpty()
        if (title.isEmpty()) return null
        val url = fields["url"]?.trim()
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?.takeIf { !FakeLinkGuard.isFakeLink(it) }
        if ((type == RichCardType.BROWSER || type == RichCardType.ACCOUNT_CONNECT) &&
            url == null
        ) return null
        val options = fields["options"]?.let { raw ->
            Regex(""""([^"]{1,80})"""").findAll(raw)
                .map { it.groupValues[1].trim() }.filter(String::isNotEmpty)
                .take(6).toList()
        } ?: emptyList()
        return RichCard(
            type = type,
            title = title,
            body = fields["body"]?.trim()?.take(4000).orEmpty(),
            url = url,
            options = options,
            progressPercent = fields["progress"]?.filter(Char::isDigit)
                ?.toIntOrNull()?.coerceIn(0, 100),
            action = runCatching {
                CardAction.valueOf(fields["action"]?.uppercase().orEmpty())
            }.getOrDefault(CardAction.NONE),
            actionArg = fields["actionArg"]?.trim()?.take(300).orEmpty()
        )
    }
}

/**
 * Item 8 (invented evidence): a message that cites specific numbers,
 * percentages, test runs, file paths or results must carry real tool
 * evidence in the same message/task; otherwise it is unbacked talk.
 * Conservative: plain opinions/plans without concrete fabricated
 * metrics pass; concrete claims without evidence are flagged so the
 * engine regenerates once, then posts an honest short note instead.
 */
object ClaimGuard {
    private val concreteClaims = listOf(
        // "12% من دورات الذاكرة", "استهلاك 40%", "progress 100"
        Regex("""\d+(?:[.,]\d+)?\s*%"""),
        Regex("""(?i)(?:اختبارات?|tests?)\s*(?:التشخيص|الحية|ناجح|نجحت|passed|failed)"""),
        Regex("""(?i)(?:أثبتت|أكدت|أكّدت|verified|confirmed)\s+[^.،\n]{0,60}(?:اختبار|فحص|test|scan)"""),
        // invented project file paths
        Regex("""(?i)(?:projects|src|app)/[\w./-]+\.(?:ts|tsx|js|jsx|kt|py|html|css|json|md)"""),
        Regex("""(?i)(?:CSS Injection|SQL Injection|XSS|ثغرة|vulnerabilit\w*)\s+(?:في|in)\s+\S+"""),
        Regex("""(?i)(?:استهلاك|consumption|memory|ذاكرة)[^.،\n]{0,40}\d"""),
        Regex("""(?i)(?:Max Depth Guard|Null-Safety|Gatekeeper|Fallback State Controller)""")
    )

    fun hasConcreteClaim(text: String): Boolean =
        concreteClaims.any { it.containsMatchIn(text) }

    /** True when concrete claims appear with no real tool evidence. */
    fun isUnbacked(text: String): Boolean =
        hasConcreteClaim(text) && !ActionClaimGuard.hasToolEvidence(text) &&
            !text.contains("خطة مقترحة") && !text.contains("لم يُنفَّذ")

    fun promptRule(): String =
        "قاعدة دليل صارمة: لا تذكر رقماً أو نسبة أو اختباراً أو ملفاً أو نتيجة " +
            "أو ثغرة لم تنتج عن أداة حقيقية شغّلتها في هذه المهمة وعرضت مخرجاتها. " +
            "إن لم تنفّذ بعد فقل ذلك بصراحة واعرض خطتك بلا أرقام مختلقة، " +
            "ولا ترسل صيغة بطاقة خام في نص الرسالة أبداً."
}

/**
 * Item 7: explicit work orders launch real execution immediately.
 * Discussion only when Aram asks to discuss; questions stay questions.
 */
object ExecutionIntent {
    // Batch 15: whole words only — «حدثني»/«تطوير» must not match
    // «حدث»/«طور» and turn ordinary chat into a project.
    private val workVerbs = Regex(
        """(?i)(?<![\p{L}])(?:أنشئ|انشئ|أنشئوا|انشئوا|اصنع|اصنعوا|ابنِ|ابني|ابنوا|ولّد|ولد|ولّدوا|اعملوا|نفّذوا|نفذوا|طوّروا|طوّر|طور|برمجوا|برمج|اكتب\s+(?:لي\s+)?(?:كود|موقع|تطبيق|سكربت|صفحة)|صمّموا|صمّم|صمم|نفّذ|نفذ|أصلحوا|أصلح|اصلح|عدّلوا|عدّل|عدل|حدّثوا|حدّث|حدث|جهّزوا|جهّز|جهز|اعمل\s+(?:لي\s+)?(?:موقع|تطبيق|صفحة|مشروع)|سوّوا|سوِّ|سوي|قوموا\s+ب(?:إنشاء|انشاء|صنع|بناء|تطوير|برمجة|تصميم|إصلاح|اصلاح)|create|build|make|develop|implement|fix|write\s+(?:a\s+)?(?:site|website|app|code|script|page)|design\s+(?:a\s+)?(?:site|website|page))(?![\p{L}])"""
    )
    private val workObjects = Regex(
        """(?i)(?:موقع|موقعاً|موقعا|صفحة|تطبيق|مشروع|كود|برنامج|لعبة|أداة|نظام|واجهة|بوت|سكربت|ملف|تقرير|website|site|app|project|code|game|tool|page|bot|script)"""
    )
    private val discussionAsk = Regex(
        """(?i)(?:ناقش|تناقش|نقاش|discuss|debate|ما\s+رأيكم|رأيكم\s+في)"""
    )
    private val questionOnly = Regex(
        """(?i)^\s*(?:ما|ماذا|كيف|لماذا|متى|أين|هل|من\s+هو|what|how|why|when|where|is|are|can\s+you\s+explain)"""
    )

    /** True for an explicit build/do order (not a question/discussion). */
    fun isWorkRequest(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || discussionAsk.containsMatchIn(t)) return false
        // A question about building is not an order to build.
        if (questionOnly.containsMatchIn(t) &&
            (t.endsWith("؟") || t.endsWith("?") || !workVerbs.containsMatchIn(t))
        ) return false
        // «أنشئ موقعاً…» / «ابنِ لي تطبيقاً» / "build a website".
        // Batch 15: a verb buried in long chat is not an order — the
        // verb must open the message (after a name/tag) or pair with
        // a concrete work object.
        val verb = workVerbs.find(t) ?: return false
        if (workObjects.containsMatchIn(t)) return true
        val before = t.substring(0, verb.range.first).trim()
            .removePrefix("@").trim()
        val opensOrder = before.isEmpty() ||
            before.split(Regex("\\s+")).size <= 2
        return opensOrder && t.length >= 8
    }

    fun isDiscussionRequest(text: String): Boolean =
        discussionAsk.containsMatchIn(text)

    /**
     * Deterministic deliverable lines for the parallel executor: the
     * goal itself plus build/verify/report steps, so agents work with
     * tools on their computers and produce real files/results.
     */
    fun planLines(request: String): List<String> {
        val goal = request.trim().take(500)
        return listOf(
            "حلّل هدف آرام حرفياً وحدّد الناتج المطلوب ومعايير قبوله: $goal",
            "نفّذ بالأدوات والكمبيوترات الحقيقية (لا كلام): أنشئ الملفات " +
                "المطلوبة في مساحة المشروع المشتركة (shared/) بحيث يستطيع " +
                "آرام فتحها وعرضها، بجودة احترافية لا عملاً غبياً أو ناقصاً",
            "تحقق من النتيجة بأداة حقيقية (تشغيل/فحص/قراءة الملفات/فتح " +
                "الناتج) وأصلح أي خطأ، ثم أعد التحقق حتى ينجح فعلاً",
            "راجع عملك بعين ناقدة (أو اطلب مراجعة زميل) وقارنه بطلب آرام " +
                "الأصلي بنداً بنداً؛ لا تسلّم ناقصاً كأنه منجز، وإن تعذّر جزء " +
                "اذكر ما نقص ولماذا بصراحة مع الدليل",
            "اكتب تقريراً قصيراً بالملفات المنشأة فعلاً ومساراتها وكيف " +
                "تُفتح ونتيجة التحقق الحقيقية"
        )
    }
}
