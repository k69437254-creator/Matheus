package com.matheus.app

import com.matheus.app.ai.connectors.ConnectorCatalog
import com.matheus.app.ai.connectors.ConnectorCategory
import com.matheus.app.ai.connectors.ConnectorStateLogic
import com.matheus.app.ai.connectors.ConnectorStatus
import com.matheus.app.ai.connectors.ConnectorTestRecord
import com.matheus.app.ai.connectors.ConnectorToolRequests
import com.matheus.app.ai.connectors.ConnectorTools
import com.matheus.app.ai.connectors.buildConnectorTestRequest
import com.matheus.app.ai.connectors.buildTokenExchangeRequest
import com.matheus.app.ai.connectors.connectorFingerprint
import com.matheus.app.ai.connectors.connectorNeedsTokenExchange
import com.matheus.app.ai.connectors.interpretConnectorTestResponse
import com.matheus.app.ai.connectors.parseExchangedAccessToken
import com.matheus.app.ai.connectors.redactConnectorSecrets
import com.matheus.app.ai.connectors.validateConnectorCredentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * بند 2: كتالوج الموصّلات وحالتها الصادقة وبناء طلبات الاختبار/الأدوات
 * الرسمية وتفسير ردودها — منطق نقي بلا شبكة وبلا أسرار حقيقية.
 */
class ConnectorsTest {

    @Test fun catalogIsWideWithRequiredServices() {
        val ids = ConnectorCatalog.all.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue("كتالوج واسع: ${ids.size}", ids.size >= 30)
        listOf(
            "github", "gmail", "google_calendar", "google_drive", "google_docs",
            "instagram", "plaid", "stripe", "notion", "slack"
        ).forEach { assertTrue("موصّل مطلوب مفقود: $it", it in ids) }
        // كل موصّل: وصف عربي وخطوات رسمية ورابط https وحقول.
        ConnectorCatalog.all.forEach { def ->
            assertTrue(def.id, def.descriptionAr.isNotBlank())
            assertTrue(def.id, def.setupStepsAr.isNotBlank())
            assertTrue(def.id, def.setupUrl.startsWith("https://"))
            assertTrue(def.id, def.fields.isNotEmpty())
        }
        // فئات متعددة ومميزة موجودة.
        assertTrue(ConnectorCatalog.featured().size >= 6)
        ConnectorCategory.values().forEach { category ->
            assertTrue(category.titleAr, ConnectorCatalog.all.any { it.category == category })
        }
    }

    @Test fun searchAndCategoryFilterWork() {
        assertTrue(ConnectorCatalog.search("gmail").any { it.id == "gmail" })
        assertTrue(ConnectorCatalog.search("بريد").any { it.id == "gmail" })
        val finance = ConnectorCatalog.search("", ConnectorCategory.FINANCE)
        assertTrue(finance.isNotEmpty())
        assertTrue(finance.all { it.category == ConnectorCategory.FINANCE })
        assertTrue(finance.any { it.id == "plaid" })
        // المميزة أولاً في النتائج.
        val all = ConnectorCatalog.search("")
        assertTrue(all.first().featured)
    }

    @Test fun approvalRequirementsAreHonest() {
        // خدمات تحتاج مراجعة/موافقة تُعرض بمتطلباتها ولا تُدّعى مربوطة.
        listOf("instagram", "plaid", "whatsapp", "linkedin", "x_twitter").forEach { id ->
            assertNotNull(id, ConnectorCatalog.byId(id)!!.requirementsAr)
        }
    }

    @Test fun stateIsConnectedOnlyAfterRealTestOfSameCredentials() {
        val creds = mapOf("token" to "secret-value-123")
        val fingerprint = connectorFingerprint(creds)
        // بلا بيانات: غير متصل.
        assertEquals(
            ConnectorStatus.NOT_CONNECTED,
            ConnectorStateLogic.evaluate(false, "", null).status
        )
        // بيانات محفوظة بلا اختبار: ليست «متصل».
        assertEquals(
            ConnectorStatus.SAVED_UNTESTED,
            ConnectorStateLogic.evaluate(true, fingerprint, null).status
        )
        // اختبار ناجح لنفس البصمة: متصل.
        val ok = ConnectorTestRecord(true, fingerprint, 1000, "ناجح", "aram")
        val connected = ConnectorStateLogic.evaluate(true, fingerprint, ok)
        assertTrue(connected.isConnected)
        assertEquals("aram", connected.accountLabel)
        // تغيّرت البيانات بعد الاختبار: يعود «لم يُختبر» ولا يدّعي الاتصال.
        val changed = connectorFingerprint(mapOf("token" to "other-secret-456"))
        assertEquals(
            ConnectorStatus.SAVED_UNTESTED,
            ConnectorStateLogic.evaluate(true, changed, ok).status
        )
        // اختبار فاشل: حالة فشل صريحة.
        val failed = ConnectorTestRecord(false, fingerprint, 1000, "مرفوض")
        assertEquals(
            ConnectorStatus.TEST_FAILED,
            ConnectorStateLogic.evaluate(true, fingerprint, failed).status
        )
    }

    @Test fun validationAcceptsAlternativesAndRejectsBadShapes() {
        val gmail = ConnectorCatalog.byId("gmail")!!
        assertNotNull(validateConnectorCredentials(gmail, emptyMap()))
        assertNull(validateConnectorCredentials(gmail, mapOf("access_token" to "ya29.x")))
        assertNull(
            validateConnectorCredentials(
                gmail,
                mapOf(
                    "client_id" to "id", "client_secret" to "sec",
                    "refresh_token" to "ref"
                )
            )
        )
        // refresh بلا client secret لا يكفي لـGoogle.
        assertNotNull(
            validateConnectorCredentials(
                gmail, mapOf("client_id" to "id", "refresh_token" to "ref")
            )
        )
        val plaid = ConnectorCatalog.byId("plaid")!!
        assertNotNull(
            validateConnectorCredentials(
                plaid,
                mapOf("client_id" to "c", "secret" to "s", "environment" to "mars")
            )
        )
        assertNull(
            validateConnectorCredentials(
                plaid, mapOf("client_id" to "c", "secret" to "s")
            )
        )
        val wordpress = ConnectorCatalog.byId("wordpress")!!
        assertNotNull(
            validateConnectorCredentials(
                wordpress,
                mapOf(
                    "site_url" to "http://example.com",
                    "username" to "aram", "app_password" to "xxxx"
                )
            )
        )
        val slack = ConnectorCatalog.byId("slack")!!
        assertNotNull(
            validateConnectorCredentials(slack, mapOf("bot_token" to "xoxp-user-token"))
        )
        assertNull(
            validateConnectorCredentials(slack, mapOf("bot_token" to "xoxb-123"))
        )
    }

    @Test fun testRequestsHitOfficialApisWithoutSecretsInUrls() {
        val secret = "super-secret-value-987"
        // GitHub/Gmail/Stripe/Plaid: السر في الترويسة/الجسم لا الرابط.
        val github = buildConnectorTestRequest(
            ConnectorCatalog.byId("github")!!, mapOf("token" to secret)
        )
        assertEquals("https://api.github.com/user", github.url)
        assertFalse(github.url.contains(secret))
        assertEquals("Bearer $secret", github.headers["Authorization"])
        assertFalse(github.redacted(listOf(secret)).contains(secret))

        val gmail = buildConnectorTestRequest(
            ConnectorCatalog.byId("gmail")!!, mapOf("access_token" to secret)
        )
        assertTrue(gmail.url.startsWith("https://gmail.googleapis.com/"))
        assertFalse(gmail.url.contains(secret))

        val plaid = buildConnectorTestRequest(
            ConnectorCatalog.byId("plaid")!!,
            mapOf("client_id" to "cid", "secret" to secret, "environment" to "sandbox")
        )
        assertEquals("https://sandbox.plaid.com/institutions/get_by_id", plaid.url)
        assertEquals(secret, plaid.headers["PLAID-SECRET"])
        assertFalse(plaid.redacted(listOf(secret, "cid")).contains(secret))

        val stripe = buildConnectorTestRequest(
            ConnectorCatalog.byId("stripe")!!, mapOf("secret_key" to secret)
        )
        assertEquals("https://api.stripe.com/v1/balance", stripe.url)

        val instagram = buildConnectorTestRequest(
            ConnectorCatalog.byId("instagram")!!, mapOf("access_token" to secret)
        )
        assertTrue(instagram.url.startsWith("https://graph.instagram.com/"))
        assertFalse(instagram.url.contains(secret))

        // كل موصّل في الكتالوج له بانٍ لطلب اختبار (لا استثناء «غير معروف»).
        ConnectorCatalog.all.forEach { def ->
            val values = def.fields.associate { field ->
                field.id to when (field.id) {
                    "environment" -> "sandbox"
                    "shop_domain" -> "aram.myshopify.com"
                    "site_url" -> "https://aram.atlassian.net"
                    "instance_url" -> "https://aram.my.salesforce.com"
                    "project_url" -> "https://abc.supabase.co"
                    "api_key" -> if (def.id == "mailchimp") "key-us21" else secret
                    "bot_token" -> if (def.id == "slack") "xoxb-$secret" else secret
                    "phone_number_id", "realm_id", "account_sid", "account_id" -> "12345"
                    "email" -> "aram@example.com"
                    else -> secret
                }
            }
            val request = buildConnectorTestRequest(def, values)
            assertTrue(def.id, request.url.startsWith("https://"))
            // Telegram/Trello وحدهما يفرضان الرمز في الرابط رسمياً.
            if (def.id !in setOf("telegram", "trello")) {
                assertFalse("${def.id}: سر في الرابط", request.url.contains(secret))
            }
            assertFalse(
                "${def.id}: سر في الصيغة المنقّاة",
                request.redacted(values.values).contains(secret)
            )
        }
    }

    @Test fun tokenExchangeBuildersAreOfficial() {
        val gmail = ConnectorCatalog.byId("gmail")!!
        val refreshValues = mapOf(
            "client_id" to "cid", "client_secret" to "csec", "refresh_token" to "rtok"
        )
        assertTrue(connectorNeedsTokenExchange(gmail, refreshValues))
        assertFalse(
            connectorNeedsTokenExchange(gmail, refreshValues + ("access_token" to "at"))
        )
        val exchange = buildTokenExchangeRequest(gmail, refreshValues)!!
        assertEquals("https://oauth2.googleapis.com/token", exchange.url)
        assertEquals("application/x-www-form-urlencoded", exchange.contentType)
        assertTrue(exchange.body!!.contains("grant_type=refresh_token"))
        assertEquals("abc", parseExchangedAccessToken("""{"access_token":"abc"}"""))
        assertNull(parseExchangedAccessToken("""{"error":"invalid_grant"}"""))
    }

    @Test fun testResponseInterpretationIsHonestAndRedacted() {
        val github = ConnectorCatalog.byId("github")!!
        val ok = interpretConnectorTestResponse(
            github, 200, """{"login":"aram","name":"Aram"}"""
        )
        assertTrue(ok.ok)
        assertEquals("aram", ok.accountLabel)

        val rejected = interpretConnectorTestResponse(
            github, 401, """{"message":"Bad credentials"}"""
        )
        assertFalse(rejected.ok)
        assertTrue(rejected.messageAr.contains("لم يُدّعَ الاتصال"))

        // Slack يرد 200 مع ok:false — ليس نجاحاً.
        val slack = ConnectorCatalog.byId("slack")!!
        val slackFail = interpretConnectorTestResponse(
            slack, 200, """{"ok":false,"error":"invalid_auth"}"""
        )
        assertFalse(slackFail.ok)
        val slackOk = interpretConnectorTestResponse(
            slack, 200, """{"ok":true,"team":"Aram WS","user":"bot"}"""
        )
        assertTrue(slackOk.ok)
        assertEquals("Aram WS", slackOk.accountLabel)

        // سر يتسرب في تفصيل الخطأ يُنقّى.
        val secret = "leaked-secret-123"
        val leaky = interpretConnectorTestResponse(
            github, 403, """{"message":"token $secret denied"}""", listOf(secret)
        )
        assertFalse(leaky.messageAr.contains(secret))
        assertFalse(redactConnectorSecrets("Bearer $secret", listOf(secret)).contains(secret))
    }

    @Test fun toolRegistryReadsDirectAndWritesGated() {
        assertTrue(ConnectorTools.tools.size >= 40)
        assertEquals(
            ConnectorTools.tools.size, ConnectorTools.TOOL_NAMES.size
        )
        // كل أداة لموصّل موجود في الكتالوج.
        ConnectorTools.tools.forEach { tool ->
            assertNotNull(tool.name, ConnectorCatalog.byId(tool.connectorId))
        }
        // كتابات معروفة موسومة write (تمرّ ببوابة الإذن)، قراءات لا.
        listOf("gmail_send", "slack_post", "telegram_send", "whatsapp_send", "calendar_create")
            .forEach { assertTrue(it, ConnectorTools.byName(it)!!.write) }
        listOf("gmail_search", "stripe_balance", "plaid_accounts", "instagram_me")
            .forEach { assertFalse(it, ConnectorTools.byName(it)!!.write) }
        // مواصفة البرومبت تذكر الأدوات وبوابة الإذن.
        val spec = ConnectorTools.specForPrompt()
        assertTrue(spec.contains("gmail_send"))
        assertTrue(spec.contains("بإذنه"))
    }

    @Test fun toolRequestsAreOfficialAndPermissionDetailHasNoSecrets() {
        val gmailSend = ConnectorTools.byName("gmail_send")!!
        val request = ConnectorToolRequests.build(
            gmailSend, ConnectorCatalog.byId("gmail")!!,
            mapOf("access_token" to "secret-token-1"),
            mapOf("to" to "a@example.com", "subject" to "مرحبا", "body" to "نص")
        )
        assertEquals(
            "https://gmail.googleapis.com/gmail/v1/users/me/messages/send", request.url
        )
        assertFalse(request.url.contains("secret-token-1"))
        val detail = ConnectorToolRequests.permissionDetailAr(
            gmailSend,
            mapOf("to" to "a@example.com", "subject" to "مرحبا", "body" to "نص")
        )
        assertTrue(detail.contains("a@example.com"))
        assertFalse(detail.contains("secret"))

        // Plaid بلا Access Token لعنصر بنكي: خطأ صادق لا طلب وهمي.
        val plaidTool = ConnectorTools.byName("plaid_accounts")!!
        val failure = runCatching {
            ConnectorToolRequests.build(
                plaidTool, ConnectorCatalog.byId("plaid")!!,
                mapOf("client_id" to "c", "secret" to "s"), emptyMap()
            )
        }
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("Plaid Link"))
    }

    @Test fun connectCardUsesExistingRichCardMechanism() {
        val card = ConnectorTools.connectCard("gmail", "أحتاج بريدك لإتمام المهمة")!!
        assertEquals("ACCOUNT_CONNECT", card.type.name)
        assertTrue(card.url!!.startsWith("https://"))
        assertTrue(card.body.contains("لا ترسله في المحادثة"))
        assertNull(ConnectorTools.connectCard("nope"))
    }
}
