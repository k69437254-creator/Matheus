package com.matheus.app.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Long-term, on-device user memory: explicit preferences/facts only.
 * Secrets (keys/passwords/tokens) are refused by the extractor and here.
 * The user can inspect the count and clear everything from the chat UI.
 */
class UserMemoryStore(context: Context) {
    private val file = File(context.filesDir, "matheux/user-memory.json").apply { parentFile?.mkdirs() }

    @Synchronized
    fun facts(): List<MemoryFact> = runCatching {
        if (!file.isFile) return emptyList()
        val array = JSONObject(file.readText(Charsets.UTF_8)).optJSONArray("facts") ?: JSONArray()
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            MemoryFact(
                kind = item.optString("kind"),
                value = item.optString("value"),
                updatedAt = item.optLong("updatedAt")
            ).takeIf { it.kind.isNotBlank() && it.value.isNotBlank() }
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun learnFrom(userText: String): List<MemoryFact> {
        val extracted = UserMemoryExtractor.extract(userText)
            .filterNot { fact -> SECRET_HINT.containsMatchIn(fact.value) }
        if (extracted.isEmpty()) return facts()
        val merged = (facts() + extracted)
            .groupBy { it.kind.lowercase() to it.value.lowercase() }
            .values.map { group -> group.maxBy { it.updatedAt } }
            .sortedByDescending { it.updatedAt }
            .take(MAX_FACTS)
        save(merged)
        return merged
    }

    fun relevantSummary(query: String): String {
        val relevant = UserMemoryExtractor.relevant(facts(), query, limit = 12)
        if (relevant.isEmpty()) return ""
        return UserMemoryExtractor.summary(relevant)
    }

    fun count(): Int = facts().size

    @Synchronized
    fun clear() { runCatching { file.delete() } }

    private fun save(facts: List<MemoryFact>) {
        val json = JSONObject().put("facts", JSONArray().apply {
            facts.forEach { fact ->
                put(JSONObject().put("kind", fact.kind).put("value", fact.value).put("updatedAt", fact.updatedAt))
            }
        })
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(json.toString(), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }

    companion object {
        const val MAX_FACTS = 200
        private val SECRET_HINT = Regex("(?i)api[_ -]?key|password|passwd|token|secret|كلمة السر|مفتاح")
    }
}
