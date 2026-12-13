package com.matheus.app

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
        val temp = java.io.File.createTempFile("matheus-inspection-", ".apk", cacheDir)
        return try {
            contentResolver.openInputStream(uri)?.use { input -> temp.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024); var copied = 0L
                while (true) {
                    if (isCancelled()) throw CancellationException("تم إلغاء نسخ الملف")
                    val count = input.read(buffer); if (count < 0) break
                    copied += count; require(copied <= 512L * 1024 * 1024) { "حجم APK يتجاوز حد 512 MiB" }; output.write(buffer, 0, count)
                }
            } } ?: error("تعذر قراءة ملف APK")
            val entries = ZipFile(temp).use { zip ->
                zip.entries().asSequence().take(20_001).map { it.name }.toList().also {
                    require(it.size <= 20_000) { "عدد مدخلات APK يتجاوز الحد الآمن (20000)" }
                }
            }
            @Suppress("DEPRECATION") val info = packageManager.getPackageArchiveInfo(temp.absolutePath, PackageManager.GET_PERMISSIONS)
            val mainHandler = Handler(Looper.getMainLooper())
            val unified = AnalysisCoordinator(EvidenceRepository(java.io.File(filesDir, "evidence"))).analyze(temp, name, isCancelled) { value -> mainHandler.post { onProgress(value) } }
            val engineResults = AnalysisPresentation.engines(unified).associateBy { it.engine }
            val advanced = engineResults[EngineId.APK]?.payload as? ApkInventory
            val crypto = engineResults[EngineId.CRYPTO]?.payload as? CryptoReport
            val api = engineResults[EngineId.API]?.payload as? ApiReport
            ApkReport(name, temp.length(), info?.packageName ?: "غير متاح", info?.versionName ?: "غير معروف", info?.applicationInfo?.minSdkVersion?.toString() ?: "غير معروف", info?.applicationInfo?.targetSdkVersion?.toString() ?: "غير معروف", info?.requestedPermissions?.toList().orEmpty(), entries.filter { Regex("""classes(\d*)\.dex""").matches(it) }.sorted(), entries.filter { it.startsWith("lib/") && it.endsWith(".so") }.distinct().sorted(), StaticIndicators.inspect(temp, info?.requestedPermissions?.toList().orEmpty()), advanced, crypto, api, unified)
        } finally { temp.delete() }
    }
}

private data class ApkReport(val name: String, val bytes: Long, val packageName: String, val version: String, val minSdk: String, val targetSdk: String, val permissions: List<String>, val dex: List<String>, val nativeLibs: List<String>, val indicators: StaticIndicators.Result, val advanced: ApkInventory?, val crypto: CryptoReport?, val api: ApiReport?, val analysis: UnifiedAnalysisReport)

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
        item { ToolRow(Icons.Default.BugReport, "Frida / Dynamic", "محرك حقيقي مع هدف Root أو Gadget متوافق", openFrida) }
        item { Text("لا يحقن التطبيق في تطبيقات عشوائية ولا يعلن نجاحًا دون Runtime فعلي.", color = Muted, fontSize = 11.sp) }
    }
}

@Composable private fun ApkDashboard(picker: androidx.activity.compose.ManagedActivityResultLauncher<Array<String>, Uri?>, report: ApkReport?, loading: Boolean, message: String?, analysisProgress: AnalysisProgress?, cancelAnalysis: () -> Unit, modifier: Modifier) {
    LazyColumn(modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(top = 26.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
        item { Header() }
        item { Button(enabled = !loading, onClick = { picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Silver, contentColor = Ink)) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(8.dp)); Text("اختيار ملف APK", fontWeight = FontWeight.Bold) } }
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
    var status by remember { mutableStateOf(FridaEngine.RuntimeStatus(FridaEngine.EngineState.CLIENT_MISSING, null, null, "جارٍ فحص Runtime…")) }
    var targets by remember { mutableStateOf(emptyList<FridaEngine.Target>()) }
    var scripts by remember { mutableStateOf(engine.loadScripts()) }
    var selectedTarget by remember { mutableStateOf<FridaEngine.Target?>(null) }
    var selectedScript by remember { mutableStateOf<FridaEngine.Script?>(null) }
    var source by remember { mutableStateOf("Java.perform(function () { send({event: 'ready', message: 'authorized test'}); });") }
    var scriptName by remember { mutableStateOf("monitor") }
    var log by remember { mutableStateOf(listOf<FridaEngine.Event>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var sessionState by remember { mutableStateOf(FridaEngine.SessionState.IDLE) }
    var runtimeImportKind by remember { mutableStateOf("client") }
    var runtimeMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(engine) {
        runCatching { withContext(Dispatchers.IO) { engine.inspect() to engine.listTargets() } }
            .onSuccess { status = it.first; targets = it.second }
            .onFailure { runtimeMessage = it.message ?: "تعذر فحص Runtime" }
    }
    val runtimePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { engine.importRuntime(uri, runtimeImportKind).getOrThrow() } }
                    .onSuccess { runtimeMessage = "تم استيراد $it؛ أُعيد فحص Runtime." }
                    .onFailure { runtimeMessage = it.message ?: "فشل استيراد Runtime" }
                runCatching { withContext(Dispatchers.IO) { engine.inspect() to engine.listTargets() } }
                    .onSuccess { status = it.first; targets = it.second }
                    .onFailure { runtimeMessage = it.message ?: "تعذر إعادة فحص Runtime" }
            }
        }
    }
    LazyColumn(modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(top = 22.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Header() }
        item { StatusCard(status, {
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { engine.inspect() to engine.listTargets() } }
                    .onSuccess { status = it.first; targets = it.second }
                    .onFailure { error = it.message ?: "تعذر تحديث حالة Frida" }
            }
        }) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("إدارة Runtime", color = Silver, fontWeight = FontWeight.Bold)
                Text("استورد ملفات Frida الرسمية التي تملك حق استخدامها. لا يكفي وجود Termux لأن عزل Android يمنع رؤيته تلقائيًا.", color = Muted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { runtimeImportKind = "client"; runtimePicker.launch(arrayOf("application/octet-stream", "application/x-executable")) }) { Text("استيراد Client") }
                    OutlinedButton(onClick = { runtimeImportKind = "server"; runtimePicker.launch(arrayOf("application/octet-stream", "application/x-executable")) }) { Text("استيراد Server") }
                }
                runtimeMessage?.let { Text(it, color = if (it.startsWith("تم")) Color(0xFF8FE0A7) else Color(0xFFFFA0A0), fontSize = 11.sp) }
            }
        }
        item { Text("الأهداف المتاحة", color = Silver, fontWeight = FontWeight.Bold) }
        if (targets.isEmpty()) item { Text("لا توجد تطبيقات قابلة للاختيار أو تعذر قراءتها.", color = Muted, fontSize = 12.sp) }
        items(targets) { target -> TargetRow(target, target == selectedTarget) { selectedTarget = target } }
        item { Text("سكربت JavaScript", color = Silver, fontWeight = FontWeight.Bold) }
        item { OutlinedTextField(scriptName, { scriptName = it }, label = { Text("اسم السكربت") }, modifier = Modifier.fillMaxWidth(), singleLine = true) }
        item { OutlinedTextField(source, { source = it }, label = { Text("المصدر") }, modifier = Modifier.fillMaxWidth().heightIn(min = 150.dp), minLines = 7) }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(onClick = { selectedScript = engine.saveScript(scriptName, source); scripts = engine.loadScripts(); error = null }) { Text("حفظ") }; OutlinedButton(onClick = { if (selectedTarget == null) error = "اختر هدفًا أولًا" else if (selectedScript == null) selectedScript = engine.saveScript(scriptName, source); val target = selectedTarget; val script = selectedScript; if (target != null && script != null) { val result = engine.start(target, script) { e -> Handler(Looper.getMainLooper()).post { log = (log + e).takeLast(200); sessionState = engine.activeSession()?.state ?: sessionState } }; result.onSuccess { sessionState = it.state; error = null }.onFailure { sessionState = FridaEngine.SessionState.FAILED; error = it.message }; } }) { Text("تشغيل الجلسة") }; OutlinedButton(onClick = { engine.stop(); sessionState = FridaEngine.SessionState.STOPPED }) { Text("إيقاف") } } }
        item { Text("حالة الجلسة: ${sessionState.name}", color = if (sessionState == FridaEngine.SessionState.RUNNING) Color(0xFF8FE0A7) else Muted, fontSize = 12.sp) }
        error?.let { item { Text(it, color = Color(0xFFFFA0A0), fontSize = 12.sp) } }
        item { Text("السجل المباشر (${log.size})", color = Silver, fontWeight = FontWeight.Bold) }
        items(log.reversed()) { event -> Text("${event.kind} • ${event.message}", color = if (event.kind == "error") Color(0xFFFFA0A0) else Muted, fontSize = 11.sp) }
        item { Text("الجلسات المحفوظة: ${engine.sessions.list().size}", color = Muted, fontSize = 11.sp) }
    }
}

@Composable private fun StatusCard(status: FridaEngine.RuntimeStatus, refresh: () -> Unit) { Surface(color = Panel, shape = RoundedCornerShape(17.dp), modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text("حالة Frida Engine", color = Silver, fontWeight = FontWeight.Bold); Text(status.state.name, color = if (status.state == FridaEngine.EngineState.BACKEND_VERIFIED || status.state == FridaEngine.EngineState.READY) Color(0xFF8FE0A7) else Color(0xFFFFA0A0), fontWeight = FontWeight.Bold); Text(status.message, color = Muted, fontSize = 12.sp); status.version?.let { Text("الإصدار: $it", color = Muted, fontSize = 11.sp) }; status.serverVersion?.let { Text("إصدار Server: $it", color = Muted, fontSize = 11.sp) }; status.host?.let { Text("Endpoint: $it:${status.port}", color = Muted, fontSize = 11.sp) }; TextButton(onClick = refresh) { Text("إعادة الفحص") } } } }
@Composable private fun TargetRow(target: FridaEngine.Target, selected: Boolean, click: () -> Unit) { Surface(color = if (selected) Color(0xFF253246) else Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().clickable { click() }) { Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Android, null, tint = BlueGrey); Spacer(Modifier.width(10.dp)); Column(Modifier.weight(1f)) { Text(target.label, color = Color.White); Text(target.packageName, color = Muted, fontSize = 11.sp) }; Text(if (target.gadget) "Gadget" else if (target.running) "قيد التشغيل" else "متوقف", color = if (target.gadget || target.running) Color(0xFF8FE0A7) else Muted, fontSize = 10.sp) } } }
@Composable private fun Header() { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Column { Text("MATHEUS", color = Silver, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp); Text("مختبر التحليل", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold) }; Icon(Icons.Default.Visibility, null, tint = Silver, modifier = Modifier.size(30.dp)) } }
@Composable private fun ToolRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) { Surface(color = Panel, shape = RoundedCornerShape(17.dp), modifier = Modifier.fillMaxWidth().clickable { onClick() }) { Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, tint = BlueGrey, modifier = Modifier.size(27.dp)); Spacer(Modifier.width(13.dp)); Column(Modifier.weight(1f)) { Text(title, color = Color.White, fontWeight = FontWeight.SemiBold); Text(subtitle, color = Muted, fontSize = 11.sp) }; Icon(Icons.Default.ChevronRight, null, tint = Muted) } } }
@Composable private fun ReportPanel(r: ApkReport) {
    Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(r.name, color = Silver, fontWeight = FontWeight.Bold)
            Detail("الحزمة", r.packageName); Detail("الإصدار", r.version)
            Detail("الحجم", "%.2f MB".format(r.bytes / 1048576.0)); Detail("SDK", "${r.minSdk} / ${r.targetSdk}")
            Detail("DEX", r.dex.joinToString().ifBlank { "لا يوجد" }); Detail("المكتبات الأصلية", r.nativeLibs.size.toString())
            Detail("SHA-256", r.advanced?.sha256 ?: "غير متاح: حمولة APK غير متوفرة")
            Detail("مؤشر المخاطر", "${r.indicators.riskScore}/100 (ليس حكمًا على البرمجية الخبيثة)")
            if (r.indicators.truncated) Text("تنبيه: فُحص جزء من ملفات DEX فقط؛ راجع التحذيرات أدناه.", color = Color(0xFFFFD08A), fontSize = 11.sp)
            r.indicators.warnings.forEach { Text("تحذير الفحص الثابت: $it", color = Color(0xFFFFD08A), fontSize = 11.sp) }
            HorizontalDivider(color = Color(0xFF303744)); Text("APK Intelligence", color = Silver, fontWeight = FontWeight.SemiBold)
            Detail("ملفات الموارد", r.advanced?.resources?.size?.toString() ?: "غير متاح")
            Detail("أدلة Crypto", r.crypto?.evidence?.size?.toString() ?: "غير متاح")
            Detail("مؤشرات Crypto", r.crypto?.findings?.size?.toString() ?: "غير متاح")
            Detail("واجهات API المحتملة", r.api?.endpoints?.size?.toString() ?: "غير متاح")
            r.api?.hosts?.take(10)?.forEach { Text("Host • $it", color = Muted, fontSize = 11.sp) }
            HorizontalDivider(color = Color(0xFF303744)); Text("النتائج الثابتة", color = Silver, fontWeight = FontWeight.SemiBold)
            r.indicators.findings.forEach { Text("• $it", color = Muted, fontSize = 12.sp) }
            r.crypto?.findings?.forEach { Text("• Crypto: ${it.title} — ${it.confidence}", color = Muted, fontSize = 12.sp) }
        }
    }
}
@Composable private fun Detail(label: String, value: String) { Column { Text(label, color = Muted, fontSize = 10.sp); Text(value, color = Color.White, fontSize = 13.sp) } }
