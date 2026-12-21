package com.matheus.app.ai.workshop

import android.content.Context
import com.matheus.app.ai.computer.AgentComputers
import com.matheus.app.ai.computer.AgentMemories
import com.matheus.app.ai.computer.AgentProfiles
import com.matheus.app.ai.connectors.ConnectorTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Shared workshop projects: a big goal is decomposed into a task board,
 * tasks are distributed to agents by specialty and executed truly in
 * parallel (one coroutine per independent task), each agent in its own
 * agents/<agentId>/ workspace inside the project, with atomic task claims,
 * leases and per-file locks so two agents never take the same task or edit
 * the same file at once. Results are peer-reviewed, then the coordinator
 * merges everything into a report and runs a check script if one exists.
 *
 * Storage: filesDir/workshop-projects/<id>/ (project.json, agents/, shared/, REPORT.md)
 */

enum class ProjectTaskStatus { PENDING, CLAIMED, RUNNING, REVIEW, DONE, FAILED, BLOCKED }

data class ProjectTask(
    val id: String,
    val title: String,
    val detail: String = "",
    val status: ProjectTaskStatus = ProjectTaskStatus.PENDING,
    val assigneeAgentId: String? = null,
    val leaseOwner: String? = null,
    val leaseExpiresAt: Long = 0L,
    val dependencies: List<String> = emptyList(),
    val result: String? = null,
    val attempts: Int = 0,
    val reviewNote: String? = null
)

data class WorkshopProject(
    val id: String,
    val title: String,
    val goal: String,
    val createdAt: Long = System.currentTimeMillis(),
    val coordinatorAgentId: String? = null,
    val tasks: List<ProjectTask> = emptyList()
)

/** One planned subtask before distribution; dependencies are indices into the plan. */
data class PlannedTask(
    val title: String,
    val detail: String = "",
    val dependsOn: List<Int> = emptyList(),
    val specialtyHint: String = ""
)

/**
 * Thread-safe task board with atomic claims and leases. All mutations are
 * synchronized; [board] StateFlow mirrors every change for the UI.
 * A task can be claimed by exactly one agent: the claim succeeds only while
 * PENDING (by its assignee, or anyone if unassigned) or after the previous
 * lease expired. Dependencies must be DONE before a task is claimable.
 */
class TaskBoard(
    initial: List<ProjectTask>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxAttempts: Int = 2
) {
    private val lock = Any()
    private val tasks = initial.toMutableList()
    private val _board = MutableStateFlow(initial.toList())
    val board: StateFlow<List<ProjectTask>> = _board.asStateFlow()

    private fun publish() { _board.value = tasks.toList() }

    fun snapshot(): List<ProjectTask> = synchronized(lock) { tasks.toList() }

    fun task(id: String): ProjectTask? = synchronized(lock) { tasks.firstOrNull { it.id == id } }

    private fun dependenciesDone(task: ProjectTask): Boolean =
        task.dependencies.all { depId -> tasks.firstOrNull { it.id == depId }?.status == ProjectTaskStatus.DONE }

    /** PENDING tasks whose dependencies are all DONE — the parallel wave. */
    fun readyTasks(): List<ProjectTask> = synchronized(lock) {
        tasks.filter { it.status == ProjectTaskStatus.PENDING && dependenciesDone(it) }
    }

    /**
     * Atomically claim [taskId] for [agentId] with a lease. False when
     * another agent holds it, dependencies are unfinished, or the task is
     * assigned to a different agent and its lease has not expired.
     */
    fun claim(taskId: String, agentId: String, leaseMs: Long): Boolean = synchronized(lock) {
        val index = tasks.indexOfFirst { it.id == taskId }
        if (index < 0) return false
        val task = tasks[index]
        val now = clock()
        val leaseExpired = task.leaseExpiresAt in 1..now
        val claimable = when (task.status) {
            ProjectTaskStatus.PENDING ->
                task.assigneeAgentId == null || task.assigneeAgentId == agentId
            ProjectTaskStatus.CLAIMED, ProjectTaskStatus.RUNNING -> leaseExpired
            else -> false
        }
        if (!claimable || !dependenciesDone(task)) return false
        tasks[index] = task.copy(
            status = ProjectTaskStatus.CLAIMED,
            assigneeAgentId = task.assigneeAgentId ?: agentId,
            leaseOwner = agentId,
            leaseExpiresAt = now + leaseMs,
            attempts = task.attempts + 1
        )
        publish()
        true
    }

    /** Extend the lease; only the current owner may heartbeat. */
    fun heartbeat(taskId: String, agentId: String, leaseMs: Long): Boolean = synchronized(lock) {
        val index = tasks.indexOfFirst { it.id == taskId }
        if (index < 0 || tasks[index].leaseOwner != agentId) return false
        tasks[index] = tasks[index].copy(leaseExpiresAt = clock() + leaseMs)
        publish()
        true
    }

    fun start(taskId: String, agentId: String): Boolean = synchronized(lock) {
        val index = tasks.indexOfFirst { it.id == taskId }
        if (index < 0 || tasks[index].leaseOwner != agentId) return false
        tasks[index] = tasks[index].copy(status = ProjectTaskStatus.RUNNING)
        publish()
        true
    }

    /** Owner submits a result for peer review. Only the lease owner may submit. */
    fun submitResult(taskId: String, agentId: String, result: String): Boolean = synchronized(lock) {
        val index = tasks.indexOfFirst { it.id == taskId }
        if (index < 0 || tasks[index].leaseOwner != agentId) return false
        tasks[index] = tasks[index].copy(
            status = ProjectTaskStatus.REVIEW, result = result, leaseExpiresAt = 0L
        )
        publish()
        true
    }

    fun approveReview(taskId: String, note: String? = null): Boolean = synchronized(lock) {
        val index = tasks.indexOfFirst { it.id == taskId }
        if (index < 0 || tasks[index].status != ProjectTaskStatus.REVIEW) return false
        tasks[index] = tasks[index].copy(
            status = ProjectTaskStatus.DONE, reviewNote = note, leaseOwner = null, leaseExpiresAt = 0L
        )
        publish()
        true
    }

    /** Reviewer rejected: back to PENDING for another attempt, or FAILED when attempts run out. */
    fun rejectReview(taskId: String, note: String): Boolean = synchronized(lock) {
        val index = tasks.indexOfFirst { it.id == taskId }
        if (index < 0 || tasks[index].status != ProjectTaskStatus.REVIEW) return false
        val task = tasks[index]
        tasks[index] = task.copy(
            status = if (task.attempts >= maxAttempts) ProjectTaskStatus.FAILED else ProjectTaskStatus.PENDING,
            reviewNote = note, leaseOwner = null, leaseExpiresAt = 0L
        )
        publish()
        true
    }

    /** Execution failed: retry while attempts remain, else FAILED. Owner-only. */
    fun fail(taskId: String, agentId: String, error: String): Boolean = synchronized(lock) {
        val index = tasks.indexOfFirst { it.id == taskId }
        if (index < 0 || tasks[index].leaseOwner != agentId) return false
        val task = tasks[index]
        tasks[index] = task.copy(
            status = if (task.attempts >= maxAttempts) ProjectTaskStatus.FAILED else ProjectTaskStatus.PENDING,
            result = "فشلت المحاولة ${task.attempts}: $error",
            // A retry may be picked up by any agent, not only the assignee.
            assigneeAgentId = if (task.attempts >= maxAttempts) task.assigneeAgentId else null,
            leaseOwner = null, leaseExpiresAt = 0L
        )
        publish()
        true
    }

    /** Reset CLAIMED/RUNNING tasks whose lease expired back to PENDING. Returns their ids. */
    fun releaseExpired(): List<String> = synchronized(lock) {
        val now = clock()
        val released = mutableListOf<String>()
        tasks.forEachIndexed { index, task ->
            if ((task.status == ProjectTaskStatus.CLAIMED || task.status == ProjectTaskStatus.RUNNING) &&
                task.leaseExpiresAt in 1..now
            ) {
                tasks[index] = task.copy(
                    // Expired lease: another agent may reclaim the task.
                    status = ProjectTaskStatus.PENDING, assigneeAgentId = null,
                    leaseOwner = null, leaseExpiresAt = 0L
                )
                released += task.id
            }
        }
        if (released.isNotEmpty()) publish()
        released
    }

    /** PENDING tasks blocked forever by a FAILED/BLOCKED dependency become BLOCKED. */
    fun markBlocked(): List<String> = synchronized(lock) {
        val blocked = mutableListOf<String>()
        var changed = true
        while (changed) {
            changed = false
            tasks.forEachIndexed { index, task ->
                if (task.status == ProjectTaskStatus.PENDING && task.dependencies.any { depId ->
                        val depStatus = tasks.firstOrNull { it.id == depId }?.status
                        depStatus == ProjectTaskStatus.FAILED || depStatus == ProjectTaskStatus.BLOCKED
                    }
                ) {
                    tasks[index] = task.copy(status = ProjectTaskStatus.BLOCKED)
                    blocked += task.id
                    changed = true
                }
            }
        }
        if (blocked.isNotEmpty()) publish()
        blocked
    }

    /** Anything still PENDING/CLAIMED/RUNNING at the end (e.g. dependency cycle) is BLOCKED. */
    fun markRemainingBlocked(reason: String): List<String> = synchronized(lock) {
        val blocked = mutableListOf<String>()
        tasks.forEachIndexed { index, task ->
            if (task.status in setOf(
                    ProjectTaskStatus.PENDING, ProjectTaskStatus.CLAIMED, ProjectTaskStatus.RUNNING
                )
            ) {
                tasks[index] = task.copy(
                    status = ProjectTaskStatus.BLOCKED, reviewNote = reason,
                    leaseOwner = null, leaseExpiresAt = 0L
                )
                blocked += task.id
            }
        }
        if (blocked.isNotEmpty()) publish()
        blocked
    }

    fun allSettled(): Boolean = synchronized(lock) {
        tasks.all {
            it.status in setOf(ProjectTaskStatus.DONE, ProjectTaskStatus.FAILED, ProjectTaskStatus.BLOCKED)
        }
    }

    fun progress(): Pair<Int, Int> = synchronized(lock) {
        tasks.count { it.status == ProjectTaskStatus.DONE } to tasks.size
    }
}

/**
 * Per-file exclusive locks with leases: two agents can never edit the same
 * file at once. A crashed owner's lock expires and can be reclaimed.
 */
class FileLockRegistry(private val clock: () -> Long = System::currentTimeMillis) {
    private data class Holder(val agentId: String, val expiresAt: Long)

    private val lock = Any()
    private val holders = mutableMapOf<String, Holder>()

    private fun key(path: String): String =
        path.trim().replace('\\', '/').trim('/').lowercase(Locale.ROOT)

    fun tryAcquire(path: String, agentId: String, leaseMs: Long): Boolean = synchronized(lock) {
        val k = key(path)
        val now = clock()
        val current = holders[k]
        if (current != null && current.agentId != agentId && current.expiresAt > now) return false
        holders[k] = Holder(agentId, now + leaseMs)
        true
    }

    /** Wait (polling) until the file is free or [waitMs] elapses. */
    suspend fun acquire(path: String, agentId: String, leaseMs: Long, waitMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + waitMs
        while (true) {
            if (tryAcquire(path, agentId, leaseMs)) return true
            if (System.currentTimeMillis() >= deadline) return false
            delay(150)
        }
    }

    fun release(path: String, agentId: String): Boolean = synchronized(lock) {
        val k = key(path)
        if (holders[k]?.agentId != agentId) return false
        holders.remove(k)
        true
    }

    fun holderOf(path: String): String? = synchronized(lock) {
        val holder = holders[key(path)] ?: return null
        if (holder.expiresAt <= clock()) null else holder.agentId
    }

    fun releaseExpired(): Int = synchronized(lock) {
        val now = clock()
        val expired = holders.filterValues { it.expiresAt <= now }.keys.toList()
        expired.forEach { holders.remove(it) }
        expired.size
    }

    fun releaseAll(agentId: String) {
        synchronized(lock) {
            holders.filterValues { it.agentId == agentId }.keys.toList()
                .forEach { holders.remove(it) }
        }
    }
}

/** Path safety for project files: nothing escapes the project/agent directory. */
object ProjectPaths {
    fun resolveInside(base: File, relative: String): File? {
        val clean = relative.trim().replace('\\', '/').trim('/')
        if (clean.isEmpty() || clean.split('/').any { it == ".." }) return null
        val baseCanonical = base.canonicalFile
        val target = File(baseCanonical, clean).canonicalFile
        return if (target.path == baseCanonical.path ||
            target.path.startsWith(baseCanonical.path + File.separator)
        ) target else null
    }
}

/** Deterministic distribution: specialty keyword match, then least-loaded agent. */
object TaskDistributor {
    private fun tokens(text: String): Set<String> =
        text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 }.toSet()

    fun score(planned: PlannedTask, agent: AgentPersona): Int {
        val taskTokens = tokens("${planned.title} ${planned.detail} ${planned.specialtyHint}")
        val agentTokens = tokens("${agent.specialty} ${agent.displayName} ${agent.handle} ${agent.id}")
        var score = taskTokens.intersect(agentTokens).size * 2
        val hint = planned.specialtyHint.lowercase(Locale.ROOT)
        if (hint.isNotBlank() && (agent.specialty.lowercase(Locale.ROOT).contains(hint) ||
                agent.id == hint || agent.handle == hint.removePrefix("@"))
        ) score += 5
        return score
    }

    /** Assign every planned task to an available agent; ids t1..tn, dependencies mapped. */
    fun assign(planned: List<PlannedTask>, agents: List<AgentPersona>): List<ProjectTask> {
        require(agents.isNotEmpty()) { "لا وكلاء متاحين للتوزيع" }
        val load = agents.associate { it.id to 0 }.toMutableMap()
        return planned.mapIndexed { index, task ->
            val chosen = agents.maxWithOrNull(
                compareBy<AgentPersona> { score(task, it) }
                    .thenBy { -(load[it.id] ?: 0) }
                    .thenBy { -agents.indexOf(it) }
            ) ?: agents.first()
            load[chosen.id] = (load[chosen.id] ?: 0) + 1
            ProjectTask(
                id = "t${index + 1}",
                title = task.title,
                detail = task.detail,
                assigneeAgentId = chosen.id,
                dependencies = task.dependsOn.filter { it in 0 until index }
                    .distinct().map { "t${it + 1}" }
            )
        }
    }
}

/** Parse a coordinator agent's JSON plan; tolerant of fences/prose around the array. */
object PlanParser {
    fun parse(text: String, maxTasks: Int = 12): List<PlannedTask>? {
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        val array = runCatching { JSONArray(text.substring(start, end + 1)) }.getOrNull()
            ?: return null
        val tasks = mutableListOf<PlannedTask>()
        for (i in 0 until minOf(array.length(), maxTasks)) {
            val item = array.optJSONObject(i) ?: continue
            val title = item.optString("title").ifBlank { item.optString("name") }.trim()
            if (title.isBlank()) continue
            val deps = mutableListOf<Int>()
            item.optJSONArray("dependsOn")?.let { depArray ->
                for (d in 0 until depArray.length()) {
                    // Only backward dependencies: forward/self deps would deadlock the board.
                    depArray.optInt(d, -1).takeIf { it in 0 until tasks.size }?.let { deps += it }
                }
            }
            tasks += PlannedTask(
                title = title.take(200),
                detail = item.optString("detail").ifBlank { item.optString("description") }.take(2_000),
                dependsOn = deps.distinct(),
                specialtyHint = item.optString("specialty").ifBlank { item.optString("assignee") }.trim()
            )
        }
        return tasks.takeIf { it.isNotEmpty() }
    }
}

/**
 * Deterministic fallback decomposition when no coordinator key is available
 * or its plan does not parse: split the goal into its stated parts, or into
 * analyse → implement → review phases for a single-sentence goal.
 */
object FallbackPlanner {
    fun split(goal: String, maxTasks: Int = 12): List<PlannedTask> {
        val parts = goal.lineSequence()
            .flatMap { line -> line.split(';', '؛') }
            .map { it.trim().removePrefix("-").removePrefix("•")
                .replace(Regex("""^\d+[.)]\s*"""), "").trim() }
            .filter { it.length >= 4 }
            .distinct()
            .take(maxTasks)
            .toList()
        if (parts.size >= 2) {
            return parts.map { part -> PlannedTask(title = part.take(200), detail = part) }
        }
        val single = goal.trim().take(500)
        return listOf(
            PlannedTask("تحليل وتخطيط: $single", "حلّل الهدف واكتب خطة تنفيذ وملفات لازمة في مساحة عملك."),
            PlannedTask("تنفيذ: $single", "نفّذ الحل بأدواتك واكتب الناتج في مساحة عملك.", dependsOn = listOf(0)),
            PlannedTask("مراجعة واختبار: $single", "راجع الناتج واختبره واكتب ملاحظاتك.", dependsOn = listOf(1))
        )
    }
}

/** Pure JSON codec for projects/boards (unit-testable). */
object ProjectCodec {
    fun encode(project: WorkshopProject): String = JSONObject().apply {
        put("id", project.id); put("title", project.title); put("goal", project.goal)
        put("createdAt", project.createdAt)
        put("coordinatorAgentId", project.coordinatorAgentId ?: JSONObject.NULL)
        put("tasks", JSONArray().apply {
            project.tasks.forEach { task -> put(JSONObject().apply {
                put("id", task.id); put("title", task.title); put("detail", task.detail)
                put("status", task.status.name)
                put("assigneeAgentId", task.assigneeAgentId ?: JSONObject.NULL)
                put("leaseOwner", task.leaseOwner ?: JSONObject.NULL)
                put("leaseExpiresAt", task.leaseExpiresAt)
                put("dependencies", JSONArray(task.dependencies))
                put("result", task.result ?: JSONObject.NULL)
                put("attempts", task.attempts)
                put("reviewNote", task.reviewNote ?: JSONObject.NULL)
            }) }
        })
    }.toString()

    /** org.json optString turns JSONObject.NULL into the text "null"; guard against it. */
    private fun JSONObject.nullableString(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)

    fun decode(json: String): WorkshopProject? = runCatching {
        val root = JSONObject(json)
        val taskArray = root.optJSONArray("tasks") ?: JSONArray()
        val tasks = (0 until taskArray.length()).mapNotNull { index ->
            val item = taskArray.optJSONObject(index) ?: return@mapNotNull null
            val deps = item.optJSONArray("dependencies") ?: JSONArray()
            ProjectTask(
                id = item.optString("id"),
                title = item.optString("title"),
                detail = item.optString("detail"),
                status = runCatching { ProjectTaskStatus.valueOf(item.optString("status")) }
                    .getOrDefault(ProjectTaskStatus.PENDING),
                assigneeAgentId = item.nullableString("assigneeAgentId"),
                leaseOwner = item.nullableString("leaseOwner"),
                leaseExpiresAt = item.optLong("leaseExpiresAt", 0L),
                dependencies = (0 until deps.length()).map { deps.optString(it) }
                    .filter(String::isNotBlank),
                result = item.nullableString("result"),
                attempts = item.optInt("attempts", 0),
                reviewNote = item.nullableString("reviewNote")
            )
        }.filter { it.id.isNotBlank() }
        WorkshopProject(
            id = root.getString("id"),
            title = root.optString("title"),
            goal = root.optString("goal"),
            createdAt = root.optLong("createdAt", 0L),
            coordinatorAgentId = root.nullableString("coordinatorAgentId"),
            tasks = tasks
        )
    }.getOrNull()
}

/** File-backed project storage: <root>/<id>/{project.json, agents/<agentId>/, shared/, REPORT.md}. */
class ProjectStore(private val rootDir: File) {
    constructor(context: Context) : this(File(context.filesDir, "workshop-projects"))

    init { rootDir.mkdirs() }

    fun projectDir(projectId: String): File {
        require(projectId.matches(Regex("[A-Za-z0-9_-]{1,100}"))) { "معرّف مشروع غير صالح" }
        return File(rootDir, projectId)
    }

    fun agentDir(projectId: String, agentId: String): File {
        require(agentId.matches(Regex("[A-Za-z0-9_-]{1,60}"))) { "معرّف وكيل غير صالح" }
        return File(projectDir(projectId), "agents/$agentId").apply { mkdirs() }
    }

    fun sharedDir(projectId: String): File =
        File(projectDir(projectId), "shared").apply { mkdirs() }

    fun create(title: String, goal: String, coordinatorAgentId: String?): WorkshopProject {
        val id = "p" + System.currentTimeMillis().toString(36) + "-" +
            UUID.randomUUID().toString().take(8)
        val project = WorkshopProject(
            id = id, title = title.ifBlank { goal.take(80) }, goal = goal,
            coordinatorAgentId = coordinatorAgentId
        )
        projectDir(id).mkdirs()
        sharedDir(id)
        save(project)
        return project
    }

    fun save(project: WorkshopProject) {
        val directory = projectDir(project.id).apply { mkdirs() }
        val target = File(directory, "project.json")
        val temp = File.createTempFile(".project-", ".tmp", directory)
        try {
            temp.writeText(ProjectCodec.encode(project), Charsets.UTF_8)
            java.nio.file.Files.move(
                temp.toPath(), target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING
            )
        } finally { temp.delete() }
    }

    fun load(projectId: String): WorkshopProject? {
        val file = File(projectDir(projectId), "project.json")
        if (!file.isFile || file.length() > 16L * 1024 * 1024) return null
        return ProjectCodec.decode(runCatching { file.readText(Charsets.UTF_8) }.getOrDefault(""))
    }

    fun list(): List<WorkshopProject> =
        rootDir.listFiles { file -> file.isDirectory }.orEmpty()
            .sortedByDescending { it.lastModified() }
            .mapNotNull { load(it.name) }

    fun writeReport(projectId: String, report: String): File {
        val file = File(projectDir(projectId), "REPORT.md")
        file.writeText(report, Charsets.UTF_8)
        return file
    }
}

/**
 * Concentrated bridge to the agent-computer package (built in parallel
 * against the promised interfaces). Every use of AgentComputers /
 * AgentMemories / AgentProfiles in the workshop lives here, so a small
 * signature difference at merge time is a one-place fix. All calls are
 * runCatching: a missing computer/memory degrades honestly, never crashes.
 */
internal object AgentBridge {
    fun profilePrompt(agentId: String): String =
        runCatching { AgentProfiles.profilePrompt(agentId) }.getOrDefault("")

    fun recallContext(context: Context?, agentId: String, query: String): String {
        if (context == null) return ""
        return runCatching {
            AgentMemories.forAgent(context, agentId).recallContext(query, 8)
        }.getOrDefault("")
    }

    fun remember(context: Context?, agentId: String, kind: String, text: String, importance: Int = 3) {
        if (context == null) return
        runCatching { AgentMemories.forAgent(context, agentId).remember(kind, text, importance) }
    }

    fun recordMistake(context: Context?, agentId: String, error: String, cause: String, fix: String, rule: String) {
        if (context == null) return
        runCatching {
            AgentMemories.forAgent(context, agentId).recordMistake(error, cause, fix, rule)
        }
    }

    fun reflect(context: Context?, agentId: String, task: String, success: Boolean, lesson: String) {
        if (context == null) return
        runCatching { AgentMemories.forAgent(context, agentId).reflect(task, success, lesson) }
    }

    /** Run a command on the agent's own computer; null when no computer is bound. */
    suspend fun runCommand(
        context: Context?, agentId: String, command: String, timeoutMs: Long
    ): String? {
        if (context == null) return null
        val lines = StringBuilder()
        val result = runCatching {
            AgentComputers.forAgent(context, agentId).runCommand(command, timeoutMs) { line ->
                synchronized(lines) { if (lines.length < 8_000) lines.appendLine(line) }
            }
        }.getOrElse { error ->
            return "تعذّر تشغيل الأمر على كمبيوتر الوكيل: ${error.message ?: error.javaClass.simpleName}"
        }
        return buildString {
            appendLine("exitCode=${result.exitCode} timedOut=${result.timedOut}")
            result.blockedReason?.let { appendLine("حُظر الأمر: $it") }
            append(result.output.take(8_000).ifBlank { lines.toString().take(8_000) })
        }.trimEnd()
    }

    fun computerList(context: Context?, agentId: String, path: String): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            AgentComputers.forAgent(context, agentId)
                .listFiles(path.ifBlank { "workspace" })
                .joinToString("\n") { entry ->
                    "${entry.relPath}${if (entry.isDirectory) "/" else " (${entry.sizeBytes} بايت)"}"
                }.ifBlank { "لا ملفات" }.take(6_000)
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerRead(context: Context?, agentId: String, path: String): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            AgentComputers.forAgent(context, agentId).readFile(path).take(12_000)
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerWrite(context: Context?, agentId: String, path: String, content: String): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            AgentComputers.forAgent(context, agentId).writeFile(path, content)
            "كُتب $path على كمبيوتر الوكيل (${content.length} حرفاً)"
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerSearch(context: Context?, agentId: String, query: String): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            AgentComputers.forAgent(context, agentId).searchFiles(query)
                .joinToString("\n") { hit -> "${hit.relPath}:${hit.lineNumber}: ${hit.line.trim()}" }
                .ifBlank { "لا نتائج لـ: $query" }.take(6_000)
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerAppend(context: Context?, agentId: String, path: String, content: String): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            AgentComputers.forAgent(context, agentId).appendFile(path, content)
            "أُضيف إلى $path على كمبيوتر الوكيل (${content.length} حرفاً)"
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerEdit(
        context: Context?, agentId: String, path: String, find: String, replace: String
    ): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            val count = AgentComputers.forAgent(context, agentId).editFile(path, find, replace)
            if (count == 0) "لم يُعثر على النص المطلوب في $path؛ لم يتغيّر شيء."
            else "حُرّر $path على كمبيوتر الوكيل ($count استبدال)"
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerDelete(context: Context?, agentId: String, path: String): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            if (AgentComputers.forAgent(context, agentId).deleteFile(path)) "حُذف $path من كمبيوتر الوكيل"
            else "لا يوجد $path على كمبيوتر الوكيل؛ لم يُحذف شيء."
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerAnalyze(context: Context?, agentId: String): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            val a = AgentComputers.forAgent(context, agentId).analyze()
            buildString {
                appendLine("تحليل كمبيوتر الوكيل: ${a.totalFiles} ملفاً، ${a.totalBytes} بايت، ${a.totalLines} سطراً")
                if (a.filesByExtension.isNotEmpty()) {
                    appendLine("بالامتداد: " + a.filesByExtension.entries.take(12)
                        .joinToString("، ") { "${it.key}=${it.value}" })
                }
                if (a.largestFiles.isNotEmpty()) {
                    appendLine("الأكبر: " + a.largestFiles.take(5)
                        .joinToString("، ") { "${it.relPath} (${it.sizeBytes} بايت)" })
                }
            }.trimEnd()
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerTree(context: Context?, agentId: String, path: String): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            AgentComputers.forAgent(context, agentId)
                .tree(path.ifBlank { "workspace" }).take(6_000)
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerHash(context: Context?, agentId: String, path: String): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            "SHA-256($path) = ${AgentComputers.forAgent(context, agentId).hashFile(path)}"
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerMkdir(context: Context?, agentId: String, path: String): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            AgentComputers.forAgent(context, agentId).mkdir(path)
            "أُنشئ المجلد $path على كمبيوتر الوكيل"
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    fun computerMoveCopy(
        context: Context?, agentId: String, from: String, to: String, move: Boolean
    ): String {
        if (context == null) return COMPUTER_UNAVAILABLE
        return runCatching {
            val computer = AgentComputers.forAgent(context, agentId)
            val ok = if (move) computer.moveFile(from, to) else computer.copyFile(from, to)
            if (ok) "${if (move) "نُقل" else "نُسخ"} $from ← $to على كمبيوتر الوكيل"
            else "تعذّر ${if (move) "نقل" else "نسخ"} $from ← $to"
        }.getOrElse { "خطأ كمبيوتر الوكيل: ${it.message ?: it.javaClass.simpleName}" }
    }

    /** Aram's direct instructions file tail, injected into the loop when present. */
    fun aramInstructions(context: Context?, agentId: String): String {
        if (context == null) return ""
        return runCatching {
            AgentComputers.forAgent(context, agentId).aramInstructions()
        }.getOrDefault("")
    }

    fun stop(context: Context?, agentId: String) {
        if (context == null) return
        runCatching { AgentComputers.forAgent(context, agentId).stopCurrent() }
    }

    const val COMPUTER_UNAVAILABLE: String =
        "كمبيوتر الوكيل غير متاح في هذا السياق؛ لم يُنفَّذ الطلب."
}

/**
 * Deterministic tool routing hint: maps a task's wording to the tool most
 * likely to start it well. Advisory only — the agent still chooses; the
 * hint is injected into its prompt so it reaches for the right tool first
 * instead of guessing. Pure and unit-testable.
 */
object ToolSelector {
    private val rules: List<Pair<List<String>, String>> = listOf(
        listOf("github", "مستودع", "repo", "pull request", "كوميت", "commit") to "github_repos/github_read",
        listOf("ssh", "سيرفر", "خادم بعيد", "كمبيوتر بعيد", "remote server") to "ssh_run",
        listOf("نزّل", "نزل", "download", "حمّل ملف") to "web_download",
        listOf("openapi", "swagger") to "web_openapi",
        listOf("api", "واجهة برمجية", "endpoints") to "web_apis",
        listOf("افحص موقع", "ترويسات", "headers", "inspect", "tls", "شهادة") to "web_inspect",
        listOf("http://", "https://", "افتح رابط", "open url") to "web_open",
        listOf("ابحث", "search", "أحدث", "آخر أخبار", "latest", "في الإنترنت", "أونلاين") to "web_search",
        listOf("حلّل مساحة", "analyze workspace", "إحصاء", "كم ملف") to "computer_analyze",
        listOf("شغّل", "نفّذ أمر", "run", "اختبار", "test", "بناء", "build", "سكربت") to "run_command",
        listOf("اكتب كود", "أنشئ ملف", "write", "برمج", "طوّر") to "write_file",
        listOf("اقرأ", "read", "راجع ملف", "افتح ملف") to "read_file/computer_read"
    )

    /** Suggested first tool for [taskText], or null when nothing matches. */
    fun suggest(taskText: String): String? {
        val text = taskText.lowercase(Locale.ROOT)
        return rules.firstOrNull { (keywords, _) -> keywords.any { text.contains(it) } }?.second
    }

    fun hintFor(taskText: String): String = suggest(taskText)?.let {
        "تلميح اختيار أداة: هذه المهمة تبدو مناسبة للبدء بأداة $it؛ اختر بنفسك إن رأيت أنسب."
    }.orEmpty()
}

/**
 * Transient-failure retry policy for provider calls: rate limits, timeouts
 * and 5xx are worth a bounded retry with backoff; auth/quota errors are
 * not (retrying them only burns cost). Pure and unit-testable.
 */
object RetryPolicy {
    private val transientHints = listOf(
        "timeout", "timed out", "429", "rate limit", "too many requests",
        "500", "502", "503", "504", "overloaded", "temporarily",
        "connection reset", "eof", "انتهت المهلة", "مهلة"
    )
    private val permanentHints = listOf(
        "401", "403", "invalid api key", "unauthorized", "لا مفتاح",
        "مفتاح", "quota", "insufficient", "billing"
    )

    fun isTransient(error: String): Boolean {
        val text = error.lowercase(Locale.ROOT)
        if (permanentHints.any { text.contains(it) }) return false
        return transientHints.any { text.contains(it) }
    }

    /** [attempt] is 1-based count of failures so far. */
    fun shouldRetry(error: String, attempt: Int, maxRetries: Int = 2): Boolean =
        attempt in 1..maxRetries && isTransient(error)

    /** Exponential backoff, capped: 1s, 2s, 4s … max 8s. */
    fun backoffMs(attempt: Int): Long =
        (1_000L shl (attempt - 1).coerceIn(0, 3)).coerceAtMost(8_000L)
}

/**
 * Stagnation guard for the tool loop: the same tool with the same args
 * failing/repeating means the agent is stuck; the loop feeds back a
 * "change approach" lesson instead of letting it burn steps identically.
 */
class LoopGuard(private val maxIdentical: Int = 3) {
    private val counts = mutableMapOf<String, Int>()
    private val failures = mutableMapOf<String, Int>()

    private fun key(call: AgentToolCall): String =
        call.tool + "|" + call.args.entries.sortedBy { it.key }
            .joinToString("&") { "${it.key}=${it.value.take(200)}" }

    /** Records a call; returns how many times this exact call has run. */
    fun record(call: AgentToolCall): Int {
        val k = key(call)
        val count = (counts[k] ?: 0) + 1
        counts[k] = count
        return count
    }

    fun isStagnant(call: AgentToolCall): Boolean = (counts[key(call)] ?: 0) >= maxIdentical

    fun recordFailure(call: AgentToolCall): Int {
        val k = key(call)
        val count = (failures[k] ?: 0) + 1
        failures[k] = count
        return count
    }

    fun failureCount(call: AgentToolCall): Int = failures[key(call)] ?: 0
}

/** Verdict of deterministic finish verification. */
data class FinishVerdict(val ok: Boolean, val problems: List<String>)

/**
 * Deterministic verification of an agent's claimed finish: the result must
 * be substantive, every claimed file must really exist, and a verification
 * command (when the agent supplies one) must have exited 0. No model
 * opinion involved — evidence only.
 */
object FinishVerifier {
    fun verify(
        result: String,
        claimedFiles: List<String>,
        fileExists: (String) -> Boolean,
        verifyExitCode: Int? = null
    ): FinishVerdict {
        val problems = mutableListOf<String>()
        if (result.trim().length < 10) {
            problems += "النتيجة النهائية قصيرة جداً/فارغة؛ اشرح ما أنجزته فعلياً."
        }
        claimedFiles.map { it.trim() }.filter { it.isNotBlank() }.forEach { path ->
            if (!fileExists(path)) problems += "الملف المدّعى $path غير موجود فعلياً."
        }
        if (verifyExitCode != null && verifyExitCode != 0) {
            problems += "أمر التحقق فشل (exit=$verifyExitCode)؛ أصلح ثم أعد التحقق."
        }
        return FinishVerdict(problems.isEmpty(), problems)
    }

    /** Parse the optional comma/newline separated `files` finish argument. */
    fun parseClaimedFiles(raw: String?): List<String> =
        raw.orEmpty().split(',', '\n', ';', '؛')
            .map { it.trim().trim('`', '"', '\'') }
            .filter { it.isNotBlank() }
            .take(20)
}

/** One parsed agent tool call from a ```tool {...}``` block. */
data class AgentToolCall(val tool: String, val args: Map<String, String>)

object AgentToolCallParser {
    val ALLOWED_TOOLS = setOf(
        // Project workspace (existing tools unchanged, edit/mkdir/tree added)
        "write_file", "append_file", "read_file", "list_files", "search_files",
        "delete_file", "edit_file", "mkdir", "tree",
        // Agent's own computer
        "run_command", "computer_list", "computer_read",
        "computer_write", "computer_search", "computer_append", "computer_edit",
        "computer_delete", "computer_analyze", "computer_tree", "computer_hash",
        "computer_mkdir", "computer_move", "computer_copy",
        // Whole internet through the existing internet engine, with sources
        "web_search", "web_open", "web_inspect", "web_download",
        "web_apis", "web_openapi",
        // Remote computer (SSH) — always permission-gated
        "ssh_run",
        // Loop meta-tools: plan / verify / learn / finish
        "plan", "verify", "ask_user",
        "request_permission", "remember", "finish"
    ) + GitHubTools.TOOL_NAMES + ConnectorTools.TOOL_NAMES

    fun parse(reply: String): AgentToolCall? {
        val block = Regex("""```tool\s*(\{.*?\})\s*```""", RegexOption.DOT_MATCHES_ALL)
            .find(reply)?.groupValues?.get(1)
            ?: reply.trim().takeIf { it.startsWith("{") && it.contains("\"tool\"") }
            ?: return null
        val json = runCatching { JSONObject(block) }.getOrNull() ?: return null
        val tool = json.optString("tool").trim().lowercase(Locale.ROOT)
        if (tool !in ALLOWED_TOOLS) return null
        val argsJson = json.optJSONObject("args") ?: JSONObject()
        val args = argsJson.keys().asSequence().associateWith { key ->
            val value = argsJson.opt(key)
            if (value is JSONObject || value is JSONArray) value.toString()
            else value?.toString().orEmpty()
        }
        return AgentToolCall(tool, args)
    }

    fun specForPrompt(): String = """
        أدواتك: استدعِ أداة واحدة في كل رد بهذا الشكل تماماً، أو اكتب نتيجتك النهائية دون أداة:
        ```tool
        {"tool":"write_file","args":{"path":"notes.md","content":"..."}}
        ```
        - plan {"steps":"خطوة1\\nخطوة2"}: أعلن خطتك أولاً (تخطيط/تنفيذ/تحقق) قبل العمل
        - write_file/append_file {"path","content"}: الكتابة في مساحتك agents/أنت، أو shared/… للمشترك (مقفل أثناء التحرير)
        - edit_file {"path","find","replace"} / mkdir {"path"} / tree {"path"}: تحرير ومجلدات وشجرة داخل المشروع
        - read_file {"path"} / list_files {"path"} / search_files {"query"}: قراءة داخل المشروع
        - delete_file {"path"}: حذف (يتطلب إذن آرام)
        - run_command {"command"}: تنفيذ على كمبيوترك الخاص (الأوامر الخطرة تتطلب إذن آرام)
        - computer_list/computer_read/computer_write/computer_search: ملفات كمبيوترك الخاص
        - computer_append/computer_edit {"path","find","replace"}/computer_mkdir/computer_move/computer_copy {"from","to"}: إدارة ملفات كمبيوترك
        - computer_analyze {}: تحليل مساحة عملك (ملفات/أسطر/لغات) / computer_tree {"path"} / computer_hash {"path"}: بصمة SHA-256
        - computer_delete {"path"}: حذف من كمبيوترك (يتطلب إذن آرام)
        - web_search {"query"}: بحث في كل الإنترنت بمصادر حقيقية
        - web_open {"url"}: فتح صفحة وقراءة نصها وروابطها / web_inspect {"url"}: ترويسات/TLS/robots
        - web_download {"url"}: تنزيل ملف إلى كمبيوترك (لا يُنفَّذ) / web_apis {"url"}: استخراج API / web_openapi {"url"}: وصف OpenAPI
        - ssh_run {"command"}: تنفيذ على الكمبيوتر البعيد SSH المُعدّ (يتطلب إذن آرام دائماً)
        - verify {"command":"أمر فحص اختياري","files":"ملفات تدّعي إنشاءها"}: تحقق حتمي قبل الإنهاء
        - ask_user {"question"}: سؤال آرام وانتظار رده عند الغموض الحقيقي فقط
        - request_permission {"action","detail"}: طلب إذن قبل أي إجراء حساس
        - remember {"text"}: حفظ درس في ذاكرتك
        - finish {"result","files":"ملفات أنشأتها مفصولة بفواصل","verify_command":"أمر تحقق اختياري"}: إنهاء بنتيجة تُتحقق آلياً؛ إن فشل التحقق ستُعاد إليك المشكلة لإصلاحها
        لا تتجاوز تسجيل دخول أو CAPTCHA أو حاجزاً مدفوعاً في الويب؛ توقف واشرح. اذكر المصادر عند استخدام الويب.
        ${GitHubTools.specForPrompt()}
        ${ConnectorTools.specForPrompt()}
        لا تخترع نتائج أدوات؛ انتظر الملاحظة الحقيقية بعد كل استدعاء.
    """.trimIndent()
}

data class ProjectLimits(
    val maxTasks: Int = 12,
    val maxStepsPerTask: Int = 8,
    val maxParallel: Int = 6,
    val leaseMs: Long = 15 * 60_000L,
    val maxAttempts: Int = 2,
    val commandTimeoutMs: Long = 120_000L,
    val fileLockWaitMs: Long = 30_000L
)

data class ProjectRunReport(
    val project: WorkshopProject,
    val tasks: List<ProjectTask>,
    val reportText: String,
    val reportPath: String?
) {
    val succeeded: Int get() = tasks.count { it.status == ProjectTaskStatus.DONE }
    fun render(): String = reportText
}

/**
 * Executes a shared project: decompose → distribute → parallel waves of
 * independent tasks (async per task) → peer review → coordinator merge,
 * verification and report. Agents without keys never fabricate work: with
 * no available agents the report says so plainly.
 */
class ProjectExecutor(
    private val context: Context?,
    private val store: ProjectStore,
    private val runner: WorkshopAgentRunner,
    private val agents: List<AgentPersona>,
    private val gate: PermissionGate = PermissionGate.shared,
    private val github: GitHubClient? = null,
    private val internetTool: (suspend (agentId: String, query: String) -> String)? = null,
    private val limits: ProjectLimits = ProjectLimits(),
    /** Full internet toolset (web_open/web_download/…); web_search falls back to [internetTool]. */
    private val internetTools: (suspend (agentId: String, tool: String, args: Map<String, String>) -> String)? = null,
    /** Remote SSH execution; always permission-gated here before it runs. */
    private val sshTool: (suspend (agentId: String, command: String) -> String)? = null
) {
    val fileLocks = FileLockRegistry()

    private companion object { const val RETRY_MARKER = "\u0000retry" }

    @Volatile
    private var stopped = false

    fun stop() {
        stopped = true
        agents.forEach { AgentBridge.stop(context, it.id) }
    }

    /** Full pipeline from a raw goal. [coordinator] null = deterministic fallback plan. */
    suspend fun planAndRun(
        goal: String,
        title: String = goal.take(80),
        coordinator: AgentPersona? = agents.firstOrNull(),
        onEvent: (String) -> Unit = {}
    ): ProjectRunReport {
        val project = store.create(title, goal, coordinator?.id)
        if (agents.isEmpty()) {
            val report = buildString {
                appendLine("مشروع: ${project.title}")
                appendLine("الهدف: $goal")
                appendLine("لا وكيل متاحاً: لم يُحفظ مفتاح لأي مزود، فلم يُنفَّذ أي عمل ولم تُختلق نتائج.")
                appendLine("أضف مفاتيح المزودين من الإعدادات ثم أعد المحاولة.")
            }.trimEnd()
            val file = store.writeReport(project.id, report)
            return ProjectRunReport(project, emptyList(), report, file.absolutePath)
        }
        val planned = decompose(goal, coordinator, onEvent)
        val tasks = TaskDistributor.assign(planned, agents)
        val withTasks = project.copy(tasks = tasks)
        store.save(withTasks)
        onEvent("وُزّعت ${tasks.size} مهمة على ${agents.size} وكيلاً")
        return runProject(withTasks, coordinator, onEvent)
    }

    /** Run an already-planned project (tasks distributed) to completion. */
    suspend fun runProject(
        project: WorkshopProject,
        coordinator: AgentPersona? = agents.firstOrNull { it.id == project.coordinatorAgentId }
            ?: agents.firstOrNull(),
        onEvent: (String) -> Unit = {}
    ): ProjectRunReport {
        val board = TaskBoard(project.tasks, maxAttempts = limits.maxAttempts)
        ActivityBridge.publish(coordinator?.id ?: "system", "PROJECT_STARTED", project.title, true)
        onEvent("بدأ المشروع: ${project.title} (${project.tasks.size} مهمة)")

        while (!stopped && !board.allSettled()) {
            board.releaseExpired()
            board.markBlocked()
            val ready = board.readyTasks()
            if (ready.isEmpty()) break
            // True parallelism: every independent task runs in its own
            // coroutine at the same time (bounded only by maxParallel).
            coroutineScope {
                val semaphore = Semaphore(limits.maxParallel)
                ready.map { task ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit { executeTask(project, board, task, onEvent) }
                    }
                }.awaitAll()
            }
            val toReview = board.snapshot().filter { it.status == ProjectTaskStatus.REVIEW }
            if (toReview.isNotEmpty() && !stopped) {
                coroutineScope {
                    toReview.map { task ->
                        async(Dispatchers.IO) { reviewTask(project, board, task, coordinator, onEvent) }
                    }.awaitAll()
                }
            }
            store.save(project.copy(tasks = board.snapshot()))
        }
        if (stopped) {
            board.markRemainingBlocked("أوقفه المستخدم قبل الإكمال")
        } else {
            board.markBlocked()
            if (!board.allSettled()) board.markRemainingBlocked("تعذّر التقدم (اعتماديات غير مكتملة)")
        }

        val finalTasks = board.snapshot()
        val verification = verify(project, coordinator, onEvent)
        val report = buildReport(project, finalTasks, verification)
        val reportFile = store.writeReport(project.id, report)
        val finalProject = project.copy(tasks = finalTasks)
        store.save(finalProject)
        ActivityBridge.publish(
            coordinator?.id ?: "system", "PROJECT_DONE",
            "${finalTasks.count { it.status == ProjectTaskStatus.DONE }}/${finalTasks.size} مهام اكتملت",
            false
        )
        onEvent("انتهى المشروع؛ التقرير في ${reportFile.name}")
        return ProjectRunReport(finalProject, finalTasks, report, reportFile.absolutePath)
    }

    /** Ask the coordinator for a JSON decomposition; deterministic fallback on any failure. */
    private suspend fun decompose(
        goal: String,
        coordinator: AgentPersona?,
        onEvent: (String) -> Unit
    ): List<PlannedTask> {
        if (coordinator == null) return FallbackPlanner.split(goal, limits.maxTasks)
        val agentList = agents.joinToString("\n") { "- ${it.id} (@${it.handle}): ${it.specialty}" }
        val prompt = """
            قسّم الهدف التالي إلى مهام فرعية مستقلة قدر الإمكان للتنفيذ المتوازي،
            بحد أقصى ${limits.maxTasks} مهمة. الوكلاء المتاحون:
            $agentList
            الهدف: $goal
            أجب بمصفوفة JSON فقط دون أي شرح:
            [{"title":"...","detail":"...","dependsOn":[أرقام مهام سابقة],"specialty":"تخصص أو معرّف وكيل"}]
        """.trimIndent()
        val reply = withContext(Dispatchers.IO) {
            runner.reply(coordinator, coordinator.systemPrompt(), prompt)
        }
        val parsed = reply.getOrNull()?.let { PlanParser.parse(it, limits.maxTasks) }
        if (parsed.isNullOrEmpty()) {
            onEvent("تعذّر تفكيك المنسّق (${reply.exceptionOrNull()?.message ?: "خطة غير قابلة للقراءة"})؛ استُخدم التفكيك الحتمي")
            return FallbackPlanner.split(goal, limits.maxTasks)
        }
        onEvent("فكّك المنسّق الهدف إلى ${parsed.size} مهمة")
        return parsed
    }

    private suspend fun executeTask(
        project: WorkshopProject,
        board: TaskBoard,
        task: ProjectTask,
        onEvent: (String) -> Unit
    ) {
        val agent = agents.firstOrNull { it.id == task.assigneeAgentId }
            ?: agents.firstOrNull() ?: return
        // Atomic claim: if another coroutine/agent won this task, walk away.
        if (!board.claim(task.id, agent.id, limits.leaseMs)) return
        board.start(task.id, agent.id)
        ActivityBridge.publish(agent.id, "TASK_STARTED", "${task.id}: ${task.title}", true)
        onEvent("${agent.displayName} بدأ ${task.id}: ${task.title}")
        val agentDir = store.agentDir(project.id, agent.id)
        store.sharedDir(project.id)
        try {
            val result = runAgentLoop(project, board, task, agent, agentDir)
            // Persist the agent's proposal in its own branch of the project.
            val resultFile = File(agentDir, "result-${task.id}.md")
            if (fileLocks.acquire(resultFile.absolutePath, agent.id, 60_000, limits.fileLockWaitMs)) {
                try {
                    resultFile.writeText("# ${task.title}\n\n$result\n", Charsets.UTF_8)
                } finally {
                    fileLocks.release(resultFile.absolutePath, agent.id)
                }
            }
            board.submitResult(task.id, agent.id, result)
            AgentBridge.reflect(context, agent.id, task.title, true, result.take(500))
            AgentBridge.remember(context, agent.id, "project", "${project.title} / ${task.title}: ${result.take(300)}")
            ActivityBridge.publish(agent.id, "TASK_REVIEW", "${task.id}: بانتظار المراجعة", false)
            onEvent("${agent.displayName} أنهى ${task.id} وبانتظار المراجعة")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val message = error.message ?: error.javaClass.simpleName
            board.fail(task.id, agent.id, message)
            AgentBridge.recordMistake(
                context, agent.id, message, "فشل تنفيذ مهمة مشروع",
                "إعادة المحاولة أو إسنادها لوكيل آخر", "تحقق من المفتاح والأدوات قبل بدء المهمة"
            )
            AgentBridge.reflect(context, agent.id, task.title, false, message)
            ActivityBridge.publish(agent.id, "TASK_FAILED", "${task.id}: $message", false)
            onEvent("${agent.displayName} فشل في ${task.id}: $message")
        }
    }

    /** JSON tool loop: the agent writes/reads/runs/searches until it finishes. */
    private suspend fun runAgentLoop(
        project: WorkshopProject,
        board: TaskBoard,
        task: ProjectTask,
        agent: AgentPersona,
        agentDir: File
    ): String {
        val dependencyResults = task.dependencies.mapNotNull { depId ->
            board.task(depId)?.let { dep -> "- ${dep.title}: ${dep.result?.take(1_000).orEmpty()}" }
        }
        val system = buildString {
            appendLine(agent.systemPrompt())
            AgentBridge.profilePrompt(agent.id).takeIf(String::isNotBlank)?.let { appendLine(it) }
            AgentBridge.recallContext(context, agent.id, "${project.goal} ${task.title}")
                .takeIf(String::isNotBlank)?.let {
                    appendLine("من ذاكرتك السابقة:")
                    appendLine(it)
                }
            appendLine("تعمل في مشروع مشترك: مساحتك agents/${agent.id}/ والمشترك shared/. لا تعدّل مساحات زملائك.")
            appendLine(AgentToolCallParser.specForPrompt())
        }.trimEnd()
        val basePrompt = buildString {
            appendLine("هدف المشروع: ${project.goal}")
            appendLine("مهمتك (${task.id}): ${task.title}")
            if (task.detail.isNotBlank()) appendLine("التفاصيل: ${task.detail}")
            if (dependencyResults.isNotEmpty()) {
                appendLine("نتائج المهام المعتمد عليها:")
                dependencyResults.forEach { appendLine(it) }
            }
            appendLine("نفّذ بأدواتك واكتب ناتجك في ملفات مساحتك، ثم أنهِ بنتيجة نهائية صادقة.")
            ToolSelector.hintFor("${task.title} ${task.detail}")
                .takeIf(String::isNotBlank)?.let { appendLine(it) }
            appendLine("اعمل بحلقة: plan أولاً، ثم تنفيذ بالأدوات، ثم verify، ثم finish مع files وverify_command إن أمكن.")
        }.trimEnd()

        val transcript = StringBuilder()
        var finalResult: String? = null
        val guard = LoopGuard()
        var lastAramInstructions = AgentBridge.aramInstructions(context, agent.id)
        var mistakeRecorded = false
        for (step in 1..limits.maxStepsPerTask) {
            if (stopped) error("أوقفه المستخدم")
            board.heartbeat(task.id, agent.id, limits.leaseMs)
            // Aram's direct instructions, picked up live between steps.
            val aramNow = AgentBridge.aramInstructions(context, agent.id)
            if (aramNow.isNotBlank() && aramNow != lastAramInstructions) {
                lastAramInstructions = aramNow
                transcript.appendLine("[تعليمات آرام المباشرة] ${aramNow.takeLast(1_000)}")
            }
            val prompt = if (transcript.isEmpty()) basePrompt
                else "$basePrompt\n\nملاحظات الأدوات حتى الآن:\n$transcript\nتابع من هنا."
            // Provider call with bounded retry on transient failures only.
            var reply: String? = null
            var failures = 0
            while (reply == null) {
                if (stopped) error("أوقفه المستخدم")
                val attempt = withContext(Dispatchers.IO) { runner.reply(agent, system, prompt) }
                attempt.fold(
                    onSuccess = { reply = it },
                    onFailure = { error ->
                        failures++
                        val message = error.message ?: "تعذّر رد الوكيل"
                        if (RetryPolicy.shouldRetry(message, failures)) {
                            ActivityBridge.publish(
                                agent.id, "TOOL",
                                "${task.id}: إعادة محاولة بعد فشل عابر ($message)", true
                            )
                            // backoff happens below via delay in coroutine scope
                            reply = RETRY_MARKER
                        } else {
                            error(message)
                        }
                    }
                )
                if (reply == RETRY_MARKER) {
                    reply = null
                    delay(RetryPolicy.backoffMs(failures))
                }
            }
            val replyText = reply ?: error("تعذّر رد الوكيل")
            val call = AgentToolCallParser.parse(replyText)
            if (call == null) {
                finalResult = replyText.trim()
                break
            }
            if (call.tool == "finish") {
                val claimed = call.args["result"]?.takeIf(String::isNotBlank) ?: replyText.trim()
                val verdict = verifyFinish(project, agent, agentDir, call, claimed)
                if (verdict.ok) {
                    finalResult = claimed
                    break
                }
                val problems = verdict.problems.joinToString("؛ ")
                ActivityBridge.publish(
                    agent.id, "TOOL", "${task.id}: فشل التحقق — $problems", true
                )
                if (step >= limits.maxStepsPerTask) {
                    // Honest close: report the unverified claim as such.
                    finalResult = claimed +
                        "\n\n[تحقق آلي: لم يكتمل — $problems]"
                    break
                }
                transcript.appendLine(
                    "[verify] رُفض الإنهاء: $problems أصلح المشكلة فعلياً بأدواتك ثم أعد finish."
                )
                continue
            }
            ActivityBridge.publish(agent.id, "TOOL", "${task.id}: ${call.tool}", true)
            val repeats = guard.record(call)
            val observation = executeTool(project, agent, agentDir, call)
            val failed = observation.startsWith("خطأ أداة") ||
                observation.startsWith("تعذّر") || observation.contains("رفض المستخدم")
            if (failed) {
                val failureCount = guard.recordFailure(call)
                if (failureCount >= 2 && !mistakeRecorded) {
                    mistakeRecorded = true
                    AgentBridge.recordMistake(
                        context, agent.id,
                        "أداة ${call.tool} فشلت $failureCount مرات: ${observation.take(300)}",
                        "تكرار نفس الاستدعاء الفاشل في مهمة ${task.id}",
                        "غيّر الوسائط أو الأداة بعد أول فشل",
                        "لا تكرر استدعاء أداة فاشلاً بنفس الوسائط"
                    )
                }
            }
            transcript.appendLine("[${call.tool}] ${observation.take(4_000)}")
            if (guard.isStagnant(call)) {
                transcript.appendLine(
                    "[تنبيه جمود] كررت ${call.tool} بنفس الوسائط $repeats مرات؛ " +
                        "غيّر الأسلوب أو الأداة الآن، أو اطلب إذناً/توضيحاً، ولا تكررها مجدداً."
                )
            }
            // Bound transcript growth so long loops stay within context.
            if (transcript.length > 24_000) {
                val tail = transcript.takeLast(16_000)
                transcript.setLength(0)
                transcript.appendLine("[قُصّت ملاحظات أقدم]").append(tail)
            }
        }
        return finalResult?.takeIf(String::isNotBlank)
            ?: "بلغت حد خطوات الأدوات (${limits.maxStepsPerTask}) دون نتيجة نهائية؛ آخر الملاحظات:\n${transcript.take(3_000)}"
    }

    /**
     * Deterministic finish verification: claimed files must exist (project
     * space, shared/, or the agent's computer) and an optional verification
     * command must exit 0 on the agent's computer (dangerous ones gated).
     */
    private suspend fun verifyFinish(
        project: WorkshopProject,
        agent: AgentPersona,
        agentDir: File,
        call: AgentToolCall,
        claimed: String
    ): FinishVerdict {
        val claimedFiles = FinishVerifier.parseClaimedFiles(call.args["files"])
        var verifyExit: Int? = null
        val verifyCommand = call.args["verify_command"]?.takeIf(String::isNotBlank)
        if (verifyCommand != null) {
            verifyExit = if (SensitiveActions.isDangerousCommand(verifyCommand) &&
                !gate.requestPermission(agent.id, "verify_command", verifyCommand)
            ) {
                -1
            } else {
                val output = AgentBridge.runCommand(
                    context, agent.id, verifyCommand, limits.commandTimeoutMs
                )
                Regex("""exitCode=(-?\d+)""").find(output.orEmpty())
                    ?.groupValues?.get(1)?.toIntOrNull() ?: -1
            }
        }
        return FinishVerifier.verify(claimed, claimedFiles, { path ->
            val inProject = when {
                path.startsWith("shared/") ->
                    ProjectPaths.resolveInside(store.sharedDir(project.id), path.removePrefix("shared/"))
                path.startsWith("agents/") ->
                    ProjectPaths.resolveInside(store.projectDir(project.id), path)
                path.startsWith("workspace/") || path.startsWith("projects/") -> null
                else -> ProjectPaths.resolveInside(agentDir, path)
            }
            inProject?.exists() == true ||
                context?.let { ctx ->
                    runCatching {
                        com.matheus.app.ai.computer.AgentComputers.forAgent(ctx, agent.id)
                            .exists(path)
                    }.getOrDefault(false)
                } == true
        }, verifyExit)
    }

    private suspend fun executeTool(
        project: WorkshopProject,
        agent: AgentPersona,
        agentDir: File,
        call: AgentToolCall
    ): String {
        val args = call.args
        fun arg(name: String): String = args[name]?.takeIf(String::isNotBlank)
            ?: error("وسيط $name مفقود لأداة ${call.tool}")
        // shared/… → shared dir; agents/… → project-relative read; else own workspace.
        fun resolve(path: String, forWrite: Boolean): File? = when {
            path.startsWith("shared/") ->
                ProjectPaths.resolveInside(store.sharedDir(project.id), path.removePrefix("shared/"))
            path.startsWith("agents/") && !forWrite ->
                ProjectPaths.resolveInside(store.projectDir(project.id), path)
            path.startsWith("agents/") ->
                ProjectPaths.resolveInside(agentDir, path.removePrefix("agents/${agent.id}/"))
                    .takeIf { path.startsWith("agents/${agent.id}/") }
            else -> ProjectPaths.resolveInside(agentDir, path)
        }
        // Batch 14 item 3 root-cause fix: project tools wrote files
        // silently into workshop-projects/, so the agent's computer
        // screen (agent-computers/) looked empty while he worked.
        // Every tool call now publishes a live event, and written
        // files are mirrored into his real computer workspace.
        val toolKind = when {
            call.tool.startsWith("web_") ->
                com.matheus.app.ai.computer.ComputerEventKind.WEB
            call.tool == "run_command" || call.tool == "ssh_run" ->
                com.matheus.app.ai.computer.ComputerEventKind.COMMAND
            call.tool.contains("file") || call.tool.contains("computer_") ||
                call.tool in setOf("mkdir", "tree", "list_files", "search_files") ->
                com.matheus.app.ai.computer.ComputerEventKind.FILE_OP
            else -> com.matheus.app.ai.computer.ComputerEventKind.USING_COMPUTER
        }
        com.matheus.app.ai.computer.AgentActivityBus.publish(
            agent.id, toolKind,
            "${call.tool}: " + (args["path"] ?: args["command"] ?: args["url"]
                ?: args["query"] ?: "").take(140),
            com.matheus.app.ai.computer.EventStatus.RUNNING,
            phase = com.matheus.app.ai.computer.AgentPhase.EXECUTING,
            tool = call.tool,
            url = args["url"],
            filePath = args["path"]
        )
        val outcome = runCatching {
            when (call.tool) {
                "write_file", "append_file" -> {
                    val path = arg("path")
                    val target = resolve(path, forWrite = true)
                        ?: error("مسار خارج مساحتك المسموحة: $path")
                    val content = args["content"] ?: error("وسيط content مفقود")
                    if (!fileLocks.acquire(target.absolutePath, agent.id, 60_000, limits.fileLockWaitMs)) {
                        error("الملف $path مقفل من وكيل آخر حالياً؛ جرّب لاحقاً أو اكتب في مساحتك")
                    }
                    try {
                        target.parentFile?.mkdirs()
                        if (call.tool == "append_file" && target.isFile) {
                            target.appendText(content, Charsets.UTF_8)
                        } else {
                            target.writeText(content, Charsets.UTF_8)
                        }
                    } finally {
                        fileLocks.release(target.absolutePath, agent.id)
                    }
                    "كُتب $path (${target.length()} بايت)"
                }
                "read_file" -> {
                    val path = arg("path")
                    val target = resolve(path, forWrite = false) ?: error("مسار غير مسموح: $path")
                    if (!target.isFile) "الملف غير موجود: $path"
                    else if (target.length() > 512 * 1024) "الملف كبير (${target.length()} بايت)؛ اقرأ جزءاً بأمر"
                    else target.readText(Charsets.UTF_8).take(12_000)
                }
                "list_files" -> {
                    val path = args["path"]?.takeIf(String::isNotBlank) ?: "."
                    val base = if (path == ".") store.projectDir(project.id)
                        else resolve(path, forWrite = false) ?: error("مسار غير مسموح: $path")
                    if (!base.exists()) "غير موجود: $path"
                    else base.walkTopDown().maxDepth(4)
                        .filter { it.isFile }
                        .take(200)
                        .joinToString("\n") { it.relativeTo(store.projectDir(project.id)).path }
                        .ifBlank { "لا ملفات بعد" }
                }
                "search_files" -> searchProjectFiles(project, arg("query"))
                "delete_file" -> {
                    val path = arg("path")
                    val target = resolve(path, forWrite = true) ?: error("مسار غير مسموح: $path")
                    if (!gate.requestPermission(agent.id, "delete_file", "حذف $path من مشروع ${project.title}")) {
                        "رفض المستخدم حذف $path؛ لم يُحذف شيء."
                    } else if (!fileLocks.acquire(target.absolutePath, agent.id, 60_000, limits.fileLockWaitMs)) {
                        "الملف مقفل من وكيل آخر؛ لم يُحذف."
                    } else {
                        try {
                            if (target.isFile && target.delete()) "حُذف $path" else "تعذّر حذف $path"
                        } finally {
                            fileLocks.release(target.absolutePath, agent.id)
                        }
                    }
                }
                "run_command" -> {
                    val command = arg("command")
                    if (SensitiveActions.isDangerousCommand(command) &&
                        !gate.requestPermission(agent.id, "run_dangerous_command", command)
                    ) {
                        "رفض المستخدم تنفيذ الأمر الخطر؛ لم يُنفَّذ."
                    } else {
                        AgentBridge.runCommand(context, agent.id, command, limits.commandTimeoutMs)
                            ?: AgentBridge.COMPUTER_UNAVAILABLE
                    }
                }
                "computer_list" -> AgentBridge.computerList(context, agent.id, args["path"].orEmpty())
                "computer_read" -> AgentBridge.computerRead(context, agent.id, arg("path"))
                "computer_write" -> AgentBridge.computerWrite(
                    context, agent.id, arg("path"), args["content"] ?: error("وسيط content مفقود")
                )
                "computer_search" -> AgentBridge.computerSearch(context, agent.id, arg("query"))
                "web_search" -> internetTools?.invoke(
                    agent.id, "web_search", mapOf("query" to arg("query"))
                ) ?: internetTool?.invoke(agent.id, arg("query"))
                    ?: "أداة الإنترنت غير مربوطة في هذا التنفيذ؛ لم يُجرَ بحث."
                "ask_user" -> gate.askUser(agent.id, arg("question"))
                    ?: "لم يرد المستخدم (مهلة أو رفض)؛ تابع بأفضل افتراض معقول واذكره في نتيجتك."
                "request_permission" -> {
                    val action = arg("action")
                    if (gate.requestPermission(agent.id, action, args["detail"].orEmpty())) {
                        "وافق المستخدم على: $action"
                    } else "رفض المستخدم: $action"
                }
                "plan" -> {
                    val steps = arg("steps")
                    com.matheus.app.ai.computer.AgentActivityBus.publish(
                        agent.id,
                        com.matheus.app.ai.computer.ComputerEventKind.PLAN,
                        steps.lineSequence().firstOrNull().orEmpty().take(160),
                        com.matheus.app.ai.computer.EventStatus.RUNNING,
                        phase = com.matheus.app.ai.computer.AgentPhase.PLANNING,
                        tool = "plan"
                    )
                    "سُجّلت خطتك:\n${steps.take(2_000)}\nنفّذها خطوة خطوة ثم تحقق قبل finish."
                }
                "verify" -> {
                    val files = FinishVerifier.parseClaimedFiles(args["files"])
                    val command = args["command"]?.takeIf(String::isNotBlank)
                    val synthetic = AgentToolCall(
                        "finish",
                        buildMap {
                            put("result", "تحقق وسيط من الوكيل قبل الإنهاء النهائي")
                            if (files.isNotEmpty()) put("files", files.joinToString(","))
                            if (command != null) put("verify_command", command)
                        }
                    )
                    val verdict = verifyFinish(
                        project, agent, agentDir, synthetic,
                        "تحقق وسيط من الوكيل قبل الإنهاء النهائي"
                    )
                    com.matheus.app.ai.computer.AgentActivityBus.publish(
                        agent.id,
                        com.matheus.app.ai.computer.ComputerEventKind.VERIFY,
                        if (verdict.ok) "التحقق ناجح" else "التحقق فشل: ${verdict.problems.joinToString("؛ ")}",
                        if (verdict.ok) com.matheus.app.ai.computer.EventStatus.DONE
                        else com.matheus.app.ai.computer.EventStatus.FAILED,
                        phase = com.matheus.app.ai.computer.AgentPhase.VERIFYING,
                        tool = "verify"
                    )
                    if (verdict.ok) "التحقق الحتمي ناجح: الملفات موجودة" +
                        (if (command != null) " وأمر الفحص نجح (exit=0)." else ".")
                    else "التحقق الحتمي فشل: ${verdict.problems.joinToString("؛ ")} أصلح ثم أعد التحقق."
                }
                "edit_file" -> {
                    val path = arg("path")
                    val target = resolve(path, forWrite = true)
                        ?: error("مسار خارج مساحتك المسموحة: $path")
                    val find = arg("find")
                    val replace = args["replace"] ?: error("وسيط replace مفقود")
                    if (!target.isFile) "الملف غير موجود: $path"
                    else if (!fileLocks.acquire(target.absolutePath, agent.id, 60_000, limits.fileLockWaitMs)) {
                        "الملف $path مقفل من وكيل آخر حالياً؛ جرّب لاحقاً."
                    } else {
                        try {
                            val original = target.readText(Charsets.UTF_8)
                            val count = original.split(find).size - 1
                            if (count > 0) {
                                target.writeText(original.replace(find, replace), Charsets.UTF_8)
                            }
                            if (count == 0) "لم يُعثر على النص في $path؛ لم يتغيّر شيء."
                            else "حُرّر $path ($count استبدال)"
                        } finally {
                            fileLocks.release(target.absolutePath, agent.id)
                        }
                    }
                }
                "mkdir" -> {
                    val path = arg("path")
                    val target = resolve(path, forWrite = true)
                        ?: error("مسار خارج مساحتك المسموحة: $path")
                    target.mkdirs()
                    "أُنشئ المجلد $path"
                }
                "tree" -> {
                    val path = args["path"]?.takeIf(String::isNotBlank) ?: "."
                    val base = if (path == ".") store.projectDir(project.id)
                        else resolve(path, forWrite = false) ?: error("مسار غير مسموح: $path")
                    if (!base.exists()) "غير موجود: $path"
                    else base.walkTopDown().maxDepth(4)
                        .filter { it.name != "project.json" }
                        .take(300)
                        .joinToString("\n") { file ->
                            val rel = file.relativeTo(store.projectDir(project.id)).path
                            if (file.isDirectory) "$rel/" else "$rel (${file.length()} بايت)"
                        }.ifBlank { "لا ملفات بعد" }.take(6_000)
                }
                "computer_append" -> AgentBridge.computerAppend(
                    context, agent.id, arg("path"), args["content"] ?: error("وسيط content مفقود")
                )
                "computer_edit" -> AgentBridge.computerEdit(
                    context, agent.id, arg("path"), arg("find"),
                    args["replace"] ?: error("وسيط replace مفقود")
                )
                "computer_delete" -> {
                    val path = arg("path")
                    if (!gate.requestPermission(
                            agent.id, "delete_file", "حذف $path من كمبيوتر الوكيل"
                        )
                    ) {
                        "رفض المستخدم حذف $path؛ لم يُحذف شيء."
                    } else {
                        AgentBridge.computerDelete(context, agent.id, path)
                    }
                }
                "computer_analyze" -> AgentBridge.computerAnalyze(context, agent.id)
                "computer_tree" -> AgentBridge.computerTree(context, agent.id, args["path"].orEmpty())
                "computer_hash" -> AgentBridge.computerHash(context, agent.id, arg("path"))
                "computer_mkdir" -> AgentBridge.computerMkdir(context, agent.id, arg("path"))
                "computer_move" -> AgentBridge.computerMoveCopy(
                    context, agent.id, arg("from"), arg("to"), move = true
                )
                "computer_copy" -> AgentBridge.computerMoveCopy(
                    context, agent.id, arg("from"), arg("to"), move = false
                )
                "web_open", "web_inspect", "web_download", "web_apis", "web_openapi" -> {
                    val url = arg("url")
                    internetTools?.invoke(agent.id, call.tool, mapOf("url" to url))
                        ?: "أدوات الإنترنت الكاملة غير مربوطة في هذا التنفيذ؛ لم يُفتح $url."
                }
                "ssh_run" -> {
                    val command = arg("command")
                    if (sshTool == null) {
                        "الكمبيوتر البعيد SSH غير مربوط في هذا التنفيذ؛ لم يُنفَّذ شيء."
                    } else if (!gate.requestPermission(
                            agent.id, "ssh_run",
                            "تنفيذ على الكمبيوتر البعيد SSH: $command"
                        )
                    ) {
                        "رفض المستخدم تنفيذ SSH؛ لم يُنفَّذ شيء على الكمبيوتر البعيد."
                    } else {
                        sshTool.invoke(agent.id, command)
                    }
                }
                "remember" -> {
                    AgentBridge.remember(context, agent.id, "lesson", arg("text"), importance = 4)
                    "حُفظ في ذاكرتك."
                }
                in GitHubTools.TOOL_NAMES -> GitHubTools.execute(github, agent.id, call.tool, args)
                in ConnectorTools.TOOL_NAMES -> {
                    val ctx = context
                    if (ctx == null) "أدوات الموصّلات تحتاج سياق التطبيق؛ لم يُنفَّذ شيء."
                    else ConnectorTools.execute(ctx, agent.id, call.tool, args, gate)
                }
                else -> "أداة غير معروفة: ${call.tool}"
            }
        }.getOrElse { error -> "خطأ أداة ${call.tool}: ${error.message ?: error.javaClass.simpleName}" }
        val failed = outcome.startsWith("خطأ أداة") || outcome.startsWith("رفض المستخدم")
        // Mirror real written files into the agent's own computer so
        // his live screen shows the code/files he is producing.
        val mirrorContext = context
        if (!failed && mirrorContext != null &&
            call.tool in setOf("write_file", "append_file", "edit_file")
        ) {
            runCatching {
                val path = args["path"].orEmpty()
                val src = resolve(path, forWrite = true)
                if (src != null && src.isFile) {
                    val computer = com.matheus.app.ai.computer.AgentComputers
                        .forAgent(mirrorContext, agent.id)
                    val rel = path.removePrefix("shared/")
                        .removePrefix("agents/${agent.id}/")
                    val dest = java.io.File(
                        computer.workspaceDir(), "project/$rel"
                    )
                    dest.parentFile?.mkdirs()
                    src.copyTo(dest, overwrite = true)
                }
            }
        }
        com.matheus.app.ai.computer.AgentActivityBus.publish(
            agent.id, toolKind,
            outcome.lineSequence().firstOrNull().orEmpty().take(180),
            if (failed) com.matheus.app.ai.computer.EventStatus.FAILED
            else com.matheus.app.ai.computer.EventStatus.DONE,
            phase = com.matheus.app.ai.computer.AgentPhase.EXECUTING,
            tool = call.tool,
            url = args["url"],
            filePath = args["path"]
        )
        return outcome
    }

    private fun searchProjectFiles(project: WorkshopProject, query: String): String {
        val root = store.projectDir(project.id)
        val matches = mutableListOf<String>()
        root.walkTopDown().maxDepth(5)
            .filter { it.isFile && it.length() in 1..512 * 1024 && it.name != "project.json" }
            .forEach { file ->
                if (matches.size >= 50) return@forEach
                runCatching {
                    file.readLines(Charsets.UTF_8).forEachIndexed { index, line ->
                        if (matches.size < 50 && line.contains(query, ignoreCase = true)) {
                            matches += "${file.relativeTo(root).path}:${index + 1}: ${line.trim().take(200)}"
                        }
                    }
                }
            }
        return matches.joinToString("\n").ifBlank { "لا نتائج لـ: $query" }
    }

    /** A different agent reviews the proposal; no independent reviewer = honest note. */
    private suspend fun reviewTask(
        project: WorkshopProject,
        board: TaskBoard,
        task: ProjectTask,
        coordinator: AgentPersona?,
        onEvent: (String) -> Unit
    ) {
        val reviewer = agents.firstOrNull { it.id != task.assigneeAgentId }
            ?: coordinator?.takeIf { it.id != task.assigneeAgentId }
        if (reviewer == null) {
            board.approveReview(task.id, "لا مراجع مستقل متاح (وكيل واحد)؛ قُبلت دون مراجعة مستقلة")
            return
        }
        ActivityBridge.publish(reviewer.id, "TASK_REVIEWING", "${task.id}: ${task.title}", true)
        val prompt = """
            راجع مقترح زميلك في مشروع «${project.title}».
            المهمة: ${task.title}
            ${task.detail}
            النتيجة المقترحة:
            ${task.result?.take(6_000).orEmpty()}
            إن كانت النتيجة صحيحة وكاملة أجب بكلمة «مقبول» ثم ملاحظة قصيرة.
            إن كانت ناقصة أو خاطئة أجب بكلمة «مرفوض» ثم السبب الدقيق وما يجب إصلاحه.
        """.trimIndent()
        val reply = withContext(Dispatchers.IO) {
            runner.reply(reviewer, reviewer.systemPrompt(), prompt)
        }
        reply.fold(
            onSuccess = { text ->
                val rejected = text.contains("مرفوض") ||
                    text.contains("REJECT", ignoreCase = true)
                if (rejected) {
                    board.rejectReview(task.id, text.trim().take(1_000))
                    onEvent("${reviewer.displayName} رفض ${task.id} وأعادها للتنفيذ")
                    ActivityBridge.publish(reviewer.id, "TASK_REJECTED", task.id, false)
                } else {
                    board.approveReview(task.id, text.trim().take(1_000))
                    onEvent("${reviewer.displayName} قبل ${task.id}")
                    ActivityBridge.publish(reviewer.id, "TASK_DONE", task.id, false)
                }
            },
            onFailure = { error ->
                board.approveReview(
                    task.id,
                    "تعذّرت المراجعة (${error.message ?: "خطأ"})؛ قُبلت دون مراجعة مكتملة"
                )
                onEvent("تعذّرت مراجعة ${task.id}: ${error.message}")
            }
        )
    }

    /** Coordinator verification: run a check script if the project produced one (gated). */
    private suspend fun verify(
        project: WorkshopProject,
        coordinator: AgentPersona?,
        onEvent: (String) -> Unit
    ): String {
        val candidates = listOf("shared/run_tests.sh", "shared/check.sh", "run_tests.sh", "check.sh")
            .map { File(store.projectDir(project.id), it) }
            .filter { it.isFile }
        val script = candidates.firstOrNull()
            ?: return "لا سكربت فحص (run_tests.sh/check.sh) في المشروع؛ لم يُشغَّل تحقق آلي."
        if (context == null || coordinator == null) {
            return "وُجد سكربت فحص ${script.name} لكن كمبيوتر المنسّق غير متاح في هذا السياق؛ لم يُشغَّل."
        }
        if (!gate.requestPermission(
                coordinator.id, "verify_command",
                "تشغيل سكربت الفحص ${script.absolutePath} للتحقق من مشروع ${project.title}"
            )
        ) {
            return "رفض المستخدم تشغيل سكربت الفحص؛ لم يُتحقق آلياً."
        }
        onEvent("جارٍ تشغيل سكربت الفحص ${script.name}…")
        val output = AgentBridge.runCommand(
            context, coordinator.id, "sh ${script.absolutePath}", limits.commandTimeoutMs
        ) ?: AgentBridge.COMPUTER_UNAVAILABLE
        return "ناتج سكربت الفحص ${script.name}:\n${output.take(4_000)}"
    }

    /** Coordinator merge: every agent's files + results + verification in one report. */
    private fun buildReport(
        project: WorkshopProject,
        tasks: List<ProjectTask>,
        verification: String
    ): String = buildString {
        appendLine("# تقرير مشروع: ${project.title}")
        appendLine()
        appendLine("الهدف: ${project.goal}")
        val done = tasks.count { it.status == ProjectTaskStatus.DONE }
        appendLine("المهام: $done/${tasks.size} اكتملت" +
            "، ${tasks.count { it.status == ProjectTaskStatus.FAILED }} فشلت" +
            "، ${tasks.count { it.status == ProjectTaskStatus.BLOCKED }} محظورة")
        appendLine()
        tasks.forEach { task ->
            val agentName = task.assigneeAgentId?.let { WorkshopAgents.byId(it)?.displayName } ?: "—"
            appendLine("## ${task.id}: ${task.title} [${task.status}] — $agentName (محاولات: ${task.attempts})")
            if (task.detail.isNotBlank()) appendLine(task.detail)
            task.result?.let { appendLine(it.take(4_000)) }
            task.reviewNote?.let { appendLine("ملاحظة المراجعة: ${it.take(1_000)}") }
            appendLine()
        }
        appendLine("## ملفات المشروع")
        val root = store.projectDir(project.id)
        root.walkTopDown().maxDepth(4).filter { it.isFile && it.name != "project.json" }
            .sortedBy { it.path }.take(300)
            .forEach { appendLine("- ${it.relativeTo(root).path} (${it.length()} بايت)") }
        appendLine()
        appendLine("## التحقق")
        appendLine(verification)
    }.trimEnd()
}
