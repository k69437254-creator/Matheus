package com.matheus.app.ai.computer

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * «كمبيوتر بعيد حقيقي» اختياري: SSH فعلي عبر JSch
 * (com.github.mwiede:jsch:0.2.21 — فورك JSch المُصان على Maven Central).
 *
 * الإعدادات (host/port/user + كلمة سر أو مفتاح خاص) تُحفظ مشفرة
 * AndroidKeyStore AES-256-GCM بنفس أسلوب ApiKeyVault، ولا تظهر في
 * سجلات ولا في toString. بصمة المضيف TOFU: تُحفظ أول بصمة، وأي تغيّر
 * لاحق يوقف الاتصال ويُرجع تحذيراً بدل تنفيذ الأمر.
 */

enum class RemoteAuthType { PASSWORD, PRIVATE_KEY }

class RemoteComputerConfig(
    val host: String,
    val port: Int = 22,
    val user: String,
    val authType: RemoteAuthType,
    /** كلمة السر أو نص المفتاح الخاص PEM. لا يُطبع أبداً. */
    val secret: String,
    val passphrase: String? = null,
    val hostKeyFingerprint: String? = null
) {
    fun withFingerprint(fingerprint: String): RemoteComputerConfig =
        RemoteComputerConfig(host, port, user, authType, secret, passphrase, fingerprint)

    /** نسخة آمنة للعرض في الإعدادات دون كشف السر. */
    fun maskedSummary(): String =
        "$user@$host:$port (${if (authType == RemoteAuthType.PASSWORD) "كلمة سر" else "مفتاح خاص"} محفوظة مشفرة)"

    override fun toString(): String =
        "RemoteComputerConfig(host=$host, port=$port, user=$user, authType=$authType, secret=«محذوف»)"

    fun toJson(): JSONObject = JSONObject()
        .put("host", host).put("port", port).put("user", user)
        .put("authType", authType.name).put("secret", secret)
        .apply {
            passphrase?.let { put("passphrase", it) }
            hostKeyFingerprint?.let { put("hostKeyFingerprint", it) }
        }

    companion object {
        fun fromJson(json: JSONObject): RemoteComputerConfig = RemoteComputerConfig(
            host = json.getString("host"),
            port = json.optInt("port", 22),
            user = json.getString("user"),
            authType = runCatching {
                RemoteAuthType.valueOf(json.optString("authType", "PASSWORD"))
            }.getOrDefault(RemoteAuthType.PASSWORD),
            secret = json.getString("secret"),
            passphrase = json.optString("passphrase").ifBlank { null },
            hostKeyFingerprint = json.optString("hostKeyFingerprint").ifBlank { null }
        )
    }
}

data class RemoteTestResult(
    val ok: Boolean,
    val message: String,
    val fingerprint: String?,
    val firstSeenFingerprint: Boolean,
    val fingerprintChanged: Boolean
)

class RemoteComputerStore(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences("matheus_remote_computer", Context.MODE_PRIVATE)
    private val alias = "matheus-remote-computer-aes"
    private val key: SecretKey
        get() {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(alias, null) as? SecretKey)?.let { return it }
            val generator =
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build()
            )
            return generator.generateKey()
        }

    fun save(config: RemoteComputerConfig) {
        require(config.host.isNotBlank() && !config.host.contains(' ')) { "مضيف غير صالح" }
        require(config.user.isNotBlank()) { "مستخدم فارغ" }
        require(config.port in 1..65535) { "منفذ غير صالح" }
        require(config.secret.isNotBlank()) { "سر فارغ" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key)
        }
        val blob = cipher.iv + cipher.doFinal(config.toJson().toString().toByteArray(Charsets.UTF_8))
        val written = prefs.edit()
            .putString("config", "v1:" + Base64.getEncoder().encodeToString(blob))
            .commit()
        check(written) { "فشلت كتابة إعدادات الكمبيوتر البعيد" }
    }

    fun load(): RemoteComputerConfig? {
        val encoded = prefs.getString("config", null) ?: return null
        return runCatching {
            val blob = Base64.getDecoder().decode(encoded.removePrefix("v1:"))
            require(blob.size > 12)
            val plain = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(
                    Cipher.DECRYPT_MODE, key,
                    GCMParameterSpec(128, blob.copyOfRange(0, 12))
                )
            }.doFinal(blob.copyOfRange(12, blob.size)).toString(Charsets.UTF_8)
            RemoteComputerConfig.fromJson(JSONObject(plain))
        }.getOrNull()
    }

    fun hasConfig(): Boolean = prefs.contains("config")

    fun clear(): Boolean = prefs.edit().remove("config").commit()

    /** اختبار اتصال حقيقي: جلسة SSH + أمر echo والتحقق من صداه. */
    suspend fun test(timeoutMs: Long = 20_000): RemoteTestResult {
        val config = load() ?: return RemoteTestResult(
            ok = false, message = "لا إعدادات كمبيوتر بعيد محفوظة",
            fingerprint = null, firstSeenFingerprint = false, fingerprintChanged = false
        )
        val result = runRemoteCommand(
            config, "echo matheus-remote-ok", timeoutMs, agentId = null
        ) { }
        return when {
            result.blockedReason != null -> RemoteTestResult(
                false, result.blockedReason, null, false,
                result.blockedReason?.contains("بصمة") == true
            )
            result.ok && result.output.contains("matheus-remote-ok") -> RemoteTestResult(
                true,
                "اتصال SSH ناجح إلى ${config.user}@${config.host}:${config.port}",
                load()?.hostKeyFingerprint,
                firstSeenFingerprint = config.hostKeyFingerprint == null,
                fingerprintChanged = false
            )
            else -> RemoteTestResult(
                false,
                "فشل الاتصال: ${result.output.trim().take(200).ifBlank { "exit=${result.exitCode}" }}",
                null, false, false
            )
        }
    }

    /**
     * تنفيذ أمر على الكمبيوتر البعيد المحفوظ ببثّ حي ومهلة.
     * [agentId] اختياري لنشر أحداث النشاط باسم الوكيل المستخدِم.
     */
    suspend fun runRemote(
        command: String,
        timeoutMs: Long = 120_000,
        agentId: String? = null,
        onLine: (String) -> Unit = {}
    ): CommandResult {
        val config = load() ?: return CommandResult(
            command, null, "", timedOut = false,
            blockedReason = "لا كمبيوتر بعيد مُعدّ في الإعدادات",
            durationMs = 0, truncated = false
        )
        return runRemoteCommand(config, command, timeoutMs, agentId, onLine)
    }

    private suspend fun runRemoteCommand(
        config: RemoteComputerConfig,
        command: String,
        timeoutMs: Long,
        agentId: String?,
        onLine: (String) -> Unit
    ): CommandResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        // نفس حارس الأوامر المدمرة، بلا sandbox محلي.
        CommandGuard.check(command)?.let { reason ->
            return@withContext CommandResult(
                command, null, "", false, reason,
                System.currentTimeMillis() - started, false
            )
        }
        agentId?.let {
            AgentActivityBus.publish(
                it, ComputerEventKind.USING_COMPUTER,
                "كمبيوتر بعيد ${config.host}: ${command.take(100)}", EventStatus.RUNNING
            )
        }
        var session: Session? = null
        var channel: ChannelExec? = null
        try {
            val jsch = JSch()
            if (config.authType == RemoteAuthType.PRIVATE_KEY) {
                jsch.addIdentity(
                    "matheus-remote",
                    config.secret.toByteArray(Charsets.UTF_8),
                    null,
                    config.passphrase?.toByteArray(Charsets.UTF_8)
                )
            }
            // TOFU: نلتقط البصمة أثناء المصافحة ونقارنها بالمخزنة.
            var seenFingerprint: String? = null
            jsch.setHostKeyRepository(object : HostKeyRepository {
                override fun check(host: String, key: ByteArray): Int {
                    seenFingerprint = runCatching {
                        HostKey(host, key).getFingerPrint(jsch)
                    }.getOrNull()
                    return HostKeyRepository.OK
                }
                override fun add(hostkey: HostKey, ui: UserInfo?) {}
                override fun remove(host: String, type: String) {}
                override fun remove(host: String, type: String, key: ByteArray) {}
                override fun getHostKey(): Array<HostKey> = emptyArray()
                override fun getHostKey(host: String, type: String): Array<HostKey> = emptyArray()
                override fun getKnownHostsRepositoryID(): String = "matheus-tofu"
            })

            session = jsch.getSession(config.user, config.host, config.port).apply {
                if (config.authType == RemoteAuthType.PASSWORD) setPassword(config.secret)
                setConfig("StrictHostKeyChecking", "no") // التحقق يدوي TOFU أدناه
                setConfig("PreferredAuthentications", "publickey,password")
                setConfig("ConnectTimeout", timeoutMs.coerceIn(5_000, 60_000).toString())
            }
            session.connect(timeoutMs.coerceIn(5_000, 60_000).toInt())

            val fingerprint = seenFingerprint
            val stored = config.hostKeyFingerprint
            when {
                fingerprint == null -> return@withContext blocked(
                    command, started, "تعذّر قراءة بصمة مضيف SSH؛ أُوقف الاتصال احتياطاً"
                )
                stored == null -> save(config.withFingerprint(fingerprint)) // أول مرة: TOFU
                stored != fingerprint -> {
                    agentId?.let {
                        AgentActivityBus.publish(
                            it, ComputerEventKind.NEEDS_PERMISSION,
                            "⚠️ تغيّرت بصمة مضيف ${config.host} — أُوقف التنفيذ",
                            EventStatus.FAILED
                        )
                    }
                    return@withContext blocked(
                        command, started,
                        "تحذير بصمة مضيف: بصمة ${config.host} تغيّرت عن المحفوظة " +
                            "(احتمال اعتراض أو إعادة تثبيت خادم). لم يُنفَّذ الأمر؛ " +
                            "راجع الإعدادات وامسح الإعداد إن كان التغيّر مقصوداً."
                    )
                }
            }

            channel = session.openChannel("exec") as ChannelExec
            channel.setCommand(command)
            channel.setInputStream(null)
            val errBuffer = ByteArrayOutputStream()
            channel.setErrStream(errBuffer)
            val input = channel.inputStream
            channel.connect(timeoutMs.coerceIn(5_000, 60_000).toInt())

            val out = StringBuilder()
            var truncated = false
            val deadline = System.currentTimeMillis() + timeoutMs
            val chunk = ByteArray(8192)
            var lineBuffer = StringBuilder()
            var timedOut = false
            while (true) {
                var readAny = false
                while (input.available() > 0) {
                    val n = input.read(chunk, 0, minOf(chunk.size, input.available()))
                    if (n <= 0) break
                    readAny = true
                    val text = String(chunk, 0, n, Charsets.UTF_8)
                    if (out.length < AgentComputer.MAX_OUTPUT_CHARS) out.append(text)
                    else truncated = true
                    lineBuffer.append(text)
                    var nl = lineBuffer.indexOf("\n")
                    while (nl >= 0) {
                        val line = lineBuffer.substring(0, nl).trimEnd('\r')
                        runCatching { onLine(line) }
                        lineBuffer.delete(0, nl + 1)
                        nl = lineBuffer.indexOf("\n")
                    }
                }
                if (channel.isClosed) break
                if (System.currentTimeMillis() > deadline) {
                    timedOut = true
                    break
                }
                if (!readAny) Thread.sleep(50)
            }
            if (lineBuffer.isNotEmpty()) runCatching { onLine(lineBuffer.toString()) }
            val errText = errBuffer.toString(Charsets.UTF_8.name())
            if (errText.isNotBlank()) {
                errText.lineSequence().filter { it.isNotBlank() }
                    .forEach { line -> runCatching { onLine(line) } }
                if (out.length < AgentComputer.MAX_OUTPUT_CHARS) out.append(errText)
            }
            val exitCode = if (timedOut) null else channel.exitStatus.takeIf { it >= 0 }
            val duration = System.currentTimeMillis() - started
            agentId?.let {
                AgentActivityBus.publish(
                    it,
                    if (exitCode == 0) ComputerEventKind.TASK_DONE else ComputerEventKind.ERROR,
                    "بعيد ${config.host}: ${command.take(100)} (exit=$exitCode)",
                    if (exitCode == 0) EventStatus.DONE else EventStatus.FAILED
                )
            }
            CommandResult(
                command, exitCode,
                if (truncated) out.toString() + "\n…[قُصّت المخرجات]" else out.toString(),
                timedOut, null, duration, truncated
            )
        } catch (e: Exception) {
            // رسالة الخطأ دون أي سر: JSch لا يضمّن كلمة السر في استثناءاته.
            val message = SecretRedactor.redact(e.message ?: e.javaClass.simpleName)
            agentId?.let {
                AgentActivityBus.publish(
                    it, ComputerEventKind.ERROR,
                    "فشل SSH إلى ${config.host}: $message", EventStatus.FAILED
                )
            }
            CommandResult(
                command, null, message, timedOut = false, blockedReason = null,
                durationMs = System.currentTimeMillis() - started, truncated = false
            )
        } finally {
            runCatching { channel?.disconnect() }
            runCatching { session?.disconnect() }
        }
    }

    private fun blocked(command: String, started: Long, reason: String): CommandResult =
        CommandResult(
            command, null, "", timedOut = false, blockedReason = reason,
            durationMs = System.currentTimeMillis() - started, truncated = false
        )
}
