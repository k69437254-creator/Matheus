package com.matheus.app.ai.workshop

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Leader control for the Agents Workshop: Matheux (the leader) can mute an
 * agent temporarily, start/pause/end a workshop session, and the team can
 * vote a mute away. Aram (the user) overrides everything instantly.
 *
 * Pure logic + simple JSON storage: no Android dependencies, the clock is
 * always passed in as [nowMs] so the engine/UI decide when time moves and
 * tests stay deterministic. The UI renders the Arabic announcements/cards
 * returned here; the engine consults [LeaderControl.isMuted] before letting
 * an agent speak or act.
 *
 * Agent ids are the workshop persona ids (e.g. "gemini" is Matheux the
 * leader, "groq" is Kratos); Aram is [DEFAULT_USER_ID].
 */
const val DEFAULT_LEADER_ID: String = "gemini"
const val DEFAULT_USER_ID: String = "user:aram"

/** Minimum mute length: one minute, as agreed with Aram. */
const val MIN_MUTE_MINUTES: Long = 1L

/**
 * A critical task owned by an agent. A mute must never silently stall one:
 * either the task already has a [coverAgentId] who can carry it, or the
 * mute request must name a cover for it.
 */
data class CriticalTask(
    val taskId: String,
    val ownerAgentId: String,
    val title: String,
    val coverAgentId: String? = null
)

/** One temporary mute. [reason] is mandatory and is explained to the team. */
data class MuteRecord(
    val agentId: String,
    val mutedBy: String,
    val reason: String,
    val startedAtMs: Long,
    val expiresAtMs: Long,
    /** taskId -> agent covering that critical task while the owner is muted. */
    val coverAssignments: Map<String, String> = emptyMap(),
    val liftedAtMs: Long? = null,
    val liftedBy: String? = null,
    val liftReason: String? = null
) {
    fun isActiveAt(nowMs: Long): Boolean = liftedAtMs == null && nowMs < expiresAtMs
    fun remainingMs(nowMs: Long): Long = maxOf(0L, expiresAtMs - nowMs)
}

/** Outcome of a mute request: allowed, or blocked with an Arabic explanation. */
sealed interface MuteDecision {
    data class Allowed(val mute: MuteRecord, val announcementAr: String) : MuteDecision
    data class Blocked(val reasonAr: String, val uncoveredTasks: List<CriticalTask> = emptyList()) : MuteDecision
}

/** Outcome of lifting a mute directly (Aram, or the leader who muted). */
sealed interface UnmuteResult {
    data class Lifted(val mute: MuteRecord, val announcementAr: String) : UnmuteResult
    data class Denied(val reasonAr: String, val suggestVote: Boolean = false) : UnmuteResult
}

enum class VoteStatus { OPEN, PASSED, FAILED, CANCELLED }

/**
 * A team vote to lift a mute early. Every eligible agent votes exactly once;
 * the mute lifts as soon as yes-votes exceed half of the eligible voters,
 * and the vote fails as soon as that majority becomes unreachable.
 */
data class UnmuteVote(
    val id: String = UUID.randomUUID().toString(),
    val mutedAgentId: String,
    val proposerId: String,
    val reason: String,
    val eligibleVoters: Set<String>,
    val votes: Map<String, Boolean> = emptyMap(),
    val createdAtMs: Long,
    val status: VoteStatus = VoteStatus.OPEN,
    val decidedAtMs: Long? = null,
    val decisionReasonAr: String? = null
) {
    val yesCount: Int get() = votes.values.count { it }
    val noCount: Int get() = votes.values.count { !it }
    /** Yes-votes needed for a strict majority of eligible voters. */
    val majorityNeeded: Int get() = eligibleVoters.size / 2 + 1
}

/** Everything the UI needs to render a vote card in chat. */
data class VoteCard(
    val voteId: String,
    val mutedAgentId: String,
    val proposerId: String,
    val reason: String,
    val yesCount: Int,
    val noCount: Int,
    val eligibleCount: Int,
    val majorityNeeded: Int,
    val status: VoteStatus,
    val decisionReasonAr: String?,
    val summaryAr: String
)

sealed interface VoteResult {
    data class Proposed(val vote: UnmuteVote, val card: VoteCard) : VoteResult
    data class Cast(val vote: UnmuteVote, val card: VoteCard, val liftedMute: MuteRecord? = null) : VoteResult
    data class Rejected(val reasonAr: String) : VoteResult
}

enum class SessionState { RUNNING, PAUSED, ENDED }

/** A workshop session led by Matheux (or Aram): start, pause, resume, end. */
data class WorkshopSession(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val startedBy: String,
    val startedAtMs: Long,
    val state: SessionState = SessionState.RUNNING,
    val pausedAtMs: Long? = null,
    val endedAtMs: Long? = null,
    val endReason: String? = null
)

sealed interface SessionResult {
    data class Ok(val session: WorkshopSession, val announcementAr: String) : SessionResult
    data class Rejected(val reasonAr: String) : SessionResult
}

/**
 * Stateful leader-control store. Construct once, persist with [toJson] /
 * [fromJson] wherever the workshop state already lives.
 */
class LeaderControl(
    val leaderId: String = DEFAULT_LEADER_ID,
    val userId: String = DEFAULT_USER_ID,
    mutes: List<MuteRecord> = emptyList(),
    votes: List<UnmuteVote> = emptyList(),
    session: WorkshopSession? = null
) {
    private val _mutes = mutes.toMutableList()
    private val _votes = votes.toMutableList()
    var currentSession: WorkshopSession? = session
        private set

    val mutes: List<MuteRecord> get() = _mutes.toList()
    val votes: List<UnmuteVote> get() = _votes.toList()

    private fun isAuthority(id: String): Boolean = id == leaderId || id == userId

    private val offenses = mutableMapOf<String, MutableList<Long>>()

    /**
     * Item 14: Matheux mutes an annoying agent himself when it repeats
     * its mistake — 3 recorded offenses within an hour auto-mute it
     * for 5 minutes with an announced reason. Aram can lift any mute
     * instantly at any time via [unmute] with his id.
     */
    fun recordOffense(agentId: String, offenseAr: String, nowMs: Long): MuteDecision? {
        if (agentId == leaderId || agentId == userId) return null
        val list = offenses.getOrPut(agentId) { mutableListOf() }
        list.removeAll { nowMs - it > 60 * 60_000L }
        list += nowMs
        if (list.size < 3 || isMuted(agentId, nowMs)) return null
        list.clear()
        return mute(
            leaderId, agentId, 5,
            "كرر الخطأ/الإزعاج ثلاث مرات ($offenseAr)؛ كتمه القائد ماثيوكس مؤقتاً. " +
                "آرام يستطيع فتح الكتم فوراً متى شاء.",
            nowMs
        )
    }

    fun offenseCount(agentId: String, nowMs: Long): Int =
        offenses[agentId]?.count { nowMs - it <= 60 * 60_000L } ?: 0

    // ------------------------------------------------------------------ mute

    /**
     * Mute [agentId] for [durationMinutes] (>= [MIN_MUTE_MINUTES]).
     * Only the leader or Aram may mute; [reason] is mandatory and is
     * announced to the whole team. Blocked when the agent owns critical
     * tasks with nobody covering them: pass [coverAssignments]
     * (taskId -> covering agent) or set [CriticalTask.coverAgentId].
     * A cover who is themselves muted (or is the muted agent) does not count.
     */
    fun mute(
        requesterId: String,
        agentId: String,
        durationMinutes: Long,
        reason: String,
        nowMs: Long,
        criticalTasks: List<CriticalTask> = emptyList(),
        coverAssignments: Map<String, String> = emptyMap()
    ): MuteDecision {
        if (!isAuthority(requesterId)) {
            return MuteDecision.Blocked("الكتم صلاحية القائد ماثيوكس أو آرام فقط.")
        }
        if (agentId == userId) return MuteDecision.Blocked("لا يُكتم آرام أبداً.")
        if (agentId == requesterId) return MuteDecision.Blocked("لا يكتم القائد نفسه؛ اطلب من آرام أو خذ استراحة.")
        if (reason.isBlank()) return MuteDecision.Blocked("سبب الكتم إلزامي ويُشرح للفريق.")
        if (durationMinutes < MIN_MUTE_MINUTES) {
            return MuteDecision.Blocked("أقل مدة كتم هي دقيقة واحدة.")
        }
        pruneExpired(nowMs)
        if (isMuted(agentId, nowMs)) return MuteDecision.Blocked("الوكيل مكتوم أصلاً حتى انتهاء كتمه الحالي.")

        val uncovered = criticalTasks.filter { task ->
            task.ownerAgentId == agentId && !hasValidCover(task, coverAssignments, agentId, nowMs)
        }
        if (uncovered.isNotEmpty()) {
            return MuteDecision.Blocked(
                reasonAr = "لا كتم يوقف مهمة حرجة بلا بديل يغطيها. عيّن من يغطي: " +
                    uncovered.joinToString("، ") { it.title },
                uncoveredTasks = uncovered
            )
        }

        val effectiveCovers = criticalTasks
            .filter { it.ownerAgentId == agentId }
            .associate { it.taskId to (coverAssignments[it.taskId] ?: it.coverAgentId!!) }
        val mute = MuteRecord(
            agentId = agentId,
            mutedBy = requesterId,
            reason = reason.trim(),
            startedAtMs = nowMs,
            expiresAtMs = nowMs + durationMinutes * 60_000L,
            coverAssignments = effectiveCovers
        )
        _mutes += mute
        return MuteDecision.Allowed(mute, muteAnnouncementAr(mute))
    }

    private fun hasValidCover(
        task: CriticalTask,
        coverAssignments: Map<String, String>,
        mutedAgentId: String,
        nowMs: Long
    ): Boolean {
        val cover = coverAssignments[task.taskId] ?: task.coverAgentId ?: return false
        return cover.isNotBlank() && cover != mutedAgentId && cover != userId && !isMuted(cover, nowMs)
    }

    fun activeMute(agentId: String, nowMs: Long): MuteRecord? =
        _mutes.lastOrNull { it.agentId == agentId && it.isActiveAt(nowMs) }

    fun isMuted(agentId: String, nowMs: Long): Boolean = activeMute(agentId, nowMs) != null

    fun activeMutes(nowMs: Long): List<MuteRecord> = _mutes.filter { it.isActiveAt(nowMs) }

    /**
     * Expire mutes whose time ran out. Returns the ones that just expired so
     * the UI/engine can announce the agent's return. Expiry is automatic:
     * [isMuted] already ignores expired mutes even without this call.
     */
    fun pruneExpired(nowMs: Long): List<MuteRecord> {
        val expired = _mutes.filter { it.liftedAtMs == null && nowMs >= it.expiresAtMs }
        expired.forEach { old ->
            replaceMute(old.copy(liftedAtMs = old.expiresAtMs, liftedBy = "system", liftReason = "انتهت مدة الكتم"))
            cancelOpenVotesFor(old.agentId, nowMs, "انتهت مدة الكتم تلقائياً، فلا حاجة للتصويت.")
        }
        return expired
    }

    /**
     * Lift a mute immediately. Aram lifts any mute at once; the leader lifts
     * mutes he imposed (or any mute, as session leader). Anyone else is
     * denied and pointed at a team vote.
     */
    fun unmute(requesterId: String, agentId: String, nowMs: Long, reason: String = ""): UnmuteResult {
        pruneExpired(nowMs)
        val mute = activeMute(agentId, nowMs)
            ?: return UnmuteResult.Denied("لا يوجد كتم فعّال على هذا الوكيل.")
        if (!isAuthority(requesterId)) {
            return UnmuteResult.Denied(
                "رفع الكتم بيد آرام أو القائد، أو بتصويت الفريق.",
                suggestVote = true
            )
        }
        val lifted = liftMute(mute, requesterId, nowMs, reason.ifBlank { "رفع الكتم بقرار مباشر" })
        cancelOpenVotesFor(agentId, nowMs, "رُفع الكتم بقرار مباشر، فأُلغي التصويت.")
        return UnmuteResult.Lifted(lifted, unmuteAnnouncementAr(lifted))
    }

    private fun liftMute(mute: MuteRecord, by: String, nowMs: Long, reason: String): MuteRecord {
        val lifted = mute.copy(liftedAtMs = nowMs, liftedBy = by, liftReason = reason)
        replaceMute(lifted)
        return lifted
    }

    private fun replaceMute(updated: MuteRecord) {
        val idx = _mutes.indexOfLast { it.agentId == updated.agentId && it.startedAtMs == updated.startedAtMs }
        if (idx >= 0) _mutes[idx] = updated
    }

    // ------------------------------------------------------------------ vote

    /**
     * Propose a team vote to lift [agentId]'s mute early. [teamAgentIds] is
     * the full roster; eligible voters are the team minus the muted agent
     * (Aram never votes — he just lifts the mute himself).
     */
    fun proposeUnmuteVote(
        proposerId: String,
        agentId: String,
        reason: String,
        teamAgentIds: Collection<String>,
        nowMs: Long
    ): VoteResult {
        pruneExpired(nowMs)
        if (proposerId == userId) {
            return VoteResult.Rejected("آرام يرفع أي كتم فوراً بلا تصويت.")
        }
        if (reason.isBlank()) return VoteResult.Rejected("سبب طلب رفع الكتم إلزامي لبطاقة التصويت.")
        if (!isMuted(agentId, nowMs)) return VoteResult.Rejected("الوكيل غير مكتوم، فلا تصويت.")
        if (_votes.any { it.mutedAgentId == agentId && it.status == VoteStatus.OPEN }) {
            return VoteResult.Rejected("يوجد تصويت مفتوح أصلاً على رفع كتم هذا الوكيل.")
        }
        val eligible = teamAgentIds.filter { it != agentId && it != userId }.toSet()
        if (eligible.isEmpty()) return VoteResult.Rejected("لا يوجد وكلاء مؤهلون للتصويت.")
        if (proposerId !in eligible && proposerId != leaderId) {
            return VoteResult.Rejected("المقترح ليس من فريق الوكلاء.")
        }
        val vote = UnmuteVote(
            mutedAgentId = agentId,
            proposerId = proposerId,
            reason = reason.trim(),
            eligibleVoters = eligible,
            createdAtMs = nowMs
        )
        _votes += vote
        return VoteResult.Proposed(vote, voteCard(vote))
    }

    /**
     * Cast one real vote. Each eligible agent votes exactly once; duplicates
     * and ineligible voters are rejected. Passing lifts the mute at once.
     */
    fun castVote(voterId: String, voteId: String, approve: Boolean, nowMs: Long): VoteResult {
        pruneExpired(nowMs)
        val vote = _votes.firstOrNull { it.id == voteId }
            ?: return VoteResult.Rejected("بطاقة التصويت غير موجودة.")
        if (vote.status != VoteStatus.OPEN) return VoteResult.Rejected("التصويت منتهٍ: ${vote.decisionReasonAr ?: vote.status}")
        if (voterId !in vote.eligibleVoters) return VoteResult.Rejected("هذا الوكيل غير مؤهل للتصويت هنا.")
        if (voterId in vote.votes) return VoteResult.Rejected("صوّتَّ مرة واحدة، ولا يُحتسب صوت ثانٍ.")

        var updated = vote.copy(votes = vote.votes + (voterId to approve))
        var lifted: MuteRecord? = null
        when {
            updated.yesCount >= updated.majorityNeeded -> {
                updated = updated.copy(
                    status = VoteStatus.PASSED,
                    decidedAtMs = nowMs,
                    decisionReasonAr = "أغلبية الفريق (${updated.yesCount}/${updated.eligibleVoters.size}) طلبت رفع الكتم."
                )
                activeMute(updated.mutedAgentId, nowMs)?.let {
                    lifted = liftMute(it, "vote:${updated.id}", nowMs, "رُفع الكتم بتصويت الفريق")
                }
            }
            updated.noCount > updated.eligibleVoters.size - updated.majorityNeeded ||
                updated.votes.size == updated.eligibleVoters.size -> {
                updated = updated.copy(
                    status = VoteStatus.FAILED,
                    decidedAtMs = nowMs,
                    decisionReasonAr = "لم تتحقق الأغلبية (${updated.yesCount} مع، ${updated.noCount} ضد)، يبقى الكتم حتى انتهائه."
                )
            }
        }
        replaceVote(updated)
        return VoteResult.Cast(updated, voteCard(updated), lifted)
    }

    fun openVoteFor(agentId: String): UnmuteVote? =
        _votes.lastOrNull { it.mutedAgentId == agentId && it.status == VoteStatus.OPEN }

    private fun cancelOpenVotesFor(agentId: String, nowMs: Long, reasonAr: String) {
        _votes.filter { it.mutedAgentId == agentId && it.status == VoteStatus.OPEN }.forEach {
            replaceVote(it.copy(status = VoteStatus.CANCELLED, decidedAtMs = nowMs, decisionReasonAr = reasonAr))
        }
    }

    private fun replaceVote(updated: UnmuteVote) {
        val idx = _votes.indexOfFirst { it.id == updated.id }
        if (idx >= 0) _votes[idx] = updated
    }

    fun voteCard(vote: UnmuteVote): VoteCard = VoteCard(
        voteId = vote.id,
        mutedAgentId = vote.mutedAgentId,
        proposerId = vote.proposerId,
        reason = vote.reason,
        yesCount = vote.yesCount,
        noCount = vote.noCount,
        eligibleCount = vote.eligibleVoters.size,
        majorityNeeded = vote.majorityNeeded,
        status = vote.status,
        decisionReasonAr = vote.decisionReasonAr,
        summaryAr = buildString {
            append("🗳️ تصويت رفع كتم ${vote.mutedAgentId} — اقترحه ${vote.proposerId}: ${vote.reason}\n")
            append("مع: ${vote.yesCount} | ضد: ${vote.noCount} | الأغلبية المطلوبة: ${vote.majorityNeeded} من ${vote.eligibleVoters.size}")
            vote.decisionReasonAr?.let { append("\nالنتيجة: $it") }
        }
    )

    // --------------------------------------------------------------- session

    fun startSession(requesterId: String, title: String, nowMs: Long): SessionResult {
        if (!isAuthority(requesterId)) return SessionResult.Rejected("بدء الجلسة بيد القائد ماثيوكس أو آرام.")
        if (title.isBlank()) return SessionResult.Rejected("عنوان الجلسة إلزامي.")
        currentSession?.let {
            if (it.state != SessionState.ENDED) {
                return SessionResult.Rejected("توجد جلسة قائمة («${it.title}»)، أنهِها قبل بدء جلسة جديدة.")
            }
        }
        val session = WorkshopSession(title = title.trim(), startedBy = requesterId, startedAtMs = nowMs)
        currentSession = session
        return SessionResult.Ok(session, "▶️ بدأت جلسة «${session.title}» بقيادة ${session.startedBy}.")
    }

    fun pauseSession(requesterId: String, nowMs: Long): SessionResult {
        if (!isAuthority(requesterId)) return SessionResult.Rejected("إيقاف الجلسة مؤقتاً بيد القائد أو آرام.")
        val session = currentSession ?: return SessionResult.Rejected("لا توجد جلسة قائمة.")
        if (session.state != SessionState.RUNNING) return SessionResult.Rejected("الجلسة ليست جارية أصلاً.")
        val paused = session.copy(state = SessionState.PAUSED, pausedAtMs = nowMs)
        currentSession = paused
        return SessionResult.Ok(paused, "⏸️ أُوقفت جلسة «${paused.title}» مؤقتاً.")
    }

    fun resumeSession(requesterId: String, nowMs: Long): SessionResult {
        if (!isAuthority(requesterId)) return SessionResult.Rejected("استئناف الجلسة بيد القائد أو آرام.")
        val session = currentSession ?: return SessionResult.Rejected("لا توجد جلسة قائمة.")
        if (session.state != SessionState.PAUSED) return SessionResult.Rejected("الجلسة ليست موقوفة مؤقتاً.")
        val resumed = session.copy(state = SessionState.RUNNING, pausedAtMs = null)
        currentSession = resumed
        return SessionResult.Ok(resumed, "▶️ استُؤنفت جلسة «${resumed.title}».")
    }

    fun endSession(requesterId: String, reason: String, nowMs: Long): SessionResult {
        if (!isAuthority(requesterId)) return SessionResult.Rejected("إنهاء الجلسة بيد القائد أو آرام.")
        val session = currentSession ?: return SessionResult.Rejected("لا توجد جلسة قائمة.")
        if (session.state == SessionState.ENDED) return SessionResult.Rejected("الجلسة منتهية أصلاً.")
        val ended = session.copy(
            state = SessionState.ENDED,
            endedAtMs = nowMs,
            endReason = reason.trim().ifBlank { "انتهت الجلسة" }
        )
        currentSession = ended
        return SessionResult.Ok(ended, "⏹️ انتهت جلسة «${ended.title}»: ${ended.endReason}")
    }

    val sessionRunning: Boolean get() = currentSession?.state == SessionState.RUNNING

    // ---------------------------------------------------------- announcements

    fun muteAnnouncementAr(mute: MuteRecord): String {
        val minutes = (mute.expiresAtMs - mute.startedAtMs) / 60_000L
        val cover = if (mute.coverAssignments.isEmpty()) "" else
            " مهامه الحرجة مغطاة: " + mute.coverAssignments.entries.joinToString("، ") { "${it.key} ← ${it.value}" } + "."
        return "🔇 كُتم ${mute.agentId} مؤقتاً لمدة $minutes دقيقة بقرار ${mute.mutedBy}. السبب: ${mute.reason}.$cover" +
            " يُرفع الكتم تلقائياً بانتهاء المدة، أو فوراً بقرار آرام/القائد، أو بأغلبية تصويت الفريق."
    }

    fun unmuteAnnouncementAr(mute: MuteRecord): String =
        "🔊 رُفع الكتم عن ${mute.agentId} (${mute.liftReason ?: "رفع الكتم"}). عاد للفريق."

    // ------------------------------------------------------------------- JSON

    fun toJson(): String {
        val root = JSONObject()
        root.put("leaderId", leaderId)
        root.put("userId", userId)
        root.put("mutes", JSONArray().apply {
            _mutes.forEach { m ->
                put(JSONObject().apply {
                    put("agentId", m.agentId); put("mutedBy", m.mutedBy); put("reason", m.reason)
                    put("startedAtMs", m.startedAtMs); put("expiresAtMs", m.expiresAtMs)
                    put("coverAssignments", JSONObject(m.coverAssignments))
                    m.liftedAtMs?.let { put("liftedAtMs", it) }
                    m.liftedBy?.let { put("liftedBy", it) }
                    m.liftReason?.let { put("liftReason", it) }
                })
            }
        })
        root.put("votes", JSONArray().apply {
            _votes.forEach { v ->
                put(JSONObject().apply {
                    put("id", v.id); put("mutedAgentId", v.mutedAgentId)
                    put("proposerId", v.proposerId); put("reason", v.reason)
                    put("eligibleVoters", JSONArray(v.eligibleVoters.toList()))
                    put("votes", JSONObject(v.votes.mapValues { it.value }))
                    put("createdAtMs", v.createdAtMs); put("status", v.status.name)
                    v.decidedAtMs?.let { put("decidedAtMs", it) }
                    v.decisionReasonAr?.let { put("decisionReasonAr", it) }
                })
            }
        })
        currentSession?.let { s ->
            root.put("session", JSONObject().apply {
                put("id", s.id); put("title", s.title); put("startedBy", s.startedBy)
                put("startedAtMs", s.startedAtMs); put("state", s.state.name)
                s.pausedAtMs?.let { put("pausedAtMs", it) }
                s.endedAtMs?.let { put("endedAtMs", it) }
                s.endReason?.let { put("endReason", it) }
            })
        }
        return root.toString()
    }

    companion object {
        fun fromJson(json: String): LeaderControl {
            if (json.isBlank()) return LeaderControl()
            val root = JSONObject(json)
            val mutes = mutableListOf<MuteRecord>()
            root.optJSONArray("mutes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val covers = mutableMapOf<String, String>()
                    o.optJSONObject("coverAssignments")?.let { c ->
                        c.keys().forEach { k -> covers[k] = c.optString(k) }
                    }
                    mutes += MuteRecord(
                        agentId = o.getString("agentId"),
                        mutedBy = o.getString("mutedBy"),
                        reason = o.getString("reason"),
                        startedAtMs = o.getLong("startedAtMs"),
                        expiresAtMs = o.getLong("expiresAtMs"),
                        coverAssignments = covers,
                        liftedAtMs = if (o.has("liftedAtMs")) o.getLong("liftedAtMs") else null,
                        liftedBy = o.optString("liftedBy").ifBlank { null },
                        liftReason = o.optString("liftReason").ifBlank { null }
                    )
                }
            }
            val votes = mutableListOf<UnmuteVote>()
            root.optJSONArray("votes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val eligible = mutableSetOf<String>()
                    o.optJSONArray("eligibleVoters")?.let { e ->
                        for (j in 0 until e.length()) eligible += e.getString(j)
                    }
                    val cast = mutableMapOf<String, Boolean>()
                    o.optJSONObject("votes")?.let { v -> v.keys().forEach { k -> cast[k] = v.optBoolean(k) } }
                    votes += UnmuteVote(
                        id = o.getString("id"),
                        mutedAgentId = o.getString("mutedAgentId"),
                        proposerId = o.getString("proposerId"),
                        reason = o.getString("reason"),
                        eligibleVoters = eligible,
                        votes = cast,
                        createdAtMs = o.getLong("createdAtMs"),
                        status = runCatching { VoteStatus.valueOf(o.getString("status")) }.getOrDefault(VoteStatus.OPEN),
                        decidedAtMs = if (o.has("decidedAtMs")) o.getLong("decidedAtMs") else null,
                        decisionReasonAr = o.optString("decisionReasonAr").ifBlank { null }
                    )
                }
            }
            val session = root.optJSONObject("session")?.let { o ->
                WorkshopSession(
                    id = o.getString("id"),
                    title = o.getString("title"),
                    startedBy = o.getString("startedBy"),
                    startedAtMs = o.getLong("startedAtMs"),
                    state = runCatching { SessionState.valueOf(o.getString("state")) }.getOrDefault(SessionState.RUNNING),
                    pausedAtMs = if (o.has("pausedAtMs")) o.getLong("pausedAtMs") else null,
                    endedAtMs = if (o.has("endedAtMs")) o.getLong("endedAtMs") else null,
                    endReason = o.optString("endReason").ifBlank { null }
                )
            }
            return LeaderControl(
                leaderId = root.optString("leaderId", DEFAULT_LEADER_ID),
                userId = root.optString("userId", DEFAULT_USER_ID),
                mutes = mutes,
                votes = votes,
                session = session
            )
        }
    }
}
