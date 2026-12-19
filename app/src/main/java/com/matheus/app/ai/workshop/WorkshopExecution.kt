package com.matheus.app.ai.workshop

import android.content.Context
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.MatheuxCommand
import com.matheus.app.ai.MatheuxCommandParser
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.ProviderConfig
import com.matheus.app.ai.internet.InternetCommandParser
import com.matheus.app.ai.internet.InternetIntent
import java.io.File

/** Binds workshop agents to their real provider/model/key from settings. */
class ProviderWorkshopRunner(
    private val client: AiProviderClient,
    private val settings: MatheuxSettingsStore,
    private val modelOverrides: Map<String, String> = emptyMap()
) : WorkshopAgentRunner {
    override fun reply(agent: AgentPersona, system: String, prompt: String): Result<String> {
        val config = ProviderConfig(
            provider = agent.provider,
            model = modelOverrides[agent.id] ?: settings.model(agent.provider),
            keyId = settings.keyId(agent.provider)
        )
        // complete() fails with missingKeyMessage when no key is saved;
        // the engine records that as a system note instead of a fake reply.
        return client.complete(config, system, prompt)
    }
}

data class PlanStep(
    val description: String,
    /** Real local command when the step maps to one. */
    val command: MatheuxCommand? = null,
    /** Real internet intent when the step maps to one. */
    val internetIntent: InternetIntent? = null
) {
    val executable: Boolean get() = command != null || internetIntent != null
}

data class WorkshopExecutionPlan(
    val title: String,
    val steps: List<PlanStep>,
    val sourceMessageIds: List<String> = emptyList()
) {
    fun render(): String = buildString {
        appendLine("خطة التنفيذ: $title")
        steps.forEachIndexed { index, step ->
            appendLine("${index + 1}. ${step.description}" +
                if (step.executable) " [قابلة للتنفيذ بأدوات Matheux]" else " [تحتاج تأكيد/توضيح]")
        }
    }.trimEnd()
}

/**
 * Turns a discussion conclusion (or an explicit user order) into a plan whose
 * steps map to real Matheux commands / internet intents. Steps that map to
 * nothing real stay marked non-executable instead of being faked.
 */
object ExecutionPlanner {
    fun fromLines(title: String, lines: List<String>,
                  sourceMessageIds: List<String> = emptyList()): WorkshopExecutionPlan {
        val steps = lines.map { it.trim() }.filter(String::isNotBlank).take(12).map { line ->
            val clean = line.removePrefix("-").removePrefix("•")
                .replace(Regex("""^\d+[.)]\s*"""), "").trim()
            PlanStep(
                description = clean,
                command = MatheuxCommandParser.parse(clean),
                internetIntent = if (MatheuxCommandParser.parse(clean) == null)
                    InternetCommandParser.parse(clean) else null
            )
        }
        return WorkshopExecutionPlan(title, steps, sourceMessageIds)
    }

    /** Extract numbered/bulleted action lines from the last agent messages. */
    fun fromDiscussion(title: String, messages: List<WorkshopMessage>): WorkshopExecutionPlan {
        val lines = messages.filter { it.agent != null }.takeLast(4)
            .flatMap { it.text.lineSequence() }
            .map(String::trim)
            .filter { line ->
                Regex("""^(\d+[.)]|[-•])\s+""").containsMatchIn(line) && line.length in 8..240
            }
            .distinct()
        return fromLines(title, lines, messages.map { it.id })
    }
}

data class PlanStepResult(val step: PlanStep, val ok: Boolean, val output: String)
data class PlanExecutionReport(
    val plan: WorkshopExecutionPlan,
    val results: List<PlanStepResult>,
    val task: com.matheus.app.ai.MatheuxTask
) {
    val succeeded: Int get() = results.count { it.ok }
    fun render(): String = buildString {
        appendLine(plan.render())
        appendLine()
        appendLine("تقرير التنفيذ الحقيقي ($succeeded/${results.size} نجحت):")
        results.forEachIndexed { index, result ->
            appendLine("${index + 1}. ${if (result.ok) "✅" else "❌"} ${result.step.description}")
            appendLine(result.output.take(2_000))
        }
    }.trimEnd()
}

/**
 * Executes a plan through executors supplied by the UI (the real
 * executeCommand / InternetAgentRunner), pinning the ordered task first and
 * reporting only outputs that actually came back.
 */
class WorkshopPlanExecutor(
    private val executeCommand: (MatheuxCommand) -> Result<String>,
    private val executeInternet: (InternetIntent) -> Result<String>
) {
    fun execute(plan: WorkshopExecutionPlan, conversationId: String,
                saveTask: (com.matheus.app.ai.MatheuxTask) -> com.matheus.app.ai.MatheuxTask = { it },
                shouldStop: () -> Boolean = { false }): PlanExecutionReport {
        var task = saveTask(com.matheus.app.ai.MatheuxTask(
            conversationId = conversationId, status = "running",
            query = plan.title, pinned = true))
        val results = mutableListOf<PlanStepResult>()
        for (step in plan.steps) {
            if (shouldStop()) {
                results += PlanStepResult(step, false, "أوقفه المستخدم قبل تنفيذ هذه الخطوة.")
                continue
            }
            val outcome: Result<String> = when {
                step.command != null -> runCatching { executeCommand(step.command) }
                    .getOrElse { Result.failure(it) }
                step.internetIntent != null -> runCatching { executeInternet(step.internetIntent) }
                    .getOrElse { Result.failure(it) }
                else -> Result.failure(IllegalStateException(
                    "لا أداة حقيقية تطابق هذه الخطوة؛ تحتاج توضيحاً أو أمراً صريحاً."))
            }
            results += PlanStepResult(step, outcome.isSuccess,
                outcome.getOrElse { it.message ?: it.javaClass.simpleName })
        }
        val summary = "${results.count { it.ok }}/${results.size} خطوات نجحت"
        task = saveTask(task.copy(
            status = if (results.all { it.ok }) "succeeded" else "partial",
            resultSummary = summary))
        return PlanExecutionReport(plan, results, task)
    }
}

/** File-backed workshop conversation storage under filesDir/matheux/workshop. */
class WorkshopRepository(context: Context, private val maxConversations: Int = 30) {
    private val directory = File(context.filesDir, "matheux/workshop").apply { mkdirs() }

    fun save(id: String, messages: List<WorkshopMessage>) {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        val target = File(directory, "$id.json")
        val temp = File.createTempFile(".$id-", ".tmp", directory)
        try {
            temp.writeText(WorkshopCodec.encode(messages), Charsets.UTF_8)
            java.nio.file.Files.move(temp.toPath(), target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
        directory.listFiles { file -> file.extension == "json" }.orEmpty()
            .sortedByDescending { it.lastModified() }.drop(maxConversations)
            .forEach { it.delete() }
    }

    fun load(id: String): List<WorkshopMessage> {
        val file = File(directory, "$id.json")
        if (!file.isFile || file.length() > 16L * 1024 * 1024) return emptyList()
        return WorkshopCodec.decode(runCatching { file.readText(Charsets.UTF_8) }.getOrDefault(""))
    }

    fun listIds(): List<String> = directory.listFiles { file -> file.extension == "json" }
        .orEmpty().sortedByDescending { it.lastModified() }.map { it.nameWithoutExtension }

    fun delete(id: String) { File(directory, "$id.json").delete() }
}
