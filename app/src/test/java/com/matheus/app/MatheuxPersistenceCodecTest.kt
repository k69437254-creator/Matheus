package com.matheus.app

import com.matheus.app.ai.MatheuxConversation
import com.matheus.app.ai.MatheuxConversationCodec
import com.matheus.app.ai.MatheuxMessage
import com.matheus.app.ai.MatheuxTask
import com.matheus.app.ai.MatheuxTaskCodec
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MatheuxPersistenceCodecTest {
    @Test fun conversationRoundTripPreservesProjectSessionMessagesAndEvidence() {
        val original = MatheuxConversation(id = "conv_1", title = "تحليل", projectId = "apk_1", sessionId = "session_1", messages = listOf(matheuxMessageFix()))
        val decoded = MatheuxConversationCodec.decode(MatheuxConversationCodec.encode(original))
        assertEquals(original.id, decoded.id)
        assertEquals(original.projectId, decoded.projectId)
        assertEquals(original.sessionId, decoded.sessionId)
        assertEquals(listOf("ev-1", "ev-2"), decoded.messages.single().evidenceIds)
        assertEquals("نص عربي", decoded.messages.single().text)
    }

    @Test fun legacyConversationWithoutSchemaMigratesWithDefaults() {
        val json = JSONObject().apply { put("id", "legacy"); put("title", "old"); put("projectId", JSONObject.NULL); put("sessionId", JSONObject.NULL) }
        val decoded = MatheuxConversationCodec.decode(json)
        assertEquals("legacy", decoded.id)
        assertNull(decoded.projectId)
        assertTrue(decoded.messages.isEmpty())
    }

    @Test fun taskCodecPreservesFailureAndSupportsStatusTransitions() {
        val pending = MatheuxTask(id = "task_1", conversationId = "conv_1", status = "pending", query = "hook login")
        val running = pending.copy(status = "running")
        val failed = running.copy(status = "failed", error = "timeout")
        assertEquals("running", MatheuxTaskCodec.decode(MatheuxTaskCodec.encode(running)).status)
        val decodedFailed = MatheuxTaskCodec.decode(MatheuxTaskCodec.encode(failed))
        assertEquals("failed", decodedFailed.status)
        assertEquals("timeout", decodedFailed.error)
    }

    private fun matheuxMessageFix() = MatheuxMessage(role = "user", text = "نص عربي", evidenceIds = listOf("ev-1", "ev-2"))
}
