package com.matheus.app

import com.matheus.app.ai.workshop.FakeLinkGuard
import com.matheus.app.ai.workshop.FakeLinkKind
import com.matheus.app.ai.workshop.RichCard
import com.matheus.app.ai.workshop.RichCardType
import com.matheus.app.ui.ChatScrollLogic
import com.matheus.app.ui.ChatScrollState
import com.matheus.app.ui.ScrollAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatScrollFakeLinkTest {

    // ---- Chat scroll logic ----

    @Test fun atBottomWithinThreshold() {
        // 20 messages, threshold 2: last visible 17..19 counts as bottom.
        assertTrue(ChatScrollLogic.isAtBottom(17, 20))
        assertTrue(ChatScrollLogic.isAtBottom(19, 20))
        assertFalse(ChatScrollLogic.isAtBottom(16, 20))
        assertFalse(ChatScrollLogic.isAtBottom(0, 20))
        assertTrue(ChatScrollLogic.isAtBottom(0, 0))
        // With a real last-visible index, first-visible may be far above.
        assertTrue(ChatScrollLogic.isAtBottom(10, 20, lastVisibleIndex = 19))
        assertFalse(ChatScrollLogic.isAtBottom(10, 20, lastVisibleIndex = 15))
    }

    @Test fun readingAbovePreservesPositionAndCountsUnseen() {
        var state = ChatScrollLogic.initial(20)
        state = ChatScrollLogic.onScroll(state, firstVisibleIndex = 3, totalCount = 20)
        assertFalse(state.isAtBottom)

        val first = ChatScrollLogic.onMessagesArrived(state, newTotalCount = 22)
        assertEquals(ScrollAction.STAY, first.action)
        assertNull(first.targetIndex)
        assertEquals(3, first.state.firstVisibleIndex)
        assertEquals(3, first.state.anchorIndex)
        assertEquals(2, first.state.unseenCount)
        assertTrue(first.state.showNewMessagesBadge)

        // Further arrivals accumulate without moving the anchor.
        val second = ChatScrollLogic.onMessagesArrived(first.state, newTotalCount = 25)
        assertEquals(ScrollAction.STAY, second.action)
        assertEquals(3, second.state.anchorIndex)
        assertEquals(5, second.state.unseenCount)
    }

    @Test fun autoScrollsOnlyWhenAtBottom() {
        val atBottom = ChatScrollLogic.initial(20)
        val decision = ChatScrollLogic.onMessagesArrived(atBottom, newTotalCount = 23)
        assertEquals(ScrollAction.SCROLL_TO_BOTTOM, decision.action)
        assertEquals(22, decision.targetIndex)
        assertEquals(0, decision.state.unseenCount)
        assertNull(decision.state.anchorIndex)

        // Just inside the threshold still follows the bottom.
        val nearBottom = ChatScrollLogic.onScroll(atBottom, 18, totalCount = 20)
        assertEquals(
            ScrollAction.SCROLL_TO_BOTTOM,
            ChatScrollLogic.onMessagesArrived(nearBottom, 21).action
        )
    }

    @Test fun ownMessageAlwaysScrollsToBottom() {
        var state = ChatScrollLogic.initial(20)
        state = ChatScrollLogic.onScroll(state, firstVisibleIndex = 2, totalCount = 20)
        state = ChatScrollLogic.onMessagesArrived(state, 24).state
        assertEquals(4, state.unseenCount)

        val sent = ChatScrollLogic.onMessagesArrived(state, 25, sentByUser = true)
        assertEquals(ScrollAction.SCROLL_TO_BOTTOM, sent.action)
        assertEquals(24, sent.targetIndex)
        assertEquals(0, sent.state.unseenCount)
        assertFalse(sent.state.showNewMessagesBadge)
    }

    @Test fun badgeTapJumpsToBottomAndZeroesCounter() {
        var state = ChatScrollLogic.initial(10)
        state = ChatScrollLogic.onScroll(state, firstVisibleIndex = 1, totalCount = 10)
        state = ChatScrollLogic.onMessagesArrived(state, 13).state
        assertEquals(3, state.unseenCount)
        assertEquals("3 رسائل جديدة", ChatScrollLogic.newMessagesLabel(state.unseenCount))

        val jump = ChatScrollLogic.onJumpToBottomClicked(state)
        assertEquals(ScrollAction.SCROLL_TO_BOTTOM, jump.action)
        assertEquals(12, jump.targetIndex)
        assertEquals(0, jump.state.unseenCount)
        assertNull(jump.state.anchorIndex)
        assertFalse(jump.state.showNewMessagesBadge)
    }

    @Test fun manualScrollToBottomClearsUnseenScrollingUpKeepsIt() {
        var state = ChatScrollLogic.initial(10)
        state = ChatScrollLogic.onScroll(state, firstVisibleIndex = 1, totalCount = 10)
        state = ChatScrollLogic.onMessagesArrived(state, 12).state
        assertEquals(2, state.unseenCount)

        val stillUp = ChatScrollLogic.onScroll(state, firstVisibleIndex = 4, totalCount = 12)
        assertEquals(2, stillUp.unseenCount)
        assertEquals(4, stillUp.anchorIndex)

        val bottom = ChatScrollLogic.onScroll(state, firstVisibleIndex = 11, totalCount = 12)
        assertEquals(0, bottom.unseenCount)
        assertNull(bottom.anchorIndex)
    }

    @Test fun noGrowthAndShrinkNeverScrollAndClamp() {
        val state = ChatScrollState(
            firstVisibleIndex = 9, lastVisibleIndex = 9,
            totalCount = 10, unseenCount = 3, anchorIndex = 9
        )
        val same = ChatScrollLogic.onMessagesArrived(state, newTotalCount = 10)
        assertEquals(ScrollAction.STAY, same.action)
        assertEquals(3, same.state.unseenCount)

        val shrunk = ChatScrollLogic.onMessagesArrived(state, newTotalCount = 4)
        assertEquals(ScrollAction.STAY, shrunk.action)
        assertEquals(3, shrunk.state.firstVisibleIndex)
        assertEquals(3, shrunk.state.anchorIndex)
        assertTrue(shrunk.state.unseenCount <= 4)
    }

    @Test fun newMessagesLabelPlurals() {
        assertEquals("", ChatScrollLogic.newMessagesLabel(0))
        assertEquals("رسالة جديدة", ChatScrollLogic.newMessagesLabel(1))
        assertEquals("رسالتان جديدتان", ChatScrollLogic.newMessagesLabel(2))
        assertEquals("5 رسائل جديدة", ChatScrollLogic.newMessagesLabel(5))
        assertEquals("15 رسالة جديدة", ChatScrollLogic.newMessagesLabel(15))
    }

    // ---- Fake link guard ----

    @Test fun removesInventedMatheusHostsAndPaths() {
        val result = FakeLinkGuard.sanitize(
            "افتح matheus.app/auth/scope ثم matheus.workspace/agents/noah لإكمال التفعيل."
        )
        assertEquals("افتح ثم لإكمال التفعيل.", result.text)
        assertEquals(
            listOf("matheus.app/auth/scope", "matheus.workspace/agents/noah"),
            result.removed.map { it.removed }
        )
        assertTrue(result.removed.all { it.kind == FakeLinkKind.FAKE_HOST })
        assertTrue(result.changed)
    }

    @Test fun removesBracketedAndBareInternalRoutes() {
        val result = FakeLinkGuard.sanitize(
            "راجع [route.authorized.scope] أو route.provider.key قبل المتابعة"
        )
        assertEquals("راجع أو قبل المتابعة", result.text)
        assertEquals(
            listOf("[route.authorized.scope]", "route.provider.key"),
            result.removed.map { it.removed }
        )
        assertTrue(result.removed.all { it.kind == FakeLinkKind.INTERNAL_ROUTE })
    }

    @Test fun removesFakeSchemesMarkdownTargetsAndInternalPaths() {
        val result = FakeLinkGuard.sanitize(
            "سجّل من [صفحة الدخول](https://matheus.app/auth) أو matheus://auth/scope " +
                "أو /auth/scope مباشرة"
        )
        assertEquals("سجّل من صفحة الدخول أو أو مباشرة", result.text)
        assertEquals(
            listOf("https://matheus.app/auth", "matheus://auth/scope", "/auth/scope"),
            result.removed.map { it.removed }
        )
        assertEquals(FakeLinkKind.FAKE_SCHEME, result.removed[1].kind)
        assertEquals(FakeLinkKind.INTERNAL_PATH, result.removed[2].kind)
    }

    @Test fun keepsOfficialLinksByteForByte() {
        val text = "سجّل على https://github.com/login ثم أنشئ مفتاحاً من " +
            "https://platform.openai.com/api-keys أو https://console.anthropic.com " +
            "أو https://aistudio.google.com/apikey أو https://console.x.ai " +
            "والمستودع https://github.com/k69437254-creator/Matheus جاهز."
        val result = FakeLinkGuard.sanitize(text)
        assertEquals(text, result.text)
        assertTrue(result.removed.isEmpty())
        assertFalse(result.changed)
        assertTrue(FakeLinkGuard.isOfficialLink("https://api.github.com/repos"))
        assertTrue(FakeLinkGuard.isOfficialLink("github.com/login"))
        assertFalse(FakeLinkGuard.isOfficialLink("https://en.wikipedia.org/wiki/X"))
    }

    @Test fun keepsOtherRealLinksAndRealDeployments() {
        val text = "راجع https://en.wikipedia.org/wiki/Frida و https://matheus.github.io/docs"
        val result = FakeLinkGuard.sanitize(text)
        assertEquals(text, result.text)
        assertTrue(result.removed.isEmpty())
        assertFalse(FakeLinkGuard.isFakeLink("https://en.wikipedia.org/wiki/Frida"))
        // A path segment inside a real URL is not a fake host.
        assertEquals(
            "https://github.com/someone/matheus.app",
            FakeLinkGuard.clean("https://github.com/someone/matheus.app")
        )
    }

    @Test fun mixedTextKeepsOfficialAndDropsFake() {
        val result = FakeLinkGuard.sanitize(
            "المفتاح من https://console.groq.com/keys وبعدها فعّل من matheus.app/providers/groq."
        )
        assertEquals("المفتاح من https://console.groq.com/keys وبعدها فعّل من.", result.text)
        assertEquals(listOf("matheus.app/providers/groq"), result.removed.map { it.removed })
    }

    @Test fun isFakeLinkClassification() {
        assertTrue(FakeLinkGuard.isFakeLink("matheus.app/auth/scope"))
        assertTrue(FakeLinkGuard.isFakeLink("https://www.matheus.workspace/x"))
        assertTrue(FakeLinkGuard.isFakeLink("[route.authorized.scope]"))
        assertTrue(FakeLinkGuard.isFakeLink("route.provider.key"))
        assertTrue(FakeLinkGuard.isFakeLink("/workspace/agents"))
        // Fake host hiding behind a real-looking prefix is still fake.
        assertTrue(FakeLinkGuard.isFakeLink("https://github.com.matheus.app/login"))
        assertFalse(FakeLinkGuard.isFakeLink("https://github.com/login"))
        assertFalse(FakeLinkGuard.isFakeLink("https://platform.deepseek.com/api_keys"))
    }

    @Test fun sanitizeCardDropsFakeUrlAndCleansText() {
        val fake = FakeLinkGuard.sanitizeCard(
            RichCard(
                RichCardType.ACCOUNT_CONNECT,
                title = "توصيل الحساب",
                body = "افتح matheus.app/auth/scope وسجّل بنفسك",
                url = "https://matheus.app/auth/scope"
            )
        )
        assertNull(fake.card.url)
        assertEquals("افتح وسجّل بنفسك", fake.card.body)
        assertEquals(2, fake.removed.size)

        val official = FakeLinkGuard.sanitizeCard(
            RichCard(
                RichCardType.ACCOUNT_CONNECT,
                title = "توصيل GitHub",
                body = "سجّل بنفسك على الموقع الرسمي",
                url = "https://github.com/login"
            )
        )
        assertEquals("https://github.com/login", official.card.url)
        assertTrue(official.removed.isEmpty())
    }
}
