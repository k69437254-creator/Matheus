package com.matheus.app

import com.matheus.app.ai.computer.AgentActivityBus
import com.matheus.app.ai.computer.AgentComputer
import com.matheus.app.ai.computer.AgentComputers
import com.matheus.app.ai.computer.AgentMemoryStore
import com.matheus.app.ai.computer.AgentMetrics
import com.matheus.app.ai.computer.AgentProfiles
import com.matheus.app.ai.computer.CommandGuard
import com.matheus.app.ai.computer.ComputerEventKind
import com.matheus.app.ai.computer.EventStatus
import com.matheus.app.ai.computer.MemoryEntry
import com.matheus.app.ai.computer.MemoryKind
import com.matheus.app.ai.computer.MemoryRecall
import com.matheus.app.ai.computer.RemoteAuthType
import com.matheus.app.ai.computer.RemoteComputerConfig
import com.matheus.app.ai.computer.SandboxPaths
import com.matheus.app.ai.computer.SecretRedactor
import com.matheus.app.ai.workshop.WorkshopAgents
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgentComputerTest {

    private fun tempDir(): File =
        Files.createTempDirectory("agent-computer-test").toFile().canonicalFile

    // ---------------------------------------------------------- path safety

    @Test
    fun sandboxPathsAllowNestedAndRejectEscapes() {
        val root = tempDir()
        val ok = SandboxPaths.resolve(root, "workspace/sub/file.txt")
        assertTrue(ok.path.startsWith(root.path))
        assertEquals(root, SandboxPaths.resolve(root, ""))
        assertEquals(root, SandboxPaths.resolve(root, "."))
        for (bad in listOf("../escape", "workspace/../../etc", "/etc/passwd", "..", "a/../..")) {
            try {
                SandboxPaths.resolve(root, bad)
                fail("كان يجب رفض: $bad")
            } catch (expected: IllegalArgumentException) {
                // متوقع
            }
        }
    }

    @Test
    fun sandboxPathsRejectSymlinkEscape() {
        val root = tempDir()
        val outside = tempDir()
        File(root, "workspace").mkdirs()
        val link = File(root, "workspace/link")
        try {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
        } catch (e: Exception) {
            return // بيئة لا تدعم الروابط الرمزية: لا شيء للتحقق منه
        }
        try {
            SandboxPaths.resolve(root, "workspace/link/evil.txt")
            fail("رابط رمزي هارب كان يجب أن يُرفض")
        } catch (expected: IllegalArgumentException) {
            // متوقع
        }
    }

    @Test
    fun agentIdSanitization() {
        assertEquals("gemini", SandboxPaths.sanitizeAgentId("gemini"))
        for (bad in listOf("../x", "a/b", "", "..")) {
            try {
                SandboxPaths.sanitizeAgentId(bad)
                fail("كان يجب رفض معرّف: $bad")
            } catch (expected: IllegalArgumentException) {
                // متوقع
            }
        }
    }

    // ---------------------------------------------------------- command guard

    @Test
    fun commandGuardBlocksSystemDestruction() {
        val blocked = listOf(
            "rm -rf /",
            "rm -rf ~",
            "rm -rf ../other-agent",
            "rm -rf /system/app",
            "mkfs.ext4 /dev/block/sda",
            "dd if=/dev/zero of=/dev/block/sda bs=1M",
            "reboot",
            "shutdown -h now",
            "su -c id",
            "echo x > /system/build.prop",
            ":(){ :|:& };:",
            "ls; rm -rf /data",
            "chmod -R 777 /"
        )
        for (cmd in blocked) {
            assertNotNull("كان يجب حظر: $cmd", CommandGuard.check(cmd, "/tmp/agent"))
        }
    }

    @Test
    fun commandGuardAllowsRealShellWork() {
        val allowed = listOf(
            "ls -la",
            "cat workspace/notes.txt",
            "grep -rn TODO projects/",
            "find . -name '*.kt' | head -20",
            "echo hello > workspace/out.txt",
            "rm -rf build",
            "rm old.log",
            "mkdir -p projects/demo && echo hi",
            "cat /etc/hosts"
        )
        for (cmd in allowed) {
            assertNull("كان يجب السماح: $cmd (${CommandGuard.check(cmd, "/tmp/agent")})",
                CommandGuard.check(cmd, "/tmp/agent"))
        }
        // حذف تكراري داخل جذر الوكيل نفسه مسموح، وخارجه محظور.
        assertNull(CommandGuard.check("rm -rf /tmp/agent/workspace/build", "/tmp/agent"))
        assertNotNull(CommandGuard.check("rm -rf /tmp/other/workspace", "/tmp/agent"))
    }

    // ---------------------------------------------------------- computer

    @Test
    fun computerFilesAndTerminalWork() = runBlocking {
        val root = File(tempDir(), "gemini")
        val computer = AgentComputer(root, "gemini", shellPath = "/bin/sh")
        assertTrue(File(root, "workspace").isDirectory)
        assertTrue(File(root, "projects").isDirectory)
        assertTrue(File(root, "logs").isDirectory)
        assertTrue(File(root, "memory").isDirectory)

        computer.writeFile("workspace/hello.txt", "hello agent world\nsecond line\n")
        assertTrue(computer.readFile("workspace/hello.txt").contains("hello agent"))
        computer.appendFile("workspace/hello.txt", "third\n")
        assertEquals(1, computer.editFile("workspace/hello.txt", "second", "2nd"))
        assertTrue(computer.listFiles("workspace").any { it.name == "hello.txt" })
        val hits = computer.searchFiles("agent")
        assertTrue(hits.any { it.relPath == "workspace/hello.txt" && it.lineNumber == 1 })
        assertTrue(computer.analyze().totalFiles >= 1)

        val lines = mutableListOf<String>()
        val result = computer.runCommand("echo hello-agent && pwd") { lines += it }
        assertTrue("exit=${result.exitCode} out=${result.output}", result.ok)
        assertTrue(result.output.contains("hello-agent"))
        assertTrue(lines.any { it.contains("hello-agent") })

        val blocked = computer.runCommand("rm -rf /")
        assertNotNull(blocked.blockedReason)
        assertFalse(blocked.ok)

        assertTrue(computer.deleteFile("workspace/hello.txt"))
        try {
            computer.writeFile("../escape.txt", "x")
            fail("الكتابة خارج المساحة كان يجب أن تُرفض")
        } catch (expected: IllegalArgumentException) {
            // متوقع
        }
    }

    @Test
    fun computerCommandTimeoutKillsProcess() = runBlocking {
        val computer = AgentComputer(File(tempDir(), "groq"), "groq", shellPath = "/bin/sh")
        val result = computer.runCommand("sleep 5", timeoutMs = 300)
        assertTrue(result.timedOut)
        assertNull(result.exitCode)
    }

    @Test
    fun computersCacheReturnsSameInstance() {
        val root = File(tempDir(), "openai")
        val a = AgentComputers.forAgent(root, "openai", "/bin/sh")
        val b = AgentComputers.forAgent(root, "openai", "/bin/sh")
        assertSame(a, b)
    }

    @Test
    fun activityBusTracksLatestStatePerAgent() {
        AgentActivityBus.clear("test-agent")
        AgentActivityBus.publish(
            "test-agent", ComputerEventKind.QUESTION, "أي مسار؟", EventStatus.RUNNING
        )
        val state = AgentActivityBus.stateFor("test-agent")
        assertNotNull(state)
        assertEquals(ComputerEventKind.QUESTION, state!!.kind)
        AgentActivityBus.clear("test-agent")
        assertNull(AgentActivityBus.stateFor("test-agent"))
    }

    // ---------------------------------------------------------- secrets

    @Test
    fun secretRedactorMasksKnownShapes() {
        assertFalse(
            SecretRedactor.redact("key is sk-1234567890abcdefghijklmnop ok")
                .contains("sk-1234")
        )
        assertFalse(SecretRedactor.redact("password=hunter2secret").contains("hunter2"))
        assertFalse(
            SecretRedactor.redact("Authorization: Bearer abcdefgh12345678")
                .contains("abcdefgh12345678")
        )
        val pem = "-----BEGIN PRIVATE KEY-----\nMIIBsecret\n-----END PRIVATE KEY-----"
        assertFalse(SecretRedactor.redact(pem).contains("MIIBsecret"))
        assertEquals("ls -la workspace", SecretRedactor.redact("ls -la workspace"))
        assertTrue(SecretRedactor.containsSecret("api_key=supersecretvalue"))
        assertFalse(SecretRedactor.containsSecret("درس: أعد المحاولة مرة واحدة"))
    }

    // ---------------------------------------------------------- memory

    @Test
    fun memoryNeverStoresSecrets() {
        val dir = File(tempDir(), "memory")
        val store = AgentMemoryStore(dir, "anthropic")
        store.remember(MemoryKind.FACT, "مفتاح التجربة api_key=supersecretvalue123", 3)
        val raw = File(dir, "entries.jsonl").readText()
        assertFalse(raw.contains("supersecretvalue123"))
        assertEquals(1, store.all().size)
    }

    @Test
    fun memoryRecallRanksRelevantImportantFirst() {
        val now = System.currentTimeMillis()
        val entries = listOf(
            MemoryEntry("1", "deepseek", MemoryKind.EVENT, "شرب قهوة", 1, now),
            MemoryEntry(
                "2", "deepseek", MemoryKind.MISTAKE,
                "خطأ: frida gadget crash عند التحميل | قاعدة مستقبلية: تحقق من arm64 أولاً",
                5, now - 86_400_000
            ),
            MemoryEntry("3", "deepseek", MemoryKind.FACT, "لون الواجهة داكن", 2, now)
        )
        val ranked = MemoryRecall.rank(entries, "frida gadget crash", 3, now)
        assertEquals("2", ranked.first().id)
    }

    @Test
    fun memoryStoreReflectMistakeMetricsAndClear() {
        val store = AgentMemoryStore(File(tempDir(), "memory"), "mistral")
        repeat(3) { store.reflect("مهمة $it", success = true, lesson = "درس $it") }
        store.reflect("مهمة فاشلة", success = false, lesson = "تحقق قبل التنفيذ")
        store.recordMistake("انهيار", "مسار خاطئ", "تصحيح المسار", "تحقق من المسار دائماً")
        store.remember(MemoryKind.FACT, "المشروع يستخدم Kotlin", 4)

        val metrics = store.metrics()
        assertEquals(3, metrics.tasksCompleted)
        assertEquals(1, metrics.tasksFailed)
        assertEquals(1, metrics.mistakesRecorded)
        assertEquals(0.75, metrics.successRate, 0.001)
        assertTrue("مستوى الخبرة يجب أن يتطور: $metrics", metrics.experienceLevel >= 2)

        val context = store.recallContext("مسار خاطئ انهيار")
        assertTrue(context.contains("قاعدة مستقبلية"))
        assertTrue(context.contains("ذاكرتك الطويلة"))

        store.clear()
        assertTrue(store.all().isEmpty())
        assertEquals("", store.recallContext("أي شيء"))
    }

    @Test
    fun experienceLevelsProgress() {
        assertEquals(1, AgentMetrics.levelForPoints(0))
        assertEquals(1, AgentMetrics.levelForPoints(49))
        assertEquals(2, AgentMetrics.levelForPoints(50))
        assertTrue(AgentMetrics.levelForPoints(10_000) > AgentMetrics.levelForPoints(500))
        assertEquals("مبتدئ", AgentMetrics.titleForLevel(1))
    }

    // ---------------------------------------------------------- profiles / remote

    @Test
    fun everyWorkshopAgentHasDeepProfile() {
        for (agent in WorkshopAgents.all) {
            val profile = AgentProfiles.profileFor(agent.id)
            assertNotNull("لا ملف خبرة للوكيل ${agent.id}", profile)
            assertTrue(profile!!.subSpecialties.isNotEmpty())
            assertTrue(profile.workRules.isNotEmpty())
            assertTrue(AgentProfiles.profilePrompt(agent.id).contains("تخصصاتك الفرعية"))
        }
        assertTrue(AgentProfiles.profilePrompt("unknown-agent").isNotBlank())
    }

    @Test
    fun remoteConfigNeverPrintsSecret() {
        val config = RemoteComputerConfig(
            host = "example.com", user = "aram",
            authType = RemoteAuthType.PASSWORD, secret = "topsecretpw"
        )
        assertFalse(config.toString().contains("topsecretpw"))
        assertFalse(config.maskedSummary().contains("topsecretpw"))
    }
}
