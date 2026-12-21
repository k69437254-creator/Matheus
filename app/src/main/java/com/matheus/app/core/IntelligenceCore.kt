package com.matheus.app.core

import com.matheus.app.api.ApiDiscovery
import com.matheus.app.apk.AdvancedApkInspector
import com.matheus.app.apk.ApkInventory
import com.matheus.app.api.ApiReport
import com.matheus.app.crypto.CryptoLab
import com.matheus.app.crypto.CryptoReport
import com.matheus.app.evidence.EvidenceRepository
import com.matheus.app.storage.StorageInspector
import com.matheus.app.storage.StorageReport
import com.matheus.app.secrets.SecretDiscovery
import com.matheus.app.secrets.SecretScanReport
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

enum class EngineId { APK, FRIDA, NETWORK, STORAGE, API, CRYPTO, EVIDENCE, SECRETS, WEB_API }
enum class Severity { INFO, LOW, MEDIUM, HIGH, CRITICAL }
enum class Confidence { CONFIRMED, INFERRED, POSSIBLE, UNKNOWN }
enum class EvidenceKind { FILE_HASH, MANIFEST, DEX_INDEX, DEX_CLASS, DEX_METHOD, DEX_FIELD, DEX_CALL, DEX_STRING, NATIVE_LIBRARY, PERMISSION, NETWORK_FLOW, STORAGE_ITEM, CRYPTO_REFERENCE, FRIDA_EVENT, SECRET_CANDIDATE, HTTP_EXCHANGE }

data class Evidence(
    val id: String = UUID.randomUUID().toString(), val engine: EngineId, val kind: EvidenceKind,
    val source: String, val value: String, val confidence: Confidence = Confidence.UNKNOWN,
    val details: Map<String, String> = emptyMap(), val collectedAtMs: Long = System.currentTimeMillis()
)

data class Finding(
    val id: String = UUID.randomUUID().toString(), val engine: EngineId, val ruleId: String,
    val title: String, val description: String, val severity: Severity = Severity.INFO,
    val confidence: Confidence = Confidence.UNKNOWN, val evidenceIds: List<String> = emptyList(),
    val remediation: String? = null
)

data class AnalysisSession(
    val id: String = UUID.randomUUID().toString(), val sourceName: String, val sourceSha256: String? = null,
    val startedAt: Long, val findings: List<Finding> = emptyList(), val evidence: List<Evidence> = emptyList(),
    val warnings: List<String> = emptyList()
) {
    fun add(e: Evidence) = copy(evidence = evidence + e)
    fun add(f: Finding) = copy(findings = findings + f)
}

interface AnalysisEngine<I, O> { val id: EngineId; fun analyze(input: I): Result<O> }
/** Full values by default (user test environment); redaction only when explicitly requested. */
data class RedactionPolicy(val redactQuery: Boolean = false, val redactSecrets: Boolean = false) {
    fun text(value: String): String {
        var out = value
        if (redactQuery) out = out.substringBefore('?').substringBefore('#')
        if (redactSecrets) out = out.replace(Regex("(?i)(authorization|bearer|token|password|secret|api[_-]?key)=?[^&\\s]+"), "$1=[REDACTED]")
        return out
    }
}

enum class EngineExecutionStatus { EXECUTED, SKIPPED, UNAVAILABLE, FAILED }
data class AnalysisWarning(val message: String, val engine: EngineId? = null)
data class AnalysisProgress(val completed: Int, val total: Int, val currentEngine: EngineId?, val message: String)
data class EngineExecutionResult(
    val engine: EngineId, val status: EngineExecutionStatus, val findings: List<Finding> = emptyList(),
    val evidence: List<Evidence> = emptyList(), val warnings: List<String> = emptyList(), val error: String? = null,
    val payload: Any? = null
)
data class UnifiedAnalysisReport(
    val session: AnalysisSession, val engines: List<EngineExecutionResult>, val warnings: List<AnalysisWarning>,
    val cancelled: Boolean, val saved: Boolean
)

/** Static coordinator: APK engines only run for APK/DEX zip sources; no fake live Frida or network capture. */
class AnalysisCoordinator(
    private val repository: EvidenceRepository,
    private val apk: AnalysisEngine<File, ApkInventory> = AdvancedApkInspector(),
    private val crypto: AnalysisEngine<File, CryptoReport> = CryptoLab(),
    private val api: AnalysisEngine<File, ApiReport> = ApiDiscovery(),
    private val storage: AnalysisEngine<File, StorageReport> = StorageInspector(),
    private val secrets: AnalysisEngine<File, SecretScanReport> = SecretDiscovery(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    fun analyze(
        source: File,
        sourceName: String = source.name,
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted },
        onProgress: (AnalysisProgress) -> Unit = {}
    ): UnifiedAnalysisReport {
        require(source.isFile && source.canRead()) { "المصدر غير موجود أو غير قابل للقراءة" }
        val started = clock()
        val sourceHash = sha256(source)
        val isApk = isApkArchive(source)
        val plan = if (isApk) listOf(EngineId.APK, EngineId.CRYPTO, EngineId.API, EngineId.SECRETS) else listOf(EngineId.STORAGE)
        val results = mutableListOf<EngineExecutionResult>()
        val warnings = mutableListOf<AnalysisWarning>()
        val total = 8 // APK, CRYPTO, API, SECRETS, STORAGE, NETWORK, FRIDA and EVIDENCE
        var completed = 0
        fun progress(engine: EngineId?, message: String) { onProgress(AnalysisProgress(completed, total, engine, message)) }
        progress(null, "بدء التحليل")
        for (engineId in plan) {
            if (isCancelled()) break
            progress(engineId, "تشغيل ${engineId.name}")
            val result = try {
                when (engineId) {
                    EngineId.APK -> apk.analyze(source).fold({ EngineExecutionResult(engineId, EngineExecutionStatus.EXECUTED, it.findings, it.evidence, it.warnings, payload = it) }, { EngineExecutionResult(engineId, EngineExecutionStatus.FAILED, error = it.message ?: "APK engine failed") })
                    EngineId.CRYPTO -> crypto.analyze(source).fold({ EngineExecutionResult(engineId, EngineExecutionStatus.EXECUTED, it.findings, it.evidence, it.warnings, payload = it) }, { EngineExecutionResult(engineId, EngineExecutionStatus.FAILED, error = it.message ?: "Crypto engine failed") })
                    EngineId.API -> api.analyze(source).fold({ EngineExecutionResult(engineId, EngineExecutionStatus.EXECUTED, it.findings, it.evidence, it.warnings, payload = it) }, { EngineExecutionResult(engineId, EngineExecutionStatus.FAILED, error = it.message ?: "API engine failed") })
                    EngineId.SECRETS -> secrets.analyze(source).fold({ EngineExecutionResult(engineId, EngineExecutionStatus.EXECUTED, it.findings, it.evidence, it.warnings, payload = it) }, { EngineExecutionResult(engineId, EngineExecutionStatus.FAILED, error = it.message ?: "Secrets engine failed") })
                    EngineId.STORAGE -> storage.analyze(source).fold({ EngineExecutionResult(engineId, EngineExecutionStatus.EXECUTED, it.findings, it.evidence, it.warnings, payload = it) }, { EngineExecutionResult(engineId, EngineExecutionStatus.FAILED, error = it.message ?: "Storage engine failed") })
                    else -> EngineExecutionResult(engineId, EngineExecutionStatus.SKIPPED)
                }
            } catch (e: Exception) { EngineExecutionResult(engineId, EngineExecutionStatus.FAILED, error = e.message ?: e.javaClass.simpleName) }
            results += result
            completed++
            result.warnings.forEach { warnings += AnalysisWarning(it, engineId) }
            result.error?.let { warnings += AnalysisWarning(it, engineId) }
            progress(engineId, "اكتمل ${engineId.name}")
        }
        val cancelled = isCancelled()
        if (cancelled) warnings += AnalysisWarning("أُلغي التحليل؛ تم الاحتفاظ بنتائج المحركات المكتملة")
        val applicable = listOf(EngineId.APK, EngineId.CRYPTO, EngineId.API, EngineId.SECRETS, EngineId.STORAGE)
        applicable.filter { candidate -> results.none { it.engine == candidate } }.forEach { skipped ->
            val reason = if (cancelled && skipped in plan) "أُلغي قبل تشغيل المحرك" else "غير ملائم لنوع المصدر"
            results += EngineExecutionResult(skipped, EngineExecutionStatus.SKIPPED, error = reason)
            completed++; progress(skipped, "${skipped.name} تم تخطيه")
        }
        val unavailableReason = "لا يوجد backend حي موصول ومتحقق في هذا التطبيق"
        results += EngineExecutionResult(EngineId.NETWORK, EngineExecutionStatus.UNAVAILABLE, error = unavailableReason)
        completed++; progress(EngineId.NETWORK, "Network غير متاح")
        results += EngineExecutionResult(EngineId.FRIDA, EngineExecutionStatus.UNAVAILABLE, error = unavailableReason)
        completed++; progress(EngineId.FRIDA, "Frida غير متاح")
        // Avoid flatMap + distinctBy temporary collections on DEX-heavy reports.
        val evidence = ArrayList<Evidence>()
        val evidenceIds = HashSet<String>()
        results.forEach { result ->
            result.evidence.forEach { item ->
                if (evidenceIds.add(item.id)) evidence += item
            }
        }
        val findings = ArrayList<Finding>()
        val seenFindingIds = HashSet<String>()
        results.forEach { result ->
            result.findings.forEach { finding ->
                val valid = finding.evidenceIds.all { it in evidenceIds }
                if (!valid) warnings += AnalysisWarning("Finding ${finding.ruleId} references missing evidence and was excluded", finding.engine)
                else if (seenFindingIds.add(finding.id)) findings += finding
            }
        }
        val session = AnalysisSession(sourceName = sourceName, sourceSha256 = sourceHash, startedAt = started, findings = findings, evidence = evidence, warnings = warnings.map { it.message })
        val saved = runCatching { repository.save(session) }.getOrElse { warnings += AnalysisWarning("تعذر حفظ التقرير: ${it.message}", EngineId.EVIDENCE); false }
        if (!saved && warnings.none { it.engine == EngineId.EVIDENCE }) warnings += AnalysisWarning("تعذر تأكيد حفظ التقرير", EngineId.EVIDENCE)
        results += EngineExecutionResult(EngineId.EVIDENCE, if (saved) EngineExecutionStatus.EXECUTED else EngineExecutionStatus.FAILED, error = if (saved) null else "EvidenceRepository save failed")
        completed++; progress(EngineId.EVIDENCE, if (saved) "تم حفظ التقرير" else "فشل حفظ التقرير")
        onProgress(AnalysisProgress(completed, total, null, if (cancelled) "أُلغي التحليل" else "اكتمل التحليل"))
        return UnifiedAnalysisReport(session.copy(warnings = warnings.map { it.message }), results, warnings, cancelled, saved)
    }

    private fun isApkArchive(file: File): Boolean = runCatching {
        ZipFile(file).use { zip -> zip.getEntry("AndroidManifest.xml") != null }
    }.getOrDefault(false)

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream -> val buffer = ByteArray(8192); while (true) { val count = stream.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
