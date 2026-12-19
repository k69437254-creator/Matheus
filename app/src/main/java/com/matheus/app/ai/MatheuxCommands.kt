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
    /** شرح آخر نتيجة: يُنفَّذ كنقاش مع المزود حول آخر رسالة أداة/مساعد. */
    data object ExplainLast : MatheuxCommand
    data class InjectHook(val className: String, val methodName: String) : MatheuxCommand
    data object SignApk : MatheuxCommand
    data object DecryptApk : MatheuxCommand
    data class ExplainFunctions(val classQuery: String) : MatheuxCommand
    data class ReplaceText(val from: String, val to: String) : MatheuxCommand
    data object SecurityToolsCatalog : MatheuxCommand
    data object TranslateApp : MatheuxCommand
    data object ShowMemory : MatheuxCommand
    data object ClearMemory : MatheuxCommand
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

        // أوامر وكيل تنفيذية
        Regex("""(?i)^(احقن|inject|hook)\s+(?:التطبيق\s+)?(?:في\s+)?([\w.$]+)[.#](\w+)\s*$""").find(body)?.let {
            return MatheuxCommand.InjectHook(it.groupValues[2], it.groupValues[3])
        }
        Regex("""^(?:استبدل|replace)\s+(.+?)\s+(?:بـ|ب|with)\s+(.+)$""").find(body)?.let {
            return MatheuxCommand.ReplaceText(it.groupValues[1].trim().trim('"'), it.groupValues[2].trim().trim('"'))
        }
        if (bodyLower in setOf("وقّع التطبيق","وقع التطبيق","وقّع apk","وقع apk","sign apk","ابنِ ووقّع","ابن ووقع")) return MatheuxCommand.SignApk
        if (bodyLower in setOf("فك تشفير التطبيق","فك تشفير الملف","حلل التشفير","decrypt apk","decrypt file")) return MatheuxCommand.DecryptApk
        Regex("""^(?:اشرح دوال|اشرح كلاس|explain functions?|explain class)\s+(.+)$""").find(body)?.let {
            return MatheuxCommand.ExplainFunctions(it.groupValues[1].trim())
        }
        if (bodyLower in setOf("اشرح الدوال","اشرح دوال التطبيق")) return MatheuxCommand.ExplainFunctions("")
        // شرح آخر نتيجة
        if (bodyLower in setOf("اشرح لي", "اشرحهن", "اشرحها", "اشرحه", "اشرح هذا", "اشرح ذلك", "اشرح النتيجة", "explain", "explain this", "ماذا يعني هذا", "ما معنى هذا")) {
            return MatheuxCommand.ExplainLast
        }
        // فحص موقع: أمر تنفيذي صريح فقط، مجرد ذكر رابط في نقاش لا ينفّذ
        urlRegex.find(text)?.let { match ->
            val explicit = text.startsWith("/") || listOf("افحص موقع", "فحص موقع", "افحص الرابط", "استخرج api من", "scan ", "check site", "افحص ").any { lower.startsWith(it) }
            if (explicit) return MatheuxCommand.WebsiteScan(match.value.trimEnd('.', '،', ')'))
        }
        // أوامر تنفيذية صريحة قصيرة فقط؛ أي نقاش/سؤال أطول يذهب للمزود
        val exact: Map<String, MatheuxCommand> = mapOf(
            "مساعدة" to MatheuxCommand.Help, "help" to MatheuxCommand.Help, "الأوامر" to MatheuxCommand.Help, "commands" to MatheuxCommand.Help,
            "افحص التطبيق" to MatheuxCommand.ApkSummary, "فحص apk" to MatheuxCommand.ApkSummary, "ملخص apk" to MatheuxCommand.ApkSummary,
            "معلومات التطبيق" to MatheuxCommand.ApkSummary, "حلل التطبيق" to MatheuxCommand.ApkSummary, "apk summary" to MatheuxCommand.ApkSummary,
            "استخرج api" to MatheuxCommand.ApiScan, "استخراج api" to MatheuxCommand.ApiScan, "افحص api" to MatheuxCommand.ApiScan,
            "واجهات api" to MatheuxCommand.ApiScan, "api scan" to MatheuxCommand.ApiScan, "endpoints" to MatheuxCommand.ApiScan,
            "ابحث عن الأسرار" to MatheuxCommand.SecretScan, "ابحث عن اسرار" to MatheuxCommand.SecretScan,
            "فحص الأسرار" to MatheuxCommand.SecretScan, "بحث الأسرار" to MatheuxCommand.SecretScan, "secret scan" to MatheuxCommand.SecretScan,
            "فحص التشفير" to MatheuxCommand.CryptoScan, "افحص التشفير" to MatheuxCommand.CryptoScan,
            "مؤشرات التشفير" to MatheuxCommand.CryptoScan, "crypto scan" to MatheuxCommand.CryptoScan,
            "حالة فريدا" to MatheuxCommand.FridaStatus, "حالة frida" to MatheuxCommand.FridaStatus,
            "افحص فريدا" to MatheuxCommand.FridaStatus, "frida status" to MatheuxCommand.FridaStatus,
            "الأدلة" to MatheuxCommand.EvidenceList, "الادلة" to MatheuxCommand.EvidenceList,
            "اعرض الأدلة" to MatheuxCommand.EvidenceList, "evidence" to MatheuxCommand.EvidenceList,
            "ملخص التقرير" to MatheuxCommand.ReportSummary, "التقرير" to MatheuxCommand.ReportSummary,
            "الملخص" to MatheuxCommand.ReportSummary, "report" to MatheuxCommand.ReportSummary
        )
        exact[bodyLower.trimEnd('.', '!', '؟', '?')]?.let { return it }
        if (bodyLower in setOf("أدوات الأمن", "ادوات الامن", "أدوات الأمن السيبراني", "security tools", "الأدوات الأمنية")) return MatheuxCommand.SecurityToolsCatalog
        if (bodyLower in setOf("ترجم التطبيق", "ترجمة التطبيق", "ترجم apk", "translate app", "translate apk")) return MatheuxCommand.TranslateApp
        if (bodyLower in setOf("ذاكرتك", "اعرض الذاكرة", "ماذا تتذكر عني", "show memory")) return MatheuxCommand.ShowMemory
        if (bodyLower in setOf("امسح الذاكرة", "احذف الذاكرة", "clear memory")) return MatheuxCommand.ClearMemory
        if (lower.startsWith("ابحث في الأدلة عن ") || lower.startsWith("search evidence ")) {
            return MatheuxCommand.EvidenceSearch(text.substringAfterLast("عن ").trim().ifBlank { text.substringAfter("search evidence ").trim() })
        }
        return null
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
        • ابحث في الأدلة عن <كلمة> — بحث في الأدلة
        • اشرح لي — شرح آخر نتيجة ونقاشها
        • فك base64 <نص> | فك hex <نص> | فك url <نص> | فك jwt <رمز>
        • ترميز base64 <نص> | ترميز hex <نص> | ترميز url <نص>
        • sha256 <نص> | md5 <نص>
        • احقن com.example.Main.onCreate — توليد وتشغيل Hook فريدا على الدالة
        • وقّع التطبيق — إعادة بناء وتوقيع APK الحالي بمفتاح التطبيق
        • استبدل <نص> بـ <نص> — تعديل نص داخل APK وإعادة بنائه وتوقيعه
        • فك تشفير التطبيق — تحليل تشفير وحمايات وسلاسل مشفرة وفكها
        • اشرح الدوال / اشرح دوال <كلاس> — شرح دوال DEX وفوائدها
        • أدوات الأمن — 10 أدوات أمن سيبراني تعليمية مصرّحة مع شرحها وحدودها
        • ترجم التطبيق — استخراج نصوص APK وترجمتها وإعادة بنائه وتوقيعه بمفتاح مصرّح
        • احقن تطبيق <الاسم> — أسألك عن الهدف بالضبط ثم أنفّذ ضمن نطاق مصرّح
        • ذاكرتك / امسح الذاكرة — ذاكرة تفضيلاتك المحلية والتحكم بها
        • أرفق صورة أو ملفاً من أيقونة المشبك وسأقرأه (OCR للصور) وأربطه بالبحث والحقن
        • ابحث في الإنترنت عن <موضوع> — بحث ويب حقيقي بمصادر
        • افتح https://example.com — فتح صفحة وقراءة نصها وروابطها
        • نزّل https://example.com/file.zip — تنزيل إلى مساحة التطبيق مع SHA-256
        • افحص موقع https://example.com — ترويسات/TLS/كوكيز/CORS واستخراج API
        • ورشة الوكلاء: ناقش كل النماذج أو @tag لوكيل محدد (@claude، @groq…) مع ردود وتفاعلات
        • أين أجد <شيئاً>؟ — أدلّك من كتالوج التطبيق على الشاشة والمسار بالضبط
        أي رسالة أخرى نقاش حر مع مزود AI المختار من الإعدادات، مع سياق التحليل والأدلة وسجل المحادثة.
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

/** عرض سر مكتشف بقيمته الكاملة كما وُجدت مع نوعه ومصدره (فحص المستخدم لتطبيقاته). */
fun formatSecretFull(label: String, provider: String, classification: String, confidence: String, source: String, line: Int, rawValue: String): String =
    "• $label • $provider • $classification [$confidence]\n  القيمة: $rawValue\n  المصدر: $source:$line"
