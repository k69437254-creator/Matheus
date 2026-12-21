package com.matheus.app.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.matheus.app.MainActivity
import com.matheus.app.ui.AppScreen
import com.matheus.app.ui.NotificationGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** In-app banner event shown by Compose with animation; also mirrored to a heads-up notification. */
data class AssistantBanner(val id: Long, val title: String, val text: String)

object AssistantEventBus {
    private val _banner = MutableStateFlow<AssistantBanner?>(null)
    val banner: StateFlow<AssistantBanner?> = _banner
    fun show(title: String, text: String) { _banner.value = AssistantBanner(System.currentTimeMillis(), title, text) }
    fun dismiss() { _banner.value = null }
}

/**
 * Live presence of the user inside the app: which screen is showing and
 * whether the app is in the foreground. MainActivity updates the screen
 * on every navigation change and the foreground flag from
 * onResume/onPause, so notification suppression (item 4) tracks the
 * real current screen instead of guessing.
 */
object AssistantPresence {
    @Volatile
    var currentScreen: AppScreen = AppScreen.HOME
        private set

    @Volatile
    var appInForeground: Boolean = false
        private set

    fun setScreen(screen: AppScreen) {
        currentScreen = screen
        // Entering a chat clears any banner queued from another screen.
        if (screen.isChat) AssistantEventBus.dismiss()
    }

    fun setForeground(foreground: Boolean) {
        appInForeground = foreground
    }

    /** True while the user is looking at the Matheux/workshop chat. */
    fun shouldSuppressPopups(): Boolean =
        NotificationGate.shouldSuppress(currentScreen, appInForeground)
}

/**
 * Notifications + optional overlay. The overlay is used only when the user has
 * explicitly granted SYSTEM_ALERT_WINDOW; otherwise Android heads-up
 * notifications are the outside-app surface. No message text is truncated in
 * storage; the notification uses BigTextStyle with the full text.
 */
object AssistantNotifications {
    const val CHANNEL_MESSAGES = "matheux_messages"
    const val CHANNEL_SERVICE = "matheus_background"
    private const val MESSAGE_ID = 4201
    const val SERVICE_ID = 4200

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "رسائل Matheux", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "تنبيهات فورية عند وصول رد المساعد"
                enableVibration(true)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "Matheus في الخلفية", NotificationManager.IMPORTANCE_LOW).apply {
                description = "يبقي جلسات المساعد والأدوات تعمل أثناء الانتظار"
            }
        )
    }

    private fun openIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_tab", "matheux")
        }
        return PendingIntent.getActivity(
            context, 7, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun serviceNotification(context: Context, text: String = "Matheus يعمل في الخلفية وجاهز لرسائل Matheux والأدوات"): Notification {
        ensureChannels(context)
        return Notification.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Matheux")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openIntent(context))
            .setOngoing(true)
            .build()
    }

    fun notifyAssistantMessage(context: Context, title: String, text: String) {
        // Item 4: inside the Matheux/workshop conversation there are no
        // pop-ups at all — no in-app banner, no overlay, no heads-up.
        // The reply is already on screen in the chat. Outside the chat
        // (other screens or app backgrounded) everything works as usual.
        if (AssistantPresence.shouldSuppressPopups()) return
        ensureChannels(context)
        AssistantEventBus.show(title, text)
        val notification = Notification.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text).setBigContentTitle(title))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(openIntent(context))
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.notify(MESSAGE_ID, notification)
        }
        OverlayBanner.showIfPermitted(context, title, text)
    }

    fun canOverlay(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun overlayPermissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Small, dismissible floating banner. Only with explicit overlay permission. */
object OverlayBanner {
    private var view: LinearLayout? = null
    private val handler = Handler(Looper.getMainLooper())

    fun showIfPermitted(context: Context, title: String, text: String) {
        if (!Settings.canDrawOverlays(context)) return
        handler.post {
            runCatching {
                dismissNow(context)
                val windowManager = context.getSystemService(WindowManager::class.java) ?: return@runCatching
                val density = context.resources.displayMetrics.density
                fun dp(value: Int) = (value * density).toInt()
                val container = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    setBackgroundColor(0xF20A1712.toInt())
                    alpha = 0f
                    setOnClickListener {
                        dismissNow(context)
                        context.startActivity(
                            Intent(context, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                                putExtra("open_tab", "matheux")
                            }
                        )
                    }
                }
                container.addView(TextView(context).apply {
                    this.text = "🐦‍⬛ $title"
                    setTextColor(0xFFC9A44C.toInt())
                    textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                container.addView(TextView(context).apply {
                    this.text = text
                    setTextColor(0xFFF2EFE6.toInt())
                    textSize = 13f
                    maxLines = 6
                })
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = dp(24)
                    horizontalMargin = 0.04f
                }
                windowManager.addView(container, params)
                view = container
                container.animate().alpha(1f).translationY(dp(8).toFloat()).setDuration(350).start()
                handler.postDelayed({ dismissNow(context) }, 7_000L)
            }
        }
    }

    private fun dismissNow(context: Context) {
        val current = view ?: return
        view = null
        runCatching { context.getSystemService(WindowManager::class.java)?.removeView(current) }
    }
}

/**
 * Foreground service keeping assistant/tool sessions alive while the user is
 * outside the app. Android/OEM battery policies can still stop background
 * work; the persistent notification makes the state visible and honest.
 */
class MatheusBackgroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AssistantNotifications.ensureChannels(this)
        val notification = AssistantNotifications.serviceNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                AssistantNotifications.SERVICE_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(AssistantNotifications.SERVICE_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
            ACTION_MESSAGE -> AssistantNotifications.notifyAssistantMessage(
                this,
                intent.getStringExtra(EXTRA_TITLE) ?: "Matheux",
                intent.getStringExtra(EXTRA_TEXT).orEmpty()
            )
        }
        return START_STICKY
    }

    companion object {
        const val ACTION_START = "com.matheus.app.background.START"
        const val ACTION_STOP = "com.matheus.app.background.STOP"
        const val ACTION_MESSAGE = "com.matheus.app.background.MESSAGE"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"

        fun start(context: Context) {
            val intent = Intent(context, MatheusBackgroundService::class.java).setAction(ACTION_START)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(Intent(context, MatheusBackgroundService::class.java).setAction(ACTION_STOP))
            }
        }
    }
}
