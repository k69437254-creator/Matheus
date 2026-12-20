package com.matheus.app

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.workshop.CardAction
import com.matheus.app.ai.workshop.FakeLinkGuard
import com.matheus.app.ai.workshop.InternalIdCleanup
import com.matheus.app.ai.workshop.KeyPoolSlots
import com.matheus.app.ai.workshop.KeyShareRequest
import com.matheus.app.ai.workshop.KeyShareScheduler
import com.matheus.app.ai.workshop.LeaderControl
import com.matheus.app.ai.workshop.MuteDecision
import com.matheus.app.ai.workshop.PooledKey
import com.matheus.app.ai.workshop.RichCard
import com.matheus.app.ai.workshop.RichCardType
import com.matheus.app.ai.workshop.UnmuteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch13To15Test {

    @Test fun confirmCardCarriesLiteralAction() {
        val card = RichCard(
            RichCardType.REPORT, "تأكيد النطاق وبدء الفحص",
            body = "النطاق example.com",
            options = listOf("تأكيد النطاق وبدء الفحص")
        )
        assertEquals(CardAction.CONFIRM_SCOPE_START_SCAN, card.effectiveAction())
        val explicit = card.copy(
            action = CardAction.CONFIRM_SCOPE_START_SCAN,
            actionArg = "example.com"
        )
        val roundTrip = RichCard.fromJson(explicit.toJson())
        assertEquals(CardAction.CONFIRM_SCOPE_START_SCAN, roundTrip?.action)
        assertEquals("example.com", roundTrip?.actionArg)
    }

    @Test fun fakeWorkshopLinkAndRouteTokenStripped() {
        val cleaned = FakeLinkGuard.clean(
            "افتح matheus.workshop/auth/scope-verify الآن"
        )
        assertFalse(cleaned.contains("matheus.workshop"))
        val noRoute = InternalIdCleanup.clean("أكّد [route.authorized.scope] هنا")
        assertFalse(noRoute.contains("route.authorized"))
    }

    @Test fun leaderAutoMutesRepeatOffenderAramLiftsInstantly() {
        val control = LeaderControl()
        val now = 1_000_000L
        assertEquals(null, control.recordOffense("groq", "تكرار", now))
        assertEquals(null, control.recordOffense("groq", "تكرار", now + 1000))
        val decision = control.recordOffense("groq", "تكرار", now + 2000)
        assertTrue(decision is MuteDecision.Allowed)
        assertTrue(control.isMuted("groq", now + 3000))
        val lifted = control.unmute("user:aram", "groq", now + 4000, "فتح آرام الكتم")
        assertTrue(lifted is UnmuteResult.Lifted)
        assertFalse(control.isMuted("groq", now + 5000))
    }

    @Test fun keyPoolSlotsIncludeTenGeminiKeys() {
        val pooled = (1..10).map {
            PooledKey(AiProvider.GEMINI, "pool-$it", "Gemini #$it")
        }
        val slots = KeyPoolSlots.slots(
            pooled = pooled,
            primaryKeyIds = mapOf(AiProvider.GEMINI to "default"),
            hasKey = { provider, _ -> provider == AiProvider.GEMINI },
            modelFor = { it.defaultModel },
            ownerFor = { null }
        )
        // Primary + 10 pooled Gemini keys.
        assertEquals(11, slots.count { it.provider == AiProvider.GEMINI })
        assertEquals(11, slots.map { it.slotId }.distinct().size)
    }

    @Test fun poolRotationAndFailoverAfterRateLimit() {
        val pooled = (1..3).map {
            PooledKey(AiProvider.GEMINI, "pool-$it", "Gemini #$it")
        }
        val slots = KeyPoolSlots.slots(
            pooled, mapOf(AiProvider.GEMINI to "default"),
            hasKey = { provider, _ -> provider == AiProvider.GEMINI },
            modelFor = { it.defaultModel },
            ownerFor = { "gemini" }
        )
        var now = 0L
        val scheduler = KeyShareScheduler(slots) { now }
        val usedKeyIds = mutableSetOf<String>()
        repeat(4) { i ->
            val decision = scheduler.acquire(
                KeyShareRequest(agentId = "agent$i", ownProvider = AiProvider.GEMINI)
            )
            assertTrue(decision.granted)
            usedKeyIds += decision.lease!!.keyId
            scheduler.recordUsage(decision.lease!!, 5000)
            scheduler.release(decision.lease!!)
            now += 1000
        }
        // Rotation spreads work over multiple pool keys, not one.
        assertTrue(usedKeyIds.size >= 2)
        // Failover: cool down every used key except prove a fresh lease
        // still grants from a remaining pool key.
        val first = scheduler.acquire(
            KeyShareRequest(agentId = "x", ownProvider = AiProvider.GEMINI)
        ).lease!!
        scheduler.recordRateLimit(first.provider, first.keyId)
        scheduler.release(first)
        val next = scheduler.acquire(
            KeyShareRequest(agentId = "y", ownProvider = AiProvider.GEMINI)
        )
        assertTrue(next.granted)
        assertFalse(next.lease!!.keyId == first.keyId)
    }
}
