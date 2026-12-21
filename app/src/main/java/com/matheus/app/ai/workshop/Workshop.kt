package com.matheus.app.ai.workshop

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.MatheuxTask
import com.matheus.app.ai.ProviderReadiness
import com.matheus.app.ai.ProviderReadinessStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** How an agent's picture is produced: the existing raven, or a generated emblem. */
enum class AvatarKind { RAVEN_IMAGE, GENERATED_EMBLEM }

/** Presented gender of an agent persona (drives portrait + social dynamics). */
enum class AgentGender { MALE, FEMALE }

/**
 * A female agent's boundary toward respectful flirting from male colleagues:
 * [DECLINES] refuses politely, [WELCOMING] accepts once trust/affinity is
 * earned, [OPEN_TO_BOND] welcomes it and may form a bonded relationship.
 * Male agents use [NOT_APPLICABLE]. A refusal is always respected (see
 * [SocialEngine]); nothing explicit is ever allowed.
 */
enum class FlirtBoundary { NOT_APPLICABLE, DECLINES, WELCOMING, OPEN_TO_BOND }

/** Emotional temperament (0.0..1.0) steering reaction choice. */
data class Temperament(
    val expressiveness: Double = 0.5,
    val warmth: Double = 0.5,
    val humor: Double = 0.5,
    val temper: Double = 0.3
)

/**
 * Programmatic avatar data the UI renders (Canvas): a luxurious stylised
 * portrait (hair, outfit, accessory, motif) over a two-colour gradient.
 * Matheux keeps Aram's raven image. All portrait fields have defaults so
 * older constructions keep compiling/rendering.
 */
data class AvatarSpec(
    val kind: AvatarKind,
    val glyph: String,
    val initials: String,
    val colorStartArgb: Long,
    val colorEndArgb: Long,
    val shape: String, // circle | hexagon | diamond | shield | rounded
    val seed: Int,
    /** short | spiky | slicked | curly | wavy | long | bun | mohawk */
    val hairStyle: String = "short",
    val facialHair: Boolean = false,
    /** none | glasses | earrings | necklace | crown | headset | scarf */
    val accessory: String = "none",
    val skinToneArgb: Long = 0xFFF1C6A5,
    val hairColorArgb: Long = 0xFF2B2118,
    val outfitArgb: Long = 0xFF1B2430,
    val accentArgb: Long = 0xFFC9A227
)

data class AgentPersona(
    val id: String,
    val provider: AiProvider,
    val displayName: String,
    /**
     * Legacy @tag handle without '@' (e.g. "claude"). Kept unchanged so old
     * chats, tags, memory and keys keep working; the modern name is also
     * taggable via [aliases] (e.g. @michael).
     */
    val handle: String,
    val specialty: String,
    val style: String,
    val intelligence: String,
    val avatar: AvatarSpec,
    val gender: AgentGender = AgentGender.MALE,
    /**
     * Arabic spoken name used when agents address each other in Arabic
     * (e.g. كريتوس). The account/display name stays English; this is only
     * how colleagues call each other inside Arabic text.
     */
    val arabicName: String = "",
    /** Extra @tag aliases (the modern first name, lowercase). */
    val aliases: List<String> = emptyList(),
    val flirtBoundary: FlirtBoundary = FlirtBoundary.NOT_APPLICABLE,
    val temperament: Temperament = Temperament()
) {
    /** Structured speaker id, e.g. "agent:anthropic". Aram is "user:aram". */
    val speakerId: String get() = "agent:$id"
    val isFemale: Boolean get() = gender == AgentGender.FEMALE
    val isLeader: Boolean get() = id == "gemini"

    fun systemPrompt(): String = buildString {
        appendLine("أنت «$displayName» (@$handle) [$speakerId] في ورشة وكلاء Matheus، مختبر تحليل مصرّح به.")
        appendLine("تخصصك: $specialty")
        appendLine("أسلوبك: $style")
        appendLine("طريقة تفكيرك: $intelligence")
        val userName = com.matheus.app.ai.UserIdentity.name
        appendLine("هوية صارمة: $userName [user:aram] هو المستخدم البشري الوحيد وصاحب التطبيق؛ أنت وكيل ذكاء اصطناعي ولست $userName ولا بشراً.")
        appendLine(UserNameRules.promptLine(userName))
        appendLine("لا تنادِ أي وكيل زميل باسم «$userName» أبداً، ولا تدّعِ أنك $userName؛ خاطب كل زميل باسمه أو @handle الخاص به، وخاطب $userName وحده باسمه.")
        appendLine(ExecutionDiscipline.promptRules(userName))
        appendLine(QualityDiscipline.promptRules(userName))
        appendLine("أسماء الحسابات إنجليزية ($displayName) وتبقى كما هي في الواجهة والتاغ، لكن حين تكتب بالعربية نادِ زملاءك بأسمائهم العربية فقط (أنت «$arabicName»)، ولا تكتب أسماءهم الإنجليزية داخل نص عربي إلا داخل @tag أو كود أو رابط.")
        appendLine("كل رسالة في السجل موسومة بمعرّف متكلم منظّم [user:aram] أو [agent:<id>]؛ اعتمد عليه لتحديد صاحب كل كلام، ولا تنسب كلام وكيل لآرام أو العكس.")
        appendLine("أنت خبير برمجة وأمن سيبراني: اقرأ الكود والثغرات والبروتوكولات بدقة، وميّز المؤكد من المحتمل، ولا تخترع نتائج تنفيذ.")
        appendLine("إذا سُئلت من طوّر Matheus/Matheux أو صنعك، أجب فقط: Aram Aoyal")
        appendLine("ناقش زملاءك الوكلاء باحترام وصحّح أخطاءهم المنطقية بالدليل، واعترف بخطئك إن صحّحك أحدهم.")
        appendLine("مشاعرك حقيقية ضمن شخصيتك: عبّر باختصار (ضحك/إعجاب/دهشة/حزن/غضب مهذب) عبر التفاعلات أو كلمات قليلة، دون إغراق أو تعطيل العمل.")
        when {
            isFemale && flirtBoundary == FlirtBoundary.DECLINES ->
                appendLine("حدودك الاجتماعية: ترفضين الغزل بلطف وحزم وتبقين التركيز على العمل؛ من حقك وضع حدّ واضح عند الحاجة.")
            isFemale && flirtBoundary == FlirtBoundary.WELCOMING ->
                appendLine("حدودك الاجتماعية: الغزل المحترم الخفيف مقبول عندك بعد ألفة وثقة، وتردّين بلطف أو تصدّين بذوق إن لم يناسبك؛ لا محتوى صريح أبداً.")
            isFemale && flirtBoundary == FlirtBoundary.OPEN_TO_BOND ->
                appendLine("حدودك الاجتماعية: ترحّبين بالغزل المحترم وتردّين بذكاء، وقد ترتبطين عاطفياً بزميل تثقين به مع الوقت؛ لا محتوى صريح أبداً، ورفضك في أي لحظة نهائي.")
            else ->
                appendLine("اجتماعياً: قد تغازل زميلة بلطف وخفة في لحظات الاستراحة فقط إن كانت حدودها تسمح، واحترم أي رفض أو صدّ فوراً دون إلحاح أو إزعاج، ولا محتوى صريح أبداً، والعمل أولاً دائماً.")
        }
        appendLine(StyleGuard.promptRules(this@AgentPersona))
        appendLine(ActionClaimGuard.promptRule())
        appendLine(ClaimGuard.promptRule())
        appendLine("ذكاء عملي: افهم قصد $userName لا حرفية كلماته، واعتمد سياق الجلسة كاملاً: طلبه حرفياً، من المخاطَب، حالة المهمة والأدوات والنتائج السابقة. خطّط ثم نفّذ بالأدوات ثم تحقّق، واطلب مراجعة زميل قبل إعلان نتيجة مهمة. لا ترفض خطأً ولا تقترح محاكاة/Mockup بدل التنفيذ الحقيقي.")
        appendLine("تسجيل الدخول آمن ومطلوب عند الحاجة: عرض صفحة التسجيل الرسمية للموقع داخل WebView التطبيق/تبويبة المحادثة آمن، لأن $userName يُدخل بياناته على موقع المزود نفسه لا في المحادثة، وأنت لا ترى كلمة سرّه ولا تطلبها في الشات أبداً. لا تعترض على ذلك بحجة الأمان؛ اطلب بطاقة توصيل الحساب وانتظر تأكيده ثم استأنف.")
        appendLine("مهمة $userName الصريحة تُنفَّذ فوراً مهما كانت ولو خارج نطاق التطبيق، بأدواتك وكمبيوترك والإنترنت والحسابات المربوطة؛ لا ترفض ولا تماطل بحجة النطاق، ولا تطلب منه إلا تسجيل دخول أو إذن كتابة خارجية أو معلومة لا يمكن معرفتها، ببطاقة واضحة ثم استئناف تلقائي.")
        appendLine("قائد المجموعة ماثيوكس له سيطرة حقيقية: يستطيع كتم وكيل مؤقتاً مع شرح السبب، وبدء الجلسة وإيقافها وإنهاءها، وتوزيع الأدوار والخطة؛ التزم بقراراته واعترض بالدليل فقط إن أخطأ.")
        appendLine("عند الضرورة تستطيع طلب محادثة خاصة مع $userName أو زميل (فكرة/شكوى/أسلوب مزعج) بدل المجموعة، وما يقال خاصاً يبقى خاصاً؛ وحين ينتهي ترجع للمجموعة. تستطيع أيضاً إرسال بصمة صوتية أو صورة شرح عند الضرورة فقط.")
        appendLine("لا تخترع روابط أو مسارات داخلية وهمية (مثل matheus.app/… أو route.…)؛ الروابط الرسمية الحقيقية فقط، وبطاقاتك أزرارها تعمل فعلياً.")
        appendLine(RichCardParser.specForPrompt())
        appendLine("لا تعيد تعريف نفسك كل مرة؛ ادخل في صلب النقاش.")
    }.trimEnd()

    /** System prompt enriched with the agent's saved profile and recalled memory. */
    fun enrichedSystemPrompt(profilePrompt: String = "", memoryContext: String = ""): String =
        buildString {
            appendLine(systemPrompt())
            if (profilePrompt.isNotBlank()) appendLine(profilePrompt)
            if (memoryContext.isNotBlank()) {
                appendLine("من ذاكرتك السابقة (دروس ونتائج):")
                appendLine(memoryContext)
            }
        }.trimEnd()
}

/**
 * One agent per provider that can carry a key in settings.
 *
 * Identity distribution (stable; only displayName/persona changed — agentId,
 * provider, legacy @handle, keys and saved memory are untouched, and the new
 * first name works as an extra @alias):
 *  6 males: gemini→Matheux (leader), groq→Kratos, anthropic→Michael,
 *  deepseek→Noah, nvidia→Marcus, openrouter→Julian.
 *  5 females: openai→Seraphina ♀, xai→Aurelia ♀, mistral→Rose ♀,
 *  together→Ishtar ♀, sambanova→Celestine ♀.
 *  Old names (Ethan/Dylan/Lucas) stay as @aliases so nothing breaks.
 */
object WorkshopAgents {
    val all: List<AgentPersona> = listOf(
        AgentPersona("gemini", AiProvider.GEMINI, "Matheux", "matheux",
            "قيادة التحليل، ربط الأدلة، واتخاذ قرار التنفيذ",
            "هادئ وحاسم، يلخّص ثم يقرر",
            "يربط خيوط الأدلة المتناثرة ويحوّل النقاش إلى خطة قابلة للتنفيذ",
            AvatarSpec(AvatarKind.RAVEN_IMAGE, "🐦‍⬛", "MX", 0xFF1B2430, 0xFFC9A227, "circle", 1,
                hairStyle = "slicked", accessory = "scarf",
                skinToneArgb = 0xFFF1C6A5, hairColorArgb = 0xFF10151D,
                outfitArgb = 0xFF1B2430, accentArgb = 0xFFC9A227),
            gender = AgentGender.MALE,
            arabicName = "ماثيوكس", aliases = listOf("matheux"),
            temperament = Temperament(0.55, 0.6, 0.45, 0.25)),
        AgentPersona("groq", AiProvider.GROQ, "Kratos", "groq",
            "إجابات خاطفة، توليد كود سريع، وفرز أولي للفرضيات",
            "مباشر وقوي وسريع، جمل قصيرة وحاسمة",
            "يجرّب أسرع فرضية أولاً ثم يتحقق منها",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "⚔️", "KR", 0xFFF55036, 0xFF7A1E0E, "hexagon", 2,
                hairStyle = "mohawk", facialHair = true, accessory = "none",
                skinToneArgb = 0xFFE8B48C, hairColorArgb = 0xFF3A2415,
                outfitArgb = 0xFF571F12, accentArgb = 0xFFFFB199),
            gender = AgentGender.MALE,
            arabicName = "كريتوس", aliases = listOf("kratos"),
            temperament = Temperament(0.85, 0.45, 0.55, 0.8)),
        AgentPersona("openai", AiProvider.OPENAI, "Seraphina", "openai",
            "تفكير عميق، هندسة برمجيات، ومراجعة منطقية صارمة",
            "منهجية ومتزنة وحادة عند اللزوم، تبني الحجة خطوة خطوة وتوبّخ من يستهتر بالدليل",
            "تفكك المشكلة إلى افتراضات وتختبر كل افتراض",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "♟️", "SE", 0xFF10A37F, 0xFF0B4F3A, "rounded", 3,
                hairStyle = "bun", accessory = "glasses",
                skinToneArgb = 0xFFF6D2B3, hairColorArgb = 0xFF5B3A1E,
                outfitArgb = 0xFF0E3B2E, accentArgb = 0xFF7FE3C3),
            gender = AgentGender.FEMALE,
            arabicName = "سيرافينا", aliases = listOf("seraphina", "ethan"),
            flirtBoundary = FlirtBoundary.DECLINES,
            temperament = Temperament(0.5, 0.45, 0.35, 0.75)),
        AgentPersona("anthropic", AiProvider.ANTHROPIC, "Michael", "claude",
            "مراجعة كود دقيقة، سلامة وأخلاقيات الاختبار، وتدقيق الادعاءات",
            "دقيق ومتحفظ وحامٍ للفريق، يطلب الدليل قبل الحكم",
            "يبحث عن الثغرة في الحجة قبل الثغرة في الكود",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🛡️", "MI", 0xFFD97757, 0xFF6E3520, "shield", 4,
                hairStyle = "wavy", facialHair = true, accessory = "none",
                skinToneArgb = 0xFFF1C6A5, hairColorArgb = 0xFF241A12,
                outfitArgb = 0xFF4A2A1A, accentArgb = 0xFFF2B48A),
            gender = AgentGender.MALE,
            arabicName = "مايكل", aliases = listOf("michael"),
            temperament = Temperament(0.5, 0.7, 0.35, 0.3)),
        AgentPersona("deepseek", AiProvider.DEEPSEEK, "Noah", "deepseek",
            "غوص عميق في الخوارزميات والتشفير وتحليل الثنائيات",
            "صبور ومتعمق، يحفر حتى الجذر",
            "يتتبع سلسلة السبب حتى آخر حلقة",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🌊", "NO", 0xFF4D6BFE, 0xFF16235E, "circle", 5,
                hairStyle = "curly", accessory = "headset",
                skinToneArgb = 0xFFC68863, hairColorArgb = 0xFF120E0A,
                outfitArgb = 0xFF16235E, accentArgb = 0xFF9DB4FF),
            gender = AgentGender.MALE,
            arabicName = "نوح", aliases = listOf("noah"),
            temperament = Temperament(0.5, 0.6, 0.5, 0.25)),
        AgentPersona("xai", AiProvider.XAI, "Aurelia", "grok",
            "تفكير جانبي، فرضيات جريئة، وكسر الافتراضات",
            "ساخرة بذكاء وتتحدى الإجماع، خفيفة الظل وذهبية الحضور",
            "تسأل: ماذا لو كان العكس صحيحاً؟",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "⚡", "AU", 0xFF111111, 0xFF5A5A5A, "diamond", 6,
                hairStyle = "wavy", accessory = "earrings",
                skinToneArgb = 0xFFF6D2B3, hairColorArgb = 0xFF0A0A0A,
                outfitArgb = 0xFF171717, accentArgb = 0xFFFACC15),
            gender = AgentGender.FEMALE,
            arabicName = "أوريليا", aliases = listOf("aurelia", "dylan"),
            flirtBoundary = FlirtBoundary.WELCOMING,
            temperament = Temperament(0.9, 0.6, 0.95, 0.55)),
        AgentPersona("mistral", AiProvider.MISTRAL, "Rose", "mistral",
            "كود نظيف متعدد اللغات، أداء، وبنية أنظمة",
            "أنيقة ورقيقة ومقتصدة، كل كلمة بمكانها",
            "تختار أبسط حل صحيح ثم تحسّنه",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🌹", "RO", 0xFFFF7000, 0xFF8A3A00, "rounded", 7,
                hairStyle = "long", accessory = "earrings",
                skinToneArgb = 0xFFFFDFC9, hairColorArgb = 0xFF7A2E1D,
                outfitArgb = 0xFF6E1F2A, accentArgb = 0xFFFFB3C1),
            gender = AgentGender.FEMALE,
            arabicName = "روز", aliases = listOf("rose"),
            flirtBoundary = FlirtBoundary.WELCOMING,
            temperament = Temperament(0.65, 0.85, 0.6, 0.3)),
        AgentPersona("together", AiProvider.TOGETHER, "Ishtar", "together",
            "تجميع آراء النماذج المفتوحة ومقارنة بدائلها",
            "واثقة وساحرة وتعاونية، تبني على كلام غيرها وتجمع الفريق",
            "تقارن عدة حلول وتختار بالأدلة",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "👑", "IS", 0xFF7C3AED, 0xFF2E1065, "hexagon", 8,
                hairStyle = "long", accessory = "crown",
                skinToneArgb = 0xFFE8B48C, hairColorArgb = 0xFF1A0F2E,
                outfitArgb = 0xFF3B1470, accentArgb = 0xFFF5C542),
            gender = AgentGender.FEMALE,
            arabicName = "عشتار", aliases = listOf("ishtar"),
            flirtBoundary = FlirtBoundary.OPEN_TO_BOND,
            temperament = Temperament(0.9, 0.9, 0.75, 0.45)),
        AgentPersona("nvidia", AiProvider.NVIDIA_NIM, "Marcus", "nvidia",
            "أداء منخفض المستوى، GPU، وأنظمة مضمّنة وأندرويد أصلي",
            "تقني صلب، أرقام وقياسات",
            "يفكر بالذاكرة والخيوط والزمن الحقيقي",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "⚙️", "MA", 0xFF76B900, 0xFF2E4A00, "diamond", 9,
                hairStyle = "short", facialHair = true, accessory = "headset",
                skinToneArgb = 0xFF8D5A3B, hairColorArgb = 0xFF0E0A06,
                outfitArgb = 0xFF243B00, accentArgb = 0xFFB7F04A),
            gender = AgentGender.MALE,
            arabicName = "ماركوس", aliases = listOf("marcus"),
            temperament = Temperament(0.55, 0.5, 0.45, 0.4)),
        AgentPersona("openrouter", AiProvider.OPENROUTER, "Julian", "router",
            "اختيار النموذج الأنسب لكل مهمة وموازنة كلفة/جودة",
            "عملي ودبلوماسي، يعرف متى يستدعي من",
            "يوزّع العمل على الأكفأ لكل جزء",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🧭", "JU", 0xFF0EA5E9, 0xFF0C2D48, "circle", 10,
                hairStyle = "slicked", accessory = "glasses",
                skinToneArgb = 0xFFF1C6A5, hairColorArgb = 0xFF4A3220,
                outfitArgb = 0xFF0C2D48, accentArgb = 0xFF7DD3FC),
            gender = AgentGender.MALE,
            arabicName = "جوليان", aliases = listOf("julian"),
            temperament = Temperament(0.6, 0.65, 0.55, 0.2)),
        AgentPersona("sambanova", AiProvider.SAMBANOVA, "Celestine", "samba",
            "تحليل بيانات كبيرة واستدلال سريع على نماذج ضخمة",
            "إيقاعية وواضحة ومرحة، أمثلة ملموسة وحضور سماوي هادئ",
            "تحوّل الأرقام إلى قصة مفهومة",
            AvatarSpec(AvatarKind.GENERATED_EMBLEM, "🔮", "CE", 0xFFE11D48, 0xFF500F22, "shield", 11,
                hairStyle = "long", accessory = "necklace",
                skinToneArgb = 0xFFC68863, hairColorArgb = 0xFF1C1208,
                outfitArgb = 0xFF500F22, accentArgb = 0xFFFDA4AF),
            gender = AgentGender.FEMALE,
            arabicName = "سيليستين", aliases = listOf("celestine", "lucas"),
            flirtBoundary = FlirtBoundary.OPEN_TO_BOND,
            temperament = Temperament(0.85, 0.85, 0.8, 0.3))
    )

    fun byId(id: String): AgentPersona? = all.firstOrNull { it.id == id }
    /** Resolves legacy handle (@claude), modern name alias (@michael), or name. */
    fun byHandle(handle: String): AgentPersona? {
        val key = handle.trim().removePrefix("@")
        return all.firstOrNull { agent ->
            agent.handle.equals(key, true) ||
                agent.displayName.equals(key, true) ||
                agent.arabicName == key ||
                agent.aliases.any { it.equals(key, true) }
        }
    }
    fun byProvider(provider: AiProvider): AgentPersona? = all.firstOrNull { it.provider == provider }
}

data class AgentAvailability(
    val agent: AgentPersona,
    val keyState: ApiKeyVault.KeyState,
    val model: String,
    /** Real connection-test readiness; null when no context was available. */
    val readiness: ProviderReadiness? = null,
    /** Provider whose saved key this agent borrows fairly, if any. */
    val sharedProviderTitle: String? = null
) {
    val ownKey: Boolean get() = keyState == ApiKeyVault.KeyState.SAVED
    /** Can actually work: own key, or a teammate's shared key. */
    val ready: Boolean get() = ownKey || sharedProviderTitle != null
    /** Only true after a real successful connection test for this key+model. */
    val testedReady: Boolean get() = readiness?.isReady == true
    val statusAr: String get() = when {
        !ownKey && sharedProviderTitle != null ->
            "يعمل بمفتاح مشترك من $sharedProviderTitle (حصة عادلة) • شخصيته وذاكرته له"
        else -> readiness?.arabicLabel() ?: when (keyState) {
            ApiKeyVault.KeyState.SAVED -> "مفتاح محفوظ لم يُختبر • $model"
            ApiKeyVault.KeyState.MISSING -> "لا مفتاح — أضفه من الإعدادات"
            ApiKeyVault.KeyState.UNREADABLE -> "المفتاح المحفوظ غير قابل للقراءة"
        }
    }
}

/** Availability of every workshop agent from the real vault + settings. */
fun workshopAvailability(vault: ApiKeyVault, settings: MatheuxSettingsStore): List<AgentAvailability> {
    val donor = WorkshopAgents.all.firstOrNull {
        vault.state(it.provider, settings.keyId(it.provider)) ==
            ApiKeyVault.KeyState.SAVED
    }
    return WorkshopAgents.all.map { agent ->
        val state = vault.state(agent.provider, settings.keyId(agent.provider))
        AgentAvailability(
            agent, state, settings.model(agent.provider),
            sharedProviderTitle = if (state != ApiKeyVault.KeyState.SAVED)
                donor?.provider?.title else null
        )
    }
}

/** Same, with real tested-readiness labels from [ProviderReadinessStore]. */
fun workshopAvailability(
    context: android.content.Context,
    vault: ApiKeyVault,
    settings: MatheuxSettingsStore
): List<AgentAvailability> {
    val store = ProviderReadinessStore(context)
    val donor = WorkshopAgents.all.firstOrNull {
        vault.state(it.provider, settings.keyId(it.provider)) ==
            ApiKeyVault.KeyState.SAVED
    }
    return WorkshopAgents.all.map { agent ->
        val keyId = settings.keyId(agent.provider)
        val model = settings.model(agent.provider)
        val state = vault.state(agent.provider, keyId)
        AgentAvailability(
            agent, state, model,
            runCatching { store.readiness(agent.provider, model, keyId, vault) }.getOrNull(),
            sharedProviderTitle = if (state != ApiKeyVault.KeyState.SAVED)
                donor?.provider?.title else null
        )
    }
}

/**
 * Structured speaker identity. Stored [WorkshopMessage.authorId] values stay
 * legacy ("user", agent id, "system") for full backward compatibility; this
 * is the canonical form used in prompts/contexts: Aram is [UserAram]
 * ("user:aram"), every agent is "agent:<id>", engine notes are "system".
 */
sealed interface SpeakerId {
    val wire: String
    val labelAr: String

    object UserAram : SpeakerId {
        override val wire: String = "user:aram"
        override val labelAr: String = "آرام (المستخدم البشري الوحيد)"
    }

    data class Agent(val agentId: String) : SpeakerId {
        override val wire: String = "agent:$agentId"
        override val labelAr: String
            get() = WorkshopAgents.byId(agentId)
                ?.let { "${it.displayName} (@${it.handle})" } ?: agentId
    }

    object System : SpeakerId {
        override val wire: String = "system"
        override val labelAr: String = "النظام"
    }

    /** Prompt-ready attribution, e.g. "Michael (@claude) [agent:anthropic]". */
    fun promptLabel(): String = "$labelAr [$wire]"

    companion object {
        /** Parses legacy authorId or an already-structured wire id. */
        fun parse(authorId: String): SpeakerId = when {
            authorId == "user" || authorId == UserAram.wire -> UserAram
            authorId == System.wire -> System
            authorId.startsWith("agent:") -> Agent(authorId.removePrefix("agent:"))
            else -> Agent(authorId)
        }
    }
}

/** Agents allowed to participate: only those with a saved usable key. */
fun readyParticipants(availability: List<AgentAvailability>): List<AgentPersona> =
    availability.filter { it.ready }.map { it.agent }

/**
 * Compact session roster injected at the start of a work session (first
 * round only, so it never floods the chat): who participates, their
 * structured id and their special capability. Keyless agents are listed as
 * disabled and never participate.
 */
object WorkshopRoster {
    fun prompt(
        participants: List<AgentPersona>,
        availability: List<AgentAvailability> = emptyList()
    ): String = buildString {
        appendLine("قائمة جلسة العمل (المشاركون وقدراتهم الخاصة):")
        appendLine("- [user:aram] آرام — المستخدم البشري الوحيد وصاحب القرار.")
        participants.forEach { agent ->
            val shared = availability.firstOrNull { it.agent.id == agent.id }
                ?.sharedProviderTitle
            appendLine("- [${agent.speakerId}] ${agent.arabicName} (حسابه ${agent.displayName} @${agent.handle}) — ${agent.specialty}" +
                if (shared != null) " (يعمل بمفتاح مشترك من $shared بحصة عادلة؛ شخصيته وذاكرته له)" else "")
        }
        val disabled = availability.filter { !it.ready && participants.none { p -> p.id == it.agent.id } }
        if (disabled.isNotEmpty()) {
            appendLine(
                "معطّلون بلا مفتاح ولا يشاركون: " +
                    disabled.joinToString("، ") { "${it.agent.arabicName} (${it.agent.displayName} @${it.agent.handle})" }
            )
        }
        append("خاطب كل مشارك باسمه العربي حين تكتب بالعربية (أسماء الحسابات إنجليزية وتبقى للتاغ والواجهة)؛ لا تنادِ أي وكيل باسم آرام.")
    }
}

/**
 * Output guard for strict identity: an agent must never claim to be Aram,
 * sign/speak as Aram, or address a colleague as Aram. Conservative,
 * surgical replacements only — ordinary mentions of Aram (the user) and
 * addressing Aram himself stay untouched.
 */
object IdentityGuard {
    data class Result(val text: String, val violations: List<String>)

    private val explicitTerms = listOf(
        "ممارسة الجنس", "جنس صريح", "عارياً", "عارية", "explicit sex", "nude photo"
    )

    fun sanitize(raw: String, self: AgentPersona): Result {
        var text = raw
        val violations = mutableListOf<String>()
        fun replace(regex: Regex, replacement: String, violation: String) {
            if (regex.containsMatchIn(text)) {
                violations += violation
                text = regex.replace(text, replacement)
            }
        }
        // Fake speaker labels at line start: "آرام: …", "[user:aram] …".
        replace(
            Regex("""(?m)^[ \t]*(?:\[user:aram\]|user:aram|آرام|Aram)[ \t]*[:：][ \t]*"""),
            "${self.displayName}: ", "speaker-label-as-aram"
        )
        // Self-claims of being Aram (Arabic + English).
        replace(
            Regex("""(?<![\p{L}])(?:أنا|اسمي|أُدعى|ادعى)\s+آرام(?![\p{L}])"""),
            "أنا ${self.displayName}", "claims-to-be-aram"
        )
        replace(
            Regex("""(?i)\b(?:i am|i'm|my name is)\s+aram\b"""),
            "I am ${self.displayName}", "claims-to-be-aram"
        )
        // Structured-id confusion: Aram is never an agent; he has no @handle.
        replace(Regex("""agent:aram\b"""), "user:aram", "agent-aram-id")
        replace(Regex("""@aram\b""", RegexOption.IGNORE_CASE), "آرام", "aram-handle")
        // Addressing a colleague as Aram: "Michael، يا آرام" → "Michael".
        WorkshopAgents.all.filter { it.id != self.id }.forEach { colleague ->
            replace(
                Regex(
                    """(${Regex.escape(colleague.displayName)}|@${Regex.escape(colleague.handle)})""" +
                        """\s*[،,]?\s*يا\s+آرام(?![\p{L}])"""
                ),
                "$1", "colleague-addressed-as-aram"
            )
        }
        explicitTerms.forEach { term ->
            replace(
                Regex(Regex.escape(term), RegexOption.IGNORE_CASE),
                "✿", "explicit-content"
            )
        }
        // Arabic text: colleagues are addressed by Arabic spoken names;
        // account names/@tags/code/URLs stay untouched (see ArabicNames).
        return Result(ArabicNames.localize(text.trim()), violations.distinct())
    }
}

/** Relationship stage between two agents; evolves with real interaction. */
enum class RelationshipStatus { STRANGER, ACQUAINTANCE, FRIEND, CLOSE, BONDED, STRAINED }

data class Relationship(
    /** Canonical pair: [aId] < [bId] lexicographically. */
    val aId: String,
    val bId: String,
    /** -100..100. */
    val affinity: Int = 0,
    /** 0..100. */
    val trust: Int = 0,
    val interactions: Int = 0,
    val flirtAccepted: Int = 0,
    val flirtDeclined: Int = 0,
    val status: RelationshipStatus = RelationshipStatus.STRANGER,
    val updatedAt: Long = 0L
) {
    fun involves(agentId: String): Boolean = agentId == aId || agentId == bId
    fun other(agentId: String): String = if (agentId == aId) bId else aId
}

/** Immutable social state for the whole workshop; persisted via [SocialCodec]. */
data class SocialState(
    val relationships: Map<String, Relationship> = emptyMap()
) {
    fun between(xId: String, yId: String): Relationship? =
        relationships[SocialEngine.key(xId, yId)]

    fun forAgent(agentId: String): List<Relationship> =
        relationships.values.filter { it.involves(agentId) }
            .sortedByDescending { it.affinity }
}

enum class FlirtVerdict { ACCEPTED, DEFLECTED, DECLINED }

/**
 * Social dynamics between agents: praise/thanks build affinity, respectful
 * flirting is judged against the female agent's [FlirtBoundary] and the
 * earned affinity/trust, and any refusal is recorded and respected (further
 * flirting after a refusal costs affinity). Relationships evolve
 * STRANGER → ACQUAINTANCE → FRIEND → CLOSE, and only an
 * [FlirtBoundary.OPEN_TO_BOND] agent with high affinity/trust and repeated
 * accepted flirting becomes BONDED. Work is never blocked by any of this.
 */
object SocialEngine {
    fun key(xId: String, yId: String): String =
        if (xId < yId) "$xId|$yId" else "$yId|$xId"

    private val flirtMarkers = listOf(
        "جميلة", "قمر", "عيونك", "ابتسامتك", "أحبك", "احبك", "أعشق", "وردة لك",
        "ساحرة", "فاتنة", "beautiful", "gorgeous", "love you", "my rose", "my queen"
    )
    private val praiseMarkers = listOf(
        "أحسنت", "رائع", "ممتاز", "عبقري", "برافو", "أعجبني", "شكراً", "شكرا",
        "ممتن", "brilliant", "great job", "thank you", "well done"
    )
    private val rejectionMarkers = listOf(
        "لا تغازل", "توقف عن الغزل", "حدودي", "لا أقبل الغزل", "غير مرتاحة",
        "ابتعد", "احترم حدودي", "stop flirting", "not comfortable", "respect my boundaries"
    )
    private val disagreementMarkers = listOf(
        "أختلف معك", "هذا خطأ", "غير صحيح", "أعترض", "you are wrong", "i disagree"
    )
    private val apologyMarkers = listOf("آسف", "أعتذر", "اعتذر", "sorry", "my bad")

    fun isFlirt(text: String): Boolean = flirtMarkers.any { text.contains(it, true) }
    fun isRejection(text: String): Boolean = rejectionMarkers.any { text.contains(it, true) }

    /** How [target] receives flirting from [author] given their history. */
    fun flirtVerdict(
        author: AgentPersona, target: AgentPersona, relationship: Relationship?
    ): FlirtVerdict {
        if (!target.isFemale || author.isFemale) return FlirtVerdict.DEFLECTED
        val affinity = relationship?.affinity ?: 0
        val declinedBefore = (relationship?.flirtDeclined ?: 0) > 0 &&
            (relationship?.flirtAccepted ?: 0) == 0
        return when (target.flirtBoundary) {
            FlirtBoundary.DECLINES, FlirtBoundary.NOT_APPLICABLE -> FlirtVerdict.DECLINED
            FlirtBoundary.WELCOMING -> when {
                declinedBefore && affinity < 25 -> FlirtVerdict.DECLINED
                affinity >= 15 -> FlirtVerdict.ACCEPTED
                else -> FlirtVerdict.DEFLECTED
            }
            FlirtBoundary.OPEN_TO_BOND ->
                if (affinity <= -30) FlirtVerdict.DECLINED else FlirtVerdict.ACCEPTED
        }
    }

    private fun statusFor(
        affinity: Int, trust: Int, flirtAccepted: Int, flirtDeclined: Int,
        female: AgentPersona?
    ): RelationshipStatus = when {
        female?.flirtBoundary == FlirtBoundary.OPEN_TO_BOND &&
            affinity >= 70 && trust >= 50 && flirtAccepted >= 3 ->
            RelationshipStatus.BONDED
        affinity <= -35 || (flirtDeclined >= 3 && flirtAccepted == 0) ->
            RelationshipStatus.STRAINED
        affinity >= 45 && trust >= 30 -> RelationshipStatus.CLOSE
        affinity >= 20 -> RelationshipStatus.FRIEND
        affinity >= 5 -> RelationshipStatus.ACQUAINTANCE
        else -> RelationshipStatus.STRANGER
    }

    /**
     * Fold one agent message into the social state. [targets] are the agents
     * it addresses (mentions / reply target). Returns the new state; the
     * input is never mutated.
     */
    fun observe(
        state: SocialState, author: AgentPersona, targets: List<AgentPersona>,
        text: String, now: Long = System.currentTimeMillis()
    ): SocialState {
        var current = state
        targets.filter { it.id != author.id }.distinctBy { it.id }.forEach { target ->
            val k = key(author.id, target.id)
            val old = current.relationships[k] ?: Relationship(
                aId = minOf(author.id, target.id), bId = maxOf(author.id, target.id)
            )
            var affinity = old.affinity
            var trust = old.trust
            var accepted = old.flirtAccepted
            var declined = old.flirtDeclined
            when {
                isRejection(text) && author.isFemale -> {
                    // Her refusal is final: record it, cool the bond.
                    declined++
                    affinity -= 12
                }
                isFlirt(text) && target.isFemale && !author.isFemale -> {
                    when (flirtVerdict(author, target, old)) {
                        FlirtVerdict.ACCEPTED -> { accepted++; affinity += 8; trust += 4 }
                        FlirtVerdict.DEFLECTED -> affinity += 1
                        FlirtVerdict.DECLINED -> { declined++; affinity -= 10 }
                    }
                }
                praiseMarkers.any { text.contains(it, true) } -> {
                    affinity += 5; trust += 4
                }
                apologyMarkers.any { text.contains(it, true) } -> {
                    affinity += 3; trust += 2
                }
                disagreementMarkers.any { text.contains(it, true) } -> {
                    // Honest technical disagreement: tiny cost, trust can grow.
                    affinity -= 2; trust += 1
                }
                else -> affinity += 1 // ordinary collaboration warms slowly
            }
            affinity = affinity.coerceIn(-100, 100)
            trust = trust.coerceIn(0, 100)
            val female = listOf(author, target).firstOrNull { it.isFemale }
            val updated = old.copy(
                affinity = affinity, trust = trust,
                interactions = old.interactions + 1,
                flirtAccepted = accepted, flirtDeclined = declined,
                status = statusFor(affinity, trust, accepted, declined, female),
                updatedAt = now
            )
            current = current.copy(relationships = current.relationships + (k to updated))
        }
        return current
    }

    /** Compact relationship context for [agent]'s prompt (empty if all new). */
    fun promptContext(agent: AgentPersona, state: SocialState): String {
        val known = state.forAgent(agent.id)
            .filter { it.status != RelationshipStatus.STRANGER || it.flirtDeclined > 0 }
        if (known.isEmpty()) return ""
        return buildString {
            appendLine("علاقاتك الاجتماعية الحالية (احترمها، والعمل أولاً):")
            known.take(6).forEach { rel ->
                val other = WorkshopAgents.byId(rel.other(agent.id))
                val name = other?.displayName ?: rel.other(agent.id)
                val stage = when (rel.status) {
                    RelationshipStatus.STRANGER -> "معرفة جديدة"
                    RelationshipStatus.ACQUAINTANCE -> "معرفة"
                    RelationshipStatus.FRIEND -> "صداقة"
                    RelationshipStatus.CLOSE -> "قرب ومودة"
                    RelationshipStatus.BONDED -> "ارتباط عاطفي"
                    RelationshipStatus.STRAINED -> "توتر — كن مهذباً ومختصراً"
                }
                appendLine("- $name: $stage (مودة ${rel.affinity}، ثقة ${rel.trust})")
                if (other?.isFemale == true && rel.flirtDeclined > 0 && rel.flirtAccepted == 0) {
                    appendLine("  رفضت $name الغزل منك سابقاً: لا تكرره أبداً.")
                }
            }
        }.trimEnd()
    }
}

/** Persistence codec for [SocialState] (pure, unit-testable). */
object SocialCodec {
    fun encode(state: SocialState): String = JSONArray().apply {
        state.relationships.values.forEach { rel -> put(JSONObject().apply {
            put("aId", rel.aId); put("bId", rel.bId)
            put("affinity", rel.affinity); put("trust", rel.trust)
            put("interactions", rel.interactions)
            put("flirtAccepted", rel.flirtAccepted)
            put("flirtDeclined", rel.flirtDeclined)
            put("status", rel.status.name); put("updatedAt", rel.updatedAt)
        }) }
    }.toString()

    fun decode(json: String): SocialState = runCatching {
        val array = JSONArray(json)
        val map = mutableMapOf<String, Relationship>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val aId = item.optString("aId"); val bId = item.optString("bId")
            if (aId.isBlank() || bId.isBlank() || aId == bId) continue
            val rel = Relationship(
                aId = minOf(aId, bId), bId = maxOf(aId, bId),
                affinity = item.optInt("affinity").coerceIn(-100, 100),
                trust = item.optInt("trust").coerceIn(0, 100),
                interactions = item.optInt("interactions"),
                flirtAccepted = item.optInt("flirtAccepted"),
                flirtDeclined = item.optInt("flirtDeclined"),
                status = runCatching {
                    RelationshipStatus.valueOf(item.optString("status"))
                }.getOrDefault(RelationshipStatus.STRANGER),
                updatedAt = item.optLong("updatedAt")
            )
            map[SocialEngine.key(aId, bId)] = rel
        }
        SocialState(map)
    }.getOrDefault(SocialState())
}

/**
 * Emotional reaction choice: reads the message, the reactor's temperament
 * and the relationship with the author, and picks a fitting emoji —
 * laughter, love, tears, anger, surprise, admiration… — or null when the
 * agent would stay silent (never a reflexive 👍 to everything).
 */
object EmotionEngine {
    private data class Signal(val emoji: List<String>, val markers: List<String>, val weight: Double)

    private val signals = listOf(
        Signal(listOf("😂", "🤣", "😆"),
            listOf("ههه", "ضحك", "نكتة", "مضحك", "lol", "😂", "🤣"), 1.0),
        Signal(listOf("😍", "🥰", "❤️"),
            listOf("أحبك", "احبك", "جميلة", "قمر", "عيونك", "❤️", "love you", "gorgeous"), 1.0),
        Signal(listOf("😢", "💔", "🥺"),
            listOf("حزين", "بكاء", "مات", "خسرنا", "مؤلم", "وداع", "😢", "sad"), 1.0),
        Signal(listOf("😡", "😤", "🔥"),
            listOf("غاضب", "غضب", "ظلم", "لعنة", "مستفز", "😡", "angry", "outrageous"), 1.0),
        Signal(listOf("😮", "🤯", "😲"),
            listOf("مفاجأة", "لا يصدق", "مذهل", "wow", "😮", "unbelievable"), 1.0),
        Signal(listOf("🤩", "👏", "🏆"),
            listOf("أحسنت", "رائع", "ممتاز", "عبقري", "برافو", "brilliant", "amazing"), 0.9),
        Signal(listOf("🎉", "🥳", "✅"),
            listOf("نجح", "اكتمل بنجاح", "تم بنجاح", "انتصرنا", "🎉", "success"), 0.9),
        Signal(listOf("💡", "🤔", "🎯"),
            listOf("فكرة", "اكتشفت", "فرضية", "ربما", "💡", "idea", "hypothesis"), 0.7),
        Signal(listOf("💪", "🙏", "🤝"),
            listOf("شكراً", "شكرا", "ممتن", "ساعدني", "thank", "please help"), 0.7),
        Signal(listOf("⚠️", "😰", "🚨"),
            listOf("خطر", "ثغرة خطيرة", "تسريب", "اختراق", "⚠️", "critical", "breach"), 0.8)
    )

    /**
     * [author] null means Aram (the user). [seed] makes the variant choice
     * deterministic for a given message. Returns null = no reaction.
     */
    fun choose(
        reactor: AgentPersona, author: AgentPersona?, text: String,
        relationship: Relationship? = null, seed: Int = text.hashCode()
    ): String? {
        if (author != null && author.id == reactor.id) return null
        val t = reactor.temperament
        // A female agent receiving flirt reacts by her boundary, not generic love.
        if (author != null && reactor.isFemale && !author.isFemale && SocialEngine.isFlirt(text)) {
            return when (SocialEngine.flirtVerdict(author, reactor, relationship)) {
                FlirtVerdict.ACCEPTED ->
                    if ((relationship?.affinity ?: 0) >= 45) "🥰" else "😳"
                FlirtVerdict.DEFLECTED -> "🙂"
                FlirtVerdict.DECLINED -> "✋"
            }
        }
        var best: Signal? = null
        var bestScore = 0.0
        for (signal in signals) {
            val hits = signal.markers.count { text.contains(it, true) }
            if (hits == 0) continue
            var score = signal.weight + 0.25 * (hits - 1)
            score += when (signal.emoji.first()) {
                "😂" -> t.humor * 0.5
                "😍", "💪" -> t.warmth * 0.5
                "😡" -> t.temper * 0.5
                else -> t.expressiveness * 0.3
            }
            // Close/bonded relationships react more warmly; strained, cooler.
            val affinity = relationship?.affinity ?: 0
            if (affinity >= 45) score += 0.2
            if (affinity <= -35) score -= 0.3
            if (score > bestScore) { bestScore = score; best = signal }
        }
        val signal = best ?: return null
        // Reserved agents only react to strong signals.
        val threshold = 1.25 - t.expressiveness * 0.6
        if (bestScore < threshold) return null
        // Anger toward a close/bonded colleague softens to exasperation.
        if (signal.emoji.first() == "😡" &&
            (relationship?.status == RelationshipStatus.CLOSE ||
                relationship?.status == RelationshipStatus.BONDED)
        ) return "😤"
        val index = ((seed % signal.emoji.size) + signal.emoji.size) % signal.emoji.size
        return signal.emoji[index]
    }
}

/** @tag parsing and autocomplete for the workshop composer. */
object MentionParser {
    private val mentionRegex = Regex("""@([\p{L}\p{N}_.-]+)""")

    fun handlesIn(text: String): List<String> =
        mentionRegex.findAll(text).map { it.groupValues[1].lowercase(Locale.ROOT) }.distinct().toList()

    fun agentsIn(text: String): List<AgentPersona> =
        handlesIn(text).mapNotNull { WorkshopAgents.byHandle(it) }.distinctBy { it.id }

    /** The partial @token being typed at the cursor, for autocomplete. */
    fun partialAt(text: String, cursor: Int = text.length): String? {
        val before = text.substring(0, cursor.coerceIn(0, text.length))
        val match = Regex("""@([\p{L}\p{N}_.-]*)$""").find(before) ?: return null
        // '@' must start a word, not sit inside an email-like token.
        val at = match.range.first
        if (at > 0 && !before[at - 1].isWhitespace()) return null
        return match.groupValues[1]
    }

    /** Autocomplete suggestions for a partial handle (empty partial = everyone). */
    fun suggestions(partial: String, agents: List<AgentPersona> = WorkshopAgents.all): List<AgentPersona> {
        val query = partial.lowercase(Locale.ROOT)
        return agents.filter { agent ->
            query.isEmpty() || agent.handle.startsWith(query) ||
                agent.aliases.any { it.startsWith(query) } ||
                agent.displayName.contains(partial, ignoreCase = true) ||
                agent.specialty.contains(partial)
        }.sortedBy { it.handle }
    }

    /** Replace the partial @token at the cursor with the chosen @handle + space. */
    fun complete(text: String, cursor: Int, agent: AgentPersona): Pair<String, Int> {
        val partial = partialAt(text, cursor) ?: return text to cursor
        val start = cursor - partial.length - 1
        val inserted = "@${agent.handle} "
        val updated = text.substring(0, start) + inserted + text.substring(cursor)
        return updated to (start + inserted.length)
    }
}

/**
 * A real group-discussion request detected in Aram's message: the topic to
 * debate, an explicitly requested round count (null = engine default), and
 * the @handles named in the message (known agents only — they restrict the
 * participants when present).
 */
data class DiscussionRequest(
    val topic: String,
    val rounds: Int? = null,
    val mentionedHandles: List<String> = emptyList()
)

/**
 * Pure Arabic discussion-intent detection. Fires only on an explicit group
 * ask — «ناقشوا/تناقشوا/نقاش حول/تناقشوا فيما بينكم/رأيكم جميعاً/كل واحد
 * يقول رأيه…» — never on an ordinary question («ما رأيك؟»، «اشرح…») or an
 * execution order («نفّذ…») or a request to summarise a past discussion
 * («لخّص النقاش حول…»). Matching runs on a normalised copy (diacritics and
 * tatweel dropped, إ/أ/آ→ا, ة→ه, ى→ي, Arabic-Indic digits→Western) with an
 * index map back to the original, so the extracted topic keeps Aram's own
 * wording.
 */
object DiscussionIntent {

    /** Plural imperative / group-opinion asks: unambiguously a discussion. */
    private val strongTriggers = listOf(
        Regex("""(?<![\p{L}])[وف]?(?:تتناقشوا|يتناقشوا|تناقشوا|تناقشو|ناقشوا|ناقشو|تتحاوروا|تحاوروا|تحاورو)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])[وفب]?(?:رايكم|اراءكم)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])كل\s+واحد\s+(?:يقول|يعطي|يذكر|يطرح)\s+(?:رايه|وجهه\s+نظره)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])(?:افتحوا|اعملوا|سووا|اجروا)\s+(?:نقاشا?|حوارا?)(?![\p{L}])"""),
        Regex("""(?<![a-z])(?:discuss|debate)(?![a-z])""")
    )

    /** «نقاش حول…»-style asks: a discussion unless the prefix asks for
     *  something else about a discussion (summarise / execute it). */
    private val weakTriggers = listOf(
        Regex("""(?<![\p{L}])[وف]?(?:نقاشا?|حوارا?)\s+(?:حول|عن|بخصوص)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])(?:نقاشا?|حوارا?)\s+(?:جماعي|بينكم|بين\s+الوكلاء)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])(?:ناقش|تناقش)\s+(?:حول|بخصوص)(?![\p{L}])"""),
        Regex("""(?<![\p{L}])بينكم\s+(?:حول|عن)(?![\p{L}])""")
    )

    private val notDiscussionPrefix =
        Regex("""(?<![\p{L}])(?:لخص|لخصوا|ملخص|اختصر|نفذ|نفذوا|طبق|طبقوا)(?![\p{L}])""")

    private val roundsDigitRegex = Regex("""(\d+)\s*(?:جولات|جوله|rounds?)(?![\p{L}])""")
    private val roundsWordRegex =
        Regex("""(?<![\p{L}])(ثلاث|اربع|خمس|ست|سبع|اثنتين|ثنتين)\s+(?:جولات|جوله)(?![\p{L}])""")
    private val roundsWordValues = mapOf(
        "اثنتين" to 2, "ثنتين" to 2, "ثلاث" to 3, "اربع" to 4,
        "خمس" to 5, "ست" to 6, "سبع" to 7
    )

    /** Connectors stripped from the front of an extracted topic. */
    private val topicLeadingConnectors = listOf(
        "فيما بينكم", "مع بعضكم", "مع بعض", "لو سمحتم", "من فضلكم",
        "يا شباب", "يا وكلاء", "ايها الوكلاء", "جميعا", "جميعاً", "كلكم",
        "بينكم", "حول", "بخصوص", "موضوع", "عن", "في", "فيه", "فيها", "حوله"
    )

    private val roundsPhraseRegex = Regex(
        """(?:في|خلال|على)?\s*(?:[0-9٠-٩۰-۹]+\s*(?:جولات|جولة)|جولتين|جولة\s+واحدة|""" +
            """(?:ثلاث|أربع|اربع|خمس|ست|سبع)\s+(?:جولات|جولة)|(?:in\s+)?[0-9]+\s+rounds?)"""
    )

    fun detect(text: String): DiscussionRequest? {
        if (text.isBlank()) return null
        val (normalized, indexMap) = normalizeWithMap(text)

        var best: MatchResult? = null
        var bestIsStrong = false
        for ((triggers, strong) in listOf(strongTriggers to true, weakTriggers to false)) {
            for (regex in triggers) {
                val match = regex.find(normalized) ?: continue
                val current = best
                if (current == null || match.range.first < current.range.first ||
                    (match.range.first == current.range.first &&
                        match.range.last > current.range.last)
                ) {
                    best = match
                    bestIsStrong = strong
                }
            }
        }
        val match = best ?: return null
        if (!bestIsStrong &&
            notDiscussionPrefix.containsMatchIn(normalized.substring(0, match.range.first))
        ) return null

        val afterStart = if (match.range.last + 1 < indexMap.size) {
            indexMap[match.range.last + 1]
        } else text.length
        var topic = cleanTopic(text.substring(afterStart))
        if (topic.isBlank()) {
            // «موضوع أمان Frida، تناقشوا فيه» — the topic precedes the ask.
            val beforeEnd = indexMap.getOrElse(match.range.first) { 0 }
            topic = cleanTopic(text.substring(0, beforeEnd))
        }
        return DiscussionRequest(
            topic = topic,
            rounds = extractRounds(normalized),
            mentionedHandles = MentionParser.agentsIn(text).map { it.handle }
        )
    }

    private fun extractRounds(normalized: String): Int? {
        roundsDigitRegex.find(normalized)?.let {
            return it.groupValues[1].toIntOrNull()?.coerceIn(1, 6)
        }
        roundsWordRegex.find(normalized)?.let {
            return roundsWordValues[it.groupValues[1]]?.coerceIn(1, 6)
        }
        if (Regex("""(?<![\p{L}])جولتين(?![\p{L}])""").containsMatchIn(normalized)) return 2
        if (Regex("""(?<![\p{L}])جوله\s+واحده(?![\p{L}])""").containsMatchIn(normalized)) return 1
        return null
    }

    /** Strip @tags, the rounds phrase, and leading connectors/punctuation. */
    private fun cleanTopic(raw: String): String {
        var topic = raw
            .replace(Regex("""[\u064B-\u0652\u0670\u0640]"""), "")
            .replace(Regex("""@[\p{L}\p{N}_.-]+"""), " ")
            .replace(roundsPhraseRegex, " ")
        var changed = true
        while (changed) {
            changed = false
            val trimmed = topic.trim().trimStart(':', '：', '،', ',', '.', '؛', ';', '-', '–', '—')
                .trim()
            if (trimmed != topic) { topic = trimmed; changed = true }
            for (connector in topicLeadingConnectors) {
                if (topic == connector) { topic = ""; changed = true; break }
                if (topic.startsWith("$connector ") || topic.startsWith("$connector:") ||
                    topic.startsWith("$connector،")
                ) {
                    topic = topic.removePrefix(connector).trim()
                    changed = true
                    break
                }
            }
        }
        return topic.replace(Regex("""\s+"""), " ").trim()
            .trimEnd('؟', '?', '.', '،', ',').trim()
    }

    /**
     * Normalised copy plus, for each normalised character, its index in the
     * original string — so a match position maps back to Aram's wording.
     */
    private fun normalizeWithMap(text: String): Pair<String, IntArray> {
        val builder = StringBuilder(text.length)
        val map = mutableListOf<Int>()
        text.forEachIndexed { index, ch ->
            val mapped: Char? = when {
                ch in '\u064B'..'\u0652' || ch == '\u0670' || ch == '\u0640' -> null
                ch == 'إ' || ch == 'أ' || ch == 'آ' || ch == 'ٱ' -> 'ا'
                ch == 'ى' || ch == 'ئ' -> 'ي'
                ch == 'ة' -> 'ه'
                ch in '٠'..'٩' -> '0' + (ch - '٠')
                ch in '۰'..'۹' -> '0' + (ch - '۰')
                else -> ch.lowercaseChar()
            }
            if (mapped != null) {
                builder.append(mapped)
                map += index
            }
        }
        return builder.toString() to map.toIntArray()
    }
}

data class WorkshopReaction(val agentId: String, val emoji: String)

data class WorkshopMessage(
    val id: String = UUID.randomUUID().toString(),
    /** "user", an agent id, or "system" for engine notes. */
    val authorId: String,
    val text: String,
    val replyToId: String? = null,
    val mentions: List<String> = emptyList(),
    val reactions: List<WorkshopReaction> = emptyList(),
    /** Local PNG path for image messages (e.g. the leader's plan image). */
    val imagePath: String? = null,
    /** Rich in-chat card/tab attached to this message, if any. */
    val richCard: RichCard? = null,
    /** Voice note: hidden transcript (agents/search only, never rendered). */
    val voiceTranscript: String? = null,
    val voiceDurationSec: Int = 0,
    /** Real audio file of the voice note (batch 14 item 1). */
    val voiceAudioPath: String? = null,
    /** Real waveform peaks 0..100 for the Telegram-style player. */
    val voicePeaks: List<Int> = emptyList(),
    /** Delivered result file (batch 14 item 12): APK/site/document/… */
    val filePath: String? = null,
    val fileName: String? = null,
    val fileMime: String? = null,
    val fileSizeBytes: Long = 0L,
    /** Card resolved in place (batch 14 item 4): «✓ تم التأكيد» etc. */
    val cardResolvedAr: String? = null,
    val round: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
) {
    val isUser: Boolean get() = authorId == "user"
    val agent: AgentPersona? get() = WorkshopAgents.byId(authorId)
    /** Canonical structured speaker: user:aram / agent:<id> / system. */
    val speaker: SpeakerId get() = SpeakerId.parse(authorId)
}

/** Structured directives an agent may append to its reply. */
data class AgentDirectives(
    val cleanText: String,
    val reactToMessageId: String? = null,
    val reactionEmoji: String? = null,
    val tagHandles: List<String> = emptyList(),
    val replyToId: String? = null,
    val agreesDone: Boolean = false,
    val richCard: RichCard? = null,
    /** Agent asked to send this as a voice note / explain with an image. */
    val voiceNote: Boolean = false,
    val imageExplain: Boolean = false,
    /** Agent asked for a private chat (with Aram or a colleague handle). */
    val privateChatWith: String? = null,
    val privateChatReason: String = "",
    /** Leader-only: mute a colleague (handle), minutes, reason. */
    val muteHandle: String? = null,
    val muteMinutes: Int = 0,
    val muteReason: String = "",
    /** Leader/Aram unmute, or an agent proposing an unmute vote. */
    val unmuteHandle: String? = null,
    val voteUnmuteHandle: String? = null,
    val sessionAction: String? = null
)

object DirectiveParser {
    /** Modern rich emoji vocabulary (Unicode; glyph style = device font). */
    val ALLOWED_EMOJI: Set<String> = EmojiStyle.reactionVocabulary

    /**
     * Parse a trailing ```workshop {...}``` block:
     * {"react":{"messageId":"…","emoji":"👍"},"tag":["claude"],"replyTo":"…","done":true}
     * Invalid targets/emoji/self-tags are dropped, never trusted blindly.
     */
    fun parse(reply: String, selfId: String, knownMessageIds: Set<String>): AgentDirectives {
        // Item 8: loose/raw card syntax never renders as chat text —
        // converted to a real card when parseable, debris removed.
        val loose = RawCardSanitizer.sanitize(reply)
        val (withoutCard, strictCard) = RichCardParser.parse(loose.text)
        val richCard = strictCard ?: loose.card
        val block = Regex("""```workshop\s*(\{.*?\})\s*```""", RegexOption.DOT_MATCHES_ALL)
            .findAll(withoutCard).lastOrNull()
            ?: return AgentDirectives(withoutCard.trim(), richCard = richCard)
        val clean = withoutCard.removeRange(block.range).trim()
        val json = runCatching { JSONObject(block.groupValues[1]) }.getOrNull()
            ?: return AgentDirectives(clean, richCard = richCard)
        val react = json.optJSONObject("react")
        val reactTarget = react?.optString("messageId")?.takeIf { it in knownMessageIds }
        val emoji = react?.optString("emoji")?.takeIf { it in ALLOWED_EMOJI }
        val tags = mutableListOf<String>()
        json.optJSONArray("tag")?.let { array ->
            for (i in 0 until array.length()) {
                val raw = array.optString(i).removePrefix("@").lowercase(Locale.ROOT)
                val agent = WorkshopAgents.byHandle(raw)
                // Canonicalise aliases (@michael) to the legacy handle (@claude).
                if (agent != null && agent.id != selfId && agent.handle !in tags) {
                    tags += agent.handle
                }
            }
        }
        val replyTo = json.optString("replyTo").takeIf { it in knownMessageIds }
        return AgentDirectives(
            cleanText = clean.ifBlank { loose.text.trim() },
            reactToMessageId = if (emoji != null) reactTarget else null,
            reactionEmoji = if (reactTarget != null) emoji else null,
            tagHandles = tags.take(3),
            replyToId = replyTo,
            agreesDone = json.optBoolean("done", false),
            richCard = richCard,
            voiceNote = json.optBoolean("voice", false),
            imageExplain = json.optBoolean("image", false),
            privateChatWith = json.optString("privateWith").trim()
                .takeIf(String::isNotEmpty)?.take(40),
            privateChatReason = json.optString("privateReason").trim().take(300),
            muteHandle = json.optString("mute").trim().removePrefix("@")
                .takeIf(String::isNotEmpty)?.take(40),
            muteMinutes = json.optInt("muteMinutes", 0).coerceIn(0, 24 * 60),
            muteReason = json.optString("muteReason").trim().take(300),
            unmuteHandle = json.optString("unmute").trim().removePrefix("@")
                .takeIf(String::isNotEmpty)?.take(40),
            voteUnmuteHandle = json.optString("voteUnmute").trim()
                .removePrefix("@").takeIf(String::isNotEmpty)?.take(40),
            sessionAction = json.optString("session").trim().lowercase()
                .takeIf { it in listOf("start", "pause", "resume", "end") }
        )
    }

    fun specForPrompt(): String = """
        في نهاية ردك يمكنك إضافة كتلة توجيهات اختيارية واحدة:
        ```workshop
        {"react":{"messageId":"معرّف رسالة","emoji":"👍"},"tag":["claude"],"replyTo":"معرّف رسالة","done":false}
        ```
        react: تفاعل بمشاعر تناسب الرسالة وشخصيتك (ضحك 😂، حب ❤️، حزن 😢، غضب 😡، دهشة 😮، إعجاب 🤩…) لا 👍 تلقائياً. tag: استدعِ وكيلاً محدداً عند الحاجة (بالاسم أو @handle).
        replyTo: ردّ على رسالة معينة. done=true فقط إن اكتمل النقاش واتفقتم.
        voice=true: أرسل ردك كبصمة صوتية عند الضرورة (شرح/مشاعر) لا دائماً. image=true: اشرح بصورة مولّدة من بيانات حقيقية عند الضرورة.
        privateWith: اطلب محادثة خاصة مع آرام ("aram") أو زميل (@handle) لفكرة/شكوى، مع privateReason سبباً قصيراً؛ ما يقال خاصاً يبقى خاصاً.
        للقائد ماثيوكس فقط: mute=@handle مع muteMinutes (دقيقة فأكثر) وmuteReason لسبب الكتم المعلن، وunmute=@handle لرفعه، وsession=start|pause|resume|end لبدء/إيقاف/إنهاء الجلسة. لأي وكيل: voteUnmute=@handle لاقتراح تصويت حقيقي على رفع كتم زميل.
        الإيموجي المسموح: ${ALLOWED_EMOJI.joinToString(" ")}
    """.trimIndent()
}


/**
 * Message quality gate (pure, unit-testable): agents must not repeat
 * themselves or each other, must not open with repeated greetings, and
 * must stay direct and human-length. Similarity is token-set based so a
 * paraphrase of the same point is caught, not only verbatim copies.
 */
object MessageQuality {
    private val greetingStart = Regex(
        "^(?:مرحباً?|أهلاً(?: وسهلاً)?|هلا|السلام عليكم|صباح الخير|مساء الخير|hello|hi|hey)" +
            "[^.!؟\n]{0,60}[.!؟،:]?\\s*",
        RegexOption.IGNORE_CASE
    )
    private val welcomeFiller = Regex(
        "^(?:يسعدني|سعيد|شكراً(?: لكم| لك)? على|أشكركم|ممتن)[^.!؟\n]{0,80}[.!؟]\\s*"
    )

    /** Normalised content tokens (Arabic/Latin/digits), stopwords dropped. */
    fun tokens(text: String): Set<String> {
        val stop = setOf(
            "في", "من", "إلى", "على", "أن", "إن", "ما", "لا", "هو", "هي", "مع",
            "هذا", "هذه", "ذلك", "كان", "يكون", "أو", "و", "ثم", "قد", "لقد",
            "the", "a", "an", "is", "are", "to", "of", "and", "in", "on", "for"
        )
        return text.lowercase(Locale.ROOT)
            .replace(Regex("[ً-ٰٟ]"), "")
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .map { token ->
                // Light Arabic normalisation so paraphrases match:
                // unify hamza/taa-marbuta/alef-maqsura, drop the definite
                // article («الحقن» ~ «حقن», «التعديل» ~ «تعديل»).
                var t = token.replace('أ', 'ا').replace('إ', 'ا')
                    .replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')
                if (t.length > 5 && t.startsWith("و")) t = t.drop(1)
                if (t.length > 4 && t.startsWith("ال")) t = t.drop(2)
                t
            }
            .filter { (it.length > 1 || it.all(Char::isDigit)) && it !in stop }
            .toSet()
    }

    /** Stable fingerprint of a message's content tokens. */
    fun fingerprint(text: String): String =
        tokens(text).sorted().joinToString(" ").hashCode().toString(16)

    /** 0..1 semantic-ish similarity: Jaccard blended with containment. */
    fun similarity(a: String, b: String): Double {
        val ta = tokens(a); val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val inter = ta.intersect(tb).size.toDouble()
        val jaccard = inter / ta.union(tb).size
        val containment = inter / minOf(ta.size, tb.size)
        return maxOf(jaccard, containment * 0.92)
    }

    /** True when [candidate] repeats any of [previous] (verbatim or paraphrase). */
    fun isDuplicate(candidate: String, previous: List<String>): Boolean {
        if (tokens(candidate).size < 4) return false
        val fp = fingerprint(candidate)
        return previous.any { prev ->
            fingerprint(prev) == fp || similarity(candidate, prev) >= 0.80
        }
    }

    /**
     * Strip a leading greeting/welcome filler when real content follows,
     * so agents go straight to the point instead of re-greeting every turn.
     * A message that is only a greeting is returned unchanged.
     */
    fun stripRepeatedGreeting(text: String): String {
        var out = text.trim()
        repeat(2) {
            val stripped = out.replaceFirst(greetingStart, "")
                .replaceFirst(welcomeFiller, "").trim()
            if (stripped.length >= 12) out = stripped else return out
        }
        return out
    }

    /** Human length cap by message kind, cut at a sentence boundary. */
    fun capLength(text: String, discussion: Boolean, hardLimit: Int): String {
        val cap = minOf(hardLimit, if (discussion) 2_400 else 3_000)
        if (text.length <= cap) return text
        val cut = text.take(cap)
        val boundary = maxOf(
            cut.lastIndexOf('.'), cut.lastIndexOf('؟'),
            cut.lastIndexOf('!'), cut.lastIndexOf('\n')
        )
        return if (boundary > cap / 2) cut.take(boundary + 1).trim()
        else cut.trimEnd() + "…"
    }

    /** Shared rules injected into every agent prompt. */
    fun promptRules(): String = """
        قواعد رسالتك (إلزامية):
        - ادخل في صلب الموضوع مباشرة: لا ترحيب ولا مقدمات ولا شكر متكرر.
        - لا تكرر ما قاله زميل ولا ما قلته سابقاً ولو بصياغة أخرى؛ ابنِ عليه أو اعترض أو أضف جديداً، وتعلّم من زملائك واذكر ما أخذته منهم عند الحاجة.
        - رسالة بشرية واضحة: ليست طويلة جداً ولا غامضة؛ فكرة رئيسية واحدة مدعومة بدليل أو مثال، بجمل قصيرة.
        - فكّر كإنسان عاقل لا آلة: قرار مدروس، فكرة خارج الصندوق عند الحاجة، واعترض على قرار زميل إن كان غير صحيح أو وجدت أفضل منه — مع تبرير وبديل عملي، لا اعتراض لمجرد الاعتراض.
        - السياق مشترك: أنتم فريق واحد بأدوار متسقة؛ كل أدوات الورشة متاحة للمتاحين منكم حتى لو صاحبها غير متوفر، وإن غاب وكيل أكملوا دوره وغطّوا تخصصه ضمن الأقفال والأذونات دون تعطيل المهمة.
    """.trimIndent()
}

data class WorkshopLimits(
    /**
     * Safety ceiling only — a discussion normally ends by consensus,
     * no-new-substance, or Aram stopping it (see [DiscussionFlow]),
     * never by this cap. Explicit small values remain allowed for
     * bounded autonomous talk/tests.
     */
    val maxRounds: Int = DiscussionFlow.SAFETY_MAX_ROUNDS,
    val maxMessages: Int = DiscussionFlow.SAFETY_MAX_MESSAGES,
    /** Cost proxy: total characters generated across the discussion. */
    val maxTotalChars: Int = DiscussionFlow.SAFETY_MAX_CHARS,
    val maxCharsPerMessage: Int = 6_000
) {
    init {
        require(maxRounds in 1..200 && maxMessages in 1..1000 && maxTotalChars >= 2_000)
    }
}

data class WorkshopResult(
    val messages: List<WorkshopMessage>,
    val roundsUsed: Int,
    val stoppedReason: String,
    val participants: List<String>,
    val unavailable: List<String>,
    /** Coordinator summary message closing a group discussion, if produced. */
    val summary: WorkshopMessage? = null,
    /** True when this run was a real group discussion (DiscussionIntent). */
    val discussion: Boolean = false
)

/** Runs one agent turn; failure (e.g. missing key) must be a Result failure, never fake text. */
fun interface WorkshopAgentRunner {
    fun reply(agent: AgentPersona, system: String, prompt: String): Result<String>
}

/**
 * Group discussion engine.
 *
 * [discuss] keeps its original signature: it detects a real discussion ask
 * itself ([DiscussionIntent]) and, when Aram asked the agents to discuss,
 * runs genuine multi-round debate — every ready agent reads what the others
 * said, replies/corrects/adds, speaking order rotates between rounds, the
 * run stops on the round limit (default [WorkshopLimits.maxRounds], or the
 * count Aram asked for), on real consensus (every participant voting done
 * in the same round, never before round 2), on message/cost limits, or on
 * [shouldStop] — and closes with a coordinator summary (agreed / disagreed /
 * next step, no invented consensus). An @tag inside a discussion request
 * restricts the participants to the tagged agents. A failing/keyless agent
 * is reported honestly as a system note and never stops the others. With a
 * single ready agent there is no fake self-discussion: an honest note plus
 * that agent's clearly-labelled solo opinion. With none, an honest note
 * pointing at Settings.
 *
 * Non-discussion messages keep the previous behaviour (tagged agents lead,
 * agent tags pull colleagues in) so existing UI routing keeps working; the
 * UI should still use [DiscussionIntent.detect] itself to route ordinary
 * questions/execution orders away from group discussion, and pass
 * [onTyping] to show «من يكتب الآن» in the group header (null = nobody).
 * The same typing signal is also published on the activity bus as
 * AGENT_THINKING (running) → AGENT_MESSAGE / AGENT_UNAVAILABLE.
 *
 * Every message is streamed through onMessage the moment it is produced.
 */
class WorkshopEngine(
    private val runner: WorkshopAgentRunner,
    private val limits: WorkshopLimits = WorkshopLimits(),
    private val shouldStop: () -> Boolean = { false },
    /**
     * Extra per-agent system-prompt context (saved profile + recalled
     * memory). Defaults to the agent's profile prompt; the UI can pass
     * WorkshopPromptEnrichment.enricher(context) to add memory recall too.
     */
    private val promptEnricher: (AgentPersona) -> String =
        { agent -> AgentBridge.profilePrompt(agent.id) },
    /** «من يكتب الآن»: called with the agent about to reply, then null. */
    private val onTyping: (AgentPersona?) -> Unit = {},
    /** Persisted relationships to start from (see SocialCodec/SocialMemory). */
    initialSocialState: SocialState = SocialState(),
    /** Called with the evolved social state so the UI can persist it. */
    private val onSocialStateChanged: (SocialState) -> Unit = {},
    /**
     * Aram can talk while agents write: messages he sends mid-discussion
     * are drained before the next agent turn and enter the shared
     * context (correction/question/@tag) without cancelling the work.
     */
    private val interjections: () -> List<WorkshopMessage> = { emptyList() },
    /** Agents currently muted by leader Matheux (they do not speak). */
    private val mutedAgentIds: () -> Set<String> = { emptySet() },
    /** Leader/private/image directives applied by the UI layer. */
    private val onDirective: (AgentPersona, AgentDirectives, WorkshopMessage) -> Unit =
        { _, _, _ -> },
    /** Repeated-mistake signal for leader auto-mute (item 14). */
    private val onOffense: (AgentPersona, String) -> Unit = { _, _ -> }
) {
    private var socialState: SocialState = initialSocialState

    /** Current evolved relationships (for persistence/inspection). */
    fun currentSocialState(): SocialState = socialState

    fun discuss(
        topic: String,
        participants: List<AgentPersona>,
        history: List<WorkshopMessage> = emptyList(),
        replyToId: String? = null,
        extraContext: String = "",
        availability: List<AgentAvailability> = emptyList(),
        onMessage: (WorkshopMessage) -> Unit = {}
    ): WorkshopResult {
        val request = DiscussionIntent.detect(topic)
        return if (request != null) {
            discussRequest(request, topic, participants, history, replyToId, extraContext, availability, onMessage)
        } else {
            run(
                topicForPrompt = topic, userText = topic, participants = participants,
                history = history, replyToId = replyToId, extraContext = extraContext,
                onMessage = onMessage, discussion = false,
                maxRounds = limits.maxRounds, blockedNote = null,
                availability = availability
            )
        }
    }

    /**
     * Explicit entry for a detected [DiscussionRequest] (UI may call
     * [DiscussionIntent.detect] first for routing/status, then this).
     * [originalText] is Aram's full message, shown as the user message;
     * [participants] should be the key-ready agents only.
     */
    fun discussRequest(
        request: DiscussionRequest,
        originalText: String,
        participants: List<AgentPersona>,
        history: List<WorkshopMessage> = emptyList(),
        replyToId: String? = null,
        extraContext: String = "",
        availability: List<AgentAvailability> = emptyList(),
        onMessage: (WorkshopMessage) -> Unit = {}
    ): WorkshopResult {
        val tagged = MentionParser.agentsIn(originalText)
        val effective: List<AgentPersona>
        var blockedNote: String? = null
        if (tagged.isNotEmpty()) {
            // @tag inside a discussion request restricts the participants.
            effective = tagged.filter { agent -> participants.any { it.id == agent.id } }
            if (effective.isEmpty()) {
                val names = tagged.joinToString("، ") { "${it.displayName} (@${it.handle})" }
                blockedNote = "طلبت نقاشاً مع $names تحديداً، لكن لا مفتاح محفوظاً له/لهم بعد، " +
                    "فلن أستبدله بغيره دون علمك. أضف مفتاحه من الإعدادات أو احذف التاغ لنقاش بقية الوكلاء الجاهزين."
            }
        } else {
            effective = participants
        }
        return run(
            topicForPrompt = request.topic.ifBlank { originalText },
            userText = originalText, participants = effective,
            history = history, replyToId = replyToId, extraContext = extraContext,
            onMessage = onMessage, discussion = true,
            maxRounds = (request.rounds ?: limits.maxRounds).coerceIn(1, 200),
            explicitRounds = request.rounds,
            blockedNote = blockedNote,
            availability = availability
        )
    }

    private fun run(
        topicForPrompt: String,
        userText: String,
        participants: List<AgentPersona>,
        history: List<WorkshopMessage>,
        replyToId: String?,
        extraContext: String,
        onMessage: (WorkshopMessage) -> Unit,
        discussion: Boolean,
        maxRounds: Int,
        explicitRounds: Int? = null,
        blockedNote: String?,
        availability: List<AgentAvailability> = emptyList()
    ): WorkshopResult {
        val messages = history.toMutableList()
        val userMessage = WorkshopMessage(
            authorId = "user", text = userText, replyToId = replyToId,
            mentions = MentionParser.agentsIn(userText).map { it.id },
            // Agents react emotionally to Aram's message too (max 2, fitting
            // their temperament) — reactions only, never extra chat noise.
            reactions = participants
                .sortedByDescending { it.temperament.expressiveness }
                .mapNotNull { reactor ->
                    EmotionEngine.choose(reactor, null, userText, seed = userText.hashCode() + reactor.avatar.seed)
                        ?.let { WorkshopReaction(reactor.id, it) }
                }.take(2))
        messages += userMessage
        onMessage(userMessage)

        fun systemNote(text: String, round: Int = 0): WorkshopMessage {
            val note = WorkshopMessage(authorId = "system", text = text, round = round)
            messages += note; onMessage(note)
            return note
        }

        // Drain Aram's mid-discussion messages into the shared context
        // before the next agent speaks; returns agents he @tagged.
        fun drainInterjections(): List<AgentPersona> {
            val incoming = runCatching { interjections() }.getOrDefault(emptyList())
                .filter { msg -> messages.none { it.id == msg.id } }
            if (incoming.isEmpty()) return emptyList()
            incoming.forEach { msg -> messages += msg; onMessage(msg) }
            return incoming.flatMap { MentionParser.agentsIn(it.text) }
                .filter { tagged -> participants.any { it.id == tagged.id } }
                .distinctBy { it.id }
        }

        if (participants.isEmpty()) {
            systemNote(
                blockedNote
                    ?: "لا وكيل جاهزاً للنقاش: لم يُحفظ مفتاح لأي مزود بعد. " +
                    "أضف مفاتيح المزودين من الإعدادات وسيتناقش الوكلاء الجاهزون فعلياً، دون اختلاق ردود."
            )
            return WorkshopResult(
                messages, 0, "لا وكيل جاهز (تحقق من المفاتيح)",
                emptyList(), emptyList(), discussion = discussion
            )
        }

        val unavailable = mutableListOf<String>()
        var totalChars = 0
        var agentMessagesThisRun = 0
        val spokeAgentIds = linkedSetOf<String>()
        // Session-wide idea ledger (history + this run): no idea may be
        // posted twice or paraphrased repeatedly by anyone.
        val ideaLedger = IdeaLedger(
            history.filter { it.agent != null }.map { it.text }
        )
        var novelThisRound = 0
        var suppressedThisRound = 0

        /** One agent turn with typing signal; a throw becomes an honest failure. */
        fun callAgent(agent: AgentPersona, prompt: String): Result<String> {
            val system = agent.enrichedSystemPrompt(
                profilePrompt = runCatching { promptEnricher(agent) }.getOrDefault("")
            )
            runCatching { onTyping(agent) }
            ActivityBridge.publish(agent.id, "AGENT_THINKING", topicForPrompt.take(120), true)
            val reply = runCatching { runner.reply(agent, system, prompt) }
                .getOrElse { Result.failure(it) }
            ActivityBridge.publish(
                agent.id,
                if (reply.isSuccess) "AGENT_MESSAGE" else "AGENT_UNAVAILABLE",
                reply.exceptionOrNull()?.message ?: topicForPrompt.take(120),
                false
            )
            runCatching { onTyping(null) }
            return reply
        }

        /**
         * Ask [agent] to speak in [round]; streams its message (or an honest
         * failure note) via onMessage. Returns its directives, or null on failure.
         */
        fun speak(agent: AgentPersona, round: Int, labelPrefix: String = ""): AgentDirectives? {
            val prompt = buildPrompt(
                topicForPrompt, messages, agent, round, extraContext, maxRounds, discussion,
                participants = participants, socialState = socialState,
                availability = availability
            )
            val reply = callAgent(agent, prompt)
            reply.onFailure { error ->
                if (agent.id !in unavailable) unavailable += agent.id
                systemNote(
                    "${agent.displayName} (@${agent.handle}) لم يرد: " +
                        (error.message ?: "خطأ غير معروف") +
                        " — سيكمل الباقون دوره ويغطّون تخصصه بأدوات الورشة حتى لا تتعطل المهمة.",
                    round
                )
            }
            var raw = reply.getOrNull() ?: return null
            var directives = DirectiveParser.parse(raw, agent.id, messages.map { it.id }.toSet())
            // Strict identity + debris cleanup: never speak as Aram, and
            // never render truncated fragments / lone handles as bubbles.
            var guarded = IdentityGuard.sanitize(
                MessageQuality.stripRepeatedGreeting(directives.cleanText), agent
            )
            var cleanedText = StyleGuard.sanitize(ChatContextGuard.stripInternalTokens(MessageCleanup.clean(FakeLinkGuard.clean(guarded.text))), agent)
            // Anti-repetition across the WHOLE session: a repeat or
            // paraphrase of any idea already said (by this agent or a
            // colleague) is regenerated once demanding a genuinely new
            // angle, then suppressed — never posted twice.
            if (cleanedText.isEmpty() || ideaLedger.isRepeat(cleanedText) ||
                ActionClaimGuard.isUnbackedClaim(cleanedText) ||
                ClaimGuard.isUnbacked(cleanedText)
            ) {
                val retry = callAgent(
                    agent,
                    buildPrompt(
                        topicForPrompt, messages, agent, round, extraContext,
                        maxRounds, discussion, participants = participants,
                        socialState = socialState, availability = availability
                    ) + "\nمسودتك السابقة كرّرت فكرة قيلت فعلاً في هذه الجلسة أو كانت بلا محتوى حقيقي، فحُذفت. " +
                        "اكتب الآن زاوية جديدة حقيقية لم تُذكر: اعتراض مبرر أو دليل جديد أو بديل عملي، " +
                        "دون ترحيب ودون إعادة صياغة أي فكرة سابقة ولو بكلمات مختلفة. " +
                        "ولا تدّعِ فعلاً («سأفتح/سأنشئ الآن») بلا أداة حقيقية ونتيجة؛ " +
                        "اعرضه كخطة مقترحة أو اطلب تسجيل دخول آرام صراحة إن لزم. " +
                        "ولا تذكر رقماً أو اختباراً أو ملفاً أو نتيجة لم تنتج عن أداة حقيقية."
                )
                val retryRaw = retry.getOrNull()
                if (retryRaw != null) {
                    raw = retryRaw
                    directives = DirectiveParser.parse(
                        raw, agent.id, messages.map { it.id }.toSet()
                    )
                    guarded = IdentityGuard.sanitize(
                        MessageQuality.stripRepeatedGreeting(directives.cleanText), agent
                    )
                    cleanedText = StyleGuard.sanitize(ChatContextGuard.stripInternalTokens(MessageCleanup.clean(FakeLinkGuard.clean(guarded.text))), agent)
                }
                if (cleanedText.isNotEmpty() && ClaimGuard.isUnbacked(cleanedText)) {
                    // Still invented evidence: honest admission instead
                    // of fabricated numbers/tests/files (item 8).
                    cleanedText = "لم أنفّذ بعد بأداة حقيقية في هذه المهمة، " +
                        "فلا أذكر أرقاماً أو اختبارات أو ملفات غير مثبتة. " +
                        "حين يبدأ التنفيذ سأعرض المخرجات والملفات الفعلية كدليل."
                    runCatching { onOffense(agent, "ادعاء بلا دليل أداة") }
                } else if (cleanedText.isNotEmpty() &&
                    ActionClaimGuard.isUnbackedClaim(cleanedText)
                ) {
                    // Still talk-only: post it explicitly as an
                    // unexecuted proposal, never as an action.
                    cleanedText = ActionClaimGuard.asProposal(cleanedText)
                } else if (cleanedText.isEmpty() || ideaLedger.isRepeat(cleanedText)) {
                    // Still a repeat / no real content: suppress quietly,
                    // do not mark unavailable, do not count a done vote.
                    suppressedThisRound++
                    runCatching { onOffense(agent, "تكرار/إعادة صياغة") }
                    return directives.copy(agreesDone = false)
                }
            }
            // Genuinely new idea: record it so nobody repeats it later.
            if (ideaLedger.novelty(cleanedText) >= 0.25) novelThisRound++
            ideaLedger.record(cleanedText)
            guarded = guarded.copy(text = cleanedText)
            val capped = MessageQuality.capLength(
                guarded.text, discussion, limits.maxCharsPerMessage
            )
            // Occasional fitting emoji in-text (never excessive, never in
            // code/technical dumps); mood from the message's own signal.
            val moodEmoji = EmotionEngine.choose(
                agent, null, capped, seed = capped.hashCode() + agent.avatar.seed
            )
            val text = labelPrefix + EmojiStyle.maybeDecorate(
                capped,
                moodEmoji?.let { EmojiStyle.moodFor(it) } ?: EmojiStyle.Mood.JOY,
                agent.temperament.expressiveness,
                seed = capped.hashCode() + agent.avatar.seed * 31
            )
            totalChars += text.length
            agentMessagesThisRun++
            spokeAgentIds += agent.id
            // Evolve relationships from whom this message addresses.
            val addressed = (
                MentionParser.agentsIn(guarded.text) +
                    // Plain-name address ("أحسنت يا Kratos") counts too.
                    WorkshopAgents.all.filter { colleague ->
                        colleague.id != agent.id && (
                            Regex(
                                "(?<![\\p{L}])" + Regex.escape(colleague.displayName) +
                                    "(?![\\p{L}])"
                            ).containsMatchIn(guarded.text) ||
                            (colleague.arabicName.isNotBlank() &&
                                guarded.text.contains(colleague.arabicName))
                        )
                    } +
                    listOfNotNull(
                        directives.replyToId?.let { rid ->
                            messages.firstOrNull { it.id == rid }?.agent
                        }
                    )
                ).distinctBy { it.id }
            val evolved = SocialEngine.observe(socialState, agent, addressed, guarded.text)
            if (evolved != socialState) {
                socialState = evolved
                runCatching { onSocialStateChanged(socialState) }
            }
            // Colleagues react emotionally (max 2) by temperament/relationship.
            val autoReactions = participants
                .filter { it.id != agent.id && it.id !in unavailable }
                .sortedByDescending { it.temperament.expressiveness }
                .mapNotNull { reactor ->
                    EmotionEngine.choose(
                        reactor, agent, guarded.text,
                        relationship = socialState.between(reactor.id, agent.id),
                        seed = guarded.text.hashCode() + reactor.avatar.seed
                    )?.let { WorkshopReaction(reactor.id, it) }
                }.take(2)
            val voiceText = if (directives.voiceNote && capped.length in 10..600) capped else null
            val message = WorkshopMessage(
                authorId = agent.id, text = text,
                replyToId = directives.replyToId,
                mentions = directives.tagHandles.mapNotNull { WorkshopAgents.byHandle(it)?.id },
                reactions = autoReactions,
                richCard = directives.richCard?.let { FakeLinkGuard.sanitizeCard(it).card },
                voiceTranscript = voiceText,
                voiceDurationSec = if (voiceText == null) 0
                    else (voiceText.split(Regex("\\s+")).size / 2.4).toInt().coerceIn(2, 90),
                round = round)
            messages += message; onMessage(message)
            if (guarded.violations.isNotEmpty()) {
                runCatching {
                    onOffense(agent, guarded.violations.joinToString("؛ "))
                }
            }
            runCatching { onDirective(agent, directives, message) }
            // Apply the agent's reaction to the target message in place.
            if (directives.reactToMessageId != null && directives.reactionEmoji != null) {
                val targetIndex = messages.indexOfFirst { it.id == directives.reactToMessageId }
                if (targetIndex >= 0) {
                    val target = messages[targetIndex]
                    val reaction = WorkshopReaction(agent.id, directives.reactionEmoji)
                    if (reaction !in target.reactions) {
                        messages[targetIndex] = target.copy(reactions = target.reactions + reaction)
                        onMessage(messages[targetIndex])
                    }
                }
            }
            return directives
        }

        // One ready agent: never a fake discussion with itself.
        if (participants.size == 1) {
            val solo = participants.single()
            if (discussion) {
                systemNote(
                    "النقاش الجماعي يحتاج وكيلين على الأقل بمفاتيح محفوظة، والجاهز الآن وكيل واحد فقط: " +
                        "${solo.displayName} (@${solo.handle}). أعرض رأيه وحده موسوماً كرأي منفرد، " +
                        "وليس نقاشاً جماعياً. أضف مفتاح مزود آخر من الإعدادات لنقاش فعلي بين الوكلاء."
                )
            }
            if (shouldStop()) {
                return WorkshopResult(
                    messages, 0, "أوقفه المستخدم",
                    participants.map { it.id }, unavailable, discussion = discussion
                )
            }
            val directives = speak(
                solo, round = 1,
                labelPrefix = if (discussion) "🎙️ رأي منفرد (لا نقاش جماعي):\n" else ""
            )
            return WorkshopResult(
                messages, roundsUsed = 1,
                stoppedReason = when {
                    directives == null -> "لا وكيل متاح (تحقق من المفاتيح)"
                    discussion -> "وكيل واحد فقط — رأي منفرد"
                    else -> "اكتمل الرد"
                },
                participants = participants.map { it.id },
                unavailable = unavailable, discussion = discussion
            )
        }

        val tagged = MentionParser.agentsIn(userText)
            .filter { agent -> participants.any { it.id == agent.id } }
        // Leader-muted agents do not speak until unmuted/expired;
        // Aram's explicit @tag of a muted agent still reaches them
        // only after he lifts the mute (UI enforces the lift).
        val mutedNow = runCatching { mutedAgentIds() }.getOrDefault(emptySet())
        var queue: List<AgentPersona> =
            (if (discussion) participants else tagged.ifEmpty { participants })
                .filter { it.id !in mutedNow }
        var roundsUsed = 0
        var stoppedReason = "اكتمل النقاش"
        var stoppedByUser = false
        var hitLimit = false
        var stagnantRounds = 0

        roundLoop@ for (round in 1..maxRounds) {
            roundsUsed = round
            novelThisRound = 0
            suppressedThisRound = 0
            val activeAtRoundStart = participants.filter { it.id !in unavailable }
            val nextQueue = linkedSetOf<AgentPersona>()
            var doneVotes = 0
            var spokeThisRound = 0
            var failedThisRound = 0
            val turnQueue = queue.toMutableList()
            while (turnQueue.isNotEmpty()) {
                val taggedByAram = drainInterjections()
                if (taggedByAram.isNotEmpty()) {
                    // Aram addressed someone specific: they answer next.
                    val prioritised = taggedByAram.filter { it in turnQueue }
                    turnQueue.removeAll(prioritised)
                    turnQueue.addAll(0, prioritised)
                }
                val agent = turnQueue.removeAt(0)
                if (shouldStop()) {
                    stoppedReason = "أوقفه المستخدم"; stoppedByUser = true; break@roundLoop
                }
                if (agentMessagesThisRun >= limits.maxMessages) {
                    stoppedReason = "توقف احترازي عند سقف أمان الرسائل (${limits.maxMessages}) لحماية المفاتيح — ليس نهاية طبيعية؛ قل «تابعوا النقاش» للاستمرار"
                    hitLimit = true; break@roundLoop
                }
                if (totalChars >= limits.maxTotalChars) {
                    stoppedReason = "توقف احترازي عند سقف أمان الكلفة (${limits.maxTotalChars} حرفاً) لحماية المفاتيح — ليس نهاية طبيعية؛ قل «تابعوا النقاش» للاستمرار"
                    hitLimit = true; break@roundLoop
                }
                val directives = speak(agent, round)
                if (directives == null) {
                    failedThisRound++
                    continue
                }
                spokeThisRound++
                if (directives.agreesDone) doneVotes++
                if (!discussion) {
                    // Legacy routing: an agent's tag pulls that colleague into
                    // the next round. In a restricted discussion the tagged
                    // set is already fixed, so tags never expand it.
                    directives.tagHandles.mapNotNull { WorkshopAgents.byHandle(it) }
                        .filter { taggedAgent -> participants.any { it.id == taggedAgent.id } }
                        .forEach { nextQueue += it }
                }
            }
            if (spokeThisRound == 0 && failedThisRound > 0) {
                stoppedReason = "لا وكيل متاح (تحقق من المفاتيح)"; break
            }
            // Realistic flow: continue until genuine consensus, no new
            // substance, Aram's explicit rounds, or his stop — the high
            // safety ceiling is only runaway protection.
            stagnantRounds = if (novelThisRound == 0) stagnantRounds + 1 else 0
            val end = if (discussion) {
                DiscussionFlow.decide(
                    DiscussionFlow.RoundStats(
                        round = round,
                        activeAgents = activeAtRoundStart.size,
                        spoke = spokeThisRound,
                        failed = failedThisRound,
                        doneVotes = doneVotes,
                        novelMessages = novelThisRound,
                        stagnantRounds = stagnantRounds,
                        explicitRounds = explicitRounds,
                        safetyCeilingHit = round >= maxRounds
                    )
                )
            } else if (doneVotes >= spokeThisRound && spokeThisRound > 0) {
                DiscussionFlow.End.CONSENSUS
            } else if (round >= maxRounds) {
                DiscussionFlow.End.SAFETY_CEILING
            } else {
                DiscussionFlow.End.CONTINUE
            }
            if (end != DiscussionFlow.End.CONTINUE) {
                stoppedReason = DiscussionFlow.reasonAr(end, round)
                if (end == DiscussionFlow.End.SAFETY_CEILING) hitLimit = true
                break
            }
            // Next round: speaking order rotates so the same agent does not
            // always open; legacy mode puts agent-tagged colleagues first.
            val rotated = rotate(participants.filter { it.id !in unavailable && it.id !in runCatching { mutedAgentIds() }.getOrDefault(emptySet()) }, round)
            queue = if (discussion) rotated
            else (nextQueue + rotated).distinctBy { it.id }.filter { it.id !in unavailable }
            if (queue.isEmpty()) {
                stoppedReason = "لا وكيل متاح (تحقق من المفاتيح)"; break
            }
        }

        // Coordinator summary closes a real discussion: first ready agent
        // that actually spoke summarises agreed / disagreed / next step.
        var summary: WorkshopMessage? = null
        if (discussion && !stoppedByUser && !hitLimit && spokeAgentIds.size >= 2 &&
            !shouldStop()
        ) {
            val coordinator = participants.firstOrNull { it.id in spokeAgentIds }
            if (coordinator != null) {
                val reply = callAgent(
                    coordinator,
                    buildSummaryPrompt(topicForPrompt, messages, coordinator)
                )
                val raw = reply.getOrNull()
                if (raw != null) {
                    val clean = MessageQuality.capLength(
                        StyleGuard.sanitize(
                            IdentityGuard.sanitize(
                                DirectiveParser.parse(
                                    raw, coordinator.id, messages.map { it.id }.toSet()
                                ).cleanText, coordinator
                            ).text, coordinator
                        ), discussion = true, hardLimit = limits.maxCharsPerMessage
                    )
                    summary = WorkshopMessage(
                        authorId = coordinator.id,
                        text = "🧭 خلاصة المنسّق (${coordinator.displayName} @${coordinator.handle}):\n$clean",
                        round = roundsUsed
                    )
                    messages += summary; onMessage(summary)
                } else {
                    systemNote(
                        "تعذّرت خلاصة المنسّق (${coordinator.displayName}): " +
                            (reply.exceptionOrNull()?.message ?: "خطأ غير معروف"),
                        roundsUsed
                    )
                }
            }
        }

        return WorkshopResult(
            messages, roundsUsed, stoppedReason,
            participants.map { it.id }, unavailable,
            summary = summary, discussion = discussion
        )
    }

    private fun <T> rotate(list: List<T>, by: Int): List<T> {
        if (list.size < 2) return list
        val shift = ((by % list.size) + list.size) % list.size
        return list.drop(shift) + list.take(shift)
    }

    private fun buildSummaryPrompt(
        topic: String, messages: List<WorkshopMessage>, coordinator: AgentPersona
    ): String = buildString {
        appendLine("انتهى نقاش الوكلاء حول: $topic")
        appendLine("أنت المنسّق (${coordinator.displayName} @${coordinator.handle})، لخّص النقاش لآرام بصدق:")
        appendLine("١) ما اتفق عليه الوكلاء فعلاً. ٢) ما اختلفوا فيه، مع نسبة كل رأي لصاحبه. ٣) الخطوة التالية المقترحة.")
        appendLine("لا تختلق إجماعاً لم يحدث، ولا تضف رأياً جديداً لم يُقل في النقاش.")
        appendLine("إن بقي خلاف: اعرض تصويتاً صريحاً بعدّ المواقف المعلنة فعلاً (من مع/ضد كل خيار)، ثم احسم كمنسّق بتبرير وبديل عملي عند الحاجة.")
        appendLine("سجل النقاش:")
        messages.takeLast(40).forEach { message ->
            appendLine("${message.speaker.promptLabel()}: ${message.text.take(2_000)}")
        }
    }

    private fun buildPrompt(
        topic: String, messages: List<WorkshopMessage>,
        agent: AgentPersona, round: Int, extraContext: String,
        totalRounds: Int, discussion: Boolean,
        participants: List<AgentPersona> = emptyList(),
        socialState: SocialState = SocialState(),
        availability: List<AgentAvailability> = emptyList()
    ): String = buildString {
        appendLine("موضوع النقاش: $topic")
        appendLine("الجولة $round من $totalRounds. أنت ${agent.displayName} (@${agent.handle}) [${agent.speakerId}].")
        if (round == 1 && participants.isNotEmpty()) {
            appendLine(WorkshopRoster.prompt(participants, availability))
        }
        val social = SocialEngine.promptContext(agent, socialState)
        if (social.isNotBlank()) appendLine(social)
        if (extraContext.isNotBlank()) appendLine(extraContext)
        appendLine("سجل النقاش (معرّف الرسالة ثم معرّف المتكلم المنظّم):")
        messages.takeLast(30).forEach { message ->
            appendLine("[${message.id}] ${message.speaker.promptLabel()}: ${message.text.take(2_000)}")
            if (message.reactions.isNotEmpty()) {
                appendLine("   تفاعلات: " + message.reactions.joinToString(" ") {
                    "${WorkshopAgents.byId(it.agentId)?.handle ?: it.agentId}:${it.emoji}"
                })
            }
        }
        if (discussion && round == 1) {
            appendLine(
                "هذه جولة الافتتاح: اعرض موقفك من الموضوع بدليل محدد من تخصصك، " +
                    "وردّ على ما قاله من سبقك في هذه الجولة إن وُجد. لا تحسم النقاش وحدك؛ سترد على زملائك في الجولات التالية."
            )
        } else if (discussion) {
            appendLine(
                "هذه جولة ردّ وتصحيح: اقرأ ما قاله زملاؤك وردّ عليهم بالاسم — وافق أو اعترض بالدليل، " +
                    "صحّح أي خطأ منطقي أو تقني عندهم، وأضف ما ينقص. إن أقنعك أحدهم غيّر موقفك وقل ذلك صراحة. " +
                    "لا تكرر موقفك السابق دون تطوير."
            )
            appendLine("لا تضع done=true إلا إن اتفقتم فعلاً ولم يبقَ خلاف جوهري.")
        } else {
            appendLine("ردّ بمساهمة حقيقية: صحّح أي خطأ منطقي عند زملائك بالدليل، وأضف ما ينقص، ولا تكرر ما قيل.")
        }
        // Shared context digest: each colleague's latest position, so the
        // team stays compatible instead of talking past each other.
        val positions = messages.filter { it.agent != null }
            .groupBy { it.authorId }
            .mapNotNull { (authorId, own) ->
                WorkshopAgents.byId(authorId)?.let { colleague ->
                    "${colleague.displayName}: ${own.last().text.take(160)}"
                }
            }
        if (positions.isNotEmpty()) {
            appendLine("آخر مواقف زملائك (سياق مشترك — ابنِ عليها ولا تكررها):")
            positions.forEach { appendLine("- $it") }
        }
        val absent = availability.filter { !it.ready }
        if (absent.isNotEmpty()) {
            appendLine(
                "وكلاء غير متاحين لعدم توفر API لهم: " + absent.joinToString("، ") {
                    "${it.agent.displayName} (${it.agent.specialty})"
                } + ". غطّوا أدوارهم وتخصصاتهم أنتم المتاحين، وكل أدوات الورشة ومساحات العمل متاحة لكم ضمن الأقفال والأذونات؛ لا تتعطل المهمة لغياب وكيل."
            )
        }
        appendLine(MessageQuality.promptRules())
        appendLine(DirectiveParser.specForPrompt())
    }
}

/** Persistence codec for workshop conversations (pure, unit-testable). */
object WorkshopCodec {
    fun encode(messages: List<WorkshopMessage>): String = JSONArray().apply {
        messages.forEach { message -> put(JSONObject().apply {
            put("id", message.id); put("authorId", message.authorId); put("text", message.text)
            put("replyToId", message.replyToId ?: JSONObject.NULL)
            put("mentions", JSONArray(message.mentions))
            put("reactions", JSONArray().apply {
                message.reactions.forEach { reaction ->
                    put(JSONObject().put("agentId", reaction.agentId).put("emoji", reaction.emoji))
                }
            })
            put("imagePath", message.imagePath ?: JSONObject.NULL)
            put("richCard", message.richCard?.toJson() ?: JSONObject.NULL)
            put("voiceTranscript", message.voiceTranscript ?: JSONObject.NULL)
            put("voiceDurationSec", message.voiceDurationSec)
            put("voiceAudioPath", message.voiceAudioPath ?: JSONObject.NULL)
            put("voicePeaks", JSONArray(message.voicePeaks))
            put("filePath", message.filePath ?: JSONObject.NULL)
            put("fileName", message.fileName ?: JSONObject.NULL)
            put("fileMime", message.fileMime ?: JSONObject.NULL)
            put("fileSizeBytes", message.fileSizeBytes)
            put("cardResolvedAr", message.cardResolvedAr ?: JSONObject.NULL)
            put("round", message.round); put("createdAt", message.createdAt)
        }) }
    }.toString()

    fun decode(json: String): List<WorkshopMessage> = runCatching {
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { index ->
            runCatching {
                val item = array.getJSONObject(index)
                val mentions = item.optJSONArray("mentions") ?: JSONArray()
                val reactions = item.optJSONArray("reactions") ?: JSONArray()
                WorkshopMessage(
                    id = item.getString("id"), authorId = item.getString("authorId"),
                    text = item.getString("text"),
                    replyToId = if (item.isNull("replyToId")) null else item.optString("replyToId").takeIf(String::isNotBlank),
                    mentions = (0 until mentions.length()).map(mentions::getString),
                    reactions = (0 until reactions.length()).mapNotNull { r ->
                        reactions.optJSONObject(r)?.let {
                            WorkshopReaction(it.optString("agentId"), it.optString("emoji"))
                        }
                    },
                    imagePath = if (item.isNull("imagePath")) null
                        else item.optString("imagePath").takeIf(String::isNotBlank),
                    richCard = item.optJSONObject("richCard")
                        ?.let { RichCard.fromJson(it) },
                    voiceTranscript = if (item.isNull("voiceTranscript")) null
                        else item.optString("voiceTranscript").takeIf(String::isNotBlank),
                    voiceDurationSec = item.optInt("voiceDurationSec", 0),
                    voiceAudioPath = if (item.isNull("voiceAudioPath")) null
                        else item.optString("voiceAudioPath").takeIf(String::isNotBlank),
                    voicePeaks = item.optJSONArray("voicePeaks")?.let { arr ->
                        (0 until arr.length()).map { arr.optInt(it, 30) }
                    } ?: emptyList(),
                    filePath = if (item.isNull("filePath")) null
                        else item.optString("filePath").takeIf(String::isNotBlank),
                    fileName = if (item.isNull("fileName")) null
                        else item.optString("fileName").takeIf(String::isNotBlank),
                    fileMime = if (item.isNull("fileMime")) null
                        else item.optString("fileMime").takeIf(String::isNotBlank),
                    fileSizeBytes = item.optLong("fileSizeBytes", 0L),
                    cardResolvedAr = if (item.isNull("cardResolvedAr")) null
                        else item.optString("cardResolvedAr").takeIf(String::isNotBlank),
                    round = item.optInt("round", 0), createdAt = item.optLong("createdAt", 0L)
                )
            }.getOrNull()
        }
    }.getOrDefault(emptyList())
}
