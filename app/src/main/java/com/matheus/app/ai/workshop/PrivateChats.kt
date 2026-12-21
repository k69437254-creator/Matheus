package com.matheus.app.ai.workshop

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Private side-chats for the Agents Workshop: an agent can step aside with
 * Aram, or with one colleague, for an idea, a harassment complaint, an
 * annoying-style concern, or a necessity — then close the chat and return
 * to the group.
 *
 * Pure logic + simple JSON storage, clock passed in as [nowMs]. Privacy is
 * enforced here, not by the UI: nothing from a private chat may be published
 * to the group except with both participants' consent, or as an anonymous
 * summary that carries no names, ids, topic or message text. Complaints are
 * visible to the leader and Aram so they can intervene; other kinds are
 * visible to the two participants only (until an intervention escalates).
 */

enum class PrivateChatKind(val labelAr: String) {
    IDEA("فكرة"),
    HARASSMENT_COMPLAINT("شكوى تحرش"),
    ANNOYING_STYLE("أسلوب مزعج"),
    NECESSITY("ضرورة")
}

enum class PrivateChatStatus { OPEN, ESCALATED, CLOSED }

data class PrivateMessage(
    val id: String = UUID.randomUUID().toString(),
    val authorId: String,
    val text: String,
    val atMs: Long,
    /** Real voice-note file (batch 14 item 1); text stays hidden transcript. */
    val voiceAudioPath: String? = null,
    val voiceDurationSec: Int = 0,
    val voicePeaks: List<Int> = emptyList(),
    /** Parsed rich card (batch 14 item 6: never raw card text). */
    val richCard: RichCard? = null
)

data class PrivateChat(
    val id: String = UUID.randomUUID().toString(),
    val initiatorId: String,
    /** The other side: an agent id, or [DEFAULT_USER_ID] for agent↔Aram. */
    val peerId: String,
    val kind: PrivateChatKind,
    val topic: String,
    val status: PrivateChatStatus = PrivateChatStatus.OPEN,
    val createdAtMs: Long,
    val messages: List<PrivateMessage> = emptyList(),
    /** Participants who consented to publishing this chat to the group. */
    val shareConsent: Set<String> = emptySet(),
    val closedAtMs: Long? = null,
    val closedBy: String? = null,
    val closeReason: String? = null,
    /** Leader/Aram who intervened (complaints), and their note/resolution. */
    val intervenedBy: String? = null,
    val interventionNote: String? = null
) {
    val participants: Set<String> get() = setOf(initiatorId, peerId)
    val isActive: Boolean get() = status != PrivateChatStatus.CLOSED
    val involvesAram: Boolean get() = DEFAULT_USER_ID in participants
}

sealed interface OpenChatResult {
    data class Opened(val chat: PrivateChat, val announcementAr: String) : OpenChatResult
    /** Same pair + kind already open: reuse it instead of spamming a new one. */
    data class AlreadyOpen(val chat: PrivateChat) : OpenChatResult
    data class Rejected(val reasonAr: String) : OpenChatResult
}

sealed interface PrivateChatResult {
    data class Ok(val chat: PrivateChat, val messageAr: String) : PrivateChatResult
    data class Rejected(val reasonAr: String) : PrivateChatResult
}

/**
 * Anti-spam limits per agent: at most [maxActivePerAgent] active private
 * chats, and at least [minIntervalMs] between opening two. Harassment
 * complaints are exempt from both — a complaint must never be blocked —
 * but only one open complaint per pair is allowed. Aram is exempt entirely.
 */
data class PrivateChatLimits(
    val maxActivePerAgent: Int = 2,
    val minIntervalMs: Long = 10 * 60_000L
)

class PrivateChatStore(
    val userId: String = DEFAULT_USER_ID,
    val leaderId: String = DEFAULT_LEADER_ID,
    val limits: PrivateChatLimits = PrivateChatLimits(),
    chats: List<PrivateChat> = emptyList()
) {
    private val _chats = chats.toMutableList()
    val chats: List<PrivateChat> get() = _chats.toList()

    fun chat(chatId: String): PrivateChat? = _chats.firstOrNull { it.id == chatId }

    fun activeChatsFor(agentId: String): List<PrivateChat> =
        _chats.filter { it.isActive && agentId in it.participants }

    // ------------------------------------------------------------------ open

    fun openChat(
        initiatorId: String,
        peerId: String,
        kind: PrivateChatKind,
        topic: String,
        nowMs: Long
    ): OpenChatResult {
        if (initiatorId == peerId) return OpenChatResult.Rejected("لا محادثة خاصة مع النفس.")
        if (topic.isBlank()) return OpenChatResult.Rejected("موضوع المحادثة الخاصة إلزامي.")
        _chats.firstOrNull {
            it.isActive && it.kind == kind && it.participants == setOf(initiatorId, peerId)
        }?.let { return OpenChatResult.AlreadyOpen(it) }

        val complaint = kind == PrivateChatKind.HARASSMENT_COMPLAINT
        if (initiatorId != userId && !complaint) {
            if (activeChatsFor(initiatorId).size >= limits.maxActivePerAgent) {
                return OpenChatResult.Rejected(
                    "بلغت سقف المحادثات الخاصة النشطة (${limits.maxActivePerAgent}). أغلق واحدة وارجع للمجموعة أولاً."
                )
            }
            val lastOpened = _chats.filter { it.initiatorId == initiatorId }.maxOfOrNull { it.createdAtMs }
            if (lastOpened != null && nowMs - lastOpened < limits.minIntervalMs) {
                val waitMin = (limits.minIntervalMs - (nowMs - lastOpened) + 59_999L) / 60_000L
                return OpenChatResult.Rejected("فاصل زمني بين المحادثات الخاصة: انتظر نحو $waitMin دقيقة.")
            }
        }

        val chat = PrivateChat(
            initiatorId = initiatorId,
            peerId = peerId,
            kind = kind,
            topic = topic.trim(),
            createdAtMs = nowMs
        )
        _chats += chat
        val announcement = when {
            complaint -> "🛡️ فُتحت محادثة شكوى خاصة، والقائد وآرام مطّلعان للتدخل عند الحاجة."
            peerId == userId || initiatorId == userId -> "💬 فُتحت محادثة خاصة مع آرام (${kind.labelAr})."
            else -> "💬 تنحّى وكيلان جانباً لمحادثة خاصة (${kind.labelAr})، وسيعودان للمجموعة بعد إغلاقها."
        }
        return OpenChatResult.Opened(chat, announcement)
    }

    // -------------------------------------------------------------- messages

    fun sendMessage(chatId: String, authorId: String, text: String, nowMs: Long): PrivateChatResult =
        sendMessage(chatId, PrivateMessage(authorId = authorId, text = text, atMs = nowMs))

    fun sendMessage(chatId: String, message: PrivateMessage): PrivateChatResult {
        val chat = chat(chatId) ?: return PrivateChatResult.Rejected("المحادثة غير موجودة.")
        if (!chat.isActive) return PrivateChatResult.Rejected("المحادثة مغلقة؛ ارجع للمجموعة.")
        if (message.text.isBlank() && message.voiceAudioPath == null) {
            return PrivateChatResult.Rejected("رسالة فارغة.")
        }
        val maySpeak = message.authorId in chat.participants ||
            (chat.status == PrivateChatStatus.ESCALATED && message.authorId == chat.intervenedBy)
        if (!maySpeak) return PrivateChatResult.Rejected("لست طرفاً في هذه المحادثة الخاصة.")
        val updated = chat.copy(
            messages = chat.messages + message.copy(text = message.text.trim())
        )
        replace(updated)
        return PrivateChatResult.Ok(updated, "أُرسلت الرسالة في المحادثة الخاصة.")
    }

    /** Close and return to the group. Participants, leader, or Aram may close. */
    fun closeChat(chatId: String, byId: String, reason: String, nowMs: Long): PrivateChatResult {
        val chat = chat(chatId) ?: return PrivateChatResult.Rejected("المحادثة غير موجودة.")
        if (!chat.isActive) return PrivateChatResult.Rejected("المحادثة مغلقة أصلاً.")
        if (byId !in chat.participants && byId != leaderId && byId != userId) {
            return PrivateChatResult.Rejected("إغلاق المحادثة بيد طرفيها أو القائد أو آرام.")
        }
        val closed = chat.copy(
            status = PrivateChatStatus.CLOSED,
            closedAtMs = nowMs,
            closedBy = byId,
            closeReason = reason.trim().ifBlank { "انتهت المحادثة الخاصة" }
        )
        replace(closed)
        return PrivateChatResult.Ok(closed, "↩️ أُغلقت المحادثة الخاصة، وعاد الطرفان إلى المجموعة.")
    }

    // --------------------------------------------------------------- privacy

    /**
     * Who may read this chat. Participants always. Batch 14 item 15:
     * Aram explicitly asked to see the agents' private chats, so the
     * user can read every private chat (read-only unless participant
     * or intervening). The leader still only sees complaints/escalated.
     * Publication to the group still needs both participants' consent.
     */
    fun visibleTo(chat: PrivateChat, viewerId: String): Boolean =
        viewerId in chat.participants ||
            viewerId == userId ||
            ((chat.kind == PrivateChatKind.HARASSMENT_COMPLAINT ||
                chat.status == PrivateChatStatus.ESCALATED) &&
                viewerId == leaderId)

    fun chatsVisibleTo(viewerId: String): List<PrivateChat> = _chats.filter { visibleTo(it, viewerId) }

    fun grantShareConsent(chatId: String, participantId: String): PrivateChatResult {
        val chat = chat(chatId) ?: return PrivateChatResult.Rejected("المحادثة غير موجودة.")
        if (participantId !in chat.participants) {
            return PrivateChatResult.Rejected("الموافقة على النشر من طرفي المحادثة فقط.")
        }
        val updated = chat.copy(shareConsent = chat.shareConsent + participantId)
        replace(updated)
        return PrivateChatResult.Ok(
            updated,
            if (canPublishToGroup(updated)) "وافق الطرفان: يمكن نشر المحادثة في المجموعة."
            else "سُجّلت موافقتك، وبقيت موافقة الطرف الآخر قبل النشر."
        )
    }

    /** Full publication needs both participants' consent — no exceptions. */
    fun canPublishToGroup(chat: PrivateChat): Boolean =
        chat.participants.all { it in chat.shareConsent }

    /**
     * The only text allowed into the group. With both consents: a named
     * summary. Without: an anonymous summary — kind and message count only,
     * never names, ids, topic, or message text.
     */
    fun groupSummaryAr(chat: PrivateChat): String =
        if (canPublishToGroup(chat)) {
            "💬 خلاصة محادثة خاصة بموافقة الطرفين (${chat.kind.labelAr}) بين " +
                "${chat.initiatorId} و${chat.peerId}: «${chat.topic}» — ${chat.messages.size} رسالة." +
                (chat.closeReason?.let { " أُغلقت: $it" } ?: "")
        } else {
            "💬 جرت محادثة خاصة (${chat.kind.labelAr}) من ${chat.messages.size} رسالة، " +
                "وتفاصيلها تبقى بين طرفيها احتراماً للخصوصية."
        }

    // ----------------------------------------------------------- intervention

    /**
     * Leader/Aram intervention in a complaint (or any chat that needs it):
     * escalates the chat so the intervener can read and speak in it.
     */
    fun intervene(chatId: String, byId: String, note: String, nowMs: Long): PrivateChatResult {
        val chat = chat(chatId) ?: return PrivateChatResult.Rejected("المحادثة غير موجودة.")
        if (!chat.isActive) return PrivateChatResult.Rejected("المحادثة مغلقة.")
        if (byId != leaderId && byId != userId) {
            return PrivateChatResult.Rejected("التدخل في الشكاوى بيد القائد ماثيوكس أو آرام.")
        }
        if (note.isBlank()) return PrivateChatResult.Rejected("ملاحظة التدخل إلزامية.")
        val updated = chat.copy(
            status = PrivateChatStatus.ESCALATED,
            intervenedBy = byId,
            interventionNote = note.trim(),
            messages = chat.messages + PrivateMessage(authorId = byId, text = "🛡️ تدخّل: ${note.trim()}", atMs = nowMs)
        )
        replace(updated)
        return PrivateChatResult.Ok(updated, "تدخّل $byId في المحادثة الخاصة للنظر في الشكوى.")
    }

    /** Resolve an escalated complaint and close it with a recorded outcome. */
    fun resolveComplaint(chatId: String, byId: String, resolution: String, nowMs: Long): PrivateChatResult {
        val chat = chat(chatId) ?: return PrivateChatResult.Rejected("المحادثة غير موجودة.")
        if (byId != leaderId && byId != userId) {
            return PrivateChatResult.Rejected("حسم الشكاوى بيد القائد ماثيوكس أو آرام.")
        }
        if (resolution.isBlank()) return PrivateChatResult.Rejected("نتيجة الحسم إلزامية.")
        if (!chat.isActive) return PrivateChatResult.Rejected("المحادثة مغلقة أصلاً.")
        val closed = chat.copy(
            status = PrivateChatStatus.CLOSED,
            closedAtMs = nowMs,
            closedBy = byId,
            closeReason = "حُسمت الشكوى: ${resolution.trim()}",
            intervenedBy = chat.intervenedBy ?: byId,
            interventionNote = chat.interventionNote ?: resolution.trim()
        )
        replace(closed)
        return PrivateChatResult.Ok(closed, "✅ حُسمت الشكوى وأُغلقت المحادثة، وعاد الطرفان للمجموعة.")
    }

    private fun replace(updated: PrivateChat) {
        val idx = _chats.indexOfFirst { it.id == updated.id }
        if (idx >= 0) _chats[idx] = updated
    }

    // ------------------------------------------------------------------- JSON

    fun toJson(): String {
        val root = JSONObject()
        root.put("userId", userId)
        root.put("leaderId", leaderId)
        root.put("limits", JSONObject().apply {
            put("maxActivePerAgent", limits.maxActivePerAgent)
            put("minIntervalMs", limits.minIntervalMs)
        })
        root.put("chats", JSONArray().apply {
            _chats.forEach { c ->
                put(JSONObject().apply {
                    put("id", c.id); put("initiatorId", c.initiatorId); put("peerId", c.peerId)
                    put("kind", c.kind.name); put("topic", c.topic); put("status", c.status.name)
                    put("createdAtMs", c.createdAtMs)
                    put("shareConsent", JSONArray(c.shareConsent.toList()))
                    put("messages", JSONArray().apply {
                        c.messages.forEach { m ->
                            put(JSONObject().apply {
                                put("id", m.id); put("authorId", m.authorId)
                                put("text", m.text); put("atMs", m.atMs)
                                put("voiceAudioPath", m.voiceAudioPath ?: JSONObject.NULL)
                                put("voiceDurationSec", m.voiceDurationSec)
                                put("voicePeaks", JSONArray(m.voicePeaks))
                                put("richCard", m.richCard?.toJson() ?: JSONObject.NULL)
                            })
                        }
                    })
                    c.closedAtMs?.let { put("closedAtMs", it) }
                    c.closedBy?.let { put("closedBy", it) }
                    c.closeReason?.let { put("closeReason", it) }
                    c.intervenedBy?.let { put("intervenedBy", it) }
                    c.interventionNote?.let { put("interventionNote", it) }
                })
            }
        })
        return root.toString()
    }

    companion object {
        fun fromJson(json: String): PrivateChatStore {
            if (json.isBlank()) return PrivateChatStore()
            val root = JSONObject(json)
            val limits = root.optJSONObject("limits")?.let {
                PrivateChatLimits(
                    maxActivePerAgent = it.optInt("maxActivePerAgent", 2),
                    minIntervalMs = it.optLong("minIntervalMs", 10 * 60_000L)
                )
            } ?: PrivateChatLimits()
            val chats = mutableListOf<PrivateChat>()
            root.optJSONArray("chats")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val consent = mutableSetOf<String>()
                    o.optJSONArray("shareConsent")?.let { c ->
                        for (j in 0 until c.length()) consent += c.getString(j)
                    }
                    val messages = mutableListOf<PrivateMessage>()
                    o.optJSONArray("messages")?.let { ms ->
                        for (j in 0 until ms.length()) {
                            val m = ms.getJSONObject(j)
                            messages += PrivateMessage(
                                id = m.getString("id"),
                                authorId = m.getString("authorId"),
                                text = m.getString("text"),
                                atMs = m.getLong("atMs"),
                                voiceAudioPath = if (m.isNull("voiceAudioPath")) null
                                    else m.optString("voiceAudioPath")
                                        .takeIf(String::isNotBlank),
                                voiceDurationSec = m.optInt("voiceDurationSec", 0),
                                voicePeaks = m.optJSONArray("voicePeaks")?.let { arr ->
                                    (0 until arr.length()).map { arr.optInt(it, 30) }
                                } ?: emptyList(),
                                richCard = m.optJSONObject("richCard")
                                    ?.let { RichCard.fromJson(it) }
                            )
                        }
                    }
                    chats += PrivateChat(
                        id = o.getString("id"),
                        initiatorId = o.getString("initiatorId"),
                        peerId = o.getString("peerId"),
                        kind = runCatching { PrivateChatKind.valueOf(o.getString("kind")) }
                            .getOrDefault(PrivateChatKind.NECESSITY),
                        topic = o.getString("topic"),
                        status = runCatching { PrivateChatStatus.valueOf(o.getString("status")) }
                            .getOrDefault(PrivateChatStatus.OPEN),
                        createdAtMs = o.getLong("createdAtMs"),
                        messages = messages,
                        shareConsent = consent,
                        closedAtMs = if (o.has("closedAtMs")) o.getLong("closedAtMs") else null,
                        closedBy = o.optString("closedBy").ifBlank { null },
                        closeReason = o.optString("closeReason").ifBlank { null },
                        intervenedBy = o.optString("intervenedBy").ifBlank { null },
                        interventionNote = o.optString("interventionNote").ifBlank { null }
                    )
                }
            }
            return PrivateChatStore(
                userId = root.optString("userId", DEFAULT_USER_ID),
                leaderId = root.optString("leaderId", DEFAULT_LEADER_ID),
                limits = limits,
                chats = chats
            )
        }
    }
}
