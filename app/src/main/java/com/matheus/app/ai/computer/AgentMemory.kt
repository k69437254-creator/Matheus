package com.matheus.app.ai.computer

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.max

/**
 * ذاكرة طويلة جداً لكل وكيل، محفوظة JSONL داخل مساحته
 * (filesDir/agent-computers/<agentId>/memory/entries.jsonl).
 *
 * تتعلم فعلياً: أحداث وحقائق ودروس ومهارات، سجل أخطاء بقاعدة مستقبلية،
 * تأمل بعد كل مهمة، ومقاييس أداء ومستوى خبرة يتطور مع العمل. الاسترجاع
 * ترتيب حقيقي (تطابق كلمات + أهمية + حداثة) يُحقن في برومبت الوكيل.
 * الأسرار لا تُحفظ أبداً: كل نص يمر بتنقيح [SecretRedactor] قبل الكتابة.
 */

// ---------------------------------------------------------------- secrets

/** تنقيح أسرار نقي قابل للاختبار: مفاتيح API، كلمات سر، توكنات، PEM. */
object SecretRedactor {
    private const val MASK = "«[محذوف: سر]»"

    private val PATTERNS: List<Regex> = listOf(
        // كتل PEM (مفاتيح خاصة)
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----"""),
        // إسنادات صريحة: password=... / api_key: ... / "token": "..."
        Regex(
            """(?i)\b(password|passwd|pwd|api[_-]?key|apikey|secret|access[_-]?token|auth[_-]?token|private[_-]?key)\b(\s*[:=]\s*"?)([^\s"',}]{4,})"""
        ),
        // Bearer token
        Regex("""(?i)\bBearer\s+[A-Za-z0-9._\-+/=]{8,}"""),
        // مفاتيح معروفة الشكل
        Regex("""\bsk-[A-Za-z0-9_\-]{16,}"""),                       // OpenAI-style
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}"""),                   // GitHub
        Regex("""\bgithub_pat_[A-Za-z0-9_]{20,}"""),
        Regex("""\bAKIA[0-9A-Z]{16}\b"""),                           // AWS
        Regex("""\bAIza[A-Za-z0-9_\-]{20,}"""),                      // Google
        Regex("""\bxox[baprs]-[A-Za-z0-9\-]{10,}"""),                // Slack
        Regex("""\bglpat-[A-Za-z0-9_\-]{16,}"""),                    // GitLab
        // JWT
        Regex("""\beyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{5,}""")
    )

    fun redact(text: String): String {
        var out = text
        for ((index, pattern) in PATTERNS.withIndex()) {
            out = if (index == 1) {
                // أبقِ اسم الحقل واحذف القيمة فقط.
                pattern.replace(out) { m -> "${m.groupValues[1]}${m.groupValues[2]}$MASK" }
            } else {
                pattern.replace(out, MASK)
            }
        }
        return out
    }

    fun containsSecret(text: String): Boolean = PATTERNS.any { it.containsMatchIn(text) }
}

// ---------------------------------------------------------------- model

enum class MemoryKind {
    EVENT, FACT, LESSON, SKILL, MISTAKE, REFLECTION, TASK_SUCCESS, TASK_FAILURE;

    companion object {
        fun fromName(name: String): MemoryKind =
            entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: EVENT
    }
}

data class MemoryEntry(
    val id: String,
    val agentId: String,
    val kind: MemoryKind,
    val text: String,
    val importance: Int, // 1..5
    val createdAtMs: Long,
    val success: Boolean? = null
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("agentId", agentId)
        .put("kind", kind.name)
        .put("text", text)
        .put("importance", importance)
        .put("createdAtMs", createdAtMs)
        .apply { success?.let { put("success", it) } }

    companion object {
        fun fromJson(json: JSONObject): MemoryEntry = MemoryEntry(
            id = json.optString("id", UUID.randomUUID().toString()),
            agentId = json.optString("agentId"),
            kind = MemoryKind.fromName(json.optString("kind")),
            text = json.optString("text"),
            importance = json.optInt("importance", 3).coerceIn(1, 5),
            createdAtMs = json.optLong("createdAtMs", 0L),
            success = if (json.has("success")) json.optBoolean("success") else null
        )
    }
}

data class AgentMetrics(
    val tasksCompleted: Int,
    val tasksFailed: Int,
    val mistakesRecorded: Int,
    val lessonsLearned: Int,
    val factsKnown: Int,
    val totalEntries: Int,
    val experiencePoints: Int,
    val experienceLevel: Int,
    val experienceTitle: String,
    val successRate: Double // 0.0..1.0، أو -1 إن لا مهام بعد
) {
    companion object {
        /** حساب نقي من الإدخالات — قابل للاختبار دون تخزين. */
        fun compute(entries: List<MemoryEntry>): AgentMetrics {
            val done = entries.count {
                it.kind == MemoryKind.TASK_SUCCESS ||
                    (it.kind == MemoryKind.REFLECTION && it.success == true)
            }
            val failed = entries.count {
                it.kind == MemoryKind.TASK_FAILURE ||
                    (it.kind == MemoryKind.REFLECTION && it.success == false)
            }
            val mistakes = entries.count { it.kind == MemoryKind.MISTAKE }
            val lessons = entries.count {
                it.kind == MemoryKind.LESSON || it.kind == MemoryKind.SKILL ||
                    it.kind == MemoryKind.REFLECTION
            }
            val facts = entries.count { it.kind == MemoryKind.FACT }
            val points = done * 10 + lessons * 5 + mistakes * 3 + facts * 2 +
                entries.count { it.kind == MemoryKind.EVENT }
            val level = levelForPoints(points)
            return AgentMetrics(
                tasksCompleted = done,
                tasksFailed = failed,
                mistakesRecorded = mistakes,
                lessonsLearned = lessons,
                factsKnown = facts,
                totalEntries = entries.size,
                experiencePoints = points,
                experienceLevel = level,
                experienceTitle = titleForLevel(level),
                successRate = if (done + failed == 0) -1.0 else done.toDouble() / (done + failed)
            )
        }

        /** عتبات مستوى متصاعدة: كل مستوى أصعب من سابقه. */
        fun levelForPoints(points: Int): Int {
            var level = 1
            var threshold = 50
            var remaining = points
            while (remaining >= threshold) {
                remaining -= threshold
                level++
                threshold = (threshold * 1.6).toInt()
            }
            return level
        }

        fun titleForLevel(level: Int): String = when {
            level <= 1 -> "مبتدئ"
            level == 2 -> "متدرب"
            level == 3 -> "ممارس"
            level == 4 -> "محترف"
            level == 5 -> "خبير"
            level == 6 -> "خبير أول"
            else -> "أسطورة الورشة"
        }
    }
}

// ---------------------------------------------------------------- recall

/** ترتيب استرجاع نقي: تطابق كلمات + عبارة كاملة + أهمية + حداثة. */
object MemoryRecall {
    fun tokenize(text: String): List<String> =
        text.lowercase()
            .split(Regex("""[^\p{L}\p{N}]+"""))
            .filter { it.length >= 2 }

    fun score(entry: MemoryEntry, query: String, nowMs: Long): Double {
        val queryTokens = tokenize(query).toSet()
        val entryTokens = tokenize(entry.text).toSet()
        var score = 0.0
        if (queryTokens.isNotEmpty()) {
            val overlap = queryTokens.count { it in entryTokens }
            score += overlap * 10.0
            // مكافأة العبارة الكاملة.
            if (query.trim().length >= 4 &&
                entry.text.contains(query.trim(), ignoreCase = true)
            ) score += 15.0
            // لا تطابق إطلاقاً مع استعلام حقيقي: لا يتصدر إلا بأهمية قصوى.
            if (overlap == 0) score -= 20.0
        }
        score += entry.importance * 2.0
        // دروس الأخطاء والتأملات أهم عند الحقن من الأحداث العابرة.
        score += when (entry.kind) {
            MemoryKind.MISTAKE -> 6.0
            MemoryKind.LESSON, MemoryKind.SKILL -> 5.0
            MemoryKind.REFLECTION -> 4.0
            MemoryKind.FACT -> 3.0
            else -> 0.0
        }
        // حداثة: تناقص بطيء على مدى ~90 يوماً.
        val ageDays = max(0.0, (nowMs - entry.createdAtMs) / 86_400_000.0)
        score += max(0.0, 9.0 - ageDays / 10.0)
        return score
    }

    fun rank(
        entries: List<MemoryEntry>,
        query: String,
        limit: Int,
        nowMs: Long = System.currentTimeMillis()
    ): List<MemoryEntry> = entries
        .sortedWith(
            compareByDescending<MemoryEntry> { score(it, query, nowMs) }
                .thenByDescending { it.createdAtMs }
        )
        .take(limit.coerceAtLeast(0))
}

// ---------------------------------------------------------------- store

class AgentMemoryStore(
    val memoryDir: File,
    val agentId: String
) {
    constructor(context: Context, agentId: String) : this(
        File(
            context.filesDir,
            "agent-computers/${SandboxPaths.sanitizeAgentId(agentId)}/memory"
        ),
        SandboxPaths.sanitizeAgentId(agentId)
    )

    private val file: File = File(memoryDir.apply { mkdirs() }, "entries.jsonl")
    private val lock = Any()

    fun remember(kind: MemoryKind, text: String, importance: Int = 3): MemoryEntry {
        val clean = SecretRedactor.redact(text.trim())
        require(clean.isNotBlank()) { "نص ذاكرة فارغ" }
        val entry = MemoryEntry(
            id = UUID.randomUUID().toString(),
            agentId = agentId,
            kind = kind,
            text = clean.take(MAX_TEXT_CHARS),
            importance = importance.coerceIn(1, 5),
            createdAtMs = System.currentTimeMillis()
        )
        append(entry)
        return entry
    }

    fun remember(kind: String, text: String, importance: Int = 3): MemoryEntry =
        remember(MemoryKind.fromName(kind), text, importance)

    /** خطأ + سبب + إصلاح + قاعدة مستقبلية — قلب التعلم من الأخطاء. */
    fun recordMistake(error: String, cause: String, fix: String, rule: String): MemoryEntry =
        remember(
            MemoryKind.MISTAKE,
            "خطأ: $error | السبب: $cause | الإصلاح: $fix | قاعدة مستقبلية: $rule",
            importance = 5
        )

    /** تأمل بعد مهمة: نجحت أم فشلت، وما القاعدة المستفادة. */
    fun reflect(task: String, success: Boolean, lesson: String): MemoryEntry {
        val clean = SecretRedactor.redact(
            "مهمة: $task | النتيجة: ${if (success) "نجاح" else "فشل"} | الدرس: $lesson"
        )
        val entry = MemoryEntry(
            id = UUID.randomUUID().toString(),
            agentId = agentId,
            kind = MemoryKind.REFLECTION,
            text = clean.take(MAX_TEXT_CHARS),
            importance = if (success) 3 else 4,
            createdAtMs = System.currentTimeMillis(),
            success = success
        )
        append(entry)
        return entry
    }

    fun recordTaskOutcome(task: String, success: Boolean) = remember(
        if (success) MemoryKind.TASK_SUCCESS else MemoryKind.TASK_FAILURE,
        task,
        importance = 2
    )

    /**
     * نص سياق جاهز للحقن في برومبت الوكيل: أهم الذكريات ذات الصلة
     * بالاستعلام + ملخص خبرة. فارغ إن لا ذاكرة بعد.
     */
    fun recallContext(query: String, limit: Int = 8): String {
        val entries = all()
        if (entries.isEmpty()) return ""
        val ranked = MemoryRecall.rank(entries, query, limit)
        val metrics = AgentMetrics.compute(entries)
        return buildString {
            appendLine(
                "ذاكرتك الطويلة (خبرة: ${metrics.experienceTitle}، مستوى ${metrics.experienceLevel}، " +
                    "مهام منجزة ${metrics.tasksCompleted}، أخطاء موثقة ${metrics.mistakesRecorded}):"
            )
            for (entry in ranked) {
                appendLine("- [${kindLabel(entry.kind)}] ${entry.text}")
            }
            append("طبّق هذه الدروس والقواعد؛ لا تكرر أخطاءك الموثقة.")
        }
    }

    fun all(): List<MemoryEntry> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        file.readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                runCatching { MemoryEntry.fromJson(JSONObject(line)) }.getOrNull()
            }
    }

    fun metrics(): AgentMetrics = AgentMetrics.compute(all())

    fun clear() {
        synchronized(lock) { if (file.exists()) file.writeText("", Charsets.UTF_8) }
    }

    private fun append(entry: MemoryEntry) {
        synchronized(lock) {
            memoryDir.mkdirs()
            file.appendText(entry.toJson().toString() + "\n", Charsets.UTF_8)
            compactIfNeeded()
        }
    }

    /** سقف حجم: عند التجاوز نحتفظ بالأحدث والأهم (دروس/أخطاء لا تضيع أولاً). */
    private fun compactIfNeeded() {
        val lines = if (file.exists()) file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        else return
        if (lines.size <= MAX_ENTRIES) return
        val entries = lines.mapNotNull {
            runCatching { MemoryEntry.fromJson(JSONObject(it)) }.getOrNull()
        }
        val keep = MemoryRecall.rank(entries, "", MAX_ENTRIES / 2)
            .sortedBy { it.createdAtMs }
        file.writeText(
            keep.joinToString("\n") { it.toJson().toString() } + "\n",
            Charsets.UTF_8
        )
    }

    private fun kindLabel(kind: MemoryKind): String = when (kind) {
        MemoryKind.EVENT -> "حدث"
        MemoryKind.FACT -> "حقيقة"
        MemoryKind.LESSON -> "درس"
        MemoryKind.SKILL -> "مهارة"
        MemoryKind.MISTAKE -> "خطأ سابق"
        MemoryKind.REFLECTION -> "تأمل"
        MemoryKind.TASK_SUCCESS -> "نجاح"
        MemoryKind.TASK_FAILURE -> "فشل"
    }

    companion object {
        const val MAX_ENTRIES = 6_000
        const val MAX_TEXT_CHARS = 4_000
    }
}

object AgentMemories {
    private val cache = mutableMapOf<String, AgentMemoryStore>()

    @Synchronized
    fun forAgent(context: Context, agentId: String): AgentMemoryStore {
        val id = SandboxPaths.sanitizeAgentId(agentId)
        return cache.getOrPut(id) { AgentMemoryStore(context.applicationContext, id) }
    }

    @Synchronized
    fun forAgent(memoryDir: File, agentId: String): AgentMemoryStore {
        val id = SandboxPaths.sanitizeAgentId(agentId)
        return cache.getOrPut("${memoryDir.absolutePath}:$id") {
            AgentMemoryStore(memoryDir, id)
        }
    }
}
