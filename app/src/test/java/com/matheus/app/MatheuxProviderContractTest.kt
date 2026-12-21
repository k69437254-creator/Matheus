package com.matheus.app

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.MatheuxEvidenceRetriever
import com.matheus.app.ai.MatheuxPlanner
import com.matheus.app.core.*
import org.junit.Assert.*
import org.junit.Test

class MatheuxProviderContractTest {
    @Test fun providerEndpointsAndDefaultsAreExplicit() {
        assertEquals("https://generativelanguage.googleapis.com/v1beta", AiProvider.GEMINI.baseUrl)
        assertEquals("https://api.groq.com/openai/v1", AiProvider.GROQ.baseUrl)
        assertEquals("https://integrate.api.nvidia.com/v1", AiProvider.NVIDIA_NIM.baseUrl)
        assertEquals("https://openrouter.ai/api/v1", AiProvider.OPENROUTER.baseUrl)
        assertEquals("https://api.sambanova.ai/v1", AiProvider.SAMBANOVA.baseUrl)
        AiProvider.values().forEach { assertTrue(it.defaultModel.isNotBlank()) }
    }

    @Test fun retrieverUsesRealEvidenceAndExcludesSecretCandidates() {
        val real = Evidence(engine = EngineId.APK, kind = EvidenceKind.DEX_METHOD, source = "classes.dex", value = "Lcom/example/Auth;->createSession(Ljava/lang/String;)V", confidence = Confidence.CONFIRMED)
        val secret = Evidence(engine = EngineId.SECRETS, kind = EvidenceKind.SECRET_CANDIDATE, source = "assets/config", value = "apiKey=do-not-send", confidence = Confidence.POSSIBLE)
        val report = UnifiedAnalysisReport(AnalysisSession(sourceName = "sample.apk", startedAt = 1L, evidence = listOf(real, secret)), emptyList(), emptyList(), false, true)
        val matches = MatheuxEvidenceRetriever().find(report, "ابحث عن createSession")
        assertEquals(1, matches.size)
        assertEquals(real.id, matches.single().evidenceId)
        assertFalse(matches.single().detail.contains("do-not-send"))
    }

    @Test fun plannerNeverClaimsFridaExecutionWhenBackendUnavailable() {
        val evidence = Evidence(engine = EngineId.APK, kind = EvidenceKind.DEX_METHOD, source = "classes.dex", value = "Lx/Auth;->login()V", confidence = Confidence.CONFIRMED)
        val report = UnifiedAnalysisReport(AnalysisSession(sourceName = "a.apk", startedAt = 1L, evidence = listOf(evidence)), listOf(EngineExecutionResult(EngineId.FRIDA, EngineExecutionStatus.UNAVAILABLE, error = "no backend")), emptyList(), false, true)
        val plan = MatheuxPlanner().plan(report, "أنشئ Frida hook لدالة login")
        assertFalse(plan.canExecuteFrida)
        assertTrue(plan.executionNote.contains("no backend"))
        assertTrue(plan.generatedFridaScript.contains("x.Auth"))
        assertTrue(plan.generatedFridaScript.contains("overloads"))
        assertTrue(MatheuxPlanner().systemPrompt().contains("لا تخترع"))
    }

    @Test fun plannerDoesNotGenerateHookWithoutMethodEvidence() {
        val classOnly = Evidence(engine = EngineId.APK, kind = EvidenceKind.DEX_CLASS, source = "classes.dex", value = "Lx/Auth;", confidence = Confidence.CONFIRMED)
        val report = UnifiedAnalysisReport(AnalysisSession(sourceName = "a.apk", startedAt = 1L, evidence = listOf(classOnly)), emptyList(), emptyList(), false, true)
        assertTrue(MatheuxPlanner().plan(report, "أنشئ Frida hook لـ Auth").generatedFridaScript.isBlank())
    }
}
