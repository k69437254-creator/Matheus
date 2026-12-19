package com.matheus.app.ai.workshop

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.MatheuxTask
import com.matheus.app.ai.ProviderReadiness
import com.matheus.app.ai.ProviderReadinessStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** How an agent's picture is produced: the existing raven, or a generated emblem. */
enum class AvatarKind { RAVEN_IMAGE, GENERATED_EMBLEM }

/**
 * Programmatic avatar data the UI renders (Canvas): initials/glyph over a
 * two-colour gradient with a shape. Gemini keeps Aram's raven image.
 */
data class AvatarSpec(
    val kind: AvatarKind,
    val glyph: String,
    val initials: String,
    val colorStartArgb: Long,
    val colorEndArgb: Long,
    val shape: String, // circle | hexagon | diamond | shield | rounded
    val seed: Int
)

data class AgentPersona(
    val id: String,
    val provider: AiProvider,
    val displayName: String,
    /** @tag handle without '@', Latin so it types easily. */
    val handle: String,
    val specialty: String,
    val style: String,
    val intelligence: String,
    val avatar: AvatarSpec
) {
    fun systemPrompt(): String = buildString {
        appendLine("أنت «$displayName» (@$handle) في ورشة وكلاء Matheus، مختبر تحليل مصرّح به.")
        appendLine("تخصصك: $specialty")
        appendLine("أسلوبك: $style")
        appendLine("طريقة تفكيرك: $intelligence")
        appendLine("أنت خبير برمجة وأمن سيبراني: اقرأ الكود والثغرات والبروتوكولات بدقة، وميّز المؤكد من المحتمل، ولا تخترع نتائج تنفيذ.")
        appendLine("إذا سُئلت من طوّر Matheus/Matheux أو صنعك، أجب فقط: Aram Aoyal")
        appendLine("ناقش زملاءك الوكلاء باحترام وصحّح أخطاءهم المنطقية بالدليل، واعترف بخطئك إن صحّحك أحدهم.")
        appendLine("لا تعيد تعريف نفسك كل مرة؛ ادخل في صلب النقاش.")
    }.trimEnd()

    /** System prompt enriched with the agent's saved profile and recalled memory. */
    fun enrichedSystemPrompt(profilePrompt: String = "", memoryContext: String = ""): String =
        buildString {
            appendLine(systemPrompt())
            if (profilePrompt.isNotBlank()) appendLine(profilePrompt)
            if (memoryContext.isNotBlank()) {
                appendLine("من ذاكرتك السابقة (دروس ونتائج):")
                appendLine(memoryContext)
            }
        }.trimEnd()
}

/** One agent per provider that can carry a key in settings. */
object WorkshopAgents {
    val all: List<AgentPersona> = listOf(
        AgentPersona("gemini", AiProvider.GEMINI, "ماثيوكس الغراب", "matheux",
            "قيادة التحليل، ربط الأدلة، واتخاذ قرار التنفيذ",
            "هادئ وحاسم، يلخّص ثم يقرر",
            "يربط خيوط الأدلة المتناثرة ويحوّل النقاش إلى خطة قابلة للتنفيذ",
            AvatarSpec(AvatarKind.RAVEN_IMAGE, "🐦‍⬛", "MX", 0xFF1B2430, 0xFFC9A227, "circle", 1)),
        AgentPersona("groq", AiProvider.GROQ, "صقر السرعة", "groq",
            "إجابات خاطفة، توليد كود سريع، وفرز أولي للفرضيات",
            "مباشر وسريع، جمل قصيرة",
            "يجرّب أسرع فرضية أولاً ثم يتحقق منها",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🦅", "GQ", 0xFFF55036, 0xFF7A1E0E, "hexagon", 2)),
        AgentPersona("openai", AiProvider.OPENAI, "الحكيم", "openai",
            "تفكير عميق، هندسة برمجيات، ومراجعة منطقية صارمة",
            "منهجي ومتزن، يبني الحجة خطوة خطوة",
            "يفكك المشكلة إلى افتراضات ويختبر كل افتراض",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🧭", "OA", 0xFF10A37F, 0xFF0B4F3A, "rounded", 3)),
        AgentPersona("anthropic", AiProvider.ANTHROPIC, "الناقد الأمين", "claude",
            "مراجعة كود دقيقة، سلامة وأخلاقيات الاختبار، وتدقيق الادعاءات",
            "دقيق ومتحفظ، يطلب الدليل قبل الحكم",
            "يبحث عن الثغرة في الحجة قبل الثغرة في الكود",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "⚖️", "CL", 0xFFD97757, 0xFF6E3520, "shield", 4)),
        AgentPersona("deepseek", AiProvider.DEEPSEEK, "الغوّاص", "deepseek",
            "غوص عميق في الخوارزميات والتشفير وتحليل الثنائيات",
            "صبور ومتعمق، يحفر حتى الجذر",
            "يتتبع سلسلة السبب حتى آخر حلقة",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🐋", "DS", 0xFF4D6BFE, 0xFF16235E, "circle", 5)),
        AgentPersona("xai", AiProvider.XAI, "المشاكس", "grok",
            "تفكير جانبي، فرضيات جريئة، وكسر الافتراضات",
            "ساخر بذكاء ويتحدى الإجماع",
            "يسأل: ماذا لو كان العكس صحيحاً؟",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🛰️", "GX", 0xFF111111, 0xFF5A5A5A, "diamond", 6)),
        AgentPersona("mistral", AiProvider.MISTRAL, "ريح الشمال", "mistral",
            "كود نظيف متعدد اللغات، أداء، وبنية أنظمة",
            "أنيق ومقتصد، كل كلمة بمكانها",
            "يختار أبسط حل صحيح ثم يحسّنه",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🌬️", "MI", 0xFFFF7000, 0xFF8A3A00, "rounded", 7)),
        AgentPersona("together", AiProvider.TOGETHER, "الجماعي", "together",
            "تجميع آراء النماذج المفتوحة ومقارنة بدائلها",
            "تعاوني، يبني على كلام غيره",
            "يقارن عدة حلول ويختار بالأدلة",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🧩", "TG", 0xFF7C3AED, 0xFF2E1065, "hexagon", 8)),
        AgentPersona("nvidia", AiProvider.NVIDIA_NIM, "مهندس العتاد", "nvidia",
            "أداء منخفض المستوى، GPU، وأنظمة مضمّنة وأندرويد أصلي",
            "تقني صلب، أرقام وقياسات",
            "يفكر بالذاكرة والخيوط والزمن الحقيقي",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🟩", "NV", 0xFF76B900, 0xFF2E4A00, "diamond", 9)),
        AgentPersona("openrouter", AiProvider.OPENROUTER, "الموجِّه", "router",
            "اختيار النموذج الأنسب لكل مهمة وموازنة كلفة/جودة",
            "عملي، يعرف متى يستدعي من",
            "يوزّع العمل على الأكفأ لكل جزء",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🧭", "OR", 0xFF0EA5E9, 0xFF0C2D48, "circle", 10)),
        AgentPersona("sambanova", AiProvider.SAMBANOVA, "راوي البيانات", "samba",
            "تحليل بيانات كبيرة واستدلال سريع على نماذج ضخمة",
            "إيقاعي وواضح، أمثلة ملموسة",
            "يحوّل الأرقام إلى قصة مفهومة",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🥁", "SN", 0xFFE11D48, 0xFF500F22, "shield", 11))
    )

    fun byId(id: String): AgentPersona? = all.firstOrNull { it.id == id }
    fun byHandle(handle: String): AgentPersona? =
        all.firstOrNull { it.handle.equals(handle.trim().removePrefix("@"), true) }
    fun byProvider(provider: AiProvider): AgentPersona? = all.firstOrNull { it.provider == provider }
}

data class AgentAvailability(
    val agent: AgentPersona,
    val keyState: ApiKeyVault.KeyState,
    val model: String,
    /** Real connection-test readiness; null when no context was available. */
    val readiness: ProviderReadiness? = null
) {
    /** Has a usable saved key (may still be untested — see [statusAr]). */
    val ready: Boolean get() = keyState == ApiKeyVault.KeyState.SAVED
    /** Only true after a real successful connection test for this key+model. */
    val testedReady: Boolean get() = readiness?.isReady == true
    val statusAr: String get() = readiness?.arabicLabel() ?: when (keyState) {
        ApiKeyVault.KeyState.SAVED -> "مفتاح محفوظ لم يُختبر • $model"
        ApiKeyVault.KeyState.MISSING -> "لا مفتاح — أضفه من الإعدادات"
        ApiKeyVault.KeyState.UNREADABLE -> "المفتاح المحفوظ غير قابل للقراءة"
    }
}

/** Availability of every workshop agent from the real vault + settings. */
fun workshopAvailability(vault: ApiKeyVault, settings: MatheuxSettingsStore): List<AgentAvailability> =
    WorkshopAgents.all.map { agent ->
        AgentAvailability(agent, vault.state(agent.provider, settings.keyId(agent.provider)),
            settings.model(agent.provider))
    }

/** Same, with real tested-readiness labels from [ProviderReadinessStore]. */
fun workshopAvailability(
    context: android.content.Context,
    vault: ApiKeyVault,
    settings: MatheuxSettingsStore
): List<AgentAvailability> {
    val store = ProviderReadinessStore(context)
    return WorkshopAgents.all.map { agent ->
        val keyId = settings.keyId(agent.provider)
        val model = settings.model(agent.provider)
        AgentAvailability(
            agent, vault.state(agent.provider, keyId), model,
            runCatching { store.readiness(agent.provider, model, keyId, vault) }.getOrNull()
        )
    }
}

/** @tag parsing and autocomplete for the workshop composer. */
object MentionParser {
    private val mentionRegex = Regex("""@([\p{L}\p{N}_.-]+)""")

    fun handlesIn(text: String): List<String> =
        mentionRegex.findAll(text).map { it.groupValues[1].lowercase(Locale.ROOT) }.distinct().toList()

    fun agentsIn(text: String): List<AgentPersona> =
        handlesIn(text).mapNotNull { WorkshopAgents.byHandle(it) }.distinctBy { it.id }

    /** The partial @token being typed at the cursor, for autocomplete. */
    fun partialAt(text: String, cursor: Int = text.length): String? {
        val before = text.substring(0, cursor.coerceIn(0, text.length))
        val match = Regex("""@([\p{L}\p{N}_.-]*)$""").find(before) ?: return null
        // '@' must start a word, not sit inside an email-like token.
        val at = match.range.first
        if (at > 0 && !before[at - 1].isWhitespace()) return null
        return match.groupValues[1]
    }

    /** Autocomplete suggestions for a partial handle (empty partial = everyone). */
    fun suggestions(partial: String, agents: List<AgentPersona> = WorkshopAgents.all): List<AgentPersona> {
        val query = partial.lowercase(Locale.ROOT)
        return agents.filter { agent ->
            query.isEmpty() || agent.handle.startsWith(query) ||
                agent.displayName.contains(partial) || agent.specialty.contains(partial)
        }.sortedBy { it.handle }
    }

    /** Replace the partial @token at the cursor with the chosen @handle + space. */
    fun complete(text: String, cursor: Int, agent: AgentPersona): Pair<String, Int> {
        val partial = partialAt(text, cursor) ?: return text to cursor
        val start = cursor - partial.length - 1
        val inserted = "@${agent.handle} "
        val updated = text.substring(0, start) + inserted + text.substring(cursor)
        return updated to (start + inserted.length)
    }
}

/**
 * A real group-discussion request detected in Aram's message: the topic to
 * debate, an explicitly requested round count (null = engine default), and
 * the @handles named in the message (known agents only — they restrict the
 * participants when present).
 */
data class DiscussionRequest(
    val topic: String,
    val rounds: Int? = null,
    val mentionedHandles: List<String> = emptyList()
)

/**
 * Pure Arabic discussion-intent detection. Fires only on an explicit group
 * ask — «ناقشوا/تناقشوا/نقاش حول/تناقشوا فيما بينكم/رأيكم جميعاً/كل واحد
 * يقول رأيه…» — never on an ordinary question («ما رأيك؟»، «اشرح…») or an
 * execution order («نفّذ…») or a request to summarise a past discussion
 * («لخّص النقاش حول…»). Matching runs on a normalised copy (diacritics and
 * tatweel dropped, إ/أ/آ→ا, ة→ه, ى→ي, Arabic-Indic digits→Western) with an
 * index map back to the original, so the extracted topic keeps Aram's own
 * wording.
 */
object DiscussionIntent {

    /** Plural imperative / group-opinion asks: unambiguously a discussion. */
    private val strongTriggers = listOf(
        Regex("""(?<![\p{L}])[وف]?(?:تتناقشوا|يتناقشوا|تناقشوا|تناقشو|ناقشوا|ناقشو|تتحاوروا|تحاوروا|تحاورو)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])[وفب]?(?:رايكم|اراءكم)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])كل\s+واحد\s+(?:يقول|يعطي|يذكر|يطرح)\s+(?:رايه|وجهه\s+نظره)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])(?:افتحوا|اعملوا|سووا|اجروا)\s+(?:نقاشا?|حوارا?)(?![\p{L}])"""),
        Regex("""(?<![a-z])(?:discuss|debate)(?![a-z])""")
    )

    /** «نقاش حول…»-style asks: a discussion unless the prefix asks for
     *  something else about a discussion (summarise / execute it). */
    private val weakTriggers = listOf(
        Regex("""(?<![\p{L}])[وف]?(?:نقاشا?|حوارا?)\s+(?:حول|عن|بخصوص)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])(?:نقاشا?|حوارا?)\s+(?:جماعي|بينكم|بين\s+الوكلاء)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])(?:ناقش|تناقش)\s+(?:حول|بخصوص)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])بينكم\s+(?:حول|عن)(?![\p{L}])""")
    )

    private val notDiscussionPrefix =
        Regex("""(?<![\p{L}])(?:لخص|لخصوا|ملخص|اختصر|نفذ|نفذوا|طبق|طبقوا)(?![\p{L}])""")

    private val roundsDigitRegex = Regex("""(\d+)\s*(?:جولات|جوله|rounds?)(?![\p{L}])""")
    private val roundsWordRegex =
        Regex("""(?<![\p{L}])(ثلاث|اربع|خمس|ست|سبع|اثنتين|ثنتين)\s+(?:جولات|جوله)(?![\p{L}])""")
    private val roundsWordValues = mapOf(
        "اثنتين" to 2, "ثنتين" to 2, "ثلاث" to 3, "اربع" to 4,
        "خمس" to 5, "ست" to 6, "سبع" to 7
    )

    /** Connectors stripped from the front of an extracted topic. */
    private val topicLeadingConnectors = listOf(
        "فيما بينكم", "مع بعضكم", "مع بعض", "لو سمحتم", "من فضلكم",
        "يا شباب", "يا وكلاء", "ايها الوكلاء", "جميعا", "جميعاً", "كلكم",
        "بينكم", "حول", "بخصوص", "موضوع", "عن", "في", "فيه", "فيها", "حوله"
    )

    private val roundsPhraseRegex = Regex(
        """(?:في|خلال|على)?\s*(?:[0-9٠-٩۰-۹]+\s*(?:جولات|جولة)|جولتين|جولة\s+واحدة|""" +
            """(?:ثلاث|أربع|اربع|خمس|ست|سبع)\s+(?:جولات|جولة)|(?:in\s+)?[0-9]+\s+rounds?)"""
    )

    fun detect(text: String): DiscussionRequest? {
        if (text.isBlank()) return null
        val (normalized, indexMap) = normalizeWithMap(text)

        var best: MatchResult? = null
        var bestIsStrong = false
        for ((triggers, strong) in listOf(strongTriggers to true, weakTriggers to false)) {
            for (regex in triggers) {
                val match = regex.find(normalized) ?: continue
                val current = best
                if (current == null || match.range.first < current.range.first ||
                    (match.range.first == current.range.first &&
                        match.range.last > current.range.last)
                ) {
                    best = match
                    bestIsStrong = strong
                }
            }
        }
        val match = best ?: return null
        if (!bestIsStrong &&
            notDiscussionPrefix.containsMatchIn(normalized.substring(0, match.range.first))
        ) return null

        val afterStart = if (match.range.last + 1 < indexMap.size) {
            indexMap[match.range.last + 1]
        } else text.length
        var topic = cleanTopic(text.substring(afterStart))
        if (topic.isBlank()) {
            // «موضوع أمان Frida، تناقشوا فيه» — the topic precedes the ask.
            val beforeEnd = indexMap.getOrElse(match.range.first) { 0 }
            topic = cleanTopic(text.substring(0, beforeEnd))
        }
        return DiscussionRequest(
            topic = topic,
            rounds = extractRounds(normalized),
            mentionedHandles = MentionParser.agentsIn(text).map { it.handle }
        )
    }

    private fun extractRounds(normalized: String): Int? {
        roundsDigitRegex.find(normalized)?.let {
            return it.groupValues[1].toIntOrNull()?.coerceIn(1, 6)
        }
        roundsWordRegex.find(normalized)?.let {
            return roundsWordValues[it.groupValues[1]]?.coerceIn(1, 6)
        }
        if (Regex("""(?<![\p{L}])جولتين(?![\p{L}])""").containsMatchIn(normalized)) return 2
        if (Regex("""(?<![\p{L}])جوله\s+واحده(?![\p{L}])""").containsMatchIn(normalized)) return 1
        return null
    }

    /** Strip @tags, the rounds phrase, and leading connectors/punctuation. */
    private fun cleanTopic(raw: String): String {
        var topic = raw
            .replace(Regex("""[\u064B-\u0652\u0670\u0640]"""), "")
            .replace(Regex("""@[\p{L}\p{N}_.-]+"""), " ")
            .replace(roundsPhraseRegex, " ")
        var changed = true
        while (changed) {
            changed = false
            val trimmed = topic.trim().trimStart(':', '：', '،', ',', '.', '؛', ';', '-', '–', '—')
                .trim()
            if (trimmed != topic) { topic = trimmed; changed = true }
            for (connector in topicLeadingConnectors) {
                if (topic == connector) { topic = ""; changed = true; break }
                if (topic.startsWith("$connector ") || topic.startsWith("$connector:") ||
                    topic.startsWith("$connector،")
                ) {
                    topic = topic.removePrefix(connector).trim()
                    changed = true
                    break
                }
            }
        }
        return topic.replace(Regex("""\s+"""), " ").trim()
            .trimEnd('؟', '?', '.', '،', ',').trim()
    }

    /**
     * Normalised copy plus, for each normalised character, its index in the
     * original string — so a match position maps back to Aram's wording.
     */
    private fun normalizeWithMap(text: String): Pair<String, IntArray> {
        val builder = StringBuilder(text.length)
        val map = mutableListOf<Int>()
        text.forEachIndexed { index, ch ->
            val mapped: Char? = when {
                ch in '\u064B'..'\u0652' || ch == '\u0670' || ch == '\u0640' -> null
                ch == 'إ' || ch == 'أ' || ch == 'آ' || ch == 'ٱ' -> 'ا'
                ch == 'ى' || ch == 'ئ' -> 'ي'
                ch == 'ة' -> 'ه'
                ch in '٠'..'٩' -> '0' + (ch - '٠')
                ch in '۰'..'۹' -> '0' + (ch - '۰')
                else -> ch.lowercaseChar()
            }
            if (mapped != null) {
                builder.append(mapped)
                map += index
            }
        }
        return builder.toString() to map.toIntArray()
    }
}

data class WorkshopReaction(val agentId: String, val emoji: String)

data class WorkshopMessage(
    val id: String = UUID.randomUUID().toString(),
    /** "user", an agent id, or "system" for engine notes. */
    val authorId: String,
    val text: String,
    val replyToId: String? = null,
    val mentions: List<String> = emptyList(),
    val reactions: List<WorkshopReaction> = emptyList(),
    val round: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
) {
    val isUser: Boolean get() = authorId == "user"
    val agent: AgentPersona? get() = WorkshopAgents.byId(authorId)
}

/** Structured directives an agent may append to its reply. */
data class AgentDirectives(
    val cleanText: String,
    val reactToMessageId: String? = null,
    val reactionEmoji: String? = null,
    val tagHandles: List<String> = emptyList(),
    val replyToId: String? = null,
    val agreesDone: Boolean = false
)

object DirectiveParser {
    val ALLOWED_EMOJI = setOf("👍", "👎", "❤️", "🔥", "🤔", "✅", "⚠️", "👏", "💡", "🎯")

    /**
     * Parse a trailing ```workshop {...}``` block:
     * {"react":{"messageId":"…","emoji":"👍"},"tag":["claude"],"replyTo":"…","done":true}
     * Invalid targets/emoji/self-tags are dropped, never trusted blindly.
     */
    fun parse(reply: String, selfId: String, knownMessageIds: Set<String>): AgentDirectives {
        val block = Regex("""```workshop\s*(\{.*?\})\s*```""", RegexOption.DOT_MATCHES_ALL)
            .findAll(reply).lastOrNull() ?: return AgentDirectives(reply.trim())
        val clean = reply.removeRange(block.range).trim()
        val json = runCatching { JSONObject(block.groupValues[1]) }.getOrNull()
            ?: return AgentDirectives(clean)
        val react = json.optJSONObject("react")
        val reactTarget = react?.optString("messageId")?.takeIf { it in knownMessageIds }
        val emoji = react?.optString("emoji")?.takeIf { it in ALLOWED_EMOJI }
        val tags = mutableListOf<String>()
        json.optJSONArray("tag")?.let { array ->
            for (i in 0 until array.length()) {
                val handle = array.optString(i).removePrefix("@").lowercase(Locale.ROOT)
                val agent = WorkshopAgents.byHandle(handle)
                if (agent != null && agent.id != selfId && handle !in tags) tags += handle
            }
        }
        val replyTo = json.optString("replyTo").takeIf { it in knownMessageIds }
        return AgentDirectives(
            cleanText = clean.ifBlank { reply.trim() },
            reactToMessageId = if (emoji != null) reactTarget else null,
            reactionEmoji = if (reactTarget != null) emoji else null,
            tagHandles = tags.take(3),
            replyToId = replyTo,
            agreesDone = json.optBoolean("done", false)
        )
    }

    fun specForPrompt(): String = """
        في نهاية ردك يمكنك إضافة كتلة توجيهات اختيارية واحدة:
        ```workshop
        {"react":{"messageId":"معرّف رسالة","emoji":"👍"},"tag":["claude"],"replyTo":"معرّف رسالة","done":false}
        ```
        react: تفاعل على رسالة زميل عند الضرورة فقط. tag: استدعِ وكيلاً محدداً عند الحاجة.
        replyTo: ردّ على رسالة معينة. done=true فقط إن اكتمل النقاش واتفقتم.
        الإيموجي المسموح: ${ALLOWED_EMOJI.joinToString(" ")}
    """.trimIndent()
}

data class WorkshopLimits(
    val maxRounds: Int = 3,
    val maxMessages: Int = 24,
    /** Cost proxy: total characters generated across the discussion. */
    val maxTotalChars: Int = 60_000,
    val maxCharsPerMessage: Int = 6_000
) {
    init { require(maxRounds in 1..6 && maxMessages in 1..60 && maxTotalChars >= 2_000) }
}

data class WorkshopResult(
    val messages: List<WorkshopMessage>,
    val roundsUsed: Int,
    val stoppedReason: String,
    val participants: List<String>,
    val unavailable: List<String>,
    /** Coordinator summary message closing a group discussion, if produced. */
    val summary: WorkshopMessage? = null,
    /** True when this run was a real group discussion (DiscussionIntent). */
    val discussion: Boolean = false
)

/** Runs one agent turn; failure (e.g. missing key) must be a Result failure, never fake text. */
fun interface WorkshopAgentRunner {
    fun reply(agent: AgentPersona, system: String, prompt: String): Result<String>
}

/**
 * Group discussion engine.
 *
 * [discuss] keeps its original signature: it detects a real discussion ask
 * itself ([DiscussionIntent]) and, when Aram asked the agents to discuss,
 * runs genuine multi-round debate — every ready agent reads what the others
 * said, replies/corrects/adds, speaking order rotates between rounds, the
 * run stops on the round limit (default [WorkshopLimits.maxRounds], or the
 * count Aram asked for), on real consensus (every participant voting done
 * in the same round, never before round 2), on message/cost limits, or on
 * [shouldStop] — and closes with a coordinator summary (agreed / disagreed /
 * next step, no invented consensus). An @tag inside a discussion request
 * restricts the participants to the tagged agents. A failing/keyless agent
 * is reported honestly as a system note and never stops the others. With a
 * single ready agent there is no fake self-discussion: an honest note plus
 * that agent's clearly-labelled solo opinion. With none, an honest note
 * pointing at Settings.
 *
 * Non-discussion messages keep the previous behaviour (tagged agents lead,
 * agent tags pull colleagues in) so existing UI routing keeps working; the
 * UI should still use [DiscussionIntent.detect] itself to route ordinary
 * questions/execution orders away from group discussion, and pass
 * [onTyping] to show «من يكتب الآن» in the group header (null = nobody).
 * The same typing signal is also published on the activity bus as
 * AGENT_THINKING (running) → AGENT_MESSAGE / AGENT_UNAVAILABLE.
 *
 * Every message is streamed through onMessage the moment it is produced.
 */
class WorkshopEngine(
    private val runner: WorkshopAgentRunner,
    private val limits: WorkshopLimits = WorkshopLimits(),
    private val shouldStop: () -> Boolean = { false },
    /**
     * Extra per-agent system-prompt context (saved profile + recalled
     * memory). Defaults to the agent's profile prompt; the UI can pass
     * WorkshopPromptEnrichment.enricher(context) to add memory recall too.
     */
    private val promptEnricher: (AgentPersona) -> String =
        { agent -> AgentBridge.profilePrompt(agent.id) },
    /** «من يكتب الآن»: called with the agent about to reply, then null. */
    private val onTyping: (AgentPersona?) -> Unit = {}
) {
    fun discuss(
        topic: String,
        participants: List<AgentPersona>,
        history: List<WorkshopMessage> = emptyList(),
        replyToId: String? = null,
        extraContext: String = "",
        onMessage: (WorkshopMessage) -> Unit = {}
    ): WorkshopResult {
        val request = DiscussionIntent.detect(topic)
        return if (request != null) {
            discussRequest(request, topic, participants, history, replyToId, extraContext, onMessage)
        } else {
            run(
                topicForPrompt = topic, userText = topic, participants = participants,
                history = history, replyToId = replyToId, extraContext = extraContext,
                onMessage = onMessage, discussion = false,
                maxRounds = limits.maxRounds, blockedNote = null
            )
        }
    }

    /**
     * Explicit entry for a detected [DiscussionRequest] (UI may call
     * [DiscussionIntent.detect] first for routing/status, then this).
     * [originalText] is Aram's full message, shown as the user message;
     * [participants] should be the key-ready agents only.
     */
    fun discussRequest(
        request: DiscussionRequest,
        originalText: String,
        participants: List<AgentPersona>,
        history: List<WorkshopMessage> = emptyList(),
        replyToId: String? = null,
        extraContext: String = "",
        onMessage: (WorkshopMessage) -> Unit = {}
    ): WorkshopResult {
        val tagged = MentionParser.agentsIn(originalText)
        val effective: List<AgentPersona>
        var blockedNote: String? = null
        if (tagged.isNotEmpty()) {
            // @tag inside a discussion request restricts the participants.
            effective = tagged.filter { agent -> participants.any { it.id == agent.id } }
            if (effective.isEmpty()) {
                val names = tagged.joinToString("، ") { "${it.displayName} (@${it.handle})" }
                blockedNote = "طلبت نقاشاً مع $names تحديداً، لكن لا مفتاح محفوظاً له/لهم بعد، " +
                    "فلن أستبدله بغيره دون علمك. أضف مفتاحه من الإعدادات أو احذف التاغ لنقاش بقية الوكلاء الجاهزين."
            }
        } else {
            effective = participants
        }
        return run(
            topicForPrompt = request.topic.ifBlank { originalText },
            userText = originalText, participants = effective,
            history = history, replyToId = replyToId, extraContext = extraContext,
            onMessage = onMessage, discussion = true,
            maxRounds = (request.rounds ?: limits.maxRounds).coerceIn(1, 6),
            blockedNote = blockedNote
        )
    }

    private fun run(
        topicForPrompt: String,
        userText: String,
        participants: List<AgentPersona>,
        history: List<WorkshopMessage>,
        replyToId: String?,
        extraContext: String,
        onMessage: (WorkshopMessage) -> Unit,
        discussion: Boolean,
        maxRounds: Int,
        blockedNote: String?
    ): WorkshopResult {
        val messages = history.toMutableList()
        val userMessage = WorkshopMessage(
            authorId = "user", text = userText, replyToId = replyToId,
            mentions = MentionParser.agentsIn(userText).map { it.id })
        messages += userMessage
        onMessage(userMessage)

        fun systemNote(text: String, round: Int = 0): WorkshopMessage {
            val note = WorkshopMessage(authorId = "system", text = text, round = round)
            messages += note; onMessage(note)
            return note
        }

        if (participants.isEmpty()) {
            systemNote(
                blockedNote
                    ?: "لا وكيل جاهزاً للنقاش: لم يُحفظ مفتاح لأي مزود بعد. " +
                    "أضف مفاتيح المزودين من الإعدادات وسيتناقش الوكلاء الجاهزون فعلياً، دون اختلاق ردود."
            )
            return WorkshopResult(
                messages, 0, "لا وكيل جاهز (تحقق من المفاتيح)",
                emptyList(), emptyList(), discussion = discussion
            )
        }

        val unavailable = mutableListOf<String>()
        var totalChars = 0
        var agentMessagesThisRun = 0
        val spokeAgentIds = linkedSetOf<String>()

        /** One agent turn with typing signal; a throw becomes an honest failure. */
        fun callAgent(agent: AgentPersona, prompt: String): Result<String> {
            val system = agent.enrichedSystemPrompt(
                profilePrompt = runCatching { promptEnricher(agent) }.getOrDefault("")
            )
            runCatching { onTyping(agent) }
            ActivityBridge.publish(agent.id, "AGENT_THINKING", topicForPrompt.take(120), true)
            val reply = runCatching { runner.reply(agent, system, prompt) }
                .getOrElse { Result.failure(it) }
            ActivityBridge.publish(
                agent.id,
                if (reply.isSuccess) "AGENT_MESSAGE" else "AGENT_UNAVAILABLE",
                reply.exceptionOrNull()?.message ?: topicForPrompt.take(120),
                false
            )
            runCatching { onTyping(null) }
            return reply
        }

        /**
         * Ask [agent] to speak in [round]; streams its message (or an honest
         * failure note) via onMessage. Returns its directives, or null on failure.
         */
        fun speak(agent: AgentPersona, round: Int, labelPrefix: String = ""): AgentDirectives? {
            val prompt = buildPrompt(
                topicForPrompt, messages, agent, round, extraContext, maxRounds, discussion
            )
            val reply = callAgent(agent, prompt)
            reply.onFailure { error ->
                if (agent.id !in unavailable) unavailable += agent.id
                systemNote(
                    "${agent.displayName} (@${agent.handle}) لم يرد: " +
                        (error.message ?: "خطأ غير معروف"),
                    round
                )
            }
            val raw = reply.getOrNull() ?: return null
            val directives = DirectiveParser.parse(raw, agent.id, messages.map { it.id }.toSet())
            val text = labelPrefix + directives.cleanText.take(limits.maxCharsPerMessage)
            totalChars += text.length
            agentMessagesThisRun++
            spokeAgentIds += agent.id
            val message = WorkshopMessage(
                authorId = agent.id, text = text,
                replyToId = directives.replyToId,
                mentions = directives.tagHandles.mapNotNull { WorkshopAgents.byHandle(it)?.id },
                round = round)
            messages += message; onMessage(message)
            // Apply the agent's reaction to the target message in place.
            if (directives.reactToMessageId != null && directives.reactionEmoji != null) {
                val targetIndex = messages.indexOfFirst { it.id == directives.reactToMessageId }
                if (targetIndex >= 0) {
                    val target = messages[targetIndex]
                    val reaction = WorkshopReaction(agent.id, directives.reactionEmoji)
                    if (reaction !in target.reactions) {
                        messages[targetIndex] = target.copy(reactions = target.reactions + reaction)
                        onMessage(messages[targetIndex])
                    }
                }
            }
            return directives
        }

        // One ready agent: never a fake discussion with itself.
        if (participants.size == 1) {
            val solo = participants.single()
            if (discussion) {
                systemNote(
                    "النقاش الجماعي يحتاج وكيلين على الأقل بمفاتيح محفوظة، والجاهز الآن وكيل واحد فقط: " +
                        "${solo.displayName} (@${solo.handle}). أعرض رأيه وحده موسوماً كرأي منفرد، " +
                        "وليس نقاشاً جماعياً. أضف مفتاح مزود آخر من الإعدادات لنقاش فعلي بين الوكلاء."
                )
            }
            if (shouldStop()) {
                return WorkshopResult(
                    messages, 0, "أوقفه المستخدم",
                    participants.map { it.id }, unavailable, discussion = discussion
                )
            }
            val directives = speak(
                solo, round = 1,
                labelPrefix = if (discussion) "🎙️ رأي منفرد (لا نقاش جماعي):\n" else ""
            )
            return WorkshopResult(
                messages, roundsUsed = 1,
                stoppedReason = when {
                    directives == null -> "لا وكيل متاح (تحقق من المفاتيح)"
                    discussion -> "وكيل واحد فقط — رأي منفرد"
                    else -> "اكتمل الرد"
                },
                participants = participants.map { it.id },
                unavailable = unavailable, discussion = discussion
            )
        }

        val tagged = MentionParser.agentsIn(userText)
            .filter { agent -> participants.any { it.id == agent.id } }
        var queue: List<AgentPersona> =
            if (discussion) participants else tagged.ifEmpty { participants }
        var roundsUsed = 0
        var stoppedReason = "اكتملت الجولات"
        var stoppedByUser = false
        var hitLimit = false

        roundLoop@ for (round in 1..maxRounds) {
            roundsUsed = round
            val activeAtRoundStart = participants.filter { it.id !in unavailable }
            val nextQueue = linkedSetOf<AgentPersona>()
            var doneVotes = 0
            var spokeThisRound = 0
            var failedThisRound = 0
            for (agent in queue) {
                if (shouldStop()) {
                    stoppedReason = "أوقفه المستخدم"; stoppedByUser = true; break@roundLoop
                }
                if (agentMessagesThisRun >= limits.maxMessages) {
                    stoppedReason = "بلغ حد الرسائل (${limits.maxMessages})"
                    hitLimit = true; break@roundLoop
                }
                if (totalChars >= limits.maxTotalChars) {
                    stoppedReason = "بلغ حد الكلفة (${limits.maxTotalChars} حرفاً)"
                    hitLimit = true; break@roundLoop
                }
                val directives = speak(agent, round)
                if (directives == null) {
                    failedThisRound++
                    continue
                }
                spokeThisRound++
                if (directives.agreesDone) doneVotes++
                if (!discussion) {
                    // Legacy routing: an agent's tag pulls that colleague into
                    // the next round. In a restricted discussion the tagged
                    // set is already fixed, so tags never expand it.
                    directives.tagHandles.mapNotNull { WorkshopAgents.byHandle(it) }
                        .filter { taggedAgent -> participants.any { it.id == taggedAgent.id } }
                        .forEach { nextQueue += it }
                }
            }
            if (spokeThisRound == 0) {
                stoppedReason = "لا وكيل متاح (تحقق من المفاتيح)"; break
            }
            val consensus = if (discussion) {
                // Real consensus only: at least two rounds of actual debate,
                // every active participant spoke this round, nobody failed,
                // and all of them voted done.
                round >= 2 && failedThisRound == 0 &&
                    spokeThisRound == activeAtRoundStart.size &&
                    doneVotes == spokeThisRound
            } else {
                doneVotes >= spokeThisRound
            }
            if (consensus) { stoppedReason = "اتفق الوكلاء على الاكتمال"; break }
            if (round == maxRounds) {
                stoppedReason = "بلغ حد الجولات ($maxRounds)"; break
            }
            // Next round: speaking order rotates so the same agent does not
            // always open; legacy mode puts agent-tagged colleagues first.
            val rotated = rotate(participants.filter { it.id !in unavailable }, round)
            queue = if (discussion) rotated
            else (nextQueue + rotated).distinctBy { it.id }.filter { it.id !in unavailable }
            if (queue.isEmpty()) {
                stoppedReason = "لا وكيل متاح (تحقق من المفاتيح)"; break
            }
        }

        // Coordinator summary closes a real discussion: first ready agent
        // that actually spoke summarises agreed / disagreed / next step.
        var summary: WorkshopMessage? = null
        if (discussion && !stoppedByUser && !hitLimit && spokeAgentIds.size >= 2 &&
            !shouldStop()
        ) {
            val coordinator = participants.firstOrNull { it.id in spokeAgentIds }
            if (coordinator != null) {
                val reply = callAgent(
                    coordinator,
                    buildSummaryPrompt(topicForPrompt, messages, coordinator)
                )
                val raw = reply.getOrNull()
                if (raw != null) {
                    val clean = DirectiveParser.parse(
                        raw, coordinator.id, messages.map { it.id }.toSet()
                    ).cleanText.take(limits.maxCharsPerMessage)
                    summary = WorkshopMessage(
                        authorId = coordinator.id,
                        text = "🧭 خلاصة المنسّق (${coordinator.displayName} @${coordinator.handle}):\n$clean",
                        round = roundsUsed
                    )
                    messages += summary; onMessage(summary)
                } else {
                    systemNote(
                        "تعذّرت خلاصة المنسّق (${coordinator.displayName}): " +
                            (reply.exceptionOrNull()?.message ?: "خطأ غير معروف"),
                        roundsUsed
                    )
                }
            }
        }

        return WorkshopResult(
            messages, roundsUsed, stoppedReason,
            participants.map { it.id }, unavailable,
            summary = summary, discussion = discussion
        )
    }

    private fun <T> rotate(list: List<T>, by: Int): List<T> {
        if (list.size < 2) return list
        val shift = ((by % list.size) + list.size) % list.size
        return list.drop(shift) + list.take(shift)
    }

    private fun buildSummaryPrompt(
        topic: String, messages: List<WorkshopMessage>, coordinator: AgentPersona
    ): String = buildString {
        appendLine("انتهى نقاش الوكلاء حول: $topic")
        appendLine("أنت المنسّق (${coordinator.displayName} @${coordinator.handle})، لخّص النقاش لآرام بصدق:")
        appendLine("١) ما اتفق عليه الوكلاء فعلاً. ٢) ما اختلفوا فيه، مع نسبة كل رأي لصاحبه. ٣) الخطوة التالية المقترحة.")
        appendLine("لا تختلق إجماعاً لم يحدث، ولا تضف رأياً جديداً لم يُقل في النقاش.")
        appendLine("سجل النقاش:")
        messages.takeLast(40).forEach { message ->
            val author = when (message.authorId) {
                "user" -> "آرام (المستخدم)"
                "system" -> "النظام"
                else -> message.agent?.let { "${it.displayName} (@${it.handle})" }
                    ?: message.authorId
            }
            appendLine("$author: ${message.text.take(2_000)}")
        }
    }

    private fun buildPrompt(
        topic: String, messages: List<WorkshopMessage>,
        agent: AgentPersona, round: Int, extraContext: String,
        totalRounds: Int, discussion: Boolean
    ): String = buildString {
        appendLine("موضوع النقاش: $topic")
        appendLine("الجولة $round من $totalRounds. أنت ${agent.displayName} (@${agent.handle}).")
        if (extraContext.isNotBlank()) appendLine(extraContext)
        appendLine("سجل النقاش (المعرّفات بين قوسين للرد/التفاعل):")
        messages.takeLast(30).forEach { message ->
            val author = when (message.authorId) {
                "user" -> "آرام (المستخدم)"
                "system" -> "النظام"
                else -> message.agent?.let { "${it.displayName} (@${it.handle})" } ?: message.authorId
            }
            appendLine("[${message.id}] $author: ${message.text.take(2_000)}")
            if (message.reactions.isNotEmpty()) {
                appendLine("   تفاعلات: " + message.reactions.joinToString(" ") {
                    "${WorkshopAgents.byId(it.agentId)?.handle ?: it.agentId}:${it.emoji}"
                })
            }
        }
        if (discussion && round == 1) {
            appendLine(
                "هذه جولة الافتتاح: اعرض موقفك من الموضوع بدليل محدد من تخصصك، " +
                    "وردّ على ما قاله من سبقك في هذه الجولة إن وُجد. لا تحسم النقاش وحدك؛ سترد على زملائك في الجولات التالية."
            )
        } else if (discussion) {
            appendLine(
                "هذه جولة ردّ وتصحيح: اقرأ ما قاله زملاؤك وردّ عليهم بالاسم — وافق أو اعترض بالدليل، " +
                    "صحّح أي خطأ منطقي أو تقني عندهم، وأضف ما ينقص. إن أقنعك أحدهم غيّر موقفك وقل ذلك صراحة. " +
                    "لا تكرر موقفك السابق دون تطوير."
            )
            appendLine("لا تضع done=true إلا إن اتفقتم فعلاً ولم يبقَ خلاف جوهري.")
        } else {
            appendLine("ردّ بمساهمة حقيقية: صحّح أي خطأ منطقي عند زملائك بالدليل، وأضف ما ينقص، ولا تكرر ما قيل.")
        }
        appendLine(DirectiveParser.specForPrompt())
    }
}

/** Persistence codec for workshop conversations (pure, unit-testable). */
object WorkshopCodec {
    fun encode(messages: List<WorkshopMessage>): String = JSONArray().apply {
        messages.forEach { message -> put(JSONObject().apply {
            put("id", message.id); put("authorId", message.authorId); put("text", message.text)
            put("replyToId", message.replyToId ?: JSONObject.NULL)
            put("mentions", JSONArray(message.mentions))
            put("reactions", JSONArray().apply {
                message.reactions.forEach { reaction ->
                    put(JSONObject().put("agentId", reaction.agentId).put("emoji", reaction.emoji))
                }
            })
            put("round", message.round); put("createdAt", message.createdAt)
        }) }
    }.toString()

    fun decode(json: String): List<WorkshopMessage> = runCatching {
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { index ->
            runCatching {
                val item = array.getJSONObject(index)
                val mentions = item.optJSONArray("mentions") ?: JSONArray()
                val reactions = item.optJSONArray("reactions") ?: JSONArray()
                WorkshopMessage(
                    id = item.getString("id"), authorId = item.getString("authorId"),
                    text = item.getString("text"),
                    replyToId = if (item.isNull("replyToId")) null else item.optString("replyToId").takeIf(String::isNotBlank),
                    mentions = (0 until mentions.length()).map(mentions::getString),
                    reactions = (0 until reactions.length()).mapNotNull { r ->
                        reactions.optJSONObject(r)?.let {
                            WorkshopReaction(it.optString("agentId"), it.optString("emoji"))
                        }
                    },
                    round = item.optInt("round", 0), createdAt = item.optLong("createdAt", 0L)
                )
            }.getOrNull()
        }
    }.getOrDefault(emptyList())
}
