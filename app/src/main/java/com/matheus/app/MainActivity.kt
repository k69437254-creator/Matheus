package com.matheus.app

import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import java.util.zip.ZipFile

private val Ink = Color(0xFF090B0F)
private val Panel = Color(0xFF151B24)
private val Silver = Color(0xFFC5CCD6)
private val Muted = Color(0xFF8994A4)
private val BlueGrey = Color(0xFF91A9C6)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MatheusScreen(::inspectApk) }
    }

    private fun inspectApk(uri: Uri): ApkReport {
        val name = contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && i >= 0) c.getString(i) else "selected.apk"
        } ?: "selected.apk"
        val temp = java.io.File(cacheDir, "matheus-inspection.apk")
        contentResolver.openInputStream(uri)?.use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        } ?: error("تعذر قراءة ملف APK")

        val entries = ZipFile(temp).use { zip ->
            val e = zip.entries()
            buildList { while (e.hasMoreElements()) add(e.nextElement().name) }
        }
        val flags = PackageManager.GET_PERMISSIONS
        @Suppress("DEPRECATION")
        val info = packageManager.getPackageArchiveInfo(temp.absolutePath, flags)
        val result = ApkReport(
            name = name,
            bytes = temp.length(),
            packageName = info?.packageName ?: "غير متاح",
            version = info?.versionName ?: "غير معروف",
            minSdk = info?.applicationInfo?.minSdkVersion?.toString() ?: "غير معروف",
            targetSdk = info?.applicationInfo?.targetSdkVersion?.toString() ?: "غير معروف",
            permissions = info?.requestedPermissions?.toList().orEmpty(),
            dex = entries.filter { Regex("""classes(\d*)\.dex""").matches(it) }.sorted(),
            nativeLibs = entries.filter { it.startsWith("lib/") && it.endsWith(".so") }.distinct().sorted(),
            indicators = StaticIndicators.inspect(temp, info?.requestedPermissions?.toList().orEmpty())
        )
        temp.delete()
        return result
    }
}

private data class ApkReport(
    val name: String, val bytes: Long, val packageName: String, val version: String,
    val minSdk: String, val targetSdk: String, val permissions: List<String>,
    val dex: List<String>, val nativeLibs: List<String>,
    val indicators: StaticIndicators.Result
)

@Composable
private fun MatheusScreen(inspect: (Uri) -> ApkReport) {
    var report by remember { mutableStateOf<ApkReport?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var active by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            loading = true
            message = null
            try { report = inspect(uri) } catch (e: Exception) {
                message = e.message ?: "فشل فحص الملف"
            }
            loading = false
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        background = Ink, surface = Panel, primary = Silver, secondary = BlueGrey
    )) {
        Scaffold(
            containerColor = Ink,
            bottomBar = {
                NavigationBar(containerColor = Panel) {
                    NavigationBarItem(active == 0, { active = 0 }, icon = { Icon(Icons.Default.Dashboard, null) }, label = { Text("الرئيسية") })
                    NavigationBarItem(active == 1, { active = 1 }, icon = { Icon(Icons.Default.FolderOpen, null) }, label = { Text("فحص APK") })
                    NavigationBarItem(active == 2, { active = 2 }, icon = { Icon(Icons.Default.Terminal, null) }, label = { Text("الجلسات") })
                    NavigationBarItem(active == 3, { active = 3 }, icon = { Icon(Icons.Default.Settings, null) }, label = { Text("الإعدادات") })
                }
            }
        ) { pad ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp),
                contentPadding = PaddingValues(top = 26.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(15.dp)
            ) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text("MATHEUS", color = Silver, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
                            Text("مختبر التحليل", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        }
                        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.size(58.dp)) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Visibility, null, tint = Silver, modifier = Modifier.size(30.dp))
                            }
                        }
                    }
                }
                item {
                    Surface(color = Panel, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(19.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("مساحة التحليل", color = Muted, fontSize = 13.sp)
                            Text("افهم التطبيق من الداخل", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                            Text("فحص محلي لملفات APK واستخراج بيانات الحزمة والصلاحيات والمكتبات.", color = Muted, fontSize = 13.sp, lineHeight = 21.sp)
                            Button(
                                onClick = { picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = Silver, contentColor = Ink),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Default.FileOpen, null)
                                Spacer(Modifier.width(8.dp))
                                Text("اختيار ملف APK", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                item { Text("الأدوات", color = Silver, fontWeight = FontWeight.Bold, fontSize = 15.sp) }
                item { ToolRow(Icons.Default.Apps, "تحليل APK", "معلومات الحزمة والصلاحيات وملفات DEX") {
                    picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
                } }
                item { ToolRow(Icons.Default.NetworkCheck, "تحليل الشبكة", "وحدة VPN قيد التطوير — لا يوجد التقاط حالياً") {
                    message = "ميزة تحليل الشبكة غير مفعّلة في هذا الإصدار."
                } }
                item { ToolRow(Icons.Default.BugReport, "Frida / Dynamic", "Gadget أو جهاز اختبار بصلاحيات Root") {
                    message = "لم يتم دمج Frida بعد. لا يمكن لتطبيق عادي حقن عملية تطبيق آخر عشوائي دون Root أو Gadget."
                } }
                if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                message?.let { item { Text(it, color = Color(0xFFFFA0A0), fontSize = 12.sp) } }
                report?.let { data ->
                    item { Text("نتيجة الفحص", color = Silver, fontWeight = FontWeight.Bold) }
                    item { ReportPanel(data) }
                }
                item { Text("MATHEUS • VERSION 0.1.0", color = Muted, fontSize = 10.sp, letterSpacing = 2.sp) }
            }
        }
    }
}

@Composable
private fun ToolRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Surface(color = Panel, shape = RoundedCornerShape(17.dp), modifier = Modifier.fillMaxWidth().clickable { onClick() }) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = BlueGrey, modifier = Modifier.size(27.dp))
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
            }
            Icon(Icons.Default.ChevronRight, null, tint = Muted)
        }
    }
}

@Composable
private fun ReportPanel(r: ApkReport) {
    Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(r.name, color = Silver, fontWeight = FontWeight.Bold)
            Detail("Package", r.packageName)
            Detail("Version", r.version)
            Detail("Size", "%.2f MB".format(r.bytes / 1048576.0))
            Detail("Min SDK / Target SDK", "${r.minSdk} / ${r.targetSdk}")
            Detail("DEX files", r.dex.joinToString().ifBlank { "None" })
            Detail("Native libraries", r.nativeLibs.size.toString())
            Detail("Heuristic risk score", "${r.indicators.riskScore}/100 (not a malware verdict)")
            HorizontalDivider(color = Color(0xFF303744))
            Text("Static findings", color = Silver, fontWeight = FontWeight.SemiBold)
            r.indicators.findings.forEach { Text("• $it", color = Muted, fontSize = 12.sp) }
            Text("URLs (${r.indicators.urls.size})", color = Silver, fontWeight = FontWeight.SemiBold)
            r.indicators.urls.take(20).forEach { Text(it, color = Muted, fontSize = 10.sp) }
            Text("Domains (${r.indicators.domains.size})", color = Silver, fontWeight = FontWeight.SemiBold)
            Text(r.indicators.domains.take(30).joinToString(), color = Muted, fontSize = 10.sp)
            HorizontalDivider(color = Color(0xFF303744))
            Text("Permissions (${r.permissions.size})", color = Silver, fontWeight = FontWeight.SemiBold)
            r.permissions.take(35).forEach { Text("• ${it.substringAfterLast('.')}", color = Muted, fontSize = 12.sp) }
            if (r.permissions.size > 35) Text("+ ${r.permissions.size - 35} more", color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun Detail(label: String, value: String) {
    Column {
        Text(label, color = Muted, fontSize = 10.sp)
        Text(value, color = Color.White, fontSize = 13.sp)
    }
}
