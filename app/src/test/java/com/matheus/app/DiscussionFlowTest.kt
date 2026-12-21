package com.matheus.app

import com.matheus.app.ai.workshop.DiscussionFlow
import com.matheus.app.ai.workshop.IdeaLedger
import com.matheus.app.ai.workshop.MessageCleanup
import com.matheus.app.ai.workshop.MessageQuality
import com.matheus.app.ai.workshop.WorkshopLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscussionFlowTest {

    private fun stats(
        round: Int = 3, active: Int = 4, spoke: Int = 4, failed: Int = 0,
        done: Int = 0, novel: Int = 2, stagnant: Int = 0,
        userStop: Boolean = false, explicit: Int? = null, safety: Boolean = false
    ) = DiscussionFlow.RoundStats(
        round, active, spoke, failed, done, novel, stagnant,
        userStop, explicit, safety
    )

    @Test fun discussionContinuesPastThreeRoundsWhenSubstanceRemains() {
        // The reported bug: round 3 must not end a live discussion.
        assertEquals(DiscussionFlow.End.CONTINUE, DiscussionFlow.decide(stats(round = 3)))
        assertEquals(DiscussionFlow.End.CONTINUE, DiscussionFlow.decide(stats(round = 10)))
        assertEquals(DiscussionFlow.End.CONTINUE, DiscussionFlow.decide(stats(round = 25)))
    }

    @Test fun endsOnGenuineConsensus() {
        assertEquals(
            DiscussionFlow.End.CONSENSUS,
            DiscussionFlow.decide(stats(round = 4, done = 4, novel = 1))
        )
        // Not before two real rounds.
        assertEquals(
            DiscussionFlow.End.CONTINUE,
            DiscussionFlow.decide(stats(round = 1, done = 4, novel = 2))
        )
    }

    @Test fun endsWhenNoNewSubstance() {
        assertEquals(
            DiscussionFlow.End.NO_NEW_SUBSTANCE,
            DiscussionFlow.decide(stats(round = 5, novel = 0, stagnant = 2))
        )
        // One stagnant round is not enough.
        assertEquals(
            DiscussionFlow.End.CONTINUE,
            DiscussionFlow.decide(stats(round = 5, novel = 0, stagnant = 1))
        )
    }

    @Test fun userStopAndExplicitRoundsRespected() {
        assertEquals(
            DiscussionFlow.End.USER_STOP,
            DiscussionFlow.decide(stats(userStop = true))
        )
        assertEquals(
            DiscussionFlow.End.EXPLICIT_ROUNDS_DONE,
            DiscussionFlow.decide(stats(round = 3, explicit = 3))
        )
        assertEquals(
            DiscussionFlow.End.CONTINUE,
            DiscussionFlow.decide(stats(round = 2, explicit = 3))
        )
    }

    @Test fun safetyCeilingIsHonestNotNatural() {
        val end = DiscussionFlow.decide(stats(round = 40, safety = true))
        assertEquals(DiscussionFlow.End.SAFETY_CEILING, end)
        val reason = DiscussionFlow.reasonAr(end, 40)
        assertTrue(reason.contains("احترازي"))
        assertTrue(reason.contains("ليس نهاية طبيعية"))
        assertFalse(reason.contains("بلغ حد الجولات"))
        // Defaults are a high ceiling, not a small fixed cap.
        assertTrue(WorkshopLimits().maxRounds >= 40)
        assertTrue(WorkshopLimits().maxMessages >= 200)
    }

    @Test fun ideaLedgerBlocksRepeatAndParaphraseAcrossSession() {
        val ledger = IdeaLedger(
            listOf("الحل الأفضل هو حقن Gadget داخل التطبيق المصرّح ومراقبة الدوال الحساسة")
        )
        // Verbatim repeat by another agent.
        assertTrue(ledger.isRepeat(
            "الحل الأفضل هو حقن Gadget داخل التطبيق المصرّح ومراقبة الدوال الحساسة"))
        // Paraphrase of the same idea.
        assertTrue(ledger.isRepeat(
            "أقترح حقن Gadget في التطبيق المصرّح مع مراقبة الدوال الحساسة فهذا الحل الأفضل"))
        // Genuinely new angle passes and then is itself protected.
        val novel = "بديل مختلف تماماً: تحليل ثابت لملف DEX واستخراج السلاسل المشفرة أولاً"
        assertFalse(ledger.isRepeat(novel))
        assertTrue(ledger.novelty(novel) > 0.25)
        ledger.record(novel)
        assertTrue(ledger.isRepeat(novel))
    }

    @Test fun duplicateThresholdCatchesParaphrase() {
        val a = "يجب فحص ترويسات الأمان والكوكيز قبل أي فحص نشط على الموقع المصرّح"
        val b = "قبل الفحص النشط على الموقع المصرّح يجب فحص الكوكيز وترويسات الأمان"
        assertTrue(MessageQuality.isDuplicate(b, listOf(a)))
    }

    @Test fun cleanupRemovesDebrisAndEmptyBubbles() {
        assertEquals("", MessageCleanup.clean(".(Noah"))
        assertEquals("", MessageCleanup.clean("@router"))
        assertEquals("", MessageCleanup.clean("router@"))
        assertEquals("", MessageCleanup.clean("..."))
        assertEquals(
            "اتفقنا على الخطة ونبدأ التنفيذ الآن",
            MessageCleanup.clean("اتفقنا على الخطة ونبدأ التنفيذ الآن .(Noah")
        )
        assertEquals(
            "رأيي واضح ومبني على الدليل",
            MessageCleanup.clean("@router\nرأيي واضح ومبني على الدليل")
        )
    }
}
