package com.matheus.app.ai.connectors

import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * موصّلات Matheus (بند 2): كتالوج خدمات رسمية يربطها آرام بنفسه من
 * الإعدادات — OAuth بتطبيق آرام الخاص أو رمز/مفتاح رسمي يضعه بنفسه —
 * فيستعملها الوكلاء كأدوات حقيقية. هذا الملف منطق نقي قابل لاختبار
 * الوحدة: الكتالوج، التحقق من الحقول، بناء طلبات الاختبار الرسمية،
 * تفسير ردودها، وحالة الاتصال الصادقة. لا شبكة ولا حفظ هنا، ولا تُسجَّل
 * أي قيمة سرية: الأسرار تذهب في ترويسات/جسم الطلب فقط (إلا خدمتين
 * رسميتين لا تقبلان إلا الرمز في الرابط: Telegram وTrello، ولا يُعرض
 * رابطهما أو يُسجَّل أبداً — انظر [ConnectorHttpRequest.redacted]).
 *
 * «متصل» تعني فقط نجاح اختبار اتصال حقيقي عبر API الرسمي بنفس
 * البيانات الحالية (بصمتها). وجود بيانات محفوظة وحده = «محفوظ لم
 * يُختبر». خدمة تحتاج مراجعة/موافقة مزوّد تُعرض بمتطلباتها صراحة في
 * [ConnectorDef.requirementsAr] ولا تُدّعى مربوطة قبل نجاح الاختبار.
 * لا تجاوز لتسجيل دخول أو CAPTCHA، ولا حفظ كلمات سر: الحقول رموز
 * ومفاتيح رسمية فقط ينشئها آرام في حسابه لدى المزوّد.
 */

enum class ConnectorCategory(val titleAr: String) {
    PRODUCTIVITY("إنتاجية"),
    COMMUNICATION("تواصل"),
    FINANCE("مالية"),
    DEVELOPER("تطوير"),
    SOCIAL("اجتماعي"),
    COMMERCE("تجارة وتسويق")
}

/** طريقة الربط الرسمية التي يوفّرها المزوّد فعلياً. */
enum class ConnectorAuthKind(val titleAr: String) {
    /** رمز وصول OAuth من تطبيق آرام الخاص (أو أداة المزوّد الرسمية). */
    OAUTH_ACCESS_TOKEN("رمز وصول OAuth من تطبيقك الخاص"),
    /** OAuth كامل بتطبيق آرام: client id/secret + refresh token يُبدَّل تلقائياً. */
    OAUTH_REFRESH("OAuth بتطبيقك (تجديد تلقائي)"),
    API_KEY("مفتاح API رسمي"),
    PERSONAL_ACCESS_TOKEN("رمز وصول شخصي (PAT)"),
    BOT_TOKEN("رمز بوت رسمي"),
    CLIENT_CREDENTIALS("معرّف وسرّ تطبيق رسميان"),
    APP_PASSWORD("كلمة سر تطبيق رسمية (لا كلمة سر الحساب)")
}

data class ConnectorField(
    val id: String,
    val labelAr: String,
    val secret: Boolean = true,
    val required: Boolean = true,
    val hintAr: String = ""
)

data class ConnectorDef(
    val id: String,
    val title: String,
    val descriptionAr: String,
    val category: ConnectorCategory,
    val featured: Boolean = false,
    val authKind: ConnectorAuthKind,
    val fields: List<ConnectorField>,
    /** صفحة المزوّد الرسمية لإنشاء التطبيق/الرمز. */
    val setupUrl: String,
    val setupStepsAr: String,
    /** متطلبات مراجعة/موافقة/خطة مدفوعة إن وجدت — تُعرض بصدق قبل الربط. */
    val requirementsAr: String? = null,
    /** الصلاحيات (scopes) المطلوبة باختصار. */
    val scopesAr: String = ""
) {
    fun field(id: String): ConnectorField? = fields.firstOrNull { it.id == id }
}

/** طلب HTTP رسمي مبنيّ نقياً؛ [redacted] الصيغة الوحيدة المسموحة في السجلات. */
data class ConnectorHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val contentType: String = "application/json"
) {
    fun redacted(secretValues: Collection<String> = emptyList()): String {
        var text = buildString {
            append("$method $url")
            headers.forEach { (name, value) ->
                val shown = if (name.lowercase() in SECRET_HEADERS) "••••" else value
                append("\n$name: $shown")
            }
            if (body != null) append("\n$body")
        }
        secretValues.filter { it.length >= 6 }.forEach { secret ->
            text = text.replace(secret, "••••")
        }
        return text
    }

    companion object {
        private val SECRET_HEADERS = setOf(
            "authorization", "x-goog-api-key", "x-shopify-access-token",
            "private-token", "plaid-secret", "plaid-client-id", "apikey",
            "x-api-key", "cookie"
        )
    }
}

enum class ConnectorStatus { NOT_CONNECTED, SAVED_UNTESTED, CONNECTED, TEST_FAILED }

data class ConnectorTestRecord(
    val ok: Boolean,
    val credentialsFingerprint: String,
    val testedAtMs: Long,
    val messageAr: String,
    val accountLabel: String? = null
)

data class ConnectorState(
    val status: ConnectorStatus,
    val messageAr: String,
    val accountLabel: String? = null,
    val testedAtMs: Long? = null
) {
    val isConnected: Boolean get() = status == ConnectorStatus.CONNECTED
    fun arabicLabel(): String = when (status) {
        ConnectorStatus.NOT_CONNECTED -> "غير متصل"
        ConnectorStatus.SAVED_UNTESTED -> "بيانات محفوظة لم تُختبر بعد"
        ConnectorStatus.CONNECTED ->
            "متصل ✓ اختُبر فعلياً" + (accountLabel?.let { " — $it" } ?: "")
        ConnectorStatus.TEST_FAILED -> "فشل آخر اختبار اتصال"
    }
}

/** بصمة غير كاشفة لبيانات الربط لربط نتيجة الاختبار بالبيانات الحالية. */
fun connectorFingerprint(values: Map<String, String>): String {
    val joined = values.entries
        .filter { it.value.isNotBlank() }
        .sortedBy { it.key }
        .joinToString("\n") { "${it.key}=${it.value.trim()}" }
    if (joined.isEmpty()) return ""
    return MessageDigest.getInstance("SHA-256")
        .digest(joined.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }.take(24)
}

/** منطق الحالة الصادقة النقي: لا «متصل» إلا باختبار ناجح لنفس البيانات. */
object ConnectorStateLogic {
    fun evaluate(
        hasCredentials: Boolean,
        currentFingerprint: String,
        record: ConnectorTestRecord?
    ): ConnectorState = when {
        !hasCredentials -> ConnectorState(
            ConnectorStatus.NOT_CONNECTED, "لا بيانات ربط محفوظة لهذه الخدمة بعد."
        )
        record == null || record.credentialsFingerprint != currentFingerprint ->
            ConnectorState(
                ConnectorStatus.SAVED_UNTESTED,
                "بيانات الربط محفوظة مشفرة لكنها لم تُختبر بعد (أو تغيّرت منذ آخر اختبار)؛ اضغط «اختبار الاتصال»."
            )
        record.ok -> ConnectorState(
            ConnectorStatus.CONNECTED, record.messageAr, record.accountLabel, record.testedAtMs
        )
        else -> ConnectorState(
            ConnectorStatus.TEST_FAILED, record.messageAr, record.accountLabel, record.testedAtMs
        )
    }
}

private fun googleFields(): List<ConnectorField> = listOf(
    ConnectorField(
        "access_token", "رمز وصول OAuth (access token)", required = false,
        hintAr = "من OAuth Playground الرسمي أو تطبيقك؛ ينتهي عادة بعد ساعة"
    ),
    ConnectorField("client_id", "Client ID لتطبيقك (اختياري مع refresh)", secret = false, required = false),
    ConnectorField("client_secret", "Client Secret لتطبيقك (اختياري مع refresh)", required = false),
    ConnectorField(
        "refresh_token", "Refresh Token (اختياري — للتجديد التلقائي)", required = false,
        hintAr = "مع Client ID/Secret يُبدَّل تلقائياً لرمز وصول جديد عند كل استعمال"
    )
)

private const val GOOGLE_STEPS =
    "من Google Cloud Console أنشئ مشروعاً وفعّل API الخدمة، ثم أنشئ OAuth Client " +
        "خاصاً بك. الصق رمز وصول OAuth (مثلاً من OAuth Playground الرسمي بصلاحيات الخدمة) " +
        "أو الصق Client ID/Secret + Refresh Token لتجديد تلقائي. أنت وحدك تسجل الدخول لدى Google."
private const val GOOGLE_REQUIREMENTS =
    "استعمالك الشخصي بتطبيقك الخاص يعمل بوضع الاختبار (Test users) دون مراجعة؛ " +
        "النشر العام أو الصلاحيات الحساسة يحتاج مراجعة Google والتحقق من التطبيق."

object ConnectorCatalog {
    val all: List<ConnectorDef> = listOf(
        ConnectorDef(
            "github", "GitHub",
            "مستودعاتك وملفاتك وفروعك وطلبات السحب؛ الوكلاء يقرأون مباشرة والكتابة بإذنك.",
            ConnectorCategory.DEVELOPER, featured = true,
            authKind = ConnectorAuthKind.PERSONAL_ACCESS_TOKEN,
            fields = listOf(
                ConnectorField("token", "Personal Access Token أو رمز OAuth"),
                ConnectorField(
                    "client_id", "Client ID لتطبيق OAuth خاص بك (اختياري لتدفق الجهاز)",
                    secret = false, required = false
                )
            ),
            setupUrl = "https://github.com/settings/tokens",
            setupStepsAr = "GitHub ← Settings ← Developer settings ← Personal access tokens: " +
                "أنشئ رمزاً بصلاحيات repo والصقه هنا. أو أنشئ OAuth App خاصاً بك وفعّل Device Flow وأدخل client_id.",
            scopesAr = "repo (أو صلاحيات أضيق بحسب حاجتك)"
        ),
        ConnectorDef(
            "gmail", "Gmail",
            "بحث وقراءة بريدك وإرساله من الوكلاء (الإرسال بإذنك دائماً).",
            ConnectorCategory.PRODUCTIVITY, featured = true,
            authKind = ConnectorAuthKind.OAUTH_REFRESH,
            fields = googleFields(),
            setupUrl = "https://console.cloud.google.com/apis/credentials",
            setupStepsAr = GOOGLE_STEPS,
            requirementsAr = GOOGLE_REQUIREMENTS,
            scopesAr = "gmail.readonly للقراءة، gmail.send للإرسال"
        ),
        ConnectorDef(
            "google_calendar", "Google Calendar",
            "أحداث تقويمك: عرضها وإنشاء أحداث جديدة بإذنك.",
            ConnectorCategory.PRODUCTIVITY, featured = true,
            authKind = ConnectorAuthKind.OAUTH_REFRESH,
            fields = googleFields(),
            setupUrl = "https://console.cloud.google.com/apis/credentials",
            setupStepsAr = GOOGLE_STEPS,
            requirementsAr = GOOGLE_REQUIREMENTS,
            scopesAr = "calendar.readonly للقراءة، calendar.events للإنشاء"
        ),
        ConnectorDef(
            "google_drive", "Google Drive",
            "ملفات Drive: بحث وعرض، دون حذف أي شيء من الوكلاء.",
            ConnectorCategory.PRODUCTIVITY, featured = true,
            authKind = ConnectorAuthKind.OAUTH_REFRESH,
            fields = googleFields(),
            setupUrl = "https://console.cloud.google.com/apis/credentials",
            setupStepsAr = GOOGLE_STEPS,
            requirementsAr = GOOGLE_REQUIREMENTS,
            scopesAr = "drive.metadata.readonly أو drive.readonly"
        ),
        ConnectorDef(
            "google_docs", "Google Docs",
            "قراءة مستنداتك وإنشاء مستندات جديدة بإذنك.",
            ConnectorCategory.PRODUCTIVITY,
            authKind = ConnectorAuthKind.OAUTH_REFRESH,
            fields = googleFields(),
            setupUrl = "https://console.cloud.google.com/apis/credentials",
            setupStepsAr = GOOGLE_STEPS,
            requirementsAr = GOOGLE_REQUIREMENTS,
            scopesAr = "documents.readonly للقراءة، documents للإنشاء"
        ),
        ConnectorDef(
            "google_sheets", "Google Sheets",
            "قراءة جداول بياناتك وإضافة صفوف بإذنك.",
            ConnectorCategory.PRODUCTIVITY,
            authKind = ConnectorAuthKind.OAUTH_REFRESH,
            fields = googleFields(),
            setupUrl = "https://console.cloud.google.com/apis/credentials",
            setupStepsAr = GOOGLE_STEPS,
            requirementsAr = GOOGLE_REQUIREMENTS,
            scopesAr = "spreadsheets.readonly للقراءة، spreadsheets للإضافة"
        ),
        ConnectorDef(
            "google_tasks", "Google Tasks",
            "قوائم مهامك: عرضها وإضافة مهام بإذنك.",
            ConnectorCategory.PRODUCTIVITY,
            authKind = ConnectorAuthKind.OAUTH_REFRESH,
            fields = googleFields(),
            setupUrl = "https://console.cloud.google.com/apis/credentials",
            setupStepsAr = GOOGLE_STEPS,
            requirementsAr = GOOGLE_REQUIREMENTS,
            scopesAr = "tasks.readonly للقراءة، tasks للإضافة"
        ),
        ConnectorDef(
            "youtube", "YouTube",
            "بحث في يوتيوب وقناتك عبر YouTube Data API الرسمي.",
            ConnectorCategory.SOCIAL,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(
                ConnectorField("api_key", "مفتاح Google API (للبحث العام)", required = false),
                ConnectorField("access_token", "رمز وصول OAuth (لقناتك — اختياري)", required = false)
            ),
            setupUrl = "https://console.cloud.google.com/apis/credentials",
            setupStepsAr = "فعّل YouTube Data API v3 في مشروع Google Cloud وأنشئ مفتاح API للبحث العام، " +
                "أو رمز وصول OAuth بصلاحية youtube.readonly لقناتك.",
            scopesAr = "youtube.readonly (OAuth)"
        ),
        ConnectorDef(
            "outlook", "Microsoft Outlook / 365",
            "بريد Microsoft وتقويمه عبر Microsoft Graph الرسمي.",
            ConnectorCategory.PRODUCTIVITY,
            authKind = ConnectorAuthKind.OAUTH_REFRESH,
            fields = listOf(
                ConnectorField("access_token", "رمز وصول OAuth (access token)", required = false),
                ConnectorField("client_id", "Application (client) ID لتطبيقك في Azure", secret = false, required = false),
                ConnectorField("client_secret", "Client Secret لتطبيقك (اختياري مع refresh)", required = false),
                ConnectorField("refresh_token", "Refresh Token (اختياري — للتجديد التلقائي)", required = false)
            ),
            setupUrl = "https://portal.azure.com/#view/Microsoft_AAD_RegisteredApps/ApplicationsListBlade",
            setupStepsAr = "سجّل تطبيقاً في Microsoft Entra (Azure) بصلاحيات Graph المفوّضة، " +
                "ثم الصق رمز وصول OAuth أو Client ID/Secret + Refresh Token.",
            requirementsAr = "حسابات العمل/الجامعة قد تحتاج موافقة مسؤول المؤسسة على الصلاحيات.",
            scopesAr = "User.Read، Mail.Read، Mail.Send، Calendars.ReadWrite"
        ),
        ConnectorDef(
            "notion", "Notion",
            "بحث في صفحات Notion وقواعد بياناتها وإنشاء صفحات بإذنك.",
            ConnectorCategory.PRODUCTIVITY, featured = true,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(ConnectorField("token", "رمز التكامل الداخلي (Internal Integration Secret)")),
            setupUrl = "https://www.notion.so/my-integrations",
            setupStepsAr = "أنشئ تكاملاً داخلياً في Notion والصق سرّه، ثم شارك الصفحات المطلوبة مع التكامل من داخل Notion نفسه.",
            scopesAr = "قراءة/إدراج/تحديث المحتوى بحسب ما تفعّله للتكامل"
        ),
        ConnectorDef(
            "slack", "Slack",
            "قنوات Slack: عرضها ونشر رسائل بإذنك عبر بوت مساحة عملك.",
            ConnectorCategory.COMMUNICATION, featured = true,
            authKind = ConnectorAuthKind.BOT_TOKEN,
            fields = listOf(ConnectorField("bot_token", "Bot User OAuth Token (xoxb-…)")),
            setupUrl = "https://api.slack.com/apps",
            setupStepsAr = "أنشئ تطبيق Slack في مساحة عملك، أضف صلاحيات البوت، ثبّته، ثم الصق Bot Token وادعُ البوت للقنوات المطلوبة.",
            requirementsAr = "مساحات العمل المؤسسية قد تحتاج موافقة مسؤول على تثبيت التطبيق.",
            scopesAr = "channels:read، chat:write"
        ),
        ConnectorDef(
            "discord", "Discord",
            "بوت Discord الخاص بك: التحقق منه وإرسال رسائل لقنواته بإذنك.",
            ConnectorCategory.COMMUNICATION,
            authKind = ConnectorAuthKind.BOT_TOKEN,
            fields = listOf(ConnectorField("bot_token", "رمز البوت (Bot Token)")),
            setupUrl = "https://discord.com/developers/applications",
            setupStepsAr = "أنشئ تطبيقاً وبوتاً في Discord Developer Portal، ادعُ البوت لخادمك بصلاحياته، والصق رمزه.",
            scopesAr = "bot (Send Messages للقنوات المدعو لها)"
        ),
        ConnectorDef(
            "telegram", "Telegram Bot",
            "بوت تيليجرام الخاص بك: إرسال رسائل لمحادثاته بإذنك.",
            ConnectorCategory.COMMUNICATION,
            authKind = ConnectorAuthKind.BOT_TOKEN,
            fields = listOf(ConnectorField("bot_token", "رمز البوت من BotFather")),
            setupUrl = "https://t.me/BotFather",
            setupStepsAr = "أنشئ بوتاً عبر BotFather الرسمي والصق رمزه. البوت يرسل فقط لمن بدأ محادثة معه أو لمجموعات أُضيف لها.",
            scopesAr = "صلاحيات البوت نفسه"
        ),
        ConnectorDef(
            "whatsapp", "WhatsApp Business",
            "إرسال رسائل واتساب أعمال عبر Cloud API الرسمي (بإذنك لكل إرسال).",
            ConnectorCategory.COMMUNICATION,
            authKind = ConnectorAuthKind.OAUTH_ACCESS_TOKEN,
            fields = listOf(
                ConnectorField("access_token", "رمز وصول Meta (دائم أو مؤقت)"),
                ConnectorField("phone_number_id", "Phone Number ID", secret = false)
            ),
            setupUrl = "https://developers.facebook.com/apps/",
            setupStepsAr = "أنشئ تطبيق Meta وأضف منتج WhatsApp، اربط رقم أعمالك، والصق رمز الوصول ومعرّف الرقم.",
            requirementsAr = "الإنتاج الكامل يحتاج تحقق أعمال Meta ومراجعة تطبيق وقوالب رسائل معتمدة؛ الرقم التجريبي يعمل فوراً لأرقام اختبار.",
            scopesAr = "whatsapp_business_messaging، whatsapp_business_management"
        ),
        ConnectorDef(
            "instagram", "Instagram",
            "حساب إنستغرام المهني: بياناته ووسائطه عبر API الرسمي.",
            ConnectorCategory.SOCIAL, featured = true,
            authKind = ConnectorAuthKind.OAUTH_ACCESS_TOKEN,
            fields = listOf(ConnectorField("access_token", "رمز وصول Instagram/Meta")),
            setupUrl = "https://developers.facebook.com/apps/",
            setupStepsAr = "أنشئ تطبيق Meta وأضف Instagram API، اربط حساباً مهنياً، والصق رمز وصوله.",
            requirementsAr = "الوصول المتقدم لحسابات غير حسابك يحتاج مراجعة تطبيق Meta؛ حسابك المهني نفسه يعمل بوصول قياسي.",
            scopesAr = "instagram_business_basic (أو instagram_basic)"
        ),
        ConnectorDef(
            "facebook_pages", "Facebook Pages",
            "صفحات فيسبوك التي تديرها عبر Graph API الرسمي.",
            ConnectorCategory.SOCIAL,
            authKind = ConnectorAuthKind.OAUTH_ACCESS_TOKEN,
            fields = listOf(ConnectorField("access_token", "رمز وصول صفحة/مستخدم Meta")),
            setupUrl = "https://developers.facebook.com/apps/",
            setupStepsAr = "أنشئ تطبيق Meta، احصل على رمز وصول بصلاحيات صفحاتك من Graph API Explorer الرسمي أو تطبيقك، والصقه.",
            requirementsAr = "الوصول المتقدم لصفحات الآخرين يحتاج مراجعة تطبيق Meta.",
            scopesAr = "pages_show_list، pages_read_engagement"
        ),
        ConnectorDef(
            "x_twitter", "X (Twitter)",
            "حسابات ومنشورات X عبر API الرسمي v2.",
            ConnectorCategory.SOCIAL,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(ConnectorField("bearer_token", "Bearer Token لتطبيقك في X")),
            setupUrl = "https://developer.x.com/en/portal/dashboard",
            setupStepsAr = "أنشئ مشروعاً وتطبيقاً في بوابة مطوري X والصق Bearer Token الخاص به.",
            requirementsAr = "X API مدفوع بمستويات (Free محدود جداً) وقد يحتاج موافقة/اشتراكاً؛ الاختبار يثبت صلاحية الرمز فقط ضمن خطتك.",
            scopesAr = "tweet.read، users.read"
        ),
        ConnectorDef(
            "linkedin", "LinkedIn",
            "ملفك على لينكدإن عبر API الرسمي.",
            ConnectorCategory.SOCIAL,
            authKind = ConnectorAuthKind.OAUTH_ACCESS_TOKEN,
            fields = listOf(ConnectorField("access_token", "رمز وصول OAuth من تطبيقك في LinkedIn")),
            setupUrl = "https://www.linkedin.com/developers/apps",
            setupStepsAr = "أنشئ تطبيقاً في LinkedIn Developers واطلب منتج Sign In with LinkedIn، ثم الصق رمز وصول OAuth.",
            requirementsAr = "أغلب منتجات LinkedIn API تحتاج مراجعة وموافقة شريك؛ تسجيل الدخول الأساسي متاح بتطبيقك.",
            scopesAr = "openid، profile، email"
        ),
        ConnectorDef(
            "reddit", "Reddit",
            "حسابك على ريديت عبر OAuth الرسمي.",
            ConnectorCategory.SOCIAL,
            authKind = ConnectorAuthKind.OAUTH_ACCESS_TOKEN,
            fields = listOf(ConnectorField("access_token", "رمز وصول OAuth من تطبيقك في Reddit")),
            setupUrl = "https://www.reddit.com/prefs/apps",
            setupStepsAr = "أنشئ تطبيقاً في Reddit والصق رمز وصول OAuth لحسابك.",
            requirementsAr = "استعمال API التجاري/واسع النطاق يحتاج موافقة Reddit؛ الاستعمال الشخصي ضمن حدود المعدل.",
            scopesAr = "identity، read"
        ),
        ConnectorDef(
            "plaid", "Plaid",
            "حساباتك البنكية وأرصدتها عبر Plaid (قراءة فقط من الوكلاء).",
            ConnectorCategory.FINANCE, featured = true,
            authKind = ConnectorAuthKind.CLIENT_CREDENTIALS,
            fields = listOf(
                ConnectorField("client_id", "Plaid Client ID", secret = false),
                ConnectorField("secret", "Plaid Secret لبيئتك"),
                ConnectorField(
                    "environment", "البيئة: sandbox أو production",
                    secret = false, required = false, hintAr = "الافتراضي sandbox"
                ),
                ConnectorField(
                    "access_token", "Access Token لعنصر بنكي مربوط (اختياري لقراءة الحسابات)",
                    required = false
                )
            ),
            setupUrl = "https://dashboard.plaid.com/developers/keys",
            setupStepsAr = "من Plaid Dashboard انسخ Client ID وSecret. قراءة حساب بنكي فعلي تحتاج ربط البنك عبر Plaid Link في تطبيقك للحصول على Access Token ثم لصقه هنا.",
            requirementsAr = "بيئة الإنتاج تحتاج موافقة Plaid على طلب الوصول الإنتاجي؛ Sandbox يعمل فوراً ببيانات تجريبية. الوكلاء لا يحرّكون مالاً أبداً.",
            scopesAr = "منتجات Plaid التي تفعّلها (Auth/Balance/Transactions)"
        ),
        ConnectorDef(
            "stripe", "Stripe",
            "رصيد Stripe وعملاؤه (قراءة من الوكلاء؛ لا خصم ولا تحويل).",
            ConnectorCategory.FINANCE, featured = true,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(ConnectorField("secret_key", "مفتاح Stripe السري أو المقيّد (sk_… / rk_…)")),
            setupUrl = "https://dashboard.stripe.com/apikeys",
            setupStepsAr = "من Stripe Dashboard أنشئ مفتاحاً مقيّداً بصلاحيات قراءة فقط إن أمكن والصقه. لا تستعمل مفتاحاً كامل الصلاحيات إلا إن احتجته.",
            scopesAr = "قراءة الرصيد والعملاء (مفتاح مقيّد مفضّل)"
        ),
        ConnectorDef(
            "paypal", "PayPal",
            "التحقق من تطبيق PayPal الخاص بك وبياناته عبر REST API الرسمي.",
            ConnectorCategory.FINANCE,
            authKind = ConnectorAuthKind.CLIENT_CREDENTIALS,
            fields = listOf(
                ConnectorField("client_id", "PayPal Client ID", secret = false),
                ConnectorField("secret", "PayPal Secret")
            ),
            setupUrl = "https://developer.paypal.com/dashboard/applications",
            setupStepsAr = "أنشئ تطبيق REST في PayPal Developer Dashboard والصق Client ID وSecret (Sandbox أو Live).",
            requirementsAr = "المدفوعات الحية تحتاج حساب أعمال موثّقاً وموافقات PayPal بحسب المنتج.",
            scopesAr = "صلاحيات تطبيقك في PayPal"
        ),
        ConnectorDef(
            "quickbooks", "QuickBooks Online",
            "بيانات شركة QuickBooks عبر API الرسمي (قراءة).",
            ConnectorCategory.FINANCE,
            authKind = ConnectorAuthKind.OAUTH_ACCESS_TOKEN,
            fields = listOf(
                ConnectorField("access_token", "رمز وصول OAuth من تطبيق Intuit الخاص بك"),
                ConnectorField("realm_id", "Realm / Company ID", secret = false)
            ),
            setupUrl = "https://developer.intuit.com/app/developer/dashboard",
            setupStepsAr = "أنشئ تطبيقاً في Intuit Developer واربط شركتك، ثم الصق رمز الوصول ومعرّف الشركة.",
            requirementsAr = "نشر التطبيق للآخرين يحتاج مراجعة Intuit؛ شركتك نفسها تعمل بتطبيقك.",
            scopesAr = "com.intuit.quickbooks.accounting"
        ),
        ConnectorDef(
            "spotify", "Spotify",
            "حساب سبوتيفاي وبحثه وقوائم تشغيلك عبر Web API الرسمي.",
            ConnectorCategory.SOCIAL,
            authKind = ConnectorAuthKind.OAUTH_ACCESS_TOKEN,
            fields = listOf(ConnectorField("access_token", "رمز وصول OAuth من تطبيقك في Spotify")),
            setupUrl = "https://developer.spotify.com/dashboard",
            setupStepsAr = "أنشئ تطبيقاً في Spotify Developer Dashboard والصق رمز وصول OAuth لحسابك (ينتهي عادة بعد ساعة).",
            requirementsAr = "وضع التطوير يقيّد المستعملين؛ الحصة الموسّعة تحتاج مراجعة Spotify.",
            scopesAr = "user-read-private، playlist-read-private"
        ),
        ConnectorDef(
            "dropbox", "Dropbox",
            "حساب Dropbox وملفاته عبر API الرسمي.",
            ConnectorCategory.PRODUCTIVITY,
            authKind = ConnectorAuthKind.OAUTH_ACCESS_TOKEN,
            fields = listOf(ConnectorField("access_token", "رمز وصول OAuth من تطبيقك في Dropbox")),
            setupUrl = "https://www.dropbox.com/developers/apps",
            setupStepsAr = "أنشئ تطبيقاً في Dropbox App Console وولّد رمز وصول لحسابك والصقه.",
            scopesAr = "account_info.read، files.metadata.read"
        ),
        ConnectorDef(
            "airtable", "Airtable",
            "قواعد Airtable وجداولها عبر API الرسمي.",
            ConnectorCategory.PRODUCTIVITY,
            authKind = ConnectorAuthKind.PERSONAL_ACCESS_TOKEN,
            fields = listOf(ConnectorField("token", "Personal Access Token من Airtable")),
            setupUrl = "https://airtable.com/create/tokens",
            setupStepsAr = "أنشئ PAT في Airtable بصلاحيات القواعد المطلوبة والصقه.",
            scopesAr = "schema.bases:read، data.records:read"
        ),
        ConnectorDef(
            "todoist", "Todoist",
            "مهام Todoist: عرضها وإضافة مهام بإذنك.",
            ConnectorCategory.PRODUCTIVITY,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(ConnectorField("token", "رمز API من إعدادات Todoist")),
            setupUrl = "https://todoist.com/app/settings/integrations/developer",
            setupStepsAr = "من Todoist ← Settings ← Integrations ← Developer انسخ رمز API والصقه.",
            scopesAr = "صلاحيات حسابك في Todoist"
        ),
        ConnectorDef(
            "trello", "Trello",
            "لوحات Trello وبطاقاتها عبر REST API الرسمي.",
            ConnectorCategory.PRODUCTIVITY,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(
                ConnectorField("api_key", "مفتاح API من Power-Up الخاص بك"),
                ConnectorField("token", "رمز وصول Trello لحسابك")
            ),
            setupUrl = "https://trello.com/power-ups/admin",
            setupStepsAr = "أنشئ Power-Up في Trello وولّد مفتاح API ورمز وصول لحسابك والصقهما.",
            scopesAr = "read (وwrite إن منحتَه)"
        ),
        ConnectorDef(
            "asana", "Asana",
            "مهام ومشاريع Asana عبر API الرسمي.",
            ConnectorCategory.PRODUCTIVITY,
            authKind = ConnectorAuthKind.PERSONAL_ACCESS_TOKEN,
            fields = listOf(ConnectorField("token", "Personal Access Token من Asana")),
            setupUrl = "https://app.asana.com/0/my-apps",
            setupStepsAr = "من Asana ← My apps أنشئ PAT والصقه.",
            scopesAr = "صلاحيات حسابك في Asana"
        ),
        ConnectorDef(
            "linear", "Linear",
            "قضايا Linear وفرقها عبر GraphQL الرسمي.",
            ConnectorCategory.DEVELOPER,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(ConnectorField("api_key", "مفتاح API الشخصي من Linear")),
            setupUrl = "https://linear.app/settings/api",
            setupStepsAr = "من Linear ← Settings ← API أنشئ مفتاحاً شخصياً والصقه.",
            scopesAr = "صلاحيات حسابك في Linear"
        ),
        ConnectorDef(
            "jira", "Jira Cloud",
            "قضايا Jira في موقعك عبر REST API الرسمي.",
            ConnectorCategory.DEVELOPER,
            authKind = ConnectorAuthKind.APP_PASSWORD,
            fields = listOf(
                ConnectorField("site_url", "رابط موقعك https://…atlassian.net", secret = false),
                ConnectorField("email", "بريد حساب Atlassian", secret = false),
                ConnectorField("api_token", "رمز API من Atlassian (لا كلمة سرك)")
            ),
            setupUrl = "https://id.atlassian.com/manage-profile/security/api-tokens",
            setupStepsAr = "أنشئ رمز API من حساب Atlassian والصقه مع بريدك ورابط موقع Jira. لا تُدخل كلمة سر حسابك أبداً.",
            scopesAr = "صلاحيات حسابك في Jira"
        ),
        ConnectorDef(
            "gitlab", "GitLab",
            "مشاريع GitLab وحسابك عبر API الرسمي.",
            ConnectorCategory.DEVELOPER,
            authKind = ConnectorAuthKind.PERSONAL_ACCESS_TOKEN,
            fields = listOf(ConnectorField("token", "Personal Access Token من GitLab")),
            setupUrl = "https://gitlab.com/-/user_settings/personal_access_tokens",
            setupStepsAr = "أنشئ PAT في GitLab بصلاحية read_api على الأقل والصقه.",
            scopesAr = "read_api (أو api للكتابة بإذنك)"
        ),
        ConnectorDef(
            "wordpress", "WordPress",
            "موقع ووردبريس الخاص بك عبر REST API وكلمة سر تطبيق رسمية.",
            ConnectorCategory.COMMERCE,
            authKind = ConnectorAuthKind.APP_PASSWORD,
            fields = listOf(
                ConnectorField("site_url", "رابط موقعك https://…", secret = false),
                ConnectorField("username", "اسم مستخدم ووردبريس", secret = false),
                ConnectorField("app_password", "كلمة سر تطبيق (Application Password) لا كلمة سرك")
            ),
            setupUrl = "https://wordpress.org/documentation/article/application-passwords/",
            setupStepsAr = "في موقعك: المستخدمون ← ملفك ← كلمات سر التطبيقات، أنشئ واحدة لـMatheus والصقها مع رابط الموقع واسم المستخدم (HTTPS إلزامي).",
            scopesAr = "صلاحيات مستخدمك في الموقع"
        ),
        ConnectorDef(
            "shopify", "Shopify",
            "متجرك على Shopify عبر Admin API الرسمي (قراءة).",
            ConnectorCategory.COMMERCE,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(
                ConnectorField("shop_domain", "نطاق متجرك ….myshopify.com", secret = false),
                ConnectorField("access_token", "Admin API Access Token من تطبيق مخصص")
            ),
            setupUrl = "https://help.shopify.com/en/manual/apps/app-types/custom-apps",
            setupStepsAr = "في متجرك أنشئ تطبيقاً مخصصاً بصلاحيات قراءة، ثبّته، والصق Admin API token ونطاق المتجر.",
            scopesAr = "read_products، read_orders بحسب حاجتك"
        ),
        ConnectorDef(
            "hubspot", "HubSpot",
            "جهات اتصال HubSpot وصفقاته عبر API الرسمي.",
            ConnectorCategory.COMMERCE,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(ConnectorField("token", "رمز تطبيق خاص (Private App) من HubSpot")),
            setupUrl = "https://developers.hubspot.com/docs/api/private-apps",
            setupStepsAr = "أنشئ Private App في حساب HubSpot بصلاحيات CRM المطلوبة والصق رمزه.",
            scopesAr = "crm.objects.contacts.read وغيرها بحسب حاجتك"
        ),
        ConnectorDef(
            "salesforce", "Salesforce",
            "بيانات Salesforce في مؤسستك عبر REST API الرسمي.",
            ConnectorCategory.COMMERCE,
            authKind = ConnectorAuthKind.OAUTH_ACCESS_TOKEN,
            fields = listOf(
                ConnectorField("instance_url", "رابط مؤسستك https://….salesforce.com", secret = false),
                ConnectorField("access_token", "رمز وصول OAuth من تطبيقك المتصل")
            ),
            setupUrl = "https://help.salesforce.com/s/articleView?id=sf.connected_app_create.htm",
            setupStepsAr = "أنشئ Connected App في Salesforce والصق رمز وصول OAuth ورابط المؤسسة.",
            requirementsAr = "قد تحتاج موافقة مسؤول Salesforce على التطبيق المتصل وصلاحياته.",
            scopesAr = "api، refresh_token"
        ),
        ConnectorDef(
            "twilio", "Twilio",
            "حساب Twilio ورسائله عبر API الرسمي (الإرسال بإذنك).",
            ConnectorCategory.COMMUNICATION,
            authKind = ConnectorAuthKind.CLIENT_CREDENTIALS,
            fields = listOf(
                ConnectorField("account_sid", "Account SID", secret = false),
                ConnectorField("auth_token", "Auth Token")
            ),
            setupUrl = "https://console.twilio.com/",
            setupStepsAr = "من Twilio Console انسخ Account SID وAuth Token والصقهما.",
            requirementsAr = "إرسال SMS فعلي يحتاج رصيداً ورقماً/مرسلاً مسجلاً وامتثالاً لقوانين بلد المستقبِل.",
            scopesAr = "صلاحيات حسابك في Twilio"
        ),
        ConnectorDef(
            "sendgrid", "SendGrid",
            "حساب SendGrid وبريده عبر API الرسمي.",
            ConnectorCategory.COMMUNICATION,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(ConnectorField("api_key", "مفتاح API من SendGrid")),
            setupUrl = "https://app.sendgrid.com/settings/api_keys",
            setupStepsAr = "أنشئ مفتاح API مقيّد الصلاحيات في SendGrid والصقه.",
            scopesAr = "صلاحيات المفتاح التي تختارها"
        ),
        ConnectorDef(
            "mailchimp", "Mailchimp",
            "قوائم Mailchimp وحملاته عبر API الرسمي.",
            ConnectorCategory.COMMERCE,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(ConnectorField("api_key", "مفتاح API من Mailchimp (ينتهي بـ-usX)")),
            setupUrl = "https://us1.admin.mailchimp.com/account/api/",
            setupStepsAr = "أنشئ مفتاح API في حساب Mailchimp والصقه كاملاً مع لاحقة مركز البيانات.",
            scopesAr = "صلاحيات حسابك في Mailchimp"
        ),
        ConnectorDef(
            "zoom", "Zoom",
            "اجتماعات Zoom عبر Server-to-Server OAuth الرسمي.",
            ConnectorCategory.COMMUNICATION,
            authKind = ConnectorAuthKind.CLIENT_CREDENTIALS,
            fields = listOf(
                ConnectorField("account_id", "Account ID", secret = false),
                ConnectorField("client_id", "Client ID لتطبيق Server-to-Server", secret = false),
                ConnectorField("client_secret", "Client Secret")
            ),
            setupUrl = "https://marketplace.zoom.us/develop/create",
            setupStepsAr = "أنشئ تطبيق Server-to-Server OAuth في Zoom Marketplace وفعّله والصق معرّفاته.",
            requirementsAr = "حسابات المؤسسات قد تحتاج موافقة مسؤول Zoom على التطبيق.",
            scopesAr = "meeting:read، user:read بحسب ما تفعّله"
        ),
        ConnectorDef(
            "supabase", "Supabase",
            "مشروع Supabase الخاص بك عبر REST API الرسمي.",
            ConnectorCategory.DEVELOPER,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(
                ConnectorField("project_url", "رابط مشروعك https://….supabase.co", secret = false),
                ConnectorField("api_key", "مفتاح anon أو service_role (الأخير خطير: قراءة/كتابة كاملة)")
            ),
            setupUrl = "https://supabase.com/dashboard/project/_/settings/api",
            setupStepsAr = "من إعدادات API في مشروعك انسخ الرابط والمفتاح. فضّل anon مع RLS؛ service_role يتجاوز RLS فلا تستعمله إلا بوعي.",
            scopesAr = "بحسب المفتاح وسياسات RLS"
        ),
        ConnectorDef(
            "vercel", "Vercel",
            "مشاريع Vercel ونشراتها عبر API الرسمي.",
            ConnectorCategory.DEVELOPER,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(ConnectorField("token", "رمز وصول من Vercel")),
            setupUrl = "https://vercel.com/account/tokens",
            setupStepsAr = "أنشئ رمز وصول في حساب Vercel والصقه.",
            scopesAr = "صلاحيات حسابك/فريقك في Vercel"
        ),
        ConnectorDef(
            "cloudflare", "Cloudflare",
            "مناطق Cloudflare وDNS عبر API الرسمي.",
            ConnectorCategory.DEVELOPER,
            authKind = ConnectorAuthKind.API_KEY,
            fields = listOf(ConnectorField("api_token", "رمز API مقيّد من Cloudflare")),
            setupUrl = "https://dash.cloudflare.com/profile/api-tokens",
            setupStepsAr = "أنشئ رمز API بقالب قراءة المناطق/DNS فقط إن أمكن والصقه.",
            scopesAr = "Zone:Read، DNS:Read (أو أضيق ما يكفي)"
        )
    )

    fun byId(id: String): ConnectorDef? = all.firstOrNull { it.id == id }

    /** بحث عربي/إنجليزي في الاسم والوصف والفئة. نقي. */
    fun search(query: String, category: ConnectorCategory? = null): List<ConnectorDef> {
        val q = query.trim().lowercase()
        return all.filter { def ->
            (category == null || def.category == category) &&
                (q.isEmpty() || def.title.lowercase().contains(q) ||
                    def.id.contains(q) || def.descriptionAr.contains(query.trim()) ||
                    def.category.titleAr.contains(query.trim()))
        }.sortedWith(compareByDescending<ConnectorDef> { it.featured }.thenBy { it.title })
    }

    fun featured(): List<ConnectorDef> = all.filter { it.featured }
}

/** إزالة أي قيمة سرية من نص قبل عرضه/تسجيله. */
fun redactConnectorSecrets(text: String, values: Collection<String>): String {
    var out = text
    values.filter { it.length >= 6 }.forEach { out = out.replace(it, "••••") }
    return out.replace(Regex("(?i)bearer\\s+\\S+"), "Bearer ••••")
}

/**
 * التحقق من اكتمال حقول الربط قبل أي طلب شبكة. يعيد رسالة خطأ عربية
 * أو null إن كانت البيانات كافية لاختبار حقيقي. نقي.
 */
fun validateConnectorCredentials(
    def: ConnectorDef, values: Map<String, String>
): String? {
    fun v(id: String): String = values[id]?.trim().orEmpty()
    fun missing(field: ConnectorField): String =
        "حقل «${field.labelAr}» مطلوب لربط ${def.title}."
    // مجموعات بديلة: رمز وصول جاهز أو ثلاثي التجديد.
    when (def.id) {
        "gmail", "google_calendar", "google_drive", "google_docs",
        "google_sheets", "google_tasks" -> {
            val hasAccess = v("access_token").isNotEmpty()
            val hasRefresh = v("client_id").isNotEmpty() &&
                v("client_secret").isNotEmpty() && v("refresh_token").isNotEmpty()
            if (!hasAccess && !hasRefresh) return "الصق رمز وصول OAuth، أو Client ID + " +
                "Client Secret + Refresh Token معاً للتجديد التلقائي."
            return null
        }
        "outlook" -> {
            val hasAccess = v("access_token").isNotEmpty()
            val hasRefresh = v("client_id").isNotEmpty() && v("refresh_token").isNotEmpty()
            if (!hasAccess && !hasRefresh) return "الصق رمز وصول OAuth، أو Client ID + " +
                "Refresh Token (وClient Secret إن كان تطبيقك سرياً) للتجديد التلقائي."
            return null
        }
        "youtube" -> {
            if (v("api_key").isEmpty() && v("access_token").isEmpty()) {
                return "الصق مفتاح Google API أو رمز وصول OAuth."
            }
            return null
        }
    }
    def.fields.filter { it.required }.forEach { field ->
        if (v(field.id).isEmpty()) return missing(field)
    }
    // تحققات صيغة لا تكشف القيم.
    when (def.id) {
        "plaid" -> if (v("environment").lowercase() !in setOf("", "sandbox", "production")) {
            return "بيئة Plaid يجب أن تكون sandbox أو production."
        }
        "shopify" -> if (!v("shop_domain").lowercase()
                .matches(Regex("[a-z0-9][a-z0-9-]*\\.myshopify\\.com"))
        ) return "نطاق متجر Shopify يجب أن يكون بصيغة ….myshopify.com."
        "wordpress", "jira" -> if (!v("site_url").startsWith("https://")) {
            return "رابط الموقع يجب أن يبدأ بـhttps:// (لا نرسل بياناتك عبر HTTP)."
        }
        "salesforce" -> if (!v("instance_url").startsWith("https://") ||
            !v("instance_url").contains("salesforce.com")
        ) return "رابط مؤسسة Salesforce يجب أن يكون https://….salesforce.com."
        "supabase" -> if (!v("project_url").startsWith("https://") ||
            !v("project_url").contains(".supabase.co")
        ) return "رابط مشروع Supabase يجب أن يكون https://….supabase.co."
        "mailchimp" -> if (!v("api_key").contains("-")) {
            return "مفتاح Mailchimp يجب أن ينتهي بلاحقة مركز البيانات مثل -us21."
        }
        "slack" -> if (!v("bot_token").startsWith("xoxb-")) {
            return "رمز Slack المطلوب هو Bot Token ويبدأ بـxoxb-."
        }
    }
    return null
}

internal fun enc(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

internal fun bearer(token: String): Map<String, String> =
    mapOf("Authorization" to "Bearer $token", "Accept" to "application/json")

internal fun basicAuth(user: String, password: String): Map<String, String> {
    val encoded = java.util.Base64.getEncoder()
        .encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
    return mapOf("Authorization" to "Basic $encoded", "Accept" to "application/json")
}

/** هل يحتاج هذا الموصّل تبديل refresh/client credentials قبل الاختبار؟ */
fun connectorNeedsTokenExchange(
    def: ConnectorDef, values: Map<String, String>
): Boolean = when (def.id) {
    "gmail", "google_calendar", "google_drive", "google_docs",
    "google_sheets", "google_tasks", "outlook" ->
        values["access_token"].isNullOrBlank() &&
            !values["refresh_token"].isNullOrBlank()
    "paypal", "zoom" -> true
    else -> false
}

/** طلب تبديل الرمز الرسمي (refresh token أو client credentials). نقي. */
fun buildTokenExchangeRequest(
    def: ConnectorDef, values: Map<String, String>
): ConnectorHttpRequest? {
    fun v(id: String): String = values[id]?.trim().orEmpty()
    return when {
        def.id in setOf(
            "gmail", "google_calendar", "google_drive", "google_docs",
            "google_sheets", "google_tasks"
        ) -> ConnectorHttpRequest(
            "POST", "https://oauth2.googleapis.com/token",
            mapOf("Accept" to "application/json"),
            "grant_type=refresh_token&refresh_token=${enc(v("refresh_token"))}" +
                "&client_id=${enc(v("client_id"))}&client_secret=${enc(v("client_secret"))}",
            contentType = "application/x-www-form-urlencoded"
        )
        def.id == "outlook" -> ConnectorHttpRequest(
            "POST",
            "https://login.microsoftonline.com/common/oauth2/v2.0/token",
            mapOf("Accept" to "application/json"),
            "grant_type=refresh_token&refresh_token=${enc(v("refresh_token"))}" +
                "&client_id=${enc(v("client_id"))}" +
                (if (v("client_secret").isNotEmpty())
                    "&client_secret=${enc(v("client_secret"))}" else "") +
                "&scope=${enc("offline_access https://graph.microsoft.com/User.Read " +
                    "https://graph.microsoft.com/Mail.Read https://graph.microsoft.com/Mail.Send " +
                    "https://graph.microsoft.com/Calendars.ReadWrite")}",
            contentType = "application/x-www-form-urlencoded"
        )
        def.id == "paypal" -> ConnectorHttpRequest(
            "POST", "https://api-m.paypal.com/v1/oauth2/token",
            basicAuth(v("client_id"), v("secret")),
            "grant_type=client_credentials",
            contentType = "application/x-www-form-urlencoded"
        )
        def.id == "zoom" -> ConnectorHttpRequest(
            "POST",
            "https://zoom.us/oauth/token?grant_type=account_credentials" +
                "&account_id=${enc(v("account_id"))}",
            basicAuth(v("client_id"), v("client_secret")),
            body = null,
            contentType = "application/x-www-form-urlencoded"
        )
        else -> null
    }
}

/** استخراج رمز الوصول من رد التبديل دون عرضه. نقي. */
fun parseExchangedAccessToken(body: String): String? = runCatching {
    JSONObject(body).optString("access_token").takeIf(String::isNotBlank)
}.getOrNull()

/**
 * طلب اختبار اتصال حقيقي خفيف عبر API الرسمي لكل موصّل. يفترض أن
 * [validateConnectorCredentials] نجح وأن رمز الوصول (إن لزم تبديله)
 * موجود في access_token. نقي: لا ينفّذ شيئاً.
 */
fun buildConnectorTestRequest(
    def: ConnectorDef, values: Map<String, String>
): ConnectorHttpRequest {
    fun v(id: String): String = values[id]?.trim().orEmpty()
    fun access(): String = v("access_token").ifBlank { v("_access_token") }
    return when (def.id) {
        "github" -> ConnectorHttpRequest(
            "GET", "https://api.github.com/user",
            bearer(v("token")) + mapOf(
                "Accept" to "application/vnd.github+json",
                "X-GitHub-Api-Version" to "2022-11-28",
                "User-Agent" to "Matheus-Matheux"
            )
        )
        "gmail" -> ConnectorHttpRequest(
            "GET", "https://gmail.googleapis.com/gmail/v1/users/me/profile", bearer(access())
        )
        "google_calendar" -> ConnectorHttpRequest(
            "GET",
            "https://www.googleapis.com/calendar/v3/users/me/calendarList?maxResults=1",
            bearer(access())
        )
        "google_drive" -> ConnectorHttpRequest(
            "GET", "https://www.googleapis.com/drive/v3/about?fields=user", bearer(access())
        )
        "google_docs" -> ConnectorHttpRequest(
            "GET",
            "https://www.googleapis.com/drive/v3/files?pageSize=1&" +
                "q=${enc("mimeType='application/vnd.google-apps.document'")}&fields=files(id,name)",
            bearer(access())
        )
        "google_sheets" -> ConnectorHttpRequest(
            "GET",
            "https://www.googleapis.com/drive/v3/files?pageSize=1&" +
                "q=${enc("mimeType='application/vnd.google-apps.spreadsheet'")}&fields=files(id,name)",
            bearer(access())
        )
        "google_tasks" -> ConnectorHttpRequest(
            "GET", "https://tasks.googleapis.com/tasks/v1/users/@me/lists?maxResults=1",
            bearer(access())
        )
        "youtube" -> if (access().isNotEmpty()) ConnectorHttpRequest(
            "GET", "https://www.googleapis.com/youtube/v3/channels?part=id,snippet&mine=true",
            bearer(access())
        ) else ConnectorHttpRequest(
            "GET",
            "https://www.googleapis.com/youtube/v3/videos?part=id&chart=mostPopular&maxResults=1",
            mapOf("x-goog-api-key" to v("api_key"), "Accept" to "application/json")
        )
        "outlook" -> ConnectorHttpRequest(
            "GET", "https://graph.microsoft.com/v1.0/me", bearer(access())
        )
        "notion" -> ConnectorHttpRequest(
            "GET", "https://api.notion.com/v1/users/me",
            bearer(v("token")) + ("Notion-Version" to "2022-06-28")
        )
        "slack" -> ConnectorHttpRequest(
            "POST", "https://slack.com/api/auth.test", bearer(v("bot_token")), body = "{}"
        )
        "discord" -> ConnectorHttpRequest(
            "GET", "https://discord.com/api/v10/users/@me",
            mapOf("Authorization" to "Bot ${v("bot_token")}", "Accept" to "application/json")
        )
        // Telegram الرسمي لا يقبل الرمز إلا في الرابط؛ لا يُعرض هذا الرابط أبداً.
        "telegram" -> ConnectorHttpRequest(
            "GET", "https://api.telegram.org/bot${v("bot_token")}/getMe"
        )
        "whatsapp" -> ConnectorHttpRequest(
            "GET",
            "https://graph.facebook.com/v21.0/${enc(v("phone_number_id"))}" +
                "?fields=display_phone_number,verified_name",
            bearer(v("access_token"))
        )
        "instagram" -> ConnectorHttpRequest(
            "GET", "https://graph.instagram.com/me?fields=id,username",
            bearer(v("access_token"))
        )
        "facebook_pages" -> ConnectorHttpRequest(
            "GET", "https://graph.facebook.com/v21.0/me?fields=id,name",
            bearer(v("access_token"))
        )
        "x_twitter" -> ConnectorHttpRequest(
            "GET", "https://api.x.com/2/users/by/username/X", bearer(v("bearer_token"))
        )
        "linkedin" -> ConnectorHttpRequest(
            "GET", "https://api.linkedin.com/v2/userinfo", bearer(v("access_token"))
        )
        "reddit" -> ConnectorHttpRequest(
            "GET", "https://oauth.reddit.com/api/v1/me",
            bearer(v("access_token")) + ("User-Agent" to "Matheus-Matheux/1.0")
        )
        "plaid" -> {
            val env = v("environment").lowercase().ifBlank { "sandbox" }
            ConnectorHttpRequest(
                "POST", "https://$env.plaid.com/institutions/get_by_id",
                mapOf(
                    "PLAID-CLIENT-ID" to v("client_id"),
                    "PLAID-SECRET" to v("secret"),
                    "Accept" to "application/json"
                ),
                JSONObject()
                    .put("institution_id", "ins_3")
                    .put("country_codes", org.json.JSONArray(listOf("US")))
                    .toString()
            )
        }
        "stripe" -> ConnectorHttpRequest(
            "GET", "https://api.stripe.com/v1/balance", bearer(v("secret_key"))
        )
        // PayPal/Zoom: الاختبار الحقيقي هو نجاح تبديل client credentials نفسه؛
        // المنفّذ يعامل رد التبديل كاختبار (انظر ConnectorExecutor.test).
        "paypal", "zoom" -> buildTokenExchangeRequest(def, values)
            ?: error("تعذّر بناء طلب اختبار ${def.title}")
        "quickbooks" -> ConnectorHttpRequest(
            "GET",
            "https://quickbooks.api.intuit.com/v3/company/${enc(v("realm_id"))}" +
                "/companyinfo/${enc(v("realm_id"))}",
            bearer(v("access_token"))
        )
        "spotify" -> ConnectorHttpRequest(
            "GET", "https://api.spotify.com/v1/me", bearer(v("access_token"))
        )
        "dropbox" -> ConnectorHttpRequest(
            "POST", "https://api.dropboxapi.com/2/users/get_current_account",
            bearer(v("access_token")), body = "null"
        )
        "airtable" -> ConnectorHttpRequest(
            "GET", "https://api.airtable.com/v0/meta/whoami", bearer(v("token"))
        )
        "todoist" -> ConnectorHttpRequest(
            "GET", "https://api.todoist.com/rest/v2/projects", bearer(v("token"))
        )
        // Trello الرسمي يطلب المفتاح والرمز في الرابط؛ لا يُعرض الرابط أبداً.
        "trello" -> ConnectorHttpRequest(
            "GET",
            "https://api.trello.com/1/members/me?key=${enc(v("api_key"))}&token=${enc(v("token"))}"
        )
        "asana" -> ConnectorHttpRequest(
            "GET", "https://app.asana.com/api/1.0/users/me", bearer(v("token"))
        )
        "linear" -> ConnectorHttpRequest(
            "POST", "https://api.linear.app/graphql",
            mapOf("Authorization" to v("api_key"), "Accept" to "application/json"),
            JSONObject().put("query", "query { viewer { id name email } }").toString()
        )
        "jira" -> ConnectorHttpRequest(
            "GET", "${v("site_url").trimEnd('/')}/rest/api/3/myself",
            basicAuth(v("email"), v("api_token"))
        )
        "gitlab" -> ConnectorHttpRequest(
            "GET", "https://gitlab.com/api/v4/user",
            mapOf("PRIVATE-TOKEN" to v("token"), "Accept" to "application/json")
        )
        "wordpress" -> ConnectorHttpRequest(
            "GET", "${v("site_url").trimEnd('/')}/wp-json/wp/v2/users/me",
            basicAuth(v("username"), v("app_password"))
        )
        "shopify" -> ConnectorHttpRequest(
            "GET", "https://${v("shop_domain").lowercase()}/admin/api/2024-10/shop.json",
            mapOf(
                "X-Shopify-Access-Token" to v("access_token"),
                "Accept" to "application/json"
            )
        )
        "hubspot" -> ConnectorHttpRequest(
            "GET", "https://api.hubapi.com/crm/v3/objects/contacts?limit=1",
            bearer(v("token"))
        )
        "salesforce" -> ConnectorHttpRequest(
            "GET", "${v("instance_url").trimEnd('/')}/services/data/v59.0/limits",
            bearer(v("access_token"))
        )
        "twilio" -> ConnectorHttpRequest(
            "GET",
            "https://api.twilio.com/2010-04-01/Accounts/${enc(v("account_sid"))}.json",
            basicAuth(v("account_sid"), v("auth_token"))
        )
        "sendgrid" -> ConnectorHttpRequest(
            "GET", "https://api.sendgrid.com/v3/user/profile", bearer(v("api_key"))
        )
        "mailchimp" -> {
            val dc = v("api_key").substringAfterLast('-')
            ConnectorHttpRequest(
                "GET", "https://$dc.api.mailchimp.com/3.0/ping",
                basicAuth("matheus", v("api_key"))
            )
        }
        "supabase" -> ConnectorHttpRequest(
            "GET", "${v("project_url").trimEnd('/')}/rest/v1/",
            mapOf(
                "apikey" to v("api_key"),
                "Authorization" to "Bearer ${v("api_key")}",
                "Accept" to "application/json"
            )
        )
        "vercel" -> ConnectorHttpRequest(
            "GET", "https://api.vercel.com/v2/user", bearer(v("token"))
        )
        "cloudflare" -> ConnectorHttpRequest(
            "GET", "https://api.cloudflare.com/client/v4/user/tokens/verify",
            bearer(v("api_token"))
        )
        else -> error("موصّل غير معروف: ${def.id}")
    }
}

data class ConnectorTestOutcome(
    val ok: Boolean,
    val messageAr: String,
    val accountLabel: String? = null
)

/** تفسير رد اختبار الاتصال بصدق، مع تنقية أي سر من الرسالة. نقي. */
fun interpretConnectorTestResponse(
    def: ConnectorDef,
    httpCode: Int,
    body: String,
    secretValues: Collection<String> = emptyList()
): ConnectorTestOutcome {
    val json = runCatching { JSONObject(body) }.getOrNull()
    // خدمات ترد 200 مع ok:false (Slack/Telegram) أو success:false (Cloudflare).
    val explicitFailure = json?.let {
        (it.has("ok") && !it.optBoolean("ok", true)) ||
            (it.has("success") && !it.optBoolean("success", true))
    } == true
    val label = json?.let { extractAccountLabel(def, it) }
    fun clean(text: String): String =
        redactConnectorSecrets(text, secretValues).take(400)
    if (httpCode in 200..299 && !explicitFailure) {
        return ConnectorTestOutcome(
            true,
            clean(
                "✓ الاتصال بـ${def.title} ناجح فعلياً عبر API الرسمي" +
                    (label?.let { " — الحساب: $it" } ?: "") + "."
            ),
            label
        )
    }
    val detail = json?.let { extractErrorDetail(it) }
    val reason = when {
        explicitFailure -> "رفضت الخدمة البيانات رغم رد 200" +
            (detail?.let { ": $it" } ?: "")
        httpCode == 401 || httpCode == 403 ->
            "بيانات الربط مرفوضة ($httpCode): الرمز/المفتاح خاطئ أو منتهٍ أو بلا صلاحية كافية" +
                (detail?.let { " — $it" } ?: "")
        httpCode == 404 -> "النهاية/الحساب غير موجود ($httpCode)؛ تحقق من المعرّفات والصلاحيات" +
            (detail?.let { " — $it" } ?: "")
        httpCode == 429 -> "بلغت حد معدل ${def.title} (429)؛ انتظر ثم أعد الاختبار"
        httpCode in 500..599 -> "خادم ${def.title} غير متاح مؤقتاً ($httpCode)"
        else -> "فشل اختبار ${def.title} (HTTP $httpCode)" +
            (detail?.let { " — $it" } ?: "")
    }
    return ConnectorTestOutcome(false, clean("$reason. لم يُدّعَ الاتصال."))
}

private fun extractAccountLabel(def: ConnectorDef, json: JSONObject): String? {
    fun s(obj: JSONObject?, key: String): String? =
        obj?.optString(key)?.trim()?.takeIf(String::isNotBlank)
    val candidates = when (def.id) {
        "github", "gitlab" -> listOf(s(json, "login"), s(json, "username"), s(json, "name"))
        "gmail" -> listOf(s(json, "emailAddress"))
        "google_drive" -> listOf(s(json.optJSONObject("user"), "emailAddress"),
            s(json.optJSONObject("user"), "displayName"))
        "outlook", "linkedin" -> listOf(s(json, "mail"), s(json, "userPrincipalName"),
            s(json, "email"), s(json, "name"))
        "notion" -> listOf(s(json, "name"),
            s(json.optJSONObject("bot")?.optJSONObject("owner")?.optJSONObject("user"), "name"))
        "slack" -> listOf(s(json, "team"), s(json, "user"))
        "discord", "reddit", "instagram", "trello" ->
            listOf(s(json, "username"), s(json, "name"))
        "telegram" -> listOf(s(json.optJSONObject("result"), "username"),
            s(json.optJSONObject("result"), "first_name"))
        "whatsapp" -> listOf(s(json, "verified_name"), s(json, "display_phone_number"))
        "facebook_pages", "spotify", "jira", "wordpress" ->
            listOf(s(json, "name"), s(json, "display_name"), s(json, "displayName"))
        "dropbox" -> listOf(s(json, "email"), s(json.optJSONObject("name"), "display_name"))
        "airtable" -> listOf(s(json, "email"), s(json, "id"))
        "plaid" -> listOf(s(json.optJSONObject("institution"), "name"))
        "stripe" -> listOf(s(json, "country")?.let { "حساب Stripe ($it)" })
        "quickbooks" -> listOf(s(json.optJSONObject("CompanyInfo"), "CompanyName"))
        "shopify" -> listOf(s(json.optJSONObject("shop"), "name"),
            s(json.optJSONObject("shop"), "domain"))
        "twilio" -> listOf(s(json, "friendly_name"))
        "sendgrid" -> listOf(s(json, "email"), s(json, "username"))
        "mailchimp" -> listOf(s(json, "health_status"))
        "vercel" -> listOf(s(json.optJSONObject("user"), "username"),
            s(json.optJSONObject("user"), "email"))
        "cloudflare" -> listOf(s(json.optJSONObject("result"), "status")?.let { "رمز $it" })
        "linear" -> listOf(
            s(json.optJSONObject("data")?.optJSONObject("viewer"), "name"),
            s(json.optJSONObject("data")?.optJSONObject("viewer"), "email")
        )
        "asana" -> listOf(s(json.optJSONObject("data"), "name"),
            s(json.optJSONObject("data"), "email"))
        else -> listOf(s(json, "name"), s(json, "email"), s(json, "username"), s(json, "id"))
    }
    return candidates.firstOrNull { !it.isNullOrBlank() }?.take(80)
}

private fun extractErrorDetail(json: JSONObject): String? {
    fun s(key: String): String? = json.optString(key).trim().takeIf(String::isNotBlank)
    val errorObj = json.optJSONObject("error")
    val fromError = errorObj?.let {
        it.optString("message").trim().takeIf(String::isNotBlank)
            ?: it.optString("status").trim().takeIf(String::isNotBlank)
    }
    val errorsArray = json.optJSONArray("errors")
    val fromArray = errorsArray?.optJSONObject(0)?.let {
        it.optString("message").trim().takeIf(String::isNotBlank)
            ?: it.optString("detail").trim().takeIf(String::isNotBlank)
            ?: it.optString("title").trim().takeIf(String::isNotBlank)
    }
    return (fromError ?: s("error_description") ?: s("error")?.takeIf { it.length < 200 }
        ?: s("message") ?: s("description") ?: s("error_message")
        ?: s("error_code") ?: fromArray)?.take(200)
}
