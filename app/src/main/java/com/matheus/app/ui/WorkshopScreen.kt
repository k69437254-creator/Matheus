package com.matheus.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ApkReport
import com.matheus.app.FridaEngine
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.MatheuxTask
import com.matheus.app.ai.MatheuxTaskRepository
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

private const val WORKSHOP_ID = "main-workshop"

/**
 * Item 11: full-screen agents workshop. [WorkshopPanel] is bound to the
 * real discussion engine, file persistence, and plan execution through
 * the app's actual tools; the ordered task is pinned and the execution
 * report lands back in the conversation. Agents without a saved key
 * show their real state and the user is routed to Settings — keys are
 * added there, where every AiProvider (including the new ones) appears.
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

    LaunchedEffect(Unit) {
        val (loadedMessages, loadedAvailability, loadedPinned) = withContext(Dispatchers.IO) {
            Triple(
                repository.load(WORKSHOP_ID),
                workshopAvailability(vault, settings),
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
                "لا وكيل جاهزاً بعد: لم يُحفظ مفتاح لأي مزود. أضف مفاتيح المزودين من الإعدادات — تظهر هناك كل المزودين — وسيظهر كل وكيل بمفتاحه هنا دون اختلاق ردود.",
                messages + userMessage
            )
            status = "لا مفاتيح محفوظة؛ افتح الإعدادات لإضافة مفتاح مزود"
            return
        }

        busy = true
        stopFlag.set(false)
        status = "الوكلاء يتناقشون (${readyAgents.size} جاهز)…"
        val history = messages
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val engine = WorkshopEngine(
                    ProviderWorkshopRunner(AiProviderClient(vault), settings, context = context),
                    WorkshopLimits(maxRounds = 3),
                    shouldStop = { stopFlag.get() },
                    promptEnricher = WorkshopPromptEnrichment.enricher(context)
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

    // The chat stays composed underneath; an agent's live computer
    // overlays it so discussion state (draft/reply) survives the trip.
    Box(modifier.fillMaxSize().background(WsBg)) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Groups, null, tint = WsGold, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("ورشة الوكلاء", color = WsSilver, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text(
                    "نقاش جماعي أو @tag لوكيل محدد، ثم «نفّذ» لتنفيذ الخطة بأدوات حقيقية",
                    color = WsMuted, fontSize = 11.sp, lineHeight = 15.sp
                )
            }
            OutlinedButton(onClick = onOpenSettings) {
                Icon(Icons.Default.Settings, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("المفاتيح", fontSize = 11.sp)
            }
        }

        if (availability.isNotEmpty() && readyAgents.isEmpty()) {
            Surface(
                color = WsPanel, shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, WsGoldSoft, RoundedCornerShape(16.dp))
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("لا مفاتيح محفوظة بعد", color = WsGold, fontWeight = FontWeight.Bold)
                    Text(
                        "كل وكيل هنا هو مزود AI بمفتاحه المحفوظ. أضف مفتاحاً واحداً على الأقل من الإعدادات — تظهر هناك كل المزودين — وسيبدأ النقاش فعلياً.",
                        color = WsMuted, fontSize = 12.sp, lineHeight = 17.sp
                    )
                    Button(
                        onClick = onOpenSettings,
                        colors = ButtonDefaults.buttonColors(containerColor = WsAccent, contentColor = Color.White)
                    ) { Text("فتح الإعدادات لإضافة مفتاح", fontWeight = FontWeight.Bold) }
                }
            }
        }

        pinnedTask?.let { task ->
            Surface(
                color = Color(0xFF0B2E22), shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, WsGold, RoundedCornerShape(14.dp))
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.PushPin, null, tint = WsGold, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "مهمة مثبّتة • ${task.status}" +
                                (task.resultSummary?.let { " • $it" } ?: ""),
                            color = WsGold, fontWeight = FontWeight.Bold, fontSize = 11.sp
                        )
                        Text(task.query, color = WsSilver, fontSize = 12.sp, maxLines = 2)
                    }
                    if (busy) CircularProgressIndicator(
                        Modifier.size(16.dp), color = WsAccent, strokeWidth = 2.dp
                    ) else OutlinedButton(onClick = {
                        scope.launch(Dispatchers.IO) {
                            runCatching { taskRepository.pin(task, pinned = false) }
                        }
                        pinnedTask = null
                    }) { Text("إلغاء التثبيت", fontSize = 11.sp) }
                }
            }
        }

        if (!busy && executableSteps > 0) {
            Button(
                onClick = { executePlan(discussionPlan, messages) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = WsAccent, contentColor = Color.White)
            ) {
                Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    "تنفيذ خطة النقاش ($executableSteps خطوات قابلة للتنفيذ من ${discussionPlan.steps.size})",
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Live agent status: running tabs stay pinned, done/question
        // popups auto-dismiss, permission/question cards wait for an
        // answer; tapping any of them opens that agent's computer.
        AgentActivityStrip(onOpenAgent = { computerAgentId = it })

        WorkshopPanel(
            availability = availability,
            messages = messages,
            busy = busy,
            onSend = { text, replyToId -> onSend(text, replyToId) },
            onStop = {
                stopFlag.set(true)
                status = "طلبت الإيقاف؛ سيتوقف النقاش/التنفيذ عند الخطوة التالية"
            },
            modifier = Modifier.weight(1f)
        )

        if (status.isNotBlank()) {
            Text(status, color = Color(0xFFFFD08A), fontSize = 11.sp, lineHeight = 15.sp)
        }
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
