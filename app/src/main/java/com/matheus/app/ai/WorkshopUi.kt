package com.matheus.app.ai

import android.Manifest
import android.provider.OpenableColumns
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PlayArrow as PlayArrowIcon
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ai.workshop.AgentAvailability
import com.matheus.app.ai.workshop.AgentPersona
import com.matheus.app.ai.workshop.AvatarKind
import com.matheus.app.ai.workshop.MentionParser
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopMessage
import com.matheus.app.ui.SwipeToReplyBox
import com.matheus.app.ui.VoiceInputController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/*
 * Workshop chat, WhatsApp-style and in the same visual language as the
 * assistant chat (MatheuxUi): dark green/gold, clean bubbles — آرام's
 * messages on one side, each agent's on the other with its own bubble
 * tint and coloured name, avatar + name on every agent message with
 * a green/red key-presence dot, very tiny time under the bubble,
 * date separators, swipe-to-reply
 * with a quoted preview, and a pill composer (mic when empty, send
 * when typing, stop while busy). No roster or big cards live here:
 * members are in [WorkshopGroupInfo], opened from the group header.
 */

private val WcBg = Color(0xFF07120E)
private val WcPanel = Color(0xFF10201A)
private val WcBubbleMine = Color(0xFF0B4F3A)
private val WcBubbleTheirs = Color(0xFF13231D)
private val WcBubbleTool = Color(0xFF0E1B16)
private val WcMuted = Color(0xFF9DB4A8)
private val WcSilver = Color(0xFFF2EFE6)
private val WcAccent = Color(0xFF1DBE8B)
private val WcGold = Color(0xFFC9A44C)
private val WcGoldSoft = Color(0xFF8A7134)
private val WcWarn = Color(0xFFFFD08A)
private val WcDanger = Color(0xFFE0655A)

/** Blend [fraction] of [a] into [b]. */
private fun blend(a: Color, b: Color, fraction: Float): Color = Color(
    red = a.red * fraction + b.red * (1f - fraction),
    green = a.green * fraction + b.green * (1f - fraction),
    blue = a.blue * fraction + b.blue * (1f - fraction)
)

/** Each agent's name colour: its emblem colour lightened to stay readable. */
private fun agentNameColor(agent: AgentPersona): Color =
    blend(Color(agent.avatar.colorStartArgb), Color.White, 0.55f)

/** Each agent's bubble tint: its emblem colour washed into the dark panel. */
private fun agentBubbleColor(agent: AgentPersona): Color =
    blend(Color(agent.avatar.colorStartArgb), WcBubbleTheirs, 0.22f)

private fun authorLabel(message: WorkshopMessage): String = when {
    message.isUser -> "آرام"
    message.agent != null -> message.agent!!.displayName
    else -> "النظام"
}

private fun authorColor(message: WorkshopMessage): Color = when {
    message.isUser -> WcAccent
    message.agent != null -> agentNameColor(message.agent!!)
    else -> WcGold
}

private fun timeText(ms: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

private fun dayKey(ms: Long): String =
    SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ms))

private fun dayLabel(ms: Long): String {
    val today = dayKey(System.currentTimeMillis())
    val yesterday = dayKey(
        Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }.timeInMillis
    )
    return when (dayKey(ms)) {
        today -> "اليوم"
        yesterday -> "أمس"
        else -> SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))
    }
}

/** Message text with known @handles highlighted in gold. */
@Composable
private fun MessageText(text: String) {
    val annotated = remember(text) {
        buildAnnotatedString {
            val regex = Regex("""@([\p{L}\p{N}_.-]+)""")
            var last = 0
            for (match in regex.findAll(text)) {
                append(text.substring(last, match.range.first))
                if (WorkshopAgents.byHandle(match.groupValues[1]) != null) {
                    withStyle(SpanStyle(color = WcGold, fontWeight = FontWeight.Bold)) {
                        append(match.value)
                    }
                } else {
                    append(match.value)
                }
                last = match.range.last + 1
            }
            append(text.substring(last))
        }
    }
    Text(annotated, color = WcSilver, fontSize = 13.5.sp, lineHeight = 19.sp)
}

/**
 * The workshop conversation: message list + composer only. The group
 * header, pinned-task bar, activity chips and group-info screen are
 * composed by the caller (WorkshopScreen) around this panel, which
 * stays composed underneath overlays so draft/reply survive trips to
 * group info or an agent's computer.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun WorkshopPanel(
    availability: List<AgentAvailability>,
    messages: List<WorkshopMessage>,
    busy: Boolean,
    onSend: (text: String, replyToId: String?) -> Unit,
    onStop: () -> Unit = {},
    onOpenGroupInfo: () -> Unit = {},
    onOpenComputers: () -> Unit = {},
    onReact: (messageId: String, emoji: String) -> Unit = { _, _ -> },
    onCardAction: (String, com.matheus.app.ai.workshop.RichCard?) -> Unit = { _, _ -> },
    onOpenComputer: (String) -> Unit = {},
    /** Batch 14 item 1: Aram's recorded voice note (real audio file). */
    onSendVoice: (file: java.io.File, durationSec: Int, peaks: List<Int>, replyToId: String?) -> Unit =
        { _, _, _, _ -> },
    /** Batch 14 item 2: post the live 3D workshop scene, expanded. */
    onOpenScene: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val draftState = remember { mutableStateOf("") }
    val replyToState = remember { mutableStateOf<WorkshopMessage?>(null) }
    val listeningState = remember { mutableStateOf(false) }
    val voiceErrorState = remember { mutableStateOf("") }
    val voiceBaseState = remember { mutableStateOf("") }
    var draft by draftState
    var replyTo by replyToState
    val listening by listeningState
    var voiceError by voiceErrorState

    val voiceInput = remember(context) {
        VoiceInputController(
            context,
            onPartial = { spoken ->
                draftState.value = listOf(voiceBaseState.value, spoken)
                    .filter { it.isNotBlank() }.joinToString(" ")
            },
            onFinal = { spoken ->
                draftState.value = listOf(voiceBaseState.value, spoken)
                    .filter { it.isNotBlank() }.joinToString(" ")
            },
            onError = { message -> voiceErrorState.value = message },
            onListeningChanged = { value -> listeningState.value = value }
        )
    }
    DisposableEffect(voiceInput) { onDispose { voiceInput.destroy() } }
    val audioPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voiceBaseState.value = draftState.value.trim()
            voiceInput.start()
        } else {
            voiceError = "لم يُمنح إذن الميكروفون؛ اكتب رسالتك نصياً أو فعّل الإذن من إعدادات النظام."
        }
    }
    // Attach a text file: its real content (capped) joins the draft so
    // the agents actually receive it; binary files are refused honestly.
    val attachScope = rememberCoroutineScope()
    val attachmentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        attachScope.launch {
            val attached = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    var name = "ملف مرفق"
                    resolver.query(uri, null, null, null, null)?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) {
                            cursor.getString(index)?.let { name = it }
                        }
                    }
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("تعذّر فتح الملف")
                    val capped = bytes.copyOf(minOf(bytes.size, 32_768))
                    if (capped.count { it == 0.toByte() } > capped.size / 20) {
                        error("هذا ملف ثنائي لا يُقرأ كنص؛ أرفق ملفاً نصياً أو كوداً")
                    }
                    val text = String(capped, Charsets.UTF_8)
                    "📎 $name:\n" + text +
                        if (bytes.size > capped.size) "\n…(اقتُطع باقي الملف)" else ""
                }
            }
            attached.fold(
                { snippet ->
                    draftState.value = listOf(draftState.value.trim(), snippet)
                        .filter { it.isNotBlank() }.joinToString("\n")
                    voiceErrorState.value = ""
                },
                { error ->
                    voiceErrorState.value =
                        error.message ?: "تعذّر إرفاق الملف"
                }
            )
        }
    }

    // Batch 14 item 1: mic tap records a real voice-note FILE sent as
    // audio (Telegram style); long-press keeps speech-to-draft dictation.
    val recorder = remember(context) { com.matheus.app.ui.VoiceRecorder(context) }
    var recording by remember { mutableStateOf(false) }
    var recordSec by remember { mutableStateOf(0) }
    LaunchedEffect(recording) {
        recordSec = 0
        while (recording) {
            recorder.samplePeak()
            kotlinx.coroutines.delay(200)
            recordSec = recorder.peaks.size / 5
        }
    }
    DisposableEffect(recorder) { onDispose { recorder.cancel() } }

    fun startRecording() {
        voiceError = ""
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            audioPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val id = java.util.UUID.randomUUID().toString()
        if (recorder.start(id)) {
            recording = true
        } else {
            voiceError = "تعذّر بدء التسجيل؛ تحقق من إذن الميكروفون."
        }
    }

    fun stopAndSendRecording() {
        recording = false
        val result = recorder.stop()
        if (result == null) {
            voiceError = "لم يُسجَّل صوت واضح؛ حاول مجدداً وتحدث قرب الميكروفون."
            return
        }
        onSendVoice(result.file, result.durationSec, result.peaks, replyTo?.id)
        replyTo = null
    }

    fun toggleVoice() {
        // Long-press: dictation into the draft (previous behaviour kept).
        voiceError = ""
        if (listening) {
            voiceInput.stop()
            return
        }
        if (!voiceInput.isAvailable()) {
            voiceError = "خدمة التعرف على الصوت غير متاحة على هذا الجهاز؛ اكتب رسالتك نصياً."
            return
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            voiceBaseState.value = draft.trim()
            voiceInput.start()
        } else {
            audioPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val partial = MentionParser.partialAt(draft)
    val suggestions = if (partial != null) MentionParser.suggestions(partial) else emptyList()
    val byId = remember(messages) { messages.associateBy { it.id } }
    // «تقرير النظام» disabled by default: long system-report cards are
    // hidden (data kept) until Aram enables them from Settings.
    val systemReportEnabled = remember {
        SystemReportSettings.isEnabled(context)
    }
    val visibleMessages = remember(messages, systemReportEnabled) {
        messages.filter { SystemReportSettings.shouldShow(it, systemReportEnabled) }
    }
    val keyedCount = availability.count { it.ready } // saved usable key, tested or not

    val listState = rememberLazyListState()
    // Reading-position preservation: while Aram reads above, arrivals
    // never drag him down; a badge counts them and jumps on tap.
    var scrollState by remember { mutableStateOf(com.matheus.app.ui.ChatScrollLogic.initial(0)) }
    var lastSeenCount by remember { mutableStateOf(0) }
    LaunchedEffect(listState) {
        snapshotFlow {
            listState.firstVisibleItemIndex to
                (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                    ?: listState.firstVisibleItemIndex)
        }.collect { (first, lastVisible) ->
            scrollState = com.matheus.app.ui.ChatScrollLogic.onScroll(
                scrollState, first, visibleMessages.size, lastVisible
            )
        }
    }
    LaunchedEffect(visibleMessages.size, busy) {
        val total = visibleMessages.size + if (busy) 1 else 0
        val sentByUser = visibleMessages.lastOrNull()?.isUser == true &&
            visibleMessages.size > lastSeenCount
        val decision = com.matheus.app.ui.ChatScrollLogic.onMessagesArrived(
            scrollState.copy(totalCount = lastSeenCount), total, sentByUser
        )
        scrollState = decision.state
        lastSeenCount = total
        if (decision.action == com.matheus.app.ui.ScrollAction.SCROLL_TO_BOTTOM &&
            decision.targetIndex != null && total > 0
        ) {
            runCatching { listState.animateScrollToItem(decision.targetIndex) }
        }
    }
    val panelScope = rememberCoroutineScope()

    Column(modifier.fillMaxWidth()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            contentPadding = PaddingValues(vertical = 10.dp)
        ) {
            if (visibleMessages.isEmpty()) item {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Surface(
                        color = WcBubbleTool, shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.widthIn(max = 340.dp)
                            .border(1.dp, WcGoldSoft, RoundedCornerShape(12.dp))
                    ) {
                        Text(
                            when {
                                availability.isNotEmpty() && keyedCount == 0 ->
                                    "لا مفاتيح محفوظة بعد: أضف مفتاح مزود واحد على الأقل من " +
                                        "الإعدادات، وسيبدأ النقاش فعلياً. اضغط رأس المجموعة " +
                                        "لرؤية الأعضاء وحالاتهم."
                                else ->
                                    "اطرح موضوعاً فيتناقش الوكلاء أصحاب المفاتيح المحفوظة، أو وجّه كلامك " +
                                        "بـ@tag لوكيل محدد، ثم قل «نفّذ» لتحويل النقاش إلى " +
                                        "خطة تُنفَّذ بأدوات حقيقية. اسحب أي رسالة للرد عليها."
                            },
                            color = WcSilver, fontSize = 12.sp, lineHeight = 18.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }
            }
            itemsIndexed(visibleMessages, key = { _, message -> message.id }) { index, message ->
                val previous = visibleMessages.getOrNull(index - 1)
                val newDay = previous == null ||
                    dayKey(previous.createdAt) != dayKey(message.createdAt)
                if (newDay) {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(color = WcPanel, shape = RoundedCornerShape(10.dp)) {
                            Text(
                                dayLabel(message.createdAt), color = WcMuted,
                                fontSize = 10.5.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                val firstOfRun = newDay || previous?.authorId != message.authorId
                SwipeToReplyBox(
                    onReply = { replyTo = message },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    WorkshopMessageBubble(
                        message = message,
                        availability = availability,
                        allMessages = visibleMessages,
                        replyTarget = byId[message.replyToId],
                        firstOfRun = firstOfRun,
                        // Green dot = saved key, red = no key; null
                        // while availability is still loading.
                        ready = availability
                            .firstOrNull { it.agent.id == message.authorId }?.ready,
                        onReply = { replyTo = message },
                        onReact = { emoji -> onReact(message.id, emoji) },
                        onCardAction = onCardAction,
                        onOpenComputer = onOpenComputer
                    )
                }
            }
            if (busy) item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = WcBubbleTheirs,
                        shape = RoundedCornerShape(
                            topStart = 12.dp, topEnd = 12.dp,
                            bottomStart = 2.dp, bottomEnd = 12.dp
                        )
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TypingDots()
                            Spacer(Modifier.width(8.dp))
                            Text("الوكلاء يكتبون…", color = WcMuted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        if (scrollState.showNewMessagesBadge) {
            Surface(
                color = WcGold, shape = RoundedCornerShape(50),
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
                    .clickable {
                        val decision = com.matheus.app.ui.ChatScrollLogic
                            .onJumpToBottomClicked(scrollState)
                        scrollState = decision.state
                        panelScope.launch {
                            val total = listState.layoutInfo.totalItemsCount
                            if (total > 0) runCatching {
                                listState.animateScrollToItem(total - 1)
                            }
                        }
                    }
            ) {
                Text(
                    "⬇ " + com.matheus.app.ui.ChatScrollLogic
                        .newMessagesLabel(scrollState.unseenCount),
                    color = Color(0xFF1B1405), fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                )
            }
        }
        }

        // Quick actions, assistant-chat style, wired to real workshop work.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QuickAction("ناقشوا", Icons.Default.Forum, enabled = true) {
                val text = draft.trim()
                if (text.isNotEmpty()) {
                    onSend(text, replyTo?.id)
                    draft = ""; replyTo = null
                } else {
                    draft = "ناقشوا: "
                }
            }
            QuickAction("نفّذوا", Icons.Default.PlayArrow, enabled = true) {
                onSend("نفّذوا", null)
            }
            QuickAction("معلومات المجموعة", Icons.Default.Info, enabled = true) {
                onOpenGroupInfo()
            }
            QuickAction("كمبيوترات الوكلاء", Icons.Default.Computer, enabled = true) {
                onOpenComputers()
            }
            QuickAction("🧊 المشهد 3D الحي", Icons.Default.PlayArrow, enabled = true) {
                onOpenScene()
            }
        }

        // @tag autocomplete: a small chip strip, only while typing '@'.
        if (suggestions.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                suggestions.forEach { agent ->
                    Surface(
                        color = WcPanel, shape = RoundedCornerShape(50),
                        modifier = Modifier
                            .border(1.dp, WcGoldSoft, RoundedCornerShape(50))
                            .clickable {
                                val (updated, _) =
                                    MentionParser.complete(draft, draft.length, agent)
                                draft = updated
                            }
                    ) {
                        Row(
                            Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AgentAvatar(agent, 20)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "@${agent.handle}", color = WcGold,
                                fontSize = 11.5.sp, fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(agent.displayName, color = WcMuted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // Quoted reply preview above the composer.
        replyTo?.let { target ->
            Surface(
                color = WcPanel,
                shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp)
            ) {
                Row(
                    Modifier.padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.width(3.dp).height(30.dp)
                            .background(authorColor(target), RoundedCornerShape(2.dp))
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "رد على ${authorLabel(target)}",
                            color = authorColor(target),
                            fontSize = 11.sp, fontWeight = FontWeight.Bold
                        )
                        Text(
                            target.text, color = WcMuted, fontSize = 11.5.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { replyTo = null }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.Close, "إلغاء الرد",
                            tint = WcMuted, modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        if (voiceError.isNotBlank()) {
            Text(
                voiceError, color = WcWarn, fontSize = 11.sp, lineHeight = 15.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
            )
        }

        // Composer: pill field + mic / send / stop, like the assistant chat.
        Row(
            Modifier.fillMaxWidth().background(WcBg)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Box(
                Modifier.size(44.dp)
                    .border(1.dp, WcGoldSoft, CircleShape)
                    .clickable { attachmentPicker.launch(arrayOf("*/*")) },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.AttachFile, "إرفاق ملف نصي",
                    tint = WcGold, modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(6.dp))
            OutlinedTextField(
                value = draft, onValueChange = { draft = it },
                placeholder = {
                    Text(
                        if (recording) "🔴 جارٍ تسجيل بصمتك الصوتية… اضغط الميكروفون للإرسال"
                        else if (listening) "أستمع… تحدث الآن"
                        else if (busy) "تحدث الآن… ستصلهم رسالتك فوراً دون إيقاف عملهم"
                        else "رسالة إلى المجموعة… (@ لوكيل، «نفّذ» للتنفيذ)",
                        color = if (listening) WcAccent else WcMuted, fontSize = 13.sp
                    )
                },
                modifier = Modifier.weight(1f), maxLines = 5,
                shape = RoundedCornerShape(26.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = WcPanel, unfocusedContainerColor = WcPanel,
                    focusedBorderColor = if (listening) WcAccent else WcGold,
                    unfocusedBorderColor = if (listening) WcAccent else WcGoldSoft,
                    focusedTextColor = WcSilver, unfocusedTextColor = WcSilver,
                    cursorColor = WcGold
                )
            )
            // Aram can always talk while agents write: send stays, and
            // stop is a separate smaller button that never replaces it.
            if (busy) {
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier.size(36.dp)
                        .background(Color(0xFF7A1F1F), CircleShape)
                        .border(1.dp, Color(0xFFFF8A8A), CircleShape)
                        .clickable { onStop() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Stop, "إيقاف الوكلاء",
                        tint = Color(0xFFFFB3B3), modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            when {
                draft.isBlank() -> Box(
                    Modifier.size(48.dp)
                        .background(
                            if (recording || listening) Color(0xFF7A1F1F) else WcAccent,
                            CircleShape
                        )
                        .border(
                            1.5.dp,
                            if (recording || listening) Color(0xFFFF8A8A) else WcGold,
                            CircleShape
                        )
                        .combinedClickable(
                            onClick = {
                                if (recording) stopAndSendRecording()
                                else if (listening) voiceInput.stop()
                                else startRecording()
                            },
                            onLongClick = { if (!recording) toggleVoice() }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (recording) {
                        Text(
                            com.matheus.app.ui.formatDuration(recordSec),
                            color = Color.White, fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Icon(
                            if (listening) Icons.Default.Stop else Icons.Default.Mic,
                            if (listening) "إيقاف الاستماع"
                            else "بصمة صوتية (ضغط مطوّل للإملاء النصي)",
                            tint = Color.White
                        )
                    }
                }
                else -> Box(
                    Modifier.size(48.dp)
                        .background(WcAccent, CircleShape)
                        .border(1.5.dp, WcGold, CircleShape)
                        .clickable {
                            val text = draft.trim()
                            if (text.isNotEmpty()) {
                                onSend(text, replyTo?.id)
                                draft = ""; replyTo = null; voiceError = ""
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, "إرسال", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun QuickAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        color = WcPanel, shape = RoundedCornerShape(50),
        modifier = Modifier
            .border(
                1.dp,
                if (enabled) WcGoldSoft else WcGoldSoft.copy(alpha = 0.35f),
                RoundedCornerShape(50)
            )
            .clickable(enabled = enabled) { onClick() }
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon, null,
                tint = if (enabled) WcGold else WcMuted,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                label, fontSize = 11.5.sp,
                color = if (enabled) WcSilver else WcMuted
            )
        }
    }
}

@Composable
private fun TypingDots() {
    val transition = rememberInfiniteTransition(label = "typing")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            val alpha by transition.animateFloat(
                initialValue = 0.25f, targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    tween(450, delayMillis = index * 150), RepeatMode.Reverse
                ),
                label = "dot$index"
            )
            Box(Modifier.size(7.dp).background(WcAccent.copy(alpha = alpha), CircleShape))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkshopMessageBubble(
    message: WorkshopMessage,
    availability: List<AgentAvailability> = emptyList(),
    allMessages: List<WorkshopMessage> = emptyList(),
    replyTarget: WorkshopMessage?,
    firstOfRun: Boolean,
    ready: Boolean? = null,
    onReply: () -> Unit,
    onReact: (String) -> Unit = {},
    onCardAction: (String, com.matheus.app.ai.workshop.RichCard?) -> Unit = { _, _ -> },
    onOpenComputer: (String) -> Unit = {}
) {
    var showReactionPicker by remember(message.id) { mutableStateOf(false) }
    val agent = message.agent
    // System notes: centred chip when short, tool-style report card when long.
    if (!message.isUser && agent == null) {
        if (message.text.length <= 180) {
            Box(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    color = WcBubbleTool, shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.widthIn(max = 330.dp)
                ) {
                    Text(
                        message.text, color = WcWarn, fontSize = 11.sp, lineHeight = 16.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        } else {
            Surface(
                color = WcBubbleTool, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                    .border(1.dp, WcGoldSoft, RoundedCornerShape(12.dp))
            ) {
                Column(Modifier.padding(horizontal = 11.dp, vertical = 8.dp)) {
                    Text(
                        "⚙ تقرير النظام", color = WcGold,
                        fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(3.dp))
                    message.imagePath?.let { path ->
                        PlanImageInBubble(path)
                        Spacer(Modifier.height(5.dp))
                    }
                    SelectionContainer {
                        Text(message.text, color = WcSilver, fontSize = 12.5.sp, lineHeight = 18.sp)
                    }
                    Text(
                        timeText(message.createdAt), color = WcMuted, fontSize = 9.sp,
                        modifier = Modifier.align(Alignment.End)
                    )
                }
            }
        }
        return
    }

    val mine = message.isUser
    Row(
        Modifier.fillMaxWidth().padding(top = if (firstOfRun) 6.dp else 0.dp),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        if (!mine && agent != null) {
            AvatarWithPresence(agent, 30, ready)
            Spacer(Modifier.width(6.dp))
        }
        Column {
        Surface(
            color = when {
                mine -> WcBubbleMine
                agent != null -> agentBubbleColor(agent)
                else -> WcBubbleTheirs
            },
            shape = RoundedCornerShape(
                topStart = 12.dp, topEnd = 12.dp,
                bottomStart = if (mine) 12.dp else 2.dp,
                bottomEnd = if (mine) 2.dp else 12.dp
            ),
            modifier = Modifier.widthIn(max = 320.dp)
                .combinedClickable(
                    onClick = {},
                    onLongClick = { if (!mine) showReactionPicker = !showReactionPicker }
                )
        ) {
            Column(Modifier.padding(horizontal = 11.dp, vertical = 7.dp)) {
                if (!mine && agent != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            agent.displayName, color = agentNameColor(agent),
                            fontSize = 12.sp, fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("\u200E@${agent.handle}", color = WcMuted, fontSize = 10.sp)
                        if (message.round > 0) {
                            Spacer(Modifier.width(5.dp))
                            Text("• جولة ${message.round}", color = WcMuted, fontSize = 10.sp)
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                }
                replyTarget?.let { target ->
                    Surface(
                        color = Color.Black.copy(alpha = 0.22f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 5.dp)
                    ) {
                        Row(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                            Box(
                                Modifier.width(3.dp).height(28.dp)
                                    .background(authorColor(target), RoundedCornerShape(2.dp))
                            )
                            Spacer(Modifier.width(7.dp))
                            Column {
                                Text(
                                    authorLabel(target), color = authorColor(target),
                                    fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                                )
                                Text(
                                    target.text, color = WcMuted, fontSize = 11.sp,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                message.imagePath?.let { path ->
                    PlanImageInBubble(path)
                    Spacer(Modifier.height(5.dp))
                }
                // Batch 14 item 1: a voice note is a playable audio
                // file only — no transcript text above/inside it.
                val isVoiceNote = message.voiceAudioPath != null ||
                    message.voiceTranscript != null
                if (!isVoiceNote && message.text.isNotBlank()) {
                    MessageText(message.text)
                }
                if (isVoiceNote) {
                    com.matheus.app.ui.VoiceNotePlayer(
                        audioPath = message.voiceAudioPath,
                        durationSec = message.voiceDurationSec,
                        peaks = message.voicePeaks,
                        accent = WcAccent,
                        fallbackText = message.voiceTranscript,
                        fallbackAgent = agent
                    )
                }
                // Batch 14 item 12: delivered real result file.
                message.filePath?.let { path ->
                    com.matheus.app.ui.DeliverableCard(
                        filePath = path,
                        fileName = message.fileName,
                        fileMime = message.fileMime,
                        fileSizeBytes = message.fileSizeBytes,
                        accent = WcAccent,
                        panel = WcPanel,
                        textColor = WcSilver,
                        muted = WcMuted
                    )
                }
                message.richCard?.let { card ->
                    RichCardInBubble(
                        card, onCardAction, onOpenComputer, message.authorId,
                        availability, allMessages,
                        resolvedAr = message.cardResolvedAr
                    )
                }
                if (showReactionPicker) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(top = 6.dp)
                    ) {
                        listOf("❤️", "😂", "🤩", "🔥", "👏", "😮", "😢", "😡").forEach { emoji ->
                            Surface(
                                color = WcPanel, shape = CircleShape,
                                modifier = Modifier.border(1.dp, WcGoldSoft, CircleShape)
                                    .clickable {
                                        onReact(emoji)
                                        showReactionPicker = false
                                    }
                            ) {
                                Text(
                                    emoji, fontSize = 16.sp,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
                if (message.reactions.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        message.reactions.forEach { reaction ->
                            val who = WorkshopAgents.byId(reaction.agentId)
                            Surface(
                                color = WcPanel, shape = CircleShape,
                                modifier = Modifier.border(1.dp, WcGoldSoft, CircleShape)
                            ) {
                                Text(
                                    reaction.emoji + " " + if (reaction.agentId == "user") "آرام" else "\u200E@${who?.handle ?: reaction.agentId}",
                                    fontSize = 10.sp, color = WcSilver,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        // Time under the bubble, very very tiny, with the reply /
        // read ticks beside it (WhatsApp placement, آرام's size).
        Row(
            Modifier.align(Alignment.End).padding(top = 1.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.AutoMirrored.Filled.Reply, "رد على هذه الرسالة",
                tint = WcMuted.copy(alpha = 0.65f),
                modifier = Modifier.size(12.dp).clickable { onReply() }
            )
            Spacer(Modifier.width(4.dp))
            Text(timeText(message.createdAt), color = WcMuted, fontSize = 7.5.sp)
            if (mine) {
                Spacer(Modifier.width(3.dp))
                Icon(
                    Icons.Default.DoneAll, null,
                    tint = Color(0xFF53BDEB), modifier = Modifier.size(11.dp)
                )
            }
        }
        }
    }
}

/**
 * Agent avatar with a presence dot: green when the agent is linked
 * with a saved key, red when it has none. [ready] null (availability
 * still loading) shows no dot rather than a wrong colour.
 */
@Composable
private fun AvatarWithPresence(agent: AgentPersona, sizeDp: Int, ready: Boolean?) {
    Box {
        AgentAvatar(agent, sizeDp)
        if (ready != null) {
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .size((sizeDp / 3.4).dp.coerceAtLeast(8.dp))
                    .background(if (ready) WcAccent else WcDanger, CircleShape)
                    .border(1.5.dp, WcBg, CircleShape)
            )
        }
    }
}

/** Group picture: a 2×2 cluster of the first agents' avatars in a gold ring. */
@Composable
fun WorkshopGroupAvatar(sizeDp: Int = 42) {
    val members = WorkshopAgents.all.take(4)
    val cell = (sizeDp / 2 - 1)
    Box(
        Modifier.size(sizeDp.dp).clip(CircleShape).background(WcPanel)
            .border(1.5.dp, WcGold, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                AgentAvatar(members[0], cell)
                AgentAvatar(members[1], cell)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                AgentAvatar(members[2], cell)
                AgentAvatar(members[3], cell)
            }
        }
    }
}

/**
 * Group-info screen (WhatsApp-style): description, every member with
 * its real readiness state and model, and a tap through to that
 * agent's computer + memory. Composed as an overlay above the chat,
 * so returning loses neither draft nor reply.
 */
@Composable
fun WorkshopGroupInfo(
    availability: List<AgentAvailability>,
    onBack: () -> Unit,
    onOpenAgent: (agentId: String) -> Unit,
    onOpenSettings: () -> Unit,
    statusMuted: Boolean = false,
    onToggleStatusMuted: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    // «جاهز» means testedReady only; a saved-but-untested key is not ready.
    val testedCount = availability.count { it.testedReady }
    val keyedCount = availability.count { it.ready }
    val rows: List<Pair<AgentPersona, AgentAvailability?>> =
        if (availability.isNotEmpty()) availability.map { it.agent to it }
        else WorkshopAgents.all.map { it to null }

    Column(modifier.fillMaxSize().background(WcBg)) {
        Row(
            Modifier.fillMaxWidth().background(WcPanel)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع", tint = WcGold)
            }
            Text(
                "معلومات المجموعة", color = WcSilver,
                fontSize = 16.sp, fontWeight = FontWeight.Bold
            )
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 20.dp)
        ) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    WorkshopGroupAvatar(84)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "ورشة الوكلاء", color = WcSilver,
                        fontSize = 20.sp, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        if (availability.isEmpty()) "جارٍ تحميل حالات الأعضاء…"
                        else "${availability.size} وكيلاً • $testedCount جاهز" +
                            if (keyedCount > testedCount)
                                " • ${keyedCount - testedCount} بمفتاح لم يُختبر" else "",
                        color = WcMuted, fontSize = 12.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "مجموعة نقاش الوكلاء: اطرح موضوعاً فيتناقش أصحاب المفاتيح المحفوظة منهم، أو " +
                            "وجّه كلامك بـ@tag لوكيل محدد، ثم قل «نفّذ» لتحويل النقاش " +
                            "إلى خطة تُنفَّذ بأدوات Matheus الحقيقية على كمبيوترات " +
                            "الوكلاء. الوكيل بلا مفتاح يظهر بحالته ولا يختلق رداً. " +
                            "اضغط أي عضو لفتح كمبيوتره الحي وذاكرته.",
                        color = WcMuted, fontSize = 12.5.sp, lineHeight = 19.sp,
                        modifier = Modifier.padding(horizontal = 26.dp)
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = onOpenSettings,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (keyedCount == 0) WcAccent else WcPanel,
                            contentColor = if (keyedCount == 0) Color.White else WcGold
                        ),
                        shape = RoundedCornerShape(50)
                    ) {
                        Icon(Icons.Default.Settings, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (keyedCount == 0) "إضافة مفتاح مزود من الإعدادات"
                            else "إعدادات المفاتيح والنماذج",
                            fontWeight = FontWeight.Bold, fontSize = 12.5.sp
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onToggleStatusMuted,
                        shape = RoundedCornerShape(50)
                    ) {
                        Icon(
                            if (statusMuted) Icons.Default.NotificationsOff
                            else Icons.Default.Notifications,
                            null, tint = WcGold, modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (statusMuted) "إشعارات حالة الوكلاء مكتومة — فعّلها"
                            else "كتم إشعارات حالة الوكلاء",
                            color = WcGold, fontSize = 12.5.sp
                        )
                    }
                }
            }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Groups, null, tint = WcGold,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        "الأعضاء (${rows.size})", color = WcGold,
                        fontSize = 13.sp, fontWeight = FontWeight.Bold
                    )
                }
            }
            items(rows, key = { it.first.id }) { (agent, item) ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { onOpenAgent(agent.id) }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AvatarWithPresence(agent, 46, item?.ready)
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                agent.displayName, color = WcSilver,
                                fontSize = 14.sp, fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("@${agent.handle}", color = WcMuted, fontSize = 11.sp)
                        }
                        Text(
                            agent.specialty, color = WcMuted, fontSize = 11.5.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${agent.provider.title} • ${item?.model ?: agent.provider.defaultModel}",
                            color = WcMuted.copy(alpha = 0.75f), fontSize = 10.5.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        if (item != null) {
                            Text(
                                item.statusAr,
                                color = when {
                                    item.testedReady -> WcAccent
                                    item.ready -> WcWarn
                                    else -> WcMuted
                                },
                                fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        val (label, color) = when {
                            item == null -> "…" to WcMuted
                            item.testedReady -> "جاهز ✓" to WcAccent
                            item.keyState == ApiKeyVault.KeyState.SAVED ->
                                "لم يُختبر" to WcWarn
                            item.keyState == ApiKeyVault.KeyState.UNREADABLE ->
                                "غير قابل للقراءة" to WcWarn
                            else -> "لا مفتاح" to WcDanger
                        }
                        Surface(
                            color = color.copy(alpha = 0.14f), shape = RoundedCornerShape(50),
                            modifier = Modifier.border(
                                1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(50)
                            )
                        ) {
                            Text(
                                label, color = color, fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Spacer(Modifier.height(5.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Computer, null, tint = WcGold,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "كمبيوتره وذاكرته", color = WcGold, fontSize = 10.5.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AgentAvatar(agent: AgentPersona, sizeDp: Int = 40) {
    val context = LocalContext.current
    val raven = remember(agent.id) {
        if (agent.avatar.kind == AvatarKind.RAVEN_IMAGE) MatheuxAvatar.bitmap(context) else null
    }
    if (raven != null) {
        Image(
            bitmap = raven.asImageBitmap(), contentDescription = agent.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(sizeDp.dp).clip(CircleShape)
                .border(1.dp, WcGoldSoft, CircleShape)
        )
        return
    }
    // Luxurious programmatic portrait per agent (MatheuxAvatar.kt);
    // Matheux's raven image above is unchanged.
    LuxuryAgentAvatar(agent, sizeDp)
}


/** Voice note: real TTS playback in a per-agent pitch/rate voice. */
/**
 * A real plan PNG inside the bubble: tap to open full-screen with
 * pinch zoom. Decoded from the local file the leader generated; if the
 * file is gone the text fallback in the message still carries the plan.
 */
@Composable
private fun PlanImageInBubble(path: String) {
    val bitmap = remember(path) {
        runCatching {
            android.graphics.BitmapFactory.decodeFile(path)?.asImageBitmap()
        }.getOrNull()
    } ?: return
    var open by remember(path) { mutableStateOf(false) }
    Image(
        bitmap = bitmap,
        contentDescription = "صورة خطة العمل — اضغط للتكبير",
        contentScale = ContentScale.FillWidth,
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, WcGoldSoft, RoundedCornerShape(10.dp))
            .clickable { open = true }
    )
    if (open) {
        Dialog(onDismissRequest = { open = false }) {
            var scale by remember { mutableStateOf(1f) }
            var offsetX by remember { mutableStateOf(0f) }
            var offsetY by remember { mutableStateOf(0f) }
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.92f))
                    .clickable { open = false },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "خطة العمل مكبّرة",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale, scaleY = scale,
                            translationX = offsetX, translationY = offsetY
                        )
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 5f)
                                offsetX += pan.x
                                offsetY += pan.y
                            }
                        }
                )
                IconButton(
                    onClick = { open = false },
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
                ) {
                    Icon(Icons.Default.Close, "إغلاق", tint = Color.White)
                }
            }
        }
    }
}

/**
 * Rich card/tab inside a chat bubble: account-connect and browser
 * cards open a real WebView tab inline (minimize/expand, back to chat
 * without losing the task); other types render their real data with
 * progress/options/links. Collapsible; one card per message.
 */
@Composable
private fun RichCardInBubble(
    card: com.matheus.app.ai.workshop.RichCard,
    onCardAction: (String, com.matheus.app.ai.workshop.RichCard?) -> Unit = { _, _ -> },
    onOpenComputer: (String) -> Unit = {},
    authorId: String = "",
    availability: List<AgentAvailability> = emptyList(),
    allMessages: List<WorkshopMessage> = emptyList(),
    resolvedAr: String? = null
) {
    // Batch 14 item 2: the 3D scene is VISIBLE by default (it was
    // folded and practically undiscoverable — Aram never saw 3D).
    var expanded by remember(card.title, card.url) {
        mutableStateOf(
            card.type == com.matheus.app.ai.workshop.RichCardType.SCENE_3D
        )
    }
    val icon = when (card.type) {
        com.matheus.app.ai.workshop.RichCardType.ACCOUNT_CONNECT -> "🔐"
        com.matheus.app.ai.workshop.RichCardType.BROWSER -> "🌐"
        com.matheus.app.ai.workshop.RichCardType.PLAN -> "🗺️"
        com.matheus.app.ai.workshop.RichCardType.PROGRESS -> "⏳"
        com.matheus.app.ai.workshop.RichCardType.TERMINAL -> "💻"
        com.matheus.app.ai.workshop.RichCardType.FILE -> "📄"
        com.matheus.app.ai.workshop.RichCardType.REPORT -> "📊"
        com.matheus.app.ai.workshop.RichCardType.PERMISSION -> "✋"
        com.matheus.app.ai.workshop.RichCardType.QUESTION -> "❓"
        com.matheus.app.ai.workshop.RichCardType.LINKS -> "🔗"
        com.matheus.app.ai.workshop.RichCardType.SCENE_3D -> "🧊"
    }
    Surface(
        color = WcPanel, shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            .border(1.dp, WcGold, RoundedCornerShape(14.dp))
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
                    .clickable { expanded = !expanded }
            ) {
                Text(icon, fontSize = 16.sp)
                Spacer(Modifier.width(7.dp))
                Text(
                    card.title, color = WcGold, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)
                )
                Text(if (expanded) "▾" else "▸", color = WcMuted, fontSize = 15.sp)
            }
            card.progressPercent?.let { percent ->
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { percent / 100f },
                    color = WcGold, trackColor = WcBubbleTool,
                    modifier = Modifier.fillMaxWidth().height(6.dp)
                )
                Text("$percent%", color = WcMuted, fontSize = 10.sp)
            }
            if (card.body.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                SelectionContainer {
                    Text(
                        card.body, color = WcSilver, fontSize = 12.sp,
                        lineHeight = 17.sp,
                        maxLines = if (expanded) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis,
                        fontFamily = if (
                            card.type == com.matheus.app.ai.workshop.RichCardType.TERMINAL ||
                            card.type == com.matheus.app.ai.workshop.RichCardType.FILE
                        ) androidx.compose.ui.text.font.FontFamily.Monospace
                        else androidx.compose.ui.text.font.FontFamily.Default
                    )
                }
            }
            if (card.type ==
                com.matheus.app.ai.workshop.RichCardType.SCENE_3D
            ) {
                // Folded by default inside the bubble; expanding only
                // grows this card in place, so the draft and reading
                // position survive. The scene is built from real app
                // state (or strictly validated agent data) — see
                // Scene3D.kt. Folding again disposes the WebView.
                if (!expanded) {
                    TextButton(onClick = { expanded = true }) {
                        Text(
                            "فتح المشهد ثلاثي الأبعاد",
                            color = WcGold, fontSize = 12.sp
                        )
                    }
                } else {
                    Spacer(Modifier.height(6.dp))
                    com.matheus.app.ai.workshop.Scene3DCardContent(
                        card = card,
                        availability = availability,
                        messages = allMessages,
                        authorId = authorId,
                        onCardAction = onCardAction,
                        onOpenComputer = onOpenComputer
                    )
                    TextButton(onClick = { expanded = false }) {
                        Text(
                            "طيّ المشهد والعودة للمحادثة",
                            color = WcMuted, fontSize = 12.sp
                        )
                    }
                }
            }
            // Batch 14 item 4: once Aram confirms/approves, the card
            // itself shows the resolution in place; options disappear
            // and no chat message is ever sent for the tap.
            if (resolvedAr != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    resolvedAr, color = WcAccent, fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            val effectiveOptions = if (resolvedAr != null) emptyList()
            else card.options.ifEmpty {
                when (card.type) {
                    com.matheus.app.ai.workshop.RichCardType.PERMISSION ->
                        listOf("✅ أوافق", "❌ أرفض")
                    com.matheus.app.ai.workshop.RichCardType.REPORT ->
                        listOf("عرض أدوات الأمان", "تأكيد النطاق المصرّح به")
                    else -> emptyList()
                }
            }
            if (effectiveOptions.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                effectiveOptions.forEach { option ->
                    Surface(
                        color = WcBubbleTool, shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                            .border(1.dp, WcGoldSoft, RoundedCornerShape(10.dp))
                            .clickable { onCardAction(option, card) }
                    ) {
                        Text(
                            option, color = WcSilver, fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                        )
                    }
                }
            }
            if (authorId.isNotBlank() && authorId != "user" && authorId != "system" &&
                card.type in listOf(
                    com.matheus.app.ai.workshop.RichCardType.TERMINAL,
                    com.matheus.app.ai.workshop.RichCardType.PROGRESS,
                    com.matheus.app.ai.workshop.RichCardType.FILE
                )
            ) {
                TextButton(onClick = { onOpenComputer(authorId) }) {
                    Text("فتح كمبيوتر الوكيل الحي", color = WcGold, fontSize = 12.sp)
                }
            }
            card.url?.let { url ->
                Spacer(Modifier.height(6.dp))
                Text(
                    url, color = WcAccent, fontSize = 10.5.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!expanded) {
                    TextButton(onClick = { expanded = true }) {
                        Text(
                            if (card.type ==
                                com.matheus.app.ai.workshop.RichCardType.ACCOUNT_CONNECT
                            ) "فتح تبويبة توصيل الحساب" else "فتح التبويب",
                            color = WcGold, fontSize = 12.sp
                        )
                    }
                } else {
                    val context = androidx.compose.ui.platform.LocalContext.current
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
                                loadUrl(url)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(420.dp)
                    )
                    TextButton(onClick = { expanded = false }) {
                        Text("تصغير والعودة للمحادثة", color = WcMuted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
