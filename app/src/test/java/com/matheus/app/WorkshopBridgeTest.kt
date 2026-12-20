package com.matheus.app

import com.matheus.app.ai.AssistantTextCleaner
import com.matheus.app.ai.workshop.BridgeRecord
import com.matheus.app.ai.workshop.WorkshopBridgeIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Item 10: solo-chat order → real workshop execution, never analysis. */
class WorkshopBridgeTest {

    @Test
    fun screenshotOrderIsDetectedAndTaskExtracted() {
        val task = WorkshopBridgeIntent.detect(
            "اذهب لورشة العمل الآن واطلب منهم توليد صورة رياضية"
        )
        assertNotNull(task)
        assertTrue(task!!.contains("توليد صورة رياضية"))
        assertFalse(task.contains("اذهب"))
    }

    @Test
    fun otherBridgePhrasingsWork() {
        assertNotNull(
            WorkshopBridgeIntent.detect("اطلب من الوكلاء في الورشة إنشاء موقع شخصي")
        )
        assertNotNull(
            WorkshopBridgeIntent.detect("في ورشة الوكلاء ابنوا لي لعبة بسيطة")
        )
        assertNotNull(
            WorkshopBridgeIntent.detect("go to the workshop and ask them to build a site")
        )
    }

    @Test
    fun questionsAboutWorkshopAreNotOrders() {
        assertNull(WorkshopBridgeIntent.detect("ما هي ورشة الوكلاء؟"))
        assertNull(WorkshopBridgeIntent.detect("كيف أفتح ورشة العمل؟"))
        assertNull(WorkshopBridgeIntent.detect("مرحباً ماثيوكس"))
    }

    @Test
    fun sameOrderSameKeyForDedupe() {
        val a = WorkshopBridgeIntent.taskKey("توليد صورة رياضية")
        val b = WorkshopBridgeIntent.taskKey("  توليد   صورة رياضية ")
        assertEquals(a, b)
        assertTrue(a != WorkshopBridgeIntent.taskKey("توليد صورة طبيعية"))
    }

    @Test
    fun bridgeRecordRoundTripsForReopenDedupe() {
        val record = BridgeRecord(
            key = "abc123", task = "توليد صورة رياضية", status = "done",
            resultAr = "✅ نُفّذ: 3/3 مهام نجحت", createdAtMs = 1000L,
            finishedAtMs = 2000L
        )
        val restored = BridgeRecord.fromJson(record.toJson())
        assertEquals(record, restored)
        assertNull(BridgeRecord.fromJson("not json"))
        assertNull(BridgeRecord.fromJson("{}"))
    }

    @Test
    fun internalTokensNeverReachAram() {
        val cleaned = AssistantTextCleaner.clean(
            "سأذهب إلى الورشة [section.workshop] الآن [route.authorized.scope]",
            isFirstAssistantMessage = false
        )
        assertFalse(cleaned.contains("section.workshop"))
        assertFalse(cleaned.contains("route."))
        assertTrue(cleaned.contains("الورشة"))
    }
}
