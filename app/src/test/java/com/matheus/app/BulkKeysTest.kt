package com.matheus.app

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ProviderErrorKind
import com.matheus.app.ai.workshop.BulkExtractMode
import com.matheus.app.ai.workshop.BulkKeyDistribution
import com.matheus.app.ai.workshop.BulkKeyExtractor
import com.matheus.app.ai.workshop.BulkKeyIntake
import com.matheus.app.ai.workshop.SmartKeyIntake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * بند 6 (+ منطق بند 3): استخراج مفاتيح كثيرة من نص فوضوي، إزالة
 * مكرر، سقف، تنقية النص المعروض، تقرير لكل مفتاح بلا أي جزء منه،
 * ومعالجة تسلسلية بمثبّت وهمي. لا مفاتيح حقيقية ولا شبكة.
 */
class BulkKeysTest {

    private fun geminiKey(n: Int) = "AIzaSyFakeKeyNumber${n}AbCdEfGhIjKlMnOp"
    private fun groqKey(n: Int) = "gsk_fakeGroqKeyNumber${n}AbCdEfGhIjKl"

    @Test fun extractsMoreThanTenKeysFromMessyText() {
        val text = buildString {
            appendLine("حبيبي هذه مفاتيحي، رتبها أنت 😂")
            (1..6).forEach { appendLine(geminiKey(it)) }
            appendLine("وهذه Groq: ${(1..5).joinToString(", ") { groqKey(it) }}")
            appendLine("OPENAI_API_KEY=sk-proj-fakeOpenAiKey1234567890")
            appendLine("Bearer xai-fakeXaiKey1234567890abcd")
            appendLine("\"sk-ant-fakeAnthropicKey1234567890\"")
        }
        val extraction = BulkKeyExtractor.extract(text, BulkExtractMode.SETTINGS_FIELD)
        assertEquals(14, extraction.keys.size)
        assertTrue(extraction.keys.contains(geminiKey(1)))
        assertTrue(extraction.keys.contains(groqKey(5)))
        assertTrue(extraction.keys.any { it.startsWith("sk-proj-") })
        assertTrue(extraction.keys.any { it.startsWith("xai-") })
        assertTrue(extraction.keys.any { it.startsWith("sk-ant-") })
        assertEquals(0, extraction.overflowCount)
    }

    @Test fun deduplicatesAndCapsAtFifty() {
        val repeated = (1..3).joinToString("\n") { geminiKey(1) } +
            "\n" + geminiKey(2)
        val deduped = BulkKeyExtractor.extract(repeated, BulkExtractMode.SETTINGS_FIELD)
        assertEquals(2, deduped.keys.size)
        assertTrue(deduped.duplicateCount >= 2)

        val many = (1..60).joinToString("\n") { geminiKey(it) }
        val capped = BulkKeyExtractor.extract(many, BulkExtractMode.SETTINGS_FIELD)
        assertEquals(BulkKeyExtractor.MAX_KEYS, capped.keys.size)
        assertEquals(10, capped.overflowCount)
    }

    @Test fun chatModeIgnoresOrdinaryWordsButCatchesPrefixedKeys() {
        val chat = "مرحبا يا فريق، ناقشنا خطة العمل اليوم وسنبدأ غداً إن شاء الله"
        assertTrue(
            BulkKeyExtractor.extract(chat, BulkExtractMode.CHAT_MESSAGE).keys.isEmpty()
        )
        assertFalse(BulkKeyExtractor.looksLikeKeys(chat))
        val withKey = "هذا مفتاحي ${geminiKey(7)} استعملوه"
        assertEquals(
            listOf(geminiKey(7)),
            BulkKeyExtractor.extract(withKey, BulkExtractMode.CHAT_MESSAGE).keys
        )
        assertTrue(BulkKeyExtractor.looksLikeKeys(withKey))
    }

    @Test fun bareTokensOnlyInSettingsField() {
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        val hex64 = "a1b2c3d4".repeat(8)
        val text = "$uuid\n$hex64"
        assertEquals(
            2,
            BulkKeyExtractor.extract(text, BulkExtractMode.SETTINGS_FIELD).keys.size
        )
        assertTrue(
            BulkKeyExtractor.extract(text, BulkExtractMode.CHAT_MESSAGE).keys.isEmpty()
        )
    }

    @Test fun unsupportedPrefixesAreCountedNotInstalled() {
        val text = "hf_fakeHuggingFaceToken123456\nghp_fakeGithubToken1234567890\n${geminiKey(3)}"
        val extraction = BulkKeyExtractor.extract(text, BulkExtractMode.SETTINGS_FIELD)
        assertEquals(2, extraction.unsupportedCount)
        assertEquals(listOf(geminiKey(3)), extraction.keys)
    }

    @Test fun redactionLeavesNoPartOfAnyKey() {
        val key = geminiKey(9)
        val text = "مفتاحي $key وآخر ${groqKey(2)}، API_KEY=sk-proj-fakeOpenAiKey1234567890"
        val clean = BulkKeyExtractor.redact(text, listOf(key))
        assertFalse(clean.contains(key))
        assertFalse(clean.contains(key.takeLast(8)))
        assertFalse(clean.contains(groqKey(2)))
        assertFalse(clean.contains("sk-proj-fake"))
        assertTrue(clean.contains("[مفتاح محجوب]"))
        assertTrue(clean.contains("مفتاحي"))
    }

    @Test fun installAllReportsPerKeyWithoutKeyFragments() {
        val good = geminiKey(1)
        val bad = groqKey(1)
        val existing = geminiKey(2)
        val text = listOf(good, bad, existing, good).joinToString("\n")
        var pauses = 0
        val report = BulkKeyIntake.installExtracted(
            text = text,
            mode = BulkExtractMode.SETTINGS_FIELD,
            pauseMs = 10,
            sleeper = { pauses++ },
            installOne = { key ->
                if (key == good) SmartKeyIntake.Outcome(
                    ok = true, provider = AiProvider.GEMINI,
                    messageAr = "✓", savedKeyId = "pool-x"
                ) else SmartKeyIntake.Outcome(
                    ok = false, provider = AiProvider.GROQ,
                    messageAr = "مرفوض", errorKind = ProviderErrorKind.INVALID_KEY
                )
            },
            alreadySavedProvider = { key ->
                if (key == existing) AiProvider.GEMINI else null
            }
        )
        assertEquals(3, report.lines.size)
        assertEquals(2, report.successCount)
        assertTrue(report.duplicateCount >= 1)
        assertEquals(2, report.installedByProvider[AiProvider.GEMINI])
        // تسلسلي: مهلة بين كل مفتاحين متتاليين، لا إغراق متوازٍ.
        assertEquals(2, pauses)
        val rendered = report.reportAr()
        assertTrue(rendered.contains("Google Gemini"))
        assertTrue(rendered.contains("Groq"))
        assertTrue(rendered.contains("موجود أصلاً"))
        // لا أي جزء من أي مفتاح في التقرير أو النص المنقّى.
        listOf(good, bad, existing).forEach { key ->
            assertFalse(rendered.contains(key))
            assertFalse(rendered.contains(key.takeLast(8)))
            assertFalse(report.cleanText.contains(key))
        }
    }

    @Test fun distributionPreviewIsFair() {
        val agents = (1..11).map { "agent$it" }
        val counts = BulkKeyDistribution.roundRobin(22, agents)
        assertTrue(counts.values.all { it == 2 })
        val uneven = BulkKeyDistribution.roundRobin(13, agents)
        assertTrue(uneven.values.max() - uneven.values.min() <= 1)
        val owners = BulkKeyDistribution.ownerCounts(
            mapOf(AiProvider.GEMINI to 10, AiProvider.GROQ to 3)
        )
        assertEquals(10, owners["gemini"])
        assertEquals(3, owners["groq"])
        assertEquals(0, owners["openai"])
    }

    @Test fun smartDetectStillRecognizesProvidersForBulkReport() {
        // بند 3/6 يعتمدان تعرّف SmartKeyIntake القائم على المزوّد من الصيغة.
        assertEquals(
            AiProvider.GEMINI,
            SmartKeyIntake.detect(geminiKey(1)).first().provider
        )
        assertEquals(
            AiProvider.GROQ,
            SmartKeyIntake.detect(groqKey(1)).first().provider
        )
        assertEquals(
            AiProvider.ANTHROPIC,
            SmartKeyIntake.detect("sk-ant-fakeAnthropicKey123456").first().provider
        )
    }
}
