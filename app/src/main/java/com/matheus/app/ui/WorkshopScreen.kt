package com.matheus.app.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ApkReport
import com.matheus.app.FridaEngine
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.MatheuxTask
import com.matheus.app.ai.MatheuxTaskRepository
import com.matheus.app.ai.AgentAvatar
import com.matheus.app.ai.SystemReportSettings
import com.matheus.app.ai.WorkshopGroupAvatar
import com.matheus.app.ai.WorkshopGroupInfo
import com.matheus.app.ai.WorkshopPanel
import com.matheus.app.ai.catalog.AppCatalog
import com.matheus.app.ai.internet.InternetScope
import com.matheus.app.ai.computer.AgentActivityBus
import com.matheus.app.ai.computer.ComputerEventKind
import com.matheus.app.ai.computer.EventStatus
import com.matheus.app.ai.computer.SocialMemory
import com.matheus.app.ai.workshop.AgentAvailability
import com.matheus.app.ai.workshop.AutonomousDiscussion
import com.matheus.app.ai.workshop.AutonomyStore
import com.matheus.app.ai.workshop.AutonomyTrigger
import com.matheus.app.ai.ProviderReadinessStore
import com.matheus.app.ai.workshop.BulkKeyIntake
import com.matheus.app.ai.workshop.ExecutionIntent
import com.matheus.app.ai.workshop.ExecutionPlanner
import com.matheus.app.ai.workshop.KeyPoolStore
import com.matheus.app.ai.workshop.PendingKind
import com.matheus.app.ai.workshop.PermissionGate
import com.matheus.app.ai.workshop.ProviderWorkshopRunner
import com.matheus.app.ai.workshop.WorkshopEngine
import com.matheus.app.ai.workshop.WorkshopExecutionPlan
import com.matheus.app.ai.workshop.WorkshopLimits
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopMessage
import com.matheus.app.ai.workshop.AgentDirectives
import com.matheus.app.ai.workshop.AgentPersona
import com.matheus.app.ai.workshop.DEFAULT_USER_ID
import com.matheus.app.ai.workshop.LeaderControl
import com.matheus.app.ai.workshop.MuteDecision
import com.matheus.app.ai.workshop.PrivateChatKind
import com.matheus.app.ai.workshop.PrivateChatResult
import com.matheus.app.ai.workshop.PrivateChatStore
import com.matheus.app.ai.workshop.OpenChatResult
import com.matheus.app.ai.workshop.SessionResult
import com.matheus.app.ai.workshop.UnmuteResult
import com.matheus.app.ai.workshop.VoteResult
import com.matheus.app.ai.workshop.WorkshopReaction
import com.matheus.app.ai.workshop.LoginRequest
import com.matheus.app.ai.workshop.LoginRequestDetector
import com.matheus.app.ai.workshop.PlanImageModel
import com.matheus.app.ai.workshop.PlanImageRenderer
import com.matheus.app.ai.workshop.WorkshopPlanExecutor
import com.matheus.app.ai.workshop.WorkshopRepository
import com.matheus.app.ai.workshop.WorkshopPromptEnrichment
import com.matheus.app.ai.workshop.parallelWorkshopExecutor
import com.matheus.app.ai.workshop.workshopAvailability
import com.matheus.app.background.AssistantNotifications
import com.matheus.app.buildInternetRunner
import com.matheus.app.executeCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private val WsBg = Color(0xFF07120E)
private val WsPanel = Color(0xFF10201A)
private val WsGold = Color(0xFFC9A44C)
private val WsGoldSoft = Color(0xFF8A7134)
private val WsSilver = Color(0xFFF2EFE6)
private val WsMuted = Color(0xFF9DB4A8)
private val WsAccent = Color(0xFF1DBE8B)
private val WsWarn = Color(0xFFFFD08A)

private const val WORKSHOP_ID = "main-workshop"

/**
 * Agents workshop as a WhatsApp-style group chat: one compact group
 * header (tap it for group info — members, readiness, models, and
 * each agent's computer/memory), clean bubbles, a slim pinned-task
 * bar, one single status notice at the top, and a pill composer. [WorkshopPanel]
 * stays bound to the real discussion engine, file persistence, and
 * plan execution through the app's actual tools; the ordered task is
 * pinned and the execution report lands back in the conversation.
 * Agents without a saved key show their real state in group info and
 * the user is routed to Settings — no invented replies.
 */
@Composable
fun WorkshopScreen(
    report: ApkReport?,
    frida: FridaEngine?,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val vault = remember(context) { ApiKeyVault(context) }
    val settings = remember(context) { MatheuxSettingsStore(context) }
    val repository = remember(context) { WorkshopRepository(context) }
    val taskRepository = remember(context) { MatheuxTaskRepository(context) }
    val scope = rememberCoroutineScope()
    val stopFlag = remember { AtomicBoolean(false) }
    // Aram's mid-work messages: shown immediately, drained by the
    // discussion engine before the next agent turn (never lost, work
    // not cancelled unless he explicitly stops it).
    val interjectionQueue = remember {
        java.util.concurrent.ConcurrentLinkedQueue<WorkshopMessage>()
    }
    // One live in-chat login card at a time (never stacked).
    var loginRequest by remember { mutableStateOf<LoginRequest?>(null) }
    var loginMinimized by remember { mutableStateOf(false) }
    var loginWebViewOpen by remember { mutableStateOf(false) }

    var availability by remember { mutableStateOf<List<AgentAvailability>>(emptyList()) }
    var messages by remember { mutableStateOf<List<WorkshopMessage>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var pinnedTask by remember { mutableStateOf<MatheuxTask?>(null) }
    // Agent whose live computer screen overlays the workshop (null = chat).
    var computerAgentId by remember { mutableStateOf<String?>(null) }
    // Group-info overlay (members/readiness) above the chat.
    var showGroupInfo by remember { mutableStateOf(false) }
    // Live «فلان يستعمل الكمبيوتر…» line for the group header,
    // reported by the activity strip; null when nobody is working.
    var activitySummary by remember { mutableStateOf<String?>(null) }
    // Agent writing right now, reported by the discussion engine.
    var typingAgent by remember { mutableStateOf<com.matheus.app.ai.workshop.AgentPersona?>(null) }
    var dismissedStatus by remember { mutableStateOf("") }
    // Mute for the single agent-status notice, saved in preferences so
    // آرام's choice survives restarts. Permission/question requests
    // still surface while muted (they wait for his answer).
    val uiPrefs = remember(context) {
        context.getSharedPreferences("workshop_ui", Context.MODE_PRIVATE)
    }
    var statusMuted by remember {
        mutableStateOf(uiPrefs.getBoolean("status_notice_muted", false))
    }
    fun toggleStatusMuted() {
        statusMuted = !statusMuted
        uiPrefs.edit().putBoolean("status_notice_muted", statusMuted).apply()
    }
    // Leader control (mute/session/vote) + private chats, persisted.
    var leaderTick by remember { mutableIntStateOf(0) }
    val leaderControl = remember(context) {
        uiPrefs.getString("leader_control", null)?.let {
            runCatching { LeaderControl.fromJson(it) }.getOrNull()
        } ?: LeaderControl()
    }
    val privateStore = remember(context) {
        uiPrefs.getString("private_chats", null)?.let {
            runCatching { PrivateChatStore.fromJson(it) }.getOrNull()
        } ?: PrivateChatStore()
    }
    var showPrivateChats by remember { mutableStateOf(false) }
    var showVoiceCall by remember { mutableStateOf(false) }
    var openPrivateChatId by remember { mutableStateOf<String?>(null) }
    fun saveLeaderPrivate() {
        uiPrefs.edit()
            .putString("leader_control", leaderControl.toJson())
            .putString("private_chats", privateStore.toJson())
            .apply()
        leaderTick++
    }

    LaunchedEffect(Unit) {
        val (loadedMessages, loadedAvailability, loadedPinned) = withContext(Dispatchers.IO) {
            Triple(
                repository.load(WORKSHOP_ID),
                workshopAvailability(context, vault, settings),
                runCatching { taskRepository.pinned(WORKSHOP_ID).firstOrNull() }.getOrNull()
            )
        }
        messages = loadedMessages
        availability = loadedAvailability
        pinnedTask = loadedPinned
    }

    val readyAgents = availability.filter { it.ready }.map { it.agent }
    val discussionPlan = remember(messages) {
        ExecutionPlanner.fromDiscussion("خطة ورشة الوكلاء", messages)
    }
    val executableSteps = discussionPlan.steps.count { it.executable }

    fun persist(updated: List<WorkshopMessage>) {
        messages = updated
        scope.launch(Dispatchers.IO) { runCatching { repository.save(WORKSHOP_ID, updated) } }
    }

    fun appendSystem(text: String, base: List<WorkshopMessage> = messages) {
        persist(base + WorkshopMessage(authorId = "system", text = text))
    }

    fun agentName(id: String): String = when (id) {
        DEFAULT_USER_ID, "user" -> com.matheus.app.ai.UserIdentity.name
        "system" -> "النظام"
        else -> WorkshopAgents.byId(id)?.arabicName ?: id
    }

    // Batch 14 item 16: lively workshop from REAL events only,
    // rate-limited so it never becomes spam (ActivityFeed logic).
    var activityState by remember {
        mutableStateOf(com.matheus.app.ai.workshop.ActivityFeed.State())
    }
    fun postActivity(line: String) {
        val (next, toPost) = com.matheus.app.ai.workshop.ActivityFeed.offer(
            activityState, line, System.currentTimeMillis()
        )
        activityState = next
        if (toPost != null) appendSystem(toPost)
    }

    /**
     * One sanitized private-chat reply from [agent] (batch 14 items
     * 6/10/11): no raw cards, no tags of absent colleagues, no
     * internal tokens, correct private context (not the group).
     */
    suspend fun privateAgentReply(
        chatId: String,
        agent: AgentPersona,
        peerLabel: String,
        peer: AgentPersona?
    ): Boolean {
        val chat = privateStore.chat(chatId) ?: return false
        val userName = com.matheus.app.ai.UserIdentity.name
        val prompt = buildString {
            appendLine(
                "أنت الآن في محادثة خاصة 1:1 مع $peerLabel فقط " +
                    "(${chat.kind.labelAr}: ${chat.topic}). هذه ليست " +
                    "المجموعة: لا تعمل تاك لأي زميل غائب، ولا توزّع " +
                    "مهام على آخرين، ولا تذكر رموزاً داخلية. " +
                    "ما يقال هنا يراه $userName من «محادثات خاصة» " +
                    "ولا يُنشر في المجموعة دون موافقة الطرفين. " +
                    "رد طبيعياً باختصار وبشخصيتك، وإن احتجت قرار " +
                    "$userName قل ذلك صراحة."
            )
            appendLine("سجل المحادثة الخاصة:")
            chat.messages.takeLast(12).forEach {
                appendLine("${agentName(it.authorId)}: ${it.text}")
            }
        }
        val reply = withContext(Dispatchers.IO) {
            ProviderWorkshopRunner(
                AiProviderClient(vault), settings, context = context
            ).reply(agent, agent.systemPrompt(), prompt)
        }
        val raw = reply.getOrNull() ?: return false
        val directives = com.matheus.app.ai.workshop.DirectiveParser.parse(
            raw, agent.id, emptySet()
        )
        val clean = com.matheus.app.ai.workshop.ChatContextGuard.cleanPrivateReply(
            directives.cleanText, agent, peer, WorkshopAgents.all
        )
        if (clean.isBlank() && directives.richCard == null) return false
        privateStore.sendMessage(
            chatId,
            com.matheus.app.ai.workshop.PrivateMessage(
                authorId = agent.id,
                text = clean.take(2000),
                atMs = System.currentTimeMillis(),
                richCard = directives.richCard?.let {
                    com.matheus.app.ai.workshop.FakeLinkGuard.sanitizeCard(it).card
                }
            )
        )
        saveLeaderPrivate()
        return true
    }

    /**
     * Bounded agent↔agent private exchange (batch 14 items 10/15):
     * the peer actually replies, they converse a few turns, then a
     * short activity line lands in the group. Aram can read it all.
     */
    fun runPeerPrivateExchange(
        chatId: String,
        initiator: AgentPersona,
        peerId: String,
        reason: String
    ) {
        val peer = WorkshopAgents.byId(peerId) ?: return
        scope.launch {
            var speaker = peer
            var other = initiator
            var turns = 0
            while (turns < 4) {
                val ok = privateAgentReply(
                    chatId, speaker, other.arabicName, other
                )
                if (!ok) break
                turns++
                val tmp = speaker; speaker = other; other = tmp
            }
            if (turns > 0) {
                postActivity(
                    com.matheus.app.ai.workshop.ActivityFeed.privateOpened(
                        initiator.arabicName, peer.arabicName
                    )
                )
            }
        }
    }

    // Batch 14 item 1: synthesize real audio files for agent voice
    // notes as they land (once per message); the bubble then plays
    // the file, transcript stays hidden.
    val voiceSynthAttempted = remember { mutableSetOf<String>() }
    LaunchedEffect(messages) {
        val pending = messages.filter {
            it.voiceTranscript != null && it.voiceAudioPath == null &&
                it.id !in voiceSynthAttempted && it.agent != null
        }
        for (msg in pending) {
            voiceSynthAttempted += msg.id
            val agent = msg.agent ?: continue
            val synth = withContext(Dispatchers.IO) {
                VoiceNoteStore.synthesizeAgentVoice(
                    context, agent, msg.voiceTranscript.orEmpty(), msg.id
                )
            }
            if (synth != null) {
                persist(messages.map {
                    if (it.id == msg.id) it.copy(
                        voiceAudioPath = synth.file.absolutePath,
                        voiceDurationSec = synth.durationSec,
                        voicePeaks = synth.peaks
                    ) else it
                })
            }
        }
    }

    /** Apply leader/private directives an agent emitted in its reply. */
    fun onAgentDirective(agent: AgentPersona, directives: AgentDirectives) {
        val now = System.currentTimeMillis()
        directives.muteHandle?.let { handle ->
            val target = WorkshopAgents.byHandle(handle)
            if (target != null && agent.isLeader) {
                when (val decision = leaderControl.mute(
                    agent.id, target.id,
                    directives.muteMinutes.coerceAtLeast(1).toLong(),
                    directives.muteReason.ifBlank { "قرار القائد لتنظيم العمل" },
                    now
                )) {
                    is MuteDecision.Allowed -> appendSystem(decision.announcementAr)
                    is MuteDecision.Blocked ->
                        appendSystem("تعذّر الكتم: ${decision.reasonAr}")
                }
                saveLeaderPrivate()
            }
        }
        directives.unmuteHandle?.let { handle ->
            val target = WorkshopAgents.byHandle(handle)
            if (target != null && agent.isLeader) {
                when (val result = leaderControl.unmute(
                    agent.id, target.id, now, "رفع القائد الكتم"
                )) {
                    is UnmuteResult.Lifted -> appendSystem(result.announcementAr)
                    is UnmuteResult.Denied ->
                        appendSystem("تعذّر رفع الكتم: ${result.reasonAr}")
                }
                saveLeaderPrivate()
            }
        }
        directives.voteUnmuteHandle?.let { handle ->
            val target = WorkshopAgents.byHandle(handle)
            if (target != null) {
                when (val result = leaderControl.proposeUnmuteVote(
                    agent.id, target.id, "طلب ${agent.arabicName} رفع كتم زميله",
                    WorkshopAgents.all.map { it.id }, now
                )) {
                    is VoteResult.Proposed -> {
                        appendSystem(result.card.summaryAr)
                        // Real votes: every eligible ready agent votes
                        // from its relationship/temperament, recorded
                        // one by one in the same store.
                        val social = SocialMemory.load(context)
                        result.vote.eligibleVoters.forEach { voterId ->
                            val voter = WorkshopAgents.byId(voterId)
                            val rel = social.between(voterId, target.id)
                            val approve = voter != null &&
                                ((rel?.affinity ?: 0) + (rel?.trust ?: 0) >= 0 ||
                                    voter.temperament.expressiveness > 0.6)
                            leaderControl.castVote(
                                voterId, result.vote.id, approve,
                                System.currentTimeMillis()
                            )
                        }
                        leaderControl.openVoteFor(target.id)?.let { vote ->
                            appendSystem(
                                "نتيجة التصويت الحقيقية على رفع كتم " +
                                    "${target.arabicName}: مع ${vote.yesCount}، " +
                                    "ضد ${vote.noCount} (المطلوب ${vote.majorityNeeded})."
                            )
                        } ?: appendSystem(
                            "حُسم التصويت على كتم ${target.arabicName} ورُفع الكتم بالأغلبية."
                        )
                    }
                    is VoteResult.Rejected ->
                        appendSystem("تعذّر بدء التصويت: ${result.reasonAr}")
                    is VoteResult.Cast -> Unit
                }
                saveLeaderPrivate()
            }
        }
        directives.sessionAction?.let { action ->
            if (agent.isLeader) {
                val result = when (action) {
                    "start" -> leaderControl.startSession(agent.id, "جلسة الورشة", now)
                    "pause" -> leaderControl.pauseSession(agent.id, now)
                    "resume" -> leaderControl.resumeSession(agent.id, now)
                    else -> leaderControl.endSession(agent.id, "قرار القائد", now)
                }
                when (result) {
                    is SessionResult.Ok -> appendSystem(result.announcementAr)
                    is SessionResult.Rejected ->
                        appendSystem("تعذّر إجراء الجلسة: ${result.reasonAr}")
                }
                saveLeaderPrivate()
            }
        }
        directives.privateChatWith?.let { with ->
            val peerId = if (with == "aram" || with == "user") DEFAULT_USER_ID
                else WorkshopAgents.byHandle(with.removePrefix("@"))?.id
            if (peerId != null && peerId != agent.id) {
                val reason = directives.privateChatReason
                    .ifBlank { "موضوع خاص يحتاج نقاشاً على انفراد" }
                val kind = when {
                    reason.contains("تحرش") -> PrivateChatKind.HARASSMENT_COMPLAINT
                    reason.contains("مزعج") || reason.contains("أسلوب") ->
                        PrivateChatKind.ANNOYING_STYLE
                    reason.contains("فكرة") -> PrivateChatKind.IDEA
                    else -> PrivateChatKind.NECESSITY
                }
                when (val opened = privateStore.openChat(
                    agent.id, peerId, kind, reason, now
                )) {
                    is OpenChatResult.Opened -> {
                        // Seed addressed to the ACTUAL peer (batch 14
                        // items 10/15: agent↔agent chats were seeded
                        // as if to Aram and never conversed).
                        privateStore.sendMessage(
                            opened.chat.id, agent.id,
                            "${agentName(peerId)}، أريد أكلمك على انفراد: $reason", now
                        )
                        appendSystem(
                            "📩 ${agent.arabicName} فتح محادثة خاصة مع " +
                                "${agentName(peerId)} (${kind.labelAr}). " +
                                "تستطيع رؤيتها من «محادثات خاصة»."
                        )
                        if (peerId != DEFAULT_USER_ID) {
                            runPeerPrivateExchange(opened.chat.id, agent, peerId, reason)
                        }
                        AssistantNotifications.notifyAssistantMessage(
                            context, "محادثة خاصة جديدة",
                            "${agent.arabicName}: $reason"
                        )
                    }
                    is OpenChatResult.AlreadyOpen -> Unit
                    is OpenChatResult.Rejected ->
                        appendSystem("تعذّرت المحادثة الخاصة: ${opened.reasonAr}")
                }
                saveLeaderPrivate()
            }
        }
        if (directives.imageExplain) {
            // Real local image from real discussion data (plan model).
            val plan = ExecutionPlanner.fromDiscussion("شرح بالصورة", messages)
            val model = PlanImageModel.from(plan, agent, "شرح ${agent.arabicName}")
            val image = runCatching {
                PlanImageRenderer.savePng(context, model).absolutePath
            }.getOrNull()
            if (image != null) {
                persist(messages + WorkshopMessage(
                    authorId = agent.id, text = model.renderText(),
                    imagePath = image
                ))
            }
        }
    }

    // Autonomous talk (off until آرام enables it on an agent computer):
    // meaningful events only, keyed agents only, gate-bounded; streamed
    // into this same chat and persisted like any discussion.
    fun maybeAutonomous(trigger: AutonomyTrigger, topic: String) {
        if (busy || readyAgents.size < 2) return
        val history = messages
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    AutonomousDiscussion(
                        AutonomyStore(context),
                        ProviderWorkshopRunner(AiProviderClient(vault), settings, context = context)
                    ).maybeDiscuss(trigger, topic, readyAgents, history) { message ->
                        val current = messages
                        messages = if (current.any { it.id == message.id }) {
                            current.map { if (it.id == message.id) message else it }
                        } else current + message
                    }
                }.getOrNull()
            }
            if (outcome?.ran == true) {
                persist(outcome.result!!.messages)
                status = "نقاش تلقائي انتهى: ${outcome.result.stoppedReason}"
            }
        }
    }

    /** Batch 14 item 2: post the live 3D workshop scene, expanded. */
    fun postSceneCard() {
        val card = com.matheus.app.ai.workshop.RichCard(
            type = com.matheus.app.ai.workshop.RichCardType.SCENE_3D,
            title = "🧊 ورشة الوكلاء — مشهد ثلاثي الأبعاد حي",
            body = "دوّر المشهد بإصبعك، كبّر بالقرص، واضغط أي وكيل " +
                "لرؤية حالته وفتح كمبيوتره. البيانات حقيقية من حالة الورشة الآن.",
            scene = com.matheus.app.ai.workshop.Scene3DData(
                kind = com.matheus.app.ai.workshop.SceneKind.WORKSHOP
            )
        )
        persist(messages + WorkshopMessage(
            authorId = "gemini",
            text = "هذا مشهد الورشة ثلاثي الأبعاد الحي — الوكلاء وكمبيوتراتهم ومهامهم كما هي الآن.",
            richCard = card
        ))
        postActivity(com.matheus.app.ai.workshop.ActivityFeed.sceneReady())
    }

    /**
     * Batch 14 item 12: deliver the REAL result files into the group
     * (APK installable, website previewable, any file openable) —
     * scanned from files actually created during this execution.
     */
    fun postDeliverables(sinceMs: Long, leader: AgentPersona?, goalText: String) {
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                val roots = listOf(
                    java.io.File(context.filesDir, "workshop-projects"),
                    java.io.File(context.filesDir, "agent-computers")
                )
                val files = mutableListOf<Pair<String, Long>>()
                roots.forEach { root ->
                    root.walkTopDown().maxDepth(6)
                        .filter { it.isFile && it.lastModified() >= sinceMs - 2_000 }
                        .forEach { files += it.absolutePath to it.length() }
                }
                com.matheus.app.ai.workshop.DeliverableClassifier
                    .pickDeliverables(files)
            }
            val wantsApk = goalText.contains("apk", ignoreCase = true) ||
                goalText.contains("تطبيق")
            val hasApk = found.any {
                it.kind == com.matheus.app.ai.workshop.DeliverableKind.APK
            }
            if (found.isEmpty()) {
                appendSystem(
                    "انتهى العمل دون ملفات نتيجة جديدة على الجهاز؛ " +
                        "راجع تقرير التنفيذ أعلاه لسبب ذلك بصدق."
                )
                return@launch
            }
            var current = messages
            for (d in found) {
                val msg = WorkshopMessage(
                    authorId = leader?.id ?: "system",
                    text = "📦 النتيجة الحقيقية جاهزة: " +
                        com.matheus.app.ai.workshop.DeliverableClassifier
                            .labelAr(d.kind),
                    filePath = d.path,
                    fileName = d.name,
                    fileMime = d.mimeType,
                    fileSizeBytes = d.sizeBytes
                )
                current = current + msg
            }
            persist(current)
            postActivity(
                com.matheus.app.ai.workshop.ActivityFeed.deliverableReady(
                    leader?.arabicName ?: "الورشة",
                    com.matheus.app.ai.workshop.DeliverableClassifier
                        .labelAr(found.first().kind)
                )
            )
            if (wantsApk && !hasApk) {
                appendSystem(
                    "ملاحظة صادقة: لم يُبنَ ملف APK على الهاتف نفسه " +
                        "(بناء APK يحتاج Android SDK/Gradle غير المتاحين " +
                        "داخل التطبيق)، فسلّمتك ملفات المشروع الحقيقية " +
                        "أعلاه جاهزة للبناء، ولم أدّعِ وجود APK."
                )
            }
        }
    }

    fun executePlan(
        rawPlan: WorkshopExecutionPlan,
        baseMessages: List<WorkshopMessage>,
        participants: List<AgentPersona>? = null
    ) {
        // Batch 14 item 8: a task addressed to one agent is executed
        // by that agent only; otherwise all ready agents share it.
        val execAgents = participants ?: readyAgents
        val plan = rawPlan.assigned(execAgents)
        val leader = plan.leader(execAgents)
        if (plan.steps.isEmpty()) {
            appendSystem(
                "لا خطة قابلة للتنفيذ بعد؛ ناقش الموضوع مع الوكلاء أولاً أو اكتب «نفّذ:» متبوعة بخطوات صريحة سطراً لكل خطوة.",
                baseMessages
            )
            return
        }
        // Leader's plan image message (real PNG from the executed plan
        // data, with the same content as text fallback).
        val planModel = PlanImageModel.from(plan, leader, "بدأ التنفيذ الآن")
        val planImage = runCatching {
            PlanImageRenderer.savePng(context, planModel).absolutePath
        }.getOrNull()
        val leaderOrder = buildString {
            appendLine(planModel.renderText())
            appendLine()
            append(
                if (leader != null)
                    "أنا ${leader.arabicName}، قائد هذه المهمة. اتفقنا على الخطة أعلاه؛ " +
                        "كل وكيل ينفّذ خطوته المسندة إليه الآن، ونراجع النتائج معاً."
                else "اتفقنا على الخطة أعلاه؛ يبدأ التنفيذ الآن بأدوات Matheus الحقيقية."
            )
        }
        val withPlan = baseMessages + WorkshopMessage(
            authorId = leader?.id ?: "system",
            text = leaderOrder,
            imagePath = planImage
        )
        persist(withPlan)
        val executionStartedAtMs = System.currentTimeMillis()
        postActivity(
            com.matheus.app.ai.workshop.ActivityFeed.executionStarted(
                leader?.arabicName ?: "القائد", plan.steps.size
            )
        )
        busy = true
        stopFlag.set(false)
        AutonomyStore(context).setSensitiveTaskActive(true)
        status = if (execAgents.isNotEmpty()) "الوكلاء يقسّمون المهام ويعملون بالتوازي على كمبيوتراتهم…" else "جارٍ تنفيذ الخطة بأدوات Matheus الحقيقية…"
        scope.launch {
            val reportResult = withContext(Dispatchers.IO) {
                val executor = WorkshopPlanExecutor(
                    executeCommand = { command ->
                        runCatching {
                            executeCommand(command, report, frida, context.filesDir).text
                        }
                    },
                    executeInternet = { intent ->
                        runCatching {
                            buildInternetRunner(context, vault, settings, InternetScope())
                                .runIntent(intent, AppCatalog.contextForAgent(plan.title))
                                .render()
                        }
                    }
                )
                runCatching {
                    // With keyed agents, execution is a shared parallel
                    // project: agents split tasks, work simultaneously on
                    // their own computers, review each other, and report.
                    // Without keys, real local commands still run directly.
                    if (execAgents.isNotEmpty()) {
                        parallelWorkshopExecutor(context, vault, settings, execAgents)
                            .execute(
                                plan, WORKSHOP_ID,
                                saveTask = { task ->
                                    val saved = taskRepository.save(task)
                                    pinnedTask = saved
                                    saved
                                },
                                shouldStop = { stopFlag.get() },
                                onEvent = { event -> status = event }
                            )
                    } else {
                        executor.execute(
                            plan, WORKSHOP_ID,
                            saveTask = { task ->
                                val saved = taskRepository.save(task)
                                pinnedTask = saved
                                saved
                            },
                            shouldStop = { stopFlag.get() }
                        )
                    }
                }
            }
            busy = false
            AutonomyStore(context).setSensitiveTaskActive(false)
            reportResult.fold(
                { execution ->
                    pinnedTask = execution.task
                    status = "انتهى التنفيذ: ${execution.succeeded}/${execution.results.size} خطوات نجحت"
                    // Regenerate the plan image with the final status so
                    // the chat never shows a stale «started» plan.
                    val doneModel = PlanImageModel.from(
                        plan, leader,
                        "انتهى التنفيذ: ${execution.succeeded}/${execution.results.size} خطوات نجحت"
                    )
                    val doneImage = runCatching {
                        PlanImageRenderer.savePng(context, doneModel).absolutePath
                    }.getOrNull()
                    val withDone = if (doneImage != null) {
                        withPlan + WorkshopMessage(
                            authorId = leader?.id ?: "system",
                            text = doneModel.renderText(),
                            imagePath = doneImage
                        )
                    } else withPlan
                    if (SystemReportSettings.isEnabled(context)) {
                        appendSystem(execution.render(), withDone)
                    } else {
                        // System report disabled (default): no long report
                        // is generated; a short outcome line only. Enable
                        // «تقرير النظام» from Settings for full reports.
                        appendSystem(
                            "انتهى التنفيذ: ${execution.succeeded}/${execution.results.size} خطوات نجحت. " +
                                "(تقرير النظام معطّل؛ فعّله من الإعدادات لعرض التقارير الكاملة)",
                            withDone
                        )
                    }
                    AssistantNotifications.notifyAssistantMessage(
                        context, "ورشة الوكلاء — تقرير التنفيذ",
                        "${execution.succeeded}/${execution.results.size} خطوات نجحت"
                    )
                    // Batch 14 items 12+2+16: real deliverable files,
                    // then the live 3D scene of the finished work.
                    postDeliverables(
                        executionStartedAtMs, leader, plan.title
                    )
                    postActivity(
                        com.matheus.app.ai.workshop.ActivityFeed
                            .executionFinished(
                                execution.succeeded, execution.results.size
                            )
                    )
                    postSceneCard()
                    maybeAutonomous(
                        if (execution.succeeded == execution.results.size)
                            AutonomyTrigger.TASK_COMPLETED else AutonomyTrigger.TASK_FAILED,
                        "مراجعة نتيجة التنفيذ (${execution.succeeded}/${execution.results.size}) والخطوة التالية"
                    )
                },
                { error ->
                    status = "تعذّر تنفيذ الخطة: ${error.message ?: error.javaClass.simpleName}"
                    appendSystem("تعذّر تنفيذ الخطة: ${error.message ?: error.javaClass.simpleName}", withPlan)
                    maybeAutonomous(
                        AutonomyTrigger.TASK_FAILED,
                        "تشخيص فشل تنفيذ الخطة: ${error.message ?: error.javaClass.simpleName}"
                    )
                }
            )
        }
    }

    val routeOrderHolder = remember {
        arrayOf<(String, String?, List<WorkshopMessage>, List<WorkshopMessage>) -> Unit>(
            { _, _, _, _ -> }
        )
    }

    /** Batch 14: run agents replying (discussion or bounded reply). */
    fun runAgentsReply(
        text: String,
        replyToId: String?,
        participants: List<AgentPersona>,
        limits: WorkshopLimits,
        historyBefore: List<WorkshopMessage>,
        extraContext: String = ""
    ) {
        busy = true
        stopFlag.set(false)
        status = if (participants.size == 1)
            "${participants[0].arabicName} يرد عليك وحده…"
        else "الوكلاء يردون (${participants.size} بمفتاح محفوظ)…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val engine = WorkshopEngine(
                    ProviderWorkshopRunner(AiProviderClient(vault), settings, context = context),
                    limits,
                    shouldStop = { stopFlag.get() },
                    promptEnricher = WorkshopPromptEnrichment.enricher(context),
                    onTyping = { agent -> typingAgent = agent },
                    initialSocialState = SocialMemory.load(context),
                    onSocialStateChanged = { state -> SocialMemory.save(context, state) },
                    interjections = {
                        generateSequence { interjectionQueue.poll() }.toList()
                    },
                    mutedAgentIds = {
                        leaderControl.activeMutes(System.currentTimeMillis())
                            .map { it.agentId }.toSet()
                    },
                    onDirective = { agent, directives, _ ->
                        onAgentDirective(agent, directives)
                    },
                    onOffense = { agent, offense ->
                        val decision = leaderControl.recordOffense(
                            agent.id, offense, System.currentTimeMillis()
                        )
                        if (decision is MuteDecision.Allowed) {
                            appendSystem(decision.announcementAr)
                            saveLeaderPrivate()
                        }
                    }
                )
                runCatching {
                    engine.discuss(
                        topic = text,
                        participants = participants,
                        history = historyBefore,
                        replyToId = replyToId,
                        extraContext = AppCatalog.contextForAgent(text) + extraContext,
                        availability = availability
                    ) { message ->
                        val current = messages
                        messages = if (current.any { it.id == message.id }) {
                            current.map { if (it.id == message.id) message else it }
                        } else current + message
                    }
                }
            }
            busy = false
            typingAgent = null
            result.fold(
                { discussion ->
                    persist(discussion.messages)
                    status = "انتهى الرد: ${discussion.stoppedReason} • ${discussion.roundsUsed} جولات" +
                        if (discussion.unavailable.isNotEmpty()) " • غير متاح: ${discussion.unavailable.size}" else ""
                    AssistantNotifications.notifyAssistantMessage(
                        context, "ورشة الوكلاء", "انتهى الرد: ${discussion.stoppedReason}"
                    )
                    val leftover = generateSequence { interjectionQueue.poll() }.toList()
                    if (leftover.isNotEmpty()) {
                        messages = messages.filterNot { m ->
                            leftover.any { it.id == m.id }
                        }
                        val leftoverText = leftover.joinToString("\n") { it.text }
                        val leftoverReply = leftover.firstOrNull()?.replyToId
                        routeOrderHolder[0](
                            leftoverText, leftoverReply, messages,
                            messages + WorkshopMessage(
                                authorId = "user", text = leftoverText,
                                replyToId = leftoverReply
                            )
                        )
                    }
                },
                { error ->
                    status = "تعذّر الرد: ${error.message ?: error.javaClass.simpleName}"
                    appendSystem("تعذّر الرد: ${error.message ?: error.javaClass.simpleName}")
                }
            )
        }
    }

    /** Batch 14 items 4/5/9/14: explicit order = real execution now. */
    fun startExecution(
        text: String,
        base: List<WorkshopMessage>,
        participants: List<AgentPersona>? = null
    ) {
        status = "طلب صريح: يبدأ التنفيذ الحقيقي الآن دون نقاش"
        val dictated = WorkshopOrderDetector.dictatedLines(text)
        var plan = when {
            dictated.isNotEmpty() ->
                ExecutionPlanner.fromLines(text.take(80), dictated)
            WorkshopOrderDetector.isExecutionOrder(text) ->
                ExecutionPlanner.fromDiscussion(text.take(80), base)
            else -> ExecutionPlanner.fromLines(
                text.take(80), ExecutionIntent.planLines(text)
            )
        }
        if (plan.steps.none { it.executable }) {
            // Never bounce an explicit order back as talk: execute the
            // request itself as a real tool project.
            plan = ExecutionPlanner.fromLines(
                text.take(80), ExecutionIntent.planLines(text)
            )
        }
        executePlan(plan, base, participants)
    }

    /** Batch 14 items 8/10: open the private chat Aram asked for. */
    fun openPrivateWithAgent(agent: AgentPersona, seedText: String) {
        val now = System.currentTimeMillis()
        val result = privateStore.openChat(
            DEFAULT_USER_ID, agent.id,
            com.matheus.app.ai.workshop.PrivateChatKind.NECESSITY,
            seedText.take(120), now
        )
        val chat = when (result) {
            is OpenChatResult.Opened -> result.chat
            is OpenChatResult.AlreadyOpen -> result.chat
            is OpenChatResult.Rejected -> {
                appendSystem("تعذّرت المحادثة الخاصة: ${result.reasonAr}")
                return
            }
        }
        privateStore.sendMessage(chat.id, DEFAULT_USER_ID, seedText, now)
        saveLeaderPrivate()
        openPrivateChatId = chat.id
        showPrivateChats = true
        scope.launch {
            val ok = privateAgentReply(
                chat.id, agent, com.matheus.app.ai.UserIdentity.name, null
            )
            if (!ok) status = "تعذّر رد ${agent.arabicName} خاصاً: لا مفتاح متاح أو خطأ مزود"
        }
    }


    /**
     * Batch 15 item 8: image / 3D model / voice requests are delivered
     * as real media in the chat, not described. Returns true if handled.
     */
    fun deliverMedia(
        text: String,
        single: AgentPersona?,
        base: List<WorkshopMessage>
    ): Boolean {
        val kinds = com.matheus.app.ai.workshop.MediaRequestDetector.detect(text)
        if (kinds.isEmpty()) return false
        val author = single ?: WorkshopAgents.all.first { it.isLeader }
        persist(base)
        status = "يجهّز ${author.arabicName} الوسائط المطلوبة فعلياً…"
        scope.launch {
            var current = base
            if (com.matheus.app.ai.workshop.MediaKind.IMAGE in kinds) {
                val prompt = text.take(600)
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        com.matheus.app.ai.workshop.ImageGen.generate(context, prompt)
                    }.getOrNull()
                }
                current = if (result != null) {
                    current + WorkshopMessage(
                        authorId = author.id,
                        text = "هذه الصورة التي طلبتها يا " +
                            "${com.matheus.app.ai.UserIdentity.name} 🎨 " +
                            "(${result.sourceAr}). اضغطها للتكبير.",
                        imagePath = result.file.absolutePath
                    )
                } else {
                    current + WorkshopMessage(
                        authorId = author.id,
                        text = "تعذّر إنشاء الصورة على الجهاز هذه المرة؛ " +
                            "أعد المحاولة أو أضف مفتاح مزوّد صور من الإعدادات."
                    )
                }
                persist(current)
            }
            if (com.matheus.app.ai.workshop.MediaKind.MODEL_3D in kinds) {
                val words = text.split(Regex("[\\s،,.؟!]+"))
                    .filter { it.length >= 3 }.distinct().take(8)
                val nodes = listOf(
                    com.matheus.app.ai.workshop.SceneNode(
                        id = "center", label = text.take(60),
                        kind = com.matheus.app.ai.workshop.SceneNodeKind.TOPIC,
                        detail = "المجسّم الذي طلبه " +
                            com.matheus.app.ai.UserIdentity.name,
                        provenance = com.matheus.app.ai.workshop
                            .SceneProvenance.AGENT
                    )
                ) + words.mapIndexed { i, w ->
                    com.matheus.app.ai.workshop.SceneNode(
                        id = "n$i", label = w.take(40),
                        kind = com.matheus.app.ai.workshop.SceneNodeKind.TASK,
                        provenance = com.matheus.app.ai.workshop
                            .SceneProvenance.AGENT
                    )
                }
                val links = words.indices.map {
                    com.matheus.app.ai.workshop.SceneLink("center", "n$it", "")
                }
                val card = com.matheus.app.ai.workshop.RichCard(
                    type = com.matheus.app.ai.workshop.RichCardType.SCENE_3D,
                    title = "🧊 مجسّم ثلاثي الأبعاد",
                    body = "دوّره بإصبعك وكبّره بالقرص واضغط أي عقدة.",
                    scene = com.matheus.app.ai.workshop.Scene3DData(
                        kind = com.matheus.app.ai.workshop.SceneKind.CUSTOM,
                        nodes = nodes, links = links, focusNodeId = "center"
                    )
                )
                current = current + WorkshopMessage(
                    authorId = author.id,
                    text = "هذا المجسّم ثلاثي الأبعاد كما طلبت 🧊",
                    richCard = card
                )
                persist(current)
            }
            if (com.matheus.app.ai.workshop.MediaKind.VOICE in kinds) {
                val spoken = "حاضر يا ${com.matheus.app.ai.UserIdentity.name}، " +
                    "هذه بصمتي الصوتية كما طلبت. أنا ${author.arabicName} " +
                    "وجاهز لما تطلبه."
                current = current + WorkshopMessage(
                    authorId = author.id, text = "",
                    voiceTranscript = spoken
                )
                persist(current)
            }
            status = "سُلّمت الوسائط المطلوبة في المحادثة"
        }
        return true
    }

    /**
     * Batch 15 item 9: real browsing outside the app for ordinary
     * replies — search/open with the existing internet engine, sources
     * injected into the reply context. No login/CAPTCHA/paywall bypass.
     */
    fun browseAndReply(
        text: String,
        replyToId: String?,
        single: AgentPersona?,
        historyBefore: List<WorkshopMessage>,
        base: List<WorkshopMessage>
    ) {
        persist(base)
        status = "يتصفح الوكلاء الإنترنت خارج التطبيق الآن…"
        scope.launch {
            val evidence = withContext(Dispatchers.IO) {
                runCatching {
                    val tools = com.matheus.app.ai.internet.InternetTools(
                        downloadDir = java.io.File(
                            context.filesDir, "internet-downloads"
                        ).apply { mkdirs() }
                    )
                    val url = com.matheus.app.ai.workshop.BrowseIntent
                        .firstUrl(text)
                    val obs = if (url != null) tools.openUrl(url)
                    else tools.webSearch(
                        com.matheus.app.ai.workshop.BrowseIntent.queryFor(text)
                    )
                    obs.text.take(6000) +
                        if (obs.sources.isNotEmpty())
                            "\nالمصادر: " + obs.sources.joinToString(" ، ")
                        else ""
                }.getOrElse {
                    "تعذّر التصفح: ${it.message ?: it.javaClass.simpleName}"
                }
            }
            val responders = single?.let { listOf(it) }
                ?: com.matheus.app.ai.workshop.ResponderPicker
                    .generalResponders(
                        com.matheus.app.ai.workshop.OrderKind.QUESTION,
                        readyAgents
                    )
            if (responders.isEmpty()) {
                appendSystem("نتيجة التصفح الحقيقية:\n$evidence", base)
                status = "انتهى التصفح؛ لا وكيل بمفتاح لصياغة الرد"
                return@launch
            }
            runAgentsReply(
                text, replyToId, responders,
                WorkshopLimits(maxRounds = 1, maxMessages = 2),
                historyBefore,
                extraContext = "\n\n[نتائج تصفح حقيقية خارج التطبيق — " +
                    "اعتمد عليها واذكر مصادرها بروابطها، ولا تخترع " +
                    "معلومة خارجها]\n$evidence"
            )
        }
    }

    /**
     * Batch 15 item 4: an order inside a private chat actually happens
     * (group message in the agent's name / another agent really opens
     * a private chat with Aram), with confirmation + evidence here.
     */
    fun executePrivateOrder(
        chatId: String,
        agent: AgentPersona,
        text: String
    ): Boolean {
        val order = com.matheus.app.ai.workshop.PrivateOrderDetector
            .detect(text, WorkshopAgents.all, agent.id) ?: return false
        val now = System.currentTimeMillis()
        when (order) {
            is com.matheus.app.ai.workshop.PrivateOrder.SayInGroup -> {
                persist(
                    messages + WorkshopMessage(
                        authorId = agent.id, text = order.text
                    )
                )
                privateStore.sendMessage(
                    chatId, agent.id,
                    "نفّذت يا ${com.matheus.app.ai.UserIdentity.name} ✅ " +
                        "ذهبت للمجموعة وقلت باسمي: «${order.text}» — " +
                        "ستجدها الآن في محادثة المجموعة.",
                    now
                )
                status = "نشر ${agent.arabicName} رسالتك في المجموعة"
            }
            is com.matheus.app.ai.workshop.PrivateOrder
                .AskAgentToMessageUser -> {
                val target = order.agent
                val result = privateStore.openChat(
                    target.id, DEFAULT_USER_ID,
                    com.matheus.app.ai.workshop.PrivateChatKind.NECESSITY,
                    order.topic, now
                )
                val targetChat = when (result) {
                    is OpenChatResult.Opened -> result.chat
                    is OpenChatResult.AlreadyOpen -> result.chat
                    is OpenChatResult.Rejected -> {
                        privateStore.sendMessage(
                            chatId, agent.id,
                            "تعذّر أن أطلب من ${target.arabicName} " +
                                "مراسلتك: ${result.reasonAr}", now
                        )
                        saveLeaderPrivate()
                        return true
                    }
                }
                privateStore.sendMessage(
                    targetChat.id, target.id,
                    "مرحباً ${com.matheus.app.ai.UserIdentity.name} 👋 " +
                        "طلب مني ${agent.arabicName} أن أراسلك على " +
                        "انفراد، فجئتك هنا. بماذا أخدمك؟",
                    now
                )
                privateStore.sendMessage(
                    chatId, agent.id,
                    "نفّذت يا ${com.matheus.app.ai.UserIdentity.name} ✅ " +
                        "طلبت من ${target.arabicName} مراسلتك، وقد فتح " +
                        "معك محادثة خاصة وأرسل لك فيها الآن — تجدها " +
                        "في «محادثات خاصة».",
                    now
                )
                status = "${target.arabicName} راسلك على انفراد"
            }
        }
        saveLeaderPrivate()
        return true
    }

    /**
     * Central routing (batch 14 items 4/5/8/9/14): named agent only,
     * explicit order executes, discussion only when asked, ordinary
     * question/chat gets one bounded round — no endless opposition.
     */
    fun routeOrder(
        text: String,
        replyToId: String?,
        historyBefore: List<WorkshopMessage>,
        base: List<WorkshopMessage>
    ) {
        // Batch 15 items 3/6: strict intent — ordinary chat/questions
        // stay chat (leader alone replies), projects only on explicit
        // work orders, discussion only when asked.
        val kind = com.matheus.app.ai.workshop.IntentRouter.classify(text)
        val single = com.matheus.app.ai.workshop.AddresseeRouter
            .singleAddressee(text, WorkshopAgents.all)
        if (single != null &&
            com.matheus.app.ai.workshop.OrderRouter.isPrivateChatRequest(text)
        ) {
            persist(base)
            openPrivateWithAgent(single, text)
            return
        }
        if (single != null && readyAgents.none { it.id == single.id }) {
            appendSystem(
                "طلبت ${single.arabicName} تحديداً، لكن لا مفتاح محفوظاً له بعد، " +
                    "فلن أستبدله بغيره. أضف مفتاحه من الإعدادات وسيرد وحده.",
                base
            )
            status = "${single.arabicName} بلا مفتاح محفوظ"
            return
        }
        // Batch 15 item 8: media requests deliver real media now.
        if (deliverMedia(text, single, base)) return
        // Batch 15 item 9: browsing requests really browse first.
        if (kind != com.matheus.app.ai.workshop.OrderKind.EXECUTE &&
            kind != com.matheus.app.ai.workshop.OrderKind.DISCUSS &&
            com.matheus.app.ai.workshop.BrowseIntent.needsBrowsing(text)
        ) {
            browseAndReply(text, replyToId, single, historyBefore, base)
            return
        }
        when {
            kind == com.matheus.app.ai.workshop.OrderKind.EXECUTE -> {
                persist(base)
                startExecution(
                    text, base,
                    participants = single?.let { listOf(it) }
                )
            }
            readyAgents.isEmpty() -> {
                appendSystem(
                    "لا وكيل بمفتاح محفوظ بعد: لم يُحفظ مفتاح لأي مزود. أضف مفاتيح المزودين من الإعدادات — تظهر هناك كل المزودين — وسيظهر كل وكيل بمفتاحه هنا دون اختلاق ردود.",
                    base
                )
                status = "لا مفاتيح محفوظة؛ افتح الإعدادات لإضافة مفتاح مزود"
            }
            single != null -> runAgentsReply(
                text, replyToId, listOf(single),
                WorkshopLimits(maxRounds = 1, maxMessages = 2),
                historyBefore
            )
            kind == com.matheus.app.ai.workshop.OrderKind.DISCUSS ->
                runAgentsReply(
                    text, replyToId, readyAgents,
                    WorkshopLimits(), historyBefore
                )
            else -> {
                // Chat/question: only the leader (or first ready)
                // replies — no pile-on from every agent.
                val responders = com.matheus.app.ai.workshop
                    .ResponderPicker.generalResponders(kind, readyAgents)
                runAgentsReply(
                    text, replyToId, responders,
                    com.matheus.app.ai.workshop.ResponderPicker
                        .limitsFor(kind, responders.size),
                    historyBefore
                )
            }
        }
    }

    routeOrderHolder[0] = { t, r, h, b -> routeOrder(t, r, h, b) }

    fun onSend(rawText: String, replyToId: String?) {
        AutonomyStore(context).markUserActivity()
        if (com.matheus.app.ai.workshop.BulkKeyExtractor.looksLikeKeys(rawText)) {
            status = "أتعرف على المفاتيح الملصقة وأختبرها وأوزّعها على الوكلاء…"
            scope.launch {
                val bulk = withContext(Dispatchers.IO) {
                    BulkKeyIntake.handleWorkshopMessage(
                        rawText, vault, settings,
                        ProviderReadinessStore(context), KeyPoolStore(context)
                    )
                }
                availability = withContext(Dispatchers.IO) {
                    workshopAvailability(context, vault, settings)
                }
                val shown = bulk.cleanText.ifBlank { "🔑 مفاتيح API ملصقة" }
                persist(messages + WorkshopMessage(
                    authorId = "user", text = shown, replyToId = replyToId
                ))
                bulk.reportAr?.let { appendSystem(it) }
                status = "عولجت المفاتيح الملصقة ووُزّعت على الوكلاء"
            }
            return
        }
        val text = rawText
        LoginRequestDetector.detect(text)?.let { request ->
            if (loginRequest?.site?.nameEn != request.site.nameEn) {
                loginRequest = request
                loginMinimized = false
            }
        }
        val userMessage = WorkshopMessage(
            authorId = "user", text = text, replyToId = replyToId
        )
        if (busy) {
            val kind = com.matheus.app.ai.workshop.IntentRouter.classify(text)
            val single = com.matheus.app.ai.workshop.AddresseeRouter
                .singleAddressee(text, WorkshopAgents.all)
            val urgent = kind == com.matheus.app.ai.workshop.OrderKind.EXECUTE ||
                single != null ||
                com.matheus.app.ai.workshop.OrderRouter.isPrivateChatRequest(text)
            if (urgent) {
                // Batch 14 item 4: an explicit order while agents talk
                // stops the talk and executes — never just queued.
                stopFlag.set(true)
                val historyBefore = messages
                val base = messages + userMessage
                persist(base)
                status = "أوقفت النقاش الجاري؛ يُنفَّذ طلبك الآن"
                scope.launch {
                    var waited = 0
                    while (busy && waited < 120) {
                        kotlinx.coroutines.delay(250)
                        waited++
                    }
                    routeOrder(text, replyToId, historyBefore, base)
                }
            } else {
                interjectionQueue.add(userMessage)
                persist(messages + userMessage)
                status = "وصلت رسالتك إلى الوكلاء وستدخل سياقهم في الخطوة التالية دون إيقاف عملهم"
            }
            return
        }
        routeOrder(text, replyToId, messages, messages + userMessage)
    }

    /**
     * Batch 14 item 1: Aram's voice note stays a voice note in the
     * chat; a hidden transcript (his own Whisper key, if saved) only
     * routes/understands the order — never shown as written text.
     */
    fun onSendVoice(
        file: java.io.File, durationSec: Int,
        peaks: List<Int>, replyToId: String?
    ) {
        AutonomyStore(context).markUserActivity()
        val voiceMessage = WorkshopMessage(
            authorId = "user", text = "",
            voiceTranscript = "",
            voiceDurationSec = durationSec,
            voiceAudioPath = file.absolutePath,
            voicePeaks = peaks,
            replyToId = replyToId
        )
        val historyBefore = messages
        val base = messages + voiceMessage
        persist(base)
        status = "وصلت بصمتك الصوتية؛ أفهمها وأوجّهها دون تحويلها لنص ظاهر"
        scope.launch {
            val transcript = withContext(Dispatchers.IO) {
                VoiceTranscriber.transcribe(
                    file,
                    vault.get(com.matheus.app.ai.AiProvider.GROQ, settings.keyId(com.matheus.app.ai.AiProvider.GROQ)) ?: vault.get(com.matheus.app.ai.AiProvider.GROQ, "default"),
                    vault.get(com.matheus.app.ai.AiProvider.OPENAI, settings.keyId(com.matheus.app.ai.AiProvider.OPENAI)) ?: vault.get(com.matheus.app.ai.AiProvider.OPENAI, "default")
                )
            }
            if (transcript.isNullOrBlank()) {
                appendSystem(
                    "وصلت بصمتك الصوتية وبقيت بصمة كما هي، لكن تعذّر فهمها " +
                        "تلقائياً (يحتاج مفتاح Groq أو OpenAI محفوظاً للتفريغ). " +
                        "أضف أحدهما من الإعدادات أو اكتب الأمر نصاً هذه المرة."
                )
                status = "بصمة صوتية بلا تفريغ متاح"
            } else {
                val updated = messages.map {
                    if (it.id == voiceMessage.id)
                        it.copy(voiceTranscript = transcript)
                    else it
                }
                persist(updated)
                if (busy) stopFlag.set(true)
                var waited = 0
                while (busy && waited < 120) {
                    kotlinx.coroutines.delay(250)
                    waited++
                }
                routeOrder(transcript, replyToId, historyBefore, updated)
            }
        }
    }

    fun onReactToMessage(messageId: String, emoji: String) {
        val updated = messages.map { message ->
            if (message.id != messageId) message
            else {
                val mine = WorkshopReaction("user", emoji)
                val without = message.reactions.filterNot { it.agentId == "user" }
                message.copy(reactions = without + mine)
            }
        }
        persist(updated)
        status = "تفاعلت بـ$emoji — سيراه الوكلاء في سياقهم"
    }

    /**
     * Card confirm executes literally (item 13): the card's structured
     * action runs the real app function now, verifies/reports its
     * result — never just closing a card or sending talk.
     */
    /**
     * Batch 14 item 4: a card tap acts on that card only, silently in
     * the app system — it NEVER becomes a user message to the agents
     * and never starts a discussion. The card is marked resolved in
     * place and its options disappear.
     */
    fun onCardAction(
        option: String,
        card: com.matheus.app.ai.workshop.RichCard? = null
    ) {
        val userName = com.matheus.app.ai.UserIdentity.name
        // Resolve the card in its own message first.
        if (card != null) {
            val idx = messages.indexOfLast {
                it.richCard != null && it.cardResolvedAr == null &&
                    it.richCard.title == card.title &&
                    it.richCard.body == card.body
            }
            if (idx >= 0) {
                persist(messages.mapIndexed { i, m ->
                    if (i == idx) m.copy(
                        cardResolvedAr = "✅ $userName: $option"
                    ) else m
                })
            }
        }
        val rejected = option.contains("أرفض") || option.contains("إلغاء")
        val action = card?.effectiveAction()
            ?: com.matheus.app.ai.workshop.CardAction.NONE
        when {
            rejected -> {
                // Deny any real pending permission silently.
                com.matheus.app.ai.workshop.PermissionGate.shared
                    .pending.value.forEach {
                        com.matheus.app.ai.workshop.PermissionGate.shared.deny(it.id)
                    }
                appendSystem("رفض $userName «$option»؛ أُلغي العمل المرتبط بالبطاقة ولم يُنفَّذ.")
                status = "رُفض الإجراء ولم يُنفَّذ"
            }
            action == com.matheus.app.ai.workshop.CardAction.CONFIRM_SCOPE_START_SCAN -> {
                val scope = card?.actionArg?.takeIf(String::isNotBlank)
                    ?: Regex("""(?:https?://)?([A-Za-z0-9.-]+\.[A-Za-z]{2,})""")
                        .find(card?.body.orEmpty())?.groupValues?.get(1)
                    ?: "النطاق المذكور في البطاقة"
                uiPrefs.edit().putString("authorized_scope", scope)
                    .putLong("authorized_scope_at", System.currentTimeMillis())
                    .apply()
                appendSystem(
                    "✅ أكّد $userName النطاق المصرّح به حرفياً: $scope — سُجّل التأكيد " +
                        "في نظام التطبيق وبدأ الفحص الآن بالأدوات الحقيقية."
                )
                val plan = ExecutionPlanner.fromDiscussion(
                    "فحص النطاق المصرّح: $scope", messages
                )
                if (plan.steps.any { it.executable }) {
                    executePlan(plan, messages)
                } else {
                    startExecution(
                        "افحص $scope فحصاً مصرّحاً به بالأدوات والكمبيوترات والإنترنت",
                        messages
                    )
                }
            }
            action == com.matheus.app.ai.workshop.CardAction.OPEN_ACCOUNT_TAB -> {
                val url = card?.url
                val detected = url?.let {
                    com.matheus.app.ai.workshop.LoginRequestDetector.detect(it)
                }
                if (detected != null) {
                    loginRequest = detected
                    loginMinimized = false
                    loginWebViewOpen = true
                    appendSystem("فُتحت تبويبة الحساب الرسمية؛ سجّل دخولك بنفسك وسيستأنف الوكيل تلقائياً.")
                } else {
                    appendSystem(
                        "لا رابط حساب رسمياً مرفقاً بهذه البطاقة، فلم أفتح شيئاً " +
                            "ولم أحوّل ضغطتك إلى رسالة للوكلاء."
                    )
                }
            }
            action == com.matheus.app.ai.workshop.CardAction.GRANT_PERMISSION -> {
                uiPrefs.edit()
                    .putLong("card_permission_granted_at", System.currentTimeMillis())
                    .apply()
                val pending = com.matheus.app.ai.workshop.PermissionGate.shared
                    .pending.value
                pending.forEach {
                    com.matheus.app.ai.workshop.PermissionGate.shared.approve(it.id)
                }
                appendSystem(
                    "✅ منح $userName الإذن المطلوب في البطاقة حرفياً" +
                        if (pending.isNotEmpty())
                            "؛ استُؤنف العمل المنتظر فوراً."
                        else " وسُجّل في نظام التطبيق."
                )
                status = "مُنح الإذن واستُؤنف العمل"
            }
            action == com.matheus.app.ai.workshop.CardAction.START_PLAN_EXECUTION -> {
                val plan = ExecutionPlanner.fromDiscussion("خطة ورشة الوكلاء", messages)
                if (plan.steps.any { it.executable }) executePlan(plan, messages)
                else startExecution(
                    "نفّذ الخطة المتفق عليها في المحادثة بالأدوات الحقيقية",
                    messages
                )
            }
            action == com.matheus.app.ai.workshop.CardAction.SHOW_TOOLS ||
                option.contains("أدوات") -> {
                appendSystem(
                    "أدوات Matheus الحقيقية: كمبيوتر لكل وكيل (تيرمنال وملفات)، " +
                        "وكيل إنترنت (بحث/فتح/تنزيل/فحص موقع مصرّح)، فحص تطبيق/APK، " +
                        "Frida Gadget، GitHub، SSH، موصّلات الإعدادات، وصوت/صور شرح. " +
                        "اطلب مهمة محددة وقل «نفّذوا» وستعمل الأدوات فوراً."
                )
            }
            action == com.matheus.app.ai.workshop.CardAction.CANCEL_WORK -> {
                stopFlag.set(true)
                appendSystem("أُلغي العمل الجاري بطلب $userName من البطاقة.")
            }
            option.contains("النطاق") -> onCardAction(
                option,
                (card ?: com.matheus.app.ai.workshop.RichCard(
                    com.matheus.app.ai.workshop.RichCardType.REPORT, option
                )).copy(
                    action = com.matheus.app.ai.workshop.CardAction.CONFIRM_SCOPE_START_SCAN
                )
            )
            else -> {
                // Unknown option: record it on the card only (done
                // above) and act internally if it names real work;
                // never send it as a chat message (item 4).
                status = "سُجّل اختيارك «$option» على البطاقة"
                if (com.matheus.app.ai.workshop.OrderRouter.classify(option) ==
                    com.matheus.app.ai.workshop.OrderKind.EXECUTE
                ) {
                    startExecution(option, messages)
                }
            }
        }
    }

    val testedCount = availability.count { it.testedReady }
    // The engine streams each agent message as it lands; while busy,
    // the last agent to speak names who is writing now.
    val lastAgent = messages.lastOrNull()?.agent
    val typingLabel = when {
        typingAgent != null -> "${typingAgent!!.displayName} يكتب الآن…"
        busy && lastAgent != null -> "${lastAgent.displayName} يكتب الآن…"
        else -> "الوكلاء يكتبون…"
    }
    fun stopWork() {
        stopFlag.set(true)
        status = "طلبت الإيقاف؛ سيتوقف النقاش/التنفيذ عند الخطوة التالية"
    }
    val headerStatus = activitySummary ?: when {
        busy -> typingLabel
        availability.isEmpty() -> "جارٍ تحميل الأعضاء…"
        readyAgents.isEmpty() -> "لا مفاتيح محفوظة — اضغط للتفاصيل"
        else -> "${availability.size} وكيلاً • $testedCount جاهز" +
            if (readyAgents.size > testedCount)
                " • ${readyAgents.size - testedCount} بمفتاح لم يُختبر" else ""
    }

    BackHandler(enabled = computerAgentId != null) { computerAgentId = null }
    BackHandler(enabled = computerAgentId == null && showGroupInfo) {
        showGroupInfo = false
    }

    // The chat stays composed underneath; group info and an agent's
    // live computer overlay it so draft/reply survive the trip.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
    Box(modifier.fillMaxSize().background(WsBg)) {
        Column(Modifier.fillMaxSize()) {
            // Compact group header — tap for group info / members.
            Surface(color = WsPanel, modifier = Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { showGroupInfo = true }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WorkshopGroupAvatar(42)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "ورشة الوكلاء", color = WsSilver,
                            fontSize = 16.sp, fontWeight = FontWeight.Bold
                        )
                        Text(
                            headerStatus,
                            color = if (activitySummary != null || busy) WsAccent else WsMuted,
                            fontSize = 11.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (busy) {
                        IconButton(
                            onClick = { stopWork() },
                            modifier = Modifier.size(38.dp)
                                .background(Color(0xFF7A1F1F), CircleShape)
                                .border(1.dp, Color(0xFFFF8A8A), CircleShape)
                        ) {
                            Icon(
                                Icons.Default.Stop, "إيقاف النقاش",
                                tint = Color(0xFFFFB3B3), modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                }
            }

            // No keys yet: one slim tappable strip, not a big card.
            if (availability.isNotEmpty() && readyAgents.isEmpty()) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(Color(0xFF2A2110))
                        .clickable { onOpenSettings() }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "لا مفاتيح محفوظة بعد — اضغط لإضافة مفتاح مزود وبدء النقاش فعلياً",
                        color = WsWarn, fontSize = 11.5.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        Icons.Default.Settings, null, tint = WsWarn,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            // Pinned ordered task: one slim bar.
            pinnedTask?.let { task ->
                Surface(
                    color = Color(0xFF0B2E22),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.PushPin, null, tint = WsGold,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            "مهمة مثبّتة • ${task.status} • " +
                                (task.resultSummary?.takeIf { it.isNotBlank() }
                                    ?.let { "$it • " } ?: "") + task.query,
                            color = WsSilver, fontSize = 11.5.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (busy) {
                            CircularProgressIndicator(
                                Modifier.size(15.dp), color = WsAccent, strokeWidth = 2.dp
                            )
                        } else {
                            IconButton(
                                onClick = {
                                    scope.launch(Dispatchers.IO) {
                                        runCatching { taskRepository.pin(task, pinned = false) }
                                    }
                                    pinnedTask = null
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close, "إلغاء التثبيت",
                                    tint = WsMuted, modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Executable discussion plan: one slim action bar.
            if (!busy && executableSteps > 0) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(WsAccent)
                        .clickable { executePlan(discussionPlan, messages) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        Icons.Default.PlayArrow, null, tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "تنفيذ خطة النقاش ($executableSteps خطوات قابلة للتنفيذ " +
                            "من ${discussionPlan.steps.size})",
                        color = Color.White, fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Transient status line (dismissible, one line).
            if (status.isNotBlank() && status != dismissedStatus) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        status, color = WsWarn, fontSize = 11.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { dismissedStatus = status },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            Icons.Default.Close, "إخفاء الحالة",
                            tint = WsMuted, modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }

            // Messages + composer, with the single agent-status notice
            // floating over the top of the conversation.
        loginRequest?.let { request ->
            LoginRequestCard(
                request = request,
                minimized = loginMinimized,
                onToggleMinimize = { loginMinimized = !loginMinimized },
                onLogin = { loginWebViewOpen = true },
                onDone = {
                    val resume = LoginRequestDetector.resumeMessage(request)
                    loginRequest = null
                    loginWebViewOpen = false
                    onSend(resume, null)
                },
                onDismiss = {
                    loginRequest = null
                    loginWebViewOpen = false
                }
            )
        }
        if (loginWebViewOpen) {
            loginRequest?.let { request ->
                LoginWebViewDialog(
                    request = request,
                    onClose = { loginWebViewOpen = false },
                    onDone = {
                        val resume = LoginRequestDetector.resumeMessage(request)
                        loginRequest = null
                        loginWebViewOpen = false
                        onSend(resume, null)
                    }
                )
            }
        }
            // Private chats + active mutes: slim real action row.
            run {
                val tick = leaderTick
                val activeMutes = leaderControl.activeMutes(System.currentTimeMillis())
                val privateCount = privateStore.chats.count { it.isActive }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = WsPanel, shape = RoundedCornerShape(50),
                        modifier = Modifier.border(1.dp, WsGoldSoft, RoundedCornerShape(50))
                            .clickable { showPrivateChats = true }
                    ) {
                        Text(
                            "💬 محادثات خاصة" + if (privateCount > 0) " ($privateCount)" else "",
                            color = WsSilver, fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                    Surface(
                        color = WsPanel, shape = RoundedCornerShape(50),
                        modifier = Modifier.border(1.dp, WsGoldSoft, RoundedCornerShape(50))
                            .clickable { showVoiceCall = true }
                    ) {
                        Text(
                            "🎙️ مكالمة صوتية",
                            color = WsSilver, fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                    activeMutes.forEach { mute ->
                        Surface(
                            color = Color(0xFF3A1414), shape = RoundedCornerShape(50),
                            modifier = Modifier.border(1.dp, Color(0xFFFF8A8A), RoundedCornerShape(50))
                                .clickable {
                                    // Aram lifts any mute instantly.
                                    val result = leaderControl.unmute(
                                        DEFAULT_USER_ID, mute.agentId,
                                        System.currentTimeMillis(), "رفع آرام الكتم"
                                    )
                                    if (result is UnmuteResult.Lifted) {
                                        appendSystem(result.announcementAr)
                                    }
                                    saveLeaderPrivate()
                                }
                        ) {
                            Text(
                                "🔇 ${agentName(mute.agentId)} — اضغط لرفع الكتم",
                                color = Color(0xFFFFB3B3), fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                WorkshopPanel(
                    availability = availability,
                    messages = messages,
                    busy = busy,
                    onSend = { text, replyToId -> onSend(text, replyToId) },
                    onStop = { stopWork() },
                    onOpenGroupInfo = { showGroupInfo = true },
                    // Members list is where each agent's computer opens.
                    onOpenComputers = { showGroupInfo = true },
                    onReact = { id, emoji -> onReactToMessage(id, emoji) },
                    onCardAction = { option, card -> onCardAction(option, card) },
                    onOpenComputer = { computerAgentId = it },
                    onSendVoice = { file, dur, peaks, replyId ->
                        onSendVoice(file, dur, peaks, replyId)
                    },
                    onOpenScene = { postSceneCard() },
                    modifier = Modifier.fillMaxSize()
                )
                SingleStatusNotice(
                    muted = statusMuted,
                    onToggleMuted = { toggleStatusMuted() },
                    onOpenAgent = { computerAgentId = it },
                    onActivitySummary = { activitySummary = it },
                    modifier = Modifier.align(Alignment.TopCenter)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
        }

        if (showVoiceCall) {
            VoiceCallOverlay(
                agents = readyAgents,
                onTurn = { spoken, agent, onReply ->
                    // Real provider reply in the agent's own persona;
                    // also lands in the group chat as a voice turn.
                    persist(messages + WorkshopMessage(
                        authorId = "user", text = "🎙️ $spoken"
                    ))
                    scope.launch {
                        val reply = withContext(Dispatchers.IO) {
                            ProviderWorkshopRunner(
                                AiProviderClient(vault), settings, context = context
                            ).reply(
                                agent, agent.systemPrompt(),
                                "مكالمة صوتية مع آرام. رد باختصار وطبيعية " +
                                    "ككلام منطوق، بلا قوائم طويلة.\nآرام: $spoken"
                            )
                        }
                        val clean = reply.getOrNull()
                            ?.let {
                                com.matheus.app.ai.workshop.StyleGuard.sanitize(
                                    com.matheus.app.ai.workshop.RawCardSanitizer
                                        .sanitize(it).text, agent
                                )
                            }
                            ?.take(1200)
                        if (!clean.isNullOrBlank()) {
                            persist(messages + WorkshopMessage(
                                authorId = agent.id, text = clean,
                                voiceTranscript = clean,
                                voiceDurationSec = (clean.split(
                                    Regex("\\s+")
                                ).size / 2.4).toInt().coerceIn(2, 90)
                            ))
                            onReply(clean)
                        } else {
                            onReply(
                                "تعذّر الرد الآن: " +
                                    (reply.exceptionOrNull()?.message
                                        ?: "تحقق من مفتاح المزود في الإعدادات")
                            )
                        }
                    }
                },
                onClose = { showVoiceCall = false },
                modifier = Modifier.fillMaxSize()
            )
        }

        if (showGroupInfo) {
            WorkshopGroupInfo(
                availability = availability,
                onBack = { showGroupInfo = false },
                onOpenAgent = { computerAgentId = it },
                onOpenSettings = onOpenSettings,
                statusMuted = statusMuted,
                onToggleStatusMuted = { toggleStatusMuted() },
                modifier = Modifier.fillMaxSize()
            )
        }

        if (showPrivateChats) {
            PrivateChatsOverlay(
                store = privateStore,
                tick = leaderTick,
                agentName = { agentName(it) },
                onBack = { showPrivateChats = false; openPrivateChatId = null },
                openChatId = openPrivateChatId,
                onOpenChat = { openPrivateChatId = it },
                onChanged = { saveLeaderPrivate() },
                onSendToAgent = { chatId, sentText ->
                    val chat = privateStore.chat(chatId)
                    val agentId = chat?.participants
                        ?.firstOrNull { it != DEFAULT_USER_ID }
                    val agent = agentId?.let { WorkshopAgents.byId(it) }
                    if (chat != null && agent != null) {
                        // Batch 15 item 4: private orders happen for
                        // real before any ordinary reply.
                        if (!executePrivateOrder(chatId, agent, sentText)) {
                        scope.launch {
                            val ok = privateAgentReply(
                                chatId, agent,
                                com.matheus.app.ai.UserIdentity.name, null
                            )
                            if (!ok) {
                                status = "تعذّر رد ${agent.arabicName} خاصاً: " +
                                    "لا مفتاح متاح أو خطأ مزود"
                            }
                        }
                        }
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        computerAgentId?.let { agentId ->
            AgentComputerScreen(
                agentId = agentId,
                onBack = { computerAgentId = null },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
    }
}

// ═════════════════════════════════════════════════════════════════════
//  إشعار حالة واحد أعلى الورشة (لا تكدّس بطاقات)
// ═════════════════════════════════════════════════════════════════════

private fun statusNoticeLabel(kind: StatusNoticeKind): String = when (kind) {
    StatusNoticeKind.WORKING -> "يستعمل الكمبيوتر…"
    StatusNoticeKind.DONE -> "أنجز مهمة"
    StatusNoticeKind.FAILED -> "تعثّر"
    StatusNoticeKind.NEEDS_PERMISSION -> "يطلب إذنك"
    StatusNoticeKind.QUESTION -> "يطرح سؤالاً"
}

private fun statusNoticeColor(kind: StatusNoticeKind): Color = when (kind) {
    StatusNoticeKind.WORKING -> WsAccent
    StatusNoticeKind.DONE -> WsGold
    StatusNoticeKind.FAILED -> Color(0xFFE0655A)
    StatusNoticeKind.NEEDS_PERMISSION, StatusNoticeKind.QUESTION -> WsWarn
}

/**
 * The one and only agent-status notice, floating at the top of the
 * workshop conversation. Exactly one card can show: a newer activity
 * replaces it, a plain notice vanishes after a few seconds, and the
 * mute toggle (saved in preferences by the caller) suppresses plain
 * notices. Permission/question requests come live from
 * [PermissionGate] — oldest first, one at a time with a "+N" hint —
 * and stay reachable (expandable card, or collapsed to a small
 * indicator) until آرام answers; they are never muted away and
 * never stack. Tapping a plain notice opens that agent's computer,
 * as before; an action card keeps its explicit "open his computer"
 * row so its answer field/buttons stay usable. All decisions live
 * in the pure [StatusNoticeLogic]; this only feeds it real events.
 * [onActivitySummary] keeps reporting the one-line header status.
 */
@Composable
private fun SingleStatusNotice(
    muted: Boolean,
    onToggleMuted: () -> Unit,
    onOpenAgent: (agentId: String) -> Unit,
    onActivitySummary: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val events by AgentActivityBus.events.collectAsState()
    val pending by PermissionGate.shared.pending.collectAsState()
    var noticeState by remember { mutableStateOf(StatusNoticeState(muted = muted)) }
    var collapsedPendingId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(muted) {
        noticeState = StatusNoticeLogic.setMuted(noticeState, muted)
    }

    // Latest plain activity offers itself into the single slot,
    // replacing whatever showed before. Permission/question events
    // are not offered from the bus: the live gate below owns them,
    // so an already-answered request can never stick on screen.
    val latest = events.lastOrNull()
    LaunchedEffect(latest) {
        val event = latest ?: return@LaunchedEffect
        val kind = when {
            event.status == EventStatus.FAILED ||
                event.kind == ComputerEventKind.ERROR -> StatusNoticeKind.FAILED
            event.kind == ComputerEventKind.TASK_DONE -> StatusNoticeKind.DONE
            event.kind == ComputerEventKind.NEEDS_PERMISSION ||
                event.kind == ComputerEventKind.QUESTION ||
                event.kind == ComputerEventKind.IDLE -> null
            // USING_COMPUTER / COMMAND / FILE_OP and any newer
            // activity kind: the detail line carries the specifics.
            else -> StatusNoticeKind.WORKING
        } ?: return@LaunchedEffect
        val base = if (noticeState.muted == muted) noticeState
            else StatusNoticeLogic.setMuted(noticeState, muted)
        noticeState = StatusNoticeLogic.offer(
            base,
            StatusNotice(
                id = "${event.agentId}|${event.kind}|${event.timestampMs}",
                agentId = event.agentId,
                kind = kind,
                detail = StatusNoticeLogic.cleanDetail(event.detail),
                createdAtMs = event.timestampMs
            ),
            nowMs = System.currentTimeMillis()
        )
    }

    // A plain notice disappears on its own after a few seconds.
    val currentPlain = noticeState.current
    LaunchedEffect(currentPlain?.id, currentPlain?.expiresAtMs) {
        val expiresAt = currentPlain?.expiresAtMs ?: return@LaunchedEffect
        val waitMs = expiresAt - System.currentTimeMillis()
        if (waitMs > 0) delay(waitMs)
        noticeState = StatusNoticeLogic.expire(noticeState, System.currentTimeMillis())
    }

    // Oldest unanswered request first, so none of them starves.
    val pendingSorted = pending.sortedBy { it.createdAt }
    val firstPending = pendingSorted.firstOrNull()
    var answerText by remember(firstPending?.id) { mutableStateOf("") }
    val pendingNotice = firstPending?.let { request ->
        StatusNotice(
            id = "pending:${request.id}",
            agentId = request.agentId,
            kind = if (request.kind == PendingKind.PERMISSION) {
                StatusNoticeKind.NEEDS_PERMISSION
            } else {
                StatusNoticeKind.QUESTION
            },
            detail = listOf(request.action, request.detail)
                .filter { it.isNotBlank() }.distinct().joinToString(" — "),
            createdAtMs = request.createdAt
        )
    }
    val visible = StatusNoticeLogic.resolve(
        noticeState, pendingNotice, System.currentTimeMillis()
    )

    // One-line header status, as before: waiting-for-you wins, then
    // who is on his computer now (latest event per agent decides).
    val runningAgents = events.groupBy { it.agentId }.values
        .mapNotNull { agentEvents -> agentEvents.maxByOrNull { it.timestampMs } }
        .filter { it.status == EventStatus.RUNNING && it.kind != ComputerEventKind.IDLE }
        .sortedByDescending { it.timestampMs }
    fun agentName(agentId: String): String =
        WorkshopAgents.byId(agentId)?.displayName ?: agentId
    val summary = when {
        firstPending != null -> "${agentName(firstPending.agentId)} بانتظار ردّك"
        runningAgents.isNotEmpty() ->
            "${agentName(runningAgents.first().agentId)} يستعمل الكمبيوتر…" +
                if (runningAgents.size > 1) " (+${runningAgents.size - 1})" else ""
        else -> null
    }
    LaunchedEffect(summary) { onActivitySummary(summary) }

    if (visible == null) return
    val agent = WorkshopAgents.byId(visible.agentId)
    val color = statusNoticeColor(visible.kind)
    val collapsed = visible.requiresAction && collapsedPendingId == visible.id

    if (collapsed) {
        // Small indicator: the request is one tap away, never lost,
        // and it does not cover the conversation.
        Surface(
            color = WsPanel.copy(alpha = 0.97f), shape = RoundedCornerShape(50),
            shadowElevation = 4.dp,
            modifier = modifier
                .border(1.dp, color.copy(alpha = 0.7f), RoundedCornerShape(50))
                .clickable { collapsedPendingId = null }
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Notifications, null, tint = color,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "${agentName(visible.agentId)} بانتظار ردّك" +
                        if (pendingSorted.size > 1) " (+${pendingSorted.size - 1})" else "",
                    color = WsSilver, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Default.KeyboardArrowDown, "فتح الطلب",
                    tint = WsMuted, modifier = Modifier.size(16.dp)
                )
            }
        }
        return
    }

    Surface(
        color = WsPanel.copy(alpha = 0.97f), shape = RoundedCornerShape(14.dp),
        shadowElevation = 4.dp,
        modifier = modifier.fillMaxWidth()
            .border(1.dp, color.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
            // Plain notice: tap opens the agent's computer, as before.
            // Action card: the explicit row below opens it, so the
            // approve/deny/answer controls keep their taps.
            .clickable(enabled = !visible.requiresAction) {
                onOpenAgent(visible.agentId)
            }
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (agent != null) AgentAvatar(agent, 26)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "${agentName(visible.agentId)} ${statusNoticeLabel(visible.kind)}",
                        color = WsSilver, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    if (visible.detail.isNotBlank()) {
                        if (visible.requiresAction) {
                            SelectionContainer {
                                Text(
                                    visible.detail, color = WsMuted, fontSize = 11.sp,
                                    lineHeight = 15.sp, maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            Text(
                                visible.detail, color = WsMuted, fontSize = 10.5.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                Icon(
                    when (visible.kind) {
                        StatusNoticeKind.DONE -> Icons.Default.CheckCircle
                        StatusNoticeKind.FAILED -> Icons.Default.Error
                        StatusNoticeKind.NEEDS_PERMISSION -> Icons.Default.Security
                        StatusNoticeKind.QUESTION -> Icons.Default.HelpOutline
                        StatusNoticeKind.WORKING -> Icons.Default.Computer
                    },
                    null, tint = color, modifier = Modifier.size(16.dp)
                )
                IconButton(
                    onClick = onToggleMuted, modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        if (muted) Icons.Default.NotificationsOff
                        else Icons.Default.Notifications,
                        if (muted) "تفعيل إشعارات الحالة" else "كتم إشعارات الحالة",
                        tint = if (muted) WsMuted else WsGold,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (visible.requiresAction) {
                    IconButton(
                        onClick = { collapsedPendingId = visible.id },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            Icons.Default.KeyboardArrowUp, "تصغير الطلب",
                            tint = WsMuted, modifier = Modifier.size(17.dp)
                        )
                    }
                } else {
                    IconButton(
                        onClick = {
                            noticeState = StatusNoticeLogic.dismiss(noticeState)
                        },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            Icons.Default.Close, "إخفاء الإشعار",
                            tint = WsMuted, modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            if (visible.requiresAction && firstPending != null) {
                if (pendingSorted.size > 1) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "+${pendingSorted.size - 1} طلبات أخرى بانتظارك — " +
                            "تظهر تباعاً بعد الرد على هذا الطلب",
                        color = WsWarn, fontSize = 10.5.sp
                    )
                }
                Spacer(Modifier.height(7.dp))
                if (firstPending.kind == PendingKind.PERMISSION) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { PermissionGate.shared.approve(firstPending.id) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = WsAccent, contentColor = Color.White
                            ),
                            modifier = Modifier.weight(1f).height(36.dp)
                        ) {
                            Icon(
                                Icons.Default.Check, null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text("موافقة", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { PermissionGate.shared.deny(firstPending.id) },
                            modifier = Modifier.weight(1f).height(36.dp)
                        ) {
                            Icon(
                                Icons.Default.Close, null,
                                tint = Color(0xFFE0655A),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "رفض", color = Color(0xFFE0655A),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = answerText,
                            onValueChange = { answerText = it },
                            modifier = Modifier.weight(1f),
                            placeholder = {
                                Text("اكتب ردّك على السؤال…", color = WsMuted)
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = WsGold,
                                unfocusedBorderColor = WsGoldSoft,
                                focusedTextColor = WsSilver,
                                unfocusedTextColor = WsSilver,
                                cursorColor = WsGold
                            ),
                            minLines = 1, maxLines = 3
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                val text = answerText.trim()
                                if (text.isNotEmpty()) {
                                    PermissionGate.shared.answer(firstPending.id, text)
                                    answerText = ""
                                }
                            },
                            enabled = answerText.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = WsGold,
                                contentColor = Color(0xFF1A1405)
                            )
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Send, null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text("رد", fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Row(
                    Modifier.clickable { onOpenAgent(visible.agentId) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Computer, null, tint = WsGold,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("فتح كمبيوتره الحي", color = WsGold, fontSize = 11.sp)
                }
            }
        }
    }
}

// ═════════════════════════════════════════════════════════════════════
//  بطاقة تسجيل دخول حية داخل المحادثة (واحدة فقط، قابلة للتصغير)
// ═════════════════════════════════════════════════════════════════════

/**
 * In-chat login card: when a task needs آرام's account on a site, this
 * single card appears in the conversation (not a system report) with
 * the site name and why, a «تسجيل الدخول» button opening the official
 * page in the app WebView, cancel/later, minimize, and — after آرام
 * logs in himself — «سجّلت، أكملوا المهمة» which resumes the agents
 * from where they stopped. No passwords are stored by the app and no
 * CAPTCHA/verification is bypassed.
 */
@Composable
private fun LoginRequestCard(
    request: LoginRequest,
    minimized: Boolean,
    onToggleMinimize: () -> Unit,
    onLogin: () -> Unit,
    onDone: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        color = WsPanel,
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, WsGold),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🔐", fontSize = 17.sp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "تسجيل الدخول مطلوب: ${request.site.nameAr} (${request.site.nameEn})",
                    color = WsGold, fontSize = 14.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onToggleMinimize, modifier = Modifier.size(28.dp)) {
                    Icon(
                        if (minimized) Icons.Default.KeyboardArrowUp
                        else Icons.Default.KeyboardArrowDown,
                        if (minimized) "توسيع" else "تصغير",
                        tint = WsMuted, modifier = Modifier.size(17.dp)
                    )
                }
            }
            if (!minimized) {
                Text(request.reasonAr, color = WsSilver, fontSize = 12.sp)
                Text(
                    "تسجّل بنفسك في الصفحة الرسمية؛ التطبيق لا يحفظ كلمة سرك ولا يتجاوز أي تحقق.",
                    color = WsMuted, fontSize = 11.sp
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onLogin,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = WsGold, contentColor = Color(0xFF1A1405)
                        )
                    ) { Text("تسجيل الدخول", fontSize = 13.sp) }
                    OutlinedButton(onClick = onDone) {
                        Text("سجّلت، أكملوا المهمة", fontSize = 12.sp, color = WsSilver)
                    }
                    TextButton(onClick = onDismiss) {
                        Text("لاحقاً", fontSize = 12.sp, color = WsMuted)
                    }
                }
            }
        }
    }
}

/** Official site page in the app WebView for آرام to log in himself. */
@Composable
private fun LoginWebViewDialog(
    request: LoginRequest,
    onClose: () -> Unit,
    onDone: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(color = WsPanel, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "🔐 ${request.site.nameAr} (${request.site.nameEn}) — سجّل دخولك بنفسك",
                        color = WsGold, fontSize = 14.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                        Icon(
                            Icons.Default.Close, "إغلاق",
                            tint = WsMuted, modifier = Modifier.size(18.dp)
                        )
                    }
                }
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = {
                        android.webkit.CookieManager.getInstance()
                            .setAcceptCookie(true)
                        android.webkit.WebView(context).apply {
                            android.webkit.CookieManager.getInstance()
                                .setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webViewClient = android.webkit.WebViewClient()
                            loadUrl(request.site.loginUrl)
                        }
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
                Row(
                    Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onDone,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = WsGold, contentColor = Color(0xFF1A1405)
                        ),
                        modifier = Modifier.weight(1f)
                    ) { Text("سجّلت دخولي — أكملوا المهمة") }
                    OutlinedButton(onClick = onClose) {
                        Text("لاحقاً", color = WsSilver)
                    }
                }
            }
        }
    }
}

/**
 * Private chats (batch 14 items 6/13/15): same bubble look as the
 * main conversation (avatar, name, time, capped width), fully
 * scrollable list + conversation, sanitized display (no raw cards /
 * absent tags / internal tokens even in old stored messages), voice
 * notes playable, rich cards rendered. Aram can read every private
 * chat; he can write only where he is a participant.
 */
@Composable
private fun PrivateChatsOverlay(
    store: PrivateChatStore,
    tick: Int,
    agentName: (String) -> String,
    onBack: () -> Unit,
    openChatId: String?,
    onOpenChat: (String?) -> Unit,
    onChanged: () -> Unit,
    onSendToAgent: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val chats = remember(tick) {
        store.chatsVisibleTo(DEFAULT_USER_ID).sortedByDescending { it.createdAtMs }
    }
    val open = openChatId?.let { store.chat(it) }
    var draft by remember(openChatId) { mutableStateOf("") }
    Column(modifier.background(WsBg).imePadding().padding(horizontal = 12.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (open != null) onOpenChat(null) else onBack() }) {
                Text("رجوع", color = WsGold)
            }
            Text(
                if (open == null) "المحادثات الخاصة (${chats.size})"
                else "خاصة: ${agentName(open.initiatorId)} ↔ ${agentName(open.peerId)}",
                color = WsSilver, fontSize = 17.sp, fontWeight = FontWeight.Bold
            )
        }
        Text(
            "تستطيع قراءة كل المحادثات الخاصة. لا يُنشر شيء منها في " +
                "المجموعة إلا بموافقة الطرفين.",
            color = WsMuted, fontSize = 11.5.sp
        )
        Spacer(Modifier.height(8.dp))
        if (open == null) {
            if (chats.isEmpty()) {
                Text(
                    "لا محادثات خاصة بعد. اطلب وكيلاً باسمه «روز راسليني خاص» " +
                        "أو حين يحتاج وكيل زميله على انفراد ستظهر هنا.",
                    color = WsMuted, fontSize = 13.sp
                )
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(chats, key = { it.id }) { chat ->
                    val other = listOf(chat.initiatorId, chat.peerId)
                        .firstOrNull { it != DEFAULT_USER_ID }
                    val agent = other?.let { WorkshopAgents.byId(it) }
                    Surface(
                        color = WsPanel, shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                            .border(1.dp, WsGoldSoft, RoundedCornerShape(14.dp))
                            .clickable { onOpenChat(chat.id) }
                    ) {
                        Row(
                            Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (agent != null) {
                                AgentAvatar(agent, 40)
                                Spacer(Modifier.width(10.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${agentName(chat.initiatorId)} ↔ ${agentName(chat.peerId)}" +
                                        " • ${chat.kind.labelAr}" +
                                        if (chat.isActive) "" else " • مغلقة",
                                    color = WsSilver, fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    chat.topic, color = WsMuted, fontSize = 12.sp,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${chat.messages.size} رسالة",
                                    color = WsAccent, fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }
        } else {
            val listState = rememberLazyListState()
            LaunchedEffect(open.id, open.messages.size) {
                if (open.messages.isNotEmpty()) {
                    listState.animateScrollToItem(open.messages.size - 1)
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(open.messages, key = { it.id }) { message ->
                    val mine = message.authorId == DEFAULT_USER_ID
                    val agent = WorkshopAgents.byId(message.authorId)
                    val peer = open.participants
                        .firstOrNull { it != message.authorId }
                        ?.let { WorkshopAgents.byId(it) }
                    // Defensive display cleanup for old dirty messages.
                    val displayText = if (agent != null) {
                        com.matheus.app.ai.workshop.ChatContextGuard
                            .cleanPrivateReply(
                                message.text, agent, peer, WorkshopAgents.all
                            )
                    } else {
                        com.matheus.app.ai.workshop.ChatContextGuard
                            .stripInternalTokens(message.text)
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        horizontalArrangement =
                            if (mine) Arrangement.End else Arrangement.Start,
                        verticalAlignment = Alignment.Top
                    ) {
                        if (!mine && agent != null) {
                            AgentAvatar(agent, 34)
                            Spacer(Modifier.width(6.dp))
                        }
                        Surface(
                            color = if (mine) Color(0xFF0B4F3A) else WsPanel,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.widthIn(max = 320.dp)
                                .border(1.dp, WsGoldSoft, RoundedCornerShape(14.dp))
                        ) {
                            Column(Modifier.padding(horizontal = 11.dp, vertical = 7.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        agentName(message.authorId),
                                        color = WsGold, fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        java.text.SimpleDateFormat(
                                            "HH:mm", java.util.Locale("ar")
                                        ).format(java.util.Date(message.atMs)),
                                        color = WsMuted, fontSize = 9.sp
                                    )
                                }
                                if (message.voiceAudioPath != null) {
                                    VoiceNotePlayer(
                                        audioPath = message.voiceAudioPath,
                                        durationSec = message.voiceDurationSec,
                                        peaks = message.voicePeaks,
                                        accent = WsGold,
                                        fallbackText = message.text,
                                        fallbackAgent = agent
                                    )
                                } else if (displayText.isNotBlank()) {
                                    SelectionContainer {
                                        Text(
                                            displayText, color = WsSilver,
                                            fontSize = 13.5.sp
                                        )
                                    }
                                }
                                message.richCard?.let { card ->
                                    Spacer(Modifier.height(6.dp))
                                    Surface(
                                        color = Color(0xFF101820),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(Modifier.padding(10.dp)) {
                                            Text(
                                                card.title, color = WsGold,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            if (card.body.isNotBlank()) {
                                                Text(
                                                    com.matheus.app.ai.workshop
                                                        .ChatContextGuard
                                                        .stripInternalTokens(card.body),
                                                    color = WsSilver, fontSize = 12.sp
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val iAmParticipant = DEFAULT_USER_ID in open.participants
            if (open.isActive && iAmParticipant) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        draft, { draft = it }, modifier = Modifier.weight(1f),
                        label = { Text("رسالة خاصة") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = WsGold,
                            unfocusedBorderColor = WsGoldSoft,
                            focusedTextColor = WsSilver,
                            unfocusedTextColor = WsSilver,
                            cursorColor = WsGold
                        )
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = draft.isNotBlank(),
                        onClick = {
                            val text = draft.trim()
                            draft = ""
                            val result = store.sendMessage(
                                open.id, DEFAULT_USER_ID, text,
                                System.currentTimeMillis()
                            )
                            if (result is PrivateChatResult.Ok) {
                                onChanged()
                                onSendToAgent(open.id, text)
                            }
                        }
                    ) { Text("إرسال") }
                }
                TextButton(onClick = {
                    store.closeChat(
                        open.id, DEFAULT_USER_ID, "انتهى الموضوع",
                        System.currentTimeMillis()
                    )
                    onChanged()
                    onOpenChat(null)
                }) { Text("إنهاء المحادثة والرجوع للمجموعة", color = WsWarn) }
            } else if (open.isActive) {
                Text(
                    "👁️ تقرأ محادثة الوكيلين الخاصة كما طلبت؛ الكتابة فيها " +
                        "لطرفيها فقط حتى لا تتحول لمجموعة.",
                    color = WsMuted, fontSize = 11.5.sp,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        }
    }
}
