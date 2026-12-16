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
    LazyColumn(modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(top = 22.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Header() }
        item { FridaTermuxPanel(engine) }
    }
}

@Composable private fun FridaTermuxPanel(engine: FridaEngine) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("127.0.0.1") }
    var port by remember { mutableStateOf("27042") }
    var script by remember { mutableStateOf("Java.perform(function () { send({event: 'matheus-ready'}); });") }
    var scriptName by remember { mutableStateOf("safe-monitor") }
    var savedScripts by remember { mutableStateOf(engine.loadScripts()) }
    var targets by remember { mutableStateOf(emptyList<FridaEngine.Target>()) }
    var selectedTarget by remember { mutableStateOf<FridaEngine.Target?>(null) }
    var toolStatus by remember { mutableStateOf("لم يتم فحص Frida داخل Termux بعد") }
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sessionId by remember { mutableStateOf<String?>(null) }
    var sessionPid by remember { mutableStateOf<Long?>(null) }
    val parsedPort = port.toIntOrNull()

    LaunchedEffect(engine) {
        runCatching { withContext(Dispatchers.IO) { engine.listTargets().filter { it.gadget && it.gadgetInfo.configurationValid } } }
            .onSuccess { targets = it }
            .onFailure { output = it.message ?: "تعذر قراءة التطبيقات المثبتة" }
        savedScripts = engine.loadScripts()
    }

    fun runTask(block: () -> String, onDone: (String) -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            try { onDone(withContext(Dispatchers.IO) { block() }) }
            catch (e: Exception) { output = e.message ?: "فشلت العملية" }
            finally { busy = false }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("FRIDA • TERMUX BRIDGE", color = Silver, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Text("تشغيل Frida من بيئة Termux", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text("هذا المسار لا يحاول تنفيذ ملفات ثنائية من مجلد Matheus الخاص. Termux يشغّل أدوات Frida بصلاحياته، وMatheus يتصل عبر واجهة RUN_COMMAND الرسمية.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
                Text("الإعداد الأول مرة واحدة", color = Silver, fontWeight = FontWeight.Bold)
                Text("1) افتح Termux ونفّذ: pkg update -y && pkg install root-repo -y && pkg install frida -y\n2) فعّل allow-external-apps = true في ~/.termux/termux.properties ثم أعد تشغيل Termux.\n3) من معلومات تطبيق Matheus امنحه صلاحية: Run commands in Termux environment.", color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
                Text("لا يفعّل Matheus هذه الصلاحية تلقائيًا؛ يجب أن توافق عليها بنفسك.", color = Color(0xFFFFD08A), fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = {
                        runTask({
                            val r = engine.inspectTermuxRuntime()
                            if (r.successful) "Frida CLI و frida-ps متاحان داخل Termux.\n${r.combined}" else "${r.error ?: "فشل فحص الأدوات"}\n${r.combined}"
                        }) { toolStatus = it; output = it }
                    }) { Text(if (busy) "جارٍ الفحص…" else "فحص أدوات Frida") }
                }
                Text(toolStatus, color = if (toolStatus.contains("متاحان")) Color(0xFF8FE0A7) else Muted, fontSize = 11.sp)
            }
        }

        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("أهداف Gadget المتوافقة", color = Silver, fontWeight = FontWeight.Bold)
                Text("يجب أن يكون التطبيق الذي تختاره مملوكًا لك أو لديك تصريح بتعديله، وأن يحتوي Frida Gadget مدمجًا وموقّعًا ضمن APK. لا يستطيع هذا المسار حقن التطبيقات العادية غير المعدّلة على جهاز بلا Root.", color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
                if (targets.isEmpty()) {
                    Text("لم يُكتشف حالياً تطبيق مثبت يحتوي Gadget بإعداد Listen متوافق. أعد بناء التطبيق المستهدف مع Gadget ثم ثبّته وافتحه.", color = Color(0xFFFFD08A), fontSize = 11.sp)
                } else {
                    targets.forEach { target ->
                        val selected = selectedTarget == target
                        Surface(color = if (selected) Color(0xFF253246) else Color(0xFF10151D), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().clickable {
                            selectedTarget = target
                            host = target.gadgetInfo.host ?: "127.0.0.1"
                            port = (target.gadgetInfo.port ?: 27042).toString()
                        }) {
                            Row(Modifier.padding(11.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(target.label, color = Color.White, fontWeight = FontWeight.Medium)
                                    Text(target.packageName, color = Muted, fontSize = 10.sp)
                                    Text(target.gadgetInfo.reason, color = Muted, fontSize = 10.sp)
                                }
                                Text(if (selected) "محدد" else "اختيار", color = BlueGrey, fontSize = 11.sp)
                            }
                        }
                    }
                }
                selectedTarget?.let { target ->
                    OutlinedButton(enabled = !busy, onClick = {
                        val launch = context.packageManager.getLaunchIntentForPackage(target.packageName)
                        if (launch == null) output = "لا توجد شاشة تشغيل لهذا التطبيق" else context.startActivity(launch)
                    }, modifier = Modifier.fillMaxWidth()) { Text("فتح التطبيق المحدد لتشغيل Gadget") }
                }
            }
        }

        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("اتصال Gadget", color = Silver, fontWeight = FontWeight.Bold)
                OutlinedTextField(host, { host = it }, label = { Text("Host") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(enabled = !busy && parsedPort != null && parsedPort in 1..65535, onClick = {
                    runTask({
                        val (result, processes) = engine.probeTermuxGadget(host.trim(), parsedPort!!)
                        if (!result.successful) result.combined.ifBlank { "لم ينجح اتصال Frida" }
                        else "اتصال Frida ناجح.\n" + processes.joinToString("\n") { "${it.name} • ${it.identifier} • PID ${it.pid ?: "?"}" }
                    }) { output = it }
                }, modifier = Modifier.fillMaxWidth()) { Text("اختبار الاتصال وعرض العمليات") }
                OutlinedTextField(scriptName, { scriptName = it }, label = { Text("اسم السكربت") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(script, { script = it }, label = { Text("JavaScript Script") }, modifier = Modifier.fillMaxWidth().heightIn(min = 150.dp), minLines = 6)
                OutlinedButton(enabled = !busy && scriptName.isNotBlank() && script.isNotBlank(), onClick = {
                    runCatching { engine.saveScript(scriptName, script) }
                        .onSuccess { savedScripts = engine.loadScripts(); output = "تم حفظ السكربت ${it.name}" }
                        .onFailure { output = it.message ?: "تعذر حفظ السكربت" }
                }, modifier = Modifier.fillMaxWidth()) { Text("حفظ السكربت في مكتبة Matheus") }
                if (savedScripts.isNotEmpty()) {
                    Text("السكربتات المحفوظة", color = Silver, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    savedScripts.take(8).forEach { saved ->
                        TextButton(onClick = { scriptName = saved.name; script = saved.source }, modifier = Modifier.fillMaxWidth()) {
                            Text(saved.name, color = BlueGrey)
                        }
                    }
                }
                Button(enabled = !busy && parsedPort != null && parsedPort in 1..65535 && selectedTarget != null && sessionId == null, onClick = {
                    runTask({
                        val result = engine.startTermuxGadgetSession(host.trim(), parsedPort!!, script)
                        result.fold({ "SESSION_ID=${it.id}\nPID=${it.pid}\n${it.message}" }, { "فشل بدء الجلسة: ${it.message}" })
                    }) { text ->
                        output = text
                        sessionId = Regex("SESSION_ID=([a-f0-9]{32})").find(text)?.groupValues?.get(1)
                        sessionPid = Regex("PID=(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull()
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("بدء جلسة Gadget") }
                sessionId?.let { id ->
                    Text("جلسة نشطة/مفتوحة: $id • PID ${sessionPid ?: "?"}", color = Color(0xFF8FE0A7), fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = !busy, onClick = { runTask({ engine.readTermuxGadgetSession(id).combined }) { output = it } }, modifier = Modifier.weight(1f)) { Text("تحديث السجل") }
                        OutlinedButton(enabled = !busy, onClick = {
                            runTask({ engine.stopTermuxGadgetSession(id).combined }) { output = it; sessionId = null; sessionPid = null }
                        }, modifier = Modifier.weight(1f)) { Text("إيقاف الجلسة") }
                    }
                }
                if (output.isNotBlank()) {
                    Text("النتيجة والسجل", color = Silver, fontWeight = FontWeight.Bold)
                    Surface(color = Color(0xFF0B0E13), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(output.takeLast(9000), color = Muted, fontSize = 10.sp, lineHeight = 15.sp, modifier = Modifier.padding(10.dp))
                    }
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
