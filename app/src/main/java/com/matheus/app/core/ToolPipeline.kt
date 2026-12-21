package com.matheus.app.core

import com.matheus.app.api.ApiDiscovery
import com.matheus.app.api.ApiEndpoint
import com.matheus.app.apk.ApkInventory
import com.matheus.app.crypto.DecodeToolkit
import com.matheus.app.secrets.SecretCandidate
import com.matheus.app.secrets.SecretDiscovery
import com.matheus.app.webapi.WebsiteInspector

/**
 * Unified pipeline connecting the tools: APK DEX strings and website content
 * feed API extraction, secret scanning and decode-chain analysis, and every
 * result keeps its source and confidence as evidence/findings that can be
 * merged into an [AnalysisSession] and exported as one JSON report.
 */
object ToolPipeline {
    private const val MAX_STRINGS_SCANNED = 50_000
    private const val MAX_DECODE_CANDIDATES = 200
    private const val MAX_TEXT_CHARS = 4 * 1024 * 1024

    data class DecodedCandidate(
        val original: String,
        val source: String,
        val chain: DecodeToolkit.ChainResult
    )

    data class PipelineResult(
        val endpoints: List<ApiEndpoint>,
        val hosts: List<String>,
        val secrets: List<SecretCandidate>,
        val decoded: List<DecodedCandidate>,
        val evidence: List<Evidence>,
        val findings: List<Finding>,
        val warnings: List<String>
    ) {
        /** Merge into a session for EvidenceRepository persistence/export. */
        fun mergeInto(session: AnalysisSession): AnalysisSession = session.copy(
            findings = session.findings + findings,
            evidence = session.evidence + evidence,
            warnings = session.warnings + warnings
        )
    }

    /** APK inventory -> endpoints + secrets + decoded strings from DEX strings. */
    fun fromApk(inventory: ApkInventory): PipelineResult {
        val warnings = mutableListOf<String>()
        val texts = mutableListOf<Pair<String, String>>()
        var stringCount = 0
        for (dex in inventory.dexIndexes) {
            val strings = dex.strings.take(MAX_STRINGS_SCANNED - stringCount)
            stringCount += strings.size
            if (strings.size < dex.strings.size) warnings += "${dex.source}: اقتصر فحص السلاسل على حد الأمان"
            texts += dex.source to strings.joinToString("\n")
            if (stringCount >= MAX_STRINGS_SCANNED) break
        }
        inventory.manifest?.metadata?.forEach { (key, value) ->
            texts += "AndroidManifest.xml:meta-data:$key" to value
        }
        return run(texts, warnings)
    }

    /** Website report endpoints + page/JS text -> secrets + decoded candidates. */
    fun fromWebsite(report: WebsiteInspector.WebsiteReport, pageText: String = ""): PipelineResult {
        val texts = mutableListOf<Pair<String, String>>()
        if (pageText.isNotBlank()) texts += report.finalUrl to pageText
        texts += report.finalUrl to report.endpoints.joinToString("\n") { it.url }
        val result = run(texts, report.warnings.toMutableList())
        val mergedEndpoints = (report.endpoints.map { ApiEndpoint(it.url, it.source, it.confidence) } + result.endpoints)
            .distinctBy { it.value }.sortedBy { it.value }
        return result.copy(
            endpoints = mergedEndpoints,
            hosts = (result.hosts + mergedEndpoints.mapNotNull { hostOf(it.value) }).distinct().sorted(),
            evidence = report.evidence + result.evidence,
            findings = report.findings + result.findings
        )
    }

    /** Generic entry: any extracted text with a named source. */
    fun fromText(source: String, text: String, baseUrl: String = ""): PipelineResult =
        run(listOf(source to text), mutableListOf(), baseUrl)

    private fun run(
        texts: List<Pair<String, String>>,
        warnings: MutableList<String>,
        baseUrl: String = ""
    ): PipelineResult {
        val api = ApiDiscovery()
        val secretsEngine = SecretDiscovery()
        val endpoints = linkedMapOf<String, ApiEndpoint>()
        val secretCandidates = mutableListOf<SecretCandidate>()
        val decoded = mutableListOf<DecodedCandidate>()
        val evidence = mutableListOf<Evidence>()
        val findings = mutableListOf<Finding>()
        for ((source, rawText) in texts) {
            val text = if (rawText.length > MAX_TEXT_CHARS) {
                warnings += "$source: اقتُطع النص عند حد خط الأنابيب"
                rawText.substring(0, MAX_TEXT_CHARS)
            } else rawText
            runCatching { api.extractFromText(source, text, baseUrl) }
                .onSuccess { report ->
                    report.endpoints.forEach { endpoints.putIfAbsent(it.value, it) }
                    evidence += report.evidence
                    findings += report.findings
                    warnings += report.warnings
                }
                .onFailure { warnings += "$source: تعذر استخراج API: ${it.message ?: it.javaClass.simpleName}" }
            runCatching { secretsEngine.scanText(source, text) }
                .onSuccess { report ->
                    secretCandidates += report.candidates
                    evidence += report.evidence
                    findings += report.findings
                    warnings += report.warnings
                }
                .onFailure { warnings += "$source: تعذر فحص الأسرار: ${it.message ?: it.javaClass.simpleName}" }
            // Decode candidates: long token-like strings that actually decode.
            if (decoded.size < MAX_DECODE_CANDIDATES) {
                val candidates = Regex("[A-Za-z0-9+/=_-]{24,}")
                    .findAll(text).map { it.value }.distinct()
                    .take(MAX_DECODE_CANDIDATES - decoded.size)
                for (candidate in candidates) {
                    val encoding = DecodeToolkit.detect(candidate)
                    if (encoding == DecodeToolkit.Encoding.PLAIN_TEXT || encoding == DecodeToolkit.Encoding.UNKNOWN) continue
                    val chain = DecodeToolkit.decodeChain(candidate).getOrNull() ?: continue
                    if (chain.steps.isEmpty()) continue
                    decoded += DecodedCandidate(candidate, source, chain)
                    val e = Evidence(
                        engine = EngineId.CRYPTO, kind = EvidenceKind.DEX_STRING, source = source,
                        value = chain.finalText.take(512), confidence = Confidence.INFERRED,
                        details = mapOf(
                            "decodedFrom" to candidate.take(120),
                            "steps" to chain.steps.joinToString(">") { it.encoding.name }
                        )
                    )
                    evidence += e
                    // Decoded payloads re-enter the pipeline: URLs/secrets inside them.
                    runCatching { api.extractFromText("$source:decoded", chain.finalText, baseUrl) }
                        .onSuccess { report ->
                            report.endpoints.forEach { endpoints.putIfAbsent(it.value, it) }
                            evidence += report.evidence
                        }
                    runCatching { secretsEngine.scanText("$source:decoded", chain.finalText) }
                        .onSuccess { report ->
                            secretCandidates += report.candidates
                            evidence += report.evidence
                            findings += report.findings
                        }
                    if (decoded.size >= MAX_DECODE_CANDIDATES) break
                }
            }
        }
        return PipelineResult(
            endpoints = endpoints.values.sortedBy { it.value },
            hosts = endpoints.values.mapNotNull { hostOf(it.value) }.distinct().sorted(),
            secrets = secretCandidates.distinctBy { it.fingerprint + it.source },
            decoded = decoded,
            evidence = evidence.distinctBy { it.id },
            findings = findings.distinctBy { it.id },
            warnings = warnings.distinct()
        )
    }

    private fun hostOf(url: String): String? =
        Regex("(?:https?|wss?)://([^/:]+)").find(url)?.groupValues?.get(1)?.lowercase()

    /** One unified JSON export of a session (evidence + findings + warnings). */
    fun exportJson(session: AnalysisSession): String {
        val out = StringBuilder()
        out.append("{\"schemaVersion\":1,\"id\":").append(jsonString(session.id))
        out.append(",\"sourceName\":").append(jsonString(session.sourceName))
        out.append(",\"sourceSha256\":").append(jsonString(session.sourceSha256))
        out.append(",\"startedAt\":").append(session.startedAt)
        out.append(",\"warnings\":[").append(session.warnings.joinToString(",") { jsonString(it) }).append("]")
        out.append(",\"findings\":[")
        out.append(session.findings.joinToString(",") { f ->
            "{\"id\":${jsonString(f.id)},\"engine\":${jsonString(f.engine.name)},\"ruleId\":${jsonString(f.ruleId)}," +
                "\"title\":${jsonString(f.title)},\"description\":${jsonString(f.description)}," +
                "\"severity\":${jsonString(f.severity.name)},\"confidence\":${jsonString(f.confidence.name)}," +
                "\"evidenceIds\":[${f.evidenceIds.joinToString(",") { jsonString(it) }}]," +
                "\"remediation\":${jsonString(f.remediation)}}"
        })
        out.append("],\"evidence\":[")
        out.append(session.evidence.joinToString(",") { e ->
            "{\"id\":${jsonString(e.id)},\"engine\":${jsonString(e.engine.name)},\"kind\":${jsonString(e.kind.name)}," +
                "\"source\":${jsonString(e.source)},\"value\":${jsonString(e.value)}," +
                "\"confidence\":${jsonString(e.confidence.name)}," +
                "\"details\":{${e.details.entries.joinToString(",") { "${jsonString(it.key)}:${jsonString(it.value)}" }}}," +
                "\"collectedAtMs\":${e.collectedAtMs}}"
        })
        out.append("]}")
        return out.toString()
    }

    private fun jsonString(value: String?): String {
        if (value == null) return "null"
        val out = StringBuilder("\"")
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (c.code < 0x20) out.append("\\u%04x".format(c.code)) else out.append(c)
            }
        }
        return out.append('"').toString()
    }
}
