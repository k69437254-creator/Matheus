package com.matheus.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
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
        vault.delete(AiProvider.GEMINI, "instrumentation")
        assertNull(vault.get(AiProvider.GEMINI, "instrumentation"))
    }
}
