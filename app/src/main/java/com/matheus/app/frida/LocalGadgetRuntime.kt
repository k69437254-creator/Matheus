package com.matheus.app.frida

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Loads a previously verified official Frida Gadget into Matheus itself; it never injects another app. */
class LocalGadgetRuntime(context: Context) {
    enum class State { NOT_DOWNLOADED, DOWNLOADING, DOWNLOAD_FAILED, DOWNLOADED, VALIDATING, INVALID_PACKAGE, ABI_MISMATCH, EXTRACTION_FAILED, READY, LOADING, LOADED, SCRIPT_RUNNING, SCRIPT_FAILED, STOPPING, STOPPED }

    data class Status(val abi: String?, val gadgetVersion: String, val loaded: Boolean, val message: String, val eventCount: Int, val state: State)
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

    init {
        FridaEventStore.configure(app)
        downloadedVersion = runCatching { JSONObject(metadataFile.readText()).optString("version").takeIf { it.isNotBlank() } }.getOrNull()
        lastFailure = runCatching { failureFile.takeIf { it.isFile }?.readText(Charsets.UTF_8)?.takeIf { it.isNotBlank() } }.getOrNull()
        state = when {
            gadgetLoaded.get() -> State.LOADED
            libraryFile.isFile && downloadedVersion != null -> State.DOWNLOADED
            lastFailure != null -> State.DOWNLOAD_FAILED
            else -> State.NOT_DOWNLOADED
        }
        diagnostic("runtime", "تهيئة LocalGadgetRuntime: state=$state abi=${processAbi()} version=${downloadedVersion ?: "none"}")
    }

    @Synchronized
    fun downloadGadget(onProgress: (DownloadProgress) -> Unit = { _ -> }): Result<Status> = runCatching {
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

    @Synchronized
    fun start(scriptName: String, source: String): Result<Status> = runCatching {
        check(state != State.DOWNLOADING && state != State.LOADING && state != State.STOPPING) { "عملية Frida أخرى قيد التنفيذ: $state" }
        require(source.isNotBlank()) { "السكربت فارغ" }
        require(source.length <= MAX_SCRIPT_CHARS) { "تجاوز السكربت الحد المسموح ($MAX_SCRIPT_CHARS حرف)" }
        val validation = scriptManager.validate(source)
        require(validation.valid) { validation.reason }
        val abi = processAbi() ?: run { state = State.ABI_MISMATCH; error("ABI العملية غير مدعوم") }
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
        FridaEventStore.record("runtime", if (wasLoaded) "تم تحديث السكربت؛ لم يُثبت تنفيذ السكربت بعد" else "تم تحميل Gadget داخل Matheus؛ انتظار دليل event من السكربت")
        status(if (wasLoaded) "تم حفظ السكربت. حالة LOADED لا تعني SCRIPT_RUNNING؛ راقب event الفعلي." else "تم تحميل Gadget. لم يُعلن SCRIPT_RUNNING لأن event فعلياً لم يُرصد بعد.")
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
            !libraryFile.isFile -> "لم يتم تنزيل Gadget الرسمي بعد؛ استخدم التنزيل المباشر للإصدار المثبّت"
            else -> "Gadget الرسمي متحقق ومحفوظ محلياً؛ لم يُحمّل بعد"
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
        appendLine("lastFailure=${lastFailure ?: "none"}")
        appendLine("events:")
        events().forEach { appendLine("${it.time}\t${it.kind}\t${it.message}") }
    }

    private fun status(message: String) = Status(processAbi(), downloadedVersion ?: OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION, gadgetLoaded.get(), message, events().size, state)

    private fun processAbi(): String? = runCatching { NativeGadgetBridge.nativeAbi() }.getOrNull()?.takeIf { it in SUPPORTED_ABIS }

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
        state = State.READY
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

    private fun writeAtomically(destination: File, contents: String) { val temp = File(destination.parentFile, destination.name + ".tmp"); temp.writeText(contents, Charsets.UTF_8); check(temp.renameTo(destination) || runCatching { temp.copyTo(destination, overwrite = true); temp.delete(); true }.getOrDefault(false)) { "تعذرت كتابة ${destination.name} ذرياً" } }

    companion object {
        const val MAX_SCRIPT_CHARS = 80_000
        const val GADGET_NAME = "libfrida-gadget.so"
        private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        private val gadgetLoaded = AtomicBoolean(false)
    }
}
