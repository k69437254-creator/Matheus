package com.matheus.app

import com.matheus.app.frida.FridaScripts
import com.matheus.app.frida.FridaTargets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FridaScriptsTest {
    @Test fun generateHookScriptCoversOverloadsAndCustomBody() {
        val script = FridaScripts.generateHookScript(
            "com.example.AuthManager",
            "login",
            "Matheus.emit('hook', 'custom ' + String(retval));"
        )
        assertTrue(script.contains("Java.use(className)"))
        assertTrue(script.contains("'com.example.AuthManager'"))
        assertTrue(script.contains("'login'"))
        assertTrue(script.contains("member.overloads"))
        assertTrue(script.contains("overload.apply(this, args)"))
        assertTrue(script.contains("custom "))
        assertTrue(script.contains("return retval;"))
    }

    @Test fun generateHookScriptRejectsUnsafeIdentifiers() {
        assertTrue(runCatching { FridaScripts.generateHookScript("com.example.X; evil()", "run") }.isFailure)
        assertTrue(runCatching { FridaScripts.generateHookScript("com.example.X", "run()") }.isFailure)
        assertTrue(FridaScripts.generateHookScript("com.example.X", "\$init").contains("'\$init'"))
    }

    @Test fun presetsAreRealTraceScripts() {
        val presets = FridaScripts.presets()
        assertEquals(listOf("network", "crypto"), presets.map { it.id })
        assertTrue(presets[0].source.contains("java.net.URL"))
        assertTrue(presets[0].source.contains("okhttp3.OkHttpClient"))
        assertTrue(presets[1].source.contains("javax.crypto.Cipher"))
        assertTrue(presets[1].source.contains("java.security.MessageDigest"))
        assertFalse(presets.any { it.source.isBlank() })
    }

    @Test fun targetFilterIncludesSystemAndUserApps() {
        val apps = listOf(
            FridaTargets.AppEntry("Settings", "com.android.settings", "14", 1L, "arm64-v8a", systemApp = true),
            FridaTargets.AppEntry("Example", "com.example.app", "1.0", 2L, "arm64-v8a")
        )
        assertEquals(2, FridaTargets.filter(apps, "").size)
        assertEquals(listOf("com.example.app"), FridaTargets.filter(apps, "example").map { it.packageName })
        assertEquals(listOf("com.android.settings"), FridaTargets.filter(apps, "", FridaTargets.Filter.SYSTEM).map { it.packageName })
    }
}
