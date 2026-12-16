package com.matheus.app.evidence

import com.matheus.app.io.StreamCompat

import com.matheus.app.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

 data class RestoreReport(val sessions: List<AnalysisSession>, val warnings: List<String>)

class EvidenceRepository(private val directory: File, private val maxReportBytes: Long = 16L * 1024 * 1024) {
    init { require(maxReportBytes in 1..(Int.MAX_VALUE - 1L)); require(directory.exists() || directory.mkdirs()) { "تعذر إنشاء مجلد الأدلة" } }

    /** Writes into the same directory, syncs bytes, then atomically replaces the destination. */
    fun save(session: AnalysisSession): Boolean {
        require(session.id.isNotBlank()) { "Session id is empty" }
        require(session.id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid session id" }
        val evidenceIds = session.evidence.map { it.id }.toSet()
        require(session.findings.all { finding -> finding.evidenceIds.all { it in evidenceIds } }) { "Finding references missing evidence" }
        val target = File(directory, "${session.id}.json")
        val temp = File.createTempFile(".${session.id}-", ".tmp", directory)
        try {
            val bytes = toJson(session).toString().toByteArray(Charsets.UTF_8)
            require(bytes.size.toLong() <= maxReportBytes) { "Report exceeds maximum size" }
            FileOutputStream(temp).use { stream -> stream.write(bytes); stream.fd.sync() }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return target.isFile && target.length() == bytes.size.toLong() && target.readBytes().contentEquals(bytes)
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

    private fun toJson(s: AnalysisSession) = JSONObject().apply {
        put("schemaVersion", CURRENT_SCHEMA)
        put("id", s.id); put("sourceName", s.sourceName); put("sourceSha256", s.sourceSha256 ?: JSONObject.NULL); put("startedAt", s.startedAt)
        put("warnings", JSONArray(s.warnings))
        put("findings", JSONArray().apply { s.findings.forEach { f -> put(JSONObject().apply {
            put("id", f.id); put("engine", f.engine.name); put("ruleId", f.ruleId); put("title", f.title); put("description", f.description)
            put("severity", f.severity.name); put("confidence", f.confidence.name); put("evidenceIds", JSONArray(f.evidenceIds)); put("remediation", f.remediation ?: JSONObject.NULL)
        }) } })
        put("evidence", JSONArray().apply { s.evidence.forEach { e -> put(JSONObject().apply {
            put("id", e.id); put("engine", e.engine.name); put("kind", e.kind.name); put("source", e.source); put("value", e.value); put("confidence", e.confidence.name)
            put("details", JSONObject().apply { e.details.forEach { (key, value) -> put(key, value) } })
            put("collectedAtMs", e.collectedAtMs)
        }) } })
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
