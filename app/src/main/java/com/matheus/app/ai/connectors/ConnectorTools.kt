package com.matheus.app.ai.connectors

import com.matheus.app.ai.workshop.CardAction
import com.matheus.app.ai.workshop.GitHubClient
import com.matheus.app.ai.workshop.GitHubTokenVault
import com.matheus.app.ai.workshop.GitHubTools
import com.matheus.app.ai.workshop.PermissionGate
import com.matheus.app.ai.workshop.RichCard
import com.matheus.app.ai.workshop.RichCardType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/**
 * سجل أدوات الموصّلات للوكلاء (بند 2): قراءات مباشرة، وكتابات لا
 * تمرّ إلا بإذن آرام عبر [PermissionGate] القائم. كل أداة طلب رسمي
 * حقيقي يُبنى نقياً في [ConnectorToolRequests] ويُنفَّذ عبر
 * [ConnectorExecutor] ببيانات آرام المحفوظة مشفرة؛ الرد يُنقّى من
 * أي سر ويُقصّ قبل أن يصل الوكيل. GitHub يبقى بأدواته القائمة
 * ([GitHubTools]) ولا يُكرَّر هنا.
 *
 * دمج المنسّق في حلقة أدوات الورشة (WorkshopProjects، ملف مسار آخر):
 * 1. ALLOWED_TOOLS += ConnectorTools.TOOL_NAMES
 * 2. في specForPrompt: سطر ${'$'}{ConnectorTools.specForPrompt()}
 * 3. فرع إرسال: in ConnectorTools.TOOL_NAMES ->
 *        ConnectorTools.execute(context, agent.id, call.tool, args)
 * وبطاقة التوصيل داخل المحادثة: [ConnectorTools.connectCard] تعيد
 * RichCard قائمة (ACCOUNT_CONNECT) تُعرض بآلية البطاقات الحالية.
 */

data class ConnectorToolDef(
    val name: String,
    val connectorId: String,
    val write: Boolean,
    val descriptionAr: String,
    val argsAr: String
)

object ConnectorTools {
    val tools: List<ConnectorToolDef> = listOf(
        // Gmail / Google
        ConnectorToolDef("gmail_search", "gmail", false, "بحث في بريد Gmail", "{\"query\":\"بحث\",\"max\":\"10\"}"),
        ConnectorToolDef("gmail_read", "gmail", false, "قراءة رسالة Gmail بمعرّفها", "{\"id\":\"معرّف الرسالة\"}"),
        ConnectorToolDef("gmail_send", "gmail", true, "إرسال بريد Gmail (إذن)", "{\"to\":\"بريد\",\"subject\":\"عنوان\",\"body\":\"نص\"}"),
        ConnectorToolDef("calendar_list", "google_calendar", false, "أحداث تقويم Google القادمة", "{\"max\":\"10\"}"),
        ConnectorToolDef("calendar_create", "google_calendar", true, "إنشاء حدث تقويم (إذن)", "{\"title\":\"عنوان\",\"start\":\"2026-12-21T10:00:00+03:00\",\"end\":\"2026-12-21T11:00:00+03:00\"}"),
        ConnectorToolDef("drive_list", "google_drive", false, "ملفات Google Drive", "{\"query\":\"بحث اختياري\",\"max\":\"20\"}"),
        ConnectorToolDef("docs_read", "google_docs", false, "قراءة مستند Google Docs", "{\"document_id\":\"معرّف المستند\"}"),
        ConnectorToolDef("docs_create", "google_docs", true, "إنشاء مستند Google Docs (إذن)", "{\"title\":\"عنوان\"}"),
        ConnectorToolDef("sheets_read", "google_sheets", false, "قراءة نطاق من Google Sheets", "{\"spreadsheet_id\":\"معرّف\",\"range\":\"Sheet1!A1:D20\"}"),
        ConnectorToolDef("sheets_append", "google_sheets", true, "إضافة صف لجدول Sheets (إذن)", "{\"spreadsheet_id\":\"معرّف\",\"range\":\"Sheet1\",\"values\":\"قيم مفصولة بفواصل\"}"),
        ConnectorToolDef("tasks_list", "google_tasks", false, "قوائم Google Tasks ومهام أول قائمة", "{}"),
        ConnectorToolDef("tasks_create", "google_tasks", true, "إضافة مهمة Google Tasks (إذن)", "{\"title\":\"المهمة\",\"list_id\":\"اختياري\"}"),
        ConnectorToolDef("youtube_search", "youtube", false, "بحث يوتيوب", "{\"query\":\"بحث\",\"max\":\"10\"}"),
        // Microsoft / إنتاجية
        ConnectorToolDef("outlook_me", "outlook", false, "حساب Microsoft المتصل", "{}"),
        ConnectorToolDef("outlook_send", "outlook", true, "إرسال بريد Outlook (إذن)", "{\"to\":\"بريد\",\"subject\":\"عنوان\",\"body\":\"نص\"}"),
        ConnectorToolDef("notion_search", "notion", false, "بحث Notion", "{\"query\":\"بحث\"}"),
        ConnectorToolDef("notion_create_page", "notion", true, "إنشاء صفحة Notion (إذن)", "{\"parent_id\":\"معرّف صفحة/قاعدة أب\",\"title\":\"عنوان\"}"),
        ConnectorToolDef("dropbox_account", "dropbox", false, "حساب Dropbox", "{}"),
        ConnectorToolDef("airtable_bases", "airtable", false, "قواعد Airtable", "{}"),
        ConnectorToolDef("todoist_projects", "todoist", false, "مشاريع Todoist", "{}"),
        ConnectorToolDef("todoist_create", "todoist", true, "إضافة مهمة Todoist (إذن)", "{\"content\":\"المهمة\"}"),
        ConnectorToolDef("trello_boards", "trello", false, "لوحات Trello", "{}"),
        ConnectorToolDef("asana_me", "asana", false, "حساب Asana", "{}"),
        ConnectorToolDef("linear_viewer", "linear", false, "حساب Linear", "{}"),
        ConnectorToolDef("jira_myself", "jira", false, "حساب Jira", "{}"),
        ConnectorToolDef("gitlab_projects", "gitlab", false, "مشاريع GitLab", "{}"),
        ConnectorToolDef("wordpress_me", "wordpress", false, "حساب ووردبريس", "{}"),
        ConnectorToolDef("supabase_tables", "supabase", false, "جداول Supabase المكشوفة عبر REST", "{}"),
        ConnectorToolDef("vercel_projects", "vercel", false, "مشاريع Vercel", "{}"),
        ConnectorToolDef("cloudflare_zones", "cloudflare", false, "مناطق Cloudflare", "{}"),
        // تواصل
        ConnectorToolDef("slack_channels", "slack", false, "قنوات Slack", "{}"),
        ConnectorToolDef("slack_post", "slack", true, "نشر رسالة Slack (إذن)", "{\"channel\":\"C…\",\"text\":\"نص\"}"),
        ConnectorToolDef("discord_send", "discord", true, "إرسال رسالة Discord (إذن)", "{\"channel_id\":\"معرّف قناة\",\"text\":\"نص\"}"),
        ConnectorToolDef("telegram_send", "telegram", true, "إرسال رسالة تيليجرام ببوتك (إذن)", "{\"chat_id\":\"معرّف محادثة\",\"text\":\"نص\"}"),
        ConnectorToolDef("whatsapp_send", "whatsapp", true, "إرسال واتساب أعمال (إذن)", "{\"to\":\"رقم دولي\",\"text\":\"نص\"}"),
        ConnectorToolDef("twilio_account", "twilio", false, "حساب Twilio", "{}"),
        ConnectorToolDef("sendgrid_profile", "sendgrid", false, "ملف SendGrid", "{}"),
        ConnectorToolDef("zoom_me", "zoom", false, "حساب Zoom (يبدّل رمزاً رسمياً ثم يقرأ)", "{}"),
        // اجتماعي
        ConnectorToolDef("instagram_me", "instagram", false, "حساب إنستغرام ووسائطه", "{}"),
        ConnectorToolDef("facebook_me", "facebook_pages", false, "حساب/صفحة فيسبوك", "{}"),
        ConnectorToolDef("x_user", "x_twitter", false, "حساب X باسم مستخدمه", "{\"username\":\"اسم\"}"),
        ConnectorToolDef("linkedin_me", "linkedin", false, "ملف لينكدإن", "{}"),
        ConnectorToolDef("reddit_me", "reddit", false, "حساب ريديت", "{}"),
        ConnectorToolDef("spotify_me", "spotify", false, "حساب سبوتيفاي", "{}"),
        ConnectorToolDef("spotify_search", "spotify", false, "بحث سبوتيفاي", "{\"query\":\"بحث\",\"type\":\"track\"}"),
        // مالية وتجارة
        ConnectorToolDef("plaid_accounts", "plaid", false, "حسابات Plaid البنكية وأرصدتها (قراءة فقط)", "{}"),
        ConnectorToolDef("stripe_balance", "stripe", false, "رصيد Stripe (قراءة فقط)", "{}"),
        ConnectorToolDef("stripe_customers", "stripe", false, "عملاء Stripe", "{\"max\":\"10\"}"),
        ConnectorToolDef("paypal_balance", "paypal", false, "أرصدة PayPal (قراءة فقط)", "{}"),
        ConnectorToolDef("quickbooks_company", "quickbooks", false, "شركة QuickBooks", "{}"),
        ConnectorToolDef("shopify_shop", "shopify", false, "بيانات متجر Shopify", "{}"),
        ConnectorToolDef("hubspot_contacts", "hubspot", false, "جهات اتصال HubSpot", "{\"max\":\"10\"}"),
        ConnectorToolDef("salesforce_limits", "salesforce", false, "حدود Salesforce", "{}"),
        ConnectorToolDef("mailchimp_lists", "mailchimp", false, "قوائم Mailchimp", "{}")
    )

    val TOOL_NAMES: Set<String> = tools.map { it.name }.toSet()

    fun byName(name: String): ConnectorToolDef? = tools.firstOrNull { it.name == name }

    fun specForPrompt(): String = buildString {
        appendLine("أدوات الموصّلات (إن ربط آرام الخدمة من الإعدادات ← الموصّلات؛ القراءة مباشرة والكتابة بإذنه، وإن لم تكن مربوطة اطلب بطاقة توصيل ولا تدّعِ التنفيذ):")
        tools.forEach { tool ->
            appendLine("- ${tool.name} ${tool.argsAr} ${tool.descriptionAr}")
        }
        appendLine("- أدوات GitHub بأسمائها القائمة github_user/github_repos/github_read/github_tree/github_branch/github_commit/github_pr")
    }.trimEnd()

    /** بطاقة توصيل حساب داخل المحادثة بآلية RichCard القائمة. */
    fun connectCard(connectorId: String, reasonAr: String = ""): RichCard? {
        val def = ConnectorCatalog.byId(connectorId) ?: return null
        return RichCard(
            type = RichCardType.ACCOUNT_CONNECT,
            title = "توصيل ${def.title}",
            body = buildString {
                if (reasonAr.isNotBlank()) appendLine(reasonAr)
                appendLine(def.descriptionAr)
                appendLine("طريقة الربط: ${def.authKind.titleAr}. ${def.setupStepsAr}")
                def.requirementsAr?.let { appendLine("متطلبات صريحة: $it") }
                append("أنت وحدك تسجل الدخول لدى ${def.title} وتضع الرمز/المفتاح في " +
                    "الإعدادات ← الموصّلات؛ لا ترسله في المحادثة أبداً.")
            },
            url = def.setupUrl,
            options = listOf("فتح صفحة ${def.title} الرسمية"),
            action = CardAction.OPEN_ACCOUNT_TAB,
            actionArg = def.id
        )
    }

    /**
     * تنفيذ أداة موصّل لوكيل. الكتابة تمرّ بـ[gate] أولاً؛ الرفض يعني
     * عدم تنفيذ أي طلب. يعيد نصاً عربياً صادقاً منقّى من الأسرار.
     */
    suspend fun execute(
        context: android.content.Context,
        agentId: String,
        tool: String,
        args: Map<String, String>,
        gate: PermissionGate = PermissionGate.shared,
        transport: ConnectorTransport = DefaultConnectorTransport
    ): String {
        val def = byName(tool) ?: return "أداة موصّل غير معروفة: $tool"
        val connector = ConnectorCatalog.byId(def.connectorId)
            ?: return "موصّل الأداة $tool غير موجود في الكتالوج."
        val store = ConnectorStore(context)
        if (!store.hasCredentials(connector.id)) {
            return "${connector.title} غير متصل بعد؛ لم يُنفَّذ شيء. " +
                "اطلب من آرام ربطه من الإعدادات ← الموصّلات (${connector.authKind.titleAr}) " +
                "أو اعرض بطاقة توصيل ${connector.title}."
        }
        if (def.write) {
            val detail = ConnectorToolRequests.permissionDetailAr(def, args)
            val approved = gate.requestPermission(agentId, "connector_$tool", detail)
            if (!approved) {
                return "رفض آرام أو انتهت مهلة الإذن؛ لم تُنفَّذ كتابة ${connector.title} ($tool)."
            }
        }
        val executor = ConnectorExecutor(store, transport)
        // Zoom/PayPal: بدّل رمزاً أولاً ثم ابنِ الطلب به.
        val (response, error) = withContext(Dispatchers.IO) {
            executor.executeToolRequest(connector) { creds ->
                ConnectorToolRequests.build(def, connector, creds, args)
            }
        }
        if (response == null) return error ?: "تعذّر تنفيذ أداة $tool."
        val secrets = store.credentials(connector.id).values
        val body = redactConnectorSecrets(response.body, secrets)
        return if (response.code in 200..299) {
            val slackFailed = connector.id == "slack" &&
                runCatching { !JSONObject(body).optBoolean("ok", true) }.getOrDefault(false)
            if (slackFailed) {
                "رفض Slack الطلب: ${body.take(600)}"
            } else {
                "نتيجة ${def.name} من ${connector.title} (HTTP ${response.code}):\n" +
                    body.take(8_000).ifBlank { "(رد فارغ — نجح الطلب)" }
            }
        } else {
            interpretConnectorTestResponse(connector, response.code, body, secrets).messageAr +
                "\nتفصيل الخدمة: ${body.take(600)}"
        }
    }

    /** اختصار GitHub: يبقى التنفيذ بأدواته القائمة وبوابة إذنه الحالية. */
    suspend fun executeGitHub(
        context: android.content.Context,
        agentId: String,
        tool: String,
        args: Map<String, String>
    ): String = GitHubTools.execute(
        GitHubClient.fromVault(GitHubTokenVault(context)), agentId, tool, args
    )
}

/** بناء طلبات الأدوات نقياً (قابل لاختبار الوحدة دون شبكة/حفظ). */
object ConnectorToolRequests {

    /** وصف عربي لطلب الإذن بلا أي سر: المستقبِل/العنوان/مقتطف قصير. */
    fun permissionDetailAr(tool: ConnectorToolDef, args: Map<String, String>): String {
        val summary = listOf("to", "channel", "channel_id", "chat_id", "subject", "title", "content")
            .mapNotNull { key -> args[key]?.takeIf(String::isNotBlank)?.let { "$key: ${it.take(80)}" } }
            .joinToString("؛ ")
        val text = args["text"] ?: args["body"]
        return buildString {
            append("كتابة عبر موصّل: ${tool.descriptionAr}")
            if (summary.isNotEmpty()) append(" — $summary")
            if (!text.isNullOrBlank()) append(" — النص: «${text.take(160)}»")
        }
    }

    fun build(
        tool: ConnectorToolDef,
        connector: ConnectorDef,
        creds: Map<String, String>,
        args: Map<String, String>
    ): ConnectorHttpRequest {
        fun v(id: String): String = creds[id]?.trim().orEmpty()
        fun access(): String = v("access_token").ifBlank { v("_access_token") }
        fun arg(name: String): String = args[name]?.trim()?.takeIf(String::isNotEmpty)
            ?: error("وسيط $name مفقود لأداة ${tool.name}")
        fun max(default: Int = 10): Int =
            args["max"]?.toIntOrNull()?.coerceIn(1, 50) ?: default
        fun jsonBody(build: JSONObject.() -> Unit): String = JSONObject().apply(build).toString()

        return when (tool.name) {
            "gmail_search" -> ConnectorHttpRequest(
                "GET",
                "https://gmail.googleapis.com/gmail/v1/users/me/messages" +
                    "?q=${enc(args["query"].orEmpty())}&maxResults=${max()}",
                bearer(access())
            )
            "gmail_read" -> ConnectorHttpRequest(
                "GET",
                "https://gmail.googleapis.com/gmail/v1/users/me/messages/${enc(arg("id"))}?format=full",
                bearer(access())
            )
            "gmail_send" -> {
                // منع حقن ترويسات، وترميز العنوان العربي MIME encoded-word.
                val to = arg("to").replace(Regex("[\\r\\n]"), " ").trim()
                val subject = arg("subject").replace(Regex("[\\r\\n]"), " ").trim()
                val encodedSubject = "=?UTF-8?B?" + Base64.getEncoder()
                    .encodeToString(subject.toByteArray(Charsets.UTF_8)) + "?="
                val raw = "To: $to\r\nSubject: $encodedSubject\r\n" +
                    "Content-Type: text/plain; charset=UTF-8\r\n\r\n${args["body"].orEmpty()}"
                val encoded = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(raw.toByteArray(Charsets.UTF_8))
                ConnectorHttpRequest(
                    "POST", "https://gmail.googleapis.com/gmail/v1/users/me/messages/send",
                    bearer(access()), jsonBody { put("raw", encoded) }
                )
            }
            "calendar_list" -> ConnectorHttpRequest(
                "GET",
                "https://www.googleapis.com/calendar/v3/calendars/primary/events" +
                    "?maxResults=${max()}&singleEvents=true&orderBy=startTime" +
                    "&timeMin=${enc(java.time.Instant.now().toString())}",
                bearer(access())
            )
            "calendar_create" -> ConnectorHttpRequest(
                "POST", "https://www.googleapis.com/calendar/v3/calendars/primary/events",
                bearer(access()),
                jsonBody {
                    put("summary", arg("title"))
                    put("start", JSONObject().put("dateTime", arg("start")))
                    put("end", JSONObject().put("dateTime", arg("end")))
                    args["description"]?.takeIf(String::isNotBlank)
                        ?.let { put("description", it) }
                }
            )
            "drive_list" -> {
                val query = args["query"]?.takeIf(String::isNotBlank)
                    ?.let { "name contains '${it.replace("'", "")}'" } ?: "trashed = false"
                ConnectorHttpRequest(
                    "GET",
                    "https://www.googleapis.com/drive/v3/files?pageSize=${max(20)}" +
                        "&q=${enc(query)}&fields=files(id,name,mimeType,modifiedTime,webViewLink)",
                    bearer(access())
                )
            }
            "docs_read" -> ConnectorHttpRequest(
                "GET",
                "https://docs.googleapis.com/v1/documents/${enc(arg("document_id"))}",
                bearer(access())
            )
            "docs_create" -> ConnectorHttpRequest(
                "POST", "https://docs.googleapis.com/v1/documents",
                bearer(access()), jsonBody { put("title", arg("title")) }
            )
            "sheets_read" -> ConnectorHttpRequest(
                "GET",
                "https://sheets.googleapis.com/v4/spreadsheets/${enc(arg("spreadsheet_id"))}" +
                    "/values/${enc(args["range"]?.takeIf(String::isNotBlank) ?: "A1:Z50")}",
                bearer(access())
            )
            "sheets_append" -> ConnectorHttpRequest(
                "POST",
                "https://sheets.googleapis.com/v4/spreadsheets/${enc(arg("spreadsheet_id"))}" +
                    "/values/${enc(args["range"]?.takeIf(String::isNotBlank) ?: "Sheet1")}" +
                    ":append?valueInputOption=USER_ENTERED",
                bearer(access()),
                jsonBody {
                    put("values", JSONArray().put(
                        JSONArray(arg("values").split(",").map { it.trim() })
                    ))
                }
            )
            "tasks_list" -> ConnectorHttpRequest(
                "GET", "https://tasks.googleapis.com/tasks/v1/users/@me/lists?maxResults=20",
                bearer(access())
            )
            "tasks_create" -> ConnectorHttpRequest(
                "POST",
                "https://tasks.googleapis.com/tasks/v1/lists/" +
                    "${enc(args["list_id"]?.takeIf(String::isNotBlank) ?: "@default")}/tasks",
                bearer(access()), jsonBody { put("title", arg("title")) }
            )
            "youtube_search" -> if (access().isNotEmpty()) ConnectorHttpRequest(
                "GET",
                "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video" +
                    "&q=${enc(arg("query"))}&maxResults=${max()}",
                bearer(access())
            ) else ConnectorHttpRequest(
                "GET",
                "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video" +
                    "&q=${enc(arg("query"))}&maxResults=${max()}",
                mapOf("x-goog-api-key" to v("api_key"), "Accept" to "application/json")
            )
            "outlook_me" -> ConnectorHttpRequest(
                "GET", "https://graph.microsoft.com/v1.0/me", bearer(access())
            )
            "outlook_send" -> ConnectorHttpRequest(
                "POST", "https://graph.microsoft.com/v1.0/me/sendMail",
                bearer(access()),
                jsonBody {
                    put("message", JSONObject()
                        .put("subject", arg("subject"))
                        .put("body", JSONObject()
                            .put("contentType", "Text")
                            .put("content", args["body"].orEmpty()))
                        .put("toRecipients", JSONArray().put(
                            JSONObject().put("emailAddress",
                                JSONObject().put("address", arg("to")))
                        )))
                    put("saveToSentItems", true)
                }
            )
            "notion_search" -> ConnectorHttpRequest(
                "POST", "https://api.notion.com/v1/search",
                bearer(v("token")) + ("Notion-Version" to "2022-06-28"),
                jsonBody {
                    put("query", args["query"].orEmpty())
                    put("page_size", max())
                }
            )
            "notion_create_page" -> ConnectorHttpRequest(
                "POST", "https://api.notion.com/v1/pages",
                bearer(v("token")) + ("Notion-Version" to "2022-06-28"),
                jsonBody {
                    put("parent", JSONObject().put("page_id", arg("parent_id")))
                    put("properties", JSONObject().put("title", JSONArray().put(
                        JSONObject().put("text", JSONObject().put("content", arg("title")))
                    )))
                }
            )
            "dropbox_account" -> ConnectorHttpRequest(
                "POST", "https://api.dropboxapi.com/2/users/get_current_account",
                bearer(access()), body = "null"
            )
            "airtable_bases" -> ConnectorHttpRequest(
                "GET", "https://api.airtable.com/v0/meta/bases", bearer(v("token"))
            )
            "todoist_projects" -> ConnectorHttpRequest(
                "GET", "https://api.todoist.com/rest/v2/projects", bearer(v("token"))
            )
            "todoist_create" -> ConnectorHttpRequest(
                "POST", "https://api.todoist.com/rest/v2/tasks",
                bearer(v("token")), jsonBody { put("content", arg("content")) }
            )
            "trello_boards" -> ConnectorHttpRequest(
                "GET",
                "https://api.trello.com/1/members/me/boards?key=${enc(v("api_key"))}" +
                    "&token=${enc(v("token"))}&fields=name,url"
            )
            "asana_me" -> ConnectorHttpRequest(
                "GET", "https://app.asana.com/api/1.0/users/me", bearer(v("token"))
            )
            "linear_viewer" -> ConnectorHttpRequest(
                "POST", "https://api.linear.app/graphql",
                mapOf("Authorization" to v("api_key"), "Accept" to "application/json"),
                jsonBody { put("query", "query { viewer { id name email } }") }
            )
            "jira_myself" -> ConnectorHttpRequest(
                "GET", "${v("site_url").trimEnd('/')}/rest/api/3/myself",
                basicAuth(v("email"), v("api_token"))
            )
            "gitlab_projects" -> ConnectorHttpRequest(
                "GET", "https://gitlab.com/api/v4/projects?membership=true&per_page=${max(20)}",
                mapOf("PRIVATE-TOKEN" to v("token"), "Accept" to "application/json")
            )
            "wordpress_me" -> ConnectorHttpRequest(
                "GET", "${v("site_url").trimEnd('/')}/wp-json/wp/v2/users/me",
                basicAuth(v("username"), v("app_password"))
            )
            "supabase_tables" -> ConnectorHttpRequest(
                "GET", "${v("project_url").trimEnd('/')}/rest/v1/",
                mapOf(
                    "apikey" to v("api_key"),
                    "Authorization" to "Bearer ${v("api_key")}",
                    "Accept" to "application/openapi+json"
                )
            )
            "vercel_projects" -> ConnectorHttpRequest(
                "GET", "https://api.vercel.com/v9/projects?limit=${max(20)}",
                bearer(v("token"))
            )
            "cloudflare_zones" -> ConnectorHttpRequest(
                "GET", "https://api.cloudflare.com/client/v4/zones?per_page=${max(20)}",
                bearer(v("api_token"))
            )
            "slack_channels" -> ConnectorHttpRequest(
                "GET",
                "https://slack.com/api/conversations.list?limit=${max(50)}" +
                    "&types=public_channel,private_channel",
                bearer(v("bot_token"))
            )
            "slack_post" -> ConnectorHttpRequest(
                "POST", "https://slack.com/api/chat.postMessage",
                bearer(v("bot_token")),
                jsonBody { put("channel", arg("channel")); put("text", arg("text")) }
            )
            "discord_send" -> ConnectorHttpRequest(
                "POST",
                "https://discord.com/api/v10/channels/${enc(arg("channel_id"))}/messages",
                mapOf("Authorization" to "Bot ${v("bot_token")}", "Accept" to "application/json"),
                jsonBody { put("content", arg("text").take(2_000)) }
            )
            // Telegram الرسمي: الرمز في الرابط فقط؛ لا يُعرض الرابط أبداً.
            "telegram_send" -> ConnectorHttpRequest(
                "POST", "https://api.telegram.org/bot${v("bot_token")}/sendMessage",
                mapOf("Accept" to "application/json"),
                jsonBody { put("chat_id", arg("chat_id")); put("text", arg("text")) }
            )
            "whatsapp_send" -> ConnectorHttpRequest(
                "POST",
                "https://graph.facebook.com/v21.0/${enc(v("phone_number_id"))}/messages",
                bearer(access()),
                jsonBody {
                    put("messaging_product", "whatsapp")
                    put("to", arg("to"))
                    put("type", "text")
                    put("text", JSONObject().put("body", arg("text")))
                }
            )
            "twilio_account" -> ConnectorHttpRequest(
                "GET",
                "https://api.twilio.com/2010-04-01/Accounts/${enc(v("account_sid"))}.json",
                basicAuth(v("account_sid"), v("auth_token"))
            )
            "sendgrid_profile" -> ConnectorHttpRequest(
                "GET", "https://api.sendgrid.com/v3/user/profile", bearer(v("api_key"))
            )
            "zoom_me" -> ConnectorHttpRequest(
                "GET", "https://api.zoom.us/v2/users/me", bearer(access())
            )
            "instagram_me" -> ConnectorHttpRequest(
                "GET",
                "https://graph.instagram.com/me/media?fields=id,caption,media_type,permalink&limit=${max()}",
                bearer(access())
            )
            "facebook_me" -> ConnectorHttpRequest(
                "GET", "https://graph.facebook.com/v21.0/me?fields=id,name",
                bearer(access())
            )
            "x_user" -> ConnectorHttpRequest(
                "GET",
                "https://api.x.com/2/users/by/username/${enc(arg("username").removePrefix("@"))}",
                bearer(v("bearer_token"))
            )
            "linkedin_me" -> ConnectorHttpRequest(
                "GET", "https://api.linkedin.com/v2/userinfo", bearer(access())
            )
            "reddit_me" -> ConnectorHttpRequest(
                "GET", "https://oauth.reddit.com/api/v1/me",
                bearer(access()) + ("User-Agent" to "Matheus-Matheux/1.0")
            )
            "spotify_me" -> ConnectorHttpRequest(
                "GET", "https://api.spotify.com/v1/me", bearer(access())
            )
            "spotify_search" -> ConnectorHttpRequest(
                "GET",
                "https://api.spotify.com/v1/search?q=${enc(arg("query"))}" +
                    "&type=${enc(args["type"]?.takeIf(String::isNotBlank) ?: "track")}&limit=${max()}",
                bearer(access())
            )
            "plaid_accounts" -> {
                val itemToken = v("access_token")
                require(itemToken.isNotEmpty()) {
                    "قراءة حسابات Plaid تحتاج Access Token لعنصر بنكي مربوط عبر Plaid Link؛ " +
                        "مفاتيح التطبيق وحدها لا تقرأ حساباً. اربط البنك ثم الصق الرمز في إعدادات الموصّل."
                }
                val env = v("environment").lowercase().ifBlank { "sandbox" }
                ConnectorHttpRequest(
                    "POST", "https://$env.plaid.com/accounts/balance/get",
                    mapOf(
                        "PLAID-CLIENT-ID" to v("client_id"),
                        "PLAID-SECRET" to v("secret"),
                        "Accept" to "application/json"
                    ),
                    jsonBody { put("access_token", itemToken) }
                )
            }
            "stripe_balance" -> ConnectorHttpRequest(
                "GET", "https://api.stripe.com/v1/balance", bearer(v("secret_key"))
            )
            "stripe_customers" -> ConnectorHttpRequest(
                "GET", "https://api.stripe.com/v1/customers?limit=${max()}",
                bearer(v("secret_key"))
            )
            "paypal_balance" -> ConnectorHttpRequest(
                "GET", "https://api-m.paypal.com/v1/reporting/balances?currency_code=ALL",
                bearer(access())
            )
            "quickbooks_company" -> ConnectorHttpRequest(
                "GET",
                "https://quickbooks.api.intuit.com/v3/company/${enc(v("realm_id"))}" +
                    "/companyinfo/${enc(v("realm_id"))}",
                bearer(access())
            )
            "shopify_shop" -> ConnectorHttpRequest(
                "GET",
                "https://${v("shop_domain").lowercase()}/admin/api/2024-10/shop.json",
                mapOf(
                    "X-Shopify-Access-Token" to access(),
                    "Accept" to "application/json"
                )
            )
            "hubspot_contacts" -> ConnectorHttpRequest(
                "GET",
                "https://api.hubapi.com/crm/v3/objects/contacts?limit=${max()}" +
                    "&properties=firstname,lastname,email,company",
                bearer(v("token"))
            )
            "salesforce_limits" -> ConnectorHttpRequest(
                "GET", "${v("instance_url").trimEnd('/')}/services/data/v59.0/limits",
                bearer(access())
            )
            "mailchimp_lists" -> {
                val dc = v("api_key").substringAfterLast('-')
                ConnectorHttpRequest(
                    "GET", "https://$dc.api.mailchimp.com/3.0/lists?count=${max()}",
                    basicAuth("matheus", v("api_key"))
                )
            }
            else -> error("لا بانٍ لطلب أداة ${tool.name}")
        }
    }
}
