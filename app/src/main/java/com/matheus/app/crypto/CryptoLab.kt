package com.matheus.app.crypto

import com.matheus.app.core.*
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.ZipFile

data class CryptoReport(val sha256: String, val evidence: List<Evidence>, val findings: List<Finding>, val warnings: List<String>)

class CryptoLab : AnalysisEngine<File, CryptoReport> {
    override val id = EngineId.CRYPTO
    override fun analyze(input: File): Result<CryptoReport> = runCatching {
        require(input.isFile) { "ملف التحليل غير موجود" }
        val hash = digest(input); val evidence = mutableListOf(Evidence(engine = id, kind = EvidenceKind.FILE_HASH, source = input.name, value = hash, confidence = Confidence.CONFIRMED)); val findings = mutableListOf<Finding>(); val warnings = mutableListOf<String>()
        ZipFile(input).use { zip -> zip.entries().asSequence().filter { it.name.matches(Regex("classes(\\d*)\\.dex")) }.forEach { entry ->
            val text = zip.getInputStream(entry).use { it.readNBytes(16 * 1024 * 1024).toString(StandardCharsets.ISO_8859_1) }
            val rules = listOf("MD5" to Regex("(?i)(MessageDigest|md5)"), "SHA1" to Regex("(?i)(sha-?1)"), "ECB" to Regex("(?i)(aes|cipher)/ecb"), "DES" to Regex("(?i)(des|3des|desede)"), "KEYSTORE" to Regex("(?i)androidkeystore|keygenerator"))
            rules.forEach { (name, pattern) -> if (pattern.containsMatchIn(text)) { val e = Evidence(engine = id, kind = EvidenceKind.CRYPTO_REFERENCE, source = entry.name, value = name, confidence = Confidence.INFERRED); evidence += e; findings += Finding(engine = id, ruleId = "CRYPTO_$name", title = "مؤشر استخدام $name", description = "عُثر على مرجع نصي؛ هذا مؤشر وليس إثباتًا لسلوك وقت التشغيل.", severity = if (name in setOf("MD5", "SHA1", "ECB", "DES")) Severity.MEDIUM else Severity.INFO, confidence = Confidence.INFERRED, evidenceIds = listOf(e.id), remediation = "تحقق من الاستخدام الفعلي ومسار البيانات في تطبيق اختبار مصرح.") } }
        } }
        CryptoReport(hash, evidence, findings, warnings)
    }
    private fun digest(file: File): String { val d = MessageDigest.getInstance("SHA-256"); file.inputStream().use { i -> val b=ByteArray(8192); while (true) { val n=i.read(b); if(n<0) break; d.update(b,0,n) } }; return d.digest().joinToString("") { "%02x".format(it) } }
}
