package com.matheus.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.matheus.app.ai.AgentAvatar
import com.matheus.app.ai.computer.AgentActivityBus
import com.matheus.app.ai.computer.AgentComputer
import com.matheus.app.ai.computer.AgentComputers
import com.matheus.app.ai.computer.AgentMemories
import com.matheus.app.ai.computer.AgentMemoryStore
import com.matheus.app.ai.computer.ComputerEvent
import com.matheus.app.ai.computer.ComputerEventKind
import com.matheus.app.ai.computer.EventStatus
import com.matheus.app.ai.computer.FileEntry
import com.matheus.app.ai.computer.MemoryKind
import com.matheus.app.ai.computer.RemoteAuthType
import com.matheus.app.ai.computer.RemoteComputerConfig
import com.matheus.app.ai.computer.RemoteComputerStore
import com.matheus.app.ai.workshop.GitHubClient
import com.matheus.app.ai.workshop.GitHubTokenVault
import com.matheus.app.ai.workshop.PendingKind
import com.matheus.app.ai.workshop.PendingPermission
import com.matheus.app.ai.workshop.PermissionGate
import com.matheus.app.ai.workshop.WorkshopAgents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * =====================================================================
 *  نقاط الربط المركّزة (ComputerBridge)
 * =====================================================================
 * كل اتصال بحزمتي ai/computer و ai/workshop يمرّ عبر ComputerBridge
 * أدناه فقط، والواجهة نفسها تتعامل مع نماذج UI محلية
 * (AgentActivityUi / PendingUi). الواجهات الفعلية المطابَقة:
 *
 * ai.computer (AgentComputer.kt / AgentMemory.kt / RemoteComputer.kt):
 *  - AgentActivityBus.events: StateFlow<List<ComputerEvent>> حيث
 *    ComputerEvent(agentId, kind: ComputerEventKind, detail,
 *    timestampMs, status: EventStatus) و ComputerEventKind فيه
 *    USING_COMPUTER/TASK_DONE/NEEDS_PERMISSION/QUESTION/IDLE/
 *    COMMAND/FILE_OP/ERROR (الأخيران يُعرضان «يستعمل الكمبيوتر»،
 *    وERROR أو status=FAILED يُعرض «تعثّر»).
 *  - AgentComputers.forAgent(context, agentId): AgentComputer فيه
 *    root: File، workspaceDir(): File، stopCurrent()،
 *    suspend runCommand(command, timeoutMs, onLine): CommandResult
 *    (يبثّ سطراً سطراً عبر onLine)، listFiles(rel): List<FileEntry>،
 *    readFile(rel): String، writeFile(rel, content) — المسارات
 *    نسبية لجذر كمبيوتر الوكيل.
 *    ملاحظة للمنسّق: لا يوجد StateFlow لمخرجات تيرمنال الوكيل نفسه؛
 *    التيرمنال هنا يبثّ أوامر آرام اليدوية عبر onLine ويعرض أحداث
 *    الوكيل الحية من الناقل. إن أُضيف terminalLines لاحقاً يُربط هنا.
 *  - AgentMemories.forAgent(context, agentId): AgentMemoryStore فيه
 *    all(): List<MemoryEntry> (kind: MemoryKind, createdAtMs,
 *    importance, success)، metrics(): AgentMetrics، clear().
 *  - RemoteComputerStore(context) — إعداد SSH واحد مشترك (لا لكل
 *    وكيل): load(): RemoteComputerConfig?، save(config)،
 *    suspend test(): RemoteTestResult(ok, message, fingerprint, …).
 *    السرّ لا يُعرض؛ حقل فارغ في الواجهة = إبقاء المحفوظ.
 *
 * ai.workshop (PermissionGate.kt):
 *  - PermissionGate.shared.pending:
 *    StateFlow<List<PendingPermission>> حيث PendingPermission(id,
 *    agentId, kind: PendingKind, action, detail, createdAt,
 *    expiresAt)؛ ودوال approve(id)/deny(id)/answer(id, text).
 *
 * ai.workshop (GitHubAgent.kt):
 *  - GitHubTokenVault(context) — خزنة مشتركة واحدة: savePat(value)،
 *    saveClientId(value)، clientId(): String?، hasToken()،
 *    source(): String. حقل فارغ = إبقاء المحفوظ.
 *  - GitHubClient.fromVault(vault).verifyAccount():
 *    Result<GitHubAccount(login, name, htmlUrl)> — اختبار حقيقي.
 */

/** Local UI model mapped from ComputerEvent in [ComputerBridge]. */
private enum class ActivityKindUi {
    USING_COMPUTER, TASK_DONE, NEEDS_PERMISSION, QUESTION, IDLE, FAILED
}

private data class AgentActivityUi(
    val agentId: String,
    val kind: ActivityKindUi,
    val detail: String,
    val timestampMs: Long,
    val running: Boolean
)

/** Local UI model mapped from PendingPermission in [ComputerBridge]. */
private data class PendingUi(
    val id: String,
    val agentId: String,
    val kind: PendingKind,
    val detail: String,
    val timestampMs: Long
)

private object ComputerBridge {
    fun events(): StateFlow<List<ComputerEvent>> = AgentActivityBus.events
    fun pendingRaw(): StateFlow<List<PendingPermission>> = PermissionGate.shared.pending
    fun approve(id: String) = PermissionGate.shared.approve(id)
    fun deny(id: String) = PermissionGate.shared.deny(id)
    fun answer(id: String, text: String) = PermissionGate.shared.answer(id, text)

    fun toUi(event: ComputerEvent): AgentActivityUi = AgentActivityUi(
        agentId = event.agentId,
        kind = when {
            event.status == EventStatus.FAILED ||
                event.kind == ComputerEventKind.ERROR -> ActivityKindUi.FAILED
            event.kind == ComputerEventKind.USING_COMPUTER ||
                event.kind == ComputerEventKind.COMMAND ||
                event.kind == ComputerEventKind.FILE_OP -> ActivityKindUi.USING_COMPUTER
            event.kind == ComputerEventKind.TASK_DONE -> ActivityKindUi.TASK_DONE
            event.kind == ComputerEventKind.NEEDS_PERMISSION ->
                ActivityKindUi.NEEDS_PERMISSION
            event.kind == ComputerEventKind.QUESTION -> ActivityKindUi.QUESTION
            else -> ActivityKindUi.IDLE
        },
        detail = event.detail,
        timestampMs = event.timestampMs,
        running = event.status == EventStatus.RUNNING &&
            event.kind != ComputerEventKind.IDLE
    )

    fun toUi(request: PendingPermission): PendingUi = PendingUi(
        id = request.id,
        agentId = request.agentId,
        kind = request.kind,
        detail = listOf(request.action, request.detail)
            .filter { it.isNotBlank() }.distinct().joinToString(" — "),
        timestampMs = request.createdAt
    )

    fun computer(context: Context, agentId: String): AgentComputer =
        AgentComputers.forAgent(context.applicationContext, agentId)

    fun memory(context: Context, agentId: String): AgentMemoryStore =
        AgentMemories.forAgent(context.applicationContext, agentId)

    // ── GitHub (خزنة مشتركة واحدة) ──
    private fun githubVault(context: Context): GitHubTokenVault =
        GitHubTokenVault(context.applicationContext)

    fun githubClientId(context: Context): String =
        githubVault(context).clientId().orEmpty()

    fun githubHasToken(context: Context): Boolean = githubVault(context).hasToken()

    fun githubSource(context: Context): String = githubVault(context).source()

    /** Blank token/clientId keep the saved values. */
    fun githubSave(context: Context, token: String, clientId: String) {
        val vault = githubVault(context)
        if (token.isNotBlank()) vault.savePat(token)
        if (clientId.isNotBlank()) vault.saveClientId(clientId)
    }

    suspend fun githubTest(context: Context): String {
        val account = GitHubClient.fromVault(githubVault(context))
            .verifyAccount().getOrThrow()
        return buildString {
            append("اتصال GitHub ناجح — الحساب: ${account.login}")
            account.name?.takeIf { it.isNotBlank() }?.let { append(" ($it)") }
            account.htmlUrl?.takeIf { it.isNotBlank() }?.let { append("\n$it") }
        }
    }

    // ── الكمبيوتر البعيد SSH (إعداد مشترك واحد) ──
    fun remoteStore(context: Context): RemoteComputerStore =
        RemoteComputerStore(context.applicationContext)

    /** Non-secret view of the saved SSH config for pre-filling the form. */
    data class RemoteUiConfig(
        val host: String, val port: Int, val user: String,
        val hasPassword: Boolean, val hasPrivateKey: Boolean
    )

    fun remoteLoad(context: Context): RemoteUiConfig? =
        remoteStore(context).load()?.let { config ->
            RemoteUiConfig(
                host = config.host, port = config.port, user = config.user,
                hasPassword = config.authType == RemoteAuthType.PASSWORD,
                hasPrivateKey = config.authType == RemoteAuthType.PRIVATE_KEY
            )
        }

    /**
     * Saves SSH settings; a blank secret keeps the saved one (same auth
     * type), and the pinned host-key fingerprint survives host edits
     * only when the host is unchanged.
     */
    fun remoteSave(
        context: Context, host: String, port: Int,
        user: String, password: String, privateKey: String
    ) {
        val store = remoteStore(context)
        val existing = store.load()
        val (authType, secret) = when {
            privateKey.isNotBlank() -> RemoteAuthType.PRIVATE_KEY to privateKey
            password.isNotEmpty() -> RemoteAuthType.PASSWORD to password
            existing != null -> existing.authType to existing.secret
            else -> throw IllegalStateException(
                "أدخل كلمة سر SSH أو مفتاحاً خاصاً قبل الحفظ"
            )
        }
        store.save(
            RemoteComputerConfig(
                host = host, port = port, user = user,
                authType = authType, secret = secret,
                passphrase = existing?.passphrase,
                hostKeyFingerprint = existing
                    ?.takeIf { it.host == host && it.port == port }
                    ?.hostKeyFingerprint
            )
        )
    }

    suspend fun remoteTest(context: Context): String {
        val result = remoteStore(context).test()
        return buildString {
            append(result.message)
            result.fingerprint?.let { append("\nبصمة مفتاح المضيف: $it") }
            if (result.firstSeenFingerprint) {
                append("\n(أول مرة يُرى هذا المضيف — ثُبّتت بصمته)")
            }
            if (result.fingerprintChanged) {
                append("\nتحذير: تغيّرت بصمة المضيف عن المحفوظة!")
            }
        }
    }
}

// ── الهوية البصرية: نفس ذهبي/أخضر الورشة ──────────────────────────────
private val AcBg = Color(0xFF07120E)
private val AcPanel = Color(0xFF10201A)
private val AcPanelDeep = Color(0xFF0B1A13)
private val AcGold = Color(0xFFC9A44C)
private val AcGoldSoft = Color(0xFF8A7134)
private val AcSilver = Color(0xFFF2EFE6)
private val AcMuted = Color(0xFF9DB4A8)
private val AcAccent = Color(0xFF1DBE8B)
private val AcDanger = Color(0xFFE0655A)
private val AcWarn = Color(0xFFFFD08A)
private val AcTerminalBg = Color(0xFF04100B)
private val AcTerminalText = Color(0xFFB9F2D8)

private fun acTime(ms: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(ms))

private fun acDateTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

private fun kindLabel(kind: ActivityKindUi): String = when (kind) {
    ActivityKindUi.USING_COMPUTER -> "يستعمل الكمبيوتر"
    ActivityKindUi.TASK_DONE -> "أنجز مهمة"
    ActivityKindUi.NEEDS_PERMISSION -> "يطلب إذنك"
    ActivityKindUi.QUESTION -> "يطرح سؤالاً"
    ActivityKindUi.IDLE -> "خامل"
    ActivityKindUi.FAILED -> "تعثّر"
}

private fun kindColor(kind: ActivityKindUi): Color = when (kind) {
    ActivityKindUi.USING_COMPUTER -> AcAccent
    ActivityKindUi.TASK_DONE -> AcGold
    ActivityKindUi.NEEDS_PERMISSION, ActivityKindUi.QUESTION -> AcWarn
    ActivityKindUi.FAILED -> AcDanger
    ActivityKindUi.IDLE -> AcMuted
}

@Composable
private fun PulseDot(color: Color, sizeDp: Int = 9) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val scale by transition.animateFloat(
        initialValue = 0.65f, targetValue = 1.25f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
        label = "pulseScale"
    )
    val alpha by transition.animateFloat(
        initialValue = 0.45f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
        label = "pulseAlpha"
    )
    Box(
        Modifier.size(sizeDp.dp).scale(scale).alpha(alpha)
            .clip(CircleShape).background(color)
    )
}

@Composable
private fun GoldCard(
    modifier: Modifier = Modifier,
    borderColor: Color = AcGoldSoft,
    content: @Composable () -> Unit
) {
    Surface(
        color = AcPanel, shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
}

@Composable
private fun acFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = AcGold,
    unfocusedBorderColor = AcGoldSoft,
    focusedTextColor = AcSilver,
    unfocusedTextColor = AcSilver,
    focusedLabelColor = AcGold,
    unfocusedLabelColor = AcMuted,
    cursorColor = AcGold
)

// ═════════════════════════════════════════════════════════════════════
//  شريط حالة الوكلاء أعلى محادثة الورشة + بطاقات الإذن/السؤال
// ═════════════════════════════════════════════════════════════════════

/**
 * Live agent-status strip for the top of the workshop conversation.
 * Data is real: [AgentActivityUiBus] for activity tabs/popups and
 * [PermissionGate] for permission/question cards. Running work stays
 * pinned while it runs; done/failed/question popups auto-dismiss after
 * a few seconds; permission requests stay until answered. Tapping any
 * tab/card (or an agent shortcut) opens that agent's live computer.
 */
@Composable
fun AgentActivityUiStrip(
    onOpenAgent: (agentId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val rawEvents by ComputerBridge.events().collectAsState()
    val rawPending by ComputerBridge.pendingRaw().collectAsState()
    val activities = remember(rawEvents) { rawEvents.map { ComputerBridge.toUi(it) } }
    val pending = remember(rawPending) { rawPending.map { ComputerBridge.toUi(it) } }
    var dismissed by remember { mutableStateOf<Set<String>>(emptySet()) }

    val sorted = remember(activities) { activities.sortedByDescending { it.timestampMs } }
    val running = sorted.filter { it.running }.distinctBy { it.agentId }
    val permissionActs = sorted.filter {
        !it.running && it.kind == ActivityKindUi.NEEDS_PERMISSION
    }.distinctBy { it.agentId }
    // Only fresh events pop up; older ones live in the agent's log tab.
    val transient = sorted.filter {
        !it.running && it.kind in setOf(
            ActivityKindUi.TASK_DONE, ActivityKindUi.QUESTION, ActivityKindUi.FAILED
        ) && System.currentTimeMillis() - it.timestampMs < 120_000
    }.filter { activityKey(it) !in dismissed }.take(2)

    // Popups (done/question/failed) fade out on their own; permission
    // cards below do not — they wait for آرام's answer.
    val transientKeys = transient.map { activityKey(it) }
    LaunchedEffect(transientKeys) {
        if (transientKeys.isNotEmpty()) {
            delay(7_000)
            dismissed = dismissed + transientKeys
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Column(
            modifier.fillMaxWidth().heightIn(max = 340.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Agent computer shortcuts with a live running dot.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Computer, null, tint = AcGold, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    "كمبيوترات الوكلاء — اضغط أي وكيل لفتح شاشته الحية",
                    color = AcMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold
                )
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(WorkshopAgents.all, key = { it.id }) { agent ->
                    val isRunning = running.any { it.agentId == agent.id }
                    val needsMe = pending.any { it.agentId == agent.id } ||
                        permissionActs.any { it.agentId == agent.id }
                    Surface(
                        color = if (isRunning) Color(0xFF0B2E22) else AcPanel,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .border(
                                1.dp,
                                when {
                                    needsMe -> AcWarn
                                    isRunning -> AcAccent
                                    else -> AcGoldSoft
                                },
                                RoundedCornerShape(14.dp)
                            )
                            .clickable { onOpenAgent(agent.id) }
                    ) {
                        Row(
                            Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AgentAvatar(agent, 26)
                            Spacer(Modifier.width(7.dp))
                            Column {
                                Text(
                                    agent.displayName, color = AcSilver,
                                    fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1
                                )
                                Text(
                                    when {
                                        needsMe -> "بانتظار ردّك"
                                        isRunning -> "يستعمل الكمبيوتر…"
                                        else -> "@${agent.handle}"
                                    },
                                    color = when {
                                        needsMe -> AcWarn
                                        isRunning -> AcAccent
                                        else -> AcMuted
                                    },
                                    fontSize = 10.sp, maxLines = 1
                                )
                            }
                            if (isRunning) {
                                Spacer(Modifier.width(7.dp))
                                PulseDot(AcAccent)
                            }
                        }
                    }
                }
            }

            // Pinned while running: «فلان يستعمل الكمبيوتر».
            running.forEach { activity ->
                ActivityCard(activity, pinned = true) { onOpenAgent(activity.agentId) }
            }
            // Permission activity stays until answered (gate card below
            // carries the actual approve/deny buttons).
            permissionActs.forEach { activity ->
                ActivityCard(activity, pinned = true) { onOpenAgent(activity.agentId) }
            }
            // Temporary popups: done / question / failed.
            transient.forEach { activity ->
                ActivityCard(activity, pinned = false) { onOpenAgent(activity.agentId) }
            }

            if (pending.isNotEmpty()) {
                PermissionRequestCards(pending, onOpenAgent = onOpenAgent)
            }
        }
    }
}

private fun activityKey(a: AgentActivityUi): String =
    "${a.agentId}|${a.kind}|${a.timestampMs}"

@Composable
private fun ActivityCard(activity: AgentActivityUi, pinned: Boolean, onClick: () -> Unit) {
    val agent = WorkshopAgents.byId(activity.agentId)
    val color = kindColor(activity.kind)
    Surface(
        color = AcPanelDeep, shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, color, RoundedCornerShape(14.dp))
            .clickable { onClick() }
    ) {
        Row(
            Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (agent != null) AgentAvatar(agent, 32)
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${agent?.displayName ?: activity.agentId} ${kindLabel(activity.kind)}",
                        color = AcSilver, fontSize = 12.sp, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.width(7.dp))
                    if (activity.running) PulseDot(color)
                    else Icon(
                        when (activity.kind) {
                            ActivityKindUi.TASK_DONE -> Icons.Default.CheckCircle
                            ActivityKindUi.FAILED -> Icons.Default.Error
                            ActivityKindUi.QUESTION -> Icons.Default.HelpOutline
                            ActivityKindUi.NEEDS_PERMISSION -> Icons.Default.Security
                            else -> Icons.Default.HourglassEmpty
                        },
                        null, tint = color, modifier = Modifier.size(15.dp)
                    )
                }
                if (activity.detail.isNotBlank()) {
                    Text(
                        activity.detail, color = AcMuted, fontSize = 11.sp,
                        lineHeight = 15.sp, maxLines = 2
                    )
                }
                Text(
                    acTime(activity.timestampMs) +
                        if (pinned) " • اضغط لفتح كمبيوتره الحي" else " • اضغط للفتح",
                    color = AcGoldSoft, fontSize = 10.sp
                )
            }
        }
    }
}

/**
 * Pending permission/question cards from [PermissionGate]. Permission
 * cards offer approve/deny; question cards offer a reply field. They
 * disappear only when the gate drops the request (i.e. after answering).
 */
@Composable
fun PermissionRequestCards(
    requests: List<PendingUi>,
    onOpenAgent: ((agentId: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        requests.sortedBy { it.timestampMs }.forEach { request ->
            val agent = WorkshopAgents.byId(request.agentId)
            var answerText by remember(request.id) { mutableStateOf("") }
            GoldCard(borderColor = AcWarn) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (agent != null) AgentAvatar(agent, 30)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (request.kind == PendingKind.PERMISSION)
                                "${agent?.displayName ?: request.agentId} يطلب إذنك"
                            else
                                "${agent?.displayName ?: request.agentId} يطرح سؤالاً",
                            color = AcWarn, fontSize = 13.sp, fontWeight = FontWeight.Bold
                        )
                        Text(acTime(request.timestampMs), color = AcMuted, fontSize = 10.sp)
                    }
                    Icon(
                        if (request.kind == PendingKind.PERMISSION)
                            Icons.Default.Security else Icons.Default.HelpOutline,
                        null, tint = AcWarn, modifier = Modifier.size(20.dp)
                    )
                }
                SelectionContainer {
                    Text(request.detail, color = AcSilver, fontSize = 12.sp, lineHeight = 17.sp)
                }
                if (request.kind == PendingKind.PERMISSION) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { ComputerBridge.approve(request.id) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AcAccent, contentColor = Color.White
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("موافقة", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { ComputerBridge.deny(request.id) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Close, null, tint = AcDanger, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("رفض", color = AcDanger, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = answerText, onValueChange = { answerText = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("اكتب ردّك على السؤال…", color = AcMuted) },
                            colors = acFieldColors(), minLines = 1, maxLines = 3
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                val text = answerText.trim()
                                if (text.isNotEmpty()) {
                                    ComputerBridge.answer(request.id, text)
                                    answerText = ""
                                }
                            },
                            enabled = answerText.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AcGold, contentColor = Color(0xFF1A1405)
                            )
                        ) {
                            Icon(Icons.Default.Send, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("رد", fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (onOpenAgent != null) {
                    TextButton(onClick = { onOpenAgent(request.agentId) }) {
                        Icon(Icons.Default.Computer, null, tint = AcGold, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("فتح كمبيوتره الحي", color = AcGold, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

// ═════════════════════════════════════════════════════════════════════
//  شاشة كمبيوتر الوكيل الكاملة
// ═════════════════════════════════════════════════════════════════════

private enum class ComputerTab(val label: String) {
    TERMINAL("التيرمنال"),
    FILES("الملفات"),
    TASKS("المهام والسجل"),
    MEMORY("الذاكرة"),
    BROWSER("المتصفح"),
    ACCOUNTS("الحسابات")
}

/**
 * Full live computer screen for one agent: streaming terminal with a
 * manual command line, workspace file browser/editor, task/activity
 * log, memory with metrics, an embedded browser for آرام's own logins,
 * and GitHub / remote-SSH account settings. Every value comes from the
 * agent's real computer/memory/gate flows via [ComputerBridge].
 */
@Composable
fun AgentComputerScreen(
    agentId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val agent = WorkshopAgents.byId(agentId)
    val computer = remember(agentId) { ComputerBridge.computer(context, agentId) }
    val rawEvents by ComputerBridge.events().collectAsState()
    val rawPending by ComputerBridge.pendingRaw().collectAsState()
    val activities = remember(rawEvents) { rawEvents.map { ComputerBridge.toUi(it) } }
    val pending = remember(rawPending) { rawPending.map { ComputerBridge.toUi(it) } }
    var tab by remember(agentId) { mutableStateOf(ComputerTab.TERMINAL) }
    var notice by remember(agentId) { mutableStateOf("") }

    val myActivities = remember(activities, agentId) {
        activities.filter { it.agentId == agentId }.sortedByDescending { it.timestampMs }
    }
    val latest = myActivities.firstOrNull()
    val myPending = pending.filter { it.agentId == agentId }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Column(
            modifier.fillMaxSize().background(AcBg)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header: identity, live status, stop.
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack, "رجوع",
                        tint = AcGold, modifier = Modifier.size(24.dp)
                    )
                }
                if (agent != null) AgentAvatar(agent, 42)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "كمبيوتر ${agent?.displayName ?: agentId}",
                        color = AcSilver, fontSize = 19.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        agent?.let { "@${it.handle} • ${it.specialty}" } ?: agentId,
                        color = AcMuted, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 2
                    )
                }
                if (latest?.running == true) {
                    PulseDot(AcAccent, 11)
                    Spacer(Modifier.width(8.dp))
                }
                OutlinedButton(onClick = {
                    runCatching { computer.stopCurrent() }
                        .onSuccess { notice = "أُرسل طلب إيقاف العمل الجاري إلى كمبيوتر الوكيل" }
                        .onFailure { notice = "تعذّر الإيقاف: ${it.message ?: it.javaClass.simpleName}" }
                }) {
                    Icon(Icons.Default.Stop, null, tint = AcDanger, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("إيقاف الوكيل", color = AcDanger, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Live status line from the activity bus.
            GoldCard(borderColor = latest?.let { kindColor(it.kind) } ?: AcGoldSoft) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (latest?.running == true) {
                        PulseDot(AcAccent)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        when {
                            latest == null -> "لا نشاط مسجّل لهذا الوكيل بعد — سيظهر هنا حياً فور بدء عمله"
                            else -> "${agent?.displayName ?: latest.agentId} ${kindLabel(latest.kind)}" +
                                if (latest.detail.isNotBlank()) " — ${latest.detail}" else ""
                        },
                        color = AcSilver, fontSize = 12.sp, lineHeight = 17.sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (latest != null) {
                        Text(acTime(latest.timestampMs), color = AcGoldSoft, fontSize = 10.sp)
                    }
                }
                Text(
                    "مساحة العمل: ${computer.workspaceDir().absolutePath}",
                    color = AcMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace
                )
            }

            if (myPending.isNotEmpty()) {
                PermissionRequestCards(myPending)
            }
            if (notice.isNotBlank()) {
                Text(notice, color = AcWarn, fontSize = 11.sp, lineHeight = 15.sp)
            }

            ScrollableTabRow(
                selectedTabIndex = tab.ordinal,
                containerColor = AcPanel,
                contentColor = AcGold,
                edgePadding = 4.dp
            ) {
                ComputerTab.entries.forEach { entry ->
                    Tab(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        text = {
                            Text(
                                entry.label,
                                color = if (tab == entry) AcGold else AcMuted,
                                fontWeight = if (tab == entry) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 12.sp
                            )
                        },
                        icon = {
                            Icon(
                                when (entry) {
                                    ComputerTab.TERMINAL -> Icons.Default.Terminal
                                    ComputerTab.FILES -> Icons.Default.Folder
                                    ComputerTab.TASKS -> Icons.Default.Assignment
                                    ComputerTab.MEMORY -> Icons.Default.Psychology
                                    ComputerTab.BROWSER -> Icons.Default.Language
                                    ComputerTab.ACCOUNTS -> Icons.Default.VpnKey
                                },
                                null,
                                tint = if (tab == entry) AcGold else AcMuted,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    )
                }
            }

            Box(Modifier.weight(1f)) {
                when (tab) {
                    ComputerTab.TERMINAL -> TerminalTab(computer, myActivities)
                    ComputerTab.FILES -> FilesTab(computer)
                    ComputerTab.TASKS -> TasksTab(myActivities, myPending)
                    ComputerTab.MEMORY -> MemoryTab(agentId)
                    ComputerTab.BROWSER -> BrowserTab()
                    ComputerTab.ACCOUNTS -> AccountsTab(agentId)
                }
            }
        }
    }
}

// ── التيرمنال الحي ────────────────────────────────────────────────────

private data class TermLine(val timestampMs: Long, val text: String, val isCommand: Boolean = false)

@Composable
private fun TerminalTab(computer: AgentComputer, activities: List<AgentActivityUi>) {
    val scope = rememberCoroutineScope()
    var command by remember(computer.agentId) { mutableStateOf("") }
    var manualBusy by remember(computer.agentId) { mutableStateOf(false) }
    var manualLines by remember(computer.agentId) { mutableStateOf<List<TermLine>>(emptyList()) }
    val listState = rememberLazyListState()
    val agentRunning = activities.firstOrNull()?.running == true

    // Agent activity events as terminal lines (command echo/done events
    // are skipped here — they live in the log tab — to avoid duplicates
    // with the manual echo below), merged with streamed manual output.
    val lines = remember(activities, manualLines) {
        val eventLines = activities
            .filterNot {
                it.detail.startsWith("ينفّذ:") || it.detail.startsWith("أنهى:")
            }
            .map {
                TermLine(
                    it.timestampMs,
                    "[${acTime(it.timestampMs)}] ${kindLabel(it.kind)}" +
                        if (it.detail.isNotBlank()) " — ${it.detail}" else ""
                )
            }
        (eventLines + manualLines).sortedBy { it.timestampMs }
    }

    // Auto-scroll as output streams in.
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    fun runManual() {
        val cmd = command.trim()
        if (cmd.isEmpty() || manualBusy) return
        command = ""
        manualBusy = true
        manualLines = manualLines + TermLine(System.currentTimeMillis(), "$ $cmd", isCommand = true)
        scope.launch {
            val result = runCatching {
                computer.runCommand(cmd) { line ->
                    // onLine is called from an IO thread; snapshot state
                    // assignment is safe and Compose re-reads it.
                    manualLines = manualLines + TermLine(System.currentTimeMillis(), line)
                }
            }
            manualBusy = false
            result.fold(
                { commandResult ->
                    val tail = when {
                        commandResult.blockedReason != null ->
                            "حُظر الأمر: ${commandResult.blockedReason}"
                        commandResult.timedOut -> "انتهت مهلة الأمر وأُوقف"
                        else -> "[exit=${commandResult.exitCode} • ${commandResult.durationMs}ms]"
                    }
                    manualLines = manualLines +
                        TermLine(System.currentTimeMillis(), tail)
                },
                { error ->
                    manualLines = manualLines + TermLine(
                        System.currentTimeMillis(),
                        "تعذّر تنفيذ الأمر: ${error.message ?: error.javaClass.simpleName}"
                    )
                }
            )
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Terminal, null, tint = AcGold, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                "تيرمنال حي: أوامرك اليدوية تتدفق هنا سطراً سطراً، وأفعال الوكيل تظهر كأحداث حية",
                color = AcMuted, fontSize = 11.sp, modifier = Modifier.weight(1f)
            )
            if (agentRunning || manualBusy) {
                PulseDot(AcAccent)
                Spacer(Modifier.width(6.dp))
                Text("جارٍ التنفيذ…", color = AcAccent, fontSize = 11.sp)
            }
        }
        Surface(
            color = AcTerminalBg, shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().weight(1f)
                .border(1.dp, AcGoldSoft, RoundedCornerShape(14.dp))
        ) {
            if (lines.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(14.dp)) {
                    Text(
                        "لا مخرجات بعد. حين يعمل الوكيل على كمبيوتره ستظهر أفعاله هنا حياً، " +
                            "ويمكنك كتابة أمر يدوي بالأسفل لينفّذ فعلياً في مساحة عمله " +
                            "وتتدفق مخرجاته سطراً سطراً.",
                        color = AcMuted, fontSize = 12.sp, lineHeight = 18.sp
                    )
                }
            } else {
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items(lines.size) { index ->
                            val line = lines[index]
                            Text(
                                line.text.ifEmpty { " " },
                                color = when {
                                    line.isCommand -> AcGold
                                    line.text.contains("error", true) ||
                                        line.text.contains("خطأ") ||
                                        line.text.contains("تعثّر") ||
                                        line.text.contains("حُظر") -> AcDanger
                                    line.text.startsWith("[") -> AcMuted
                                    else -> AcTerminalText
                                },
                                fontSize = 12.sp, lineHeight = 17.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = command, onValueChange = { command = it },
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        "أمر يدوي في مساحة عمل الوكيل… (مثل ls -la)",
                        color = AcMuted, fontSize = 12.sp
                    )
                },
                colors = acFieldColors(),
                singleLine = true,
                enabled = !manualBusy
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { runManual() },
                enabled = command.isNotBlank() && !manualBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AcAccent, contentColor = Color.White
                )
            ) {
                if (manualBusy) {
                    CircularProgressIndicator(
                        Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp
                    )
                } else {
                    Icon(Icons.Default.Send, null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(5.dp))
                Text("تنفيذ", fontWeight = FontWeight.Bold)
            }
        }
    }
}

// ── متصفح ملفات مساحة العمل + محرّر ───────────────────────────────────
// المسارات نسبية لجذر كمبيوتر الوكيل كما في AgentComputer.listFiles.

@Composable
private fun FilesTab(computer: AgentComputer) {
    val scope = rememberCoroutineScope()
    var currentRel by remember(computer.agentId) { mutableStateOf("workspace") }
    var entries by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var refreshTick by remember { mutableIntStateOf(0) }
    var openEntry by remember { mutableStateOf<FileEntry?>(null) }
    var newName by remember { mutableStateOf("") }
    var showNew by remember { mutableStateOf(false) }

    LaunchedEffect(currentRel, refreshTick) {
        loading = true
        error = ""
        val result = withContext(Dispatchers.IO) {
            runCatching { computer.listFiles(currentRel) }
        }
        loading = false
        result.fold({ entries = it }, {
            entries = emptyList()
            error = "تعذّر سرد الملفات: ${it.message ?: it.javaClass.simpleName}"
        })
    }

    val open = openEntry
    if (open != null) {
        FileEditor(
            computer = computer, entry = open,
            onClose = { openEntry = null; refreshTick++ }
        )
        return
    }

    val canGoUp = currentRel.isNotEmpty()
    val parentRel = currentRel.substringBeforeLast('/', "")

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { currentRel = parentRel }, enabled = canGoUp) {
                Icon(
                    Icons.Default.ArrowUpward, "المجلد الأعلى",
                    tint = if (canGoUp) AcGold else AcMuted, modifier = Modifier.size(19.dp)
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "مساحة عمل الوكيل", color = AcSilver,
                    fontSize = 13.sp, fontWeight = FontWeight.Bold
                )
                Text(
                    currentRel.ifEmpty { "(جذر كمبيوتر الوكيل)" },
                    color = AcMuted, fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace, maxLines = 1
                )
            }
            IconButton(onClick = { refreshTick++ }) {
                Icon(Icons.Default.Refresh, "تحديث", tint = AcGold, modifier = Modifier.size(19.dp))
            }
            OutlinedButton(onClick = { showNew = !showNew }) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("ملف جديد", fontSize = 11.sp)
            }
        }

        if (showNew) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newName, onValueChange = { newName = it },
                    modifier = Modifier.weight(1f), singleLine = true,
                    placeholder = { Text("اسم الملف، مثل notes.md أو src/Main.kt", color = AcMuted) },
                    colors = acFieldColors()
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        val name = newName.trim().trim('/')
                        if (name.isEmpty()) return@Button
                        val rel = if (currentRel.isEmpty()) name else "$currentRel/$name"
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { computer.writeFile(rel, "") }
                            }
                            result.fold(
                                {
                                    newName = ""; showNew = false
                                    openEntry = FileEntry(
                                        relPath = rel,
                                        name = name.substringAfterLast('/'),
                                        isDirectory = false, sizeBytes = 0,
                                        modifiedMs = System.currentTimeMillis()
                                    )
                                },
                                { error = "تعذّر إنشاء الملف: ${it.message ?: it.javaClass.simpleName}" }
                            )
                        }
                    },
                    enabled = newName.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AcGold, contentColor = Color(0xFF1A1405)
                    )
                ) { Text("إنشاء وفتح", fontWeight = FontWeight.Bold, fontSize = 11.sp) }
            }
        }

        if (error.isNotBlank()) Text(error, color = AcDanger, fontSize = 11.sp)

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AcGold)
            }
            entries.isEmpty() -> GoldCard {
                Text(
                    "هذا المجلد فارغ حالياً. ملفات الوكيل وكوده ستظهر هنا فور إنشائها، " +
                        "ويمكنك إنشاء ملف بنفسك من زر «ملف جديد».",
                    color = AcMuted, fontSize = 12.sp, lineHeight = 18.sp
                )
            }
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                items(entries, key = { it.relPath }) { entry ->
                    Surface(
                        color = AcPanel, shape = RoundedCornerShape(13.dp),
                        modifier = Modifier.fillMaxWidth()
                            .border(1.dp, AcGoldSoft, RoundedCornerShape(13.dp))
                            .clickable {
                                if (entry.isDirectory) currentRel = entry.relPath
                                else openEntry = entry
                            }
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                when {
                                    entry.isDirectory -> Icons.Default.Folder
                                    entry.name.substringAfterLast('.', "")
                                        .lowercase(Locale.ROOT) in setOf(
                                        "kt", "java", "py", "js", "ts", "c", "cpp", "h",
                                        "sh", "json", "xml", "md", "txt", "gradle", "toml"
                                    ) -> Icons.Default.Description
                                    else -> Icons.Default.InsertDriveFile
                                },
                                null,
                                tint = if (entry.isDirectory) AcGold else AcAccent,
                                modifier = Modifier.size(21.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.name, color = AcSilver, fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1
                                )
                                Text(
                                    if (entry.isDirectory) "مجلد"
                                    else "${formatSize(entry.sizeBytes)} • ${acDateTime(entry.modifiedMs)}",
                                    color = AcMuted, fontSize = 10.sp
                                )
                            }
                            Text(
                                if (entry.isDirectory) "فتح" else "تحرير",
                                color = AcGold, fontSize = 11.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

@Composable
private fun FileEditor(computer: AgentComputer, entry: FileEntry, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var content by remember(entry.relPath) { mutableStateOf<String?>(null) }
    var savedContent by remember(entry.relPath) { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }

    LaunchedEffect(entry.relPath) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                require(entry.sizeBytes <= 2 * 1024 * 1024) {
                    "الملف أكبر من 2MB؛ لا يُفتح في المحرّر"
                }
                computer.readFile(entry.relPath)
            }
        }
        result.fold(
            { content = it; savedContent = it },
            { error = "تعذّرت قراءة الملف: ${it.message ?: it.javaClass.simpleName}" }
        )
    }

    val text = content
    val dirty = text != null && text != savedContent

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack, "عودة للملفات",
                    tint = AcGold, modifier = Modifier.size(21.dp)
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    entry.name + if (dirty) " • غير محفوظ" else "",
                    color = if (dirty) AcWarn else AcSilver,
                    fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1
                )
                Text(
                    entry.relPath, color = AcMuted, fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace, maxLines = 1
                )
            }
            Button(
                onClick = {
                    val toSave = content ?: return@Button
                    saving = true; notice = ""; error = ""
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { computer.writeFile(entry.relPath, toSave) }
                        }
                        saving = false
                        result.fold(
                            { savedContent = toSave; notice = "حُفظ الملف فعلياً في مساحة عمل الوكيل" },
                            { error = "تعذّر الحفظ: ${it.message ?: it.javaClass.simpleName}" }
                        )
                    }
                },
                enabled = dirty && !saving,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AcAccent, contentColor = Color.White
                )
            ) {
                if (saving) CircularProgressIndicator(
                    Modifier.size(15.dp), color = Color.White, strokeWidth = 2.dp
                ) else Icon(Icons.Default.Save, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("حفظ", fontWeight = FontWeight.Bold)
            }
        }
        if (error.isNotBlank()) Text(error, color = AcDanger, fontSize = 11.sp)
        if (notice.isNotBlank()) Text(notice, color = AcAccent, fontSize = 11.sp)
        when {
            text == null && error.isBlank() -> Box(
                Modifier.fillMaxSize(), contentAlignment = Alignment.Center
            ) { CircularProgressIndicator(color = AcGold) }
            text != null -> OutlinedTextField(
                value = text, onValueChange = { content = it },
                modifier = Modifier.fillMaxSize(),
                colors = acFieldColors(),
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp
                )
            )
        }
    }
}

// ── المهام وسجل الأفعال ───────────────────────────────────────────────

@Composable
private fun TasksTab(
    activities: List<AgentActivityUi>,
    pending: List<PendingUi>
) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.History, null, tint = AcGold, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                "سجل أفعال الوكيل الحي من ناقل النشاط — الأحدث أولاً",
                color = AcMuted, fontSize = 11.sp
            )
        }
        if (pending.isNotEmpty()) PermissionRequestCards(pending)
        if (activities.isEmpty()) {
            GoldCard {
                Text(
                    "لا أفعال مسجّلة بعد. كل استعمال للكمبيوتر وإنجاز وطلب إذن وسؤال وفشل " +
                        "سيُسجَّل هنا لحظة حدوثه.",
                    color = AcMuted, fontSize = 12.sp, lineHeight = 18.sp
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                itemsIndexed(activities, key = { index, a -> "$index|${activityKey(a)}" }) { _, activity ->
                    val color = kindColor(activity.kind)
                    Surface(
                        color = AcPanel, shape = RoundedCornerShape(13.dp),
                        modifier = Modifier.fillMaxWidth()
                            .border(1.dp, AcGoldSoft, RoundedCornerShape(13.dp))
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (activity.running) PulseDot(color)
                            else Icon(
                                when (activity.kind) {
                                    ActivityKindUi.TASK_DONE -> Icons.Default.CheckCircle
                                    ActivityKindUi.FAILED -> Icons.Default.Error
                                    ActivityKindUi.NEEDS_PERMISSION -> Icons.Default.Security
                                    ActivityKindUi.QUESTION -> Icons.Default.HelpOutline
                                    ActivityKindUi.USING_COMPUTER -> Icons.Default.Computer
                                    ActivityKindUi.IDLE -> Icons.Default.HourglassEmpty
                                },
                                null, tint = color, modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    kindLabel(activity.kind) +
                                        if (activity.running) " — جارٍ الآن" else "",
                                    color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold
                                )
                                if (activity.detail.isNotBlank()) {
                                    SelectionContainer {
                                        Text(
                                            activity.detail, color = AcSilver,
                                            fontSize = 12.sp, lineHeight = 17.sp
                                        )
                                    }
                                }
                            }
                            Text(
                                acDateTime(activity.timestampMs),
                                color = AcMuted, fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

// ── ذاكرة الوكيل: دروس/أخطاء/مقاييس ───────────────────────────────────

@Composable
private fun MemoryTab(agentId: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val memory = remember(agentId) { ComputerBridge.memory(context, agentId) }
    var entries by remember(agentId) { mutableStateOf<List<MemoryUiEntry>>(emptyList()) }
    var metrics by remember(agentId) { mutableStateOf<MemoryUiMetrics?>(null) }
    var loading by remember(agentId) { mutableStateOf(true) }
    var error by remember(agentId) { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(agentId, refreshTick) {
        loading = true; error = ""
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val all = memory.all().map { entry ->
                    MemoryUiEntry(
                        id = entry.id,
                        kindLabel = memoryKindLabel(entry.kind),
                        isError = entry.kind == MemoryKind.MISTAKE ||
                            entry.kind == MemoryKind.TASK_FAILURE ||
                            entry.success == false,
                        text = entry.text,
                        timestampMs = entry.createdAtMs
                    )
                }.sortedByDescending { it.timestampMs }
                val m = memory.metrics()
                all to MemoryUiMetrics(
                    totalEntries = m.totalEntries,
                    lessons = m.lessonsLearned,
                    errors = m.mistakesRecorded,
                    tasksCompleted = m.tasksCompleted,
                    tasksFailed = m.tasksFailed,
                    facts = m.factsKnown,
                    level = m.experienceLevel,
                    title = m.experienceTitle,
                    successRate = m.successRate
                )
            }
        }
        loading = false
        result.fold(
            { (all, m) -> entries = all; metrics = m },
            { error = "تعذّرت قراءة ذاكرة الوكيل: ${it.message ?: it.javaClass.simpleName}" }
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = AcPanel,
            title = { Text("مسح ذاكرة الوكيل؟", color = AcSilver, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "سيُحذف كل ما تعلّمه هذا الوكيل من دروس وأخطاء نهائياً. لا يمكن التراجع.",
                    color = AcMuted, fontSize = 12.sp, lineHeight = 18.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClear = false
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { memory.clear() }
                            }
                            result.fold(
                                { refreshTick++ },
                                { error = "تعذّر المسح: ${it.message ?: it.javaClass.simpleName}" }
                            )
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AcDanger, contentColor = Color.White
                    )
                ) { Text("مسح نهائي", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmClear = false }) { Text("إلغاء") }
            }
        )
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Psychology, null, tint = AcGold, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                "ما تعلّمه الوكيل من مهامه وأخطائه",
                color = AcMuted, fontSize = 11.sp, modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { refreshTick++ }) {
                Icon(Icons.Default.Refresh, "تحديث", tint = AcGold, modifier = Modifier.size(18.dp))
            }
            OutlinedButton(onClick = { confirmClear = true }, enabled = entries.isNotEmpty()) {
                Icon(Icons.Default.Delete, null, tint = AcDanger, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("مسح الذاكرة", color = AcDanger, fontSize = 11.sp)
            }
        }
        if (error.isNotBlank()) Text(error, color = AcDanger, fontSize = 11.sp)

        metrics?.let { m ->
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricChip(m.title.ifBlank { "المستوى" }, m.level, AcGold)
                MetricChip("إدخالات", m.totalEntries, AcGold)
                MetricChip("دروس", m.lessons, AcAccent)
                MetricChip("أخطاء متعلَّمة", m.errors, AcDanger)
                MetricChip("حقائق", m.facts, AcAccent)
                MetricChip("مهام ناجحة", m.tasksCompleted, AcAccent)
                MetricChip("مهام فاشلة", m.tasksFailed, AcWarn)
                if (m.successRate >= 0) {
                    MetricChip(
                        "نسبة النجاح ٪", (m.successRate * 100).toInt(), AcGold
                    )
                }
            }
        }

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AcGold)
            }
            entries.isEmpty() -> GoldCard {
                Text(
                    "ذاكرة الوكيل فارغة بعد. بعد مهامه الحقيقية ستُحفظ هنا دروسه وأخطاؤه " +
                        "ليتجنّب تكرارها، وتظهر مقاييسه بالأعلى.",
                    color = AcMuted, fontSize = 12.sp, lineHeight = 18.sp
                )
            }
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                itemsIndexed(entries, key = { index, e -> "$index|${e.id}" }) { _, entry ->
                    val isError = entry.isError
                    Surface(
                        color = AcPanel, shape = RoundedCornerShape(13.dp),
                        modifier = Modifier.fillMaxWidth()
                            .border(
                                1.dp,
                                if (isError) AcDanger else AcGoldSoft,
                                RoundedCornerShape(13.dp)
                            )
                    ) {
                        Column(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    entry.kindLabel,
                                    color = if (isError) AcDanger else AcGold,
                                    fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    acDateTime(entry.timestampMs),
                                    color = AcMuted, fontSize = 10.sp
                                )
                            }
                            SelectionContainer {
                                Text(
                                    entry.text, color = AcSilver,
                                    fontSize = 12.sp, lineHeight = 18.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class MemoryUiEntry(
    val id: String, val kindLabel: String, val isError: Boolean,
    val text: String, val timestampMs: Long
)

private data class MemoryUiMetrics(
    val totalEntries: Int, val lessons: Int, val errors: Int,
    val tasksCompleted: Int, val tasksFailed: Int, val facts: Int,
    val level: Int, val title: String, val successRate: Double
)

private fun memoryKindLabel(kind: MemoryKind): String = when (kind) {
    MemoryKind.LESSON -> "درس"
    MemoryKind.MISTAKE -> "خطأ متعلَّم"
    MemoryKind.FACT -> "حقيقة"
    MemoryKind.SKILL -> "مهارة"
    MemoryKind.REFLECTION -> "تأمّل"
    MemoryKind.TASK_SUCCESS -> "مهمة ناجحة"
    MemoryKind.TASK_FAILURE -> "مهمة فاشلة"
    MemoryKind.EVENT -> "حدث"
}

@Composable
private fun MetricChip(label: String, value: Int, color: Color) {
    Surface(
        color = AcPanelDeep, shape = RoundedCornerShape(13.dp),
        modifier = Modifier.border(1.dp, color, RoundedCornerShape(13.dp))
    ) {
        Column(
            Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("$value", color = color, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(label, color = AcMuted, fontSize = 10.sp)
        }
    }
}

// ── المتصفح المدمج: تسجيل دخول آرام بنفسه، جلسة باقية ─────────────────

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BrowserTab() {
    val context = LocalContext.current
    var address by remember { mutableStateOf("https://github.com") }
    var currentUrl by remember { mutableStateOf("") }
    var loadingPage by remember { mutableStateOf(false) }

    val webView = remember {
        // Cookies persist on-device so آرام's own logins survive restarts.
        CookieManager.getInstance().setAcceptCookie(true)
        WebView(context).apply {
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    loadingPage = true
                    if (!url.isNullOrBlank()) {
                        currentUrl = url
                        address = url
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    loadingPage = false
                    if (!url.isNullOrBlank()) {
                        currentUrl = url
                        address = url
                    }
                    CookieManager.getInstance().flush()
                }
            }
            loadUrl("https://github.com")
        }
    }

    DisposableEffect(webView) {
        onDispose {
            CookieManager.getInstance().flush()
            webView.stopLoading()
            webView.destroy()
        }
    }

    fun navigate(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val url = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
            else -> "https://www.google.com/search?q=" +
                java.net.URLEncoder.encode(trimmed, "UTF-8")
        }
        webView.loadUrl(url)
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GoldCard(borderColor = AcGold) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Lock, null, tint = AcGold, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(7.dp))
                Text(
                    "سجّل دخولك بنفسك هنا (GitHub وغيره). كلمات السر لا تُحفظ في التطبيق إطلاقاً؛ " +
                        "تبقى فقط جلسة المتصفح (cookies) على جهازك لتبقى مسجلاً بين الفتحات.",
                    color = AcSilver, fontSize = 11.sp, lineHeight = 16.sp
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = address, onValueChange = { address = it },
                modifier = Modifier.weight(1f), singleLine = true,
                placeholder = { Text("عنوان موقع أو بحث…", color = AcMuted) },
                colors = acFieldColors(),
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp
                )
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { navigate(address) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = AcGold, contentColor = Color(0xFF1A1405)
                )
            ) { Text("انتقال", fontWeight = FontWeight.Bold) }
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { if (webView.canGoBack()) webView.goBack() }
            ) { Text("رجوع", fontSize = 11.sp) }
            OutlinedButton(
                onClick = { if (webView.canGoForward()) webView.goForward() }
            ) { Text("تقدّم", fontSize = 11.sp) }
            OutlinedButton(onClick = { webView.reload() }) {
                Icon(Icons.Default.Refresh, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("تحديث", fontSize = 11.sp)
            }
            listOf(
                "GitHub" to "https://github.com",
                "GitHub دخول" to "https://github.com/login",
                "Google" to "https://www.google.com"
            ).forEach { (label, url) ->
                OutlinedButton(onClick = { webView.loadUrl(url) }) {
                    Text(label, fontSize = 11.sp, color = AcGold)
                }
            }
            if (loadingPage) {
                CircularProgressIndicator(
                    Modifier.size(16.dp), color = AcGold, strokeWidth = 2.dp
                )
            }
        }
        if (currentUrl.isNotBlank()) {
            Text(
                currentUrl, color = AcMuted, fontSize = 10.sp,
                fontFamily = FontFamily.Monospace, maxLines = 1
            )
        }
        Surface(
            color = Color.White, shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().weight(1f)
                .border(1.dp, AcGoldSoft, RoundedCornerShape(14.dp))
        ) {
            AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        }
    }
}

// ── الحسابات: GitHub + كمبيوتر بعيد SSH ───────────────────────────────

@Composable
private fun AccountsTab(agentId: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var githubToken by remember(agentId) { mutableStateOf("") }
    var githubClientId by remember(agentId) { mutableStateOf("") }
    var githubHasToken by remember(agentId) { mutableStateOf(false) }
    var githubStatus by remember(agentId) { mutableStateOf("") }
    var githubBusy by remember(agentId) { mutableStateOf(false) }
    var showToken by remember { mutableStateOf(false) }

    var sshHost by remember(agentId) { mutableStateOf("") }
    var sshPort by remember(agentId) { mutableStateOf("22") }
    var sshUser by remember(agentId) { mutableStateOf("") }
    var sshPassword by remember(agentId) { mutableStateOf("") }
    var sshKey by remember(agentId) { mutableStateOf("") }
    var sshHasPassword by remember(agentId) { mutableStateOf(false) }
    var sshHasKey by remember(agentId) { mutableStateOf(false) }
    var sshStatus by remember(agentId) { mutableStateOf("") }
    var sshBusy by remember(agentId) { mutableStateOf(false) }
    var showSshPassword by remember { mutableStateOf(false) }

    LaunchedEffect(agentId) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                Triple(
                    ComputerBridge.githubClientId(context),
                    ComputerBridge.githubHasToken(context),
                    ComputerBridge.remoteLoad(context)
                )
            }
        }
        loaded.fold(
            { (clientId, hasToken, remote) ->
                githubClientId = clientId
                githubHasToken = hasToken
                if (remote != null) {
                    sshHost = remote.host
                    sshPort = remote.port.toString()
                    sshUser = remote.user
                    sshHasPassword = remote.hasPassword
                    sshHasKey = remote.hasPrivateKey
                }
            },
            {
                githubStatus = "تعذّر تحميل الإعدادات المحفوظة: " +
                    (it.message ?: it.javaClass.simpleName)
            }
        )
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "تُحفظ هذه الإعدادات في مخازنها المشفّرة المشتركة بين الوكلاء، ولا تُعرض الأسرار المحفوظة " +
                "بعد حفظها — اترك حقل السرّ فارغاً للإبقاء على المحفوظ.",
            color = AcMuted, fontSize = 11.sp, lineHeight = 16.sp
        )

        // GitHub
        GoldCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Code, null, tint = AcGold, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "حساب GitHub — خزنة مشتركة", color = AcSilver,
                        fontSize = 15.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (githubHasToken) "يوجد توكن GitHub محفوظ مشفّراً"
                        else "لا توكن GitHub محفوظاً بعد",
                        color = if (githubHasToken) AcAccent else AcMuted, fontSize = 11.sp
                    )
                }
            }
            OutlinedTextField(
                value = githubToken, onValueChange = { githubToken = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("GitHub PAT (رمز وصول شخصي)") },
                placeholder = {
                    Text(
                        if (githubHasToken) "محفوظ — اتركه فارغاً للإبقاء عليه"
                        else "ghp_… أو github_pat_…",
                        color = AcMuted
                    )
                },
                visualTransformation = if (showToken) VisualTransformation.None
                    else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showToken = !showToken }) {
                        Icon(
                            if (showToken) Icons.Default.VisibilityOff
                            else Icons.Default.Visibility,
                            if (showToken) "إخفاء" else "إظهار", tint = AcGold
                        )
                    }
                },
                colors = acFieldColors()
            )
            OutlinedTextField(
                value = githubClientId, onValueChange = { githubClientId = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("OAuth client_id (اختياري)") },
                colors = acFieldColors()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        githubBusy = true; githubStatus = ""
                        val token = githubToken.trim()
                        val clientId = githubClientId.trim()
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    ComputerBridge.githubSave(context, token, clientId)
                                }
                            }
                            githubBusy = false
                            result.fold(
                                {
                                    if (token.isNotEmpty()) githubHasToken = true
                                    githubToken = ""
                                    githubStatus = "حُفظت إعدادات GitHub مشفّرة في الخزنة المشتركة"
                                },
                                {
                                    githubStatus = "تعذّر الحفظ: " +
                                        (it.message ?: it.javaClass.simpleName)
                                }
                            )
                        }
                    },
                    enabled = !githubBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AcGold, contentColor = Color(0xFF1A1405)
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Save, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("حفظ", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = {
                        githubBusy = true; githubStatus = "جارٍ اختبار اتصال GitHub فعلياً…"
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { ComputerBridge.githubTest(context) }
                            }
                            githubBusy = false
                            githubStatus = result.fold(
                                { it.ifBlank { "نجح اختبار اتصال GitHub" } },
                                { "فشل الاختبار: ${it.message ?: it.javaClass.simpleName}" }
                            )
                        }
                    },
                    enabled = !githubBusy && githubHasToken,
                    modifier = Modifier.weight(1f)
                ) {
                    if (githubBusy) CircularProgressIndicator(
                        Modifier.size(15.dp), color = AcGold, strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("اختبار الاتصال", color = AcGold, fontWeight = FontWeight.Bold)
                }
            }
            if (githubStatus.isNotBlank()) {
                SelectionContainer {
                    Text(githubStatus, color = AcWarn, fontSize = 11.sp, lineHeight = 16.sp)
                }
            }
        }

        // Remote computer (SSH)
        GoldCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Cloud, null, tint = AcGold, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "كمبيوتر بعيد (SSH) — إعداد مشترك", color = AcSilver,
                        fontSize = 15.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        when {
                            sshHasKey -> "يوجد مفتاح خاص محفوظ مشفّراً"
                            sshHasPassword -> "توجد كلمة سر محفوظة مشفّرة"
                            else -> "لا بيانات دخول SSH محفوظة بعد"
                        },
                        color = if (sshHasKey || sshHasPassword) AcAccent else AcMuted,
                        fontSize = 11.sp
                    )
                }
            }
            OutlinedTextField(
                value = sshHost, onValueChange = { sshHost = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("المضيف Host") },
                placeholder = { Text("example.com أو 192.168.1.10", color = AcMuted) },
                colors = acFieldColors()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = sshPort,
                    onValueChange = { sshPort = it.filter { c -> c.isDigit() }.take(5) },
                    modifier = Modifier.weight(1f), singleLine = true,
                    label = { Text("المنفذ Port") },
                    colors = acFieldColors()
                )
                OutlinedTextField(
                    value = sshUser, onValueChange = { sshUser = it },
                    modifier = Modifier.weight(1.6f), singleLine = true,
                    label = { Text("المستخدم User") },
                    colors = acFieldColors()
                )
            }
            OutlinedTextField(
                value = sshPassword, onValueChange = { sshPassword = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("كلمة سر SSH (أو استعمل المفتاح بالأسفل)") },
                placeholder = {
                    Text(
                        if (sshHasPassword) "محفوظة — اتركها فارغة للإبقاء عليها" else "",
                        color = AcMuted
                    )
                },
                visualTransformation = if (showSshPassword) VisualTransformation.None
                    else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showSshPassword = !showSshPassword }) {
                        Icon(
                            if (showSshPassword) Icons.Default.VisibilityOff
                            else Icons.Default.Visibility,
                            if (showSshPassword) "إخفاء" else "إظهار", tint = AcGold
                        )
                    }
                },
                colors = acFieldColors()
            )
            OutlinedTextField(
                value = sshKey, onValueChange = { sshKey = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp),
                label = { Text("المفتاح الخاص Private Key (PEM، اختياري)") },
                placeholder = {
                    Text(
                        if (sshHasKey) "محفوظ — اتركه فارغاً للإبقاء عليه"
                        else "-----BEGIN OPENSSH PRIVATE KEY-----",
                        color = AcMuted
                    )
                },
                colors = acFieldColors(),
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp
                )
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val port = sshPort.toIntOrNull()
                        if (sshHost.isBlank() || sshUser.isBlank() || port == null ||
                            port !in 1..65535
                        ) {
                            sshStatus = "أكمل المضيف والمستخدم ومنفذاً صحيحاً (1–65535) قبل الحفظ"
                            return@Button
                        }
                        sshBusy = true; sshStatus = ""
                        val host = sshHost.trim(); val user = sshUser.trim()
                        val password = sshPassword; val key = sshKey.trim()
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    ComputerBridge.remoteSave(
                                        context, host, port, user, password, key
                                    )
                                }
                            }
                            sshBusy = false
                            result.fold(
                                {
                                    if (password.isNotEmpty()) sshHasPassword = true
                                    if (key.isNotEmpty()) sshHasKey = true
                                    sshPassword = ""; sshKey = ""
                                    sshStatus = "حُفظت إعدادات الكمبيوتر البعيد مشفّرة (مشتركة بين الوكلاء)"
                                },
                                {
                                    sshStatus = "تعذّر الحفظ: " +
                                        (it.message ?: it.javaClass.simpleName)
                                }
                            )
                        }
                    },
                    enabled = !sshBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AcGold, contentColor = Color(0xFF1A1405)
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Save, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("حفظ", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = {
                        sshBusy = true; sshStatus = "جارٍ اختبار اتصال SSH فعلياً…"
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { ComputerBridge.remoteTest(context) }
                            }
                            sshBusy = false
                            sshStatus = result.fold(
                                { it.ifBlank { "نجح اختبار اتصال SSH" } },
                                { "فشل الاختبار: ${it.message ?: it.javaClass.simpleName}" }
                            )
                        }
                    },
                    enabled = !sshBusy && sshHost.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    if (sshBusy) CircularProgressIndicator(
                        Modifier.size(15.dp), color = AcGold, strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("اختبار الاتصال", color = AcGold, fontWeight = FontWeight.Bold)
                }
            }
            if (sshStatus.isNotBlank()) {
                SelectionContainer {
                    Text(sshStatus, color = AcWarn, fontSize = 11.sp, lineHeight = 16.sp)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}
