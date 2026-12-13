package com.matheus.app.storage

import com.matheus.app.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

enum class StorageKind { FILE, JSON, XML, SQLITE, SQLITE_DETECTED, UNKNOWN }
data class StorageReport(val name: String, val kind: StorageKind, val sizeBytes: Long, val summary: String, val warnings: List<String>, val evidence: List<Evidence>, val findings: List<Finding>)

class StorageInspector(private val maxBytes: Long = 8L * 1024 * 1024) : AnalysisEngine<File, StorageReport> {
    override val id = EngineId.STORAGE
    init { require(maxBytes in 0..(Int.MAX_VALUE - 1L)) }

    override fun analyze(input: File): Result<StorageReport> = runCatching {
        require(input.isFile && input.canRead()) { "الملف غير موجود أو غير قابل للقراءة" }
        val size = input.length()
        require(size <= maxBytes) { "الملف يتجاوز الحد الآمن" }
        val bytes = input.inputStream().use { it.readNBytes(maxBytes.toInt() + 1) }
        require(bytes.size.toLong() == size && bytes.size.toLong() <= maxBytes) { "تغير حجم الملف أثناء قراءته أو تجاوز الحد" }
        val text = bytes.toString(Charsets.UTF_8)
        val warnings = mutableListOf<String>()
        val kind: StorageKind
        val summary: String

        if (bytes.startsWith(SQLITE_HEADER)) {
            kind = StorageKind.SQLITE_DETECTED
            summary = "تم التعرف على ترويسة SQLite؛ لم يُحلل المحتوى (لا يوجد Android SQLite adapter هنا)."
        } else {
            val trimmed = text.trimStart()
            val jsonCandidate = input.extension.equals("json", true) || trimmed.startsWith("{") || trimmed.startsWith("[") || trimmed.startsWith("\"") || trimmed.firstOrNull()?.let { it == '-' || it.isDigit() } == true || trimmed.startsWith("true") || trimmed.startsWith("false") || trimmed.startsWith("null")
            if (jsonCandidate) {
                val root = parseStrictJson(text)
                kind = StorageKind.JSON
                summary = "JSON root=${when (root) { is JSONObject -> "object"; is JSONArray -> "array"; JSONObject.NULL -> "null"; else -> "scalar" }}"
            } else if (input.extension.equals("xml", true) || trimmed.startsWith("<")) {
                kind = StorageKind.XML
                summary = try {
                    val factory = DocumentBuilderFactory.newInstance()
                    factory.isXIncludeAware = false
                    factory.isExpandEntityReferences = false
                    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                    factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
                    factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                    factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                    factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "")
                    factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "")
                    val doc = factory.newDocumentBuilder().parse(InputSource(ByteArrayInputStream(bytes)))
                    "XML root=${doc.documentElement.nodeName}"
                } catch (e: Exception) {
                    throw IllegalArgumentException("XML غير صالح أو تعذر تحليله بأمان", e)
                }
            } else if (input.extension.equals("db", true) || input.extension.equals("sqlite", true)) {
                kind = StorageKind.UNKNOWN
                summary = "الامتداد يشير إلى SQLite لكن ترويسة الملف غير مطابقة؛ لم يُصنف كقاعدة SQLite."
                warnings += "SQLite غير مثبتة من ترويسة الملف"
            } else {
                kind = StorageKind.FILE
                summary = "ملف ثنائي أو نصي غير مصنف"
            }
        }
        val e = Evidence(engine = id, kind = EvidenceKind.STORAGE_ITEM, source = input.name, value = "kind=$kind;bytes=$size", confidence = if (kind == StorageKind.SQLITE_DETECTED) Confidence.CONFIRMED else Confidence.INFERRED, details = mapOf("parsed" to (kind == StorageKind.JSON || kind == StorageKind.XML).toString()))
        StorageReport(input.name, kind, size, summary, warnings, listOf(e), emptyList())
    }

    private fun parseStrictJson(text: String): Any {
        val start = text.indexOfFirst { !it.isWhitespace() }
        require(start >= 0) { "JSON فارغ" }
        val first = text[start]
        require(first == '{' || first == '[' || first == '"' || first == '-' || first.isDigit() || text.startsWith("true", start) || text.startsWith("false", start) || text.startsWith("null", start)) { "بداية JSON غير صالحة" }
        val tokener = JSONTokener(text)
        val value = tokener.nextValue()
        require(tokener.nextClean() == '\u0000') { "بيانات زائدة بعد مستند JSON" }
        if (value is String) require(first == '"') { "سلسلة JSON يجب أن تستخدم علامات اقتباس مزدوجة" }
        return value
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
    companion object { private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII) }
}
