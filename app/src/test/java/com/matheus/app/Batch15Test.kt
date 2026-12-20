package com.matheus.app

import com.matheus.app.ai.workshop.BrowseIntent
import com.matheus.app.ai.workshop.ExecutionIntent
import com.matheus.app.ai.workshop.IntentRouter
import com.matheus.app.ai.workshop.MediaKind
import com.matheus.app.ai.workshop.MediaRequestDetector
import com.matheus.app.ai.workshop.OrderKind
import com.matheus.app.ai.workshop.PrivateOrder
import com.matheus.app.ai.workshop.PrivateOrderDetector
import com.matheus.app.ai.workshop.ResponderPicker
import com.matheus.app.ai.workshop.WorkshopAgents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Batch 15: Aram's live-phone feedback after batch 14. */
class Batch15Test {

    @Test fun ordinaryChatNeverBecomesProject() {
        assertEquals(OrderKind.CHAT, IntentRouter.classify("مرحباً يا جماعة"))
        assertEquals(OrderKind.CHAT, IntentRouter.classify("شلونكم اليوم؟"))
        // Substring traps: «حدثني»/«تطوير» contain work verbs.
        assertFalse(ExecutionIntent.isWorkRequest("حدثني عن تطوير الذكاء الاصطناعي"))
        assertEquals(
            OrderKind.QUESTION,
            IntentRouter.classify("حدثني عن تطوير الذكاء الاصطناعي")
        )
        assertFalse(ExecutionIntent.isWorkRequest("كيف أنشئ موقعاً؟"))
        assertEquals(OrderKind.QUESTION, IntentRouter.classify("ما هو Frida؟"))
    }

    @Test fun explicitWorkStillExecutes() {
        assertEquals(OrderKind.EXECUTE, IntentRouter.classify("قوموا بإنشاء موقع لي"))
        assertEquals(OrderKind.EXECUTE, IntentRouter.classify("أنشئوا لي موقعاً شخصياً"))
        assertEquals(OrderKind.EXECUTE, IntentRouter.classify("اتفقنا، الآن نفّذوا"))
        assertEquals(OrderKind.DISCUSS, IntentRouter.classify("ناقشوا فكرة تطبيق جديد"))
    }

    @Test fun generalChatLeaderAloneReplies() {
        val ready = WorkshopAgents.all.take(5)
        val chat = ResponderPicker.generalResponders(OrderKind.CHAT, ready)
        assertEquals(1, chat.size)
        assertTrue(chat[0].isLeader)
        val discuss = ResponderPicker.generalResponders(OrderKind.DISCUSS, ready)
        assertEquals(ready.size, discuss.size)
        assertTrue(ResponderPicker.limitsFor(OrderKind.CHAT, 1).maxMessages <= 2)
    }

    @Test fun privateSayInGroupDetected() {
        val order = PrivateOrderDetector.detect(
            "اذهب للمجموعة وقل أنا جاهز للعمل الآن",
            WorkshopAgents.all, "gemini"
        )
        assertTrue(order is PrivateOrder.SayInGroup)
        assertEquals("أنا جاهز للعمل الآن", (order as PrivateOrder.SayInGroup).text)
    }

    @Test fun privateAskAgentToMessageUserDetected() {
        val rose = WorkshopAgents.all.first { it.arabicName == "روز" }
        val order = PrivateOrderDetector.detect(
            "اطلب من روز تراسلني على انفراد",
            WorkshopAgents.all, "gemini"
        )
        assertTrue(order is PrivateOrder.AskAgentToMessageUser)
        assertEquals(rose.id, (order as PrivateOrder.AskAgentToMessageUser).agent.id)
        // Self is never the target.
        val self = PrivateOrderDetector.detect(
            "اطلب من روز تراسلني", WorkshopAgents.all, rose.id
        )
        assertFalse(self is PrivateOrder.AskAgentToMessageUser)
    }

    @Test fun mediaRequestsDetected() {
        assertTrue(MediaKind.IMAGE in MediaRequestDetector.detect("أنشئ لي صورة غراب"))
        assertTrue(MediaKind.MODEL_3D in MediaRequestDetector.detect("اصنع مجسم 3d لمدينة"))
        assertTrue(MediaKind.VOICE in MediaRequestDetector.detect("أرسل بصمة صوتية"))
        assertTrue(MediaRequestDetector.detect("ما رأيك في الصورة؟").isEmpty())
    }

    @Test fun browseIntentAndQuery() {
        assertTrue(BrowseIntent.needsBrowsing("ابحث في الإنترنت عن أخبار اليوم"))
        assertTrue(BrowseIntent.needsBrowsing("افتح https://example.com واخبرني"))
        assertEquals("https://example.com", BrowseIntent.firstUrl("افتح https://example.com الآن"))
        assertFalse(BrowseIntent.needsBrowsing("مرحباً كيف حالك"))
        assertTrue(BrowseIntent.queryFor("ابحث في الإنترنت عن أخبار العراق").contains("العراق"))
    }

    @Test fun planLinesDemandQualityAndHonesty() {
        val joined = ExecutionIntent.planLines("أنشئ موقعاً").joinToString("\n")
        assertTrue(joined.contains("تحقق"))
        assertTrue(joined.contains("راجع"))
        assertTrue(joined.contains("لا تسلّم ناقصاً"))
    }
}
