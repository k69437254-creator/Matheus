package com.matheus.app.ai.workshop

import android.content.Context
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Multi-key pool per provider (batch item 15): Aram can save e.g. ten
 * Gemini keys. Keys themselves stay encrypted in [ApiKeyVault] under
 * distinct keyIds; this registry only stores id + label + provider —
 * never a key value. The fair scheduler rotates across pool keys and
 * agents, and a key that hits its limit/credit is cooled down and the
 * next pool key takes over automatically.
 */
data class PooledKey(
    val provider: AiProvider,
    val keyId: String,
    val label: String,
    val addedAtMs: Long = System.currentTimeMillis()
)

class KeyPoolStore(context: Context) {
    private val prefs =
        context.getSharedPreferences("matheux_key_pool", Context.MODE_PRIVATE)

    fun all(): List<PooledKey> {
        val raw = prefs.getString("pool", null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val json = array.optJSONObject(i) ?: return@mapNotNull null
            val provider = runCatching {
                AiProvider.valueOf(json.optString("provider"))
            }.getOrNull() ?: return@mapNotNull null
            PooledKey(
                provider,
                json.optString("keyId").ifBlank { return@mapNotNull null },
                json.optString("label").ifBlank { provider.title },
                json.optLong("addedAtMs")
            )
        }
    }

    fun forProvider(provider: AiProvider): List<PooledKey> =
        all().filter { it.provider == provider }

    private fun save(keys: List<PooledKey>) {
        val array = JSONArray()
        keys.forEach { key ->
            array.put(JSONObject()
                .put("provider", key.provider.name)
                .put("keyId", key.keyId)
                .put("label", key.label)
                .put("addedAtMs", key.addedAtMs))
        }
        prefs.edit().putString("pool", array.toString()).commit()
    }

    /** Register a new pool key; returns its generated keyId. */
    fun add(provider: AiProvider, label: String): PooledKey {
        val existing = forProvider(provider)
        val entry = PooledKey(
            provider,
            "pool-" + UUID.randomUUID().toString().take(8),
            label.ifBlank { "${provider.title} #${existing.size + 1}" }
        )
        save(all() + entry)
        return entry
    }

    fun register(entry: PooledKey) {
        if (all().none { it.provider == entry.provider && it.keyId == entry.keyId }) {
            save(all() + entry)
        }
    }

    fun remove(provider: AiProvider, keyId: String, vault: ApiKeyVault) {
        vault.delete(provider, keyId)
        save(all().filterNot { it.provider == provider && it.keyId == keyId })
    }

    fun rename(provider: AiProvider, keyId: String, label: String) {
        save(all().map {
            if (it.provider == provider && it.keyId == keyId)
                it.copy(label = label.ifBlank { it.label })
            else it
        })
    }
}

/** Pure pool-slot building for the fair scheduler (unit-testable). */
object KeyPoolSlots {
    fun slots(
        pooled: List<PooledKey>,
        primaryKeyIds: Map<AiProvider, String>,
        hasKey: (AiProvider, String) -> Boolean,
        modelFor: (AiProvider) -> String,
        ownerFor: (AiProvider) -> String?
    ): List<SharedKeySlot> {
        val out = mutableListOf<SharedKeySlot>()
        val seen = mutableSetOf<String>()
        fun offer(provider: AiProvider, keyId: String) {
            val slotId = "${provider.name}:$keyId"
            if (slotId in seen || !hasKey(provider, keyId)) return
            seen += slotId
            out += SharedKeySlot(
                provider = provider, keyId = keyId,
                ownerAgentId = ownerFor(provider),
                model = modelFor(provider)
            )
        }
        // Primary key first, then every pooled key of every provider.
        AiProvider.values().forEach { provider ->
            offer(provider, primaryKeyIds[provider] ?: "default")
        }
        pooled.forEach { offer(it.provider, it.keyId) }
        return out
    }
}
