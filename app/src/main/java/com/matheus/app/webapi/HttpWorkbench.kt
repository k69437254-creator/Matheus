package com.matheus.app.webapi

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.IDN
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

private fun decodeStrictUtf8(bytes: ByteArray): String? = runCatching {
    StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
}.getOrNull()

private fun looksLikeBinary(text: String): Boolean = text.any {
    it == '\u0000' || (it.code < 0x20 && it !in listOf('\t', '\n', '\r'))
}

private fun bytesAsHexPreview(bytes: ByteArray, maxChars: Int, label: String): Pair<String, Boolean> {
    val prefix = "[$label: ${bytes.size} bytes; hex preview]\n"
    val shownCount = minOf(bytes.size, ((maxChars - prefix.length).coerceAtLeast(0) / 3))
    val hex = bytes.take(shownCount).joinToString(" ") { "%02x".format(it.toInt() and 0xff) }
    val clipped = shownCount < bytes.size
    val output = buildString {
        append(prefix)
        append(hex)
        if (clipped) append("\n[عرض أول $shownCount من ${bytes.size} بايت]")
    }
    return output to clipped
}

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
                url = uri.toString(),
                status = status,
                requestHeaders = requestHeaders.toMap(),
                responseHeaders = flattenHeaders(connection.headerFields),
                requestBody = spec.body,
                responseBody = body,
                elapsedMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0),
                truncated = wasTruncated,
                redirectLocation = connection.getHeaderField("Location")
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
            if (name != null && values != null) result[name] = values.joinToString(", ")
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
        val raw = output.toByteArray()
        val decoded = decodeStrictUtf8(raw)
        if (decoded != null && !looksLikeBinary(decoded)) return decoded to truncated
        val (hexPreview, previewTruncated) = bytesAsHexPreview(raw, maxBytes, "بيانات ثنائية أو مشفرة")
        return hexPreview to (truncated || previewTruncated)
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
            Regex("""(?i)([?&](?:access_token|refresh_token|api[_-]?key|client[_-]?secret|secret[_-]?key|private[_-]?key|token|secret|password|passwd|key)=)[^&#]*"""),
            "$1[REDACTED]"
        )

        fun redactSensitiveText(value: String): String = value
            .replace(Regex("""(?i)("?(?:access[_-]?token|refresh[_-]?token|api[_-]?key|client[_-]?secret|secret[_-]?key|private[_-]?key|password|passwd|secret)"?\s*[:=]\s*"?)[^",\s&}]+"""), "$1[REDACTED]")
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
            val decodedResult = if (content.optString("encoding").equals("base64", ignoreCase = true)) {
                decodeBase64Body(responseText, warnings, index)
            } else responseText to false
            val decodedResponse = decodedResult.first
            val base64PreviewTruncated = decodedResult.second
            val clippedResponse = when {
                decodedResponse.length > MAX_BODY_CHARS -> {
                    warnings += "Entry $index: response body truncated"
                    decodedResponse.take(MAX_BODY_CHARS)
                }
                else -> decodedResponse
            }
            if (requestBody.length > MAX_BODY_CHARS) warnings += "Entry $index: request body truncated"
            HttpExchange(
                source = "IMPORTED_HAR",
                method = request.optString("method", "UNKNOWN"),
                url = request.optString("url", ""),
                status = response.optInt("status", 0),
                requestHeaders = requestHeaders,
                responseHeaders = responseHeaders,
                requestBody = requestBody.take(MAX_BODY_CHARS),
                responseBody = clippedResponse,
                elapsedMs = entry.optDouble("time", 0.0).toLong().coerceAtLeast(0),
                truncated = requestBody.length > MAX_BODY_CHARS || decodedResponse.length > MAX_BODY_CHARS || base64PreviewTruncated,
                redirectLocation = responseHeaders.entries.firstOrNull { it.key.equals("location", true) }?.value
            )
        }
        return HarImportReport(exchanges, warnings)
    }

    private fun decodeBase64Body(encoded: String, warnings: MutableList<String>, entryIndex: Int): Pair<String, Boolean> {
        val bytes = runCatching { Base64.getDecoder().decode(encoded.filterNot { it.isWhitespace() }) }
            .getOrElse {
                warnings += "Entry $entryIndex: invalid Base64 response body; original encoded value shown"
                return encoded to false
            }
        val decoded = decodeStrictUtf8(bytes)
        if (decoded != null && !looksLikeBinary(decoded)) return decoded to false
        val preview = bytesAsHexPreview(bytes, MAX_BODY_CHARS, "بيانات ثنائية بعد فك Base64؛ قد تكون مشفرة")
        if (preview.second) warnings += "Entry $entryIndex: binary response is shown as a bounded hex preview"
        return preview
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
            output[name] = value
        }
        return output
    }
}
