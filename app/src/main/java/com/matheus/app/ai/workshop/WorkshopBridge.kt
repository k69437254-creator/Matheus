package com.matheus.app.ai.workshop

import android.content.Context
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Item 10: Aram orders Matheux from the original (solo) chat to make
 * the workshop agents do something — e.g. «اذهب لورشة العمل الآن
 * واطلب منهم توليد صورة رياضية». Matheux must actually execute:
 * carry the order into the group workshop as leader, distribute it
 * over the ready agents, start real execution there, then return to
 * the original chat with confirmation, progress, result and evidence
 * plus a button opening the workshop/result. No long analysis, no
 * internal tokens like [section.workshop].
 *
 * The bridge record is persisted (task + status + result) keyed by a
 * hash of the normalized order, so reopening the app or repeating the
 * same order never runs the task twice.
 */
object WorkshopBridgeIntent {
    private val workshopMention = Regex(
        """(?i)(?:ورشة\s*(?:العمل|الوكلاء)?|المحادثة\s*الجماعية|المجموعة|الوكلاء|workshop|agents)"""
    )
    private val orderVerbs = Regex(
        """(?i)(?:اذهب|روح|انتقل|اطلب\s+منهم|اطلب\s+من\s+(?:الوكلاء|الجماعة|المجموعة|ورشة)|قل\s+لهم|كلّفهم|كلفهم|وزّع|وزع|اجعلهم|خلّيهم|خليهم|يولّدوا|يولدوا|ابنوا|أنشئوا|اصنعوا|ولّدوا|ينفّذوا|ينفذوا|يعملوا|يصنعوا|يبنوا|go\s+to|ask\s+them|tell\s+them|have\s+them)"""
    )

    /** The task to hand to the workshop, or null when not a bridge order. */
    fun detect(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if (!workshopMention.containsMatchIn(t)) return null
        val isOrder = orderVerbs.containsMatchIn(t) ||
            ExecutionIntent.isWorkRequest(t)
        if (!isOrder) return null
        // Questions about the workshop stay questions.
        if (Regex("""(?i)^\s*(?:ما|ماذا|كيف|أين|متى|هل|what|how|where)\b""")
                .containsMatchIn(t) && !orderVerbs.containsMatchIn(t)
        ) return null
        return extractTask(t)
    }

    /** Strip the routing wrapper, keep the actual task for the agents. */
    fun extractTask(text: String): String {
        var task = text.trim()
        val wrappers = listOf(
            Regex("""(?i)^\s*(?:اذهب|روح|انتقل)\s+(?:إلى\s+|الى\s+|ل)?(?:ورشة\s*(?:العمل|الوكلاء)?|المحادثة\s*الجماعية|المجموعة)\s*(?:الآن|الان)?\s*(?:و)?\s*"""),
            Regex("""(?i)^\s*(?:اطلب\s+منهم|اطلب\s+من\s+(?:الوكلاء|الجماعة|المجموعة|ورشة)|قل\s+لهم|كلّفهم|كلفهم|اجعلهم|خلّيهم|خليهم)\s+(?:أن\s+|ان\s+)?"""),
            Regex("""(?i)^\s*(?:في|داخل)\s+(?:ورشة\s*(?:العمل|الوكلاء)?|المجموعة)\s*[،:]?\s*"""),
            Regex("""(?i)^\s*go\s+to\s+(?:the\s+)?workshop\s*(?:now)?\s*(?:and\s+)?(?:ask\s+them\s+to\s+|tell\s+them\s+to\s+)?""")
        )
        wrappers.forEach { task = it.replace(task, "") }
        task = task.trim().trimStart('و', ' ', '،', ':')
        return task.ifBlank { text.trim() }.take(600)
    }

    fun taskKey(task: String): String {
        val normalized = task.lowercase().replace(Regex("""\s+"""), " ").trim()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }
}

data class BridgeRecord(
    val key: String,
    val task: String,
    val status: String, // running | done | failed
    val resultAr: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val finishedAtMs: Long = 0L
) {
    fun toJson(): String = JSONObject().apply {
        put("key", key); put("task", task); put("status", status)
        put("resultAr", resultAr); put("createdAtMs", createdAtMs)
        put("finishedAtMs", finishedAtMs)
    }.toString()

    companion object {
        fun fromJson(json: String): BridgeRecord? = runCatching {
            val o = JSONObject(json)
            BridgeRecord(
                key = o.optString("key"),
                task = o.optString("task"),
                status = o.optString("status", "done"),
                resultAr = o.optString("resultAr"),
                createdAtMs = o.optLong("createdAtMs"),
                finishedAtMs = o.optLong("finishedAtMs")
            ).takeIf { it.key.isNotBlank() && it.task.isNotBlank() }
        }.getOrNull()
    }
}

/** Persisted bridge records; the dedupe guard against re-running. */
class WorkshopBridgeStore(context: Context) {
    private val prefs = context.getSharedPreferences(
        "workshop_bridge", Context.MODE_PRIVATE
    )

    fun record(key: String): BridgeRecord? =
        prefs.getString("bridge_$key", null)?.let { BridgeRecord.fromJson(it) }

    fun save(record: BridgeRecord) {
        prefs.edit().putString("bridge_${record.key}", record.toJson()).apply()
    }

    /**
     * Claim a task for execution. Returns the existing record when the
     * same order is already running/finished (never run twice), or
     * null after recording a fresh running claim.
     */
    fun claim(task: String): BridgeRecord? {
        val key = WorkshopBridgeIntent.taskKey(task)
        record(key)?.let { existing ->
            // A stale running claim (>30 min, app was killed) may retry.
            val stale = existing.status == "running" &&
                System.currentTimeMillis() - existing.createdAtMs > 30 * 60_000L
            if (!stale) return existing
        }
        save(BridgeRecord(key = key, task = task, status = "running"))
        return null
    }
}

data class BridgeOutcome(
    val textAr: String,
    val executed: Boolean,
    val alreadyDone: Boolean = false
)

/**
 * Executes a bridge order for real: appends the leader's order to the
 * group workshop chat, runs the parallel executor over the ready
 * agents (tools/computers/files), appends the result there, persists
 * the record, and returns confirmation + evidence for the solo chat.
 * Blocking — call on Dispatchers.IO.
 */
object WorkshopBridge {
    const val WORKSHOP_ID = "main-workshop"

    fun execute(
        context: Context,
        vault: ApiKeyVault,
        settings: MatheuxSettingsStore,
        rawOrder: String,
        onProgress: (String) -> Unit = {}
    ): BridgeOutcome {
        val task = WorkshopBridgeIntent.detect(rawOrder) ?: rawOrder.trim()
        val store = WorkshopBridgeStore(context)
        store.claim(task)?.let { existing ->
            return BridgeOutcome(
                textAr = if (existing.status == "running") {
                    "هذا الأمر نفسه قيد التنفيذ في الورشة الآن؛ لن أكرره. " +
                        "افتح الورشة لمتابعة التقدم الحي."
                } else {
                    "نُفّذ هذا الأمر في الورشة من قبل ولن أكرره.\n" +
                        existing.resultAr.ifBlank { "النتيجة محفوظة في محادثة الورشة." }
                },
                executed = false,
                alreadyDone = true
            )
        }
        val key = WorkshopBridgeIntent.taskKey(task)
        val availability = workshopAvailability(context, vault, settings)
        val ready = availability.filter { it.ready }.map { it.agent }
        val repository = WorkshopRepository(context)
        val history = repository.load(WORKSHOP_ID)
        val leader = ready.firstOrNull { it.isLeader } ?: ready.firstOrNull()
        val orderMessage = WorkshopMessage(
            authorId = leader?.id ?: "system",
            text = "🎯 أمر آرام من محادثته الأصلية، وأنا أوزّعه عليكم الآن " +
                "للتنفيذ الحقيقي لا للنقاش: $task"
        )
        repository.save(WORKSHOP_ID, history + orderMessage)
        onProgress("وصل الأمر إلى الورشة؛ يوزّع ماثيوكس المهمة على الوكلاء…")

        if (ready.isEmpty()) {
            val result = "تعذّر التنفيذ في الورشة: لا وكيل بمفتاح محفوظ بعد. " +
                "أضف مفتاح مزود من الإعدادات وسأعيد الأمر فوراً؛ لم يُختلق أي تنفيذ."
            store.save(
                BridgeRecord(key, task, "failed", result,
                    finishedAtMs = System.currentTimeMillis())
            )
            repository.save(
                WORKSHOP_ID,
                history + orderMessage + WorkshopMessage(
                    authorId = "system", text = result
                )
            )
            return BridgeOutcome(result, executed = false)
        }

        val plan = ExecutionPlanner.fromLines(
            task.take(80), ExecutionIntent.planLines(task)
        ).assigned(ready)
        val report = runCatching {
            kotlinx.coroutines.runBlocking {
                parallelWorkshopExecutor(context, vault, settings, ready)
                    .execute(plan, WORKSHOP_ID, onEvent = onProgress)
            }
        }
        val outcome = report.fold(
            { execution ->
                val evidence = execution.results.joinToString("\n") { r ->
                    "${if (r.ok) "✅" else "❌"} ${r.step.description}\n" +
                        r.output.take(700)
                }
                "✅ نُفّذ أمرك في ورشة الوكلاء بقيادة " +
                    "${leader?.arabicName ?: "ماثيوكس"}: " +
                    "${execution.succeeded}/${execution.results.size} مهام نجحت.\n" +
                    "الدليل من التنفيذ الحقيقي:\n$evidence"
            },
            { error ->
                "تعذّر إكمال التنفيذ في الورشة: " +
                    (error.message ?: error.javaClass.simpleName) +
                    " — التفاصيل في محادثة الورشة، ولم يُدَّعَ نجاح."
            }
        )
        val ok = report.isSuccess &&
            report.getOrNull()?.let { it.succeeded > 0 } == true
        store.save(
            BridgeRecord(
                key, task, if (ok) "done" else "failed", outcome,
                finishedAtMs = System.currentTimeMillis()
            )
        )
        repository.save(
            WORKSHOP_ID,
            repository.load(WORKSHOP_ID) + WorkshopMessage(
                authorId = leader?.id ?: "system", text = outcome
            )
        )
        return BridgeOutcome(outcome, executed = ok)
    }
}
