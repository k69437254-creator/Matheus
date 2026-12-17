package com.matheus.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.MatheuxTaskRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ApiKeyVaultInstrumentationTest {
    @Test fun apiKeyRoundTripUsesEncryptedPrivateStorage() {
        val vault = ApiKeyVault(ApplicationProvider.getApplicationContext<Context>())
        vault.delete(AiProvider.GEMINI, "instrumentation")
        vault.put(AiProvider.GEMINI, "instrumentation", "test-key-123456789")
        assertEquals("test-key-123456789", vault.get(AiProvider.GEMINI, "instrumentation"))
        assertEquals("test-key-123456789", ApiKeyVault(ApplicationProvider.getApplicationContext()).get(AiProvider.GEMINI, "instrumentation"))
        vault.delete(AiProvider.GEMINI, "instrumentation")
        assertNull(vault.get(AiProvider.GEMINI, "instrumentation"))
    }

    @Test fun multipleKeysAreIndependentAndTamperingIsRejected() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vault = ApiKeyVault(context)
        vault.delete(AiProvider.GROQ, "one")
        vault.delete(AiProvider.GROQ, "two")
        vault.put(AiProvider.GROQ, "one", "groq-key-one-123456")
        vault.put(AiProvider.GROQ, "two", "groq-key-two-123456")
        assertEquals("groq-key-one-123456", vault.get(AiProvider.GROQ, "one"))
        assertEquals("groq-key-two-123456", vault.get(AiProvider.GROQ, "two"))
        val prefs = context.getSharedPreferences("matheux_provider_keys", Context.MODE_PRIVATE)
        val stored = prefs.getString("GROQ:one", null) ?: error("encrypted value missing")
        val chars = stored.toCharArray()
        chars[chars.lastIndex] = if (chars.last() == 'A') 'B' else 'A'
        prefs.edit().putString("GROQ:one", String(chars)).commit()
        assertNull("tampered ciphertext must not decrypt", vault.get(AiProvider.GROQ, "one"))
        vault.delete(AiProvider.GROQ, "one")
        vault.delete(AiProvider.GROQ, "two")
    }

    @Test fun settingsAndTaskPersistenceSurviveReopen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MatheuxSettingsStore(context).select(AiProvider.SAMBANOVA, "test-model", "key-1")
        assertEquals(AiProvider.SAMBANOVA, MatheuxSettingsStore(context).provider())
        assertEquals("test-model", MatheuxSettingsStore(context).model(AiProvider.SAMBANOVA))
        val repository = MatheuxTaskRepository(context)
        val created = repository.create("conversation-instrumentation", "check persistence")
        repository.update(created, "succeeded")
        assertEquals("succeeded", MatheuxTaskRepository(context).list("conversation-instrumentation").first { it.id == created.id }.status)
        repository.delete(created.id)
    }
}
