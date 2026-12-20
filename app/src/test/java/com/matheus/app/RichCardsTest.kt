package com.matheus.app

import com.matheus.app.ai.workshop.InternalIdCleanup
import com.matheus.app.ai.workshop.MessageCleanup
import com.matheus.app.ai.workshop.RichCard
import com.matheus.app.ai.workshop.RichCardParser
import com.matheus.app.ai.workshop.RichCardRegistry
import com.matheus.app.ai.workshop.RichCardType
import com.matheus.app.ai.workshop.WorkshopAgents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RichCardsTest {

    @Test fun accountConnectCardParsesAndStripsBlock() {
        val reply = "جاهز يا آرام، سجّل من التبويبة التالية.\n" +
            "```card\n{\"type\":\"ACCOUNT_CONNECT\",\"title\":\"توصيل حساب GitHub\"," +
            "\"body\":\"سجّل بنفسك على الموقع الرسمي\",\"url\":\"https://github.com/login\"}\n```"
        val (text, card) = RichCardParser.parse(reply)
        assertEquals("جاهز يا آرام، سجّل من التبويبة التالية.", text)
        assertNotNull(card)
        assertEquals(RichCardType.ACCOUNT_CONNECT, card!!.type)
        assertEquals("https://github.com/login", card.url)
        // Browser/account cards without a real URL are rejected.
        val (_, bad) = RichCardParser.parse(
            "```card\n{\"type\":\"BROWSER\",\"title\":\"متصفح\"}\n```"
        )
        assertNull(bad)
        // Raw HTML / unknown types never render.
        val (_, html) = RichCardParser.parse(
            "```card\n{\"type\":\"HTML\",\"title\":\"x\",\"body\":\"<script>\"}\n```"
        )
        assertNull(html)
    }

    @Test fun oneActiveCardPerType() {
        val registry = RichCardRegistry()
        registry.offer(RichCard(RichCardType.PROGRESS, "تقدم ١", progressPercent = 10))
        val active = registry.offer(
            RichCard(RichCardType.PROGRESS, "تقدم ٢", progressPercent = 80)
        )
        assertEquals(1, active.size)
        assertEquals(80, active[RichCardType.PROGRESS]!!.progressPercent)
    }

    @Test fun internalIdsNeverLeakIntoDisplayedText() {
        val dirty = "راجع الرسالة @18f90b36-1234-4abc-9def-0123456789ab يا جوليان [agent:router]"
        val clean = MessageCleanup.clean(dirty)
        assertFalse(clean.contains("18f90b36"))
        assertFalse(clean.contains("[agent:"))
        assertTrue(clean.contains("جوليان"))
        assertEquals(
            "النتيجة جاهزة",
            InternalIdCleanup.clean("النتيجة جاهزة 550e8400-e29b-41d4-a716-446655440000")
        )
    }

    @Test fun promptTeachesOfficialLoginIsSafeNotRefused() {
        val prompt = WorkshopAgents.byHandle("router")!!.systemPrompt()
        assertTrue(prompt.contains("لا تعترض على ذلك بحجة الأمان"))
        assertTrue(prompt.contains("لا تطلبها في الشات"))
        assertTrue(prompt.contains("ACCOUNT_CONNECT"))
        assertTrue(prompt.contains("افهم قصد آرام"))
    }
}
