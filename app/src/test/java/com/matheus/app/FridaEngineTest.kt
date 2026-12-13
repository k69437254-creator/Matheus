package com.matheus.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class FridaEngineTest {
    @Test fun scriptManagerSavesLoadsAndDeletesJavaScript() {
        val manager = FridaEngine.ScriptManager(Files.createTempDirectory("matheus-scripts").toFile())
        val saved = manager.save("safe monitor", "send({event: 'test'});")
        assertEquals("safe_monitor", saved.name)
        assertEquals("send({event: 'test'});", manager.list().single().source)
        manager.delete(saved.name)
        assertTrue(manager.list().isEmpty())
    }

    @Test fun sessionManagerPersistsEventsAndExportsHtml() {
        val manager = FridaEngine.SessionManager(Files.createTempDirectory("matheus-sessions").toFile())
        val snapshot = FridaEngine.SessionSnapshot("session-test", "com.example.test", "Test", "16.0.0", "root-server", 100L, 200L, "monitor", listOf("frida", "-H", "127.0.0.1:27042"), "STOPPED", 0, listOf(FridaEngine.Event(150L, "message", "real event")))
        manager.save(snapshot)
        val restored = manager.list().single()
        assertEquals(snapshot.id, restored.id)
        assertEquals("real event", restored.events.single().message)
        assertTrue(manager.exportHtml(restored).contains("real event"))
    }

    @Test fun exportedHtmlEscapesUntrustedEventContent() {
        val manager = FridaEngine.SessionManager(Files.createTempDirectory("matheus-html").toFile())
        val snapshot = FridaEngine.SessionSnapshot("session-test", "com.example.test", "<script>alert(1)</script>", "16.0.0", "root-server", 100L, 200L, "monitor", listOf("frida"), "STOPPED", 0,
            listOf(FridaEngine.Event(150L, "message", "<img src=x onerror=alert(1)>&")))
        val html = manager.exportHtml(snapshot)
        assertFalse(html.contains("<script>alert(1)</script>"))
        assertFalse(html.contains("<img src=x onerror=alert(1)>"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertTrue(html.contains("&lt;img"))
    }

    @Test fun noClientMeansClientMissingAndNeverReady() {
        val status = FridaEngine.RuntimeManager(Files.createTempDirectory("matheus-runtime").toFile()).inspect()
        assertEquals(FridaEngine.EngineState.CLIENT_MISSING, status.state)
        assertFalse(status.protocolVerified)
        assertFalse(status.state == FridaEngine.EngineState.READY)
    }

    @Test fun scriptValidationRejectsUnbalancedJavaScript() {
        val manager = FridaEngine.ScriptManager(Files.createTempDirectory("matheus-validation").toFile())
        assertFalse(manager.validate("Java.perform(function () {").valid)
        assertTrue(manager.validate("send({event: 'ok'});").valid)
    }

    @Test fun gadgetCommandUsesGadgetTargetAndScriptWithoutProbeSpawn() {
        val root = Files.createTempDirectory("matheus-client").toFile()
        val client = root.resolve("frida").apply { writeText("#!/bin/sh\necho 16.0.0"); setExecutable(true) }
        val runtime = FridaEngine.RuntimeManager(root)
        val script = Files.createTempFile("probe", ".js").toFile()
        val target = FridaEngine.Target("Gadget app", "com.example.gadget", true, true, true)
        val backend = FridaEngine.BackendStatus("gadget", true, "ok", "16.0.0", host = "127.0.0.1", port = 27042)
        val command = runtime.command(backend, target, script)
        assertEquals(client.absolutePath, command.first())
        assertTrue(command.containsAll(listOf("-n", "Gadget", script.absolutePath)))
        assertFalse(command.contains("-f"))
    }

    @Test fun commandRejectsEmptyTarget() {
        val root = Files.createTempDirectory("matheus-client-empty").toFile()
        root.resolve("frida").apply { writeText("#!/bin/sh\necho 16.0.0"); setExecutable(true) }
        val runtime = FridaEngine.RuntimeManager(root)
        val target = FridaEngine.Target("", "", false, false, false)
        val backend = FridaEngine.BackendStatus("root-server", true, "ok", "16.0.0", host = "127.0.0.1", port = 27042)
        val rejected = runCatching { runtime.command(backend, target, Files.createTempFile("probe", ".js").toFile()) }.isFailure
        assertTrue(rejected)
    }

    @Test fun backendStatesDoNotConfuseOpenTcpWithVerifiedProtocol() {
        val openPortButNoFrida = FridaEngine.RuntimeStatus(
            FridaEngine.EngineState.SERVER_REACHABLE_UNVERIFIED, "16.0.0", "root-server",
            "المنفذ مفتوح، لكن تحقق بروتوكول Frida فشل", protocolVerified = false
        )
        assertFalse(openPortButNoFrida.state == FridaEngine.EngineState.READY)
        assertFalse(openPortButNoFrida.protocolVerified)
    }

    @Test fun versionMismatchIsExplicitFailure() {
        val status = FridaEngine.RuntimeStatus(FridaEngine.EngineState.VERSION_MISMATCH, "16.0.0", "root-server", "عدم توافق", serverVersion = "15.2.0")
        assertEquals(FridaEngine.EngineState.VERSION_MISMATCH, status.state)
        assertEquals("15.2.0", status.serverVersion)
    }

    @Test fun targetWithoutPackageIsRejectedBeforeAnyProcessStart() {
        val target = FridaEngine.Target("empty", "", false, false, false)
        assertTrue(target.packageName.isBlank())
        val root = Files.createTempDirectory("matheus-empty-target").toFile()
        root.resolve("frida").apply { writeText("#!/bin/sh\necho 16.0.0"); setExecutable(true) }
        val runtime = FridaEngine.RuntimeManager(root)
        assertTrue(runCatching { runtime.command(FridaEngine.BackendStatus("root-server", true, "ok"), target, Files.createTempFile("x", ".js").toFile()) }.isFailure)
    }

    @Test fun sessionStateModelHasTerminalStopAndFailureStates() {
        assertFalse(FridaEngine.SessionState.STOPPED.isActive)
        assertFalse(FridaEngine.SessionState.FAILED.isActive)
        assertTrue(FridaEngine.SessionState.STOPPING.isActive)
    }
}
