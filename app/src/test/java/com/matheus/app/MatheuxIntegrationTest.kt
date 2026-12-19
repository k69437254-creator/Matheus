package com.matheus.app

import com.matheus.app.ai.MatheuxCommand
import com.matheus.app.ai.MatheuxCommandParser
import com.matheus.app.ai.MatheuxConversation
import com.matheus.app.ai.MatheuxConversationCodec
import com.matheus.app.ai.MatheuxMessage
import com.matheus.app.frida.OfficialGadgetDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MatheuxIntegrationTest {
    @Test
    fun conversationCodecPreservesFullTextReactionAndAttachments() {
        val longText = "نص كامل ".repeat(20_000)
        val conversation = MatheuxConversation(
            projectId = "p", sessionId = "s",
            messages = listOf(
                MatheuxMessage(role = "user", text = "ضع قلب", reaction = "❤️", attachments = listOf("shot.png")),
                MatheuxMessage(role = "assistant", text = longText)
            )
        )
        val decoded = MatheuxConversationCodec.decode(MatheuxConversationCodec.encode(conversation))
        assertEquals(longText, decoded.messages[1].text)
        assertEquals("❤️", decoded.messages[0].reaction)
        assertEquals(listOf("shot.png"), decoded.messages[0].attachments)
    }

    @Test
    fun newAgentCommandsParse() {
        assertEquals(MatheuxCommand.SecurityToolsCatalog, MatheuxCommandParser.parse("أدوات الأمن"))
        assertEquals(MatheuxCommand.TranslateApp, MatheuxCommandParser.parse("ترجم التطبيق"))
        assertEquals(MatheuxCommand.ShowMemory, MatheuxCommandParser.parse("ماذا تتذكر عني"))
        assertEquals(MatheuxCommand.ClearMemory, MatheuxCommandParser.parse("امسح الذاكرة"))
    }

    @Test
    fun elfLoadAlignmentIsReadFromProgramHeaders() {
        val file = File.createTempFile("gadget", ".so")
        try {
            val buffer = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(0, 0x7f); buffer.put(1, 'E'.code.toByte()); buffer.put(2, 'L'.code.toByte()); buffer.put(3, 'F'.code.toByte())
            buffer.put(4, 2); buffer.put(5, 1) // 64-bit, little endian
            buffer.putShort(16, 3) // ET_DYN
            buffer.putShort(18, 183) // AArch64
            buffer.putLong(32, 64) // e_phoff
            buffer.putShort(54, 56) // e_phentsize
            buffer.putShort(56, 1) // e_phnum
            buffer.putInt(64, 1) // PT_LOAD
            buffer.putLong(64 + 48, 16_384) // p_align
            file.writeBytes(buffer.array())
            assertEquals(16_384L, OfficialGadgetDownloader.maxLoadAlignment(file))
        } finally {
            file.delete()
        }
        assertTrue(true)
    }
}
