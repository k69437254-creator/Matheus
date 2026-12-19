package com.matheus.app.frida

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Local event stream. Full messages and prior events are preserved up to an explicit storage ceiling. */
object FridaEventStore {
    data class Entry(val time: Long, val kind: String, val message: String)

    private const val MAX_BYTES = 32L * 1024 * 1024
    private const val LIMIT_FLAG = "events.storage-limit"
    private val appContext = AtomicReference<Context?>()
    private val lock = Any()
    @Volatile private var storageLimitReached = false

    @JvmStatic
    fun configure(context: Context) {
        appContext.set(context.applicationContext)
        synchronized(lock) {
            val file = eventFile()
            storageLimitReached = File(file.parentFile, LIMIT_FLAG).isFile || file.length() >= MAX_BYTES
        }
    }

    @JvmStatic
    fun record(kind: String?, message: String?) {
        val safeKind = kind.orEmpty().ifBlank { "event" }
        val fullMessage = message.orEmpty().take(64_000)
        if (appContext.get() == null) return
        val file = eventFile()
        synchronized(lock) {
            if (storageLimitReached) return
            runCatching {
                val line = JSONObject()
                    .put("time", System.currentTimeMillis())
                    .put("kind", safeKind)
                    .put("message", fullMessage)
                    .toString() + "\n"
                val bytes = line.toByteArray(Charsets.UTF_8)
                if (file.length() + bytes.size > MAX_BYTES) {
                    storageLimitReached = true
                    File(file.parentFile, LIMIT_FLAG).writeText("Frida event storage reached 32 MiB. Existing events were preserved; new events are paused until the log is cleared.", Charsets.UTF_8)
                } else {
                    // Main and :gadget processes share this file; a file lock
                    // keeps JSONL lines from interleaving across processes.
                    java.io.RandomAccessFile(file, "rw").use { raf ->
                        raf.channel.lock().use {
                            raf.seek(raf.length())
                            raf.write(bytes)
                            // Stage/diagnostic events must survive a native
                            // death of the :gadget process that wrote them.
                            runCatching { raf.channel.force(false) }
                        }
                    }
                }
            }
        }
    }

    fun list(): List<Entry> {
        val file = eventFile()
        return synchronized(lock) {
            val entries = runCatching {
                file.readLines(Charsets.UTF_8).mapNotNull { line ->
                    runCatching {
                        JSONObject(line).let { Entry(it.getLong("time"), it.getString("kind"), it.getString("message")) }
                    }.getOrNull()
                }
            }.getOrDefault(emptyList())
            if (storageLimitReached) entries + Entry(
                System.currentTimeMillis(),
                "storage-limit",
                "توقف تسجيل أحداث Frida عند حد 32 MiB. لم تُحذف الأحداث السابقة؛ انسخ التشخيص أو امسح السجل لبدء تسجيل جديد."
            ) else entries
        }
    }

    fun clear() {
        val file = eventFile()
        synchronized(lock) {
            runCatching { file.writeText("", Charsets.UTF_8) }
            runCatching { File(file.parentFile, LIMIT_FLAG).delete() }
            storageLimitReached = false
        }
    }

    private fun eventFile(): File = File(
        appContext.get()?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: ".", "matheus-frida-unconfigured"),
        "frida/local-gadget/events.jsonl"
    ).apply { runCatching { parentFile?.mkdirs() } }
}
