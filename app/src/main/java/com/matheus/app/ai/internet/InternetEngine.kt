package com.matheus.app.ai.internet

import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ProviderConfig
import com.matheus.app.webapi.HttpRequestSpec
import com.matheus.app.webapi.HttpWorkbench
import com.matheus.app.webapi.WebsiteInspector
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

data class InternetFetchResult(
    val status: Int,
    val finalUrl: String,
    val headers: Map<String, List<String>>,
    val body: ByteArray,
    val truncated: Boolean,
    val redirectChain: List<String>,
    val tls: WebsiteInspector.TlsInfo?,
    val elapsedMs: Long
) {
    val text: String get() = body.toString(Charsets.UTF_8)
    val contentType: String? get() =
        headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.firstOrNull()
}

/** Injectable fetch so the whole tool loop is unit-testable offline. */
fun interface InternetFetcher {
    fun fetch(url: String, method: String, headers: Map<String, String>, body: String?,
              limits: InternetLimits, scope: InternetScope): InternetFetchResult
}

/**
 * Real HTTP fetcher: manual bounded redirects, bounded body, per-host rate
 * limiting, TLS details, and the SSRF/private-host guard. It never sends
 * credentials and never tries to get past a login/CAPTCHA/paywall barrier.
 */
class HttpInternetFetcher(
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) }
) : InternetFetcher {
    private val lastFetchByHost = mutableMapOf<String, Long>()

    override fun fetch(url: String, method: String, headers: Map<String, String>, body: String?,
                       limits: InternetLimits, scope: InternetScope): InternetFetchResult {
        require(method in setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")) { "طريقة HTTP غير مدعومة" }
        var current = WebsiteInspector.normalizeUrl(url)
        val chain = mutableListOf<String>()
        val started = System.nanoTime()
        repeat(limits.maxRedirects + 1) { hop ->
            HostSafety.requireFetchable(current, scope)
            rateLimit(current, limits)
            val connection = URL(current).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = limits.timeoutMs
                connection.readTimeout = limits.timeoutMs
                connection.requestMethod = if (hop == 0) method else "GET"
                connection.useCaches = false
                connection.setRequestProperty("Accept", "text/html,application/json,text/plain,*/*")
                connection.setRequestProperty("User-Agent", "Matheus-InternetAgent/1.0 (authorized testing)")
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                if (hop == 0 && body != null && method !in setOf("GET", "HEAD")) {
                    connection.doOutput = true
                    if (headers.keys.none { it.equals("Content-Type", true) }) {
                        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                    connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val status = connection.responseCode
                val location = connection.getHeaderField("Location")
                if (status in setOf(301, 302, 303, 307, 308) && location != null && hop < limits.maxRedirects) {
                    chain += current
                    current = URI(current).resolve(location).toString()
                    return@repeat
                }
                val stream = if (status >= 400) connection.errorStream
                    else runCatching { connection.inputStream }.getOrNull()
                val (bytes, truncated) = readBounded(stream, limits.maxBytesPerFetch)
                val responseHeaders = linkedMapOf<String, List<String>>()
                connection.headerFields.forEach { (name, values) ->
                    if (name != null && values != null) responseHeaders[name] = values
                }
                return InternetFetchResult(
                    status = status, finalUrl = current, headers = responseHeaders,
                    body = bytes, truncated = truncated, redirectChain = chain,
                    tls = (connection as? HttpsURLConnection)?.let(::tlsInfo),
                    elapsedMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0)
                )
            } finally {
                connection.disconnect()
            }
        }
        error("تجاوز عدد عمليات إعادة التوجيه (${limits.maxRedirects})")
    }

    @Synchronized
    private fun rateLimit(url: String, limits: InternetLimits) {
        if (limits.minIntervalMsPerHost <= 0) return
        val host = InternetScope.hostOf(url) ?: return
        val now = clock()
        val wait = (lastFetchByHost[host] ?: 0L) + limits.minIntervalMsPerHost - now
        if (wait > 0) sleeper(wait)
        lastFetchByHost[host] = clock()
    }

    private fun readBounded(stream: java.io.InputStream?, maxBytes: Int): Pair<ByteArray, Boolean> {
        if (stream == null) return ByteArray(0) to false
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
        return output.toByteArray() to truncated
    }

    private fun tlsInfo(connection: HttpsURLConnection): WebsiteInspector.TlsInfo? = runCatching {
        val cert = connection.serverCertificates.firstOrNull() as? java.security.cert.X509Certificate
        WebsiteInspector.TlsInfo(
            protocol = null,
            cipherSuite = runCatching { connection.cipherSuite }.getOrNull(),
            subject = cert?.subjectX500Principal?.name,
            issuer = cert?.issuerX500Principal?.name,
            notBeforeMs = cert?.notBefore?.time,
            notAfterMs = cert?.notAfter?.time,
            sha256Fingerprint = cert?.encoded?.let { encoded ->
                MessageDigest.getInstance("SHA-256").digest(encoded)
                    .joinToString(":") { b -> "%02X".format(b.toInt() and 0xff) }
            }
        )
    }.getOrNull()
}

data class DownloadedFile(
    val file: File, val url: String, val bytes: Long,
    val sha256: String, val contentType: String?, val status: Int
)

data class InternetStep(
    val index: Int, val tool: String, val input: String,
    val ok: Boolean, val summary: String, val sources: List<String> = emptyList()
)

data class ToolObservation(
    val ok: Boolean, val text: String, val sources: List<String> = emptyList(),
    val barrier: BarrierKind? = null
)

/**
 * The real tool set behind the internet agent. Every tool performs an actual
 * bounded network/file operation (or reuses WebsiteInspector/HttpWorkbench)
 * and returns evidence text; nothing is fabricated.
 */
class InternetTools(
    private val fetcher: InternetFetcher = HttpInternetFetcher(),
    private val downloadDir: File,
    private val limits: InternetLimits = InternetLimits(),
    private val scope: InternetScope = InternetScope()
) {
    private var totalBytes: Long = 0
    private var lastPageLinks: List<PageLink> = emptyList()
    private var lastPageUrl: String? = null

    fun execute(call: InternetToolCall): ToolObservation = runCatching {
        when (call.tool) {
            "web_search" -> webSearch(call.arg("query"))
            "open_url" -> openUrl(call.arg("url"))
            "follow_link" -> followLink(call)
            "extract_apis" -> extractApis(call.arg("url"))
            "inspect_site" -> inspectSite(call.arg("url"))
            "openapi" -> openApi(call.arg("url"))
            "download_file" -> download(call.arg("url"))
            "http_request" -> httpRequest(call)
            "active_probe" -> activeProbe(call.arg("url"))
            else -> ToolObservation(false, "أداة غير معروفة: ${call.tool}. الأدوات: ${TOOL_NAMES.joinToString(", ")}")
        }
    }.getOrElse { error ->
        ToolObservation(false, "فشلت الأداة ${call.tool}: ${error.message ?: error.javaClass.simpleName}")
    }

    private fun fetch(url: String, method: String = "GET", headers: Map<String, String> = emptyMap(),
                      body: String? = null): InternetFetchResult {
        val result = fetcher.fetch(url, method, headers, body, limits, scope)
        totalBytes += result.body.size
        require(totalBytes <= limits.maxTotalBytes) { "تجاوزت حد الحجم الكلي للجلسة (${limits.maxTotalBytes} بايت)" }
        return result
    }

    fun webSearch(query: String): ToolObservation {
        require(query.isNotBlank()) { "استعلام البحث فارغ" }
        val duck = runCatching { fetch(WebSearch.duckDuckGoUrl(query)) }.getOrNull()
        var results = duck?.let { WebSearch.parseDuckDuckGo(it.text) }.orEmpty()
        var engine = "DuckDuckGo"
        if (results.isEmpty()) {
            val bing = runCatching { fetch(WebSearch.bingUrl(query)) }.getOrNull()
            results = bing?.let { WebSearch.parseBing(it.text) }.orEmpty()
            engine = "Bing"
        }
        if (results.isEmpty()) {
            return ToolObservation(false,
                "لم يُرجع محرك البحث نتائج قابلة للقراءة عن «$query» (قد يكون حجب الطلب الآلي). جرّب صياغة أخرى أو أعطني رابطاً مباشراً.")
        }
        lastPageLinks = results.map { PageLink(it.url, it.title, false) }
        lastPageUrl = null
        return ToolObservation(true, buildString {
            appendLine("نتائج بحث $engine عن «$query» (${results.size}):")
            results.forEachIndexed { index, result ->
                appendLine("${index + 1}. ${result.title}\n   ${result.url}" +
                    if (result.snippet.isNotBlank()) "\n   ${result.snippet.take(240)}" else "")
            }
        }.trimEnd(), results.map { it.url })
    }

    fun openUrl(url: String): ToolObservation {
        val result = fetch(url)
        BarrierDetector.detect(result.status, result.text)?.let { barrier ->
            return ToolObservation(false, BarrierDetector.arabic(barrier) + " (${result.finalUrl})",
                listOf(result.finalUrl), barrier)
        }
        val page = HtmlExtractor.extract(result.text, result.finalUrl, limits.maxLinksPerPage)
        lastPageLinks = page.links
        lastPageUrl = result.finalUrl
        return ToolObservation(true, buildString {
            appendLine("فتحت ${result.finalUrl} (HTTP ${result.status}، ${result.body.size} بايت، ${result.elapsedMs}ms" +
                (if (result.truncated) "، مقتطع عند الحد" else "") + ")")
            if (result.redirectChain.isNotEmpty()) appendLine("إعادة توجيه: ${result.redirectChain.joinToString(" ← ")}")
            page.title?.let { appendLine("العنوان: $it") }
            page.metaDescription?.let { appendLine("الوصف: $it") }
            appendLine("النص الظاهر:")
            appendLine(page.text.take(limits.observationChars))
            if (page.links.isNotEmpty()) {
                appendLine("روابط (${page.links.size}) — استخدم follow_link برقمها:")
                page.links.take(40).forEachIndexed { index, link ->
                    appendLine("${index + 1}. ${link.text.ifBlank { link.url }} — ${link.url}")
                }
            }
            if (page.apiCandidates.isNotEmpty()) {
                appendLine("مرشحات API ظاهرة في الصفحة (${page.apiCandidates.size}):")
                page.apiCandidates.take(30).forEach { appendLine("- $it") }
            }
            if (page.forms.isNotEmpty()) {
                appendLine("نماذج (لا أرسلها): " + page.forms.joinToString("; ") {
                    "${it.method} ${it.action} [${it.fields.joinToString(",")}]"
                })
            }
        }.trimEnd(), listOf(result.finalUrl))
    }

    private fun followLink(call: InternetToolCall): ToolObservation {
        val index = call.args["index"]?.toIntOrNull()
        val url = call.args["url"]?.takeIf(String::isNotBlank)
            ?: index?.let { lastPageLinks.getOrNull(it - 1)?.url }
            ?: error("أعطِ follow_link رقم رابط من الصفحة الأخيرة أو url صريحاً")
        // Same-host following is the default; crossing hosts needs an explicit URL.
        if (index != null && lastPageUrl != null) {
            val from = InternetScope.hostOf(lastPageUrl!!)
            val to = InternetScope.hostOf(url)
            require(from == to || scope.isAuthorized(url)) {
                "الرابط $index يخرج من نطاق $from إلى $to؛ اطلب فتحه صراحة بـ open_url إن أردته."
            }
        }
        return openUrl(url)
    }

    fun extractApis(url: String): ToolObservation {
        HostSafety.requireFetchable(WebsiteInspector.normalizeUrl(url), scope)
        val report = WebsiteInspector.inspect(url, limits.timeoutMs, fetchScripts = true)
            .getOrElse { return ToolObservation(false, "تعذر فحص $url: ${it.message}") }
        lastPageUrl = report.finalUrl
        return ToolObservation(true, buildString {
            appendLine("استخراج API من ${report.finalUrl} (HTTP ${report.status}):")
            appendLine("نقاط مكتشفة: ${report.endpoints.size} من HTML/JS/SourceMaps")
            report.endpointsBySource().forEach { (source, endpoints) ->
                appendLine("[$source]")
                endpoints.take(40).forEach { appendLine("- ${it.kind} (${it.confidence}): ${it.url}") }
            }
            if (report.scripts.isNotEmpty()) appendLine("سكربتات: ${report.scripts.size}")
            report.warnings.forEach { appendLine("تحذير: $it") }
        }.trimEnd(), listOf(report.finalUrl) + report.endpoints.take(20).map { it.url })
    }

    fun inspectSite(url: String): ToolObservation {
        val result = fetch(url)
        val analysis = HeaderAnalyzer.analyze(result.headers)
        val report = runCatching {
            WebsiteInspector.inspect(url, limits.timeoutMs, fetchScripts = false).getOrNull()
        }.getOrNull()
        return ToolObservation(true, buildString {
            appendLine("تحليل ${result.finalUrl} (HTTP ${result.status})")
            result.tls?.let { tls ->
                appendLine("TLS: ${tls.cipherSuite ?: "?"} • الشهادة: ${tls.subject ?: "?"} • " +
                    "المُصدِر: ${tls.issuer ?: "?"} • تنتهي: ${tls.notAfterMs?.let { java.util.Date(it) } ?: "?"} • " +
                    "بصمة SHA-256: ${tls.sha256Fingerprint ?: "?"}")
            } ?: appendLine("TLS: لا شهادة (HTTP غير مشفر أو تعذرت القراءة)")
            appendLine(analysis.render())
            report?.let {
                appendLine("robots.txt: ${if (it.robotsTxt != null) "موجود (${it.robotsTxt.length} حرفاً)" else "غير موجود"}")
                appendLine("Sitemap: ${it.sitemapUrls.size} رابطاً")
                it.findings.forEach { finding -> appendLine("ملاحظة [${finding.severity}]: ${finding.title}") }
            }
            BarrierDetector.detect(result.status, result.text)?.let {
                appendLine(BarrierDetector.arabic(it))
            }
        }.trimEnd(), listOf(result.finalUrl))
    }

    fun openApi(url: String): ToolObservation {
        val direct = runCatching { fetch(url) }.getOrNull()
        direct?.let { result ->
            OpenApiExtractor.parse(result.text)?.let { info ->
                return ToolObservation(true, info.render() + "\nالمصدر: ${result.finalUrl}",
                    listOf(result.finalUrl))
            }
        }
        // Treat the argument as a site: try page links then well-known locations.
        val origin = runCatching { WebsiteInspector.originOf(WebsiteInspector.normalizeUrl(url)) }
            .getOrElse { return ToolObservation(false, "رابط غير صالح: $url") }
        val candidates = buildList {
            runCatching { fetch(url) }.getOrNull()?.let { page ->
                addAll(OpenApiExtractor.linksInHtml(page.text, page.finalUrl))
            }
            addAll(OpenApiExtractor.candidateUrls(origin))
        }.distinct().take(8)
        for (candidate in candidates) {
            val result = runCatching { fetch(candidate) }.getOrNull() ?: continue
            if (result.status !in 200..299) continue
            OpenApiExtractor.parse(result.text)?.let { info ->
                return ToolObservation(true, info.render() + "\nالمصدر: ${result.finalUrl}",
                    listOf(result.finalUrl))
            }
        }
        return ToolObservation(false,
            "لم أجد وصف OpenAPI/Swagger عاماً عند $url ولا في المواضع المعروفة (${candidates.joinToString(", ")}).")
    }

    fun download(url: String): ToolObservation {
        val file = downloadTo(url, downloadDir, limits, scope, fetcher)
        return ToolObservation(true,
            "نزّلت ${file.url} (HTTP ${file.status}) إلى ${file.file.absolutePath} " +
                "(${file.bytes} بايت، ${file.contentType ?: "نوع غير معلن"}، SHA-256=${file.sha256}). لم يُنفَّذ الملف.",
            listOf(file.url))
    }

    private fun httpRequest(call: InternetToolCall): ToolObservation {
        val url = call.arg("url")
        val method = (call.args["method"] ?: "GET").uppercase(Locale.ROOT)
        if (method !in setOf("GET", "HEAD") && !scope.isAuthorized(url)) {
            return ToolObservation(false,
                "طلب $method مرفوض: الطلبات غير GET/HEAD تعمل فقط على نطاق مصرّح أكّدته أنت. أكّد التصريح أولاً.")
        }
        val host = InternetScope.hostOf(url) ?: error("رابط غير صالح")
        if (url.startsWith("https://") && method in setOf("GET", "HEAD", "POST", "PUT", "DELETE")) {
            // Reuse the scoped workbench for HTTPS so behaviour matches the Web/API screen.
            val exchange = HttpWorkbench().execute(HttpRequestSpec(
                url = url, allowedHost = host, method = method,
                headersText = call.args["headers"].orEmpty(), body = call.args["body"].orEmpty(),
                connectTimeoutMs = limits.timeoutMs, readTimeoutMs = limits.timeoutMs
            )).getOrElse { return ToolObservation(false, "فشل الطلب: ${it.message}") }
            return ToolObservation(true, buildString {
                appendLine("$method $url ← HTTP ${exchange.status} (${exchange.elapsedMs}ms)")
                exchange.responseHeaders.forEach { (name, value) -> appendLine("$name: $value") }
                appendLine("الجسم:")
                appendLine(exchange.responseBody.take(limits.observationChars))
                if (exchange.truncated) appendLine("[مقتطع عند حد الحجم]")
            }.trimEnd(), listOf(url))
        }
        val result = fetch(url, method, body = call.args["body"])
        return ToolObservation(true,
            "$method ${result.finalUrl} ← HTTP ${result.status}\n" +
                HeaderAnalyzer.analyze(result.headers).render() + "\n" +
                result.text.take(limits.observationChars),
            listOf(result.finalUrl))
    }

    private fun activeProbe(url: String): ToolObservation {
        if (!scope.isAuthorized(url)) {
            return ToolObservation(false,
                "الفحص النشط الأعمق مرفوض: $url ليس ضمن نطاق مصرّح مؤكد منك. أكّد أن النطاق لك/مصرّح ثم أعد الطلب.")
        }
        val origin = WebsiteInspector.originOf(WebsiteInspector.normalizeUrl(url))
        val paths = listOf("/robots.txt", "/.well-known/security.txt", "/openapi.json",
            "/swagger.json", "/api/openapi.json", "/sitemap.xml")
        val lines = mutableListOf<String>()
        val sources = mutableListOf<String>()
        paths.forEach { path ->
            val target = origin + path
            val result = runCatching { fetch(target, "HEAD") }.getOrNull()
            if (result == null) lines += "- HEAD $path ← فشل الاتصال"
            else {
                lines += "- HEAD $path ← HTTP ${result.status} (${result.contentType ?: "?"})"
                if (result.status in 200..299) sources += target
            }
        }
        val options = runCatching { fetch(origin, "OPTIONS") }.getOrNull()
        options?.let { result ->
            val allow = result.headers.entries.firstOrNull { it.key.equals("Allow", true) }?.value?.joinToString(", ")
            lines += "- OPTIONS / ← HTTP ${result.status} Allow=${allow ?: "?"} " +
                "CORS=${HeaderAnalyzer.analyze(result.headers).corsAllowOrigin ?: "غير معلن"}"
        }
        return ToolObservation(true,
            "فحص نشط محدود على نطاق مصرّح $origin:\n" + lines.joinToString("\n"),
            sources.ifEmpty { listOf(origin) })
    }

    companion object {
        val TOOL_NAMES = listOf("web_search", "open_url", "follow_link", "extract_apis",
            "inspect_site", "openapi", "download_file", "http_request", "active_probe")

        /** Download into the app workspace with size cap, safe name and SHA-256. Never executes. */
        fun downloadTo(url: String, dir: File, limits: InternetLimits,
                       scope: InternetScope, fetcher: InternetFetcher): DownloadedFile {
            val downloadLimits = limits.copy(
                maxBytesPerFetch = limits.maxDownloadBytes.coerceAtMost(64L * 1024 * 1024).toInt())
            val result = fetcher.fetch(url, "GET", emptyMap(), null, downloadLimits, scope)
            require(result.status in 200..299) { "التنزيل فشل: HTTP ${result.status} من ${result.finalUrl}" }
            require(!result.truncated) { "الملف أكبر من حد التنزيل (${limits.maxDownloadBytes} بايت)؛ لم يُحفظ ناقصاً" }
            dir.mkdirs()
            val rawName = URI(result.finalUrl).path?.substringAfterLast('/')?.takeIf(String::isNotBlank)
                ?: "download.bin"
            val safeName = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
                .ifBlank { "download.bin" }
            var target = File(dir, safeName)
            var counter = 1
            while (target.exists()) {
                val dot = safeName.lastIndexOf('.')
                target = if (dot > 0) File(dir, safeName.substring(0, dot) + "-$counter" + safeName.substring(dot))
                    else File(dir, "$safeName-$counter")
                counter++
            }
            target.writeBytes(result.body)
            val sha = MessageDigest.getInstance("SHA-256").digest(result.body)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            return DownloadedFile(target, result.finalUrl, result.body.size.toLong(), sha,
                result.contentType, result.status)
        }
    }
}

data class InternetToolCall(val tool: String, val args: Map<String, String>) {
    fun arg(name: String): String = args[name]?.takeIf(String::isNotBlank)
        ?: error("الأداة $tool تحتاج وسيط $name")
}

object InternetToolCallParser {
    /**
     * Extract a tool call from a model reply: a fenced ```tool block or any
     * JSON object carrying "tool". Returns null when the reply is a final answer.
     */
    fun parse(reply: String): InternetToolCall? {
        val candidates = buildList {
            Regex("""```(?:tool|json)?\s*(\{.*?\})\s*```""", RegexOption.DOT_MATCHES_ALL)
                .findAll(reply).forEach { add(it.groupValues[1]) }
            Regex("""\{[^{}]*"tool"\s*:\s*"[a-z_]+"[^{}]*\}""").findAll(reply).forEach { add(it.value) }
        }
        for (candidate in candidates) {
            val json = runCatching { JSONObject(candidate) }.getOrNull() ?: continue
            val tool = json.optString("tool").takeIf { it in InternetTools.TOOL_NAMES } ?: continue
            val args = mutableMapOf<String, String>()
            val argsJson = json.optJSONObject("args") ?: json
            val keys = argsJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key == "tool" || key == "args") continue
                args[key] = argsJson.opt(key)?.toString().orEmpty()
            }
            return InternetToolCall(tool, args)
        }
        return null
    }

    fun toolSpecForPrompt(scope: InternetScope): String = buildString {
        appendLine("لديك أدوات إنترنت حقيقية تعمل الآن خارج بيئة التطبيق. لا تقل أبداً إنك محصور محلياً أو لا تستطيع التصفح.")
        appendLine("لاستدعاء أداة ردّ فقط بكتلة:")
        appendLine("```tool")
        appendLine("{\"tool\":\"web_search\",\"args\":{\"query\":\"...\"}}")
        appendLine("```")
        appendLine("الأدوات:")
        appendLine("- web_search {query}: بحث ويب عام بلا مفتاح")
        appendLine("- open_url {url}: فتح صفحة وقراءة نصها وروابطها وAPI الظاهرة")
        appendLine("- follow_link {index} أو {url}: تتبع رابط من آخر صفحة/نتائج بحث (ضمن نفس النطاق للرقم)")
        appendLine("- extract_apis {url}: استخراج API من HTML/JS/SourceMaps")
        appendLine("- inspect_site {url}: ترويسات/TLS/كوكيز/CORS/robots/sitemap")
        appendLine("- openapi {url}: قراءة وصف OpenAPI/Swagger عام")
        appendLine("- download_file {url}: تنزيل ملف إلى مساحة التطبيق (لا يُنفَّذ)")
        appendLine("- http_request {url, method, headers, body}: GET/HEAD دائماً؛ غيرها لنطاق مصرّح فقط")
        appendLine("- active_probe {url}: فحص نشط محدود، لنطاق مصرّح مؤكد فقط")
        if (scope.authorizedHosts.isNotEmpty() && scope.activeProbingConfirmed) {
            appendLine("النطاق المصرّح المؤكد من المستخدم: ${scope.authorizedHosts.joinToString(", ")}")
        } else {
            appendLine("لا نطاق مصرّح مؤكد بعد؛ الفحص النشط والطلبات غير GET مرفوضة حتى يؤكد المستخدم التصريح.")
        }
        appendLine("قواعد: خطط، نفّذ أداة واحدة كل مرة، اقرأ النتيجة، تابع حتى تجيب بمصادر حقيقية. " +
            "لا تتجاوز تسجيل دخول أو CAPTCHA أو حاجزاً مدفوعاً؛ توقف واشرح. لا تخترع روابط أو نتائج لم ترجعها أداة.")
    }.trimEnd()
}

/** Deterministic routing for explicit internet orders, before the AI loop. */
sealed interface InternetIntent {
    data class Search(val query: String) : InternetIntent
    data class Open(val url: String) : InternetIntent
    data class Download(val url: String) : InternetIntent
    data class Inspect(val url: String) : InternetIntent
    data class ExtractApis(val url: String) : InternetIntent
    data class OpenApi(val url: String) : InternetIntent
    /** Free-form task for the multi-step agent loop. */
    data class Task(val text: String) : InternetIntent
}

object InternetCommandParser {
    private val urlRegex = Regex("""https?://[^\s"'<>]+""")

    fun parse(raw: String): InternetIntent? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase(Locale.ROOT)
        val url = urlRegex.find(text)?.value?.trimEnd('.', '،', ')', ']', '"', '\'')
        if (url != null) {
            return when {
                listOf("نزّل", "نزل", "download", "حمّل", "حمل").any(lower::contains) ->
                    InternetIntent.Download(url)
                listOf("openapi", "swagger").any(lower::contains) -> InternetIntent.OpenApi(url)
                listOf("استخرج api", "extract api", "روابط api").any(lower::contains) ->
                    InternetIntent.ExtractApis(url)
                listOf("افحص", "حلل", "inspect", "scan", "ترويسات", "headers").any(lower::contains) ->
                    InternetIntent.Inspect(url)
                listOf("افتح", "open", "زر", "visit", "اقرأ", "read").any(lower::contains) ||
                    text == url -> InternetIntent.Open(url)
                else -> InternetIntent.Task(text)
            }
        }
        val searchPrefixes = listOf(
            "ابحث في الإنترنت عن ", "ابحث في الانترنت عن ", "ابحث في الويب عن ",
            "ابحث على الإنترنت عن ", "ابحث أونلاين عن ", "ابحث اونلاين عن ",
            "search the web for ", "search web for ", "web search ", "google "
        )
        searchPrefixes.firstOrNull { lower.startsWith(it) }?.let { prefix ->
            return InternetIntent.Search(text.substring(prefix.length).trim())
        }
        if (Regex("""(?i)^(ابحث|search)\s+.+\s+(في الإنترنت|في الانترنت|في الويب|أونلاين|اونلاين|online|on the web)\s*$""")
                .containsMatchIn(text)) {
            return InternetIntent.Search(
                text.replace(Regex("""(?i)^(ابحث|search)\s+"""), "")
                    .replace(Regex("""(?i)\s+(في الإنترنت|في الانترنت|في الويب|أونلاين|اونلاين|online|on the web)\s*$"""), "")
                    .trim())
        }
        // Tasks that clearly need browsing go to the agent loop.
        val browsingHints = listOf(
            "في الإنترنت", "في الانترنت", "على الويب", "أونلاين", "اونلاين",
            "آخر أخبار", "احدث", "أحدث", "online", "on the web", "latest news"
        )
        if (browsingHints.any(lower::contains)) return InternetIntent.Task(text)
        return null
    }
}

data class InternetRunResult(
    val answer: String,
    val steps: List<InternetStep>,
    val sources: List<String>,
    val stoppedAtBarrier: BarrierKind? = null,
    val exhaustedSteps: Boolean = false
) {
    fun render(): String = buildString {
        appendLine(answer)
        if (steps.isNotEmpty()) {
            appendLine()
            appendLine("خطوات حقيقية نُفّذت:")
            steps.forEach { step ->
                appendLine("${step.index}. ${step.tool}(${step.input}) — ${if (step.ok) "نجحت" else "فشلت"}: ${step.summary.take(200)}")
            }
        }
        if (sources.isNotEmpty()) {
            appendLine()
            appendLine("المصادر:")
            sources.distinct().forEach { appendLine("- $it") }
        }
    }.trimEnd()
}

/**
 * Multi-step tool loop: the model plans, calls one tool, reads the real
 * observation, and continues until it answers or the step budget ends.
 */
class InternetAgentLoop(
    private val tools: InternetTools,
    private val limits: InternetLimits = InternetLimits(),
    private val scope: InternetScope = InternetScope(),
    private val completer: (system: String, user: String) -> Result<String>
) {
    fun run(task: String, extraSystem: String = "",
            onStep: (InternetStep) -> Unit = {}): InternetRunResult {
        val system = buildString {
            appendLine("أنت وكيل إنترنت داخل Matheus لمختبر مصرّح. مهمتك تنفذها فعلياً بالأدوات أينما أمر المستخدم.")
            if (extraSystem.isNotBlank()) appendLine(extraSystem)
            append(InternetToolCallParser.toolSpecForPrompt(scope))
        }
        val transcript = StringBuilder("مهمة المستخدم: $task\n")
        val steps = mutableListOf<InternetStep>()
        val sources = mutableListOf<String>()
        var barrier: BarrierKind? = null
        for (index in 1..limits.maxSteps) {
            val reply = completer(system, transcript.toString()).getOrElse { error ->
                return InternetRunResult(
                    "تعذّر إكمال مهمة الإنترنت: ${error.message ?: error.javaClass.simpleName}",
                    steps, sources, barrier)
            }
            val call = InternetToolCallParser.parse(reply)
                ?: return InternetRunResult(reply.trim(), steps, sources, barrier)
            val observation = tools.execute(call)
            val step = InternetStep(index, call.tool,
                call.args.entries.joinToString(", ") { "${it.key}=${it.value.take(120)}" },
                observation.ok, observation.text.lineSequence().firstOrNull().orEmpty(),
                observation.sources)
            steps += step
            sources += observation.sources
            onStep(step)
            observation.barrier?.let { barrier = it }
            transcript.appendLine("\n[خطوة $index] استدعيت ${call.tool} ${call.args}")
            transcript.appendLine("نتيجة الأداة الحقيقية:\n${observation.text.take(limits.observationChars)}")
            if (observation.barrier != null) {
                transcript.appendLine("توقف عند حاجز لا يجوز تجاوزه؛ اختم بشرح ما وجدته وما يحتاجه المستخدم.")
            }
        }
        // Budget spent: one final synthesis from real observations only.
        val finalReply = completer(system,
            transcript.toString() + "\nانتهت خطوات الأدوات. اكتب خلاصة نهائية مما رجعته الأدوات فقط، " +
                "واذكر المصادر، ولا تستدعِ أداة أخرى.")
            .getOrElse { error -> "انتهت خطوات الأدوات (${limits.maxSteps}) وتعذّرت الخلاصة: ${error.message}" }
        val answer = InternetToolCallParser.parse(finalReply)?.let {
            "انتهت خطوات الأدوات (${limits.maxSteps}) قبل اكتمال المهمة؛ النتائج الحقيقية في الخطوات والمصادر أدناه."
        } ?: finalReply.trim()
        return InternetRunResult(answer, steps, sources, barrier, exhaustedSteps = true)
    }
}

/** Convenience runner binding the loop to the user's chosen AI provider. */
class InternetAgentRunner(
    private val client: AiProviderClient,
    private val config: ProviderConfig,
    downloadDir: File,
    private val limits: InternetLimits = InternetLimits(),
    private val scope: InternetScope = InternetScope(),
    fetcher: InternetFetcher = HttpInternetFetcher()
) {
    private val tools = InternetTools(fetcher, downloadDir, limits, scope)

    fun tools(): InternetTools = tools

    /** Run a deterministic intent directly, or a free task through the AI loop. */
    fun runIntent(intent: InternetIntent, extraSystem: String = "",
                  onStep: (InternetStep) -> Unit = {}): InternetRunResult = when (intent) {
        is InternetIntent.Task -> runTask(intent.text, extraSystem, onStep)
        else -> {
            val call = when (intent) {
                is InternetIntent.Search -> InternetToolCall("web_search", mapOf("query" to intent.query))
                is InternetIntent.Open -> InternetToolCall("open_url", mapOf("url" to intent.url))
                is InternetIntent.Download -> InternetToolCall("download_file", mapOf("url" to intent.url))
                is InternetIntent.Inspect -> InternetToolCall("inspect_site", mapOf("url" to intent.url))
                is InternetIntent.ExtractApis -> InternetToolCall("extract_apis", mapOf("url" to intent.url))
                is InternetIntent.OpenApi -> InternetToolCall("openapi", mapOf("url" to intent.url))
                is InternetIntent.Task -> error("unreachable")
            }
            val observation = tools.execute(call)
            val step = InternetStep(1, call.tool, call.args.values.joinToString(", "),
                observation.ok, observation.text.lineSequence().firstOrNull().orEmpty(), observation.sources)
            onStep(step)
            InternetRunResult(observation.text, listOf(step), observation.sources, observation.barrier)
        }
    }

    fun runTask(task: String, extraSystem: String = "",
                onStep: (InternetStep) -> Unit = {}): InternetRunResult =
        InternetAgentLoop(tools, limits, scope) { system, user ->
            client.complete(config, system, user)
        }.run(task, extraSystem, onStep)
}
