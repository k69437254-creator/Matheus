package com.matheus.app.ai.computer

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * «كمبيوتر خاص حقيقي» لكل وكيل في ورشة Matheus.
 *
 * لكل agentId مساحة دائمة معزولة تحت filesDir/agent-computers/<agentId>/
 * فيها workspace/ وprojects/ وlogs/ وmemory/. التيرمنال حقيقي: عملية
 * /system/bin/sh -c داخل مجلد العمل بمخرجات حيّة سطراً بسطر.
 *
 * حدود أندرويد الصادقة: هذا Shell النظام (toybox) بصلاحيات التطبيق نفسه،
 * لا root ولا حاوية ولا نظام لينكس كامل؛ الأوامر المتاحة هي ما يوفره
 * /system/bin (ls/cat/grep/find/echo...) وأي ثنائيات يضعها الوكيل في
 * مساحته. العزل هنا عزل مسارات وسياسة أوامر، لا عزل نواة.
 */

// ---------------------------------------------------------------- events

enum class ComputerEventKind {
    USING_COMPUTER, TASK_DONE, NEEDS_PERMISSION, QUESTION, IDLE,
    COMMAND, FILE_OP, ERROR,
    /** Agent declared/updated its plan (plan → execute → verify → retry). */
    PLAN,
    /** Deterministic verification of a claimed result is running/passed/failed. */
    VERIFY,
    /** Real web activity through the internet engine (search/open/inspect). */
    WEB,
    /** A file was downloaded onto the agent's computer (never executed). */
    DOWNLOAD,
    /** Agent-to-agent discussion activity (autonomous or requested). */
    DISCUSSION
}

enum class EventStatus { RUNNING, DONE, FAILED }

/** Loop phase an event belongs to, so the live screen can show where the agent is. */
enum class AgentPhase { PLANNING, EXECUTING, VERIFYING, RETRYING, DISCUSSING, WAITING, IDLE }

data class ComputerEvent(
    val agentId: String,
    val kind: ComputerEventKind,
    val detail: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val status: EventStatus = EventStatus.RUNNING,
    val phase: AgentPhase? = null,
    /** Tool name that produced the event (run_command, web_search, …). */
    val tool: String? = null,
    /** Real URL the agent searched/opened/downloaded, when any. */
    val url: String? = null,
    /** Workspace-relative file the event touched, when any. */
    val filePath: String? = null
)

/** One streamed terminal line from an agent's real shell (or a manual command). */
data class TerminalLine(
    val agentId: String,
    val text: String,
    val isCommand: Boolean = false,
    val isError: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Live terminal stream for every agent computer: command echoes and output
 * lines are published the moment the shell produces them, so Aram watches
 * the agent's terminal in real time — not a summary after the fact.
 * Secrets are redacted before publishing.
 */
object AgentTerminalBus {
    private const val MAX_LINES = 800
    private val _lines = MutableStateFlow<List<TerminalLine>>(emptyList())
    val lines: StateFlow<List<TerminalLine>> = _lines.asStateFlow()

    fun publish(line: TerminalLine) {
        _lines.update { (it + line).takeLast(MAX_LINES) }
    }

    fun publish(agentId: String, text: String, isCommand: Boolean = false, isError: Boolean = false) =
        publish(TerminalLine(agentId, SecretRedactor.redact(text), isCommand, isError))

    fun linesFor(agentId: String): List<TerminalLine> =
        _lines.value.filter { it.agentId == agentId }

    fun clear(agentId: String? = null) {
        _lines.update { list ->
            if (agentId == null) emptyList() else list.filterNot { it.agentId == agentId }
        }
    }
}

/**
 * ناقل نشاط مشترك يقرأه الـUI لعرض ما يفعله كل وكيل الآن
 * (يستخدم كمبيوتره / أنهى / يحتاج إذناً / عنده سؤال / خامل).
 */
object AgentActivityBus {
    private const val MAX_EVENTS = 200
    private val _events = MutableStateFlow<List<ComputerEvent>>(emptyList())
    val events: StateFlow<List<ComputerEvent>> = _events.asStateFlow()

    private val _latestByAgent = MutableStateFlow<Map<String, ComputerEvent>>(emptyMap())
    val latestByAgent: StateFlow<Map<String, ComputerEvent>> = _latestByAgent.asStateFlow()

    fun publish(event: ComputerEvent) {
        _events.update { (it + event).takeLast(MAX_EVENTS) }
        _latestByAgent.update { it + (event.agentId to event) }
    }

    fun publish(
        agentId: String,
        kind: ComputerEventKind,
        detail: String,
        status: EventStatus = EventStatus.RUNNING,
        phase: AgentPhase? = null,
        tool: String? = null,
        url: String? = null,
        filePath: String? = null
    ) = publish(
        ComputerEvent(
            agentId, kind, SecretRedactor.redact(detail),
            status = status, phase = phase, tool = tool, url = url, filePath = filePath
        )
    )

    fun stateFor(agentId: String): ComputerEvent? = _latestByAgent.value[agentId]

    fun eventsFor(agentId: String): List<ComputerEvent> =
        _events.value.filter { it.agentId == agentId }

    /** True while the agent's latest event says work is in flight. */
    fun isBusy(agentId: String): Boolean {
        val latest = stateFor(agentId) ?: return false
        return latest.status == EventStatus.RUNNING &&
            latest.kind != ComputerEventKind.IDLE
    }

    /** Real URLs this agent searched/opened/downloaded, newest first. */
    fun urlsFor(agentId: String): List<String> =
        eventsFor(agentId).mapNotNull { it.url }.reversed().distinct()

    fun clear(agentId: String? = null) {
        if (agentId == null) {
            _events.value = emptyList()
            _latestByAgent.value = emptyMap()
        } else {
            _events.update { list -> list.filterNot { it.agentId == agentId } }
            _latestByAgent.update { it - agentId }
        }
    }
}

// ---------------------------------------------------------------- results

data class CommandResult(
    val command: String,
    val exitCode: Int?,
    val output: String,
    val timedOut: Boolean,
    val blockedReason: String?,
    val durationMs: Long,
    val truncated: Boolean
) {
    val ok: Boolean get() = blockedReason == null && !timedOut && exitCode == 0
}

data class FileEntry(
    val relPath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val modifiedMs: Long
)

data class SearchHit(val relPath: String, val lineNumber: Int, val line: String)

data class WorkspaceAnalysis(
    val totalFiles: Int,
    val totalBytes: Long,
    val totalLines: Long,
    val filesByExtension: Map<String, Int>,
    val largestFiles: List<FileEntry>
)

/** Live-desktop snapshot: everything derived from the real computer/bus. */
data class ComputerSnapshot(
    val agentId: String,
    val runningCommand: String?,
    val analysis: WorkspaceAnalysis?,
    val recentFiles: List<FileEntry>,
    val latestEvent: ComputerEvent?,
    val urls: List<String>
)

// ---------------------------------------------------------------- pure safety

/** منطق مسارات نقي قابل للاختبار دون أندرويد. */
object SandboxPaths {
    private val AGENT_ID = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")

    fun sanitizeAgentId(agentId: String): String {
        val id = agentId.trim()
        require(id.matches(AGENT_ID) && !id.contains("..")) { "معرّف وكيل غير صالح: $agentId" }
        return id
    }

    /**
     * يحلّ مساراً نسبياً داخل [root] ويرفض: المسارات المطلقة، مقاطع «..»،
     * وروابط رمزية تهرب خارج الجذر (التحقق على المسار القانوني canonical).
     */
    fun resolve(root: File, rel: String): File {
        require(!rel.contains('\u0000')) { "مسار غير صالح" }
        val trimmed = rel.trim().replace('\\', '/')
        require(!trimmed.startsWith("/")) { "المسارات المطلقة ممنوعة داخل كمبيوتر الوكيل: $rel" }
        val segments = trimmed.split('/').filter { it.isNotEmpty() && it != "." }
        require(segments.none { it == ".." }) { "الخروج من مساحة الوكيل ممنوع (..): $rel" }
        val rootCanonical = root.canonicalFile
        val target = if (segments.isEmpty()) rootCanonical
        else File(rootCanonical, segments.joinToString("/")).canonicalFile
        require(
            target == rootCanonical ||
                target.path.startsWith(rootCanonical.path + File.separator)
        ) { "المسار يهرب خارج مساحة الوكيل: $rel" }
        return target
    }

    fun relativeTo(root: File, file: File): String {
        val rootPath = root.canonicalFile.path
        val path = file.canonicalFile.path
        return if (path == rootPath) "." else path.removePrefix(rootPath + File.separator)
    }
}

/**
 * حارس أوامر: يسمح بـShell النظام الحقيقي كاملاً داخل مساحة الوكيل،
 * ويحظر فقط ما يدمّر النظام خارج الـsandbox. قائمة الحظر الموثقة:
 *  - rm تكراري قسري على / أو ~ أو $HOME أو .. أو أي مسار مطلق خارج الجذر
 *  - mkfs/mke2fs/fdisk/parted/wipefs/blkdiscard/flash_image (تهيئة/تقسيم)
 *  - dd أو shred أو إعادة توجيه إلى أجهزة (/dev/...) أو أقسام نظام
 *  - reboot/shutdown/poweroff/halt/init 0|6 وMASTER_CLEAR (إعادة ضبط)
 *  - su/sudo (تصعيد صلاحية يخرج من هوية الـsandbox)
 *  - mount/umount/insmod/rmmod/fastboot
 *  - قنبلة fork ‏:(){ :|:& };:
 *  - chmod/chown تكراري على جذر النظام
 * هذا حارس سياسة لا جدار نواة: وكيل مصرّ على الالتفاف بترميزات غريبة
 * قد يتجاوزه، لكن صلاحيات العملية أصلاً صلاحيات التطبيق بلا root.
 */
object CommandGuard {
    private val ALWAYS_BLOCKED = setOf(
        "mkfs", "mke2fs", "mkfs.ext4", "mkfs.f2fs", "mkfs.vfat", "fdisk", "sfdisk",
        "parted", "wipefs", "blkdiscard", "flash_image", "reboot", "shutdown",
        "poweroff", "halt", "su", "sudo", "mount", "umount", "insmod", "rmmod",
        "fastboot", "mtd_debug", "nandwrite"
    )
    private val SYSTEM_PREFIXES = listOf(
        "/system", "/vendor", "/apex", "/etc", "/proc", "/sys", "/dev",
        "/data", "/sdcard", "/storage", "/product", "/odm"
    )
    private val REDIRECT_TO_SYSTEM =
        Regex(""">{1,2}\s*(/(?:system|vendor|apex|etc|proc|sys|dev|data|sdcard|storage|product|odm)\b[^\s;|&]*)""")

    /** يعيد سبب الحظر أو null إن كان الأمر مسموحاً. */
    fun check(command: String, sandboxRoot: String? = null): String? {
        val cmd = command.trim()
        if (cmd.isEmpty()) return "أمر فارغ"
        if (cmd.contains(":(){") || cmd.contains(":|:&")) return "قنبلة fork محظورة"
        if (cmd.contains("MASTER_CLEAR")) return "إعادة ضبط المصنع محظورة"
        REDIRECT_TO_SYSTEM.find(cmd)?.let {
            return "الكتابة خارج مساحة الوكيل محظورة: ${it.groupValues[1]}"
        }
        // كل مقطع مفصول بـ ; أو && أو || أو | أو & أو سطر جديد يُفحص وحده.
        val segments = cmd.split(Regex("""\|\||&&|[;|&\n]"""))
        for (segment in segments) {
            checkSegment(segment.trim(), sandboxRoot)?.let { return it }
        }
        return null
    }

    private fun checkSegment(segment: String, sandboxRoot: String?): String? {
        if (segment.isEmpty()) return null
        var tokens = segment.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        // تجاوز إسنادات البيئة البادئة مثل FOO=bar rm ...
        while (tokens.isNotEmpty() && tokens[0].matches(Regex("[A-Za-z_][A-Za-z0-9_]*=.*"))) {
            tokens = tokens.drop(1)
        }
        // تجاوز بادئات تنفيذ شفافة: command/exec/nohup/time/busybox/toybox
        while (tokens.isNotEmpty() &&
            tokens[0].substringAfterLast('/') in setOf("command", "exec", "nohup", "time", "busybox", "toybox")
        ) {
            tokens = tokens.drop(1)
        }
        if (tokens.isEmpty()) return null
        val program = tokens[0].substringAfterLast('/').trim('"', '\'')
        val args = tokens.drop(1).map { it.trim('"', '\'') }

        if (program in ALWAYS_BLOCKED) return "الأمر «$program» محظور: يمسّ النظام خارج مساحة الوكيل"
        if (program == "init" && args.firstOrNull() in setOf("0", "6")) {
            return "إيقاف/إعادة تشغيل النظام محظور"
        }
        if (program == "svc" && args.firstOrNull() == "power") return "التحكم بطاقة الجهاز محظور"
        if (program == "dd") {
            val of = args.firstOrNull { it.startsWith("of=") }?.removePrefix("of=")
            if (of != null && (of.startsWith("/dev/") || isSystemPath(of))) {
                return "dd إلى جهاز/قسم نظام محظور: $of"
            }
        }
        if (program == "shred" && args.any { it.startsWith("/dev/") || isSystemPath(it) }) {
            return "shred على جهاز/قسم نظام محظور"
        }
        if (program == "tee" && args.any { isSystemPath(it) }) {
            return "الكتابة خارج مساحة الوكيل محظورة (tee)"
        }
        if ((program == "chmod" || program == "chown") &&
            args.any { it == "-R" || it == "--recursive" } &&
            args.any { it == "/" || it == "/*" || isSystemPath(it) }
        ) {
            return "$program تكراري على النظام محظور"
        }
        if (program == "rm") return checkRm(args, sandboxRoot)
        return null
    }

    private fun checkRm(args: List<String>, sandboxRoot: String?): String? {
        val flags = args.filter { it.startsWith("-") }
        val targets = args.filter { !it.startsWith("-") }
        val recursive = flags.any {
            it == "--recursive" || (it.startsWith("-") && !it.startsWith("--") &&
                (it.contains('r') || it.contains('R')))
        }
        if (!recursive) {
            // حذف مفرد لملف نظام ما زال مدمراً خارج المساحة.
            targets.firstOrNull { isSystemPath(it) }?.let {
                return "حذف ملفات النظام محظور: $it"
            }
            return null
        }
        for (target in targets) {
            val t = target.removeSuffix("/")
            when {
                t.isEmpty() || t == "/" || t == "/*" || t == "~" || t == "~/" ||
                    t == "\$HOME" || t == "\${HOME}" || t.startsWith("~/") ||
                    t == ".." || t.startsWith("../") ->
                    return "rm تكراري على «$target» محظور: خارج مساحة الوكيل"
                t.startsWith("/") && !isInsideSandbox(t, sandboxRoot) ->
                    return "rm تكراري على مسار مطلق خارج مساحة الوكيل محظور: $target"
            }
        }
        return null
    }

    private fun isSystemPath(path: String): Boolean {
        val p = path.removeSuffix("/")
        return p == "/" || SYSTEM_PREFIXES.any { p == it || p.startsWith("$it/") }
    }

    private fun isInsideSandbox(path: String, sandboxRoot: String?): Boolean {
        if (sandboxRoot == null) return false
        val root = sandboxRoot.removeSuffix("/")
        return path == root || path.startsWith("$root/")
    }
}

// ---------------------------------------------------------------- computer

class AgentComputer(
    val root: File,
    val agentId: String,
    private val shellPath: String = "/system/bin/sh"
) {
    constructor(context: Context, agentId: String) : this(
        File(context.filesDir, "agent-computers/${SandboxPaths.sanitizeAgentId(agentId)}"),
        SandboxPaths.sanitizeAgentId(agentId)
    )

    @Volatile
    private var currentProcess: Process? = null

    private val _runningCommand = MutableStateFlow<String?>(null)
    /** The shell command executing right now on this computer, or null. */
    val runningCommand: StateFlow<String?> = _runningCommand.asStateFlow()
    val isRunning: Boolean get() = _runningCommand.value != null

    init {
        listOf("workspace", "projects", "logs", "memory").forEach {
            File(root, it).mkdirs()
        }
    }

    fun workspaceDir(): File = File(root, "workspace").apply { mkdirs() }
    fun projectsDir(): File = File(root, "projects").apply { mkdirs() }
    fun logsDir(): File = File(root, "logs").apply { mkdirs() }
    fun memoryDir(): File = File(root, "memory").apply { mkdirs() }

    // ------------------------------------------------------------ terminal

    /**
     * ينفّذ أمر Shell حقيقياً داخل workspace/ ويبثّ كل سطر مخرجات إلى
     * [onLine] فور وصوله (يُستدعى من خيط IO). مهلة قسرية، حدّ حجم
     * مخرجات، بيئة نظيفة، وحارس أوامر قبل التنفيذ.
     */
    suspend fun runCommand(
        command: String,
        timeoutMs: Long = 120_000,
        onLine: (String) -> Unit = {}
    ): CommandResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val blocked = CommandGuard.check(command, root.canonicalPath)
        if (blocked != null) {
            AgentActivityBus.publish(
                agentId, ComputerEventKind.ERROR, blocked, EventStatus.FAILED,
                phase = AgentPhase.EXECUTING, tool = "run_command"
            )
            AgentTerminalBus.publish(agentId, "\$ $command", isCommand = true)
            AgentTerminalBus.publish(agentId, "حُظر الأمر: $blocked", isError = true)
            logCommand(command, null, blocked)
            return@withContext CommandResult(
                command, null, "", timedOut = false, blockedReason = blocked,
                durationMs = System.currentTimeMillis() - started, truncated = false
            )
        }
        // Kind/detail prefix unchanged from before (UI + logs rely on them);
        // phase/tool are additive metadata for the live desktop.
        AgentActivityBus.publish(
            agentId, ComputerEventKind.USING_COMPUTER,
            "ينفّذ: ${command.take(120)}", EventStatus.RUNNING,
            phase = AgentPhase.EXECUTING, tool = "run_command"
        )
        AgentTerminalBus.publish(agentId, "\$ $command", isCommand = true)
        _runningCommand.value = command
        val builder = ProcessBuilder(shellPath, "-c", command)
            .directory(workspaceDir())
            .redirectErrorStream(true)
        builder.environment().apply {
            clear()
            put("PATH", "/system/bin:/system/xbin:/usr/bin:/bin")
            put("HOME", root.absolutePath)
            put("TMPDIR", File(root, "workspace/.tmp").apply { mkdirs() }.absolutePath)
            put("LANG", "C.UTF-8")
            put("AGENT_ID", agentId)
            put("AGENT_WORKSPACE", workspaceDir().absolutePath)
            put("AGENT_ROOT", root.absolutePath)
        }
        val process = try {
            builder.start()
        } catch (error: Exception) {
            _runningCommand.value = null
            AgentTerminalBus.publish(
                agentId, "تعذّر بدء الأمر: ${error.message ?: error.javaClass.simpleName}",
                isError = true
            )
            throw error
        }
        currentProcess = process
        // إغلاق stdin حتى لا يعلّق أمر ينتظر إدخالاً.
        runCatching { process.outputStream.close() }

        val scope = CoroutineScope(Dispatchers.IO)
        val reader = scope.async {
            val out = StringBuilder()
            var truncated = false
            runCatching {
                process.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        if (out.length < MAX_OUTPUT_CHARS) {
                            out.append(line).append('\n')
                        } else {
                            truncated = true // نكمل التصريف حتى لا يمتلئ الأنبوب
                        }
                        // بثّ حي لشاشة الكمبيوتر: كل سطر يصل آرام لحظياً.
                        AgentTerminalBus.publish(agentId, line)
                        runCatching { onLine(line) }
                    }
                }
            }
            out.toString() to truncated
        }

        val finished = process.waitFor(timeoutMs.coerceAtLeast(1_000), TimeUnit.MILLISECONDS)
        var timedOut = false
        if (!finished) {
            timedOut = true
            process.destroyForcibly()
            process.waitFor(5, TimeUnit.SECONDS)
        }
        // حفيد عملية قد يمسك الأنبوب بعد موت الأب؛ لا نعلّق للأبد.
        val (output, truncated) = runCatching {
            kotlinx.coroutines.withTimeoutOrNull(5_000) { reader.await() }
        }.getOrNull() ?: ("" to false)
        if (currentProcess === process) currentProcess = null
        if (_runningCommand.value == command) _runningCommand.value = null
        val exitCode = if (timedOut) null else runCatching { process.exitValue() }.getOrNull()
        val duration = System.currentTimeMillis() - started
        AgentTerminalBus.publish(
            agentId,
            if (timedOut) "[انتهت المهلة وأُوقف الأمر • ${duration}ms]"
            else "[exit=$exitCode • ${duration}ms]",
            isError = timedOut || exitCode != 0
        )
        val finalOutput = if (truncated) {
            output + "\n…[قُصّت المخرجات عند $MAX_OUTPUT_CHARS حرف]"
        } else output
        logCommand(command, exitCode, if (timedOut) "timeout" else null)
        if (timedOut) {
            AgentActivityBus.publish(
                agentId, ComputerEventKind.ERROR,
                "انتهت مهلة الأمر (${timeoutMs}ms): ${command.take(80)}", EventStatus.FAILED
            )
        } else if (exitCode == 0) {
            AgentActivityBus.publish(
                agentId, ComputerEventKind.TASK_DONE,
                "أنهى: ${command.take(120)}", EventStatus.DONE
            )
        } else {
            AgentActivityBus.publish(
                agentId, ComputerEventKind.ERROR,
                "فشل الأمر (exit=$exitCode): ${command.take(80)}", EventStatus.FAILED
            )
        }
        CommandResult(command, exitCode, finalOutput, timedOut, null, duration, truncated)
    }

    /** يوقف الأمر الجاري فوراً إن وجد. */
    fun stopCurrent() {
        currentProcess?.destroyForcibly()
        AgentActivityBus.publish(agentId, ComputerEventKind.IDLE, "أُوقف الأمر الجاري", EventStatus.DONE)
    }

    fun markIdle(detail: String = "خامل") =
        AgentActivityBus.publish(agentId, ComputerEventKind.IDLE, detail, EventStatus.DONE)

    fun askQuestion(question: String) =
        AgentActivityBus.publish(agentId, ComputerEventKind.QUESTION, question, EventStatus.RUNNING)

    fun requestPermission(detail: String) =
        AgentActivityBus.publish(agentId, ComputerEventKind.NEEDS_PERMISSION, detail, EventStatus.RUNNING)

    private fun logCommand(command: String, exitCode: Int?, note: String?) {
        runCatching {
            val line = "${System.currentTimeMillis()}\texit=${exitCode ?: "-"}" +
                (note?.let { "\t$it" } ?: "") +
                "\t${SecretRedactor.redact(command).replace('\n', ' ')}\n"
            File(logsDir(), "commands.log").appendText(line, Charsets.UTF_8)
        }
    }

    // ------------------------------------------------------------ files

    private fun resolve(rel: String): File = SandboxPaths.resolve(root, rel)

    fun listFiles(rel: String = "workspace"): List<FileEntry> {
        val dir = resolve(rel)
        require(dir.exists()) { "لا يوجد: $rel" }
        val children = if (dir.isDirectory) dir.listFiles()?.toList().orEmpty() else listOf(dir)
        return children
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            .map { entryOf(it) }
    }

    fun readFile(rel: String): String {
        val file = resolve(rel)
        require(file.isFile) { "ليس ملفاً: $rel" }
        val text = file.readText(Charsets.UTF_8)
        publishFileOp("قرأ $rel", rel)
        return if (text.length > MAX_READ_CHARS) {
            text.take(MAX_READ_CHARS) + "\n…[قُصّ عند $MAX_READ_CHARS حرف من ${text.length}]"
        } else text
    }

    fun writeFile(rel: String, content: String) {
        require(content.length <= MAX_WRITE_CHARS) { "المحتوى أكبر من حد الكتابة ($MAX_WRITE_CHARS حرف)" }
        val file = resolve(rel)
        require(file != root.canonicalFile) { "لا يمكن الكتابة على الجذر" }
        file.parentFile?.mkdirs()
        // إعادة التحقق بعد إنشاء المجلدات: رابط رمزي جديد قد يغيّر الوجهة.
        resolve(rel)
        file.writeText(content, Charsets.UTF_8)
        publishFileOp("كتب $rel (${content.length} حرف)", rel)
    }

    fun appendFile(rel: String, content: String) {
        val file = resolve(rel)
        file.parentFile?.mkdirs()
        resolve(rel)
        file.appendText(content, Charsets.UTF_8)
        publishFileOp("أضاف إلى $rel", rel)
    }

    /** استبدال نصي؛ يعيد عدد الاستبدالات. */
    fun editFile(rel: String, find: String, replace: String): Int {
        require(find.isNotEmpty()) { "نص البحث فارغ" }
        val file = resolve(rel)
        require(file.isFile) { "ليس ملفاً: $rel" }
        val original = file.readText(Charsets.UTF_8)
        val count = original.split(find).size - 1
        if (count > 0) file.writeText(original.replace(find, replace), Charsets.UTF_8)
        publishFileOp("حرّر $rel ($count استبدال)", rel)
        return count
    }

    fun deleteFile(rel: String): Boolean {
        val file = resolve(rel)
        val protectedDirs = listOf("workspace", "projects", "logs", "memory")
            .map { File(root, it).canonicalFile }
        require(file != root.canonicalFile && file !in protectedDirs) {
            "لا يمكن حذف مجلدات الكمبيوتر الأساسية"
        }
        if (!file.exists()) return false
        val ok = file.deleteRecursively()
        publishFileOp("حذف $rel", rel)
        return ok
    }

    /** بحث نصي في workspace/ وprojects/ (ملفات نصية صغيرة فقط). */
    fun searchFiles(query: String, maxHits: Int = 200): List<SearchHit> {
        require(query.isNotBlank()) { "استعلام فارغ" }
        val hits = mutableListOf<SearchHit>()
        for (base in listOf(workspaceDir(), projectsDir())) {
            base.walkTopDown()
                .onEnter { it.name != ".tmp" }
                .filter { it.isFile && it.length() in 1..MAX_SEARCH_FILE_BYTES }
                .forEach { file ->
                    if (hits.size >= maxHits) return@forEach
                    runCatching {
                        file.readLines(Charsets.UTF_8).forEachIndexed { index, line ->
                            if (hits.size < maxHits && line.contains(query, ignoreCase = true)) {
                                hits += SearchHit(
                                    SandboxPaths.relativeTo(root, file),
                                    index + 1,
                                    line.trim().take(300)
                                )
                            }
                        }
                    }
                }
        }
        publishFileOp("بحث عن «$query» — ${hits.size} نتيجة")
        return hits
    }

    /** تحليل أساسي حقيقي لمساحة العمل: ملفات/أحجام/أسطر/لغات بالامتداد. */
    fun analyze(): WorkspaceAnalysis {
        val files = listOf(workspaceDir(), projectsDir())
            .flatMap { base -> base.walkTopDown().filter { it.isFile }.toList() }
        var lines = 0L
        val byExt = mutableMapOf<String, Int>()
        for (file in files) {
            val ext = file.extension.lowercase().ifEmpty { "(بلا امتداد)" }
            byExt[ext] = (byExt[ext] ?: 0) + 1
            if (file.length() in 1..MAX_SEARCH_FILE_BYTES) {
                lines += runCatching { file.readLines(Charsets.UTF_8).size.toLong() }.getOrDefault(0)
            }
        }
        return WorkspaceAnalysis(
            totalFiles = files.size,
            totalBytes = files.sumOf { it.length() },
            totalLines = lines,
            filesByExtension = byExt.toList().sortedByDescending { it.second }.toMap(),
            largestFiles = files.sortedByDescending { it.length() }.take(10).map { entryOf(it) }
        )
    }

    // ------------------------------------------------- wider file tools

    fun mkdir(rel: String): Boolean {
        val dir = resolve(rel)
        require(dir != root.canonicalFile) { "الجذر موجود أصلاً" }
        val ok = dir.mkdirs() || dir.isDirectory
        publishFileOp("أنشأ مجلد $rel", rel)
        return ok
    }

    fun exists(rel: String): Boolean = runCatching { resolve(rel).exists() }.getOrDefault(false)

    fun fileInfo(rel: String): FileEntry? {
        val file = resolve(rel)
        return if (file.exists()) entryOf(file) else null
    }

    /** Move/rename inside the sandbox; refuses to overwrite or leave the root. */
    fun moveFile(fromRel: String, toRel: String): Boolean {
        val from = resolve(fromRel)
        val to = resolve(toRel)
        require(from.exists()) { "لا يوجد: $fromRel" }
        require(!to.exists()) { "الوجهة موجودة: $toRel" }
        require(from != root.canonicalFile) { "لا يمكن نقل الجذر" }
        to.parentFile?.mkdirs()
        resolve(toRel) // re-check after mkdirs (symlink safety, as in writeFile)
        val ok = from.renameTo(to) || runCatching {
            from.copyRecursively(to, overwrite = false) && from.deleteRecursively()
        }.getOrDefault(false)
        publishFileOp("نقل $fromRel ← $toRel", toRel)
        return ok
    }

    fun copyFile(fromRel: String, toRel: String): Boolean {
        val from = resolve(fromRel)
        val to = resolve(toRel)
        require(from.exists()) { "لا يوجد: $fromRel" }
        require(!to.exists()) { "الوجهة موجودة: $toRel" }
        to.parentFile?.mkdirs()
        resolve(toRel)
        val ok = runCatching { from.copyRecursively(to, overwrite = false) }.getOrDefault(false)
        publishFileOp("نسخ $fromRel ← $toRel", toRel)
        return ok
    }

    /** Indented tree of a sandbox directory (bounded), for agent + UI. */
    fun tree(rel: String = "workspace", maxDepth: Int = 4, maxEntries: Int = 300): String {
        val base = resolve(rel)
        require(base.exists()) { "لا يوجد: $rel" }
        val lines = mutableListOf<String>()
        fun walk(file: File, depth: Int) {
            if (lines.size >= maxEntries || depth > maxDepth) return
            val children = file.listFiles()?.sortedWith(
                compareBy({ !it.isDirectory }, { it.name.lowercase() })
            ).orEmpty()
            for (child in children) {
                if (lines.size >= maxEntries) return
                if (child.name == ".tmp") continue
                lines += "  ".repeat(depth) + child.name +
                    if (child.isDirectory) "/" else " (${child.length()} بايت)"
                if (child.isDirectory) walk(child, depth + 1)
            }
        }
        lines += "${SandboxPaths.relativeTo(root, base)}/"
        if (base.isDirectory) walk(base, 1)
        return lines.joinToString("\n")
    }

    /** Most recently modified files across workspace/ + projects/ (live desktop). */
    fun recentFiles(limit: Int = 12): List<FileEntry> =
        listOf(workspaceDir(), projectsDir())
            .flatMap { base ->
                base.walkTopDown().onEnter { it.name != ".tmp" }
                    .filter { it.isFile }.toList()
            }
            .sortedByDescending { it.lastModified() }
            .take(limit)
            .map { entryOf(it) }

    /** SHA-256 of a sandbox file — verification evidence, not execution. */
    fun hashFile(rel: String): String {
        val file = resolve(rel)
        require(file.isFile) { "ليس ملفاً: $rel" }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** Tail of the real command log (history across app restarts). */
    fun commandLogTail(maxLines: Int = 60): List<String> {
        val log = File(logsDir(), "commands.log")
        if (!log.isFile) return emptyList()
        return runCatching { log.readLines(Charsets.UTF_8).takeLast(maxLines) }
            .getOrDefault(emptyList())
    }

    /**
     * Aram's direct instruction channel: appended (timestamped, redacted)
     * to workspace/ARAM_INSTRUCTIONS.md, which the agent loop reads each
     * step. Append-only so nothing the agent wrote is ever overwritten.
     */
    fun writeAramInstruction(text: String) {
        val clean = SecretRedactor.redact(text.trim())
        require(clean.isNotBlank()) { "تعليمة فارغة" }
        val file = File(workspaceDir(), "ARAM_INSTRUCTIONS.md")
        file.appendText(
            "\n- [${System.currentTimeMillis()}] $clean\n", Charsets.UTF_8
        )
        AgentActivityBus.publish(
            agentId, ComputerEventKind.QUESTION,
            "تعليمة مباشرة من آرام: ${clean.take(120)}", EventStatus.DONE,
            phase = AgentPhase.WAITING, filePath = "workspace/ARAM_INSTRUCTIONS.md"
        )
    }

    /** Latest Aram instructions (tail), or blank when none were given. */
    fun aramInstructions(maxChars: Int = 2_000): String {
        val file = File(workspaceDir(), "ARAM_INSTRUCTIONS.md")
        if (!file.isFile) return ""
        return runCatching { file.readText(Charsets.UTF_8).takeLast(maxChars).trim() }
            .getOrDefault("")
    }

    /** One-shot live-desktop snapshot from real filesystem + bus state. */
    fun snapshot(): ComputerSnapshot = ComputerSnapshot(
        agentId = agentId,
        runningCommand = _runningCommand.value,
        analysis = runCatching { analyze() }.getOrNull(),
        recentFiles = runCatching { recentFiles() }.getOrDefault(emptyList()),
        latestEvent = AgentActivityBus.stateFor(agentId),
        urls = AgentActivityBus.urlsFor(agentId).take(12)
    )

    private fun entryOf(file: File): FileEntry = FileEntry(
        relPath = SandboxPaths.relativeTo(root, file),
        name = file.name,
        isDirectory = file.isDirectory,
        sizeBytes = if (file.isDirectory) 0 else file.length(),
        modifiedMs = file.lastModified()
    )

    private fun publishFileOp(detail: String, filePath: String? = null) =
        AgentActivityBus.publish(
            agentId, ComputerEventKind.FILE_OP, detail, EventStatus.DONE,
            phase = AgentPhase.EXECUTING, filePath = filePath
        )

    companion object {
        const val MAX_OUTPUT_CHARS = 256_000
        const val MAX_READ_CHARS = 512_000
        const val MAX_WRITE_CHARS = 2_000_000
        const val MAX_SEARCH_FILE_BYTES = 512_000L
    }
}

/** كاش كمبيوتر لكل وكيل حتى لا تتعدد النسخ على نفس المساحة. */
object AgentComputers {
    private val cache = mutableMapOf<String, AgentComputer>()

    @Synchronized
    fun forAgent(context: Context, agentId: String): AgentComputer {
        val id = SandboxPaths.sanitizeAgentId(agentId)
        return cache.getOrPut(id) { AgentComputer(context.applicationContext, id) }
    }

    @Synchronized
    fun forAgent(root: File, agentId: String, shellPath: String = "/system/bin/sh"): AgentComputer {
        val id = SandboxPaths.sanitizeAgentId(agentId)
        return cache.getOrPut("${root.absolutePath}:$id") { AgentComputer(root, id, shellPath) }
    }
}
