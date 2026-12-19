package com.matheus.app.frida

import java.util.Locale

/** Pure target-picker logic: filtering/sorting installed apps for Frida injection. */
object FridaTargets {
    data class AppEntry(
        val label: String,
        val packageName: String,
        val versionName: String? = null,
        val versionCode: Long = 0L,
        val abi: String? = null,
        val debuggable: Boolean = false,
        val systemApp: Boolean = false,
        val running: Boolean = false,
        val hasGadget: Boolean = false
    )

    enum class Filter { ALL, USER, SYSTEM, DEBUGGABLE, GADGET, RUNNING }

    fun filter(apps: List<AppEntry>, query: String, filter: Filter = Filter.ALL): List<AppEntry> {
        val q = query.trim().lowercase(Locale.ROOT)
        return apps.asSequence()
            .filter { app ->
                when (filter) {
                    Filter.ALL -> true
                    Filter.USER -> !app.systemApp
                    Filter.SYSTEM -> app.systemApp
                    Filter.DEBUGGABLE -> app.debuggable
                    Filter.GADGET -> app.hasGadget
                    Filter.RUNNING -> app.running
                }
            }
            .filter { app ->
                q.isEmpty() ||
                    app.label.lowercase(Locale.ROOT).contains(q) ||
                    app.packageName.lowercase(Locale.ROOT).contains(q)
            }
            .sortedWith(
                compareByDescending<AppEntry> { it.hasGadget }
                    .thenByDescending { it.running }
                    .thenBy { it.systemApp }
                    .thenBy { it.label.lowercase(Locale.ROOT) }
            )
            .toList()
    }

    /** Best injection path for an app, stated honestly for the UI. */
    fun injectionPath(app: AppEntry, rootAvailable: Boolean, serverVerified: Boolean): String = when {
        app.hasGadget -> "gadget-listen"
        rootAvailable && serverVerified -> if (app.running) "root-attach" else "root-spawn"
        rootAvailable -> "root-server-not-verified"
        app.debuggable -> "debuggable-no-root"
        else -> "unavailable-no-root"
    }

    fun injectionPathLabel(path: String): String = when (path) {
        "gadget-listen" -> "حقن عبر Gadget المدمج في التطبيق (Listen)"
        "root-attach" -> "Attach عبر frida-server بصلاحية Root"
        "root-spawn" -> "Spawn عبر frida-server بصلاحية Root"
        "root-server-not-verified" -> "Root متاح لكن frida-server غير متحقق بعد؛ شغّله أولاً"
        "debuggable-no-root" -> "تطبيق قابل للتصحيح؛ يحتاج Root أو Gadget مدمجاً في نسخة تملكها"
        else -> "غير متاح دون Root أو Gadget مدمج في نسخة تملك حق تعديلها"
    }
}
