package com.matheus.app

import com.matheus.app.io.StreamCompat

import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import com.matheus.app.api.ApiReport
import com.matheus.app.apk.ApkInventory
import com.matheus.app.crypto.CryptoReport
import com.matheus.app.core.*
import com.matheus.app.evidence.EvidenceRepository
import java.util.zip.ZipFile

private val Ink = Color(0xFF090B0F)
private val Panel = Color(0xFF151B24)
private val Silver = Color(0xFFC5CCD6)
private val Muted = Color(0xFF8994A4)
private val BlueGrey = Color(0xFF91A9C6)

class MainActivity : ComponentActivity() {
    private lateinit var frida: FridaEngine
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        frida = FridaEngine(this)
        setContent { MatheusScreen(::inspectApk, frida) }
    }
    private fun inspectApk(uri: Uri, isCancelled: () -> Boolean, onProgress: (AnalysisProgress) -> Unit): ApkReport {
        val name = contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && i >= 0) c.getString(i) else "selected.apk"
        } ?: "selected.apk"
        val workspace = com.matheus.app.storage.ApkWorkspaceRepository(java.io.File(filesDir, "workspace/apks"))
        val source = contentResolver.openInputStream(uri) ?: error("تعذر قراءة ملف APK")
        val project = workspace.importApk(source, name, isCancelled)
        val apk = project.apk
        val entries = ZipFile(apk).use { zip ->
            zip.entries().asSequence().take(20_001).map { it.name }.toList().also {
                require(it.size <= 20_000) { "عدد مدخلات APK يتجاوز الحد الآمن (20000)" }
            }
        }
        @Suppress("DEPRECATION") val info = packageManager.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_PERMISSIONS)
        val mainHandler = Handler(Looper.getMainLooper())
        val unified = AnalysisCoordinator(EvidenceRepository(java.io.File(filesDir, "evidence"))).analyze(apk, name, isCancelled) { value -> mainHandler.post { onProgress(value) } }
        val engineResults = AnalysisPresentation.engines(unified).associateBy { it.engine }
        val advanced = engineResults[EngineId.APK]?.payload as? ApkInventory
        val crypto = engineResults[EngineId.CRYPTO]?.payload as? CryptoReport
        val api = engineResults[EngineId.API]?.payload as? ApiReport
        val decodedManifest = advanced?.manifest
        val permissions = info?.requestedPermissions?.toList().orEmpty().ifEmpty { decodedManifest?.permissions.orEmpty() }
        return ApkReport(project.id, project.sha256, name, project.bytes,
            info?.packageName ?: decodedManifest?.packageName ?: "غير متاح",
            info?.versionName ?: decodedManifest?.versionName ?: "غير معروف",
            info?.applicationInfo?.minSdkVersion?.toString() ?: decodedManifest?.minSdk ?: "غير معروف",
            info?.applicationInfo?.targetSdkVersion?.toString() ?: decodedManifest?.targetSdk ?: "غير معروف",
            permissions, entries.filter { Regex("""classes(\d*)\.dex""").matches(it) }.sorted(),
            entries.filter { it.startsWith("lib/") && it.endsWith(".so") }.distinct().sorted(),
            StaticIndicators.inspect(apk, permissions), advanced, crypto, api, unified, apk)
    }
}

private data class ApkReport(val projectId: String, val sha256: String, val name: String, val bytes: Long, val packageName: String, val version: String, val minSdk: String, val targetSdk: String, val permissions: List<String>, val dex: List<String>, val nativeLibs: List<String>, val indicators: StaticIndicators.Result, val advanced: ApkInventory?, val crypto: CryptoReport?, val api: ApiReport?, val analysis: UnifiedAnalysisReport, val apkFile: java.io.File)

@Composable
private fun MatheusScreen(inspect: (Uri, () -> Boolean, (AnalysisProgress) -> Unit) -> ApkReport, frida: FridaEngine) {
    var active by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<ApkReport?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var analysisProgress by remember { mutableStateOf<AnalysisProgress?>(null) }
    val scope = rememberCoroutineScope()
    var analysisJob by remember { mutableStateOf<Job?>(null) }
    val cancellation = remember { AtomicBoolean(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !loading) {
            loading = true; message = null; analysisProgress = null; cancellation.set(false)
            analysisJob = scope.launch {
                try { val result = withContext(Dispatchers.IO) { inspect(uri, { cancellation.get() }) { analysisProgress = it } }; report = result }
                catch (_: CancellationException) { message = "تم إلغاء الفحص؛ تم الاحتفاظ بالنتائج السابقة" }
                catch (e: Exception) { message = e.message ?: "فشل فحص الملف" }
                finally { loading = false; analysisJob = null }
            }
        }
    }
    MaterialTheme(colorScheme = darkColorScheme(background = Ink, surface = Panel, primary = Silver, secondary = BlueGrey)) {
        Scaffold(containerColor = Ink, bottomBar = {
            NavigationBar(containerColor = Panel) {
                NavigationBarItem(active == 0, { active = 0 }, icon = { Icon(Icons.Default.Dashboard, null) }, label = { Text("الرئيسية") })
                NavigationBarItem(active == 1, { active = 1 }, icon = { Icon(Icons.Default.FolderOpen, null) }, label = { Text("فحص APK") })
                NavigationBarItem(active == 2, { active = 2 }, icon = { Icon(Icons.Default.Public, null) }, label = { Text("Web/API") })
                NavigationBarItem(active == 3, { active = 3 }, icon = { Icon(Icons.Default.BugReport, null) }, label = { Text("Frida") })
            }
        }) { pad ->
            when (active) {
                2 -> WebApiDashboard(Modifier.padding(pad))
                3 -> FridaDashboard(frida, Modifier.padding(pad))
                1 -> ApkDashboard(picker, report, loading, message, analysisProgress, { cancellation.set(true); analysisJob?.cancel() }, Modifier.padding(pad))
                else -> HomeDashboard({ active = 1 }, { active = 2 }, { active = 3 }, Modifier.padding(pad))
            }
        }
    }
}

@Composable private fun HomeDashboard(openApk: () -> Unit, openWebApi: () -> Unit, openFrida: () -> Unit, modifier: Modifier) {
    LazyColumn(modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(top = 26.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
        item { Header() }
        item { Surface(color = Panel, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(19.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { Text("مساحة التحليل", color = Muted); Text("افهم التطبيق من الداخل", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold); Text("فحص APK ثابت أو جلسة Frida حقيقية ضمن بيئة اختبار مصرح بها.", color = Muted, fontSize = 13.sp, lineHeight = 21.sp) } } }
        item { Text("الأدوات", color = Silver, fontWeight = FontWeight.Bold) }
        item { ToolRow(Icons.Default.Apps, "تحليل APK", "معلومات الحزمة والصلاحيات وملفات DEX", openApk) }
        item { ToolRow(Icons.Default.Public, "Web & API Intelligence", "اكتشاف الأسرار وفحص طلبات واستجابات HTTPS", openWebApi) }
        item { ToolRow(Icons.Default.BugReport, "Frida / Dynamic", "Gadget مضمّن لتحليل Matheus نفسه؛ لا يحقن تطبيقاً آخر", openFrida) }
        item { Text("لا يحقن التطبيق في تطبيقات عشوائية ولا يعلن نجاحًا دون Runtime فعلي.", color = Muted, fontSize = 11.sp) }
    }
}

@Composable private fun ApkDashboard(picker: androidx.activity.compose.ManagedActivityResultLauncher<Array<String>, Uri?>, report: ApkReport?, loading: Boolean, message: String?, analysisProgress: AnalysisProgress?, cancelAnalysis: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val workspace = remember(context) { com.matheus.app.storage.ApkWorkspaceRepository(java.io.File(context.filesDir, "workspace/apks")) }
    var savedProjects by remember { mutableStateOf(workspace.list()) }
    var workspaceMessage by remember { mutableStateOf<String?>(null) }
    var pendingExportId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        val id = pendingExportId
        if (uri != null && id != null) scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri) ?: error("تعذر فتح وجهة التصدير")
                    workspace.export(id, output)
                }
            }.onSuccess { workspaceMessage = "تم تصدير APK المحفوظ" }
                .onFailure { workspaceMessage = it.message ?: "تعذر تصدير APK" }
        }
    }
    LaunchedEffect(report?.projectId) { savedProjects = workspace.list() }
    LazyColumn(modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(top = 26.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
        item { Header() }
        item { Button(enabled = !loading, onClick = { picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Silver, contentColor = Ink)) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(8.dp)); Text("اختيار ملف APK", fontWeight = FontWeight.Bold) } }
        if (savedProjects.isNotEmpty()) item {
            Surface(color = Panel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("مشاريع APK المحلية (${savedProjects.size})", color = Silver, fontWeight = FontWeight.Bold)
                    Text("تُخزّن النسخ في مساحة Matheus الخاصة ولا تُحذف بعد الفحص.", color = Muted, fontSize = 11.sp)
                    savedProjects.forEach { project ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(project.displayName, color = Color.White, fontSize = 12.sp)
                            Text("${project.sha256.take(16)} • ${"%.2f".format(project.bytes / 1048576.0)} MB", color = Muted, fontSize = 10.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { pendingExportId = project.id; exportPicker.launch(project.displayName) }) { Text("تصدير") }
                                TextButton(onClick = {
                                    runCatching { workspace.delete(project.id) }
                                        .onSuccess { savedProjects = workspace.list(); workspaceMessage = "حُذف المشروع من مساحة Matheus" }
                                        .onFailure { workspaceMessage = it.message ?: "تعذر حذف المشروع" }
                                }) { Text("حذف", color = Color(0xFFFFA0A0)) }
                            }
                        }
                    }
                }
            }
        }
        workspaceMessage?.let { item { Text(it, color = Muted, fontSize = 11.sp) } }
        if (loading) item { Column { LinearProgressIndicator(progress = { (analysisProgress?.let { it.completed.toFloat() / it.total.coerceAtLeast(1) } ?: 0f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()); Text(analysisProgress?.let { "${it.completed}/${it.total} • ${it.message}" } ?: "جارٍ التحليل…", color = Muted, fontSize = 11.sp); TextButton(onClick = cancelAnalysis) { Text("إلغاء التحليل") } } }
        message?.let { item { Text(it, color = Color(0xFFFFA0A0), fontSize = 12.sp) } }
        report?.let { r ->
            item {
                val engineResults = AnalysisPresentation.engines(r.analysis)
                Surface(color = Panel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("حالة التحليل الموحد", color = Silver, fontWeight = FontWeight.Bold)
                        val presentationWarnings = engineResults.count { it.warning != null }
                        Detail("النتائج / الأدلة / التحذيرات", "${r.analysis.session.findings.size} / ${r.analysis.session.evidence.size} / ${r.analysis.warnings.size + presentationWarnings}")
                        engineResults.forEach { engine ->
                            Text("${engine.engine}: ${engine.status} — ${engine.message}", color = if (engine.status == EngineExecutionStatus.FAILED) Color(0xFFFFA0A0) else Muted, fontSize = 11.sp)
                            engine.warning?.let { Text("تحذير: $it", color = Color(0xFFFFD08A), fontSize = 11.sp) }
                        }
                    }
                }
            }
            item { ReportPanel(r) }
        }
    }
}

@Composable private fun FridaDashboard(engine: FridaEngine, modifier: Modifier) {
    LazyColumn(modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(top = 22.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Header() }
        item { FridaEmbeddedPanel(engine) }
    }
}

@Composable private fun FridaEmbeddedPanel(engine: FridaEngine) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var scriptName by remember { mutableStateOf("matheus-self-check") }
    var script by remember { mutableStateOf("Matheus.emit('self-test', 'Gadget script executed inside the Matheus app');") }
    var savedScripts by remember { mutableStateOf(engine.loadScripts()) }
    var status by remember { mutableStateOf(engine.localGadgetStatus()) }
    var events by remember { mutableStateOf(engine.localGadgetEvents()) }
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf<com.matheus.app.frida.LocalGadgetRuntime.DownloadProgress?>(null) }

    LaunchedEffect(engine) {
        while (true) {
            status = withContext(Dispatchers.IO) { engine.localGadgetStatus() }
            events = withContext(Dispatchers.IO) { engine.localGadgetEvents() }
            kotlinx.coroutines.delay(1500)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("FRIDA • EMBEDDED GADGET", color = Silver, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
                Text("تحليل داخل عملية Matheus", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text("يُحمّل Frida Gadget الرسمي عبر JNI داخل Matheus نفسه، وتُحفظ السكربتات والأحداث في مساحة التطبيق. هذا لا يحقن تطبيقات أخرى ولا يتجاوز Android Sandbox؛ تحليل تطبيق آخر يتطلب Root مصرحاً أو Gadget مدمجاً في نسخة تملك حق تعديلها.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
                Text("الحالة: ${if (status.loaded) "Gadget محمّل داخل Matheus" else "غير محمّل"}", color = if (status.loaded) Color(0xFF8FE0A7) else Color(0xFFFFD08A), fontWeight = FontWeight.Bold)
                Text("الإصدار ${status.gadgetVersion} • ABI ${status.abi ?: "غير مدعوم"} • أحداث ${events.size}", color = Muted, fontSize = 11.sp)
                Text("State: ${status.state}", color = BlueGrey, fontSize = 11.sp)
                Text(status.message, color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
            }
        }

        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("Gadget الرسمي", color = Silver, fontWeight = FontWeight.Bold)
                Text("التنزيل منفصل عن التحميل: يجلب Matheus أصل ABI الفعلي من إصدار Frida الرسمي، ويتحقق من digest الأرشيف وELF قبل تثبيته محلياً.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && !status.loaded, onClick = {
                        scope.launch {
                            busy = true
                            try {
                                downloadProgress = null
                                val result = withContext(Dispatchers.IO) { engine.downloadLocalGadget { progress -> downloadProgress = progress } }
                                result.onSuccess { output = it.message; status = it; events = engine.localGadgetEvents() }
                                    .onFailure { output = it.message ?: "تعذر تنزيل Gadget الرسمي" }
                            } finally {
                                busy = false
                                downloadProgress = null
                            }
                        }
                    }, modifier = Modifier.weight(1f)) { Text(if (busy) "جارٍ التنزيل…" else "تنزيل والتحقق") }
                    if (busy && downloadProgress != null) {
                        OutlinedButton(onClick = { engine.cancelLocalGadgetDownload() }, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                    }
                    OutlinedButton(onClick = {
                        val text = engine.exportLocalGadgetDiagnostics()
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Matheus Frida diagnostics", text))
                        output = "تم نسخ سجل Frida التشخيصي"
                    }, modifier = Modifier.weight(1f)) { Text("نسخ التشخيص") }
                }
                downloadProgress?.let { progress ->
                    val fraction = if (progress.total > 0) (progress.downloaded.toFloat() / progress.total).coerceIn(0f, 1f) else 0f
                    val percent = (fraction * 100).toInt()
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    Text("التنزيل: $percent% • ${progress.downloaded}/${progress.total} bytes", color = Muted, fontSize = 10.sp)
                }
            }
        }

        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("محرر Frida Script", color = Silver, fontWeight = FontWeight.Bold)
                OutlinedTextField(scriptName, { scriptName = it.take(80) }, label = { Text("اسم السكربت") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(script, { script = it }, label = { Text("JavaScript") }, modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp), minLines = 6)
                Text("حجم السكربت: ${script.length} / 80,000 حرف. لا يُقصّ النص؛ يُعطّل التشغيل فقط عند تجاوز حد المحرك.", color = if (script.length > 80_000) MaterialTheme.colorScheme.error else Muted, fontSize = 10.sp)
                Text("تصل أحداث السكربت إلى Matheus.emit('نوع', 'رسالة')، وسجّل handles عبر Matheus.track(handle) كي تُفصل عند إعادة التحميل.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !busy && scriptName.isNotBlank() && script.isNotBlank(), onClick = {
                        runCatching { engine.saveScript(scriptName, script) }
                            .onSuccess { savedScripts = engine.loadScripts(); output = "حُفظ السكربت محلياً: ${it.name}" }
                            .onFailure { output = it.message ?: "تعذر حفظ السكربت" }
                    }, modifier = Modifier.weight(1f)) { Text("حفظ") }
                    Button(enabled = !busy && scriptName.isNotBlank() && script.isNotBlank() && script.length <= 80_000, onClick = {
                        scope.launch {
                            busy = true
                            val result = withContext(Dispatchers.IO) { engine.startLocalGadget(scriptName, script) }
                            result.onSuccess { output = it.message; status = it; events = engine.localGadgetEvents() }
                                .onFailure { output = it.message ?: "تعذر بدء Gadget الداخلي" }
                            busy = false
                        }
                    }, modifier = Modifier.weight(1f)) { Text(if (busy) "جارٍ التحميل…" else "تحميل Gadget وتشغيل") }
                }
                OutlinedButton(enabled = !busy && status.loaded, onClick = {
                    scope.launch {
                        busy = true
                        val result = withContext(Dispatchers.IO) { engine.stopLocalGadget() }
                        result.onSuccess { output = it.message; status = it }
                            .onFailure { output = it.message ?: "تعذر إرسال طلب الإيقاف" }
                        busy = false
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("إيقاف instrumentation (الانتقال لسكربت خامل)") }
                if (savedScripts.isNotEmpty()) {
                    Text("المكتبة المحلية", color = Silver, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    savedScripts.forEach { saved ->
                        TextButton(onClick = { scriptName = saved.name; script = saved.source }, modifier = Modifier.fillMaxWidth()) { Text(saved.name, color = BlueGrey) }
                    }
                }
                if (output.isNotBlank()) {
                    Surface(color = Color(0xFF0B0E13), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(output, color = Muted, fontSize = 11.sp, modifier = Modifier.padding(10.dp))
                    }
                }
            }
        }

        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("أحداث Frida المحلية", color = Silver, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { engine.clearLocalGadgetEvents(); events = emptyList() }) { Text("مسح") }
                }
                Text("سجل JSONL محلي؛ عند بلوغ حد التخزين يتوقف التسجيل ويظهر حدث تحذير، ولا تُحذف الأحداث الأقدم بصمت. تحميل المكتبة وحده لا يُعد إثباتاً لعمل السكربت.", color = Muted, fontSize = 10.sp, lineHeight = 14.sp)
                if (events.isEmpty()) Text("لا توجد أحداث بعد. شغّل اختبار الذات ثم انتظر event من Gadget.", color = Color(0xFFFFD08A), fontSize = 11.sp)
                events.asReversed().forEach { event ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text("${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(event.time))} • ${event.kind}", color = BlueGrey, fontSize = 10.sp)
                        Text(event.message, color = Muted, fontSize = 11.sp)
                    }
                    HorizontalDivider(color = Color(0xFF303744))
                }
            }
        }
    }
}

@Composable private fun StatusCard(status: FridaEngine.RuntimeStatus, refresh: () -> Unit) { Surface(color = Panel, shape = RoundedCornerShape(17.dp), modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text("حالة Frida Engine", color = Silver, fontWeight = FontWeight.Bold); Text(status.state.name, color = if (status.state == FridaEngine.EngineState.BACKEND_VERIFIED || status.state == FridaEngine.EngineState.READY) Color(0xFF8FE0A7) else Color(0xFFFFA0A0), fontWeight = FontWeight.Bold); Text(status.message, color = Muted, fontSize = 12.sp); status.version?.let { Text("الإصدار: $it", color = Muted, fontSize = 11.sp) }; status.serverVersion?.let { Text("إصدار Server: $it", color = Muted, fontSize = 11.sp) }; status.host?.let { Text("Endpoint: $it:${status.port}", color = Muted, fontSize = 11.sp) }; TextButton(onClick = refresh) { Text("إعادة الفحص") } } } }
@Composable private fun TargetRow(target: FridaEngine.Target, selected: Boolean, click: () -> Unit) { Surface(color = if (selected) Color(0xFF253246) else Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().clickable { click() }) { Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Android, null, tint = BlueGrey); Spacer(Modifier.width(10.dp)); Column(Modifier.weight(1f)) { Text(target.label, color = Color.White); Text(target.packageName, color = Muted, fontSize = 11.sp) }; Text(if (target.gadget) "Gadget" else if (target.running) "قيد التشغيل" else "متوقف", color = if (target.gadget || target.running) Color(0xFF8FE0A7) else Muted, fontSize = 10.sp) } } }
@Composable private fun Header() { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Column { Text("MATHEUS", color = Silver, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp); Text("مختبر التحليل", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold) }; Icon(Icons.Default.Visibility, null, tint = Silver, modifier = Modifier.size(30.dp)) } }
@Composable private fun ToolRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) { Surface(color = Panel, shape = RoundedCornerShape(17.dp), modifier = Modifier.fillMaxWidth().clickable { onClick() }) { Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, tint = BlueGrey, modifier = Modifier.size(27.dp)); Spacer(Modifier.width(13.dp)); Column(Modifier.weight(1f)) { Text(title, color = Color.White, fontWeight = FontWeight.SemiBold); Text(subtitle, color = Muted, fontSize = 11.sp) }; Icon(Icons.Default.ChevronRight, null, tint = Muted) } } }
@Composable private fun ReportPanel(r: ApkReport) {
    var explorerQuery by remember(r.projectId) { mutableStateOf("") }
    var selectedClass by remember(r.projectId) { mutableStateOf<Pair<String, String>?>(null) }
    var smaliText by remember(r.projectId) { mutableStateOf("") }
    var smaliQuery by remember(r.projectId) { mutableStateOf("") }
    var smaliMessage by remember(r.projectId) { mutableStateOf("") }
    var smaliBusy by remember(r.projectId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(r.name, color = Silver, fontWeight = FontWeight.Bold)
            Detail("مشروع Workspace", r.projectId.take(16))
            Detail("SHA-256 المحفوظ", r.sha256)
            Detail("الحزمة", r.packageName); Detail("الإصدار", r.version)
            Detail("الحجم", "%.2f MB".format(r.bytes / 1048576.0)); Detail("SDK", "${r.minSdk} / ${r.targetSdk}")
            Detail("DEX", r.dex.joinToString().ifBlank { "لا يوجد" }); Detail("المكتبات الأصلية", r.nativeLibs.size.toString())
            Detail("مؤشر المخاطر", "${r.indicators.riskScore}/100 (ليس حكمًا على البرمجية الخبيثة)")
            if (r.indicators.truncated) Text("تنبيه: فُحص جزء من ملفات DEX فقط؛ راجع التحذيرات أدناه.", color = Color(0xFFFFD08A), fontSize = 11.sp)
            r.indicators.warnings.forEach { Text("تحذير الفحص الثابت: $it", color = Color(0xFFFFD08A), fontSize = 11.sp) }
            HorizontalDivider(color = Color(0xFF303744)); Text("APK Intelligence", color = Silver, fontWeight = FontWeight.SemiBold)
            Detail("ملفات الموارد", r.advanced?.resources?.size?.toString() ?: "غير متاح")
            Detail("أدلة Crypto", r.crypto?.evidence?.size?.toString() ?: "غير متاح")
            Detail("مؤشرات Crypto", r.crypto?.findings?.size?.toString() ?: "غير متاح")
            Detail("واجهات API المحتملة", r.api?.endpoints?.size?.toString() ?: "غير متاح")
            r.api?.hosts?.forEach { Text("Host • $it", color = Muted, fontSize = 11.sp) }
            HorizontalDivider(color = Color(0xFF303744)); Text("النتائج الثابتة", color = Silver, fontWeight = FontWeight.SemiBold)
            r.indicators.findings.forEach { Text("• $it", color = Muted, fontSize = 12.sp) }
            r.crypto?.findings?.forEach { Text("• Crypto: ${it.title} — ${it.confidence}", color = Muted, fontSize = 12.sp) }

            OutlinedTextField(value = explorerQuery, onValueChange = { explorerQuery = it.take(120) }, label = { Text("بحث في DEX / Manifest / الموارد / المكتبات") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            HorizontalDivider(color = Color(0xFF303744)); Text("DEX Explorer • dexlib2 / multidex", color = Silver, fontWeight = FontWeight.SemiBold)
            val dexIndexes = r.advanced?.dexIndexes.orEmpty()
            val indexedClasses = dexIndexes.asSequence().flatMap { dex -> dex.classes.asSequence().map { dex to it } }
            Text("ملفات مفكوكة: ${dexIndexes.size}/${r.dex.size} • صفوف: ${dexIndexes.sumOf { it.classes.size }} • سلاسل DEX: ${dexIndexes.sumOf { it.strings.size }}", color = Muted, fontSize = 10.sp)
            indexedClasses.filter { (dex, cls) -> explorerQuery.isBlank() || dex.source.contains(explorerQuery, true) || cls.descriptor.contains(explorerQuery, true) || cls.methods.any { method -> method.signature.contains(explorerQuery, true) || method.methodReferences.any { it.contains(explorerQuery, true) } || method.fieldReferences.any { it.contains(explorerQuery, true) } || method.stringReferences.any { it.contains(explorerQuery, true) } } || cls.fields.any { it.signature.contains(explorerQuery, true) } || cls.dependencies.any { it.contains(explorerQuery, true) } }
                .forEach { (dex, cls) ->
                    TextButton(onClick = { selectedClass = dex.source to cls.descriptor; smaliText = ""; smaliQuery = ""; smaliMessage = "" }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text("${cls.descriptor} • ${dex.source}", color = BlueGrey, fontSize = 10.sp)
                            Text("${cls.methods.size} methods • ${cls.fields.size} fields • ${cls.dependencies.size} dependencies", color = Muted, fontSize = 9.sp)
                        }
                    }
                }
            if (explorerQuery.isNotBlank()) {
                dexIndexes.asSequence().flatMap { it.strings.asSequence() }.filter { it.contains(explorerQuery, true) }.forEach { Text("String • $it", color = Muted, fontSize = 10.sp) }
            }
            val selected = dexIndexes.asSequence().flatMap { dex -> dex.classes.asSequence().map { dex to it } }.firstOrNull { it.first.source == selectedClass?.first && it.second.descriptor == selectedClass?.second }
            if (selected != null) {
                val (dex, cls) = selected
                Text("المحدد: ${cls.descriptor}", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 11.sp)
                Text("Methods & signatures (${cls.methods.size})", color = BlueGrey, fontSize = 11.sp)
                cls.methods.forEach { method ->
                    Text(method.signature, color = Muted, fontSize = 9.sp)
                    if (method.methodReferences.isNotEmpty()) Text("calls: ${method.methodReferences.joinToString()}", color = Color(0xFFB3C4D8), fontSize = 9.sp)
                }
                Text("Fields (${cls.fields.size})", color = BlueGrey, fontSize = 11.sp)
                cls.fields.forEach { Text(it.signature, color = Muted, fontSize = 9.sp) }
                Text("Dependencies: ${cls.dependencies.joinToString().ifBlank { "—" }}", color = Muted, fontSize = 9.sp)
                Button(enabled = !smaliBusy, onClick = {
                    smaliBusy = true; smaliText = ""; smaliMessage = "جاري تفكيك DEX باستخدام Baksmali…"
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                val bytes = ZipFile(r.apkFile).use { zip ->
                                    val entry = zip.getEntry(dex.source) ?: error("ملف DEX غير موجود في APK المحفوظ")
                                    zip.getInputStream(entry).use { StreamCompat.readUpTo(it, com.matheus.app.apk.DexExplorer.DEFAULT_MAX_DEX_BYTES + 1) }
                                }
                                com.matheus.app.apk.DexExplorer.disassemble(bytes, cls.descriptor).getOrThrow()
                            }
                        }
                        result.onSuccess { smaliText = it; smaliMessage = "تم تفكيك ${cls.descriptor}؛ عُرضت تعليمات Smali الحقيقية مع offsets المتاحة." }
                            .onFailure { smaliMessage = it.message ?: "تعذر التفكيك" }
                        smaliBusy = false
                    }
                }) { Text(if (smaliBusy) "جارٍ التفكيك…" else "عرض Smali لهذا الـClass") }
                if (smaliMessage.isNotBlank()) Text(smaliMessage, color = Muted, fontSize = 10.sp)
                if (smaliText.isNotBlank()) {
                    OutlinedTextField(value = smaliQuery, onValueChange = { smaliQuery = it.take(120) }, label = { Text("بحث داخل Smali المفكوك") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (smaliQuery.isNotBlank()) {
                        val matches = smaliText.lineSequence().withIndex().filter { it.value.contains(smaliQuery, true) }.toList()
                        Text("مطابقات Smali: ${matches.size}", color = BlueGrey, fontSize = 10.sp)
                        matches.forEach { (line, value) -> Text("${line + 1}: $value", color = if (value.contains('"')) Color(0xFF8FE0A7) else Color(0xFFFFD08A), fontSize = 9.sp) }
                    }
                    Surface(color = Color(0xFF0B0E13), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(smaliText, color = Color(0xFFD5DFEA), fontSize = 9.sp, lineHeight = 13.sp, modifier = Modifier.padding(10.dp))
                    }
                }
            }

            HorizontalDivider(color = Color(0xFF303744)); Text("Manifest Explorer • AXML ثنائي", color = Silver, fontWeight = FontWeight.SemiBold)
            val manifest = r.advanced?.manifest
            r.advanced?.warnings.orEmpty().forEach { Text("تحذير APK: $it", color = Color(0xFFFFD08A), fontSize = 10.sp) }
            if (manifest == null) Text("لم يُفك Manifest. راجع تحذيرات المحلل؛ قد يكون الملف غير صالح أو خارج حد القراءة.", color = Color(0xFFFFD08A), fontSize = 11.sp)
            else {
                Detail("Package", manifest.packageName ?: "غير متاح")
                Detail("Version", "${manifest.versionName ?: "غير محدد"} (${manifest.versionCode ?: "غير محدد"})")
                Detail("Min SDK / Target SDK", "${manifest.minSdk ?: "غير محدد"} / ${manifest.targetSdk ?: "غير محدد"}")
                Text("Permissions (${manifest.permissions.size})", color = BlueGrey, fontWeight = FontWeight.Medium, fontSize = 12.sp)
                manifest.permissions.filter { explorerQuery.isBlank() || it.contains(explorerQuery, true) }.forEach { Text(it, color = Muted, fontSize = 11.sp) }
                Text("Components (${manifest.components.size})", color = BlueGrey, fontWeight = FontWeight.Medium, fontSize = 12.sp)
                manifest.components.filter { c -> explorerQuery.isBlank() || c.name.contains(explorerQuery, true) || c.type.contains(explorerQuery, true) || c.intentFilters.any { f -> (f.actions + f.categories + f.deepLinks).any { it.contains(explorerQuery, true) } } }.forEach { component ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text("${component.type} • ${component.name}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        Text("exported=${component.exported?.toString() ?: "غير محدد في الملف"} • permission=${component.permission ?: "لا يوجد"}", color = Muted, fontSize = 10.sp)
                        component.intentFilters.forEachIndexed { index, filter ->
                            Text("Intent Filter ${index + 1} • actions: ${filter.actions.joinToString().ifBlank { "—" }} • categories: ${filter.categories.joinToString().ifBlank { "—" }}", color = BlueGrey, fontSize = 10.sp)
                            filter.deepLinks.filter { explorerQuery.isBlank() || it.contains(explorerQuery, true) }.forEach { Text("Deep link • $it", color = Color(0xFF8FE0A7), fontSize = 10.sp) }
                        }
                    }
                }
                if (manifest.metadata.isNotEmpty()) {
                    Text("Application Metadata", color = BlueGrey, fontWeight = FontWeight.Medium, fontSize = 12.sp)
                    manifest.metadata.filter { explorerQuery.isBlank() || it.key.contains(explorerQuery, true) || it.value.contains(explorerQuery, true) }.forEach { (key, value) -> Text("$key = $value", color = Muted, fontSize = 10.sp) }
                }
            }

            HorizontalDivider(color = Color(0xFF303744)); Text("Native Libraries • ELF inventory", color = Silver, fontWeight = FontWeight.SemiBold)
            r.advanced?.nativeLibraries.orEmpty().filter { explorerQuery.isBlank() || it.path.contains(explorerQuery, true) || it.abi.orEmpty().contains(explorerQuery, true) }.forEach { lib ->
                Text("${lib.path} • ABI ${lib.abi ?: "غير معروف"} • ${if (lib.validElf) "ELF${if (lib.elfClass == 2) "64" else "32"}, machine=${lib.machine}" else "ترويسة ELF غير صالحة"}", color = if (lib.validElf) Muted else Color(0xFFFFA0A0), fontSize = 10.sp)
            }
            HorizontalDivider(color = Color(0xFF303744)); Text("Resources & Assets • جرد الأرشيف", color = Silver, fontWeight = FontWeight.SemiBold)
            r.advanced?.resourceGroups.orEmpty().forEach { (category, paths) ->
                val matches = paths.filter { explorerQuery.isBlank() || it.contains(explorerQuery, true) }
                if (matches.isNotEmpty()) {
                    Text("$category (${paths.size})", color = BlueGrey, fontWeight = FontWeight.Medium, fontSize = 12.sp)
                    matches.forEach { Text(it, color = Muted, fontSize = 10.sp) }
                }
            }
            val playlists = r.advanced?.playlistDocuments.orEmpty()
            if (playlists.isNotEmpty()) {
                HorizontalDivider(color = Color(0xFF303744)); Text("Stream & Playlist Inspector", color = Silver, fontWeight = FontWeight.SemiBold)
                playlists.filter { explorerQuery.isBlank() || it.source.contains(explorerQuery, true) || it.originalText.contains(explorerQuery, true) }.forEach { playlist ->
                    Text("${playlist.source} • ${playlist.encoding} • ${playlist.originalBytes.size} bytes • ${playlist.entries.size} URLs", color = BlueGrey, fontWeight = FontWeight.Medium, fontSize = 11.sp)
                    playlist.warnings.forEach { Text("تحذير: $it", color = Color(0xFFFFD08A), fontSize = 10.sp) }
                    playlist.entries.forEach { entry ->
                        Text("السطر ${entry.lineNumber} • offset ${entry.byteOffset} • ${entry.url ?: "بدون URL"}", color = Color(0xFF8FE0A7), fontSize = 10.sp)
                    }
                    Surface(color = Color(0xFF0B0E13), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(playlist.originalText, color = Color(0xFFD5DFEA), fontSize = 9.sp, lineHeight = 13.sp, modifier = Modifier.padding(10.dp))
                    }
                }
            }
            Text("ملاحظة: الموارد هنا أسماء ومسارات داخل ZIP فقط؛ لا يعني ذلك فك resources.arsc أو XML ثنائي للموارد.", color = Muted, fontSize = 10.sp)
        }
    }
}
@Composable private fun Detail(label: String, value: String) { Column { Text(label, color = Muted, fontSize = 10.sp); Text(value, color = Color.White, fontSize = 13.sp) } }
