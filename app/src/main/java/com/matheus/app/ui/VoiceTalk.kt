package com.matheus.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Real voice talk for Matheux (item 6): on-device/system
 * [SpeechRecognizer] with Arabic first and an English retry when the
 * Arabic language pack is missing, partial results streamed into the
 * input field, and a clear Arabic error for every failure mode
 * (no service, no permission, no speech, network recognizer down).
 *
 * All recognizer calls happen on the main thread as Android requires.
 */
class VoiceInputController(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onListeningChanged: (Boolean) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var language = "ar-SA"
    private var retriedEnglish = false

    @Volatile
    var listening: Boolean = false
        private set

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun start() {
        mainHandler.post {
            if (!isAvailable()) {
                onError("خدمة التعرف على الصوت غير متاحة على هذا الجهاز؛ اكتب رسالتك نصياً أو فعّل خدمة صوت Google من إعدادات النظام.")
                return@post
            }
            language = "ar-SA"
            retriedEnglish = false
            startWith(language)
        }
    }

    private fun startWith(lang: String) {
        stopInternal(notify = false)
        val speech = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }
            .getOrElse {
                onError("تعذّر إنشاء محرك التعرف على الصوت: ${it.message ?: it.javaClass.simpleName}")
                return
            }
        recognizer = speech
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = setListening(true)
            override fun onBeginningOfSpeech() = setListening(true)
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() = setListening(false)
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (text.isNotBlank()) onPartial(text)
            }

            override fun onResults(results: Bundle?) {
                setListening(false)
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (text.isBlank()) {
                    onError("لم ألتقط كلاماً واضحاً؛ قرّب الهاتف وحاول مجدداً.")
                } else {
                    onFinal(text)
                }
            }

            override fun onError(error: Int) {
                setListening(false)
                val languageProblem = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                if (languageProblem && !retriedEnglish) {
                    // Arabic pack missing on this device: retry once in English
                    // instead of failing the whole voice feature.
                    retriedEnglish = true
                    language = "en-US"
                    onPartial("")
                    startWith(language)
                    return
                }
                onError(errorMessage(error))
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث الآن…")
        }
        runCatching { speech.startListening(intent) }
            .onSuccess { setListening(true) }
            .onFailure {
                setListening(false)
                onError("تعذّر بدء الاستماع: ${it.message ?: it.javaClass.simpleName}")
            }
    }

    fun stop() {
        mainHandler.post { stopInternal(notify = true) }
    }

    fun destroy() {
        mainHandler.post {
            stopInternal(notify = false)
            recognizer?.destroy()
            recognizer = null
        }
    }

    private fun stopInternal(notify: Boolean) {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        if (notify) setListening(false) else listening = false
    }

    private fun setListening(value: Boolean) {
        if (listening != value) {
            listening = value
            onListeningChanged(value)
        }
    }

    private fun errorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "لا إذن للميكروفون؛ اسمح لـ Matheus باستخدام الميكروفون من إعدادات التطبيق ثم حاول مجدداً."
        SpeechRecognizer.ERROR_NO_MATCH ->
            "لم أتعرف على الكلام؛ حاول مجدداً بصوت أوضح أو اكتب رسالتك."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "انتهت مهلة الاستماع دون كلام؛ اضغط الميكروفون وتحدث مباشرة."
        SpeechRecognizer.ERROR_AUDIO ->
            "خطأ في تسجيل الصوت من الميكروفون؛ تأكد أن لا تطبيقاً آخر يستخدمه."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "خدمة التعرف على الصوت تحتاج شبكة على هذا الجهاز وتعذّر الاتصال بها؛ تحقق من الإنترنت أو اكتب نصياً."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            "محرك التعرف على الصوت مشغول؛ انتظر لحظة وحاول مجدداً."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
            "لغة التعرف المطلوبة غير مثبتة على الجهاز؛ ثبّت حزمة الصوت العربية من إعدادات النظام أو اكتب نصياً."
        SpeechRecognizer.ERROR_CLIENT ->
            "أُلغي الاستماع قبل التقاط كلام."
        else -> "فشل التعرف على الصوت (رمز $error)؛ اكتب رسالتك نصياً."
    }
}

/**
 * Optional spoken replies (TTS). Arabic voice when the device has one,
 * otherwise the default voice; markdown/code noise is stripped and very
 * long tool output is summarized by length instead of read endlessly.
 */
class AgentSpeaker(context: Context) {
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    // Pending carries pitch/rate too: the first tap used to replay
    // with default pitch, losing the agent's gender voice (batch 14).
    @Volatile private var pending: Triple<String, Float, Float>? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                val arabic = Locale("ar")
                val result = tts?.setLanguage(arabic)
                if (result == TextToSpeech.LANG_MISSING_DATA ||
                    result == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    tts?.language = Locale.getDefault()
                }
                pending?.let { (text, pitch, rate) -> speak(text, pitch, rate) }
                pending = null
            }
        }
    }

    fun speak(text: String, pitch: Float = 1.0f, rate: Float = 1.0f) {
        val clean = cleanForSpeech(text)
        if (clean.isBlank()) return
        if (!ready) {
            pending = Triple(clean, pitch, rate)
            return
        }
        runCatching {
            tts?.setPitch(pitch.coerceIn(0.5f, 2.0f))
            tts?.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "matheux-reply")
        }
    }

    fun stop() {
        pending = null
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }

    companion object {
        fun cleanForSpeech(text: String): String {
            val withoutCode = text
                .replace(Regex("```[\\s\\S]*?```"), " مقطع شيفرة في الرسالة. ")
                .replace(Regex("""https?://\S+"""), " رابط في الرسالة ")
                .replace(Regex("[#>*_`|]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            return if (withoutCode.length > 1_200) {
                withoutCode.take(1_200) + "… بقية النتيجة مكتوبة في المحادثة."
            } else withoutCode
        }
    }
}
