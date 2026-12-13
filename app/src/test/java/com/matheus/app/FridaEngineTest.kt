package com.matheus.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class FridaEngineTest {
    @Test fun scriptManagerSavesLoadsAndDeletesJavaScript() {
        val dir = Files.createTempDirectory("matheus-scripts").toFile()
        val manager = FridaEngine.ScriptManager(dir)
        val saved = manager.save("safe monitor", "send({event: 'test'});")
        assertEquals("safe_monitor", saved.name)
        assertEquals("send({event: 'test'});", manager.list().single().source)
        manager.delete(saved.name)
        assertTrue(manager.list().isEmpty())
    }

    @Test fun sessionManagerPersistsEventsAndExportsHtml() {
        val dir = Files.createTempDirectory("matheus-sessions").toFile()
        val manager = FridaEngine.SessionManager(dir)
        val snapshot = FridaEngine.SessionSnapshot(
            id = "session-test", packageName = "com.example.test", targetLabel = "Test",
            engineVersion = "16.0.0", backend = "root-server", startedAt = 100L, stoppedAt = 200L,
            scriptName = "monitor", command = listOf("frida", "-U"),
            state = "STOPPED", exitCode = 0,
            events = listOf(FridaEngine.Event(150L, "message", "real event"))
        )
        manager.save(snapshot)
        val restored = manager.list().single()
        assertEquals(snapshot.id, restored.id)
        assertEquals("real event", restored.events.single().message)
        assertTrue(manager.exportHtml(restored).contains("real event"))
    }

    @Test fun runtimeDoesNotReportReadyWithoutAConnectedBackend() {
        val runtime = FridaEngine.RuntimeManager(Files.createTempDirectory("matheus-runtime").toFile())
        val status = runtime.inspect()
        assertTrue(status.state != FridaEngine.EngineState.READY)
        assertTrue(status.message.contains("غير متاح") || status.message.contains("Backend"))
    }

    @Test fun scriptValidationRejectsUnbalancedJavaScript() {
        val manager = FridaEngine.ScriptManager(Files.createTempDirectory("matheus-validation").toFile())
        assertTrue(!manager.validate("Java.perform(function () {").valid)
        assertTrue(manager.validate("send({event: 'ok'});").valid)
    }
}
