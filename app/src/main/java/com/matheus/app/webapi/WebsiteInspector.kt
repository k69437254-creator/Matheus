package com.matheus.app.webapi

import com.matheus.app.core.Confidence
import com.matheus.app.core.EngineId
import com.matheus.app.core.Evidence
import com.matheus.app.core.EvidenceKind
import com.matheus.app.core.Finding
import com.matheus.app.core.Severity
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/**
 * Real website inspection: bounded fetch, endpoint extraction from HTML/JS,
 * security headers, TLS certificate, robots/sitemap, and safe GET probing.
 * Only GET/HEAD requests are ever issued; nothing destructive is sent.
 */
object WebsiteInspector {
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024
    private const val MAX_ENDPOINTS = 500
    private const val MAX_SCRIPTS = 20

    enum class EndpointKind { HTTP, GRAPHQL, WEBSOCKET, RELATIVE_PATH }

    data class DiscoveredEndpoint(
        val url: String,
        val kind: EndpointKind,
        val source: String,
        val confidence: Confidence,
        val context: String = ""
    )

    data class TlsInfo(
        val protocol: String?,
        val cipherSuite: String?,
        val subject: String?,
        val issuer: String?,
        val notBeforeMs: Long?,
        val notAfterMs: Long?,
        val sha256Fingerprint: String?
    )

    data class SecurityHeaderCheck(val name: String, val present: Boolean, val value: String?)

    data class WebsiteReport(
        val url: String,
        val finalUrl: String,
        val status: Int,
        val headers: Map<String, String>,
        val securityHeaders: List<SecurityHeaderCheck>,
        val endpoints: List<DiscoveredEndpoint>,
        val scripts: List<String>,
        val tls: TlsInfo?,
        val robotsTxt: String?,
        val sitemapUrls: List<String>,
        val evidence: List<Evidence>,
        val findings: List<Finding>,
        val warnings: List<String>,
        val truncated: Boolean
    )

    data class ProbeResult(
        val url: String,
        val status: Int,
        val headers: Map<String, String>,
        val bodyPreview: String,
        val elapsedMs: Long,
        val truncated: Boolean,
        val error: String? = null
    )

    /** Injectable fetch so unit tests never touch the network. */
    fun interface Fetcher {
        fun fetch(url: String, timeoutMs: Int): FetchResponse
    }

    data class FetchResponse(
        val status: Int,
        val headers: Map<String, String>,
        val body: String,
        val finalUrl: String,
        val truncated: Boolean = false,
        val tls: TlsInfo? = null
    )

    private val SECURITY_HEADERS = listOf(
        "Strict-Transport-Security", "Content-Security-Policy", "X-Content-Type-Options",
        "X-Frame-Options", "Referrer-Policy", "Permissions-Policy"
    )

    fun inspect(
        rawUrl: String,
        timeoutMs: Int = 12_000,
        fetchScripts: Boolean = true,
        fetcher: Fetcher = Fetcher { url, timeout -> defaultFetch(url, timeout) }
    ): Result<WebsiteReport> = runCatching {
        require(timeoutMs in 1_000..60_000) { "المهلة يجب أن تكون 1000-60000 مللي ثانية" }
        val base = normalizeUrl(rawUrl)
        val warnings = mutableListOf<String>()
        val page = fetcher.fetch(base, timeoutMs)
        val endpoints = linkedMapOf<String, DiscoveredEndpoint>()
        extractEndpoints(page.body, page.finalUrl, "HTML").forEach { endpoints.putIfAbsent(it.url, it) }
        val scripts = extractScriptUrls(page.body, page.finalUrl)
        if (fetchScripts) {
            for (script in scripts.take(MAX_SCRIPTS)) {
                if (endpoints.size >= MAX_ENDPOINTS) { warnings += "تم بلوغ حد الـ endpoints"; break }
                runCatching { fetcher.fetch(script, timeoutMs) }
                    .onSuccess { js ->
                        extractEndpoints(js.body, script, "JS").forEach { ep ->
                            if (endpoints.size < MAX_ENDPOINTS) endpoints.putIfAbsent(ep.url, ep)
                        }
                    }
                    .onFailure { warnings += "تعذر جلب سكربت $script: ${it.message ?: it.javaClass.simpleName}" }
            }
        }
        val origin = originOf(page.finalUrl)
        val robots = runCatching { fetcher.fetch("$origin/robots.txt", timeoutMs) }
            .getOrNull()?.takeIf { it.status in 200..299 }?.body?.take(64 * 1024)
        val sitemapUrls = mutableListOf<String>()
        val sitemapCandidates = buildList {
            robots?.let { text ->
                Regex("(?im)^\\s*Sitemap:\\s*(\\S+)").findAll(text).forEach { add(it.groupValues[1]) }
            }
            add("$origin/sitemap.xml")
        }.distinct()
        for (candidate in sitemapCandidates.take(3)) {
            runCatching { fetcher.fetch(candidate, timeoutMs) }.getOrNull()
                ?.takeIf { it.status in 200..299 }
                ?.let { doc ->
                    Regex("<loc>\\s*([^<]+?)\\s*</loc>", RegexOption.IGNORE_CASE)
                        .findAll(doc.body).take(200).forEach { sitemapUrls += it.groupValues[1].trim() }
                }
        }
        val security = SECURITY_HEADERS.map { name ->
            val value = page.headers.entries.firstOrNull { it.key.equals(name, true) }?.value
            SecurityHeaderCheck(name, value != null, value)
        }
        val evidence = mutableListOf<Evidence>()
        endpoints.values.forEach { ep ->
            evidence += Evidence(
                engine = EngineId.WEB_API, kind = EvidenceKind.HTTP_EXCHANGE,
                source = ep.source, value = ep.url, confidence = ep.confidence,
                details = mapOf("kind" to ep.kind.name, "page" to page.finalUrl)
            )
        }
        val findings = mutableListOf<Finding>()
        security.filterNot { it.present }.forEach { check ->
            findings += Finding(
                engine = EngineId.WEB_API, ruleId = "WEB_MISSING_${check.name.uppercase().replace('-', '_')}",
                title = "ترويسة أمان مفقودة: ${check.name}",
                description = "لم تُرجع الصفحة ترويسة ${check.name}.",
                severity = Severity.LOW, confidence = Confidence.CONFIRMED,
                remediation = "أضف الترويسة على الخادم إن كانت ملائمة لتطبيقك."
            )
        }
        if (page.finalUrl.startsWith("http://")) {
            findings += Finding(
                engine = EngineId.WEB_API, ruleId = "WEB_CLEARTEXT_HTTP",
                title = "الموقع يعمل عبر HTTP غير المشفر",
                description = "الصفحة النهائية ليست HTTPS.",
                severity = Severity.MEDIUM, confidence = Confidence.CONFIRMED,
                remediation = "فعّل HTTPS وأعد توجيه HTTP إليه."
            )
        }
        WebsiteReport(
            url = base, finalUrl = page.finalUrl, status = page.status,
            headers = page.headers, securityHeaders = security,
            endpoints = endpoints.values.sortedBy { it.url }, scripts = scripts,
            tls = page.tls, robotsTxt = robots, sitemapUrls = sitemapUrls.distinct(),
            evidence = evidence, findings = findings, warnings = warnings,
            truncated = page.truncated || endpoints.size >= MAX_ENDPOINTS
        )
    }

    /** Safe probe: GET only, bounded body, no credentials attached. */
    fun probe(
        rawUrl: String,
        timeoutMs: Int = 12_000,
        fetcher: Fetcher = Fetcher { url, timeout -> defaultFetch(url, timeout) }
    ): ProbeResult {
        val started = System.nanoTime()
        return runCatching {
            require(timeoutMs in 1_000..60_000) { "مهلة غير صالحة" }
            val url = normalizeUrl(rawUrl)
            val response = fetcher.fetch(url, timeoutMs)
            ProbeResult(
                url = response.finalUrl, status = response.status, headers = response.headers,
                bodyPreview = response.body.take(8 * 1024),
                elapsedMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0),
                truncated = response.truncated || response.body.length > 8 * 1024
            )
        }.getOrElse { e ->
            ProbeResult(
                url = rawUrl, status = 0, headers = emptyMap(), bodyPreview = "",
                elapsedMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0),
                truncated = false, error = e.message ?: e.javaClass.simpleName
            )
        }
    }

    fun normalizeUrl(raw: String): String {
        var value = raw.trim()
        require(value.isNotEmpty() && value.length <= 4096) { "URL فارغ أو طويل جداً" }
        if (!value.contains("://")) value = "https://$value"
        val uri = URI(value)
        require(uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https")) { "يُقبل http/https فقط" }
        require(uri.host != null && uri.userInfo == null) { "URL غير صالح أو يحتوي بيانات مستخدم" }
        return uri.toString()
    }

    fun originOf(url: String): String {
        val uri = URI(url)
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return "${uri.scheme}://${uri.host}$port"
    }

    fun extractScriptUrls(html: String, baseUrl: String): List<String> {
        val base = runCatching { URI(baseUrl) }.getOrNull() ?: return emptyList()
        return Regex("""<script[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).mapNotNull { match ->
                runCatching { base.resolve(match.groupValues[1].trim()).toString() }.getOrNull()
            }.filter { it.startsWith("http") }.distinct().take(MAX_SCRIPTS * 2).toList()
    }

    /** Pure extraction from HTML/JS text; also used for APK string dumps. */
    fun extractEndpoints(text: String, baseUrl: String, source: String): List<DiscoveredEndpoint> {
        if (text.isEmpty()) return emptyList()
        val bounded = if (text.length > MAX_BODY_BYTES) text.substring(0, MAX_BODY_BYTES) else text
        val base = runCatching { URI(baseUrl) }.getOrNull()
        val found = linkedMapOf<String, DiscoveredEndpoint>()
        fun add(raw: String, kind: EndpointKind, confidence: Confidence, context: String = "") {
            if (found.size >= MAX_ENDPOINTS) return
            val cleaned = raw.trim().trimEnd('.', ',', ';', ')', ']', '}', '"', '\'', '`')
            if (cleaned.isEmpty() || cleaned.length > 2048) return
            val absolute = when {
                cleaned.startsWith("http://") || cleaned.startsWith("https://") ||
                    cleaned.startsWith("ws://") || cleaned.startsWith("wss://") -> cleaned
                cleaned.startsWith("//") -> (base?.scheme ?: "https") + ":" + cleaned
                cleaned.startsWith("/") && base != null -> runCatching { base.resolve(cleaned).toString() }.getOrNull() ?: return
                else -> return
            }
            val resolvedKind = when {
                absolute.startsWith("ws://") || absolute.startsWith("wss://") -> EndpointKind.WEBSOCKET
                absolute.contains("graphql", true) -> EndpointKind.GRAPHQL
                kind == EndpointKind.RELATIVE_PATH -> EndpointKind.HTTP
                else -> kind
            }
            found.putIfAbsent(absolute, DiscoveredEndpoint(absolute, resolvedKind, source, confidence, context.take(160)))
        }
        Regex("""https?://[^\s"'<>`\\]+""").findAll(bounded).forEach { add(it.value, EndpointKind.HTTP, Confidence.POSSIBLE) }
        Regex("""wss?://[^\s"'<>`\\]+""").findAll(bounded).forEach { add(it.value, EndpointKind.WEBSOCKET, Confidence.INFERRED) }
        // fetch("...") / axios.get("...") / $.ajax({url:"..."}) / new WebSocket("...")
        Regex("""(?:fetch|axios\.(?:get|post|put|patch|delete|request)|\$\.(?:get|post|ajax)|XMLHttpRequest|new\s+WebSocket)\s*\(\s*["'`]([^"'`]+)["'`]""")
            .findAll(bounded).forEach { add(it.groupValues[1], EndpointKind.RELATIVE_PATH, Confidence.INFERRED, it.value) }
        Regex("""url\s*:\s*["'`]([^"'`]+)["'`]""").findAll(bounded)
            .forEach { add(it.groupValues[1], EndpointKind.RELATIVE_PATH, Confidence.POSSIBLE, it.value) }
        // Quoted API-looking relative paths: "/api/v1/users", "/graphql"
        Regex("""["'`](/[A-Za-z0-9._~!$&'()*+,;=:@%/-]*(?:api|graphql|v\d+|auth|login|users?|data)[A-Za-z0-9._~!$&'()*+,;=:@%/?&-]*)["'`]""", RegexOption.IGNORE_CASE)
            .findAll(bounded).forEach { add(it.groupValues[1], EndpointKind.RELATIVE_PATH, Confidence.POSSIBLE) }
        return found.values.toList()
    }

    private fun defaultFetch(url: String, timeoutMs: Int): FetchResponse {
        var current = url
        repeat(6) { hop ->
            val connection = URL(current).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = timeoutMs
                connection.readTimeout = timeoutMs
                connection.requestMethod = "GET"
                connection.useCaches = false
                connection.setRequestProperty("Accept", "text/html,application/json,*/*")
                connection.setRequestProperty("User-Agent", "Matheus-WebsiteInspector/1.0")
                val status = connection.responseCode
                val location = connection.getHeaderField("Location")
                if (status in 301..308 && status != 304 && location != null && hop < 5) {
                    current = URI(current).resolve(location).toString()
                    return@repeat
                }
                val stream = if (status >= 400) connection.errorStream
                    else runCatching { connection.inputStream }.getOrNull()
                val (bytes, truncated) = readBounded(stream)
                val headers = linkedMapOf<String, String>()
                connection.headerFields.forEach { (name, values) ->
                    if (name != null && values != null) headers[name] = values.joinToString(", ")
                }
                return FetchResponse(
                    status = status, headers = headers,
                    body = String(bytes, StandardCharsets.UTF_8),
                    finalUrl = current, truncated = truncated,
                    tls = (connection as? HttpsURLConnection)?.let { tlsInfo(it) }
                )
            } finally {
                connection.disconnect()
            }
        }
        error("تجاوز عدد عمليات إعادة التوجيه")
    }

    private fun readBounded(stream: java.io.InputStream?): Pair<ByteArray, Boolean> {
        if (stream == null) return ByteArray(0) to false
        val output = ByteArrayOutputStream()
        var truncated = false
        stream.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                val remaining = MAX_BODY_BYTES - output.size()
                if (count > remaining) {
                    if (remaining > 0) output.write(buffer, 0, remaining)
                    truncated = true
                    break
                }
                output.write(buffer, 0, count)
            }
        }
        return output.toByteArray() to truncated
    }

    private fun tlsInfo(connection: HttpsURLConnection): TlsInfo? = runCatching {
        val cert = connection.serverCertificates.firstOrNull() as? X509Certificate
        val session: javax.net.ssl.SSLSession? = runCatching { connection.getSSLSession().orElse(null) }.getOrNull()
        TlsInfo(
            protocol = session?.getProtocol(),
            cipherSuite = runCatching<String> { connection.cipherSuite }.getOrNull(),
            subject = cert?.subjectX500Principal?.name,
            issuer = cert?.issuerX500Principal?.name,
            notBeforeMs = cert?.notBefore?.time,
            notAfterMs = cert?.notAfter?.time,
            sha256Fingerprint = cert?.encoded?.let { encoded ->
                MessageDigest.getInstance("SHA-256").digest(encoded)
                    .joinToString(":") { b: Byte -> "%02X".format(b.toInt() and 0xff) }
            }
        )
    }.getOrNull()
}
