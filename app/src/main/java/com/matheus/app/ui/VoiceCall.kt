package com.matheus.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ai.workshop.AgentPersona

private val VcBg = Color(0xFF07120E)
private val VcPanel = Color(0xFF10201A)
private val VcGold = Color(0xFFC9A44C)
private val VcSilver = Color(0xFFF2EFE6)
private val VcMuted = Color(0xFF9DB4A8)
private val VcAccent = Color(0xFF1DBE8B)

/** Per-agent TTS pitch (same mapping as voice notes). */
fun agentVoicePitch(agent: AgentPersona?): Float = when {
    agent?.isFemale == true -> 1.25f
    agent?.id == "gemini" -> 0.85f
    else -> 0.95f + ((agent?.avatar?.seed ?: 0) % 5) * 0.05f
}

/**
 * Item 9: real voice conversation with one agent or the group.
 * Arabic speech recognition ([VoiceInputController]) → the agent's
 * real provider reply via [onTurn] → spoken back with [AgentSpeaker]
 * in that agent's pitch, with live transcript, interrupt (tap mic
 * while speaking stops TTS and listens), mute and end-call. Group
 * mode rotates the responder among ready agents. Honest limits: the
 * device TTS voice with per-agent pitch/rate, not recorded voices;
 * recognition needs the device speech service + mic permission.
 */
@Composable
fun VoiceCallOverlay(
    agents: List<AgentPersona>,
    onTurn: (text: String, agent: AgentPersona, onReply: (String) -> Unit) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var groupMode by remember { mutableStateOf(agents.size > 1) }
    var selectedId by remember { mutableStateOf(agents.firstOrNull()?.id) }
    var turnIndex by remember { mutableStateOf(0) }
    var listening by remember { mutableStateOf(false) }
    var speaking by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    var partial by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var transcript by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }

    val speaker = remember(context) { AgentSpeaker(context) }
    DisposableEffect(speaker) { onDispose { speaker.shutdown() } }

    fun currentAgent(): AgentPersona? = if (groupMode && agents.isNotEmpty()) {
        agents[turnIndex % agents.size]
    } else {
        agents.firstOrNull { it.id == selectedId } ?: agents.firstOrNull()
    }

    val voiceInput = remember(context) {
        VoiceInputController(
            context = context,
            onPartial = { partial = it },
            onFinal = { text ->
                partial = ""
                val agent = currentAgent()
                if (text.isNotBlank() && agent != null) {
                    transcript = transcript + ("آرام" to text)
                    if (groupMode) turnIndex++
                    onTurn(text, agent) { reply ->
                        val clean = reply.trim()
                        if (clean.isNotBlank()) {
                            transcript = transcript + (agent.arabicName to clean)
                            if (!muted) {
                                speaking = true
                                speaker.speak(clean, agentVoicePitch(agent), 1.0f)
                            }
                        }
                    }
                }
            },
            onError = { error = it },
            onListeningChanged = { listening = it }
        )
    }
    DisposableEffect(voiceInput) { onDispose { voiceInput.destroy() } }

    val audioPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) voiceInput.start()
        else error = "إذن الميكروفون مرفوض؛ فعّله من إعدادات النظام للتحدث صوتياً."
    }

    fun toggleMic() {
        error = ""
        if (listening) {
            voiceInput.stop()
            return
        }
        // Interrupt: stop the agent speaking and listen to Aram now.
        if (speaking) {
            speaker.stop()
            speaking = false
        }
        if (!voiceInput.isAvailable()) {
            error = "خدمة التعرف على الصوت غير متاحة على هذا الجهاز؛ " +
                "فعّل خدمة صوت Google من إعدادات النظام أو اكتب نصياً."
            return
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            voiceInput.start()
        } else {
            audioPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Surface(color = VcBg, modifier = modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "🎙️ مكالمة صوتية", color = VcGold, fontSize = 18.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)
                )
                Text(
                    if (groupMode) "الجماعة" else "وكيل واحد",
                    color = VcAccent, fontSize = 12.sp,
                    modifier = Modifier
                        .border(1.dp, VcGold, RoundedCornerShape(50))
                        .clickable { groupMode = !groupMode }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                when {
                    agents.isEmpty() ->
                        "لا وكيل جاهزاً بمفتاح محفوظ؛ أضف مفتاحاً من الإعدادات أولاً."
                    listening -> "أستمع إليك الآن… تحدث بالعربية"
                    speaking -> "الوكيل يتحدث… اضغط الميكروفون للمقاطعة"
                    else -> "اضغط الميكروفون وتحدث؛ سيرد الوكيل صوتياً بنبرته"
                },
                color = VcMuted, fontSize = 12.5.sp
            )
            if (!groupMode && agents.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    agents.take(6).forEach { agent ->
                        Text(
                            agent.arabicName,
                            color = if (agent.id == selectedId) VcBg else VcSilver,
                            fontSize = 11.5.sp,
                            modifier = Modifier
                                .background(
                                    if (agent.id == selectedId) VcGold else VcPanel,
                                    RoundedCornerShape(50)
                                )
                                .clickable { selectedId = agent.id }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
            if (partial.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("…$partial", color = VcAccent, fontSize = 13.sp)
            }
            if (error.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(error, color = Color(0xFFFFB3B3), fontSize = 12.sp)
            }
            Spacer(Modifier.height(10.dp))
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(transcript) { (who, text) ->
                    Surface(
                        color = VcPanel, shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text(who, color = VcGold, fontSize = 11.sp,
                                fontWeight = FontWeight.Bold)
                            Text(text, color = VcSilver, fontSize = 13.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CallButton(if (muted) "🔇" else "🔊", if (muted) "إلغاء الكتم" else "كتم") {
                    muted = !muted
                    if (muted) { speaker.stop(); speaking = false }
                }
                Box(
                    Modifier.size(72.dp)
                        .background(
                            if (listening) Color(0xFF7A1F1F) else VcAccent,
                            CircleShape
                        )
                        .clickable { toggleMic() },
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (listening) "⏹" else "🎙️", fontSize = 28.sp)
                }
                CallButton("📴", "إنهاء") {
                    voiceInput.stop()
                    speaker.stop()
                    onClose()
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "الصوت: محرك نطق الجهاز بنبرة مميزة لكل وكيل، " +
                    "والاستماع عربي بخدمة تعرف الجهاز.",
                color = VcMuted, fontSize = 10.5.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}

@Composable
private fun CallButton(icon: String, label: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(52.dp)
                .background(VcPanel, CircleShape)
                .border(1.dp, VcGold, CircleShape)
                .clickable { onClick() },
            contentAlignment = Alignment.Center
        ) { Text(icon, fontSize = 20.sp) }
        Text(label, color = VcMuted, fontSize = 10.5.sp)
    }
}
