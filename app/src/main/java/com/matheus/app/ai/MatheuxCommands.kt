package com.matheus.app.ai

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64

/** أوامر محلية حقيقية تُنفَّذ داخل التطبيق دون مزود خارجي. */
sealed interface MatheuxCommand {
    data object Help : MatheuxCommand
    data object ApkSummary : MatheuxCommand
    data object ApiScan : MatheuxCommand
    data object SecretScan : MatheuxCommand
    data object CryptoScan : MatheuxCommand
    data object FridaStatus : MatheuxCommand
    data object EvidenceList : MatheuxCommand
    data object ReportSummary : MatheuxCommand
    data class Decode(val kind: String, val input: String) : MatheuxCommand
    data class Encode(val kind: String, val input: String) : MatheuxCommand
    data class Hash(val algorithm: String, val input: String) : MatheuxCommand
    data class WebsiteScan(val url: String) : MatheuxCommand
    data class EvidenceSearch(val query: String) : MatheuxCommand
}

object MatheuxCommandParser {
    private val urlRegex = Regex("""https://[^\s]+""")

    /** يعيد null إذا لم يكن النص أمراً معروفاً فيذهب لمزود AI. */
    fun parse(raw: String): MatheuxCommand? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()
        val body = text.removePrefix("/").trim()
        val bodyLower = body.lowercase()

        // فك/ترميز/هاش مع وسيط
        Regex("""(?i)^(base64|b64|hex|url|jwt)\s+(decode|فك|فك تشفير)\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)
            .find(body)?.let { return MatheuxCommand.Decode(it.groupValues[1].lowercase(), it.groupValues[3].trim()) }
        Regex("""(?i)^(فك|decode)\s+(base64|b64|hex|url|jwt)\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)
            .find(body)?.let { return MatheuxCommand.Decode(it.groupValues[2].lowercase(), it.groupValues[3].trim()) }
        Regex("""(?i)^(base64|b64|hex|url)\s+(encode|ترميز|شفّر|شفر)\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)
            .find(body)?.let { return MatheuxCommand.Encode(it.groupValues[1].lowercase(), it.groupValues[3].trim()) }
        Regex("""(?i)^(ترميز|encode|شفّر|شفر)\s+(base64|b64|hex|url)\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)
            .find(body)?.let { return MatheuxCommand.Encode(it.groupValues[2].lowercase(), it.groupValues[3].trim()) }
        Regex("""(?i)^(sha-?256|sha-?1|md5|هاش)\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)
            .find(body)?.let {
                val algo = it.groupValues[1].lowercase().replace("-", "").let { a -> if (a == "هاش") "sha256" else a }
                return MatheuxCommand.Hash(algo, it.groupValues[2].trim())
            }

        // فحص موقع: أي رابط https مع كلمة فحص/استخراج أو أمر صريح
        urlRegex.find(text)?.let { match ->
            if (listOf("افحص", "فحص", "استخرج", "scan", "check", "api", "موقع", "website", "site").any(lower::contains) || text.startsWith("/")) {
                return MatheuxCommand.WebsiteScan(match.value.trimEnd('.', '،', ')'))
            }
        }

        fun has(vararg words: String) = words.any { lower.contains(it) }
        return when {
            bodyLower in setOf("help", "مساعدة", "الأوامر", "اوامر", "commands") || has("ما هي الأوامر", "قائمة الأوامر") -> MatheuxCommand.Help
            has("حالة فريدا", "حالة frida", "frida status", "افحص فريدا") -> MatheuxCommand.FridaStatus
            has("استخرج api", "استخراج api", "واجهات api", "api scan", "افحص api", "نقاط api", "endpoints") -> MatheuxCommand.ApiScan
            has("ابحث عن الأسرار", "بحث الأسرار", "فحص الأسرار", "secret scan", "ابحث عن اسرار", "مفاتيح مخفية") -> MatheuxCommand.SecretScan
            has("فحص التشفير", "مؤشرات التشفير", "crypto scan", "افحص التشفير") -> MatheuxCommand.CryptoScan
            has("الأدلة", "الادلة", "evidence", "اعرض الأدلة") && !has("ابحث") -> MatheuxCommand.EvidenceList
            has("ملخص التقرير", "التقرير", "report", "النتائج", "الملخص") -> MatheuxCommand.ReportSummary
            has("افحص التطبيق", "فحص apk", "ملخص apk", "معلومات التطبيق", "apk summary", "افحص apk", "حلل التطبيق") -> MatheuxCommand.ApkSummary
            lower.startsWith("ابحث عن ") || lower.startsWith("search ") ->
                MatheuxCommand.EvidenceSearch(text.substringAfter(' ').trim().removePrefix("عن ").trim())
            else -> null
        }
    }

    val helpText: String = """
        الأوامر التي أنفّذها بنفسي داخل التطبيق:
        • افحص التطبيق / ملخص APK — ملخص آخر تحليل
        • استخرج API — إعادة فحص واجهات API في APK المختار
        • ابحث عن الأسرار — فحص مرشحات الأسرار
        • فحص التشفير — مؤشرات Crypto في DEX
        • افحص موقع https://example.com — جلب الصفحة واستخراج روابط API منها
        • حالة فريدا — حالة محرك Frida الحقيقية
        • الأدلة / ملخص التقرير — أدلة ونتائج الجلسة
        • ابحث عن <كلمة> — بحث في الأدلة
        • فك base64 <نص> | فك hex <نص> | فك url <نص> | فك jwt <رمز>
        • ترميز base64 <نص> | ترميز hex <نص> | ترميز url <نص>
        • sha256 <نص> | md5 <نص>
        أي سؤال آخر يذهب لمزود AI المهيأ مع سياق آخر تحليل.
    """.trimIndent()
}

/** أدوات نصية حقيقية: ترميز وفك وهاش وتفكيك JWT (دون تحقق توقيع). */
object MatheuxTextTools {
    fun decode(kind: String, input: String): Result<String> = runCatching {
        when (kind) {
            "base64", "b64" -> {
                val cleaned = input.replace(Regex("\\s"), "")
                val padded = cleaned + "=".repeat((4 - cleaned.length % 4) % 4)
                val bytes = runCatching { Base64.getDecoder().decode(padded) }
                    .getOrElse { Base64.getUrlDecoder().decode(padded) }
                bytes.toString(Charsets.UTF_8)
            }
            "hex" -> {
                val cleaned = input.replace(Regex("[\\s:,-]"), "").removePrefix("0x")
                require(cleaned.length % 2 == 0 && cleaned.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) { "نص hex غير صالح" }
                ByteArray(cleaned.length / 2) { cleaned.substring(it * 2, it * 2 + 2).toInt(16).toByte() }.toString(Charsets.UTF_8)
            }
            "url" -> URLDecoder.decode(input, "UTF-8")
            "jwt" -> decodeJwt(input)
            else -> error("نوع فك غير مدعوم: $kind")
        }
    }

    fun encode(kind: String, input: String): Result<String> = runCatching {
        when (kind) {
            "base64", "b64" -> Base64.getEncoder().encodeToString(input.toByteArray(Charsets.UTF_8))
            "hex" -> input.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
            "url" -> URLEncoder.encode(input, "UTF-8")
            else -> error("نوع ترميز غير مدعوم: $kind")
        }
    }

    fun hash(algorithm: String, input: String): Result<String> = runCatching {
        val name = when (algorithm) { "sha256" -> "SHA-256"; "sha1" -> "SHA-1"; "md5" -> "MD5"; else -> error("خوارزمية غير مدعومة") }
        MessageDigest.getInstance(name).digest(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun decodeJwt(token: String): String {
        val parts = token.trim().split('.')
        require(parts.size == 3) { "JWT يجب أن يتكون من 3 أجزاء" }
        fun part(index: Int): String {
            val segment = parts[index]
            val padded = segment + "=".repeat((4 - segment.length % 4) % 4)
            return Base64.getUrlDecoder().decode(padded).toString(Charsets.UTF_8)
        }
        return "Header:\n${part(0)}\n\nPayload:\n${part(1)}\n\nالتوقيع موجود (${parts[2].length} حرفاً) — لم يتم التحقق منه."
    }

    /** استخراج روابط مرشحة لواجهات API من نص صفحة. */
    fun extractApiLinks(text: String, baseHost: String): List<String> {
        val pattern = Regex("""https://[^\s"'<>\\]+|/(?:api|v\d+|graphql|rest)/[^\s"'<>\\]*""")
        return pattern.findAll(text).map { it.value.trimEnd('.', ',', ';', ')', ']') }
            .map { if (it.startsWith("/")) "https://$baseHost$it" else it }
            .distinct().take(60).toList()
    }
}

/** إخفاء مفتاح للعرض: لا يظهر كاملاً أبداً. */
fun maskApiKey(value: String?): String = when {
    value.isNullOrBlank() -> "غير محفوظ"
    value.length <= 8 -> "محفوظ ••••"
    else -> "محفوظ ••••${value.takeLast(4)}"
}
