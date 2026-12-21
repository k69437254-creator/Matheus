package com.matheus.app.ai.workshop

import android.content.Context
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxCommand
import com.matheus.app.ai.MatheuxCommandParser
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.ProviderConfig
import com.matheus.app.ai.computer.AgentActivityBus
import com.matheus.app.ai.computer.AgentComputers
import com.matheus.app.ai.computer.AgentPhase
import com.matheus.app.ai.computer.ComputerEventKind
import com.matheus.app.ai.computer.EventStatus
import com.matheus.app.ai.computer.RemoteComputerStore
import com.matheus.app.ai.internet.InternetAgentRunner
import com.matheus.app.ai.internet.InternetCommandParser
import com.matheus.app.ai.internet.InternetIntent
import com.matheus.app.ai.internet.InternetScope
import com.matheus.app.ai.internet.InternetToolCall
import java.io.File
import java.util.Calendar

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
        val memory = AgentBridge.recallContext(context, agent.id, prompt.take(300))
        val enrichedSystem = if (memory.isBlank()) system
            else "$system\nمن ذاكرتك السابقة (دروس ونتائج):\n$memory"
        // Key sharing (batch item 2): agents without their own key
        // borrow a saved key fairly through the shared scheduler —
        // identity/personality stay the agent's own; only the
        // provider/model/key under the hood may be a teammate's.
        val pooled = context?.let {
            runCatching { KeyPoolStore(it).all() }.getOrDefault(emptyList())
        } ?: emptyList()
        val slots = KeyPoolSlots.slots(
            pooled = pooled,
            primaryKeyIds = com.matheus.app.ai.AiProvider.values()
                .associateWith { settings.keyId(it) },
            hasKey = { provider, keyId ->
                client.hasKey(ProviderConfig(provider, settings.model(provider), keyId))
            },
            modelFor = { provider ->
                if (provider == agent.provider)
                    modelOverrides[agent.id] ?: settings.model(provider)
                else settings.model(provider)
            },
            ownerFor = { provider ->
                WorkshopAgents.all.firstOrNull { it.provider == provider }?.id
            }
        )
        if (slots.isEmpty()) {
            return client.complete(
                ProviderConfig(
                    agent.provider,
                    modelOverrides[agent.id] ?: settings.model(agent.provider),
                    settings.keyId(agent.provider)
                ), enrichedSystem, prompt
            )
        }
        sharedScheduler.updateSlots(slots)
        // Fair rotation + automatic failover: a key that hits its
        // limit/credit is cooled down and the next pooled/shared key
        // takes over in the same reply (bounded attempts).
        var lastFailure: Result<String>? = null
        repeat(3) {
            val decision = sharedScheduler.acquire(
                KeyShareRequest(
                    agentId = agent.id,
                    priority = if (agent.isLeader) KeySharePriority.LEADER
                        else KeySharePriority.NORMAL,
                    ownProvider = agent.provider,
                    preferredProvider = agent.provider
                )
            )
            val lease = decision.lease ?: return lastFailure ?: Result.failure(
                IllegalStateException(decision.reasonArabic)
            )
            try {
                val result = client.complete(
                    ProviderConfig(lease.provider, lease.model, lease.keyId),
                    enrichedSystem, prompt
                )
                val text = result.getOrNull()
                sharedScheduler.recordUsage(
                    lease, ((text?.length ?: 0) / 4).toLong().coerceAtLeast(1),
                    success = result.isSuccess
                )
                if (result.isSuccess) return result
                lastFailure = result
                val errorText = result.exceptionOrNull()?.message.orEmpty()
                val exhausted = errorText.contains("429") ||
                    errorText.contains("حد المعدل") ||
                    errorText.contains("rate", ignoreCase = true) ||
                    errorText.contains("رصيد") ||
                    errorText.contains("credit", ignoreCase = true) ||
                    errorText.contains("quota", ignoreCase = true)
                if (exhausted) {
                    sharedScheduler.recordRateLimit(lease.provider, lease.keyId)
                } else {
                    return result
                }
            } finally {
                sharedScheduler.release(lease)
            }
        }
        return lastFailure ?: Result.failure(
            IllegalStateException("كل المفاتيح المتوفرة بلغت حدها مؤقتاً")
        )
    }

    companion object {
        /** One fair scheduler for the whole workshop process. */
        val sharedScheduler = KeyShareScheduler(emptyList())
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
    val internetIntent: InternetIntent? = null,
    /** Agent responsible for this step (assigned by the leader). */
    val ownerAgentId: String? = null,
    /** 0-based indices of steps that must finish before this one. */
    val dependsOn: List<Int> = emptyList(),
    /** Honest risk note for this step, shown on the plan image. */
    val risk: String = "",
    /** How completion of this step is verified. */
    val verification: String = ""
) {
    val executable: Boolean get() = command != null || internetIntent != null
    val owner: AgentPersona? get() = ownerAgentId?.let { WorkshopAgents.byId(it) }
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
                (step.owner?.let { " — المسؤول: ${it.arabicName}" } ?: "") +
                if (step.executable) " [قابلة للتنفيذ بأدوات Matheux]" else " [تحتاج تأكيد/توضيح]")
            if (step.dependsOn.isNotEmpty()) {
                appendLine("   يعتمد على: " + step.dependsOn.joinToString("، ") { "${it + 1}" })
            }
            if (step.risk.isNotBlank()) appendLine("   المخاطر: ${step.risk}")
            if (step.verification.isNotBlank()) appendLine("   التحقق: ${step.verification}")
        }
    }.trimEnd()

    /**
     * Leader assignment: distribute steps over the ready agents (leader
     * first), derive honest risk/verification notes from the real tool
     * each step maps to, and mark sequential dependencies where a step
     * explicitly builds on the previous one. Returns a new plan; the
     * original discussion plan is untouched.
     */
    fun assigned(readyAgents: List<AgentPersona>): WorkshopExecutionPlan {
        if (steps.isEmpty()) return this
        val pool = readyAgents.ifEmpty { listOfNotNull(WorkshopAgents.byId("gemini")) }
        val assignedSteps = steps.mapIndexed { index, step ->
            val owner = pool[index % pool.size]
            val sequential = index > 0 && listOf("بعد", "ثم", "بناءً", "بناء على", "نتيجة")
                .any { step.description.contains(it) }
            step.copy(
                ownerAgentId = step.ownerAgentId ?: owner.id,
                dependsOn = if (step.dependsOn.isNotEmpty()) step.dependsOn
                    else if (sequential) listOf(index - 1) else emptyList(),
                risk = step.risk.ifBlank {
                    when {
                        step.internetIntent != null ->
                            "طلبات شبكة حقيقية بحدود معدل وحجم؛ لا تجاوز لتسجيل دخول أو CAPTCHA"
                        step.command != null ->
                            "تنفيذ محلي بأدوات Matheus داخل نطاق الاختبار المصرّح فقط"
                        else -> "لا أداة حقيقية مطابقة بعد؛ تحتاج توضيحاً قبل التنفيذ"
                    }
                },
                verification = step.verification.ifBlank {
                    when {
                        step.executable -> "مخرجات الأداة الفعلية تُعرض في تقرير التنفيذ"
                        else -> "تأكيد آرام أو إعادة صياغة بأمر صريح"
                    }
                }
            )
        }
        return copy(steps = assignedSteps)
    }

    /** The leader who draws/orders the plan: Matheux when ready, else first ready. */
    fun leader(readyAgents: List<AgentPersona>): AgentPersona? =
        readyAgents.firstOrNull { it.id == "gemini" } ?: readyAgents.firstOrNull()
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
    private val internetTools: (suspend (agentId: String, tool: String, args: Map<String, String>) -> String)? = null,
    private val sshTool: (suspend (agentId: String, command: String) -> String)? = null,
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
            plan.steps.forEach { step ->
                appendLine("- ${step.description}" +
                    (step.owner?.let { " (المسؤول: ${it.arabicName} @${it.handle})" } ?: ""))
            }
        }.trimEnd()
        val executor = ProjectExecutor(
            context = context,
            store = store,
            runner = runner,
            agents = agents,
            gate = gate,
            github = github,
            internetTool = internetTool,
            limits = limits,
            internetTools = internetTools,
            sshTool = sshTool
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
    internetTool = workshopInternetTool(context, vault, settings),
    internetTools = workshopInternetTools(context, vault, settings),
    sshTool = workshopSshTool(context)
)

/**
 * Full internet toolset for the project loop, through the existing internet
 * engine (same scope/barrier rules: no login/CAPTCHA/paywall bypass).
 * Downloads land in the agent's own computer workspace/downloads (never
 * executed). Every call publishes a real WEB/DOWNLOAD activity event with
 * its URL so the live computer screen shows what the agent is browsing,
 * and observations carry their sources.
 */
fun workshopInternetTools(
    context: Context,
    vault: ApiKeyVault,
    settings: MatheuxSettingsStore
): suspend (agentId: String, tool: String, args: Map<String, String>) -> String =
    { agentId, tool, args ->
        val agent = WorkshopAgents.byId(agentId)
        if (agent == null) {
            "وكيل غير معروف: $agentId"
        } else {
            val engineTool = when (tool) {
                "web_search" -> "web_search"
                "web_open" -> "open_url"
                "web_inspect" -> "inspect_site"
                "web_download" -> "download_file"
                "web_apis" -> "extract_apis"
                "web_openapi" -> "openapi"
                else -> null
            }
            if (engineTool == null) {
                "أداة ويب غير معروفة: $tool"
            } else {
                val config = ProviderConfig(
                    provider = agent.provider,
                    model = settings.model(agent.provider),
                    keyId = settings.keyId(agent.provider)
                )
                val computer = AgentComputers.forAgent(context, agentId)
                val downloadDir = File(computer.workspaceDir(), "downloads").apply { mkdirs() }
                val url = args["url"]
                val query = args["query"]
                AgentActivityBus.publish(
                    agentId,
                    if (tool == "web_download") ComputerEventKind.DOWNLOAD
                    else ComputerEventKind.WEB,
                    when {
                        query != null -> "يبحث في الإنترنت: ${query.take(140)}"
                        url != null -> "$tool: ${url.take(160)}"
                        else -> tool
                    },
                    EventStatus.RUNNING,
                    phase = AgentPhase.EXECUTING, tool = tool, url = url
                )
                val observation = runCatching {
                    InternetAgentRunner(
                        AiProviderClient(vault), config, downloadDir, scope = InternetScope()
                    ).tools().execute(InternetToolCall(engineTool, args))
                }.getOrElse { error ->
                    AgentActivityBus.publish(
                        agentId, ComputerEventKind.ERROR,
                        "فشلت أداة $tool: ${error.message ?: error.javaClass.simpleName}",
                        EventStatus.FAILED,
                        phase = AgentPhase.EXECUTING, tool = tool, url = url
                    )
                    null
                }
                if (observation == null) {
                    "تعذّرت أداة $tool؛ لم تُختلق نتائج."
                } else {
                    val source = observation.sources.firstOrNull() ?: url
                    AgentActivityBus.publish(
                        agentId,
                        if (tool == "web_download") ComputerEventKind.DOWNLOAD
                        else ComputerEventKind.WEB,
                        observation.text.lineSequence().firstOrNull().orEmpty().take(180),
                        if (observation.ok) EventStatus.DONE else EventStatus.FAILED,
                        phase = AgentPhase.EXECUTING, tool = tool, url = source,
                        filePath = if (tool == "web_download" && observation.ok) {
                            computer.recentFiles(1).firstOrNull()?.relPath
                        } else null
                    )
                    buildString {
                        append(observation.text.take(6_000))
                        if (observation.sources.isNotEmpty()) {
                            appendLine()
                            appendLine("المصادر:")
                            observation.sources.distinct().forEach { appendLine("- $it") }
                        }
                        if (observation.barrier != null) {
                            appendLine("توقف عند حاجز (${observation.barrier}) لا يجوز تجاوزه؛ اشرح لآرام ما يحتاجه.")
                        }
                    }.trimEnd()
                }
            }
        }
    }

/**
 * SSH tool for the project loop: runs on Aram's configured remote computer
 * through the existing store (host-key pinning + command guard intact).
 * Permission is requested by ProjectExecutor before this is ever invoked.
 */
fun workshopSshTool(
    context: Context
): suspend (agentId: String, command: String) -> String = { agentId, command ->
    val store = RemoteComputerStore(context.applicationContext)
    if (!store.hasConfig()) {
        "لا كمبيوتر بعيد SSH مُعدّ في الإعدادات؛ لم يُنفَّذ شيء."
    } else {
        val result = store.runRemote(command, agentId = agentId)
        buildString {
            appendLine("SSH exitCode=${result.exitCode} timedOut=${result.timedOut}")
            result.blockedReason?.let { appendLine("حُظر الأمر: $it") }
            append(result.output.take(8_000))
        }.trimEnd()
    }
}

// =====================================================================
//  الحديث/النقاش التلقائي الذكي (طبقة مستقلة قابلة للاستدعاء من الواجهة)
// =====================================================================

/**
 * Why agents would talk on their own. Only meaningful triggers exist —
 * there is deliberately no "random chatter" trigger.
 */
enum class AutonomyTrigger(val labelAr: String, val priority: Int) {
    TASK_FAILED("فشلت مهمة وتحتاج تشخيصاً جماعياً", 3),
    TASK_COMPLETED("اكتملت مهمة وتستحق مراجعة/خطوة تالية", 2),
    NEW_FINDING("ظهرت نتيجة/اكتشاف جديد", 2),
    PROJECT_MILESTONE("بلغ مشروع مرحلة مهمة", 2),
    REPEATED_ERROR("تكرر خطأ ويحتاج درساً مشتركاً", 3),
    IDLE_REVIEW("خمول طويل: مراجعة الدروس والمهام المفتوحة", 1),
    SCHEDULED_CHECKIN("فحص دوري مجدول", 1)
}

/**
 * User-controlled autonomy limits. Disabled by default: nothing changes
 * for Aram until he explicitly enables it (from the computer screen).
 */
data class AutonomySettings(
    val enabled: Boolean = false,
    /** Minimum gap between two autonomous discussions. */
    val minIntervalMs: Long = 45 * 60_000L,
    val maxRoundsPerDiscussion: Int = 2,
    val maxDiscussionsPerDay: Int = 4,
    /** Daily cost proxy: total generated characters. */
    val maxCharsPerDay: Int = 40_000,
    val maxParticipants: Int = 4,
    /** Don't start while Aram is actively chatting (unless high priority). */
    val userQuietMs: Long = 5 * 60_000L,
    /** Idle-review trigger needs this much workshop inactivity. */
    val idleTriggerMs: Long = 3 * 60 * 60_000L
) {
    init {
        require(minIntervalMs >= 60_000)
        require(maxRoundsPerDiscussion in 1..3)
        require(maxDiscussionsPerDay in 1..24)
        require(maxCharsPerDay >= 2_000)
        require(maxParticipants in 2..11)
    }
}

/** Persisted counters/state for the autonomy gate (pure data). */
data class AutonomyState(
    val lastDiscussionAtMs: Long = 0L,
    val discussionsToday: Int = 0,
    val charsToday: Int = 0,
    /** yyyyMMdd local day the counters belong to; 0 = never. */
    val dayKey: Int = 0,
    val lastUserActivityAtMs: Long = 0L,
    val lastWorkshopActivityAtMs: Long = 0L,
    /** A sensitive task is running: autonomous talk must not interrupt. */
    val sensitiveTaskActive: Boolean = false,
    /** User pressed stop: blocks until explicitly re-enabled. */
    val stoppedByUser: Boolean = false
)

data class AutonomyDecision(
    val allowed: Boolean,
    val reasonAr: String,
    val participants: List<AgentPersona> = emptyList(),
    val rounds: Int = 0,
    val charBudget: Int = 0
)

/**
 * Pure gate for autonomous discussion: every limit Aram asked for in one
 * testable place. Only key-ready agents participate; sensitive work, user
 * activity, spacing, round and daily cost caps all block with a reason.
 */
object AutonomyGate {
    fun dayKey(nowMs: Long): Int {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        return cal.get(Calendar.YEAR) * 10_000 +
            (cal.get(Calendar.MONTH) + 1) * 100 + cal.get(Calendar.DAY_OF_MONTH)
    }

    /** Counters reset when the local day rolls over. */
    fun normalized(state: AutonomyState, nowMs: Long): AutonomyState =
        if (state.dayKey == dayKey(nowMs)) state
        else state.copy(discussionsToday = 0, charsToday = 0, dayKey = dayKey(nowMs))

    fun decide(
        settings: AutonomySettings,
        state: AutonomyState,
        trigger: AutonomyTrigger,
        keyedAgents: List<AgentPersona>,
        nowMs: Long
    ): AutonomyDecision {
        val today = normalized(state, nowMs)
        fun deny(reason: String) = AutonomyDecision(false, reason)
        if (!settings.enabled) return deny("الحديث التلقائي معطّل من آرام.")
        if (today.stoppedByUser) return deny("أوقف آرام الحديث التلقائي؛ لن يبدأ حتى يعيد تفعيله.")
        if (today.sensitiveTaskActive) {
            return deny("مهمة حساسة جارية؛ لا مقاطعة بحديث تلقائي.")
        }
        val participants = keyedAgents.distinctBy { it.id }.take(settings.maxParticipants)
        if (participants.size < 2) {
            return deny("النقاش التلقائي يحتاج وكيلين على الأقل بمفاتيح محفوظة (الجاهز: ${participants.size}).")
        }
        if (today.discussionsToday >= settings.maxDiscussionsPerDay) {
            return deny("بلغ حد النقاشات التلقائية اليومي (${settings.maxDiscussionsPerDay}).")
        }
        val remainingChars = settings.maxCharsPerDay - today.charsToday
        if (remainingChars < 2_000) {
            return deny("بلغ حد كلفة الحديث التلقائي اليومي (${settings.maxCharsPerDay} حرفاً).")
        }
        val sinceLast = nowMs - today.lastDiscussionAtMs
        if (today.lastDiscussionAtMs > 0 && sinceLast < settings.minIntervalMs) {
            return deny("تباعد زمني: آخر نقاش تلقائي قبل ${sinceLast / 60_000} دقيقة؛ الحد ${settings.minIntervalMs / 60_000} دقيقة.")
        }
        // Don't talk over Aram while he's actively using the workshop,
        // except for high-priority triggers (failure/repeated error).
        val sinceUser = nowMs - today.lastUserActivityAtMs
        if (today.lastUserActivityAtMs > 0 && sinceUser < settings.userQuietMs &&
            trigger.priority < 3
        ) {
            return deny("آرام نشط الآن في الورشة؛ يُؤجَّل الحديث التلقائي حتى يهدأ.")
        }
        if (trigger == AutonomyTrigger.IDLE_REVIEW &&
            today.lastWorkshopActivityAtMs > 0 &&
            nowMs - today.lastWorkshopActivityAtMs < settings.idleTriggerMs
        ) {
            return deny("الورشة ليست خاملة بما يكفي لمراجعة تلقائية بعد.")
        }
        return AutonomyDecision(
            allowed = true,
            reasonAr = "محفز ذو معنى: ${trigger.labelAr}",
            participants = participants,
            rounds = settings.maxRoundsPerDiscussion,
            charBudget = minOf(remainingChars, 20_000)
        )
    }

    /** Delay until the next moment a discussion could pass the spacing cap. */
    fun nextCheckDelayMs(settings: AutonomySettings, state: AutonomyState, nowMs: Long): Long {
        if (!settings.enabled || state.stoppedByUser) return -1L
        val spacingLeft = if (state.lastDiscussionAtMs > 0) {
            (state.lastDiscussionAtMs + settings.minIntervalMs - nowMs).coerceAtLeast(0)
        } else 0L
        return maxOf(spacingLeft, 60_000L)
    }

    /** Record a finished discussion into the counters (pure). */
    fun recordDiscussion(state: AutonomyState, nowMs: Long, charsUsed: Int): AutonomyState {
        val today = normalized(state, nowMs)
        return today.copy(
            lastDiscussionAtMs = nowMs,
            discussionsToday = today.discussionsToday + 1,
            charsToday = today.charsToday + charsUsed.coerceAtLeast(0),
            lastWorkshopActivityAtMs = nowMs
        )
    }
}

/**
 * File/prefs-backed autonomy settings + state. Separate prefs file so no
 * existing saved data (keys/chats/settings) is touched. Defaults keep the
 * feature off until Aram enables it.
 */
class AutonomyStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("matheus_autonomy", Context.MODE_PRIVATE)

    fun settings(): AutonomySettings = runCatching {
        AutonomySettings(
            enabled = prefs.getBoolean("enabled", false),
            minIntervalMs = prefs.getLong("minIntervalMs", 45 * 60_000L),
            maxRoundsPerDiscussion = prefs.getInt("maxRounds", 2),
            maxDiscussionsPerDay = prefs.getInt("maxPerDay", 4),
            maxCharsPerDay = prefs.getInt("maxCharsPerDay", 40_000),
            maxParticipants = prefs.getInt("maxParticipants", 4),
            userQuietMs = prefs.getLong("userQuietMs", 5 * 60_000L),
            idleTriggerMs = prefs.getLong("idleTriggerMs", 3 * 60 * 60_000L)
        )
    }.getOrDefault(AutonomySettings())

    fun saveSettings(settings: AutonomySettings) {
        prefs.edit()
            .putBoolean("enabled", settings.enabled)
            .putLong("minIntervalMs", settings.minIntervalMs)
            .putInt("maxRounds", settings.maxRoundsPerDiscussion)
            .putInt("maxPerDay", settings.maxDiscussionsPerDay)
            .putInt("maxCharsPerDay", settings.maxCharsPerDay)
            .putInt("maxParticipants", settings.maxParticipants)
            .putLong("userQuietMs", settings.userQuietMs)
            .putLong("idleTriggerMs", settings.idleTriggerMs)
            .apply()
    }

    fun setEnabled(enabled: Boolean) {
        saveSettings(settings().copy(enabled = enabled))
        if (enabled) saveState(state().copy(stoppedByUser = false))
    }

    /** Immediate user stop: blocks autonomous talk until re-enabled. */
    fun stopByUser() = saveState(state().copy(stoppedByUser = true))

    fun state(): AutonomyState = AutonomyState(
        lastDiscussionAtMs = prefs.getLong("lastDiscussionAt", 0L),
        discussionsToday = prefs.getInt("discussionsToday", 0),
        charsToday = prefs.getInt("charsToday", 0),
        dayKey = prefs.getInt("dayKey", 0),
        lastUserActivityAtMs = prefs.getLong("lastUserActivityAt", 0L),
        lastWorkshopActivityAtMs = prefs.getLong("lastWorkshopActivityAt", 0L),
        sensitiveTaskActive = prefs.getBoolean("sensitiveTaskActive", false),
        stoppedByUser = prefs.getBoolean("stoppedByUser", false)
    )

    fun saveState(state: AutonomyState) {
        prefs.edit()
            .putLong("lastDiscussionAt", state.lastDiscussionAtMs)
            .putInt("discussionsToday", state.discussionsToday)
            .putInt("charsToday", state.charsToday)
            .putInt("dayKey", state.dayKey)
            .putLong("lastUserActivityAt", state.lastUserActivityAtMs)
            .putLong("lastWorkshopActivityAt", state.lastWorkshopActivityAtMs)
            .putBoolean("sensitiveTaskActive", state.sensitiveTaskActive)
            .putBoolean("stoppedByUser", state.stoppedByUser)
            .apply()
    }

    fun markUserActivity(nowMs: Long = System.currentTimeMillis()) =
        saveState(state().copy(lastUserActivityAtMs = nowMs, lastWorkshopActivityAtMs = nowMs))

    fun setSensitiveTaskActive(active: Boolean) =
        saveState(state().copy(sensitiveTaskActive = active))
}

data class AutonomousDiscussionOutcome(
    val decision: AutonomyDecision,
    val result: WorkshopResult?
) {
    val ran: Boolean get() = result != null
}

/**
 * Independent autonomous-discussion layer callable from the UI: checks the
 * gate, then runs the EXISTING workshop discussion path
 * (WorkshopEngine.discussRequest) with only key-ready agents, bounded
 * rounds/cost, and records usage. No change to Workshop.kt needed; the UI
 * only has to call [maybeDiscuss] on meaningful events (task done/failed,
 * finding, idle timer) and stream [onMessage] into the workshop chat.
 */
class AutonomousDiscussion(
    private val store: AutonomyStore,
    private val runner: WorkshopAgentRunner,
    private val clock: () -> Long = System::currentTimeMillis
) {
    @Volatile
    private var running = false

    fun isRunning(): Boolean = running

    /** User stop: the engine's shouldStop also reads the store each turn. */
    fun stop() = store.stopByUser()

    fun maybeDiscuss(
        trigger: AutonomyTrigger,
        topic: String,
        keyedAgents: List<AgentPersona>,
        history: List<WorkshopMessage> = emptyList(),
        onMessage: (WorkshopMessage) -> Unit = {}
    ): AutonomousDiscussionOutcome {
        val now = clock()
        val settings = store.settings()
        val decision = AutonomyGate.decide(settings, store.state(), trigger, keyedAgents, now)
        if (!decision.allowed || running) {
            return AutonomousDiscussionOutcome(
                if (running) decision.copy(
                    allowed = false, reasonAr = "نقاش تلقائي جارٍ أصلاً؛ لا نقاشان معاً."
                ) else decision,
                null
            )
        }
        running = true
        val framedTopic = "نقاش تلقائي (${trigger.labelAr}): $topic"
        decision.participants.forEach { agent ->
            AgentActivityBus.publish(
                agent.id, ComputerEventKind.DISCUSSION,
                "نقاش تلقائي: ${topic.take(120)}", EventStatus.RUNNING,
                phase = AgentPhase.DISCUSSING, tool = "autonomous_discussion"
            )
        }
        return try {
            val engine = WorkshopEngine(
                runner = runner,
                limits = WorkshopLimits(
                    maxRounds = decision.rounds,
                    maxMessages = decision.participants.size * decision.rounds + 2,
                    maxTotalChars = decision.charBudget.coerceAtLeast(2_000),
                    maxCharsPerMessage = 3_000
                ),
                shouldStop = {
                    val current = store.state()
                    current.stoppedByUser || current.sensitiveTaskActive ||
                        !store.settings().enabled
                }
            )
            val result = engine.discussRequest(
                request = DiscussionRequest(topic = framedTopic, rounds = decision.rounds),
                originalText = "🤖 $framedTopic",
                participants = decision.participants,
                history = history,
                onMessage = onMessage
            )
            val charsUsed = result.messages
                .filter { it.agent != null }
                .sumOf { it.text.length }
            store.saveState(
                AutonomyGate.recordDiscussion(store.state(), clock(), charsUsed)
            )
            decision.participants.forEach { agent ->
                AgentActivityBus.publish(
                    agent.id, ComputerEventKind.DISCUSSION,
                    "انتهى النقاش التلقائي: ${result.stoppedReason}",
                    EventStatus.DONE,
                    phase = AgentPhase.IDLE, tool = "autonomous_discussion"
                )
            }
            AutonomousDiscussionOutcome(decision, result)
        } finally {
            running = false
        }
    }
}
