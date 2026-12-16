package com.matheus.app.frida

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Local, bounded event stream for scripts executing in the Matheus process. */
object FridaEventStore {
    data class Entry(val time: Long, val kind: String, val message: String)

    private const val MAX_BYTES = 1_048_576L
    private const val MAX_EVENTS = 1_000
    private val appContext = AtomicReference<Context?>()
    private val lock = Any()

    @JvmStatic
    fun configure(context: Context) {
        appContext.set(context.applicationContext)
    }

    @JvmStatic
    fun record(kind: String?, message: String?) {
        val safeKind = kind.orEmpty().take(48).ifBlank { "event" }
        val safeMessage = message.orEmpty().take(4_000)
        val file = eventFile() ?: return
        synchronized(lock) {
            runCatching {
                val line = JSONObject()
                    .put("time", System.currentTimeMillis())
                    .put("kind", safeKind)
                    .put("message", safeMessage)
                    .toString() + "\n"
                if (file.length() + line.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
                    val retained = file.readLines(Charsets.UTF_8).takeLast(MAX_EVENTS / 2)
                    val temp = File(file.parentFile, "events.tmp")
                    temp.writeText(retained.joinToString("\n", postfix = if (retained.isEmpty()) "" else "\n"), Charsets.UTF_8)
                    if (!temp.renameTo(file)) {
                        temp.copyTo(file, overwrite = true)
                        temp.delete()
                    }
                }
                file.appendText(line, Charsets.UTF_8)
            }
        }
    }

    fun list(): List<Entry> {
        val file = eventFile() ?: return emptyList()
        return synchronized(lock) {
            runCatching {
                file.readLines(Charsets.UTF_8).takeLast(MAX_EVENTS).mapNotNull { line ->
                    runCatching {
                        JSONObject(line).let { Entry(it.getLong("time"), it.getString("kind"), it.getString("message")) }
                    }.getOrNull()
                }
            }.getOrDefault(emptyList())
        }
    }

    fun clear() {
        val file = eventFile() ?: return
        synchronized(lock) { runCatching { file.writeText("", Charsets.UTF_8) } }
    }

    private fun eventFile(): File? = appContext.get()?.let { context ->
        File(context.filesDir, "frida/local-gadget/events.jsonl").apply { parentFile?.mkdirs() }
    }
}
