package com.matheus.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.matheus.app.frida.LocalGadgetRuntime
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import android.content.Context

/** Runs against an Android emulator or device; unlike JVM tests this exercises dlopen and Frida Gadget. */
@RunWith(AndroidJUnit4::class)
class LocalGadgetInstrumentationTest {
    @Test
    fun loadsNativeGadgetAndPersistsJavaScriptEventInAppProcess() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val runtime = LocalGadgetRuntime(context)
        val source = "Matheus.emit('android-instrumentation', 'GADGET_JS_EXECUTED_IN_MATHEUS');"

        val start = runtime.start("android-instrumentation", source)
        assertTrue("Native Gadget failed to load: ${start.exceptionOrNull()?.message}", start.isSuccess)
        assertNotNull("No ABI was selected", start.getOrNull()?.abi)

        val deadline = System.currentTimeMillis() + 25_000L
        var observed = false
        while (System.currentTimeMillis() < deadline && !observed) {
            observed = runtime.events().any {
                it.kind == "android-instrumentation" && it.message == "GADGET_JS_EXECUTED_IN_MATHEUS"
            }
            if (!observed) Thread.sleep(250L)
        }
        assertTrue("Gadget loaded but no Frida JavaScript event reached the app-owned event store", observed)

        val stopped = runtime.stop()
        assertTrue("Could not request idle script: ${stopped.exceptionOrNull()?.message}", stopped.isSuccess)
    }
}
