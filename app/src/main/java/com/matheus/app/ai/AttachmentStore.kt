package com.matheus.app.ai

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

data class StoredAttachment(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val localPath: String,
    val extractedText: String = "",
    val imageWidth: Int? = null,
    val imageHeight: Int? = null,
    val ocrText: String = ""
) {
    val isImage: Boolean get() = mimeType.startsWith("image/")
    fun contextForAssistant(): String = buildString {
        appendLine("مرفق: $name ($mimeType، $sizeBytes بايت)")
        appendLine("SHA-256: $sha256")
        if (imageWidth != null) appendLine("أبعاد الصورة: ${imageWidth}x$imageHeight")
        if (ocrText.isNotBlank()) appendLine("نص مستخرج من الصورة بـOCR:\n$ocrText")
        if (extractedText.isNotBlank()) appendLine("محتوى الملف النصي الكامل:\n$extractedText")
    }
}

/**
 * Copies user-picked attachments into private storage, fingerprints them,
 * extracts text from text-like files and ZIP listings, and OCRs images with
 * on-device ML Kit. Nothing is uploaded by this layer.
 */
class AttachmentStore(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.filesDir, "matheux/attachments").apply { mkdirs() }

    suspend fun import(uri: Uri): StoredAttachment {
        val resolver = app.contentResolver
        val name = resolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
        }?.takeIf { it.isNotBlank() } ?: "attachment-${System.currentTimeMillis()}"
        val mime = resolver.getType(uri) ?: guessMime(name)
        val id = UUID.randomUUID().toString()
        val safeName = name.replace(Regex("[^A-Za-z0-9._\\-\\u0600-\\u06FF]"), "_").take(120)
        val destination = File(directory, "$id-$safeName")
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val input = resolver.openInputStream(uri) ?: error("تعذّر فتح المرفق")
        input.use { stream ->
            destination.outputStream().buffered().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    size += read
                    require(size <= MAX_BYTES) { "المرفق أكبر من حد 64 MiB" }
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        var width: Int? = null
        var height: Int? = null
        var ocr = ""
        if (mime.startsWith("image/")) {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(destination.absolutePath, options)
            width = options.outWidth.takeIf { it > 0 }
            height = options.outHeight.takeIf { it > 0 }
            ocr = runCatching { ocrImage(destination) }.getOrDefault("")
        }
        val extracted = when {
            isTextLike(name, mime) -> runCatching {
                destination.readText(Charsets.UTF_8)
            }.getOrDefault("")
            name.lowercase().endsWith(".zip") || name.lowercase().endsWith(".apk") ||
                name.lowercase().endsWith(".har") && mime.contains("json") -> zipListing(destination)
            name.lowercase().endsWith(".har") -> runCatching { destination.readText(Charsets.UTF_8) }.getOrDefault("")
            else -> ""
        }
        return StoredAttachment(id, name, mime, size, sha, destination.absolutePath, extracted, width, height, ocr)
    }

    private suspend fun ocrImage(file: File): String {
        val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return ""
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            suspendCancellableCoroutine { continuation ->
                recognizer.process(InputImage.fromBitmap(bitmap, 0))
                    .addOnSuccessListener { result ->
                        if (continuation.isActive) continuation.resume(result.text)
                    }
                    .addOnFailureListener { error ->
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
            }
        } finally {
            recognizer.close()
            bitmap.recycle()
        }
    }

    private fun zipListing(file: File): String = runCatching {
        ZipFile(file).use { zip ->
            buildString {
                appendLine("قائمة مدخلات الأرشيف:")
                zip.entries().asSequence().forEach { entry ->
                    appendLine("- ${entry.name} (${entry.size} بايت)")
                }
            }
        }
    }.getOrDefault("")

    private fun isTextLike(name: String, mime: String): Boolean {
        val lower = name.lowercase()
        return mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") ||
            listOf(".txt", ".md", ".json", ".xml", ".csv", ".log", ".kt", ".java", ".js", ".ts", ".py", ".html", ".css", ".smali", ".properties", ".yml", ".yaml", ".har")
                .any(lower::endsWith)
    }

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "json", "har" -> "application/json"
        "xml" -> "application/xml"
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }

    companion object { const val MAX_BYTES = 64L * 1024 * 1024 }
}
