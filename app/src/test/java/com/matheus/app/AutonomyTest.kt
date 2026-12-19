package com.matheus.app

import com.matheus.app.ai.computer.AgentActivityBus
import com.matheus.app.ai.computer.AgentComputer
import com.matheus.app.ai.computer.AgentPhase
import com.matheus.app.ai.computer.AgentTerminalBus
import com.matheus.app.ai.computer.ComputerEventKind
import com.matheus.app.ai.computer.EventStatus
import com.matheus.app.ai.workshop.AgentToolCall
import com.matheus.app.ai.workshop.AgentToolCallParser
import com.matheus.app.ai.workshop.AutonomyGate
import com.matheus.app.ai.workshop.AutonomySettings
import com.matheus.app.ai.workshop.AutonomyState
import com.matheus.app.ai.workshop.AutonomyTrigger
import com.matheus.app.ai.workshop.FinishVerifier
import com.matheus.app.ai.workshop.LoopGuard
import com.matheus.app.ai.workshop.RetryPolicy
import com.matheus.app.ai.workshop.ToolSelector
import com.matheus.app.ai.workshop.WorkshopAgents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Autonomy limits, loop retry/verification, tool selection and the wider
 * agent-computer tools. All pure/local: no network, no keys, no Android.
 */
class AutonomyTest {

    private val keyed = WorkshopAgents.all.take(3)
    private val enabled = AutonomySettings(enabled = true)
    private val now = 1_700_000_000_000L

    // ---------- autonomous discussion gate ----------

    @Test fun disabledByDefaultBlocksEverything() {
        val decision = AutonomyGate.decide(
            AutonomySettings(), AutonomyState(),
            AutonomyTrigger.TASK_FAILED, keyed, now
        )
        assertFalse(decision.allowed)
        assertTrue(decision.reasonAr.contains("معطّل"))
    }

    @Test fun meaningfulTriggerWithKeyedAgentsAllowed() {
        val decision = AutonomyGate.decide(
            enabled, AutonomyState(), AutonomyTrigger.TASK_COMPLETED, keyed, now
        )
        assertTrue(decision.reasonAr, decision.allowed)
        assertEquals(3, decision.participants.size)
        assertEquals(enabled.maxRoundsPerDiscussion, decision.rounds)
        assertTrue(decision.charBudget in 2_000..20_000)
    }

    @Test fun onlyKeyedAgentsAndAtLeastTwo() {
        val one = AutonomyGate.decide(
            enabled, AutonomyState(), AutonomyTrigger.NEW_FINDING,
            keyed.take(1), now
        )
        assertFalse(one.allowed)
        val none = AutonomyGate.decide(
            enabled, AutonomyState(), AutonomyTrigger.NEW_FINDING,
            emptyList(), now
        )
        assertFalse(none.allowed)
        // Participant cap is honoured even with many keyed agents.
        val capped = AutonomyGate.decide(
            enabled.copy(maxParticipants = 2), AutonomyState(),
            AutonomyTrigger.NEW_FINDING, WorkshopAgents.all, now
        )
        assertTrue(capped.allowed)
        assertEquals(2, capped.participants.size)
    }

    @Test fun spacingDailyAndCostCapsBlock() {
        val recent = AutonomyState(
            lastDiscussionAtMs = now - 10 * 60_000,
            dayKey = AutonomyGate.dayKey(now)
        )
        assertFalse(
            AutonomyGate.decide(
                enabled, recent, AutonomyTrigger.NEW_FINDING, keyed, now
            ).allowed
        )
        val dailyFull = AutonomyState(
            discussionsToday = enabled.maxDiscussionsPerDay,
            dayKey = AutonomyGate.dayKey(now)
        )
        assertFalse(
            AutonomyGate.decide(
                enabled, dailyFull, AutonomyTrigger.TASK_FAILED, keyed, now
            ).allowed
        )
        val costFull = AutonomyState(
            charsToday = enabled.maxCharsPerDay,
            dayKey = AutonomyGate.dayKey(now)
        )
        assertFalse(
            AutonomyGate.decide(
                enabled, costFull, AutonomyTrigger.TASK_FAILED, keyed, now
            ).allowed
        )
        // Yesterday's counters do not block today.
        val yesterday = AutonomyState(
            discussionsToday = 99, charsToday = 999_999,
            dayKey = AutonomyGate.dayKey(now - 24 * 60 * 60_000L)
        )
        assertTrue(
            AutonomyGate.decide(
                enabled, yesterday, AutonomyTrigger.NEW_FINDING, keyed, now
            ).allowed
        )
    }

    @Test fun sensitiveTaskAndUserStopBlock() {
        assertFalse(
            AutonomyGate.decide(
                enabled, AutonomyState(sensitiveTaskActive = true),
                AutonomyTrigger.TASK_FAILED, keyed, now
            ).allowed
        )
        assertFalse(
            AutonomyGate.decide(
                enabled, AutonomyState(stoppedByUser = true),
                AutonomyTrigger.TASK_FAILED, keyed, now
            ).allowed
        )
    }

    @Test fun userActivityDefersLowPriorityButNotFailure() {
        val userActive = AutonomyState(lastUserActivityAtMs = now - 60_000)
        assertFalse(
            AutonomyGate.decide(
                enabled, userActive, AutonomyTrigger.SCHEDULED_CHECKIN, keyed, now
            ).allowed
        )
        assertTrue(
            AutonomyGate.decide(
                enabled, userActive, AutonomyTrigger.TASK_FAILED, keyed, now
            ).allowed
        )
    }

    @Test fun idleReviewNeedsRealIdle() {
        val busy = AutonomyState(lastWorkshopActivityAtMs = now - 10 * 60_000)
        assertFalse(
            AutonomyGate.decide(
                enabled, busy, AutonomyTrigger.IDLE_REVIEW, keyed, now
            ).allowed
        )
        val idle = AutonomyState(
            lastWorkshopActivityAtMs = now - enabled.idleTriggerMs - 1
        )
        assertTrue(
            AutonomyGate.decide(
                enabled, idle, AutonomyTrigger.IDLE_REVIEW, keyed, now
            ).allowed
        )
    }

    @Test fun recordDiscussionAccumulatesAndSchedules() {
        val after = AutonomyGate.recordDiscussion(AutonomyState(), now, 5_000)
        assertEquals(1, after.discussionsToday)
        assertEquals(5_000, after.charsToday)
        assertEquals(now, after.lastDiscussionAtMs)
        assertTrue(AutonomyGate.nextCheckDelayMs(enabled, after, now) >= 60_000)
        assertEquals(
            -1L,
            AutonomyGate.nextCheckDelayMs(AutonomySettings(), after, now)
        )
    }

    // ---------- retry / verification / stagnation ----------

    @Test fun transientFailuresRetryPermanentDoNot() {
        assertTrue(RetryPolicy.shouldRetry("HTTP 429 rate limit", 1))
        assertTrue(RetryPolicy.shouldRetry("request timeout", 2))
        assertFalse(RetryPolicy.shouldRetry("HTTP 429", 3)) // budget spent
        assertFalse(RetryPolicy.shouldRetry("401 invalid api key", 1))
        assertFalse(RetryPolicy.shouldRetry("لا مفتاح محفوظ", 1))
        assertEquals(1_000L, RetryPolicy.backoffMs(1))
        assertEquals(2_000L, RetryPolicy.backoffMs(2))
        assertEquals(8_000L, RetryPolicy.backoffMs(10))
    }

    @Test fun finishVerificationNeedsEvidence() {
        val ok = FinishVerifier.verify(
            "أنشأت الملف واختبرته بنجاح كامل",
            listOf("result.md", "shared/report.md"),
            fileExists = { true },
            verifyExitCode = 0
        )
        assertTrue(ok.ok)

        val missing = FinishVerifier.verify(
            "أنشأت الملف واختبرته بنجاح كامل",
            listOf("ghost.md"),
            fileExists = { false }
        )
        assertFalse(missing.ok)
        assertTrue(missing.problems.any { it.contains("ghost.md") })

        val failedCheck = FinishVerifier.verify(
            "أنشأت الملف واختبرته بنجاح كامل",
            emptyList(),
            fileExists = { true },
            verifyExitCode = 1
        )
        assertFalse(failedCheck.ok)

        val empty = FinishVerifier.verify("تم", emptyList(), fileExists = { true })
        assertFalse(empty.ok)

        assertEquals(
            listOf("a.md", "b.md"),
            FinishVerifier.parseClaimedFiles("a.md, b.md")
        )
        assertEquals(emptyList<String>(), FinishVerifier.parseClaimedFiles(null))
    }

    @Test fun loopGuardDetectsStagnation() {
        val guard = LoopGuard(maxIdentical = 3)
        val call = AgentToolCall("read_file", mapOf("path" to "x.md"))
        assertEquals(1, guard.record(call))
        assertFalse(guard.isStagnant(call))
        guard.record(call)
        guard.record(call)
        assertTrue(guard.isStagnant(call))
        val different = AgentToolCall("read_file", mapOf("path" to "y.md"))
        assertFalse(guard.isStagnant(different))
        assertEquals(1, guard.recordFailure(call))
        assertEquals(2, guard.recordFailure(call))
        assertEquals(2, guard.failureCount(call))
    }

    // ---------- tool selection + wider toolset parsing ----------

    @Test fun toolSelectorRoutesByTask() {
        assertEquals("web_search", ToolSelector.suggest("ابحث في الإنترنت عن أحدث إصدار"))
        assertEquals("web_download", ToolSelector.suggest("نزّل الملف من الرابط"))
        assertEquals("web_open", ToolSelector.suggest("افتح رابط https://example.com"))
        assertEquals("ssh_run", ToolSelector.suggest("نفّذ على السيرفر عبر ssh"))
        assertTrue(
            ToolSelector.suggest("راجع مستودع github")!!.startsWith("github_")
        )
        assertEquals("run_command", ToolSelector.suggest("شغّل الاختبار"))
        assertNull(ToolSelector.suggest("مرحبا كيف حالك"))
        assertTrue(ToolSelector.hintFor("ابحث عن شيء").contains("web_search"))
    }

    @Test fun widerToolsParseAndUnknownRejected() {
        val web = AgentToolCallParser.parse(
            "```tool\n{\"tool\":\"web_open\",\"args\":{\"url\":\"https://example.com\"}}\n```"
        )
        assertEquals("web_open", web?.tool)
        assertEquals("https://example.com", web?.args?.get("url"))
        assertNotNull(
            AgentToolCallParser.parse(
                "```tool\n{\"tool\":\"plan\",\"args\":{\"steps\":\"أ\\nب\"}}\n```"
            )
        )
        assertNotNull(
            AgentToolCallParser.parse(
                "```tool\n{\"tool\":\"ssh_run\",\"args\":{\"command\":\"ls\"}}\n```"
            )
        )
        assertNotNull(
            AgentToolCallParser.parse(
                "```tool\n{\"tool\":\"verify\",\"args\":{\"files\":\"a.md\"}}\n```"
            )
        )
        assertNull(
            AgentToolCallParser.parse(
                "```tool\n{\"tool\":\"rm_rf_everything\",\"args\":{}}\n```"
            )
        )
        // Legacy tools still parse exactly as before.
        assertEquals(
            "write_file",
            AgentToolCallParser.parse(
                "```tool\n{\"tool\":\"write_file\",\"args\":{\"path\":\"a.md\",\"content\":\"x\"}}\n```"
            )?.tool
        )
    }

    // ---------- agent computer: wider tools + live streams ----------

    private fun tempComputer(agentId: String): AgentComputer {
        val root = Files.createTempDirectory("autonomy-computer").toFile()
        return AgentComputer(File(root, agentId), agentId, shellPath = "/bin/sh")
    }

    @Test fun computerWiderFileToolsStayInSandbox() {
        val computer = tempComputer("gemini")
        computer.writeFile("workspace/src/Main.kt", "fun main() {}")
        assertTrue(computer.exists("workspace/src/Main.kt"))
        assertTrue(computer.mkdir("workspace/docs"))
        assertTrue(computer.copyFile("workspace/src/Main.kt", "workspace/docs/Main.kt"))
        assertTrue(computer.moveFile("workspace/docs/Main.kt", "workspace/docs/Renamed.kt"))
        assertFalse(computer.exists("workspace/docs/Main.kt"))
        assertTrue(computer.tree("workspace").contains("Renamed.kt"))
        assertEquals(64, computer.hashFile("workspace/src/Main.kt").length)
        assertTrue(
            computer.recentFiles().any { it.relPath == "workspace/src/Main.kt" }
        )
        // Sandbox escape is still refused by the new tools.
        assertTrue(
            runCatching { computer.copyFile("workspace/src/Main.kt", "../escape.kt") }
                .isFailure
        )
        assertTrue(runCatching { computer.mkdir("../outside") }.isFailure)
    }

    @Test fun aramInstructionChannelAppends() {
        val computer = tempComputer("groq")
        assertEquals("", computer.aramInstructions())
        computer.writeAramInstruction("ركّز على اختبار الشبكة")
        computer.writeAramInstruction("ثم لخّص النتائج")
        val text = computer.aramInstructions()
        assertTrue(text.contains("ركّز على اختبار الشبكة"))
        assertTrue(text.contains("ثم لخّص النتائج"))
    }

    @Test fun terminalBusAndRichEventsStream() {
        AgentTerminalBus.clear("openai")
        AgentActivityBus.clear("openai")
        AgentTerminalBus.publish("openai", "\$ ls", isCommand = true)
        AgentTerminalBus.publish("openai", "file.txt")
        val lines = AgentTerminalBus.linesFor("openai")
        assertEquals(2, lines.size)
        assertTrue(lines[0].isCommand)

        AgentActivityBus.publish(
            "openai", ComputerEventKind.WEB, "يبحث في الإنترنت: frida",
            EventStatus.RUNNING,
            phase = AgentPhase.EXECUTING, tool = "web_search",
            url = "https://example.com/frida"
        )
        assertTrue(AgentActivityBus.isBusy("openai"))
        assertEquals(
            listOf("https://example.com/frida"),
            AgentActivityBus.urlsFor("openai")
        )
        val snapshot = tempComputer("openai").snapshot()
        assertEquals("openai", snapshot.agentId)
        assertNull(snapshot.runningCommand)
    }
}
