package com.matheus.app

import com.matheus.app.ai.workshop.CriticalTask
import com.matheus.app.ai.workshop.DEFAULT_LEADER_ID
import com.matheus.app.ai.workshop.DEFAULT_USER_ID
import com.matheus.app.ai.workshop.LeaderControl
import com.matheus.app.ai.workshop.MuteDecision
import com.matheus.app.ai.workshop.OpenChatResult
import com.matheus.app.ai.workshop.PrivateChatKind
import com.matheus.app.ai.workshop.PrivateChatLimits
import com.matheus.app.ai.workshop.PrivateChatResult
import com.matheus.app.ai.workshop.PrivateChatStatus
import com.matheus.app.ai.workshop.PrivateChatStore
import com.matheus.app.ai.workshop.SessionResult
import com.matheus.app.ai.workshop.SessionState
import com.matheus.app.ai.workshop.UnmuteResult
import com.matheus.app.ai.workshop.VoteResult
import com.matheus.app.ai.workshop.VoteStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeaderPrivateTest {

    private val leader = DEFAULT_LEADER_ID // gemini = Matheux
    private val aram = DEFAULT_USER_ID
    private val team = listOf(leader, "groq", "openai", "anthropic", "xai")
    private val t0 = 1_000_000L

    // ------------------------------------------------------------------ mute

    @Test fun leaderMutesWithMandatoryReasonAndAnnouncement() {
        val control = LeaderControl()
        val decision = control.mute(leader, "groq", 5, "مقاطعات متكررة أثناء العرض", t0)
        assertTrue(decision is MuteDecision.Allowed)
        val allowed = decision as MuteDecision.Allowed
        assertEquals(t0 + 5 * 60_000L, allowed.mute.expiresAtMs)
        assertTrue(allowed.announcementAr.contains("مقاطعات متكررة"))
        assertTrue(control.isMuted("groq", t0 + 60_000L))
    }

    @Test fun muteValidationRejectsBlankReasonShortDurationAndNonAuthority() {
        val control = LeaderControl()
        assertTrue(control.mute(leader, "groq", 5, "  ", t0) is MuteDecision.Blocked)
        assertTrue(control.mute(leader, "groq", 0, "سبب", t0) is MuteDecision.Blocked)
        assertTrue(control.mute("openai", "groq", 5, "سبب", t0) is MuteDecision.Blocked)
        assertTrue(control.mute(leader, aram, 5, "سبب", t0) is MuteDecision.Blocked)
        assertTrue(control.mute(leader, leader, 5, "سبب", t0) is MuteDecision.Blocked)
        assertFalse(control.isMuted("groq", t0))
    }

    @Test fun muteBlockedWhenCriticalTaskHasNoCoverAllowedWithCover() {
        val control = LeaderControl()
        val tasks = listOf(CriticalTask("t1", "groq", "فحص الثغرة الحرجة"))
        val blocked = control.mute(leader, "groq", 5, "تهدئة", t0, criticalTasks = tasks)
        assertTrue(blocked is MuteDecision.Blocked)
        assertEquals(listOf("t1"), (blocked as MuteDecision.Blocked).uncoveredTasks.map { it.taskId })
        assertFalse(control.isMuted("groq", t0))

        val allowed = control.mute(
            leader, "groq", 5, "تهدئة", t0,
            criticalTasks = tasks, coverAssignments = mapOf("t1" to "openai")
        )
        assertTrue(allowed is MuteDecision.Allowed)
        assertEquals("openai", (allowed as MuteDecision.Allowed).mute.coverAssignments["t1"])
        assertTrue(allowed.announcementAr.contains("openai"))
    }

    @Test fun mutedCoverDoesNotCountAsCover() {
        val control = LeaderControl()
        control.mute(leader, "openai", 10, "استراحة", t0)
        val tasks = listOf(CriticalTask("t1", "groq", "مهمة حرجة", coverAgentId = "openai"))
        assertTrue(control.mute(leader, "groq", 5, "تهدئة", t0, criticalTasks = tasks) is MuteDecision.Blocked)
    }

    @Test fun muteExpiresAutomaticallyWithTime() {
        val control = LeaderControl()
        control.mute(leader, "groq", 1, "دقيقة تهدئة", t0)
        assertTrue(control.isMuted("groq", t0 + 59_000L))
        assertFalse(control.isMuted("groq", t0 + 60_000L))
        val expired = control.pruneExpired(t0 + 60_000L)
        assertEquals(1, expired.size)
        assertEquals("system", control.mutes.last().liftedBy)
    }

    @Test fun aramLiftsAnyMuteInstantlyLeaderLiftsHisOwnOthersDenied() {
        val control = LeaderControl()
        control.mute(leader, "groq", 30, "سبب", t0)
        val denied = control.unmute("openai", "groq", t0 + 1_000L)
        assertTrue(denied is UnmuteResult.Denied)
        assertTrue((denied as UnmuteResult.Denied).suggestVote)
        assertTrue(control.isMuted("groq", t0 + 1_000L))

        val lifted = control.unmute(aram, "groq", t0 + 2_000L, "قرار آرام")
        assertTrue(lifted is UnmuteResult.Lifted)
        assertFalse(control.isMuted("groq", t0 + 2_000L))

        control.mute(aram, "openai", 30, "سبب", t0)
        assertTrue(control.unmute(leader, "openai", t0 + 3_000L) is UnmuteResult.Lifted)
    }

    // ------------------------------------------------------------------ vote

    @Test fun teamVoteMajorityLiftsMuteEachAgentVotesOnce() {
        val control = LeaderControl()
        control.mute(leader, "groq", 30, "إزعاج", t0)
        val proposed = control.proposeUnmuteVote("openai", "groq", "هدأ ونحتاجه", team, t0 + 1_000L)
        assertTrue(proposed is VoteResult.Proposed)
        val vote = (proposed as VoteResult.Proposed).vote
        // Eligible: leader, openai, anthropic, xai (muted groq excluded) -> majority 3.
        assertEquals(4, vote.eligibleVoters.size)
        assertEquals(3, vote.majorityNeeded)
        assertTrue(proposed.card.summaryAr.contains("هدأ ونحتاجه"))

        // Muted agent and duplicate votes are rejected.
        assertTrue(control.castVote("groq", vote.id, true, t0 + 2_000L) is VoteResult.Rejected)
        assertTrue(control.castVote("openai", vote.id, true, t0 + 2_000L) is VoteResult.Cast)
        assertTrue(control.castVote("openai", vote.id, true, t0 + 3_000L) is VoteResult.Rejected)
        assertTrue(control.isMuted("groq", t0 + 3_000L))

        control.castVote("anthropic", vote.id, true, t0 + 4_000L)
        val deciding = control.castVote(leader, vote.id, true, t0 + 5_000L)
        assertTrue(deciding is VoteResult.Cast)
        val cast = deciding as VoteResult.Cast
        assertEquals(VoteStatus.PASSED, cast.vote.status)
        assertTrue(cast.liftedMute != null)
        assertFalse(control.isMuted("groq", t0 + 5_000L))
        // Closed vote takes no more ballots.
        assertTrue(control.castVote("xai", vote.id, true, t0 + 6_000L) is VoteResult.Rejected)
    }

    @Test fun teamVoteFailsWhenMajorityUnreachableMuteStays() {
        val control = LeaderControl()
        control.mute(leader, "groq", 30, "إزعاج", t0)
        val vote = (control.proposeUnmuteVote("openai", "groq", "جرّب", team, t0) as VoteResult.Proposed).vote
        control.castVote("openai", vote.id, false, t0 + 1_000L)
        val failed = control.castVote("anthropic", vote.id, false, t0 + 2_000L) as VoteResult.Cast
        assertEquals(VoteStatus.FAILED, failed.vote.status)
        assertTrue(failed.card.summaryAr.contains("النتيجة"))
        assertTrue(control.isMuted("groq", t0 + 2_000L))
    }

    @Test fun voteGuardsAramDirectAndNoDoubleOpenVote() {
        val control = LeaderControl()
        assertTrue(control.proposeUnmuteVote("openai", "groq", "سبب", team, t0) is VoteResult.Rejected)
        control.mute(leader, "groq", 30, "إزعاج", t0)
        assertTrue(control.proposeUnmuteVote(aram, "groq", "سبب", team, t0) is VoteResult.Rejected)
        assertTrue(control.proposeUnmuteVote("openai", "groq", " ", team, t0) is VoteResult.Rejected)
        control.proposeUnmuteVote("openai", "groq", "سبب وجيه", team, t0)
        assertTrue(control.proposeUnmuteVote("anthropic", "groq", "سبب آخر", team, t0) is VoteResult.Rejected)
        // Aram lifting directly cancels the open vote.
        control.unmute(aram, "groq", t0 + 1_000L)
        assertEquals(VoteStatus.CANCELLED, control.votes.last().status)
    }

    // --------------------------------------------------------------- session

    @Test fun sessionStartPauseResumeEndLifecycle() {
        val control = LeaderControl()
        assertTrue(control.pauseSession(leader, t0) is SessionResult.Rejected)
        assertTrue(control.startSession("groq", "جلسة", t0) is SessionResult.Rejected)
        val started = control.startSession(leader, "مراجعة الخطة", t0)
        assertTrue(started is SessionResult.Ok)
        assertTrue(control.sessionRunning)
        assertTrue(control.startSession(leader, "جلسة ثانية", t0) is SessionResult.Rejected)

        assertTrue(control.pauseSession(aram, t0 + 1_000L) is SessionResult.Ok)
        assertEquals(SessionState.PAUSED, control.currentSession?.state)
        assertFalse(control.sessionRunning)
        assertTrue(control.resumeSession(leader, t0 + 2_000L) is SessionResult.Ok)
        val ended = control.endSession(leader, "اكتملت المراجعة", t0 + 3_000L)
        assertTrue(ended is SessionResult.Ok)
        assertEquals(SessionState.ENDED, control.currentSession?.state)
        assertTrue(control.endSession(leader, "مرة أخرى", t0 + 4_000L) is SessionResult.Rejected)
        // A new session may start after the previous one ended.
        assertTrue(control.startSession(aram, "جلسة جديدة", t0 + 5_000L) is SessionResult.Ok)
    }

    @Test fun leaderControlJsonRoundTrip() {
        val control = LeaderControl()
        control.mute(leader, "groq", 15, "تهدئة", t0, coverAssignments = emptyMap())
        val vote = (control.proposeUnmuteVote("openai", "groq", "نحتاجه", team, t0) as VoteResult.Proposed).vote
        control.castVote("openai", vote.id, true, t0 + 1_000L)
        control.startSession(leader, "جلسة العمل", t0)

        val restored = LeaderControl.fromJson(control.toJson())
        assertTrue(restored.isMuted("groq", t0 + 2_000L))
        assertEquals(1, restored.votes.last().yesCount)
        assertEquals(VoteStatus.OPEN, restored.votes.last().status)
        assertEquals("جلسة العمل", restored.currentSession?.title)
        assertTrue(restored.sessionRunning)
    }

    // ---------------------------------------------------------- private chats

    private fun store() = PrivateChatStore(
        limits = PrivateChatLimits(maxActivePerAgent = 2, minIntervalMs = 10 * 60_000L)
    )

    @Test fun agentToAramAndAgentToAgentPrivateChatsWithMessagesAndClose() {
        val store = store()
        val withAram = store.openChat("groq", aram, PrivateChatKind.IDEA, "فكرة تحسين", t0)
        assertTrue(withAram is OpenChatResult.Opened)
        val chatId = (withAram as OpenChatResult.Opened).chat.id
        assertTrue(store.sendMessage(chatId, "groq", "عندي فكرة", t0 + 1_000L) is PrivateChatResult.Ok)
        assertTrue(store.sendMessage(chatId, aram, "تفضل", t0 + 2_000L) is PrivateChatResult.Ok)
        // A third party cannot speak in it.
        assertTrue(store.sendMessage(chatId, "openai", "أنا أيضاً", t0 + 3_000L) is PrivateChatResult.Rejected)

        val closed = store.closeChat(chatId, "groq", "انتهينا", t0 + 4_000L)
        assertTrue(closed is PrivateChatResult.Ok)
        assertTrue((closed as PrivateChatResult.Ok).messageAr.contains("المجموعة"))
        assertEquals(PrivateChatStatus.CLOSED, store.chat(chatId)?.status)
        assertTrue(store.sendMessage(chatId, "groq", "بعد الإغلاق", t0 + 5_000L) is PrivateChatResult.Rejected)
    }

    @Test fun duplicateOpenChatReusedAndValidation() {
        val store = store()
        val first = store.openChat("groq", "openai", PrivateChatKind.NECESSITY, "تنسيق", t0) as OpenChatResult.Opened
        val again = store.openChat("openai", "groq", PrivateChatKind.NECESSITY, "تنسيق آخر", t0 + 1_000L)
        assertTrue(again is OpenChatResult.AlreadyOpen)
        assertEquals(first.chat.id, (again as OpenChatResult.AlreadyOpen).chat.id)
        assertTrue(store.openChat("groq", "groq", PrivateChatKind.IDEA, "نفسي", t0) is OpenChatResult.Rejected)
        assertTrue(store.openChat("groq", "anthropic", PrivateChatKind.IDEA, " ", t0) is OpenChatResult.Rejected)
    }

    @Test fun activeCapAndIntervalLimitsComplaintExempt() {
        val store = store()
        store.openChat("groq", "openai", PrivateChatKind.IDEA, "أ", t0)
        // Interval: second chat too soon.
        assertTrue(
            store.openChat("groq", "anthropic", PrivateChatKind.IDEA, "ب", t0 + 60_000L)
                is OpenChatResult.Rejected
        )
        store.openChat("groq", "anthropic", PrivateChatKind.IDEA, "ب", t0 + 11 * 60_000L)
        // Cap: two active chats already.
        assertTrue(
            store.openChat("groq", "xai", PrivateChatKind.IDEA, "ج", t0 + 22 * 60_000L)
                is OpenChatResult.Rejected
        )
        // A harassment complaint is never blocked by cap or interval.
        val complaint = store.openChat(
            "groq", "xai", PrivateChatKind.HARASSMENT_COMPLAINT, "شكوى", t0 + 22 * 60_000L
        )
        assertTrue(complaint is OpenChatResult.Opened)
        // Aram is exempt from limits.
        assertTrue(store.openChat(aram, "groq", PrivateChatKind.NECESSITY, "توجيه", t0) is OpenChatResult.Opened)
    }

    @Test fun privacyNoGroupPublishWithoutBothConsentsAnonymousSummaryLeaksNothing() {
        val store = store()
        val chat = (store.openChat("groq", "openai", PrivateChatKind.ANNOYING_STYLE, "موضوع سري جداً", t0)
            as OpenChatResult.Opened).chat
        store.sendMessage(chat.id, "groq", "رسالة سرية لا تُنشر", t0 + 1_000L)

        val anonymous = store.groupSummaryAr(store.chat(chat.id)!!)
        assertFalse(anonymous.contains("groq"))
        assertFalse(anonymous.contains("openai"))
        assertFalse(anonymous.contains("موضوع سري"))
        assertFalse(anonymous.contains("رسالة سرية"))
        assertFalse(store.canPublishToGroup(store.chat(chat.id)!!))

        // One consent is not enough.
        store.grantShareConsent(chat.id, "groq")
        assertFalse(store.canPublishToGroup(store.chat(chat.id)!!))
        assertFalse(store.groupSummaryAr(store.chat(chat.id)!!).contains("موضوع سري"))
        // Non-participant consent is rejected.
        assertTrue(store.grantShareConsent(chat.id, "anthropic") is PrivateChatResult.Rejected)

        store.grantShareConsent(chat.id, "openai")
        assertTrue(store.canPublishToGroup(store.chat(chat.id)!!))
        assertTrue(store.groupSummaryAr(store.chat(chat.id)!!).contains("موضوع سري جداً"))
    }

    @Test fun visibilityLeaderSeesComplaintsNotOrdinaryChats() {
        val store = store()
        val idea = (store.openChat("groq", "openai", PrivateChatKind.IDEA, "فكرة", t0)
            as OpenChatResult.Opened).chat
        val complaint = (store.openChat("anthropic", "xai", PrivateChatKind.HARASSMENT_COMPLAINT, "شكوى", t0)
            as OpenChatResult.Opened).chat
        assertFalse(store.visibleTo(idea, leader))
        // Batch 14 item 15: Aram explicitly asked to see agents'
        // private chats, so he can read ordinary ones too.
        assertTrue(store.visibleTo(idea, aram))
        assertTrue(store.visibleTo(idea, "groq"))
        assertTrue(store.visibleTo(complaint, leader))
        assertTrue(store.visibleTo(complaint, aram))
        assertFalse(store.visibleTo(complaint, "groq"))
    }

    @Test fun leaderIntervenesInComplaintAndResolves() {
        val store = store()
        val complaint = (store.openChat("anthropic", "xai", PrivateChatKind.HARASSMENT_COMPLAINT, "تحرش لفظي", t0)
            as OpenChatResult.Opened).chat
        assertTrue(store.intervene(complaint.id, "groq", "أتدخل", t0 + 1_000L) is PrivateChatResult.Rejected)
        val intervened = store.intervene(complaint.id, leader, "أراجع الشكوى الآن", t0 + 1_000L)
        assertTrue(intervened is PrivateChatResult.Ok)
        assertEquals(PrivateChatStatus.ESCALATED, store.chat(complaint.id)?.status)
        // Intervener can now speak in the chat.
        assertTrue(store.sendMessage(complaint.id, leader, "توقفا حتى أتحقق", t0 + 2_000L) is PrivateChatResult.Ok)

        val resolved = store.resolveComplaint(complaint.id, aram, "اعتذار والتزام بالحدود", t0 + 3_000L)
        assertTrue(resolved is PrivateChatResult.Ok)
        assertEquals(PrivateChatStatus.CLOSED, store.chat(complaint.id)?.status)
        assertTrue(store.chat(complaint.id)!!.closeReason!!.contains("اعتذار"))
    }

    @Test fun privateChatStoreJsonRoundTrip() {
        val store = store()
        val chat = (store.openChat("groq", aram, PrivateChatKind.IDEA, "فكرة", t0)
            as OpenChatResult.Opened).chat
        store.sendMessage(chat.id, "groq", "مرحباً آرام", t0 + 1_000L)
        store.grantShareConsent(chat.id, "groq")

        val restored = PrivateChatStore.fromJson(store.toJson())
        val restoredChat = restored.chat(chat.id)!!
        assertEquals(PrivateChatKind.IDEA, restoredChat.kind)
        assertEquals(1, restoredChat.messages.size)
        assertEquals("مرحباً آرام", restoredChat.messages[0].text)
        assertTrue("groq" in restoredChat.shareConsent)
        assertEquals(2, restored.limits.maxActivePerAgent)
    }
}
