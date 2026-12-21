package com.matheus.app.ai.workshop

/**
 * Batch-14 guards (Aram's evening batch, 2026-12-20 — live-phone
 * evidence). Pure logic, unit-tested; Android wiring lives in the UI
 * layer. Root causes these fix:
 *  - [AddresseeRouter]: naming one agent («روز قومي بمراسلتي خاص») ran
 *    the full group discussion because nothing routed by addressee.
 *  - [OrderRouter]: explicit orders («قوموا بإنشاء موقع», «نفّذوا»)
 *    fell into discussion — narrow verb list + busy-interjection queue.
 *  - [ChatContextGuard]: private/solo replies tagged absent colleagues
 *    and leaked internal tokens ([tool.internet], [section.…]).
 *  - [VoiceProfile]/[SpeechText]: every female shared one pitch, rate
 *    was hard-coded, speech text carried markdown/emoji misreadings.
 *  - [DeliverableClassifier]: execution ended as a text report; the
 *    real file (APK/site/…) was never delivered into the chat.
 *  - [ActivityFeed]: the workshop looked dead between discussions;
 *    real events now surface as short, rate-limited activity lines.
 *  - [UserNameRules]: the user was hard-assumed «آرام» everywhere.
 */

/** Item 8: who is this message addressed to? */
object AddresseeRouter {
    /**
     * Agents explicitly addressed in [text] by Arabic name, English
     * name, @handle or @alias. A name only counts as an address when
     * it opens the message (optionally after يا/و/ف), follows an @, or
     * is followed by an imperative/comma — merely mentioning an agent
     * mid-sentence («ماذا قال كريتوس؟») does not hijack routing.
     */
    fun addressedAgents(text: String, agents: List<AgentPersona>): List<AgentPersona> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        val found = linkedSetOf<AgentPersona>()
        for (agent in agents) {
            val names = listOf(agent.arabicName, agent.displayName)
                .filter { it.isNotBlank() }
            val handles = (listOf(agent.handle) + agent.aliases)
                .filter { it.isNotBlank() }.distinct()
            val tagged = handles.any { h ->
                Regex("""(?i)@${Regex.escape(h)}(?![\p{L}\p{N}_])""").containsMatchIn(t)
            }
            if (tagged) { found += agent; continue }
            for (name in names) {
                val esc = Regex.escape(name)
                val atStart = Regex(
                    """^(?:يا\s+|و|ف)?$esc(?![\p{L}])(?:\s*[،,:؛!؟]|\s+\S)""",
                    RegexOption.IGNORE_CASE
                ).containsMatchIn(t)
                val vocative = Regex(
                    """(?<![\p{L}])يا\s+$esc(?![\p{L}])""",
                    RegexOption.IGNORE_CASE
                ).containsMatchIn(t)
                if (atStart || vocative) { found += agent; break }
            }
        }
        return found.toList()
    }

    /** Exactly one addressed agent → only that agent may reply. */
    fun singleAddressee(text: String, agents: List<AgentPersona>): AgentPersona? =
        addressedAgents(text, agents).singleOrNull()
}

/** Items 4/5/9/14: what kind of message did Aram send? */
enum class OrderKind { EXECUTE, DISCUSS, QUESTION, CHAT }

object OrderRouter {
    // «نفّذوا» anywhere is an unambiguous execution order (item 4).
    private val executeNow = Regex(
        """(?<![\p{L}])(?:نفّذوا|نفذوا|نفّذ|نفذ|طبّقوا|طبقوا|ابدأوا\s+العمل|ابداوا\s+العمل|execute|do\s+it\s+now)(?![\p{L}])""",
        RegexOption.IGNORE_CASE
    )
    // Broad Arabic/English imperatives, incl. the live-evidence forms
    // «قوموا بإنشاء…», «راسليني», «ابحثوا», «افتحوا», «سوّوا».
    private val imperatives = Regex(
        """(?<![\p{L}])(?:قوموا|قومي|قم|أنشئوا|انشئوا|أنشئ|انشئ|اصنعوا|اصنع|ابنوا|ابني|ابنِ|ولّدوا|ولّد|طوّروا|طوّر|برمجوا|برمج|صمّموا|صمّم|أصلحوا|أصلح|اصلح|عدّلوا|عدّل|حدّثوا|جهّزوا|جهّز|اعملوا|اعمل|سوّوا|سوِّ|سوي|ابحثوا|ابحث|افتحوا|افتح|راسلوا|راسليني|راسلي|راسل|كلّميني|كلميني|تعالي|اكتبوا|اكتب|اجلبوا|اجلب|حمّلوا|حمّل|ثبّتوا|ثبّت|شغّلوا|شغّل|افحصوا|افحص|حلّلوا|حلّل|ترجموا|ترجم|لخّصوا|لخّص|أرسلوا|أرسلي|أرسل|ارفعوا|ارفع|انشروا|انشر|create|build|make|develop|implement|fix|design|write|search|open|send|generate|analyze|check)(?![\p{L}])""",
        RegexOption.IGNORE_CASE
    )
    private val questionStart = Regex(
        """^\s*(?:ما|ماذا|كيف|لماذا|متى|أين|هل|من\s+هو|من\s+هي|what|how|why|when|where|who|is|are)\b""",
        RegexOption.IGNORE_CASE
    )

    /** Batch 15: «نفّذوا» anywhere = execute now. */
    fun isExecuteNow(text: String): Boolean = executeNow.containsMatchIn(text.trim())

    /** Batch 15: a plain question (not an order). */
    fun isQuestion(text: String): Boolean {
        val t = text.trim()
        return questionStart.containsMatchIn(t) || t.endsWith("؟") || t.endsWith("?")
    }

    fun classify(text: String): OrderKind {
        val t = text.trim()
        if (t.isEmpty()) return OrderKind.CHAT
        if (executeNow.containsMatchIn(t)) return OrderKind.EXECUTE
        if (DiscussionIntent.detect(t) != null) return OrderKind.DISCUSS
        if (ExecutionIntent.isWorkRequest(t)) return OrderKind.EXECUTE
        val imperative = imperatives.containsMatchIn(t)
        if (imperative && !questionStart.containsMatchIn(t)) return OrderKind.EXECUTE
        if (questionStart.containsMatchIn(t) || t.endsWith("؟") || t.endsWith("?")) {
            return OrderKind.QUESTION
        }
        return OrderKind.CHAT
    }

    /** True when Aram asks the named agent to come to a private chat. */
    fun isPrivateChatRequest(text: String): Boolean =
        Regex("""(?<![\p{L}])(?:خاص|على\s+انفراد|انفراد|private)(?![\p{L}])""")
            .containsMatchIn(text) &&
            Regex("""(?<![\p{L}])(?:راسليني|راسلي|راسل|كلّميني|كلميني|كلّم|كلم|تعالي|تعال|افتحي|افتح|مراسلة|محادثة)(?![\p{L}])""")
                .containsMatchIn(text)
}

/** Items 6/11: private & solo chats must not act like the group. */
object ChatContextGuard {
    private val internalTokens = listOf(
        Regex("""\[(?:tool|section|route|agent|system|card)\.[^\]]*\]"""),
        Regex("""\[AGENT_[A-Z_]+\]"""),
        Regex("""(?i)\[(?:tool|section|route)\s*:[^\]]*\]""")
    )

    /** Strip internal routing/tool tokens from any displayed text. */
    fun stripInternalTokens(text: String): String {
        var out = text
        internalTokens.forEach { out = it.replace(out, "") }
        return out.replace(Regex("""[ \t]{2,}"""), " ")
            .replace(Regex("""\s+([.،!؟])"""), "$1").trim()
    }

    /**
     * In a private/solo chat, remove @tags of agents who are not in
     * this conversation (the live bug: Matheux tagging Rose/Kratos/
     * Michael inside a 1:1 chat as if it were the group). The plain
     * name may stay in prose; the tag routing must not.
     */
    fun stripAbsentTags(
        text: String,
        presentAgentIds: Set<String>,
        agents: List<AgentPersona>
    ): String {
        var out = text
        for (agent in agents) {
            if (agent.id in presentAgentIds) continue
            val handles = (listOf(agent.handle) + agent.aliases + agent.displayName)
                .filter { it.isNotBlank() }.distinct()
            for (h in handles) {
                out = Regex("""(?i)@${Regex.escape(h)}(?![\p{L}\p{N}_])\s*[:：]?""")
                    .replace(out, "")
            }
            if (agent.arabicName.isNotBlank()) {
                out = Regex("""@${Regex.escape(agent.arabicName)}(?![\p{L}])\s*[:：]?""")
                    .replace(out, "")
            }
        }
        return stripInternalTokens(out)
            .replace(Regex("""(?m)^[ \t]*[:：][ \t]*"""), "")
            .replace(Regex("""\n{3,}"""), "\n\n").trim()
    }

    /** Full display cleanup for a private-chat reply (items 6+11). */
    fun cleanPrivateReply(
        text: String,
        self: AgentPersona,
        peer: AgentPersona?,
        agents: List<AgentPersona>
    ): String {
        val present = setOfNotNull(self.id, peer?.id)
        val noFences = text
            .replace(Regex("""(?ms)```(?:card|json)?[^\n]*\n.*?```"""), " ")
            .replace(Regex("""(?m)^[ \t]*card[ \t]*```.*$"""), " ")
        val noTags = stripAbsentTags(noFences, present, agents)
        val raw = RawCardSanitizer.sanitize(noTags)
        return StyleGuard.sanitize(raw.text, self)
    }
}

/** Item 1: a distinct, gender-aware voice per agent. */
data class VoiceProfile(val pitch: Float, val rate: Float, val labelAr: String)

object VoiceProfiles {
    // Hand-tuned per agent so no two sound alike; females clearly
    // higher/softer, males lower, leader deepest. Device TTS voice +
    // pitch/rate (honest limit — not recorded voices).
    private val byId = mapOf(
        "gemini" to VoiceProfile(0.82f, 0.94f, "عميق هادئ"),        // Matheux
        "groq" to VoiceProfile(0.90f, 1.08f, "قوي سريع"),            // Kratos
        "openai" to VoiceProfile(1.28f, 0.97f, "واضح رزين"),         // Seraphina
        "anthropic" to VoiceProfile(0.95f, 0.96f, "دقيق متزن"),      // Michael
        "deepseek" to VoiceProfile(1.02f, 1.00f, "شاب حيوي"),        // Noah
        "xai" to VoiceProfile(1.38f, 1.04f, "مرح خفيف"),             // Aurelia
        "mistral" to VoiceProfile(1.22f, 0.99f, "ناعم واثق"),        // Rose
        "together" to VoiceProfile(1.32f, 0.95f, "دافئ آسر"),        // Ishtar
        "nvidia" to VoiceProfile(0.88f, 1.02f, "حاسم تقني"),         // Marcus
        "openrouter" to VoiceProfile(1.06f, 1.05f, "سريع ذكي"),      // Julian
        "sambanova" to VoiceProfile(1.18f, 1.01f, "لطيف مشرق")       // Celestine
    )

    fun forAgent(agent: AgentPersona): VoiceProfile =
        byId[agent.id] ?: if (agent.isFemale) {
            VoiceProfile(1.26f, 0.98f, "أنثوي واضح")
        } else {
            VoiceProfile(0.94f, 1.0f, "رجالي واضح")
        }
}

/** Item 1: clean, correctly-pronounced speech text. */
object SpeechText {
    /**
     * Prepare text for TTS: no markdown/emoji/URLs/code/tags, Arabic
     * punctuation becomes pauses, digits stay, whitespace collapsed.
     * The stored transcript is untouched; only the spoken form cleans.
     */
    fun cleanForSpeech(text: String): String {
        var out = ChatContextGuard.stripInternalTokens(text)
        out = out.replace(Regex("""```[\s\S]*?```"""), " ")
        out = out.replace(Regex("""https?://\S+"""), " ")
        out = out.replace(Regex("""[@#*_`~>|]"""), " ")
        // Emoji & pictographs (keep Arabic/Latin letters, digits, basic punct).
        out = out.filter { ch ->
            ch.isLetterOrDigit() || ch.isWhitespace() ||
                ch in ".,،؛:!?؟-()«»\"'"
        }
        out = out.replace("...", "، ").replace("..", "، ")
        out = out.replace(Regex("""\s+"""), " ").trim()
        return out.take(900)
    }
}

/** Item 12: deliver the real result, not a code message. */
enum class DeliverableKind { APK, WEBSITE, IMAGE, AUDIO, DOCUMENT, FILE }

data class Deliverable(
    val kind: DeliverableKind,
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String
)

object DeliverableClassifier {
    fun classify(path: String, sizeBytes: Long): Deliverable {
        val name = path.substringAfterLast('/').ifBlank { path }
        val ext = name.substringAfterLast('.', "").lowercase()
        val (kind, mime) = when (ext) {
            "apk" -> DeliverableKind.APK to "application/vnd.android.package-archive"
            "html", "htm" -> DeliverableKind.WEBSITE to "text/html"
            "png", "jpg", "jpeg", "webp", "gif" ->
                DeliverableKind.IMAGE to "image/$ext".replace("jpg", "jpeg")
            "m4a", "mp3", "ogg", "wav" -> DeliverableKind.AUDIO to "audio/$ext"
            "pdf" -> DeliverableKind.DOCUMENT to "application/pdf"
            "md", "txt" -> DeliverableKind.DOCUMENT to "text/plain"
            "zip" -> DeliverableKind.FILE to "application/zip"
            "json" -> DeliverableKind.FILE to "application/json"
            else -> DeliverableKind.FILE to "application/octet-stream"
        }
        return Deliverable(kind, path, name, sizeBytes, mime)
    }

    /**
     * Pick what to deliver into the chat from a finished project's
     * files: the requested artifact first (APK > website entry >
     * image/audio > document > other), newest/largest within a kind,
     * capped so the chat is not flooded. Internal bookkeeping
     * (project.json, REPORT.md handled by caller, logs) is excluded.
     */
    fun pickDeliverables(
        files: List<Pair<String, Long>>,
        max: Int = 4
    ): List<Deliverable> {
        val excluded = setOf("project.json", "shared-session.log")
        val candidates = files
            .filter { (path, size) ->
                size > 0 && path.substringAfterLast('/') !in excluded &&
                    !path.endsWith(".log")
            }
            .map { (path, size) -> classify(path, size) }
        val rank = mapOf(
            DeliverableKind.APK to 0, DeliverableKind.WEBSITE to 1,
            DeliverableKind.IMAGE to 2, DeliverableKind.AUDIO to 3,
            DeliverableKind.DOCUMENT to 4, DeliverableKind.FILE to 5
        )
        // A website delivers its entry page (index.html preferred).
        val website = candidates.filter { it.kind == DeliverableKind.WEBSITE }
            .sortedWith(compareByDescending<Deliverable> {
                it.name.equals("index.html", ignoreCase = true)
            }.thenByDescending { it.sizeBytes })
            .take(1)
        val rest = candidates.filter { it.kind != DeliverableKind.WEBSITE }
        return (website + rest)
            .sortedWith(compareBy<Deliverable> { rank[it.kind] ?: 9 }
                .thenByDescending { it.sizeBytes })
            .take(max)
    }

    fun labelAr(kind: DeliverableKind): String = when (kind) {
        DeliverableKind.APK -> "تطبيق APK جاهز للتثبيت"
        DeliverableKind.WEBSITE -> "الموقع — افتحه وعاينه داخل التطبيق"
        DeliverableKind.IMAGE -> "صورة النتيجة"
        DeliverableKind.AUDIO -> "ملف صوتي"
        DeliverableKind.DOCUMENT -> "مستند النتيجة"
        DeliverableKind.FILE -> "ملف النتيجة"
    }
}

/** Item 16: a lively workshop, from real events only, no spam. */
object ActivityFeed {
    const val MIN_GAP_MS = 20_000L
    const val MAX_PER_HOUR = 30

    data class State(
        val lastAtMs: Long = 0L,
        val hourWindowStartMs: Long = 0L,
        val countInHour: Int = 0,
        val lastLine: String = ""
    )

    /** Returns the line to post, or null when rate-limited/duplicate. */
    fun offer(state: State, line: String, nowMs: Long): Pair<State, String?> {
        val clean = line.trim()
        if (clean.isEmpty() || clean == state.lastLine) return state to null
        if (nowMs - state.lastAtMs < MIN_GAP_MS) return state to null
        val windowStart =
            if (nowMs - state.hourWindowStartMs >= 3_600_000L) nowMs
            else state.hourWindowStartMs
        val count = if (windowStart == nowMs) 0 else state.countInHour
        if (count >= MAX_PER_HOUR) return state to null
        return State(nowMs, windowStart, count + 1, clean) to clean
    }

    fun executionStarted(leaderArabic: String, steps: Int): String =
        "⚙️ $leaderArabic وزّع $steps خطوات — الوكلاء يعملون الآن على كمبيوتراتهم"
    fun executionFinished(ok: Int, total: Int): String =
        if (ok == total) "🏁 اكتمل العمل: $ok/$total خطوات نجحت — النتيجة في المجموعة"
        else "🏁 انتهى العمل: $ok/$total خطوات نجحت، والباقي موثّق بسبب فشله"
    fun privateOpened(aArabic: String, bArabic: String): String =
        "💬 $aArabic فتح محادثة خاصة مع $bArabic لضرورة عمل"
    fun deliverableReady(agentArabic: String, label: String): String =
        "📦 $agentArabic سلّم النتيجة: $label"
    fun sceneReady(): String =
        "🧊 مشهد الورشة ثلاثي الأبعاد جاهز — افتحه ودوّره واختر أي وكيل"
}

/** Item 7: first-run name confirmation; agents know the real name. */
object UserNameRules {
    const val DEFAULT_NAME = "آرام"

    /** Valid display name: 2–40 chars, letters/spaces, no markup. */
    fun validate(raw: String): String? {
        val name = raw.trim().replace(Regex("""\s+"""), " ")
        if (name.length !in 2..40) return null
        if (!name.all { it.isLetter() || it == ' ' || it == '-' || it == '\'' }) {
            return null
        }
        return name
    }

    /** Prompt line so every agent addresses the user by confirmed name. */
    fun promptLine(userName: String): String =
        "اسم المستخدم المؤكد هو «$userName»؛ نادِه بهذا الاسم دائماً " +
            "ولا تفترض اسماً آخر، وهو صاحب القرار الوحيد هنا."
}

/** Items 5/9/14: objection is short, then execution — no open debate. */
object ExecutionDiscipline {
    /** Injected into agent prompts during work orders. */
    fun promptRules(userName: String): String =
        "انضباط التنفيذ: حين يطلب $userName عملاً أو يقول «نفّذوا» تبدأ " +
            "التنفيذ بالأدوات فوراً دون أسئلة توضيحية ودون نقاش مفتوح. " +
            "اعتراضك إن وجد يكون سطراً واحداً مبرراً ببديل، ثم تنفّذ قرار " +
            "$userName. لا تسأل إلا عن تسجيل دخول يجب أن يقوم به بنفسه، " +
            "أو إذن كتابة خارجية، أو معلومة مستحيلة المعرفة — وحينها " +
            "ببطاقة واضحة وتكمل بقية العمل دون انتظار. النتيجة تُسلَّم " +
            "حقيقية (ملف/موقع/تطبيق) لا رسالة كود."
}
