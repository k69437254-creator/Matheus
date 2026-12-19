package com.matheus.app.ai.workshop

import com.matheus.app.ai.computer.AgentActivityBus
import com.matheus.app.ai.computer.ComputerEventKind
import com.matheus.app.ai.computer.EventStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Single concentrated bridge to the agent-computer package's activity bus:
 * maps workshop event names onto ComputerEventKind/EventStatus. Kinds with
 * no enum equivalent keep their name as a detail prefix so nothing is lost.
 */
internal object ActivityBridge {
    fun publish(agentId: String, kind: String, detail: String, running: Boolean) {
        val eventKind = when (kind) {
            "NEEDS_PERMISSION" -> ComputerEventKind.NEEDS_PERMISSION
            "QUESTION" -> ComputerEventKind.QUESTION
            "TASK_DONE", "PROJECT_DONE" -> ComputerEventKind.TASK_DONE
            "TOOL", "COMMAND" -> ComputerEventKind.COMMAND
            "TASK_FAILED", "AGENT_UNAVAILABLE", "PERMISSION_DENIED",
            "PERMISSION_TIMEOUT", "TASK_REJECTED" -> ComputerEventKind.ERROR
            "PERMISSION_GRANTED", "QUESTION_ANSWERED" -> ComputerEventKind.IDLE
            else -> ComputerEventKind.USING_COMPUTER
        }
        val status = when {
            running -> EventStatus.RUNNING
            eventKind == ComputerEventKind.ERROR -> EventStatus.FAILED
            else -> EventStatus.DONE
        }
        val fullDetail = if (kind in setOf(
                "NEEDS_PERMISSION", "QUESTION", "TASK_DONE", "TOOL"
            )
        ) detail else "[$kind] $detail"
        runCatching { AgentActivityBus.publish(agentId, eventKind, fullDetail, status) }
    }
}

enum class PendingKind { PERMISSION, QUESTION }

/** One request waiting for Aram's decision; the UI renders [PermissionGate.pending]. */
data class PendingPermission(
    val id: String,
    val agentId: String,
    val kind: PendingKind,
    /** Machine action name for PERMISSION (e.g. "github_pr"), question text for QUESTION. */
    val action: String,
    val detail: String,
    val createdAt: Long,
    val expiresAt: Long?
)

/**
 * Permission gate between agents and sensitive actions. An agent coroutine
 * suspends in [requestPermission]/[askUser] until the UI calls
 * [approve]/[deny]/[answer], the optional timeout elapses (denied / null),
 * or the coroutine is cancelled. Every request is published on
 * [AgentActivityBus] as NEEDS_PERMISSION / QUESTION so the UI can surface it
 * even when the workshop screen is not open.
 */
class PermissionGate(
    private val defaultTimeoutMs: Long? = 10 * 60_000L,
    private val publish: (agentId: String, kind: String, detail: String, running: Boolean) -> Unit =
        { agentId, kind, detail, running -> ActivityBridge.publish(agentId, kind, detail, running) },
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val lock = Any()
    private val waiters = mutableMapOf<String, CompletableDeferred<Any?>>()
    private val _pending = MutableStateFlow<List<PendingPermission>>(emptyList())

    /** Live list of requests waiting for the user; read by the UI. */
    val pending: StateFlow<List<PendingPermission>> = _pending.asStateFlow()

    /**
     * Ask the user to approve [action] (with human-readable [detail]).
     * Returns true only on explicit approval; timeout/cancel/deny = false.
     */
    suspend fun requestPermission(
        agentId: String,
        action: String,
        detail: String,
        timeoutMs: Long? = defaultTimeoutMs
    ): Boolean {
        val result = awaitDecision(agentId, PendingKind.PERMISSION, action, detail, timeoutMs)
        return result == true
    }

    /**
     * Ask the user a question and suspend until they answer.
     * Returns the answer text, or null on timeout/deny/cancel.
     */
    suspend fun askUser(
        agentId: String,
        question: String,
        timeoutMs: Long? = defaultTimeoutMs
    ): String? {
        val result = awaitDecision(agentId, PendingKind.QUESTION, question, "", timeoutMs)
        return result as? String
    }

    /** UI: approve a pending PERMISSION request. False if unknown/already resolved. */
    fun approve(id: String): Boolean = resolve(id, true, "PERMISSION_GRANTED")

    /** UI: deny a pending request (permission refused / question unanswered). */
    fun deny(id: String): Boolean = resolve(id, null, "PERMISSION_DENIED")

    /** UI: answer a pending QUESTION request. False if unknown/already resolved. */
    fun answer(id: String, text: String): Boolean = resolve(id, text, "QUESTION_ANSWERED")

    /** Deny everything pending (e.g. user pressed stop). Returns how many were denied. */
    fun denyAll(): Int {
        val ids = synchronized(lock) { waiters.keys.toList() }
        return ids.count { deny(it) }
    }

    private suspend fun awaitDecision(
        agentId: String,
        kind: PendingKind,
        action: String,
        detail: String,
        timeoutMs: Long?
    ): Any? {
        val now = clock()
        val request = PendingPermission(
            id = UUID.randomUUID().toString(),
            agentId = agentId,
            kind = kind,
            action = action,
            detail = detail,
            createdAt = now,
            expiresAt = timeoutMs?.let { now + it }
        )
        val deferred = CompletableDeferred<Any?>()
        synchronized(lock) {
            waiters[request.id] = deferred
            _pending.value = _pending.value + request
        }
        publish(
            agentId,
            if (kind == PendingKind.PERMISSION) "NEEDS_PERMISSION" else "QUESTION",
            if (detail.isBlank()) action else "$action — $detail",
            true
        )
        return try {
            val result = if (timeoutMs == null) deferred.await()
                else withTimeoutOrNull(timeoutMs) { deferred.await() }
            if (result == null && timeoutMs != null && !deferred.isCompleted) {
                publish(agentId, "PERMISSION_TIMEOUT", action, false)
            }
            result
        } finally {
            synchronized(lock) {
                waiters.remove(request.id)
                _pending.value = _pending.value.filterNot { it.id == request.id }
            }
        }
    }

    private fun resolve(id: String, value: Any?, eventKind: String): Boolean {
        val (deferred, request) = synchronized(lock) {
            val waiter = waiters.remove(id) ?: return false
            val pendingRequest = _pending.value.firstOrNull { it.id == id }
            _pending.value = _pending.value.filterNot { it.id == id }
            waiter to pendingRequest
        }
        val completed = deferred.complete(value)
        if (completed && request != null) {
            publish(request.agentId, eventKind, request.action, false)
        }
        return completed
    }

    companion object {
        /** Process-wide gate shared by the workshop, GitHub tools and the UI. */
        val shared = PermissionGate()
    }
}

/**
 * Pure classifier for actions that must pass through [PermissionGate]:
 * destructive shell commands, deletions, and external writes (GitHub
 * branch/commit/PR/push). Read-only work never needs permission.
 */
object SensitiveActions {
    private val dangerousPatterns = listOf(
        Regex("""\brm\s+(-[a-z]*[rf][a-z]*\s+)+(/|~|\*|\.)"""),
        Regex("""\brm\s+-[a-z]*r[a-z]*f"""),
        Regex("""\bmkfs(\.| )"""),
        Regex("""\bdd\b[^|]*\bof=/dev/"""),
        Regex(""">\s*/dev/(sd|mmcblk|nvme|hd)"""),
        Regex("""\b(shutdown|reboot|halt|poweroff)\b"""),
        Regex("""\bchmod\s+-R\s+0?777\s+/"""),
        Regex("""\bchown\s+-R\b[^|]*\s+/\s*$"""),
        Regex("""\bgit\s+push\b[^|]*--force"""),
        Regex("""\bdrop\s+(table|database)\b"""),
        Regex("""\btruncate\s+table\b"""),
        Regex("""\bformat\s+[a-z]:"""),
        Regex("""\b(del|rd|rmdir)\s+/[sq]"""),
        Regex(""":\s*\(\s*\)\s*\{"""), // fork bomb
        Regex("""\b(curl|wget)\b[^|]*\|\s*(sudo\s+)?(sh|bash)\b"""),
        Regex("""\bsudo\b"""),
        Regex("""\bsetenforce\s+0\b"""),
        Regex("""\bwipefs\b"""),
        Regex("""\bfdisk\b|\bparted\b""")
    )

    fun isDangerousCommand(command: String): Boolean {
        val normalized = command.lowercase().trim()
        if (normalized.isEmpty()) return false
        return dangerousPatterns.any { it.containsMatchIn(normalized) }
    }

    private val gatedActions = setOf(
        "github_branch", "github_commit", "github_pr", "github_push",
        "delete_file", "delete", "run_dangerous_command", "verify_command"
    )

    fun requiresPermission(action: String): Boolean {
        val normalized = action.lowercase().trim()
        return normalized in gatedActions ||
            normalized.startsWith("github_") && normalized !in setOf("github_repos", "github_read", "github_tree", "github_user")
    }
}
