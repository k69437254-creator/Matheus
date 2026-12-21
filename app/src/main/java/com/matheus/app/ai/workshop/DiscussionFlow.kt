package com.matheus.app.ai.workshop

/**
 * Realistic discussion flow (Aram's fix for «انتهى النقاش: بلغ حد
 * الجولات (3)»): a discussion continues until it genuinely ends —
 * consensus, no substantive novelty left (stagnation), or Aram stops
 * it — never because a small fixed round cap cut it off. A very high
 * safety ceiling still exists purely as runaway/cost protection and is
 * reported honestly as a safety stop, not as a natural ending.
 */
object DiscussionFlow {
    /** Safety ceiling only; not a natural discussion length. */
    const val SAFETY_MAX_ROUNDS = 40
    const val SAFETY_MAX_MESSAGES = 240
    const val SAFETY_MAX_CHARS = 420_000

    enum class End {
        CONTINUE, CONSENSUS, NO_NEW_SUBSTANCE, USER_STOP,
        SAFETY_CEILING, NO_AGENT_AVAILABLE, EXPLICIT_ROUNDS_DONE
    }

    data class RoundStats(
        val round: Int,
        val activeAgents: Int,
        val spoke: Int,
        val failed: Int,
        val doneVotes: Int,
        /** Messages this round that carried a genuinely new idea. */
        val novelMessages: Int,
        /** Consecutive rounds so far with zero novel messages. */
        val stagnantRounds: Int,
        val userStop: Boolean = false,
        /** Rounds Aram explicitly asked for, if any (respected as-is). */
        val explicitRounds: Int? = null,
        val safetyCeilingHit: Boolean = false
    )

    fun decide(stats: RoundStats): End = when {
        stats.userStop -> End.USER_STOP
        stats.spoke == 0 -> End.NO_AGENT_AVAILABLE
        // Genuine consensus: at least two real rounds, everyone active
        // spoke, nobody failed, and all voted done.
        stats.round >= 2 && stats.failed == 0 &&
            stats.spoke == stats.activeAgents &&
            stats.doneVotes == stats.spoke -> End.CONSENSUS
        // Explicit user-requested round count is honoured exactly.
        stats.explicitRounds != null && stats.round >= stats.explicitRounds ->
            End.EXPLICIT_ROUNDS_DONE
        // Nothing substantively new for two straight rounds: the
        // discussion has genuinely run its course.
        stats.round >= 2 && stats.stagnantRounds >= 2 -> End.NO_NEW_SUBSTANCE
        // Majority done and nothing new this round: agreement in fact.
        stats.round >= 2 && stats.novelMessages == 0 &&
            stats.doneVotes * 2 > stats.spoke -> End.CONSENSUS
        stats.safetyCeilingHit -> End.SAFETY_CEILING
        else -> End.CONTINUE
    }

    fun reasonAr(end: End, rounds: Int): String = when (end) {
        End.CONSENSUS -> "اتفق الوكلاء وانتهى النقاش باتفاق"
        End.NO_NEW_SUBSTANCE -> "انتهى النقاش: لا جديد جوهري بعد $rounds جولات"
        End.USER_STOP -> "أوقفه آرام"
        End.EXPLICIT_ROUNDS_DONE -> "اكتملت الجولات التي طلبها آرام ($rounds)"
        End.SAFETY_CEILING ->
            "توقف احترازي عند سقف أمان الجولات العالي جداً ($rounds جولة) لحماية المفاتيح من حلقة لا نهائية — ليس نهاية طبيعية؛ قل «تابعوا النقاش» للاستمرار"
        End.NO_AGENT_AVAILABLE -> "لا وكيل متاح (تحقق من المفاتيح)"
        End.CONTINUE -> "النقاش مستمر"
    }
}

/**
 * Session-wide idea ledger: every idea said in the whole session (not
 * just the previous message) is fingerprinted, so no agent — the same
 * one or another — can post the same idea twice or keep paraphrasing
 * it. Novelty is measured against all recorded ideas.
 */
class IdeaLedger(previousTexts: List<String> = emptyList()) {
    private val ideas = mutableListOf<String>()

    init {
        previousTexts.forEach { record(it) }
    }

    val size: Int get() = ideas.size

    fun isRepeat(candidate: String): Boolean =
        MessageQuality.isDuplicate(candidate, ideas)

    /** 0..1: how new this candidate is vs everything said so far. */
    fun novelty(candidate: String): Double {
        if (ideas.isEmpty()) return 1.0
        val maxSimilarity = ideas.maxOf { MessageQuality.similarity(candidate, it) }
        return (1.0 - maxSimilarity).coerceIn(0.0, 1.0)
    }

    fun record(text: String) {
        if (MessageQuality.tokens(text).size >= 4) ideas += text
    }
}

/**
 * Clean message debris before display: truncated name fragments like
 * «.(Noah», lone @handle chips, and punctuation-only remnants must
 * never render as near-empty bubbles. Returns "" when nothing real
 * remains (caller suppresses the message).
 */
object MessageCleanup {
    private val trailingNameFragment = Regex("""[\s.،,;:؛]*\(\s*[A-Za-z]{1,30}\s*$""")
    private val loneHandleLine = Regex("""(?m)^\s*@?[\p{L}\p{N}_.-]{2,30}@?\s*$""")
    private val handleOnly = Regex("""^@?[\p{L}\p{N}_.-]{2,30}@?$""")

    fun clean(raw: String): String {
        var text = InternalIdCleanup.clean(raw.trim())
        // Drop trailing truncated fragments, repeatedly («.(Noah»).
        repeat(3) {
            val stripped = text.replace(trailingNameFragment, "").trim()
            if (stripped == text) return@repeat
            text = stripped
        }
        // Drop lone handle/mention lines inside an otherwise real text
        // only when other real lines remain.
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size > 1) {
            val kept = lines.filterNot { line ->
                handleOnly.matches(line) && line.contains('@')
            }
            if (kept.isNotEmpty()) text = kept.joinToString("\n")
        }
        // Nothing real left: punctuation/handle/emoji-only remnants.
        val meaningful = text.filter { it.isLetterOrDigit() }
        if (meaningful.length < 2) return ""
        if (handleOnly.matches(text) && text.contains('@')) return ""
        if (loneHandleLine.matches(text) && text.contains('@')) return ""
        return text.trim()
    }
}
