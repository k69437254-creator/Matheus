package com.matheus.app.ai.internet

import com.matheus.app.webapi.WebsiteInspector
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/** Hard bounds for every internet run: steps, bytes, time and request rate. */
data class InternetLimits(
    val maxSteps: Int = 8,
    val maxBytesPerFetch: Int = 2 * 1024 * 1024,
    val maxTotalBytes: Long = 12L * 1024 * 1024,
    val timeoutMs: Int = 15_000,
    val minIntervalMsPerHost: Long = 400,
    val maxRedirects: Int = 5,
    val maxDownloadBytes: Long = 25L * 1024 * 1024,
    val maxLinksPerPage: Int = 120,
    val observationChars: Int = 6_000
) {
    init {
        require(maxSteps in 1..20 && maxBytesPerFetch in 4_096..64 * 1024 * 1024)
        require(timeoutMs in 1_000..60_000 && maxRedirects in 0..10)
    }
}

/**
 * Authorization scope. Public reading/search needs no scope; deeper active
 * probing (non-GET requests, extra path probing, private hosts) is allowed
 * only for hosts the user explicitly confirmed as authorized.
 */
data class InternetScope(
    val authorizedHosts: Set<String> = emptySet(),
    val activeProbingConfirmed: Boolean = false
) {
    fun isAuthorized(urlOrHost: String): Boolean {
        if (!activeProbingConfirmed) return false
        val host = hostOf(urlOrHost) ?: return false
        return authorizedHosts.any { allowed ->
            val clean = allowed.trim().lowercase(Locale.ROOT).removePrefix("*.")
            host == clean || host.endsWith(".$clean")
        }
    }
    companion object {
        fun hostOf(urlOrHost: String): String? {
            val value = urlOrHost.trim()
            val host = if (value.contains("://")) runCatching { URI(value).host }.getOrNull()
                else value.substringBefore('/').substringBefore(':')
            return host?.lowercase(Locale.ROOT)?.trimEnd('.')?.takeIf(String::isNotBlank)
        }
        fun confirmed(vararg hosts: String): InternetScope =
            InternetScope(hosts.mapNotNull(::hostOf).toSet(), activeProbingConfirmed = true)
    }
}

/** Barriers the agent must never bypass: it stops and reports instead. */
enum class BarrierKind { LOGIN_WALL, CAPTCHA, PAYWALL, FORBIDDEN }

object BarrierDetector {
    private val captchaMarkers = listOf(
        "g-recaptcha", "h-captcha", "hcaptcha", "cf-challenge", "challenge-platform",
        "are you a robot", "verify you are human", "أثبت أنك لست روبوت", "تحقق أنك إنسان"
    )
    private val paywallMarkers = listOf(
        "paywall", "subscribe to continue", "subscription required", "اشترك لمتابعة القراءة",
        "هذا المحتوى للمشتركين", "premium content"
    )
    private val loginMarkers = listOf(
        "sign in to continue", "log in to continue", "login required", "سجل الدخول للمتابعة",
        "تسجيل الدخول مطلوب", "يجب تسجيل الدخول"
    )

    fun detect(status: Int, html: String): BarrierKind? {
        val lower = html.lowercase(Locale.ROOT)
        return when {
            captchaMarkers.any(lower::contains) -> BarrierKind.CAPTCHA
            paywallMarkers.any(lower::contains) -> BarrierKind.PAYWALL
            status == 401 -> BarrierKind.LOGIN_WALL
            loginMarkers.any(lower::contains) &&
                Regex("""<input[^>]+type\s*=\s*["']password["']""", RegexOption.IGNORE_CASE).containsMatchIn(html) ->
                BarrierKind.LOGIN_WALL
            status == 403 -> BarrierKind.FORBIDDEN
            else -> null
        }
    }

    fun arabic(kind: BarrierKind): String = when (kind) {
        BarrierKind.LOGIN_WALL -> "الصفحة خلف تسجيل دخول؛ لا أتجاوزه. سجّل دخولك بنفسك أو أعطني رابطاً عاماً."
        BarrierKind.CAPTCHA -> "الصفحة تطلب CAPTCHA؛ لا أحلّها ولا أتجاوزها. افتحها بنفسك أو جرّب مصدراً آخر."
        BarrierKind.PAYWALL -> "المحتوى خلف حاجز مدفوع؛ لا أتجاوزه."
        BarrierKind.FORBIDDEN -> "الخادم رفض الوصول (403)؛ توقفت دون محاولة تجاوز."
    }
}

/** SSRF guard: literal private/loopback hosts are blocked unless authorized. */
object HostSafety {
    fun isPrivateLiteral(host: String): Boolean {
        val clean = host.lowercase(Locale.ROOT).trim('[', ']')
        if (clean == "localhost" || clean.endsWith(".local") || clean == "::1") return true
        val parts = clean.split('.')
        if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
            val a = parts[0].toInt(); val b = parts[1].toInt()
            return a == 10 || a == 127 || a == 0 ||
                (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
                (a == 169 && b == 254) || (a == 100 && b in 64..127)
        }
        return clean.startsWith("fc") && ':' in clean || clean.startsWith("fd") && ':' in clean ||
            clean.startsWith("fe80:") 
    }

    /** Throws with an Arabic reason when the URL must not be fetched. */
    fun requireFetchable(url: String, scope: InternetScope) {
        val uri = runCatching { URI(url) }.getOrNull() ?: error("رابط غير صالح: $url")
        require(uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https")) { "يُقبل http/https فقط" }
        require(uri.host != null && uri.userInfo == null) { "رابط غير صالح أو يحتوي بيانات مستخدم" }
        require(!isPrivateLiteral(uri.host) || scope.isAuthorized(url)) {
            "المضيف ${uri.host} محلي/خاص؛ لا أفتحه إلا ضمن نطاق مصرّح مؤكد منك."
        }
    }
}

data class PageLink(val url: String, val text: String, val sameHost: Boolean)
data class PageForm(val action: String, val method: String, val fields: List<String>)
data class ExtractedPage(
    val title: String?,
    val text: String,
    val links: List<PageLink>,
    val forms: List<PageForm>,
    val scripts: List<String>,
    val apiCandidates: List<String>,
    val metaDescription: String?
)

/** Pure HTML extraction: visible text, links, forms and public API candidates. */
object HtmlExtractor {
    fun extract(html: String, baseUrl: String, maxLinks: Int = 120): ExtractedPage {
        val base = runCatching { URI(baseUrl) }.getOrNull()
        val baseHost = base?.host?.lowercase(Locale.ROOT)
        fun resolve(raw: String): String? {
            val clean = decodeEntities(raw.trim())
            if (clean.isEmpty() || clean.startsWith("#") || clean.startsWith("javascript:", true) ||
                clean.startsWith("mailto:", true) || clean.startsWith("tel:", true) || clean.startsWith("data:", true)
            ) return null
            val absolute = runCatching { base?.resolve(clean)?.toString() ?: clean }.getOrNull() ?: return null
            return absolute.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }
        val title = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1)?.let { cleanText(it) }?.takeIf(String::isNotBlank)
        val meta = Regex("""<meta[^>]+(?:name|property)\s*=\s*["'](?:description|og:description)["'][^>]*>""", RegexOption.IGNORE_CASE)
            .find(html)?.value?.let { tag ->
                Regex("""content\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)
            }?.let(::decodeEntities)?.takeIf(String::isNotBlank)
        val links = Regex("""<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(html).mapNotNull { match ->
                val url = resolve(match.groupValues[1]) ?: return@mapNotNull null
                PageLink(url, cleanText(match.groupValues[2]).take(120),
                    URI(url).host?.lowercase(Locale.ROOT) == baseHost)
            }.distinctBy { it.url }.take(maxLinks).toList()
        val forms = Regex("""<form\b([^>]*)>(.*?)</form>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(html).map { match ->
                val attrs = match.groupValues[1]
                val action = Regex("""action\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
                    .find(attrs)?.groupValues?.get(1)?.let(::resolve) ?: baseUrl
                val method = Regex("""method\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
                    .find(attrs)?.groupValues?.get(1)?.uppercase(Locale.ROOT) ?: "GET"
                val fields = Regex("""<(?:input|select|textarea)\b[^>]*>""", RegexOption.IGNORE_CASE)
                    .findAll(match.groupValues[2]).mapNotNull { field ->
                        val name = Regex("""name\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                            .find(field.value)?.groupValues?.get(1)
                        val type = Regex("""type\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                            .find(field.value)?.groupValues?.get(1) ?: "text"
                        name?.let { "$it:$type" }
                    }.distinct().take(30).toList()
                PageForm(action, method, fields)
            }.take(20).toList()
        return ExtractedPage(
            title = title,
            text = visibleText(html),
            links = links,
            forms = forms,
            scripts = WebsiteInspector.extractScriptUrls(html, baseUrl),
            apiCandidates = WebsiteInspector.extractEndpoints(html, baseUrl, "HTML").map { it.url },
            metaDescription = meta
        )
    }

    fun visibleText(html: String): String {
        var text = html
            .replace(Regex("""<script\b[^>]*>.*?</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("""<style\b[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("""<(?:br|/p|/div|/li|/h[1-6]|/tr)[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""<[^>]+>"""), " ")
        text = decodeEntities(text)
        return text.lineSequence().map { it.replace(Regex("\\s+"), " ").trim() }
            .filter(String::isNotBlank).joinToString("\n").take(60_000)
    }

    fun cleanText(raw: String): String =
        decodeEntities(raw.replace(Regex("""<[^>]+>"""), " ")).replace(Regex("\\s+"), " ").trim()

    fun decodeEntities(raw: String): String = raw
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace("&nbsp;", " ")
        .replace(Regex("""&#(\d+);""")) { match ->
            match.groupValues[1].toIntOrNull()?.takeIf { it in 32..0x10FFFF }
                ?.let { String(Character.toChars(it)) } ?: match.value
        }
        .replace(Regex("""&#x([0-9a-fA-F]+);""")) { match ->
            match.groupValues[1].toIntOrNull(16)?.takeIf { it in 32..0x10FFFF }
                ?.let { String(Character.toChars(it)) } ?: match.value
        }
}

data class OpenApiOperation(val method: String, val path: String, val summary: String?)
data class OpenApiInfo(
    val title: String?, val version: String?, val servers: List<String>,
    val operations: List<OpenApiOperation>
) {
    fun render(limit: Int = 60): String = buildString {
        appendLine("OpenAPI: ${title ?: "?"} (${version ?: "?"})")
        if (servers.isNotEmpty()) appendLine("الخوادم: ${servers.joinToString(", ")}")
        appendLine("العمليات (${operations.size}):")
        operations.take(limit).forEach { op ->
            appendLine("- ${op.method} ${op.path}${op.summary?.let { " — $it" } ?: ""}")
        }
        if (operations.size > limit) appendLine("… و${operations.size - limit} عملية أخرى")
    }.trimEnd()
}

object OpenApiExtractor {
    private val methods = setOf("get", "post", "put", "patch", "delete", "head", "options")

    /** Parse an OpenAPI/Swagger JSON document; null when it is not one. */
    fun parseJson(text: String): OpenApiInfo? = runCatching {
        val root = JSONObject(text.trim())
        if (!root.has("openapi") && !root.has("swagger") && !root.has("paths")) return null
        val info = root.optJSONObject("info")
        val servers = buildList {
            root.optJSONArray("servers")?.let { array ->
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)?.optString("url")?.takeIf(String::isNotBlank)?.let(::add)
                }
            }
            root.optString("host").takeIf(String::isNotBlank)?.let { host ->
                val scheme = root.optJSONArray("schemes")?.optString(0)?.takeIf(String::isNotBlank) ?: "https"
                add("$scheme://$host${root.optString("basePath")}")
            }
        }
        val operations = mutableListOf<OpenApiOperation>()
        root.optJSONObject("paths")?.let { paths ->
            val keys = paths.keys()
            while (keys.hasNext() && operations.size < 500) {
                val path = keys.next()
                val item = paths.optJSONObject(path) ?: continue
                methods.forEach { method ->
                    item.optJSONObject(method)?.let { operation ->
                        operations += OpenApiOperation(
                            method.uppercase(Locale.ROOT), path,
                            operation.optString("summary").takeIf(String::isNotBlank)
                                ?: operation.optString("operationId").takeIf(String::isNotBlank)
                        )
                    }
                }
            }
        }
        OpenApiInfo(info?.optString("title")?.takeIf(String::isNotBlank),
            info?.optString("version")?.takeIf(String::isNotBlank), servers, operations)
    }.getOrNull()

    /** Light YAML fallback: top-level paths with indented method keys. */
    fun parseYamlPaths(text: String): OpenApiInfo? {
        if (!Regex("""(?m)^\s*(openapi|swagger)\s*:""").containsMatchIn(text)) return null
        val operations = mutableListOf<OpenApiOperation>()
        var currentPath: String? = null
        text.lineSequence().forEach { line ->
            Regex("""^ {2}(/\S*):\s*$""").find(line)?.let { currentPath = it.groupValues[1] }
            Regex("""^ {4}(get|post|put|patch|delete|head|options):\s*$""").find(line)?.let { match ->
                currentPath?.let { operations += OpenApiOperation(match.groupValues[1].uppercase(Locale.ROOT), it, null) }
            }
        }
        if (operations.isEmpty()) return null
        val title = Regex("""(?m)^\s*title:\s*(.+)$""").find(text)?.groupValues?.get(1)?.trim()?.trim('"', '\'')
        return OpenApiInfo(title, null, emptyList(), operations.take(500))
    }

    fun parse(text: String): OpenApiInfo? = parseJson(text) ?: parseYamlPaths(text)

    /** Well-known public API description locations for an origin. */
    fun candidateUrls(origin: String): List<String> = listOf(
        "$origin/openapi.json", "$origin/swagger.json", "$origin/api/openapi.json",
        "$origin/api/docs", "$origin/swagger-ui.html", "$origin/.well-known/openapi.json"
    )

    /** OpenAPI/Swagger links already referenced by a page. */
    fun linksInHtml(html: String, baseUrl: String): List<String> =
        HtmlExtractor.extract(html, baseUrl).links.map { it.url }
            .filter { url -> listOf("openapi", "swagger", "api-docs").any { url.contains(it, true) } }
            .distinct().take(10)
}

data class SearchResult(val title: String, val url: String, val snippet: String)

/** Keyless public web search via DuckDuckGo HTML, with Bing HTML fallback. */
object WebSearch {
    fun duckDuckGoUrl(query: String): String =
        "https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(query, "UTF-8")
    fun bingUrl(query: String): String =
        "https://www.bing.com/search?q=" + URLEncoder.encode(query, "UTF-8")

    fun parseDuckDuckGo(html: String): List<SearchResult> {
        val results = mutableListOf<SearchResult>()
        val anchor = Regex(
            """<a[^>]+class="[^"]*result__a[^"]*"[^>]+href="([^"]+)"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val snippets = Regex("""class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(html).map { HtmlExtractor.cleanText(it.groupValues[1]) }.toList()
        anchor.findAll(html).forEachIndexed { index, match ->
            val url = unwrapDuckDuckGo(HtmlExtractor.decodeEntities(match.groupValues[1])) ?: return@forEachIndexed
            results += SearchResult(
                HtmlExtractor.cleanText(match.groupValues[2]).ifBlank { url }, url,
                snippets.getOrNull(index).orEmpty())
        }
        return results.distinctBy { it.url }.take(10)
    }

    fun parseBing(html: String): List<SearchResult> {
        val results = mutableListOf<SearchResult>()
        Regex("""<li class="b_algo"[^>]*>(.*?)</li>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(html).forEach { block ->
                val link = Regex("""<h2[^>]*>\s*<a[^>]+href="([^"]+)"[^>]*>(.*?)</a>""",
                    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(block.groupValues[1]) ?: return@forEach
                val url = HtmlExtractor.decodeEntities(link.groupValues[1])
                if (!url.startsWith("http")) return@forEach
                val snippet = Regex("""<p[^>]*>(.*?)</p>""",
                    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(block.groupValues[1])?.groupValues?.get(1)
                    ?.let { HtmlExtractor.cleanText(it) }.orEmpty()
                results += SearchResult(HtmlExtractor.cleanText(link.groupValues[2]).ifBlank { url }, url, snippet)
            }
        return results.distinctBy { it.url }.take(10)
    }

    private fun unwrapDuckDuckGo(href: String): String? {
        val absolute = when {
            href.startsWith("//") -> "https:$href"
            href.startsWith("/") -> "https://duckduckgo.com$href"
            else -> href
        }
        val uri = runCatching { URI(absolute) }.getOrNull() ?: return null
        val uddg = uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("uddg=") }
            ?.substringAfter('=')?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        val target = uddg ?: absolute
        return target.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }
}

/** Cookie + CORS + security-header analysis of one response. */
data class CookieInfo(
    val name: String, val domain: String?, val path: String?,
    val secure: Boolean, val httpOnly: Boolean, val sameSite: String?
)
data class HeaderAnalysis(
    val securityHeaders: Map<String, String?>,
    val cookies: List<CookieInfo>,
    val corsAllowOrigin: String?,
    val corsAllowCredentials: Boolean,
    val server: String?,
    val contentType: String?,
    val findings: List<String>
) {
    fun render(): String = buildString {
        appendLine("الترويسات: Server=${server ?: "?"} • Content-Type=${contentType ?: "?"}")
        appendLine("ترويسات الأمان:")
        securityHeaders.forEach { (name, value) -> appendLine("- $name: ${value ?: "مفقودة"}") }
        appendLine("CORS: Allow-Origin=${corsAllowOrigin ?: "غير معلن"} • Credentials=$corsAllowCredentials")
        if (cookies.isNotEmpty()) {
            appendLine("الكوكيز (${cookies.size}):")
            cookies.forEach { cookie ->
                appendLine("- ${cookie.name} domain=${cookie.domain ?: "?"} path=${cookie.path ?: "/"} " +
                    "Secure=${cookie.secure} HttpOnly=${cookie.httpOnly} SameSite=${cookie.sameSite ?: "?"}")
            }
        }
        findings.forEach { appendLine("ملاحظة: $it") }
    }.trimEnd()
}

object HeaderAnalyzer {
    val SECURITY_HEADERS = listOf(
        "Strict-Transport-Security", "Content-Security-Policy", "X-Content-Type-Options",
        "X-Frame-Options", "Referrer-Policy", "Permissions-Policy"
    )

    fun analyze(headers: Map<String, List<String>>): HeaderAnalysis {
        fun first(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
        val security = SECURITY_HEADERS.associateWith { first(it) }
        val cookies = headers.entries
            .filter { it.key.equals("Set-Cookie", true) }
            .flatMap { it.value }.map(::parseCookie)
        val corsOrigin = first("Access-Control-Allow-Origin")
        val corsCredentials = first("Access-Control-Allow-Credentials")?.equals("true", true) == true
        val findings = mutableListOf<String>()
        security.filterValues { it == null }.keys.forEach { findings += "ترويسة أمان مفقودة: $it" }
        if (corsOrigin == "*" && corsCredentials) findings += "CORS خطير: Allow-Origin=* مع Credentials=true"
        else if (corsOrigin == "*") findings += "CORS مفتوح لأي أصل (Allow-Origin=*)"
        cookies.forEach { cookie ->
            if (!cookie.secure) findings += "كوكي ${cookie.name} بلا Secure"
            if (!cookie.httpOnly) findings += "كوكي ${cookie.name} بلا HttpOnly"
            if (cookie.sameSite == null) findings += "كوكي ${cookie.name} بلا SameSite"
        }
        return HeaderAnalysis(security, cookies, corsOrigin, corsCredentials,
            first("Server"), first("Content-Type"), findings)
    }

    fun parseCookie(raw: String): CookieInfo {
        val parts = raw.split(';').map(String::trim)
        val name = parts.firstOrNull()?.substringBefore('=')?.trim().orEmpty()
        val attrs = parts.drop(1).associate { part ->
            part.substringBefore('=').lowercase(Locale.ROOT) to part.substringAfter('=', "")
        }
        return CookieInfo(
            name = name,
            domain = attrs["domain"]?.takeIf(String::isNotBlank),
            path = attrs["path"]?.takeIf(String::isNotBlank),
            secure = "secure" in attrs,
            httpOnly = "httponly" in attrs,
            sameSite = attrs["samesite"]?.takeIf(String::isNotBlank)
        )
    }
}
