package com.matheus.app

import com.matheus.app.ui.StatusNotice
import com.matheus.app.ui.StatusNoticeKind
import com.matheus.app.ui.StatusNoticeLogic
import com.matheus.app.ui.StatusNoticeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The workshop shows exactly one agent-status notice at the top:
 * a new notice replaces the old one instead of stacking cards,
 * plain notices expire after a few seconds, muting suppresses
 * plain notices, and permission/question requests stay reachable
 * until answered.
 */
class StatusNoticeTest {

    private fun notice(
        id: String,
        kind: StatusNoticeKind = StatusNoticeKind.WORKING,
        createdAtMs: Long = 1_000L,
        agentId: String = "agent-$id",
        detail: String = "detail-$id"
    ) = StatusNotice(id, agentId, kind, detail, createdAtMs)

    @Test
    fun newNoticeReplacesCurrentInsteadOfStacking() {
        var state = StatusNoticeState()
        state = StatusNoticeLogic.offer(state, notice("a"), nowMs = 1_000L)
        assertEquals("a", state.current?.id)
        // A second agent working replaces the first card, same slot.
        state = StatusNoticeLogic.offer(state, notice("b", createdAtMs = 2_000L), nowMs = 2_000L)
        assertEquals("b", state.current?.id)
        state = StatusNoticeLogic.offer(
            state, notice("c", StatusNoticeKind.DONE, createdAtMs = 3_000L), nowMs = 3_000L
        )
        assertEquals("c", state.current?.id)
    }

    @Test
    fun plainNoticeExpiresAfterVisibleWindow() {
        val state = StatusNoticeLogic.offer(
            StatusNoticeState(), notice("a"), nowMs = 1_000L
        )
        val justBefore = 1_000L + StatusNoticeLogic.VISIBLE_MS - 1
        assertEquals("a", StatusNoticeLogic.expire(state, justBefore).current?.id)
        assertEquals(
            "a",
            StatusNoticeLogic.resolve(state, pendingAction = null, nowMs = justBefore)?.id
        )
        val atExpiry = 1_000L + StatusNoticeLogic.VISIBLE_MS
        assertNull(StatusNoticeLogic.expire(state, atExpiry).current)
        assertNull(StatusNoticeLogic.resolve(state, pendingAction = null, nowMs = atExpiry))
    }

    @Test
    fun staleNoticeOfferedLateIsIgnored() {
        // Replayed history when the screen opens must not pop up.
        val old = notice("old", createdAtMs = 1_000L)
        val state = StatusNoticeLogic.offer(
            StatusNoticeState(), old, nowMs = 1_000L + StatusNoticeLogic.VISIBLE_MS + 5_000L
        )
        assertNull(state.current)
    }

    @Test
    fun actionNoticeNeverExpires() {
        val permission = notice("p", StatusNoticeKind.NEEDS_PERMISSION)
        var state = StatusNoticeLogic.offer(StatusNoticeState(), permission, nowMs = 1_000L)
        state = StatusNoticeLogic.expire(state, nowMs = 1_000L + 3_600_000L)
        assertEquals("p", state.current?.id)
        assertNull(permission.expiresAtMs)

        val question = notice("q", StatusNoticeKind.QUESTION)
        assertNull(question.expiresAtMs)
    }

    @Test
    fun mutedSuppressesPlainNoticesButNotActionNotices() {
        var state = StatusNoticeState(muted = true)
        state = StatusNoticeLogic.offer(state, notice("a"), nowMs = 1_000L)
        assertNull(state.current)
        state = StatusNoticeLogic.offer(
            state, notice("done", StatusNoticeKind.DONE, createdAtMs = 2_000L), nowMs = 2_000L
        )
        assertNull(state.current)
        // Permission/question still land while muted: they wait for an answer.
        state = StatusNoticeLogic.offer(
            state,
            notice("p", StatusNoticeKind.NEEDS_PERMISSION, createdAtMs = 3_000L),
            nowMs = 3_000L
        )
        assertEquals("p", state.current?.id)
        // A plain notice arriving after it must not push it out while muted.
        state = StatusNoticeLogic.offer(
            state, notice("b", createdAtMs = 4_000L), nowMs = 4_000L
        )
        assertEquals("p", state.current?.id)
    }

    @Test
    fun mutingClearsShowingPlainNoticeAndUnmutingDoesNotResurrect() {
        var state = StatusNoticeLogic.offer(
            StatusNoticeState(), notice("a"), nowMs = 1_000L
        )
        state = StatusNoticeLogic.setMuted(state, muted = true)
        assertNull(state.current)
        state = StatusNoticeLogic.setMuted(state, muted = false)
        assertNull(state.current)
        // The next fresh event shows normally again.
        state = StatusNoticeLogic.offer(
            state, notice("b", createdAtMs = 2_000L), nowMs = 2_000L
        )
        assertEquals("b", state.current?.id)
    }

    @Test
    fun mutingKeepsShowingActionNotice() {
        var state = StatusNoticeLogic.offer(
            StatusNoticeState(),
            notice("q", StatusNoticeKind.QUESTION),
            nowMs = 1_000L
        )
        state = StatusNoticeLogic.setMuted(state, muted = true)
        assertEquals("q", state.current?.id)
    }

    @Test
    fun dismissClearsPlainNoticeOnly() {
        var state = StatusNoticeLogic.offer(
            StatusNoticeState(), notice("a"), nowMs = 1_000L
        )
        state = StatusNoticeLogic.dismiss(state)
        assertNull(state.current)

        state = StatusNoticeLogic.offer(
            state,
            notice("p", StatusNoticeKind.NEEDS_PERMISSION, createdAtMs = 2_000L),
            nowMs = 2_000L
        )
        state = StatusNoticeLogic.dismiss(state)
        assertEquals("p", state.current?.id)
    }

    @Test
    fun pendingActionWinsOverPlainNoticeInTheSingleSlot() {
        val state = StatusNoticeLogic.offer(
            StatusNoticeState(), notice("working"), nowMs = 1_000L
        )
        val pending = notice("p", StatusNoticeKind.NEEDS_PERMISSION, createdAtMs = 1_500L)
        assertEquals(
            "p",
            StatusNoticeLogic.resolve(state, pendingAction = pending, nowMs = 2_000L)?.id
        )
        // Once answered (no longer pending) the plain notice may show
        // again only if it has not expired meanwhile.
        assertEquals(
            "working",
            StatusNoticeLogic.resolve(state, pendingAction = null, nowMs = 2_000L)?.id
        )
        assertNull(
            StatusNoticeLogic.resolve(
                state,
                pendingAction = null,
                nowMs = 1_000L + StatusNoticeLogic.VISIBLE_MS
            )
        )
    }

    @Test
    fun cleanDetailStripsMachineTags() {
        assertEquals(
            "يفكّر في الخطة",
            StatusNoticeLogic.cleanDetail("[AGENT_THINKING] يفكّر في الخطة")
        )
        assertEquals(
            "نفّذ أمراً",
            StatusNoticeLogic.cleanDetail("[TOOL] [COMMAND] نفّذ أمراً")
        )
        assertEquals("نص عادي", StatusNoticeLogic.cleanDetail("  نص عادي  "))
        assertEquals("", StatusNoticeLogic.cleanDetail("[AGENT_THINKING]"))
    }
}
