package com.matheus.app

import com.matheus.app.ai.workshop.ClaimGuard
import com.matheus.app.ai.workshop.ExecutionIntent
import com.matheus.app.ai.workshop.RawCardSanitizer
import com.matheus.app.ai.workshop.RichCardType
import com.matheus.app.ai.workshop.StyleGuard
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopRoster
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Batch 13 items 5 (style), 7 (execute, don't discuss), 8 (no nonsense). */
class Batch13GuardsTest {

    private val rose = WorkshopAgents.all.first { it.isFemale }
    private val kratos = WorkshopAgents.all.first { !it.isFemale && !it.isLeader }

    // ---- Item 5: style, no gender self-labels ----

    @Test
    fun genderLabelsAreRemovedFromMessages() {
        val cleaned = StyleGuard.sanitize("روز (أنثى). 🌹 أعجبني الطرح", rose)
        assertFalse(cleaned.contains("أنثى"))
        assertTrue(cleaned.contains("روز"))
        assertFalse(StyleGuard.hasGenderLabel(cleaned))
        assertFalse(
            StyleGuard.sanitize("عشتار (أنثى). ✨ كلام", rose).contains("أنثى")
        )
        assertFalse(
            StyleGuard.sanitize("أنا ذكر وأعمل على المهمة", kratos).contains("أنا ذكر")
        )
    }

    @Test
    fun styleRulesDifferAndForbidGenderIntroduction() {
        val female = StyleGuard.promptRules(rose)
        val male = StyleGuard.promptRules(kratos)
        assertTrue(female.contains("أنثوي"))
        assertTrue(female.contains("اذكري اسمك فقط"))
        assertTrue(male.contains("رجالي"))
        assertTrue(male.contains("اذكر اسمك فقط"))
        // System prompts carry the rules too.
        assertTrue(rose.systemPrompt().contains("لا تعرّفي بنفسك كأنثى"))
        assertTrue(kratos.systemPrompt().contains("لا تعرّف بنفسك كذكر"))
    }

    @Test
    fun rosterNeverLabelsGender() {
        val roster = WorkshopRoster.prompt(WorkshopAgents.all)
        assertFalse(roster.contains("وكيلة"))
        assertFalse(roster.contains("أنثى"))
    }

    // ---- Item 8: raw card debris + invented evidence ----

    @Test
    fun looseCardSyntaxBecomesRealCardAndLeavesNoDebris() {
        val reply = """
            ماثيوكس 🎯 نبدأ التنفيذ النشط الآن.
            card```
            type: PROGRESS
            title: إطلاق واجهة آرام في الورشة
            body: بدء تنفيذ نشر واجهة آرام رسمياً
            url:
            options: ["تأكيد التنفيذ النهائي", "عرض مسار المشروع"]
            progress: 100
            action: START_PLAN_EXECUTION
            ```
        """.trimIndent()
        val result = RawCardSanitizer.sanitize(reply)
        assertNotNull(result.card)
        assertEquals(RichCardType.PROGRESS, result.card!!.type)
        assertEquals(100, result.card!!.progressPercent)
        assertEquals(2, result.card!!.options.size)
        assertFalse(result.text.contains("type:"))
        assertFalse(result.text.contains("START_PLAN_EXECUTION"))
        assertFalse(result.text.contains("card"))
        assertTrue(result.text.contains("نبدأ التنفيذ"))
    }

    @Test
    fun bareFieldBlockIsConvertedAndFakeUrlDropped() {
        val reply = "تمام.\ntype: REPORT\ntitle: تقرير\n" +
            "body: خلاصة\nurl: https://matheus.workshop/auth/scope-verify\n"
        val result = RawCardSanitizer.sanitize(reply)
        // REPORT with a fake url: card kept, url dropped, no debris.
        assertNotNull(result.card)
        assertNull(result.card!!.url)
        assertFalse(result.text.contains("matheus.workshop"))
    }

    @Test
    fun inventedMetricsWithoutToolEvidenceAreUnbacked() {
        val nonsense = "روز ونوح أكدا سلامة الأصول في " +
            "`projects/aram_landing/src/utils.ts` وخلوها من CSS Injection. " +
            "اختبارات التشخيص الحية أثبتت أن استهلاك المكدس يستقر تماماً " +
            "عند دمج التحليل الأحادي مع سقف العمق (Max Depth Guard) " +
            "وتستهلك 12% من دورات الذاكرة."
        assertTrue(ClaimGuard.isUnbacked(nonsense))
        // Same content with real tool evidence is backed.
        assertFalse(
            ClaimGuard.isUnbacked(
                nonsense + "\nالدليل: مخرجات الأداة exit code 0"
            )
        )
        // Plain plan/opinion without fabricated metrics passes.
        assertFalse(
            ClaimGuard.isUnbacked("أقترح بناء الصفحة بقسم تعريفي وزر تواصل، ثم نتحقق معاً.")
        )
    }

    // ---- Item 7: work orders execute, discussion only when asked ----

    @Test
    fun explicitWorkOrdersAreExecutionNotDiscussion() {
        assertTrue(ExecutionIntent.isWorkRequest("أنشئوا لي موقعاً شخصياً رائعاً"))
        assertTrue(ExecutionIntent.isWorkRequest("ابنِ تطبيق ملاحظات بسيط"))
        assertTrue(ExecutionIntent.isWorkRequest("build a website for me"))
        assertTrue(ExecutionIntent.isWorkRequest("أصلح خطأ تسجيل الدخول في المشروع"))
    }

    @Test
    fun questionsAndDiscussionAsksAreNotWorkOrders() {
        assertFalse(ExecutionIntent.isWorkRequest("ما رأيكم في تصميم موقع شخصي؟"))
        assertFalse(ExecutionIntent.isWorkRequest("ناقشوا فكرة إنشاء موقع"))
        assertFalse(ExecutionIntent.isWorkRequest("كيف يعمل Frida Gadget؟"))
        assertFalse(ExecutionIntent.isWorkRequest("مرحباً يا جماعة"))
    }

    @Test
    fun planLinesDemandRealFilesAndVerification() {
        val lines = ExecutionIntent.planLines("أنشئ موقعاً شخصياً")
        assertTrue(lines.size >= 3)
        assertTrue(lines.any { it.contains("ملفات") })
        assertTrue(lines.any { it.contains("تحقق") })
        assertTrue(lines.first().contains("أنشئ موقعاً شخصياً"))
    }
}
