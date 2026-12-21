package com.matheus.app.ai.workshop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The leader's work-plan image: a real PNG generated locally on the device
 * from the exact plan data that will be executed (goal, ordered steps,
 * owner per step by Arabic name, dependencies, risks, verification, start
 * status). Not a decorative mock — [PlanImageModel] is derived from the
 * [WorkshopExecutionPlan] itself, the text fallback is the same content,
 * and the image is regenerated whenever the plan/status changes.
 */
data class PlanImageStep(
    val number: Int,
    val description: String,
    val ownerArabicName: String,
    val dependsOn: List<Int>,
    val risk: String,
    val verification: String,
    val executable: Boolean
)

data class PlanImageModel(
    val title: String,
    val leaderArabicName: String,
    val statusAr: String,
    val steps: List<PlanImageStep>,
    val createdAtMs: Long
) {
    /** Text fallback carrying exactly the image's content. */
    fun renderText(): String = buildString {
        appendLine("🗺️ خطة العمل — القائد: $leaderArabicName")
        appendLine("الهدف: $title")
        appendLine("الحالة: $statusAr")
        steps.forEach { step ->
            appendLine("${step.number}. ${step.description}")
            appendLine("   المسؤول: ${step.ownerArabicName}" +
                if (step.executable) "" else " (تحتاج تأكيد/توضيح)")
            if (step.dependsOn.isNotEmpty()) {
                appendLine("   يعتمد على الخطوة: ${step.dependsOn.joinToString("، ")}")
            }
            if (step.risk.isNotBlank()) appendLine("   المخاطر: ${step.risk}")
            if (step.verification.isNotBlank()) appendLine("   التحقق: ${step.verification}")
        }
    }.trimEnd()

    companion object {
        fun from(
            plan: WorkshopExecutionPlan,
            leader: AgentPersona?,
            statusAr: String,
            createdAtMs: Long = System.currentTimeMillis()
        ): PlanImageModel = PlanImageModel(
            title = plan.title,
            leaderArabicName = leader?.arabicName?.ifBlank { leader.displayName }
                ?: "القائد",
            statusAr = statusAr,
            steps = plan.steps.mapIndexed { index, step ->
                PlanImageStep(
                    number = index + 1,
                    description = step.description,
                    ownerArabicName = step.owner?.arabicName
                        ?.ifBlank { step.owner!!.displayName } ?: "غير مُسند",
                    dependsOn = step.dependsOn.map { it + 1 },
                    risk = step.risk,
                    verification = step.verification,
                    executable = step.executable
                )
            },
            createdAtMs = createdAtMs
        )
    }
}

/** Renders [PlanImageModel] to a PNG file under filesDir/matheux/plans. */
object PlanImageRenderer {
    private const val WIDTH = 1080
    private const val MARGIN = 56f
    private const val BG = 0xFF07120E.toInt()
    private const val PANEL = 0xFF10201A.toInt()
    private const val GOLD = 0xFFC9A44C.toInt()
    private const val SILVER = 0xFFF2EFE6.toInt()
    private const val MUTED = 0xFF9DB4A8.toInt()
    private const val ACCENT = 0xFF1DBE8B.toInt()
    private const val WARN = 0xFFFFD08A.toInt()

    private fun paint(size: Float, color: Int, bold: Boolean = false) = Paint(
        Paint.ANTI_ALIAS_FLAG
    ).apply {
        textSize = size
        this.color = color
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        textAlign = Paint.Align.RIGHT
    }

    /** Word-wrap by measured width (Arabic shaping handled by Canvas). */
    private fun wrap(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (text.isBlank()) return emptyList()
        val lines = mutableListOf<String>()
        var current = ""
        for (word in text.split(Regex("\\s+"))) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth || current.isEmpty()) {
                current = candidate
            } else {
                lines += current
                current = word
            }
        }
        if (current.isNotEmpty()) lines += current
        return lines
    }

    private data class Line(val text: String, val paint: Paint, val gapAfter: Float)

    private fun layout(model: PlanImageModel): List<Line> {
        val contentWidth = WIDTH - MARGIN * 2 - 36f
        val titlePaint = paint(46f, GOLD, bold = true)
        val headPaint = paint(34f, SILVER, bold = true)
        val bodyPaint = paint(32f, SILVER)
        val smallPaint = paint(27f, MUTED)
        val accentPaint = paint(30f, ACCENT, bold = true)
        val warnPaint = paint(27f, WARN)
        val lines = mutableListOf<Line>()
        fun add(text: String, p: Paint, gap: Float = 10f) {
            wrap(text, p, contentWidth).forEach { lines += Line(it, p, gap) }
        }
        add("🗺️ خطة العمل", titlePaint, 6f)
        add("القائد: ${model.leaderArabicName}", accentPaint, 14f)
        add("الهدف: ${model.title}", headPaint, 10f)
        add("الحالة: ${model.statusAr}", accentPaint, 20f)
        model.steps.forEach { step ->
            add("${step.number}. ${step.description}", headPaint, 6f)
            add("المسؤول: ${step.ownerArabicName}" +
                if (step.executable) "" else " — تحتاج تأكيد/توضيح",
                if (step.executable) bodyPaint else warnPaint, 4f)
            if (step.dependsOn.isNotEmpty()) {
                add("يعتمد على الخطوة: ${step.dependsOn.joinToString("، ")}", smallPaint, 4f)
            }
            if (step.risk.isNotBlank()) add("المخاطر: ${step.risk}", smallPaint, 4f)
            if (step.verification.isNotBlank()) {
                add("التحقق: ${step.verification}", smallPaint, 4f)
            }
            lines += Line("", bodyPaint, 16f)
        }
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            .format(Date(model.createdAtMs))
        add("Matheux • $stamp", smallPaint, 0f)
        return lines
    }

    fun renderBitmap(model: PlanImageModel): Bitmap {
        val lines = layout(model)
        val height = (MARGIN * 2 + lines.sumOf {
            (it.paint.textSize * 1.35f + it.gapAfter).toDouble()
        }).toInt().coerceIn(480, 6000)
        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BG)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = GOLD; style = Paint.Style.STROKE; strokeWidth = 4f
        }
        val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PANEL }
        val rect = RectF(18f, 18f, WIDTH - 18f, height - 18f)
        canvas.drawRoundRect(rect, 36f, 36f, panelPaint)
        canvas.drawRoundRect(rect, 36f, 36f, border)
        var y = MARGIN
        for (line in lines) {
            y += line.paint.textSize
            if (line.text.isNotEmpty()) {
                canvas.drawText(line.text, WIDTH - MARGIN, y, line.paint)
            }
            y += line.paint.textSize * 0.35f + line.gapAfter
        }
        return bitmap
    }

    /**
     * Generate (or regenerate) the plan PNG. A fresh file per call so a
     * changed plan/status never shows a stale image.
     */
    fun savePng(context: Context, model: PlanImageModel): File {
        val dir = File(context.filesDir, "matheux/plans").apply { mkdirs() }
        val file = File(dir, "plan-${model.createdAtMs}-${model.steps.size}.png")
        val bitmap = renderBitmap(model)
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return file
    }
}
