package com.matheus.app.frida

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Loads the official Frida Gadget into Matheus itself; it does not inject other apps. */
class LocalGadgetRuntime(context: Context) {
    enum class State { NOT_DOWNLOADED, DOWNLOADING, DOWNLOAD_FAILED, DOWNLOADED, VALIDATING, INVALID_PACKAGE, ABI_MISMATCH, EXTRACTION_FAILED, READY, LOADING, LOADED, SCRIPT_RUNNING, SCRIPT_FAILED, STOPPING, STOPPED }

    data class Status(
        val abi: String?,
        val gadgetVersion: String,
        val loaded: Boolean,
        val message: String,
        val eventCount: Int,
        val state: State = if (loaded) State.LOADED else State.NOT_DOWNLOADED
    )

    private val app = context.applicationContext
    private val root = File(app.filesDir, "frida/local-gadget").apply { mkdirs() }
    private val scriptFile = File(root, "agent.js")
    private val libraryFile = File(root, "libfrida-gadget.so")
    private val configFile = File(root, "libfrida-gadget.config.so")
    private val engineScripts = File(app.filesDir, "frida/scripts")
    private val scriptManager = com.matheus.app.FridaEngine.ScriptManager(engineScripts)
    @Volatile private var state = State.NOT_DOWNLOADED

    init {
        FridaEventStore.configure(app)
        state = when { gadgetLoaded.get() -> State.LOADED; libraryFile.isFile -> State.DOWNLOADED; else -> State.NOT_DOWNLOADED }
        diagnostic("runtime", "تهيئة LocalGadgetRuntime: state=$state abi=${runCatching { NativeGadgetBridge.nativeAbi() }.getOrNull()}")
    }

    @Synchronized
    fun start(scriptName: String, source: String): Result<Status> = runCatching {
        check(state != State.DOWNLOADING && state != State.LOADING && state != State.STOPPING) { "عملية Frida أخرى قيد التنفيذ: $state" }
        state = State.VALIDATING
        diagnostic("lifecycle", "بدء تحقق Gadget: script=$scriptName")
        require(source.isNotBlank()) { "السكربت فارغ" }
        require(source.length <= MAX_SCRIPT_CHARS) { "تجاوز السكربت الحد المسموح (${MAX_SCRIPT_CHARS} حرف)" }
        val validation = scriptManager.validate(source)
        require(validation.valid) { validation.reason }
        val abi = supportedAbi() ?: run { state = State.ABI_MISMATCH; error("لا تتوفر حزمة Frida Gadget متوافقة مع ABI هذا الجهاز: ${Build.SUPPORTED_ABIS.joinToString()}") }
        val expected = EXPECTED_SHA256[abi] ?: error("لا توجد بصمة منشورة لـ ABI: $abi")
        val packaged = File(app.applicationInfo.nativeLibraryDir, GADGET_NAME)
        check(packaged.isFile) { state = State.INVALID_PACKAGE; error("Gadget غير موجود ضمن APK لهذا ABI ($abi)") }
        check(sha256(packaged) == expected) { state = State.INVALID_PACKAGE; error("فشل تحقق SHA-256 لملف Gadget المضمّن؛ رفض التحميل") }
        state = State.DOWNLOADED

        if (!libraryFile.exists() || sha256(libraryFile) != expected) {
            state = State.DOWNLOADING
            val temp = File(root, "$GADGET_NAME.tmp")
            runCatching { packaged.inputStream().use { input -> temp.outputStream().use { output -> input.copyTo(output) } } }
                .onFailure { state = State.DOWNLOAD_FAILED; throw it }
            check(sha256(temp) == expected) { state = State.INVALID_PACKAGE; error("فشل تحقق SHA-256 بعد نسخ Gadget") }
            check(temp.renameTo(libraryFile) || runCatching { temp.copyTo(libraryFile, overwrite = true); temp.delete(); true }.getOrDefault(false)) {
                state = State.EXTRACTION_FAILED
                "تعذر تثبيت Gadget في مساحة التطبيق الخاصة"
            }
            libraryFile.setReadable(true, true)
        }
        state = State.READY

        val saved = scriptManager.save(scriptName, source)
        writeAtomically(scriptFile, wrapScript(saved.source))
        val configuration = JSONObject()
            .put("interaction", JSONObject()
                .put("type", "script")
                .put("path", scriptFile.absolutePath)
                .put("on_change", "reload"))
            .put("teardown", "minimal")
        writeAtomically(configFile, configuration.toString(2))
        val wasLoaded = gadgetLoaded.get()
        state = State.LOADING
        diagnostic("native", "استدعاء JNI loadGadget: path=${libraryFile.absolutePath} alreadyLoaded=$wasLoaded")
        val error = NativeGadgetBridge.loadGadget(libraryFile.absolutePath, root.absolutePath)
        check(error == null) {
            state = State.SCRIPT_FAILED
            diagnostic("native_error", "فشل JNI loadGadget: $error")
            "تعذر تحميل Frida Gadget الأصلي: $error"
        }
        gadgetLoaded.set(true)
        state = State.SCRIPT_RUNNING
        FridaEventStore.record("runtime", if (wasLoaded) "طلب إعادة تحميل السكربت المحفوظ: ${saved.name}" else "تم تحميل مكتبة Gadget الأصلية في عملية Matheus؛ انتظار حدث تهيئة السكربت")
        Status(abi, VERSION, true, if (wasLoaded) "تم حفظ السكربت وطلب إعادة تحميله بواسطة Gadget؛ تحقق من سجل الأحداث لتأكيد التنفيذ." else "تم تحميل Gadget الأصلي داخل عملية Matheus. تحقق من سجل الأحداث لتأكيد بدء السكربت.", FridaEventStore.list().size, state)
    }.onFailure {
        if (state != State.ABI_MISMATCH && state != State.INVALID_PACKAGE && state != State.DOWNLOAD_FAILED && state != State.EXTRACTION_FAILED && state != State.SCRIPT_FAILED) state = State.SCRIPT_FAILED
        diagnostic("failure", "فشل Frida state=$state: ${it.message ?: it.javaClass.simpleName}")
    }

    @Synchronized
    fun stop(): Result<Status> = runCatching {
        check(gadgetLoaded.get()) { "لا توجد جلسة Gadget داخلية محملة" }
        state = State.STOPPING
        diagnostic("lifecycle", "طلب إيقاف آمن: لن يتم dlclose للمكتبة الأصلية")
        writeAtomically(scriptFile, wrapScript("Matheus.emit('session', 'تم إيقاف instrumentation وإعادة تحميل سكربت خامل');"))
        state = State.STOPPED
        Status(supportedAbi(), VERSION, true, "أُرسل طلب الانتقال إلى سكربت خامل. تبقى مكتبة Gadget محملة حتى إغلاق عملية Matheus؛ لا يتم dlclose لتجنب عدم استقرار العملية.", FridaEventStore.list().size, state)
    }

    fun status(): Status {
        val abi = supportedAbi()
        val message = when {
            abi == null -> "ABI الجهاز غير مدعوم ضمن حزم Gadget الموقعة"
            gadgetLoaded.get() -> "Frida Gadget محمّل داخل عملية Matheus فقط"
            !File(app.applicationInfo.nativeLibraryDir, GADGET_NAME).isFile -> "مكتبة Gadget غير متاحة داخل APK لهذا ABI"
            else -> "Gadget مضمّن؛ لم يُحمّل بعد. لا يوجد حقن لتطبيقات أخرى"
        }
        return Status(abi, VERSION, gadgetLoaded.get(), message, FridaEventStore.list().size, state)
    }

    fun scripts(): List<com.matheus.app.FridaEngine.Script> = scriptManager.list()
    fun saveScript(name: String, source: String) = scriptManager.save(name, source)
    fun deleteScript(name: String) = scriptManager.delete(name)
    fun events(): List<FridaEventStore.Entry> = FridaEventStore.list()
    fun clearEvents() = FridaEventStore.clear()

    /** Export the local lifecycle/native trail; it never uploads file contents or discovered URLs. */
    fun exportDiagnostics(): String = buildString {
        appendLine("Matheus Frida local diagnostics")
        appendLine("version=$VERSION")
        appendLine("state=$state")
        appendLine("abi=${runCatching { NativeGadgetBridge.nativeAbi() }.getOrNull()}")
        appendLine("supportedAbis=${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine("library=${libraryFile.absolutePath} exists=${libraryFile.isFile} size=${libraryFile.length()}")
        appendLine("loaded=${gadgetLoaded.get()}")
        appendLine("events:")
        FridaEventStore.list().forEach { appendLine("${it.time}\t${it.kind}\t${it.message}") }
    }

    private fun diagnostic(kind: String, message: String) = FridaEventStore.record(kind, message)

    /** Use the process ABI, not the device's preference order (which may include 64-bit first for a 32-bit app). */
    private fun supportedAbi(): String? = runCatching { NativeGadgetBridge.nativeAbi() }
        .getOrNull()
        ?.takeIf { it in EXPECTED_SHA256 }

    private fun wrapScript(userSource: String): String = """
        'use strict';
        var __matheusHandles = [];
        globalThis.Matheus = {
          emit: function(kind, message) {
            try {
              Java.perform(function() {
                var Store = Java.use('com.matheus.app.frida.FridaEventStore');
                Store.record(String(kind), String(message));
              });
            } catch (e) { console.error('[Matheus event sink] ' + e); }
          },
          track: function(handle) { __matheusHandles.push(handle); return handle; },
          detachAll: function() {
            __matheusHandles.splice(0).forEach(function(handle) {
              try { handle.detach(); } catch (e) { console.error('[Matheus detach] ' + e); }
            });
          }
        };
        Matheus.emit('runtime', 'Gadget script entered in Matheus process');
        if (typeof rpc !== 'undefined') {
          rpc.exports = Object.assign({}, rpc.exports || {}, { dispose: function() { Matheus.detachAll(); } });
        }
        // User-owned instrumentation source follows. Use Matheus.emit(kind, message)
        // to persist events in the in-app event stream and Matheus.track(handle)
        // for hooks that should be detached when the script is reloaded/stopped.
        $userSource
    """.trimIndent()

    private fun writeAtomically(destination: File, contents: String) {
        val temp = File(destination.parentFile, destination.name + ".tmp")
        temp.writeText(contents, Charsets.UTF_8)
        check(temp.renameTo(destination) || runCatching { temp.copyTo(destination, overwrite = true); temp.delete(); true }.getOrDefault(false)) {
            "تعذرت كتابة ${destination.name} ذرياً"
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val VERSION = "16.7.19"
        const val MAX_SCRIPT_CHARS = 80_000
        const val GADGET_NAME = "libfrida-gadget.so"
        private val gadgetLoaded = AtomicBoolean(false)
        private val EXPECTED_SHA256 = mapOf(
            "arm64-v8a" to "61be4bbeae285bb19164dc9eebee58669f6ad2ab4b4d64422ea0a779731b0898",
            "armeabi-v7a" to "ffa00a56ca8e3eafd3642acec1e569e3c1e0f6a30383344d2b44d1364eacc544",
            "x86" to "446adadc87345310c465fa98c2c0878e7c00ef2316b757da9d4cff0773aca1db",
            "x86_64" to "66fd1cba961a99bb98e8bfd2a1399c6a35bb46b82f8793ef2353b0abbfced8b9"
        )
    }
}
