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
    REPORT, PERMISSION, QUESTION, LINKS
}

data class RichCard(
    val type: RichCardType,
    val title: String,
    val body: String = "",
    val url: String? = null,
    val options: List<String> = emptyList(),
    val progressPercent: Int? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type.name)
        put("title", title)
        put("body", body)
        url?.let { put("url", it) }
        if (options.isNotEmpty()) put("options", JSONArray(options))
        progressPercent?.let { put("progress", it) }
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
            return RichCard(
                type = type,
                title = title,
                body = json.optString("body").trim().take(4000),
                url = url,
                options = options,
                progressPercent = if (json.has("progress")) {
                    json.optInt("progress").coerceIn(0, 100)
                } else null
            )
        }
    }
}

object RichCardParser {
    private val block = Regex(
        """```card\s*(\{.*?\})\s*```""", RegexOption.DOT_MATCHES_ALL
    )

    /** Returns (text without the card block, parsed card or null). */
    fun parse(reply: String): Pair<String, RichCard?> {
        val match = block.findAll(reply).lastOrNull()
            ?: return reply.trim() to null
        val clean = reply.removeRange(match.range).trim()
        val card = runCatching {
            RichCard.fromJson(JSONObject(match.groupValues[1]))
        }.getOrNull()
        return clean to card
    }

    fun specForPrompt(): String = """
        لست محصوراً بالرسائل النصية: يمكنك عرض بطاقة/تبويبة غنية حقيقية داخل المحادثة
        بإضافة كتلة واحدة في نهاية ردك (بيانات منظمة فقط، لا HTML خام):
        ```card
        {"type":"ACCOUNT_CONNECT|BROWSER|PLAN|PROGRESS|TERMINAL|FILE|REPORT|PERMISSION|QUESTION|LINKS","title":"عنوان","body":"محتوى حقيقي","url":"https://…","options":["خيار"],"progress":50}
        ```
        ACCOUNT_CONNECT/BROWSER: تبويبة توصيل حساب/متصفح حقيقية برابط رسمي يفتح داخل المحادثة.
        QUESTION: سؤال بخيارات. PERMISSION: طلب إذن. البقية لعرض خطة/تقدم/تيرمنال/ملف/تقرير/روابط من بيانات حقيقية.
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
        .replace(Regex("""[ \t]{2,}"""), " ")
        .replace(Regex("""\s+([.،!؟:؛])"""), "$1")
        .trim()
}
