package com.matheus.app.security

import com.matheus.app.api.ApiDiscovery
import com.matheus.app.apk.AdvancedApkInspector
import com.matheus.app.crypto.DecodeToolkit
import com.matheus.app.secrets.SecretDiscovery
import com.matheus.app.webapi.WebsiteInspector
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ln

/**
 * Ten authorized, local-first security analysis tools.
 *
 * These functions deliberately reuse the existing engines instead of
 * duplicating them: [DecodeToolkit] for hashing/JWT/encodings,
 * [ApiDiscovery] and [WebsiteInspector.extractEndpoints] for link
 * extraction, [SecretDiscovery] for secret candidates (always masked here),
 * [AdvancedApkInspector.ElfHeader] to cross-check ELF headers, and
 * [WebsiteInspector.WebsiteReport] / [WebsiteInspector.TlsInfo] as inputs
 * for the header and TLS evaluators. Nothing here performs network I/O:
 * callers fetch (with authorization) and pass the data in.
 */
data class SecurityTool(
    val id: String,
    val titleAr: String,
    val descriptionAr: String,
    val limitsAr: String,
    val requiresAuthorization: Boolean
)

/** Uniform result of every tool in [SecurityTools]. */
data class ToolResult(
    val toolId: String,
    val title: String,
    val findings: List<String>,
    val evidence: List<String>,
    /** Arabic confidence label: مؤكدة / مرجحة / محتملة / غير معروفة. */
    val confidence: String,
    val remediation: String
) {
    fun render(): String = buildString {
        appendLine("الأداة: $title ($toolId)")
        appendLine("الثقة: $confidence")
        appendLine("النتائج (${findings.size}):")
        if (findings.isEmpty()) appendLine("- لا نتائج")
        findings.forEach { appendLine("- $it") }
        appendLine("الأدلة (${evidence.size}):")
        if (evidence.isEmpty()) appendLine("- لا أدلة")
        evidence.forEach { appendLine("- $it") }
        appendLine("المعالجة المقترحة: $remediation")
    }.trimEnd()
}

object SecurityTools {

    const val CONFIRMED = "مؤكدة"
    const val LIKELY = "مرجحة"
    const val POSSIBLE = "محتملة"
    const val UNKNOWN = "غير معروفة"

    private const val MAX_TEXT_CHARS = 2 * 1024 * 1024
    private const val MAX_EVIDENCE = 200

    fun catalog(): List<SecurityTool> = listOf(
        SecurityTool(
            "manifest-permissions", "تحليل أذونات ومكونات Manifest",
            "تصنيف الأذونات الخطرة والمكونات المصدّرة بلا حماية من قوائم أو نص AndroidManifest.",
            "تحليل ثابت للنص/القوائم المدخلة فقط؛ لا يثبت الاستخدام الفعلي وقت التشغيل.",
            requiresAuthorization = true
        ),
        SecurityTool(
            "fingerprints", "بصمات ملف/نص",
            "حساب SHA-256 وSHA-512 وMD5 (للتوافق فقط) لنص أو بايتات أو ملف محلي.",
            "MD5 مكسور تشفيرياً ويُعرض للتوافق مع الأنظمة القديمة فقط، لا للأمان.",
            requiresAuthorization = false
        ),
        SecurityTool(
            "jwt-decode", "فك JWT وفحص بنيته",
            "فك ترويسة وحمولة JWT وفحص الخوارزمية والانتهاء والمطالبات الحساسة.",
            "فك بنيوي فقط: لا تحقق من التوقيع ولا تزوير؛ الثقة بالمطالبات تتطلب مفتاح المُصدِر.",
            requiresAuthorization = true
        ),
        SecurityTool(
            "link-extraction", "استخراج وتصنيف الروابط وAPI",
            "استخراج روابط HTTP/WebSocket/GraphQL من نص أو HTML أو JS وتصنيفها مع تنقيح الأسرار في الاستعلام.",
            "استخراج ثابت من النص المدخل؛ لا يثبت أن الرابط مستخدم أو متاح فعلياً.",
            requiresAuthorization = true
        ),
        SecurityTool(
            "security-headers", "تحليل ترويسات الأمان والكوكيز وCORS",
            "تقييم HSTS وCSP وX-Content-Type-Options والتأطير والكوكيز وCORS من خريطة ترويسات.",
            "يعتمد على الترويسات المدخلة (مثلاً من WebsiteInspector)؛ لا يجلب شيئاً من الشبكة.",
            requiresAuthorization = true
        ),
        SecurityTool(
            "tls-evaluation", "تقييم شهادة TLS",
            "فحص انتهاء الشهادة ومطابقة المضيف (SAN/CN) والخوارزميات وحجم المفتاح والبروتوكول.",
            "تقييم للبيانات المدخلة فقط؛ لا يتحقق من سلسلة الثقة أو الإلغاء (CRL/OCSP).",
            requiresAuthorization = true
        ),
        SecurityTool(
            "dns-records", "تحليل سجلات DNS",
            "تحليل سجلات نصية (A/AAAA/CNAME/MX/TXT/NS/CAA) وفحص SPF وDMARC واستخراج المضيفين.",
            "يحلّل السجلات المدخلة نصياً؛ الاستعلام الشبكي الفعلي مسؤولية الواجهة وبإذن.",
            requiresAuthorization = true
        ),
        SecurityTool(
            "har-inventory", "جرد HAR/API",
            "تحليل ملف HAR: الطرق والمضيفون والمسارات والحالات وترويسات المصادقة منقّحة.",
            "لا تُعرض قيم Authorization/Cookie أو أسرار الاستعلام؛ الجرد وصفي لا اختبار اختراق.",
            requiresAuthorization = true
        ),
        SecurityTool(
            "elf-abi", "قراءة ترويسة ELF وABI",
            "تحديد فئة ELF (32/64) والترتيب البايتي والمعمارية وABI المتوقع من ترويسة ByteArray.",
            "يقرأ الترويسة فقط؛ لا يفكك الشيفرة ولا يتحقق من بقية بنية الملف.",
            requiresAuthorization = false
        ),
        SecurityTool(
            "encoding-entropy-secrets", "ترميز وEntropy ومرشحات سر منقّحة",
            "كشف الترميز وحساب Entropy وبصمة النص وكشف مرشحات الأسرار دون عرض قيمها كاملة.",
            "مرشحات نمطية قد تكون إيجابيات كاذبة؛ القيم مقنّعة دائماً في هذه الأداة.",
            requiresAuthorization = true
        )
    )

    // ------------------------------------------------------------------ 1
    data class ComponentInput(
        val name: String,
        val type: String,
        val exported: Boolean? = null,
        val permission: String? = null,
        val hasIntentFilter: Boolean = false
    )

    private val DANGEROUS_PERMISSIONS: Map<String, String> = linkedMapOf(
        "android.permission.READ_SMS" to "قراءة الرسائل النصية",
        "android.permission.SEND_SMS" to "إرسال رسائل نصية قد يكلّف المستخدم",
        "android.permission.RECEIVE_SMS" to "اعتراض الرسائل الواردة (ومنها رموز OTP)",
        "android.permission.READ_CONTACTS" to "قراءة جهات الاتصال",
        "android.permission.WRITE_CONTACTS" to "تعديل جهات الاتصال",
        "android.permission.ACCESS_FINE_LOCATION" to "موقع دقيق",
        "android.permission.ACCESS_BACKGROUND_LOCATION" to "موقع دقيق في الخلفية",
        "android.permission.RECORD_AUDIO" to "تسجيل الصوت",
        "android.permission.CAMERA" to "الكاميرا",
        "android.permission.READ_CALL_LOG" to "سجل المكالمات",
        "android.permission.CALL_PHONE" to "إجراء مكالمات",
        "android.permission.READ_EXTERNAL_STORAGE" to "قراءة التخزين الخارجي",
        "android.permission.WRITE_EXTERNAL_STORAGE" to "الكتابة في التخزين الخارجي",
        "android.permission.MANAGE_EXTERNAL_STORAGE" to "وصول شامل للملفات",
        "android.permission.SYSTEM_ALERT_WINDOW" to "رسم نوافذ فوق التطبيقات الأخرى",
        "android.permission.REQUEST_INSTALL_PACKAGES" to "طلب تثبيت حزم أخرى",
        "android.permission.BIND_ACCESSIBILITY_SERVICE" to "خدمة إمكانية وصول (مراقبة/تحكم واسع)",
        "android.permission.QUERY_ALL_PACKAGES" to "استعلام كل الحزم المثبتة",
        "android.permission.BODY_SENSORS" to "حساسات الجسم/الصحة",
        "android.permission.READ_PHONE_STATE" to "حالة الهاتف ومعرّفاته",
        "android.permission.GET_ACCOUNTS" to "قائمة الحسابات على الجهاز",
        "android.permission.BLUETOOTH_CONNECT" to "الاتصال بأجهزة بلوتوث مقترنة"
    )

    /**
     * Analyze permissions/components given as lists, optionally merged with
     * those parsed from [manifestText] (source-form AndroidManifest.xml).
     */
    fun analyzeManifest(
        permissions: List<String> = emptyList(),
        components: List<ComponentInput> = emptyList(),
        manifestText: String? = null
    ): ToolResult {
        val allPermissions = LinkedHashSet(permissions.map { it.trim() }.filter { it.isNotEmpty() })
        val allComponents = components.toMutableList()
        if (!manifestText.isNullOrBlank()) {
            val parsed = parseManifestText(manifestText.take(MAX_TEXT_CHARS))
            allPermissions += parsed.first
            allComponents += parsed.second
        }
        val findings = mutableListOf<String>()
        val evidence = mutableListOf<String>()
        val dangerous = allPermissions.filter { it in DANGEROUS_PERMISSIONS }
        dangerous.forEach {
            findings += "إذن خطر: $it — ${DANGEROUS_PERMISSIONS[it]}"
            evidence += "uses-permission: $it"
        }
        val other = allPermissions - dangerous.toSet()
        if (other.isNotEmpty()) evidence += "أذونات أخرى (${other.size}): ${other.take(30).joinToString()}"
        if (allPermissions.isEmpty()) findings += "لم تُدخل أي أذونات للتحليل"

        var exportedUnprotected = 0
        var exportedInferred = 0
        allComponents.forEach { c ->
            // Pre-Android-12 semantics: an intent-filter without explicit
            // android:exported implies exported=true.
            val effectiveExported = c.exported ?: if (c.hasIntentFilter) true else false
            if (effectiveExported && c.permission.isNullOrBlank()) {
                exportedUnprotected++
                if (c.exported == null) exportedInferred++
                findings += "مكوّن مصدّر بلا إذن حماية: ${c.type} ${c.name}" +
                    if (c.exported == null) " (تصدير مستنتج من intent-filter دون exported صريح)" else ""
                evidence += "${c.type}: ${c.name}; exported=${c.exported ?: "unspecified"}; permission=${c.permission ?: "none"}; intentFilter=${c.hasIntentFilter}"
            } else if (effectiveExported) {
                evidence += "مكوّن مصدّر محمي بإذن: ${c.type} ${c.name} (${c.permission})"
            }
        }
        if (allComponents.isNotEmpty() && exportedUnprotected == 0) {
            findings += "لا مكونات مصدّرة بلا حماية بين ${allComponents.size} مكوّناً مدخلاً"
        }
        val special = dangerous.filter {
            it.endsWith("SYSTEM_ALERT_WINDOW") || it.endsWith("BIND_ACCESSIBILITY_SERVICE") ||
                it.endsWith("REQUEST_INSTALL_PACKAGES") || it.endsWith("MANAGE_EXTERNAL_STORAGE")
        }
        if (special.isNotEmpty()) findings += "أذونات خاصة عالية الحساسية تتطلب تبريراً صريحاً: ${special.joinToString()}"
        return ToolResult(
            toolId = "manifest-permissions",
            title = "تحليل أذونات ومكونات Manifest",
            findings = findings,
            evidence = evidence.take(MAX_EVIDENCE),
            confidence = if (exportedInferred > 0 && dangerous.isEmpty()) LIKELY else CONFIRMED,
            remediation = "قلّص الأذونات الخطرة إلى الحد الأدنى مع تبرير لكل إذن، واجعل exported=false افتراضياً أو احمِ المكونات المصدّرة بإذن مستوى توقيع (signature)."
        )
    }

    /** Parse source-form manifest XML text into (permissions, components). */
    fun parseManifestText(text: String): Pair<List<String>, List<ComponentInput>> {
        val permissions = Regex("""<uses-permission(?:-sdk-\d+|-sdk-m)?\b[^>]*android:name\s*=\s*"([^"]+)"""")
            .findAll(text).map { it.groupValues[1] }.distinct().toList()
        val components = mutableListOf<ComponentInput>()
        val tagRegex = Regex("""<(activity|activity-alias|service|receiver|provider)\b([^>]*?)(/?)>""", RegexOption.DOT_MATCHES_ALL)
        for (match in tagRegex.findAll(text)) {
            val attrs = match.groupValues[2]
            fun attr(name: String): String? =
                Regex("""android:$name\s*=\s*"([^"]*)"""").find(attrs)?.groupValues?.get(1)
            val name = attr("name") ?: continue
            val selfClosing = match.groupValues[3] == "/"
            val hasIntentFilter = if (selfClosing) false else {
                val close = text.indexOf("</${match.groupValues[1]}>", match.range.last)
                val block = if (close > match.range.last) text.substring(match.range.last, close) else ""
                block.contains("<intent-filter")
            }
            components += ComponentInput(
                name = name,
                type = match.groupValues[1],
                exported = attr("exported")?.let { it.equals("true", true) },
                permission = attr("permission"),
                hasIntentFilter = hasIntentFilter
            )
        }
        return permissions to components
    }

    // ------------------------------------------------------------------ 2
    fun fingerprintText(text: String): ToolResult {
        if (text.isEmpty()) return emptyInput("fingerprints", "بصمات ملف/نص", "النص فارغ")
        val sha256 = DecodeToolkit.hash(text, "SHA-256").getOrElse { return failure("fingerprints", "بصمات ملف/نص", it) }
        val sha512 = DecodeToolkit.hash(text, "SHA-512").getOrThrow()
        val md5 = DecodeToolkit.hash(text, "MD5").getOrThrow()
        return fingerprintResult("نص (${text.toByteArray(Charsets.UTF_8).size} بايت UTF-8)", sha256, sha512, md5)
    }

    fun fingerprintBytes(bytes: ByteArray, label: String = "بيانات"): ToolResult {
        if (bytes.isEmpty()) return emptyInput("fingerprints", "بصمات ملف/نص", "البيانات فارغة")
        return fingerprintResult(
            "$label (${bytes.size} بايت)",
            digestHex("SHA-256", bytes), digestHex("SHA-512", bytes), digestHex("MD5", bytes)
        )
    }

    /** Streaming file fingerprints; the file is never loaded whole. */
    fun fingerprintFile(file: File): ToolResult {
        if (!file.isFile || !file.canRead()) {
            return emptyInput("fingerprints", "بصمات ملف/نص", "الملف غير موجود أو غير قابل للقراءة: ${file.path}")
        }
        val digests = listOf("SHA-256", "SHA-512", "MD5").map { MessageDigest.getInstance(it) }
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digests.forEach { it.update(buffer, 0, n) }
            }
        }
        val hex = digests.map { d -> d.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) } }
        return fingerprintResult("${file.name} (${file.length()} بايت)", hex[0], hex[1], hex[2])
    }

    private fun fingerprintResult(label: String, sha256: String, sha512: String, md5: String): ToolResult =
        ToolResult(
            toolId = "fingerprints",
            title = "بصمات ملف/نص",
            findings = listOf(
                "بصمات $label محسوبة محلياً",
                "تحذير: MD5 مكسور تشفيرياً (تصادمات عملية) ويُعرض للتوافق مع الأنظمة القديمة فقط؛ اعتمد SHA-256 أو SHA-512 للتحقق من السلامة"
            ),
            evidence = listOf("SHA-256: $sha256", "SHA-512: $sha512", "MD5 (توافق فقط): $md5"),
            confidence = CONFIRMED,
            remediation = "قارن SHA-256 عبر قناة موثوقة منفصلة؛ لا تستخدم MD5 لأي قرار أمني."
        )

    private fun digestHex(algorithm: String, bytes: ByteArray): String =
        MessageDigest.getInstance(algorithm).digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    // ------------------------------------------------------------------ 3
    /**
     * Structural JWT decode via [DecodeToolkit.decodeJwt]. The signature is
     * NOT verified and nothing is forged or re-signed.
     */
    fun analyzeJwt(token: String, nowEpochSeconds: Long = System.currentTimeMillis() / 1000): ToolResult {
        val trimmed = token.trim()
        val parts = trimmed.split('.')
        val findings = mutableListOf<String>()
        val evidence = mutableListOf<String>()
        if (parts.size == 3 && parts[2].isEmpty()) {
            findings += "توقيع فارغ: رمز بلا توقيع (نمط alg=none) — لا تقبله أي خدمة"
        }
        val jwt = DecodeToolkit.decodeJwt(trimmed).getOrElse { e ->
            return ToolResult(
                "jwt-decode", "فك JWT وفحص بنيته",
                findings + "تعذر فك JWT بنيوياً: ${e.message}",
                evidence, CONFIRMED,
                "تأكد أن الرمز JWT كامل من ثلاثة أجزاء Base64URL؛ لا تثق بأي مطالبات قبل التحقق من التوقيع بمفتاح المُصدِر."
            )
        }
        findings += "فُكّت الترويسة والحمولة بنيوياً فقط — لم يُتحقق من التوقيع، فالمطالبات غير موثوقة بعد"
        val alg = jwt.algorithm
        when {
            alg == null -> findings += "لا خوارزمية (alg) في الترويسة"
            alg.equals("none", true) -> findings += "alg=none: رمز غير موقّع فعلياً — خطر قبول تزوير إن قبلته الخدمة"
            alg.startsWith("HS", true) -> findings += "خوارزمية متماثلة $alg: سر التوقيع يجب ألا يغادر الخادم أبداً"
            else -> findings += "خوارزمية التوقيع المعلنة: $alg"
        }
        evidence += "header: ${jwt.headerJson}"
        evidence += "payload: ${redactSensitiveJsonValues(jwt.payloadJson)}"
        evidence += "signature: ${mask(jwt.signatureBase64Url)} (لم يُتحقق منه)"
        val exp = jwt.expiresAtEpochSeconds
        when {
            exp == null -> findings += "لا مطالبة انتهاء (exp): الرمز قد لا ينتهي أبداً"
            exp <= nowEpochSeconds -> findings += "الرمز منتهٍ: exp=$exp قبل الآن ($nowEpochSeconds)"
            exp - nowEpochSeconds > 30L * 24 * 3600 -> findings += "عمر طويل: ينتهي بعد أكثر من 30 يوماً (exp=$exp)"
            else -> findings += "الرمز ساري بنيوياً حتى exp=$exp (يبقى التحقق من التوقيع واجباً)"
        }
        Regex(""""nbf"\s*:\s*(\d+)""").find(jwt.payloadJson)?.groupValues?.get(1)?.toLongOrNull()?.let { nbf ->
            if (nbf > nowEpochSeconds) findings += "الرمز غير سارٍ بعد: nbf=$nbf في المستقبل"
        }
        val sensitiveKeys = listOf("password", "passwd", "secret", "api_key", "apikey", "private_key", "ssn", "credit_card")
        sensitiveKeys.filter { Regex(""""$it"\s*:""", RegexOption.IGNORE_CASE).containsMatchIn(jwt.payloadJson) }
            .forEach { findings += "مطالبة حساسة داخل الحمولة: $it (القيمة منقّحة في الأدلة) — JWT قابل للقراءة من أي حامل" }
        if (!jwt.payloadJson.contains("\"iss\"")) findings += "لا مطالبة مُصدِر (iss)"
        if (!jwt.payloadJson.contains("\"aud\"")) findings += "لا مطالبة جمهور (aud)"
        return ToolResult(
            "jwt-decode", "فك JWT وفحص بنيته", findings, evidence.take(MAX_EVIDENCE), CONFIRMED,
            "تحقق دائماً من التوقيع وalg المسموحة وexp/iss/aud في الخادم بمفتاح المُصدِر؛ لا تضع أسراراً في الحمولة واجعل العمر قصيراً."
        )
    }

    private fun redactSensitiveJsonValues(json: String): String =
        Regex("""(?i)("(?:password|passwd|secret|api_key|apikey|private_key|ssn|credit_card|token)"\s*:\s*)"[^"]*"""")
            .replace(json) { it.groupValues[1] + "\"***\"" }

    // ------------------------------------------------------------------ 4
    /**
     * Extract and classify links/API endpoints from text/HTML/JS, reusing
     * [ApiDiscovery.extractFromText] (and through it
     * [WebsiteInspector.extractEndpoints] when [baseUrl] is given).
     */
    fun extractLinks(text: String, baseUrl: String = "", source: String = "نص مدخل"): ToolResult {
        if (text.isBlank()) return emptyInput("link-extraction", "استخراج وتصنيف الروابط وAPI", "النص فارغ")
        val report = ApiDiscovery().extractFromText(source, text.take(MAX_TEXT_CHARS), baseUrl)
        val classified = report.endpoints.map { it.value to classifyLink(it.value) }
        val findings = mutableListOf<String>()
        val evidence = mutableListOf<String>()
        classified.groupBy { it.second }.toSortedMap().forEach { (kind, list) ->
            findings += "$kind: ${list.size} رابطاً"
            list.take(40).forEach { evidence += "[$kind] ${redactUrlSecrets(it.first)}" }
        }
        val cleartext = classified.count { it.first.startsWith("http://", true) }
        if (cleartext > 0) findings += "روابط HTTP غير مشفرة: $cleartext"
        val hosts = report.hosts
        if (hosts.isNotEmpty()) evidence += "المضيفون (${hosts.size}): ${hosts.take(30).joinToString()}"
        if (classified.isEmpty()) findings += "لم يُعثر على روابط أو نقاط API في النص المدخل"
        if (report.truncated) findings += "اقتُطعت النتائج عند حد الاستخراج"
        findings += report.warnings
        return ToolResult(
            "link-extraction", "استخراج وتصنيف الروابط وAPI", findings,
            evidence.take(MAX_EVIDENCE), POSSIBLE,
            "راجع نقاط API والمصادقة المكتشفة ضمن نطاقك المصرّح فقط؛ انقل أي HTTP إلى HTTPS وأزل الأسرار من معاملات الاستعلام."
        )
    }

    private fun classifyLink(url: String): String {
        val lower = url.lowercase(Locale.ROOT)
        val path = runCatching { URI(url).path ?: "" }.getOrDefault("").lowercase(Locale.ROOT)
        return when {
            lower.startsWith("ws://") || lower.startsWith("wss://") -> "WebSocket"
            path.contains("graphql") -> "GraphQL"
            Regex("""/(auth|login|oauth|token|session|password)""").containsMatchIn(path) -> "مصادقة"
            path.contains("/api/") || path.endsWith("/api") || Regex("""/v\d+/""").containsMatchIn(path) -> "API"
            Regex("""\.(js|css|png|jpg|jpeg|gif|svg|woff2?|ico|map)$""").containsMatchIn(path) -> "أصول ثابتة"
            else -> "روابط أخرى"
        }
    }

    internal fun redactUrlSecrets(url: String): String =
        Regex("""(?i)([?&](?:token|access_token|refresh_token|api[_-]?key|key|secret|password|auth|session|sig|signature)=)[^&#]*""")
            .replace(url) { it.groupValues[1] + "***" }

    // ------------------------------------------------------------------ 5
    /**
     * Evaluate security headers / cookies / CORS from a header map, e.g.
     * [WebsiteInspector.WebsiteReport.headers]. Pure and offline.
     */
    fun analyzeHeaders(headers: Map<String, String>, url: String? = null): ToolResult {
        val normalized = LinkedHashMap<String, String>()
        headers.forEach { (k, v) -> normalized[k.trim().lowercase(Locale.ROOT)] = v.trim() }
        val findings = mutableListOf<String>()
        val evidence = mutableListOf<String>()
        url?.let { evidence += "الهدف: ${redactUrlSecrets(it)}" }
        val isHttps = url?.startsWith("https://", true) == true

        fun header(name: String): String? = normalized[name]
        fun present(name: String, label: String): String? {
            val value = header(name)
            if (value == null) findings += "$label مفقودة ($name)"
            else evidence += "$name: ${value.take(300)}"
            return value
        }

        val hsts = header("strict-transport-security")
        when {
            hsts == null -> findings += if (isHttps) "HSTS مفقودة (Strict-Transport-Security)" else "HSTS غير ظاهرة (تُطلب على HTTPS)"
            else -> {
                evidence += "strict-transport-security: ${hsts.take(200)}"
                val maxAge = Regex("""max-age\s*=\s*(\d+)""").find(hsts)?.groupValues?.get(1)?.toLongOrNull()
                if (maxAge == null || maxAge < 15_552_000) findings += "HSTS max-age قصير أو غير مقروء: ${maxAge ?: "?"} (يُنصح بـ 180 يوماً فأكثر)"
                if (!hsts.contains("includeSubDomains", true)) findings += "HSTS بلا includeSubDomains"
            }
        }
        val csp = present("content-security-policy", "سياسة أمان المحتوى CSP")
        if (csp != null) {
            if (csp.contains("'unsafe-inline'", true)) findings += "CSP تسمح بـ 'unsafe-inline'"
            if (csp.contains("'unsafe-eval'", true)) findings += "CSP تسمح بـ 'unsafe-eval'"
            if (Regex("""(?:default-src|script-src)\s+[^;]*\*""").containsMatchIn(csp)) findings += "CSP واسعة بمصدر * للسكربتات/الافتراضي"
            if (!csp.contains("frame-ancestors", true) && header("x-frame-options") == null) {
                findings += "لا frame-ancestors في CSP ولا X-Frame-Options: خطر تأطير (clickjacking)"
            }
        }
        val xcto = present("x-content-type-options", "X-Content-Type-Options")
        if (xcto != null && !xcto.equals("nosniff", true)) findings += "X-Content-Type-Options ليست nosniff: $xcto"
        if (header("x-frame-options") != null) evidence += "x-frame-options: ${header("x-frame-options")}"
        else if (csp?.contains("frame-ancestors", true) != true) findings += "X-Frame-Options مفقودة"
        present("referrer-policy", "Referrer-Policy")
        present("permissions-policy", "Permissions-Policy")
        header("server")?.let { findings += "إفشاء خادم عبر Server: ${it.take(120)}" }
        header("x-powered-by")?.let { findings += "إفشاء تقنية عبر X-Powered-By: ${it.take(120)}" }

        // CORS
        val acao = header("access-control-allow-origin")
        val acac = header("access-control-allow-credentials")
        if (acao != null) {
            evidence += "access-control-allow-origin: $acao"
            acac?.let { evidence += "access-control-allow-credentials: $it" }
            if (acao.trim() == "*") {
                findings += if (acac.equals("true", true)) {
                    "CORS خطرة: Access-Control-Allow-Origin: * مع Allow-Credentials: true"
                } else {
                    "CORS مفتوحة لأي أصل (*): تأكد أنها مقصودة لبيانات عامة فقط"
                }
            }
            if (acao.trim().equals("null", true)) findings += "CORS تسمح بأصل null"
        }

        // Cookies: a map may join several Set-Cookie values with newlines.
        val cookieHeader = header("set-cookie")
        if (cookieHeader != null) {
            val cookies = cookieHeader.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            cookies.forEach { cookie ->
                val name = cookie.substringBefore('=').trim().ifEmpty { "?" }
                val attrs = cookie.lowercase(Locale.ROOT)
                val missing = mutableListOf<String>()
                if (!attrs.contains("secure")) missing += "Secure"
                if (!attrs.contains("httponly")) missing += "HttpOnly"
                if (!attrs.contains("samesite")) missing += "SameSite"
                if (attrs.contains("samesite=none") && !attrs.contains("secure")) missing += "SameSite=None يتطلب Secure"
                evidence += "Set-Cookie: $name=***${cookie.substringAfter(';', "").let { if (it.isEmpty()) "" else ";$it" }.take(200)}"
                if (missing.isNotEmpty()) findings += "كوكي $name ينقصه: ${missing.joinToString()}"
                else findings += "كوكي $name مضبوط (Secure/HttpOnly/SameSite)"
            }
        }
        if (findings.isEmpty()) findings += "لم تُرصد ملاحظات على الترويسات المدخلة"
        return ToolResult(
            "security-headers", "تحليل ترويسات الأمان والكوكيز وCORS", findings,
            evidence.take(MAX_EVIDENCE), CONFIRMED,
            "فعّل HSTS وCSP صارمة وnosniff وحماية التأطير، واضبط الكوكيز Secure+HttpOnly+SameSite، وقيّد CORS بأصول محددة دون * مع بيانات اعتماد."
        )
    }

    /** Convenience overload taking a [WebsiteInspector] report directly. */
    fun analyzeWebsiteHeaders(report: WebsiteInspector.WebsiteReport): ToolResult =
        analyzeHeaders(report.headers, report.finalUrl)

    // ------------------------------------------------------------------ 6
    data class TlsCertificateInput(
        val hostname: String,
        val subject: String? = null,
        val issuer: String? = null,
        val sanDns: List<String> = emptyList(),
        val notBeforeMs: Long? = null,
        val notAfterMs: Long? = null,
        val signatureAlgorithm: String? = null,
        val publicKeyAlgorithm: String? = null,
        val keySizeBits: Int? = null,
        val protocol: String? = null,
        val cipherSuite: String? = null,
        val selfSigned: Boolean? = null
    )

    /** Evaluate caller-supplied certificate data; no network, no chain validation claim. */
    fun evaluateTls(input: TlsCertificateInput, nowMs: Long = System.currentTimeMillis()): ToolResult {
        val findings = mutableListOf<String>()
        val evidence = mutableListOf<String>()
        evidence += "المضيف المطلوب: ${input.hostname}"
        input.subject?.let { evidence += "subject: $it" }
        input.issuer?.let { evidence += "issuer: $it" }
        if (input.sanDns.isNotEmpty()) evidence += "SAN DNS: ${input.sanDns.joinToString()}"
        input.protocol?.let { evidence += "protocol: $it" }
        input.cipherSuite?.let { evidence += "cipherSuite: $it" }

        val names = input.sanDns.ifEmpty {
            listOfNotNull(input.subject?.let { Regex("""CN\s*=\s*([^,/]+)""").find(it)?.groupValues?.get(1)?.trim() })
        }
        when {
            names.isEmpty() -> findings += "لا أسماء SAN ولا CN للتحقق من مطابقة المضيف"
            names.any { hostnameMatches(it, input.hostname) } ->
                findings += "اسم الشهادة يطابق المضيف ${input.hostname}"
            else -> findings += "عدم مطابقة مضيف: الشهادة لـ ${names.joinToString()} وليست لـ ${input.hostname}"
        }
        val notAfter = input.notAfterMs
        when {
            notAfter == null -> findings += "لا تاريخ انتهاء مدخل للشهادة"
            notAfter <= nowMs -> findings += "الشهادة منتهية منذ ${(nowMs - notAfter) / 86_400_000} يوماً"
            notAfter - nowMs < 30L * 86_400_000 -> findings += "الشهادة تنتهي خلال ${(notAfter - nowMs) / 86_400_000} يوماً"
            else -> findings += "الشهادة سارية زمنياً (${(notAfter - nowMs) / 86_400_000} يوماً متبقياً)"
        }
        input.notBeforeMs?.let { nb ->
            if (nb > nowMs) findings += "الشهادة غير سارية بعد (notBefore في المستقبل)"
            if (notAfter != null && notAfter - nb > 825L * 86_400_000) {
                findings += "مدة صلاحية طويلة جداً: ${(notAfter - nb) / 86_400_000} يوماً (الحد الحديث 398 يوماً لشهادات الويب العامة)"
            }
        }
        input.signatureAlgorithm?.let { alg ->
            evidence += "signatureAlgorithm: $alg"
            val upper = alg.uppercase(Locale.ROOT)
            if (upper.contains("MD5") || upper.contains("SHA1") || upper.contains("SHA-1")) {
                findings += "خوارزمية توقيع ضعيفة/مهجورة: $alg"
            }
        }
        val keyAlg = input.publicKeyAlgorithm?.uppercase(Locale.ROOT)
        val bits = input.keySizeBits
        if (keyAlg != null || bits != null) evidence += "publicKey: ${keyAlg ?: "?"} ${bits?.let { "$it بت" } ?: ""}".trim()
        if (bits != null) {
            when {
                keyAlg == "RSA" && bits < 2048 -> findings += "مفتاح RSA قصير: $bits بت (الحد الأدنى 2048)"
                (keyAlg == "EC" || keyAlg == "ECDSA") && bits < 224 -> findings += "مفتاح EC قصير: $bits بت"
                keyAlg == "DSA" -> findings += "مفتاح DSA مهجور لشهادات TLS"
            }
        }
        input.protocol?.let { proto ->
            val upper = proto.uppercase(Locale.ROOT).replace(".", "").replace("_", "").replace(" ", "")
            if (upper in setOf("SSL", "SSL2", "SSL3", "TLS1", "TLS10", "TLS11")) {
                findings += "بروتوكول مهجور: $proto — عطّله واعتمد TLS 1.2 فأعلى"
            }
        }
        input.cipherSuite?.let { cipher ->
            val upper = cipher.uppercase(Locale.ROOT)
            listOf("RC4", "3DES", "DES_CBC", "NULL", "EXPORT", "MD5", "ANON").firstOrNull { upper.contains(it) }?.let {
                findings += "حزمة تشفير ضعيفة ($it): $cipher"
            }
        }
        if (input.selfSigned == true) findings += "شهادة موقعة ذاتياً: مقبولة فقط في بيئة اختبار مصرّحة مع تثبيت صريح"
        findings += "ملاحظة حدّية: لم تُفحص سلسلة الثقة ولا حالة الإلغاء (CRL/OCSP) في هذا التقييم المحلي"
        return ToolResult(
            "tls-evaluation", "تقييم شهادة TLS", findings, evidence.take(MAX_EVIDENCE), CONFIRMED,
            "جدّد الشهادات قبل الانتهاء، وطابق SAN مع المضيف، واعتمد SHA-256 فأعلى ومفتاح RSA≥2048 أو EC≥224 وTLS 1.2+ فقط."
        )
    }

    /** Adapt [WebsiteInspector.TlsInfo] (fetched by the inspector) to the evaluator. */
    fun evaluateTls(hostname: String, tls: WebsiteInspector.TlsInfo, nowMs: Long = System.currentTimeMillis()): ToolResult =
        evaluateTls(
            TlsCertificateInput(
                hostname = hostname,
                subject = tls.subject,
                issuer = tls.issuer,
                notBeforeMs = tls.notBeforeMs,
                notAfterMs = tls.notAfterMs,
                protocol = tls.protocol,
                cipherSuite = tls.cipherSuite
            ),
            nowMs
        ).let { result ->
            if (tls.sha256Fingerprint == null) result
            else result.copy(evidence = result.evidence + "بصمة الشهادة SHA-256: ${tls.sha256Fingerprint}")
        }

    private fun hostnameMatches(pattern: String, hostname: String): Boolean {
        val p = pattern.trim().lowercase(Locale.ROOT)
        val h = hostname.trim().lowercase(Locale.ROOT)
        if (p == h) return true
        if (!p.startsWith("*.")) return false
        val suffix = p.removePrefix("*")
        return h.endsWith(suffix) && h.removeSuffix(suffix).let { it.isNotEmpty() && !it.contains('.') }
    }

    // ------------------------------------------------------------------ 7
    data class DnsRecord(val name: String?, val type: String, val value: String, val ttl: Long? = null)

    private val DNS_TYPES = setOf("A", "AAAA", "CNAME", "MX", "TXT", "NS", "SOA", "PTR", "SRV", "CAA", "DS", "DNSKEY")

    /**
     * Parse textual DNS records (dig-style `name ttl IN TYPE value`, or
     * `TYPE value`) and evaluate them. No DNS queries are issued here.
     */
    fun evaluateDnsRecords(records: List<String>, domain: String? = null): ToolResult {
        val parsed = records.flatMap { line -> line.lines() }
            .mapNotNull { parseDnsLine(it) }
        return evaluateDns(parsed, domain, records.size)
    }

    fun evaluateDns(parsed: List<DnsRecord>, domain: String? = null, rawLines: Int = parsed.size): ToolResult {
        val findings = mutableListOf<String>()
        val evidence = mutableListOf<String>()
        if (parsed.isEmpty()) {
            return ToolResult(
                "dns-records", "تحليل سجلات DNS",
                listOf("لم تُفهم أي سجلات DNS من المدخلات ($rawLines سطراً) — الصيغة المتوقعة: name TTL IN TYPE value أو TYPE value"),
                emptyList(), CONFIRMED,
                "زوّد سجلات نصية من أداة استعلام مصرّحة (dig/host) ثم أعد التقييم."
            )
        }
        parsed.groupBy { it.type }.toSortedMap().forEach { (type, list) ->
            findings += "$type: ${list.size} سجلاً"
            list.take(30).forEach { evidence += "${it.name ?: domain ?: "?"} $type ${maskLongTokens(it.value)}" }
        }
        val hosts = extractHosts(parsed.joinToString("\n") { "${it.name ?: ""} ${it.value}" })
        if (hosts.isNotEmpty()) evidence += "مضيفون مستخرجون (${hosts.size}): ${hosts.take(30).joinToString()}"

        val txtValues = parsed.filter { it.type == "TXT" }.map { it.value.trim('"') }
        val spf = txtValues.firstOrNull { it.startsWith("v=spf1", true) }
        when {
            spf == null -> findings += "لا سجل SPF (v=spf1) بين السجلات المدخلة"
            spf.contains("+all") -> findings += "SPF خطرة: +all تسمح لأي خادم بالإرسال باسم النطاق"
            spf.contains("?all") -> findings += "SPF محايدة (?all): حماية ضعيفة ضد الانتحال"
            spf.contains("~all") -> findings += "SPF بـ ~all (softfail): فكّر في -all بعد التحقق من المرسلين"
            spf.contains("-all") -> findings += "SPF صارمة (-all)"
            else -> findings += "SPF بلا آلية all صريحة"
        }
        val dmarc = txtValues.firstOrNull { it.startsWith("v=DMARC1", true) }
        when {
            dmarc == null -> findings += "لا سجل DMARC (v=DMARC1) بين السجلات المدخلة"
            Regex("""p\s*=\s*none""", RegexOption.IGNORE_CASE).containsMatchIn(dmarc) ->
                findings += "DMARC بوضع المراقبة فقط (p=none): لا يمنع الانتحال"
            Regex("""p\s*=\s*(quarantine|reject)""", RegexOption.IGNORE_CASE).containsMatchIn(dmarc) ->
                findings += "DMARC بسياسة إنفاذ (quarantine/reject)"
            else -> findings += "DMARC بلا سياسة p واضحة"
        }
        if (parsed.none { it.type == "CAA" }) findings += "لا سجل CAA: أي جهة إصدار تستطيع إصدار شهادات للنطاق"
        else findings += "سجل CAA موجود يقيّد جهات إصدار الشهادات"
        parsed.filter { it.type == "CNAME" }.forEach { cname ->
            val target = cname.value.trimEnd('.').lowercase(Locale.ROOT)
            if (domain != null && !target.endsWith(domain.lowercase(Locale.ROOT))) {
                findings += "CNAME خارجي: ${cname.name ?: "?"} ← $target — تحقق أن الهدف ما زال مملوكاً/مصرّحاً (خطر استيلاء على نطاق فرعي إن كان مهجوراً)"
            }
        }
        if (parsed.any { it.type == "MX" } && spf == null) {
            findings += "توجد سجلات MX بلا SPF: بريد النطاق عرضة للانتحال"
        }
        findings += "ملاحظة حدّية: حُلّلت السجلات المدخلة فقط؛ لم تُجرَ استعلامات DNS شبكية"
        return ToolResult(
            "dns-records", "تحليل سجلات DNS", findings, evidence.take(MAX_EVIDENCE), CONFIRMED,
            "انشر SPF بـ -all وDMARC بإنفاذ تدريجي حتى reject وسجل CAA، وراجع CNAME الخارجية المهجورة دورياً."
        )
    }

    private fun parseDnsLine(line: String): DnsRecord? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith(";") || trimmed.startsWith("#")) return null
        val tokens = trimmed.split(Regex("""\s+"""))
        // dig style: name [ttl] [IN] TYPE value...
        val typeIndex = tokens.indexOfFirst { it.uppercase(Locale.ROOT) in DNS_TYPES }
        if (typeIndex < 0) return null
        val type = tokens[typeIndex].uppercase(Locale.ROOT)
        val value = tokens.drop(typeIndex + 1).joinToString(" ").trim()
        if (value.isEmpty()) return null
        val name = if (typeIndex > 0) tokens[0].trimEnd('.') else null
        val ttl = tokens.subList(0, typeIndex).firstNotNullOfOrNull { it.toLongOrNull() }
        return DnsRecord(name, type, value, ttl)
    }

    /** Extract hostnames from free text / record dumps. */
    fun extractHosts(text: String): List<String> =
        Regex("""\b(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+(?:[a-z]{2,24})\b""", RegexOption.IGNORE_CASE)
            .findAll(text.take(MAX_TEXT_CHARS))
            .map { it.value.lowercase(Locale.ROOT).trimEnd('.') }
            .filter { host ->
                // Drop file-name-like and version-like matches.
                val tld = host.substringAfterLast('.')
                tld !in setOf("xml", "json", "txt", "html", "js", "css", "png", "jpg", "so", "dex", "apk", "jar")
            }
            .distinct().sorted().take(500).toList()

    // ------------------------------------------------------------------ 8
    /**
     * Inventory a HAR (HTTP Archive) JSON document. Authorization/Cookie
     * values and secret query parameters are never included in the result.
     */
    fun analyzeHar(harJson: String): ToolResult {
        val root = runCatching { JSONObject(harJson.take(MAX_TEXT_CHARS * 4)) }.getOrElse { e ->
            return ToolResult(
                "har-inventory", "جرد HAR/API",
                listOf("HAR غير صالح كـ JSON: ${e.message}"), emptyList(), CONFIRMED,
                "صدّر HAR من أدوات المتصفح/الوكيل ضمن جلسة مصرّحة ثم أعد التحليل."
            )
        }
        val entries = root.optJSONObject("log")?.optJSONArray("entries")
            ?: return ToolResult(
                "har-inventory", "جرد HAR/API",
                listOf("لا log.entries في مستند HAR"), emptyList(), CONFIRMED,
                "تأكد أن الملف HAR كامل (log.entries) وليس مقتطفاً."
            )
        val methods = linkedMapOf<String, Int>()
        val hosts = linkedMapOf<String, Int>()
        val paths = linkedSetOf<String>()
        val statuses = linkedMapOf<String, Int>()
        val authHeaders = linkedSetOf<String>()
        var cleartext = 0
        var serverErrors = 0
        var secretQueryParams = 0
        val evidence = mutableListOf<String>()
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            val request = entry.optJSONObject("request") ?: continue
            val method = request.optString("method", "?").uppercase(Locale.ROOT)
            val url = request.optString("url", "")
            val status = entry.optJSONObject("response")?.optInt("status", 0) ?: 0
            methods[method] = (methods[method] ?: 0) + 1
            statuses[status.toString()] = (statuses[status.toString()] ?: 0) + 1
            if (status >= 500) serverErrors++
            if (url.startsWith("http://", true)) cleartext++
            val uri = runCatching { URI(url) }.getOrNull()
            uri?.host?.lowercase(Locale.ROOT)?.let { hosts[it] = (hosts[it] ?: 0) + 1 }
            uri?.path?.takeIf { it.isNotEmpty() }?.let { paths += it }
            if (Regex("""(?i)[?&](?:token|access_token|api[_-]?key|secret|password|auth)=""").containsMatchIn(url)) {
                secretQueryParams++
            }
            val reqHeaders = request.optJSONArray("headers")
            if (reqHeaders != null) {
                for (j in 0 until reqHeaders.length()) {
                    val h = reqHeaders.optJSONObject(j) ?: continue
                    val name = h.optString("name", "").lowercase(Locale.ROOT)
                    if (name == "authorization" || name == "cookie" || name == "x-api-key" || name == "proxy-authorization") {
                        val scheme = h.optString("value", "").substringBefore(' ').take(16)
                        authHeaders += if (name == "authorization" && scheme.isNotEmpty() && scheme.length < 16) {
                            "$name ($scheme ***)"
                        } else {
                            "$name (***)"
                        }
                    }
                }
            }
            if (evidence.size < 50) {
                evidence += "$method ${redactUrlSecrets(url).take(220)} → $status"
            }
        }
        val findings = mutableListOf<String>()
        findings += "إدخالات HAR: ${entries.length()}؛ طرق: ${methods.entries.joinToString { "${it.key}=${it.value}" }}"
        findings += "مضيفون (${hosts.size}): ${hosts.entries.sortedByDescending { it.value }.take(15).joinToString { "${it.key}=${it.value}" }}"
        findings += "مسارات فريدة: ${paths.size}؛ حالات: ${statuses.entries.joinToString { "${it.key}=${it.value}" }}"
        if (authHeaders.isNotEmpty()) findings += "ترويسات مصادقة حاضرة (منقّحة): ${authHeaders.joinToString()}"
        if (cleartext > 0) findings += "طلبات HTTP غير مشفرة: $cleartext"
        if (secretQueryParams > 0) findings += "طلبات تحمل أسراراً في معاملات الاستعلام: $secretQueryParams (القيم منقّحة)"
        if (serverErrors > 0) findings += "استجابات خطأ خادم 5xx: $serverErrors"
        val apiPaths = paths.count { it.contains("/api/", true) || it.contains("graphql", true) }
        if (apiPaths > 0) findings += "مسارات API/GraphQL محتملة: $apiPaths من ${paths.size}"
        return ToolResult(
            "har-inventory", "جرد HAR/API", findings, evidence.take(MAX_EVIDENCE), CONFIRMED,
            "عامل HAR كبيانات حساسة (قد يحمل جلسات)، وانقل الأسرار من الاستعلام إلى ترويسات، وكل الحركة إلى HTTPS."
        )
    }

    // ------------------------------------------------------------------ 9
    private val ELF_MACHINES: Map<Int, Pair<String, String?>> = mapOf(
        3 to ("x86 (i386)" to "x86"),
        8 to ("MIPS" to "mips"),
        20 to ("PowerPC" to null),
        21 to ("PowerPC64" to null),
        22 to ("IBM S/390" to null),
        40 to ("ARM" to "armeabi-v7a"),
        42 to ("SuperH" to null),
        50 to ("IA-64" to null),
        62 to ("x86-64" to "x86_64"),
        75 to ("VAX" to null),
        88 to ("Renesas H8/300" to null),
        164 to ("Qualcomm DSP6 (Hexagon)" to null),
        165 to ("ARC" to null),
        183 to ("AArch64" to "arm64-v8a"),
        188 to ("Tilera TILEpro" to null),
        191 to ("ARCv2" to null),
        195 to ("ARCv2 (EM_ARCV2)" to null),
        243 to ("RISC-V" to "riscv64")
    )

    /**
     * Parse an ELF header from [bytes]. Cross-checked against
     * [AdvancedApkInspector.ElfHeader]. [path] (e.g. lib/arm64-v8a/libx.so)
     * enables an ABI-directory mismatch check.
     */
    fun analyzeElf(bytes: ByteArray, path: String? = null): ToolResult {
        val findings = mutableListOf<String>()
        val evidence = mutableListOf<String>()
        path?.let { evidence += "المسار: $it" }
        val isElfMagic = bytes.size >= 4 &&
            bytes[0].toInt() and 0xff == 0x7f && bytes[1].toInt() == 'E'.code &&
            bytes[2].toInt() == 'L'.code && bytes[3].toInt() == 'F'.code
        if (!isElfMagic) {
            findings += "ليست ترويسة ELF: البايتات الأولى ${bytes.take(8).joinToString(" ") { "%02x".format(it.toInt() and 0xff) }}"
            return ToolResult(
                "elf-abi", "قراءة ترويسة ELF وABI", findings, evidence, CONFIRMED,
                "تحقق أن الملف مكتبة Native أصلية وليس نصاً/أرشيفاً متنكراً بامتداد .so."
            )
        }
        if (bytes.size < 20) {
            findings += "ترويسة ELF مبتورة: ${bytes.size} بايت فقط (الحد الأدنى لقراءة e_machine هو 20)"
            return ToolResult("elf-abi", "قراءة ترويسة ELF وABI", findings, evidence, CONFIRMED,
                "أعد استخراج المكتبة كاملة ثم أعد الفحص.")
        }
        val elfClass = bytes[4].toInt() and 0xff
        val dataEncoding = bytes[5].toInt() and 0xff
        val version = bytes[6].toInt() and 0xff
        val osAbi = bytes[7].toInt() and 0xff
        val littleEndian = dataEncoding == 1
        fun u16(offset: Int): Int {
            val a = bytes[offset].toInt() and 0xff
            val b = bytes[offset + 1].toInt() and 0xff
            return if (littleEndian) a or (b shl 8) else (a shl 8) or b
        }
        val type = u16(16)
        val machine = u16(18)
        val crossCheck = AdvancedApkInspector.ElfHeader.parse(bytes)
        val classLabel = when (elfClass) {
            1 -> "ELF32"; 2 -> "ELF64"; else -> "فئة غير معروفة ($elfClass)"
        }
        val endianLabel = when (dataEncoding) {
            1 -> "little-endian"; 2 -> "big-endian"; else -> "ترتيب بايتي غير معروف ($dataEncoding)"
        }
        val typeLabel = when (type) {
            0 -> "ET_NONE"; 1 -> "ET_REL (قابل لإعادة التموضع)"; 2 -> "ET_EXEC (تنفيذي)"
            3 -> "ET_DYN (مكتبة مشتركة/PIE)"; 4 -> "ET_CORE"; else -> "نوع $type"
        }
        val (machineLabel, abi) = ELF_MACHINES[machine] ?: ("معمارية غير معروفة" to null)
        findings += "$classLabel، $endianLabel، $typeLabel"
        findings += "المعمارية: $machineLabel (e_machine=$machine)" + (abi?.let { " — ABI أندرويد المتوقع: $it" } ?: "")
        if (version != 1) findings += "إصدار ELF غير قياسي: EI_VERSION=$version"
        if (elfClass !in 1..2 || dataEncoding !in 1..2) findings += "قيم EI_CLASS/EI_DATA غير صالحة — الترويسة مشوهة أو مصنوعة"
        if (crossCheck == null) findings += "فحص AdvancedApkInspector.ElfHeader لم يقبل الترويسة (تحقق متقاطع)"
        else evidence += "تحقق متقاطع AdvancedApkInspector: class=${crossCheck.elfClass}, machine=${crossCheck.machine}"
        evidence += "EI_OSABI=$osAbi؛ الحجم المدخل ${bytes.size} بايت"
        val dirAbi = path?.split('/')?.let { parts ->
            val libIndex = parts.indexOf("lib")
            if (libIndex >= 0) parts.getOrNull(libIndex + 1) else null
        }
        if (dirAbi != null && abi != null) {
            val compatible = dirAbi == abi || (dirAbi.startsWith("armeabi") && abi.startsWith("armeabi"))
            if (compatible) findings += "مجلد ABI ($dirAbi) متوافق مع المعمارية"
            else findings += "عدم توافق ABI: المجلد $dirAbi لكن المعمارية $machineLabel تتوقع $abi — قد يفشل التحميل على الجهاز"
        }
        if (type == 2) findings += "ملف تنفيذي ET_EXEC وليس مكتبة مشتركة: غير معتاد داخل APK"
        return ToolResult(
            "elf-abi", "قراءة ترويسة ELF وABI", findings, evidence.take(MAX_EVIDENCE), CONFIRMED,
            "طابق مجلد lib/<abi> مع معمارية كل .so، وفضّل مكتبات 64-بت (arm64-v8a/x86_64) للأجهزة الحديثة."
        )
    }

    // ----------------------------------------------------------------- 10
    /**
     * Encoding detection + Shannon entropy + masked secret candidates.
     * Reuses [DecodeToolkit] and [SecretDiscovery.scanText]; candidate
     * values are NEVER included in full in this tool's result.
     */
    fun analyzeEncodingEntropySecrets(text: String, source: String = "نص مدخل"): ToolResult {
        if (text.isEmpty()) return emptyInput("encoding-entropy-secrets", "ترميز وEntropy ومرشحات سر منقّحة", "النص فارغ")
        val bounded = text.take(MAX_TEXT_CHARS)
        val findings = mutableListOf<String>()
        val evidence = mutableListOf<String>()
        val encoding = DecodeToolkit.detect(bounded.trim())
        findings += "الترميز المكتشف: $encoding"
        val entropy = shannonEntropy(bounded.toByteArray(Charsets.UTF_8))
        findings += "Entropy شانون للنص: ${"%.3f".format(Locale.ROOT, entropy)} بت/بايت (الأقصى 8)"
        when {
            entropy >= 7.5 -> findings += "Entropy عالية جداً: بيانات مضغوطة/مشفرة أو عشوائية غالباً"
            entropy >= 6.0 -> findings += "Entropy مرتفعة: قد يحتوي النص رموزاً/مفاتيح مرمزة"
            entropy < 3.5 -> findings += "Entropy منخفضة: نص طبيعي/متكرر غالباً"
        }
        DecodeToolkit.hash(bounded, "SHA-256").getOrNull()?.let { evidence += "SHA-256 للنص: $it" }

        val report = SecretDiscovery().scanText(source, bounded)
        if (report.candidates.isEmpty()) {
            findings += "لا مرشحات سر نمطية في النص"
        } else {
            findings += "مرشحات سر نمطية: ${report.candidates.size} (القيم مقنّعة؛ راجع SecretDiscovery محلياً عند الحاجة المصرّحة)"
            report.candidates.take(50).forEach { c ->
                evidence += "${c.label} [${c.source}:${c.line}] (${c.confidence}) قيمة مقنّعة: ${mask(c.rawValue)} بصمة: ${c.fingerprint}"
            }
        }
        // High-entropy standalone tokens not already covered by a detector.
        val knownMasked = report.candidates.map { it.rawValue }.toSet()
        val tokenRegex = Regex("""[A-Za-z0-9+/=_-]{24,}""")
        val highEntropyTokens = tokenRegex.findAll(bounded)
            .map { it.value }
            .filter { it !in knownMasked && shannonEntropy(it.toByteArray(Charsets.UTF_8)) >= 4.2 }
            .distinct().take(20).toList()
        if (highEntropyTokens.isNotEmpty()) {
            findings += "رموز عالية Entropy غير مصنفة: ${highEntropyTokens.size} (مقنّعة في الأدلة)"
            highEntropyTokens.forEach { token ->
                evidence += "رمز عالي Entropy مقنّع: ${mask(token)} (طول ${token.length}، entropy ${"%.2f".format(Locale.ROOT, shannonEntropy(token.toByteArray(Charsets.UTF_8)))})"
            }
        }
        if (encoding != DecodeToolkit.Encoding.PLAIN_TEXT && encoding != DecodeToolkit.Encoding.UNKNOWN) {
            DecodeToolkit.decodeChain(bounded.trim()).getOrNull()?.let { chain ->
                findings += "سلسلة فك ترميز: ${chain.steps.size} خطوة (${chain.steps.joinToString { it.encoding.name }})"
                if (report.candidates.isEmpty()) {
                    evidence += "معاينة المفكوك: ${chain.finalText.take(160)}"
                } else {
                    evidence += "معاينة المفكوك محجوبة لوجود مرشحات سر (طول المفكوك ${chain.finalText.length} حرفاً)"
                }
                chain.warnings.forEach { findings += "تحذير فك: $it" }
            }
        }
        if (report.truncated) findings += "اقتُطع الفحص عند حد الحجم"
        return ToolResult(
            "encoding-entropy-secrets", "ترميز وEntropy ومرشحات سر منقّحة", findings,
            evidence.take(MAX_EVIDENCE), POSSIBLE,
            "تحقق يدوياً من المرشحات ضمن نظامك المصرّح، وانقل الأسرار الحقيقية إلى مخزن آمن ودوّرها إن تأكد التسريب؛ لا تشارك القيم الكاملة في التقارير."
        )
    }

    /** Shannon entropy in bits per byte, 0.0..8.0. */
    fun shannonEntropy(bytes: ByteArray): Double {
        if (bytes.isEmpty()) return 0.0
        val counts = IntArray(256)
        bytes.forEach { counts[it.toInt() and 0xff]++ }
        val total = bytes.size.toDouble()
        var entropy = 0.0
        for (count in counts) {
            if (count == 0) continue
            val p = count / total
            entropy -= p * (ln(p) / ln(2.0))
        }
        return entropy
    }

    /** Mask a secret: keep at most 2 leading/trailing chars, never the full value. */
    internal fun mask(value: String): String = when {
        value.length <= 4 -> "***"
        value.length <= 8 -> "${value.take(1)}***${value.takeLast(1)} (طول ${value.length})"
        else -> "${value.take(2)}***${value.takeLast(2)} (طول ${value.length})"
    }

    private fun maskLongTokens(value: String): String =
        Regex("""[A-Za-z0-9+/=_-]{32,}""").replace(value) { mask(it.value) }

    private fun emptyInput(toolId: String, title: String, message: String): ToolResult =
        ToolResult(toolId, title, listOf(message), emptyList(), CONFIRMED, "زوّد مدخلاً صالحاً ثم أعد التشغيل.")

    private fun failure(toolId: String, title: String, error: Throwable): ToolResult =
        ToolResult(toolId, title, listOf("فشل التنفيذ: ${error.message}"), emptyList(), CONFIRMED,
            "راجع المدخل ثم أعد التشغيل.")
}
