package com.matheus.app.ai.connectors

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.matheus.app.ai.workshop.GitHubTokenVault
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * حفظ بيانات ربط الموصّلات مشفرة بنفس آلية التطبيق القائمة
 * (Android Keystore + AES-GCM، كما في ApiKeyVault وGitHubTokenVault):
 * كل موصّل خريطة حقول JSON مشفرة في SharedPreferences خاصة، وسجل
 * اختبار منفصل لا يحمل أي سر (بصمة + وقت + رسالة). GitHub استثناء
 * مقصود: بياناته تبقى في [GitHubTokenVault] القائم حتى لا يتشتت
 * الربط الحالي ولا ينكسر، وهذا المخزن يقرأ/يكتب عبره.
 */
class ConnectorStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs =
        appContext.getSharedPreferences("matheux_connectors", Context.MODE_PRIVATE)
    private val alias = "matheux-connectors-aes"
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

    /** بيانات الربط المحفوظة (قيم خام — للاستعمال الداخلي فقط، لا للعرض/السجل). */
    fun credentials(connectorId: String): Map<String, String> {
        if (connectorId == "github") {
            val vault = GitHubTokenVault(appContext)
            val out = mutableMapOf<String, String>()
            vault.token()?.let { out["token"] = it }
            vault.clientId()?.let { out["client_id"] = it }
            return out
        }
        val raw = decrypt(prefs.getString("cred:$connectorId", null)) ?: return emptyMap()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return json.keys().asSequence()
            .associateWith { json.optString(it) }
            .filterValues { it.isNotBlank() }
    }

    fun hasCredentials(connectorId: String): Boolean =
        credentials(connectorId).isNotEmpty()

    /**
     * حفظ بيانات ربط كاملة مشفرة والتحقق من قراءتها. لا يُكتب فوق
     * محفوظ بقيم فارغة: الحقول الفارغة تُحذف من الخريطة الجديدة فقط
     * إن أرسلها المستدعي صراحة ضمن خريطة كاملة.
     */
    fun save(connectorId: String, values: Map<String, String>) {
        val clean = values.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
        require(clean.isNotEmpty()) { "لا بيانات لحفظها" }
        require(clean.values.all { it.length <= 8192 }) { "قيمة حقل طويلة جداً" }
        if (connectorId == "github") {
            val vault = GitHubTokenVault(appContext)
            clean["token"]?.let { vault.savePat(it) }
            clean["client_id"]?.let { vault.saveClientId(it) }
            return
        }
        val json = JSONObject()
        clean.forEach { (k, v) -> json.put(k, v) }
        val written = prefs.edit()
            .putString("cred:$connectorId", encrypt(json.toString())).commit()
        check(written) { "فشلت كتابة بيانات الربط على القرص" }
        check(credentials(connectorId) == clean) { "حُفظت البيانات لكن تعذّرت قراءتها للتحقق" }
    }

    /** فصل الموصّل: حذف بياناته وسجل اختباره نهائياً من الجهاز. */
    fun disconnect(connectorId: String) {
        if (connectorId == "github") {
            val vault = GitHubTokenVault(appContext)
            vault.clearPat(); vault.clearOAuthToken(); vault.clearClientId()
        }
        prefs.edit().remove("cred:$connectorId").remove("test:$connectorId").commit()
    }

    fun recordTest(connectorId: String, record: ConnectorTestRecord) {
        val json = JSONObject()
            .put("ok", record.ok)
            .put("fingerprint", record.credentialsFingerprint)
            .put("testedAtMs", record.testedAtMs)
            .put("messageAr", record.messageAr.take(500))
            .put("accountLabel", record.accountLabel ?: "")
        prefs.edit().putString("test:$connectorId", json.toString()).commit()
    }

    fun testRecord(connectorId: String): ConnectorTestRecord? =
        prefs.getString("test:$connectorId", null)?.let { raw ->
            runCatching {
                val json = JSONObject(raw)
                ConnectorTestRecord(
                    ok = json.optBoolean("ok"),
                    credentialsFingerprint = json.optString("fingerprint"),
                    testedAtMs = json.optLong("testedAtMs"),
                    messageAr = json.optString("messageAr"),
                    accountLabel = json.optString("accountLabel").takeIf(String::isNotBlank)
                )
            }.getOrNull()
        }

    /** الحالة الصادقة الحالية لموصّل واحد. */
    fun state(def: ConnectorDef): ConnectorState {
        val creds = credentials(def.id)
        return ConnectorStateLogic.evaluate(
            hasCredentials = creds.isNotEmpty(),
            currentFingerprint = connectorFingerprint(creds),
            record = testRecord(def.id)
        )
    }

    fun connectedCount(): Int =
        ConnectorCatalog.all.count { state(it).isConnected }
}

/** نقل HTTP قابل للحقن للاختبار؛ الافتراضي HttpURLConnection بمهلات محدودة. */
fun interface ConnectorTransport {
    fun execute(request: ConnectorHttpRequest): ConnectorHttpResponse
}

data class ConnectorHttpResponse(val code: Int, val body: String)

object DefaultConnectorTransport : ConnectorTransport {
    override fun execute(request: ConnectorHttpRequest): ConnectorHttpResponse {
        val connection = (URL(request.url).openConnection() as HttpURLConnection).apply {
            requestMethod = request.method
            connectTimeout = 12_000
            readTimeout = 30_000
            useCaches = false
            setRequestProperty("Accept", "application/json")
            request.headers.forEach { (name, value) -> setRequestProperty(name, value) }
            if (request.body != null) {
                doOutput = true
                setRequestProperty("Content-Type", request.contentType)
            }
        }
        return try {
            if (request.body != null) {
                connection.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            // سقف قراءة يحمي الذاكرة من ردود ضخمة؛ الأدوات تقصّ أكثر من ذلك.
            val body = stream?.bufferedReader()?.use { reader ->
                val buffer = CharArray(8192)
                val out = StringBuilder()
                while (out.length < 512_000) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    out.append(buffer, 0, read)
                }
                out.toString()
            }.orEmpty()
            ConnectorHttpResponse(code, body)
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * منفّذ اختبارات/طلبات الموصّلات: يبدّل refresh/client credentials
 * رسمياً عند الحاجة، ينفّذ طلب الاختبار الحقيقي، ويسجّل النتيجة
 * مربوطة ببصمة البيانات. الأسرار لا تدخل الرسائل ولا السجلات.
 * كل الدوال حاجبة (blocking) — تُستدعى من Dispatchers.IO.
 */
class ConnectorExecutor(
    private val store: ConnectorStore,
    private val transport: ConnectorTransport = DefaultConnectorTransport,
    private val clock: () -> Long = System::currentTimeMillis
) {
    /**
     * بيانات جاهزة للاستعمال مع رمز وصول مبدَّل عند الحاجة، أو رسالة
     * خطأ عربية. الرمز المبدَّل لا يُحفظ (قصير العمر) ولا يُعرض.
     */
    fun resolveCredentials(
        def: ConnectorDef, values: Map<String, String>
    ): Pair<Map<String, String>?, String?> {
        validateConnectorCredentials(def, values)?.let { return null to it }
        if (!connectorNeedsTokenExchange(def, values)) return values to null
        val exchange = buildTokenExchangeRequest(def, values)
            ?: return null to "تعذّر بناء طلب تبديل الرمز لـ${def.title}."
        val response = try {
            transport.execute(exchange)
        } catch (error: Exception) {
            return null to "تعذّر الوصول إلى ${def.title} لتبديل الرمز عبر الشبكة" +
                " (${error.message ?: error.javaClass.simpleName})؛ لا حكم على بياناتك بعد."
        }
        val token = if (response.code in 200..299) {
            parseExchangedAccessToken(response.body)
        } else null
        if (token == null) {
            return null to interpretConnectorTestResponse(
                def, response.code, response.body, values.values
            ).messageAr.replace("اختبار", "تبديل رمز")
        }
        return (values + ("_access_token" to token)) to null
    }

    /**
     * اختبار اتصال حقيقي وحفظ نتيجته. إن مُرّرت [values] تُحفظ أولاً
     * (حفظ + اختبار بخطوة واحدة من الواجهة)؛ الحالة لا تصبح «متصل»
     * إلا بنجاح هذا الاختبار فعلياً.
     */
    fun testAndRecord(
        def: ConnectorDef, values: Map<String, String>? = null
    ): ConnectorState {
        if (values != null) {
            val clean = values.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
            validateConnectorCredentials(def, clean)?.let { error ->
                return ConnectorState(ConnectorStatus.TEST_FAILED, error)
            }
            runCatching { store.save(def.id, clean) }.getOrElse { error ->
                return ConnectorState(
                    ConnectorStatus.TEST_FAILED,
                    "تعذّر حفظ بيانات ${def.title} مشفرة: ${error.message ?: "خطأ غير معروف"}"
                )
            }
        }
        val creds = store.credentials(def.id)
        if (creds.isEmpty()) {
            return ConnectorState(
                ConnectorStatus.NOT_CONNECTED,
                "لا بيانات ربط محفوظة لـ${def.title} بعد؛ أدخلها أولاً."
            )
        }
        val fingerprint = connectorFingerprint(creds)
        val outcome = runTest(def, creds)
        store.recordTest(
            def.id,
            ConnectorTestRecord(outcome.ok, fingerprint, clock(), outcome.messageAr, outcome.accountLabel)
        )
        return store.state(def)
    }

    private fun runTest(
        def: ConnectorDef, creds: Map<String, String>
    ): ConnectorTestOutcome {
        validateConnectorCredentials(def, creds)?.let {
            return ConnectorTestOutcome(false, it)
        }
        // PayPal/Zoom: نجاح تبديل client credentials هو الاختبار الحقيقي نفسه.
        if (def.id == "paypal" || def.id == "zoom") {
            val (resolved, error) = resolveCredentials(def, creds)
            return if (resolved != null) ConnectorTestOutcome(
                true,
                "✓ الاتصال بـ${def.title} ناجح فعلياً: قبلت الخدمة بيانات تطبيقك وبدّلت رمز وصول رسمياً."
            ) else ConnectorTestOutcome(false, error ?: "فشل اختبار ${def.title}.")
        }
        val (resolved, error) = resolveCredentials(def, creds)
        if (resolved == null) {
            return ConnectorTestOutcome(false, error ?: "فشل اختبار ${def.title}.")
        }
        val request = buildConnectorTestRequest(def, resolved)
        val response = try {
            transport.execute(request)
        } catch (e: Exception) {
            return ConnectorTestOutcome(
                false,
                "تعذّر الوصول إلى ${def.title} عبر الشبكة (${e.message ?: e.javaClass.simpleName})؛ " +
                    "لا حكم على بياناتك بعد، تحقق من الإنترنت وأعد الاختبار."
            )
        }
        return interpretConnectorTestResponse(
            def, response.code, response.body, resolved.values
        )
    }

    /** تنفيذ طلب أداة موصّل بعد حلّ بياناته؛ يعيد الرد الخام للمعالجة/التنقية. */
    fun executeToolRequest(
        def: ConnectorDef,
        buildRequest: (Map<String, String>) -> ConnectorHttpRequest
    ): Pair<ConnectorHttpResponse?, String?> {
        val creds = store.credentials(def.id)
        if (creds.isEmpty()) {
            return null to "${def.title} غير متصل: لا بيانات ربط محفوظة. " +
                "اربطه من الإعدادات ← الموصّلات أولاً؛ لم يُنفَّذ أي طلب."
        }
        val (resolved, error) = resolveCredentials(def, creds)
        if (resolved == null) {
            return null to (error ?: "تعذّر تجهيز بيانات ${def.title}.")
        }
        val request = runCatching { buildRequest(resolved) }.getOrElse { e ->
            return null to "وسائط أداة ${def.title} غير صالحة: ${e.message}"
        }
        return try {
            transport.execute(request) to null
        } catch (e: Exception) {
            null to "تعذّر الوصول إلى ${def.title} عبر الشبكة " +
                "(${e.message ?: e.javaClass.simpleName})؛ لم يكتمل الطلب."
        }
    }
}
