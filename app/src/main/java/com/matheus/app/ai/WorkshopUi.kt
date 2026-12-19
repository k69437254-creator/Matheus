package com.matheus.app.ai

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ai.workshop.AgentAvailability
import com.matheus.app.ai.workshop.AgentPersona
import com.matheus.app.ai.workshop.AvatarKind
import com.matheus.app.ai.workshop.MentionParser
import com.matheus.app.ai.workshop.WorkshopMessage

/**
 * Self-contained workshop panel for the UI coordinator to drop into a screen.
 * State is hoisted: the caller owns messages/availability and runs
 * WorkshopEngine on IO; this composable only renders and collects input
 * (with @tag autocomplete and reply-to selection).
 */
@Composable
fun WorkshopPanel(
    availability: List<AgentAvailability>,
    messages: List<WorkshopMessage>,
    busy: Boolean,
    onSend: (text: String, replyToId: String?) -> Unit,
    onStop: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var draft by remember { mutableStateOf("") }
    var replyTo by remember { mutableStateOf<WorkshopMessage?>(null) }
    val partial = MentionParser.partialAt(draft)
    val suggestions = if (partial != null) MentionParser.suggestions(partial) else emptyList()
    val byId = remember(messages) { messages.associateBy { it.id } }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("ورشة الوكلاء", fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(
            "نقاش جماعي أو @tag لوكيل محدد. الوكيل بلا مفتاح يظهر بحالته ولا يختلق رداً.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // Agent roster with generated emblems / raven and key status.
        LazyColumn(Modifier.fillMaxWidth().height(92.dp)) {
            items(availability) { item ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AgentAvatar(item.agent, 34)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${item.agent.displayName}  @${item.agent.handle}",
                            fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(item.agent.specialty, fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(item.statusAr, fontSize = 11.sp,
                        color = if (item.ready) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error)
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(messages, key = { it.id }) { message ->
                WorkshopMessageBubble(message, byId[message.replyToId]) { replyTo = message }
            }
        }
        if (suggestions.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                suggestions.take(5).forEach { agent ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            val (updated, _) = MentionParser.complete(draft, draft.length, agent)
                            draft = updated
                        },
                        label = { Text("@${agent.handle}") }
                    )
                }
            }
        }
        replyTo?.let { target ->
            Surface(shape = RoundedCornerShape(10.dp), tonalElevation = 2.dp) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("رد على: ${target.text.take(80)}", fontSize = 12.sp, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { replyTo = null }) { Text("إلغاء") }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft, onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("اكتب موضوعاً أو @claude راجع هذا الكود…") },
                enabled = !busy
            )
            Spacer(Modifier.width(8.dp))
            if (busy) {
                OutlinedButton(onClick = onStop) { Text("إيقاف") }
            } else {
                Button(
                    onClick = {
                        val text = draft.trim()
                        if (text.isNotEmpty()) {
                            onSend(text, replyTo?.id)
                            draft = ""; replyTo = null
                        }
                    },
                    enabled = draft.isNotBlank()
                ) { Text("إرسال") }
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
            modifier = Modifier.size(sizeDp.dp).clip(CircleShape)
        )
        return
    }
    val shape = when (agent.avatar.shape) {
        "rounded", "shield" -> RoundedCornerShape(percent = 30)
        "diamond" -> RoundedCornerShape(percent = 18)
        else -> CircleShape
    }
    Box(
        Modifier.size(sizeDp.dp).clip(shape).background(
            Brush.linearGradient(
                listOf(Color(agent.avatar.colorStartArgb), Color(agent.avatar.colorEndArgb))
            )
        ),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(agent.avatar.glyph, fontSize = (sizeDp / 2.6).sp)
            Text(agent.avatar.initials, fontSize = (sizeDp / 4.2).sp,
                color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun WorkshopMessageBubble(
    message: WorkshopMessage,
    replyTarget: WorkshopMessage?,
    onReply: () -> Unit
) {
    val agent = message.agent
    Surface(
        shape = RoundedCornerShape(14.dp),
        tonalElevation = if (message.isUser) 3.dp else 1.dp,
        modifier = Modifier.fillMaxWidth().clickable { onReply() }
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (agent != null) {
                    AgentAvatar(agent, 28)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    when {
                        message.isUser -> "آرام"
                        agent != null -> "${agent.displayName} @${agent.handle}"
                        else -> "النظام"
                    },
                    fontWeight = FontWeight.SemiBold, fontSize = 13.sp
                )
                if (message.round > 0) {
                    Spacer(Modifier.width(6.dp))
                    Text("جولة ${message.round}", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            replyTarget?.let { target ->
                Surface(shape = RoundedCornerShape(8.dp), tonalElevation = 2.dp) {
                    Text(
                        "↩ ${target.agent?.displayName ?: if (target.isUser) "آرام" else "النظام"}: ${target.text.take(120)}",
                        fontSize = 11.sp, modifier = Modifier.padding(6.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(message.text, fontSize = 14.sp)
            if (message.reactions.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    message.reactions.forEach { reaction ->
                        val who = com.matheus.app.ai.workshop.WorkshopAgents.byId(reaction.agentId)
                        FilterChip(
                            selected = false, onClick = {},
                            label = { Text("${reaction.emoji} @${who?.handle ?: reaction.agentId}") }
                        )
                    }
                }
            }
            Text("اضغط للرد على هذه الرسالة", fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
