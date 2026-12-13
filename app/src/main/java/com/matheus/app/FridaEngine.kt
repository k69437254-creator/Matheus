package com.matheus.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** Real Frida integration. A discovered binary is never treated as a connected backend. */
class FridaEngine(private val context: Context) {
    private val root = File(context.filesDir, "frida").apply { mkdirs() }
    val scripts = ScriptManager(File(root, "scripts"))
    val sessions = SessionManager(File(root, "sessions"))
    val targets = TargetManager(context.packageManager)
    private val runtime = RuntimeManager(root)
    private var active: FridaSession? = null

    fun inspect(): RuntimeStatus = runtime.inspect()
    fun listTargets(): List<Target> = targets.list()
    fun saveScript(name: String, source: String): Script = scripts.save(name, source)
    fun deleteScript(name: String) = scripts.delete(name)
    fun loadScripts(): List<Script> = scripts.list()
    fun activeSession(): FridaSession? = active

    @Synchronized
    fun start(target: Target, script: Script, listener: EventListener): Result<FridaSession> {
        if (active?.state?.isActive == true) return Result.failure(IllegalStateException("توجد جلسة نشطة بالفعل"))
        val backend = runtime.prepare(target)
        if (!backend.available) return Result.failure(IllegalStateException(backend.reason))
        val validation = scripts.validate(script.source)
        if (!validation.valid) return Result.failure(IllegalArgumentException(validation.reason))
        val session = FridaSession(
            id = "session-${System.currentTimeMillis()}", target = target, script = script,
            engineVersion = backend.clientVersion ?: "غير معروف", backend = backend.name,
            startedAt = System.currentTimeMillis(), command = runtime.command(backend, target, script.file)
        )
        session.start(listener) { sessions.save(session.snapshot()) }
        active = session
        return Result.success(session)
    }

    @Synchronized fun stop() { active?.stop(); active = null; runtime.stopServer() }

    enum class EngineState { READY, MISSING, INCOMPATIBLE, ERROR }
    enum class SessionState(val isActive: Boolean) { IDLE(true), CONNECTING(true), CONNECTED(true), SCRIPT_LOADING(true), RUNNING(true), STOPPING(true), STOPPED(false), FAILED(false) }
    data class BackendStatus(val name: String, val available: Boolean, val reason: String, val clientVersion: String? = null, val serverVersion: String? = null, val host: String? = null, val port: Int? = null, val rootGranted: Boolean = false)
    data class RuntimeStatus(val state: EngineState, val version: String?, val backend: String?, val message: String, val clientVersion: String? = version, val serverVersion: String? = null, val rootGranted: Boolean = false, val host: String? = null, val port: Int? = null)
    data class GadgetInfo(val found: Boolean, val abi: String?, val libraryName: String?, val configPath: String?, val interaction: String?, val host: String?, val port: Int?, val reason: String)
    data class Target(val label: String, val packageName: String, val running: Boolean, val gadget: Boolean, val debuggable: Boolean, val gadgetInfo: GadgetInfo = GadgetInfo(false, null, null, null, null, null, null, "غير مفحوص"))
    data class Connection(val available: Boolean, val reason: String)
    data class Script(val name: String, val source: String, val file: File)
    data class Validation(val valid: Boolean, val reason: String = "")
    data class Event(val time: Long, val kind: String, val message: String)
    data class SessionSnapshot(val id: String, val packageName: String, val targetLabel: String, val engineVersion: String, val backend: String, val startedAt: Long, val stoppedAt: Long?, val scriptName: String, val command: List<String>, val state: String, val exitCode: Int?, val events: List<Event>)
    fun interface EventListener { fun onEvent(event: Event) }

    class RuntimeManager(private val root: File) {
        private val clientCandidates = listOf(File(root, "frida"), File("/data/local/tmp/frida"))
        private val serverCandidates = listOf(File(root, "frida-server"), File("/data/local/tmp/frida-server"), File("/system/bin/frida-server"))
        private val serverPort = 27042
        private var serverProcess: Process? = null
        fun inspect(): RuntimeStatus {
            val client = findExecutable(clientCandidates, "frida")
            val server = findExecutable(serverCandidates, "frida-server")
            val clientVersion = client?.let { version(listOf(it.absolutePath, "--version")) }
            val rootGranted = checkRoot()
            val serverVersion = if (rootGranted && server != null) version(listOf("su", "-c", "${server.absolutePath} --version")) else null
            if (client == null) return RuntimeStatus(EngineState.MISSING, null, "none", "Frida CLI Client غير متاح. وجود frida-server وحده لا يكفي.", rootGranted = rootGranted)
            if (clientVersion == null) return RuntimeStatus(EngineState.ERROR, null, "client", "تعذر تنفيذ Frida CLI Client أو قراءة إصداره.", rootGranted = rootGranted)
            if (rootGranted && server != null) {
                if (serverVersion == null) return RuntimeStatus(EngineState.ERROR, clientVersion, "root-server", "تم العثور على Root وfrida-server لكن تعذر قراءة إصدار الخادم.", clientVersion, null, true)
                if (!compatible(clientVersion, serverVersion)) return RuntimeStatus(EngineState.INCOMPATIBLE, clientVersion, "root-server", "إصدار العميل $clientVersion لا يتوافق مع الخادم $serverVersion.", clientVersion, serverVersion, true)
                if (!probe("127.0.0.1", serverPort)) return RuntimeStatus(EngineState.MISSING, clientVersion, "root-server", "الخادم موجود لكن لا يستجيب على 127.0.0.1:$serverPort. شغّل frida-server بعد منح Root.", clientVersion, serverVersion, true, "127.0.0.1", serverPort)
                return RuntimeStatus(EngineState.READY, clientVersion, "root-server", "اتصال TCP فعلي بخادم Frida متاح.", clientVersion, serverVersion, true, "127.0.0.1", serverPort)
            }
            return RuntimeStatus(EngineState.MISSING, clientVersion, "client", "عميل Frida موجود، لكن لم يُتحقق من Backend متصل. لا يوجد خادم Root مستجيب ولا Gadget محدد.", clientVersion, rootGranted = rootGranted)
        }
        fun prepare(target: Target): BackendStatus {
            val client = findExecutable(clientCandidates, "frida") ?: return BackendStatus("client", false, "لا يوجد Frida CLI Client قابل للتنفيذ")
            val clientVersion = version(listOf(client.absolutePath, "--version")) ?: return BackendStatus("client", false, "تعذر قراءة إصدار Frida CLI Client")
            if (target.gadget && target.gadgetInfo.host != null && target.gadgetInfo.port != null) {
                val host = target.gadgetInfo.host; val port = target.gadgetInfo.port
                if (!probe(host, port)) return BackendStatus("gadget", false, "Gadget مكتشف لكن $host:$port لا يستجيب", clientVersion, host = host, port = port)
                if (!protocolProbe(client, host, port, "Gadget")) return BackendStatus("gadget", false, "المنفذ مفتوح لكن مصافحة Frida مع Gadget فشلت؛ هذا ليس Backend صالحًا", clientVersion, host = host, port = port)
                return BackendStatus("gadget", true, "مصافحة Frida مع Gadget نجحت", clientVersion, host = host, port = port)
            }
            var status = inspect()
            if (status.backend == "root-server" && !status.message.contains("فعلي", true)) {
                val server = findExecutable(serverCandidates, "frida-server")
                if (server != null && checkRoot()) {
                    startServer(server)
                    status = inspect()
                }
            }
            if (status.state != EngineState.READY || status.backend != "root-server") return BackendStatus(status.backend ?: "none", false, status.message, clientVersion, status.serverVersion, status.host, status.port, status.rootGranted)
            if (!protocolProbe(client, status.host ?: "127.0.0.1", status.port ?: 27042, target.packageName, target.running)) return BackendStatus("root-server", false, "الخادم يستجيب على TCP لكن مصافحة Frida أو الوصول إلى الهدف فشل", clientVersion, status.serverVersion, status.host, status.port, true)
            return BackendStatus("root-server", true, "مصافحة Frida والوصول إلى الهدف نجحا", clientVersion, status.serverVersion, status.host, status.port, true)
        }
        fun stopServer() { serverProcess?.destroy(); serverProcess = null }
        private fun startServer(server: File) {
            if (serverProcess?.isAlive == true) return
            serverProcess = try { ProcessBuilder("su", "-c", "exec ${server.absolutePath} -l 127.0.0.1:$serverPort").redirectErrorStream(true).start().also { Thread.sleep(150) } } catch (_: Exception) { null }
        }
        fun command(backend: BackendStatus, target: Target, script: File): List<String> {
            require(target.packageName.isNotBlank()) { "هدف Frida فارغ" }
            val client = findExecutable(clientCandidates, "frida") ?: error("Frida CLI غير متاح")
            return when (backend.name) {
                "root-server" -> listOf(client.absolutePath, "-H", "${backend.host ?: "127.0.0.1"}:${backend.port ?: 27042}", if (target.running) "-n" else "-f", target.packageName, "-l", script.absolutePath, "--no-pause")
                "gadget" -> listOf(client.absolutePath, "-H", "${backend.host}:${backend.port}", "-n", "Gadget", "-l", script.absolutePath)
                else -> error("لا يوجد Backend متصل")
            }
        }
        private fun checkRoot(): Boolean = try { run(listOf("su", "-c", "id"), 2)?.contains("uid=0") == true } catch (_: Exception) { false }
        private fun compatible(client: String, server: String): Boolean = client.substringBefore('.').toIntOrNull() == server.substringBefore('.').toIntOrNull()
        private fun probe(host: String, port: Int): Boolean = try { Socket().use { it.connect(InetSocketAddress(host, port), 700); true } } catch (_: Exception) { false }
        private fun protocolProbe(client: File, host: String, port: Int, target: String, running: Boolean = true): Boolean {
            val targetArgs = if (target == "Gadget") listOf("-n", "Gadget") else listOf(if (running) "-n" else "-f", target)
            val command = listOf(client.absolutePath, "-H", "$host:$port", "-q") + targetArgs + listOf("-e", "send('matheus-frida-probe');")
            return try {
                val process = ProcessBuilder(command).redirectErrorStream(true).start()
                if (!process.waitFor(6, TimeUnit.SECONDS)) process.destroyForcibly()
                val output = process.inputStream.bufferedReader().readText().take(8192)
                output.contains("matheus-frida-probe") || output.contains("type\":\"send")
            } catch (_: Exception) { false }
        }
        private fun findExecutable(candidates: List<File>, pathName: String): File? = candidates.firstOrNull { it.isFile && it.canExecute() } ?: run { val p = run(listOf("sh", "-c", "command -v $pathName"), 2)?.trim(); p?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile && it.canExecute() } }
        private fun version(command: List<String>): String? = run(command, 4)?.trim()?.lineSequence()?.firstOrNull()?.takeIf { it.matches(Regex("\\d+\\.\\d+.*")) }
        private fun run(command: List<String>, timeout: Long): String? = try { val p = ProcessBuilder(command).redirectErrorStream(true).start(); if (!p.waitFor(timeout, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else p.inputStream.bufferedReader().readText() } catch (_: Exception) { null }
    }

    class TargetManager(private val packageManager: PackageManager) {
        fun list(): List<Target> = packageManager.getInstalledApplications(PackageManager.GET_META_DATA).filter { it.packageName != "com.matheus.app" }.map { info ->
            val launchable = packageManager.getLaunchIntentForPackage(info.packageName) != null
            val running = if (launchable) isRunning(info.packageName) else false
            val gadgetInfo = inspectGadget(info)
            Target(info.loadLabel(packageManager).toString(), info.packageName, running, gadgetInfo.found, (info.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0, gadgetInfo)
        }.filter { packageManager.getLaunchIntentForPackage(it.packageName) != null }.sortedBy { it.label.lowercase(Locale.ROOT) }
        fun checkConnection(target: Target, status: RuntimeStatus): Connection = if (target.packageName.isBlank()) Connection(false, "لم يتم اختيار هدف") else if (status.state != EngineState.READY && !target.gadget) Connection(false, status.message) else Connection(true, "سيتم استخدام Backend متحقق: ${if (target.gadget) "Gadget" else status.backend}")
        private fun isRunning(packageName: String): Boolean = try { val p = ProcessBuilder("sh", "-c", "pidof $packageName").start(); p.waitFor(1, TimeUnit.SECONDS) && p.exitValue() == 0 && p.inputStream.bufferedReader().readText().isNotBlank() } catch (_: Exception) { false }
        private fun inspectGadget(info: ApplicationInfo): GadgetInfo = try {
            ZipFile(File(info.sourceDir)).use { zip ->
                val gadget = zip.entries().asSequence().firstOrNull { entry ->
                    val name = entry.name.substringAfterLast('/')
                    name.equals("libgadget.so", true) || name.equals("libgadget.config.so", true) || name.equals("libfrida-gadget.so", true)
                } ?: return GadgetInfo(false, null, null, null, null, null, null, "لم تُعثر مكتبة Gadget")
                val abi = gadget.name.split('/').getOrNull(1)
                val abiOk = abi == null || Build.SUPPORTED_ABIS.any { it.equals(abi, true) }
                val configEntry = zip.entries().asSequence().firstOrNull { entry ->
                    val name = entry.name.substringAfterLast('/')
                    name.equals("libgadget.config.so", true) || name.equals("frida-gadget.config", true)
                }
                val config = configEntry?.let { zip.getInputStream(it).bufferedReader().readText() }
                val interaction = Regex(""""type"\s*:\s*"(listen|connect)"""", RegexOption.IGNORE_CASE).find(config.orEmpty())?.groupValues?.get(1)?.lowercase()
                val host = Regex(""""(?:address|host)"\s*:\s*"([^\"]+)"""", RegexOption.IGNORE_CASE).find(config.orEmpty())?.groupValues?.get(1) ?: "127.0.0.1"
                val port = Regex(""""port"\s*:\s*(\d+)""").find(config.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
                val usable = abiOk && configEntry != null && interaction == "listen" && port != null
                GadgetInfo(usable, abi, gadget.name.substringAfterLast('/'), configEntry?.name, interaction, host, port, when {
                    !abiOk -> "ABI Gadget ($abi) لا يطابق ABI الجهاز"
                    configEntry == null -> "مكتبة Gadget موجودة بلا libgadget.config.so أو إعداد قابل للقراءة"
                    interaction != "listen" || port == null -> "إعداد Gadget لا يحدد interaction=listen ومنفذًا صالحًا"
                    else -> "إعداد Gadget صالح مبدئيًا؛ يلزم اختبار مصافحة Frida"
                })
            }
        } catch (e: Exception) { GadgetInfo(false, null, null, null, null, null, null, "تعذر فحص Gadget: ${e.message}") }
    }
    class ScriptManager(private val directory: File) {
        init { directory.mkdirs() }
        fun list(): List<Script> = directory.listFiles { f -> f.extension == "js" }?.sortedBy { it.name }?.map { Script(it.nameWithoutExtension, it.readText(), it) }.orEmpty()
        fun save(name: String, source: String): Script { val clean = name.trim().removeSuffix(".js").replace(Regex("[^A-Za-z0-9_.-]"), "_").ifBlank { "script" }; val file = File(directory, "$clean.js"); file.writeText(source); return Script(clean, source, file) }
        fun delete(name: String) { File(directory, name.removeSuffix(".js") + ".js").delete() }
        fun validate(source: String): Validation = when { source.isBlank() -> Validation(false, "السكربت فارغ"); source.count { it == '{' } != source.count { it == '}' } -> Validation(false, "أقواس JavaScript غير متوازنة"); else -> Validation(true) }
    }

    class FridaSession(private val id: String, private val target: Target, private val script: Script, private val engineVersion: String, private val backend: String, private val startedAt: Long, private val command: List<String>) {
        private val events = CopyOnWriteArrayList<Event>(); private var process: Process? = null; private var stoppedAt: Long? = null; private var exitCode: Int? = null
        @Volatile var state: SessionState = SessionState.IDLE
            private set
        fun start(listener: EventListener, persist: () -> Unit) {
            state = SessionState.CONNECTING
            try { process = ProcessBuilder(command).redirectErrorStream(true).start() } catch (e: IOException) { state = SessionState.FAILED; throw IllegalStateException("تعذر بدء عميل Frida: ${e.message}") }
            Thread {
                process?.inputStream?.bufferedReader()?.forEachLine { line ->
                    val parsed = parseLine(line)
                    if (parsed.kind == "connection") state = SessionState.CONNECTED
                    if (parsed.kind == "message") { if (state == SessionState.CONNECTED) state = SessionState.SCRIPT_LOADING; state = SessionState.RUNNING }
                    events += parsed; listener.onEvent(parsed); persist()
                }
                exitCode = runCatching { process?.waitFor() }.getOrNull(); stoppedAt = System.currentTimeMillis(); if (state != SessionState.STOPPING) state = if (state == SessionState.RUNNING) SessionState.STOPPED else SessionState.FAILED; persist()
            }.apply { name = "frida-events-$id"; isDaemon = true; start() }
        }
        fun stop() { state = SessionState.STOPPING; process?.destroy(); stoppedAt = System.currentTimeMillis() }
        fun snapshot() = SessionSnapshot(id, target.packageName, target.label, engineVersion, backend, startedAt, stoppedAt, script.name, command, state.name, exitCode, events.toList())
        private fun parseLine(line: String): Event {
            val trimmed = line.trim()
            return try {
                val o = JSONObject(trimmed)
                when (o.optString("type")) {
                    "send" -> Event(System.currentTimeMillis(), "message", o.opt("payload")?.toString() ?: "")
                    "error" -> Event(System.currentTimeMillis(), "error", o.optString("stack", o.toString()))
                    "log" -> Event(System.currentTimeMillis(), "console", o.optString("payload"))
                    else -> Event(System.currentTimeMillis(), "runtime", line)
                }
            } catch (_: Exception) {
                when {
                    trimmed.startsWith("message:", true) -> Event(System.currentTimeMillis(), "message", trimmed.substringAfter(':').trim())
                    trimmed.startsWith("error:", true) -> Event(System.currentTimeMillis(), "error", trimmed.substringAfter(':').trim())
                    trimmed.startsWith("console:", true) -> Event(System.currentTimeMillis(), "console", trimmed.substringAfter(':').trim())
                    trimmed.contains("attached", true) || trimmed.contains("spawned", true) || trimmed.contains("connected", true) -> Event(System.currentTimeMillis(), "connection", line)
                    trimmed.contains("script loaded", true) || trimmed.contains("loaded script", true) -> Event(System.currentTimeMillis(), "script", line)
                    trimmed.contains("error", true) || trimmed.contains("failed", true) -> Event(System.currentTimeMillis(), "error", line)
                    else -> Event(System.currentTimeMillis(), "runtime", line)
                }
            }
        }
    }

    class SessionManager(private val directory: File) {
        init { directory.mkdirs() }
        fun save(s: SessionSnapshot) { File(directory, "${s.id}.json").writeText(toJson(s).toString(2)) }
        fun list(): List<SessionSnapshot> = directory.listFiles { f -> f.extension == "json" }?.mapNotNull { runCatching { fromJson(JSONObject(it.readText())) }.getOrNull() }?.sortedByDescending { it.startedAt }.orEmpty()
        fun exportHtml(s: SessionSnapshot): String = "<html dir=\"rtl\"><meta charset=\"utf-8\"><title>Matheus Frida ${s.id}</title><body><h1>جلسة Frida</h1><p>الهدف: ${s.targetLabel} (${s.packageName})</p><p>Backend: ${s.backend} | الحالة: ${s.state} | exit: ${s.exitCode}</p><pre>${s.events.joinToString("\n") { "[${Date(it.time)}] ${it.kind}: ${it.message}" }}</pre></body></html>"
        private fun toJson(s: SessionSnapshot) = JSONObject().apply { put("id", s.id); put("packageName", s.packageName); put("targetLabel", s.targetLabel); put("engineVersion", s.engineVersion); put("backend", s.backend); put("startedAt", s.startedAt); put("stoppedAt", s.stoppedAt ?: JSONObject.NULL); put("scriptName", s.scriptName); put("command", JSONArray(s.command)); put("state", s.state); put("exitCode", s.exitCode ?: JSONObject.NULL); put("events", JSONArray().apply { s.events.forEach { put(JSONObject().apply { put("time", it.time); put("kind", it.kind); put("message", it.message) }) } }) }
        private fun fromJson(o: JSONObject): SessionSnapshot { val ev = o.getJSONArray("events"); return SessionSnapshot(o.getString("id"), o.getString("packageName"), o.getString("targetLabel"), o.getString("engineVersion"), o.optString("backend", "unknown"), o.getLong("startedAt"), if (o.isNull("stoppedAt")) null else o.getLong("stoppedAt"), o.getString("scriptName"), o.getJSONArray("command").let { a -> (0 until a.length()).map(a::getString) }, o.optString("state", "STOPPED"), if (o.isNull("exitCode")) null else o.getInt("exitCode"), (0 until ev.length()).map { i -> ev.getJSONObject(i).let { Event(it.getLong("time"), it.getString("kind"), it.getString("message")) } }) }
    }
}
