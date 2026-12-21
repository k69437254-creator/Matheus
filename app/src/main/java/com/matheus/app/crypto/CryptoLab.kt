package com.matheus.app.crypto

import com.matheus.app.io.StreamCompat

import com.matheus.app.core.*
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

 data class CryptoReport(val sha256: String, val evidence: List<Evidence>, val findings: List<Finding>, val warnings: List<String>)

/** Static DEX string triage only; references are not proof of runtime use. */
class CryptoLab(
    private val maxBytesPerDex: Int = 16 * 1024 * 1024,
    private val maxTotalDexBytes: Int = 128 * 1024 * 1024,
    private val maxDexEntries: Int = 64
) : AnalysisEngine<File, CryptoReport> {
    override val id = EngineId.CRYPTO

    init { require(maxBytesPerDex in 1 until Int.MAX_VALUE); require(maxTotalDexBytes in 1 until Int.MAX_VALUE); require(maxDexEntries in 1..10_000) }

    override fun analyze(input: File): Result<CryptoReport> = runCatching {
        require(input.isFile) { "ملف التحليل غير موجود" }
        val hash = digest(input)
        val evidence = mutableListOf(Evidence(engine = id, kind = EvidenceKind.FILE_HASH, source = input.name, value = hash, confidence = Confidence.CONFIRMED))
        val findings = mutableListOf<Finding>()
        val warnings = mutableListOf<String>()
        ZipFile(input).use { zip ->
            val dexEntries = zip.entries().asSequence().filter { it.name.matches(Regex("classes(\\d*)\\.dex")) }.take(maxDexEntries + 1).toList()
            if (dexEntries.size > maxDexEntries) warnings += "تم بلوغ حد ملفات DEX ($maxDexEntries)؛ لم تُفحص بقية الملفات"
            var totalRead = 0
            dexEntries.take(maxDexEntries).forEach { entry ->
                if (totalRead >= maxTotalDexBytes) { warnings += "تم بلوغ الحد الإجمالي لقراءة DEX ($maxTotalDexBytes بايت)"; return@forEach }
                val readLimit = minOf(maxBytesPerDex, maxTotalDexBytes - totalRead)
                val bytes = zip.getInputStream(entry).use { StreamCompat.readUpTo(it, readLimit + 1) }
                val scannedBytes = minOf(bytes.size, readLimit)
                totalRead += scannedBytes
                if (bytes.size > readLimit) warnings += "${entry.name}: تم الاقتصار على أول $readLimit بايت"
                val text = bytes.copyOf(scannedBytes).toString(Charsets.ISO_8859_1)
                val rules = listOf(
                    Rule("MD5", Regex("(?i)(?:\\bMD5\\b|MessageDigest\\s*\\.\\s*getInstance\\s*\\(\\s*[\\\"']MD5[\\\"'])"), Severity.MEDIUM),
                    Rule("SHA1", Regex("(?i)(?:\\bSHA-?1\\b|MessageDigest\\s*\\.\\s*getInstance\\s*\\(\\s*[\\\"']SHA-?1[\\\"'])"), Severity.MEDIUM),
                    Rule("SHA256", Regex("(?i)(?:\\bSHA-?256\\b|MessageDigest\\s*\\.\\s*getInstance\\s*\\(\\s*[\\\"']SHA-?256[\\\"'])"), Severity.INFO),
                    Rule("ECB", Regex("(?i)\\bAES\\s*/\\s*ECB(?:\\s*/|\\b)"), Severity.MEDIUM),
                    Rule("AES_GCM", Regex("(?i)\\bAES\\s*/\\s*GCM(?:\\s*/|\\b)"), Severity.INFO),
                    Rule("DES", Regex("(?i)(?:\\bDESede\\b|\\b3DES\\b|\\bDES\\s*/\\s*(?:ECB|CBC|CFB|OFB|CTR)\\b|Cipher\\s*\\.\\s*getInstance\\s*\\(\\s*[\\\"']DES[\\\"'])"), Severity.MEDIUM),
                    Rule("KEYSTORE", Regex("(?i)\\b(?:AndroidKeyStore|KeyGenerator)\\b"), Severity.INFO)
                )
                rules.forEach { rule ->
                    if (rule.pattern.containsMatchIn(text)) {
                        val e = Evidence(engine = id, kind = EvidenceKind.CRYPTO_REFERENCE, source = entry.name, value = rule.id, confidence = Confidence.INFERRED, details = mapOf("rule" to rule.id, "scope" to "DEX string scan; runtime behavior unverified"))
                        evidence += e
                        findings += Finding(engine = id, ruleId = "CRYPTO_${rule.id}", title = "مؤشر تشفيري: ${rule.id}", description = when (rule.id) {
                            "KEYSTORE" -> "عُثر على مرجع Keystore؛ وجوده وحده لا يثبت أماناً أو ضعفاً تشفيرياً."
                            else -> "عُثر على مرجع نصي محدد في ${entry.name}؛ لا يثبت هذا الاستخدام الفعلي وقت التشغيل."
                        }, severity = rule.severity, confidence = Confidence.INFERRED, evidenceIds = listOf(e.id), remediation = if (rule.id == "KEYSTORE") null else "تحقق من مسار البيانات والسياق في تطبيق اختبار مصرح.")
                    }
                }
            }
        }
        CryptoReport(hash, evidence, findings, warnings)
    }

    private data class Rule(val id: String, val pattern: Regex, val severity: Severity)
    private fun digest(file: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { i -> val b = ByteArray(8192); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
}
