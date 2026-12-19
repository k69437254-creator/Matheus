package com.matheus.app.frida

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Loads a previously verified official Frida Gadget into Matheus itself; it never injects another app. */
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
    private val scriptFile = File(root, "agent.js")
    private val libraryFile = File(root, GADGET_NAME)
    private val configFile = File(root, "libfrida-gadget.config.so")
    private val metadataFile = File(root, "gadget.json")
    private val failureFile = File(root, "download-failure.txt")
    private val engineScripts = File(app.filesDir, "frida/scripts")
    private val scriptManager = com.matheus.app.FridaEngine.ScriptManager(engineScripts)
    private val cancelDownload = AtomicBoolean(false)
    @Volatile private var state: State = State.NOT_DOWNLOADED
    @Volatile private var downloadedVersion: String? = null
    @Volatile private var lastFailure: String? = null
    @Volatile private var source: String = "none"
    @Volatile private var diskReady: Boolean = false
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
        diagnostic("runtime", "تهيئة LocalGadgetRuntime: state=$state abi=${processAbi()} version=${downloadedVersion ?: "none"}")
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
        writeAtomically(metadataFile, JSONObject().put("version", result.asset.version).put("abi", abi).put("assetName", result.asset.name).put("archiveSize", result.asset.size).put("archiveSha256", result.asset.archiveSha256 ?: JSONObject.NULL).put("archiveDigestPublished", result.asset.archiveSha256 != null).put("extractedSha256", result.extractedSha256).put("extractedSize", result.bytes).put("url", result.asset.url).toString(2))
        state = State.VALIDATING
        validateGadget(abi)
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
     * Installs the Gadget bundled in the APK (jniLibs) into private storage so the
     * script config can sit beside it. Verified against the pinned SHA-256; this is
     * the offline, no-download path and is preferred over downloading.
     */
    @Synchronized
    fun prepareEmbeddedGadget(): Result<Status> = runCatching {
        if (gadgetLoaded.get()) return@runCatching status()
        if (diskReady && hasVerifiedDiskCopy()) { state = State.READY; return@runCatching status() }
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
        val staging = File(root, GADGET_NAME + ".install.part")
        embedded.inputStream().buffered().use { input -> staging.outputStream().buffered().use { input.copyTo(it) } }
        check(staging.renameTo(libraryFile) || runCatching { staging.copyTo(libraryFile, overwrite = true); staging.delete(); true }.getOrDefault(false)) {
            "تعذر تثبيت Gadget المدمج في مساحة التطبيق"
        }
        // dlopen needs the copied library readable+executable by this app only.
        libraryFile.setReadable(true, true)
        libraryFile.setExecutable(true, true)
        downloadedVersion = OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION
        writeAtomically(metadataFile, JSONObject().put("version", downloadedVersion).put("abi", abi)
            .put("assetName", OfficialGadgetDownloader.assetName(downloadedVersion!!, abi))
            .put("archiveSize", 0).put("archiveSha256", JSONObject.NULL).put("archiveDigestPublished", false)
            .put("extractedSha256", embeddedSha).put("extractedSize", libraryFile.length())
            .put("url", "https://github.com/frida/frida/releases/download/$downloadedVersion/" + OfficialGadgetDownloader.assetName(downloadedVersion!!, abi))
            .put("source", "embedded-apk").toString(2))
        state = State.VALIDATING
        validateGadget(abi)
        state = State.READY
        source = "embedded-apk"; diskReady = true
        diagnostic("embedded", "تم تثبيت Gadget المدمج والتحقق من بصمته: abi=$abi sha256=$embeddedSha")
        status("Gadget المدمج في التطبيق جاهز ومتحقق من بصمته؛ لم يُحمّل بعد.")
    }.onFailure {
        if (state != State.ABI_MISMATCH) state = State.INVALID_PACKAGE
        lastFailure = it.message ?: it.javaClass.simpleName
        diagnostic("failure", "فشل تجهيز Gadget المدمج: $lastFailure")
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
        if (!diskReady || !libraryFile.isFile || downloadedVersion == null) {
            prepareEmbeddedGadget().getOrElse { throw IllegalStateException("لا Gadget مدمج صالح ولا منزّل: ${it.message}") }
        }
        state = State.VALIDATING
        validateGadget(abi)
        val saved = scriptManager.save(scriptName, source)
        writeAtomically(scriptFile, wrapScript(saved.source))
        val configuration = JSONObject().put("interaction", JSONObject().put("type", "script").put("path", scriptFile.absolutePath).put("on_change", "reload")).put("teardown", "minimal")
        writeAtomically(configFile, configuration.toString(2))
        val wasLoaded = gadgetLoaded.get()
        state = State.LOADING
        diagnostic("native", "استدعاء JNI loadGadget path=${libraryFile.absolutePath} alreadyLoaded=$wasLoaded")
        val nativeError = NativeGadgetBridge.loadGadget(libraryFile.absolutePath, root.absolutePath)
        check(nativeError == null) { state = State.SCRIPT_FAILED; "تعذر تحميل Frida Gadget الأصلي: $nativeError" }
        gadgetLoaded.set(true)
        state = State.LOADED
        FridaEventStore.record("runtime", if (wasLoaded) "تم تحديث السكربت؛ انتظار event التنفيذ" else "تم تحميل Gadget داخل Matheus؛ انتظار دليل event من السكربت")
        // Truthful state: only claim SCRIPT_RUNNING after the script's own event arrives.
        val enteredAt = System.currentTimeMillis()
        val running = (0 until 24).any {
            if (events().any { e -> e.kind == "runtime" && e.message.contains("Gadget script entered") && e.time >= enteredAt - 1_000 }) true
            else { Thread.sleep(250L); false }
        }
        if (running) state = State.SCRIPT_RUNNING
        status(when {
            running -> "Frida Gadget يعمل فعلياً داخل Matheus ووصل event تنفيذ السكربت."
            wasLoaded -> "تم حفظ السكربت وتحميل Gadget، لكن event التنفيذ لم يصل خلال المهلة؛ راقب الأحداث."
            else -> "تم تحميل Gadget، لكن event تنفيذ السكربت لم يصل خلال المهلة؛ لم يُدَّعَ نجاح التشغيل."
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
        writeAtomically(scriptFile, wrapScript("Matheus.emit('session', 'تم إيقاف instrumentation وإعادة تحميل سكربت خامل');"))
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
        appendLine("Matheus Frida local diagnostics")
        appendLine("state=$state")
        appendLine("abi=${processAbi()}")
        appendLine("supportedAbis=${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine("version=${downloadedVersion ?: "unknown"}")
        appendLine("library=${libraryFile.absolutePath} exists=${libraryFile.isFile} size=${libraryFile.length()}")
        appendLine("loaded=${gadgetLoaded.get()}")
        appendLine("pageSize=" + runCatching { android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) }.getOrDefault(-1L))
        appendLine("gadgetLoadAlignment=" + if (libraryFile.isFile) OfficialGadgetDownloader.maxLoadAlignment(libraryFile) else 0)
        appendLine("process=${android.os.Process.myPid()}")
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
    fun isReady(): Boolean = gadgetLoaded.get() || diskReady || state == State.EMBEDDED_READY || embeddedGadgetAvailable()

    fun needsDownload(): Boolean = !isReady()

    /**
     * Ensures a verified local Gadget exists. Embedded Gadget is preferred and
     * an already-ready Gadget is returned immediately. Call from IO.
     */
    @Synchronized
    fun ensureReady(onDownloadProgress: (DownloadProgress) -> Unit = { _ -> }): Result<Status> {
        if (gadgetLoaded.get() || diskReady) { if (!gadgetLoaded.get()) state = State.READY; return Result.success(status()) }
        if (embeddedGadgetAvailable()) return prepareEmbeddedGadget()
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
        val abi = processAbi() ?: return false
        val metadata = runCatching { JSONObject(metadataFile.readText()) }.getOrNull() ?: return false
        if (metadata.optString("abi") != abi) return false
        if (metadata.optString("version") != downloadedVersion) return false
        if (metadata.optLong("extractedSize", -1L) != libraryFile.length()) return false
        if (!metadata.optString("extractedSha256").matches(Regex("[0-9a-f]{64}"))) return false
        return runCatching { OfficialGadgetDownloader.validateElf(libraryFile, abi); true }.getOrDefault(false)
    }

    private fun processAbi(): String? = cachedAbi

    private fun validateGadget(abi: String) {
        check(libraryFile.isFile && libraryFile.length() > 4) { state = State.INVALID_PACKAGE; "Gadget غير موجود؛ نزّل الأصل الرسمي أولاً" }
        check(metadataFile.isFile && downloadedVersion != null) { state = State.INVALID_PACKAGE; "Gadget موجود بلا سجل تنزيل رسمي موثق" }
        val metadata = runCatching { JSONObject(metadataFile.readText()) }.getOrElse { state = State.INVALID_PACKAGE; error("ملف gadget.json تالف") }
        check(metadata.optString("abi") == abi) { state = State.ABI_MISMATCH; "ABI المحفوظ لا يطابق ABI العملية: ${metadata.optString("abi")} != $abi" }
        check(metadata.optString("version") == downloadedVersion && metadata.optString("assetName") == OfficialGadgetDownloader.assetName(downloadedVersion!!, abi)) { state = State.INVALID_PACKAGE; "بيانات إصدار أو ABI Gadget غير متطابقة" }
        check(OfficialGadgetDownloader.isOfficialHttpsUrl(metadata.optString("url"))) { state = State.INVALID_PACKAGE; "رابط Gadget المحفوظ غير آمن" }
        check(metadata.optLong("extractedSize", -1L) == libraryFile.length()) { state = State.INVALID_PACKAGE; "حجم Gadget تغير بعد التحقق" }
        val actualSha = OfficialGadgetDownloader.sha256(libraryFile)
        check(metadata.optString("extractedSha256") == actualSha) { state = State.INVALID_PACKAGE; "SHA-256 لملف Gadget تغير؛ تم رفض التحميل" }
        OfficialGadgetDownloader.validateElf(libraryFile, abi)
        // 16 KiB-page devices abort in the linker on 4 KiB-aligned libraries;
        // refuse cleanly with a clear message instead of a native crash.
        val pageSize = runCatching { android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) }.getOrDefault(4096L)
        val alignment = OfficialGadgetDownloader.maxLoadAlignment(libraryFile)
        check(alignment == 0L || alignment >= pageSize) {
            state = State.INVALID_PACKAGE
            "محاذاة Gadget ($alignment) أصغر من حجم صفحة الجهاز ($pageSize)؛ تحميله قد يُجهض العملية، لذا رُفض قبل dlopen. يلزم إصدار Gadget بمحاذاة 16KiB لهذا الجهاز."
        }
        state = State.READY
        diskReady = true
        diagnostic("validation", "تم التحقق من Gadget: abi=$abi version=$downloadedVersion sha256=$actualSha")
    }

    private fun diagnostic(kind: String, message: String) = FridaEventStore.record(kind, message)

    private fun wrapScript(userSource: String) = """
        'use strict';
        var __matheusHandles = [];
        globalThis.Matheus = {
          emit: function(kind, message) { try { Java.perform(function() { var Store = Java.use('com.matheus.app.frida.FridaEventStore'); Store.record(String(kind), String(message)); }); } catch (e) { console.error('[Matheus event sink] ' + e); } },
          track: function(handle) { __matheusHandles.push(handle); return handle; },
          detachAll: function() { __matheusHandles.splice(0).forEach(function(handle) { try { handle.detach(); } catch (e) {} }); }
        };
        Matheus.emit('runtime', 'Gadget script entered in Matheus process');
        $userSource
    """.trimIndent()

    private fun writeAtomically(destination: File, contents: String) { val temp = File(destination.parentFile, destination.name + ".tmp-${android.os.Process.myPid()}"); temp.outputStream().use { out -> out.write(contents.toByteArray(Charsets.UTF_8)); out.flush(); runCatching { out.fd.sync() } }; check(temp.renameTo(destination) || runCatching { temp.copyTo(destination, overwrite = true); temp.delete(); true }.getOrDefault(false)) { "تعذرت كتابة ${destination.name} ذرياً" } }

    companion object {
        const val MAX_SCRIPT_CHARS = 80_000
        const val GADGET_NAME = "libfrida-gadget.so"
        private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        private val gadgetLoaded = AtomicBoolean(false)
    }
}
