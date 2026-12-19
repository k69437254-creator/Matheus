package com.matheus.app

import com.matheus.app.ai.MatheuxCommand
import com.matheus.app.ai.MatheuxCommandParser
import com.matheus.app.ai.MatheuxConversation
import com.matheus.app.ai.MatheuxConversationCodec
import com.matheus.app.ai.MatheuxMessage
import com.matheus.app.ai.MatheuxTextTools
import com.matheus.app.ai.AiModelResolver
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.formatSecretFull
import com.matheus.app.ai.maskApiKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MatheuxCommandsTest {
    @Test fun parsesArabicAndEnglishCommands() {
        assertEquals(MatheuxCommand.Help, MatheuxCommandParser.parse("مساعدة"))
        assertEquals(MatheuxCommand.ApkSummary, MatheuxCommandParser.parse("افحص التطبيق"))
        assertEquals(MatheuxCommand.ApiScan, MatheuxCommandParser.parse("استخرج API"))
        assertEquals(MatheuxCommand.SecretScan, MatheuxCommandParser.parse("ابحث عن الأسرار"))
        assertEquals(MatheuxCommand.FridaStatus, MatheuxCommandParser.parse("حالة فريدا"))
        assertEquals(MatheuxCommand.EvidenceList, MatheuxCommandParser.parse("الأدلة"))
        assertEquals(
            MatheuxCommand.WebsiteScan("https://example.com/path"),
            MatheuxCommandParser.parse("افحص موقع https://example.com/path")
        )
        assertEquals(
            MatheuxCommand.Decode("base64", "aGVsbG8="),
            MatheuxCommandParser.parse("فك base64 aGVsbG8=")
        )
        assertEquals(
            MatheuxCommand.Hash("sha256", "abc"),
            MatheuxCommandParser.parse("sha256 abc")
        )
    }

    @Test fun unknownQuestionGoesToAiProvider() {
        assertNull(MatheuxCommandParser.parse("ما رأيك في أمان هذا التطبيق عموماً؟"))
        assertNull(MatheuxCommandParser.parse(""))
    }

    @Test fun textToolsReallyDecodeEncodeAndHash() {
        assertEquals("hello", MatheuxTextTools.decode("base64", "aGVsbG8=").getOrThrow())
        assertEquals("aGVsbG8=", MatheuxTextTools.encode("base64", "hello").getOrThrow())
        assertEquals("hello", MatheuxTextTools.decode("hex", "68656c6c6f").getOrThrow())
        assertEquals("a b", MatheuxTextTools.decode("url", "a+b").getOrThrow())
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            MatheuxTextTools.hash("sha256", "abc").getOrThrow()
        )
        assertTrue(MatheuxTextTools.decode("hex", "zz").isFailure)
    }

    @Test fun jwtDecodeShowsHeaderAndPayloadWithoutClaimingVerification() {
        val token = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signature"
        val decoded = MatheuxTextTools.decode("jwt", token).getOrThrow()
        assertTrue(decoded.contains("HS256"))
        assertTrue(decoded.contains("لم يتم التحقق"))
    }

    @Test fun apiLinksExtractedFromPageText() {
        val links = MatheuxTextTools.extractApiLinks(
            """fetch("/api/v1/users"); fetch("https://api.example.com/v2/items")""",
            "example.com"
        )
        assertTrue(links.contains("https://example.com/api/v1/users"))
        assertTrue(links.contains("https://api.example.com/v2/items"))
    }

    @Test fun keyMaskingNeverShowsFullKey() {
        assertEquals("غير محفوظ", maskApiKey(null))
        assertEquals("غير محفوظ", maskApiKey("  "))
        val masked = maskApiKey("sk-1234567890abcd")
        assertTrue(masked.startsWith("محفوظ"))
        assertTrue(!masked.contains("1234567890"))
    }

    @Test fun deprecatedGeminiModelReplacedAutomatically() {
        assertEquals("gemini-3.5-flash-lite", AiProvider.GEMINI.defaultModel)
        assertEquals("gemini-3.5-flash-lite", AiModelResolver.resolve(AiProvider.GEMINI, "gemini-2.5-flash"))
        assertEquals("gemini-3.5-flash-lite", AiModelResolver.resolve(AiProvider.GEMINI, "models/gemini-2.5-flash"))
        assertEquals("custom-model", AiModelResolver.resolve(AiProvider.GEMINI, "custom-model"))
        assertEquals("gemini-3.5-flash-lite", AiModelResolver.attemptOrder(AiProvider.GEMINI, "gemini-2.5-flash").first())
        assertTrue(AiModelResolver.attemptOrder(AiProvider.GEMINI, null).size > 1)
    }

    @Test fun discussionIsNotACommandButExplicitOrdersAre() {
        assertNull(MatheuxCommandParser.parse("ما رأيك في الأدلة التي وجدتها؟ ناقشني"))
        assertNull(MatheuxCommandParser.parse("حدثني عن الأسرار في هذا التطبيق واشرح خطورتها"))
        assertNull(MatheuxCommandParser.parse("زرت https://example.com ما رأيك فيه؟"))
        assertEquals(MatheuxCommand.ExplainLast, MatheuxCommandParser.parse("اشرح لي"))
        assertEquals(MatheuxCommand.ExplainLast, MatheuxCommandParser.parse("اشرحهن"))
        assertEquals(MatheuxCommand.SecretScan, MatheuxCommandParser.parse("ابحث عن الأسرار"))
    }

    @Test fun secretDisplayedInFullWithSourceAndType() {
        val text = formatSecretFull("API key", "Google", "API_KEY", "HIGH", "res/values/strings.xml", 12, "AIzaSyFullValue123456")
        assertTrue(text.contains("AIzaSyFullValue123456"))
        assertTrue(text.contains("res/values/strings.xml:12"))
        assertTrue(text.contains("API_KEY"))
        assertTrue(!text.contains("مخفية"))
    }

    @Test fun chatHistoryRoundTripPreservesToolMessagesAndTimes() {
        val conversation = MatheuxConversation(
            id = "chat_1", projectId = null, sessionId = null,
            messages = listOf(
                MatheuxMessage(id = "m1", role = "user", text = "استخرج API", createdAt = 1000L),
                MatheuxMessage(id = "m2", role = "tool", text = "نتيجة", evidenceIds = listOf("ev1"), createdAt = 2000L)
            )
        )
        val decoded = MatheuxConversationCodec.decode(MatheuxConversationCodec.encode(conversation))
        assertEquals(listOf("user", "tool"), decoded.messages.map { it.role })
        assertEquals(listOf(1000L, 2000L), decoded.messages.map { it.createdAt })
        assertEquals(listOf("ev1"), decoded.messages[1].evidenceIds)
    }
}
