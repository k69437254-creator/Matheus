package com.matheus.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PackageInfo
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

/** Frida integration with an embedded, in-process Gadget path for Matheus itself. */
class FridaEngine(private val context: android.content.Context) {
    private val root = File(context.filesDir, "frida").apply { mkdirs() }
    val scripts = ScriptManager(File(root, "scripts"))
    val sessions = SessionManager(File(root, "sessions"))
    private val runtime = RuntimeManager(root)
    private val localGadget = com.matheus.app.frida.LocalGadgetRuntime(context)
    val targets = TargetManager(context.packageManager, runtime)
    private var active: FridaSession? = null

    fun inspect(): RuntimeStatus = runtime.inspect()
    fun prepareEmbeddedGadget() = localGadget.prepareEmbeddedGadget()
    fun embeddedGadgetAvailable(): Boolean = localGadget.embeddedGadgetAvailable()
    fun gadgetReady(): Boolean = localGadget.isReady()
    fun gadgetNeedsDownload(): Boolean = localGadget.needsDownload()
    fun ensureGadgetReady(onDownloadProgress: (com.matheus.app.frida.LocalGadgetRuntime.DownloadProgress) -> Unit = { _ -> }) =
        localGadget.ensureReady(onDownloadProgress)
    /**
     * Gadget always loads in the isolated :gadget process from the UI/agent
     * path, so a native Gadget abort cannot take down the main app.
     */
    fun startLocalGadgetAsync(
        scriptName: String, source: String, timeoutMs: Long = 45_000L,
        onProgress: (com.matheus.app.frida.LocalGadgetRuntime.Progress) -> Unit = { _ -> },
        onComplete: (Result<com.matheus.app.frida.LocalGadgetRuntime.Status>) -> Unit = { _ -> }
    ) = com.matheus.app.frida.GadgetProcessClient.startAsync(context, scriptName, source, timeoutMs, onProgress, onComplete)
    fun stopLocalGadgetAsync(
        onProgress: (com.matheus.app.frida.LocalGadgetRuntime.Progress) -> Unit = { _ -> },
        onComplete: (Result<com.matheus.app.frida.LocalGadgetRuntime.Status>) -> Unit = { _ -> }
    ) = localGadget.stopAsync(onProgress, onComplete)
    fun restartLocalGadgetAsync(
        scriptName: String, source: String,
        onProgress: (com.matheus.app.frida.LocalGadgetRuntime.Progress) -> Unit = { _ -> },
        onComplete: (Result<com.matheus.app.frida.LocalGadgetRuntime.Status>) -> Unit = { _ -> }
    ) = localGadget.restartAsync(scriptName, source, onProgress, onComplete)
    fun generateHookScript(className: String, methodName: String, scriptBody: String? = null): String =
        com.matheus.app.frida.FridaScripts.generateHookScript(className, methodName, scriptBody)
    fun networkTraceScript(): String = com.matheus.app.frida.FridaScripts.networkTraceScript()
    fun cryptoTraceScript(): String = com.matheus.app.frida.FridaScripts.cryptoTraceScript()
    fun scriptPresets() = com.matheus.app.frida.FridaScripts.presets()
    fun searchTargets(query: String, filter: com.matheus.app.frida.FridaTargets.Filter = com.matheus.app.frida.FridaTargets.Filter.ALL): List<Target> =
        targets.search(query, filter)
    fun targetEntries(): List<com.matheus.app.frida.FridaTargets.AppEntry> = targets.entries()
    /** Fast cached enumeration; inspect [TargetLoadResult.error] instead of assuming an empty list is real. */
    fun loadTargets(forceRefresh: Boolean = false): TargetLoadResult = targets.load(forceRefresh)
    fun searchTargetsResult(query: String, filter: com.matheus.app.frida.FridaTargets.Filter = com.matheus.app.frida.FridaTargets.Filter.ALL): TargetLoadResult =
        targets.searchResult(query, filter)
    fun lastTargetError(): String? = targets.lastError
    fun inspectTargetGadget(target: Target): Target = targets.enrichGadgetInfo(target)
    fun targetFromApk(uri: Uri): Result<Target> = targets.fromApkUri(context, uri)
    fun targetFromApkFile(file: File): Result<Target> = targets.fromApkFile(file)
    fun downloadServer(onProgress: (Long, Long) -> Unit = { _, _ -> }): Result<String> = runtime.downloadServer(onProgress)
    fun cancelServerDownload() = runtime.cancelServerDownload()
    fun serverStatus(): ServerStatus = runtime.serverStatus()
    fun serverReady(): Boolean = runtime.serverStatus().ready
    fun ensureServerDownloaded(onProgress: (Long, Long) -> Unit = { _, _ -> }): Result<String> = runtime.ensureServerDownloaded(onProgress)
    fun rootAvailable(): Boolean = runtime.checkRoot()
    fun startRootServer(): Result<String> = runtime.startRootServer()
    fun stopRootServer(): Result<String> = runtime.stopRootServer()
    fun injectionPathFor(target: Target): String {
        val status = inspect()
        return com.matheus.app.frida.FridaTargets.injectionPath(
            com.matheus.app.frida.FridaTargets.AppEntry(target.label, target.packageName, target.versionName, target.versionCode, target.abi, target.debuggable, target.systemApp, target.running, target.gadget),
            status.rootGranted, status.state == EngineState.BACKEND_VERIFIED
        )
    }
    fun importRuntime(uri: Uri, kind: String): Result<String> = runtime.importRuntime(context, uri, kind)
    fun listTargets(): List<Target> = targets.list()
    fun saveScript(name: String, source: String): Script = scripts.save(name, source)
    fun deleteScript(name: String) = scripts.delete(name)
    fun loadScripts(): List<Script> = scripts.list()
    fun activeSession(): FridaSession? = active
    fun localGadgetStatus(): com.matheus.app.frida.LocalGadgetRuntime.Status {
        val base = localGadget.status()
        val alive = com.matheus.app.frida.GadgetProcessClient.gadgetProcessAlive(context)
        val result = com.matheus.app.frida.GadgetProcessClient.readResult(context)
        val crash = com.matheus.app.frida.GadgetProcessClient.previousNativeCrash(context)
        return when {
            alive && result?.ok == true -> base.copy(
                loaded = true, ready = true, needsDownload = false,
                state = runCatching { com.matheus.app.frida.LocalGadgetRuntime.State.valueOf(result.state) }
                    .getOrDefault(com.matheus.app.frida.LocalGadgetRuntime.State.LOADED),
                message = result.message + " (عملية معزولة :gadget تعمل)"
            )
            crash != null && !alive -> base.copy(message = crash)
            else -> base
        }
    }
    fun downloadLocalGadget(onProgress: (com.matheus.app.frida.LocalGadgetRuntime.DownloadProgress) -> Unit = { _ -> }) = localGadget.downloadGadget(onProgress)
    fun cancelLocalGadgetDownload() = localGadget.cancelDownload()
    fun startLocalGadget(scriptName: String, source: String) = localGadget.start(scriptName, source)
    fun stopLocalGadget(): Result<com.matheus.app.frida.LocalGadgetRuntime.Status> {
        com.matheus.app.frida.GadgetProcessClient.stop(context)
        return Result.success(localGadgetStatus().copy(message = "أُرسل طلب إيقاف Gadget إلى العملية المعزولة؛ سيتحول السكربت إلى خامل دون إغلاق التطبيق."))
    }
    fun localGadgetEvents() = localGadget.events()
    fun clearLocalGadgetEvents() = localGadget.clearEvents()
    fun exportLocalGadgetDiagnostics() = localGadget.exportDiagnostics()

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
    data class Target(val label: String, val packageName: String, val running: Boolean, val gadget: Boolean, val debuggable: Boolean, val gadgetInfo: GadgetInfo = GadgetInfo(false, null, null, null, null, null, null, "غير مفحوص"), val versionName: String? = null, val versionCode: Long = 0L, val abi: String? = null, val systemApp: Boolean = false, val installed: Boolean = true, val sourceApkPath: String? = null)
    data class TargetLoadResult(
        val targets: List<Target>, val totalPackages: Int, val error: String? = null,
        val fromCache: Boolean = false, val elapsedMs: Long = 0L, val skippedPackages: Int = 0
    )
    data class ServerStatus(
        val ready: Boolean, val needsDownload: Boolean, val path: String?, val sizeBytes: Long,
        val abi: String?, val message: String
    )
    data class Connection(val available: Boolean, val reason: String)
    data class Script(val name: String, val source: String, val file: File)
    data class Validation(val valid: Boolean, val reason: String = "")
    data class Event(val time: Long, val kind: String, val message: String)
    data class SessionSnapshot(val id: String, val packageName: String, val targetLabel: String, val engineVersion: String, val backend: String, val startedAt: Long, val stoppedAt: Long?, val scriptName: String, val command: List<String>, val state: String, val exitCode: Int?, val events: List<Event>)
    fun interface EventListener { fun onEvent(event: Event) }

    class RuntimeManager(private val root: File) {
        private val clientCandidates = listOf(File(root, "frida"), File("/data/local/tmp/frida"), File("/data/data/com.termux/files/usr/bin/frida"))
        private val psCandidates = listOf(File(root, "frida-ps"), File("/data/local/tmp/frida-ps"), File("/data/data/com.termux/files/usr/bin/frida-ps"))
        private val cancelServer = java.util.concurrent.atomic.AtomicBoolean(false)
        private val serverCandidates = listOf(File(root, "frida-server"), File("/data/local/tmp/frida-server"), File("/system/bin/frida-server"))
        private val serverPort = 27042
        private var serverProcess: Process? = null

        fun importRuntime(context: android.content.Context, uri: Uri, kind: String): Result<String> = runCatching {
            require(kind == "client" || kind == "server") { "نوع Runtime غير مدعوم" }
            val destination = File(root, if (kind == "client") "frida" else "frida-server")
            val staging = File(root, destination.name + ".import.part")
            context.contentResolver.openInputStream(uri)?.use { input ->
                staging.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= 200L * 1024 * 1024) { "الملف المستورد يتجاوز حد الأمان" }
                        output.write(buffer, 0, n)
                    }
                }
            } ?: error("تعذر قراءة الملف من Storage Access Framework")
            require(staging.length() > 0L) { "الملف التنفيذي فارغ" }
            if (kind == "server") {
                val abi = Build.SUPPORTED_ABIS.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") }
                    ?: error("ABI الجهاز غير مدعوم")
                com.matheus.app.frida.OfficialGadgetDownloader.validateElf(staging, abi)
            }
            check(staging.renameTo(destination) || runCatching { staging.copyTo(destination, overwrite = true); staging.delete(); true }.getOrDefault(false)) {
                "تعذر تثبيت الملف المستورد"
            }
            require(destination.setExecutable(true, false)) { "تعذر منح الملف صلاحية التنفيذ داخل مساحة التطبيق" }
            val version = version(listOf(destination.absolutePath, "--version"))
                ?: throw IllegalArgumentException("الملف لا يعمل كـ Frida $kind أو لا يعرض إصدارًا صالحًا")
            "$kind: $version"
        }

        fun inspect(): RuntimeStatus {
            val client = findExecutable(clientCandidates, "frida")
                ?: return RuntimeStatus(EngineState.CLIENT_MISSING, null, null, "Frida CLI Client غير متاح داخل Matheus. نزّل frida-server وشغّله بـRoot، وثبّت Frida CLI في Termux للاتصال.", rootGranted = checkRoot(), executable = null)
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

        fun stopServer() { runCatching { serverProcess?.destroy() }; serverProcess = null }

        fun cancelServerDownload() { cancelServer.set(true) }

        @Volatile private var serverValidationCache: Triple<String, Long, Boolean>? = null

        /** Disk-backed server readiness; a verified downloaded server is never downloaded again. */
        fun serverStatus(): ServerStatus {
            val abi = Build.SUPPORTED_ABIS.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") }
            val candidates = listOf(File(root, "frida-server"), File("/data/local/tmp/frida-server"), File("/system/bin/frida-server"))
            val server = candidates.firstOrNull { it.isFile && it.length() > 0L }
                ?: return ServerStatus(false, true, null, 0L, abi, "frida-server غير منزّل بعد")
            if (abi == null) return ServerStatus(false, false, server.absolutePath, server.length(), null, "ABI الجهاز غير مدعوم")
            val key = Triple(server.absolutePath, server.length() xor server.lastModified(), false)
            val cached = serverValidationCache
            val valid = if (cached != null && cached.first == key.first && cached.second == key.second) cached.third else {
                val checked = runCatching { com.matheus.app.frida.OfficialGadgetDownloader.validateElf(server, abi); true }.getOrDefault(false)
                serverValidationCache = Triple(key.first, key.second, checked)
                checked
            }
            return if (valid) ServerStatus(true, false, server.absolutePath, server.length(), abi, "frida-server جاهز ومتحقق محلياً؛ لا حاجة لتنزيله مجدداً")
            else ServerStatus(false, true, server.absolutePath, server.length(), abi, "يوجد frida-server محلي لكن تحقق ELF/ABI فشل؛ يلزم تنزيل رسمي جديد")
        }

        fun ensureServerDownloaded(onProgress: (Long, Long) -> Unit = { _, _ -> }): Result<String> {
            val status = serverStatus()
            return if (status.ready) Result.success(status.message) else downloadServer(onProgress)
        }

        /** Downloads the pinned official frida-server for this device ABI (resumable, verified). */
        fun downloadServer(onProgress: (Long, Long) -> Unit = { _, _ -> }): Result<String> = runCatching {
            serverStatus().takeIf { it.ready }?.let { return@runCatching it.message }
            val abi = Build.SUPPORTED_ABIS.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") }
                ?: error("ABI الجهاز غير مدعوم: ${Build.SUPPORTED_ABIS.joinToString()}")
            cancelServer.set(false)
            val destination = File(root, "frida-server")
            val result = com.matheus.app.frida.OfficialGadgetDownloader.downloadServer(abi, destination, { cancelServer.get() }, onProgress)
            "تم تنزيل frida-server ${result.asset.version} لـ$abi والتحقق منه (SHA-256: ${result.extractedSha256.take(16)}…). شغّله بصلاحية Root."
        }

        /**
         * Real root path: installs the verified server to /data/local/tmp via su,
         * starts it, and only reports success after the endpoint answers.
         */
        fun startRootServer(): Result<String> = runCatching {
            check(checkRoot()) { "لا توجد صلاحية Root؛ لا يمكن تشغيل frida-server لحقن تطبيقات أخرى" }
            val server = File(root, "frida-server")
            check(server.isFile && server.length() > 0) { "frida-server غير منزّل؛ نزّله أولاً من التنزيل الرسمي" }
            com.matheus.app.frida.OfficialGadgetDownloader.validateElf(
                server,
                Build.SUPPORTED_ABIS.first { it in setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") }
            )
            val install = run(
                listOf("su", "-c", "cp '${server.absolutePath}' /data/local/tmp/frida-server && chmod 755 /data/local/tmp/frida-server && /data/local/tmp/frida-server --version"),
                20
            ) ?: error("فشل تثبيت frida-server عبر Root")
            val version = install.trim().lineSequence().firstOrNull { it.matches(Regex("\\d+\\.\\d+.*")) }
                ?: error("frida-server المثبت لم يعرض إصداراً صالحاً: ${install.take(200)}")
            run(listOf("su", "-c", "pkill -f frida-server; nohup /data/local/tmp/frida-server -l 127.0.0.1:$serverPort >/data/local/tmp/frida-server.log 2>&1 &"), 10)
            val deadline = System.currentTimeMillis() + 8_000
            while (System.currentTimeMillis() < deadline) {
                if (probe("127.0.0.1", serverPort)) {
                    return@runCatching "frida-server $version يعمل بصلاحية Root على 127.0.0.1:$serverPort. يلزم Frida CLI Client (مثل Termux) لإثبات البروتوكول وتنفيذ Attach/Spawn."
                }
                Thread.sleep(400)
            }
            error("بدأ frida-server لكن المنفذ $serverPort لم يستجب؛ راجع /data/local/tmp/frida-server.log")
        }

        fun stopRootServer(): Result<String> = runCatching {
            check(checkRoot()) { "لا توجد صلاحية Root لإيقاف frida-server" }
            run(listOf("su", "-c", "pkill -f frida-server"), 10)
            stopServer()
            "تم إيقاف frida-server"
        }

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
        @Volatile private var rootCache: Pair<Long, Boolean>? = null
        fun checkRoot(): Boolean {
            val now = System.currentTimeMillis()
            rootCache?.let { (at, value) -> if (now - at < 60_000) return value }
            val value = run(listOf("su", "-c", "id"), 5)?.contains("uid=0") == true
            rootCache = now to value
            return value
        }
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
        @Volatile var lastError: String? = null
            private set
        @Volatile private var cache: TargetLoadResult? = null
        @Volatile private var cacheAtMs: Long = 0L

        /**
         * Enumerates installed user + system apps without probing Frida/root and
         * without opening every APK. Gadget inspection is lazy (selection time),
         * because opening hundreds of ZIPs was why the picker stayed at (0).
         * Results are cached for five minutes; errors are returned, not hidden.
         */
        @Synchronized
        fun load(forceRefresh: Boolean = false): TargetLoadResult {
            val now = System.currentTimeMillis()
            cache?.takeIf { !forceRefresh && now - cacheAtMs < CACHE_TTL_MS }?.let {
                return it.copy(fromCache = true, elapsedMs = 0L)
            }
            val startedAt = now
            return try {
                val packages = installedPackages()
                var skipped = 0
                val targets = packages.mapNotNull { pkg ->
                    val info = pkg.applicationInfo ?: run { skipped++; return@mapNotNull null }
                    runCatching {
                        Target(
                            label = runCatching { info.loadLabel(packageManager).toString() }
                                .getOrDefault(info.packageName).ifBlank { info.packageName },
                            packageName = info.packageName,
                            running = false,
                            gadget = false,
                            debuggable = (info.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
                            gadgetInfo = GadgetInfo(false, null, null, null, null, null, null, "لم يُفحص Gadget بعد؛ يُفحص عند اختيار التطبيق"),
                            versionName = pkg.versionName,
                            versionCode = runCatching { pkg.longVersionCode }.getOrDefault(0L),
                            abi = abiFromNativeDir(info.nativeLibraryDir),
                            systemApp = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                            installed = true,
                            sourceApkPath = info.sourceDir
                        )
                    }.getOrElse { skipped++; null }
                }.sortedWith(compareBy<Target> { it.systemApp }.thenBy { it.label.lowercase(Locale.ROOT) })
                val error = when {
                    packages.isEmpty() -> "PackageManager أعاد صفر حزمة؛ تحقق من QUERY_ALL_PACKAGES في النسخة المثبتة"
                    targets.isEmpty() -> "وُجدت ${packages.size} حزمة لكن تعذر تحويلها إلى أهداف (تخطي $skipped)"
                    skipped > 0 -> "تم تخطي $skipped حزمة أثناء التعداد"
                    else -> null
                }
                lastError = error
                TargetLoadResult(targets, packages.size, error, false, System.currentTimeMillis() - startedAt, skipped)
                    .also { cache = it; cacheAtMs = System.currentTimeMillis() }
            } catch (t: Throwable) {
                val message = "فشل تعداد التطبيقات المثبتة: ${t.message ?: t.javaClass.simpleName}"
                lastError = message
                val stale = cache
                if (stale != null) stale.copy(error = message, fromCache = true, elapsedMs = System.currentTimeMillis() - startedAt)
                else TargetLoadResult(emptyList(), 0, message, false, System.currentTimeMillis() - startedAt)
            }
        }

        fun list(): List<Target> = load().targets

        fun entries(): List<com.matheus.app.frida.FridaTargets.AppEntry> = list().map { it.toEntry() }

        fun searchResult(query: String, filter: com.matheus.app.frida.FridaTargets.Filter): TargetLoadResult {
            val loaded = load()
            val kept = com.matheus.app.frida.FridaTargets.filter(loaded.targets.map { it.toEntry() }, query, filter)
                .map { it.packageName }.toSet()
            // Preserve FridaTargets ordering (gadget/running/user first), not package order.
            val byPackage = loaded.targets.associateBy { it.packageName }
            val ordered = com.matheus.app.frida.FridaTargets.filter(loaded.targets.map { it.toEntry() }, query, filter)
                .mapNotNull { byPackage[it.packageName] }
            return loaded.copy(targets = ordered.ifEmpty { loaded.targets.filter { it.packageName in kept } })
        }

        fun search(query: String, filter: com.matheus.app.frida.FridaTargets.Filter): List<Target> =
            searchResult(query, filter).targets

        /** Lazy ZIP inspection for one selected target only. Call from IO. */
        fun enrichGadgetInfo(target: Target): Target {
            val path = target.sourceApkPath ?: return target
            val info = inspectGadget(path)
            return target.copy(gadget = info.libraryFound, gadgetInfo = info, abi = info.abi ?: target.abi)
        }

        /** Reads an APK chosen from files and returns it as a target. Call from IO. */
        fun fromApkFile(file: File): Result<Target> = runCatching {
            require(file.isFile && file.length() > 0L) { "ملف APK غير موجود أو فارغ: ${file.absolutePath}" }
            val pkg = archivePackageInfo(file.absolutePath)
                ?: error("تعذر قراءة بيانات APK؛ الملف تالف أو ليس حزمة Android صالحة")
            val info = pkg.applicationInfo ?: error("APK بلا ApplicationInfo")
            info.sourceDir = file.absolutePath
            info.publicSourceDir = file.absolutePath
            val gadgetInfo = inspectGadget(file.absolutePath)
            Target(
                label = runCatching { info.loadLabel(packageManager).toString() }.getOrDefault(pkg.packageName)
                    .ifBlank { pkg.packageName },
                packageName = pkg.packageName,
                running = false,
                gadget = gadgetInfo.libraryFound,
                debuggable = (info.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
                gadgetInfo = gadgetInfo,
                versionName = pkg.versionName,
                versionCode = runCatching { pkg.longVersionCode }.getOrDefault(0L),
                abi = gadgetInfo.abi ?: abiFromNativeDir(info.nativeLibraryDir),
                systemApp = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                installed = false,
                sourceApkPath = file.absolutePath
            )
        }

        /** Copies a SAF-selected APK into cache (bounded), then reads it as a target. Call from IO. */
        fun fromApkUri(context: android.content.Context, uri: Uri): Result<Target> = runCatching {
            val dir = File(context.cacheDir, "frida-targets").apply { mkdirs() }
            val destination = File(dir, "target-${System.currentTimeMillis()}.apk")
            val staging = File(dir, destination.name + ".part")
            context.contentResolver.openInputStream(uri)?.use { input ->
                staging.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_TARGET_APK_BYTES) { "ملف APK يتجاوز حد الأمان (${MAX_TARGET_APK_BYTES / 1024 / 1024} MiB)" }
                        output.write(buffer, 0, count)
                    }
                }
            } ?: error("تعذر قراءة APK المختار من الملفات")
            check(staging.renameTo(destination) || runCatching { staging.copyTo(destination, overwrite = true); staging.delete(); true }.getOrDefault(false)) {
                "تعذر حفظ APK المختار في ذاكرة التطبيق المؤقتة"
            }
            fromApkFile(destination).getOrThrow()
        }.onFailure { lastError = it.message ?: it.javaClass.simpleName }

        fun checkConnection(target: Target, status: RuntimeStatus): Connection = if (target.packageName.isBlank()) Connection(false, "لم يتم اختيار هدف") else if (target.gadget && target.gadgetInfo.configurationValid) Connection(true, "سيتم استخدام Gadget بعد التحقق من endpoint") else if (status.state != EngineState.BACKEND_VERIFIED) Connection(false, status.message) else Connection(true, "Backend Frida متحقق؛ سيُستخدم Attach أو Spawn مرة واحدة")

        private fun Target.toEntry() = com.matheus.app.frida.FridaTargets.AppEntry(
            label, packageName, versionName, versionCode, abi, debuggable, systemApp, running, gadget
        )

        private fun installedPackages(): List<PackageInfo> {
            // No GET_META_DATA: metadata bundles made enumeration slow and can fail wholesale.
            return if (Build.VERSION.SDK_INT >= 33) {
                packageManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getInstalledPackages(0)
            }
        }

        private fun archivePackageInfo(path: String): PackageInfo? {
            return if (Build.VERSION.SDK_INT >= 33) {
                packageManager.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageArchiveInfo(path, 0)
            }
        }

        private fun abiFromNativeDir(nativeLibraryDir: String?): String? =
            nativeLibraryDir?.split('/')?.lastOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") }

        companion object {
            const val CACHE_TTL_MS = 5L * 60L * 1000L
            const val MAX_TARGET_APK_BYTES = 512L * 1024L * 1024L
        }

        private fun inspectGadget(sourceApkPath: String): GadgetInfo = try {
            ZipFile(File(sourceApkPath)).use { zip ->
                var library: java.util.zip.ZipEntry? = null
                var config: java.util.zip.ZipEntry? = null
                val enumeration = zip.entries()
                while (enumeration.hasMoreElements() && (library == null || config == null)) {
                    val entry = enumeration.nextElement()
                    val name = entry.name.substringAfterLast('/').lowercase()
                    if (library == null && name in setOf("libfrida-gadget.so", "libgadget.so")) library = entry
                    if (config == null && name in setOf("libfrida-gadget.config.so", "libgadget.config.so", "frida-gadget.config", "gadget.config")) config = entry
                }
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
        fun list(): List<Script> = directory.listFiles { f -> f.extension == "js" }?.sortedBy { it.name }?.mapNotNull { f -> runCatching { Script(f.nameWithoutExtension, f.readText(), f) }.getOrNull() }.orEmpty()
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
            fun reader(stream: java.io.InputStream, kind: String) = Thread { runCatching { stream.bufferedReader().forEachLine { line -> runCatching { val event = parseLine(line, kind); events += event; if (event.kind == "connection") state = SessionState.CONNECTED; if (event.kind == "script") state = SessionState.SCRIPT_LOADING; if (event.kind == "message" && state != SessionState.STOPPING) state = SessionState.RUNNING; runCatching { listener.onEvent(event) }; runCatching { persist() } } } } }.apply { name = "frida-$kind-$id"; isDaemon = true; start() }
            reader(p.inputStream, "stdout"); reader(p.errorStream, "stderr")
            Thread { exitCode = runCatching { p.waitFor() }.getOrNull(); stoppedAt = System.currentTimeMillis(); if (state == SessionState.STOPPING || state == SessionState.CONNECTED || state == SessionState.SCRIPT_LOADING || state == SessionState.RUNNING) state = if (exitCode == 0 || state == SessionState.STOPPING) SessionState.STOPPED else SessionState.FAILED; else if (state != SessionState.STOPPED) state = SessionState.FAILED; runCatching { persist() } }.apply { name = "frida-wait-$id"; isDaemon = true; start() }
        }
        @Synchronized fun stop() { val p = process ?: run { state = SessionState.STOPPED; stoppedAt = System.currentTimeMillis(); return }; state = SessionState.STOPPING; runCatching { p.outputStream.close() }; runCatching { p.destroy() }; if (!runCatching { p.waitFor(2, TimeUnit.SECONDS) }.getOrDefault(false)) runCatching { p.destroyForcibly() }; stoppedAt = System.currentTimeMillis(); if (!p.isAlive) state = SessionState.STOPPED }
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
