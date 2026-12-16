package com.matheus.app

import com.matheus.app.api.ApiReport
import com.matheus.app.apk.ApkInventory
import com.matheus.app.core.EngineExecutionResult
import com.matheus.app.core.EngineExecutionStatus
import com.matheus.app.core.EngineId
import com.matheus.app.core.UnifiedAnalysisReport
import com.matheus.app.crypto.CryptoReport
import com.matheus.app.secrets.SecretScanReport

/** Safe UI projection of engine results; an absent or mismatched payload never aborts the report. */
data class EngineDisplayResult(
    val engine: EngineId,
    val status: EngineExecutionStatus,
    val message: String,
    val payload: Any? = null,
    val warning: String? = null
)

object AnalysisPresentation {
    fun engines(report: UnifiedAnalysisReport): List<EngineDisplayResult> = report.engines.map(::engine)

    fun engine(result: EngineExecutionResult): EngineDisplayResult {
        val expectedPayload: Any? = if (result.status == EngineExecutionStatus.EXECUTED) when (result.engine) {
            EngineId.APK -> result.payload as? ApkInventory
            EngineId.CRYPTO -> result.payload as? CryptoReport
            EngineId.API -> result.payload as? ApiReport
            EngineId.SECRETS -> result.payload as? SecretScanReport
            else -> null
        } else {
            null
        }
        val expectsPayload = result.engine in setOf(EngineId.APK, EngineId.CRYPTO, EngineId.API, EngineId.SECRETS)
        val missingPayloadWarning = if (result.status == EngineExecutionStatus.EXECUTED && expectsPayload && expectedPayload == null) {
            "أُعلن تنفيذ المحرك لكن حمولة التقرير غير موجودة أو من نوع غير متوقع؛ لم تُعرض نتائج افتراضية."
        } else null
        val message = when (result.status) {
            EngineExecutionStatus.EXECUTED -> when (expectedPayload) {
                is ApkInventory -> "اكتمل الفحص • ${expectedPayload.dexEntries.size} DEX • ${expectedPayload.nativeLibraries.size} مكتبات أصلية • ${expectedPayload.resources.size} موارد"
                is CryptoReport -> "اكتمل الفحص • ${expectedPayload.findings.size} مؤشرات • ${expectedPayload.evidence.size} أدلة"
                is ApiReport -> "اكتمل الفحص • واجهات API المحتملة: ${expectedPayload.endpoints.size} • المضيفون: ${expectedPayload.hosts.size}"
                is SecretScanReport -> "اكتمل الفحص • مرشحات حساسة: ${expectedPayload.candidates.size} • ملفات: ${expectedPayload.scannedFiles}"
                else -> when (result.engine) {
                    EngineId.EVIDENCE -> "تم حفظ التقرير"
                    else -> missingPayloadWarning ?: "اكتمل التنفيذ"
                }
            }
            EngineExecutionStatus.FAILED -> result.error ?: "فشل المحرك دون تفاصيل إضافية"
            EngineExecutionStatus.SKIPPED -> result.error ?: "تم تخطي المحرك"
            EngineExecutionStatus.UNAVAILABLE -> result.error ?: "Backend غير متاح"
        }
        return EngineDisplayResult(result.engine, result.status, message, expectedPayload, missingPayloadWarning)
    }
}
