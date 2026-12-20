package com.matheus.app.ai.workshop

import org.json.JSONArray
import org.json.JSONObject

/**
 * Rich in-chat display system: agents are not limited to text. They
 * request structured cards through a safe directive (never raw HTML
 * from the model); the app renders real, live, collapsible cards from
 * real data — account-connect tab, browser/login tab (real WebView),
 * plan image, task progress, live terminal, file/code, scan report,
 * permission request, question with options, links/sources. One
 * active card per type so they never stack.
 */
enum class RichCardType {
    ACCOUNT_CONNECT, BROWSER, PLAN, PROGRESS, TERMINAL, FILE,
    REPORT, PERMISSION, QUESTION, LINKS,
    /** Local Three.js scene from structured, validated data only. */
    SCENE_3D
}

/** Structured real action a card button executes literally in the app. */
enum class CardAction {
    CONFIRM_SCOPE_START_SCAN, OPEN_ACCOUNT_TAB, GRANT_PERMISSION,
    START_PLAN_EXECUTION, SHOW_TOOLS, CANCEL_WORK, NONE
}

data class RichCard(
    val type: RichCardType,
    val title: String,
    val body: String = "",
    val url: String? = null,
    val options: List<String> = emptyList(),
    val progressPercent: Int? = null,
    /** Real app function the confirm button runs (never just a message). */
    val action: CardAction = CardAction.NONE,
    /** Action argument: authorized scope/target, account site, etc. */
    val actionArg: String = "",
    /** Structured 3D scene for SCENE_3D cards (see Scene3D.kt). */
    val scene: Scene3DData? = null
) {
    /** Explicit action, or inferred literally from title/options. */
    fun effectiveAction(): CardAction {
        if (action != CardAction.NONE) return action
        val hay = title + " " + body + " " + options.joinToString(" ")
        return when {
            hay.contains("تأكيد النطاق") || hay.contains("بدء الفحص") ->
                CardAction.CONFIRM_SCOPE_START_SCAN
            type == RichCardType.ACCOUNT_CONNECT || type == RichCardType.BROWSER ->
                CardAction.OPEN_ACCOUNT_TAB
            type == RichCardType.PERMISSION -> CardAction.GRANT_PERMISSION
            hay.contains("تنفيذ الخطة") || hay.contains("بدء التنفيذ") ->
                CardAction.START_PLAN_EXECUTION
            hay.contains("أدوات") -> CardAction.SHOW_TOOLS
            else -> CardAction.NONE
        }
    }
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type.name)
        put("title", title)
        put("body", body)
        url?.let { put("url", it) }
        if (options.isNotEmpty()) put("options", JSONArray(options))
        progressPercent?.let { put("progress", it) }
        if (action != CardAction.NONE) put("action", action.name)
        if (actionArg.isNotBlank()) put("actionArg", actionArg)
        scene?.let { put("scene", it.toJson()) }
    }

    companion object {
        fun fromJson(json: JSONObject): RichCard? {
            val type = runCatching {
                RichCardType.valueOf(json.optString("type").uppercase())
            }.getOrNull() ?: return null
            val title = json.optString("title").trim().take(120)
            if (title.isEmpty()) return null
            val url = json.optString("url").trim()
                .takeIf { it.startsWith("https://") || it.startsWith("http://") }
            if ((type == RichCardType.BROWSER ||
                    type == RichCardType.ACCOUNT_CONNECT) && url == null
            ) return null
            val options = json.optJSONArray("options")?.let { array ->
                (0 until array.length()).mapNotNull {
                    array.optString(it).trim().takeIf(String::isNotEmpty)?.take(80)
                }.take(6)
            } ?: emptyList()
            // A 3D card without a strictly valid scene is rejected
            // outright; a scene on any other type is dropped.
            val scene = if (type == RichCardType.SCENE_3D) {
                json.optJSONObject("scene")
                    ?.let { Scene3DData.fromJson(it) } ?: return null
            } else null
            return RichCard(
                type = type,
                title = title,
                body = json.optString("body").trim().take(4000),
                url = url,
                options = options,
                progressPercent = if (json.has("progress")) {
                    json.optInt("progress").coerceIn(0, 100)
                } else null,
                action = runCatching {
                    CardAction.valueOf(json.optString("action").uppercase())
                }.getOrDefault(CardAction.NONE),
                actionArg = json.optString("actionArg").trim().take(300),
                scene = scene
            )
        }
    }
}

object RichCardParser {
    // Whole fenced block: scene cards carry nested JSON objects, so a
    // lazy brace match would stop at the first inner '}'.
    private val block = Regex(
        """```card\s*(.*?)\s*```""", RegexOption.DOT_MATCHES_ALL
    )
    private const val MAX_CARD_JSON = 32_768

    /** Returns (text without the card block, parsed card or null). */
    fun parse(reply: String): Pair<String, RichCard?> {
        val match = block.findAll(reply).lastOrNull()
            ?: return reply.trim() to null
        val clean = reply.removeRange(match.range).trim()
        val raw = match.groupValues[1].trim()
        val card = if (raw.length > MAX_CARD_JSON) null else runCatching {
            RichCard.fromJson(JSONObject(raw))
        }.getOrNull()
        return clean to card
    }

    fun specForPrompt(): String = """
        لست محصوراً بالرسائل النصية: يمكنك عرض بطاقة/تبويبة غنية حقيقية داخل المحادثة
        بإضافة كتلة واحدة في نهاية ردك (بيانات منظمة فقط، لا HTML خام):
        ```card
        {"type":"ACCOUNT_CONNECT|BROWSER|PLAN|PROGRESS|TERMINAL|FILE|REPORT|PERMISSION|QUESTION|LINKS|SCENE_3D","title":"عنوان","body":"محتوى حقيقي","url":"https://…","options":["خيار"],"progress":50}
        ```
        ACCOUNT_CONNECT/BROWSER: تبويبة توصيل حساب/متصفح حقيقية برابط رسمي يفتح داخل المحادثة.
        QUESTION: سؤال بخيارات. PERMISSION: طلب إذن. البقية لعرض خطة/تقدم/تيرمنال/ملف/تقرير/روابط من بيانات حقيقية.
        SCENE_3D: مشهد ثلاثي الأبعاد محلي (Three.js) عند الحاجة فقط لعرض علاقات/خطة/أدلة، مطوي افتراضياً. إما {"type":"SCENE_3D","title":"…","scene":{"kind":"WORKSHOP"}} فيبني التطبيق المشهد من حالة الورشة الحقيقية (وكلاء/اتصال/كمبيوترات/تقارير)، أو scene مخصص: {"kind":"CUSTOM","nodes":[{"id":"a","label":"…","kind":"AGENT|COMPUTER|TASK|PLAN|REPORT|FILE|EVIDENCE|TOOL|TOPIC","detail":"…","status":"…","agentId":"معرّف وكيل حقيقي عند الحاجة","progress":50}],"links":[{"from":"a","to":"b","label":"…"}],"focus":"a"} بحد أقصى 60 عقدة و120 رابطاً. بياناتك المخصصة تظهر موسومة «مقدمة من وكيل» ولا تُدّعى متحققاً منها؛ لا HTML/JS خام أبداً.
        action: فعل منظم حقيقي ينفّذه التطبيق حرفياً عند ضغط آرام «تأكيد»: CONFIRM_SCOPE_START_SCAN (مع actionArg=النطاق/الهدف المصرّح)، OPEN_ACCOUNT_TAB، GRANT_PERMISSION، START_PLAN_EXECUTION، SHOW_TOOLS، CANCEL_WORK. لا روابط وهمية ولا رموز route داخلية في النص.
    """.trimIndent()
}

/** One active card per type; a newer card replaces the older one. */
class RichCardRegistry {
    private val active = LinkedHashMap<RichCardType, RichCard>()
    fun offer(card: RichCard): Map<RichCardType, RichCard> {
        active[card.type] = card
        return active.toMap()
    }
    fun activeCards(): Map<RichCardType, RichCard> = active.toMap()
    fun dismiss(type: RichCardType) { active.remove(type) }
}

/**
 * Strip internal identifiers leaking into displayed agent text:
 * UUIDs (with or without @), raw tool names and speaker ids.
 */
object InternalIdCleanup {
    private val uuid = Regex(
        """@?[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"""
    )
    private val speakerId = Regex("""\[(?:agent|user):[A-Za-z0-9_-]+]""")
    private val rawTool = Regex(
        """(?<![\p{L}\p{N}_])(?:workshop|card|tool_call|function_call)_(?:id|name)\s*[:=]\s*\S+"""
    )

    fun clean(text: String): String = text
        .replace(uuid, "")
        .replace(speakerId, "")
        .replace(rawTool, "")
        .replace(Regex("""\[route\.[^]]*]"""), "")
        .replace(Regex("""(?<![\p{L}\p{N}_.-])matheus\.(?:app|workshop|workspace)/\S*"""), "")
        .replace(Regex("""[ \t]{2,}"""), " ")
        .replace(Regex("""\s+([.،!؟:؛])"""), "$1")
        .trim()
}
