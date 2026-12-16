package com.matheus.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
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

/** Frida integration. Discovery, backend verification, target selection and sessions are separate. */
class FridaEngine(private val context: android.content.Context) {
    private val root = File(context.filesDir, "frida").apply { mkdirs() }
    val scripts = ScriptManager(File(root, "scripts"))
    val sessions = SessionManager(File(root, "sessions"))
    private val runtime = RuntimeManager(root)
    // MATHEUS_FRIDA_TERMUX_BRIDGE_V1
    private val termuxBridge = TermuxFridaBridge(context)

    fun inspectTermuxRuntime(): TermuxFridaBridge.CommandResult = termuxBridge.inspectTools()
    fun probeTermuxGadget(host: String, port: Int): Pair<TermuxFridaBridge.CommandResult, List<TermuxFridaBridge.FridaProcess>> = termuxBridge.listProcesses(host, port)
    fun startTermuxGadgetSession(host: String, port: Int, source: String): Result<TermuxFridaBridge.SessionStart> = termuxBridge.startGadgetSession(host, port, source)
    fun readTermuxGadgetSession(id: String): TermuxFridaBridge.CommandResult = termuxBridge.readSession(id)
    fun stopTermuxGadgetSession(id: String): TermuxFridaBridge.CommandResult = termuxBridge.stopSession(id)
    val targets = TargetManager(context.packageManager, runtime)
    private var active: FridaSession? = null

    fun inspect(): RuntimeStatus = runtime.inspect()
    fun importRuntime(uri: Uri, kind: String): Result<String> = runtime.importRuntime(context, uri, kind)
    fun listTargets(): List<Target> = targets.list()
    fun saveScript(name: String, source: String): Script = scripts.save(name, source)
    fun deleteScript(name: String) = scripts.delete(name)
    fun loadScripts(): List<Script> = scripts.list()
    fun activeSession(): FridaSession? = active

    @Synchronized
    fun start(target: Target, script: Script, listener: EventListener): Result<FridaSession> {
        if (target.packageName.isBlank()) return Result.failure(IllegalArgumentException("هدف Frida فارغ"))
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
        active = session
        session.start(listener) { sessions.save(session.snapshot()) }
        return Result.success(session)
    }

    @Synchronized fun stop() { active?.stop(); active = null; runtime.stopServer() }

    enum class EngineState {
        CLIENT_MISSING, CLIENT_AVAILABLE, SERVER_MISSING, SERVER_REACHABLE_UNVERIFIED,
        BACKEND_VERIFIED, TARGET_UNAVAILABLE, VERSION_MISMATCH, CONNECTION_FAILED,
        SESSION_RUNNING, READY, MISSING, INCOMPATIBLE, ERROR
    }
    enum class SessionState(val isActive: Boolean) { IDLE(false), CONNECTING(true), ATTACHED(true), SPAWNING(true), CONNECTED(true), SCRIPT_LOADING(true), RUNNING(true), STOPPING(true), STOPPED(false), FAILED(false) }
    data class BackendStatus(val name: String, val available: Boolean, val reason: String, val clientVersion: String? = null, val serverVersion: String? = null, val host: String? = null, val port: Int? = null, val rootGranted: Boolean = false)
    data class RuntimeStatus(val state: EngineState, val version: String?, val backend: String?, val message: String, val clientVersion: String? = version, val serverVersion: String? = null, val rootGranted: Boolean = false, val host: String? = null, val port: Int? = null, val protocolVerified: Boolean = false, val executable: String? = null, val abiCompatible: Boolean = true)
    data class GadgetInfo(
        val found: Boolean, val abi: String?, val libraryName: String?, val configPath: String?, val interaction: String?,
        val host: String?, val port: Int?, val reason: String, val libraryFound: Boolean = found,
        val configFound: Boolean = configPath != null, val configurationValid: Boolean = false,
        val endpointReachable: Boolean = false, val protocolVerified: Boolean = false
    )
    data class Target(val label: String, val packageName: String, val running: Boolean, val gadget: Boolean, val debuggable: Boolean, val gadgetInfo: GadgetInfo = GadgetInfo(false, null, null, null, null, null, null, "غير مفحوص"))
    data class Connection(val available: Boolean, val reason: String)
    data class Script(val name: String, val source: String, val file: File)
    data class Validation(val valid: Boolean, val reason: String = "")
    data class Event(val time: Long, val kind: String, val message: String)
    data class SessionSnapshot(val id: String, val packageName: String, val targetLabel: String, val engineVersion: String, val backend: String, val startedAt: Long, val stoppedAt: Long?, val scriptName: String, val command: List<String>, val state: String, val exitCode: Int?, val events: List<Event>)
    fun interface EventListener { fun onEvent(event: Event) }

    class RuntimeManager(private val root: File) {
        private val clientCandidates = listOf(File(root, "frida"), File("/data/local/tmp/frida"))
        private val psCandidates = listOf(File(root, "frida-ps"), File("/data/local/tmp/frida-ps"))
        private val serverCandidates = listOf(File(root, "frida-server"), File("/data/local/tmp/frida-server"), File("/system/bin/frida-server"))
        private val serverPort = 27042
        private var serverProcess: Process? = null

        fun importRuntime(context: android.content.Context, uri: Uri, kind: String): Result<String> = runCatching {
            require(kind == "client" || kind == "server") { "نوع Runtime غير مدعوم" }
            val destination = File(root, if (kind == "client") "frida" else "frida-server")
            context.contentResolver.openInputStream(uri)?.use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            } ?: error("تعذر قراءة الملف من Storage Access Framework")
            require(destination.length() > 0L) { "الملف التنفيذي فارغ" }
            require(destination.setExecutable(true, false)) { "تعذر منح الملف صلاحية التنفيذ داخل مساحة التطبيق" }
            val version = version(listOf(destination.absolutePath, "--version"))
                ?: throw IllegalArgumentException("الملف لا يعمل كـ Frida $kind أو لا يعرض إصدارًا صالحًا")
            "$kind: $version"
        }

        fun inspect(): RuntimeStatus {
            val client = findExecutable(clientCandidates, "frida")
                ?: return RuntimeStatus(EngineState.CLIENT_MISSING, null, null, "Frida CLI Client غير متاح داخل Matheus. استورد executable عبر Runtime Manager.", executable = null)
            val clientVersion = version(listOf(client.absolutePath, "--version"))
                ?: return RuntimeStatus(EngineState.CLIENT_AVAILABLE, null, "client", "تم العثور على Client لكن تعذر تنفيذه أو قراءة إصداره.", executable = client.absolutePath, abiCompatible = abiCompatible(client))
            val server = findExecutable(serverCandidates, "frida-server")
            if (server == null) return RuntimeStatus(EngineState.SERVER_MISSING, clientVersion, "client", "Client متاح ($clientVersion)، لكن frida-server غير متوفر. لا يوجد Backend متحقق.", clientVersion = clientVersion, executable = client.absolutePath, abiCompatible = abiCompatible(client))
            val serverVersion = version(listOf(server.absolutePath, "--version"))
            if (serverVersion != null && !compatible(clientVersion, serverVersion)) return RuntimeStatus(EngineState.VERSION_MISMATCH, clientVersion, "root-server", "إصدار Client $clientVersion لا يتوافق مع Server $serverVersion.", clientVersion, serverVersion, checkRoot(), executable = client.absolutePath)
            if (!probe("127.0.0.1", serverPort)) return RuntimeStatus(EngineState.CONNECTION_FAILED, clientVersion, "root-server", "frida-server موجود، لكن 127.0.0.1:$serverPort غير قابل للوصول.", clientVersion, serverVersion, checkRoot(), "127.0.0.1", serverPort, executable = client.absolutePath)
            val protocol = protocolProbe(clientVersion, "127.0.0.1", serverPort)
            return if (protocol.ok) RuntimeStatus(EngineState.BACKEND_VERIFIED, clientVersion, "root-server", "تم التحقق من بروتوكول Frida عبر frida-ps؛ لم يتم تشغيل أي هدف.", clientVersion, serverVersion, checkRoot(), "127.0.0.1", serverPort, true, client.absolutePath, abiCompatible(client))
            else RuntimeStatus(EngineState.SERVER_REACHABLE_UNVERIFIED, clientVersion, "root-server", "المنفذ مفتوح، لكن تحقق بروتوكول Frida فشل: ${protocol.reason}", clientVersion, serverVersion, checkRoot(), "127.0.0.1", serverPort, false, client.absolutePath, abiCompatible(client))
        }

        fun prepare(target: Target): BackendStatus {
            if (target.packageName.isBlank()) return BackendStatus("none", false, "لم يتم اختيار هدف")
            val client = findExecutable(clientCandidates, "frida") ?: return BackendStatus("client", false, "لا يوجد Frida CLI Client قابل للتنفيذ")
            val clientVersion = version(listOf(client.absolutePath, "--version")) ?: return BackendStatus("client", false, "تعذر قراءة إصدار Frida CLI Client")
            val gadget = target.gadgetInfo
            if (target.gadget && gadget.configurationValid && gadget.interaction == "listen" && gadget.host != null && gadget.port != null) {
                if (!probe(gadget.host, gadget.port)) return BackendStatus("gadget", false, "Gadget مضبوط لكن ${gadget.host}:${gadget.port} غير قابل للوصول", clientVersion, host = gadget.host, port = gadget.port)
                val protocol = protocolProbe(clientVersion, gadget.host, gadget.port)
                if (!protocol.ok) return BackendStatus("gadget", false, "Endpoint reachable لكن مصافحة Frida فشلت: ${protocol.reason}", clientVersion, host = gadget.host, port = gadget.port)
                return BackendStatus("gadget", true, "Gadget endpoint وبروتوكول Frida متحققان", clientVersion, host = gadget.host, port = gadget.port)
            }
            val status = inspect()
            if (status.state != EngineState.BACKEND_VERIFIED) return BackendStatus(status.backend ?: "none", false, status.message, clientVersion, status.serverVersion, status.host, status.port, status.rootGranted)
            if (target.running) {
                val found = listProcesses(status.host ?: "127.0.0.1", status.port ?: serverPort).any { it == target.packageName }
                if (!found) return BackendStatus("root-server", false, "Backend متحقق، لكن الهدف غير ظاهر في تعداد عمليات Frida.", clientVersion, status.serverVersion, status.host, status.port, status.rootGranted)
            }
            return BackendStatus("root-server", true, "Backend متحقق؛ لم يُنفذ Spawn أثناء الفحص.", clientVersion, status.serverVersion, status.host, status.port, status.rootGranted)
        }

        fun stopServer() { serverProcess?.destroy(); serverProcess = null }

        /** Exact identifiers reported by a verified Frida backend; an empty set means unknown/not verified. */
        fun runningPackageNames(): Set<String> {
            val status = inspect()
            if (status.state != EngineState.BACKEND_VERIFIED) return emptySet()
            return listProcesses(status.host ?: "127.0.0.1", status.port ?: serverPort).toSet()
        }

        fun command(backend: BackendStatus, target: Target, script: File): List<String> {
            require(target.packageName.isNotBlank()) { "هدف Frida فارغ" }
            val client = findExecutable(clientCandidates, "frida") ?: error("Frida CLI غير متاح")
            return when (backend.name) {
                "root-server" -> listOf(client.absolutePath, "-H", "${backend.host ?: "127.0.0.1"}:${backend.port ?: serverPort}", if (target.running) "-n" else "-f", target.packageName, "-l", script.absolutePath, "--no-pause")
                "gadget" -> listOf(client.absolutePath, "-H", "${backend.host}:${backend.port}", "-n", "Gadget", "-l", script.absolutePath)
                else -> error("لا يوجد Backend متصل")
            }
        }

        fun listProcesses(host: String, port: Int): List<String> {
            val ps = findExecutable(psCandidates, "frida-ps") ?: return emptyList()
            val out = run(listOf(ps.absolutePath, "-H", "$host:$port", "-j"), 5) ?: return emptyList()
            return runCatching { val a = JSONArray(out); (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("identifier")?.takeIf(String::isNotBlank) } }.getOrDefault(emptyList())
        }
        private fun protocolProbe(clientVersion: String, host: String, port: Int): Probe = runCatching {
            val ps = findExecutable(psCandidates, "frida-ps") ?: return Probe(false, "frida-ps غير متوفر؛ لا يمكن إثبات بروتوكول Frida")
            val p = ProcessBuilder(ps.absolutePath, "-H", "$host:$port", "-j").redirectErrorStream(true).start()
            val output = StringBuilder()
            val reader = Thread {
                p.inputStream.bufferedReader().use { input ->
                    val buffer = CharArray(1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        synchronized(output) {
                            val keep = minOf(count, (8192 - output.length).coerceAtLeast(0))
                            if (keep > 0) output.append(buffer, 0, keep)
                        }
                    }
                }
            }.apply { isDaemon = true; name = "frida-probe-output"; start() }
            val done = p.waitFor(6, TimeUnit.SECONDS)
            if (!done) {
                p.destroyForcibly()
                reader.join(250)
                Probe(false, "مهلة frida-ps")
            } else {
                reader.join(250)
                val out = synchronized(output) { output.toString() }
                if (p.exitValue() == 0 && out.trim().startsWith("[")) Probe(true, "ok")
                else Probe(false, out.trim().ifBlank { "frida-ps exit ${p.exitValue()}" })
            }
        }.getOrElse { Probe(false, it.message ?: "فشل تشغيل frida-ps") }
        private data class Probe(val ok: Boolean, val reason: String)
        private fun checkRoot(): Boolean = run(listOf("su", "-c", "id"), 2)?.contains("uid=0") == true
        private fun compatible(client: String, server: String): Boolean = client.substringBefore('.').toIntOrNull() == server.substringBefore('.').toIntOrNull()
        private fun probe(host: String, port: Int): Boolean = try { Socket().use { it.connect(InetSocketAddress(host, port), 700); true } } catch (_: Exception) { false }
        private fun findExecutable(candidates: List<File>, name: String): File? = candidates.firstOrNull { it.isFile && it.canExecute() } ?: run { val p = run(listOf("sh", "-c", "command -v $name"), 2)?.trim(); p?.takeIf(String::isNotBlank)?.let(::File)?.takeIf { it.isFile && it.canExecute() } }
        private fun version(command: List<String>): String? = run(command, 4)?.trim()?.lineSequence()?.firstOrNull()?.takeIf { it.matches(Regex("\\d+\\.\\d+.*")) }
        private fun abiCompatible(file: File): Boolean = Build.SUPPORTED_ABIS.isNotEmpty() && file.canExecute()
        private fun run(command: List<String>, timeout: Long): String? = try {
            val p = ProcessBuilder(command).redirectErrorStream(true).start()
            val output = StringBuilder()
            val reader = Thread {
                p.inputStream.bufferedReader().use { input ->
                    val buffer = CharArray(1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        synchronized(output) {
                            val keep = minOf(count, (8192 - output.length).coerceAtLeast(0))
                            if (keep > 0) output.append(buffer, 0, keep)
                        }
                    }
                }
            }.apply { isDaemon = true; name = "matheus-runtime-output"; start() }
            if (!p.waitFor(timeout, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                reader.join(250)
                null
            } else {
                reader.join(250)
                synchronized(output) { output.toString() }
            }
        } catch (_: Exception) { null }
    }

    class TargetManager(private val packageManager: PackageManager, private val runtime: RuntimeManager? = null) {
        fun list(): List<Target> {
            val running = runtime?.runningPackageNames().orEmpty()
            return packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { it.packageName != "com.matheus.app" }.map { info ->
                    val gadgetInfo = inspectGadget(info)
                    Target(info.loadLabel(packageManager).toString(), info.packageName, info.packageName in running,
                        gadgetInfo.libraryFound, (info.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0, gadgetInfo)
                }.sortedBy { it.label.lowercase(Locale.ROOT) }
        }
        fun checkConnection(target: Target, status: RuntimeStatus): Connection = if (target.packageName.isBlank()) Connection(false, "لم يتم اختيار هدف") else if (target.gadget && target.gadgetInfo.configurationValid) Connection(true, "سيتم استخدام Gadget بعد التحقق من endpoint") else if (status.state != EngineState.BACKEND_VERIFIED) Connection(false, status.message) else Connection(true, "Backend Frida متحقق؛ سيُستخدم Attach أو Spawn مرة واحدة")

        private fun inspectGadget(info: ApplicationInfo): GadgetInfo = try {
            ZipFile(File(info.sourceDir)).use { zip ->
                val entries = zip.entries().asSequence().toList()
                val library = entries.firstOrNull { e -> val n = e.name.substringAfterLast('/').lowercase(); n in setOf("libfrida-gadget.so", "libgadget.so") }
                val config = entries.firstOrNull { e -> val n = e.name.substringAfterLast('/').lowercase(); n in setOf("libfrida-gadget.config.so", "libgadget.config.so", "frida-gadget.config", "gadget.config") }
                if (library == null) return GadgetInfo(false, null, null, config?.name, null, null, null, "لم تُعثر مكتبة Gadget التنفيذية", false, config != null)
                val abi = library.name.split('/').getOrNull(1)
                val abiOk = abi != null && Build.SUPPORTED_ABIS.any { it.equals(abi, true) }
                val json = if (config == null) null else runCatching { JSONObject(zip.getInputStream(config).bufferedReader().use { it.readText() }) }.getOrNull()
                val interaction = json?.optJSONObject("interaction")
                val rawType = interaction?.optString("type")?.lowercase()?.takeIf(String::isNotBlank)
                val type = rawType?.takeIf { it in setOf("listen", "connect", "script", "scriptdirectory") }
                    ?: if (config == null || (json != null && rawType == null)) "listen" else null
                // Frida Gadget defaults to Listen on 127.0.0.1:27042 when no config is supplied.
                val address = interaction?.optString("address")?.takeIf(String::isNotBlank) ?: if (type == "listen") "127.0.0.1" else null
                val port = interaction?.optInt("port", -1)?.takeIf { it in 1..65535 } ?: if (type == "listen") 27042 else null
                val valid = abiOk && type == "listen" && address != null && port != null
                val reason = when {
                    !abiOk -> "ABI Gadget ($abi) لا يطابق ABI الجهاز"
                    config != null && json == null -> "ملف إعداد Gadget غير صالح JSON"
                    type == "connect" -> "إعداد connect يحتاج Frida Portal؛ غير مدعوم كاتصال Gadget مباشر"
                    type == "script" || type == "scriptdirectory" -> "Gadget مضبوط على وضع Script وليس Listen"
                    !valid -> "إعداد Gadget غير صالح لمسار Listen"
                    config == null -> "Gadget صالح مبدئيًا: إعداد Listen الافتراضي 127.0.0.1:27042؛ يلزم فحص اتصال حي"
                    else -> "Gadget Listen صالح مبدئيًا؛ يلزم فحص اتصال حي"
                }
                GadgetInfo(true, abi, library.name.substringAfterLast('/'), config?.name, type, address, port, reason, true, config != null, valid)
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
        @Volatile var state: SessionState = SessionState.IDLE; private set
        @Synchronized fun start(listener: EventListener, persist: () -> Unit) {
            check(state == SessionState.IDLE) { "الجلسة بدأت مسبقًا" }; state = if (target.running) SessionState.ATTACHED else SessionState.SPAWNING
            try { process = ProcessBuilder(command).redirectErrorStream(false).start() } catch (e: IOException) { state = SessionState.FAILED; throw IllegalStateException("تعذر بدء عميل Frida: ${e.message}") }
            val p = process!!
            fun reader(stream: java.io.InputStream, kind: String) = Thread { stream.bufferedReader().forEachLine { line -> val event = parseLine(line, kind); events += event; if (event.kind == "connection") state = SessionState.CONNECTED; if (event.kind == "script") state = SessionState.SCRIPT_LOADING; if (event.kind == "message" && state != SessionState.STOPPING) state = SessionState.RUNNING; listener.onEvent(event); persist() } }.apply { name = "frida-$kind-$id"; isDaemon = true; start() }
            reader(p.inputStream, "stdout"); reader(p.errorStream, "stderr")
            Thread { exitCode = runCatching { p.waitFor() }.getOrNull(); stoppedAt = System.currentTimeMillis(); if (state == SessionState.STOPPING || state == SessionState.CONNECTED || state == SessionState.SCRIPT_LOADING || state == SessionState.RUNNING) state = if (exitCode == 0 || state == SessionState.STOPPING) SessionState.STOPPED else SessionState.FAILED; else if (state != SessionState.STOPPED) state = SessionState.FAILED; persist() }.apply { name = "frida-wait-$id"; isDaemon = true; start() }
        }
        @Synchronized fun stop() { val p = process ?: run { state = SessionState.STOPPED; stoppedAt = System.currentTimeMillis(); return }; state = SessionState.STOPPING; p.destroy(); if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly(); stoppedAt = System.currentTimeMillis(); if (!p.isAlive) state = SessionState.STOPPED }
        fun snapshot() = SessionSnapshot(id, target.packageName, target.label, engineVersion, backend, startedAt, stoppedAt, script.name, command, state.name, exitCode, events.toList())
        private fun parseLine(line: String, stream: String): Event { val now = System.currentTimeMillis(); return try { val o = JSONObject(line.trim()); when (o.optString("type")) { "send" -> Event(now, "message", o.opt("payload")?.toString() ?: ""); "error" -> Event(now, "error", o.optString("stack", o.toString())); "log" -> Event(now, "console", o.optString("payload")); else -> Event(now, "runtime", line) } } catch (_: Exception) { val t = line.trim(); when { t.contains("attached", true) || t.contains("spawned", true) || t.contains("connected", true) -> Event(now, "connection", t); t.contains("script loaded", true) || t.contains("loaded script", true) -> Event(now, "script", t); t.contains("error", true) || t.contains("failed", true) -> Event(now, "error", t); else -> Event(now, if (stream == "stderr") "stderr" else "runtime", t) } } }
    }

    class SessionManager(private val directory: File) {
        init { directory.mkdirs() }
        fun save(s: SessionSnapshot) { File(directory, "${s.id}.json").writeText(toJson(s).toString(2)) }
        fun list(): List<SessionSnapshot> = directory.listFiles { f -> f.extension == "json" }?.mapNotNull { runCatching { fromJson(JSONObject(it.readText())) }.getOrNull() }?.sortedByDescending { it.startedAt }.orEmpty()
        fun exportHtml(s: SessionSnapshot): String = "<html dir=\"rtl\"><meta charset=\"utf-8\"><title>Matheus Frida ${escapeHtml(s.id)}</title><body><h1>جلسة Frida</h1><p>الهدف: ${escapeHtml(s.targetLabel)} (${escapeHtml(s.packageName)})</p><p>Backend: ${escapeHtml(s.backend)} | الحالة: ${escapeHtml(s.state)} | exit: ${s.exitCode}</p><pre>${s.events.joinToString("\n") { "[${Date(it.time)}] ${escapeHtml(it.kind)}: ${escapeHtml(it.message)}" }}</pre></body></html>"
        private fun escapeHtml(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
        private fun toJson(s: SessionSnapshot) = JSONObject().apply { put("id", s.id); put("packageName", s.packageName); put("targetLabel", s.targetLabel); put("engineVersion", s.engineVersion); put("backend", s.backend); put("startedAt", s.startedAt); put("stoppedAt", s.stoppedAt ?: JSONObject.NULL); put("scriptName", s.scriptName); put("command", JSONArray(s.command)); put("state", s.state); put("exitCode", s.exitCode ?: JSONObject.NULL); put("events", JSONArray().apply { s.events.forEach { put(JSONObject().apply { put("time", it.time); put("kind", it.kind); put("message", it.message) }) } }) }
        private fun fromJson(o: JSONObject): SessionSnapshot { val ev = o.getJSONArray("events"); return SessionSnapshot(o.getString("id"), o.getString("packageName"), o.getString("targetLabel"), o.getString("engineVersion"), o.optString("backend", "unknown"), o.getLong("startedAt"), if (o.isNull("stoppedAt")) null else o.getLong("stoppedAt"), o.getString("scriptName"), o.getJSONArray("command").let { a -> (0 until a.length()).map(a::getString) }, o.optString("state", "STOPPED"), if (o.isNull("exitCode")) null else o.getInt("exitCode"), (0 until ev.length()).map { i -> ev.getJSONObject(i).let { Event(it.getLong("time"), it.getString("kind"), it.getString("message")) } }) }
    }
}
