package com.matheus.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ai.*
import com.matheus.app.api.ApiDiscovery
import com.matheus.app.crypto.CryptoLab
import com.matheus.app.secrets.SecretDiscovery
import com.matheus.app.webapi.HttpRequestSpec
import com.matheus.app.webapi.HttpWorkbench
import com.matheus.app.webapi.WebsiteInspector
import com.matheus.app.apk.ApkEditor
import com.matheus.app.apk.DexExplorer
import com.matheus.app.apk.FunctionExplainer
import com.matheus.app.crypto.FileDecryptor
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ChatBg = Color(0xFF07120E)
private val ChatPanel = Color(0xFF10201A)
private val BubbleMine = Color(0xFF0B4F3A)
private val BubbleTheirs = Color(0xFF13231D)
private val BubbleTool = Color(0xFF0E1B16)
private val ChatMuted = Color(0xFF9DB4A8)
private val ChatSilver = Color(0xFFF2EFE6)
private val ChatAccent = Color(0xFF1DBE8B)
private val ChatGold = Color(0xFFC9A44C)
private val ChatGoldSoft = Color(0xFF8A7134)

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
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    // تبديل المزود لا يمسح شيئاً محفوظاً؛ حقل الإدخال فقط يفرغ حتى لا يُلصق مفتاح مزود في آخر.
    LaunchedEffect(selected) { model = settings.model(selected); keyId = settings.keyId(selected); key = ""; status = settings.connection(selected).orEmpty() }
    val savedState: ApiKeyVault.KeyState = remember(selected, keyId, refresh) { runCatching { vault.state(selected, keyId.ifBlank { "default" }) }.getOrDefault(ApiKeyVault.KeyState.UNREADABLE) }
    LazyColumn(modifier.fillMaxSize().background(ChatBg).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        item { Text("MATHEUX", color = ChatMuted, fontSize = 12.sp); Text("مزودو الذكاء الاصطناعي", color = Color.White, fontSize = 24.sp) }
        item { Text("تُحفظ المفاتيح مشفّرة محلياً (Android Keystore + AES-GCM) بكتابة متزامنة على القرص، وتبقى بعد إغلاق التطبيق. لا تُكتب في السجلات ولا تظهر كاملة.", color = ChatMuted, fontSize = 12.sp) }
        item { FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) { AiProvider.values().forEach { provider -> FilterChip(selected == provider, { selected = provider }, label = { Text(provider.title) }) } } }
        item {
            Surface(color = ChatPanel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    when (savedState) {
                        ApiKeyVault.KeyState.SAVED -> "✓ مفتاح ${selected.title} محفوظ (${vault.masked(selected, keyId.ifBlank { "default" })}) — لا حاجة لإدخاله مجدداً"
                        ApiKeyVault.KeyState.UNREADABLE -> "⚠ يوجد مفتاح محفوظ لكن تعذّر فك تشفيره (تغيّر Keystore الجهاز؟)؛ لم يُحذف، أدخل مفتاحاً جديداً لاستبداله"
                        ApiKeyVault.KeyState.MISSING -> "لا يوجد مفتاح محفوظ لهذا المزود بعد"
                    },
                    color = if (savedState == ApiKeyVault.KeyState.SAVED) Color(0xFF8FE0A7) else Color(0xFFFFD08A),
                    fontSize = 12.sp, modifier = Modifier.padding(12.dp)
                )
            }
        }
        item { OutlinedTextField(keyId, { keyId = it.take(40) }, label = { Text("معرّف المفتاح") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(key, { key = it.take(4096) }, label = { Text(if (savedState == ApiKeyVault.KeyState.SAVED) "API Key جديد (اختياري للاستبدال)" else "API Key") }, singleLine = true, visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), trailingIcon = { TextButton({ visible = !visible }) { Text(if (visible) "إخفاء" else "إظهار") } }) }
        item { OutlinedTextField(model, { model = it.take(160) }, label = { Text("النموذج") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = key.trim().length >= 8 && keyId.isNotBlank(), onClick = {
                    runCatching { vault.put(selected, keyId.trim(), key); settings.select(selected, model, keyId.trim()); key = ""; refresh++; status = "تم حفظ المفتاح نهائياً والتحقق من قراءته" }
                        .onFailure { status = it.message ?: "فشل الحفظ" }
                }, modifier = Modifier.weight(1f)) { Text("حفظ المفتاح") }
                OutlinedButton(enabled = savedState != ApiKeyVault.KeyState.MISSING, onClick = { vault.delete(selected, keyId.ifBlank { "default" }); key = ""; refresh++; status = "تم حذف المفتاح" }, modifier = Modifier.weight(1f)) { Text("حذف") }
            }
        }
        item { Text("المفاتيح المحفوظة: ${vault.ids(selected).joinToString().ifBlank { "لا توجد" }}", color = ChatMuted, fontSize = 11.sp) }
        item {
            Button(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    try {
                        settings.select(selected, model, keyId)
                        val result = withContext(Dispatchers.IO) { AiProviderClient(vault).test(ProviderConfig(selected, model, keyId.ifBlank { "default" })) }
                        status = result.message; settings.setConnection(selected, result.message)
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { status = error.message ?: "فشل اختبار الاتصال" }
                    finally { busy = false }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "جارٍ الاختبار…" else "اختبار الاتصال وحفظ الإعداد") }
        }
        if (status.isNotBlank()) item { Text(status, color = if (status.contains("ناجح") || status.contains("نهائياً")) Color(0xFF8FE0A7) else Color(0xFFFFD08A), fontSize = 12.sp) }
    }
}

private data class CommandOutcome(val text: String, val evidenceIds: List<String> = emptyList(), val suggestions: List<String> = emptyList())

/** تنفيذ حقيقي للأوامر عبر محركات التطبيق الحالية. */
private fun executeCommand(command: MatheuxCommand, report: ApkReport?, frida: FridaEngine?, workDir: File): CommandOutcome = when (command) {
    MatheuxCommand.Help -> CommandOutcome(MatheuxCommandParser.helpText, suggestions = listOf("افحص التطبيق", "استخرج API", "حالة فريدا"))
    is MatheuxCommand.Decode -> MatheuxTextTools.decode(command.kind, command.input)
        .fold({ CommandOutcome("نتيجة فك ${command.kind}:\n$it") }, { CommandOutcome("تعذّر الفك: ${it.message}") })
    is MatheuxCommand.Encode -> MatheuxTextTools.encode(command.kind, command.input)
        .fold({ CommandOutcome("نتيجة ترميز ${command.kind}:\n$it") }, { CommandOutcome("تعذّر الترميز: ${it.message}") })
    is MatheuxCommand.Hash -> MatheuxTextTools.hash(command.algorithm, command.input)
        .fold({ CommandOutcome("${command.algorithm.uppercase()}:\n$it") }, { CommandOutcome("تعذّر الهاش: ${it.message}") })
    MatheuxCommand.FridaStatus -> {
        val engine = frida ?: return CommandOutcome("محرك Frida غير متاح في هذه الشاشة.")
        val status = engine.inspect()
        CommandOutcome(
            "حالة Frida: ${status.state}\n${status.message}" +
                (status.version?.let { "\nالإصدار: $it" } ?: "") +
                (status.host?.let { "\nEndpoint: $it:${status.port}" } ?: ""),
            suggestions = listOf("افحص التطبيق", "الأدلة")
        )
    }
    is MatheuxCommand.WebsiteScan -> {
        WebsiteInspector.inspectCached(command.url).fold(
            { report -> CommandOutcome(report.render(), suggestions = listOf("اشرح لي", "الأدلة")) },
            { CommandOutcome("تعذّر فحص الموقع: ${it.message ?: it.javaClass.simpleName}") }
        )
    }
    is MatheuxCommand.InjectHook -> {
        val engine = frida ?: return CommandOutcome("محرك Frida غير متاح في هذه الشاشة.")
        runCatching {
            val script = engine.generateHookScript(command.className, command.methodName)
            val ready = engine.ensureGadgetReady().getOrThrow()
            var outcome = "تم توليد Hook لـ ${command.className}.${command.methodName} وتجهيز Gadget (${ready.state}). جارٍ التشغيل داخل Matheus؛ لحقن تطبيق آخر يلزم Root وServer أو Gadget في نسخة تملكها.\n\n$script"
            engine.startLocalGadgetAsync("agent-hook", script, onComplete = { })
            CommandOutcome(outcome, suggestions = listOf("حالة فريدا", "اشرح لي"))
        }.getOrElse { CommandOutcome("تعذّر تنفيذ الحقن: ${it.message}") }
    }
    else -> {
        val current = report ?: return CommandOutcome(
            "لا يوجد APK محلَّل بعد. افتح تبويب «فحص APK» واختر تطبيقاً، أو جرّب: افحص موقع https://example.com أو فك base64 …",
            suggestions = listOf("مساعدة", "حالة فريدا")
        )
        when (command) {
            MatheuxCommand.ApkSummary -> CommandOutcome(
                buildString {
                    appendLine("التطبيق: ${current.name}")
                    appendLine("الحزمة: ${current.packageName} • الإصدار: ${current.version}")
                    appendLine("minSdk ${current.minSdk} • targetSdk ${current.targetSdk} • الحجم ${current.bytes / 1024} KB")
                    appendLine("SHA-256: ${current.sha256}")
                    appendLine("DEX: ${current.dex.size} • مكتبات أصلية: ${current.nativeLibs.size} • صلاحيات: ${current.permissions.size}")
                    current.api?.let { appendLine("واجهات API: ${it.endpoints.size} • مضيفون: ${it.hosts.size}") }
                    current.secrets?.let { appendLine("مرشحات أسرار: ${it.candidates.size}") }
                    current.crypto?.let { appendLine("مؤشرات تشفير: ${it.findings.size}") }
                },
                suggestions = listOf("استخرج API", "ابحث عن الأسرار", "ملخص التقرير")
            )
            MatheuxCommand.ApiScan -> ApiDiscovery().analyze(current.apkFile).fold(
                { api -> CommandOutcome(
                    buildString {
                        appendLine("استخراج API من ${current.name}: ${api.endpoints.size} نقطة، ${api.hosts.size} مضيفاً${if (api.truncated) " (مقتطع عند الحد)" else ""}")
                        api.endpoints.take(30).forEach { appendLine("• ${it.value} [${it.confidence}]") }
                        if (api.hosts.isNotEmpty()) appendLine("المضيفون: ${api.hosts.take(15).joinToString()}")
                    },
                    api.evidence.map { it.id }, listOf("ابحث عن الأسرار", "الأدلة")
                ) },
                { CommandOutcome("فشل فحص API: ${it.message}") }
            )
            MatheuxCommand.SecretScan -> SecretDiscovery().analyze(current.apkFile).fold(
                { secrets -> CommandOutcome(
                    buildString {
                        appendLine("فحص الأسرار: ${secrets.candidates.size} مرشحاً في ${secrets.scannedFiles} ملفاً — القيم كاملة كما وُجدت:")
                        secrets.candidates.take(30).forEach { appendLine(formatSecretFull(it.label, it.provider, it.classification.name, it.confidence.name, it.source, it.line, it.rawValue)) }
                    },
                    suggestions = listOf("استخرج API", "ملخص التقرير")
                ) },
                { CommandOutcome("فشل فحص الأسرار: ${it.message}") }
            )
            MatheuxCommand.CryptoScan -> CryptoLab().analyze(current.apkFile).fold(
                { crypto -> CommandOutcome(
                    buildString {
                        appendLine("مؤشرات التشفير في DEX: ${crypto.findings.size} (مراجع نصية، لا تثبت الاستخدام وقت التشغيل)")
                        crypto.findings.take(20).forEach { appendLine("• ${it.title} [${it.severity}/${it.confidence}]") }
                        crypto.warnings.forEach { appendLine("⚠ $it") }
                    },
                    crypto.evidence.map { it.id }, listOf("الأدلة", "حالة فريدا")
                ) },
                { CommandOutcome("فشل فحص التشفير: ${it.message}") }
            )
            MatheuxCommand.EvidenceList -> {
                val evidence = current.analysis.session.evidence
                CommandOutcome(
                    buildString {
                        appendLine("أدلة جلسة ${current.name}: ${evidence.size}")
                        evidence.groupBy { it.kind }.entries.sortedByDescending { it.value.size }.take(15)
                            .forEach { appendLine("• ${it.key}: ${it.value.size}") }
                        appendLine("ابحث بكلمة: ابحث عن login")
                    },
                    evidence.take(30).map { it.id }, listOf("ملخص التقرير", "استخرج API")
                )
            }
            MatheuxCommand.ReportSummary -> CommandOutcome(
                buildString {
                    appendLine("تقرير ${current.name} (${current.packageName})")
                    AnalysisPresentation.engines(current.analysis).forEach {
                        appendLine("• ${it.engine}: ${it.status} — ${it.message}")
                        it.warning?.let { warning -> appendLine("  ⚠ $warning") }
                    }
                    appendLine("نتائج: ${current.analysis.session.findings.size} • أدلة: ${current.analysis.session.evidence.size} • محفوظ: ${if (current.analysis.saved) "نعم" else "لا"}")
                },
                suggestions = listOf("الأدلة", "ابحث عن الأسرار")
            )
            is MatheuxCommand.EvidenceSearch -> {
                val matches = MatheuxEvidenceRetriever().find(current.analysis, command.query)
                CommandOutcome(
                    if (matches.isEmpty()) "لا أدلة مطابقة لـ«${command.query}» في الجلسة الحالية."
                    else buildString {
                        appendLine("أدلة مطابقة (${matches.size}):")
                        matches.take(15).forEach { appendLine("• ${it.title} • ${it.source} [${it.confidence}]\n  ${it.detail.take(220)}") }
                    },
                    matches.map { it.evidenceId }, listOf("الأدلة", "ملخص التقرير")
                )
            }
            MatheuxCommand.SignApk -> {
                val key = ApkEditor.ensureSigningKey(File(workDir, "matheus-signing.p12"), "matheus-local".toCharArray()).getOrElse { return CommandOutcome("تعذّر تجهيز مفتاح التوقيع: ${it.message}") }
                val out = File(workDir, current.name.substringBeforeLast('.') + "-signed.apk")
                ApkEditor.signV1(current.apkFile, out, key).fold(
                    { CommandOutcome("تم بناء وتوقيع APK (v1) وحفظه في ${out.absolutePath} بحجم ${out.length() / 1024} KB. ملاحظة: Android 11+ قد يشترط توقيع v2 لتثبيت targetSdk 30+.", suggestions = listOf("ملخص التقرير")) },
                    { CommandOutcome("فشل التوقيع: ${it.message}") }
                )
            }
            is MatheuxCommand.ReplaceText -> {
                val key = ApkEditor.ensureSigningKey(File(workDir, "matheus-signing.p12"), "matheus-local".toCharArray()).getOrElse { return CommandOutcome("تعذّر تجهيز مفتاح التوقيع: ${it.message}") }
                val out = File(workDir, current.name.substringBeforeLast('.') + "-modified.apk")
                ApkEditor.applyEdits(current.apkFile, out, listOf(ApkEditor.ApkEdit.ReplaceTextAll(command.from, command.to)), key).fold(
                    { CommandOutcome("تم استبدال «${command.from}» بـ«${command.to}» وإعادة بناء وتوقيع APK في ${out.absolutePath}.", suggestions = listOf("ملخص التقرير")) },
                    { CommandOutcome("فشل التعديل: ${it.message}") }
                )
            }
            MatheuxCommand.DecryptApk -> FileDecryptor.analyzeFile(current.apkFile).fold(
                { CommandOutcome(it.render(), suggestions = listOf("اشرح لي", "ابحث عن الأسرار")) },
                { CommandOutcome("فشل تحليل التشفير: ${it.message}") }
            )
            is MatheuxCommand.ExplainFunctions -> {
                runCatching {
                    val dexNames = current.dex.ifEmpty { listOf("classes.dex") }
                    val explanations = mutableListOf<String>()
                    ZipFile(current.apkFile).use { zip ->
                        for (name in dexNames.take(3)) {
                            val entry = zip.getEntry(name) ?: continue
                            val bytes = zip.getInputStream(entry).use { it.readBytes() }
                            val index = DexExplorer.analyze(name, bytes).getOrThrow()
                            val classes = index.classes.filter { command.classQuery.isBlank() || it.descriptor.contains(command.classQuery, true) }.take(5)
                            classes.forEach { cls -> explanations += FunctionExplainer.explainClass(cls).render() }
                            if (explanations.isNotEmpty()) break
                        }
                    }
                    if (explanations.isEmpty()) CommandOutcome("لم أجد كلاسات مطابقة لـ«${command.classQuery}» في DEX.")
                    else CommandOutcome(explanations.joinToString("\n\n"), suggestions = listOf("اشرح لي", "الأدلة"))
                }.getOrElse { CommandOutcome("تعذّر شرح الدوال: ${it.message}") }
            }
            else -> CommandOutcome(MatheuxCommandParser.helpText)
        }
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
    var conversations by remember { mutableStateOf<List<MatheuxConversation>>(emptyList()) }
    var activeId by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf(listOf("مساعدة", "افحص التطبيق", "استخرج API", "حالة فريدا")) }
    // المزود يُختار من الإعدادات فقط؛ المحادثة تستخدم المحفوظ وتحدّثه عند كل دخول.
    var provider by remember { mutableStateOf(settings.provider()) }
    LaunchedEffect(Unit) { provider = settings.provider() }
    var showConversations by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    LaunchedEffect(report?.projectId, report?.analysis?.session?.id) {
        runCatching {
            val project = report?.projectId; val session = report?.analysis?.session?.id
            val (loaded, selected) = withContext(Dispatchers.IO) {
                val all = repository.list()
                val existing = all.firstOrNull { it.projectId == project && it.sessionId == session }
                val chosen = existing ?: repository.new(project, session)
                repository.list() to chosen
            }
            conversations = loaded; activeId = selected.id
        }.onFailure { status = "تعذّر فتح المحادثة: ${it.message}" }
    }
    val active = conversations.firstOrNull { it.id == activeId }
    val messages = active?.messages.orEmpty()
    LaunchedEffect(messages.size, busy) {
        val target = messages.size + if (busy) 1 else 0
        if (target > 0) runCatching { listState.animateScrollToItem(target - 1) }
    }

    fun send(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || busy) return
        val conversation = active ?: runCatching { repository.new(report?.projectId, report?.analysis?.session?.id) }.getOrNull()
        if (conversation == null) { status = "تعذّر إنشاء محادثة"; return }
        query = ""; busy = true; status = ""
        scope.launch {
            val task = runCatching { taskRepository.update(taskRepository.create(conversation.id, text), "running") }.getOrNull()
            try {
                val withUser = conversation.copy(
                    title = if (conversation.messages.isEmpty()) text.take(60) else conversation.title,
                    messages = conversation.messages + MatheuxMessage(role = "user", text = text),
                    updatedAt = System.currentTimeMillis()
                )
                conversations = withContext(Dispatchers.IO) { repository.save(withUser); repository.list() }
                activeId = conversation.id

                val parsed = MatheuxCommandParser.parse(text)
                val command = if (parsed == MatheuxCommand.ExplainLast) null else parsed
                val explainLast = if (parsed == MatheuxCommand.ExplainLast)
                    conversation.messages.lastOrNull { it.role == "tool" || it.role == "assistant" }?.text else null
                val outcome: CommandOutcome
                val role: String
                if (command != null) {
                    outcome = withContext(Dispatchers.IO) { runCatching { executeCommand(command, report, frida, context.filesDir) }
                        .getOrElse { CommandOutcome("فشل تنفيذ الأمر: ${it.message ?: it.javaClass.simpleName}") } }
                    role = "tool"
                } else {
                    // سؤال حر: سياق آخر تحليل + أدلة مسترجعة يذهبان للمزود إن وُجد مفتاح محفوظ.
                    val model = settings.model(provider); val keyId = settings.keyId(provider)
                    if (!vault.has(provider, keyId)) {
                        outcome = CommandOutcome(
                            "لا يوجد مفتاح محفوظ لمزود ${provider.title}. احفظه مرة واحدة من تبويب الإعدادات وسيبقى محفوظاً، أو استخدم أوامري المحلية (اكتب: مساعدة).",
                            suggestions = listOf("مساعدة", "افحص التطبيق")
                        )
                        role = "assistant"
                    } else {
                        val plan = report?.let { planner.plan(it.analysis, explainLast ?: text) }
                        val history = conversation.messages.takeLast(8).joinToString("\n") {
                            (if (it.role == "user") "المستخدم" else if (it.role == "tool") "نتيجة أداة" else "Matheux") + ": " + it.text.take(1200)
                        }
                        val ask = if (explainLast != null)
                            "اشرح لي آخر نتيجة التالية وناقشها: ماذا تعني، وما أهميتها، وما الخطوة التالية؟\n$explainLast"
                        else text
                        val contextText = buildString {
                            if (history.isNotBlank()) appendLine("سجل المحادثة الأخير:\n$history\n")
                            append(plan?.let { planner.userContext(it, ask) }
                                ?: "طلب المستخدم: $ask\nلا توجد جلسة تحليل APK مفتوحة حالياً؛ ناقش واشرح دون اختراع نتائج فحص.")
                        }
                        val result = withContext(Dispatchers.IO) {
                            settings.select(provider, model, keyId)
                            AiProviderClient(vault).complete(ProviderConfig(provider, model, keyId), planner.systemPrompt(), contextText) { used ->
                                if (used != model) settings.select(provider, used, keyId)
                            }
                        }
                        outcome = result.fold(
                            { reply -> CommandOutcome(reply, plan?.evidence?.map { it.evidenceId }.orEmpty(), listOf("الأدلة", "ملخص التقرير")) },
                            { error -> CommandOutcome(error.message ?: "تعذّر رد ${provider.title}؛ المفتاح ما زال محفوظاً.", suggestions = listOf("مساعدة")) }
                        )
                        role = "assistant"
                    }
                }
                val finalConversation = withUser.copy(
                    messages = withUser.messages + MatheuxMessage(role = role, text = outcome.text, evidenceIds = outcome.evidenceIds),
                    updatedAt = System.currentTimeMillis()
                )
                conversations = withContext(Dispatchers.IO) { repository.save(finalConversation); repository.list() }
                activeId = conversation.id
                if (outcome.suggestions.isNotEmpty()) suggestions = outcome.suggestions
                task?.let { runCatching { taskRepository.update(it, "succeeded") } }
            } catch (error: CancellationException) {
                task?.let { runCatching { taskRepository.update(it, "cancelled", "أُلغيت") } }
                throw error
            } catch (error: Exception) {
                task?.let { runCatching { taskRepository.update(it, "failed", error.message) } }
                status = "حدث خطأ دون إغلاق التطبيق: ${error.message ?: error.javaClass.simpleName}"
            } finally { busy = false }
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Box(modifier.fillMaxSize().background(ChatBg)) {
        CircuitBackground(Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize()) {
            // ترويسة مثل واتساب
            Surface(color = ChatPanel.copy(alpha = 0.92f), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        Surface(color = ChatPanel, shape = CircleShape, modifier = Modifier.size(44.dp).border(1.5.dp, ChatGold, CircleShape)) {
                            Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.SmartToy, null, tint = ChatGold) }
                        }
                        Box(Modifier.size(11.dp).align(Alignment.BottomEnd).background(ChatAccent, CircleShape).border(2.dp, ChatBg, CircleShape))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Matheux", color = ChatSilver, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            when {
                                busy -> "جارٍ التنفيذ…"
                                report != null -> "متصل بتحليل ${report.name}"
                                else -> "متصل بأدوات Matheus"
                            },
                            color = ChatMuted, fontSize = 11.sp
                        )
                    }
                    IconButton(onClick = {
                        runCatching { val created = repository.new(report?.projectId, report?.analysis?.session?.id); conversations = repository.list(); activeId = created.id }
                            .onFailure { status = it.message ?: "تعذّر إنشاء محادثة" }
                    }, modifier = Modifier.border(1.dp, ChatGoldSoft, CircleShape)) { Icon(Icons.Default.Add, "محادثة جديدة", tint = ChatGold) }
                    OutlinedButton(onClick = { showConversations = !showConversations },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ChatGold),
                        border = androidx.compose.foundation.BorderStroke(1.dp, ChatGoldSoft)) { Text("المحادثات", fontSize = 12.sp) }
                }
            }
            if (showConversations) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 180.dp).background(ChatPanel)) {
                    items(conversations.take(20), key = { it.id }) { conversation ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { activeId = conversation.id; showConversations = false }, modifier = Modifier.weight(1f)) {
                                Text("${conversation.title} • ${conversation.messages.size} رسالة", color = if (conversation.id == activeId) Color.White else ChatMuted, fontSize = 12.sp)
                            }
                            IconButton(onClick = {
                                runCatching { repository.delete(conversation.id); conversations = repository.list(); if (activeId == conversation.id) activeId = conversations.firstOrNull()?.id }
                            }) { Icon(Icons.Default.Delete, "حذف", tint = ChatMuted, modifier = Modifier.size(18.dp)) }
                        }
                    }
                }
            }
            // الرسائل
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 10.dp)
            ) {
                if (messages.isEmpty()) item {
                    Surface(color = BubbleTool, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "مرحباً، أنا Matheux متصل بأدوات Matheus وأنفّذ بنفسي من المحادثة.\nجرّب: «افحص التطبيق» أو «استخرج API» أو «افحص موقع https://example.com» أو اكتب «مساعدة».",
                            color = ChatSilver, fontSize = 12.sp, modifier = Modifier.padding(12.dp)
                        )
                    }
                }
                items(messages, key = { it.id }) { message -> ChatBubble(message) }
                if (busy) item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                        Surface(color = BubbleTheirs, shape = RoundedCornerShape(12.dp)) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(14.dp), color = ChatAccent, strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text("جارٍ التنفيذ…", color = ChatMuted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            if (status.isNotBlank()) Text(status, color = Color(0xFFFFD08A), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp))
            // اقتراحات قابلة للضغط تنفّذ فعلاً
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                suggestions.take(4).forEach { suggestion ->
                    AssistChip(onClick = { send(suggestion) }, enabled = !busy, label = { Text(suggestion, fontSize = 11.sp) })
                }
            }
            // شريط إدخال سفلي
            Row(
                Modifier.fillMaxWidth().background(ChatBg).padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { status = "المرفقات: اختر APK من تبويب فحص APK ثم ناقشني عنه هنا" },
                    modifier = Modifier.size(44.dp).border(1.dp, ChatGoldSoft, CircleShape)) {
                    Icon(Icons.Default.Add, "إضافة", tint = ChatGold)
                }
                Spacer(Modifier.width(6.dp))
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    placeholder = { Text("اكتب أمراً أو سؤالاً…", color = ChatMuted) },
                    leadingIcon = { Icon(Icons.Default.AttachFile, null, tint = ChatMuted, modifier = Modifier.size(19.dp)) },
                    trailingIcon = { Icon(Icons.Default.Mic, null, tint = ChatMuted, modifier = Modifier.size(19.dp)) },
                    modifier = Modifier.weight(1f), maxLines = 4,
                    shape = RoundedCornerShape(26.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = ChatPanel, unfocusedContainerColor = ChatPanel,
                        focusedBorderColor = ChatGold, unfocusedBorderColor = ChatGoldSoft,
                        focusedTextColor = ChatSilver, unfocusedTextColor = ChatSilver
                    )
                )
                Spacer(Modifier.width(8.dp))
                FloatingActionButton(
                    onClick = { send(query) },
                    containerColor = ChatAccent, contentColor = Color.White,
                    shape = CircleShape, modifier = Modifier.size(50.dp).border(1.5.dp, ChatGold, CircleShape)
                ) { Icon(Icons.AutoMirrored.Filled.Send, "إرسال") }
            }
        }
        }
    }
}

/** خلفية دوائر إلكترونية خفيفة مرسومة بـCanvas دون صور. */
@Composable
private fun CircuitBackground(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val line = ChatGold.copy(alpha = 0.07f)
        val node = ChatAccent.copy(alpha = 0.10f)
        val step = 92f
        var y = step
        var row = 0
        while (y < size.height) {
            var x = if (row % 2 == 0) 30f else 76f
            while (x < size.width) {
                drawLine(line, Offset(x, y), Offset(x + 46f, y), strokeWidth = 1.4f)
                drawLine(line, Offset(x + 46f, y), Offset(x + 46f, y + 34f), strokeWidth = 1.4f)
                drawCircle(node, radius = 3.2f, center = Offset(x, y))
                drawCircle(line, radius = 5.5f, center = Offset(x + 46f, y + 34f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.2f))
                x += step * 1.7f
            }
            y += step; row++
        }
    }
}

@Composable
private fun ChatBubble(message: MatheuxMessage) {
    val mine = message.role == "user"
    val tool = message.role == "tool"
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Surface(
            color = when { mine -> BubbleMine; tool -> BubbleTool; else -> BubbleTheirs },
            shape = RoundedCornerShape(
                topStart = 12.dp, topEnd = 12.dp,
                bottomStart = if (mine) 12.dp else 2.dp,
                bottomEnd = if (mine) 2.dp else 12.dp
            ),
            modifier = Modifier.fillMaxWidth(0.86f)
                .then(if (tool) Modifier.border(1.dp, ChatGoldSoft, RoundedCornerShape(12.dp)) else Modifier)
        ) {
            Column(Modifier.padding(horizontal = 11.dp, vertical = 8.dp)) {
                if (tool) Text("⚙ نتيجة تنفيذ", color = ChatGold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                SelectionContainer { Text(message.text, color = ChatSilver, fontSize = 13.sp, lineHeight = 19.sp) }
                if (message.evidenceIds.isNotEmpty()) Text("أدلة: ${message.evidenceIds.size}", color = ChatMuted, fontSize = 9.sp)
                Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.createdAt)),
                        color = ChatMuted, fontSize = 9.sp
                    )
                    if (mine) {
                        Spacer(Modifier.width(3.dp))
                        Icon(Icons.Default.DoneAll, null, tint = Color(0xFF53BDEB), modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}

@Composable private fun FlowRow(horizontalArrangement: Arrangement.Horizontal, content: @Composable RowScope.() -> Unit) { Row(horizontalArrangement = horizontalArrangement, modifier = Modifier.fillMaxWidth(), content = content) }
