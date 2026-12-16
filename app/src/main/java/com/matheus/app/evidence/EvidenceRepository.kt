package com.matheus.app.evidence

import com.matheus.app.io.StreamCompat

import com.matheus.app.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.Writer
import java.io.OutputStreamWriter
import java.io.OutputStream
import java.io.FilterOutputStream
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.StandardCopyOption

 data class RestoreReport(val sessions: List<AnalysisSession>, val warnings: List<String>)

class EvidenceRepository(private val directory: File, private val maxReportBytes: Long = 16L * 1024 * 1024) {
    init { require(maxReportBytes in 1..(Int.MAX_VALUE - 1L)); require(directory.exists() || directory.mkdirs()) { "تعذر إنشاء مجلد الأدلة" } }

    /** Writes into the same directory, syncs bytes, then atomically replaces the destination. */
    fun save(session: AnalysisSession): Boolean {
        require(session.id.isNotBlank()) { "Session id is empty" }
        require(session.id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid session id" }
        val evidenceIds = HashSet<String>(session.evidence.size)
        session.evidence.forEach { evidenceIds.add(it.id) }
        require(session.findings.all { finding -> finding.evidenceIds.all { it in evidenceIds } }) { "Finding references missing evidence" }
        val target = File(directory, "${session.id}.json")
        val temp = File.createTempFile(".${session.id}-", ".tmp", directory)
        try {
            var written = 0L
            FileOutputStream(temp).use { stream ->
                val bounded = BoundedOutputStream(stream, maxReportBytes)
                val writer = BufferedWriter(OutputStreamWriter(bounded, Charsets.UTF_8), 16 * 1024)
                writeJson(session, writer)
                writer.flush()
                stream.fd.sync()
                written = bounded.bytesWritten
            }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return target.isFile && target.length() == written
        } finally { if (temp.exists()) temp.delete() }
    }

    fun list(): List<AnalysisSession> = listWithWarnings().sessions

    /** A corrupt report is skipped without preventing restoration of other reports. */
    fun listWithWarnings(): RestoreReport {
        val warnings = mutableListOf<String>()
        val files = directory.listFiles { file -> file.isFile && file.extension == "json" }.orEmpty()
        val sessions = files.mapNotNull { file ->
            try {
                require(file.length() <= maxReportBytes) { "report exceeds size limit" }
                val bytes = file.inputStream().use { StreamCompat.readUpTo(it, maxReportBytes.toInt() + 1) }
                require(bytes.size.toLong() == file.length() && bytes.size.toLong() <= maxReportBytes) { "report exceeds size limit or changed while reading" }
                val json = StrictJsonParser.parseBytes(bytes) as? JSONObject ?: error("report root must be a JSON object")
                fromJson(json).also { restored ->
                    require(restored.findings.all { f -> f.evidenceIds.all { id -> restored.evidence.any { it.id == id } } }) { "broken evidence reference" }
                }
            } catch (e: Exception) {
                warnings += "${file.name}: ${e.message ?: "corrupt report"}; skipped"
                null
            }
        }.sortedBy { it.startedAt }
        return RestoreReport(sessions, warnings)
    }

    /** Incremental UTF-8 JSON writer; full raw evidence stays plain text in app-private storage. */
    private fun writeJson(s: AnalysisSession, out: Writer) {
        out.write("{\"schemaVersion\":$CURRENT_SCHEMA,\"id\":")
        writeJsonString(out, s.id)
        out.write(",\"sourceName\":")
        writeJsonString(out, s.sourceName)
        out.write(",\"sourceSha256\":")
        writeJsonString(out, s.sourceSha256)
        out.write(",\"startedAt\":${s.startedAt},\"warnings\":[")
        s.warnings.forEachIndexed { index, value -> if (index > 0) out.write(","); writeJsonString(out, value) }
        out.write("],\"findings\":[")
        s.findings.forEachIndexed { index, finding ->
            if (index > 0) out.write(",")
            out.write("{\"id\":"); writeJsonString(out, finding.id)
            out.write(",\"engine\":"); writeJsonString(out, finding.engine.name)
            out.write(",\"ruleId\":"); writeJsonString(out, finding.ruleId)
            out.write(",\"title\":"); writeJsonString(out, finding.title)
            out.write(",\"description\":"); writeJsonString(out, finding.description)
            out.write(",\"severity\":"); writeJsonString(out, finding.severity.name)
            out.write(",\"confidence\":"); writeJsonString(out, finding.confidence.name)
            out.write(",\"evidenceIds\":[")
            finding.evidenceIds.forEachIndexed { evidenceIndex, id -> if (evidenceIndex > 0) out.write(","); writeJsonString(out, id) }
            out.write("],\"remediation\":"); writeJsonString(out, finding.remediation)
            out.write("}")
        }
        out.write("],\"evidence\":[")
        s.evidence.forEachIndexed { index, evidence ->
            if (index > 0) out.write(",")
            out.write("{\"id\":"); writeJsonString(out, evidence.id)
            out.write(",\"engine\":"); writeJsonString(out, evidence.engine.name)
            out.write(",\"kind\":"); writeJsonString(out, evidence.kind.name)
            out.write(",\"source\":"); writeJsonString(out, evidence.source)
            out.write(",\"value\":"); writeJsonString(out, evidence.value)
            out.write(",\"confidence\":"); writeJsonString(out, evidence.confidence.name)
            out.write(",\"details\":{")
            evidence.details.entries.forEachIndexed { detailIndex, entry -> if (detailIndex > 0) out.write(","); writeJsonString(out, entry.key); out.write(":"); writeJsonString(out, entry.value) }
            out.write("},\"collectedAtMs\":${evidence.collectedAtMs}}")
        }
        out.write("]}")
    }

    private fun writeJsonString(out: Writer, value: String?) {
        if (value == null) { out.write("null"); return }
        out.write("\"")
        value.forEach { character ->
            when (character) {
                '\"' -> out.write("\\\"")
                '\\' -> out.write("\\\\")
                '\b' -> out.write("\\b")
                '\u000C' -> out.write("\\f")
                '\n' -> out.write("\\n")
                '\r' -> out.write("\\r")
                '\t' -> out.write("\\t")
                else -> if (character.code < 0x20) out.write("\\u" + character.code.toString(16).padStart(4, '0')) else out.write(character.code)
            }
        }
        out.write("\"")
    }

    private fun fromJson(o: JSONObject): AnalysisSession {
        val schema = o.optInt("schemaVersion", LEGACY_SCHEMA)
        require(schema in LEGACY_SCHEMA..CURRENT_SCHEMA) { "unsupported schema version $schema" }
        val fs = o.optJSONArray("findings") ?: JSONArray()
        val es = o.optJSONArray("evidence") ?: JSONArray()
        val warnings = o.optJSONArray("warnings") ?: JSONArray()
        val findings = (0 until fs.length()).map { index ->
            val f = fs.getJSONObject(index)
            Finding(
                id = f.getString("id"), engine = EngineId.valueOf(f.getString("engine")), ruleId = f.getString("ruleId"),
                title = f.getString("title"), description = f.getString("description"), severity = Severity.valueOf(f.getString("severity")),
                confidence = Confidence.valueOf(f.getString("confidence")), evidenceIds = f.optJSONArray("evidenceIds")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty(),
                remediation = if (f.isNull("remediation")) null else f.optString("remediation").takeIf { it.isNotEmpty() }
            )
        }
        val evidence = (0 until es.length()).map { index ->
            val e = es.getJSONObject(index)
            val detailsJson = e.optJSONObject("details") ?: JSONObject()
            val details = detailsJson.keys().asSequence().associateWith { key -> detailsJson.get(key).toString() }
            Evidence(
                id = e.getString("id"), engine = EngineId.valueOf(e.getString("engine")), kind = EvidenceKind.valueOf(e.getString("kind")),
                source = e.getString("source"), value = e.getString("value"), confidence = Confidence.valueOf(e.getString("confidence")),
                details = details, collectedAtMs = e.optLong("collectedAtMs", o.optLong("startedAt", 0L))
            )
        }
        return AnalysisSession(
            id = o.getString("id"), sourceName = o.getString("sourceName"), sourceSha256 = if (o.isNull("sourceSha256")) null else o.getString("sourceSha256"),
            startedAt = o.getLong("startedAt"), findings = findings, evidence = evidence,
            warnings = (0 until warnings.length()).map(warnings::getString)
        )
    }

    companion object { private const val LEGACY_SCHEMA = 1; private const val CURRENT_SCHEMA = 2 }
}


private class BoundedOutputStream(output: OutputStream, private val maxBytes: Long) : FilterOutputStream(output) {
    var bytesWritten: Long = 0L
        private set
    override fun write(value: Int) {
        ensureCapacity(1)
        out.write(value)
        bytesWritten++
    }
    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        ensureCapacity(length)
        out.write(buffer, offset, length)
        bytesWritten += length
    }
    private fun ensureCapacity(additional: Int) {
        require(additional.toLong() <= maxBytes - bytesWritten) { "Report exceeds maximum size ($maxBytes bytes)" }
    }
}
