package com.matheus.app.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

const val MATHEUX_SCHEMA_VERSION = 2

data class MatheuxMessage(
    val id: String = UUID.randomUUID().toString(), val role: String, val text: String,
    val evidenceIds: List<String> = emptyList(), val createdAt: Long = System.currentTimeMillis(),
    /** Emoji reaction placed by Matheux on this (user) message. */
    val reaction: String? = null,
    /** Attachment display names/paths attached to this message. */
    val attachments: List<String> = emptyList(),
    /** Workshop author: "user" or an agent id from WorkshopAgents (null = legacy Matheux). */
    val authorId: String? = null,
    /** Id of the message this one replies to, if any. */
    val replyToId: String? = null,
    /** Agent ids @-mentioned in this message. */
    val mentions: List<String> = emptyList(),
    /** Reactions as "agentId:emoji" entries placed by workshop agents. */
    val reactions: List<String> = emptyList(),
    /** Pinned task/message stays visible at the top of the chat. */
    val pinned: Boolean = false,
    /** Batch 14 item 1: real voice-note file; text is hidden transcript. */
    val voiceAudioPath: String? = null,
    val voiceDurationSec: Int = 0,
    val voicePeaks: List<Int> = emptyList()
)
data class MatheuxConversation(
    val id: String = UUID.randomUUID().toString(), val title: String = "محادثة جديدة", val projectId: String?, val sessionId: String?,
    val createdAt: Long = System.currentTimeMillis(), val updatedAt: Long = createdAt, val messages: List<MatheuxMessage> = emptyList()
)
data class MatheuxTask(
    val id: String = UUID.randomUUID().toString(), val conversationId: String, val status: String,
    val query: String, val createdAt: Long = System.currentTimeMillis(), val error: String? = null,
    /** Ordered tasks the user asked to keep pinned in the chat. */
    val pinned: Boolean = false,
    /** Real execution result summary, filled only after the task actually ran. */
    val resultSummary: String? = null
)

object MatheuxConversationCodec {
    fun encode(conversation: MatheuxConversation): JSONObject = JSONObject().apply {
        put("schemaVersion", MATHEUX_SCHEMA_VERSION); put("id", conversation.id); put("title", conversation.title)
        put("projectId", conversation.projectId ?: JSONObject.NULL); put("sessionId", conversation.sessionId ?: JSONObject.NULL)
        put("createdAt", conversation.createdAt); put("updatedAt", conversation.updatedAt)
        put("messages", JSONArray().apply { conversation.messages.forEach { message -> put(JSONObject().apply {
            put("id", message.id); put("role", message.role); put("text", message.text); put("evidenceIds", JSONArray(message.evidenceIds)); put("createdAt", message.createdAt); put("reaction", message.reaction ?: JSONObject.NULL); put("attachments", JSONArray(message.attachments))
            put("authorId", message.authorId ?: JSONObject.NULL); put("replyToId", message.replyToId ?: JSONObject.NULL)
            put("mentions", JSONArray(message.mentions)); put("reactions", JSONArray(message.reactions)); put("pinned", message.pinned)
            put("voiceAudioPath", message.voiceAudioPath ?: JSONObject.NULL); put("voiceDurationSec", message.voiceDurationSec); put("voicePeaks", JSONArray(message.voicePeaks))
        }) } })
    }
    fun decode(json: JSONObject): MatheuxConversation {
        val schema = json.optInt("schemaVersion", 0); require(schema in 0..MATHEUX_SCHEMA_VERSION) { "unsupported Matheux conversation schema $schema" }
        val messages = json.optJSONArray("messages") ?: JSONArray()
        return MatheuxConversation(
            id = json.getString("id"), title = json.optString("title", "محادثة جديدة").take(120),
            projectId = if (json.isNull("projectId")) null else json.optString("projectId").takeIf(String::isNotBlank),
            sessionId = if (json.isNull("sessionId")) null else json.optString("sessionId").takeIf(String::isNotBlank),
            createdAt = json.optLong("createdAt", System.currentTimeMillis()), updatedAt = json.optLong("updatedAt", System.currentTimeMillis()),
            messages = (0 until messages.length()).mapNotNull { index -> runCatching {
                val item = messages.getJSONObject(index); val ids = item.optJSONArray("evidenceIds") ?: JSONArray()
                val atts = item.optJSONArray("attachments") ?: JSONArray()
                val mentions = item.optJSONArray("mentions") ?: JSONArray()
                val reactions = item.optJSONArray("reactions") ?: JSONArray()
                val voicePeaks = item.optJSONArray("voicePeaks") ?: JSONArray()
                // Full message text is preserved; no display/storage truncation.
                MatheuxMessage(
                    item.getString("id"), item.getString("role"), item.getString("text"),
                    (0 until ids.length()).map(ids::getString), item.optLong("createdAt", 0L),
                    reaction = if (item.isNull("reaction")) null else item.optString("reaction").takeIf(String::isNotBlank),
                    attachments = (0 until atts.length()).map(atts::getString),
                    authorId = if (item.isNull("authorId")) null else item.optString("authorId").takeIf(String::isNotBlank),
                    replyToId = if (item.isNull("replyToId")) null else item.optString("replyToId").takeIf(String::isNotBlank),
                    mentions = (0 until mentions.length()).map(mentions::getString),
                    reactions = (0 until reactions.length()).map(reactions::getString),
                    pinned = item.optBoolean("pinned", false),
                    voiceAudioPath = if (item.isNull("voiceAudioPath")) null else item.optString("voiceAudioPath").takeIf(String::isNotBlank),
                    voiceDurationSec = item.optInt("voiceDurationSec", 0),
                    voicePeaks = (0 until voicePeaks.length()).map(voicePeaks::getInt)
                )
            }.getOrNull() }
        )
    }
}

object MatheuxTaskCodec {
    fun encode(task: MatheuxTask): JSONObject = JSONObject().apply {
        put("schemaVersion", MATHEUX_SCHEMA_VERSION); put("id", task.id); put("conversationId", task.conversationId)
        put("status", task.status); put("query", task.query); put("createdAt", task.createdAt); put("error", task.error ?: JSONObject.NULL)
        put("pinned", task.pinned); put("resultSummary", task.resultSummary ?: JSONObject.NULL)
    }
    fun decode(json: JSONObject): MatheuxTask {
        val schema = json.optInt("schemaVersion", 0); require(schema in 0..MATHEUX_SCHEMA_VERSION) { "unsupported Matheux task schema $schema" }
        return MatheuxTask(json.getString("id"), json.getString("conversationId"), json.optString("status", "pending").take(32), json.optString("query"), json.optLong("createdAt", System.currentTimeMillis()), if (json.isNull("error")) null else json.optString("error").take(500),
            pinned = json.optBoolean("pinned", false),
            resultSummary = if (json.isNull("resultSummary")) null else json.optString("resultSummary").take(8_000))
    }
}

private fun atomicWrite(directory: File, id: String, json: JSONObject, maxBytes: Long) {
    val target = File(directory, "$id.json"); val temp = File.createTempFile(".$id-", ".tmp", directory)
    try { temp.writeText(json.toString(), Charsets.UTF_8); require(temp.length() <= maxBytes); Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) } finally { temp.delete() }
}

class MatheuxConversationRepository(context: Context, private val maxConversations: Int = 50, private val maxBytes: Long = 32L * 1024 * 1024) {
    private val directory = File(context.filesDir, "matheux/conversations").apply { mkdirs() }
    fun list(): List<MatheuxConversation> = directory.listFiles { file -> file.extension == "json" }.orEmpty().mapNotNull { file -> runCatching { require(file.length() <= maxBytes); MatheuxConversationCodec.decode(JSONObject(file.readText(Charsets.UTF_8))) }.getOrNull() }.sortedByDescending { it.updatedAt }.take(maxConversations)
    fun load(id: String): MatheuxConversation? = list().firstOrNull { it.id == id }
    fun save(conversation: MatheuxConversation): MatheuxConversation { require(conversation.id.matches(Regex("[A-Za-z0-9_-]{1,100}"))); atomicWrite(directory, conversation.id, MatheuxConversationCodec.encode(conversation), maxBytes); trimOld(); return conversation }
    fun delete(id: String) { File(directory, "$id.json").delete() }
    fun rename(id: String, title: String): MatheuxConversation? = load(id)?.copy(title = title.trim().take(120).ifBlank { "محادثة جديدة" }, updatedAt = System.currentTimeMillis())?.also(::save)
    fun new(projectId: String?, sessionId: String?): MatheuxConversation = MatheuxConversation(projectId = projectId, sessionId = sessionId).also(::save)
    private fun trimOld() { directory.listFiles { file -> file.extension == "json" }.orEmpty().sortedByDescending { it.lastModified() }.drop(maxConversations).forEach { it.delete() } }
}

class MatheuxTaskRepository(context: Context, private val maxTasks: Int = 200, private val maxBytes: Long = 32L * 1024 * 1024) {
    private val directory = File(context.filesDir, "matheux/tasks").apply { mkdirs() }
    fun list(conversationId: String? = null): List<MatheuxTask> = directory.listFiles { file -> file.extension == "json" }.orEmpty().mapNotNull { file -> runCatching { require(file.length() <= maxBytes); MatheuxTaskCodec.decode(JSONObject(file.readText(Charsets.UTF_8))) }.getOrNull() }.filter { conversationId == null || it.conversationId == conversationId }.sortedByDescending { it.createdAt }.take(maxTasks)
    fun save(task: MatheuxTask): MatheuxTask { require(task.id.matches(Regex("[A-Za-z0-9_-]{1,100}"))); atomicWrite(directory, task.id, MatheuxTaskCodec.encode(task), maxBytes); trimOld(); return task }
    fun create(conversationId: String, query: String): MatheuxTask = MatheuxTask(conversationId = conversationId, status = "pending", query = query).also(::save)
    fun update(task: MatheuxTask, status: String, error: String? = null): MatheuxTask = task.copy(status = status, error = error).also(::save)
    /** Pin an ordered task so the UI keeps it visible; returns the saved copy. */
    fun pin(task: MatheuxTask, pinned: Boolean = true): MatheuxTask = task.copy(pinned = pinned).also(::save)
    fun pinned(conversationId: String): List<MatheuxTask> = list(conversationId).filter { it.pinned }
    /** Close a task with its real result summary (never a fabricated one). */
    fun finish(task: MatheuxTask, resultSummary: String): MatheuxTask =
        task.copy(status = "succeeded", resultSummary = resultSummary.take(8_000), error = null).also(::save)
    fun delete(id: String) { File(directory, "$id.json").delete() }
    private fun trimOld() { directory.listFiles { file -> file.extension == "json" }.orEmpty().sortedByDescending { it.lastModified() }.drop(maxTasks).forEach { it.delete() } }
}

class MatheuxSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("matheux_settings", Context.MODE_PRIVATE)
    fun provider(): AiProvider = runCatching { AiProvider.valueOf(prefs.getString("provider", AiProvider.GEMINI.name)!!) }.getOrDefault(AiProvider.GEMINI)
    fun model(provider: AiProvider): String {
        val saved = prefs.getString("model:${provider.name}", null)
        val resolved = AiModelResolver.resolve(provider, saved)
        // النموذج القديم غير المتاح يُستبدل في المحفوظ تلقائياً حتى لا يعود الخطأ كل مرة.
        if (saved != null && saved != resolved) prefs.edit().putString("model:${provider.name}", resolved).commit()
        return resolved
    }
    fun keyId(provider: AiProvider): String = prefs.getString("key:${provider.name}", "default") ?: "default"
    fun select(provider: AiProvider, model: String, keyId: String) {
        // قيم فارغة لا تمسح إعداداً محفوظاً؛ commit حتى ينجو الاختيار من قتل العملية.
        val editor = prefs.edit().putString("provider", provider.name)
        if (model.isNotBlank()) editor.putString("model:${provider.name}", model.trim())
        if (keyId.isNotBlank()) editor.putString("key:${provider.name}", keyId.trim())
        editor.commit()
    }
    fun connection(provider: AiProvider): String? = prefs.getString("connection:${provider.name}", null)
    fun setConnection(provider: AiProvider, status: String) { prefs.edit().putString("connection:${provider.name}", status.take(500)).commit() }
}
