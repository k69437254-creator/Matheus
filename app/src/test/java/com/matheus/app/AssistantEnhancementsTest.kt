package com.matheus.app

import com.matheus.app.ai.AgentIntentPlanner
import com.matheus.app.ai.AssistantTextCleaner
import com.matheus.app.ai.AttachmentContext
import com.matheus.app.ai.AttachmentInfo
import com.matheus.app.ai.DeveloperIdentity
import com.matheus.app.ai.IntentStage
import com.matheus.app.ai.LongMemory
import com.matheus.app.ai.MemoryFact
import com.matheus.app.ai.ReactionEngine
import com.matheus.app.ai.UserMemoryExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantEnhancementsTest {

    // -- AssistantTextCleaner ------------------------------------------------

    private val templatedIntro =
        "أهلاً بك مجدداً. بصفتي Matheux داخل منصة Matheus، سأساعدك اليوم في " +
            "حقن التطبيق... بناءً على الأدلة المتاحة فقط في الجلسة، ودون اختراع " +
            "أي أسماء Classes أو Methods أو نتائج تنفيذ."

    @Test fun cleanerRemovesRepeatedArabicIntroAndKeepsContent() {
        val reply = templatedIntro + " وجدت أن الدالة login موجودة في الأدلة."
        assertEquals(
            "وجدت أن الدالة login موجودة في الأدلة.",
            AssistantTextCleaner.clean(reply, isFirstAssistantMessage = false),
        )
    }

    @Test fun cleanerKeepsIntroOnFirstMessage() {
        val cleaned = AssistantTextCleaner.clean(
            templatedIntro + " هذه أول رسالة.",
            isFirstAssistantMessage = true,
        )
        assertTrue(cleaned.startsWith("أهلاً بك مجدداً."))
        assertTrue(cleaned.contains("بصفتي Matheux"))
        assertTrue(cleaned.endsWith("هذه أول رسالة."))
    }

    @Test fun cleanerRemovesTemplatedHeadingAlways() {
        val body = "النتيجة: التطبيق يستخدم HTTPS."
        assertEquals(
            body,
            AssistantTextCleaner.clean(
                "تحليل الطلب والأدلة المتوفرة\n$body",
                isFirstAssistantMessage = true,
            ),
        )
        assertEquals(
            body,
            AssistantTextCleaner.clean(
                "تحليل الطلب والأدلة المتوفرة\n$body",
                isFirstAssistantMessage = false,
            ),
        )
        assertEquals(
            "وجدت ثلاث نقاط نهاية.",
            AssistantTextCleaner.clean(
                "**تحليل الطلب والأدلة المتوفرة:** وجدت ثلاث نقاط نهاية.",
                isFirstAssistantMessage = false,
            ),
        )
        // عنوان مكرر مرتين في المقدمة
        assertEquals(
            body,
            AssistantTextCleaner.clean(
                "تحليل الطلب والأدلة المتوفرة\nتحليل الطلب والأدلة المتوفرة\n$body",
                isFirstAssistantMessage = false,
            ),
        )
    }

    @Test fun cleanerKeepsHeadingInsideSentenceAndMidText() {
        val sentence =
            "تحليل الطلب والأدلة المتوفرة يشير إلى أن التطبيق يستخدم HTTPS."
        assertEquals(
            sentence,
            AssistantTextCleaner.clean(sentence, isFirstAssistantMessage = false),
        )
        val midText = "النتيجة أولاً.\nتحليل الطلب والأدلة المتوفرة\nتفاصيل لاحقة."
        assertEquals(
            midText,
            AssistantTextCleaner.clean(midText, isFirstAssistantMessage = false),
        )
    }

    @Test fun cleanerRemovesEnglishIntro() {
        val reply = "Welcome back. As Matheux within the Matheus platform, " +
            "I will help you today with the scan... Based only on the evidence " +
            "available in this session, without inventing any class or method " +
            "names or execution results. The scan found three endpoints."
        assertEquals(
            "The scan found three endpoints.",
            AssistantTextCleaner.clean(reply, isFirstAssistantMessage = false),
        )
    }

    @Test fun cleanerKeepsContentAfterGreetingInSameSentence() {
        assertEquals(
            "النتيجة هي نجاح الفحص.",
            AssistantTextCleaner.clean(
                "أهلاً بك مجدداً، النتيجة هي نجاح الفحص.",
                isFirstAssistantMessage = false,
            ),
        )
    }

    @Test fun cleanerNeverTruncatesLongContent() {
        val content = (1..500).joinToString(" ") { "سطر$it" }
        val cleaned = AssistantTextCleaner.clean(
            "$templatedIntro $content",
            isFirstAssistantMessage = false,
        )
        assertEquals(content, cleaned)
        assertEquals(content.length, cleaned.length)
    }

    @Test fun cleanerReturnsOriginalWhenReplyIsOnlyIntro() {
        assertEquals(
            "أهلاً بك مجدداً.",
            AssistantTextCleaner.clean(
                "أهلاً بك مجدداً.",
                isFirstAssistantMessage = false,
            ),
        )
        assertEquals(
            "",
            AssistantTextCleaner.clean("  ", isFirstAssistantMessage = false),
        )
    }

    @Test fun cleanerLeavesPlainContentUnchanged() {
        val reply = "الدالة onCreate تُستدعى عند بدء الشاشة."
        assertEquals(
            reply,
            AssistantTextCleaner.clean(reply, isFirstAssistantMessage = false),
        )
        assertEquals(
            reply,
            AssistantTextCleaner.clean(reply, isFirstAssistantMessage = true),
        )
    }

    // -- DeveloperIdentity ----------------------------------------------------

    @Test fun developerAnswerIsExact() {
        assertEquals("Aram Aoyal", DeveloperIdentity.answer())
        assertEquals("Aram Aoyal", DeveloperIdentity.DEVELOPER_NAME)
    }

    @Test fun developerQuestionArabicForms() {
        val questions = listOf(
            "من طورك؟", "من طوّرك؟", "من صنعك؟", "من برمجك؟", "من أنشأك؟",
            "من صممك؟", "من مالكك؟", "من المطور؟", "من هو المطور؟",
            "من مطورك؟", "من الذي طورك؟", "من قام بتطويرك؟",
            "ما اسم مطورك؟", "من مطور هذا التطبيق؟", "من مطور Matheux؟",
            "مطورك من؟",
        )
        for (question in questions) {
            assertTrue(question, DeveloperIdentity.isDeveloperQuestion(question))
        }
    }

    @Test fun developerQuestionEnglishForms() {
        val questions = listOf(
            "who developed you?", "who created you?", "who made you?",
            "who built you?", "who designed you?", "who owns you?",
            "who is your developer?", "who is your creator?",
            "what is your developer's name?", "who developed Matheux?",
            "tell me your developer",
        )
        for (question in questions) {
            assertTrue(question, DeveloperIdentity.isDeveloperQuestion(question))
        }
    }

    @Test fun developerQuestionRejectsOtherProductsAndTopics() {
        val questions = listOf(
            "من طور نظام أندرويد؟", "من مطور واتساب؟", "كيف أطور تطبيقاً؟",
            "ما هو التطوير؟", "من صنع هذا الهاتف؟",
            "who developed Android?", "who is the developer of WhatsApp?",
            "who made this phone?", "",
        )
        for (question in questions) {
            assertFalse(question, DeveloperIdentity.isDeveloperQuestion(question))
        }
    }

    // -- ReactionEngine --------------------------------------------------------

    @Test fun reactionExplicitRequestHasPriority() {
        assertEquals("🔥", ReactionEngine.choose("أي شيء", false, "🔥"))
        assertEquals("❤️", ReactionEngine.choose("أي شيء", false, "قلب"))
        assertEquals("❤️", ReactionEngine.choose("أي شيء", false, "❤"))
        assertEquals("❤️", ReactionEngine.choose("ضع قلب", assistantUnderstood = false))
        assertEquals("😂", ReactionEngine.choose("حط ضحك", assistantUnderstood = false))
        assertEquals("🔥", ReactionEngine.choose("تفاعل بـ 🔥", assistantUnderstood = true))
        assertEquals(
            "❤️",
            ReactionEngine.choose("react with a heart", assistantUnderstood = true),
        )
        assertEquals("✅", ReactionEngine.choose("put ✅", assistantUnderstood = true))
        // طلب صريح يتغلب على سياق خطأ
        assertEquals(
            "❤️",
            ReactionEngine.choose("ضع قلب رغم الخطأ", assistantUnderstood = true),
        )
    }

    @Test fun reactionNullWhenNotUnderstoodOrEmpty() {
        assertNull(ReactionEngine.choose("كلام غير مفهوم xyz", assistantUnderstood = false))
        assertNull(ReactionEngine.choose("", assistantUnderstood = true))
        assertNull(ReactionEngine.choose("   ", assistantUnderstood = true))
    }

    @Test fun reactionCategories() {
        assertEquals("⚠️", ReactionEngine.choose("ظهر خطأ أثناء التشغيل", true))
        assertEquals("⚠️", ReactionEngine.choose("the build failed", true))
        assertEquals("✅", ReactionEngine.choose("نجح الحقن أخيراً", true))
        assertEquals("✅", ReactionEngine.choose("تم", true))
        assertEquals("✅", ReactionEngine.choose("it works now", true))
        assertEquals(
            "🪝",
            ReactionEngine.choose("أريد حقن التطبيق باستخدام Frida", true),
        )
        assertEquals("🪝", ReactionEngine.choose("كيف أستخدم hook؟", true))
        assertEquals("🐛", ReactionEngine.choose("وجدت bug في الكود", true))
        assertEquals("🐛", ReactionEngine.choose("وجدت ثغرة في التطبيق", true))
        assertEquals("🔍", ReactionEngine.choose("ابحث عن صورة قطة", true))
        assertEquals("🔍", ReactionEngine.choose("search for the settings page", true))
        assertEquals("❤️", ReactionEngine.choose("شكراً جزيلاً", true))
        assertEquals("❤️", ReactionEngine.choose("thank you so much", true))
        assertEquals("😂", ReactionEngine.choose("هههه هذا مضحك", true))
        assertEquals("😂", ReactionEngine.choose("that was funny lol", true))
    }

    @Test fun reactionGeneralUnderstanding() {
        assertEquals("👀", ReactionEngine.choose("ما رأيك في هذا التصميم؟", true))
        assertEquals("👍", ReactionEngine.choose("حسناً سأجرب ذلك الآن", true))
        // «ضع الكود» ليست طلب إيموجي
        assertEquals("👍", ReactionEngine.choose("ضع الكود في ملف", true))
    }

    // -- AgentIntentPlanner ----------------------------------------------------

    @Test fun plannerInjectionWithoutGoalAsksClarification() {
        val state = AgentIntentPlanner.plan(
            "احقن تطبيق واتساب",
            knownApps = listOf("واتساب", "خرائط"),
        )
        assertEquals(IntentStage.NEEDS_CLARIFICATION, state.stage)
        assertEquals("واتساب", state.targetApp)
        assertNull(state.goal)
        assertTrue(state.needsClarification)
        assertTrue(
            state.clarificationQuestion!!
                .startsWith("ما الذي تريده بالضبط من حقن واتساب؟"),
        )
        assertTrue(state.requiresAuthorization)
        assertTrue(state.steps.isEmpty())
    }

    @Test fun plannerInjectionMentionedAppNotInScanList() {
        val state = AgentIntentPlanner.plan("أريد حقن تطبيق تيليغرام")
        assertEquals(IntentStage.NEEDS_CLARIFICATION, state.stage)
        assertEquals("تيليغرام", state.targetApp)
        assertTrue(
            state.clarificationQuestion!!
                .startsWith("ما الذي تريده بالضبط من حقن تيليغرام؟"),
        )
    }

    @Test fun plannerInjectionGenericAppFromScanList() {
        val single = AgentIntentPlanner.plan(
            "احقن التطبيق الذي في قائمة الفحص",
            knownApps = listOf("واتساب"),
        )
        assertEquals("واتساب", single.targetApp)
        assertNull(single.goal)
        assertTrue(single.needsClarification)

        val multiple = AgentIntentPlanner.plan(
            "احقن التطبيق",
            knownApps = listOf("واتساب", "خرائط"),
        )
        assertNull(multiple.targetApp)
        assertTrue(multiple.needsClarification)
        assertTrue(multiple.clarificationQuestion!!.contains("واتساب"))
        assertTrue(multiple.clarificationQuestion!!.contains("خرائط"))

        // اسم التطبيق وحزمته في القائمة تطبيق واحد لا اثنان
        val nameAndPackage = AgentIntentPlanner.plan(
            "احقن التطبيق",
            knownApps = listOf("واتساب", "com.whatsapp"),
        )
        assertEquals("واتساب", nameAndPackage.targetApp)
        assertTrue(nameAndPackage.needsClarification)

        // «احقن هذا المكان» داخل سياق التطبيق المفحوص
        val injectPlace = AgentIntentPlanner.plan(
            "احقن هذا المكان",
            knownApps = listOf("واتساب", "com.whatsapp"),
        )
        assertEquals("واتساب", injectPlace.targetApp)
        assertEquals("حقن الموقع", injectPlace.goal)
        assertEquals(
            IntentStage.READY_FOR_AUTHORIZATION,
            injectPlace.stage,
        )
    }

    @Test fun plannerInjectionWithGoalReadyForAuthorization() {
        val state = AgentIntentPlanner.plan(
            "احقن تطبيق واتساب لمراقبة الشبكة",
            knownApps = listOf("واتساب"),
        )
        assertEquals(IntentStage.READY_FOR_AUTHORIZATION, state.stage)
        assertEquals("واتساب", state.targetApp)
        assertEquals("تتبع الشبكة", state.goal)
        assertFalse(state.needsClarification)
        assertNull(state.clarificationQuestion)
        assertTrue(state.requiresAuthorization)
        assertEquals(6, state.steps.size)
        assertTrue(state.steps[0].contains("تأكيد التصريح"))
        assertTrue(state.steps.any { it.contains("فحص الأدلة") })
        assertTrue(state.steps.any { it.contains("توليد الـ hook") })
        assertTrue(state.steps.any { it.contains("التحقق من الأحداث") })
    }

    @Test fun plannerGoalAnswerAfterClarification() {
        val known = listOf("واتساب")
        val waiting = AgentIntentPlanner.plan("احقن تطبيق واتساب", known)
        val answers = mapOf(
            "أريد مراقبة الشبكة" to "تتبع الشبكة",
            "الدوال" to "مراقبة الدوال",
            "الشبكة" to "تتبع الشبكة",
            "التشفير" to "فحص التشفير",
            "تسجيل الدخول ضمن اختبار مصرح" to "تتبع تسجيل الدخول",
            "مراقبة" to "مراقبة سلوك التطبيق",
        )
        for ((answer, expectedGoal) in answers) {
            val state = AgentIntentPlanner.plan(answer, known, waiting)
            assertEquals(answer, IntentStage.READY_FOR_AUTHORIZATION, state.stage)
            assertEquals(answer, "واتساب", state.targetApp)
            assertEquals(answer, expectedGoal, state.goal)
            assertTrue(answer, state.requiresAuthorization)
            assertTrue(answer, state.steps.isNotEmpty())
        }
    }

    @Test fun plannerVagueAnswerKeepsClarification() {
        val known = listOf("واتساب")
        val waiting = AgentIntentPlanner.plan("احقن تطبيق واتساب", known)
        val state = AgentIntentPlanner.plan("لا أعرف", known, waiting)
        assertEquals(IntentStage.NEEDS_CLARIFICATION, state.stage)
        assertEquals("واتساب", state.targetApp)
        assertTrue(state.needsClarification)
        assertEquals(waiting.clarificationQuestion, state.clarificationQuestion)
    }

    @Test fun plannerNewIntentOverridesWaitingClarification() {
        val known = listOf("واتساب", "خرائط")
        val waiting = AgentIntentPlanner.plan("احقن تطبيق واتساب", known)
        val state = AgentIntentPlanner.plan(
            "ترجم تطبيق خرائط إلى الإنجليزية",
            known,
            waiting,
        )
        assertEquals(IntentStage.READY, state.stage)
        assertEquals("خرائط", state.targetApp)
        assertEquals("ترجمة التطبيق إلى الإنجليزية", state.goal)
    }

    @Test fun plannerInjectionGoalWithoutAppThenAppAnswer() {
        val waiting = AgentIntentPlanner.plan("احقن لمراقبة الشبكة")
        assertEquals(IntentStage.NEEDS_CLARIFICATION, waiting.stage)
        assertNull(waiting.targetApp)
        assertEquals("تتبع الشبكة", waiting.goal)

        val state = AgentIntentPlanner.plan("واتساب", listOf("واتساب"), waiting)
        assertEquals(IntentStage.READY_FOR_AUTHORIZATION, state.stage)
        assertEquals("واتساب", state.targetApp)
        assertEquals("تتبع الشبكة", state.goal)
    }

    @Test fun plannerLocationInjection() {
        val withApp = AgentIntentPlanner.plan(
            "احقن موقعاً وهمياً في تطبيق خرائط",
            knownApps = listOf("خرائط"),
        )
        assertEquals(IntentStage.READY_FOR_AUTHORIZATION, withApp.stage)
        assertEquals("خرائط", withApp.targetApp)
        assertEquals("حقن الموقع", withApp.goal)
        assertTrue(withApp.requiresAuthorization)

        val withoutApp = AgentIntentPlanner.plan("أريد حقن مكان")
        assertEquals(IntentStage.NEEDS_CLARIFICATION, withoutApp.stage)
        assertEquals("حقن الموقع", withoutApp.goal)
        assertTrue(withoutApp.clarificationQuestion!!.contains("في أي تطبيق"))
    }

    @Test fun plannerImageAndPlaceSearch() {
        val image = AgentIntentPlanner.plan("ابحث عن صورة برج إيفل")
        assertEquals(IntentStage.READY, image.stage)
        assertEquals("بحث صورة", image.goal)
        assertTrue(image.steps.isNotEmpty())

        val place = AgentIntentPlanner.plan("أين يقع برج إيفل؟")
        assertEquals(IntentStage.READY, place.stage)
        assertEquals("بحث مكان", place.goal)

        val noSubject = AgentIntentPlanner.plan("ابحث عن صورة")
        assertEquals(IntentStage.NEEDS_CLARIFICATION, noSubject.stage)
        assertTrue(noSubject.needsClarification)
    }

    @Test fun plannerAppTranslation() {
        val state = AgentIntentPlanner.plan(
            "ترجم تطبيق خرائط إلى الإنجليزية",
            knownApps = listOf("خرائط"),
        )
        assertEquals(IntentStage.READY, state.stage)
        assertEquals("خرائط", state.targetApp)
        assertEquals("ترجمة التطبيق إلى الإنجليزية", state.goal)
        assertTrue(state.steps.any { it.contains("استخراج موارد النصوص") })

        val noApp = AgentIntentPlanner.plan("ترجم التطبيق إلى العربية")
        assertEquals(IntentStage.NEEDS_CLARIFICATION, noApp.stage)
        assertEquals("ترجمة التطبيق إلى العربية", noApp.goal)
        assertTrue(noApp.needsClarification)

        // ترجمة جملة ليست ترجمة تطبيق
        val sentence = AgentIntentPlanner.plan("ترجم هذه الجملة إلى الإنجليزية")
        assertEquals(IntentStage.IDLE, sentence.stage)
    }

    @Test fun plannerWebsiteCheck() {
        val state = AgentIntentPlanner.plan("افحص موقع https://example.com/path")
        assertEquals(IntentStage.READY, state.stage)
        assertTrue(state.goal!!.contains("example.com"))
        assertTrue(state.steps.any { it.contains("HTTPS") })

        val waiting = AgentIntentPlanner.plan("افحص موقع")
        assertEquals(IntentStage.NEEDS_CLARIFICATION, waiting.stage)
        assertEquals("فحص موقع", waiting.goal)

        val answered = AgentIntentPlanner.plan(
            "https://example.com",
            previous = waiting,
        )
        assertEquals(IntentStage.READY, answered.stage)
        assertTrue(answered.goal!!.contains("example.com"))
    }

    @Test fun plannerSecurityToolsAndUnknown() {
        val tools = AgentIntentPlanner.plan("ما هي أدوات الأمن المتاحة؟")
        assertEquals(IntentStage.READY, tools.stage)
        assertEquals("استعراض أدوات الأمن", tools.goal)
        assertTrue(tools.steps.isNotEmpty())

        val unknown = AgentIntentPlanner.plan("ما هو Frida؟")
        assertEquals(IntentStage.IDLE, unknown.stage)
        assertFalse(unknown.needsClarification)

        val blank = AgentIntentPlanner.plan("")
        assertEquals(IntentStage.NEEDS_CLARIFICATION, blank.stage)
    }

    // -- LongMemory / UserMemoryExtractor --------------------------------------

    @Test fun memoryExtractsArabicExplicitFacts() {
        val facts = UserMemoryExtractor.extract(
            "اسمي آرام. أفضل الردود القصيرة. لغتي العربية. " +
                "أعمل على مشروع Matheus. لا أريد ردوداً طويلة.",
            now = 1234L,
        )
        val byKind = facts.associateBy { it.kind }
        assertEquals("آرام", byKind[MemoryFact.KIND_NAME]?.value)
        assertEquals("الردود القصيرة", byKind[MemoryFact.KIND_PREFERENCE]?.value)
        assertEquals("العربية", byKind[MemoryFact.KIND_LANGUAGE]?.value)
        assertEquals("مشروع Matheus", byKind[MemoryFact.KIND_PROJECT]?.value)
        assertEquals("ردوداً طويلة", byKind[MemoryFact.KIND_AVOID]?.value)
        assertTrue(facts.all { it.updatedAt == 1234L })
    }

    @Test fun memoryExtractsEnglishExplicitFacts() {
        val facts = UserMemoryExtractor.extract(
            "My name is Aram. I prefer short answers. I speak Arabic. " +
                "I'm working on Matheus. I don't want long replies.",
            now = 99L,
        )
        val byKind = facts.associateBy { it.kind }
        assertEquals("Aram", byKind[MemoryFact.KIND_NAME]?.value)
        assertEquals("short answers", byKind[MemoryFact.KIND_PREFERENCE]?.value)
        assertEquals("Arabic", byKind[MemoryFact.KIND_LANGUAGE]?.value)
        assertEquals("Matheus", byKind[MemoryFact.KIND_PROJECT]?.value)
        assertEquals("long replies", byKind[MemoryFact.KIND_AVOID]?.value)
    }

    @Test fun memoryDislikeIsNotPreference() {
        val facts = UserMemoryExtractor.extract("لا أحب الردود الطويلة", now = 1L)
        assertEquals(1, facts.size)
        assertEquals(MemoryFact.KIND_DISLIKE, facts[0].kind)
        assertEquals("الردود الطويلة", facts[0].value)
    }

    @Test fun memoryAdjacentFactsInOneClause() {
        val facts = UserMemoryExtractor.extract(
            "اسمي آرام وأفضل الردود القصيرة",
            now = 1L,
        )
        val byKind = facts.associateBy { it.kind }
        assertEquals(2, facts.size)
        assertEquals("آرام", byKind[MemoryFact.KIND_NAME]?.value)
        assertEquals("الردود القصيرة", byKind[MemoryFact.KIND_PREFERENCE]?.value)
    }

    @Test fun memoryNeverExtractsSecrets() {
        assertTrue(
            UserMemoryExtractor.extract(
                "كلمة المرور هي hunter2 وأفضل الردود القصيرة",
                now = 1L,
            ).isEmpty(),
        )
        assertTrue(
            UserMemoryExtractor.extract(
                "my api key is sk-1234567890abcdef",
                now = 1L,
            ).isEmpty(),
        )
        assertTrue(
            UserMemoryExtractor.extract(
                "أفضل أن يكون token هو abcdefghijklmnopqrstuvwxyz123456",
                now = 1L,
            ).isEmpty(),
        )
        // قيمة تبدو رمزاً سرياً طويلاً حتى دون ذكر كلمة سر
        assertTrue(
            UserMemoryExtractor.extract(
                "أحب abcdefghijklmnopqrstuvwxyz123456",
                now = 1L,
            ).isEmpty(),
        )
        // سر في جملة مستقلة لا يمنع حقيقة آمنة في جملة أخرى
        val facts = UserMemoryExtractor.extract(
            "اسمي آرام. كلمة المرور هي hunter2.",
            now = 1L,
        )
        assertEquals(1, facts.size)
        assertEquals(MemoryFact.KIND_NAME, facts[0].kind)
        assertFalse(facts.any { it.value.contains("hunter2") })
    }

    @Test fun memoryQuestionsAreNotFacts() {
        assertTrue(UserMemoryExtractor.extract("هل أحب القهوة؟", now = 1L).isEmpty())
        assertTrue(UserMemoryExtractor.extract("ما اسمي؟", now = 1L).isEmpty())
        assertTrue(UserMemoryExtractor.extract("", now = 1L).isEmpty())
        assertTrue(
            UserMemoryExtractor.extract("الطقس جميل اليوم", now = 1L).isEmpty(),
        )
    }

    private fun sampleFacts(): List<MemoryFact> = listOf(
        MemoryFact(MemoryFact.KIND_NAME, "آرام", updatedAt = 1L),
        MemoryFact(MemoryFact.KIND_PREFERENCE, "ردود قصيرة", updatedAt = 2L),
        MemoryFact(MemoryFact.KIND_PROJECT, "Matheus", updatedAt = 3L),
        MemoryFact(MemoryFact.KIND_LANGUAGE, "العربية", updatedAt = 4L),
    )

    @Test fun memoryRelevantRanksByWordsAndKind() {
        val facts = sampleFacts()
        assertEquals(
            MemoryFact.KIND_LANGUAGE,
            LongMemory.relevant(facts, "ما لغتي؟").firstOrNull()?.kind,
        )
        assertEquals(
            MemoryFact.KIND_PREFERENCE,
            LongMemory.relevant(facts, "أفضل الردود").firstOrNull()?.kind,
        )
        assertEquals(
            MemoryFact.KIND_PROJECT,
            LongMemory.relevant(facts, "مشروع Matheus").firstOrNull()?.kind,
        )
        // استعلام فارغ: الأحدث أولاً
        val recent = LongMemory.relevant(facts, "", limit = 2)
        assertEquals(
            listOf(MemoryFact.KIND_LANGUAGE, MemoryFact.KIND_PROJECT),
            recent.map { it.kind },
        )
        // لا تطابق: تبقى الحقائق مرتبة بالأحدث (تفضيلات عامة للسياق)
        assertEquals(
            MemoryFact.KIND_LANGUAGE,
            LongMemory.relevant(facts, "طقس اليوم").firstOrNull()?.kind,
        )
        assertTrue(LongMemory.relevant(facts, "لغتي", limit = 0).isEmpty())
        // نفس الواجهة متاحة على المستخرج نفسه
        assertEquals(
            LongMemory.relevant(facts, "ما لغتي؟", limit = 2),
            UserMemoryExtractor.relevant(facts, "ما لغتي؟", limit = 2),
        )
        assertEquals(
            LongMemory.summary(facts),
            UserMemoryExtractor.summary(facts),
        )
    }

    @Test fun memorySummaryIsCompactAndDeduplicated() {
        val facts = sampleFacts() + MemoryFact(
            MemoryFact.KIND_NAME,
            "آرام",
            updatedAt = 0L,
        )
        assertEquals(
            "language=العربية; project=Matheus; " +
                "preference=ردود قصيرة; name=آرام",
            LongMemory.summary(facts),
        )
        assertEquals("", LongMemory.summary(emptyList()))
    }

    // -- AttachmentContext ------------------------------------------------------

    @Test fun attachmentKeywordsRankByFrequency() {
        val keywords = AttachmentContext.keywordsFrom(
            "Frida Frida Frida hook hook MainActivity في من على التطبيق التطبيق",
        )
        assertEquals(
            listOf("Frida", "hook", "التطبيق", "MainActivity"),
            keywords,
        )
        assertEquals(2, AttachmentContext.keywordsFrom("alpha beta gamma", 2).size)
        assertTrue(AttachmentContext.keywordsFrom("").isEmpty())
        assertTrue(AttachmentContext.keywordsFrom("alpha beta", 0).isEmpty())
    }

    @Test fun attachmentRenderIsCompleteWithoutTruncation() {
        val longText = (1..200).joinToString("\n") { "سطر رقم $it من النص المستخرج" }
        val rendered = AttachmentContext.renderForAssistant(
            AttachmentInfo(
                name = "screenshot.png",
                mime = "image/png",
                size = 12345L,
                sha256 = "abc123",
                extractedText = longText,
                keywords = listOf("Frida", "hook"),
            ),
        )
        assertTrue(rendered.contains("screenshot.png"))
        assertTrue(rendered.contains("image/png"))
        assertTrue(rendered.contains("12345"))
        assertTrue(rendered.contains("abc123"))
        assertTrue(rendered.contains("Frida"))
        assertTrue(rendered.contains(longText))
    }

    @Test fun attachmentRenderComputesKeywordsAndHandlesMissingFields() {
        val rendered = AttachmentContext.renderForAssistant(
            AttachmentInfo(
                name = "notes.txt",
                extractedText = "Frida hook Frida",
            ),
        )
        assertTrue(rendered.contains("غير معروف"))
        assertTrue(rendered.contains("غير متاح"))
        assertTrue(rendered.contains("Frida"))
        assertTrue(rendered.contains("Frida hook Frida"))

        val empty = AttachmentContext.renderForAssistant(
            AttachmentInfo(name = "empty.bin"),
        )
        assertTrue(empty.contains("لا يوجد نص مستخرج"))
    }

    @Test fun attachmentRenderSafetyCapIsExplicit() {
        val huge = "a".repeat(AttachmentContext.MAX_RENDER_CHARS + 10)
        val rendered = AttachmentContext.renderForAssistant(
            AttachmentInfo(name = "huge.txt", extractedText = huge),
        )
        assertTrue(rendered.contains("ملاحظة أمان"))
        assertTrue(rendered.contains("حُذف 10"))
        assertTrue(rendered.length < AttachmentContext.MAX_RENDER_CHARS + 500)
    }

    @Test fun screenshotSearchTermsExtractIdentifiersAndUiLabels() {
        val text = """
            تسجيل الدخول
            Sign in
            com.example.app
            MainActivity
            onCreate
            user_name
            https://example.com/login
            "Forgot password"
            Settings
            هذا سطر طويل جداً يحتوي على كلمات كثيرة أكثر من أربع كلمات بالتأكيد
        """.trimIndent()
        val terms = AttachmentContext.searchTermsFromScreenshotText(text)
        for (expected in listOf(
            "تسجيل الدخول", "Sign in", "com.example.app", "MainActivity",
            "onCreate", "user_name", "https://example.com/login",
            "Forgot password", "Settings",
        )) {
            assertTrue(expected, terms.contains(expected))
        }
        assertFalse(
            terms.any { it.contains("أكثر من أربع كلمات") },
        )
        assertEquals(
            3,
            AttachmentContext.searchTermsFromScreenshotText(text, limit = 3).size,
        )
        assertTrue(AttachmentContext.searchTermsFromScreenshotText("").isEmpty())
    }
}
