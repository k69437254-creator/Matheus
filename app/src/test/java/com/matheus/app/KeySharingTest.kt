package com.matheus.app

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.workshop.KeyConfidence
import com.matheus.app.ai.workshop.KeyShareConfig
import com.matheus.app.ai.workshop.KeyShareDenial
import com.matheus.app.ai.workshop.KeySharePriority
import com.matheus.app.ai.workshop.KeyShareRequest
import com.matheus.app.ai.workshop.KeyShareScheduler
import com.matheus.app.ai.workshop.PastedKeyRecognizer
import com.matheus.app.ai.workshop.ProbeOutcome
import com.matheus.app.ai.workshop.ProbeStepKind
import com.matheus.app.ai.workshop.SharedKeySlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * مشاركة المفاتيح بعدالة بين الوكلاء الـ11 + التعرّف على مزود مفتاح ملصوق.
 * كلها منطق نقي بساعة وهمية: لا شبكة ولا مفاتيح حقيقية.
 */
class KeySharingTest {

    private var now = 1_000_000L
    private val clock: () -> Long = { now }

    private val agents11 = listOf(
        "gemini", "groq", "openai", "anthropic", "deepseek", "xai",
        "mistral", "together", "nvidia", "openrouter", "sambanova"
    )

    private fun scheduler(
        slots: List<SharedKeySlot>,
        config: KeyShareConfig = KeyShareConfig()
    ) = KeyShareScheduler(slots, config, clock)

    /** اكتسب وحرّر فوراً (طلب مكتمل بلا عقد معلّق). */
    private fun useOnce(
        scheduler: KeyShareScheduler, agentId: String,
        priority: KeySharePriority = KeySharePriority.NORMAL, tokens: Long = 1_000
    ) = scheduler.acquire(KeyShareRequest(agentId, priority, tokens)).also { decision ->
        decision.lease?.let { scheduler.release(it) }
    }

    // ---------- العدالة ومنع الاحتكار ----------

    @Test fun elevenAgentsSharingOneKeyStayFair() {
        val scheduler = scheduler(listOf(SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq")))
        repeat(3) { agents11.forEach { agent -> assertTrue(useOnce(scheduler, agent).granted) } }
        val snapshot = scheduler.snapshot()
        assertEquals(33, snapshot.totalWindowRequests)
        assertTrue("عدالة شبه تامة: ${snapshot.fairnessIndex}", snapshot.fairnessIndex > 0.99)
        assertTrue("أكبر حصة قرب 1/11: ${snapshot.maxAgentShare}",
            snapshot.maxAgentShare in 0.08..0.10)
        // كل وكيل بلا مفتاح خاص استعار مفتاح Groq، وصاحبه استعمل مفتاحه.
        val borrower = scheduler.acquire(KeyShareRequest("xai"))
        assertTrue(borrower.lease!!.borrowed)
        assertEquals(AiProvider.GROQ, borrower.lease!!.provider)
        scheduler.release(borrower.lease!!)
    }

    @Test fun monopolyCapBlocksHammeringAgentOnceContended() {
        val scheduler = scheduler(listOf(SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq")))
        // وحده لا يُحجب (لا منافس) حتى لا تتعطل مهمة وحيدة.
        repeat(10) { assertTrue(useOnce(scheduler, "groq").granted) }
        // ظهر منافس وحصل على دوره.
        assertTrue(useOnce(scheduler, "xai").granted)
        // الآن حصة groq فوق السقف: يُرفض باحتكار مع موعد إعادة.
        val denied = scheduler.acquire(KeyShareRequest("groq"))
        assertFalse(denied.granted)
        assertEquals(KeyShareDenial.MONOPOLY_CAP, denied.denial)
        assertNotNull(denied.retryAfterMillis)
        // والمنافس الأقل حصة ما زال يُمنح.
        assertTrue(useOnce(scheduler, "xai").granted)
        // بعد انزلاق النافذة يعود المنح.
        now += 61_000
        assertTrue(useOnce(scheduler, "groq").granted)
    }

    @Test fun strictCapBlocksEvenAloneWhenConfigured() {
        val scheduler = scheduler(
            listOf(SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq")),
            KeyShareConfig(capOnlyWhenContended = false, minRequestsBeforeCap = 5)
        )
        repeat(5) { assertTrue(useOnce(scheduler, "groq").granted) }
        val denied = scheduler.acquire(KeyShareRequest("groq"))
        assertEquals(KeyShareDenial.MONOPOLY_CAP, denied.denial)
    }

    @Test fun tokenHeavyAgentHitsCapByTokensNotJustRequests() {
        val scheduler = scheduler(listOf(SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq")))
        // طلبات قليلة لكن توكنز ضخمة من وكيل واحد مقابل طلبات صغيرة للباقين.
        assertTrue(useOnce(scheduler, "groq", tokens = 100_000).granted)
        repeat(10) { assertTrue(useOnce(scheduler, "mistral", tokens = 100).granted) }
        val denied = scheduler.acquire(KeyShareRequest("groq", estimatedTokens = 100_000))
        assertEquals(KeyShareDenial.MONOPOLY_CAP, denied.denial)
        val share = scheduler.snapshot().agents.first { it.agentId == "groq" }.windowShare
        assertTrue("حصة التوكنز مهيمنة: $share", share > 0.8)
    }

    // ---------- الأولوية ----------

    @Test fun aramExplicitTaskBypassesMonopolyCap() {
        val scheduler = scheduler(listOf(SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq")))
        repeat(10) { assertTrue(useOnce(scheduler, "groq").granted) }
        assertTrue(useOnce(scheduler, "xai").granted)
        assertEquals(
            KeyShareDenial.MONOPOLY_CAP,
            scheduler.acquire(KeyShareRequest("groq")).denial
        )
        val aram = scheduler.acquire(
            KeyShareRequest("groq", KeySharePriority.ARAM_EXPLICIT, taskId = "aram-task")
        )
        assertTrue("مهمة آرام الصريحة لا تُحجب بالاحتكار", aram.granted)
        scheduler.release(aram.lease!!)
    }

    @Test fun leaderGetsHigherCapAndAutoBoost() {
        val scheduler = scheduler(listOf(SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq")))
        // القائد gemini والمنافس xai مناصفة: حصة القائد بعد طلب آخر ~54٪
        // فوق سقف العادي 40٪ لكن تحت سقف القائد 60٪.
        repeat(5) { assertTrue(useOnce(scheduler, "gemini").granted) }
        repeat(5) { assertTrue(useOnce(scheduler, "xai").granted) }
        val leader = scheduler.acquire(KeyShareRequest("gemini")) // NORMAL يُرفع لقائد
        assertTrue(leader.granted)
        assertEquals(KeySharePriority.LEADER, leader.lease!!.priority)
        scheduler.release(leader.lease!!)
        // وكيل عادي بنفس الحصة تقريباً يُحجب، والخلفي سقفه أضيق.
        assertEquals(
            KeyShareDenial.MONOPOLY_CAP,
            scheduler.acquire(KeyShareRequest("xai")).denial
        )
        assertEquals(
            KeyShareDenial.MONOPOLY_CAP,
            scheduler.acquire(KeyShareRequest("xai", KeySharePriority.BACKGROUND)).denial
        )
    }

    // ---------- اختيار المفتاح: الخاص أولاً ثم الأقل حملاً ----------

    @Test fun ownKeyPreferredThenLeastLoadedBorrowed() {
        val scheduler = scheduler(listOf(
            SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq"),
            SharedKeySlot(AiProvider.XAI, ownerAgentId = "xai"),
            SharedKeySlot(AiProvider.OPENROUTER, ownerAgentId = "openrouter")
        ))
        // صاحب المفتاح يأخذ مفتاحه.
        val own = scheduler.acquire(KeyShareRequest("xai", ownProvider = AiProvider.XAI))
        assertEquals(AiProvider.XAI, own.lease!!.provider)
        assertFalse(own.lease!!.borrowed)
        scheduler.release(own.lease!!)
        // حمّل مفتاح Groq بشدة (تسجيل مباشر، لأن المجدول نفسه كان سيوزّع
        // طلبات وكيل Groq على الزملاء)، فالوكيل بلا مفتاح يستعير الأقل حملاً.
        repeat(6) { scheduler.recordUsage("groq", AiProvider.GROQ, 20_000) }
        val borrowed = scheduler.acquire(KeyShareRequest("mistral"))
        assertTrue(borrowed.lease!!.borrowed)
        assertTrue(borrowed.lease!!.provider != AiProvider.GROQ)
        scheduler.release(borrowed.lease!!)
        // المزود المفضّل للمهمة يُرجَّح عند تقارب الحمل.
        val preferred = scheduler.acquire(
            KeyShareRequest("mistral", preferredProvider = AiProvider.OPENROUTER)
        )
        assertEquals(AiProvider.OPENROUTER, preferred.lease!!.provider)
        scheduler.release(preferred.lease!!)
    }

    @Test fun concurrencyAndBudgetAndNoKeysDenials() {
        val empty = scheduler(emptyList())
        assertEquals(KeyShareDenial.NO_KEYS, empty.acquire(KeyShareRequest("groq")).denial)

        val single = scheduler(listOf(
            SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq", maxConcurrent = 1)
        ))
        val held = single.acquire(KeyShareRequest("groq"))
        assertTrue(held.granted)
        assertEquals(
            KeyShareDenial.CONCURRENCY_LIMIT,
            single.acquire(KeyShareRequest("xai")).denial
        )
        single.release(held.lease!!)
        assertTrue(single.acquire(KeyShareRequest("xai")).granted)

        val budgeted = scheduler(
            listOf(SharedKeySlot(
                AiProvider.GROQ, ownerAgentId = "groq", requestBudgetPerWindow = 2
            )),
            KeyShareConfig(minRequestsBeforeCap = 1_000)
        )
        assertTrue(useOnce(budgeted, "groq").granted)
        assertTrue(useOnce(budgeted, "xai").granted)
        val denied = budgeted.acquire(KeyShareRequest("mistral"))
        assertEquals(KeyShareDenial.BUDGET_EXHAUSTED, denied.denial)
        assertNotNull(denied.retryAfterMillis)

        val noBorrow = scheduler(listOf(SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq")))
        assertEquals(
            KeyShareDenial.BORROWING_DISABLED,
            noBorrow.acquire(KeyShareRequest("xai", allowBorrowing = false)).denial
        )
    }

    // ---------- 429: تراجع أسي لكل مفتاح ----------

    @Test fun rateLimitBackoffIsExponentialPerKeyAndRedirects() {
        val scheduler = scheduler(listOf(
            SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq"),
            SharedKeySlot(AiProvider.XAI, ownerAgentId = "xai")
        ), KeyShareConfig(baseBackoffMillis = 5_000, maxBackoffMillis = 60_000))
        assertEquals(5_000L, scheduler.recordRateLimit(AiProvider.GROQ))
        // أثناء تبريد Groq يُوجَّه الطلب لمفتاح آخر بدل الفشل.
        val redirected = scheduler.acquire(KeyShareRequest("groq", ownProvider = AiProvider.GROQ))
        assertEquals(AiProvider.XAI, redirected.lease!!.provider)
        assertTrue(redirected.lease!!.borrowed)
        scheduler.release(redirected.lease!!)
        // 429 ثانٍ يضاعف التراجع، وRetry-After الأطول يغلب.
        assertEquals(10_000L, scheduler.recordRateLimit(AiProvider.GROQ))
        assertEquals(45_000L, scheduler.recordRateLimit(AiProvider.GROQ, retryAfterMillis = 45_000))
        // مفتاح آخر لا يتأثر بسلسلة Groq.
        assertEquals(5_000L, scheduler.recordRateLimit(AiProvider.XAI))
        val allCooling = scheduler.acquire(KeyShareRequest("mistral"))
        assertEquals(KeyShareDenial.ALL_COOLING_DOWN, allCooling.denial)
        assertTrue(allCooling.retryAfterMillis!! > 0)
        // بعد انتهاء التبريد يعود المنح، والنجاح يصفّر السلسلة.
        now += 46_000
        assertTrue(useOnce(scheduler, "groq").granted)
        scheduler.recordSuccess(AiProvider.GROQ)
        assertEquals(5_000L, scheduler.recordRateLimit(AiProvider.GROQ))
        val status = scheduler.snapshot().slots.first { it.provider == AiProvider.GROQ }
        assertEquals(1, status.consecutiveRateLimits)
        assertNotNull(status.coolingDownUntilMillis)
    }

    @Test fun recordUsageReconcilesEstimateAndSnapshotShowsWhoWorksWhere() {
        val scheduler = scheduler(
            listOf(SharedKeySlot(AiProvider.GROQ, ownerAgentId = "groq")),
            KeyShareConfig(agentDisplayNames = mapOf("xai" to "ديلان"))
        )
        val lease = scheduler.acquire(KeyShareRequest("xai", estimatedTokens = 1_000)).lease!!
        scheduler.recordUsage(lease, actualTokens = 3_500)
        val snapshot = scheduler.snapshot()
        val dylan = snapshot.agents.first { it.agentId == "xai" }
        assertEquals(1, dylan.windowRequests)
        assertEquals(3_500L, dylan.windowTokens) // الفعلي لا التقديري+الفعلي
        assertEquals(AiProvider.GROQ, dylan.currentProvider)
        assertTrue(dylan.borrowingNow)
        assertEquals(listOf("xai"), snapshot.slots.single().workingAgentIds)
        val summary = snapshot.arabicSummary()
        assertTrue(summary.contains("ديلان يعمل عبر Groq"))
        assertTrue(summary.contains("مستعار"))
        // لا مفتاح خام في أي مخرج (المجدول لا يعرفه أصلاً).
        assertFalse(summary.contains("gsk_"))
        assertFalse(lease.displayArabic("ديلان").contains("gsk_"))
        scheduler.release(lease)
        assertEquals(0, scheduler.snapshot().agents.first { it.agentId == "xai" }.activeLeases)
    }

    // ---------- التعرّف على مزود مفتاح ملصوق ----------

    @Test fun recognizesDistinctivePrefixes() {
        val cases = mapOf(
            "sk-ant-api03-abcdefghijklmnopqrstuvwxyz0123456789" to AiProvider.ANTHROPIC,
            "sk-or-v1-abcdefghijklmnopqrstuvwxyz0123456789abcd" to AiProvider.OPENROUTER,
            "sk-proj-abcdefghijklmnopqrstuvwxyz0123456789abcd" to AiProvider.OPENAI,
            "gsk_abcdefghijklmnopqrstuvwxyz0123456789ABCD" to AiProvider.GROQ,
            "nvapi-abcdefghijklmnopqrstuvwxyz0123456789abcd" to AiProvider.NVIDIA_NIM,
            "xai-abcdefghijklmnopqrstuvwxyz0123456789abcd" to AiProvider.XAI
        )
        cases.forEach { (key, provider) ->
            val recognition = PastedKeyRecognizer.recognize(key)
            assertEquals("$key", provider, recognition.best?.provider)
            assertEquals(KeyConfidence.HIGH, recognition.best?.confidence)
            assertFalse(recognition.ambiguous)
            assertTrue(recognition.best!!.reasonArabic.isNotBlank())
            assertFalse("المقنّع لا يكشف المفتاح", recognition.maskedKey.contains(key.drop(8)))
        }
        // AIza عامة لخدمات Google: ترجيح Gemini بلا يقين كامل.
        val google = PastedKeyRecognizer.recognize("AIzaSyabcdefghijklmnopqrstuvwxyz0123456")
        assertEquals(AiProvider.GEMINI, google.best?.provider)
        assertTrue(google.ambiguous)
        assertTrue(google.best!!.reasonArabic.contains("Google"))
    }

    @Test fun ambiguousAndUnknownFormatsClaimNoCertainty() {
        val generic = PastedKeyRecognizer.recognize("sk-abcdefghijklmnopqrstuvwxyz0123456789")
        assertTrue(generic.ambiguous)
        assertEquals(
            listOf(AiProvider.OPENAI, AiProvider.DEEPSEEK),
            generic.candidates.map { it.provider }
        )
        assertTrue(generic.candidates.all { it.confidence != KeyConfidence.HIGH })

        val uuid = PastedKeyRecognizer.recognize("123e4567-e89b-12d3-a456-426614174000")
        assertEquals(AiProvider.SAMBANOVA, uuid.best?.provider)
        assertTrue(uuid.ambiguous)

        val hex = PastedKeyRecognizer.recognize("a".repeat(64))
        assertEquals(AiProvider.TOGETHER, hex.best?.provider)
        assertTrue(hex.ambiguous)

        val unknown = PastedKeyRecognizer.recognize("!!!not-a-key!!!")
        assertTrue(unknown.candidates.isEmpty())
        assertNull(unknown.best)

        val unsupported = PastedKeyRecognizer.recognize("hf_abcdefghijklmnopqrstuvwxyz0123456789")
        assertTrue(unsupported.candidates.isEmpty())
        assertTrue(unsupported.unsupportedProviderHintArabic!!.contains("Hugging Face"))

        assertTrue(PastedKeyRecognizer.recognize("  ").candidates.isEmpty())
        assertTrue(PastedKeyRecognizer.recognize("short").candidates.isEmpty())
    }

    @Test fun messyPasteIsCleanedAndExtracted() {
        val bearer = PastedKeyRecognizer.recognize("  Bearer gsk_abcdefghijklmnopqrstuvwxyz0123456789  ")
        assertEquals(AiProvider.GROQ, bearer.best?.provider)
        val envLine = PastedKeyRecognizer.recognize("XAI_API_KEY=xai-abcdefghijklmnopqrstuvwxyz0123456789")
        assertEquals(AiProvider.XAI, envLine.best?.provider)
        assertTrue(envLine.extractedFromText)
        val quoted = PastedKeyRecognizer.recognize("\"sk-or-v1-abcdefghijklmnopqrstuvwxyz012345\"")
        assertEquals(AiProvider.OPENROUTER, quoted.best?.provider)
    }

    // ---------- خطة التحقق والتصنيف واختيار النموذج ----------

    @Test fun verificationPlanModelsFirstThenOneChatPerCandidate() {
        val recognition = PastedKeyRecognizer.recognize("sk-abcdefghijklmnopqrstuvwxyz0123456789")
        val plan = PastedKeyRecognizer.verificationPlan(recognition)
        assertEquals(4, plan.steps.size) // مرشحان × (نماذج + محادثة واحدة)
        assertEquals(
            listOf(
                ProbeStepKind.LIST_MODELS, ProbeStepKind.CHAT_COMPLETION,
                ProbeStepKind.LIST_MODELS, ProbeStepKind.CHAT_COMPLETION
            ),
            plan.steps.map { it.kind }
        )
        assertEquals(AiProvider.OPENAI, plan.steps[0].provider)
        assertTrue(plan.steps[0].url.endsWith("/models"))
        assertEquals(AiProvider.OPENAI.defaultModel, plan.steps[1].model)
        assertEquals(AiProvider.DEEPSEEK, plan.steps[2].provider)
        assertTrue(plan.noteArabic.contains("توقف"))
        // OpenRouter: نجاح النماذج العامة لا يثبت المفتاح.
        val openRouterPlan = PastedKeyRecognizer.verificationPlan(
            PastedKeyRecognizer.recognize("sk-or-v1-abcdefghijklmnopqrstuvwxyz012345")
        )
        assertTrue(openRouterPlan.steps[0].purposeArabic.contains("لا يثبت"))
        assertEquals(2, openRouterPlan.steps.size)
    }

    @Test fun classifyProbeOutcomes() {
        fun outcome(code: Int?, body: String = "", network: Boolean = false) =
            PastedKeyRecognizer.classifyProbe(AiProvider.GROQ, "m", code, body, network)

        assertEquals(ProbeOutcome.WORKING, outcome(200).outcome)
        assertEquals(true, outcome(200).keyLikelyValid)
        assertEquals(ProbeOutcome.INVALID_KEY, outcome(401).outcome)
        assertEquals(false, outcome(401).keyLikelyValid)
        assertEquals(ProbeOutcome.INSUFFICIENT_CREDIT, outcome(402).outcome)
        assertEquals(ProbeOutcome.RATE_LIMITED, outcome(429).outcome)
        assertEquals(true, outcome(429).keyLikelyValid)
        // 429 بسبب نفاد الحصة رصيدٌ لا حد معدل عابر.
        assertEquals(
            ProbeOutcome.INSUFFICIENT_CREDIT,
            outcome(429, """{"error":{"code":"insufficient_quota"}}""").outcome
        )
        assertEquals(ProbeOutcome.NETWORK_ERROR, outcome(null, network = true).outcome)
        assertNull(outcome(null, network = true).keyLikelyValid)
        val modelGone = outcome(404)
        assertEquals(ProbeOutcome.MODEL_UNAVAILABLE, modelGone.outcome)
        assertEquals(true, modelGone.keyLikelyValid)
        assertEquals(ProbeOutcome.SERVER_ERROR, outcome(503).outcome)
    }

    @Test fun nextCandidateStopsOnceProviderIdentified() {
        val recognition = PastedKeyRecognizer.recognize("sk-abcdefghijklmnopqrstuvwxyz0123456789")
        assertEquals(AiProvider.OPENAI, PastedKeyRecognizer.nextCandidateAfter(recognition, emptyList())?.provider)
        val rejected = listOf(
            PastedKeyRecognizer.classifyProbe(AiProvider.OPENAI, httpCode = 401)
        )
        assertEquals(
            AiProvider.DEEPSEEK,
            PastedKeyRecognizer.nextCandidateAfter(recognition, rejected)?.provider
        )
        // رصيد/حد معدل يعني المزود حُسم: لا تجربة لمرشح آخر.
        val credit = listOf(
            PastedKeyRecognizer.classifyProbe(AiProvider.OPENAI, httpCode = 402)
        )
        assertNull(PastedKeyRecognizer.nextCandidateAfter(recognition, credit))
        val bothRejected = rejected + PastedKeyRecognizer.classifyProbe(AiProvider.DEEPSEEK, httpCode = 401)
        assertNull(PastedKeyRecognizer.nextCandidateAfter(recognition, bothRejected))
        // فشل شبكة لا يستبعد المرشح.
        val network = listOf(
            PastedKeyRecognizer.classifyProbe(AiProvider.OPENAI, networkError = true)
        )
        assertEquals(
            AiProvider.OPENAI,
            PastedKeyRecognizer.nextCandidateAfter(recognition, network)?.provider
        )
    }

    @Test fun chooseBestWorkingModel() {
        // نموذج أثبت فحصٌ عمله يغلب كل شيء.
        val working = listOf(
            PastedKeyRecognizer.classifyProbe(AiProvider.GROQ, "custom-model-x", httpCode = 200)
        )
        assertEquals(
            "custom-model-x",
            PastedKeyRecognizer.chooseBestModel(
                AiProvider.GROQ, listOf("openai/gpt-oss-120b"), working
            )
        )
        // الافتراضي/البدائل الموثقة بترتيبها، مع استبعاد نماذج الحماية والصوت.
        assertEquals(
            "openai/gpt-oss-120b",
            PastedKeyRecognizer.chooseBestModel(
                AiProvider.GROQ,
                listOf("whisper-large-v3", "meta-llama/llama-prompt-guard-2-22m",
                    "openai/gpt-oss-20b", "openai/gpt-oss-120b")
            )
        )
        // تفضيل آرام المتاح يغلب الافتراضي.
        assertEquals(
            "openai/gpt-oss-20b",
            PastedKeyRecognizer.chooseBestModel(
                AiProvider.GROQ,
                listOf("openai/gpt-oss-120b", "openai/gpt-oss-20b"),
                preferredModel = "openai/gpt-oss-20b"
            )
        )
        // قائمة حية مجهولة: الأكبر instruct المستقر، لا التجريبي.
        assertEquals(
            "acme/llama-70b-instruct",
            PastedKeyRecognizer.chooseBestModel(
                AiProvider.TOGETHER,
                listOf("acme/tiny-1b-preview", "acme/llama-70b-instruct", "acme/mid-8b-instruct")
            )
        )
        // بلا قائمة: افتراضي المزود كمرشح تجربة.
        assertEquals(
            AiProvider.XAI.defaultModel,
            PastedKeyRecognizer.chooseBestModel(AiProvider.XAI)
        )
    }
}
