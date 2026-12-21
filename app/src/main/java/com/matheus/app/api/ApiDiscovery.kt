package com.matheus.app.api

import com.matheus.app.io.StreamCompat

import com.matheus.app.core.*
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

data class ApiEndpoint(val value: String, val source: String, val confidence: Confidence)
data class ApiReport(val endpoints: List<ApiEndpoint>, val hosts: List<String>, val evidence: List<Evidence>, val findings: List<Finding>, val truncated: Boolean, val warnings: List<String>)

class ApiDiscovery(
    private val policy: RedactionPolicy = RedactionPolicy(redactQuery = false, redactSecrets = false),
    private val maxEndpoints: Int = 1_000,
    private val maxBytesPerDex: Int = 32 * 1024 * 1024,
    private val maxTotalDexBytes: Int = 512 * 1024 * 1024,
    private val maxDexEntries: Int = 128
) : AnalysisEngine<File, ApiReport> {
    override val id = EngineId.API
    init {
        require(maxEndpoints > 0 && maxBytesPerDex > 0 && maxTotalDexBytes > 0 && maxDexEntries > 0)
    }
    /** Extract endpoints from already-extracted text (DEX strings, HTML/JS, decoded payloads). */
    fun extractFromText(source: String, text: String, baseUrl: String = ""): ApiReport {
        val eps = linkedMapOf<String, ApiEndpoint>()
        val evidence = mutableListOf<Evidence>()
        val warnings = mutableListOf<String>()
        var truncated = false
        val bounded = if (text.length > maxBytesPerDex) { truncated = true; warnings += "اقتُطع النص عند حد الفحص."; text.substring(0, maxBytesPerDex) } else text
        for (match in Regex("https?://[^\\s\\u0000\\\"'<>`]+|wss?://[^\\s\\u0000\\\"'<>`]+", RegexOption.IGNORE_CASE).findAll(bounded)) {
            if (eps.size >= maxEndpoints) { truncated = true; warnings += "تم بلوغ حد عناوين API ($maxEndpoints)"; break }
            val value = policy.text(match.value.trimEnd('.', ',', ';', ')', ']'))
            if (value !in eps) {
                val e = Evidence(engine = id, kind = EvidenceKind.DEX_STRING, source = source, value = value, confidence = Confidence.POSSIBLE)
                evidence += e
                eps[value] = ApiEndpoint(value, source, Confidence.POSSIBLE)
            }
        }
        if (baseUrl.isNotBlank()) {
            com.matheus.app.webapi.WebsiteInspector.extractEndpoints(bounded, baseUrl, source).forEach { ep ->
                if (eps.size < maxEndpoints && ep.url !in eps) {
                    val e = Evidence(engine = id, kind = EvidenceKind.DEX_STRING, source = source, value = ep.url, confidence = ep.confidence)
                    evidence += e
                    eps[ep.url] = ApiEndpoint(ep.url, source, ep.confidence)
                }
            }
        }
        val hosts = eps.values.mapNotNull { Regex("(?:https?|wss?)://([^/:]+)").find(it.value)?.groupValues?.get(1)?.lowercase() }.distinct().sorted()
        val findings = if (eps.isEmpty()) emptyList() else listOf(Finding(engine = id, ruleId = "API_STATIC_ENDPOINT", title = "واجهات محتملة مكتشفة", description = "عناوين مستخرجة من نص مفحوص؛ لا يثبت ذلك استخدامها وقت التشغيل.", confidence = Confidence.POSSIBLE, evidenceIds = evidence.map { it.id }))
        return ApiReport(eps.values.sortedBy { it.value }, hosts, evidence, findings, truncated, warnings)
    }

    override fun analyze(input: File): Result<ApiReport> = runCatching {
        val eps = linkedMapOf<String, ApiEndpoint>(); val evidence = mutableListOf<Evidence>(); val warnings=mutableListOf<String>(); var truncated=false
        ZipFile(input).use { zip ->
            val dexEntries = zip.entries().asSequence()
                .filter { it.name.matches(Regex("classes(\\d*)\\.dex")) }
                .take(maxDexEntries + 1).toList()
            if (dexEntries.size > maxDexEntries) {
                truncated = true
                warnings += "تم بلوغ حد ملفات DEX ($maxDexEntries)؛ لم تُفحص بقية الملفات"
            }
            var totalRead = 0
            for (entry in dexEntries.take(maxDexEntries)) {
                if (totalRead >= maxTotalDexBytes) {
                    truncated = true
                    if (warnings.none { it.contains("الإجمالي") }) warnings += "تم بلوغ الحد الإجمالي لقراءة DEX ($maxTotalDexBytes بايت)"
                    break
                }
                val readLimit = minOf(maxBytesPerDex, maxTotalDexBytes - totalRead)
                val bytes = zip.getInputStream(entry).use { StreamCompat.readUpTo(it, readLimit + 1) }
                val scannedBytes = minOf(bytes.size, readLimit)
                totalRead += scannedBytes
                if (bytes.size > readLimit) {
                    truncated = true
                    warnings += "${entry.name}: تم الاقتصار على أول $readLimit بايت"
                }
                val text = bytes.copyOf(scannedBytes).toString(StandardCharsets.ISO_8859_1)
                for (match in Regex("https?://[^\\s\\u0000\\\"'<>]+", RegexOption.IGNORE_CASE).findAll(text)) {
                    if (eps.size >= maxEndpoints) {
                        truncated = true
                        if (warnings.none { it.contains("عناوين API") }) warnings += "تم بلوغ حد عناوين API ($maxEndpoints)"
                        break
                    }
                    val value = policy.text(match.value.trimEnd('.', ',', ';', ')', ']'))
                    if (value !in eps) {
                        val e = Evidence(engine = id, kind = EvidenceKind.DEX_STRING, source = entry.name, value = value, confidence = Confidence.POSSIBLE)
                        evidence += e
                        eps[value] = ApiEndpoint(value, entry.name, Confidence.POSSIBLE)
                    }
                }
            }
        }
        val hosts=eps.values.mapNotNull { Regex("https?://([^/:]+)").find(it.value)?.groupValues?.get(1)?.lowercase() }.distinct().sorted()
        val findings=if(eps.isEmpty()) emptyList() else listOf(Finding(engine=id,ruleId="API_STATIC_ENDPOINT",title="واجهات محتملة مكتشفة",description="عناوين URL مستخرجة من DEX؛ لا يثبت ذلك أنها مستخدمة وقت التشغيل.",confidence=Confidence.POSSIBLE,evidenceIds=evidence.map { it.id }))
        ApiReport(eps.values.sortedBy { it.value },hosts,evidence,findings,truncated,warnings)
    }
}
