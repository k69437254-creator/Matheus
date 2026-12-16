package com.matheus.app

import com.matheus.app.io.StreamCompat

import java.io.File
import java.util.zip.ZipFile

/** Local, heuristic APK indicators. This is triage, not a malware verdict. */
internal object StaticIndicators {
    data class Result(
        val urls: List<String>,
        val domains: List<String>,
        val findings: List<String>,
        val riskScore: Int,
        val truncated: Boolean = false,
        val warnings: List<String> = emptyList()
    )

    private const val MAX_DEX_ENTRIES = 128
    private const val MAX_BYTES_PER_DEX = 32 * 1024 * 1024
    private const val MAX_TOTAL_DEX_BYTES = 512 * 1024 * 1024

    private val urlPattern = Regex("https?://[^\\s\\u0000\\\"'<>]+", RegexOption.IGNORE_CASE)
    private val domainPattern = Regex("(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+(?:com|net|org|io|co|app|dev|info|biz|xyz|top|ru|cn|ir|iq)")
    private val sensitivePermissions = mapOf(
        "android.permission.READ_SMS" to "يطلب قراءة الرسائل النصية",
        "android.permission.RECEIVE_SMS" to "يطلب استقبال الرسائل النصية",
        "android.permission.READ_CALL_LOG" to "يطلب قراءة سجل المكالمات",
        "android.permission.RECORD_AUDIO" to "يطلب تسجيل الصوت",
        "android.permission.CAMERA" to "يطلب الوصول إلى الكاميرا",
        "android.permission.ACCESS_FINE_LOCATION" to "يطلب الموقع الدقيق",
        "android.permission.REQUEST_INSTALL_PACKAGES" to "يطلب تثبيت حزم أخرى",
        "android.permission.SYSTEM_ALERT_WINDOW" to "يطلب الظهور فوق التطبيقات"
    )

    fun inspect(apk: File, permissions: List<String>): Result {
        val urls = linkedSetOf<String>()
        val domains = linkedSetOf<String>()
        val warnings = mutableListOf<String>()
        var truncated = false
        var dexEntriesScanned = 0
        var totalDexBytes = 0
        ZipFile(apk).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.name.matches(Regex("classes(\\d*)\\.dex"))) continue
                if (dexEntriesScanned >= MAX_DEX_ENTRIES) {
                    truncated = true
                    warnings += "تم بلوغ حد ملفات DEX ($MAX_DEX_ENTRIES)"
                    break
                }
                val remaining = MAX_TOTAL_DEX_BYTES - totalDexBytes
                if (remaining <= 0) {
                    truncated = true
                    warnings += "تم بلوغ حد القراءة الإجمالي لملفات DEX ($MAX_TOTAL_DEX_BYTES بايت)"
                    break
                }
                dexEntriesScanned++
                val readLimit = minOf(MAX_BYTES_PER_DEX, remaining)
                val readBytes = zip.getInputStream(entry).use { StreamCompat.readUpTo(it, readLimit + 1) }
                val bytes = if (readBytes.size > readLimit) readBytes.copyOf(readLimit) else readBytes
                totalDexBytes += bytes.size
                if (readBytes.size > readLimit) {
                    truncated = true
                    warnings += "${entry.name}: اقتُطع الفحص عند $readLimit بايت"
                }
                val text = bytes.toString(Charsets.ISO_8859_1)
                urlPattern.findAll(text).take(500).forEach { urls.add(it.value.trimEnd('.', ',', ';', ')', ']')) }
                domainPattern.findAll(text).take(1000).forEach { domains.add(it.value.lowercase()) }
            }
        }
        val findings = mutableListOf<String>()
        var score = 0
        sensitivePermissions.forEach { (permission, label) ->
            if (permission in permissions) {
                findings += label
                score += if (permission in setOf("android.permission.READ_SMS", "android.permission.RECEIVE_SMS", "android.permission.READ_CALL_LOG", "android.permission.REQUEST_INSTALL_PACKAGES")) 18 else 8
            }
        }
        if (urls.any { it.startsWith("http://", true) }) {
            findings += "عُثر على روابط HTTP غير مشفرة ضمن سلاسل DEX"
            score += 12
        }
        if (urls.size > 30) {
            findings += "عدد كبير من عناوين URL داخل ملفات DEX (${urls.size})"
            score += 8
        }
        if (findings.isEmpty()) findings += "لم تُكتشف مؤشرات عالية الأولوية ضمن قواعد الفحص الحالية"
        return Result(urls.take(100).toList(), domains.take(100).toList(), findings, score.coerceAtMost(100), truncated, warnings.distinct())
    }
}
