package com.matheus.app

import com.matheus.app.ai.MatheuxConversation
import com.matheus.app.ai.MatheuxConversationCodec
import com.matheus.app.ai.MatheuxMessage
import com.matheus.app.ai.workshop.ActivityFeed
import com.matheus.app.ai.workshop.AddresseeRouter
import com.matheus.app.ai.workshop.ChatContextGuard
import com.matheus.app.ai.workshop.DEFAULT_USER_ID
import com.matheus.app.ai.workshop.DeliverableClassifier
import com.matheus.app.ai.workshop.DeliverableKind
import com.matheus.app.ai.workshop.OrderKind
import com.matheus.app.ai.workshop.OrderRouter
import com.matheus.app.ai.workshop.PrivateChatKind
import com.matheus.app.ai.workshop.PrivateChatStore
import com.matheus.app.ai.workshop.SpeechText
import com.matheus.app.ai.workshop.UserNameRules
import com.matheus.app.ai.workshop.VoiceProfiles
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopCodec
import com.matheus.app.ai.workshop.WorkshopMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Batch 14 (Aram's evening batch, 2026-12-20 live-phone evidence). */
class Batch14Test {

    private val agents = WorkshopAgents.all
    private val rose = agents.first { it.arabicName == "روز" }
    private val matheux = agents.first { it.isLeader }

    // ---- Item 8: named agent replies alone ----
    @Test
    fun namedAgentIsSingleAddressee() {
        assertEquals(
            rose.id,
            AddresseeRouter.singleAddressee("روز راسليني خاص", agents)?.id
        )
        assertEquals(
            rose.id,
            AddresseeRouter.singleAddressee("يا روز ما رأيك؟", agents)?.id
        )
        assertEquals(
            rose.id,
            AddresseeRouter.singleAddressee("@rose تعالي", agents)?.id
        )
    }

    @Test
    fun passingMentionDoesNotHijackRouting() {
        assertNull(
            AddresseeRouter.singleAddressee("ماذا قال كريتوس أمس؟", agents)
        )
        assertNull(AddresseeRouter.singleAddressee("مرحبا بالجميع", agents))
    }

    // ---- Items 4/5/9/14: orders execute, discussion only when asked ----
    @Test
    fun explicitOrdersClassifyAsExecute() {
        assertEquals(OrderKind.EXECUTE, OrderRouter.classify("نفّذوا"))
        assertEquals(
            OrderKind.EXECUTE,
            OrderRouter.classify("اتفقنا، الآن نفّذوا العمل")
        )
        assertEquals(
            OrderKind.EXECUTE,
            OrderRouter.classify("قوموا بإنشاء موقع لي")
        )
        assertEquals(
            OrderKind.EXECUTE,
            OrderRouter.classify("ابحثوا في الإنترنت عن أخبار اليوم")
        )
        assertEquals(
            OrderKind.EXECUTE,
            OrderRouter.classify("روز راسليني خاص")
        )
    }

    @Test
    fun discussionAndQuestionClassifySeparately() {
        assertEquals(
            OrderKind.DISCUSS,
            OrderRouter.classify("ناقشوا فكرة تطبيق جديد")
        )
        assertEquals(
            OrderKind.QUESTION,
            OrderRouter.classify("ما هو Frida؟")
        )
        assertTrue(OrderRouter.isPrivateChatRequest("روز راسليني خاص"))
        assertFalse(OrderRouter.isPrivateChatRequest("روز ما رأيك؟"))
    }

    // ---- Items 6/11: private chat is not the group ----
    @Test
    fun absentTagsAndInternalTokensAreStripped() {
        val dirty = "@rose @kratos اسمعوا [tool.internet] [section.plan] مرحبا"
        val clean = ChatContextGuard.stripAbsentTags(
            dirty, setOf(matheux.id), agents
        )
        assertFalse(clean.contains("@rose"))
        assertFalse(clean.contains("@kratos"))
        assertFalse(clean.contains("[tool"))
        assertFalse(clean.contains("[section"))
        assertTrue(clean.contains("مرحبا"))
    }

    @Test
    fun cleanPrivateReplyRemovesRawCard() {
        val dirty = "تمام 🌹\n```card\n{\"type\":\"report\"}\n```"
        val clean = ChatContextGuard.cleanPrivateReply(
            dirty, rose, null, agents
        )
        assertFalse(clean.contains("```"))
        assertFalse(clean.contains("card"))
    }

    // ---- Item 1: distinct gender-aware voices, clean speech ----
    @Test
    fun everyAgentHasDistinctVoiceProfile() {
        val profiles = agents.map { VoiceProfiles.forAgent(it) }
        assertEquals(agents.size, profiles.distinct().size)
        val females = agents.filter { it.isFemale }
            .map { VoiceProfiles.forAgent(it).pitch }
        val males = agents.filter { !it.isFemale }
            .map { VoiceProfiles.forAgent(it).pitch }
        assertTrue(females.min() > males.max())
    }

    @Test
    fun speechTextIsCleanForTts() {
        val clean = SpeechText.cleanForSpeech(
            "**مرحبا** 😂 https://example.com [tool.internet] `code`"
        )
        assertFalse(clean.contains("http"))
        assertFalse(clean.contains("*"))
        assertFalse(clean.contains("[tool"))
        assertTrue(clean.contains("مرحبا"))
    }

    // ---- Item 12: real deliverable picking ----
    @Test
    fun deliverablesPreferApkThenWebsite() {
        val picked = DeliverableClassifier.pickDeliverables(
            listOf(
                "shared/notes.md" to 500L,
                "shared/index.html" to 2_000L,
                "shared/app-debug.apk" to 90_000_000L,
                "project.json" to 300L,
                "shared/run.log" to 100L
            )
        )
        assertEquals(DeliverableKind.APK, picked[0].kind)
        assertEquals(DeliverableKind.WEBSITE, picked[1].kind)
        assertTrue(picked.none { it.name == "project.json" })
        assertTrue(picked.none { it.name.endsWith(".log") })
        assertEquals(
            "application/vnd.android.package-archive",
            DeliverableClassifier.classify("x.apk", 1).mimeType
        )
    }

    // ---- Item 16: activity feed is lively but rate-limited ----
    @Test
    fun activityFeedRateLimitsAndDedupes() {
        var state = ActivityFeed.State()
        val (s1, line1) = ActivityFeed.offer(state, "بدأ العمل", 100_000L)
        assertNotNull(line1)
        state = s1
        // Too soon + duplicate are both suppressed.
        assertNull(ActivityFeed.offer(state, "بدأ العمل", 101_000L).second)
        assertNull(ActivityFeed.offer(state, "حدث آخر", 105_000L).second)
        assertNotNull(
            ActivityFeed.offer(state, "حدث آخر", 100_000L + 21_000L).second
        )
    }

    // ---- Item 7: confirmed user name ----
    @Test
    fun userNameValidation() {
        assertEquals("آرام", UserNameRules.validate("  آرام "))
        assertEquals("Aram Aoyal", UserNameRules.validate("Aram   Aoyal"))
        assertNull(UserNameRules.validate("أ"))
        assertNull(UserNameRules.validate("اسم123"))
        assertNull(UserNameRules.validate("<script>"))
        assertTrue(UserNameRules.promptLine("آرام").contains("آرام"))
    }

    // ---- Items 1/4/12: message codec keeps new fields, old JSON ok ----
    @Test
    fun workshopCodecRoundTripsVoiceFileAndResolvedCard() {
        val msg = WorkshopMessage(
            authorId = rose.id, text = "",
            voiceTranscript = "مرحبا", voiceDurationSec = 7,
            voiceAudioPath = "/data/voice/rose.m4a",
            voicePeaks = listOf(10, 50, 90),
            filePath = "/data/shared/index.html",
            fileName = "index.html", fileMime = "text/html",
            fileSizeBytes = 2_048L,
            cardResolvedAr = "✅ آرام: موافق"
        )
        val decoded = WorkshopCodec.decode(WorkshopCodec.encode(listOf(msg)))
        assertEquals(1, decoded.size)
        val back = decoded[0]
        assertEquals("/data/voice/rose.m4a", back.voiceAudioPath)
        assertEquals(listOf(10, 50, 90), back.voicePeaks)
        assertEquals("index.html", back.fileName)
        assertEquals(2_048L, back.fileSizeBytes)
        assertEquals("✅ آرام: موافق", back.cardResolvedAr)
    }

    @Test
    fun workshopCodecDecodesLegacyJson() {
        val legacy = """[{"id":"1","authorId":"user","text":"مرحبا","createdAt":5}]"""
        val decoded = WorkshopCodec.decode(legacy)
        assertEquals(1, decoded.size)
        assertNull(decoded[0].voiceAudioPath)
        assertNull(decoded[0].filePath)
    }

    @Test
    fun matheuxCodecRoundTripsVoiceNote() {
        val conv = MatheuxConversation(
            projectId = null, sessionId = null,
            messages = listOf(
                MatheuxMessage(
                    role = "user", text = "نفّذ",
                    voiceAudioPath = "/data/voice/aram.m4a",
                    voiceDurationSec = 4,
                    voicePeaks = listOf(20, 80)
                )
            )
        )
        val back = MatheuxConversationCodec.decode(
            MatheuxConversationCodec.encode(conv)
        )
        assertEquals("/data/voice/aram.m4a", back.messages[0].voiceAudioPath)
        assertEquals(4, back.messages[0].voiceDurationSec)
        assertEquals(listOf(20, 80), back.messages[0].voicePeaks)
    }

    // ---- Item 15: Aram sees agents' private chats ----
    @Test
    fun aramSeesAgentAgentPrivateChats() {
        val store = PrivateChatStore()
        val other = agents.first { it.id != rose.id && !it.isLeader }
        val opened = store.openChat(
            rose.id, other.id, PrivateChatKind.NECESSITY,
            "تنسيق عمل", 1_000L
        )
        assertTrue(opened is com.matheus.app.ai.workshop.OpenChatResult.Opened)
        val visible = store.chatsVisibleTo(DEFAULT_USER_ID)
        assertEquals(1, visible.size)
        // Publication to group still needs both consents.
        assertFalse(store.canPublishToGroup(visible[0]))
    }
}
