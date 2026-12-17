package com.matheus.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ai.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val MatheuxPanel = Color(0xFF151B24)
private val MatheuxMuted = Color(0xFF8994A4)
private val MatheuxSilver = Color(0xFFC5CCD6)

@Composable
fun AiProvidersDashboard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vault = remember(context) { ApiKeyVault(context) }
    val settings = remember(context) { MatheuxSettingsStore(context) }
    var selected by remember { mutableStateOf(settings.provider()) }
    var keyId by remember { mutableStateOf(settings.keyId(selected)) }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(settings.model(selected)) }
    var visible by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(settings.connection(selected).orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(selected) { model = settings.model(selected); keyId = settings.keyId(selected); key = ""; status = settings.connection(selected).orEmpty() }
    LazyColumn(modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        item { Text("MATHEUX", color = MatheuxSilver, fontSize = 12.sp); Text("مزودو الذكاء الاصطناعي", color = Color.White, fontSize = 24.sp) }
        item { Text("تُحفظ المفاتيح محلياً داخل Android Keystore بصيغة AES-GCM versioned. لا تُكتب في Logcat أو GitHub.", color = MatheuxMuted, fontSize = 12.sp) }
        item { FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) { AiProvider.values().forEach { provider -> FilterChip(selected == provider, { selected = provider }, label = { Text(provider.title) }) } } }
        item { OutlinedTextField(keyId, { keyId = it.take(40) }, label = { Text("معرّف المفتاح") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(key, { key = it.take(4096) }, label = { Text("API Key") }, singleLine = true, visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), trailingIcon = { TextButton({ visible = !visible }) { Text(if (visible) "إخفاء" else "إظهار") } }) }
        item { OutlinedTextField(model, { model = it.take(160) }, label = { Text("النموذج") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = key.length >= 8 && keyId.isNotBlank(), onClick = { runCatching { vault.put(selected, keyId, key); settings.select(selected, model, keyId); status = "تم حفظ المفتاح وإعداد المزود" }.onFailure { status = it.message ?: "فشل الحفظ" } }, modifier = Modifier.weight(1f)) { Text("حفظ") }
                OutlinedButton(onClick = { vault.delete(selected, keyId); key = ""; status = "تم حذف المفتاح" }, modifier = Modifier.weight(1f)) { Text("حذف") }
            }
        }
        item { Text("المفاتيح المحفوظة: ${vault.ids(selected).joinToString().ifBlank { "لا توجد" }}", color = MatheuxMuted, fontSize = 11.sp) }
        item { Button(enabled = !busy, onClick = { scope.launch { busy = true; settings.select(selected, model, keyId); val result = withContext(Dispatchers.IO) { AiProviderClient(vault).test(ProviderConfig(selected, model, keyId)) }; status = result.message; settings.setConnection(selected, result.message); busy = false } }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "جارٍ الاختبار…" else "اختبار الاتصال وحفظ الإعداد") } }
        if (status.isNotBlank()) item { Text(status, color = if (status.contains("ناجح")) Color(0xFF8FE0A7) else Color(0xFFFFD08A), fontSize = 12.sp) }
    }
}

@Composable
fun MatheuxDashboard(report: ApkReport?, frida: FridaEngine? = null, onOpenDex: (String) -> Unit = {}, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vault = remember(context) { ApiKeyVault(context) }
    val settings = remember(context) { MatheuxSettingsStore(context) }
    val repository = remember(context) { MatheuxConversationRepository(context) }
    val taskRepository = remember(context) { MatheuxTaskRepository(context) }
    val planner = remember { MatheuxPlanner() }
    var conversations by remember { mutableStateOf(repository.list()) }
    var activeId by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("محادثة جديدة") }
    var provider by remember { mutableStateOf(settings.provider()) }
    var model by remember { mutableStateOf(settings.model(provider)) }
    var keyId by remember { mutableStateOf(settings.keyId(provider)) }
    var pendingExport by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/javascript")) { uri ->
        if (uri != null && pendingExport.isNotBlank()) runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(pendingExport.toByteArray()) } }.onSuccess { status = "تم تصدير السكربت عبر Storage Access Framework" }.onFailure { status = it.message ?: "فشل التصدير" }
    }
    LaunchedEffect(report?.projectId, report?.analysis?.session?.id) {
        val project = report?.projectId; val session = report?.analysis?.session?.id
        val existing = conversations.firstOrNull { it.projectId == project && it.sessionId == session }
        val selected = existing ?: repository.new(project, session)
        conversations = repository.list(); activeId = selected.id; title = selected.title
    }
    LaunchedEffect(provider) { model = settings.model(provider); keyId = settings.keyId(provider) }
    val active = conversations.firstOrNull { it.id == activeId }
    val plan = if (report != null && query.isNotBlank()) planner.plan(report.analysis, query) else null
    LazyColumn(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { Text("MATHEUX", color = MatheuxSilver, fontSize = 12.sp); Text("المساعد داخل Matheus", color = Color.White, fontSize = 24.sp) }
        item { Text(if (report == null) "لا توجد جلسة تحليل APK مفتوحة." else "السياق: ${report.name} • ${report.packageName} • session=${report.analysis.session.id.take(12)}", color = MatheuxMuted, fontSize = 11.sp) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { val created = repository.new(report?.projectId, report?.analysis?.session?.id); conversations = repository.list(); activeId = created.id; title = created.title; query = ""; answer = "" }) { Text("محادثة جديدة") }
                OutlinedButton(enabled = active != null, onClick = { active?.let { repository.delete(it.id); conversations = repository.list(); activeId = conversations.firstOrNull()?.id } }) { Text("حذف") }
            }
        }
        item { Text("المحادثات السابقة", color = MatheuxSilver, fontSize = 12.sp) }
        items(conversations.take(20), key = { it.id }) { conversation -> TextButton(onClick = { activeId = conversation.id; title = conversation.title; answer = "" }, modifier = Modifier.fillMaxWidth()) { Text("${conversation.title} • ${conversation.messages.size} رسائل", color = if (conversation.id == activeId) Color.White else MatheuxMuted) } }
        item { OutlinedTextField(title, { title = it.take(120) }, label = { Text("عنوان المحادثة") }, singleLine = true, trailingIcon = { TextButton(onClick = { active?.let { repository.rename(it.id, title); conversations = repository.list() } }) { Text("حفظ") } }, modifier = Modifier.fillMaxWidth()) }
        active?.messages?.forEach { message -> item(key = message.id) { Surface(color = if (message.role == "user") Color(0xFF253246) else MatheuxPanel, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) { Text(if (message.role == "user") "أنت" else "Matheux", color = MatheuxSilver, fontSize = 10.sp); SelectionContainer { Text(message.text, color = Color.White, fontSize = 12.sp) }; if (message.evidenceIds.isNotEmpty()) Text("Evidence: ${message.evidenceIds.joinToString().take(500)}", color = MatheuxMuted, fontSize = 9.sp) } } } }
        item { OutlinedTextField(query, { query = it }, label = { Text("اكتب طلباً بالعربية أو الإنجليزية") }, modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp)) }
        item { FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) { AiProvider.values().forEach { p -> FilterChip(provider == p, { provider = p }, label = { Text(p.title.substringBefore(' ')) }) } } }
        item { OutlinedTextField(model, { model = it }, label = { Text("النموذج: ${provider.title}") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item {
            Button(enabled = report != null && query.isNotBlank() && !busy, onClick = {
                val current = report ?: return@Button; val activeConversation = active ?: repository.new(current.projectId, current.analysis.session.id)
                scope.launch {
                    busy = true; status = "تحليل الطلب واسترجاع الأدلة…"
                    val task = taskRepository.update(taskRepository.create(activeConversation.id, query), "running")
                    try {
                        val localPlan = planner.plan(current.analysis, query); val userMessage = MatheuxMessage(role = "user", text = query, evidenceIds = localPlan.evidence.map { it.evidenceId })
                        val withUser = activeConversation.copy(messages = activeConversation.messages + userMessage, updatedAt = System.currentTimeMillis()); repository.save(withUser)
                        val contextText = planner.userContext(localPlan, query)
                        val result = withContext(Dispatchers.IO) { settings.select(provider, model, keyId); AiProviderClient(vault).complete(ProviderConfig(provider, model, keyId), planner.systemPrompt(), contextText) }
                        val text = result.getOrElse { "لم يُستخدم مزود خارجي: ${it.message ?: "خطأ غير معروف"}\n\nالأدلة المسترجعة:\n${localPlan.evidence.joinToString("\n") { "- ${it.title}: ${it.source} [${it.confidence}] id=${it.evidenceId}" }}" }
                        val finalText = if (localPlan.generatedFridaScript.isBlank()) text else "$text\n\n--- Generated Frida draft (review only) ---\n${localPlan.generatedFridaScript}"
                        repository.save(withUser.copy(messages = withUser.messages + MatheuxMessage(role = "assistant", text = finalText, evidenceIds = localPlan.evidence.map { it.evidenceId }), updatedAt = System.currentTimeMillis()))
                        taskRepository.update(task, "succeeded")
                        conversations = repository.list(); activeId = activeConversation.id; answer = finalText; status = "تمت المهمة مع ${localPlan.evidence.size} أدلة؛ ${localPlan.executionNote}"; query = ""
                    } catch (error: CancellationException) {
                        taskRepository.update(task, "cancelled", "تم إلغاء المهمة")
                        status = "أُلغيت المهمة"
                        throw error
                    } catch (error: Exception) {
                        taskRepository.update(task, "failed", error.message ?: "خطأ غير معروف")
                        status = error.message ?: "فشلت المهمة"
                    } finally { busy = false }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "جارٍ التنفيذ…" else "حلّل مع Matheux") }
        }
        plan?.let { selectedPlan ->
            item { Text("الأدلة القابلة للاستكشاف", color = MatheuxSilver, fontSize = 12.sp) }
            items(selectedPlan.evidence, key = { it.evidenceId }) { evidence -> Surface(color = MatheuxPanel, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp)) { Text("${evidence.title} • ${evidence.confidence}", color = MatheuxSilver, fontSize = 10.sp); Text(evidence.source, color = MatheuxMuted, fontSize = 10.sp); SelectionContainer { Text(evidence.detail, color = Color.White, fontSize = 11.sp) }; Text("Evidence ID: ${evidence.evidenceId}", color = MatheuxMuted, fontSize = 9.sp); if (evidence.title == "DEX_METHOD" || evidence.title == "DEX_CLASS") TextButton(onClick = { onOpenDex(evidence.detail) }) { Text("فتح في DEX Explorer") } } } }
            if (selectedPlan.generatedFridaScript.isNotBlank()) item { Surface(color = Color(0xFF0B0E13), shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) { Text("Generated • Validated locally • Not executed", color = MatheuxSilver, fontSize = 11.sp); SelectionContainer { Text(selectedPlan.generatedFridaScript, color = Color.White, fontSize = 10.sp) }; Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Button(onClick = { val engine = frida; if (engine == null) status = "Frida engine غير متاح" else runCatching { engine.scripts.validate(selectedPlan.generatedFridaScript).also { require(it.valid) { it.reason } }; engine.saveScript("matheux-${System.currentTimeMillis()}", selectedPlan.generatedFridaScript); status = "تم حفظ السكربت في ScriptManager؛ لم يُنفذ" }.onFailure { status = it.message ?: "فشل الحفظ" } }) { Text("حفظ") }; OutlinedButton(onClick = { pendingExport = selectedPlan.generatedFridaScript; exportLauncher.launch("matheux-hook.js") }) { Text("تصدير") } } } } }
        }
        if (status.isNotBlank()) item { Text(status, color = MatheuxMuted, fontSize = 11.sp) }
        if (answer.isNotBlank()) item { Text("آخر نتيجة محفوظة في المحادثة الحالية.", color = Color(0xFF8FE0A7), fontSize = 10.sp) }
        item { Text("لا يملك Matheux Shell عاماً. لا تُعرض حالة Executed إلا من FridaEngine بعد Backend متحقق.", color = MatheuxMuted, fontSize = 10.sp) }
    }
}

@Composable private fun FlowRow(horizontalArrangement: Arrangement.Horizontal, content: @Composable RowScope.() -> Unit) { Row(horizontalArrangement = horizontalArrangement, modifier = Modifier.fillMaxWidth(), content = content) }
