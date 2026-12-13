package com.matheus.app.storage

import com.matheus.app.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

enum class StorageKind { FILE, JSON, XML, SQLITE, UNKNOWN }
data class StorageReport(val name: String, val kind: StorageKind, val sizeBytes: Long, val summary: String, val warnings: List<String>, val evidence: List<Evidence>, val findings: List<Finding>)

class StorageInspector(private val maxBytes: Long = 8L*1024*1024) : AnalysisEngine<File, StorageReport> {
    override val id=EngineId.STORAGE
    override fun analyze(input: File): Result<StorageReport> = runCatching {
        require(input.isFile) { "الملف غير موجود" }; require(input.length()<=maxBytes) { "الملف يتجاوز الحد الآمن" }; val bytes=input.readBytes(); val text=bytes.toString(Charsets.UTF_8); val warnings=mutableListOf<String>(); val kind=when { input.extension.equals("json",true)||runCatching { JSONObject(text); true }.getOrDefault(false) -> StorageKind.JSON; input.extension.equals("xml",true)||text.trimStart().startsWith("<") -> StorageKind.XML; input.extension.equals("db",true)||input.extension.equals("sqlite",true) -> StorageKind.SQLITE; else -> StorageKind.FILE }; val summary=when(kind){StorageKind.JSON->runCatching { "JSON root=${if(text.trimStart().startsWith("[") ) "array" else "object"}" }.getOrElse { warnings+="JSON غير صالح"; "JSON غير صالح" }; StorageKind.XML->runCatching { val f=DocumentBuilderFactory.newInstance(); f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true); f.newDocumentBuilder().parse(input).documentElement.nodeName }.getOrElse { warnings+="XML غير صالح أو غير مدعوم"; "XML غير صالح" }; StorageKind.SQLITE->"SQLite: يلزم Android SQLite adapter للقراءة الآمنة"; else->"ملف ثنائي أو نصي غير مصنف"}; val e=Evidence(engine=id,kind=EvidenceKind.STORAGE_ITEM,source=input.name,value="kind=$kind;bytes=${input.length()}",confidence=Confidence.CONFIRMED); StorageReport(input.name,kind,input.length(),summary,warnings,listOf(e),emptyList())
    }
}
