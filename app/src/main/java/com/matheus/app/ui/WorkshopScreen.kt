package com.matheus.app.ui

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.matheus.app.ai.WorkshopGroupAvatar
import com.matheus.app.ai.WorkshopGroupInfo
import com.matheus.app.ai.WorkshopPanel
import com.matheus.app.ai.catalog.AppCatalog
import com.matheus.app.ai.internet.InternetScope
import com.matheus.app.ai.workshop.AgentAvailability
import com.matheus.app.ai.workshop.ExecutionPlanner
import com.matheus.app.ai.workshop.ProviderWorkshopRunner
import com.matheus.app.ai.workshop.WorkshopEngine
import com.matheus.app.ai.workshop.WorkshopExecutionPlan
import com.matheus.app.ai.workshop.WorkshopLimits
import com.matheus.app.ai.workshop.WorkshopMessage
import com.matheus.app.ai.workshop.WorkshopPlanExecutor
import com.matheus.app.ai.workshop.WorkshopRepository
import com.matheus.app.ai.workshop.WorkshopPromptEnrichment
import com.matheus.app.ai.workshop.parallelWorkshopExecutor
import com.matheus.app.ai.workshop.workshopAvailability
import com.matheus.app.background.AssistantNotifications
import com.matheus.app.buildInternetRunner
import com.matheus.app.executeCommand
import kotlinx.coroutines.Dispatchers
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
 * bar, floating activity chips, and a pill composer. [WorkshopPanel]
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

    fun executePlan(plan: WorkshopExecutionPlan, baseMessages: List<WorkshopMessage>) {
        if (plan.steps.isEmpty()) {
            appendSystem(
                "لا خطة قابلة للتنفيذ بعد؛ ناقش الموضوع مع الوكلاء أولاً أو اكتب «نفّذ:» متبوعة بخطوات صريحة سطراً لكل خطوة.",
                baseMessages
            )
            return
        }
        busy = true
        stopFlag.set(false)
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
            reportResult.fold(
                { execution ->
                    pinnedTask = execution.task
                    status = "انتهى التنفيذ: ${execution.succeeded}/${execution.results.size} خطوات نجحت"
                    appendSystem(execution.render(), baseMessages)
                    AssistantNotifications.notifyAssistantMessage(
                        context, "ورشة الوكلاء — تقرير التنفيذ",
                        "${execution.succeeded}/${execution.results.size} خطوات نجحت"
                    )
                },
                { error ->
                    status = "تعذّر تنفيذ الخطة: ${error.message ?: error.javaClass.simpleName}"
                    appendSystem("تعذّر تنفيذ الخطة: ${error.message ?: error.javaClass.simpleName}", baseMessages)
                }
            )
        }
    }

    fun onSend(text: String, replyToId: String?) {
        if (busy) return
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
                    WorkshopLimits(maxRounds = 3),
                    shouldStop = { stopFlag.get() },
                    promptEnricher = WorkshopPromptEnrichment.enricher(context),
                    onTyping = { agent -> typingAgent = agent }
                )
                runCatching {
                    engine.discuss(
                        topic = text,
                        participants = readyAgents,
                        history = history,
                        replyToId = replyToId,
                        extraContext = AppCatalog.contextForAgent(text)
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
                },
                { error ->
                    status = "تعذّر النقاش: ${error.message ?: error.javaClass.simpleName}"
                    appendSystem("تعذّر النقاش: ${error.message ?: error.javaClass.simpleName}")
                }
            )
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
                    IconButton(
                        onClick = { showGroupInfo = true },
                        modifier = Modifier.size(38.dp)
                            .border(1.dp, WsGoldSoft, CircleShape)
                    ) {
                        Icon(
                            Icons.Default.Groups, "معلومات المجموعة والأعضاء",
                            tint = WsGold, modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.size(38.dp)
                            .border(1.dp, WsGoldSoft, CircleShape)
                    ) {
                        Icon(
                            Icons.Default.Settings, "إعدادات المفاتيح",
                            tint = WsGold, modifier = Modifier.size(18.dp)
                        )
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

            // Messages + composer, with live activity chips floating
            // over the top of the conversation (no agent list here).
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
                    modifier = Modifier.fillMaxSize()
                )
                AgentActivityStrip(
                    onOpenAgent = { computerAgentId = it },
                    onActivitySummary = { activitySummary = it },
                    modifier = Modifier.align(Alignment.TopCenter)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
        }

        if (showGroupInfo) {
            WorkshopGroupInfo(
                availability = availability,
                onBack = { showGroupInfo = false },
                onOpenAgent = { computerAgentId = it },
                onOpenSettings = onOpenSettings,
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
