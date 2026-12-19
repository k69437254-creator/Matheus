package com.matheus.app.ai.workshop

import android.content.Context
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxCommand
import com.matheus.app.ai.MatheuxCommandParser
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.ProviderConfig
import com.matheus.app.ai.internet.InternetAgentRunner
import com.matheus.app.ai.internet.InternetCommandParser
import com.matheus.app.ai.internet.InternetIntent
import com.matheus.app.ai.internet.InternetScope
import java.io.File

/**
 * Binds workshop agents to their real provider/model/key from settings.
 * When [context] is supplied, each agent's recalled memory is injected into
 * its system prompt (the profile prompt is added by WorkshopEngine /
 * ProjectExecutor); without it behaviour is exactly as before.
 */
class ProviderWorkshopRunner(
    private val client: AiProviderClient,
    private val settings: MatheuxSettingsStore,
    private val modelOverrides: Map<String, String> = emptyMap(),
    private val context: Context? = null
) : WorkshopAgentRunner {
    override fun reply(agent: AgentPersona, system: String, prompt: String): Result<String> {
        val config = ProviderConfig(
            provider = agent.provider,
            model = modelOverrides[agent.id] ?: settings.model(agent.provider),
            keyId = settings.keyId(agent.provider)
        )
        val memory = AgentBridge.recallContext(context, agent.id, prompt.take(300))
        val enrichedSystem = if (memory.isBlank()) system
            else "$system\nمن ذاكرتك السابقة (دروس ونتائج):\n$memory"
        // complete() fails with missingKeyMessage when no key is saved;
        // the engine records that as a system note instead of a fake reply.
        return client.complete(config, enrichedSystem, prompt)
    }
}

/**
 * Prompt enrichment for WorkshopEngine: saved profile + recalled memory per
 * agent. UI wiring is one argument:
 * WorkshopEngine(runner, limits, shouldStop, WorkshopPromptEnrichment.enricher(context))
 */
object WorkshopPromptEnrichment {
    fun enricher(context: Context?): (AgentPersona) -> String = { agent ->
        buildString {
            AgentBridge.profilePrompt(agent.id).takeIf(String::isNotBlank)?.let { appendLine(it) }
            AgentBridge.recallContext(context, agent.id, agent.specialty)
                .takeIf(String::isNotBlank)?.let {
                    appendLine("من ذاكرتك السابقة (دروس ونتائج):")
                    appendLine(it)
                }
        }.trimEnd()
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

/**
 * Parallel plan execution: with two or more keyed agents the plan becomes a
 * shared project (WorkshopProjects) — decomposed, distributed by specialty
 * and executed concurrently, each agent with its computer, internet and
 * GitHub tools, peer review and a merged report. With no keyed agents it
 * reports that honestly instead of fabricating step results; the existing
 * sequential [WorkshopPlanExecutor] remains for single-command plans.
 */
class ParallelWorkshopExecutor(
    private val context: Context,
    private val runner: WorkshopAgentRunner,
    private val agents: List<AgentPersona>,
    private val gate: PermissionGate = PermissionGate.shared,
    private val github: GitHubClient? = null,
    private val internetTool: (suspend (agentId: String, query: String) -> String)? = null,
    private val store: ProjectStore = ProjectStore(context),
    private val limits: ProjectLimits = ProjectLimits()
) {
    @Volatile
    private var active: ProjectExecutor? = null

    fun stop() {
        active?.stop()
        gate.denyAll()
    }

    suspend fun execute(
        plan: WorkshopExecutionPlan,
        conversationId: String,
        saveTask: (com.matheus.app.ai.MatheuxTask) -> com.matheus.app.ai.MatheuxTask = { it },
        shouldStop: () -> Boolean = { false },
        onEvent: (String) -> Unit = {}
    ): PlanExecutionReport {
        var task = saveTask(
            com.matheus.app.ai.MatheuxTask(
                conversationId = conversationId, status = "running",
                query = plan.title, pinned = true
            )
        )
        if (agents.isEmpty()) {
            val results = plan.steps.map { step ->
                PlanStepResult(
                    step, false,
                    "لا وكيل بمفتاح محفوظ؛ أضف مفاتيح المزودين من الإعدادات. لم يُنفَّذ شيء ولم تُختلق نتائج."
                )
            }
            task = saveTask(task.copy(status = "partial", resultSummary = "لا وكلاء متاحين"))
            return PlanExecutionReport(plan, results, task)
        }
        val goal = buildString {
            appendLine(plan.title)
            plan.steps.forEach { step -> appendLine("- ${step.description}") }
        }.trimEnd()
        val executor = ProjectExecutor(
            context = context,
            store = store,
            runner = runner,
            agents = agents,
            gate = gate,
            github = github,
            internetTool = internetTool,
            limits = limits
        )
        active = executor
        if (shouldStop()) executor.stop()
        val report = try {
            executor.planAndRun(goal, plan.title, coordinator = agents.first(), onEvent = onEvent)
        } finally {
            active = null
        }
        val results = report.tasks.map { projectTask ->
            PlanStepResult(
                step = PlanStep(
                    description = projectTask.title +
                        (projectTask.assigneeAgentId?.let { " (@${WorkshopAgents.byId(it)?.handle ?: it})" } ?: "")
                ),
                ok = projectTask.status == ProjectTaskStatus.DONE,
                output = listOfNotNull(
                    projectTask.result,
                    projectTask.reviewNote?.let { "المراجعة: $it" }
                ).joinToString("\n").ifBlank { "الحالة: ${projectTask.status}" }
            )
        }
        val summary = "${report.succeeded}/${report.tasks.size} مهام اكتملت بالتوازي" +
            (report.reportPath?.let { "؛ التقرير: $it" } ?: "")
        task = saveTask(
            task.copy(
                status = if (report.tasks.isNotEmpty() &&
                    report.tasks.all { it.status == ProjectTaskStatus.DONE }
                ) "succeeded" else "partial",
                resultSummary = summary
            )
        )
        return PlanExecutionReport(plan, results, task)
    }
}

/**
 * Real internet tool for the project tool loop: each agent searches through
 * the existing InternetAgentRunner bound to its own provider/model/key.
 */
fun workshopInternetTool(
    context: Context,
    vault: ApiKeyVault,
    settings: MatheuxSettingsStore
): suspend (agentId: String, query: String) -> String = { agentId, query ->
    val agent = WorkshopAgents.byId(agentId)
    if (agent == null) {
        "وكيل غير معروف: $agentId"
    } else {
        val config = ProviderConfig(
            provider = agent.provider,
            model = settings.model(agent.provider),
            keyId = settings.keyId(agent.provider)
        )
        val downloadDir = File(context.filesDir, "matheux/workshop-downloads").apply { mkdirs() }
        runCatching {
            InternetAgentRunner(AiProviderClient(vault), config, downloadDir, scope = InternetScope())
                .runIntent(InternetIntent.Search(query))
                .render()
                .take(6_000)
        }.getOrElse { error ->
            "تعذّر البحث في الإنترنت: ${error.message ?: error.javaClass.simpleName}"
        }
    }
}

/**
 * One-call wiring for the UI: parallel executor with memory-enriched runner,
 * GitHub client from the encrypted token vault, and the internet tool.
 * [agents] should be the keyed (ready) agents from workshopAvailability.
 */
fun parallelWorkshopExecutor(
    context: Context,
    vault: ApiKeyVault,
    settings: MatheuxSettingsStore,
    agents: List<AgentPersona>,
    gate: PermissionGate = PermissionGate.shared
): ParallelWorkshopExecutor = ParallelWorkshopExecutor(
    context = context,
    runner = ProviderWorkshopRunner(AiProviderClient(vault), settings, context = context),
    agents = agents,
    gate = gate,
    github = GitHubClient.fromVault(GitHubTokenVault(context), gate),
    internetTool = workshopInternetTool(context, vault, settings)
)
