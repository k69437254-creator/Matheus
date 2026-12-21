package com.matheus.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.matheus.app.ai.workshop.DeliverableClassifier
import com.matheus.app.ai.workshop.DeliverableKind
import java.io.File

/**
 * Batch 14 item 12 — the real result inside the chat: an APK is a
 * downloadable/installable file, a website opens as a live preview
 * inside the app, any other result is an openable/shareable file.
 * Files live in app storage and are shared via FileProvider only
 * when Aram taps open/share/install.
 */
@Composable
fun DeliverableCard(
    filePath: String,
    fileName: String?,
    fileMime: String?,
    fileSizeBytes: Long,
    accent: Color,
    panel: Color,
    textColor: Color,
    muted: Color
) {
    val context = LocalContext.current
    val file = remember(filePath) { File(filePath) }
    val deliverable = remember(filePath, fileSizeBytes) {
        DeliverableClassifier.classify(filePath, fileSizeBytes)
    }
    var showPreview by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val exists = file.exists()

    fun uri(): Uri? = runCatching {
        FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", file
        )
    }.getOrNull()

    fun openExternally() {
        val u = uri() ?: run { note = "تعذّر تجهيز الملف للفتح"; return }
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(u, fileMime ?: deliverable.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }.onFailure { note = "لا تطبيق على الجهاز يفتح هذا النوع؛ جرّب المشاركة" }
    }

    fun share() {
        val u = uri() ?: run { note = "تعذّر تجهيز الملف للمشاركة"; return }
        runCatching {
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = fileMime ?: deliverable.mimeType
                putExtra(Intent.EXTRA_STREAM, u)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "مشاركة ${fileName ?: file.name}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }.onFailure { note = "تعذّرت المشاركة" }
    }

    fun installApk() {
        if (android.os.Build.VERSION.SDK_INT >= 26 &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            note = "اسمح لـ Matheus بتثبيت التطبيقات من الإعدادات ثم اضغط تثبيت مجدداً"
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + context.packageName)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        openExternally()
    }

    Surface(
        color = panel,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
    ) {
        Column(Modifier.padding(11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (deliverable.kind) {
                        DeliverableKind.APK -> "📱"
                        DeliverableKind.WEBSITE -> "🌐"
                        DeliverableKind.IMAGE -> "🖼️"
                        DeliverableKind.AUDIO -> "🎵"
                        DeliverableKind.DOCUMENT -> "📄"
                        DeliverableKind.FILE -> "📦"
                    },
                    fontSize = 26.sp
                )
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        fileName ?: file.name, color = textColor,
                        fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 2
                    )
                    Text(
                        DeliverableClassifier.labelAr(deliverable.kind) +
                            if (exists) " • ${formatBytes(file.length())}"
                            else " • الملف غير موجود على الجهاز بعد",
                        color = muted, fontSize = 11.sp
                    )
                }
            }
            if (exists) {
                Spacer(Modifier.height(8.dp))
                Row {
                    val primary = when (deliverable.kind) {
                        DeliverableKind.APK -> "تثبيت التطبيق"
                        DeliverableKind.WEBSITE -> "فتح الموقع"
                        else -> "فتح الملف"
                    }
                    Surface(
                        color = accent, shape = RoundedCornerShape(9.dp),
                        modifier = Modifier.clickable {
                            when (deliverable.kind) {
                                DeliverableKind.APK -> installApk()
                                DeliverableKind.WEBSITE -> showPreview = true
                                else -> openExternally()
                            }
                        }
                    ) {
                        Text(
                            primary, color = Color.White, fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = panel, shape = RoundedCornerShape(9.dp),
                        modifier = Modifier.border(
                            1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(9.dp)
                        ).clickable { share() }
                    ) {
                        Text(
                            "مشاركة / تنزيل", color = accent, fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                        )
                    }
                }
            }
            note?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = muted, fontSize = 11.sp)
            }
        }
    }

    if (showPreview && deliverable.kind == DeliverableKind.WEBSITE) {
        Dialog(
            onDismissRequest = { showPreview = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(color = panel, modifier = Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "🌐 ${fileName ?: file.name}", color = textColor,
                            fontWeight = FontWeight.Bold, fontSize = 14.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { openExternally() }) {
                            Text("فتح خارجياً", color = accent)
                        }
                        TextButton(onClick = { showPreview = false }) {
                            Text("إغلاق", color = accent)
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().background(Color.White)) {
                        AndroidView(
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    @Suppress("DEPRECATION")
                                    settings.allowFileAccess = true
                                    @Suppress("DEPRECATION")
                                    settings.allowFileAccessFromFileURLs = true
                                    webViewClient = WebViewClient()
                                    loadUrl(Uri.fromFile(file).toString())
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.1f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}
