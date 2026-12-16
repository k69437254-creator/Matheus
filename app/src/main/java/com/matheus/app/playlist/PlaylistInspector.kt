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
        val decoded = decode(bytes)
        val text = decoded.text
        val rawLines = text.split('\n')
        val lines = rawLines.map { it.removeSuffix("\r") }
        val extension = source.substringAfterLast('.', "").lowercase()
        val hasPlaylistTag = lines.any { it.trimStart().startsWith("#EXTM3U", ignoreCase = true) }
        val hasPlaylistMarkers = lines.any { it.trimStart().startsWith("#EXTINF", ignoreCase = true) } &&
            lines.any { urlPattern.containsMatchIn(it) }
        val isPlaylist = extension in setOf("m3u", "m3u8", "m3um") || hasPlaylistTag || hasPlaylistMarkers
        val warnings = mutableListOf<String>()
        if (!isPlaylist) warnings += "لم تُثبت صيغة قائمة تشغيل؛ عُرض النص الخام كما هو."
        if (extension == "m3um") warnings += "M3UM عُرض بصيغته المكتشفة دون افتراض تنسيق أو تحويل."

        val entries = mutableListOf<StreamEntry>()
        var byteOffset = decoded.bomBytes.toLong()
        val newlineBytes = "\n".toByteArray(decoded.charset).size.toLong()
        var pendingMetadata = mutableListOf<String>()
        rawLines.forEachIndexed { index, rawLine ->
            val line = rawLine.removeSuffix("\r")
            val trimmed = line.trim()
            if (trimmed.startsWith("#")) {
                pendingMetadata += line
            }
            val url = urlPattern.find(line)?.value
            if (url != null) {
                entries += StreamEntry(
                    lineNumber = index + 1,
                    byteOffset = byteOffset,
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
            byteOffset += rawLine.toByteArray(decoded.charset).size.toLong()
            if (index < rawLines.lastIndex) byteOffset += newlineBytes
        }
        Document(source, bytes.copyOf(), text, decoded.encoding, isPlaylist, lines, entries, warnings.distinct())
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

    private data class DecodedText(val text: String, val encoding: String, val charset: Charset, val bomBytes: Int)

    private fun decode(bytes: ByteArray): DecodedText = when {
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
            DecodedText(String(bytes, 3, bytes.size - 3, Charsets.UTF_8), "UTF-8 BOM", Charsets.UTF_8, 3)
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
            DecodedText(String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE), "UTF-16LE", Charsets.UTF_16LE, 2)
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
            DecodedText(String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE), "UTF-16BE", Charsets.UTF_16BE, 2)
        else -> {
            val utf8 = String(bytes, Charsets.UTF_8)
            if (utf8.contains('\uFFFD')) {
                val latin = Charset.forName("ISO-8859-1")
                DecodedText(String(bytes, latin), "ISO-8859-1 fallback", latin, 0)
            } else DecodedText(utf8, "UTF-8", Charsets.UTF_8, 0)
        }
    }
}
