package com.matheus.app

import com.matheus.app.ui.AgentSpeaker
import com.matheus.app.ui.AppScreen
import com.matheus.app.ui.CatalogQuestionDetector
import com.matheus.app.ui.InternetScopeNeed
import com.matheus.app.ui.NotificationGate
import com.matheus.app.ui.TaskIntentDetector
import com.matheus.app.ui.WorkshopOrderDetector
import com.matheus.app.ui.runSecurityTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Second-batch UI logic: notification suppression, task pinning,
 *  catalogue questions, authorized scope, workshop orders, home tools. */
class UiLogicTest {

    @Test
    fun notificationsSuppressedOnlyInsideForegroundChat() {
        assertTrue(NotificationGate.shouldSuppress(AppScreen.MATHEUX, appInForeground = true))
        assertTrue(NotificationGate.shouldSuppress(AppScreen.WORKSHOP, appInForeground = true))
        // Same screens but app backgrounded: notifications must work.
        assertFalse(NotificationGate.shouldSuppress(AppScreen.MATHEUX, appInForeground = false))
        assertFalse(NotificationGate.shouldSuppress(AppScreen.WORKSHOP, appInForeground = false))
        // Other screens never suppress.
        for (screen in listOf(
            AppScreen.HOME, AppScreen.SETTINGS, AppScreen.APK,
            AppScreen.WEB_API, AppScreen.FRIDA
        )) {
            assertFalse(screen.name, NotificationGate.shouldSuppress(screen, appInForeground = true))
        }
    }

    @Test
    fun navigationMapsCatalogueToNewScreens() {
        assertEquals(AppScreen.WORKSHOP, AppScreen.fromCatalog("section.workshop", 4))
        assertEquals(AppScreen.FRIDA, AppScreen.fromCatalog("screen.frida", 3))
        assertEquals(AppScreen.APK, AppScreen.fromCatalog("screen.apk", 1))
        assertEquals(AppScreen.WEB_API, AppScreen.fromCatalog("screen.webapi", 2))
        assertEquals(AppScreen.SETTINGS, AppScreen.fromCatalog("route.provider.key", 5))
        assertEquals(AppScreen.MATHEUX, AppScreen.fromCatalog("tool.internet", 4))
        assertEquals(AppScreen.HOME, AppScreen.APK.bottomBarScreen)
        assertEquals(AppScreen.WORKSHOP, AppScreen.WORKSHOP.bottomBarScreen)
        assertTrue(AppScreen.FRIDA.isSubSection)
        assertFalse(AppScreen.MATHEUX.isSubSection)
    }

    @Test
    fun taskOrdersPinButDiscussionDoesNot() {
        // Parsed executable / internet orders pin.
        assertTrue(TaskIntentDetector.isTaskOrder("افحص التطبيق", hasExecutableCommand = true))
        assertTrue(TaskIntentDetector.isTaskOrder("ابحث في الإنترنت عن Frida", hasInternetIntent = true))
        assertTrue(TaskIntentDetector.isTaskOrder("مصرّح، نفّذ", confirmingAuthorization = true))
        // Imperative execution language pins even without a parsed command.
        assertTrue(TaskIntentDetector.isTaskOrder("نفّذ فحص الموقع الآن"))
        assertTrue(TaskIntentDetector.isTaskOrder("احقن دالة تسجيل الدخول"))
        // Natural discussion and questions do not pin.
        assertFalse(TaskIntentDetector.isTaskOrder("كيف أفحص موقعاً بأمان؟"))
        assertFalse(TaskIntentDetector.isTaskOrder("ما رأيك في Frida؟"))
        assertFalse(TaskIntentDetector.isTaskOrder("اشرح لي نتيجة الفحص"))
        assertFalse(TaskIntentDetector.isTaskOrder("مرحباً، كيف حالك اليوم"))
        // Clarification pending: nothing executing yet.
        assertFalse(
            TaskIntentDetector.isTaskOrder(
                "احقن التطبيق", hasExecutableCommand = true, needsClarification = true
            )
        )
    }

    @Test
    fun catalogQuestionsDetectedAndTrimmed() {
        assertTrue(CatalogQuestionDetector.isCatalogQuestion("أين أجد Frida في التطبيق؟"))
        assertTrue(CatalogQuestionDetector.isCatalogQuestion("كيف أضيف مفتاح مزود؟"))
        assertTrue(CatalogQuestionDetector.isCatalogQuestion("where is the workshop?"))
        assertFalse(CatalogQuestionDetector.isCatalogQuestion("افحص التطبيق"))
        assertFalse(CatalogQuestionDetector.isCatalogQuestion("ما هي ثغرة XSS؟"))
        assertEquals("Frida", CatalogQuestionDetector.query("أين أجد Frida في التطبيق؟"))
    }

    @Test
    fun activeProbingNeedsConfirmedHost() {
        assertEquals(
            "example.com",
            InternetScopeNeed.hostNeedingConfirmation("افحص نشط https://example.com من فضلك")
        )
        assertEquals(
            "api.example.com",
            InternetScopeNeed.hostNeedingConfirmation("أرسل طلب POST إلى https://api.example.com/login")
        )
        // Public reading/search needs no scope confirmation.
        assertNull(InternetScopeNeed.hostNeedingConfirmation("افتح https://example.com واقرأ الصفحة"))
        assertNull(InternetScopeNeed.hostNeedingConfirmation("ابحث في الإنترنت عن Frida"))
        assertTrue(InternetScopeNeed.isConfirmation("مصرّح، نفّذ"))
        assertTrue(InternetScopeNeed.isCancellation("إلغاء"))
        assertFalse(InternetScopeNeed.isConfirmation("إلغاء"))
    }

    @Test
    fun workshopExecutionOrderAndDictatedLines() {
        assertTrue(WorkshopOrderDetector.isExecutionOrder("نفّذ"))
        assertTrue(WorkshopOrderDetector.isExecutionOrder("نفذ الخطة"))
        assertFalse(WorkshopOrderDetector.isExecutionOrder("ناقشوا خطة الفحص"))
        assertEquals(
            listOf("افحص التطبيق", "استخرج API"),
            WorkshopOrderDetector.dictatedLines("نفّذ:\nافحص التطبيق\nاستخرج API")
        )
        assertTrue(WorkshopOrderDetector.dictatedLines("نفّذ").isEmpty())
    }

    @Test
    fun homeSecurityToolsRunRealFunctions() {
        val fingerprint = runSecurityTool("fingerprints", "matheus")
        assertTrue(fingerprint.contains("SHA-256"))

        val headers = runSecurityTool(
            "security-headers",
            "Strict-Transport-Security: max-age=31536000; includeSubDomains\n" +
                "Content-Security-Policy: default-src 'self'"
        )
        assertTrue(headers.contains("security-headers"))

        val manifest = runSecurityTool(
            "manifest-permissions",
            "android.permission.READ_SMS\nandroid.permission.INTERNET"
        )
        assertTrue(manifest.contains("READ_SMS"))

        // ELF64 little-endian header prefix as hex.
        val elfHex = "7f454c4602010100000000000000000002003e00" + "00".repeat(40)
        val elf = runSecurityTool("elf-abi", elfHex)
        assertTrue(elf.contains("elf-abi"))

        val dns = runSecurityTool("dns-records", "example.com. 300 IN A 93.184.216.34")
        assertTrue(dns.contains("dns-records"))
    }

    @Test
    fun speechCleaningStripsCodeAndLinks() {
        val clean = AgentSpeaker.cleanForSpeech(
            "النتيجة **مهمة** https://example.com/x\n```kotlin\nval x = 1\n```"
        )
        assertFalse(clean.contains("https://"))
        assertFalse(clean.contains("val x"))
        assertTrue(clean.contains("مهمة"))
    }
}
