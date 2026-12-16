package com.matheus.app.playlist

import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile

/**
 * Local, read-only playlist inspection. The original bytes/text are retained and no URL is opened.
 */
object PlaylistInspector {
    data class StreamEntry(
        val lineNumber: Int,
        val byteOffset: Long,
        val rawLine: String,
        val url: String?,
        val metadataLines: List<String>
    )

    data class Document(
        val source: String,
        val originalBytes: ByteArray,
        val originalText: String,
        val encoding: String,
        val isPlaylist: Boolean,
        val lines: List<String>,
        val entries: List<StreamEntry>,
        val warnings: List<String>
    ) {
        fun exportBytes(): ByteArray = originalBytes.copyOf()
    }

    private val urlPattern = Regex("https?://[^\\s\\\"'<>]+", RegexOption.IGNORE_CASE)

    fun inspect(source: String, bytes: ByteArray): Result<Document> = runCatching {
        require(source.isNotBlank()) { "مصدر قائمة التشغيل فارغ" }
        require(bytes.isNotEmpty()) { "ملف قائمة التشغيل فارغ" }
        val (text, encoding) = decode(bytes)
        val lines = text.split('\n').map { it.removeSuffix("\r") }
        val extension = source.substringAfterLast('.', "").lowercase()
        val hasPlaylistTag = lines.any { it.trimStart().startsWith("#EXTM3U", ignoreCase = true) }
        val hasPlaylistMarkers = lines.any { it.trimStart().startsWith("#EXTINF", ignoreCase = true) } &&
            lines.any { urlPattern.containsMatchIn(it) }
        val isPlaylist = extension in setOf("m3u", "m3u8", "m3um") || hasPlaylistTag || hasPlaylistMarkers
        val warnings = mutableListOf<String>()
        if (!isPlaylist) warnings += "لم تُثبت صيغة قائمة تشغيل؛ عُرض النص الخام كما هو."
        if (extension == "m3um") warnings += "M3UM عُرض بصيغته المكتشفة دون افتراض تنسيق أو تحويل."

        val entries = mutableListOf<StreamEntry>()
        var charOffset = 0
        var pendingMetadata = mutableListOf<String>()
        lines.forEachIndexed { index, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("#")) {
                pendingMetadata += line
            }
            val url = urlPattern.find(line)?.value
            if (url != null) {
                entries += StreamEntry(
                    lineNumber = index + 1,
                    byteOffset = text.substring(0, charOffset).toByteArray(Charsets.UTF_8).size.toLong(),
                    rawLine = line,
                    url = url,
                    metadataLines = pendingMetadata.toList()
                )
                pendingMetadata = mutableListOf()
            } else if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                // Keep malformed/non-URL content visible; it remains in lines/originalText.
                if (isPlaylist) warnings += "السطر ${index + 1} لا يحتوي رابطًا صالحًا: $line"
                pendingMetadata = mutableListOf()
            }
            charOffset += line.length + 1
        }
        Document(source, bytes.copyOf(), text, encoding, isPlaylist, lines, entries, warnings.distinct())
    }

    fun inspectFile(file: File): Result<Document> = runCatching {
        require(file.isFile && file.canRead()) { "الملف غير موجود أو غير قابل للقراءة" }
        inspect(file.name, file.readBytes()).getOrThrow()
    }

    /** Inspects every candidate playlist in an archive without opening any discovered URL. */
    fun inspectArchive(file: File): Result<List<Document>> = runCatching {
        require(file.isFile && file.canRead()) { "الأرشيف غير موجود أو غير قابل للقراءة" }
        ZipFile(file).use { zip ->
            zip.entries().asSequence()
                .filterNot { it.isDirectory }
                .filter { entry ->
                    val ext = entry.name.substringAfterLast('.', "").lowercase()
                    ext in setOf("m3u", "m3u8", "m3um")
                }
                .map { entry -> zip.getInputStream(entry).use { input -> inspect(entry.name, input.readBytes()).getOrThrow() } }
                .toList()
        }
    }

    private fun decode(bytes: ByteArray): Pair<String, String> = when {
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
            String(bytes, 3, bytes.size - 3, Charsets.UTF_8) to "UTF-8 BOM"
        bytes.take(3).toByteArray().contentEquals(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00)) ->
            String(bytes, Charsets.UTF_16LE) to "UTF-16LE"
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
            String(bytes, Charsets.UTF_16LE) to "UTF-16LE"
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
            String(bytes, Charsets.UTF_16BE) to "UTF-16BE"
        else -> {
            val utf8 = String(bytes, Charsets.UTF_8)
            val encoding = if (utf8.contains('\uFFFD')) "ISO-8859-1 fallback" else "UTF-8"
            (if (encoding == "UTF-8") utf8 else String(bytes, Charset.forName("ISO-8859-1"))) to encoding
        }
    }
}
