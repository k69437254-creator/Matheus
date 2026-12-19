package com.matheus.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.security.SecurityTools
import com.matheus.app.webapi.WebsiteInspector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Base64

private val ToolPanel = Color(0xFF10201A)
private val ToolGold = Color(0xFFC9A44C)
private val ToolGoldSoft = Color(0xFF8A7134)
private val ToolSilver = Color(0xFFF2EFE6)
private val ToolMuted = Color(0xFF9DB4A8)
private val ToolAccent = Color(0xFF1DBE8B)

/** Input hint per tool id, matching what [runSecurityTool] accepts. */
private fun inputHint(toolId: String): String = when (toolId) {
    "manifest-permissions" -> "الصق نص AndroidManifest.xml أو قائمة أذونات (سطر لكل إذن)"
    "fingerprints" -> "اكتب النص المطلوب حساب بصماته"
    "jwt-decode" -> "الصق رمز JWT كاملاً"
    "link-extraction" -> "الصق نصاً أو HTML أو JS يحتوي روابط"
    "security-headers" -> "رابط موقع مصرّح https://… أو ترويسات بصيغة «Name: value» سطراً لكل ترويسة"
    "tls-evaluation" -> "رابط/مضيف مصرّح https://example.com أو بيانات شهادة key=value"
    "dns-records" -> "سجلات DNS نصية، سطر لكل سجل (A/AAAA/MX/TXT/NS/CAA…)"
    "har-inventory" -> "الصق محتوى ملف HAR (JSON)"
    "elf-abi" -> "الصق ترويسة ELF بصيغة hex أو base64"
    "encoding-entropy-secrets" -> "الصق النص المطلوب تحليل ترميزه وEntropy ومرشحات أسراره"
    else -> "أدخل النص أو الرابط"
}

/**
 * Runs one of the ten real [SecurityTools] functions. Blocking; call on IO.
 * URL input for the header/TLS tools goes through the authorized
 * [WebsiteInspector] fetch first, exactly like the Web/API screen.
 */
fun runSecurityTool(toolId: String, input: String): String {
    val text = input.trim()
    require(text.isNotEmpty()) { "أدخل نصاً أو رابطاً أولاً ثم اضغط تشغيل." }
    val result = when (toolId) {
        "manifest-permissions" -> SecurityTools.analyzeManifest(
            permissions = text.lineSequence().map(String::trim)
                .filter { it.startsWith("android.permission.") }.toList(),
            manifestText = text
        )
        "fingerprints" -> SecurityTools.fingerprintText(text)
        "jwt-decode" -> SecurityTools.analyzeJwt(text)
        "link-extraction" -> SecurityTools.extractLinks(text, source = "إدخال الرئيسية")
        "security-headers" -> {
            if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
                val report = WebsiteInspector.inspectCached(text).getOrThrow()
                SecurityTools.analyzeWebsiteHeaders(report)
            } else {
                val headers = text.lineSequence().mapNotNull { line ->
                    val idx = line.indexOf(':')
                    if (idx <= 0) null
                    else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
                }.toMap()
                require(headers.isNotEmpty()) {
                    "لم أجد ترويسات بصيغة «Name: value» ولا رابطاً؛ صحّح الإدخال."
                }
                SecurityTools.analyzeHeaders(headers)
            }
        }
        "tls-evaluation" -> {
            val looksLikeUrlOrHost = !text.contains('\n') && !text.contains('=')
            if (looksLikeUrlOrHost) {
                val url = if (text.startsWith("http", true)) text else "https://$text"
                val report = WebsiteInspector.inspectCached(url).getOrThrow()
                val tls = report.tls
                    ?: return "لا شهادة TLS في رد ${report.finalUrl} (HTTP غير مشفر أو تعذّرت قراءة الشهادة)؛ لا تقييم ممكناً."
                SecurityTools.evaluateTls(
                    runCatching { java.net.URI(report.finalUrl).host }.getOrNull() ?: report.finalUrl,
                    tls
                )
            } else {
                SecurityTools.evaluateTls(parseTlsInput(text))
            }
        }
        "dns-records" -> SecurityTools.evaluateDnsRecords(
            text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        )
        "har-inventory" -> SecurityTools.analyzeHar(text)
        "elf-abi" -> SecurityTools.analyzeElf(decodeElfInput(text))
        "encoding-entropy-secrets" -> SecurityTools.analyzeEncodingEntropySecrets(text, "إدخال الرئيسية")
        else -> error("أداة غير معروفة: $toolId")
    }
    return result.render()
}

private fun parseTlsInput(text: String): SecurityTools.TlsCertificateInput {
    val fields = text.lineSequence().mapNotNull { line ->
        val idx = line.indexOf('=')
        if (idx <= 0) null
        else line.substring(0, idx).trim().lowercase() to line.substring(idx + 1).trim()
    }.toMap()
    val hostname = fields["hostname"] ?: fields["host"] ?: fields["cn"]
        ?: error("بيانات الشهادة تحتاج hostname=… على الأقل، أو أدخل رابطاً/مضيفاً مصرّحاً.")
    return SecurityTools.TlsCertificateInput(
        hostname = hostname,
        subject = fields["subject"],
        issuer = fields["issuer"],
        sanDns = (fields["san"] ?: fields["sandns"]).orEmpty()
            .split(',').map(String::trim).filter(String::isNotEmpty),
        notBeforeMs = fields["notbefore"]?.toLongOrNull(),
        notAfterMs = fields["notafter"]?.toLongOrNull(),
        signatureAlgorithm = fields["signaturealgorithm"] ?: fields["sigalg"],
        publicKeyAlgorithm = fields["publickeyalgorithm"] ?: fields["keyalg"],
        keySizeBits = (fields["keysize"] ?: fields["keysizebits"])?.toIntOrNull(),
        protocol = fields["protocol"],
        cipherSuite = fields["ciphersuite"] ?: fields["cipher"],
        selfSigned = fields["selfsigned"]?.toBooleanStrictOrNull()
    )
}

private fun decodeElfInput(text: String): ByteArray {
    val compact = text.replace(Regex("\\s+"), "").removePrefix("0x")
    val isHex = compact.length % 2 == 0 && compact.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    if (isHex && compact.length >= 32) {
        return ByteArray(compact.length / 2) { i ->
            compact.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
    return runCatching { Base64.getDecoder().decode(compact) }
        .getOrElse { error("إدخال ELF يجب أن يكون hex أو base64 لترويسة الملف؛ تعذّر فكّه.") }
}

/**
 * The ten added security tools, live on the home screen (items 3+9+10):
 * pick a tool, paste text or a URL, run the real function, read the
 * full selectable result without leaving Home.
 */
@Composable
fun SecurityToolsPanel(modifier: Modifier = Modifier) {
    val tools = remember { SecurityTools.catalog() }
    var selectedId by remember { mutableStateOf(tools.first().id) }
    val selected = tools.first { it.id == selectedId }
    var input by remember(selectedId) { mutableStateOf("") }
    var output by remember(selectedId) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Surface(
        color = ToolPanel, shape = RoundedCornerShape(22.dp),
        modifier = modifier.fillMaxWidth().border(1.dp, ToolGoldSoft, RoundedCornerShape(22.dp))
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Build, null, tint = ToolGold, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("أدوات الأمن السيبراني (${tools.size})", color = ToolSilver,
                        fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("تعمل مباشرة من هنا: اختر أداة، أدخل نصاً أو رابطاً مصرّحاً، وشغّلها فعلياً.",
                        color = ToolMuted, fontSize = 11.sp, lineHeight = 16.sp)
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                tools.forEach { tool ->
                    FilterChip(
                        selected = tool.id == selectedId,
                        onClick = { selectedId = tool.id },
                        label = { Text(tool.titleAr, fontSize = 11.sp) }
                    )
                }
            }
            Text(selected.descriptionAr, color = ToolSilver, fontSize = 12.sp, lineHeight = 18.sp)
            Text(
                "حدودها: ${selected.limitsAr}" +
                    if (selected.requiresAuthorization) " • للاستخدام على ما تملكه أو مصرّح لك باختباره فقط." else "",
                color = ToolMuted, fontSize = 11.sp, lineHeight = 16.sp
            )
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                label = { Text(inputHint(selectedId), fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp, max = 180.dp),
                minLines = 3, maxLines = 8,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFF0B1712),
                    unfocusedContainerColor = Color(0xFF0B1712),
                    focusedBorderColor = ToolGold, unfocusedBorderColor = ToolGoldSoft,
                    focusedTextColor = ToolSilver, unfocusedTextColor = ToolSilver,
                    focusedLabelColor = ToolGold, unfocusedLabelColor = ToolMuted
                )
            )
            Button(
                enabled = !busy && input.isNotBlank(),
                onClick = {
                    busy = true
                    output = null
                    val toolId = selectedId
                    val value = input
                    scope.launch {
                        output = withContext(Dispatchers.IO) {
                            runCatching { runSecurityTool(toolId, value) }
                                .getOrElse { "تعذّر تشغيل الأداة: ${it.message ?: it.javaClass.simpleName}" }
                        }
                        busy = false
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = ToolAccent, contentColor = Color.White)
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("جارٍ التشغيل…", fontWeight = FontWeight.Bold)
                } else {
                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("تشغيل ${selected.titleAr}", fontWeight = FontWeight.Bold)
                }
            }
            output?.let { result ->
                Surface(
                    color = Color(0xFF07120E), shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().border(1.dp, ToolGoldSoft, RoundedCornerShape(14.dp))
                ) {
                    SelectionContainer {
                        Text(
                            result, color = ToolSilver, fontSize = 12.sp, lineHeight = 18.sp,
                            modifier = Modifier.padding(13.dp)
                                .heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState())
                        )
                    }
                }
            }
        }
    }
}
