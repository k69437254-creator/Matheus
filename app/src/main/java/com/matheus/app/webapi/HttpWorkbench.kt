package com.matheus.app.webapi

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.IDN
import java.net.URI
import java.net.URL
import java.util.Locale

data class HttpRequestSpec(
    val url: String,
    val allowedHost: String,
    val method: String = "GET",
    val headersText: String = "",
    val body: String = "",
    val connectTimeoutMs: Int = 10_000,
    val readTimeoutMs: Int = 15_000
)

data class HttpExchange(
    val source: String,
    val method: String,
    val url: String,
    val status: Int,
    val requestHeaders: Map<String, String>,
    val responseHeaders: Map<String, String>,
    val requestBody: String,
    val responseBody: String,
    val elapsedMs: Long,
    val truncated: Boolean,
    val redirectLocation: String? = null
)

class HttpWorkbench(
    private val connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val maxResponseBytes: Int = 2 * 1024 * 1024,
    private val maxRequestBodyBytes: Int = 512 * 1024
) {
    init { require(maxResponseBytes > 0 && maxRequestBodyBytes > 0) }

    fun execute(spec: HttpRequestSpec): Result<HttpExchange> = runCatching {
        require(spec.method in ALLOWED_METHODS) { "HTTP method is not supported" }
        require(spec.url.length <= 4096) { "URL is too long" }
        require(spec.connectTimeoutMs in 1..60_000 && spec.readTimeoutMs in 1..60_000) { "Invalid timeout" }
        val uri = URI(spec.url)
        require(uri.scheme.equals("https", true)) { "يقبل Workbench اتصالات HTTPS فقط في هذا الإصدار." }
        require(uri.userInfo == null && uri.host != null && uri.fragment == null) { "URL غير صالح أو يحتوي بيانات مستخدم/fragment" }
        val host = normalizeHost(uri.host)
        val scope = normalizeHost(spec.allowedHost)
        require(host == scope) { "مضيف URL لا يطابق المضيف الذي حددته ضمن نطاق الاختبار." }
        val bodyBytes = spec.body.toByteArray(Charsets.UTF_8)
        require(bodyBytes.size <= maxRequestBodyBytes) { "Request body exceeds the size limit" }
        if (spec.method == "GET" || spec.method == "HEAD") require(bodyBytes.isEmpty()) { "GET/HEAD body is not supported" }
        val requestHeaders = parseHeaders(spec.headersText)
        val connection = connectionFactory(uri.toURL())
        val started = System.nanoTime()
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = spec.connectTimeoutMs
            connection.readTimeout = spec.readTimeoutMs
            connection.requestMethod = spec.method
            connection.useCaches = false
            connection.setRequestProperty("Accept", "*/*")
            requestHeaders.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (bodyBytes.isNotEmpty()) {
                connection.doOutput = true
                if (requestHeaders.keys.none { it.equals("Content-Type", true) }) {
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                connection.outputStream.use { it.write(bodyBytes) }
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else runCatching { connection.inputStream }.getOrNull()
            val (body, wasTruncated) = readBounded(stream, maxResponseBytes)
            HttpExchange(
                source = "MATHEUS_HTTPS_REQUEST",
                method = spec.method,
                url = redactUrl(uri.toString()),
                status = status,
                requestHeaders = requestHeaders.mapValues { (name, value) -> redactHeader(name, value) },
                responseHeaders = flattenHeaders(connection.headerFields),
                requestBody = redactSensitiveText(spec.body),
                responseBody = redactSensitiveText(body),
                elapsedMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0),
                truncated = wasTruncated,
                redirectLocation = connection.getHeaderField("Location")?.let(::redactUrl)
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun parseHeaders(text: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        text.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val split = line.indexOf(':')
            require(split > 0) { "كل Header يجب أن يكون Name: Value" }
            val name = line.substring(0, split).trim()
            val value = line.substring(split + 1).trim()
            require(HEADER_NAME.matches(name)) { "Invalid HTTP header name" }
            require('\r' !in value && '\n' !in value) { "Header value contains line break" }
            require(name.lowercase(Locale.ROOT) !in BLOCKED_HEADERS) { "Header is controlled by the HTTP client: $name" }
            result[name] = value
        }
        return result
    }

    private fun flattenHeaders(fields: Map<String?, List<String>?>?): Map<String, String> {
        if (fields == null) return emptyMap()
        val result = linkedMapOf<String, String>()
        fields.forEach { (name, values) ->
            if (name != null && values != null) result[name] = redactHeader(name, values.joinToString(", "))
        }
        return result
    }

    private fun readBounded(stream: java.io.InputStream?, maxBytes: Int): Pair<String, Boolean> {
        if (stream == null) return "" to false
        val output = ByteArrayOutputStream()
        var truncated = false
        stream.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                val remaining = maxBytes - output.size()
                if (count > remaining) {
                    if (remaining > 0) output.write(buffer, 0, remaining)
                    truncated = true
                    break
                }
                output.write(buffer, 0, count)
            }
        }
        return output.toByteArray().toString(Charsets.UTF_8) to truncated
    }

    private fun normalizeHost(value: String): String {
        val clean = value.trim().trimEnd('.')
        require(clean.isNotBlank() && clean.length <= 253 && '/' !in clean && ':' !in clean) { "Invalid scope host" }
        return IDN.toASCII(clean).lowercase(Locale.ROOT)
    }

    companion object {
        private val ALLOWED_METHODS = setOf("GET", "HEAD", "POST", "PUT", "DELETE")
        private val HEADER_NAME = Regex("[!#$%&'*+.^_|~0-9A-Za-z-]+")
        private val BLOCKED_HEADERS = setOf("host", "content-length", "connection", "transfer-encoding", "proxy-authorization")

        fun redactHeader(name: String, value: String): String {
            val lower = name.lowercase(Locale.ROOT)
            return if (Regex("(?i)(authorization|cookie|token|secret|password|api[_-]?key)").containsMatchIn(lower)) "[REDACTED]"
            else redactSensitiveText(value)
        }

        fun redactUrl(value: String): String = value.replace(
            Regex("""(?i)([?&](?:access_token|refresh_token|api[_-]?key|token|secret|password|key)=)[^&#]*"""),
            "$1[REDACTED]"
        )

        fun redactSensitiveText(value: String): String = value
            .replace(Regex("""(?i)("?(?:access[_-]?token|refresh[_-]?token|api[_-]?key|client[_-]?secret|password|passwd|secret)"?\s*[:=]\s*"?)[^",\s&}]+"""), "$1[REDACTED]")
            .replace(Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/-]+=*"""), "Bearer [REDACTED]")
    }
}

data class HarImportReport(val exchanges: List<HttpExchange>, val warnings: List<String>)

object HarImporter {
    private const val MAX_HAR_CHARS = 5 * 1024 * 1024
    private const val MAX_ENTRIES = 1_000
    private const val MAX_BODY_CHARS = 512 * 1024

    fun parse(file: File): Result<HarImportReport> = runCatching {
        require(file.isFile && file.canRead() && file.length() <= MAX_HAR_CHARS) { "ملف HAR غير صالح أو يتجاوز 5 MiB" }
        parse(file.readText(Charsets.UTF_8))
    }

    fun parse(text: String): HarImportReport {
        require(text.length <= MAX_HAR_CHARS) { "HAR exceeds size limit" }
        val root = JSONObject(text)
        val entries = root.getJSONObject("log").getJSONArray("entries")
        require(entries.length() <= MAX_ENTRIES) { "HAR contains too many entries" }
        val warnings = mutableListOf<String>()
        val exchanges = (0 until entries.length()).map { index ->
            val entry = entries.getJSONObject(index)
            val request = entry.optJSONObject("request") ?: JSONObject()
            val response = entry.optJSONObject("response") ?: JSONObject()
            val requestHeaders = parseHeaders(request.optJSONArray("headers"), warnings)
            val responseHeaders = parseHeaders(response.optJSONArray("headers"), warnings)
            val requestBody = request.optJSONObject("postData")?.optString("text", "").orEmpty()
            val content = response.optJSONObject("content") ?: JSONObject()
            val responseText = content.optString("text", "")
            val clippedResponse = when {
                content.optString("encoding") == "base64" -> "[Base64 body omitted from text preview]"
                responseText.length > MAX_BODY_CHARS -> {
                    warnings += "Entry $index: response body truncated"
                    responseText.take(MAX_BODY_CHARS)
                }
                else -> responseText
            }
            if (requestBody.length > MAX_BODY_CHARS) warnings += "Entry $index: request body truncated"
            HttpExchange(
                source = "IMPORTED_HAR",
                method = request.optString("method", "UNKNOWN"),
                url = HttpWorkbench.redactUrl(request.optString("url", "")),
                status = response.optInt("status", 0),
                requestHeaders = requestHeaders,
                responseHeaders = responseHeaders,
                requestBody = HttpWorkbench.redactSensitiveText(requestBody.take(MAX_BODY_CHARS)),
                responseBody = HttpWorkbench.redactSensitiveText(clippedResponse),
                elapsedMs = entry.optDouble("time", 0.0).toLong().coerceAtLeast(0),
                truncated = requestBody.length > MAX_BODY_CHARS || responseText.length > MAX_BODY_CHARS,
                redirectLocation = responseHeaders.entries.firstOrNull { it.key.equals("location", true) }?.value
            )
        }
        return HarImportReport(exchanges, warnings)
    }

    private fun parseHeaders(array: JSONArray?, warnings: MutableList<String>): Map<String, String> {
        if (array == null) return emptyMap()
        val output = linkedMapOf<String, String>()
        for (index in 0 until array.length()) {
            val header = array.optJSONObject(index) ?: continue
            val name = header.optString("name", "")
            val value = header.optString("value", "")
            if (name.isBlank()) continue
            if (name.contains('\r') || name.contains('\n') || value.contains('\r') || value.contains('\n')) {
                warnings += "تم تجاهل Header غير صالح."
                continue
            }
            output[name] = HttpWorkbench.redactHeader(name, value)
        }
        return output
    }
}
