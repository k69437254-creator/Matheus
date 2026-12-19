package com.matheus.app.frida

import android.app.ActivityManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gadget host running in the separate `:gadget` process (see manifest).
 *
 * Root-cause fix for "the app exits when I press load-and-run": Frida Gadget
 * is native code. If its constructor or the Java bridge aborts on a given
 * device/ART (SIGABRT/SIGSEGV), no Java try/catch in the main process can
 * survive it — the whole app dies. Loading Gadget here means a native crash
 * kills only this disposable process; the main UI stays alive, reads the
 * shared event/result files, and reports the failure with diagnostics.
 */
class GadgetHostService : Service() {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "matheus-gadget-host").apply { isDaemon = true }
    }
    @Volatile private var runtime: LocalGadgetRuntime? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        FridaEventStore.configure(applicationContext)
        when (intent?.action) {
            GadgetProcessClient.ACTION_STOP -> executor.execute {
                val result = (runtime ?: LocalGadgetRuntime(this).also { runtime = it }).stop()
                GadgetProcessClient.writeResult(
                    this, intent.getStringExtra(GadgetProcessClient.EXTRA_REQUEST_ID).orEmpty(),
                    result.isSuccess && result.getOrNull()?.state == LocalGadgetRuntime.State.STOPPED,
                    result.fold({ it.state.name }, { "SCRIPT_FAILED" }),
                    result.fold({ it.message }, { it.message ?: "فشل إيقاف Gadget" })
                )
            }
            else -> executor.execute {
                val requestId = intent?.getStringExtra(GadgetProcessClient.EXTRA_REQUEST_ID).orEmpty()
                val request = GadgetProcessClient.readRequest(this)
                if (request == null || request.id != requestId) {
                    GadgetProcessClient.writeResult(this, requestId, false, "SCRIPT_FAILED", "طلب تشغيل Gadget غير موجود أو منتهٍ")
                    return@execute
                }
                // Marker written before any native load: if this process dies
                // natively, the main process finds the marker without a result
                // and can truthfully report a native Gadget crash.
                GadgetProcessClient.writeLoadingMarker(this, request.id)
                FridaEventStore.record("runtime", "بدء Gadget في عملية معزولة :gadget (pid=${android.os.Process.myPid()})")
                val activeRuntime = runtime ?: LocalGadgetRuntime(this).also { runtime = it }
                val prepared = activeRuntime.ensureReady()
                val result = if (prepared.isFailure) {
                    Result.failure(prepared.exceptionOrNull() ?: IllegalStateException("تعذر تجهيز Gadget"))
                } else {
                    activeRuntime.start(request.scriptName, request.source)
                }
                GadgetProcessClient.clearLoadingMarker(this)
                // Truthful result: a loaded Gadget whose script event never
                // arrived is a failure the user must see, not a success.
                val scriptRunning = result.getOrNull()?.state == LocalGadgetRuntime.State.SCRIPT_RUNNING
                GadgetProcessClient.writeResult(
                    this, request.id, result.isSuccess && scriptRunning,
                    result.fold({ it.state.name }, { "SCRIPT_FAILED" }),
                    result.fold({ it.message }, { it.message ?: "فشل تشغيل Gadget" })
                )
                FridaEventStore.record(
                    "runtime",
                    if (result.isSuccess && scriptRunning) "اكتمل تشغيل Gadget في العملية المعزولة ووصل حدث السكربت: ${result.getOrNull()?.state}"
                    else "فشل تشغيل Gadget في العملية المعزولة: state=${result.getOrNull()?.state} ${result.exceptionOrNull()?.message ?: result.getOrNull()?.message} lastStage=${GadgetProcessClient.readStage(this)}"
                )
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}

/** Main-process client for [GadgetHostService]; communicates via private files + shared events. */
object GadgetProcessClient {
    const val ACTION_START = "com.matheus.app.frida.GADGET_START"
    const val ACTION_STOP = "com.matheus.app.frida.GADGET_STOP"
    const val EXTRA_REQUEST_ID = "request_id"

    data class Request(val id: String, val scriptName: String, val source: String, val createdAt: Long)
    data class HostResult(val id: String, val ok: Boolean, val state: String, val message: String, val finishedAt: Long)

    private fun directory(context: Context): File =
        File(context.filesDir, "frida/local-gadget").apply { mkdirs() }
    private fun requestFile(context: Context) = File(directory(context), "gadget-request.json")
    private fun resultFile(context: Context) = File(directory(context), "gadget-result.json")
    private fun markerFile(context: Context) = File(directory(context), "gadget-loading.marker")
    private fun stageFile(context: Context) =
        File(directory(context), LocalGadgetRuntime.STAGE_FILE_NAME)

    /** Last load stage recorded before a possible native death, or null. */
    fun readStage(context: Context): String? =
        runCatching { stageFile(context).readText(Charsets.UTF_8).trim().replace('\n', ' ') }
            .getOrNull()?.takeIf { it.isNotBlank() }

    private fun writeAtomically(file: File, text: String) {
        val temp = File(file.parentFile, file.name + ".tmp-${android.os.Process.myPid()}")
        temp.writeText(text, Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }

    fun writeRequest(context: Context, request: Request) {
        writeAtomically(
            requestFile(context),
            JSONObject().put("id", request.id).put("scriptName", request.scriptName)
                .put("source", request.source).put("createdAt", request.createdAt).toString()
        )
        runCatching { resultFile(context).delete() }
    }

    fun readRequest(context: Context): Request? = runCatching {
        val json = JSONObject(requestFile(context).readText(Charsets.UTF_8))
        Request(json.getString("id"), json.optString("scriptName", "matheus-script"), json.getString("source"), json.optLong("createdAt"))
    }.getOrNull()

    fun writeResult(context: Context, id: String, ok: Boolean, state: String, message: String) {
        writeAtomically(
            resultFile(context),
            JSONObject().put("id", id).put("ok", ok).put("state", state)
                .put("message", message).put("finishedAt", System.currentTimeMillis()).toString()
        )
    }

    fun readResult(context: Context): HostResult? = runCatching {
        val json = JSONObject(resultFile(context).readText(Charsets.UTF_8))
        HostResult(json.optString("id"), json.optBoolean("ok"), json.optString("state"), json.optString("message"), json.optLong("finishedAt"))
    }.getOrNull()

    fun writeLoadingMarker(context: Context, requestId: String) {
        writeAtomically(markerFile(context), "$requestId\n${System.currentTimeMillis()}\n${android.os.Process.myPid()}")
    }

    fun clearLoadingMarker(context: Context) { runCatching { markerFile(context).delete() } }

    /** Non-null when a previous Gadget load died natively before producing a result. */
    fun previousNativeCrash(context: Context): String? {
        val marker = markerFile(context)
        if (!marker.isFile) return null
        val lines = runCatching { marker.readLines() }.getOrDefault(emptyList())
        val requestId = lines.getOrNull(0).orEmpty()
        val result = readResult(context)
        if (result != null && result.id == requestId) return null
        val stage = readStage(context)
        return "انهارت عملية Gadget الأصلية أثناء التحميل في المحاولة السابقة (طلب $requestId)؛ بقي التطبيق الرئيسي يعمل بفضل العزل." +
            (stage?.let { " آخر مرحلة مسجلة قبل الانهيار: $it." } ?: "") +
            " انسخ التشخيص وراجع أحداث Frida."
    }

    fun gadgetProcessAlive(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return false
        val expected = context.packageName + ":gadget"
        return manager.runningAppProcesses.orEmpty().any { it.processName == expected }
    }

    class Operation internal constructor(private val cancelled: AtomicBoolean) {
        fun cancel(): Boolean { cancelled.set(true); return true }
        val isCancelled: Boolean get() = cancelled.get()
    }

    /**
     * Starts Gadget in the isolated process and polls for its result.
     * If the isolated process dies without a result, that is reported as a
     * native Gadget crash — the main app never exits.
     */
    fun startAsync(
        context: Context,
        scriptName: String,
        source: String,
        timeoutMs: Long = 45_000L,
        onProgress: (LocalGadgetRuntime.Progress) -> Unit = { _ -> },
        onComplete: (Result<LocalGadgetRuntime.Status>) -> Unit = { _ -> }
    ): Operation {
        val app = context.applicationContext
        val cancelled = AtomicBoolean(false)
        val startedAt = System.currentTimeMillis()
        fun progress(stage: LocalGadgetRuntime.ProgressStage, message: String) {
            runCatching { onProgress(LocalGadgetRuntime.Progress(stage, message, System.currentTimeMillis() - startedAt)) }
        }
        Thread {
            val outcome: Result<LocalGadgetRuntime.Status> = runCatching {
                require(source.isNotBlank()) { "السكربت فارغ" }
                require(source.length <= LocalGadgetRuntime.MAX_SCRIPT_CHARS) {
                    "تجاوز السكربت الحد المسموح (${LocalGadgetRuntime.MAX_SCRIPT_CHARS} حرف)"
                }
                val runtime = LocalGadgetRuntime(app)
                progress(LocalGadgetRuntime.ProgressStage.PREPARING, "تجهيز Gadget والتحقق من البصمة وELF")
                runtime.ensureReady().getOrThrow()
                val request = Request(
                    id = "req-${System.currentTimeMillis()}",
                    scriptName = scriptName, source = source, createdAt = System.currentTimeMillis()
                )
                writeRequest(app, request)
                clearLoadingMarker(app)
                progress(LocalGadgetRuntime.ProgressStage.LOADING_NATIVE, "تحميل Gadget في عملية معزولة :gadget حتى لا ينهار التطبيق عند أي خطأ أصلي")
                app.startService(
                    Intent(app, GadgetHostService::class.java)
                        .setAction(ACTION_START).putExtra(EXTRA_REQUEST_ID, request.id)
                )
                val deadline = System.currentTimeMillis() + timeoutMs
                var sawProcess = false
                var result: HostResult? = null
                while (System.currentTimeMillis() < deadline && !cancelled.get()) {
                    result = readResult(app)?.takeIf { it.id == request.id }
                    if (result != null) break
                    if (gadgetProcessAlive(app)) sawProcess = true
                    else if (sawProcess && System.currentTimeMillis() - startedAt > 3_000L) break
                    Thread.sleep(300L)
                }
                if (cancelled.get()) throw InterruptedException("أُلغي تشغيل Gadget")
                val finalResult = result ?: run {
                    val crash = previousNativeCrash(app)
                    throw IllegalStateException(
                        crash ?: "لم تصل نتيجة Gadget خلال ${timeoutMs}ms؛ العملية المعزولة ${if (gadgetProcessAlive(app)) "ما تزال تعمل" else "توقفت"}. راجع أحداث Frida والتشخيص."
                    )
                }
                if (!finalResult.ok) throw IllegalStateException(finalResult.message)
                progress(LocalGadgetRuntime.ProgressStage.RUNNING, finalResult.message)
                runtime.status().copy(
                    loaded = true,
                    state = runCatching { LocalGadgetRuntime.State.valueOf(finalResult.state) }
                        .getOrDefault(LocalGadgetRuntime.State.LOADED),
                    message = finalResult.message + " (يعمل في عملية معزولة :gadget)",
                    ready = true, needsDownload = false
                )
            }
            if (outcome.isFailure) {
                progress(LocalGadgetRuntime.ProgressStage.FAILED, outcome.exceptionOrNull()?.message ?: "فشل Gadget")
            }
            runCatching { onComplete(outcome) }
        }.apply { isDaemon = true; name = "matheus-gadget-client" }.start()
        return Operation(cancelled)
    }

    fun stop(context: Context) {
        val app = context.applicationContext
        runCatching {
            app.startService(
                Intent(app, GadgetHostService::class.java)
                    .setAction(ACTION_STOP)
                    .putExtra(EXTRA_REQUEST_ID, "stop-${System.currentTimeMillis()}")
            )
        }
    }
}
