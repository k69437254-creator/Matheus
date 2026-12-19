package com.matheus.app.ai.workshop

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.MatheuxTask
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
    val model: String
) {
    val ready: Boolean get() = keyState == ApiKeyVault.KeyState.SAVED
    val statusAr: String get() = when (keyState) {
        ApiKeyVault.KeyState.SAVED -> "جاهز • $model"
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
    val unavailable: List<String>
)

/** Runs one agent turn; failure (e.g. missing key) must be a Result failure, never fake text. */
fun interface WorkshopAgentRunner {
    fun reply(agent: AgentPersona, system: String, prompt: String): Result<String>
}

/**
 * Group discussion engine: tagged agents speak first, tags/replies/reactions
 * are honoured, agents correct each other across bounded rounds, and the
 * run stops on round/message/cost limits, consensus, or user stop.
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
        { agent -> AgentBridge.profilePrompt(agent.id) }
) {
    fun discuss(
        topic: String,
        participants: List<AgentPersona>,
        history: List<WorkshopMessage> = emptyList(),
        replyToId: String? = null,
        extraContext: String = "",
        onMessage: (WorkshopMessage) -> Unit = {}
    ): WorkshopResult {
        require(participants.isNotEmpty()) { "لا وكلاء مشاركين" }
        val messages = history.toMutableList()
        val userMessage = WorkshopMessage(
            authorId = "user", text = topic, replyToId = replyToId,
            mentions = MentionParser.agentsIn(topic).map { it.id })
        messages += userMessage
        onMessage(userMessage)

        val tagged = MentionParser.agentsIn(topic).filter { agent -> participants.any { it.id == agent.id } }
        var queue: List<AgentPersona> = tagged.ifEmpty { participants }
        val unavailable = mutableListOf<String>()
        var totalChars = 0
        var roundsUsed = 0
        var stoppedReason = "اكتملت الجولات"

        roundLoop@ for (round in 1..limits.maxRounds) {
            roundsUsed = round
            val nextQueue = linkedSetOf<AgentPersona>()
            var doneVotes = 0
            var spokeThisRound = 0
            for (agent in queue) {
                if (shouldStop()) { stoppedReason = "أوقفه المستخدم"; break@roundLoop }
                if (messages.count { it.authorId != "user" && it.authorId != "system" } >= limits.maxMessages) {
                    stoppedReason = "بلغ حد الرسائل (${limits.maxMessages})"; break@roundLoop
                }
                if (totalChars >= limits.maxTotalChars) {
                    stoppedReason = "بلغ حد الكلفة (${limits.maxTotalChars} حرفاً)"; break@roundLoop
                }
                val prompt = buildPrompt(topic, messages, agent, round, extraContext)
                val system = agent.enrichedSystemPrompt(
                    profilePrompt = runCatching { promptEnricher(agent) }.getOrDefault("")
                )
                ActivityBridge.publish(agent.id, "AGENT_THINKING", topic.take(120), true)
                val reply = runner.reply(agent, system, prompt)
                ActivityBridge.publish(
                    agent.id,
                    if (reply.isSuccess) "AGENT_MESSAGE" else "AGENT_UNAVAILABLE",
                    reply.exceptionOrNull()?.message ?: topic.take(120),
                    false
                )
                reply.onFailure { error ->
                    if (agent.id !in unavailable) unavailable += agent.id
                    val note = WorkshopMessage(
                        authorId = "system",
                        text = "${agent.displayName} (@${agent.handle}) لم يرد: ${error.message ?: "خطأ غير معروف"}",
                        round = round)
                    messages += note; onMessage(note)
                }
                val raw = reply.getOrNull() ?: continue
                val directives = DirectiveParser.parse(raw, agent.id, messages.map { it.id }.toSet())
                val text = directives.cleanText.take(limits.maxCharsPerMessage)
                totalChars += text.length
                spokeThisRound++
                if (directives.agreesDone) doneVotes++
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
                directives.tagHandles.mapNotNull { WorkshopAgents.byHandle(it) }
                    .filter { taggedAgent -> participants.any { it.id == taggedAgent.id } }
                    .forEach { nextQueue += it }
            }
            if (spokeThisRound == 0) { stoppedReason = "لا وكيل متاح (تحقق من المفاتيح)"; break }
            if (doneVotes >= spokeThisRound) { stoppedReason = "اتفق الوكلاء على الاكتمال"; break }
            if (round == limits.maxRounds) { stoppedReason = "بلغ حد الجولات (${limits.maxRounds})"; break }
            // Next round: tagged agents first, then everyone else for correction.
            queue = (nextQueue + participants).distinctBy { it.id }
                .filter { it.id !in unavailable }
            if (queue.isEmpty()) { stoppedReason = "لا وكيل متاح (تحقق من المفاتيح)"; break }
        }
        return WorkshopResult(messages, roundsUsed, stoppedReason,
            participants.map { it.id }, unavailable)
    }

    private fun buildPrompt(topic: String, messages: List<WorkshopMessage>,
                            agent: AgentPersona, round: Int, extraContext: String): String = buildString {
        appendLine("موضوع النقاش: $topic")
        appendLine("الجولة $round من ${limits.maxRounds}. أنت ${agent.displayName} (@${agent.handle}).")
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
        appendLine("ردّ بمساهمة حقيقية: صحّح أي خطأ منطقي عند زملائك بالدليل، وأضف ما ينقص، ولا تكرر ما قيل.")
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
