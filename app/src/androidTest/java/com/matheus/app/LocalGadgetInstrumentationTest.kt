package com.matheus.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.matheus.app.frida.LocalGadgetRuntime
import com.matheus.app.frida.FridaEventStore
import org.junit.Assert.assertEquals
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
        android.util.Log.i("MatheusGadgetTest", "TEST_METHOD_STARTED")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val runtime = LocalGadgetRuntime(context)
        runtime.clearEvents()
        val source = "Matheus.emit('android-instrumentation', 'GADGET_JS_EXECUTED_IN_MATHEUS');"

        android.util.Log.i("MatheusGadgetTest", "CALLING_GADGET_ENSURE_READY")
        // Embedded Gadget is preferred: verified in place and loaded from
        // nativeLibraryDir, with no download and no writable copy.
        val download = runtime.ensureReady { progress ->
            android.util.Log.i("MatheusGadgetTest", "GADGET_DOWNLOAD_PROGRESS=${progress.downloaded}/${progress.total}")
        }
        android.util.Log.i("MatheusGadgetTest", "GADGET_ENSURE_READY_RETURNED success=${download.isSuccess} plan=${runtime.loadPlan()}")
        assertTrue("Embedded Gadget preparation failed: ${download.exceptionOrNull()?.message}", download.isSuccess)
        assertTrue(
            "Diagnostics must name the load plan and stage",
            runtime.exportDiagnostics().contains("loadPlan=")
        )
        assertTrue("Gadget did not reach a ready state: ${download.getOrNull()?.state}", download.getOrNull()?.ready == true)

        android.util.Log.i("MatheusGadgetTest", "CALLING_GADGET_START")
        val start = runtime.start("android-instrumentation", source)
        android.util.Log.i("MatheusGadgetTest", "GADGET_START_RETURNED success=${start.isSuccess}")
        assertTrue("Native Gadget failed to load: ${start.exceptionOrNull()?.message}", start.isSuccess)
        assertNotNull("No ABI was selected", start.getOrNull()?.abi)

        assertTrue(
            "Gadget loaded but no Frida JavaScript event reached the app-owned event store",
            awaitEvent(runtime) { it.kind == "android-instrumentation" && it.message == "GADGET_JS_EXECUTED_IN_MATHEUS" }
        )
        assertTrue("SCRIPT_RUNNING was not observed", runtime.status().state == LocalGadgetRuntime.State.SCRIPT_RUNNING)

        val reload = runtime.start("android-instrumentation", "Matheus.emit('android-reload', 'GADGET_SCRIPT_RELOADED');")
        assertTrue("Could not request Gadget script reload: ${reload.exceptionOrNull()?.message}", reload.isSuccess)
        assertTrue(
            "Gadget did not reload the changed script file",
            awaitEvent(runtime) { it.kind == "android-reload" && it.message == "GADGET_SCRIPT_RELOADED" }
        )

        val stopped = runtime.stop()
        assertTrue("Could not request idle script: ${stopped.exceptionOrNull()?.message}", stopped.isSuccess)
        assertTrue(
            "Gadget did not load the idle script after stop",
            awaitEvent(runtime) { it.kind == "session" && it.message.contains("سكربت خامل") }
        )
        assertTrue("STOPPED was not observed after idle script event", runtime.status().state == LocalGadgetRuntime.State.STOPPED)

        val fullMessage = "FULL_EVENT_MESSAGE_" + "x".repeat(8_192)
        FridaEventStore.record("retention-long-message", fullMessage)
        assertTrue("Frida event message was clipped", runtime.events().any { it.kind == "retention-long-message" && it.message == fullMessage })

        repeat(1_005) { index -> FridaEventStore.record("retention-count", "event-$index") }
        assertEquals("The event store dropped earlier events", 1_005, runtime.events().count { it.kind == "retention-count" })
    }

    private fun awaitEvent(runtime: LocalGadgetRuntime, predicate: (com.matheus.app.frida.FridaEventStore.Entry) -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 25_000L
        while (System.currentTimeMillis() < deadline) {
            if (runtime.events().any(predicate)) return true
            Thread.sleep(250L)
        }
        return false
    }
}
