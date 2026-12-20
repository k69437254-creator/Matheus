package com.matheus.app.ai.workshop

/**
 * Batch-15 guards (Aram's live-phone feedback after batch 14,
 * 2026-12-20 22:15 Asia/Baghdad). Pure logic, unit-tested.
 *
 * Root causes these fix:
 *  - Ordinary chat became a project: imperative regexes matched
 *    substrings anywhere («حدثني» contains «حدث», «تطوير» contains
 *    «طور») and any verb + long text counted as a work order.
 *  - Every ready agent replied to every general message.
 *  - A private-chat order («اذهب للمجموعة وقل…», «اطلب من روز
 *    تراسلني») was answered with talk; nothing actually happened.
 *  - Image/3D/voice requests depended on the model remembering to
 *    emit a card; browsing only existed inside project execution.
 */

/** Item 3/5: strict intent — chat stays chat. */
object IntentRouter {
    // Greetings / small talk never become projects, whatever follows.
    private val smallTalk = Regex(
        """^\s*(?:مرحباً?|مرحبا|هلا|أهلاً?|اهلا|سلام|السلام عليكم|صباح الخير|مساء الخير|شلونك|شلونكم|كيف حالك|كيفكم|شكراً?|شكرا|تسلم|أحسنت|احسنت|رائع|جميل|تمام|حسناً?|حسنا|طيب|اوكي|أوكي|ok|okay|thanks|thank you|hi|hello|hey)(?![\p{L}])""",
        RegexOption.IGNORE_CASE
    )
    // Talking ABOUT work is not ordering work.
    private val aboutWork = Regex(
        """(?<![\p{L}])(?:حدثني|حدّثني|كلمني|كلّمني|احكِ|احكي|اشرح|اشرحوا|فسّر|فسر|عرّف|عرفني|ما هو|ما هي|ماذا يعني|رأيك|رأيكم|أخبرني|اخبرني|قل لي|قول لي)(?![\p{L}])"""
    )

    fun isSmallTalk(text: String): Boolean =
        smallTalk.containsMatchIn(text.trim())

    fun isAboutWork(text: String): Boolean = aboutWork.containsMatchIn(text)

    /**
     * A work order needs an imperative verb as a whole word AND
     * (a work object, or the verb opening the order, or «نفّذوا»).
     * Questions and talk-about-work stay questions/chat.
     */
    fun classify(text: String): OrderKind {
        val t = text.trim()
        if (t.isEmpty()) return OrderKind.CHAT
        if (OrderRouter.isExecuteNow(t)) return OrderKind.EXECUTE
        if (DiscussionIntent.detect(t) != null) return OrderKind.DISCUSS
        if (isSmallTalk(t) && !ExecutionIntent.isWorkRequest(t)) {
            return OrderKind.CHAT
        }
        if (ExecutionIntent.isWorkRequest(t)) return OrderKind.EXECUTE
        if (OrderRouter.isQuestion(t)) return OrderKind.QUESTION
        if (isAboutWork(t)) return OrderKind.QUESTION
        return OrderKind.CHAT
    }
}

/** Item 6: only addressed / truly-necessary general replies. */
object ResponderPicker {
    /**
     * Who may reply to a general (unaddressed) message: the leader
     * alone for chat/question (one clear voice, no pile-on), every
     * ready agent only for an explicit discussion. Addressed agents
     * are handled by [AddresseeRouter] before this is consulted.
     */
    fun generalResponders(
        kind: OrderKind,
        ready: List<AgentPersona>
    ): List<AgentPersona> = when {
        ready.isEmpty() -> emptyList()
        kind == OrderKind.DISCUSS -> ready
        else -> listOf(ready.firstOrNull { it.isLeader } ?: ready.first())
    }

    fun limitsFor(kind: OrderKind, responders: Int): WorkshopLimits =
        when {
            kind == OrderKind.DISCUSS -> WorkshopLimits()
            responders <= 1 ->
                WorkshopLimits(maxRounds = 1, maxMessages = 2)
            else -> WorkshopLimits(maxRounds = 1, maxMessages = 4)
        }
}

/** Item 4: orders given inside a private chat actually happen. */
sealed class PrivateOrder {
    /** «اذهب للمجموعة وقل كذا» — post [text] in the group as the agent. */
    data class SayInGroup(val text: String) : PrivateOrder()

    /** «اطلب من روز تراسلني» — [agent] opens a private chat with Aram. */
    data class AskAgentToMessageUser(
        val agent: AgentPersona,
        val topic: String
    ) : PrivateOrder()
}

object PrivateOrderDetector {
    private val goGroup = Regex(
        """(?<![\p{L}])(?:اذهب|روح|ادخل|ارجع|انزل|توجه|اذهبي|روحي|ادخلي|ارجعي)(?![\p{L}])[^.؟!\n]{0,30}?(?:للمجموعة|إلى المجموعة|الى المجموعة|بالمجموعة|في المجموعة|للورشة|إلى الورشة)"""
    )
    private val sayVerb = Regex(
        """(?<![\p{L}])(?:وقل|وقول|قل|قول|واكتب|اكتب|وأخبرهم|أخبرهم|اخبرهم|وبلّغهم|بلغهم|بلّغهم|وأعلن|أعلن|اعلن|وقولي|قولي|واكتبي|اكتبي)(?![\p{L}])\s*[:：]?\s*"""
    )
    private val askAgent = Regex(
        """(?<![\p{L}])(?:اطلب|اطلبي|كلّف|كلف|خلّي|خلي|قول|قل)(?![\p{L}])\s+(?:من\s+)?"""
    )
    private val messageMe = Regex(
        """(?<![\p{L}])(?:يراسلني|تراسلني|يكلمني|تكلمني|يراسل|تراسل|يكلّمني|تكلّمني|يجي خاص|تجي خاص|يأتي خاص|تأتي خاص|مراسلتي|محادثتي)(?![\p{L}])"""
    )

    fun detect(
        text: String,
        agents: List<AgentPersona>,
        selfId: String
    ): PrivateOrder? {
        val t = text.trim()
        if (t.isEmpty()) return null
        // Ask another agent to message Aram.
        if (askAgent.containsMatchIn(t) && messageMe.containsMatchIn(t)) {
            val target = agents.firstOrNull { agent ->
                agent.id != selfId && (
                    t.contains(agent.arabicName) ||
                        t.contains(agent.displayName, ignoreCase = true) ||
                        t.contains("@" + agent.handle, ignoreCase = true)
                    )
            }
            if (target != null) {
                return PrivateOrder.AskAgentToMessageUser(
                    target, "طلبك أن يراسلك على انفراد"
                )
            }
        }
        // Go to the group and say something.
        if (goGroup.containsMatchIn(t)) {
            val say = sayVerb.find(t)
            val spoken = if (say != null) {
                t.substring(say.range.last + 1).trim()
                    .trim('«', '»', '"', '“', '”', ':', '：')
                    .trim()
            } else {
                // «اذهب للمجموعة» + quoted text, else the remainder.
                Regex("""[«\"“]([^»\"”]{2,})[»\"”]""").find(t)
                    ?.groupValues?.get(1)?.trim().orEmpty()
            }
            if (spoken.length >= 2) return PrivateOrder.SayInGroup(spoken)
        }
        return null
    }
}

/** Item 8: image / 3D-model / voice requests are real deliverables. */
enum class MediaKind { IMAGE, MODEL_3D, VOICE }

object MediaRequestDetector {
    private val image = Regex(
        """(?<![\p{L}])(?:صورة|صور|ارسم|ارسمي|رسم|لوحة|image|picture|draw)(?![\p{L}])""",
        RegexOption.IGNORE_CASE
    )
    private val model3d = Regex(
        """(?i)(?:مجسم|مجسّم|ثلاثي الأبعاد|ثلاثية الأبعاد|3d|three\.js)"""
    )
    private val voice = Regex(
        """(?<![\p{L}])(?:بصمة صوتية|رسالة صوتية|صوتياً|صوتيا|بصوتك|كلمني صوت|voice note|voice message)(?![\p{L}])""",
        RegexOption.IGNORE_CASE
    )
    private val createVerb = Regex(
        """(?<![\p{L}])(?:أنشئ|انشئ|اصنع|ولّد|ولد|ارسم|ارسمي|اعمل|سوِّ|سوي|جهّز|جهز|أرسل|ارسل|أرسلي|ارسلي|ابعث|create|make|generate|draw|send)(?![\p{L}])""",
        RegexOption.IGNORE_CASE
    )

    /** Media kinds explicitly requested with a create/send verb. */
    fun detect(text: String): Set<MediaKind> {
        if (!createVerb.containsMatchIn(text) &&
            !voice.containsMatchIn(text)
        ) return emptySet()
        val out = mutableSetOf<MediaKind>()
        if (model3d.containsMatchIn(text)) out += MediaKind.MODEL_3D
        if (image.containsMatchIn(text)) out += MediaKind.IMAGE
        if (voice.containsMatchIn(text)) out += MediaKind.VOICE
        return out
    }
}

/** Item 9 (added): browsing outside the app, with sources. */
object BrowseIntent {
    private val browse = Regex(
        """(?<![\p{L}])(?:ابحث|ابحثوا|تصفح|تصفحوا|تصفّح|دوّر|دور على|ابحث في الإنترنت|ابحث في النت|في الإنترنت|على الإنترنت|أحدث|آخر أخبار|آخر الأخبار|search|browse|latest|online)(?![\p{L}])""",
        RegexOption.IGNORE_CASE
    )
    private val url = Regex("""https?://[^\s<>"']+""")

    fun needsBrowsing(text: String): Boolean =
        browse.containsMatchIn(text) || url.containsMatchIn(text)

    fun firstUrl(text: String): String? = url.find(text)?.value

    /** Search query: the request minus browse verbs, bounded. */
    fun queryFor(text: String): String = text
        .replace(url, " ")
        .replace(
            Regex(
                """(?<![\p{L}])(?:ابحثوا|ابحث|تصفحوا|تصفح|تصفّح|في الإنترنت|على الإنترنت|في النت|عن|لي|search|browse)(?![\p{L}])""",
                RegexOption.IGNORE_CASE
            ), " "
        )
        .replace(Regex("""\s+"""), " ").trim().take(200)
        .ifBlank { text.trim().take(200) }
}

/** Items 2/5/9: professional execution quality, in prompt + plan. */
object QualityDiscipline {
    fun promptRules(userName: String): String =
        "جودة احترافية: افهم هدف $userName من طلبه وسياقه قبل أي رد، " +
            "وردّ على ما سُئلت عنه تحديداً دون مواضيع عشوائية. " +
            "الكلام العادي يُجاب كلاماً طبيعياً ولا يتحول لمشروع أو خطة. " +
            "عند تنفيذ عمل: خطة متناسبة مع حجم الطلب، أدوات حقيقية، " +
            "تحقق من النتيجة بأداة (تشغيل/فحص/قراءة) وإصلاح الخطأ، " +
            "ومراجعة قبل التسليم؛ لا تسلّم عملاً ناقصاً أو غبياً كأنه " +
            "منجز، وإن نقص شيء قل ما نقص ولماذا بصراحة. " +
            "عند الحاجة لمعلومة حديثة أو خارج التطبيق تصفّح الإنترنت " +
            "بأدوات الويب واذكر مصادرك بروابطها الحقيقية، ولا تتجاوز " +
            "تسجيل دخول أو CAPTCHA أو حاجزاً مدفوعاً — اطلب من " +
            "$userName تسجيل الدخول بنفسه ببطاقة ثم استأنف."
}
