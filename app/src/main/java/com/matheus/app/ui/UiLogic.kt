package com.matheus.app.ui

/**
 * Pure, unit-testable UI decisions for the second Matheus batch:
 * navigation targets, in-chat notification suppression, task-order
 * detection (pinning), catalogue questions and authorized-scope asks.
 * No Android types here so JVM tests can cover every rule.
 */

/** Every top-level destination. APK / Web-API / Frida are sub-sections
 *  opened from Home; the bottom bar only carries the other four. */
enum class AppScreen(val titleAr: String) {
    HOME("الرئيسية"),
    MATHEUX("Matheux"),
    WORKSHOP("ورشة الوكلاء"),
    SETTINGS("الإعدادات"),
    APK("فحص APK"),
    WEB_API("Web/API"),
    FRIDA("Frida");

    /** Chat surfaces where pop-ups must never interrupt the conversation. */
    val isChat: Boolean get() = this == MATHEUX || this == WORKSHOP

    /** Sections reached from Home cards, shown with a clear back button. */
    val isSubSection: Boolean get() = this == APK || this == WEB_API || this == FRIDA

    /** Bottom-bar item that stays highlighted while this screen is open. */
    val bottomBarScreen: AppScreen get() = if (isSubSection) HOME else this

    companion object {
        /**
         * Map an [com.matheus.app.ai.catalog.AppCatalog] entry to the screen
         * that actually shows it under the new navigation. The catalogue
         * still carries the old six-tab indices, so the entry id wins for
         * the workshop / internet / voice / attach / pin entries.
         */
        fun fromCatalog(entryId: String, tabIndex: Int?): AppScreen = when {
            entryId == "section.workshop" -> WORKSHOP
            entryId.startsWith("screen.home") -> HOME
            entryId.startsWith("screen.apk") -> APK
            entryId.startsWith("screen.webapi") -> WEB_API
            entryId.startsWith("screen.frida") -> FRIDA
            entryId.startsWith("screen.matheux") -> MATHEUX
            entryId.startsWith("screen.settings") -> SETTINGS
            entryId == "route.provider.key" -> SETTINGS
            entryId == "route.authorized.scope" -> WEB_API
            entryId == "tool.internet" || entryId == "tool.text.tools" ||
                entryId == "tool.evidence" || entryId == "tool.security.catalog" ||
                entryId == "tool.memory" || entryId.startsWith("button.") -> MATHEUX
            entryId == "tool.frida.hook" -> FRIDA
            entryId.startsWith("tool.") -> APK
            else -> when (tabIndex) {
                0 -> HOME
                1 -> APK
                2 -> WEB_API
                3 -> FRIDA
                4 -> MATHEUX
                5 -> SETTINGS
                else -> HOME
            }
        }
    }
}

/**
 * Item 4: no pop-ups inside the agent chat. While the user is actually
 * looking at the Matheux or workshop conversation (app in foreground),
 * the in-app banner, the overlay and the heads-up notification are all
 * suppressed; the reply is already visible in the chat. Everywhere else
 * (other screens, or app backgrounded) notifications work as before.
 */
object NotificationGate {
    fun shouldSuppress(screen: AppScreen, appInForeground: Boolean): Boolean =
        appInForeground && screen.isChat
}

/**
 * Item 7: natural discussion stays unpinned; a clear execution order
 * (tool command, internet order, injection, explicit "نفّذ…") pins the
 * task message until it finishes.
 */
object TaskIntentDetector {
    private val questionStart = Regex(
        """(?i)^\s*(كيف|ما|ماذا|لماذا|متى|أين|اين|هل|من|كم|what|why|how|when|where|who|can you explain|اشرح|فسّر|فسر)\b"""
    )
    private val executionVerbs = Regex(
        """(?i)(نفّذ|نفذ|احقن|حقن|افحص|فحص|استخرج|نزّل|نزل|حمّل|حمل|ابحث في الإنترنت|ابحث في الانترنت|ابحث في الويب|افتح الرابط|افتح https?|شغّل|شغل|وقّع|وقع التطبيق|استبدل|ترجم التطبيق|execute|run the|inject|scan|download|search the web)"""
    )
    private val imperativeStart = Regex(
        """(?i)^\s*(نفّذ|نفذ|احقن|افحص|استخرج|نزّل|نزل|حمّل|افتح|ابحث|شغّل|شغل|وقّع|استبدل|ترجم|قم بـ|ابدأ|execute|run|inject|scan|download|open|search)\b"""
    )

    /**
     * @param hasExecutableCommand a real local tool command was parsed
     *   (help/memory/explain do not count — the caller filters those).
     * @param hasInternetIntent an internet order was parsed.
     * @param confirmingAuthorization the user just confirmed an authorized
     *   execution that was waiting for confirmation.
     * @param needsClarification the agent still has to ask before acting,
     *   so nothing is executing yet.
     */
    fun isTaskOrder(
        text: String,
        hasExecutableCommand: Boolean = false,
        hasInternetIntent: Boolean = false,
        confirmingAuthorization: Boolean = false,
        needsClarification: Boolean = false
    ): Boolean {
        if (needsClarification) return false
        if (confirmingAuthorization) return true
        if (hasExecutableCommand || hasInternetIntent) return true
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        // Questions and explanation requests are discussion, not orders,
        // even when they mention a tool ("كيف أفحص موقعاً؟").
        if (questionStart.containsMatchIn(trimmed)) return false
        if (trimmed.endsWith("؟") || trimmed.endsWith("?")) {
            // "تنفّذ هذا؟" style asks still count only with an imperative.
            return imperativeStart.containsMatchIn(trimmed)
        }
        return imperativeStart.containsMatchIn(trimmed) ||
            (executionVerbs.containsMatchIn(trimmed) &&
                Regex("""(?i)(أريدك أن|اريدك ان|المطلوب|مهمتك|please|من فضلك|لو سمحت)""").containsMatchIn(trimmed))
    }
}

/** Item 8: "where / how do I find X in the app" questions answered from
 *  the catalogue instead of the provider. */
object CatalogQuestionDetector {
    private val patterns = listOf(
        Regex("""(?i)(أين|اين|وين)\s+(أجد|اجد|يوجد|توجد|ألاقي|الاقي|مكان|زر|قسم|شاشة)"""),
        Regex("""(?i)(كيف|شلون)\s+(أصل|اصل|أفتح|افتح|أدخل|ادخل|أضيف|اضيف|أحفظ|احفظ|أفعّل|افعل|أشغّل|اشغل|أستخدم|استخدم)"""),
        Regex("""(?i)(where\s+(is|can i find|do i find)|how\s+do\s+i\s+(open|find|add|save|enable|use))"""),
        Regex("""(?i)(دلّني|دلني|أرشدني|ارشدني)\s+(على|إلى|الى)""")
    )

    fun isCatalogQuestion(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        return patterns.any { it.containsMatchIn(trimmed) }
    }

    /** Strip the question scaffolding so catalogue search sees the topic. */
    fun query(text: String): String = text.trim()
        .replace(Regex("""(?i)^(أين|اين|وين|كيف|شلون)\s+(أجد|اجد|يوجد|توجد|ألاقي|الاقي|أصل|اصل|أفتح|افتح|أدخل|ادخل|أضيف|اضيف|أحفظ|احفظ|أفعّل|افعل|أشغّل|اشغل|أستخدم|استخدم)?\s*"""), "")
        .replace(Regex("""(?i)^(دلّني|دلني|أرشدني|ارشدني)\s+(على|إلى|الى)\s*"""), "")
        .replace(Regex("""(?i)^(where\s+(is|can i find|do i find)|how\s+do\s+i\s+(open|find|add|save|enable|use))\s+"""), "")
        .replace(Regex("""(?i)\s+(في التطبيق|في matheus|in the app)\s*[؟?]?\s*$"""), "")
        .trim().trimEnd('؟', '?', '.')
        .ifBlank { text.trim() }
}

/**
 * Item 1 scope gate: deeper active probing / non-GET requests need an
 * explicitly confirmed authorized host. This detector decides when the
 * UI must ask for that confirmation before running the internet loop.
 */
object InternetScopeNeed {
    private val activeTerms = Regex(
        """(?i)(فحص نشط|active\s*probe|اختبار اختراق|pentest|pen\s*test|fuzz|brute|تخمين كلمات|فحص المنافذ|port\s*scan|مسح المنافذ|طلب\s+(post|put|delete|patch)|http\s+(post|put|delete|patch)|\b(post|put|delete|patch)\s+(إلى|الى|على|to)\b|تجاوز الحماية|exploit)"""
    )
    private val urlRegex = Regex("""https?://[^\s"'<>]+""")
    private val confirmation = Regex(
        """(?i)^\s*(مصرّح|مصرح|أؤكد|اؤكد|أكد|نعم|اي|أي|yes|authorized|confirm)\b"""
    )
    private val cancellation = Regex("""(?i)^\s*(لا|إلغاء|الغاء|ألغِ|الغي|توقف|قف|no|cancel|stop)\b""")

    /** Host that needs explicit confirmation, or null when public
     *  reading/search is enough. */
    fun hostNeedingConfirmation(text: String): String? {
        if (!activeTerms.containsMatchIn(text)) return null
        val url = urlRegex.find(text)?.value?.trimEnd('.', '،', ')', ']', '"', '\'')
            ?: return null
        return hostOf(url)
    }

    fun hostOf(urlOrHost: String): String? {
        val value = urlOrHost.trim()
        val host = if (value.contains("://")) {
            runCatching { java.net.URI(value).host }.getOrNull()
        } else value.substringBefore('/').substringBefore(':')
        return host?.lowercase(java.util.Locale.ROOT)?.trimEnd('.')?.takeIf(String::isNotBlank)
    }

    /** The user already stated the authorization inside the order itself. */
    fun alreadyConfirmedIn(text: String): Boolean =
        Regex("""(?i)(مصرّح|مصرح|بتصريح|authorized|أؤكد التصريح|اؤكد التصريح)""").containsMatchIn(text) &&
            Regex("""(?i)(أؤكد|اؤكد|مؤكد|confirmed|أنا مالك|انا مالك|موقعي|تطبيقي)""").containsMatchIn(text)

    fun isConfirmation(text: String): Boolean = confirmation.containsMatchIn(text.trim())
    fun isCancellation(text: String): Boolean = cancellation.containsMatchIn(text.trim())
}

/** Item 11: "نفّذ" inside the workshop turns the discussion into a plan. */
object WorkshopOrderDetector {
    private val executeOrder = Regex(
        """(?i)^\s*(نفّذ|نفذ|تنفيذ|نفّذوا|نفذوا|طبّق|طبق|execute|run\s+(the\s+)?plan|do\s+it)\b"""
    )

    fun isExecutionOrder(text: String): Boolean = executeOrder.containsMatchIn(text.trim())

    /** Lines after "نفّذ:" when the user dictated the steps directly. */
    fun dictatedLines(text: String): List<String> {
        val after = text.substringAfter(':', "").substringAfter('：', text.substringAfter(':', ""))
        val body = if (after.isNotBlank()) after else ""
        return body.lineSequence().map { it.trim() }.filter(String::isNotBlank).toList()
    }
}

/**
 * Single agent-status notice at the top of the workshop: exactly one
 * notice is ever visible. A new notice replaces the current one
 * (never stacks), a plain status notice expires after [VISIBLE_MS],
 * and muting suppresses plain notices while permission/question
 * requests — which wait for آرام's answer — stay reachable until
 * answered. Pure logic; the composable only feeds it events.
 */
enum class StatusNoticeKind { WORKING, DONE, FAILED, NEEDS_PERMISSION, QUESTION }

data class StatusNotice(
    val id: String,
    val agentId: String,
    val kind: StatusNoticeKind,
    val detail: String,
    val createdAtMs: Long
) {
    /** Permission/question: waits for an answer, so it never expires. */
    val requiresAction: Boolean
        get() = kind == StatusNoticeKind.NEEDS_PERMISSION ||
            kind == StatusNoticeKind.QUESTION

    /** When a plain notice disappears on its own; null = waits. */
    val expiresAtMs: Long?
        get() = if (requiresAction) null else createdAtMs + StatusNoticeLogic.VISIBLE_MS
}

data class StatusNoticeState(
    val current: StatusNotice? = null,
    val muted: Boolean = false
)

object StatusNoticeLogic {
    /** How long one plain status notice stays before vanishing. */
    const val VISIBLE_MS = 6_000L

    /**
     * Offer a new notice: it replaces whatever is showing (one slot,
     * no stacking). Muted plain notices are dropped; action notices
     * always land. A plain notice that is already stale on arrival
     * (e.g. replayed history when the screen opens) is ignored.
     */
    fun offer(state: StatusNoticeState, notice: StatusNotice, nowMs: Long): StatusNoticeState {
        if (state.muted && !notice.requiresAction) {
            return state.copy(current = state.current?.takeIf { it.requiresAction })
        }
        if (!notice.requiresAction && nowMs >= notice.createdAtMs + VISIBLE_MS) {
            return expire(state, nowMs)
        }
        return state.copy(current = notice)
    }

    /** Drop the current plain notice once its time is up. */
    fun expire(state: StatusNoticeState, nowMs: Long): StatusNoticeState {
        val current = state.current ?: return state
        val expiresAt = current.expiresAtMs ?: return state
        return if (nowMs >= expiresAt) state.copy(current = null) else state
    }

    /**
     * Muting clears a showing plain notice immediately; an action
     * notice stays (it is the only way to answer). Unmuting never
     * resurrects an old notice — the next event shows fresh.
     */
    fun setMuted(state: StatusNoticeState, muted: Boolean): StatusNoticeState =
        if (muted) {
            state.copy(
                muted = true,
                current = state.current?.takeIf { it.requiresAction }
            )
        } else {
            state.copy(muted = false)
        }

    /** Manual close: plain notices only; action notices wait for an answer. */
    fun dismiss(state: StatusNoticeState): StatusNoticeState =
        if (state.current?.requiresAction == true) state
        else state.copy(current = null)

    /**
     * What the single slot shows right now: the oldest unanswered
     * permission/question ([pendingAction], FIFO so none starves)
     * wins over any plain status notice; otherwise the unexpired
     * current notice, or nothing.
     */
    fun resolve(
        state: StatusNoticeState,
        pendingAction: StatusNotice?,
        nowMs: Long
    ): StatusNotice? = pendingAction ?: expire(state, nowMs).current

    /**
     * Activity details arrive prefixed with a machine tag such as
     * "[AGENT_THINKING] …"; the tag is not for آرام's eyes.
     */
    fun cleanDetail(raw: String): String =
        raw.trim().replace(Regex("""^(\[[A-Z0-9_]+\]\s*)+"""), "").trim()
}
