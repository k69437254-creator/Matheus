package com.matheus.app.ai.workshop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.DefaultAiHttpTransport
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * توليد صور حقيقي (دفعة 15، بند 8):
 * 1) إن وُجد مفتاح محفوظ لمزوّد صور (OpenAI images / xAI images / Gemini
 *    image generation) يُستدعى API الرسمي بالمفتاح نفسه ويُحفظ الناتج ملفاً.
 * 2) وإلا تُرسم لوحة محلية حقيقية على الجهاز من وصف الطلب (Canvas) وتُسمّى
 *    بصدق أنها رسم محلي، لا ادعاء توليد ذكاء اصطناعي.
 * الناتج دائماً ملف PNG حقيقي يُرسل في المحادثة عبر imagePath القائم.
 */
object ImageGen {
    data class Result(val file: File, val sourceAr: String, val aiGenerated: Boolean)

    fun generate(context: Context, prompt: String): Result {
        val clean = prompt.trim().ifBlank { "لوحة فنية" }.take(900)
        val vault = runCatching { ApiKeyVault(context) }.getOrNull()
        if (vault != null) {
            for (attempt in listOf(::tryOpenAi, ::tryXai, ::tryGemini)) {
                val r = runCatching { attempt(context, vault, clean) }.getOrNull()
                if (r != null) return r
            }
        }
        return Result(renderLocalArt(context, clean), "رسم محلي على الجهاز (لا مفتاح مزوّد صور متاح/ناجح)", false)
    }

    private fun saveBytes(context: Context, bytes: ByteArray, sourceAr: String): Result? {
        if (bytes.size < 1024) return null
        val dir = File(context.filesDir, "matheux/images").apply { mkdirs() }
        val f = File(dir, "img-${System.currentTimeMillis()}.png")
        f.writeBytes(bytes)
        return Result(f, sourceAr, true)
    }

    private fun firstKey(vault: ApiKeyVault, provider: AiProvider): String? =
        vault.ids(provider).firstNotNullOfOrNull { vault.get(provider, it)?.takeIf { k -> k.isNotBlank() } }

    private fun tryOpenAi(context: Context, vault: ApiKeyVault, prompt: String): Result? {
        val key = firstKey(vault, AiProvider.OPENAI) ?: return null
        val body = JSONObject().put("model", "gpt-image-1").put("prompt", prompt)
            .put("size", "1024x1024").put("n", 1).toString()
        val resp = DefaultAiHttpTransport.execute("POST", "https://api.openai.com/v1/images/generations",
            mapOf("Authorization" to "Bearer $key"), body)
        if (resp.code !in 200..299) return null
        val b64 = JSONObject(resp.body).optJSONArray("data")?.optJSONObject(0)?.optString("b64_json").orEmpty()
        if (b64.isBlank()) return null
        return saveBytes(context, Base64.getDecoder().decode(b64), "صورة مولّدة عبر OpenAI (gpt-image-1) بمفتاحك")
    }

    private fun tryXai(context: Context, vault: ApiKeyVault, prompt: String): Result? {
        val key = firstKey(vault, AiProvider.XAI) ?: return null
        val body = JSONObject().put("model", "grok-2-image-1212").put("prompt", prompt)
            .put("response_format", "b64_json").put("n", 1).toString()
        val resp = DefaultAiHttpTransport.execute("POST", "https://api.x.ai/v1/images/generations",
            mapOf("Authorization" to "Bearer $key"), body)
        if (resp.code !in 200..299) return null
        val b64 = JSONObject(resp.body).optJSONArray("data")?.optJSONObject(0)?.optString("b64_json").orEmpty()
        if (b64.isBlank()) return null
        return saveBytes(context, Base64.getDecoder().decode(b64), "صورة مولّدة عبر xAI Grok بمفتاحك")
    }

    private fun tryGemini(context: Context, vault: ApiKeyVault, prompt: String): Result? {
        val key = firstKey(vault, AiProvider.GEMINI) ?: return null
        for (model in listOf("gemini-2.5-flash-image", "gemini-2.0-flash-preview-image-generation")) {
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("parts",
                    JSONArray().put(JSONObject().put("text", prompt)))))
                .put("generationConfig", JSONObject().put("responseModalities",
                    JSONArray().put("TEXT").put("IMAGE")))
                .toString()
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$key"
            val resp = DefaultAiHttpTransport.execute("POST", url, emptyMap(), body)
            if (resp.code !in 200..299) continue
            val parts = JSONObject(resp.body).optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts") ?: continue
            for (i in 0 until parts.length()) {
                val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                val data = inline.optString("data")
                if (data.isNotBlank()) {
                    return saveBytes(context, Base64.getDecoder().decode(data),
                        "صورة مولّدة عبر Google Gemini ($model) بمفتاحك")
                }
            }
        }
        return null
    }

    /** لوحة محلية حقيقية: تدرّج ليلي + جبال/قمر/نجوم/غربان من بذرة الوصف + نص الوصف. */
    fun renderLocalArt(context: Context, prompt: String): File {
        val w = 1080; val h = 1080
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val seed = abs(prompt.hashCode()).toLong()
        val rnd = Random(seed)
        val hueShift = (seed % 60).toInt()
        val sky = Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
                intArrayOf(Color.rgb(7 + hueShift / 3, 18, 14), Color.rgb(11, 47, 36), Color.rgb(6, 12, 10)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), sky)
        val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 242, 239, 230) }
        repeat(160) {
            star.alpha = 60 + rnd.nextInt(180)
            c.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * h * 0.62f, 1f + rnd.nextFloat() * 2.4f, star)
        }
        // قمر ذهبي بهالة
        val moonX = w * (0.22f + rnd.nextFloat() * 0.56f); val moonY = h * (0.16f + rnd.nextFloat() * 0.14f)
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(46, 201, 164, 76) }
        c.drawCircle(moonX, moonY, 150f, halo); c.drawCircle(moonX, moonY, 105f, halo)
        val moon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(232, 205, 140) }
        c.drawCircle(moonX, moonY, 72f, moon)
        val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(11, 38, 29) }
        c.drawCircle(moonX + 34f, moonY - 14f, 62f, shade)
        // طبقات جبال
        for (layer in 0..2) {
            val baseY = h * (0.58f + layer * 0.13f)
            val p = Path().apply {
                moveTo(0f, h.toFloat()); lineTo(0f, baseY)
                var x = 0f
                while (x < w) {
                    val peak = baseY - (40f + rnd.nextFloat() * (150f - layer * 30f))
                    lineTo(x + 70f + rnd.nextFloat() * 90f, peak)
                    x += 140f + rnd.nextFloat() * 120f
                    lineTo(minOf(x, w.toFloat()), baseY + rnd.nextFloat() * 30f)
                }
                lineTo(w.toFloat(), h.toFloat()); close()
            }
            val mp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = when (layer) { 0 -> Color.rgb(16, 48, 38); 1 -> Color.rgb(11, 36, 28); else -> Color.rgb(7, 24, 18) }
            }
            c.drawPath(p, mp)
        }
        // غربان (قوسان)
        val crow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(5, 8, 7); style = Paint.Style.STROKE; strokeWidth = 5f; strokeCap = Paint.Cap.ROUND
        }
        repeat(9) {
            val cx = 80f + rnd.nextFloat() * (w - 160f); val cy = 120f + rnd.nextFloat() * 340f
            val s = 16f + rnd.nextFloat() * 22f; val flap = sin(rnd.nextFloat() * 6.28f) * 8f
            val p = Path().apply {
                moveTo(cx - s, cy + flap); quadTo(cx - s / 2, cy - s * 0.55f, cx, cy)
                quadTo(cx + s / 2, cy - s * 0.55f, cx + s, cy + flap)
            }
            c.drawPath(p, crow)
        }
        // إطار ذهبي + نص الوصف أسفل
        val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(201, 164, 76); style = Paint.Style.STROKE; strokeWidth = 4f
        }
        c.drawRoundRect(24f, 24f, w - 24f, h - 24f, 36f, 36f, frame)
        val band = Paint().apply { color = Color.argb(190, 7, 18, 14) }
        c.drawRoundRect(48f, h - 190f, w - 48f, h - 48f, 28f, 28f, band)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(242, 239, 230); textSize = 40f; textAlign = Paint.Align.CENTER
        }
        val lines = wrapText(prompt, tp, w - 160f).take(3)
        lines.forEachIndexed { i, line -> c.drawText(line, w / 2f, h - 128f + i * 48f, tp) }
        val dir = File(context.filesDir, "matheux/images").apply { mkdirs() }
        val f = File(dir, "art-${System.currentTimeMillis()}.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        val lines = mutableListOf<String>(); var cur = ""
        for (word in words) {
            val next = if (cur.isEmpty()) word else "$cur $word"
            if (paint.measureText(next) <= maxWidth || cur.isEmpty()) cur = next
            else { lines += cur; cur = word }
        }
        if (cur.isNotEmpty()) lines += cur
        return lines.ifEmpty { listOf(text) }
    }
}
