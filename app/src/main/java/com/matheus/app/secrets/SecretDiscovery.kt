package com.matheus.app.secrets

import com.matheus.app.io.StreamCompat

import com.matheus.app.core.*
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

enum class SecretClass { PRIVATE_CREDENTIAL_CANDIDATE, TOKEN_CANDIDATE, PUBLIC_CLIENT_KEY_CANDIDATE, PRIVATE_KEY_MATERIAL }
data class SecretCandidate(
    val provider: String, val label: String, val classification: SecretClass,
    val source: String, val line: Int, val fingerprint: String,
    val confidence: Confidence, val rawValue: String,
    val contextPreview: String = ""
)
data class SecretScanReport(
    val sourceName: String, val scannedFiles: Int, val scannedBytes: Long,
    val candidates: List<SecretCandidate>, val evidence: List<Evidence>,
    val findings: List<Finding>, val warnings: List<String>, val truncated: Boolean
)
data class SecretScanOptions(
    val maxArchiveEntries: Int = 20_000, val maxEntryBytes: Int = 32 * 1024 * 1024,
    val maxTotalBytes: Long = 512L * 1024 * 1024, val maxCandidates: Int = 5_000
)

/** Local source triage only. Raw candidates and their original values remain available for local review/export. */
class SecretDiscovery(private val options: SecretScanOptions = SecretScanOptions()) : AnalysisEngine<File, SecretScanReport> {
    override val id = EngineId.SECRETS
    init {
        require(options.maxArchiveEntries > 0 && options.maxEntryBytes > 0)
        require(options.maxTotalBytes > 0 && options.maxCandidates > 0)
    }

    override fun analyze(input: File): Result<SecretScanReport> = runCatching {
        require(input.isFile && input.canRead()) { "المصدر غير موجود أو غير قابل للقراءة" }
        val state = State(input.name)
        if (isZip(input)) scanArchive(input, state) else scanFile(input, state)
        SecretScanReport(state.name, state.files, state.bytes, state.candidates.toList(),
            state.evidence.toList(), state.findings.toList(), state.warnings.distinct(), state.truncated)
    }

    /** Scan already-extracted text (DEX strings, web pages, decoded payloads) through the same detectors. */
    fun scanText(source: String, text: String): SecretScanReport {
        val state = State(source)
        val bounded = if (text.length > options.maxEntryBytes) text.substring(0, options.maxEntryBytes) else text
        if (bounded.length < text.length) { state.truncated = true; state.warnings += "اقتُطع النص عند حد الفحص." }
        scanText(source, bounded.toByteArray(Charsets.UTF_8), state)
        return SecretScanReport(source, state.files, bounded.length.toLong(), state.candidates.toList(),
            state.evidence.toList(), state.findings.toList(), state.warnings.distinct(), state.truncated)
    }

    private fun scanArchive(file: File, state: State) {
        ZipFile(file).use { zip ->
            val all = zip.entries().asSequence().filterNot { it.isDirectory }.take(options.maxArchiveEntries + 1).toList()
            if (all.size > options.maxArchiveEntries) {
                state.truncated = true
                state.warnings += "تم بلوغ حد عدد ملفات الأرشيف."
            }
            for (entry in all.take(options.maxArchiveEntries)) {
                if (state.bytes >= options.maxTotalBytes) {
                    state.truncated = true
                    state.warnings += "تم بلوغ الحد الإجمالي للبيانات المفحوصة."
                    break
                }
                if (!isScannable(entry.name)) continue
                val remaining = (options.maxTotalBytes - state.bytes).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val limit = minOf(options.maxEntryBytes, remaining)
                val bytes = zip.getInputStream(entry).use { StreamCompat.readUpTo(it, limit + 1) }
                val truncated = bytes.size > limit || (entry.size > limit && entry.size >= 0)
                val content = if (bytes.size > limit) bytes.copyOf(limit) else bytes
                state.bytes += content.size
                if (truncated) {
                    state.truncated = true
                    state.warnings += "${entry.name}: اقتُطع المحتوى عند حد القراءة."
                }
                scanText(entry.name, content, state)
            }
        }
    }

    private fun scanFile(file: File, state: State) {
        val limit = minOf(options.maxEntryBytes.toLong(), options.maxTotalBytes).toInt()
        val bytes = file.inputStream().use { StreamCompat.readUpTo(it, limit + 1) }
        val content = if (bytes.size > limit) bytes.copyOf(limit) else bytes
        state.bytes += content.size
        if (bytes.size > limit) {
            state.truncated = true
            state.warnings += "تم اقتطاع الملف عند حد القراءة."
        }
        scanText(file.name, content, state)
    }

    private fun scanText(source: String, bytes: ByteArray, state: State) {
        if (bytes.isEmpty()) return
        state.files++
        // ISO-8859-1 keeps ASCII sequences embedded in DEX/native binaries searchable.
        val text = bytes.toString(Charsets.ISO_8859_1)
        for (detector in DETECTORS) {
            for (match in detector.regex.findAll(text)) {
                if (state.candidates.size >= options.maxCandidates) {
                    state.truncated = true
                    state.warnings += "تم بلوغ حد عدد النتائج."
                    return
                }
                val raw = match.groups[1]?.value ?: match.value
                if (raw.length < detector.minimumLength) continue
                val fingerprint = sha256(raw).take(20)
                val line = 1 + text.take(match.range.first).count { it == '\n' }
                val contextPreview = sourceLineContext(text, match.range.first)
                val candidate = SecretCandidate(detector.provider, detector.label, detector.classification,
                    source, line, fingerprint, detector.confidence, rawValue = raw, contextPreview = contextPreview)
                state.candidates += candidate
                val evidence = Evidence(
                    engine = EngineId.SECRETS, kind = EvidenceKind.SECRET_CANDIDATE,
                    source = source,
                    // Keep the full original string unredacted. Reuse the same String reference as the UI candidate.
                    value = candidate.rawValue,
                    confidence = detector.confidence,
                    details = mapOf("provider" to candidate.provider, "label" to candidate.label,
                        "classification" to candidate.classification.name, "line" to candidate.line.toString(),
                        "fingerprint" to candidate.fingerprint, "rawValueStored" to "true", "storage" to "plain-local")
                )
                state.evidence += evidence
                state.findings += Finding(
                    engine = EngineId.SECRETS, ruleId = "SECRET_CANDIDATE_${detector.id}",
                    title = "مرشح سر مكشوف: ${candidate.label}",
                    description = "عُثر على نمط يشبه بيانات اعتماد في مصدر محلي اختاره المستخدم. القيمة الأصلية محفوظة محلياً كما ظهرت، ولم تُفحص صلاحيتها أو تُستخدم خارجياً.",
                    severity = when (candidate.classification) {
                        SecretClass.PRIVATE_KEY_MATERIAL -> Severity.HIGH
                        SecretClass.PRIVATE_CREDENTIAL_CANDIDATE, SecretClass.TOKEN_CANDIDATE -> Severity.MEDIUM
                        SecretClass.PUBLIC_CLIENT_KEY_CANDIDATE -> Severity.INFO
                    },
                    confidence = detector.confidence, evidenceIds = listOf(evidence.id),
                    remediation = "تحقق من وظيفة القيمة ضمن النظام المملوك لك، وانقل أسرار الخادم إلى مخزن آمن ودوّر القيم عند تأكد التسريب."
                )
            }
        }
    }

    private fun isZip(file: File): Boolean = file.inputStream().use { input ->
        val h = ByteArray(4); val n = input.read(h)
        n >= 4 && h[0] == 0x50.toByte() && h[1] == 0x4b.toByte() &&
            (h[2] == 0x03.toByte() || h[2] == 0x05.toByte() || h[2] == 0x07.toByte())
    }

    private fun isScannable(path: String): Boolean {
        val name = path.substringAfterLast('/').lowercase()
        val ext = name.substringAfterLast('.', "")
        return ext in EXTENSIONS || name == ".env" || name.endsWith(".env.production") || name.endsWith(".env.development")
    }

    private data class Detector(
        val id: String, val provider: String, val label: String, val classification: SecretClass,
        val confidence: Confidence, val regex: Regex, val minimumLength: Int = 8
    )
    private class State(val name: String) {
        var files = 0
        var bytes = 0L
        var truncated = false
        val warnings = mutableListOf<String>()
        val candidates = mutableListOf<SecretCandidate>()
        val evidence = mutableListOf<Evidence>()
        val findings = mutableListOf<Finding>()
    }
    /** Full local source line, bounded to avoid rendering a pathological single-line file. */
    private fun sourceLineContext(text: String, matchStart: Int): String {
        val lineStart = text.lastIndexOf('\n', matchStart).let { if (it < 0) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', matchStart).let { if (it < 0) text.length else it }
        val line = text.substring(lineStart, lineEnd).trim()
        return if (line.length <= 1000) line else line.take(1000) + "… [السطر طويل؛ القيمة المكتشفة الكاملة معروضة منفصلة]"
    }

    private fun sha256(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object {
        private val EXTENSIONS = setOf("apk", "zip", "jar", "aab", "dex", "so", "js", "mjs", "cjs",
            "html", "htm", "css", "json", "map", "xml", "txt", "properties", "yaml", "yml", "env",
            "cfg", "ini", "conf", "smali", "java", "kt", "kts", "gradle", "plist", "config", "toml")
        private val DETECTORS = listOf(
            Detector("AWS_ACCESS_KEY", "AWS", "AWS access key ID", SecretClass.PRIVATE_CREDENTIAL_CANDIDATE, Confidence.INFERRED, Regex("""\b(AKIA[0-9A-Z]{16})\b""")),
            Detector("GOOGLE_API_KEY", "Google", "Google API key candidate", SecretClass.PUBLIC_CLIENT_KEY_CANDIDATE, Confidence.POSSIBLE, Regex("""\b(AIza[0-9A-Za-z_-]{35})\b""")),
            Detector("GITHUB_TOKEN", "GitHub", "GitHub token candidate", SecretClass.TOKEN_CANDIDATE, Confidence.INFERRED, Regex("""\b(gh[pousr]_[A-Za-z0-9]{30,255}|github_pat_[A-Za-z0-9_]{30,255})\b""")),
            Detector("GITLAB_TOKEN", "GitLab", "GitLab personal token candidate", SecretClass.TOKEN_CANDIDATE, Confidence.INFERRED, Regex("""\b(glpat-[A-Za-z0-9_-]{20,})\b""")),
            Detector("SLACK_TOKEN", "Slack", "Slack token candidate", SecretClass.TOKEN_CANDIDATE, Confidence.INFERRED, Regex("""\b(xox[baprs]-[A-Za-z0-9-]{20,})\b""")),
            Detector("STRIPE_SECRET", "Stripe", "Stripe secret/restricted key candidate", SecretClass.PRIVATE_CREDENTIAL_CANDIDATE, Confidence.INFERRED, Regex("""\b((?:sk|rk)_live_[A-Za-z0-9]{16,})\b""")),
            Detector("STRIPE_PUBLIC", "Stripe", "Stripe publishable key candidate", SecretClass.PUBLIC_CLIENT_KEY_CANDIDATE, Confidence.POSSIBLE, Regex("""\b(pk_live_[A-Za-z0-9]{16,})\b""")),
            Detector("JWT", "JWT", "JWT-like token candidate", SecretClass.TOKEN_CANDIDATE, Confidence.POSSIBLE, Regex("""\b(eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,})\b""")),
            Detector("PEM_PRIVATE_KEY", "PEM", "Private key PEM marker", SecretClass.PRIVATE_KEY_MATERIAL, Confidence.INFERRED, Regex("""(-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----)"""), 20),
            Detector("GENERIC_SECRET_ASSIGNMENT", "Generic", "Credential-like assignment", SecretClass.PRIVATE_CREDENTIAL_CANDIDATE, Confidence.POSSIBLE,
                Regex("""(?i)["']?(?:api[_-]?key|client[_-]?secret|secret[_-]?key|access[_-]?token|refresh[_-]?token|password|passwd|aws_secret_access_key)["']?\s*[:=]\s*["']?([A-Za-z0-9._~+/-]{12,})"""))
        )
    }
}
