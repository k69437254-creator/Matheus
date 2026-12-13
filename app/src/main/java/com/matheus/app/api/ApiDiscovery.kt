package com.matheus.app.api

import com.matheus.app.core.*
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

data class ApiEndpoint(val value: String, val source: String, val confidence: Confidence)
data class ApiReport(val endpoints: List<ApiEndpoint>, val hosts: List<String>, val evidence: List<Evidence>, val findings: List<Finding>, val truncated: Boolean, val warnings: List<String>)

class ApiDiscovery(private val policy: RedactionPolicy = RedactionPolicy(), private val maxEndpoints: Int = 500) : AnalysisEngine<File, ApiReport> {
    override val id = EngineId.API
    override fun analyze(input: File): Result<ApiReport> = runCatching {
        val eps = linkedMapOf<String, ApiEndpoint>(); val evidence = mutableListOf<Evidence>(); val warnings=mutableListOf<String>(); var truncated=false
        ZipFile(input).use { zip -> zip.entries().asSequence().filter { it.name.matches(Regex("classes(\\d*)\\.dex")) }.forEach { entry ->
            val text=zip.getInputStream(entry).use { it.readNBytes(16*1024*1024).toString(StandardCharsets.ISO_8859_1) }
            Regex("https?://[^\\s\\u0000\\\"'<>]+", RegexOption.IGNORE_CASE).findAll(text).forEach { match -> if (eps.size < maxEndpoints) { val value=policy.text(match.value.trimEnd('.',',',';',')',']')); if(value !in eps) { val e=Evidence(engine=id,kind=EvidenceKind.DEX_STRING,source=entry.name,value=value,confidence=Confidence.POSSIBLE); evidence+=e; eps[value]=ApiEndpoint(value,entry.name,Confidence.POSSIBLE) } } else truncated=true }
        } }
        val hosts=eps.values.mapNotNull { Regex("https?://([^/:]+)").find(it.value)?.groupValues?.get(1)?.lowercase() }.distinct().sorted()
        val findings=if(eps.isEmpty()) emptyList() else listOf(Finding(engine=id,ruleId="API_STATIC_ENDPOINT",title="واجهات محتملة مكتشفة",description="عناوين URL مستخرجة من DEX؛ لا يثبت ذلك أنها مستخدمة وقت التشغيل.",confidence=Confidence.POSSIBLE,evidenceIds=evidence.map { it.id }))
        ApiReport(eps.values.sortedBy { it.value },hosts,evidence,findings,truncated,warnings)
    }
}
