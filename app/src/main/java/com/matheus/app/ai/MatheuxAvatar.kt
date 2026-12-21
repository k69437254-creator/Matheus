package com.matheus.app.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.matheus.app.ai.workshop.AgentGender
import com.matheus.app.ai.workshop.AgentPersona

/** Raven avatar supplied by Aram, stored as a compact Base64 asset so it survives text-only snapshot pushes. */
object MatheuxAvatar {
    @Volatile private var cached: Bitmap? = null

    fun bitmap(context: Context): Bitmap? {
        cached?.let { return it }
        return runCatching {
            val encoded = context.assets.open("matheux_avatar.jpg.b64")
                .bufferedReader().use { it.readText() }.replace("\\s".toRegex(), "")
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { cached = it }
        }.getOrNull()
    }
}

/**
 * Luxurious programmatic portrait for a workshop agent (no external images):
 * gradient backdrop with halo ring and sparkles, shoulders/outfit with a
 * gold accent, neck and face, gender-clear hair (long flowing hair, earrings
 * and softer features for Rose/Ishtar; strong jaw, facial hair options for
 * the men), plus each agent's accessory (crown, glasses, headset…). Driven
 * entirely by [com.matheus.app.ai.workshop.AvatarSpec], so every agent looks
 * distinct in Matheux's dark-and-gold style.
 */
@Composable
fun LuxuryAgentAvatar(agent: AgentPersona, sizeDp: Int = 40, modifier: Modifier = Modifier) {
    val spec = agent.avatar
    val shape = when (spec.shape) {
        "rounded", "shield" -> RoundedCornerShape(percent = 30)
        "diamond" -> RoundedCornerShape(percent = 18)
        "hexagon" -> RoundedCornerShape(percent = 22)
        else -> CircleShape
    }
    Box(
        modifier.size(sizeDp.dp).clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Color(spec.colorStartArgb), Color(spec.colorEndArgb))
                )
            )
            .border(1.dp, Color(spec.accentArgb).copy(alpha = 0.75f), shape)
    ) {
        Canvas(Modifier.size(sizeDp.dp)) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val skin = Color(spec.skinToneArgb)
            val hair = Color(spec.hairColorArgb)
            val outfit = Color(spec.outfitArgb)
            val accent = Color(spec.accentArgb)
            val female = agent.gender == AgentGender.FEMALE

            // Halo ring + deterministic sparkles (luxury backdrop).
            drawCircle(
                accent.copy(alpha = 0.35f), radius = w * 0.36f,
                center = Offset(cx, h * 0.44f), style = Stroke(w * 0.02f)
            )
            for (i in 0 until 5) {
                val sx = w * (0.14f + 0.18f * ((spec.seed * (i + 3)) % 5))
                val sy = h * (0.10f + 0.13f * ((spec.seed + i * 2) % 4))
                drawCircle(Color.White.copy(alpha = 0.55f), w * 0.016f, Offset(sx, sy))
            }

            // Long hair behind shoulders (female agents).
            if (spec.hairStyle == "long") {
                drawRoundRect(
                    hair, topLeft = Offset(cx - w * 0.27f, h * 0.16f),
                    size = Size(w * 0.54f, h * 0.72f),
                    cornerRadius = CornerRadius(w * 0.27f, w * 0.27f)
                )
            }

            // Shoulders / outfit with accent collar.
            val shoulders = Path().apply {
                moveTo(cx - w * 0.40f, h)
                quadraticBezierTo(cx - w * 0.38f, h * 0.70f, cx - w * 0.16f, h * 0.66f)
                lineTo(cx + w * 0.16f, h * 0.66f)
                quadraticBezierTo(cx + w * 0.38f, h * 0.70f, cx + w * 0.40f, h)
                close()
            }
            drawPath(shoulders, outfit)
            val collar = Path().apply {
                moveTo(cx - w * 0.13f, h * 0.67f)
                lineTo(cx, h * 0.86f)
                lineTo(cx + w * 0.13f, h * 0.67f)
                lineTo(cx + w * 0.07f, h * 0.66f)
                lineTo(cx, h * 0.78f)
                lineTo(cx - w * 0.07f, h * 0.66f)
                close()
            }
            drawPath(collar, accent.copy(alpha = 0.9f))

            // Neck + face (softer/narrower for female, stronger jaw for male).
            drawRoundRect(
                skin, topLeft = Offset(cx - w * 0.07f, h * 0.54f),
                size = Size(w * 0.14f, h * 0.16f),
                cornerRadius = CornerRadius(w * 0.05f, w * 0.05f)
            )
            val faceW = if (female) w * 0.40f else w * 0.44f
            val faceH = if (female) h * 0.48f else h * 0.50f
            drawOval(
                skin, topLeft = Offset(cx - faceW / 2f, h * 0.16f),
                size = Size(faceW, faceH)
            )
            if (!female) { // jaw shading
                drawOval(
                    skin.copy(alpha = 0.55f),
                    topLeft = Offset(cx - faceW * 0.36f, h * 0.50f),
                    size = Size(faceW * 0.72f, h * 0.16f)
                )
            }

            // Hair styles.
            when (spec.hairStyle) {
                "long" -> drawArc(
                    hair, startAngle = 180f, sweepAngle = 180f, useCenter = true,
                    topLeft = Offset(cx - faceW * 0.56f, h * 0.10f),
                    size = Size(faceW * 1.12f, h * 0.34f)
                )
                "bun" -> {
                    drawCircle(hair, w * 0.11f, Offset(cx, h * 0.13f))
                    drawArc(
                        hair, 180f, 180f, true,
                        Offset(cx - faceW * 0.54f, h * 0.12f), Size(faceW * 1.08f, h * 0.30f)
                    )
                }
                "spiky", "mohawk" -> {
                    val spikes = if (spec.hairStyle == "mohawk") 5 else 7
                    val spikePath = Path().apply {
                        moveTo(cx - faceW * 0.52f, h * 0.30f)
                        for (i in 0 until spikes) {
                            val x = cx - faceW * 0.52f + faceW * 1.04f * i / spikes
                            lineTo(x + faceW * 0.05f, h * (0.06f + 0.03f * (i % 2)))
                            lineTo(x + faceW * 1.04f / spikes, h * 0.28f)
                        }
                        close()
                    }
                    drawPath(spikePath, hair)
                }
                "curly" -> for (i in 0 until 6) {
                    drawCircle(
                        hair, w * 0.085f,
                        Offset(cx - faceW * 0.42f + faceW * 0.17f * i, h * (0.16f + 0.02f * (i % 2)))
                    )
                }
                "slicked" -> drawArc(
                    hair, 180f, 180f, true,
                    Offset(cx - faceW * 0.53f, h * 0.13f), Size(faceW * 1.06f, h * 0.26f)
                )
                else -> drawArc( // short / wavy
                    hair, 180f, 180f, true,
                    Offset(cx - faceW * 0.54f, h * 0.11f), Size(faceW * 1.08f, h * 0.32f)
                )
            }

            // Facial hair (beard) for the men who have it.
            if (spec.facialHair) {
                drawArc(
                    hair.copy(alpha = 0.92f), startAngle = 15f, sweepAngle = 150f,
                    useCenter = false,
                    topLeft = Offset(cx - faceW * 0.44f, h * 0.34f),
                    size = Size(faceW * 0.88f, h * 0.34f),
                    style = Stroke(w * 0.055f)
                )
            }

            // Eyes, brows, nose hint, lips (fuller + blush for female).
            val eyeY = h * 0.40f
            val eyeDx = faceW * 0.20f
            drawCircle(Color(0xFF1A120B), w * 0.028f, Offset(cx - eyeDx, eyeY))
            drawCircle(Color(0xFF1A120B), w * 0.028f, Offset(cx + eyeDx, eyeY))
            val brow = if (female) w * 0.012f else w * 0.02f
            drawLine(hair, Offset(cx - eyeDx - w * 0.05f, eyeY - h * 0.055f),
                Offset(cx - eyeDx + w * 0.05f, eyeY - h * 0.065f), brow)
            drawLine(hair, Offset(cx + eyeDx - w * 0.05f, eyeY - h * 0.065f),
                Offset(cx + eyeDx + w * 0.05f, eyeY - h * 0.055f), brow)
            if (female) {
                drawCircle(Color(0xFFFF8FA3).copy(alpha = 0.45f), w * 0.05f,
                    Offset(cx - faceW * 0.32f, h * 0.50f))
                drawCircle(Color(0xFFFF8FA3).copy(alpha = 0.45f), w * 0.05f,
                    Offset(cx + faceW * 0.32f, h * 0.50f))
            }
            drawArc(
                if (female) Color(0xFFC2435E) else Color(0xFF8A5A44),
                startAngle = 20f, sweepAngle = 140f, useCenter = false,
                topLeft = Offset(cx - w * 0.07f, h * 0.50f),
                size = Size(w * 0.14f, h * 0.10f),
                style = Stroke(if (female) w * 0.028f else w * 0.018f)
            )

            // Accessories.
            when (spec.accessory) {
                "glasses" -> {
                    drawCircle(Color(0xFF111111), w * 0.085f,
                        Offset(cx - eyeDx, eyeY), style = Stroke(w * 0.016f))
                    drawCircle(Color(0xFF111111), w * 0.085f,
                        Offset(cx + eyeDx, eyeY), style = Stroke(w * 0.016f))
                    drawLine(Color(0xFF111111), Offset(cx - eyeDx + w * 0.085f, eyeY),
                        Offset(cx + eyeDx - w * 0.085f, eyeY), w * 0.016f)
                }
                "earrings" -> {
                    drawCircle(accent, w * 0.03f, Offset(cx - faceW * 0.52f, h * 0.50f))
                    drawCircle(accent, w * 0.03f, Offset(cx + faceW * 0.52f, h * 0.50f))
                }
                "necklace" -> drawArc(
                    accent, 25f, 130f, false,
                    Offset(cx - w * 0.13f, h * 0.60f), Size(w * 0.26f, h * 0.20f),
                    style = Stroke(w * 0.02f)
                )
                "crown" -> {
                    val crown = Path().apply {
                        moveTo(cx - w * 0.16f, h * 0.14f)
                        lineTo(cx - w * 0.16f, h * 0.04f)
                        lineTo(cx - w * 0.07f, h * 0.11f)
                        lineTo(cx, h * 0.02f)
                        lineTo(cx + w * 0.07f, h * 0.11f)
                        lineTo(cx + w * 0.16f, h * 0.04f)
                        lineTo(cx + w * 0.16f, h * 0.14f)
                        close()
                    }
                    drawPath(crown, Color(0xFFF5C542))
                    drawCircle(Color(0xFFE11D48), w * 0.025f, Offset(cx, h * 0.10f))
                }
                "headset" -> {
                    drawArc(
                        Color(0xFF111111), 180f, 180f, false,
                        Offset(cx - faceW * 0.58f, h * 0.12f), Size(faceW * 1.16f, h * 0.44f),
                        style = Stroke(w * 0.03f)
                    )
                    drawRoundRect(
                        Color(0xFF111111),
                        topLeft = Offset(cx - faceW * 0.62f, h * 0.36f),
                        size = Size(w * 0.07f, h * 0.14f),
                        cornerRadius = CornerRadius(w * 0.03f, w * 0.03f)
                    )
                    drawRoundRect(
                        Color(0xFF111111),
                        topLeft = Offset(cx + faceW * 0.55f, h * 0.36f),
                        size = Size(w * 0.07f, h * 0.14f),
                        cornerRadius = CornerRadius(w * 0.03f, w * 0.03f)
                    )
                }
                "scarf" -> drawArc(
                    accent, 20f, 140f, false,
                    Offset(cx - w * 0.16f, h * 0.56f), Size(w * 0.32f, h * 0.22f),
                    style = Stroke(w * 0.045f)
                )
            }
        }
    }
}
