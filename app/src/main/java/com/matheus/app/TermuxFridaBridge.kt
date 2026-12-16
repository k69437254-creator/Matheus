package com.matheus.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import org.json.JSONArray
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** Runs Frida CLI inside Termux, not from Matheus' writable app sandbox. */
class TermuxFridaBridge(private val context: Context) {
    data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String, val error: String? = null) {
        val combined: String get() = listOf(stdout, stderr, error.orEmpty()).filter { it.isNotBlank() }.joinToString("\n")
        val successful: Boolean get() = exitCode == 0 && error == null
    }
    data class SessionStart(val id: String, val pid: Long, val message: String)
    data class FridaProcess(val name: String, val identifier: String, val pid: Int?)

    fun isTermuxInstalled(): Boolean = try {
        @Suppress("DEPRECATION")
        context.packageManager.getApplicationInfo(TERMUX_PACKAGE, 0)
        true
    } catch (_: Exception) { false }

    fun inspectTools(): CommandResult = execute(
        "set -eu; command -v frida; command -v frida-ps; printf 'FRIDA_VERSION='; frida --version; printf 'FRIDA_PS_VERSION='; frida-ps --version",
        "فحص أدوات Frida"
    )

    fun listProcesses(host: String, port: Int): Pair<CommandResult, List<FridaProcess>> {
        validateEndpoint(host, port)
        val result = execute("frida-ps -H ${shellQuote(host + ":" + port)} -j", "فحص Frida Gadget")
        if (!result.successful) return result to emptyList()
        val parsed = runCatching {
            val array = JSONArray(result.stdout.trim())
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                FridaProcess(
                    name = item.optString("name", ""),
                    identifier = item.optString("identifier", ""),
                    pid = item.optInt("pid", -1).takeIf { it > 0 }
                )
            }
        }.getOrDefault(emptyList())
        return result to parsed
    }

    fun startGadgetSession(host: String, port: Int, source: String): Result<SessionStart> = runCatching {
        validateEndpoint(host, port)
        require(source.isNotBlank()) { "اكتب سكربت JavaScript أولاً" }
        require(source.length <= MAX_SCRIPT_CHARS) { "حجم السكربت يتجاوز الحد الآمن (${MAX_SCRIPT_CHARS} حرف)" }
        val (probe, processes) = listProcesses(host, port)
        check(probe.successful) { probe.combined.ifBlank { "تعذر الاتصال بواجهة Frida" } }
        check(processes.any { it.name.equals("Gadget", true) || it.identifier == GADGET_IDENTIFIER }) {
            "لم يظهر Frida Gadget على $host:$port. افتح التطبيق الذي يحتوي Gadget وتأكد من إعداد Listen."
        }

        val id = UUID.randomUUID().toString().replace("-", "")
        val encoded = Base64.getEncoder().encodeToString(source.toByteArray(Charsets.UTF_8))
        val command = buildStartCommand(id, host, port, encoded)
        val result = execute(command, "بدء جلسة Frida Gadget", timeoutMs = 20_000L)
        check(result.successful) { result.combined.ifBlank { "فشل تشغيل جلسة Frida" } }
        val pid = Regex("MATHEUS_SESSION_STARTED:[a-f0-9]+:(\\d+)")
            .find(result.stdout)?.groupValues?.get(1)?.toLongOrNull()
            ?: error("لم يصل تأكيد تشغيل الجلسة من Termux: ${result.combined}")
        SessionStart(id, pid, result.combined)
    }

    fun readSession(id: String): CommandResult {
        validateSessionId(id)
        return execute(buildReadCommand(id), "قراءة سجل جلسة Frida")
    }

    fun stopSession(id: String): CommandResult {
        validateSessionId(id)
        return execute(buildStopCommand(id), "إيقاف جلسة Frida")
    }

    private fun execute(command: String, label: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): CommandResult {
        if (!isTermuxInstalled()) return CommandResult(-1, "", "", "Termux غير مثبت")
        val requestId = REQUESTS.incrementAndGet()
        val future = CompletableFuture<CommandResult>()
        TermuxCommandResultRegistry.pending[requestId] = future
        try {
            val resultIntent = Intent(context, TermuxCommandResultReceiver::class.java)
                .putExtra(TermuxCommandResultReceiver.EXTRA_REQUEST_ID, requestId)
            val pendingFlags = PendingIntent.FLAG_ONE_SHOT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val callback = PendingIntent.getBroadcast(context, requestId, resultIntent, pendingFlags)

            val runIntent = Intent(ACTION_RUN_COMMAND).setClassName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE).apply {
                putExtra(EXTRA_COMMAND_PATH, PREFIX_BASH_PATH)
                putExtra(EXTRA_ARGUMENTS, arrayOf("-lc", command))
                putExtra(EXTRA_WORKDIR, "~/")
                putExtra(EXTRA_BACKGROUND, true)
                putExtra(EXTRA_COMMAND_LABEL, label)
                putExtra(EXTRA_COMMAND_DESCRIPTION, "Matheus runs a user-requested Frida command in Termux.")
                putExtra(EXTRA_PENDING_INTENT, callback)
            }
            context.startService(runIntent)
            return future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: SecurityException) {
            return CommandResult(-1, "", "", "لم يسمح أندرويد بتشغيل أمر Termux. امنح Matheus صلاحية Run commands in Termux وفعّل allow-external-apps.")
        } catch (_: TimeoutException) {
            return CommandResult(-1, "", "", "انتهت مهلة Termux دون استلام النتيجة. افتح Termux وتحقق من الإعدادات ثم أعد المحاولة.")
        } catch (e: Exception) {
            return CommandResult(-1, "", "", e.message ?: "تعذر تنفيذ أمر Termux")
        } finally {
            TermuxCommandResultRegistry.pending.remove(requestId)
        }
    }

    companion object {
        private const val TERMUX_PACKAGE = "com.termux"
        private const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
        private const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
        private const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
        private const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        private const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        private const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
        private const val EXTRA_COMMAND_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
        private const val EXTRA_COMMAND_DESCRIPTION = "com.termux.RUN_COMMAND_COMMAND_DESCRIPTION"
        private const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"
        private const val PREFIX_BASH_PATH = "\$PREFIX/bin/bash"
        private const val GADGET_IDENTIFIER = "re.frida.Gadget"
        private const val MAX_SCRIPT_CHARS = 80_000
        private const val DEFAULT_TIMEOUT_MS = 15_000L
        private val REQUESTS = AtomicInteger(1000)

        internal fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        internal fun validateEndpoint(host: String, port: Int) {
            require(host.length in 1..253 && !host.startsWith("-") && !host.contains("..")) { "عنوان Gadget غير صالح" }
            require(host.matches(Regex("[A-Za-z0-9.:-]+"))) { "عنوان Gadget يحتوي أحرفاً غير مسموحة" }
            require(port in 1..65535) { "منفذ Gadget يجب أن يكون بين 1 و65535" }
        }

        private fun validateSessionId(id: String) {
            require(id.matches(Regex("[a-f0-9]{32}"))) { "معرّف جلسة غير صالح" }
        }

        internal fun buildStartCommand(id: String, host: String, port: Int, scriptBase64: String): String {
            validateSessionId(id)
            validateEndpoint(host, port)
            require(scriptBase64.matches(Regex("[A-Za-z0-9+/=]*"))) { "ترميز السكربت غير صالح" }
            val qId = shellQuote(id)
            val qEndpoint = shellQuote("$host:$port")
            val qEncoded = shellQuote(scriptBase64)
            val dollar = '$'
            return """set -eu
base="${dollar}HOME/.matheus/frida"
mkdir -p "${dollar}base/scripts" "${dollar}base/sessions"
script="${dollar}base/scripts/$id.js"
log="${dollar}base/sessions/$id.log"
pidfile="${dollar}base/sessions/$id.pid"
printf %s $qEncoded | base64 -d > "${dollar}script"
chmod 600 "${dollar}script"
nohup "${dollar}PREFIX/bin/frida" -H $qEndpoint -n Gadget -l "${dollar}script" > "${dollar}log" 2>&1 < /dev/null &
pid=${dollar}!
printf '%s\n' "${dollar}pid" > "${dollar}pidfile"
sleep 1
if kill -0 "${dollar}pid" 2>/dev/null; then printf 'MATHEUS_SESSION_STARTED:%s:%s\n' $qId "${dollar}pid"; else cat "${dollar}log"; exit 1; fi"""
        }

        internal fun buildReadCommand(id: String): String {
            validateSessionId(id)
            val dollar = '$'
            return """base="${dollar}HOME/.matheus/frida/sessions"; pidfile="${dollar}base/$id.pid"; log="${dollar}base/$id.log"; if [ -f "${dollar}pidfile" ] && kill -0 "${dollar}(cat "${dollar}pidfile")" 2>/dev/null; then echo MATHEUS_SESSION_ACTIVE; else echo MATHEUS_SESSION_STOPPED; fi; if [ -f "${dollar}log" ]; then tail -n 200 "${dollar}log"; fi"""
        }

        internal fun buildStopCommand(id: String): String {
            validateSessionId(id)
            val dollar = '$'
            return """base="${dollar}HOME/.matheus/frida/sessions"; pidfile="${dollar}base/$id.pid"; if [ -f "${dollar}pidfile" ]; then pid=${dollar}(cat "${dollar}pidfile"); kill "${dollar}pid" 2>/dev/null || true; sleep 1; kill -0 "${dollar}pid" 2>/dev/null && kill -9 "${dollar}pid" 2>/dev/null || true; rm -f "${dollar}pidfile"; echo MATHEUS_SESSION_STOPPED; else echo MATHEUS_SESSION_NOT_FOUND; fi"""
        }
    }
}

private object TermuxCommandResultRegistry {
    val pending = ConcurrentHashMap<Int, CompletableFuture<TermuxFridaBridge.CommandResult>>()
}

class TermuxCommandResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val requestId = intent.getIntExtra(EXTRA_REQUEST_ID, -1)
        val future = TermuxCommandResultRegistry.pending.remove(requestId) ?: return
        val bundle: Bundle? = intent.getBundleExtra(RESULT_BUNDLE_KEY)
        if (bundle == null) {
            future.complete(TermuxFridaBridge.CommandResult(-1, "", "", "Termux لم يُرجع حزمة النتائج"))
            return
        }
        future.complete(TermuxFridaBridge.CommandResult(
            exitCode = bundle.getInt(RESULT_EXIT_CODE_KEY, -1),
            stdout = bundle.getString(RESULT_STDOUT_KEY).orEmpty(),
            stderr = bundle.getString(RESULT_STDERR_KEY).orEmpty(),
            error = bundle.getString(RESULT_ERROR_MESSAGE_KEY)?.takeIf { it.isNotBlank() }
        ))
    }

    companion object {
        const val EXTRA_REQUEST_ID = "matheus.termux.request_id"
        private const val RESULT_BUNDLE_KEY = "result"
        private const val RESULT_EXIT_CODE_KEY = "exitCode"
        private const val RESULT_STDOUT_KEY = "stdout"
        private const val RESULT_STDERR_KEY = "stderr"
        private const val RESULT_ERROR_MESSAGE_KEY = "errmsg"
    }
}
