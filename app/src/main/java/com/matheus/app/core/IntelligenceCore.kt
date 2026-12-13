package com.matheus.app.core

import java.util.UUID

enum class EngineId { APK, FRIDA, NETWORK, STORAGE, API, CRYPTO, EVIDENCE }
enum class Severity { INFO, LOW, MEDIUM, HIGH, CRITICAL }
enum class Confidence { CONFIRMED, INFERRED, POSSIBLE, UNKNOWN }
enum class EvidenceKind { FILE_HASH, MANIFEST, DEX_STRING, NATIVE_LIBRARY, PERMISSION, NETWORK_FLOW, STORAGE_ITEM, CRYPTO_REFERENCE, FRIDA_EVENT }

data class Evidence(
    val id: String = UUID.randomUUID().toString(),
    val engine: EngineId,
    val kind: EvidenceKind,
    val source: String,
    val value: String,
    val confidence: Confidence = Confidence.UNKNOWN,
    val details: Map<String, String> = emptyMap()
)

data class Finding(
    val id: String = UUID.randomUUID().toString(),
    val engine: EngineId,
    val ruleId: String,
    val title: String,
    val description: String,
    val severity: Severity = Severity.INFO,
    val confidence: Confidence = Confidence.UNKNOWN,
    val evidenceIds: List<String> = emptyList(),
    val remediation: String? = null
)

data class AnalysisSession(
    val id: String = UUID.randomUUID().toString(),
    val sourceName: String,
    val sourceSha256: String? = null,
    val startedAt: Long,
    val findings: List<Finding> = emptyList(),
    val evidence: List<Evidence> = emptyList(),
    val warnings: List<String> = emptyList()
) {
    fun add(e: Evidence) = copy(evidence = evidence + e)
    fun add(f: Finding) = copy(findings = findings + f)
}

interface AnalysisEngine<I, O> {
    val id: EngineId
    fun analyze(input: I): Result<O>
}

data class RedactionPolicy(val redactQuery: Boolean = true, val redactSecrets: Boolean = true) {
    fun text(value: String): String {
        var out = value
        if (redactQuery) out = out.substringBefore('?').substringBefore('#')
        if (redactSecrets) out = out.replace(Regex("(?i)(authorization|bearer|token|password|secret|api[_-]?key)=?[^&\\s]+"), "$1=[REDACTED]")
        return out
    }
}
