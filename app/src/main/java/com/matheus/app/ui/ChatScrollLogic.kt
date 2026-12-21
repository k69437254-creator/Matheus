package com.matheus.app.ui

/**
 * Pure, unit-testable chat scroll decisions (no Compose/Android types).
 *
 * Rules:
 *  - While the user is reading older messages (scrolled up), arriving
 *    messages never move the list: the reading anchor is preserved and
 *    the arrivals are counted as unseen instead.
 *  - Auto-scroll to the bottom happens only when the user is already at
 *    the bottom (within [ChatScrollState.bottomThreshold] items of the
 *    last message) or when the new message is the user's own.
 *  - Tapping the "new messages" badge jumps to the bottom and zeroes
 *    the counter; scrolling to the bottom manually does the same.
 *
 * The caller feeds LazyListState values in ([ChatScrollLogic.onScroll])
 * and applies the returned [ChatScrollDecision]: [ScrollAction.STAY]
 * means "do not scroll", [ScrollAction.SCROLL_TO_BOTTOM] means
 * `listState.animateScrollToItem(decision.targetIndex)`.
 */
data class ChatScrollState(
    /** LazyListState.firstVisibleItemIndex. */
    val firstVisibleIndex: Int = 0,
    /** LazyListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index,
     *  or [firstVisibleIndex] when only the first index is known. */
    val lastVisibleIndex: Int = firstVisibleIndex,
    /** Total message count currently in the list. */
    val totalCount: Int = 0,
    /** Messages that arrived below while the user was reading above. */
    val unseenCount: Int = 0,
    /** Preserved reading position while unseen messages pile up below;
     *  null when the user is following the bottom. */
    val anchorIndex: Int? = null,
    /** How many items from the last one still count as "at the bottom". */
    val bottomThreshold: Int = ChatScrollLogic.DEFAULT_BOTTOM_THRESHOLD
) {
    val lastIndex: Int get() = (totalCount - 1).coerceAtLeast(0)

    /** True when the last message is visible or within the threshold. */
    val isAtBottom: Boolean
        get() = totalCount <= 0 ||
            lastVisibleIndex >= totalCount - 1 - bottomThreshold.coerceAtLeast(0)

    /** Show the floating "new messages" badge. */
    val showNewMessagesBadge: Boolean get() = unseenCount > 0 && !isAtBottom
}

enum class ScrollAction { STAY, SCROLL_TO_BOTTOM }

data class ChatScrollDecision(
    val action: ScrollAction,
    /** Item to scroll to when [action] is SCROLL_TO_BOTTOM, else null. */
    val targetIndex: Int?,
    val state: ChatScrollState
)

object ChatScrollLogic {

    const val DEFAULT_BOTTOM_THRESHOLD = 2

    /** Opening a chat: start pinned to the latest message. */
    fun initial(
        totalCount: Int,
        bottomThreshold: Int = DEFAULT_BOTTOM_THRESHOLD
    ): ChatScrollState {
        val total = totalCount.coerceAtLeast(0)
        val last = (total - 1).coerceAtLeast(0)
        return ChatScrollState(
            firstVisibleIndex = last,
            lastVisibleIndex = last,
            totalCount = total,
            bottomThreshold = bottomThreshold
        )
    }

    /** Threshold check on raw LazyList values. */
    fun isAtBottom(
        firstVisibleIndex: Int,
        totalCount: Int,
        lastVisibleIndex: Int = firstVisibleIndex,
        bottomThreshold: Int = DEFAULT_BOTTOM_THRESHOLD
    ): Boolean = totalCount <= 0 ||
        lastVisibleIndex >= totalCount - 1 - bottomThreshold.coerceAtLeast(0)

    /**
     * The user scrolled (or the list settled): record the position.
     * Reaching the bottom clears the unseen counter and the anchor;
     * scrolling up keeps both, with the anchor following the reader.
     */
    fun onScroll(
        state: ChatScrollState,
        firstVisibleIndex: Int,
        totalCount: Int = state.totalCount,
        lastVisibleIndex: Int = firstVisibleIndex
    ): ChatScrollState {
        val total = totalCount.coerceAtLeast(0)
        val last = (total - 1).coerceAtLeast(0)
        val first = firstVisibleIndex.coerceIn(0, last)
        val visibleLast = lastVisibleIndex.coerceIn(first, last)
        val atBottom = isAtBottom(first, total, visibleLast, state.bottomThreshold)
        return state.copy(
            firstVisibleIndex = first,
            lastVisibleIndex = visibleLast,
            totalCount = total,
            unseenCount = if (atBottom) 0 else state.unseenCount.coerceAtMost(total),
            anchorIndex = if (atBottom) null else first
        )
    }

    /**
     * Messages were appended (or the list otherwise changed size).
     * [sentByUser] is true when the newest message is the user's own.
     * The at-bottom test uses the position *before* the arrival, so a
     * burst of agent messages cannot push a bottom-following user out
     * of the threshold and stop the auto-scroll mid-burst.
     */
    fun onMessagesArrived(
        state: ChatScrollState,
        newTotalCount: Int,
        sentByUser: Boolean = false
    ): ChatScrollDecision {
        val total = newTotalCount.coerceAtLeast(0)
        val added = (total - state.totalCount).coerceAtLeast(0)
        val last = (total - 1).coerceAtLeast(0)

        if (added == 0) {
            // No growth (edit/delete/reorder): clamp, never scroll.
            val clamped = state.copy(
                totalCount = total,
                firstVisibleIndex = state.firstVisibleIndex.coerceIn(0, last),
                lastVisibleIndex = state.lastVisibleIndex.coerceIn(0, last),
                unseenCount = state.unseenCount.coerceAtMost(total),
                anchorIndex = state.anchorIndex?.coerceIn(0, last)
            )
            return ChatScrollDecision(ScrollAction.STAY, null, clamped)
        }

        return if (sentByUser || state.isAtBottom) {
            val next = state.copy(
                firstVisibleIndex = last,
                lastVisibleIndex = last,
                totalCount = total,
                unseenCount = 0,
                anchorIndex = null
            )
            ChatScrollDecision(ScrollAction.SCROLL_TO_BOTTOM, last, next)
        } else {
            // Reading above: hold the exact position, count the arrivals.
            val anchor = (state.anchorIndex ?: state.firstVisibleIndex)
                .coerceIn(0, last)
            val next = state.copy(
                totalCount = total,
                unseenCount = state.unseenCount + added,
                anchorIndex = anchor
            )
            ChatScrollDecision(ScrollAction.STAY, null, next)
        }
    }

    /** Badge tap: jump to the latest message and zero the counter. */
    fun onJumpToBottomClicked(state: ChatScrollState): ChatScrollDecision {
        val last = state.lastIndex
        val next = state.copy(
            firstVisibleIndex = last,
            lastVisibleIndex = last,
            unseenCount = 0,
            anchorIndex = null
        )
        return ChatScrollDecision(ScrollAction.SCROLL_TO_BOTTOM, last, next)
    }

    /** Arabic badge label, e.g. «رسالة جديدة», «٣ رسائل جديدة». */
    fun newMessagesLabel(unseenCount: Int): String = when {
        unseenCount <= 0 -> ""
        unseenCount == 1 -> "رسالة جديدة"
        unseenCount == 2 -> "رسالتان جديدتان"
        unseenCount in 3..10 -> "$unseenCount رسائل جديدة"
        else -> "$unseenCount رسالة جديدة"
    }
}
