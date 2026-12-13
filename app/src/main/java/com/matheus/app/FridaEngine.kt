package com.matheus.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** A truthful Frida integration: it only reports ready/running when a real executable/session exists. */
class FridaEngine(private val context: Context) {
    private val root = File(context.filesDir, "frida").apply { mkdirs() }
    val scripts = ScriptManager(File(root, "scripts"))
    val sessions = SessionManager(File(root, "sessions"))
    val targets = TargetManager(context.packageManager)
    private val runtime = RuntimeManager(context, root)
    private var active: FridaSession? = null

    fun inspect(): RuntimeStatus = runtime.inspect()
    fun listTargets(): List<Target> = targets.list()
    fun saveScript(name: String, source: String): Script = scripts.save(name, source)
    fun deleteScript(name: String) = scripts.delete(name)
    fun loadScripts(): List<Script> = scripts.list()
    fun activeSession(): FridaSession? = active

    @Synchronized
    fun start(target: Target, script: Script, listener: EventListener): Result<FridaSession> {
        if (active != null) return Result.failure(IllegalStateException("توجد جلسة نشطة بالفعل"))
        val status = runtime.inspect()
        if (status.state != EngineState.READY) return Result.failure(IllegalStateException(status.message))
        val connection = targets.checkConnection(target, status)
        if (!connection.available) return Result.failure(IllegalStateException(connection.reason))
        val session = FridaSession(
            id = "session-${System.currentTimeMillis()}", target = target, script = script,
            engineVersion = status.version ?: "غير معروف", startedAt = System.currentTimeMillis(),
            command = runtime.command(target, script.file)
        )
        session.start(listener) { sessions.save(session.snapshot()) }
        active = session
        return Result.success(session)
    }

    @Synchronized
    fun stop() {
        active?.stop()
        active = null
    }

    enum class EngineState { READY, MISSING, INCOMPATIBLE, ERROR }
    data class RuntimeStatus(val state: EngineState, val version: String?, val backend: String?, val message: String)
    data class Target(val label: String, val packageName: String, val running: Boolean, val gadget: Boolean, val debuggable: Boolean)
    data class Connection(val available: Boolean, val reason: String)
    data class Script(val name: String, val source: String, val file: File)
    data class Event(val time: Long, val kind: String, val message: String)
    data class SessionSnapshot(val id: String, val packageName: String, val targetLabel: String, val engineVersion: String, val startedAt: Long, val stoppedAt: Long?, val scriptName: String, val command: List<String>, val events: List<Event>)
    fun interface EventListener { fun onEvent(event: Event) }

    class RuntimeManager(private val context: Context, private val root: File) {
        private val candidates = listOf(File(root, "frida"), File(root, "frida-server"), File("/data/local/tmp/frida-server"), File("/system/bin/frida-server"))
        fun inspect(): RuntimeStatus {
            val executable = candidates.firstOrNull { it.isFile && it.canExecute() }
                ?: findOnPath("frida", "frida-server")
            if (executable == null) return RuntimeStatus(EngineState.MISSING, null, null, "لم يُعثر على Frida CLI أو frida-server. ثبّت Frida في بيئة الاختبار أو ضَع الملف التنفيذي داخل ${root.absolutePath}.")
            val version = run(listOf(executable.absolutePath, "--version"), 4)?.trim()?.lineSequence()?.firstOrNull()
            if (version.isNullOrBlank()) return RuntimeStatus(EngineState.ERROR, null, executable.absolutePath, "عُثر على ${executable.name} لكن تعذر قراءة إصدار Frida.")
            val major = version.substringBefore('.').toIntOrNull()
            if (major != null && major < 15) return RuntimeStatus(EngineState.INCOMPATIBLE, version, executable.absolutePath, "إصدار Frida $version قديم وغير مدعوم؛ استخدم إصدارًا حديثًا متوافقًا مع الجهاز.")
            return RuntimeStatus(EngineState.READY, version, executable.absolutePath, "Frida متاح فعليًا عبر ${executable.absolutePath}.")
        }
        fun command(target: Target, script: File): List<String> {
            val executable = candidates.firstOrNull { it.isFile && it.canExecute() } ?: findOnPath("frida")
                ?: error("Frida غير متاح")
            return listOf(executable.absolutePath, "-U", "-f", target.packageName, "-l", script.absolutePath, "--no-pause")
        }
        private fun findOnPath(vararg names: String): File? = names.asSequence().mapNotNull { name ->
            val result = run(listOf("sh", "-c", "command -v $name"), 2)?.trim()?.lineSequence()?.firstOrNull()
            result?.takeIf { it.isNotBlank() }?.let(::File)
        }.firstOrNull { it.isFile && it.canExecute() }
        private fun run(command: List<String>, timeout: Long): String? = try {
            val p = ProcessBuilder(command).redirectErrorStream(true).start()
            if (!p.waitFor(timeout, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else p.inputStream.bufferedReader().readText()
        } catch (_: Exception) { null }
    }

    class TargetManager(private val packageManager: PackageManager) {
        fun list(): List<Target> = packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { it.packageName != "com.matheus.app" }
            .map { info ->
                val launchable = packageManager.getLaunchIntentForPackage(info.packageName) != null
                val running = try {
                    val process = ProcessBuilder("sh", "-c", "pidof ${info.packageName}").redirectErrorStream(true).start()
                    process.waitFor(1, TimeUnit.SECONDS) && process.exitValue() == 0 && process.inputStream.bufferedReader().readText().isNotBlank()
                } catch (_: Exception) { false }
                Target(info.loadLabel(packageManager).toString(), info.packageName, running, hasGadget(info), (info.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            }.filter { packageManager.getLaunchIntentForPackage(it.packageName) != null }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
        fun checkConnection(target: Target, status: RuntimeStatus): Connection {
            if (status.state != EngineState.READY) return Connection(false, status.message)
            if (target.packageName.isBlank()) return Connection(false, "لم يتم اختيار هدف")
            if (!target.running && !target.gadget) return Connection(false, "الهدف ${target.packageName} غير قيد التشغيل ولا يحتوي Frida Gadget معروفًا. شغّله داخل بيئة اختبار مصرح بها أو استخدم جهاز Root.")
            return Connection(true, "الهدف قابل للاتصال عبر Frida")
        }
        private fun hasGadget(info: ApplicationInfo): Boolean = try {
            val apk = File(info.sourceDir)
            ZipFile(apk).use { zip -> zip.entries().asSequence().any { it.name.contains("frida-gadget", true) && it.name.endsWith(".so") } }
        } catch (_: Exception) { false }
    }

    class ScriptManager(private val directory: File) {
        init { directory.mkdirs() }
        fun list(): List<Script> = directory.listFiles { f -> f.extension == "js" }?.sortedBy { it.name }?.map { Script(it.nameWithoutExtension, it.readText(), it) }.orEmpty()
        fun save(name: String, source: String): Script {
            val clean = name.trim().removeSuffix(".js").replace(Regex("[^A-Za-z0-9_.-]"), "_").ifBlank { "script" }
            val file = File(directory, "$clean.js"); file.writeText(source)
            return Script(clean, source, file)
        }
        fun delete(name: String) { File(directory, name.removeSuffix(".js") + ".js").delete() }
    }

    class FridaSession(private val id: String, private val target: Target, private val script: Script, private val engineVersion: String, private val startedAt: Long, private val command: List<String>) {
        private val events = CopyOnWriteArrayList<Event>()
        private var process: Process? = null
        private var stoppedAt: Long? = null
        fun start(listener: EventListener, persist: () -> Unit) {
            try { process = ProcessBuilder(command).redirectErrorStream(true).start() } catch (e: IOException) { throw IllegalStateException("تعذر بدء Frida: ${e.message}") }
            Thread {
                process?.inputStream?.bufferedReader()?.forEachLine { line ->
                    val kind = when { line.contains("error", true) -> "error"; line.contains("send", true) -> "message"; else -> "runtime" }
                    val event = Event(System.currentTimeMillis(), kind, line)
                    events += event; listener.onEvent(event); persist()
                }
                stoppedAt = System.currentTimeMillis(); persist()
            }.apply { name = "frida-events-$id"; isDaemon = true; start() }
        }
        fun stop() { process?.destroy(); stoppedAt = System.currentTimeMillis() }
        fun snapshot() = SessionSnapshot(id, target.packageName, target.label, engineVersion, startedAt, stoppedAt, script.name, command, events.toList())
    }

    class SessionManager(private val directory: File) {
        init { directory.mkdirs() }
        fun save(s: SessionSnapshot) { File(directory, "${s.id}.json").writeText(toJson(s).toString(2)) }
        fun list(): List<SessionSnapshot> = directory.listFiles { f -> f.extension == "json" }?.mapNotNull { runCatching { fromJson(JSONObject(it.readText())) }.getOrNull() }?.sortedByDescending { it.startedAt }.orEmpty()
        fun exportHtml(s: SessionSnapshot): String = "<html dir=\"rtl\"><meta charset=\"utf-8\"><title>Matheus Frida ${s.id}</title><body><h1>جلسة Frida</h1><p>الهدف: ${s.targetLabel} (${s.packageName})</p><p>الإصدار: ${s.engineVersion}</p><pre>${s.events.joinToString("\n") { "[${Date(it.time)}] ${it.kind}: ${it.message}" }}</pre></body></html>"
        private fun toJson(s: SessionSnapshot) = JSONObject().apply { put("id", s.id); put("packageName", s.packageName); put("targetLabel", s.targetLabel); put("engineVersion", s.engineVersion); put("startedAt", s.startedAt); put("stoppedAt", s.stoppedAt ?: JSONObject.NULL); put("scriptName", s.scriptName); put("command", JSONArray(s.command)); put("events", JSONArray().apply { s.events.forEach { put(JSONObject().apply { put("time", it.time); put("kind", it.kind); put("message", it.message) }) } }) }
        private fun fromJson(o: JSONObject): SessionSnapshot { val ev = o.getJSONArray("events"); return SessionSnapshot(o.getString("id"), o.getString("packageName"), o.getString("targetLabel"), o.getString("engineVersion"), o.getLong("startedAt"), if (o.isNull("stoppedAt")) null else o.getLong("stoppedAt"), o.getString("scriptName"), o.getJSONArray("command").let { a -> (0 until a.length()).map(a::getString) }, (0 until ev.length()).map { i -> ev.getJSONObject(i).let { Event(it.getLong("time"), it.getString("kind"), it.getString("message")) } }) }
    }
}
