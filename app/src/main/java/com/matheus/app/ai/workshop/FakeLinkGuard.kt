package com.matheus.app.ai.workshop

/**
 * Guard against invented internal links/paths in agent messages and
 * rich cards. Models sometimes fabricate destinations such as
 * `matheus.app/auth/scope`, `matheus.workspace/agents`,
 * `[route.authorized.scope]` or a bare `route.provider.key`; none of
 * those exist, so they must never reach the user as if they were real
 * links. This complements [InternalIdCleanup] (UUIDs / tool names),
 * which does not look at links at all.
 *
 * Real links are untouched: official provider/GitHub pages and any
 * other genuine http(s) URL pass through byte-for-byte. Only the
 * invented internal forms below are removed:
 *  - fake Matheus/Matheux hosts (`matheus.app/...`,
 *    `matheus.workspace/...`, subdomains of them, with or without
 *    scheme) and fake schemes (`matheus://...`, `internal://...`);
 *  - internal route ids, bracketed (`[route.authorized.scope]`,
 *    `[screen.home]`, `[tool.internet]`) or bare (`route.provider.key`);
 *  - invented internal slash paths (`/auth/scope`, `workspace/...`,
 *    `auth/...`, `scope/...`);
 *  - Markdown links pointing at any of the above (the label is kept).
 *
 * Note: the real package id `com.matheus.app` in displayed agent text
 * is an internal identifier leak, so it is removed too. A real
 * deployment such as `matheus.github.io` / `matheus.vercel.app` is
 * not a fake host and is kept.
 */
enum class FakeLinkKind { FAKE_HOST, FAKE_SCHEME, INTERNAL_ROUTE, INTERNAL_PATH }

data class FakeLinkRemoval(val removed: String, val kind: FakeLinkKind)

data class FakeLinkResult(
    val text: String,
    val removed: List<FakeLinkRemoval>
) {
    val changed: Boolean get() = removed.isNotEmpty()
}

data class SanitizedCard(
    val card: RichCard,
    val removed: List<FakeLinkRemoval>
)

object FakeLinkGuard {

    /** Official domains whose links are always real (host suffix match). */
    val OFFICIAL_DOMAINS: Set<String> = setOf(
        "github.com", "gitlab.com",
        "openai.com", "anthropic.com", "google.com", "google.dev",
        "googleapis.com", "x.ai", "groq.com", "mistral.ai",
        "deepseek.com", "openrouter.ai", "together.ai", "together.xyz",
        "sambanova.ai", "nvidia.com", "huggingface.co",
        "cloudflare.com", "vercel.com", "netlify.com",
        "duckduckgo.com", "bing.com"
    )

    private val markdownLink = Regex("""\[([^\]]*)]\(([^)\s]+)\)""")

    private val bracketedInternalId = Regex(
        """[\[{<](?:route|screen|section|tool|button)\.[A-Za-z0-9]+(?:\.[A-Za-z0-9_-]+)*[\]}>]"""
    )

    private val fakeScheme = Regex(
        """(?<![\w.-])(?:matheus|matheux|internal)://[^\s<>"']+""",
        RegexOption.IGNORE_CASE
    )

    // The "/" in the lookbehind keeps a real URL whose path merely
    // contains a segment like "matheus.app" (github.com/u/matheus.app)
    // from being mangled: only a host-position match is fake.
    private val fakeHost = Regex(
        """(?<![\w./-])(?:https?://)?(?:www\.)?(?:[A-Za-z0-9-]+\.)*""" +
            """(?:matheus|matheux)\.(?:app|workspace|workshop|local|internal|home|chat|ai|dev|io|com|net|org|xyz|site|online|cloud|agents?)""" +
            """(?:\.[A-Za-z]{2,})*(?:/[^\s<>"']*)?""",
        RegexOption.IGNORE_CASE
    )

    private val bareRoute = Regex(
        """(?<![\w./-])route\.[a-z][a-z0-9_-]*(?:\.[a-z0-9_-]+)*"""
    )

    private val internalPath = Regex(
        """(?<![\w./-])/(?:auth|workspace|scope|route|agents|workshop|providers?)(?:/[A-Za-z0-9._~-]+)+""" +
            """|(?<![\w./-])(?:auth|workspace|scope)/[A-Za-z0-9._~-]+(?:/[A-Za-z0-9._~-]+)*"""
    )

    /** Trailing sentence punctuation is not part of a bare token. */
    private val trailingPunctuation = charArrayOf(
        '.', ',', '،', ';', '؛', ':', '!', '?', '؟', ')', ']', '}', '»', '"', '\''
    )

    /**
     * Remove invented internal links/paths from [text], returning the
     * cleaned text plus everything that was removed, in order. When
     * nothing is removed the original text is returned unchanged.
     */
    fun sanitize(text: String): FakeLinkResult {
        if (text.isEmpty()) return FakeLinkResult(text, emptyList())
        val removed = mutableListOf<FakeLinkRemoval>()
        var out = text

        // Markdown links to fake targets: keep a clean label, drop target.
        out = markdownLink.replace(out) { match ->
            val label = match.groupValues[1]
            val target = match.groupValues[2]
            val kind = fakeKindOf(target)
            if (kind == null) {
                match.value
            } else {
                removed += FakeLinkRemoval(target, kind)
                if (label.isBlank() || fakeKindOf(label.trim()) != null) "" else label
            }
        }

        out = strip(out, bracketedInternalId, FakeLinkKind.INTERNAL_ROUTE, removed, trimTrailing = false)
        out = strip(out, fakeScheme, FakeLinkKind.FAKE_SCHEME, removed, trimTrailing = true)
        out = strip(out, fakeHost, FakeLinkKind.FAKE_HOST, removed, trimTrailing = true)
        out = strip(out, bareRoute, FakeLinkKind.INTERNAL_ROUTE, removed, trimTrailing = true)
        out = strip(out, internalPath, FakeLinkKind.INTERNAL_PATH, removed, trimTrailing = true)

        if (removed.isEmpty()) return FakeLinkResult(text, emptyList())
        return FakeLinkResult(cleanup(out), removed)
    }

    /** Cleaned text only, for call sites that do not audit removals. */
    fun clean(text: String): String = sanitize(text).text

    /**
     * Sanitize a rich card: title/body text is cleaned and a fake
     * [RichCard.url] becomes null (the card renders without a link
     * instead of pointing at an invented destination). Official and
     * other real URLs are kept as-is.
     */
    fun sanitizeCard(card: RichCard): SanitizedCard {
        val removed = mutableListOf<FakeLinkRemoval>()
        val title = sanitize(card.title).also { removed += it.removed }
        val body = sanitize(card.body).also { removed += it.removed }
        var url = card.url
        val kind = url?.let { fakeKindOf(it.trim()) }
        if (url != null && kind != null) {
            removed += FakeLinkRemoval(url, kind)
            url = null
        }
        return SanitizedCard(
            card.copy(title = title.text, body = body.text, url = url),
            removed
        )
    }

    /** True when [token] (a URL, host, route id or path) is invented. */
    fun isFakeLink(token: String): Boolean = fakeKindOf(token.trim()) != null

    /** True when [url] points at an official provider/GitHub domain. */
    fun isOfficialLink(url: String): Boolean {
        val host = hostOf(url.trim()) ?: return false
        return OFFICIAL_DOMAINS.any { host == it || host.endsWith(".$it") }
    }

    private fun fakeKindOf(token: String): FakeLinkKind? {
        if (token.isEmpty() || isOfficialLink(token)) return null
        val bare = token.trim('[', ']', '{', '}', '<', '>', '(', ')')
        return when {
            fakeScheme.matches(bare) -> FakeLinkKind.FAKE_SCHEME
            fakeHost.matches(bare) -> FakeLinkKind.FAKE_HOST
            bracketedInternalId.matches(token) || bareRoute.matches(bare) ->
                FakeLinkKind.INTERNAL_ROUTE
            internalPath.matches(bare) -> FakeLinkKind.INTERNAL_PATH
            else -> null
        }
    }

    private fun hostOf(url: String): String? {
        val withoutScheme = url.substringAfter("://", url)
        val host = withoutScheme.substringBefore('/').substringBefore('?')
            .substringBefore('#').substringBefore(':').lowercase()
        return host.takeIf { it.contains('.') && it.none { c -> c.isWhitespace() } }
    }

    private fun strip(
        text: String,
        regex: Regex,
        kind: FakeLinkKind,
        removed: MutableList<FakeLinkRemoval>,
        trimTrailing: Boolean
    ): String = regex.replace(text) { match ->
        var token = match.value
        var suffix = ""
        if (trimTrailing) {
            val trimmed = token.trimEnd { it in trailingPunctuation }
            // A lone "/" left after trimming is not part of the token.
            val core = trimmed.trimEnd('/')
            suffix = token.removePrefix(core)
            token = core
        }
        if (token.isEmpty()) {
            match.value
        } else {
            removed += FakeLinkRemoval(token, kind)
            suffix
        }
    }

    /** Tidy the gaps a removal leaves behind, without touching lines. */
    private fun cleanup(text: String): String = text
        .replace(Regex("""\(\s*\)|\[\s*]"""), "")
        .replace(Regex("""[ \t]{2,}"""), " ")
        .replace(Regex("""[ \t]+([.،!؟:؛,])"""), "$1")
        .replace(Regex("""(?m)^[ \t]+"""), "")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()
}
