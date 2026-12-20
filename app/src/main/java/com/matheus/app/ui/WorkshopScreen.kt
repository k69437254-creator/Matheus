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
        DEFAULT_USER_ID, "user" -> "آرام"
        "system" -> "النظام"
        else -> WorkshopAgents.byId(id)?.arabicName ?: id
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
                        privateStore.sendMessage(
                            opened.chat.id, agent.id,
                            "آرام، أريد أكلمك على انفراد: $reason", now
                        )
                        appendSystem(
                            "📩 ${agent.arabicName} فتح محادثة خاصة مع " +
                                "${agentName(peerId)} (${kind.labelAr}). " +
                                "ما يقال فيها يبقى خاصاً."
                        )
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

    fun executePlan(rawPlan: WorkshopExecutionPlan, baseMessages: List<WorkshopMessage>) {
        // The leader assigns owners, draws the real plan image into the
        // chat, orders execution, and only then work actually starts.
        val plan = rawPlan.assigned(readyAgents)
        val leader = plan.leader(readyAgents)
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
        busy = true
        stopFlag.set(false)
        AutonomyStore(context).setSensitiveTaskActive(true)
        status = if (readyAgents.isNotEmpty()) "الوكلاء يقسّمون المهام ويعملون بالتوازي على كمبيوتراتهم…" else "جارٍ تنفيذ الخطة بأدوات Matheus الحقيقية…"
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
                    if (readyAgents.isNotEmpty()) {
                        parallelWorkshopExecutor(context, vault, settings, readyAgents)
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

    fun onSend(rawText: String, replyToId: String?) {
        AutonomyStore(context).markUserActivity()
        // Item 6: >10 API keys pasted in one message are extracted,
        // tested, merged into the pools and shared fairly; the chat
        // only ever shows the redacted text + a per-key report.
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
        // Task needs Aram's account on a site: show the login card in
        // chat (one at a time) while agents keep working on the rest.
        LoginRequestDetector.detect(text)?.let { request ->
            if (loginRequest?.site?.nameEn != request.site.nameEn) {
                loginRequest = request
                loginMinimized = false
            }
        }
        if (busy) {
            // Talk while they write: show it now, hand it to the engine
            // for the next step, keep their work running.
            val interjection = WorkshopMessage(
                authorId = "user", text = text, replyToId = replyToId
            )
            interjectionQueue.add(interjection)
            persist(messages + interjection)
            status = "وصلت رسالتك إلى الوكلاء وستدخل سياقهم في الخطوة التالية دون إيقاف عملهم"
            return
        }
        // «نفّذ» turns the discussion (or dictated lines) into a real plan.
        if (WorkshopOrderDetector.isExecutionOrder(text)) {
            val userMessage = WorkshopMessage(authorId = "user", text = text, replyToId = replyToId)
            val base = messages + userMessage
            persist(base)
            val dictated = WorkshopOrderDetector.dictatedLines(text)
            val plan = if (dictated.isNotEmpty()) {
                ExecutionPlanner.fromLines(text.take(80), dictated)
            } else {
                ExecutionPlanner.fromDiscussion(text.take(80), messages)
            }
            if (plan.steps.none { it.executable }) {
                appendSystem(
                    buildString {
                        appendLine("لا خطوات قابلة للتنفيذ بأدوات حقيقية في النقاش الحالي.")
                        if (plan.steps.isNotEmpty()) appendLine(plan.render())
                        append("اطلب من الوكلاء خطة مرقّمة بأوامر صريحة (مثل «افحص التطبيق» أو «ابحث في الإنترنت عن …») ثم قل «نفّذ».")
                    },
                    base
                )
            } else {
                executePlan(plan, base)
            }
            return
        }

        // Item 7: an explicit work order (create a site/app/…) starts
        // real execution immediately — plan, distribute, tools,
        // files — instead of endless discussion. Discussion only
        // when Aram asks to discuss.
        if (readyAgents.isNotEmpty() && ExecutionIntent.isWorkRequest(text) &&
            com.matheus.app.ai.workshop.DiscussionIntent.detect(text) == null
        ) {
            val userMessage = WorkshopMessage(authorId = "user", text = text, replyToId = replyToId)
            val base = messages + userMessage
            persist(base)
            status = "طلب عمل صريح: يبدأ التنفيذ الحقيقي الآن دون نقاش مطوّل"
            executePlan(
                ExecutionPlanner.fromLines(
                    text.take(80), ExecutionIntent.planLines(text)
                ),
                base
            )
            return
        }

        if (readyAgents.isEmpty()) {
            val userMessage = WorkshopMessage(authorId = "user", text = text, replyToId = replyToId)
            appendSystem(
                "لا وكيل بمفتاح محفوظ بعد: لم يُحفظ مفتاح لأي مزود. أضف مفاتيح المزودين من الإعدادات — تظهر هناك كل المزودين — وسيظهر كل وكيل بمفتاحه هنا دون اختلاق ردود.",
                messages + userMessage
            )
            status = "لا مفاتيح محفوظة؛ افتح الإعدادات لإضافة مفتاح مزود"
            return
        }

        busy = true
        stopFlag.set(false)
        status = "الوكلاء يتناقشون (${readyAgents.size} بمفتاح محفوظ)…"
        val history = messages
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val engine = WorkshopEngine(
                    ProviderWorkshopRunner(AiProviderClient(vault), settings, context = context),
                    WorkshopLimits(), // realistic flow: consensus / no-new-substance / Aram stops; high safety ceiling only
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
                        participants = readyAgents,
                        history = history,
                        replyToId = replyToId,
                        extraContext = AppCatalog.contextForAgent(text),
                        availability = availability
                    ) { message ->
                        // Live stream into the chat; replace on reaction updates.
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
                    status = "انتهى النقاش: ${discussion.stoppedReason} • ${discussion.roundsUsed} جولات" +
                        if (discussion.unavailable.isNotEmpty()) " • غير متاح: ${discussion.unavailable.size}" else ""
                    AssistantNotifications.notifyAssistantMessage(
                        context, "ورشة الوكلاء", "انتهى النقاش: ${discussion.stoppedReason}"
                    )
                    val leftover = generateSequence { interjectionQueue.poll() }.toList()
                    if (leftover.isNotEmpty()) {
                        // Sent while the last round was closing: answer
                        // them now rather than dropping them (remove the
                        // already-shown copies first to avoid duplicates).
                        messages = messages.filterNot { m ->
                            leftover.any { it.id == m.id }
                        }
                        onSend(
                            leftover.joinToString("\n") { it.text },
                            leftover.firstOrNull()?.replyToId
                        )
                    }
                },
                { error ->
                    status = "تعذّر النقاش: ${error.message ?: error.javaClass.simpleName}"
                    appendSystem("تعذّر النقاش: ${error.message ?: error.javaClass.simpleName}")
                }
            )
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
    fun onCardAction(
        option: String,
        card: com.matheus.app.ai.workshop.RichCard? = null
    ) {
        val rejected = option.contains("أرفض") || option.contains("إلغاء")
        val action = card?.effectiveAction()
            ?: com.matheus.app.ai.workshop.CardAction.NONE
        when {
            rejected -> {
                stopFlag.set(true)
                appendSystem("رفض آرام «$option»؛ أُلغي العمل المرتبط بالبطاقة ولم يُنفَّذ.")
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
                    "✅ أكّد آرام النطاق المصرّح به حرفياً: $scope — سُجّل التأكيد " +
                        "في نظام التطبيق وبدأ الفحص الآن بالأدوات الحقيقية."
                )
                val plan = ExecutionPlanner.fromDiscussion(
                    "فحص النطاق المصرّح: $scope", messages
                )
                if (plan.steps.any { it.executable }) {
                    executePlan(plan, messages)
                } else {
                    onSend(
                        "نفّذ: افحص $scope فحصاً مصرّحاً به الآن بالأدوات " +
                            "والكمبيوترات والإنترنت، وابدأ فوراً دون سؤال إضافي",
                        null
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
                    onSend("افتحوا تبويبة الحساب الرسمية المطلوبة الآن", null)
                }
            }
            action == com.matheus.app.ai.workshop.CardAction.GRANT_PERMISSION -> {
                uiPrefs.edit()
                    .putLong("card_permission_granted_at", System.currentTimeMillis())
                    .apply()
                appendSystem("✅ منح آرام الإذن المطلوب في البطاقة حرفياً؛ يُستأنف العمل الآن.")
                onSend("وافقت على الإذن المطلوب؛ تابعوا التنفيذ فوراً بالأدوات", null)
            }
            action == com.matheus.app.ai.workshop.CardAction.START_PLAN_EXECUTION -> {
                val plan = ExecutionPlanner.fromDiscussion("خطة ورشة الوكلاء", messages)
                if (plan.steps.any { it.executable }) executePlan(plan, messages)
                else onSend("نفّذ الخطة المتفق عليها الآن بالأدوات الحقيقية", null)
            }
            action == com.matheus.app.ai.workshop.CardAction.SHOW_TOOLS ->
                onSend("اعرضوا أدوات الأمان المتاحة فعلاً مع ما تستطيع كل أداة فعله", null)
            action == com.matheus.app.ai.workshop.CardAction.CANCEL_WORK -> {
                stopFlag.set(true)
                appendSystem("أُلغي العمل الجاري بطلب آرام من البطاقة.")
            }
            option.contains("أدوات") ->
                onSend("اعرضوا أدوات الأمان المتاحة فعلاً", null)
            option.contains("النطاق") -> onCardAction(
                option,
                (card ?: com.matheus.app.ai.workshop.RichCard(
                    com.matheus.app.ai.workshop.RichCardType.REPORT, option
                )).copy(
                    action = com.matheus.app.ai.workshop.CardAction.CONFIRM_SCOPE_START_SCAN
                )
            )
            else -> onSend(option, null)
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
                onSendToAgent = { chatId, text ->
                    val chat = privateStore.chat(chatId)
                    val agentId = chat?.participants
                        ?.firstOrNull { it != DEFAULT_USER_ID }
                    val agent = agentId?.let { WorkshopAgents.byId(it) }
                    if (chat != null && agent != null) {
                        scope.launch {
                            val reply = withContext(Dispatchers.IO) {
                                ProviderWorkshopRunner(
                                    AiProviderClient(vault), settings, context = context
                                ).reply(
                                    agent, agent.systemPrompt(),
                                    "محادثة خاصة بينك وبين آرام (${chat.kind.labelAr}: " +
                                        "${chat.topic}). ما يقال هنا خاص ولا يُنشر في " +
                                        "المجموعة. رد طبيعياً باختصار.\n" +
                                        chat.messages.takeLast(12).joinToString("\n") {
                                            "${agentName(it.authorId)}: ${it.text}"
                                        }
                                )
                            }
                            reply.getOrNull()?.let { text2 ->
                                privateStore.sendMessage(
                                    chatId, agent.id, text2.take(2000),
                                    System.currentTimeMillis()
                                )
                                saveLeaderPrivate()
                            } ?: run {
                                status = "تعذّر رد ${agent.arabicName} خاصاً: " +
                                    (reply.exceptionOrNull()?.message ?: "لا مفتاح متاح")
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

/** Private chats list + one open private conversation (agent↔Aram). */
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
    Column(modifier.background(WsBg).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (open != null) onOpenChat(null) else onBack() }) {
                Text("رجوع", color = WsGold)
            }
            Text(
                if (open == null) "المحادثات الخاصة"
                else "خاصة: ${agentName(open.initiatorId)} ↔ ${agentName(open.peerId)}",
                color = WsSilver, fontSize = 17.sp, fontWeight = FontWeight.Bold
            )
        }
        Text(
            "ما يقال هنا خاص ولا يُنشر في المجموعة إلا بموافقة الطرفين. " +
                "الشكاوى يستطيع القائد/آرام التدخل فيها.",
            color = WsMuted, fontSize = 11.5.sp
        )
        Spacer(Modifier.height(10.dp))
        if (open == null) {
            if (chats.isEmpty()) {
                Text(
                    "لا محادثات خاصة بعد. حين يحتاج وكيل أن يكلمك على انفراد " +
                        "(فكرة أو شكوى أو ضرورة) ستظهر هنا مع إشعار.",
                    color = WsMuted, fontSize = 13.sp
                )
            }
            chats.forEach { chat ->
                Surface(
                    color = WsPanel, shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        .border(1.dp, WsGoldSoft, RoundedCornerShape(14.dp))
                        .clickable { onOpenChat(chat.id) }
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            "${agentName(chat.initiatorId)} ↔ ${agentName(chat.peerId)}" +
                                " • ${chat.kind.labelAr}" +
                                if (chat.isActive) "" else " • مغلقة",
                            color = WsSilver, fontWeight = FontWeight.Bold, fontSize = 13.sp
                        )
                        Text(chat.topic, color = WsMuted, fontSize = 12.sp, maxLines = 2)
                        Text(
                            "${chat.messages.size} رسالة",
                            color = WsAccent, fontSize = 11.sp
                        )
                    }
                }
            }
        } else {
            Column(Modifier.weight(1f)) {
                open.messages.forEach { message ->
                    val mine = message.authorId == DEFAULT_USER_ID
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        horizontalArrangement =
                            if (mine) Arrangement.End else Arrangement.Start
                    ) {
                        Surface(
                            color = if (mine) Color(0xFF0B4F3A) else WsPanel,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.border(
                                1.dp, WsGoldSoft, RoundedCornerShape(14.dp)
                            )
                        ) {
                            Column(Modifier.padding(horizontal = 11.dp, vertical = 7.dp)) {
                                Text(
                                    agentName(message.authorId),
                                    color = WsGold, fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                SelectionContainer {
                                    Text(message.text, color = WsSilver, fontSize = 13.5.sp)
                                }
                            }
                        }
                    }
                }
            }
            if (open.isActive) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        draft, { draft = it }, modifier = Modifier.weight(1f),
                        label = { Text("رسالة خاصة") }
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
            }
        }
    }
}
