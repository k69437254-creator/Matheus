package com.matheus.app.evidence

import com.matheus.app.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class EvidenceRepository(private val directory: File) {
    init { directory.mkdirs() }
    fun save(session: AnalysisSession) { val tmp=File(directory,".${session.id}.tmp"); tmp.writeText(toJson(session).toString(2)); File(directory,"${session.id}.json").also { tmp.renameTo(it) } }
    fun list(): List<AnalysisSession> = directory.listFiles { it.extension=="json" }?.mapNotNull { runCatching { fromJson(JSONObject(it.readText())) }.getOrNull() }?.sortedBy { it.startedAt }.orEmpty()
    private fun toJson(s: AnalysisSession)=JSONObject().apply { put("schemaVersion",1); put("id",s.id); put("sourceName",s.sourceName); put("sourceSha256",s.sourceSha256?:JSONObject.NULL); put("startedAt",s.startedAt); put("warnings",JSONArray(s.warnings)); put("findings",JSONArray().apply{s.findings.forEach { put(JSONObject().apply{put("id",it.id);put("engine",it.engine.name);put("ruleId",it.ruleId);put("title",it.title);put("description",it.description);put("severity",it.severity.name);put("confidence",it.confidence.name);put("evidenceIds",JSONArray(it.evidenceIds))})}}); put("evidence",JSONArray().apply{s.evidence.forEach{put(JSONObject().apply{put("id",it.id);put("engine",it.engine.name);put("kind",it.kind.name);put("source",it.source);put("value",it.value);put("confidence",it.confidence.name)})}}) }
    private fun fromJson(o:JSONObject):AnalysisSession { require(o.optInt("schemaVersion",1)==1); val fs=o.optJSONArray("findings")?:JSONArray(); val es=o.optJSONArray("evidence")?:JSONArray(); return AnalysisSession(o.getString("id"),o.getString("sourceName"),if(o.isNull("sourceSha256"))null else o.getString("sourceSha256"),o.getLong("startedAt"),(0 until fs.length()).map{val f=fs.getJSONObject(it);Finding(f.getString("id"),EngineId.valueOf(f.getString("engine")),f.getString("ruleId"),f.getString("title"),f.getString("description"),Severity.valueOf(f.getString("severity")),Confidence.valueOf(f.getString("confidence")),emptyList())},(0 until es.length()).map{val e=es.getJSONObject(it);Evidence(e.getString("id"),EngineId.valueOf(e.getString("engine")),EvidenceKind.valueOf(e.getString("kind")),e.getString("source"),e.getString("value"),Confidence.valueOf(e.getString("confidence")))},(0 until (o.optJSONArray("warnings")?:JSONArray()).length()).map{(o.optJSONArray("warnings")?:JSONArray()).getString(it)}) }
}
