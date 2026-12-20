package com.matheus.app.ui

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ai.workshop.AgentPersona
import com.matheus.app.ai.workshop.SpeechText
import com.matheus.app.ai.workshop.VoiceProfiles
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

/**
 * Batch 14 item 1 — real Telegram-style voice notes.
 *
 * Root cause fixed: a "voice note" used to be duplicated TEXT with a
 * fake waveform, spoken by TTS on tap, transcript rendered above the
 * player; Aram's own mic input was speech-recognized into a text
 * bubble and never recorded. Now:
 *  - Agent voice notes are synthesized ONCE to a real audio file
 *    (device TTS `synthesizeToFile`, per-agent pitch+rate, gender
 *    aware) and played with MediaPlayer. No transcript is rendered.
 *  - Aram's voice is recorded to a real .m4a file (MediaRecorder)
 *    with real amplitude peaks; recognition, when available, is a
 *    hidden transcript for the agents only — never a text bubble.
 * Honest limit: device TTS voice with per-agent pitch/rate, not
 * different recorded human voices.
 */
object VoiceNoteStore {
    fun dir(context: Context): File =
        File(context.filesDir, "voice-notes").apply { mkdirs() }

    fun agentFile(context: Context, messageId: String): File =
        File(dir(context), "agent-$messageId.wav")

    fun userFile(context: Context, messageId: String): File =
        File(dir(context), "user-$messageId.m4a")

    data class Synthesized(val file: File, val durationSec: Int, val peaks: List<Int>)

    /**
     * Synthesize [text] in [agent]'s voice to a real file. Blocking —
     * call from IO. Returns null on any TTS failure (caller keeps the
     * hidden transcript and the player falls back to live TTS).
     */
    fun synthesizeAgentVoice(
        context: Context,
        agent: AgentPersona,
        text: String,
        messageId: String
    ): Synthesized? {
        val spoken = SpeechText.cleanForSpeech(text)
        if (spoken.isBlank()) return null
        val out = agentFile(context, messageId)
        if (out.exists() && out.length() > 1_000) {
            val info = WavInfo.read(out)
            return Synthesized(out, info?.durationSec ?: estimateSec(spoken),
                info?.peaks ?: emptyList())
        }
        val profile = VoiceProfiles.forAgent(agent)
        val latch = CountDownLatch(1)
        var ok = false
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status != TextToSpeech.SUCCESS) { latch.countDown(); return@TextToSpeech }
            val engine = tts ?: return@TextToSpeech
            runCatching {
                val ar = Locale("ar")
                if (engine.isLanguageAvailable(ar) >= TextToSpeech.LANG_AVAILABLE) {
                    engine.language = ar
                }
                // Prefer a voice matching the agent's gender when the
                // device exposes voice metadata; pitch/rate always apply.
                runCatching {
                    val wantFemale = agent.isFemale
                    engine.voices?.firstOrNull { voice ->
                        val n = voice.name.lowercase(Locale.ROOT)
                        if (wantFemale) "female" in n || "-f" in n || "woman" in n
                        else "male" in n && "female" !in n
                    }?.let { engine.voice = it }
                }
                engine.setPitch(profile.pitch)
                engine.setSpeechRate(profile.rate)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { ok = true; latch.countDown() }
                    @Deprecated("deprecated")
                    override fun onError(id: String?) { latch.countDown() }
                    override fun onError(id: String?, code: Int) { latch.countDown() }
                })
                val rc = engine.synthesizeToFile(spoken, null, out, "vn-$messageId")
                if (rc != TextToSpeech.SUCCESS) latch.countDown()
            }.onFailure { latch.countDown() }
        }
        val finished = runCatching { latch.await(30, TimeUnit.SECONDS) }
            .getOrDefault(false)
        runCatching { tts?.shutdown() }
        if (!finished || !ok || !out.exists() || out.length() < 1_000) {
            runCatching { out.delete() }
            return null
        }
        val info = WavInfo.read(out)
        return Synthesized(
            out,
            info?.durationSec?.takeIf { it > 0 } ?: estimateSec(spoken),
            info?.peaks ?: emptyList()
        )
    }

    fun estimateSec(text: String): Int =
        (text.split(Regex("""\s+""")).size / 2.4).toInt().coerceIn(1, 120)
}

/** Minimal WAV (PCM16) reader: real duration + real waveform peaks. */
object WavInfo {
    data class Info(val durationSec: Int, val peaks: List<Int>)

    fun read(file: File, bars: Int = 28): Info? = runCatching {
        val bytes = file.readBytes()
        if (bytes.size < 44) return null
        fun le16(off: Int) = (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8)
        fun le32(off: Int) = (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8) or
            ((bytes[off + 2].toInt() and 0xFF) shl 16) or
            ((bytes[off + 3].toInt() and 0xFF) shl 24)
        var channels = 1
        var sampleRate = 16_000
        var bits = 16
        var dataOff = -1
        var dataLen = 0
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = le32(pos + 4)
            when (id) {
                "fmt " -> {
                    channels = le16(pos + 10).coerceAtLeast(1)
                    sampleRate = le32(pos + 12).coerceAtLeast(1)
                    bits = le16(pos + 22)
                }
                "data" -> { dataOff = pos + 8; dataLen = size; break }
            }
            pos += 8 + size + (size % 2)
        }
        if (dataOff < 0 || bits != 16) return null
        val frames = (dataLen / (2 * channels)).coerceAtLeast(1)
        val duration = (frames.toDouble() / sampleRate).toInt().coerceAtLeast(1)
        val perBar = (frames / bars).coerceAtLeast(1)
        val peaks = (0 until bars).map { bar ->
            var peak = 0
            var f = bar * perBar
            val end = minOf(frames, (bar + 1) * perBar)
            while (f < end) {
                val off = dataOff + f * 2 * channels
                if (off + 1 >= bytes.size) break
                val sample = ((bytes[off].toInt() and 0xFF) or
                    (bytes[off + 1].toInt() shl 8))
                val amp = kotlin.math.abs(sample)
                if (amp > peak) peak = amp
                f += maxOf(1, perBar / 64)
            }
            (peak * 100 / 32768).coerceIn(4, 100)
        }
        Info(duration, peaks)
    }.getOrNull()
}

/** Records Aram's voice to a real file with real amplitude peaks. */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAtMs: Long = 0L
    val peaks = mutableListOf<Int>()

    val isRecording: Boolean get() = recorder != null

    fun start(messageId: String): Boolean {
        if (recorder != null) return false
        val out = VoiceNoteStore.userFile(context, messageId)
        val rec = if (Build.VERSION.SDK_INT >= 31) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION") MediaRecorder()
        }
        return runCatching {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioSamplingRate(44_100)
            rec.setAudioEncodingBitRate(96_000)
            rec.setOutputFile(out.absolutePath)
            rec.prepare()
            rec.start()
            recorder = rec
            file = out
            peaks.clear()
            startedAtMs = System.currentTimeMillis()
            true
        }.getOrElse {
            runCatching { rec.release() }
            false
        }
    }

    /** Sample current amplitude (call ~every 120 ms while recording). */
    fun samplePeak() {
        val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
        peaks += (amp * 100 / 32767).coerceIn(4, 100)
    }

    data class Result(val file: File, val durationSec: Int, val peaks: List<Int>)

    fun stop(): Result? {
        val rec = recorder ?: return null
        val out = file
        recorder = null
        file = null
        val duration = ((System.currentTimeMillis() - startedAtMs) / 1000)
            .toInt().coerceAtLeast(1)
        val ok = runCatching { rec.stop() }.isSuccess
        runCatching { rec.release() }
        if (!ok || out == null || !out.exists() || out.length() < 500) {
            out?.let { runCatching { it.delete() } }
            return null
        }
        return Result(out, duration, downsample(peaks, 28))
    }

    fun cancel() {
        val rec = recorder ?: return
        recorder = null
        runCatching { rec.stop() }
        runCatching { rec.release() }
        file?.let { runCatching { it.delete() } }
        file = null
    }

    companion object {
        fun downsample(peaks: List<Int>, bars: Int): List<Int> {
            if (peaks.isEmpty()) return List(bars) { 30 }
            if (peaks.size <= bars) return peaks
            val per = peaks.size.toDouble() / bars
            return (0 until bars).map { i ->
                val from = (i * per).toInt()
                val to = minOf(peaks.size, ((i + 1) * per).toInt().coerceAtLeast(from + 1))
                peaks.subList(from, to).maxOrNull() ?: 30
            }
        }
    }
}

/**
 * Telegram-style voice-note player: round play/pause, real waveform
 * bars with progress fill, elapsed/total time. No transcript text.
 * Falls back to live TTS (old messages without an audio file).
 */
@Composable
fun VoiceNotePlayer(
    audioPath: String?,
    durationSec: Int,
    peaks: List<Int>,
    accent: Color,
    fallbackText: String? = null,
    fallbackAgent: AgentPersona? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var playing by remember(audioPath) { mutableStateOf(false) }
    var progress by remember(audioPath) { mutableStateOf(0f) }
    var elapsedSec by remember(audioPath) { mutableStateOf(0) }
    val player = remember(audioPath) { MediaPlayer() }
    val speaker = remember { AgentSpeaker(context) }
    val file = remember(audioPath) {
        audioPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0 }
    }
    DisposableEffect(audioPath) {
        onDispose {
            runCatching { player.release() }
            speaker.shutdown()
        }
    }
    LaunchedEffect(playing) {
        while (playing && file != null) {
            runCatching {
                val dur = player.duration.coerceAtLeast(1)
                progress = player.currentPosition.toFloat() / dur
                elapsedSec = player.currentPosition / 1000
                if (!player.isPlaying) { playing = false; progress = 0f; elapsedSec = 0 }
            }
            delay(120)
        }
    }
    val bars = remember(peaks) {
        if (peaks.size >= 8) peaks.take(32)
        else List(28) { i -> 25 + ((i * 37) % 55) }
    }
    Row(
        modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(accent)
                .clickable {
                    if (file != null) {
                        runCatching {
                            if (playing) {
                                player.pause(); playing = false
                            } else {
                                if (progress == 0f) {
                                    player.reset()
                                    player.setDataSource(file.absolutePath)
                                    player.prepare()
                                    player.setOnCompletionListener {
                                        playing = false; progress = 0f; elapsedSec = 0
                                    }
                                }
                                player.start(); playing = true
                            }
                        }
                    } else if (fallbackText != null) {
                        // Legacy voice note (no file): speak it live in
                        // the agent's own pitch/rate; text stays hidden.
                        val profile = fallbackAgent?.let { VoiceProfiles.forAgent(it) }
                        speaker.speak(
                            SpeechText.cleanForSpeech(fallbackText),
                            profile?.pitch ?: 1.0f,
                            profile?.rate ?: 1.0f
                        )
                        playing = !playing
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Text(if (playing) "⏸" else "▶", color = Color.White, fontSize = 18.sp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(
                Modifier.fillMaxWidth().height(30.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                bars.forEachIndexed { index, peak ->
                    val filled = progress > 0f &&
                        index.toFloat() / bars.size <= progress
                    Box(
                        Modifier.width(3.dp)
                            .height((6 + peak * 24 / 100).dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (filled) accent else accent.copy(alpha = 0.35f))
                    )
                }
            }
            Row {
                Text(
                    if (playing || elapsedSec > 0) formatDuration(elapsedSec)
                    else formatDuration(durationSec),
                    color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold
                )
                if (file != null) {
                    Text(
                        "  •  ${file.name.substringAfterLast('.', "").uppercase()}",
                        color = accent.copy(alpha = 0.7f), fontSize = 10.sp
                    )
                }
            }
        }
    }
}

fun formatDuration(totalSec: Int): String {
    val s = totalSec.coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/**
 * Hidden transcription of Aram's voice note so agents understand it,
 * while the chat shows only the audio file (batch 14 item 1). Uses
 * his own saved Groq/OpenAI key (Whisper) when present; returns null
 * otherwise — the voice bubble is still sent, honestly untranscribed.
 */
object VoiceTranscriber {
    fun transcribe(file: File, groqKey: String?, openAiKey: String?): String? {
        val attempts = listOfNotNull(
            groqKey?.takeIf { it.isNotBlank() }?.let {
                Triple("https://api.groq.com/openai/v1/audio/transcriptions", it, "whisper-large-v3-turbo")
            },
            openAiKey?.takeIf { it.isNotBlank() }?.let {
                Triple("https://api.openai.com/v1/audio/transcriptions", it, "whisper-1")
            }
        )
        for ((url, key, model) in attempts) {
            val text = runCatching { multipart(url, key, model, file) }.getOrNull()
            if (!text.isNullOrBlank()) return text.trim()
        }
        return null
    }

    private fun multipart(url: String, key: String, model: String, file: File): String? {
        val boundary = "matheus-" + System.currentTimeMillis()
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        conn.outputStream.use { out ->
            fun part(name: String, value: String) {
                out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
            }
            part("model", model)
            part("language", "ar")
            out.write(
                ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; " +
                    "filename=\"${file.name}\"\r\nContent-Type: audio/mp4\r\n\r\n").toByteArray()
            )
            file.inputStream().use { it.copyTo(out) }
            out.write("\r\n--$boundary--\r\n".toByteArray())
        }
        if (conn.responseCode !in 200..299) return null
        val body = conn.inputStream.bufferedReader().readText()
        return org.json.JSONObject(body).optString("text").takeIf { it.isNotBlank() }
    }
}
