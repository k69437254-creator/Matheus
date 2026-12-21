package com.matheus.app

import com.matheus.app.io.StreamCompat

import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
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
import com.matheus.app.secrets.SecretScanReport
import com.matheus.app.core.*
import com.matheus.app.evidence.EvidenceRepository
import com.matheus.app.ai.*
import com.matheus.app.background.AssistantPresence
import com.matheus.app.ui.AppScreen
import com.matheus.app.ui.SecurityToolsPanel
import com.matheus.app.ui.WorkshopScreen
import java.util.zip.ZipFile

private val Ink = Color(0xFF090B0F)
private val Panel = Color(0xFF151B24)
private val Silver = Color(0xFFC5CCD6)
private val Muted = Color(0xFF8994A4)
private val BlueGrey = Color(0xFF91A9C6)
private val NavGold = Color(0xFFC9A44C)
private val NavBg = Color(0xFF0A1712)

class MainActivity : ComponentActivity() {
    private lateinit var frida: FridaEngine
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashGuard()
        frida = FridaEngine(this)
        // Batch 14 item 7: load confirmed user name before any prompt.
        com.matheus.app.ai.UserIdentity.load(this)
        val crashMessage = intent?.getStringExtra(EXTRA_CRASH_MESSAGE)
        setContent {
            var showCrash by remember { mutableStateOf(crashMessage) }
            MatheusScreen(::inspectApk, frida)
            // Batch 14 item 7: first launch confirms the user's real
            // name (prefilled with the existing value); agents then
            // address him by it. Editable later in Settings.
            var showNameConfirm by remember {
                mutableStateOf(!com.matheus.app.ai.UserIdentity.confirmed)
            }
            if (showNameConfirm) {
                var nameDraft by remember {
                    mutableStateOf(com.matheus.app.ai.UserIdentity.name)
                }
                var nameError by remember { mutableStateOf("") }
                // Batch 15 item 7: luxurious Matheus-themed name page
                // (was a default white Material dialog outside the
                // app theme).
                AlertDialog(
                    onDismissRequest = { },
                    containerColor = Color(0xFF0B1F17),
                    shape = RoundedCornerShape(26.dp),
                    modifier = Modifier.border(
                        1.dp, NavGold, RoundedCornerShape(26.dp)
                    ),
                    title = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "MATHEUS", color = NavGold, fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 3.sp
                            )
                            Text(
                                "👋 ما اسمك الحقيقي؟",
                                color = Color(0xFFF2EFE6), fontSize = 22.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                "سيعرفك ماثيوكس وكل الوكلاء بهذا الاسم " +
                                    "وينادونك به. أكّده أو عدّله؛ تستطيع " +
                                    "تغييره لاحقاً من الإعدادات.",
                                color = Color(0xFFC8D6CC), fontSize = 13.sp,
                                lineHeight = 20.sp
                            )
                            OutlinedTextField(
                                value = nameDraft,
                                onValueChange = { nameDraft = it },
                                label = { Text("اسمك") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = Color(0xFFF2EFE6),
                                    unfocusedTextColor = Color(0xFFF2EFE6),
                                    focusedBorderColor = NavGold,
                                    unfocusedBorderColor = Color(0xFF8A7134),
                                    focusedLabelColor = NavGold,
                                    unfocusedLabelColor = Color(0xFF9DB4A8),
                                    cursorColor = NavGold,
                                    focusedContainerColor = Color(0xFF10201A),
                                    unfocusedContainerColor = Color(0xFF10201A)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (nameError.isNotBlank()) {
                                Text(nameError, color = Color(0xFFE0655A))
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val saved = com.matheus.app.ai.UserIdentity
                                    .confirm(this@MainActivity, nameDraft)
                                if (saved != null) showNameConfirm = false
                                else nameError =
                                    "أدخل اسماً صحيحاً (حروف ومسافات، 2–40 حرفاً)"
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NavGold,
                                contentColor = Color(0xFF07120E)
                            )
                        ) {
                            Text("تأكيد اسمي", fontWeight = FontWeight.Bold)
                        }
                    }
                )
            }
            showCrash?.let { message ->
                AlertDialog(
                    onDismissRequest = { showCrash = null },
                    title = { Text("حدث خطأ وتمت استعادة التطبيق") },
                    text = { Text(message) },
                    confirmButton = { TextButton(onClick = { showCrash = null }) { Text("متابعة") } }
                )
            }
        }
    }

    /**
     * معالج أخطاء عام: يحفظ سبب الانهيار ويعيد فتح التطبيق برسالة واضحة بدل الخروج الصامت.
     * حماية من حلقة إعادة التشغيل: لا إعادة إذا انهار مرتين خلال 30 ثانية.
     */
    private fun installCrashGuard() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val prefs = getSharedPreferences("matheus_crash_guard", MODE_PRIVATE)
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val now = System.currentTimeMillis()
            val lastCrash = prefs.getLong("last_crash_ms", 0L)
            prefs.edit().putLong("last_crash_ms", now).commit()
            if (now - lastCrash < 30_000L) {
                previous?.uncaughtException(thread, error)
                return@setDefaultUncaughtExceptionHandler
            }
            runCatching {
                val intent = android.content.Intent(this, MainActivity::class.java).apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    putExtra(EXTRA_CRASH_MESSAGE, "أُغلق التطبيق بسبب خطأ غير متوقع (${error.javaClass.simpleName}: ${error.message ?: "بدون تفاصيل"}). بياناتك ومفاتيح API المحفوظة لم تُمسح.")
                }
                startActivity(intent)
            }
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    override fun onResume() {
        super.onResume()
        AssistantPresence.setForeground(true)
    }

    override fun onPause() {
        AssistantPresence.setForeground(false)
        super.onPause()
    }

    companion object { const val EXTRA_CRASH_MESSAGE = "matheus_crash_message" }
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
        val secrets = engineResults[EngineId.SECRETS]?.payload as? SecretScanReport
        val decodedManifest = advanced?.manifest
        val permissions = info?.requestedPermissions?.toList().orEmpty().ifEmpty { decodedManifest?.permissions.orEmpty() }
        return ApkReport(project.id, project.sha256, name, project.bytes,
            info?.packageName ?: decodedManifest?.packageName ?: "غير متاح",
            info?.versionName ?: decodedManifest?.versionName ?: "غير معروف",
            info?.applicationInfo?.minSdkVersion?.toString() ?: decodedManifest?.minSdk ?: "غير معروف",
            info?.applicationInfo?.targetSdkVersion?.toString() ?: decodedManifest?.targetSdk ?: "غير معروف",
            permissions, entries.filter { Regex("""classes(\d*)\.dex""").matches(it) }.sorted(),
            entries.filter { it.startsWith("lib/") && it.endsWith(".so") }.distinct().sorted(),
            StaticIndicators.inspect(apk, permissions), advanced, crypto, api, secrets, unified, apk)
    }
}

data class ApkReport(val projectId: String, val sha256: String, val name: String, val bytes: Long, val packageName: String, val version: String, val minSdk: String, val targetSdk: String, val permissions: List<String>, val dex: List<String>, val nativeLibs: List<String>, val indicators: StaticIndicators.Result, val advanced: ApkInventory?, val crypto: CryptoReport?, val api: ApiReport?, val secrets: SecretScanReport?, val analysis: UnifiedAnalysisReport, val apkFile: java.io.File)

@Composable
private fun MatheusScreen(inspect: (Uri, () -> Boolean, (AnalysisProgress) -> Unit) -> ApkReport, frida: FridaEngine) {
    var screen by remember { mutableStateOf(AppScreen.HOME) }
    var report by remember { mutableStateOf<ApkReport?>(null) }
    var dexRequest by remember { mutableStateOf<String?>(null) }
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
    // Item 4: track the real current screen so chat pop-ups are
    // suppressed exactly while Matheux/workshop is on screen.
    LaunchedEffect(screen) { AssistantPresence.setScreen(screen) }
    BackHandler(enabled = screen != AppScreen.HOME) { screen = AppScreen.HOME }
    MaterialTheme(colorScheme = darkColorScheme(background = Ink, surface = Panel, primary = Silver, secondary = BlueGrey)) {
        // Item 4: inside a chat (Matheux / workshop incl. private
        // chats) the bottom menus disappear — conversation only.
        // Chat screens stay composed after first visit so draft and
        // reading position survive leaving and returning.
        var visitedMatheux by remember { mutableStateOf(false) }
        var visitedWorkshop by remember { mutableStateOf(false) }
        if (screen == AppScreen.MATHEUX) visitedMatheux = true
        if (screen == AppScreen.WORKSHOP) visitedWorkshop = true
        Scaffold(containerColor = Ink, bottomBar = {
          if (!screen.isChat) {
            val navColors = NavigationBarItemDefaults.colors(
                selectedIconColor = NavGold, selectedTextColor = NavGold,
                unselectedIconColor = Color(0xFFE9E4D8), unselectedTextColor = Color(0xFFB9C4BC),
                indicatorColor = Color(0xFF1D2B1F)
            )
            NavigationBar(containerColor = NavBg) {
                val bottom = screen.bottomBarScreen
                NavigationBarItem(bottom == AppScreen.HOME, { screen = AppScreen.HOME }, icon = { Icon(Icons.Default.Dashboard, null) }, label = { Text("الرئيسية") }, colors = navColors)
                NavigationBarItem(bottom == AppScreen.MATHEUX, { screen = AppScreen.MATHEUX }, icon = { Icon(Icons.Default.Chat, null) }, label = { Text("Matheux") }, colors = navColors)
                NavigationBarItem(bottom == AppScreen.WORKSHOP, { screen = AppScreen.WORKSHOP }, icon = { Icon(Icons.Default.Groups, null) }, label = { Text("ورشة الوكلاء") }, colors = navColors)
                NavigationBarItem(bottom == AppScreen.SETTINGS, { screen = AppScreen.SETTINGS }, icon = { Icon(Icons.Default.Settings, null) }, label = { Text("الإعدادات") }, colors = navColors)
            }
          }
        }) { pad ->
            when (screen) {
                AppScreen.WEB_API -> SubSection(screen.titleAr, { screen = AppScreen.HOME }, Modifier.padding(pad)) {
                    WebApiDashboard(Modifier.weight(1f))
                }
                AppScreen.FRIDA -> SubSection(screen.titleAr, { screen = AppScreen.HOME }, Modifier.padding(pad)) {
                    FridaDashboard(frida, Modifier.weight(1f))
                }
                AppScreen.APK -> SubSection(screen.titleAr, { screen = AppScreen.HOME }, Modifier.padding(pad)) {
                    ApkDashboard(picker, report, loading, message, analysisProgress, { cancellation.set(true); analysisJob?.cancel() }, dexRequest, { dexRequest = null }, Modifier.weight(1f))
                }
                AppScreen.MATHEUX, AppScreen.WORKSHOP -> Box(Modifier.padding(pad).fillMaxSize()) {
                    if (visitedMatheux) {
                        Box(
                            if (screen == AppScreen.MATHEUX) Modifier.fillMaxSize()
                            else Modifier.size(0.dp)
                        ) {
                            MatheuxDashboard(
                                report, frida,
                                onOpenDex = { query -> dexRequest = query; screen = AppScreen.APK },
                                onNavigate = { target -> screen = target },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    if (visitedWorkshop) {
                        Box(
                            if (screen == AppScreen.WORKSHOP) Modifier.fillMaxSize()
                            else Modifier.size(0.dp)
                        ) {
                            WorkshopScreen(
                                report, frida,
                                onOpenSettings = { screen = AppScreen.SETTINGS },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
                AppScreen.SETTINGS -> AiProvidersDashboard(Modifier.padding(pad))
                AppScreen.HOME -> HomeDashboard(
                    openApk = { screen = AppScreen.APK },
                    openWebApi = { screen = AppScreen.WEB_API },
                    openFrida = { screen = AppScreen.FRIDA },
                    openMatheux = { screen = AppScreen.MATHEUX },
                    openWorkshop = { screen = AppScreen.WORKSHOP },
                    modifier = Modifier.padding(pad)
                )
            }
        }
    }
}

/** Sub-section wrapper: the three lab sections open from Home and always
 *  show a clear back button to it (items 3+9+10). */
@Composable
private fun SubSection(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier.fillMaxSize().background(Ink)) {
        Surface(color = NavBg, modifier = Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("رجوع للرئيسية", fontSize = 12.sp)
                }
                Spacer(Modifier.width(12.dp))
                Text(title, color = NavGold, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
        }
        content()
    }
}

@Composable
private fun HomeDashboard(
    openApk: () -> Unit,
    openWebApi: () -> Unit,
    openFrida: () -> Unit,
    openMatheux: () -> Unit,
    openWorkshop: () -> Unit,
    modifier: Modifier
) {
    LazyColumn(
        modifier.fillMaxSize().background(Ink).padding(horizontal = 18.dp),
        contentPadding = PaddingValues(top = 24.dp, bottom = 30.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item { Header() }
        // Hero
        item {
            Surface(
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier.fillMaxWidth()
                    .border(1.dp, NavGold, RoundedCornerShape(26.dp))
            ) {
                Column(
                    Modifier.background(
                        Brush.linearGradient(
                            listOf(Color(0xFF0B2E22), Color(0xFF07120E), Color(0xFF14231A))
                        )
                    ).padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("مختبر Matheus الأمني", color = NavGold, fontSize = 12.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    Text("افهم التطبيق من الداخل", color = Color.White, fontSize = 26.sp,
                        fontWeight = FontWeight.Bold, lineHeight = 34.sp)
                    Text(
                        "فحص APK ثابت، تحليل Web/API، جلسات Frida حقيقية، وكيل إنترنت يعمل بأوامرك، " +
                            "وورشة وكلاء تناقش ثم تنفّذ — كل ذلك ضمن بيئة اختبار مصرّح بها.",
                        color = Color(0xFFC8D6CC), fontSize = 13.sp, lineHeight = 21.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HeroChip("Frida 17.32.1")
                        HeroChip("10 أدوات أمن")
                        HeroChip("وكيل إنترنت")
                        HeroChip("ورشة وكلاء")
                    }
                }
            }
        }
        item { SectionTitle("أقسام المختبر", "تُفتح من هنا وتعود بزر رجوع واضح") }
        item {
            ToolRow(
                Icons.Default.BugReport, "Frida / Dynamic",
                "Gadget معزول العملية، سكربتات وأحداث حية، خادم وأهداف مصرّحة",
                openFrida
            )
        }
        item {
            ToolRow(
                Icons.Default.Public, "Web & API Intelligence",
                "فحص موقع مصرّح، ترويسات وTLS وCORS، استخراج API وHTTP Workbench",
                openWebApi
            )
        }
        item {
            ToolRow(
                Icons.Default.Apps, "فحص APK",
                "الحزمة والصلاحيات وDEX والأسرار والتشفير والأدلة وإعادة البناء والتوقيع",
                openApk
            )
        }
        item { SectionTitle("الوكيل والورشة", "نقاش طبيعي، وأوامر تنفيذ تُثبَّت حتى تنتهي") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AgentCard(
                    Icons.Default.SmartToy, "Matheux",
                    "وكيلك: أوامر حقيقية، بحث وتصفح وتنزيل، صوت وإرفاق",
                    Modifier.weight(1f), openMatheux
                )
                AgentCard(
                    Icons.Default.Groups, "ورشة الوكلاء",
                    "كل النماذج تناقش وتصحح بعضها، ثم تنفّذ الخطة",
                    Modifier.weight(1f), openWorkshop
                )
            }
        }
        item { SecurityToolsPanel() }
        item {
            Text(
                "لا يحقن التطبيق في تطبيقات عشوائية ولا يعلن نجاحاً دون Runtime فعلي؛ " +
                    "الفحص النشط الأعمق لنطاق مصرّح مؤكد فقط، ولا تجاوز لتسجيل دخول أو CAPTCHA أو حواجز مدفوعة.",
                color = Muted, fontSize = 11.sp, lineHeight = 16.sp
            )
        }
    }
}

@Composable
private fun HeroChip(text: String) {
    Surface(
        color = Color(0xFF10201A), shape = RoundedCornerShape(50),
        modifier = Modifier.border(1.dp, Color(0xFF8A7134), RoundedCornerShape(50))
    ) {
        Text(text, color = NavGold, fontSize = 10.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp))
    }
}

@Composable
private fun SectionTitle(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = Silver, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, color = Muted, fontSize = 11.sp)
    }
}

@Composable
private fun AgentCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Surface(
        color = Color(0xFF10201A), shape = RoundedCornerShape(20.dp),
        modifier = modifier.border(1.dp, Color(0xFF8A7134), RoundedCornerShape(20.dp))
            .clickable { onClick() }
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, tint = NavGold, modifier = Modifier.size(30.dp))
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("افتح", color = NavGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Icon(Icons.Default.ChevronRight, null, tint = NavGold, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable private fun ApkDashboard(picker: androidx.activity.compose.ManagedActivityResultLauncher<Array<String>, Uri?>, report: ApkReport?, loading: Boolean, message: String?, analysisProgress: AnalysisProgress?, cancelAnalysis: () -> Unit, dexRequest: String?, clearDexRequest: () -> Unit, modifier: Modifier) {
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
            item { ReportPanel(r, dexRequest, clearDexRequest) }
        }
    }
}

@Composable private fun FridaDashboard(engine: FridaEngine, modifier: Modifier) {
    // Organized Frida home: one clear section at a time instead of one long,
    // chaotic scroll. 0 = embedded Gadget (status/setup/script/events),
    // 1 = server + authorized targets.
    var section by remember { mutableIntStateOf(0) }
    LazyColumn(modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(top = 22.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Header() }
        item {
            Surface(color = Panel, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.BugReport, null, tint = NavGold, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Frida", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Text("Gadget معزول العملية • سكربتات • أهداف مصرّحة • أحداث حية", color = Muted, fontSize = 11.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = section == 0, onClick = { section = 0 },
                            label = { Text("التشغيل والسكريبت") },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = section == 1, onClick = { section = 1 },
                            label = { Text("الخادم والأهداف") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        if (section == 0) "١ الحالة  ←  ٢ الإعداد  ←  ٣ السكريبت والمكتبة  ←  ٤ الأحداث. يعمل Gadget في عملية :gadget منفصلة، فلا يخرج التطبيق عند أي خطأ أصلي."
                        else "اختر هدفاً مصرّحاً واعرف مسار حقنه الحقيقي قبل أي تشغيل.",
                        color = Muted, fontSize = 11.sp, lineHeight = 16.sp
                    )
                }
            }
        }
        item { if (section == 0) FridaEmbeddedPanel(engine) else FridaServerTargetsPanel(engine) }
    }
}


@Composable private fun FridaServerTargetsPanel(engine: FridaEngine) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var targets by remember { mutableStateOf<List<FridaEngine.Target>>(emptyList()) }
    var selected by remember { mutableStateOf<FridaEngine.Target?>(null) }
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    fun run(label: String, block: () -> Result<String>) {
        scope.launch {
            busy = true
            try {
                val result = withContext(Dispatchers.IO) { runCatching { block() }.getOrElse { Result.failure(it) } }
                output = result.fold({ it }, { it.message ?: "فشل $label" })
            } finally { busy = false; progress = null }
        }
    }
    var targetError by remember { mutableStateOf<String?>(null) }
    var loadingTargets by remember { mutableStateOf(true) }
    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) { engine.targetFromApk(uri) }
            result.onSuccess { selected = it; targets = listOf(it) + targets; output = "تم اختيار هدف من ملف: ${it.label} (${it.packageName})" }
                .onFailure { output = it.message ?: "تعذر قراءة APK المختار" }
        }
    }
    LaunchedEffect(query) {
        loadingTargets = true
        val result = withContext(Dispatchers.IO) { runCatching { engine.searchTargetsResult(query) }.getOrNull() }
        if (result != null) { targets = result.targets; targetError = result.error }
        loadingTargets = false
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("الخادم — Frida Server", color = NavGold, fontWeight = FontWeight.Bold)
                Text("نزّل frida-server الرسمي الموثّق البصمة، وشغّله عبر Root إن توفر، ثم اختر التطبيق المستهدف. دون Root لا يمكن حقن تطبيق آخر، وسيعرض التطبيق مسار الحقن الصادق لكل تطبيق.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = { run("تنزيل Server") { engine.downloadServer { done, total -> progress = done to total } } }, modifier = Modifier.weight(1f)) { Text("تنزيل Server") }
                    OutlinedButton(enabled = !busy, onClick = { run("تشغيل Server") { engine.startRootServer() } }, modifier = Modifier.weight(1f)) { Text("تشغيل Root") }
                    OutlinedButton(enabled = !busy, onClick = { run("إيقاف Server") { engine.stopRootServer() } }, modifier = Modifier.weight(1f)) { Text("إيقاف") }
                }
                if (busy) {
                    progress?.let { (done, total) ->
                        val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        Text("التنزيل: ${(fraction * 100).toInt()}% • $done/$total bytes", color = Muted, fontSize = 10.sp)
                    }
                    OutlinedButton(onClick = { engine.cancelServerDownload() }) { Text("إلغاء التنزيل") }
                }
                if (output.isNotBlank()) Text(output, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }
        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("الأهداف المصرّحة — اختيار التطبيق المستهدف (${targets.size})", color = NavGold, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { apkPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*")) }, modifier = Modifier.weight(1f)) { Text("اختيار APK من ملفاتي") }
                    OutlinedButton(onClick = { scope.launch { loadingTargets = true; val r = withContext(Dispatchers.IO) { engine.loadTargets(true) }; targets = r.targets; targetError = r.error; loadingTargets = false } }, modifier = Modifier.weight(1f)) { Text("تحديث المثبتة") }
                }
                if (loadingTargets) Text("جارٍ تعداد التطبيقات المثبتة…", color = Muted, fontSize = 11.sp)
                targetError?.let { Text("⚠ $it", color = Color(0xFFFFA0A0), fontSize = 11.sp) }
                OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("بحث بالاسم أو الحزمة") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                targets.take(30).forEach { target ->
                    TargetRow(target, selected?.packageName == target.packageName) {
                        selected = target
                        scope.launch {
                            output = withContext(Dispatchers.IO) {
                                runCatching { "مسار الحقن: " + com.matheus.app.frida.FridaTargets.injectionPathLabel(engine.injectionPathFor(target)) }
                                    .getOrElse { it.message ?: "تعذر تحديد مسار الحقن" }
                            }
                        }
                    }
                }
                if (targets.isEmpty() && !loadingTargets) Text("لا تطبيقات مطابقة. جرّب تحديث المثبتة أو اختيار APK من ملفاتك.", color = Muted, fontSize = 11.sp)
            }
        }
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
                Text("١ • الحالة — FRIDA EMBEDDED GADGET", color = NavGold, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
                Text("تحليل داخل عملية Matheus", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text("يُحمّل Frida Gadget الرسمي عبر JNI داخل Matheus نفسه، وتُحفظ السكربتات والأحداث في مساحة التطبيق. هذا لا يحقن تطبيقات أخرى ولا يتجاوز Android Sandbox؛ تحليل تطبيق آخر يتطلب Root مصرحاً أو Gadget مدمجاً في نسخة تملك حق تعديلها.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
                Text("الحالة: ${when { status.loaded -> "Gadget محمّل داخل Matheus"; status.state == com.matheus.app.frida.LocalGadgetRuntime.State.DOWNLOAD_FAILED -> "فشل التنزيل"; else -> "غير محمّل" }}", color = when { status.loaded -> Color(0xFF8FE0A7); status.state == com.matheus.app.frida.LocalGadgetRuntime.State.DOWNLOAD_FAILED -> Color(0xFFFFA0A0); else -> Color(0xFFFFD08A) }, fontWeight = FontWeight.Bold)
                Text("الإصدار ${status.gadgetVersion} • ABI ${status.abi ?: "غير مدعوم"} • أحداث ${events.size}", color = Muted, fontSize = 11.sp)
                Text("State: ${status.state}", color = BlueGrey, fontSize = 11.sp)
                Text(status.message, color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
            }
        }

        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("٢ • الإعداد — Gadget الرسمي", color = NavGold, fontWeight = FontWeight.Bold)
                Text("التنزيل مباشر من أصل Frida الرسمي المثبّت للإصدار 17.32.1 دون الاعتماد على API البيانات الوصفية؛ يتحقق Matheus من الحجم وXZ وELF قبل التثبيت. عند الفشل تظهر رسالة الشبكة الفعلية في الحالة والتشخيص.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (status.needsDownload) Button(enabled = !busy && !status.loaded, onClick = {
                        scope.launch {
                            busy = true
                            try {
                                downloadProgress = null
                                val result = withContext(Dispatchers.IO) { engine.ensureGadgetReady { progress -> downloadProgress = progress } }
                                result.onSuccess { output = it.message; status = it; events = engine.localGadgetEvents() }
                                    .onFailure { output = it.message ?: "تعذر تنزيل Gadget الرسمي" }
                            } finally {
                                busy = false
                                downloadProgress = null
                            }
                        }
                    }, modifier = Modifier.weight(1f)) { Text(if (busy) "جارٍ التجهيز…" else "تجهيز Gadget") }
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
                Text("٣ • السكريبت والمكتبة — Frida Script", color = NavGold, fontWeight = FontWeight.Bold)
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
                        busy = true
                        output = "جارٍ تحميل Gadget وتشغيل السكربت دون تجميد الواجهة…"
                        engine.startLocalGadgetAsync(scriptName, script,
                            onProgress = { progress -> scope.launch { output = progress.message } },
                            onComplete = { result -> scope.launch {
                                result.onSuccess { output = it.message; status = it; events = withContext(Dispatchers.IO) { engine.localGadgetEvents() } }
                                    .onFailure { output = it.message ?: "تعذر بدء Gadget الداخلي" }
                                busy = false
                            } })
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
                    Text("٤ • أحداث Frida المحلية", color = NavGold, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { engine.clearLocalGadgetEvents(); events = emptyList() }) { Text("مسح") }
                }
                Text("سجل JSONL محلي؛ عند بلوغ حد التخزين يتوقف التسجيل ويظهر حدث تحذير، ولا تُحذف الأحداث الأقدم بصمت. تحميل المكتبة وحده لا يُعد إثباتاً لعمل السكربت.", color = Muted, fontSize = 10.sp, lineHeight = 14.sp)
                if (events.isEmpty()) Text("لا توجد أحداث بعد. شغّل اختبار الذات ثم انتظر event من Gadget.", color = Color(0xFFFFD08A), fontSize = 11.sp)
                if (events.size > 100) Text("يُعرض أحدث 100 حدث هنا؛ السجل الكامل محفوظ ويُنسخ من زر التشخيص.", color = Muted, fontSize = 10.sp)
                events.asReversed().take(100).forEach { event ->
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
@Composable private fun ToolRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Surface(
        color = Color(0xFF10201A), shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, Color(0xFF2A3B30), RoundedCornerShape(20.dp))
            .clickable { onClick() }
    ) {
        Row(Modifier.padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                color = Color(0xFF0B2E22), shape = RoundedCornerShape(14.dp),
                modifier = Modifier.size(52.dp).border(1.dp, Color(0xFF8A7134), RoundedCornerShape(14.dp))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = NavGold, modifier = Modifier.size(27.dp))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(subtitle, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
            }
            Icon(Icons.Default.ChevronRight, null, tint = NavGold)
        }
    }
}
@Composable private fun ReportPanel(r: ApkReport, dexRequest: String? = null, clearDexRequest: () -> Unit = {}) {
    var openSection by remember(r.projectId) { mutableStateOf("overview") }
    var explorerQuery by remember(r.projectId) { mutableStateOf("") }
    var selectedDexSource by remember(r.projectId) { mutableStateOf<String?>(null) }
    var selectedClassDescriptor by remember(r.projectId) { mutableStateOf<String?>(null) }
    var selectedMethodSignature by remember(r.projectId) { mutableStateOf<String?>(null) }
    var stringQuery by remember(r.projectId) { mutableStateOf("") }
    var selectedStringDex by remember(r.projectId) { mutableStateOf<String?>(null) }
    var selectedResourceGroup by remember(r.projectId) { mutableStateOf<String?>(null) }
    var selectedPlaylistSource by remember(r.projectId) { mutableStateOf<String?>(null) }
    var smaliText by remember(r.projectId) { mutableStateOf("") }
    var smaliMessage by remember(r.projectId) { mutableStateOf("") }
    var smaliBusy by remember(r.projectId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dexIndexes = r.advanced?.dexIndexes.orEmpty()
    val currentDex = dexIndexes.firstOrNull { it.source == selectedDexSource }
    val currentClass = currentDex?.classes?.firstOrNull { it.descriptor == selectedClassDescriptor }
    val currentMethod = currentClass?.methods?.firstOrNull { it.signature == selectedMethodSignature }
    val manifest = r.advanced?.manifest
    val resourceGroups = r.advanced?.resourceGroups.orEmpty()
    val playlists = r.advanced?.playlistDocuments.orEmpty()
    val currentPlaylist = playlists.firstOrNull { it.source == selectedPlaylistSource }

    LaunchedEffect(dexRequest, r.projectId) {
        val requested = dexRequest?.trim().orEmpty()
        if (requested.isNotBlank()) {
            val match = dexIndexes.asSequence().flatMap { dex ->
                dex.classes.asSequence().flatMap { clazz ->
                    sequenceOf(clazz to null) + clazz.methods.asSequence().map { method -> clazz to method }
                }.map { (clazz, method) -> Triple(dex, clazz, method) }
            }.firstOrNull { (_, clazz, method) ->
                clazz.descriptor.contains(requested, ignoreCase = true) ||
                    clazz.descriptor.removePrefix("L").removeSuffix(";").replace('/', '.').contains(requested, ignoreCase = true) ||
                    (method?.signature?.contains(requested, ignoreCase = true) == true) ||
                    (method?.name?.contains(requested, ignoreCase = true) == true)
            }
            match?.let { (dex, clazz, method) ->
                selectedDexSource = dex.source
                selectedClassDescriptor = clazz.descriptor
                selectedMethodSignature = method?.signature
                explorerQuery = requested
                openSection = "dex"
            }
            clearDexRequest()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(r.name, color = Silver, fontWeight = FontWeight.Bold)
        Text("تصفح نتائج الفحص من الأقسام التالية؛ لا تُفتح القوائم التفصيلية إلا عند اختيارها.", color = Muted, fontSize = 11.sp)
        BrowseSection("overview", "ملخص الفحص", "${r.analysis.session.findings.size} نتائج • ${r.analysis.session.evidence.size} أدلة", openSection, { openSection = if (openSection == "overview") "" else "overview" }) {
            Detail("مشروع Workspace", r.projectId.take(16))
            Detail("SHA-256 المحفوظ", r.sha256)
            Detail("الحزمة", r.packageName); Detail("الإصدار", r.version)
            Detail("الحجم", "%.2f MB".format(r.bytes / 1048576.0)); Detail("SDK", "${r.minSdk} / ${r.targetSdk}")
            Detail("ملفات DEX", r.dex.size.toString()); Detail("المكتبات الأصلية", r.nativeLibs.size.toString())
            Detail("مؤشر المخاطر", "${r.indicators.riskScore}/100 (ليس حكماً على البرمجية الخبيثة)")
            Detail("حفظ التقرير", if (r.analysis.saved) "تم الحفظ محلياً" else "تعذر حفظ التقرير")
            r.analysis.warnings.forEach { Text("تحذير: $it", color = Color(0xFFFFD08A), fontSize = 11.sp) }
            r.indicators.warnings.forEach { Text("تحذير الفحص الثابت: $it", color = Color(0xFFFFD08A), fontSize = 11.sp) }
            r.advanced?.warnings.orEmpty().forEach { Text("تحذير APK: $it", color = Color(0xFFFFD08A), fontSize = 11.sp) }
        }

        BrowseSection("indicators", "Static Indicators — المؤشرات والتنبيهات", "${r.indicators.findings.size} indicators • ${r.crypto?.findings?.size ?: 0} crypto findings", openSection, { openSection = if (openSection == "indicators") "" else "indicators" }) {
            r.indicators.findings.forEach { finding -> Text("• $finding", color = Muted, fontSize = 11.sp) }
            r.crypto?.findings.orEmpty().forEach { finding ->
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text("${finding.ruleId} • ${finding.title} • ${finding.severity}", color = BlueGrey, fontSize = 10.sp)
                    SelectionContainer { Text(finding.description, color = Muted, fontSize = 10.sp) }
                    finding.remediation?.let { Text("Remediation: $it", color = Muted, fontSize = 9.sp) }
                }
            }
        }

        BrowseSection("findings", "Findings — النتائج المرتبطة بالأدلة", "${r.analysis.session.findings.size} findings", openSection, { openSection = if (openSection == "findings") "" else "findings" }) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(r.analysis.session.findings) { finding ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text("${finding.engine} • ${finding.ruleId} • ${finding.severity}", color = BlueGrey, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                        Text(finding.title, color = Color.White, fontSize = 11.sp)
                        SelectionContainer { Text(finding.description, color = Muted, fontSize = 10.sp) }
                        finding.remediation?.let { SelectionContainer { Text("Remediation: $it", color = Muted, fontSize = 9.sp) } }
                        Text("Confidence=${finding.confidence} • Evidence refs=${finding.evidenceIds.size}", color = Muted, fontSize = 9.sp)
                    }
                    HorizontalDivider(color = Color(0xFF303744))
                }
            }
        }

        BrowseSection("evidence", "Evidence Ledger — سجل الأدلة والقيم الخام", "${r.analysis.session.evidence.size} evidence records", openSection, { openSection = if (openSection == "evidence") "" else "evidence" }) {
            Text("السجل محلي بنص واضح؛ لا تُحذف القيم الحساسة ولا تُستبدل بعلامات إخفاء.", color = Color(0xFFFFD08A), fontSize = 10.sp)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                items(r.analysis.session.evidence) { evidence ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text("${evidence.engine} • ${evidence.kind}", color = BlueGrey, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                        Text("Source: ${evidence.source} • ${evidence.confidence}", color = Muted, fontSize = 9.sp)
                        SelectionContainer { Text(evidence.value, color = Color.White, fontSize = 10.sp) }
                        evidence.details.forEach { (key, value) ->
                            SelectionContainer { Text("$key = $value", color = Muted, fontSize = 9.sp) }
                        }
                    }
                    HorizontalDivider(color = Color(0xFF303744))
                }
            }
        }

        BrowseSection("dex", "مجلدات DEX / Classes / Methods", "${dexIndexes.size} DEX • ${dexIndexes.sumOf { it.classes.size }} classes", openSection, { openSection = if (openSection == "dex") "" else "dex" }) {
            OutlinedTextField(explorerQuery, { explorerQuery = it }, label = { Text("ابحث في أسماء Classes / Methods / Fields / Calls") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (currentDex == null) {
                Text("اختر ملف DEX لفتح مجلداته:", color = Silver, fontSize = 12.sp)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(dexIndexes) { dex ->
                        TextButton(onClick = { selectedDexSource = dex.source; selectedClassDescriptor = null; selectedMethodSignature = null; smaliText = "" }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(dex.source, color = BlueGrey)
                                Text("${dex.classes.size} classes • ${dex.strings.size} strings • ${if (dex.truncated) "نتائج محدودة وفق حدود الأمان" else "فهرس مكتمل ضمن الحدود"}", color = Muted, fontSize = 10.sp)
                            }
                        }
                    }
                }
            } else {
                TextButton(onClick = { selectedDexSource = null; selectedClassDescriptor = null; selectedMethodSignature = null; smaliText = "" }) { Text("← مجلد ملفات DEX") }
                Text("${currentDex.source} • ${currentDex.classes.size} classes", color = BlueGrey, fontWeight = FontWeight.Bold)
                val classes = currentDex.classes.filter { cls ->
                    explorerQuery.isBlank() || cls.descriptor.contains(explorerQuery, true) || cls.methods.any { m -> m.signature.contains(explorerQuery, true) || m.methodReferences.any { it.contains(explorerQuery, true) } || m.fieldReferences.any { it.contains(explorerQuery, true) } || m.stringReferences.any { it.contains(explorerQuery, true) } } || cls.fields.any { it.signature.contains(explorerQuery, true) } || cls.dependencies.any { it.contains(explorerQuery, true) }
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(classes) { cls ->
                        TextButton(onClick = { selectedClassDescriptor = cls.descriptor; selectedMethodSignature = null; smaliText = ""; smaliMessage = "" }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(cls.descriptor, color = if (selectedClassDescriptor == cls.descriptor) Color(0xFF8FE0A7) else BlueGrey, fontSize = 10.sp)
                                Text("${cls.methods.size} methods • ${cls.fields.size} fields • ${cls.dependencies.size} dependencies", color = Muted, fontSize = 9.sp)
                            }
                        }
                    }
                }
                currentClass?.let { cls ->
                    HorizontalDivider(color = Color(0xFF303744))
                    Text("${cls.descriptor}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    Text("Superclass: ${cls.superclass ?: "—"} • Interfaces: ${cls.interfaces.joinToString().ifBlank { "—" }}", color = Muted, fontSize = 10.sp)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                        item { Text("Methods (${cls.methods.size})", color = BlueGrey, fontWeight = FontWeight.Bold) }
                        items(cls.methods) { method ->
                            TextButton(onClick = { selectedMethodSignature = method.signature }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(method.signature, color = if (selectedMethodSignature == method.signature) Color(0xFF8FE0A7) else Muted, fontSize = 9.sp)
                                    Text("${method.methodReferences.size} calls • ${method.fieldReferences.size} field refs • ${method.stringReferences.size} strings", color = Muted, fontSize = 9.sp)
                                }
                            }
                        }
                        item { Text("Fields (${cls.fields.size})", color = BlueGrey, fontWeight = FontWeight.Bold) }
                        items(cls.fields) { field -> SelectionContainer { Text(field.signature, color = Muted, fontSize = 9.sp, modifier = Modifier.padding(vertical = 3.dp)) } }
                        item { Text("Dependencies (${cls.dependencies.size})", color = BlueGrey, fontWeight = FontWeight.Bold) }
                        items(cls.dependencies) { dep -> SelectionContainer { Text(dep, color = Muted, fontSize = 9.sp) } }
                    }
                    currentMethod?.let { method ->
                        Text("تفاصيل الطريقة: ${method.signature}", color = BlueGrey, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                            item { Text("Method Calls (${method.methodReferences.size})", color = Silver, fontWeight = FontWeight.SemiBold) }
                            items(method.methodReferences) { value -> SelectionContainer { Text(value, color = Muted, fontSize = 9.sp) } }
                            item { Text("Field References (${method.fieldReferences.size})", color = Silver, fontWeight = FontWeight.SemiBold) }
                            items(method.fieldReferences) { value -> SelectionContainer { Text(value, color = Muted, fontSize = 9.sp) } }
                            item { Text("String References (${method.stringReferences.size})", color = Silver, fontWeight = FontWeight.SemiBold) }
                            items(method.stringReferences) { value -> SelectionContainer { Text(value, color = Color(0xFFFFD08A), fontSize = 9.sp) } }
                        }
                    }
                    Button(enabled = !smaliBusy, onClick = {
                        smaliBusy = true; smaliText = ""; smaliMessage = "جاري تفكيك DEX باستخدام Baksmali…"
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    val bytes = ZipFile(r.apkFile).use { zip ->
                                        val entry = zip.getEntry(selectedDexSource ?: error("لم يتم اختيار ملف DEX")) ?: error("ملف DEX غير موجود في APK المحفوظ")
                                        zip.getInputStream(entry).use { StreamCompat.readUpTo(it, com.matheus.app.apk.DexExplorer.DEFAULT_MAX_DEX_BYTES + 1) }
                                    }
                                    com.matheus.app.apk.DexExplorer.disassemble(bytes, cls.descriptor).getOrThrow()
                                }
                            }
                            result.onSuccess { smaliText = it; smaliMessage = "تم تفكيك ${cls.descriptor}؛ النص الكامل متاح أدناه." }
                                .onFailure { smaliMessage = it.message ?: "تعذر التفكيك" }
                            smaliBusy = false
                        }
                    }) { Text(if (smaliBusy) "جارٍ التفكيك…" else "عرض Smali الكامل لهذا الـClass") }
                    if (smaliMessage.isNotBlank()) Text(smaliMessage, color = Muted, fontSize = 10.sp)
                    if (smaliText.isNotBlank()) Box(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        SelectionContainer { Text(smaliText, color = Color(0xFFD5DFEA), fontSize = 9.sp, lineHeight = 13.sp) }
                    }
                }
            }
        }

        BrowseSection("strings", "DEX Strings — النصوص الخام", "${dexIndexes.sumOf { it.strings.size }} strings", openSection, { openSection = if (openSection == "strings") "" else "strings" }) {
            OutlinedTextField(stringQuery, { stringQuery = it }, label = { Text("ابحث في النصوص الخام") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (selectedStringDex == null) {
                dexIndexes.forEach { dex -> TextButton(onClick = { selectedStringDex = dex.source }) { Text("📁 ${dex.source} • ${dex.strings.size} strings") } }
            } else {
                val stringDex = dexIndexes.firstOrNull { it.source == selectedStringDex }
                TextButton(onClick = { selectedStringDex = null }) { Text("← جميع ملفات DEX") }
                stringDex?.let { dex ->
                    val matches = if (stringQuery.isBlank()) dex.strings else dex.strings.filter { it.contains(stringQuery, true) }
                    Text("${dex.source} • ${matches.size} نتيجة", color = BlueGrey, fontSize = 11.sp)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                        items(matches) { value -> SelectionContainer { Text(value, color = Muted, fontSize = 10.sp, modifier = Modifier.padding(vertical = 3.dp)) } }
                    }
                }
            }
        }

        BrowseSection("manifest", "AndroidManifest — الصلاحيات والمكونات", "${manifest?.permissions?.size ?: 0} صلاحيات • ${manifest?.components?.size ?: 0} مكونات", openSection, { openSection = if (openSection == "manifest") "" else "manifest" }) {
            if (manifest == null) Text("لم يتم فك AndroidManifest.xml. راجع التحذيرات في الملخص.", color = Color(0xFFFFD08A), fontSize = 11.sp)
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                item { Detail("Package", manifest.packageName ?: "غير متاح"); Detail("Version", "${manifest.versionName ?: "غير محدد"} (${manifest.versionCode ?: "غير محدد"})"); Detail("Min SDK / Target SDK", "${manifest.minSdk ?: "غير محدد"} / ${manifest.targetSdk ?: "غير محدد"}") }
                item { Text("Permissions (${manifest.permissions.size})", color = BlueGrey, fontWeight = FontWeight.Bold) }
                items(manifest.permissions) { permission -> SelectionContainer { Text(permission, color = Muted, fontSize = 10.sp) } }
                item { Text("Components (${manifest.components.size})", color = BlueGrey, fontWeight = FontWeight.Bold) }
                items(manifest.components) { component ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                        SelectionContainer { Text("${component.type} • ${component.name}", color = Color.White, fontSize = 10.sp) }
                        Text("exported=${component.exported?.toString() ?: "غير محدد"} • permission=${component.permission ?: "لا يوجد"}", color = Muted, fontSize = 9.sp)
                        component.intentFilters.forEachIndexed { index, filter ->
                            SelectionContainer { Text("Filter ${index + 1} • actions=${filter.actions.joinToString()} • categories=${filter.categories.joinToString()} • data=${filter.deepLinks.joinToString()}", color = BlueGrey, fontSize = 9.sp) }
                        }
                    }
                }
                item { Text("Application Metadata (${manifest.metadata.size})", color = BlueGrey, fontWeight = FontWeight.Bold) }
                items(manifest.metadata.entries.toList()) { (key, value) -> SelectionContainer { Text("$key = $value", color = Muted, fontSize = 10.sp) } }
            }
        }

        BrowseSection("native", "Native Libraries — ملفات ELF", "${r.advanced?.nativeLibraries?.size ?: r.nativeLibs.size} libraries", openSection, { openSection = if (openSection == "native") "" else "native" }) {
            val libs = r.advanced?.nativeLibraries.orEmpty()
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                items(libs) { lib ->
                    SelectionContainer { Text("${lib.path}\nABI=${lib.abi ?: "unknown"} • ${if (lib.validElf) "ELF${if (lib.elfClass == 2) "64" else "32"} machine=${lib.machine}" else "Invalid ELF header"}", color = if (lib.validElf) Muted else Color(0xFFFFA0A0), fontSize = 10.sp, modifier = Modifier.padding(vertical = 4.dp)) }
                }
            }
        }

        BrowseSection("resources", "Resources & Assets — مجلدات الموارد", "${r.advanced?.resources?.size ?: 0} entries", openSection, { openSection = if (openSection == "resources") "" else "resources" }) {
            if (selectedResourceGroup == null) {
                resourceGroups.toSortedMap().forEach { (category, paths) -> TextButton(onClick = { selectedResourceGroup = category }) { Text("📁 $category (${paths.size})") } }
            } else {
                val paths = resourceGroups[selectedResourceGroup].orEmpty()
                TextButton(onClick = { selectedResourceGroup = null }) { Text("← مجلدات الموارد") }
                Text("$selectedResourceGroup • ${paths.size} عنصر", color = BlueGrey, fontWeight = FontWeight.Bold)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) { items(paths) { path -> SelectionContainer { Text(path, color = Muted, fontSize = 10.sp) } } }
            }
            Text("ملاحظة: هذا جرد مسارات ZIP؛ لا يعني فك resources.arsc أو XML ثنائي للموارد.", color = Muted, fontSize = 10.sp)
        }

        BrowseSection("api", "API / Crypto — القيم المكتشفة كاملة", "${r.api?.endpoints?.size ?: 0} URLs • ${r.crypto?.evidence?.size ?: 0} Crypto evidence", openSection, { openSection = if (openSection == "api") "" else "api" }) {
            r.api?.hosts.orEmpty().forEach { SelectionContainer { Text("Host • $it", color = BlueGrey, fontSize = 10.sp) } }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                item { Text("API Endpoints (${r.api?.endpoints?.size ?: 0})", color = BlueGrey, fontWeight = FontWeight.Bold) }
                items(r.api?.endpoints.orEmpty()) { endpoint ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        SelectionContainer { Text(endpoint.value, color = Color(0xFF8FE0A7), fontSize = 10.sp) }
                        Text("${endpoint.source} • ${endpoint.confidence}", color = Muted, fontSize = 9.sp)
                    }
                }
                item { Text("Crypto Findings (${r.crypto?.findings?.size ?: 0})", color = BlueGrey, fontWeight = FontWeight.Bold) }
                items(r.crypto?.findings.orEmpty()) { finding -> SelectionContainer { Text("${finding.ruleId} • ${finding.title}\n${finding.description}", color = Muted, fontSize = 10.sp) } }
                item { Text("Crypto Evidence (${r.crypto?.evidence?.size ?: 0})", color = BlueGrey, fontWeight = FontWeight.Bold) }
                items(r.crypto?.evidence.orEmpty()) { evidence -> SelectionContainer { Text("${evidence.source} • ${evidence.kind}\n${evidence.value}", color = Muted, fontSize = 10.sp) } }
            }
            Text("تُعرض عناوين URL والقيم كما استُخرجت من الملف محلياً، بما فيها query parameters.", color = Color(0xFFFFD08A), fontSize = 10.sp)
        }

        BrowseSection("secrets", "Sensitive Data — مفاتيح وتوكنات وقيم خام", "${r.secrets?.candidates?.size ?: 0} candidates", openSection, { openSection = if (openSection == "secrets") "" else "secrets" }) {
            val secrets = r.secrets
            if (secrets == null) Text("محرك فحص القيم الحساسة غير متاح لهذا التقرير.", color = Muted, fontSize = 11.sp)
            else {
                Text("تُعرض القيمة الأصلية كاملة دون إخفاء أو استبدال. تُحفظ كنص واضح داخل مساحة Matheus الخاصة، ولا تُرسل إلى خدمة خارجية.", color = Color(0xFFFFD08A), fontSize = 10.sp)
                Text("${secrets.scannedFiles} files • ${secrets.scannedBytes} bytes • ${secrets.candidates.size} candidates", color = Muted, fontSize = 10.sp)
                secrets.warnings.forEach { Text("تحذير: $it", color = Color(0xFFFFD08A), fontSize = 10.sp) }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                    items(secrets.candidates) { candidate ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                            Text("${candidate.label} • ${candidate.provider}", color = BlueGrey, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            Text("${candidate.classification} • ${candidate.confidence} • ${candidate.source}:${candidate.line}", color = Muted, fontSize = 9.sp)
                            if (candidate.contextPreview.isNotBlank()) SelectionContainer { Text("السطر الأصلي: ${candidate.contextPreview}", color = Muted, fontSize = 9.sp) }
                            SelectionContainer { Text(candidate.rawValue, color = Color(0xFFFFD08A), fontSize = 11.sp) }
                            Text("SHA-256 fingerprint: ${candidate.fingerprint}", color = Muted, fontSize = 9.sp)
                            HorizontalDivider(color = Color(0xFF303744))
                        }
                    }
                }
            }
        }

        BrowseSection("playlists", "Stream / Playlist — ملفات القوائم", "${playlists.size} playlists", openSection, { openSection = if (openSection == "playlists") "" else "playlists" }) {
            if (selectedPlaylistSource == null) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(playlists) { playlist -> TextButton(onClick = { selectedPlaylistSource = playlist.source }) { Text("📁 ${playlist.source} • ${playlist.entries.size} URLs") } }
                }
            } else {
                TextButton(onClick = { selectedPlaylistSource = null }) { Text("← جميع القوائم") }
                currentPlaylist?.let { playlist ->
                    Text("${playlist.source} • ${playlist.encoding} • ${playlist.originalBytes.size} bytes • ${playlist.entries.size} URLs", color = BlueGrey, fontSize = 10.sp)
                    playlist.warnings.forEach { Text("تحذير: $it", color = Color(0xFFFFD08A), fontSize = 10.sp) }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                        items(playlist.entries) { entry -> SelectionContainer { Text("line ${entry.lineNumber} • offset ${entry.byteOffset} • ${entry.url ?: "بدون URL"}", color = Color(0xFF8FE0A7), fontSize = 10.sp) } }
                    }
                    Box(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        SelectionContainer { Text(playlist.originalText, color = Color(0xFFD5DFEA), fontSize = 9.sp, lineHeight = 13.sp) }
                    }
                }
            }
        }
    }
}

@Composable private fun BrowseSection(
    id: String,
    title: String,
    summary: String,
    openSection: String,
    onToggle: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    Surface(color = Panel, shape = RoundedCornerShape(15.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth().clickable(onClick = onToggle), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, color = Silver, fontWeight = FontWeight.SemiBold)
                    Text(summary, color = Muted, fontSize = 10.sp)
                }
                Text(if (openSection == id) "−" else "+", color = BlueGrey, fontSize = 22.sp)
            }
            if (openSection == id) {
                HorizontalDivider(color = Color(0xFF303744), modifier = Modifier.padding(vertical = 8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(7.dp), content = content)
            }
        }
    }
}

@Composable private fun Detail(label: String, value: String) { Column { Text(label, color = Muted, fontSize = 10.sp); Text(value, color = Color.White, fontSize = 13.sp) } }
