package com.matheus.app

import com.matheus.app.ai.repair.CiState
import com.matheus.app.ai.repair.CodeFixProposalParser
import com.matheus.app.ai.repair.Finding
import com.matheus.app.ai.repair.FindingSeverity
import com.matheus.app.ai.repair.GitHubCiParsing
import com.matheus.app.ai.repair.ProblemCategory
import com.matheus.app.ai.repair.ProviderCandidate
import com.matheus.app.ai.repair.RepairRequestKind
import com.matheus.app.ai.repair.SafeFixKind
import com.matheus.app.ai.repair.SafeFixPlanner
import com.matheus.app.ai.repair.SecretRedactor
import com.matheus.app.ai.repair.SelfRepairClassifier
import com.matheus.app.ai.repair.SelfRepairIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfRepairTest {

    // ---- اكتشاف نية الإصلاح ----

    @Test fun detectsFixRequests() {
        assertEquals(RepairRequestKind.FIX, SelfRepairIntent.parse("أصلح المشكلة")?.kind)
        assertEquals(RepairRequestKind.FIX, SelfRepairIntent.parse("اصلح المشكله")?.kind)
        assertEquals(RepairRequestKind.FIX, SelfRepairIntent.parse("عندي مشكلة في المزود أصلحها")?.kind)
        assertEquals(RepairRequestKind.FIX, SelfRepairIntent.parse("في مشكلة بالإشعارات صلّحها")?.kind)
        assertEquals(RepairRequestKind.FIX, SelfRepairIntent.parse("أصلحها")?.kind)
        assertEquals(RepairRequestKind.FIX, SelfRepairIntent.parse("fix the problem")?.kind)
        assertEquals(RepairRequestKind.FIX, SelfRepairIntent.parse("self repair")?.kind)
    }

    @Test fun detectsDiagnoseRequests() {
        assertEquals(RepairRequestKind.DIAGNOSE, SelfRepairIntent.parse("شخّص التطبيق")?.kind)
        assertEquals(RepairRequestKind.DIAGNOSE, SelfRepairIntent.parse("شخص التطبيق")?.kind)
        assertEquals(RepairRequestKind.DIAGNOSE, SelfRepairIntent.parse("تشخيص التطبيق")?.kind)
        assertEquals(RepairRequestKind.DIAGNOSE, SelfRepairIntent.parse("افحص حالة التطبيق")?.kind)
        assertEquals(RepairRequestKind.DIAGNOSE, SelfRepairIntent.parse("diagnose")?.kind)
    }

    @Test fun detectsGitHubFlowRequests() {
        assertEquals(RepairRequestKind.GITHUB_CONFIRM, SelfRepairIntent.parse("نفّذ الإصلاح على GitHub")?.kind)
        assertEquals(RepairRequestKind.GITHUB_CONFIRM, SelfRepairIntent.parse("نفذ الاصلاح")?.kind)
        assertEquals(RepairRequestKind.GITHUB_STATUS, SelfRepairIntent.parse("حالة إصلاح GitHub")?.kind)
        assertEquals(RepairRequestKind.GITHUB_STATUS, SelfRepairIntent.parse("هل نجح البناء")?.kind)
        assertEquals(RepairRequestKind.GITHUB_CANCEL, SelfRepairIntent.parse("ألغِ إصلاح GitHub")?.kind)
    }

    @Test fun extractsRepoSlugOnlyWhenExplicit() {
        assertEquals(
            "aram/Matheus",
            SelfRepairIntent.parse("أصلح المشكلة في مستودع aram/Matheus")?.repoSlug
        )
        // اسم نموذج بصيغة owner/model ليس مستودعاً.
        assertNull(SelfRepairIntent.parse("أصلح مشكلة النموذج openai/gpt-oss-120b")?.repoSlug)
    }

    @Test fun discussionAndOtherCommandsAreNotHijacked() {
        assertNull(SelfRepairIntent.parse("كيف أصلح المشكلة؟"))
        assertNull(SelfRepairIntent.parse("اشرح لي سبب المشكلة"))
        assertNull(SelfRepairIntent.parse("افحص التطبيق"))
        assertNull(SelfRepairIntent.parse("حالة فريدا"))
        assertNull(SelfRepairIntent.parse("شخصية التطبيق جميلة"))
        assertNull(SelfRepairIntent.parse("أصلح التطبيق المفحوص واستبدل النص"))
        assertNull(SelfRepairIntent.parse("ما رأيك في هذا الكود؟"))
        assertNull(SelfRepairIntent.parse(""))
    }

    // ---- تصنيف المشكلات ----

    @Test fun classifiesProblemText() {
        assertTrue(ProblemCategory.PROVIDER in SelfRepairClassifier.classifyText("المزود لا يرد عليّ"))
        assertTrue(ProblemCategory.MODEL in SelfRepairClassifier.classifyText("النموذج يعطي 404"))
        assertTrue(ProblemCategory.PERMISSION in SelfRepairClassifier.classifyText("الإشعارات لا تصلني"))
        assertTrue(ProblemCategory.GADGET in SelfRepairClassifier.classifyText("مشكلة في Gadget"))
        assertTrue(ProblemCategory.CODE_BUG in SelfRepairClassifier.classifyText("التطبيق ينهار كل مرة"))
        assertTrue(SelfRepairClassifier.classifyText("أصلح المشكلة").isEmpty())
    }

    // ---- اختيار الإصلاح الآمن ----

    private fun finding(
        id: String, category: ProblemCategory, severity: FindingSeverity, fix: SafeFixKind?
    ) = Finding(id, category, severity, id, "دليل", fix)

    @Test fun plannerOrdersAndDeduplicates() {
        val findings = listOf(
            finding("cache", ProblemCategory.STORAGE, FindingSeverity.WARN, SafeFixKind.CLEAR_CACHE),
            finding("settings", ProblemCategory.SETTINGS_CORRUPT, FindingSeverity.ERROR, SafeFixKind.RESET_CORRUPT_SETTINGS),
            finding("provider", ProblemCategory.PROVIDER, FindingSeverity.ERROR, SafeFixKind.RETEST_PROVIDER),
            finding("provider2", ProblemCategory.PROVIDER, FindingSeverity.WARN, SafeFixKind.RETEST_PROVIDER)
        )
        assertEquals(
            listOf(
                SafeFixKind.RESET_CORRUPT_SETTINGS,
                SafeFixKind.RETEST_PROVIDER,
                SafeFixKind.CLEAR_CACHE
            ),
            SafeFixPlanner.plan(findings, emptySet())
        )
    }

    @Test fun plannerScopesToMentionedCategoriesButKeepsSettingsFix() {
        val findings = listOf(
            finding("cache", ProblemCategory.STORAGE, FindingSeverity.WARN, SafeFixKind.CLEAR_CACHE),
            finding("settings", ProblemCategory.SETTINGS_CORRUPT, FindingSeverity.ERROR, SafeFixKind.RESET_CORRUPT_SETTINGS),
            finding("provider", ProblemCategory.PROVIDER, FindingSeverity.ERROR, SafeFixKind.RETEST_PROVIDER)
        )
        assertEquals(
            listOf(SafeFixKind.RESET_CORRUPT_SETTINGS, SafeFixKind.RETEST_PROVIDER),
            SafeFixPlanner.plan(findings, setOf(ProblemCategory.PROVIDER))
        )
    }

    @Test fun plannerSkipsInfoFindingsAndUnrequestedGadgetDownload() {
        val findings = listOf(
            finding("mic", ProblemCategory.PERMISSION, FindingSeverity.INFO, SafeFixKind.PERMISSION_GUIDANCE),
            finding("gadget", ProblemCategory.GADGET, FindingSeverity.WARN, SafeFixKind.ENSURE_GADGET)
        )
        // طلب عام: لا تنزيل Gadget لمجرد أنه غير جاهز، ولا إصلاح لملاحظة INFO.
        assertTrue(SafeFixPlanner.plan(findings, emptySet()).isEmpty())
        // ذُكر Gadget صراحة: يُخطَّط تجهيزه.
        assertEquals(
            listOf(SafeFixKind.ENSURE_GADGET),
            SafeFixPlanner.plan(findings, setOf(ProblemCategory.GADGET))
        )
        // خطأ Gadget فعلي: يُخطَّط حتى في الطلب العام.
        val failed = listOf(
            finding("gadget", ProblemCategory.GADGET, FindingSeverity.ERROR, SafeFixKind.ENSURE_GADGET)
        )
        assertEquals(listOf(SafeFixKind.ENSURE_GADGET), SafeFixPlanner.plan(failed, emptySet()))
    }

    @Test fun choosesReadyFallbackProviderFirst() {
        val candidates = listOf(
            ProviderCandidate("GEMINI", "Gemini", hasKey = true, ready = false),
            ProviderCandidate("GROQ", "Groq", hasKey = true, ready = false),
            ProviderCandidate("OPENAI", "OpenAI", hasKey = true, ready = true)
        )
        assertEquals("OPENAI", SafeFixPlanner.chooseProviderFallback("GEMINI", candidates)?.providerName)
        assertEquals(
            "GROQ",
            SafeFixPlanner.chooseProviderFallback(
                "GEMINI",
                candidates.map { it.copy(ready = false) }
            )?.providerName
        )
        assertNull(
            SafeFixPlanner.chooseProviderFallback(
                "GEMINI",
                listOf(ProviderCandidate("GEMINI", "Gemini", hasKey = true, ready = true))
            )
        )
    }

    // ---- تنقيح الأسرار ----

    @Test fun redactsSecretsFromDiagnostics() {
        val text = "key=sk-1234567890abcdef token: ghp_1234567890abcdef " +
            "Authorization: Bearer abcdef1234567890 " +
            "https://api.example.com/v1?api_key=supersecretvalue&x=1 " +
            "github_pat_11ABCDEFG0aBcDeFgHiJkL"
        val redacted = SecretRedactor.redact(text)
        assertFalse(redacted.contains("sk-1234567890abcdef"))
        assertFalse(redacted.contains("ghp_1234567890abcdef"))
        assertFalse(redacted.contains("abcdef1234567890"))
        assertFalse(redacted.contains("supersecretvalue"))
        assertFalse(redacted.contains("github_pat_11ABCDEFG0"))
        // نص عادي وSHA كوميت لا يُمسّان.
        val sha = "commit 2606da6abcdef1234567890abcdef1234567890ab نجح"
        assertEquals(sha, SecretRedactor.redact(sha))
    }

    // ---- مقترح إصلاح الكود ----

    @Test fun parsesValidCodeFixProposal() {
        val raw = """
            ```json
            {"title":"إصلاح انهيار","summary":"حارس null","files":[
              {"path":"app/src/main/java/com/matheus/app/Foo.kt","content":"class Foo {}"}
            ]}
            ```
        """.trimIndent()
        val proposal = CodeFixProposalParser.parse(raw).getOrThrow()
        assertEquals("إصلاح انهيار", proposal.title)
        assertEquals(setOf("app/src/main/java/com/matheus/app/Foo.kt"), proposal.files.keys)
    }

    @Test fun rejectsUnsafeCodeFixProposals() {
        // مسار هروب
        assertTrue(
            CodeFixProposalParser.parse(
                """{"title":"x","summary":"","files":[{"path":"../evil.kt","content":"class E{}"}]}"""
            ).isFailure
        )
        // امتداد غير مسموح
        assertTrue(
            CodeFixProposalParser.parse(
                """{"title":"x","summary":"","files":[{"path":"run.sh","content":"rm -rf /"}]}"""
            ).isFailure
        )
        // سر ظاهر داخل المحتوى
        assertTrue(
            CodeFixProposalParser.parse(
                """{"title":"x","summary":"","files":[{"path":"A.kt","content":"val k = \"sk-1234567890abcdef\""}]}"""
            ).isFailure
        )
        // بلا JSON
        assertTrue(CodeFixProposalParser.parse("لا أستطيع الإصلاح").isFailure)
        // ملفات كثيرة
        val many = (1..6).joinToString(",") { """{"path":"F$it.kt","content":"class F$it{}"}""" }
        assertTrue(
            CodeFixProposalParser.parse("""{"title":"x","summary":"","files":[$many]}""").isFailure
        )
    }

    @Test fun parsesFileSelectionSafely() {
        val selected = CodeFixProposalParser.parseFileSelection(
            """{"files":["app/A.kt","../evil.kt","app/B.kt","app/C.kt","app/D.kt"]}"""
        )
        assertEquals(listOf("app/A.kt", "app/B.kt", "app/C.kt"), selected)
        assertTrue(CodeFixProposalParser.parseFileSelection("نص بلا JSON").isEmpty())
    }

    // ---- تحليل CI والأرتيفاكتات ----

    @Test fun parsesCheckRunsStates() {
        val running = GitHubCiParsing.checkRuns(
            """{"check_runs":[{"name":"build","status":"in_progress","conclusion":null,"html_url":"https://x"}]}"""
        )
        assertEquals(CiState.RUNNING, running.state)

        val success = GitHubCiParsing.checkRuns(
            """{"check_runs":[
              {"name":"build","status":"completed","conclusion":"success"},
              {"name":"test","status":"completed","conclusion":"skipped"}
            ]}"""
        )
        assertEquals(CiState.SUCCESS, success.state)

        val failure = GitHubCiParsing.checkRuns(
            """{"check_runs":[{"name":"build","status":"completed","conclusion":"failure","html_url":"https://x/1"}]}"""
        )
        assertEquals(CiState.FAILURE, failure.state)
        assertTrue(failure.renderArabic().contains("https://x/1"))

        assertEquals(CiState.NONE, GitHubCiParsing.checkRuns("""{"check_runs":[]}""").state)
        assertEquals(CiState.NONE, GitHubCiParsing.checkRuns("ليس JSON").state)
    }

    @Test fun parsesWorkflowRunsAndArtifacts() {
        val runs = GitHubCiParsing.workflowRuns(
            """{"workflow_runs":[{"id":42,"name":"CI","status":"completed","conclusion":"success","html_url":"https://x/runs/42","head_sha":"abc"}]}"""
        )
        assertEquals(1, runs.size)
        assertEquals(42L, runs[0].id)
        assertEquals("success", runs[0].conclusion)

        val artifacts = GitHubCiParsing.artifacts(
            """{"artifacts":[{"name":"Matheus-debug-apk","size_in_bytes":106700000,"archive_download_url":"https://api.github.com/x","expired":false}]}"""
        )
        assertEquals(1, artifacts.size)
        assertEquals("Matheus-debug-apk", artifacts[0].name)
        assertFalse(artifacts[0].expired)
    }
}
