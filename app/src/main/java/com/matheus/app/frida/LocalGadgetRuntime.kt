package com.matheus.app.frida

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeoutException

/**
 * Loads the verified official Frida Gadget into Matheus' own `:gadget`
 * process; it never injects another app.
 *
 * Primary path (see [GadgetLoadPlan]): dlopen the embedded Gadget directly
 * from the read-only `nativeLibraryDir`, where the bundled
 * `libfrida-gadget.config.so` points Gadget's script interaction at the
 * writable `agent.js` in `filesDir` with `on_change=reload`. The previous
 * flow copied Gadget into writable `filesDir` just to place the config
 * beside it; that writable-executable load is what modern Android
 * W^X/SELinux policy restricts and where the `:gadget` process died
 * natively on device. A private copy is now only a fallback for users
 * whose `filesDir` does not match the bundled config's absolute script
 * path, and that copy is made read-only+executable before dlopen.
 */
class LocalGadgetRuntime(context: Context) {
    enum class State { NOT_DOWNLOADED, EMBEDDED_READY, DOWNLOADING, DOWNLOAD_FAILED, DOWNLOADED, VALIDATING, INVALID_PACKAGE, ABI_MISMATCH, EXTRACTION_FAILED, READY, LOADING, LOADED, SCRIPT_RUNNING, SCRIPT_FAILED, STOPPING, STOPPED }

    data class Status(
        val abi: String?, val gadgetVersion: String, val loaded: Boolean, val message: String,
        val eventCount: Int, val state: State,
        /** True when a verified embedded/downloaded Gadget can be started without another download. */
        val ready: Boolean = state in setOf(State.EMBEDDED_READY, State.READY, State.LOADED, State.SCRIPT_RUNNING),
        /** True only when neither the embedded Gadget nor a verified local copy is available. */
        val needsDownload: Boolean = !ready && state == State.NOT_DOWNLOADED,
        /** embedded-apk, downloaded, or none. */
        val source: String = "none"
    )
    enum class ProgressStage { PREPARING, VALIDATING, LOADING_NATIVE, WAITING_FOR_SCRIPT, RUNNING, STOPPING, STOPPED, FAILED, CANCELLED }
    data class Progress(val stage: ProgressStage, val message: String, val elapsedMs: Long = 0L)
    class Operation internal constructor(private val future: Future<*>, private val cancelFlag: AtomicBoolean) {
        fun cancel(): Boolean { cancelFlag.set(true); return future.cancel(true) }
        val isDone: Boolean get() = future.isDone
        val isCancelled: Boolean get() = future.isCancelled
    }
    data class DownloadProgress(val downloaded: Long, val total: Long)

    private val app = context.applicationContext
    private val root = File(app.filesDir, "frida/local-gadget").apply { mkdirs() }
    private val scriptFile = File(root, GadgetLoadPlan.SCRIPT_NAME)
    private val libraryFile = File(root, GADGET_NAME)
    private val configFile = File(root, GadgetLoadPlan.CONFIG_NAME)
    private val metadataFile = File(root, "gadget.json")
    private val failureFile = File(root, "download-failure.txt")
    private val stageFile = File(root, STAGE_FILE_NAME)
    private val engineScripts = File(app.filesDir, "frida/scripts")
    private val scriptManager = com.matheus.app.FridaEngine.ScriptManager(engineScripts)
    private val cancelDownload = AtomicBoolean(false)
    @Volatile private var state: State = State.NOT_DOWNLOADED
    @Volatile private var downloadedVersion: String? = null
    @Volatile private var lastFailure: String? = null
    @Volatile private var source: String = "none"
    @Volatile private var diskReady: Boolean = false
    @Volatile private var embeddedReady: Boolean = false
    private val cachedAbi: String? by lazy { runCatching { NativeGadgetBridge.nativeAbi() }.getOrNull()?.takeIf { it in SUPPORTED_ABIS } }
    private val operationExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "matheus-frida-gadget").apply { isDaemon = true } }

    init {
        FridaEventStore.configure(app)
        downloadedVersion = runCatching { JSONObject(metadataFile.readText()).optString("version").takeIf { it.isNotBlank() } }.getOrNull()
        lastFailure = runCatching { failureFile.takeIf { it.isFile }?.readText(Charsets.UTF_8)?.takeIf { it.isNotBlank() } }.getOrNull()
        source = runCatching { JSONObject(metadataFile.readText()).optString("source").ifBlank { if (libraryFile.isFile) "downloaded" else "none" } }.getOrDefault("none")
        diskReady = hasVerifiedDiskCopy()
        state = when {
            gadgetLoaded.get() -> State.LOADED
            diskReady -> State.READY
            embeddedGadgetAvailable() -> State.EMBEDDED_READY
            lastFailure != null -> State.DOWNLOAD_FAILED
            else -> State.NOT_DOWNLOADED
        }
        if (state == State.EMBEDDED_READY) source = "embedded-apk"
        diagnostic("runtime", "تهيئة LocalGadgetRuntime: state=$state abi=${processAbi()} version=${downloadedVersion ?: "none"} plan=${loadPlan().source} (${loadPlan().reason})")
    }

    /** Current load plan; re-reads the bundled config so diagnostics stay truthful. */
    fun loadPlan(): GadgetLoadPlan.Plan {
        val nativeDir = app.applicationInfo.nativeLibraryDir
        val embedded = nativeDir?.let { File(it, GADGET_NAME) }
        val config = nativeDir?.let { File(it, GadgetLoadPlan.CONFIG_NAME) }
        return GadgetLoadPlan.choose(
            nativeLibraryDir = nativeDir,
            privateRoot = root.absolutePath,
            embeddedLibraryExists = embedded?.isFile == true,
            embeddedConfigJson = config?.takeIf { it.isFile }
                ?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
        )
    }

    private fun javaBridgeFile(): File? =
        app.applicationInfo.nativeLibraryDir
            ?.let { File(it, GadgetLoadPlan.JAVA_BRIDGE_NAME) }
            ?.takeIf { it.isFile }

    private fun pageSize(): Long =
        runCatching { android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) }
            .getOrDefault(4096L).takeIf { it > 0 } ?: 4096L

    private fun processName(): String =
        if (Build.VERSION.SDK_INT >= 28) {
            runCatching { android.app.Application.getProcessName() }.getOrNull() ?: "pid=${android.os.Process.myPid()}"
        } else "pid=${android.os.Process.myPid()}"

    /** Stage marker + event, so a native death leaves its last reached stage behind. */
    private fun stage(name: String, detail: String) {
        runCatching { writeAtomically(stageFile, "$name\n${System.currentTimeMillis()}\n$detail") }
        diagnostic("stage", "$name: $detail")
    }

    @Synchronized
    fun downloadGadget(onProgress: (DownloadProgress) -> Unit = { _ -> }): Result<Status> = runCatching {
        if (isReady()) return@runCatching status()
        check(!gadgetLoaded.get()) { "لا يمكن استبدال Gadget بعد تحميله؛ أعد تشغيل Matheus أولاً" }
        check(state != State.DOWNLOADING && state != State.LOADING && state != State.STOPPING) { "عملية Frida أخرى قيد التنفيذ: $state" }
        val abi = processAbi() ?: run { state = State.ABI_MISMATCH; error("ABI العملية غير مدعوم: ${Build.SUPPORTED_ABIS.joinToString()}") }
        cancelDownload.set(false)
        lastFailure = null
        runCatching { failureFile.delete() }
        state = State.DOWNLOADING
        diagnostic("download", "بدء تنزيل Frida Gadget الرسمي: abi=$abi")
        val result = OfficialGadgetDownloader.downloadLatest(abi, libraryFile, { cancelDownload.get() }) { done, total -> onProgress(DownloadProgress(done, total)) }
        downloadedVersion = result.asset.version
        lastFailure = null
        runCatching { failureFile.delete() }
        writeAtomically(metadataFile, JSONObject().put("version", result.asset.version).put("abi", abi).put("assetName", result.asset.name).put("archiveSize", result.asset.size).put("archiveSha256", result.asset.archiveSha256 ?: JSONObject.NULL).put("archiveDigestPublished", result.asset.archiveSha256 != null).put("extractedSha256", result.extractedSha256).put("extractedSize", result.bytes).put("url", result.asset.url).put("source", "downloaded").toString(2))
        makeReadOnlyExecutable(libraryFile)
        state = State.VALIDATING
        validatePrivateCopy(abi)
        state = State.READY
        source = "downloaded"; diskReady = true
        diagnostic("download", "اكتمل التنزيل والتحقق: version=${result.asset.version} archiveDigestPublished=${result.asset.archiveSha256 != null} archiveSha256=${result.asset.archiveSha256 ?: "not-published"} extractedSha256=${result.extractedSha256}")
        status(if (result.asset.archiveSha256 != null) "تم تنزيل Gadget الرسمي والتحقق من بصمة SHA-256 وELF؛ لم يتم تحميله بعد." else "تم تنزيل Gadget من إصدار Frida الرسمي والتحقق من الحجم وELF؛ GitHub لم ينشر بصمة SHA-256 لهذا الملف.")
    }.onFailure {
        val detail = it.message ?: it.javaClass.simpleName
        if (state == State.DOWNLOADING || state == State.VALIDATING) state = if (detail.contains("ABI", true)) State.ABI_MISMATCH else State.DOWNLOAD_FAILED
        lastFailure = detail
        runCatching { writeAtomically(failureFile, detail) }
        diagnostic("failure", "فشل تنزيل/تحقق Gadget state=$state: $detail")
    }

    fun cancelDownload() { cancelDownload.set(true); diagnostic("download", "طلب إلغاء تنزيل Gadget") }

    /**
     * Verifies the Gadget bundled in the APK (jniLibs) against the pinned
     * SHA-256. On the primary path nothing is copied: Gadget is dlopen()ed
     * from the read-only nativeLibraryDir and the bundled config beside it
     * points at the writable agent script. Only when that config cannot
     * name this user's script path is a private, read-only copy installed.
     */
    @Synchronized
    fun prepareEmbeddedGadget(): Result<Status> = runCatching {
        if (gadgetLoaded.get()) return@runCatching status()
        val abi = processAbi() ?: run { state = State.ABI_MISMATCH; error("ABI العملية غير مدعوم: ${Build.SUPPORTED_ABIS.joinToString()}") }
        val nativeDir = app.applicationInfo.nativeLibraryDir
            ?: error("مجلد المكتبات الأصلية غير متاح")
        val embedded = File(nativeDir, GADGET_NAME)
        check(embedded.isFile) { "Gadget المدمج غير موجود في APK لهذا الـABI ($abi)" }
        val pinned = OfficialGadgetDownloader.PINNED_GADGET_SHA256[abi]
            ?: error("لا توجد بصمة مثبّتة لـABI $abi")
        val embeddedSha = OfficialGadgetDownloader.sha256(embedded)
        check(embeddedSha == pinned) { "SHA-256 لـGadget المدمج لا يطابق البصمة المثبّتة؛ تم رفضه" }
        OfficialGadgetDownloader.validateElf(embedded, abi)
        checkAlignment(embedded, abi)
        downloadedVersion = OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION
        source = "embedded-apk"
        val plan = loadPlan()
        if (plan.embedded) {
            embeddedReady = true
            state = State.EMBEDDED_READY
            stage("preflight-embedded", "Gadget المدمج متحقق وسيُحمّل من nativeLibraryDir مباشرة: abi=$abi sha256=$embeddedSha alignment=${OfficialGadgetDownloader.maxLoadAlignment(embedded)} pageSize=${pageSize()} config=${plan.configPath} script=${plan.scriptPath}")
            status("Gadget المدمج في التطبيق جاهز ومتحقق من بصمته؛ سيُحمّل من مجلد المكتبات الأصلية مباشرة.")
        } else {
            // Fallback: bundled config cannot name this user's script path.
            diagnostic("embedded", "مسار nativeLibraryDir غير قابل للاستخدام (${plan.reason})؛ تثبيت نسخة خاصة للقراءة فقط")
            installPrivateCopy(embedded, abi, embeddedSha)
            state = State.READY
            status("Gadget المدمج جاهز كنسخة خاصة للقراءة فقط؛ لم يُحمّل بعد.")
        }
    }.onFailure {
        if (state != State.ABI_MISMATCH) state = State.INVALID_PACKAGE
        lastFailure = it.message ?: it.javaClass.simpleName
        diagnostic("failure", "فشل تجهيز Gadget المدمج: $lastFailure")
    }

    private fun installPrivateCopy(embedded: File, abi: String, embeddedSha: String) {
        val staging = File(root, GADGET_NAME + ".install.part")
        embedded.inputStream().buffered().use { input -> staging.outputStream().buffered().use { input.copyTo(it) } }
        // Rename replaces even a read-only previous copy; the copyTo fallback
        // must delete first because the old copy is intentionally not writable.
        check(staging.renameTo(libraryFile) || runCatching {
            libraryFile.delete(); staging.copyTo(libraryFile, overwrite = true); staging.delete(); true
        }.getOrDefault(false)) { "تعذر تثبيت Gadget المدمج في مساحة التطبيق" }
        makeReadOnlyExecutable(libraryFile)
        downloadedVersion = OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION
        writeAtomically(metadataFile, JSONObject().put("version", downloadedVersion).put("abi", abi)
            .put("assetName", OfficialGadgetDownloader.assetName(downloadedVersion!!, abi))
            .put("archiveSize", 0).put("archiveSha256", JSONObject.NULL).put("archiveDigestPublished", false)
            .put("extractedSha256", embeddedSha).put("extractedSize", libraryFile.length())
            .put("url", "https://github.com/frida/frida/releases/download/$downloadedVersion/" + OfficialGadgetDownloader.assetName(downloadedVersion!!, abi))
            .put("source", "embedded-apk").toString(2))
        state = State.VALIDATING
        validatePrivateCopy(abi)
        diskReady = true
        diagnostic("embedded", "تم تثبيت نسخة Gadget الخاصة (للقراءة فقط) والتحقق من بصمتها: abi=$abi sha256=$embeddedSha")
    }

    /** W^X hygiene: a dlopen()ed file must not be writable by this process. */
    private fun makeReadOnlyExecutable(file: File) {
        file.setReadable(true, true)
        file.setExecutable(true, true)
        file.setWritable(false, false)
    }

    fun embeddedGadgetAvailable(): Boolean {
        val abi = processAbi() ?: return false
        val dir = app.applicationInfo.nativeLibraryDir ?: return false
        return File(dir, GADGET_NAME).isFile && OfficialGadgetDownloader.PINNED_GADGET_SHA256.containsKey(abi)
    }

    @Synchronized
    fun start(scriptName: String, source: String): Result<Status> = runCatching {
        check(state != State.DOWNLOADING && state != State.LOADING && state != State.STOPPING) { "عملية Frida أخرى قيد التنفيذ: $state" }
        require(source.isNotBlank()) { "السكربت فارغ" }
        require(source.length <= MAX_SCRIPT_CHARS) { "تجاوز السكربت الحد المسموح ($MAX_SCRIPT_CHARS حرف)" }
        val validation = scriptManager.validate(source)
        require(validation.valid) { validation.reason }
        val abi = processAbi() ?: run { state = State.ABI_MISMATCH; error("ABI العملية غير مدعوم") }
        if (!embeddedReady && !diskReady) {
            prepareEmbeddedGadget().getOrElse { throw IllegalStateException("لا Gadget مدمج صالح ولا منزّل: ${it.message}") }
        }
        val plan = loadPlan()
        val library = File(plan.libraryPath)
        state = State.VALIDATING
        if (plan.embedded) {
            val pinned = OfficialGadgetDownloader.PINNED_GADGET_SHA256[abi]
                ?: error("لا توجد بصمة مثبّتة لـABI $abi")
            check(library.isFile && OfficialGadgetDownloader.sha256(library) == pinned) {
                state = State.INVALID_PACKAGE; "SHA-256 لـGadget المدمج لا يطابق البصمة المثبّتة؛ تم رفض التحميل"
            }
            OfficialGadgetDownloader.validateElf(library, abi)
            checkAlignment(library, abi)
        } else {
            if (!library.isFile || downloadedVersion != OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION) {
                prepareEmbeddedGadget().getOrElse { throw IllegalStateException("لا Gadget صالح للنسخة الخاصة: ${it.message}") }
            }
            validatePrivateCopy(abi)
            makeReadOnlyExecutable(libraryFile)
        }
        val bridge = javaBridgeFile()
        stage(
            "preflight",
            "source=${plan.source} reason=${plan.reason} library=${plan.libraryPath} config=${plan.configPath} " +
                "script=${plan.scriptPath} bridge=${bridge?.absolutePath ?: "missing"} abi=$abi " +
                "android=${Build.VERSION.RELEASE}/sdk=${Build.VERSION.SDK_INT} pageSize=${pageSize()} " +
                "alignment=${OfficialGadgetDownloader.maxLoadAlignment(library)} gadgetVersion=${OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION} " +
                "process=${processName()} pid=${android.os.Process.myPid()}"
        )
        val saved = scriptManager.save(scriptName, source)
        writeAtomically(
            scriptFile,
            GadgetScriptWrapper.build(
                saved.source,
                File(root, "events.jsonl").absolutePath,
                bridge?.absolutePath
            )
        )
        scriptFile.setReadable(true, true)
        stage("script-written", "agent.js كُتب ذرياً (${scriptFile.length()} bytes) قبل أي تحميل أصلي")
        if (!plan.embedded) {
            writeAtomically(configFile, GadgetLoadPlan.configJson(plan.scriptPath))
            stage("config-written", "إعداد النسخة الخاصة كُتب بجانب المكتبة: ${configFile.absolutePath}")
        } else {
            stage("config-verified", "الإعداد المضمّن بجانب Gadget يشير إلى سكربت هذا المستخدم: ${plan.configPath}")
        }
        val wasLoaded = gadgetLoaded.get()
        state = State.LOADING
        stage("before-dlopen", "استدعاء JNI loadGadget path=${plan.libraryPath} allowedDir=${plan.allowedDirectory} alreadyLoaded=$wasLoaded")
        val nativeError = NativeGadgetBridge.loadGadget(plan.libraryPath, plan.allowedDirectory, stageFile.absolutePath)
        check(nativeError == null) { state = State.SCRIPT_FAILED; "تعذر تحميل Frida Gadget الأصلي: $nativeError" }
        gadgetLoaded.set(true)
        state = State.LOADED
        stage("after-dlopen", if (wasLoaded) "Gadget كان محملاً؛ بانتظار حدث إعادة تحميل السكربت" else "dlopen نجح وعاد؛ بانتظار حدث تنفيذ السكربت")
        // Truthful state: only claim SCRIPT_RUNNING after the script's own event arrives.
        val enteredAt = System.currentTimeMillis()
        val running = (0 until 24).any {
            if (events().any { e -> e.kind == "runtime" && e.message.contains("Gadget script entered") && e.time >= enteredAt - 1_000 }) true
            else { Thread.sleep(250L); false }
        }
        if (running) {
            state = State.SCRIPT_RUNNING
            stage("script-event-received", "وصل حدث تنفيذ السكربت من Gadget فعلياً")
        } else {
            stage("script-event-timeout", "حُمّل Gadget لكن حدث تنفيذ السكربت لم يصل خلال المهلة؛ راجع آخر مرحلة وdlerror في التشخيص")
        }
        status(when {
            running -> "Frida Gadget يعمل فعلياً داخل Matheus ووصل حدث تنفيذ السكربت."
            wasLoaded -> "تم حفظ السكربت وتحميل Gadget، لكن حدث التنفيذ لم يصل خلال المهلة؛ راقب الأحداث."
            else -> "تم تحميل Gadget، لكن حدث تنفيذ السكربت لم يصل خلال المهلة؛ لم يُدَّعَ نجاح التشغيل."
        })
    }.onFailure {
        if (state !in setOf(State.ABI_MISMATCH, State.INVALID_PACKAGE, State.SCRIPT_FAILED)) state = State.SCRIPT_FAILED
        diagnostic("failure", "فشل تشغيل Frida state=$state: ${it.message ?: it.javaClass.simpleName}")
    }

    @Synchronized
    fun stop(): Result<Status> = runCatching {
        check(gadgetLoaded.get()) { "لا توجد جلسة Gadget داخلية محملة" }
        state = State.STOPPING
        diagnostic("lifecycle", "طلب إيقاف آمن: لن يتم dlclose للمكتبة الأصلية")
        writeAtomically(
            scriptFile,
            GadgetScriptWrapper.build(
                "Matheus.emit('session', 'تم إيقاف instrumentation وإعادة تحميل سكربت خامل');",
                File(root, "events.jsonl").absolutePath,
                javaBridgeFile()?.absolutePath
            )
        )
        val stopObserved = (0 until 20).any {
            if (events().any { event -> event.kind == "session" && event.message.contains("سكربت خامل") }) true
            else { Thread.sleep(250L); false }
        }
        check(stopObserved) { "لم يثبت وصول سكربت الإيقاف الخامل إلى Event Store" }
        state = State.STOPPED
        status("أُرسل سكربت خامل. تبقى المكتبة محملة حتى إغلاق العملية لتجنب عدم الاستقرار.")
    }

    fun status(): Status {
        if (state == State.LOADED && events().any { it.kind == "runtime" && it.message.contains("Gadget script entered") }) state = State.SCRIPT_RUNNING
        return status(when {
            processAbi() == null -> "ABI العملية غير مدعوم"
            gadgetLoaded.get() -> "Frida Gadget محمّل داخل عملية Matheus فقط؛ لا يوجد حقن لتطبيقات أخرى"
            state == State.DOWNLOAD_FAILED -> "فشل تنزيل Frida Gadget: ${lastFailure ?: "لا توجد تفاصيل محفوظة؛ انسخ التشخيص"}"
            state == State.ABI_MISMATCH -> "ABI غير متوافق: ${lastFailure ?: "راجع التشخيص"}"
            state == State.EMBEDDED_READY -> "Gadget المدمج جاهز ومتحقق؛ لا حاجة لأي تنزيل"
            diskReady || state == State.READY -> "Gadget جاهز ومتحقق ومحفوظ محلياً؛ لا حاجة لأي تنزيل"
            embeddedGadgetAvailable() -> "Gadget المدمج متاح وسيُتحقق من بصمته قبل التحميل"
            !libraryFile.isFile -> "لا يوجد Gadget مدمج أو محلي صالح؛ يلزم التنزيل الرسمي مرة واحدة"
            else -> "يوجد Gadget محلي لكنه يحتاج إعادة تحقق قبل التشغيل"
        })
    }

    fun scripts() = scriptManager.list()
    fun saveScript(name: String, source: String) = scriptManager.save(name, source)
    fun deleteScript(name: String) = scriptManager.delete(name)
    fun events() = FridaEventStore.list()
    fun clearEvents() = FridaEventStore.clear()

    fun exportDiagnostics(): String = buildString {
        val plan = loadPlan()
        val library = File(plan.libraryPath)
        appendLine("Matheus Frida local diagnostics")
        appendLine("state=$state")
        appendLine("source=$source")
        appendLine("loadPlan=${plan.source} reason=${plan.reason}")
        appendLine("libraryPath=${plan.libraryPath} exists=${library.isFile} size=${if (library.isFile) library.length() else 0} writable=${library.canWrite()}")
        appendLine("configPath=${plan.configPath} exists=${File(plan.configPath).isFile}")
        appendLine("scriptPath=${plan.scriptPath} exists=${scriptFile.isFile} size=${scriptFile.length()}")
        appendLine("javaBridge=${javaBridgeFile()?.absolutePath ?: "missing"}")
        appendLine("abi=${processAbi()}")
        appendLine("supportedAbis=${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine("android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} targetSdk=${app.applicationInfo.targetSdkVersion}")
        appendLine("version=${downloadedVersion ?: OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION}")
        appendLine("loaded=${gadgetLoaded.get()}")
        appendLine("pageSize=${pageSize()}")
        appendLine("gadgetLoadAlignment=" + if (library.isFile) OfficialGadgetDownloader.maxLoadAlignment(library) else 0)
        appendLine("process=${processName()} pid=${android.os.Process.myPid()}")
        appendLine("lastStage=" + runCatching { stageFile.readText(Charsets.UTF_8).replace('\n', ' ') }.getOrDefault("none"))
        appendLine("lastFailure=${lastFailure ?: "none"}")
        appendLine("events:")
        events().forEach { appendLine("${it.time}\t${it.kind}\t${it.message}") }
    }

    private fun status(message: String): Status {
        val ready = isReady()
        return Status(processAbi(), downloadedVersion ?: OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION, gadgetLoaded.get(), message, events().size, state,
            ready = ready, needsDownload = !ready && !embeddedGadgetAvailable() && !diskReady, source = source)
    }

    /** Cheap, disk-backed readiness check for UI polling; never hashes or downloads. */
    fun isReady(): Boolean = gadgetLoaded.get() || diskReady || embeddedReady || state == State.EMBEDDED_READY || embeddedGadgetAvailable()

    fun needsDownload(): Boolean = !isReady()

    /**
     * Ensures a verified Gadget exists. Embedded Gadget is preferred and an
     * already-ready Gadget is returned immediately. Call from IO.
     */
    @Synchronized
    fun ensureReady(onDownloadProgress: (DownloadProgress) -> Unit = { _ -> }): Result<Status> {
        if (gadgetLoaded.get()) return Result.success(status())
        if (embeddedGadgetAvailable()) return prepareEmbeddedGadget()
        if (diskReady) { state = State.READY; return Result.success(status()) }
        return downloadGadget(onDownloadProgress)
    }

    /** Starts on a dedicated daemon thread; callbacks may arrive off the UI thread. */
    fun startAsync(
        scriptName: String,
        source: String,
        timeoutMs: Long = 30_000L,
        onProgress: (Progress) -> Unit = { _ -> },
        onComplete: (Result<Status>) -> Unit = { _ -> }
    ): Operation {
        val cancelled = AtomicBoolean(false)
        val startedAt = System.currentTimeMillis()
        fun progress(stage: ProgressStage, message: String) {
            runCatching { onProgress(Progress(stage, message, System.currentTimeMillis() - startedAt)) }
        }
        val future = operationExecutor.submit {
            val result = try {
                progress(ProgressStage.PREPARING, "تجهيز Gadget المدمج/المحلي دون تنزيل إن كان جاهزاً")
                if (cancelled.get()) throw InterruptedException("أُلغي تشغيل Frida قبل التحميل الأصلي")
                ensureReady().getOrThrow()
                progress(ProgressStage.VALIDATING, "التحقق من بصمة Gadget وELF")
                if (cancelled.get()) throw InterruptedException("أُلغي تشغيل Frida قبل التحميل الأصلي")
                progress(ProgressStage.LOADING_NATIVE, "تحميل مكتبة Gadget الأصلية على خيط مخصص")
                // start() itself is bounded: native load plus at most ~6s script-event wait.
                val started = start(scriptName, source).getOrThrow()
                if (System.currentTimeMillis() - startedAt > timeoutMs) {
                    throw TimeoutException("تجاوز تشغيل Frida مهلة ${timeoutMs}ms؛ الحالة الحالية ${started.state}")
                }
                progress(if (started.state == State.SCRIPT_RUNNING) ProgressStage.RUNNING else ProgressStage.WAITING_FOR_SCRIPT, started.message)
                Result.success(started)
            } catch (t: Throwable) {
                val cancelledNow = cancelled.get() || t is InterruptedException
                if (cancelledNow) Thread.currentThread().interrupt()
                progress(if (cancelledNow) ProgressStage.CANCELLED else ProgressStage.FAILED, t.message ?: t.javaClass.simpleName)
                Result.failure(t)
            }
            runCatching { onComplete(result) }
        }
        return Operation(future, cancelled)
    }

    fun stopAsync(onProgress: (Progress) -> Unit = { _ -> }, onComplete: (Result<Status>) -> Unit = { _ -> }): Operation {
        val cancelled = AtomicBoolean(false)
        val future = operationExecutor.submit {
            runCatching { onProgress(Progress(ProgressStage.STOPPING, "إيقاف جلسة Frida بسكربت خامل")) }
            val result = stop()
            runCatching { onProgress(Progress(if (result.isSuccess) ProgressStage.STOPPED else ProgressStage.FAILED, result.fold({ it.message }, { it.message ?: "فشل الإيقاف" }))) }
            runCatching { onComplete(result) }
        }
        return Operation(future, cancelled)
    }

    fun restartAsync(
        scriptName: String, source: String,
        onProgress: (Progress) -> Unit = { _ -> },
        onComplete: (Result<Status>) -> Unit = { _ -> }
    ): Operation {
        val cancelled = AtomicBoolean(false)
        val future = operationExecutor.submit {
            if (gadgetLoaded.get()) stop()
            // start() replaces agent.js; Gadget on_change=reload applies the new script.
            val result = if (cancelled.get()) Result.failure(InterruptedException("أُلغيت إعادة تشغيل Frida")) else start(scriptName, source)
            runCatching { onProgress(Progress(if (result.isSuccess) ProgressStage.RUNNING else ProgressStage.FAILED, result.fold({ it.message }, { it.message ?: "فشلت إعادة التشغيل" }))) }
            runCatching { onComplete(result) }
        }
        return Operation(future, cancelled)
    }

    private fun hasVerifiedDiskCopy(): Boolean {
        if (!libraryFile.isFile || downloadedVersion == null || !metadataFile.isFile) return false
        if (downloadedVersion != OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION) return false
        val abi = processAbi() ?: return false
        val metadata = runCatching { JSONObject(metadataFile.readText()) }.getOrNull() ?: return false
        if (metadata.optString("abi") != abi) return false
        if (metadata.optString("version") != downloadedVersion) return false
        if (metadata.optLong("extractedSize", -1L) != libraryFile.length()) return false
        if (!metadata.optString("extractedSha256").matches(Regex("[0-9a-f]{64}"))) return false
        return runCatching { OfficialGadgetDownloader.validateElf(libraryFile, abi); true }.getOrDefault(false)
    }

    private fun processAbi(): String? = cachedAbi

    /**
     * 16 KiB-page devices abort in the linker on 4 KiB-aligned libraries;
     * refuse cleanly (fail-closed, including unparseable alignment) instead
     * of crashing natively.
     */
    private fun checkAlignment(library: File, abi: String) {
        val alignment = OfficialGadgetDownloader.maxLoadAlignment(library)
        val page = pageSize()
        check(GadgetLoadPlan.isAlignmentCompatible(alignment, page)) {
            state = State.INVALID_PACKAGE
            "محاذاة Gadget ($alignment) غير متوافقة مع حجم صفحة الجهاز ($page) لـABI $abi؛ رُفض قبل dlopen حتى لا تنهار العملية. يلزم إصدار Gadget بمحاذاة كافية لهذا الجهاز."
        }
    }

    private fun validatePrivateCopy(abi: String) {
        check(libraryFile.isFile && libraryFile.length() > 4) { state = State.INVALID_PACKAGE; "Gadget غير موجود؛ نزّل الأصل الرسمي أولاً" }
        check(metadataFile.isFile && downloadedVersion != null) { state = State.INVALID_PACKAGE; "Gadget موجود بلا سجل تنزيل رسمي موثق" }
        val metadata = runCatching { JSONObject(metadataFile.readText()) }.getOrElse { state = State.INVALID_PACKAGE; error("ملف gadget.json تالف") }
        check(metadata.optString("abi") == abi) { state = State.ABI_MISMATCH; "ABI المحفوظ لا يطابق ABI العملية: ${metadata.optString("abi")} != $abi" }
        check(metadata.optString("version") == downloadedVersion && downloadedVersion == OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION && metadata.optString("assetName") == OfficialGadgetDownloader.assetName(downloadedVersion!!, abi)) { state = State.INVALID_PACKAGE; "بيانات إصدار أو ABI Gadget غير متطابقة أو قديمة؛ أعد التجهيز" }
        check(OfficialGadgetDownloader.isOfficialHttpsUrl(metadata.optString("url"))) { state = State.INVALID_PACKAGE; "رابط Gadget المحفوظ غير آمن" }
        check(metadata.optLong("extractedSize", -1L) == libraryFile.length()) { state = State.INVALID_PACKAGE; "حجم Gadget تغير بعد التحقق" }
        val actualSha = OfficialGadgetDownloader.sha256(libraryFile)
        check(metadata.optString("extractedSha256") == actualSha) { state = State.INVALID_PACKAGE; "SHA-256 لملف Gadget تغير؛ تم رفض التحميل" }
        OfficialGadgetDownloader.validateElf(libraryFile, abi)
        checkAlignment(libraryFile, abi)
        state = State.READY
        diskReady = true
        diagnostic("validation", "تم التحقق من Gadget: abi=$abi version=$downloadedVersion sha256=$actualSha")
    }

    private fun diagnostic(kind: String, message: String) = FridaEventStore.record(kind, message)

    private fun writeAtomically(destination: File, contents: String) { val temp = File(destination.parentFile, destination.name + ".tmp-${android.os.Process.myPid()}"); temp.outputStream().use { out -> out.write(contents.toByteArray(Charsets.UTF_8)); out.flush(); runCatching { out.fd.sync() } }; check(temp.renameTo(destination) || runCatching { temp.copyTo(destination, overwrite = true); temp.delete(); true }.getOrDefault(false)) { "تعذرت كتابة ${destination.name} ذرياً" } }

    companion object {
        const val MAX_SCRIPT_CHARS = 80_000
        const val GADGET_NAME = GadgetLoadPlan.GADGET_NAME
        const val STAGE_FILE_NAME = "gadget-stage.txt"
        private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        private val gadgetLoaded = AtomicBoolean(false)
    }
}
