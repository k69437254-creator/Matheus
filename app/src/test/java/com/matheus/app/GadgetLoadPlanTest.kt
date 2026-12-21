package com.matheus.app

import com.matheus.app.frida.GadgetLoadPlan
import com.matheus.app.frida.GadgetScriptWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GadgetLoadPlanTest {
    private val nativeDir = "/data/app/~~x/com.matheus.app-y/lib/arm64"
    private val privateRoot = "/data/user/0/com.matheus.app/files/frida/local-gadget"
    private val bundledConfig = """
        {
          "interaction": {
            "type": "script",
            "path": "/data/user/0/com.matheus.app/files/frida/local-gadget/agent.js",
            "on_change": "reload"
          },
          "teardown": "minimal"
        }
    """.trimIndent()

    @Test fun embeddedNativeDirChosenWhenBundledConfigMatchesScriptPath() {
        val plan = GadgetLoadPlan.choose(nativeDir, privateRoot, true, bundledConfig)
        assertEquals(GadgetLoadPlan.Source.EMBEDDED_NATIVE_DIR, plan.source)
        assertEquals("$nativeDir/libfrida-gadget.so", plan.libraryPath)
        assertEquals(nativeDir, plan.allowedDirectory)
        assertEquals("$privateRoot/agent.js", plan.scriptPath)
    }

    @Test fun secondaryUserFallsBackToPrivateCopy() {
        val otherRoot = "/data/user/10/com.matheus.app/files/frida/local-gadget"
        val plan = GadgetLoadPlan.choose(nativeDir, otherRoot, true, bundledConfig)
        assertEquals(GadgetLoadPlan.Source.PRIVATE_COPY, plan.source)
        assertEquals("$otherRoot/libfrida-gadget.so", plan.libraryPath)
        assertTrue(plan.reason.contains("does not match"))
    }

    @Test fun missingConfigOrLibraryFallsBackToPrivateCopy() {
        assertEquals(
            GadgetLoadPlan.Source.PRIVATE_COPY,
            GadgetLoadPlan.choose(nativeDir, privateRoot, true, null).source
        )
        assertEquals(
            GadgetLoadPlan.Source.PRIVATE_COPY,
            GadgetLoadPlan.choose(nativeDir, privateRoot, false, bundledConfig).source
        )
        assertEquals(
            GadgetLoadPlan.Source.PRIVATE_COPY,
            GadgetLoadPlan.choose(null, privateRoot, false, null).source
        )
    }

    @Test fun listenConfigIsNotAcceptedAsScriptInteraction() {
        val listen = """{"interaction":{"type":"listen","port":27042,"on_load":"resume"}}"""
        assertEquals(
            GadgetLoadPlan.Source.PRIVATE_COPY,
            GadgetLoadPlan.choose(nativeDir, privateRoot, true, listen).source
        )
    }

    @Test fun generatedPrivateConfigRoundTripsThroughPlanner() {
        val config = GadgetLoadPlan.configJson("$privateRoot/agent.js")
        assertEquals("$privateRoot/agent.js", GadgetLoadPlan.configScriptPath(config))
        assertTrue(GadgetLoadPlan.isScriptInteraction(config))
    }

    @Test fun alignmentPreflightIsFailClosed() {
        assertTrue(GadgetLoadPlan.isAlignmentCompatible(16384, 16384))
        assertTrue(GadgetLoadPlan.isAlignmentCompatible(16384, 4096))
        assertFalse(GadgetLoadPlan.isAlignmentCompatible(4096, 16384))
        assertFalse(GadgetLoadPlan.isAlignmentCompatible(0, 4096))
        assertFalse(GadgetLoadPlan.isAlignmentCompatible(16384, 0))
    }

    @Test fun wrapperEmitsNativelyAndLoadsJavaBridgeLazily() {
        val script = GadgetScriptWrapper.build(
            "Matheus.emit('self-test', 'ok');",
            "$privateRoot/events.jsonl",
            "$nativeDir/libfrida-java-bridge.script.so"
        )
        // Event sink must not depend on the Java bridge.
        assertFalse(script.contains("Java.perform"))
        assertFalse(script.contains("Java.use"))
        assertTrue(script.contains("new File(__matheusEventPath, 'a')"))
        assertTrue(script.contains("$privateRoot/events.jsonl"))
        // Java bridge is behind a lazy getter, read only on first Java access.
        assertTrue(script.contains("Object.defineProperty(globalThis, 'Java'"))
        assertTrue(script.contains("File.readAllText('$nativeDir/libfrida-java-bridge.script.so')"))
        assertTrue(script.contains("Gadget script entered in Matheus process"))
        assertTrue(script.contains("Matheus.emit('self-test', 'ok');"))
    }

    @Test fun wrapperWithoutBridgeFailsJavaAccessCleanly() {
        val script = GadgetScriptWrapper.build("1;", "$privateRoot/events.jsonl", null)
        assertTrue(script.contains("frida-java-bridge bundle is not available"))
    }
}
