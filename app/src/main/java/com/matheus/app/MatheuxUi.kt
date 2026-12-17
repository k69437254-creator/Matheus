package com.matheus.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ai.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AiProvidersDashboard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vault = remember(context) { ApiKeyVault(context) }
    var selected by remember { mutableStateOf(AiProvider.GEMINI) }
    var keyId by remember { mutableStateOf("default") }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(selected.defaultModel) }
    var visible by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(selected) { model = selected.defaultModel; key = ""; keyId = vault.ids(selected).firstOrNull() ?: "default" }
    LazyColumn(modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        item { Text("MATHEUX", color = Color(0xFFC5CCD6), fontSize = 12.sp); Text("مزودو الذكاء الاصطناعي", color = Color.White, fontSize = 24.sp) }
        item { Text("المفاتيح تُشفّر محلياً باستخدام Android Keystore وAES-GCM. لا تُكتب في السجل ولا تُرسل إلا إلى المزود الذي تختاره.", color = Color(0xFF8994A4), fontSize = 12.sp) }
        item {
            AiProvider.values().forEach { provider ->
                FilterChip(selected == provider, { selected = provider }, label = { Text(provider.title) }, modifier = Modifier.padding(end = 5.dp, bottom = 5.dp))
            }
        }
        item { OutlinedTextField(keyId, { keyId = it.take(40) }, label = { Text("معرّف المفتاح") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(key, { key = it.take(4096) }, label = { Text("API Key") }, singleLine = true, visualTransformation = if (visible) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), trailingIcon = { TextButton({ visible = !visible }) { Text(if (visible) "إخفاء" else "إظهار") } }) }
        item { OutlinedTextField(model, { model = it.take(160) }, label = { Text("النموذج") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = key.length >= 8 && keyId.isNotBlank(), onClick = { runCatching { vault.put(selected, keyId, key); status = "تم حفظ المفتاح مشفراً" }.onFailure { status = it.message ?: "فشل الحفظ" } }, modifier = Modifier.weight(1f)) { Text("حفظ") }
                OutlinedButton(onClick = { vault.delete(selected, keyId); key = ""; status = "تم حذف المفتاح" }, modifier = Modifier.weight(1f)) { Text("حذف") }
            }
        }
        item {
            Button(enabled = !busy, onClick = { scope.launch { busy = true; status = withContext(Dispatchers.IO) { AiProviderClient(vault).test(ProviderConfig(selected, model, keyId)) }.message; busy = false } }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "جارٍ الاختبار…" else "اختبار الاتصال") }
        }
        if (status.isNotBlank()) item { Text(status, color = if (status.contains("ناجح")) Color(0xFF8FE0A7) else Color(0xFFFFD08A), fontSize = 12.sp) }
        item { Text("المزودات المعرفة: ${AiProvider.values().joinToString("، ") { it.title }}", color = Color(0xFF8994A4), fontSize = 11.sp) }
    }
}

@Composable
fun MatheuxDashboard(report: ApkReport?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vault = remember(context) { ApiKeyVault(context) }
    val planner = remember { MatheuxPlanner() }
    var provider by remember { mutableStateOf(AiProvider.GEMINI) }
    var model by remember { mutableStateOf(provider.defaultModel) }
    var query by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LazyColumn(modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        item { Text("MATHEUX", color = Color(0xFFC5CCD6), fontSize = 12.sp); Text("المساعد داخل Matheus", color = Color.White, fontSize = 24.sp) }
        item { Text(if (report == null) "لا توجد جلسة تحليل APK مفتوحة. حلّل APK من شاشة فحص APK أولاً." else "السياق الحالي: ${report.name} • ${report.packageName} • ${report.analysis.session.evidence.size} دليل حقيقي", color = Color(0xFF8994A4), fontSize = 12.sp) }
        item { OutlinedTextField(query, { query = it }, label = { Text("اكتب طلباً مثل: ابحث عن دوال تسجيل الدخول") }, modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp)) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AiProvider.values().forEach { p -> FilterChip(provider == p, { provider = p; model = p.defaultModel }, label = { Text(p.title.substringBefore(' ')) }) }
            }
        }
        item {
            Button(enabled = report != null && query.isNotBlank() && !busy, onClick = {
                val current = report ?: return@Button
                scope.launch {
                    busy = true; answer = ""; status = "تحليل الطلب واسترجاع الأدلة…"
                    val plan = planner.plan(current.analysis, query)
                    val contextText = planner.userContext(plan, query)
                    val result = withContext(Dispatchers.IO) { AiProviderClient(vault).complete(ProviderConfig(provider, model), planner.systemPrompt(), contextText) }
                    answer = result.getOrElse { "لم يُستخدم مزود خارجي: ${it.message ?: "خطأ غير معروف"}\n\nالأدلة المسترجعة: ${plan.evidence.size}\n${plan.evidence.joinToString("\n") { "- ${it.title}: ${it.source} (${it.confidence})" }}" }
                    if (plan.generatedFridaScript.isNotBlank()) answer += "\n\n--- سكربت Frida للمراجعة فقط ---\n${plan.generatedFridaScript}"
                    status = "تم الاسترجاع من ${plan.evidence.size} دليل؛ Frida: ${plan.executionNote}"
                    busy = false
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "جارٍ التحليل…" else "حلّل مع Matheux") }
        }
        if (status.isNotBlank()) item { Text(status, color = Color(0xFF91A9C6), fontSize = 11.sp) }
        if (answer.isNotBlank()) item { Surface(color = Color(0xFF151B24), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) { SelectionContainer { Text(answer, color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(14.dp)) } } }
        item { Text("Matheux لا يملك Shell عاماً. توليد Frida منفصل عن التنفيذ، ولا يُعلن نجاح الحقن دون Backend متحقق.", color = Color(0xFF8994A4), fontSize = 10.sp) }
    }
}
