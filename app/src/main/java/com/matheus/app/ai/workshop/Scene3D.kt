package com.matheus.app.ai.workshop

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Structured 3D scene for the SCENE_3D rich card (Three.js, bundled
 * locally in assets/three — see its NOTICE.md; never a runtime CDN).
 *
 * Agents never supply HTML/JS. They may only request a scene in one of
 * two honest ways:
 *  - kind=WORKSHOP with no nodes: the app itself builds the scene from
 *    real state (agents/connection, computers, plans/reports/files in
 *    the conversation) and every such node is [SceneProvenance.VERIFIED].
 *  - kind=CUSTOM with structured nodes/links: strictly validated here
 *    (counts, lengths, fields, ids, link endpoints) and always labelled
 *    [SceneProvenance.AGENT] — an agent can never claim verification,
 *    whatever its JSON says.
 */
enum class SceneKind { WORKSHOP, CUSTOM }

enum class SceneNodeKind {
    TOPIC, AGENT, COMPUTER, TASK, PLAN, REPORT, FILE, EVIDENCE, TOOL
}

enum class SceneProvenance { VERIFIED, AGENT }

data class SceneNode(
    val id: String,
    val label: String,
    val kind: SceneNodeKind = SceneNodeKind.TOPIC,
    val detail: String = "",
    val status: String = "",
    val provenance: SceneProvenance = SceneProvenance.AGENT,
    /** Real workshop agent this node belongs to, if any (enables the
     *  jump to that agent's live computer). */
    val agentId: String? = null,
    val progressPercent: Int? = null
)

data class SceneLink(
    val fromId: String,
    val toId: String,
    val label: String = ""
)

data class Scene3DData(
    val kind: SceneKind = SceneKind.CUSTOM,
    val nodes: List<SceneNode> = emptyList(),
    val links: List<SceneLink> = emptyList(),
    val focusNodeId: String? = null
) {
    fun node(id: String?): SceneNode? = nodes.firstOrNull { it.id == id }

    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind.name)
        put("nodes", JSONArray().apply {
            nodes.forEach { node ->
                put(JSONObject().apply {
                    put("id", node.id)
                    put("label", node.label)
                    put("kind", node.kind.name)
                    if (node.detail.isNotBlank()) put("detail", node.detail)
                    if (node.status.isNotBlank()) put("status", node.status)
                    put("provenance", node.provenance.name)
                    node.agentId?.let { put("agentId", it) }
                    node.progressPercent?.let { put("progress", it) }
                })
            }
        })
        put("links", JSONArray().apply {
            links.forEach { link ->
                put(JSONObject().apply {
                    put("from", link.fromId)
                    put("to", link.toId)
                    if (link.label.isNotBlank()) put("label", link.label)
                })
            }
        })
        focusNodeId?.let { put("focus", it) }
    }

    /** Stable content fingerprint: the WebView is remembered/reloaded
     *  only when this actually changes. */
    fun fingerprint(): String {
        val bytes = toJson().toString().toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    companion object {
        /**
         * Strict parse of agent-supplied scene JSON. Any violation
         * (unknown field, oversize, bad id, dangling link, unknown
         * agentId…) rejects the whole scene — never a partial render.
         * Provenance is forced to AGENT; WORKSHOP scenes must carry no
         * nodes because the app builds those itself from real state.
         */
        fun fromJson(json: JSONObject): Scene3DData? {
            if (!Scene3DValidator.onlyKeys(
                    json, setOf("kind", "nodes", "links", "focus")
                )
            ) return null
            val kind = runCatching {
                SceneKind.valueOf(json.optString("kind", "CUSTOM").uppercase())
            }.getOrNull() ?: return null
            val nodesJson = json.optJSONArray("nodes") ?: JSONArray()
            val linksJson = json.optJSONArray("links") ?: JSONArray()
            if (kind == SceneKind.WORKSHOP) {
                if (nodesJson.length() != 0 || linksJson.length() != 0) return null
                val focus = json.optString("focus").trim().takeIf(String::isNotEmpty)
                if (focus != null && !Scene3DValidator.isValidId(focus)) return null
                return Scene3DData(kind, focusNodeId = focus)
            }
            if (nodesJson.length() !in 1..Scene3DValidator.MAX_NODES) return null
            if (linksJson.length() > Scene3DValidator.MAX_LINKS) return null
            val nodes = ArrayList<SceneNode>(nodesJson.length())
            for (i in 0 until nodesJson.length()) {
                val item = nodesJson.optJSONObject(i) ?: return null
                nodes += parseNode(item) ?: return null
            }
            val links = ArrayList<SceneLink>(linksJson.length())
            for (i in 0 until linksJson.length()) {
                val item = linksJson.optJSONObject(i) ?: return null
                if (!Scene3DValidator.onlyKeys(item, setOf("from", "to", "label"))) {
                    return null
                }
                val from = item.optString("from").trim()
                val to = item.optString("to").trim()
                val label = Scene3DValidator.cleanText(
                    item.optString("label"), Scene3DValidator.MAX_LINK_LABEL
                ) ?: return null
                links += SceneLink(from, to, label)
            }
            val focus = json.optString("focus").trim().takeIf(String::isNotEmpty)
            val data = Scene3DData(kind, nodes, links, focus)
            return data.takeIf { Scene3DValidator.validate(it) }
        }

        private fun parseNode(json: JSONObject): SceneNode? {
            if (!Scene3DValidator.onlyKeys(
                    json,
                    setOf(
                        "id", "label", "kind", "detail", "status",
                        "provenance", "agentId", "progress"
                    )
                )
            ) return null
            val id = json.optString("id").trim()
            if (!Scene3DValidator.isValidId(id)) return null
            val label = Scene3DValidator.cleanText(
                json.optString("label"), Scene3DValidator.MAX_LABEL
            )?.takeIf(String::isNotEmpty) ?: return null
            val kind = runCatching {
                SceneNodeKind.valueOf(
                    json.optString("kind", "TOPIC").uppercase()
                )
            }.getOrNull() ?: return null
            val detail = Scene3DValidator.cleanText(
                json.optString("detail"), Scene3DValidator.MAX_DETAIL
            ) ?: return null
            val status = Scene3DValidator.cleanText(
                json.optString("status"), Scene3DValidator.MAX_STATUS
            ) ?: return null
            val agentId = json.optString("agentId").trim()
                .takeIf(String::isNotEmpty)
            // A computer jump may only target a real workshop agent.
            if (agentId != null && WorkshopAgents.byId(agentId) == null) return null
            val progress = if (json.has("progress")) {
                val raw = json.opt("progress") as? Number ?: return null
                raw.toInt().takeIf { it in 0..100 } ?: return null
            } else null
            return SceneNode(
                id = id, label = label, kind = kind, detail = detail,
                status = status,
                // Never trust an agent's claim of verification.
                provenance = SceneProvenance.AGENT,
                agentId = agentId, progressPercent = progress
            )
        }
    }
}

object Scene3DValidator {
    const val MAX_NODES = 60
    const val MAX_LINKS = 120
    const val MAX_LABEL = 80
    const val MAX_DETAIL = 400
    const val MAX_STATUS = 60
    const val MAX_LINK_LABEL = 60

    private val idRegex = Regex("""[A-Za-z0-9_-]{1,64}""")

    fun isValidId(id: String): Boolean = idRegex.matches(id)

    fun onlyKeys(json: JSONObject, allowed: Set<String>): Boolean {
        val keys = json.keys()
        while (keys.hasNext()) if (keys.next() !in allowed) return false
        return true
    }

    /**
     * Trimmed text within [max], or null when it carries markup/control
     * characters. Overlong text is rejected, not silently truncated, so
     * a scene is either exactly what was validated or not shown at all.
     */
    fun cleanText(raw: String, max: Int): String? {
        val text = raw.trim()
        if (text.length > max) return null
        if (text.any { it == '<' || it == '>' || (it.isISOControl() && it != '\n') }) {
            return null
        }
        return text
    }

    fun validate(data: Scene3DData): Boolean {
        if (data.kind == SceneKind.WORKSHOP) {
            return data.nodes.isEmpty() && data.links.isEmpty()
        }
        if (data.nodes.size !in 1..MAX_NODES) return false
        if (data.links.size > MAX_LINKS) return false
        val ids = HashSet<String>()
        for (node in data.nodes) {
            if (!isValidId(node.id) || !ids.add(node.id)) return false
            if (cleanText(node.label, MAX_LABEL).isNullOrEmpty()) return false
            if (cleanText(node.detail, MAX_DETAIL) == null) return false
            if (cleanText(node.status, MAX_STATUS) == null) return false
            if (node.agentId != null &&
                WorkshopAgents.byId(node.agentId) == null
            ) return false
            if (node.progressPercent != null &&
                node.progressPercent !in 0..100
            ) return false
        }
        val seenLinks = HashSet<Pair<String, String>>()
        for (link in data.links) {
            if (link.fromId == link.toId) return false
            if (link.fromId !in ids || link.toId !in ids) return false
            if (cleanText(link.label, MAX_LINK_LABEL) == null) return false
            if (!seenLinks.add(link.fromId to link.toId)) return false
        }
        if (data.focusNodeId != null && data.focusNodeId !in ids) return false
        return true
    }
}

/**
 * Builds the verified scene from real app state available at render
 * time: the agent roster + key/connection availability, each agent's
 * computer, and the real plan/report/file/progress cards and plan
 * images already present in the conversation. Nothing is invented:
 * unknown availability is labelled unknown, and card content keeps
 * AGENT provenance (only its existence in the chat is app-verified).
 */
object Scene3DBuilder {
    private const val MAX_ARTIFACTS = 14

    fun fromWorkshop(
        availability: List<AgentAvailability>,
        messages: List<WorkshopMessage>,
        authorId: String = ""
    ): Scene3DData {
        val byAgentId = availability.associateBy { it.agent.id }
        val readyCount = availability.count { it.ready }
        val nodes = ArrayList<SceneNode>()
        val links = ArrayList<SceneLink>()
        nodes += SceneNode(
            id = "workshop",
            label = "ورشة الوكلاء",
            kind = SceneNodeKind.TOPIC,
            detail = if (availability.isEmpty()) {
                "حالة الاتصال لم تُحمَّل بعد • ${messages.size} رسالة في المحادثة"
            } else {
                "$readyCount من ${availability.size} وكيل جاهز بمفتاح • " +
                    "${messages.size} رسالة في المحادثة"
            },
            status = if (availability.isEmpty()) "الحالة غير محمّلة"
            else "$readyCount جاهز",
            provenance = SceneProvenance.VERIFIED
        )
        for (agent in WorkshopAgents.all) {
            val avail = byAgentId[agent.id]
            val agentNodeId = "agent-${agent.id}"
            nodes += SceneNode(
                id = agentNodeId,
                label = agent.displayName,
                kind = SceneNodeKind.AGENT,
                detail = buildString {
                    append(agent.specialty)
                    if (avail != null) {
                        append("\n").append(avail.statusAr)
                        append("\nالنموذج: ").append(avail.model)
                    } else {
                        append("\nحالة المفتاح غير محمّلة بعد")
                    }
                }.take(Scene3DValidator.MAX_DETAIL),
                status = when {
                    avail == null -> "غير معروف"
                    avail.testedReady -> "متصل (مختبَر)"
                    avail.ready -> "جاهز بمفتاح"
                    else -> "لا مفتاح"
                },
                provenance = SceneProvenance.VERIFIED,
                agentId = agent.id
            )
            links += SceneLink("workshop", agentNodeId, "عضو")
            val computerId = "computer-${agent.id}"
            nodes += SceneNode(
                id = computerId,
                label = "كمبيوتر ${agent.displayName}",
                kind = SceneNodeKind.COMPUTER,
                detail = "الكمبيوتر الحي الخاص بـ${agent.displayName}؛ " +
                    "اضغط «فتح كمبيوتر الوكيل» لعرضه.",
                status = if (avail?.ready == true) "متاح" else "بانتظار مفتاح",
                provenance = SceneProvenance.VERIFIED,
                agentId = agent.id
            )
            links += SceneLink(agentNodeId, computerId, "يعمل على")
        }
        // Real artifacts already in the conversation, newest last.
        val artifacts = messages.filter {
            it.richCard != null || it.imagePath != null
        }.takeLast(MAX_ARTIFACTS)
        artifacts.forEachIndexed { index, message ->
            if (nodes.size >= Scene3DValidator.MAX_NODES) return@forEachIndexed
            val card = message.richCard
            val nodeId = "artifact-$index"
            val kind = when (card?.type) {
                RichCardType.PLAN -> SceneNodeKind.PLAN
                RichCardType.REPORT -> SceneNodeKind.REPORT
                RichCardType.FILE -> SceneNodeKind.FILE
                RichCardType.PROGRESS, RichCardType.TERMINAL ->
                    SceneNodeKind.TASK
                else -> SceneNodeKind.EVIDENCE
            }
            val authorName = message.agent?.displayName
                ?: if (message.isUser) "آرام" else "النظام"
            nodes += SceneNode(
                id = nodeId,
                label = (card?.title ?: "صورة خطة").take(Scene3DValidator.MAX_LABEL),
                kind = kind,
                detail = buildString {
                    append("في المحادثة من ").append(authorName)
                    card?.body?.takeIf(String::isNotBlank)?.let {
                        append("\n").append(it.take(280))
                    }
                }.take(Scene3DValidator.MAX_DETAIL),
                status = card?.progressPercent?.let { "$it%" } ?: "",
                // The card exists (verified); its content is the agent's.
                provenance = if (card == null) SceneProvenance.VERIFIED
                else SceneProvenance.AGENT,
                agentId = message.agent?.id,
                progressPercent = card?.progressPercent
            )
            val fromId = message.agent?.let { "agent-${it.id}" } ?: "workshop"
            links += SceneLink(fromId, nodeId, "قدّم")
        }
        val focus = authorId.takeIf { WorkshopAgents.byId(it) != null }
            ?.let { "agent-$it" } ?: "workshop"
        return Scene3DData(
            kind = SceneKind.CUSTOM,
            nodes = nodes.take(Scene3DValidator.MAX_NODES),
            links = links.take(Scene3DValidator.MAX_LINKS),
            focusNodeId = focus
        )
    }

    /** Resolves a card's scene to what is actually rendered. */
    fun resolve(
        card: RichCard,
        availability: List<AgentAvailability>,
        messages: List<WorkshopMessage>,
        authorId: String = ""
    ): Scene3DData {
        val scene = card.scene
        return if (scene == null || scene.kind == SceneKind.WORKSHOP) {
            fromWorkshop(availability, messages, authorId)
        } else {
            scene
        }
    }
}
