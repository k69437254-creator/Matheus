package com.matheus.app

import com.matheus.app.io.StreamCompat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.secrets.SecretDiscovery
import com.matheus.app.secrets.SecretScanReport
import com.matheus.app.webapi.HarImporter
import com.matheus.app.webapi.HarImportReport
import com.matheus.app.webapi.HttpExchange
import com.matheus.app.webapi.HttpRequestSpec
import com.matheus.app.webapi.HttpWorkbench
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val WebPanel = androidx.compose.ui.graphics.Color(0xFF151B24)
private val WebMuted = androidx.compose.ui.graphics.Color(0xFF8994A4)
private val WebSilver = androidx.compose.ui.graphics.Color(0xFFC5CCD6)

@Composable
fun WebApiDashboard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf("secrets") }
    var scanning by remember { mutableStateOf(false) }
    var scanReport by remember { mutableStateOf<SecretScanReport?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var harLoading by remember { mutableStateOf(false) }
    var harReport by remember { mutableStateOf<HarImportReport?>(null) }
    var harError by remember { mutableStateOf<String?>(null) }
    var selectedExchange by remember { mutableStateOf<HttpExchange?>(null) }
    var requestUrl by remember { mutableStateOf("https://") }
    var scopeHost by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("GET") }
    var methodMenu by remember { mutableStateOf(false) }
    var requestHeaders by remember { mutableStateOf("") }
    var requestBody by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var exchange by remember { mutableStateOf<HttpExchange?>(null) }
    var requestError by remember { mutableStateOf<String?>(null) }

    val secretPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !scanning) {
            scanning = true; scanError = null; scanReport = null
            scope.launch {
                val temp = withContext(Dispatchers.IO) { File.createTempFile("matheus-secret-", ".bin", context.cacheDir) }
                try {
                    scanReport = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            temp.outputStream().use { output ->
                                val buffer = ByteArray(32 * 1024)
                                var total = 0L
                                while (true) {
                                    val count = input.read(buffer); if (count < 0) break
                                    total += count
                                    require(total <= 768L * 1024 * 1024) { "الملف يتجاوز حد الاستيراد 768 MiB" }
                                    output.write(buffer, 0, count)
                                }
                            }
                        } ?: error("تعذر فتح الملف المختار")
                        SecretDiscovery().analyze(temp).getOrThrow()
                    }
                } catch (e: Exception) {
                    scanError = e.message ?: "فشل فحص المصدر"
                } finally {
                    withContext(Dispatchers.IO) { temp.delete() }
                    scanning = false
                }
            }
        }
    }

    val harPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !harLoading) {
            harLoading = true; harError = null; harReport = null; selectedExchange = null
            scope.launch {
                try {
                    harReport = withContext(Dispatchers.IO) {
                        val text = context.contentResolver.openInputStream(uri)?.use { input ->
                            val bytes = StreamCompat.readUpTo(input, 5 * 1024 * 1024 + 1)
                            require(bytes.size <= 5 * 1024 * 1024) { "ملف HAR يتجاوز حد 5 MiB" }
                            bytes.toString(Charsets.UTF_8)
                        } ?: error("تعذر فتح ملف HAR")
                        HarImporter.parse(text)
                    }
                    selectedExchange = harReport?.exchanges?.firstOrNull()
                } catch (e: Exception) {
                    harError = e.message ?: "فشل استيراد HAR"
                } finally {
                    harLoading = false
                }
            }
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 22.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("WEB & API INTELLIGENCE", color = WebSilver, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                Text("مختبر المواقع وواجهات API", color = MaterialTheme.colorScheme.onBackground, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                Text("افحص مصادر تختارها، وأرسل طلبات HTTPS إلى مضيف محدد، أو استورد جلسة HAR من بيئة اختبار.", color = WebMuted, fontSize = 12.sp)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = mode == "secrets", onClick = { mode = "secrets" }, label = { Text("الأسرار") })
                FilterChip(selected = mode == "request", onClick = { mode = "request" }, label = { Text("HTTP") })
                FilterChip(selected = mode == "har", onClick = { mode = "har" }, label = { Text("HAR") })
            }
        }
        when (mode) {
            "secrets" -> {
                item {
                    Surface(color = WebPanel, shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("اكتشاف مفاتيح API والأسرار", color = WebSilver, fontWeight = FontWeight.Bold)
                            Text("يفحص APK/ZIP وDEX وJavaScript وHTML وJSON وملفات الإعداد التي تختارها. تُحفظ القيم الأصلية كما عُثر عليها وتُعرض محلياً دون إخفاء أو تشفير؛ لا يتحقق التطبيق من صلاحية المفاتيح ولا يرسلها خارجياً.", color = WebMuted, fontSize = 12.sp)
                            Button(onClick = { secretPicker.launch(arrayOf("*/*")) }, enabled = !scanning) {
                                Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("اختيار APK أو ملف مصدر")
                            }
                            if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
                            scanError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        }
                    }
                }
                scanReport?.let { report ->
                    item {
                        Surface(color = WebPanel, shape = RoundedCornerShape(14.dp)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("نتيجة الفحص: ${report.sourceName}", color = WebSilver, fontWeight = FontWeight.Bold)
                                Text("الملفات: ${report.scannedFiles} • البيانات: ${report.scannedBytes} bytes • المرشحات: ${report.candidates.size}", color = WebMuted, fontSize = 11.sp)
                                if (report.truncated) Text("وصل الفحص إلى أحد الحدود؛ راجع التحذيرات.", color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                                report.warnings.forEach { Text("تحذير: $it", color = WebMuted, fontSize = 11.sp) }
                            }
                        }
                    }
                    items(report.candidates) { candidate ->
                        Surface(color = WebPanel, shape = RoundedCornerShape(12.dp)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(candidate.label, color = WebSilver, fontWeight = FontWeight.SemiBold)
                                Text("${candidate.provider} • ${candidate.classification} • ${candidate.confidence}", color = WebMuted, fontSize = 11.sp)
                                Text("${candidate.source} : ${candidate.line}", color = WebMuted, fontSize = 11.sp)
                                if (candidate.contextPreview.isNotBlank()) Text("سطر المصدر: ${candidate.contextPreview}", color = WebMuted, fontSize = 10.sp)
                                Text("القيمة المكتشفة كاملة: ${candidate.rawValue}", color = WebMuted, fontSize = 12.sp)
                                Text("البصمة SHA-256: ${candidate.fingerprint}", color = WebMuted, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
            "request" -> {
                item {
                    Surface(color = WebPanel, shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("HTTPS Request / Response", color = WebSilver, fontWeight = FontWeight.Bold)
                            Text("هذا عميل اختبار يرسل الطلب من Matheus نفسه، وليس اعتراضاً شفافاً لحركة تطبيق آخر. استخدم مضيفاً تملكه أو لديك إذن لاختباره.", color = WebMuted, fontSize = 11.sp)
                            Text("تنبيه: تُعرض عناوين URL وAuthorization وCookies والرموز كما التقطتها الأداة، دون إخفاء تلقائي. لا تشارك الشاشة أو ملفات HAR التي تحتوي بيانات جلسات.", color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                            OutlinedTextField(scopeHost, { scopeHost = it }, label = { Text("مضيف النطاق المسموح (api.example.com)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(requestUrl, { requestUrl = it }, label = { Text("HTTPS URL") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            Box {
                                OutlinedButton(onClick = { methodMenu = true }) { Text("Method: $method") }
                                DropdownMenu(expanded = methodMenu, onDismissRequest = { methodMenu = false }) {
                                    listOf("GET", "HEAD", "POST", "PUT", "DELETE").forEach { item ->
                                        DropdownMenuItem(text = { Text(item) }, onClick = { method = item; methodMenu = false })
                                    }
                                }
                            }
                            OutlinedTextField(requestHeaders, { requestHeaders = it }, label = { Text("Headers — سطر لكل Name: Value") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                            OutlinedTextField(requestBody, { requestBody = it }, label = { Text("Request body") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                            Button(
                                enabled = !sending && scopeHost.isNotBlank() && requestUrl.startsWith("https://"),
                                onClick = {
                                    sending = true; requestError = null; exchange = null
                                    scope.launch {
                                        try {
                                            exchange = withContext(Dispatchers.IO) {
                                                HttpWorkbench().execute(HttpRequestSpec(requestUrl, scopeHost, method, requestHeaders, requestBody)).getOrThrow()
                                            }
                                        } catch (e: Exception) {
                                            requestError = e.message ?: "فشل إرسال الطلب"
                                        } finally {
                                            sending = false
                                        }
                                    }
                                }
                            ) {
                                if (sending) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Icon(Icons.Default.Send, null)
                                Spacer(Modifier.width(8.dp)); Text("إرسال طلب الاختبار")
                            }
                            requestError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        }
                    }
                }
                exchange?.let { result -> item { ExchangeCard(result) } }
            }
            "har" -> {
                item {
                    Surface(color = WebPanel, shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("استيراد جلسة HAR", color = WebSilver, fontWeight = FontWeight.Bold)
                            Text("استورد HAR صادراً من Proxy أو أدوات المطور في بيئة اختبار. تُعرض قيم Authorization وCookies والرموز كما هي داخل الملف؛ البيانات المشفرة على مستوى التطبيق ستظل ciphertext ما لم تتوفر مفاتيح فك التشفير الصحيحة.", color = WebMuted, fontSize = 11.sp)
                            Button(onClick = { harPicker.launch(arrayOf("application/json", "application/har+json", "*/*")) }, enabled = !harLoading) {
                                Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(8.dp)); Text("اختيار ملف HAR")
                            }
                            if (harLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                            harError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                            harReport?.let { Text("السجلات المستوردة: ${it.exchanges.size} • التحذيرات: ${it.warnings.size}", color = WebMuted, fontSize = 11.sp) }
                        }
                    }
                }
                harReport?.warnings?.forEach { warning -> item { Text("تحذير: $warning", color = WebMuted, fontSize = 11.sp) } }
                harReport?.let { report ->
                    items(report.exchanges) { record ->
                        Surface(color = WebPanel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text("${record.method} • ${record.status}", color = WebSilver, fontWeight = FontWeight.Bold)
                                Text(record.url, color = WebMuted, fontSize = 10.sp)
                                Text("المدة: ${record.elapsedMs} ms", color = WebMuted, fontSize = 10.sp)
                                TextButton(onClick = { selectedExchange = record }) { Text("عرض الطلب والاستجابة") }
                            }
                        }
                    }
                }
                selectedExchange?.let { item { ExchangeCard(it) } }
            }
        }
    }
}

@Composable
private fun ScrollableFullText(value: String) {
    Box(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
        SelectionContainer {
            Text(value, color = WebMuted, fontSize = 10.sp)
        }
    }
}

@Composable
private fun ExchangeCard(exchange: HttpExchange) {
    Surface(color = WebPanel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("${exchange.method} • HTTP ${exchange.status}", color = WebSilver, fontWeight = FontWeight.Bold)
            Text(exchange.url, color = WebMuted, fontSize = 10.sp)
            val truncation = if (exchange.truncated) " • الاستجابة مقتطعة" else ""
            Text("المصدر: ${exchange.source} • الزمن: ${exchange.elapsedMs} ms$truncation", color = WebMuted, fontSize = 10.sp)
            if (exchange.requestHeaders.isNotEmpty()) {
                Text("Request Headers", color = WebSilver, fontWeight = FontWeight.SemiBold)
                exchange.requestHeaders.forEach { (name, value) -> Text("$name: $value", color = WebMuted, fontSize = 10.sp) }
            }
            if (exchange.requestBody.isNotBlank()) {
                Text("Request Body", color = WebSilver, fontWeight = FontWeight.SemiBold)
                ScrollableFullText(exchange.requestBody)
            }
            if (exchange.responseHeaders.isNotEmpty()) {
                Text("Response Headers", color = WebSilver, fontWeight = FontWeight.SemiBold)
                exchange.responseHeaders.forEach { (name, value) -> Text("$name: $value", color = WebMuted, fontSize = 10.sp) }
            }
            Text("Response Body", color = WebSilver, fontWeight = FontWeight.SemiBold)
            ScrollableFullText(exchange.responseBody.ifBlank { "(فارغ)" })
            exchange.redirectLocation?.let { Text("Redirect: $it (لم تتم متابعته تلقائياً)", color = WebMuted, fontSize = 10.sp) }
        }
    }
}
