package com.matheus.app.ai.workshop

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.matheus.app.ai.AiHttpTransport
import com.matheus.app.ai.DefaultAiHttpTransport
import com.matheus.app.ai.maskApiKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * GitHub credentials for workshop agents. A Personal Access Token (or an
 * OAuth device-flow token) is stored AES-GCM encrypted with an Android
 * KeyStore key, exactly like ApiKeyVault in AiProviders.kt. The token value
 * is never logged, never put in a URL, and only ever sent in the
 * Authorization header to api.github.com / github.com.
 */
class GitHubTokenVault(context: Context) {
    private val prefs = context.getSharedPreferences("matheux_github", Context.MODE_PRIVATE)
    private val alias = "matheux-github-aes"
    private val versionPrefix = "v1:"

    private val key: SecretKey get() {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build()
        )
        return generator.generateKey()
    }

    private fun encrypt(value: String): String {
        // Android Keystore generates the GCM IV; caller-provided IVs are rejected.
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val blob = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return versionPrefix + Base64.getEncoder().encodeToString(blob)
    }

    private fun decrypt(encoded: String?): String? = encoded?.let {
        runCatching {
            val blob = Base64.getDecoder().decode(it.removePrefix(versionPrefix))
            require(blob.size > 12)
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.copyOfRange(0, 12)))
            }.doFinal(blob.copyOfRange(12, blob.size)).toString(Charsets.UTF_8)
        }.getOrNull()
    }

    private fun putSecret(prefKey: String, value: String) {
        val written = prefs.edit().putString(prefKey, encrypt(value)).commit()
        check(written) { "فشلت كتابة بيانات GitHub على القرص" }
        check(decrypt(prefs.getString(prefKey, null)) == value) { "حُفظ السر لكن تعذّرت قراءته للتحقق" }
    }

    /** Save a PAT entered by Aram in settings. Never overwrites with a blank/short value. */
    fun savePat(value: String) {
        val trimmed = value.trim()
        require(trimmed.length in 20..512) { "طول GitHub PAT غير صالح؛ لم يُغيَّر المحفوظ" }
        putSecret("pat", trimmed)
    }

    fun pat(): String? = decrypt(prefs.getString("pat", null))?.takeIf(String::isNotBlank)
    fun clearPat(): Boolean = prefs.edit().remove("pat").commit()

    /** Save the OAuth token obtained through the device flow. */
    fun saveOAuthToken(value: String) {
        val trimmed = value.trim()
        require(trimmed.length in 10..512) { "توكن OAuth غير صالح" }
        putSecret("oauth", trimmed)
    }

    fun oauthToken(): String? = decrypt(prefs.getString("oauth", null))?.takeIf(String::isNotBlank)
    fun clearOAuthToken(): Boolean = prefs.edit().remove("oauth").commit()

    /** The user's own OAuth app client_id (public identifier, not a secret). */
    fun saveClientId(value: String) {
        val trimmed = value.trim()
        require(trimmed.matches(Regex("[A-Za-z0-9_.-]{8,64}"))) { "client_id غير صالح" }
        prefs.edit().putString("client_id", trimmed).commit()
    }

    fun clientId(): String? = prefs.getString("client_id", null)?.takeIf(String::isNotBlank)
    fun clearClientId(): Boolean = prefs.edit().remove("client_id").commit()

    /** Active token: OAuth first, then PAT. Null when Aram has not connected GitHub. */
    fun token(): String? = oauthToken() ?: pat()
    fun hasToken(): Boolean = token() != null

    /** "OAuth" / "PAT" / "غير متصل" — for UI status without exposing the token. */
    fun source(): String = when {
        oauthToken() != null -> "OAuth"
        pat() != null -> "PAT"
        else -> "غير متصل"
    }

    fun masked(): String = maskApiKey(token())
}

/** One GitHub HTTP request. [redacted] is the only form allowed in logs/reports. */
data class GitHubRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String? = null
) {
    fun redacted(): String = buildString {
        append("$method $url")
        headers.forEach { (name, value) ->
            append("\n$name: ${if (name.equals("Authorization", true)) "Bearer ••••" else value}")
        }
        if (body != null) append("\n$body")
    }
}

/**
 * Pure GitHub REST request builders (unit-testable, no I/O). The token only
 * ever appears in the Authorization header — never in URLs or bodies.
 */
object GitHubRequests {
    const val API_BASE = "https://api.github.com"
    const val API_VERSION = "2022-11-28"

    private val ownerRepoRegex = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}")

    fun headers(token: String): Map<String, String> = mapOf(
        "Accept" to "application/vnd.github+json",
        "Authorization" to "Bearer $token",
        "X-GitHub-Api-Version" to API_VERSION,
        "User-Agent" to "Matheus-Matheux"
    )

    private fun requireOwnerRepo(owner: String, repo: String) {
        require(owner.matches(ownerRepoRegex)) { "مالك المستودع غير صالح" }
        require(repo.matches(ownerRepoRegex)) { "اسم المستودع غير صالح" }
    }

    private fun requireBranch(branch: String) {
        require(branch.isNotBlank() && branch.length <= 200 &&
            !branch.contains("..") && !branch.contains(" ") &&
            !branch.startsWith("/") && !branch.endsWith("/") && !branch.endsWith(".lock")) {
            "اسم الفرع غير صالح"
        }
    }

    private fun requirePath(path: String) {
        require(path.isNotBlank() && path.length <= 500 && !path.startsWith("/") &&
            path.split('/').none { it == ".." || it.isEmpty() }) { "مسار الملف غير صالح" }
    }

    private fun enc(segment: String): String =
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    private fun encPath(path: String): String = path.split('/').joinToString("/") { enc(it) }

    fun user(token: String): GitHubRequest =
        GitHubRequest("GET", "$API_BASE/user", headers(token))

    fun repos(token: String, page: Int = 1, perPage: Int = 100): GitHubRequest =
        GitHubRequest(
            "GET",
            "$API_BASE/user/repos?per_page=${perPage.coerceIn(1, 100)}&page=${page.coerceAtLeast(1)}&sort=updated",
            headers(token)
        )

    fun contents(token: String, owner: String, repo: String, path: String, ref: String? = null): GitHubRequest {
        requireOwnerRepo(owner, repo); requirePath(path)
        val query = if (ref.isNullOrBlank()) "" else "?ref=${enc(ref)}"
        return GitHubRequest("GET", "$API_BASE/repos/$owner/$repo/contents/${encPath(path)}$query", headers(token))
    }

    fun tree(token: String, owner: String, repo: String, treeShaOrBranch: String): GitHubRequest {
        requireOwnerRepo(owner, repo); requireBranch(treeShaOrBranch)
        return GitHubRequest(
            "GET",
            "$API_BASE/repos/$owner/$repo/git/trees/${encPath(treeShaOrBranch)}?recursive=1",
            headers(token)
        )
    }

    fun ref(token: String, owner: String, repo: String, branch: String): GitHubRequest {
        requireOwnerRepo(owner, repo); requireBranch(branch)
        return GitHubRequest("GET", "$API_BASE/repos/$owner/$repo/git/ref/heads/${encPath(branch)}", headers(token))
    }

    fun createRef(token: String, owner: String, repo: String, branch: String, sha: String): GitHubRequest {
        requireOwnerRepo(owner, repo); requireBranch(branch)
        require(sha.matches(Regex("[0-9a-fA-F]{7,64}"))) { "SHA غير صالح" }
        val body = JSONObject().put("ref", "refs/heads/$branch").put("sha", sha).toString()
        return GitHubRequest("POST", "$API_BASE/repos/$owner/$repo/git/refs", headers(token), body)
    }

    fun putContents(
        token: String, owner: String, repo: String, path: String,
        message: String, content: String, branch: String, existingSha: String? = null
    ): GitHubRequest {
        requireOwnerRepo(owner, repo); requirePath(path); requireBranch(branch)
        val body = JSONObject().apply {
            put("message", message.ifBlank { "Update $path via Matheus workshop" })
            put("content", Base64.getEncoder().encodeToString(content.toByteArray(Charsets.UTF_8)))
            put("branch", branch)
            if (!existingSha.isNullOrBlank()) put("sha", existingSha)
        }.toString()
        return GitHubRequest("PUT", "$API_BASE/repos/$owner/$repo/contents/${encPath(path)}", headers(token), body)
    }

    fun commit(token: String, owner: String, repo: String, sha: String): GitHubRequest {
        requireOwnerRepo(owner, repo)
        require(sha.matches(Regex("[0-9a-fA-F]{7,64}"))) { "SHA غير صالح" }
        return GitHubRequest("GET", "$API_BASE/repos/$owner/$repo/git/commits/$sha", headers(token))
    }

    /** Git Data API tree with inline file contents, based on [baseTreeSha]. */
    fun createTree(
        token: String, owner: String, repo: String,
        baseTreeSha: String, files: Map<String, String>
    ): GitHubRequest {
        requireOwnerRepo(owner, repo)
        require(files.isNotEmpty()) { "لا ملفات للكوميت" }
        val entries = JSONArray()
        files.forEach { (path, content) ->
            requirePath(path)
            entries.put(JSONObject()
                .put("path", path).put("mode", "100644").put("type", "blob")
                .put("content", content))
        }
        val body = JSONObject().put("base_tree", baseTreeSha).put("tree", entries).toString()
        return GitHubRequest("POST", "$API_BASE/repos/$owner/$repo/git/trees", headers(token), body)
    }

    fun createCommit(
        token: String, owner: String, repo: String,
        message: String, treeSha: String, parentSha: String
    ): GitHubRequest {
        requireOwnerRepo(owner, repo)
        val body = JSONObject()
            .put("message", message.ifBlank { "Commit via Matheus workshop" })
            .put("tree", treeSha)
            .put("parents", JSONArray().put(parentSha))
            .toString()
        return GitHubRequest("POST", "$API_BASE/repos/$owner/$repo/git/commits", headers(token), body)
    }

    fun updateRef(token: String, owner: String, repo: String, branch: String, sha: String): GitHubRequest {
        requireOwnerRepo(owner, repo); requireBranch(branch)
        val body = JSONObject().put("sha", sha).put("force", false).toString()
        return GitHubRequest(
            "PATCH", "$API_BASE/repos/$owner/$repo/git/refs/heads/${encPath(branch)}",
            headers(token), body
        )
    }

    fun createPull(
        token: String, owner: String, repo: String,
        title: String, head: String, base: String, bodyText: String
    ): GitHubRequest {
        requireOwnerRepo(owner, repo); requireBranch(head); requireBranch(base)
        require(title.isNotBlank()) { "عنوان PR فارغ" }
        val body = JSONObject()
            .put("title", title).put("head", head).put("base", base).put("body", bodyText)
            .toString()
        return GitHubRequest("POST", "$API_BASE/repos/$owner/$repo/pulls", headers(token), body)
    }

    /** OAuth device flow step 1: request a device/user code for Aram's own OAuth app. */
    fun deviceCode(clientId: String, scope: String = "repo"): GitHubRequest {
        require(clientId.isNotBlank()) { GitHubAuthHelp.NO_CLIENT_ID }
        val body = JSONObject().put("client_id", clientId.trim()).put("scope", scope).toString()
        return GitHubRequest(
            "POST", "https://github.com/login/device/code",
            mapOf("Accept" to "application/json", "User-Agent" to "Matheus-Matheux"), body
        )
    }

    /** OAuth device flow step 2: poll for the access token. */
    fun deviceToken(clientId: String, deviceCode: String): GitHubRequest {
        require(clientId.isNotBlank() && deviceCode.isNotBlank()) { "بيانات device flow ناقصة" }
        val body = JSONObject()
            .put("client_id", clientId.trim())
            .put("device_code", deviceCode)
            .put("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .toString()
        return GitHubRequest(
            "POST", "https://github.com/login/oauth/access_token",
            mapOf("Accept" to "application/json", "User-Agent" to "Matheus-Matheux"), body
        )
    }
}

object GitHubAuthHelp {
    const val NO_CLIENT_ID: String =
        "لا يوجد client_id لتطبيق OAuth خاص بك؛ المسار المتاح هو Personal Access Token (PAT): " +
            "أنشئه من GitHub ← Settings ← Developer settings ← Personal access tokens " +
            "(صلاحيات repo) والصقه في إعدادات Matheus، وسيُحفظ مشفراً. " +
            "أو أنشئ OAuth App خاصاً بك وفعّل Device Flow ثم أدخل client_id هنا."
    const val NO_TOKEN: String =
        "GitHub غير متصل: لا PAT ولا توكن OAuth محفوظ. أضف PAT من الإعدادات أو أكمل device flow أولاً؛ لم يُنفَّذ أي طلب."
}

data class GitHubAccount(val login: String, val name: String?, val htmlUrl: String?)
data class GitHubRepo(
    val fullName: String, val isPrivate: Boolean, val defaultBranch: String,
    val htmlUrl: String?, val description: String?
)
data class GitHubPull(val number: Int, val htmlUrl: String?, val title: String)
data class DeviceCode(
    val deviceCode: String, val userCode: String, val verificationUri: String,
    val expiresInSeconds: Int, val intervalSeconds: Int
)

sealed interface DeviceTokenResult {
    data class Success(val token: String) : DeviceTokenResult
    data object Pending : DeviceTokenResult
    data object SlowDown : DeviceTokenResult
    data object Expired : DeviceTokenResult
    data object Denied : DeviceTokenResult
    data class Error(val message: String) : DeviceTokenResult
}

/** Pure parsers for GitHub responses; never echo a token back. */
object GitHubParsing {
    /** GitHub returns JSON null for absent fields; optString would render it as "null". */
    private fun JSONObject.nullableString(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)

    fun account(json: JSONObject): GitHubAccount = GitHubAccount(
        login = json.optString("login"),
        name = json.nullableString("name"),
        htmlUrl = json.nullableString("html_url")
    )

    fun repos(body: String): List<GitHubRepo> {
        val array = JSONArray(body)
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            GitHubRepo(
                fullName = item.optString("full_name"),
                isPrivate = item.optBoolean("private", false),
                defaultBranch = item.optString("default_branch", "main"),
                htmlUrl = item.nullableString("html_url"),
                description = item.nullableString("description")
            )
        }.filter { it.fullName.isNotBlank() }
    }

    /** Decoded text of a Contents API file response; null for directories/binaries. */
    fun contentText(json: JSONObject): String? {
        if (json.optString("type") != "file") return null
        val encoded = json.optString("content").replace("\n", "").replace("\r", "")
        if (encoded.isBlank()) return ""
        return runCatching {
            Base64.getDecoder().decode(encoded).toString(Charsets.UTF_8)
        }.getOrNull()
    }

    fun treePaths(json: JSONObject): List<String> {
        val array = json.optJSONArray("tree") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val path = item.optString("path")
            if (path.isBlank()) null
            else if (item.optString("type") == "tree") "$path/" else path
        }
    }

    fun refSha(json: JSONObject): String? =
        json.optJSONObject("object")?.optString("sha")?.takeIf(String::isNotBlank)

    fun commitTreeSha(json: JSONObject): String? =
        json.optJSONObject("tree")?.optString("sha")?.takeIf(String::isNotBlank)

    fun pull(json: JSONObject): GitHubPull = GitHubPull(
        number = json.optInt("number", 0),
        htmlUrl = json.nullableString("html_url"),
        title = json.optString("title")
    )

    fun deviceCode(json: JSONObject): DeviceCode? {
        val device = json.optString("device_code").takeIf(String::isNotBlank) ?: return null
        return DeviceCode(
            deviceCode = device,
            userCode = json.optString("user_code"),
            verificationUri = json.optString("verification_uri", "https://github.com/login/device"),
            expiresInSeconds = json.optInt("expires_in", 900),
            intervalSeconds = json.optInt("interval", 5).coerceAtLeast(1)
        )
    }

    fun deviceToken(json: JSONObject): DeviceTokenResult {
        val token = json.optString("access_token").takeIf(String::isNotBlank)
        if (token != null) return DeviceTokenResult.Success(token)
        return when (json.optString("error")) {
            "authorization_pending" -> DeviceTokenResult.Pending
            "slow_down" -> DeviceTokenResult.SlowDown
            "expired_token" -> DeviceTokenResult.Expired
            "access_denied" -> DeviceTokenResult.Denied
            else -> DeviceTokenResult.Error(
                json.optString("error_description").ifBlank { json.optString("error", "خطأ غير معروف") }
            )
        }
    }

    /** GitHub's own error message, with any token occurrence scrubbed out. */
    fun errorMessage(body: String, token: String?): String {
        val message = runCatching { JSONObject(body).optString("message") }.getOrNull()
            ?.takeIf(String::isNotBlank) ?: body.take(300)
        return if (token.isNullOrBlank()) message else message.replace(token, "••••")
    }
}

/**
 * Real GitHub REST client for workshop agents. Reads run immediately;
 * every write (branch/commit/PR) first passes [PermissionGate] so Aram
 * approves it explicitly. Failures are honest Arabic errors — no fake
 * success, and the token never appears in messages.
 */
class GitHubClient(
    private val tokenProvider: () -> String?,
    private val transport: AiHttpTransport = DefaultAiHttpTransport,
    private val permission: suspend (agentId: String, action: String, detail: String) -> Boolean =
        { agentId, action, detail -> PermissionGate.shared.requestPermission(agentId, action, detail) },
    private val onTokenObtained: (String) -> Unit = {}
) {
    fun hasToken(): Boolean = !tokenProvider().isNullOrBlank()

    private suspend fun execute(request: GitHubRequest): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val response = transport.execute(request.method, request.url, request.headers, request.body)
            if (response.code in 200..299) response.body
            else error(arabicGitHubError(response.code, response.body, tokenProvider()))
        }
    }

    private fun tokenOrFail(): String =
        tokenProvider()?.takeIf(String::isNotBlank) ?: error(GitHubAuthHelp.NO_TOKEN)

    private suspend fun requirePermission(agentId: String, action: String, detail: String) {
        if (!permission(agentId, action, detail)) {
            error("رفض المستخدم إذن $action؛ لم يُنفَّذ أي تغيير على GitHub.")
        }
    }

    /** GET /user — verify the saved token really works and whose account it is. */
    suspend fun verifyAccount(): Result<GitHubAccount> = runCatching {
        val body = execute(GitHubRequests.user(tokenOrFail())).getOrThrow()
        GitHubParsing.account(JSONObject(body))
    }

    suspend fun listRepos(): Result<List<GitHubRepo>> = runCatching {
        val body = execute(GitHubRequests.repos(tokenOrFail())).getOrThrow()
        GitHubParsing.repos(body)
    }

    suspend fun readFile(owner: String, repo: String, path: String, ref: String? = null): Result<String> =
        runCatching {
            val body = execute(GitHubRequests.contents(tokenOrFail(), owner, repo, path, ref)).getOrThrow()
            GitHubParsing.contentText(JSONObject(body))
                ?: error("المسار $path ليس ملفاً نصياً قابلاً للقراءة")
        }

    suspend fun listTree(owner: String, repo: String, branch: String): Result<List<String>> = runCatching {
        val body = execute(GitHubRequests.tree(tokenOrFail(), owner, repo, branch)).getOrThrow()
        GitHubParsing.treePaths(JSONObject(body))
    }

    /** Create [newBranch] from [fromBranch]. Write: needs user permission. */
    suspend fun createBranch(
        agentId: String, owner: String, repo: String, newBranch: String, fromBranch: String
    ): Result<String> = runCatching {
        val token = tokenOrFail()
        requirePermission(agentId, "github_branch", "إنشاء فرع $newBranch في $owner/$repo من $fromBranch")
        val refBody = execute(GitHubRequests.ref(token, owner, repo, fromBranch)).getOrThrow()
        val sha = GitHubParsing.refSha(JSONObject(refBody))
            ?: error("تعذّر إيجاد الفرع $fromBranch في $owner/$repo")
        execute(GitHubRequests.createRef(token, owner, repo, newBranch, sha)).getOrThrow()
        "أُنشئ الفرع $newBranch في $owner/$repo من $fromBranch (${sha.take(7)})"
    }

    /**
     * Commit one or more files to [branch] as a single commit via the
     * Git Data API (tree → commit → ref update, never force). Write: gated.
     */
    suspend fun commitFiles(
        agentId: String, owner: String, repo: String, branch: String,
        files: Map<String, String>, message: String
    ): Result<String> = runCatching {
        val token = tokenOrFail()
        require(files.isNotEmpty()) { "لا ملفات للكوميت" }
        requirePermission(
            agentId, "github_commit",
            "كوميت ${files.size} ملف (${files.keys.joinToString(", ")}) إلى $owner/$repo@$branch: $message"
        )
        val refBody = execute(GitHubRequests.ref(token, owner, repo, branch)).getOrThrow()
        val parentSha = GitHubParsing.refSha(JSONObject(refBody))
            ?: error("تعذّر إيجاد الفرع $branch في $owner/$repo")
        val commitBody = execute(GitHubRequests.commit(token, owner, repo, parentSha)).getOrThrow()
        val baseTree = GitHubParsing.commitTreeSha(JSONObject(commitBody))
            ?: error("تعذّرت قراءة شجرة الكوميت الحالي")
        val treeBody = execute(GitHubRequests.createTree(token, owner, repo, baseTree, files)).getOrThrow()
        val treeSha = JSONObject(treeBody).optString("sha").takeIf(String::isNotBlank)
            ?: error("تعذّر إنشاء شجرة الكوميت")
        val newCommitBody = execute(
            GitHubRequests.createCommit(token, owner, repo, message, treeSha, parentSha)
        ).getOrThrow()
        val newSha = JSONObject(newCommitBody).optString("sha").takeIf(String::isNotBlank)
            ?: error("تعذّر إنشاء الكوميت")
        execute(GitHubRequests.updateRef(token, owner, repo, branch, newSha)).getOrThrow()
        "تم كوميت ${files.size} ملف إلى $owner/$repo@$branch (${newSha.take(7)})"
    }

    /** Single-file commit via the Contents API (creates or updates). Write: gated. */
    suspend fun commitFile(
        agentId: String, owner: String, repo: String, branch: String,
        path: String, content: String, message: String
    ): Result<String> = runCatching {
        val token = tokenOrFail()
        requirePermission(agentId, "github_commit", "كوميت $path إلى $owner/$repo@$branch: $message")
        val existingSha = execute(GitHubRequests.contents(token, owner, repo, path, branch))
            .getOrNull()?.let { runCatching { JSONObject(it).optString("sha") }.getOrNull() }
            ?.takeIf(String::isNotBlank)
        val body = execute(
            GitHubRequests.putContents(token, owner, repo, path, message, content, branch, existingSha)
        ).getOrThrow()
        val sha = runCatching {
            JSONObject(body).optJSONObject("commit")?.optString("sha")
        }.getOrNull()?.takeIf(String::isNotBlank)
        "تم كوميت $path إلى $owner/$repo@$branch" + (sha?.let { " (${it.take(7)})" } ?: "")
    }

    /** Open a pull request. Write: needs user permission. */
    suspend fun openPullRequest(
        agentId: String, owner: String, repo: String,
        title: String, head: String, base: String, bodyText: String
    ): Result<GitHubPull> = runCatching {
        val token = tokenOrFail()
        requirePermission(agentId, "github_pr", "فتح PR في $owner/$repo: $title ($head ← $base)")
        val body = execute(
            GitHubRequests.createPull(token, owner, repo, title, head, base, bodyText)
        ).getOrThrow()
        GitHubParsing.pull(JSONObject(body))
    }

    /**
     * OAuth device flow with Aram's own OAuth app [clientId]: returns the
     * user code + verification URL to show him, then [pollDeviceToken]
     * waits for his approval on github.com. Without a client_id this fails
     * honestly and explains the PAT path.
     */
    suspend fun startDeviceFlow(clientId: String?): Result<DeviceCode> = runCatching {
        val id = clientId?.takeIf(String::isNotBlank) ?: error(GitHubAuthHelp.NO_CLIENT_ID)
        val body = execute(GitHubRequests.deviceCode(id)).getOrThrow()
        GitHubParsing.deviceCode(JSONObject(body))
            ?: error("رد GitHub بلا device_code: ${GitHubParsing.errorMessage(body, null)}")
    }

    /** Poll until Aram approves on github.com, the code expires, or he denies. */
    suspend fun pollDeviceToken(
        clientId: String,
        device: DeviceCode,
        sleeper: suspend (Long) -> Unit = { delay(it) }
    ): Result<String> = runCatching {
        var intervalSeconds = device.intervalSeconds
        var waitedSeconds = 0
        while (waitedSeconds <= device.expiresInSeconds) {
            sleeper(intervalSeconds * 1000L)
            waitedSeconds += intervalSeconds
            val body = execute(GitHubRequests.deviceToken(clientId, device.deviceCode)).getOrThrow()
            when (val result = GitHubParsing.deviceToken(JSONObject(body))) {
                is DeviceTokenResult.Success -> {
                    onTokenObtained(result.token)
                    return@runCatching result.token
                }
                DeviceTokenResult.Pending -> Unit
                DeviceTokenResult.SlowDown -> intervalSeconds += 5
                DeviceTokenResult.Expired -> error("انتهت صلاحية كود الجهاز؛ ابدأ device flow من جديد.")
                DeviceTokenResult.Denied -> error("رفض المستخدم تفويض OAuth على GitHub.")
                is DeviceTokenResult.Error -> error("فشل device flow: ${result.message}")
            }
        }
        error("انتهت مهلة device flow دون موافقة؛ لم يُحفظ أي توكن.")
    }

    companion object {
        fun fromVault(
            vault: GitHubTokenVault,
            gate: PermissionGate = PermissionGate.shared,
            transport: AiHttpTransport = DefaultAiHttpTransport
        ): GitHubClient = GitHubClient(
            tokenProvider = { vault.token() },
            transport = transport,
            permission = { agentId, action, detail -> gate.requestPermission(agentId, action, detail) },
            onTokenObtained = { token -> vault.saveOAuthToken(token) }
        )

        fun arabicGitHubError(code: Int, body: String, token: String?): String {
            val detail = GitHubParsing.errorMessage(body, token)
            return when (code) {
                401 -> "توكن GitHub مرفوض (401)؛ تحقق من PAT/التفويض المحفوظ. $detail"
                403 -> "GitHub رفض الطلب (403)؛ قد تنقص صلاحيات التوكن أو بلغت حد الطلبات. $detail"
                404 -> "غير موجود على GitHub (404)؛ تحقق من المستودع/المسار/الفرع وصلاحية التوكن. $detail"
                409 -> "تعارض على GitHub (409)؛ الفرع تحرّك منذ القراءة، أعد المحاولة. $detail"
                422 -> "GitHub رفض البيانات (422). $detail"
                in 500..599 -> "خادم GitHub غير متاح مؤقتاً ($code). $detail"
                else -> "فشل طلب GitHub (HTTP $code). $detail"
            }
        }
    }
}

/**
 * Agent-facing GitHub tools for the workshop tool loop. Read tools run
 * directly; write tools route through the client's permission gate.
 * Output is plain text for the agent transcript; errors are honest.
 */
object GitHubTools {
    val TOOL_NAMES = setOf(
        "github_user", "github_repos", "github_read", "github_tree",
        "github_branch", "github_commit", "github_pr"
    )

    fun specForPrompt(): String = """
        أدوات GitHub (إن كان الحساب متصلاً؛ الكتابات تتطلب موافقة آرام):
        - github_user {} التحقق من الحساب المتصل
        - github_repos {} قائمة مستودعات الحساب
        - github_read {"owner":"..","repo":"..","path":"..","ref":"فرع اختياري"} قراءة ملف
        - github_tree {"owner":"..","repo":"..","branch":"main"} شجرة ملفات المستودع
        - github_branch {"owner":"..","repo":"..","branch":"جديد","from":"main"} إنشاء فرع (إذن)
        - github_commit {"owner":"..","repo":"..","branch":"..","path":"..","content":"..","message":".."} كوميت ملف (إذن)
        - github_pr {"owner":"..","repo":"..","title":"..","head":"..","base":"main","body":".."} فتح PR (إذن)
    """.trimIndent()

    suspend fun execute(
        client: GitHubClient?,
        agentId: String,
        tool: String,
        args: Map<String, String>
    ): String {
        if (client == null || !client.hasToken()) return GitHubAuthHelp.NO_TOKEN
        fun arg(name: String): String = args[name]?.takeIf(String::isNotBlank)
            ?: error("وسيط $name مفقود لأداة $tool")
        return runCatching {
            when (tool) {
                "github_user" -> client.verifyAccount().getOrThrow().let {
                    "حساب GitHub المتصل: ${it.login}" +
                        (it.name?.let { name -> " ($name)" } ?: "") +
                        (it.htmlUrl?.let { url -> " — $url" } ?: "")
                }
                "github_repos" -> client.listRepos().getOrThrow().let { repos ->
                    if (repos.isEmpty()) "لا مستودعات ظاهرة لهذا التوكن."
                    else repos.joinToString("\n") { repo ->
                        "${repo.fullName} [${if (repo.isPrivate) "خاص" else "عام"}] فرع افتراضي: ${repo.defaultBranch}" +
                            (repo.description?.let { " — $it" } ?: "")
                    }
                }
                "github_read" -> client.readFile(
                    arg("owner"), arg("repo"), arg("path"), args["ref"]?.takeIf(String::isNotBlank)
                ).getOrThrow().take(12_000)
                "github_tree" -> client.listTree(
                    arg("owner"), arg("repo"), args["branch"]?.takeIf(String::isNotBlank) ?: "main"
                ).getOrThrow().take(300).joinToString("\n").ifBlank { "شجرة فارغة" }
                "github_branch" -> client.createBranch(
                    agentId, arg("owner"), arg("repo"), arg("branch"),
                    args["from"]?.takeIf(String::isNotBlank) ?: "main"
                ).getOrThrow()
                "github_commit" -> {
                    val filesJson = args["files"]?.takeIf(String::isNotBlank)
                    if (filesJson != null) {
                        val parsed = JSONObject(filesJson)
                        val files = parsed.keys().asSequence()
                            .associateWith { path -> parsed.optString(path) }
                        client.commitFiles(
                            agentId, arg("owner"), arg("repo"), arg("branch"), files,
                            args["message"]?.takeIf(String::isNotBlank) ?: "Commit via Matheus workshop"
                        ).getOrThrow()
                    } else {
                        client.commitFile(
                            agentId, arg("owner"), arg("repo"), arg("branch"),
                            arg("path"), args["content"] ?: error("وسيط content مفقود"),
                            args["message"]?.takeIf(String::isNotBlank) ?: "Commit via Matheus workshop"
                        ).getOrThrow()
                    }
                }
                "github_pr" -> client.openPullRequest(
                    agentId, arg("owner"), arg("repo"), arg("title"), arg("head"),
                    args["base"]?.takeIf(String::isNotBlank) ?: "main",
                    args["body"].orEmpty()
                ).getOrThrow().let { pull ->
                    "فُتح PR #${pull.number}: ${pull.title}" + (pull.htmlUrl?.let { " — $it" } ?: "")
                }
                else -> "أداة GitHub غير معروفة: $tool"
            }
        }.getOrElse { error -> "خطأ GitHub: ${error.message ?: error.javaClass.simpleName}" }
    }
}
