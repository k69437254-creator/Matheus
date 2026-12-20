package com.matheus.app.ai.activation

import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.workshop.AgentAvailability
import com.matheus.app.ai.workshop.AgentPersona

/**
 * كتالوج تفعيل الوكلاء المعطّلين بمفاتيح رسمية — منطق نقي بلا Android.
 *
 * قواعد صدق ملزمة:
 * - لا ادعاء جلب تلقائي للمفتاح: آرام وحده يسجل الدخول في الصفحة الرسمية
 *   وينشئ المفتاح وينسخه ويلصقه بنفسه. لا حسابات وهمية ولا تجاوز تحقق.
 * - من لا عرض مجاني مضمون له (OpenAI وAnthropic وDeepSeek وxAI وTogether)
 *   يُقال ذلك صراحة في [FreeKeyOffer.freeOfferAr] ولا يُسوَّق كمجاني.
 * - العروض والحدود تتغير بقرار المزود؛ كل مدخل يحمل مصدره الرسمي ليتحقق
 *   آرام بنفسه قبل إنشاء المفتاح.
 */

/** طبيعة العرض المجاني لدى المزود كما هو معلن رسمياً. */
enum class FreeOfferKind {
    /** طبقة مجانية حقيقية بمفتاح API وحدود معدل، دون بطاقة عادة. */
    FREE_TIER,

    /** المفتاح مجاني لكن النماذج المجانية محددة (OpenRouter :free) وبحدود. */
    FREE_MODELS,

    /** لا عرض مجاني مضمون: الاستعمال مدفوع/برصيد مسبق. */
    NO_GUARANTEED_FREE
}

/** مدخل تفعيل مزود واحد: روابط رسمية وشرح عربي صادق وخطوات مرقمة. */
data class FreeKeyOffer(
    val provider: AiProvider,
    /** صفحة إنشاء مفاتيح API الرسمية لدى المزود. */
    val apiKeysUrl: String,
    /** صفحة التسجيل/تسجيل الدخول الرسمية لدى المزود. */
    val signInUrl: String,
    val kind: FreeOfferKind,
    /** وصف عربي صادق للعرض المجاني — أو غيابه صراحة. */
    val freeOfferAr: String,
    /** حدود العرض وملاحظات عملية (معدل، بطاقة، نموذج افتراضي مدفوع…). */
    val limitsAr: String,
    /** خطوات عربية حتى إنشاء المفتاح ونسخه؛ ينفذها آرام بنفسه. */
    val stepsAr: List<String>,
    /** مصدر رسمي للتحقق من العرض والأسعار والحدود. */
    val officialSourceUrl: String,
    val officialSourceLabelAr: String
) {
    val hasGuaranteedFree: Boolean get() = kind != FreeOfferKind.NO_GUARANTEED_FREE

    /** شارة عربية قصيرة لطبيعة العرض. */
    val kindLabelAr: String get() = when (kind) {
        FreeOfferKind.FREE_TIER -> "طبقة مجانية رسمية"
        FreeOfferKind.FREE_MODELS -> "نماذج مجانية محددة"
        FreeOfferKind.NO_GUARANTEED_FREE -> "لا مجاني مضمون — مدفوع"
    }
}

object FreeKeyCatalog {

    /** ترتيب الاقتراح: المجاني الحقيقي أولاً، ثم النماذج المجانية، ثم المدفوع. */
    private fun kindRank(kind: FreeOfferKind): Int = when (kind) {
        FreeOfferKind.FREE_TIER -> 0
        FreeOfferKind.FREE_MODELS -> 1
        FreeOfferKind.NO_GUARANTEED_FREE -> 2
    }

    val entries: List<FreeKeyOffer> = listOf(
        FreeKeyOffer(
            provider = AiProvider.GEMINI,
            apiKeysUrl = "https://aistudio.google.com/apikey",
            signInUrl = "https://aistudio.google.com/",
            kind = FreeOfferKind.FREE_TIER,
            freeOfferAr = "طبقة مجانية حقيقية في Google AI Studio: تنشئ مفتاح API بحساب Google " +
                "وتستعمل نماذج Gemini ضمن حدود الطبقة المجانية دون بطاقة دفع عادة.",
            limitsAr = "حدود معدل (طلبات/دقيقة ويوم) تختلف حسب النموذج وتتغير بقرار Google؛ " +
                "تجاوزها يردّ بخطأ حدّ المعدل (429). بعض النماذج/الميزات للمدفوع فقط. " +
                "ملاحظة: قد ترفض Google تسجيل الدخول داخل WebView مضمّن أحياناً؛ عندها سجّل دخولك " +
                "من متصفحك العادي وأنشئ المفتاح هناك ثم الصقه هنا — المفتاح نفسه يعمل.",
            stepsAr = listOf(
                "افتح صفحة مفاتيح Google AI Studio الرسمية من الزر أسفل.",
                "سجّل دخولك بحساب Google الخاص بك بنفسك ووافق على الشروط إن طُلبت.",
                "اضغط «Create API key» واختر مشروعاً قائماً أو أنشئ مشروعاً جديداً.",
                "انسخ المفتاح الظاهر كاملاً (يبدأ عادة بـ AIza).",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل»."
            ),
            officialSourceUrl = "https://ai.google.dev/gemini-api/docs/pricing",
            officialSourceLabelAr = "أسعار وحدود Gemini API الرسمية من Google"
        ),
        FreeKeyOffer(
            provider = AiProvider.GROQ,
            apiKeysUrl = "https://console.groq.com/keys",
            signInUrl = "https://console.groq.com/login",
            kind = FreeOfferKind.FREE_TIER,
            freeOfferAr = "طبقة مجانية حقيقية في GroqCloud: مفتاح API مجاني واستعمال النماذج " +
                "المستضافة بسرعة عالية ضمن حدود معدل، دون بطاقة دفع عادة.",
            limitsAr = "حدود معدل لكل نموذج (طلبات وتوكنات/دقيقة ويوم)؛ تجاوزها يردّ بـ429. " +
                "النماذج المتاحة مجاناً تتغير، وقد يُوقف نموذج فيُستبدل ببديله الرسمي.",
            stepsAr = listOf(
                "افتح صفحة مفاتيح Groq الرسمية من الزر أسفل.",
                "سجّل دخولك أو أنشئ حساب Groq بنفسك (بريدك أو حسابك لدى مزود هوية).",
                "في صفحة API Keys اضغط «Create API Key» وسمِّ المفتاح اسماً تعرفه.",
                "انسخ المفتاح فور ظهوره كاملاً (يبدأ عادة بـ gsk_)؛ لن يظهر كاملاً لاحقاً.",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل»."
            ),
            officialSourceUrl = "https://console.groq.com/docs/rate-limits",
            officialSourceLabelAr = "حدود معدل Groq الرسمية"
        ),
        FreeKeyOffer(
            provider = AiProvider.OPENAI,
            apiKeysUrl = "https://platform.openai.com/api-keys",
            signInUrl = "https://platform.openai.com/login",
            kind = FreeOfferKind.NO_GUARANTEED_FREE,
            freeOfferAr = "لا يوجد عرض مجاني مضمون لدى OpenAI: إنشاء المفتاح مجاني بحد ذاته، " +
                "لكن استعمال API مدفوع برصيد مسبق الدفع، وأي رصيد تجريبي إن وُجد غير مضمون " +
                "ولا يُعتمد عليه. اشتراك ChatGPT لا يشمل رصيد API.",
            limitsAr = "يلزم شحن رصيد (بطاقة دفع عادة) قبل أن يعمل المفتاح؛ بلا رصيد يردّ الاختبار " +
                "بخطأ رصيد/حصّة. الأسعار حسب النموذج والتوكنات.",
            stepsAr = listOf(
                "افتح صفحة مفاتيح OpenAI الرسمية من الزر أسفل.",
                "سجّل دخولك بحساب OpenAI الخاص بك بنفسك، أو أنشئ حساباً ببريدك.",
                "اشحن رصيد API من إعدادات الفوترة إن لم يكن لديك رصيد (خطوة مدفوعة بيدك وحدك).",
                "في صفحة API keys اضغط «Create new secret key» وانسخ المفتاح فوراً (يبدأ بـ sk-)؛ لن يظهر مجدداً.",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل»."
            ),
            officialSourceUrl = "https://platform.openai.com/docs/pricing",
            officialSourceLabelAr = "أسعار OpenAI API الرسمية"
        ),
        FreeKeyOffer(
            provider = AiProvider.ANTHROPIC,
            apiKeysUrl = "https://console.anthropic.com/settings/keys",
            signInUrl = "https://console.anthropic.com/login",
            kind = FreeOfferKind.NO_GUARANTEED_FREE,
            freeOfferAr = "لا يوجد عرض مجاني مضمون لدى Anthropic: إنشاء المفتاح مجاني بحد ذاته، " +
                "لكن استعمال Claude API مدفوع برصيد مسبق الدفع، وأي رصيد تجريبي إن عُرض " +
                "غير مضمون. اشتراك Claude.ai لا يشمل رصيد API.",
            limitsAr = "يلزم شراء رصيد (بطاقة دفع عادة) قبل أن يعمل المفتاح؛ بلا رصيد يفشل الاختبار. " +
                "حدود معدل حسب مستوى الحساب، والأسعار حسب النموذج والتوكنات.",
            stepsAr = listOf(
                "افتح صفحة مفاتيح Anthropic Console الرسمية من الزر أسفل.",
                "سجّل دخولك بحساب Anthropic الخاص بك بنفسك، أو أنشئ حساباً ببريدك.",
                "اشترِ رصيد API من إعدادات الفوترة إن لم يكن لديك رصيد (خطوة مدفوعة بيدك وحدك).",
                "في Settings ← API keys اضغط «Create Key» وانسخ المفتاح فوراً (يبدأ بـ sk-ant-)؛ لن يظهر مجدداً.",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل»."
            ),
            officialSourceUrl = "https://www.anthropic.com/pricing",
            officialSourceLabelAr = "أسعار Anthropic وClaude API الرسمية"
        ),
        FreeKeyOffer(
            provider = AiProvider.DEEPSEEK,
            apiKeysUrl = "https://platform.deepseek.com/api_keys",
            signInUrl = "https://platform.deepseek.com/",
            kind = FreeOfferKind.NO_GUARANTEED_FREE,
            freeOfferAr = "لا يوجد عرض مجاني مضمون لدى DeepSeek: الاستعمال مدفوع بالتوكن " +
                "برصيد مسبق، وأي رصيد ترحيبي إن مُنح للحسابات الجديدة غير مضمون. " +
                "أسعاره منخفضة نسبياً لكنها ليست مجانية.",
            limitsAr = "يلزم شحن رصيد قبل أن يعمل المفتاح؛ نفاد الرصيد يردّ بخطأ رصيد (402). " +
                "وسائل الشحن المتاحة تختلف حسب البلد.",
            stepsAr = listOf(
                "افتح صفحة مفاتيح DeepSeek Platform الرسمية من الزر أسفل.",
                "سجّل دخولك بحساب DeepSeek الخاص بك بنفسك، أو أنشئ حساباً ببريدك.",
                "اشحن رصيداً من صفحة الفوترة إن كان رصيدك صفراً (خطوة مدفوعة بيدك وحدك).",
                "في API Keys اضغط «Create API key» وانسخ المفتاح فوراً (يبدأ بـ sk-)؛ لن يظهر كاملاً لاحقاً.",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل»."
            ),
            officialSourceUrl = "https://api-docs.deepseek.com/quick_start/pricing",
            officialSourceLabelAr = "أسعار DeepSeek API الرسمية"
        ),
        FreeKeyOffer(
            provider = AiProvider.XAI,
            apiKeysUrl = "https://console.x.ai",
            signInUrl = "https://console.x.ai",
            kind = FreeOfferKind.NO_GUARANTEED_FREE,
            freeOfferAr = "لا يوجد عرض مجاني مضمون لدى xAI: استعمال Grok API مدفوع بالتوكن، " +
                "وأي أرصدة ترويجية إن عُرضت مؤقتة وغير مضمونة. اشتراك X Premium لا يشمل رصيد API.",
            limitsAr = "يلزم إعداد فوترة/رصيد في وحدة التحكم قبل أن يعمل المفتاح؛ بلا رصيد يفشل الاختبار. " +
                "حدود معدل حسب مستوى الحساب.",
            stepsAr = listOf(
                "افتح وحدة تحكم xAI الرسمية من الزر أسفل.",
                "سجّل دخولك بحساب xAI الخاص بك بنفسك، أو أنشئ حساباً ببريدك.",
                "أكمل إعداد الفوترة/الرصيد إن طُلب (خطوة مدفوعة بيدك وحدك).",
                "من قسم API Keys أنشئ مفتاحاً جديداً وانسخه فوراً (يبدأ عادة بـ xai-)؛ لن يظهر مجدداً.",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل»."
            ),
            officialSourceUrl = "https://x.ai/api",
            officialSourceLabelAr = "صفحة xAI API والأسعار الرسمية"
        ),
        FreeKeyOffer(
            provider = AiProvider.MISTRAL,
            apiKeysUrl = "https://console.mistral.ai/api-keys",
            signInUrl = "https://console.mistral.ai/",
            kind = FreeOfferKind.FREE_TIER,
            freeOfferAr = "طبقة مجانية رسمية (خطة Experiment) في Mistral AI Studio: مفتاح API " +
                "واستعمال ضمن حدود معدل ضيقة دون بطاقة دفع عادة، وقد يُطلب تحقق برقم هاتف.",
            limitsAr = "حدود معدل منخفضة في الخطة المجانية (طلبات وتوكنات)؛ تجاوزها يردّ بـ429. " +
                "الترقية لخطة مدفوعة ترفع الحدود لكنها اختيارية وبيدك وحدك.",
            stepsAr = listOf(
                "افتح صفحة مفاتيح Mistral الرسمية من الزر أسفل.",
                "سجّل دخولك أو أنشئ حساب Mistral بنفسك، وأكمل أي تحقق يطلبه الموقع بنفسك.",
                "اختر خطة Experiment المجانية إن عُرضت عليك الخطط.",
                "في API Keys اضغط «Create new key» وانسخ المفتاح فور ظهوره كاملاً.",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل»."
            ),
            officialSourceUrl = "https://mistral.ai/pricing",
            officialSourceLabelAr = "خطط وأسعار Mistral الرسمية"
        ),
        FreeKeyOffer(
            provider = AiProvider.TOGETHER,
            apiKeysUrl = "https://api.together.ai/settings/api-keys",
            signInUrl = "https://api.together.ai/",
            kind = FreeOfferKind.NO_GUARANTEED_FREE,
            freeOfferAr = "لا يوجد عرض مجاني مضمون لدى Together AI: الاستعمال مدفوع بالتوكن " +
                "برصيد مسبق، وأي رصيد تسجيل إن عُرض غير مضمون ولا يُعتمد عليه.",
            limitsAr = "يلزم شحن رصيد قبل أن يعمل المفتاح على النماذج المدفوعة؛ نفاد الرصيد " +
                "يوقف الطلبات. الأسعار حسب النموذج.",
            stepsAr = listOf(
                "افتح صفحة مفاتيح Together AI الرسمية من الزر أسفل.",
                "سجّل دخولك بحساب Together الخاص بك بنفسك، أو أنشئ حساباً ببريدك.",
                "اشحن رصيداً من إعدادات الفوترة إن كان رصيدك صفراً (خطوة مدفوعة بيدك وحدك).",
                "في Settings ← API Keys أنشئ مفتاحاً وانسخه كاملاً.",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل»."
            ),
            officialSourceUrl = "https://www.together.ai/pricing",
            officialSourceLabelAr = "أسعار Together AI الرسمية"
        ),
        FreeKeyOffer(
            provider = AiProvider.NVIDIA_NIM,
            apiKeysUrl = "https://build.nvidia.com",
            signInUrl = "https://build.nvidia.com",
            kind = FreeOfferKind.FREE_TIER,
            freeOfferAr = "وصول مطوّر مجاني عبر NVIDIA Build: تنشئ مفتاح API (nvapi-) بحساب NVIDIA " +
                "وتستدعي نماذج NIM المستضافة ضمن حصص وحدود معدل للتجربة والتطوير.",
            limitsAr = "حصص/حدود معدل على الاستدعاءات المجانية تتغير بقرار NVIDIA؛ تجاوزها يردّ " +
                "بخطأ حدّ. الاستعمال الإنتاجي الواسع قد يتطلب ترخيصاً/خطة مدفوعة.",
            stepsAr = listOf(
                "افتح موقع NVIDIA Build الرسمي من الزر أسفل.",
                "سجّل دخولك بحساب NVIDIA الخاص بك بنفسك، أو أنشئ حساباً ببريدك.",
                "اختر أي نموذج (مثل Llama) ثم اضغط «Get API Key» / «Generate API Key».",
                "انسخ المفتاح فور ظهوره كاملاً (يبدأ بـ nvapi-).",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل»."
            ),
            officialSourceUrl = "https://build.nvidia.com",
            officialSourceLabelAr = "NVIDIA Build — بوابة النماذج والمفاتيح الرسمية"
        ),
        FreeKeyOffer(
            provider = AiProvider.OPENROUTER,
            apiKeysUrl = "https://openrouter.ai/keys",
            signInUrl = "https://openrouter.ai/sign-in",
            kind = FreeOfferKind.FREE_MODELS,
            freeOfferAr = "المفتاح نفسه مجاني، وتوجد نماذج مجانية محددة (تنتهي أسماؤها بـ :free) " +
                "تُستعمل دون رصيد ضمن حدود معدل. ليست كل النماذج مجانية.",
            limitsAr = "تنبيه مهم: النموذج الافتراضي الحالي في الإعدادات (openai/gpt-4o-mini) مدفوع " +
                "ويحتاج رصيداً؛ للاستعمال المجاني اختر من الإعدادات نموذجاً ينتهي بـ :free بعد حفظ المفتاح. " +
                "للنماذج المجانية حدود طلبات يومية/دقيقة، وتوفرها يتغير.",
            stepsAr = listOf(
                "افتح صفحة مفاتيح OpenRouter الرسمية من الزر أسفل.",
                "سجّل دخولك أو أنشئ حساب OpenRouter بنفسك.",
                "في صفحة Keys اضغط «Create Key» وانسخ المفتاح فوراً (يبدأ بـ sk-or-).",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل».",
                "إن فشل الاختبار بسبب الرصيد، غيّر النموذج من الإعدادات إلى نموذج :free ثم أعد الاختبار — المفتاح يبقى محفوظاً."
            ),
            officialSourceUrl = "https://openrouter.ai/docs/api-reference/limits",
            officialSourceLabelAr = "حدود OpenRouter الرسمية (ومنها حدود النماذج المجانية)"
        ),
        FreeKeyOffer(
            provider = AiProvider.SAMBANOVA,
            apiKeysUrl = "https://cloud.sambanova.ai/apis",
            signInUrl = "https://cloud.sambanova.ai/",
            kind = FreeOfferKind.FREE_TIER,
            freeOfferAr = "طبقة مجانية رسمية في SambaNova Cloud: مفتاح API واستعمال النماذج " +
                "المستضافة ضمن حدود معدل، دون بطاقة دفع عادة.",
            limitsAr = "حدود معدل (طلبات/دقيقة ويوم) في الطبقة المجانية؛ تجاوزها يردّ بـ429. " +
                "النماذج المتاحة تتغير وقد يُوقف نموذج فيُستبدل ببديل حالي.",
            stepsAr = listOf(
                "افتح صفحة مفاتيح SambaNova Cloud الرسمية من الزر أسفل.",
                "سجّل دخولك أو أنشئ حساب SambaNova بنفسك (بريدك أو حسابك لدى مزود هوية).",
                "في قسم APIs أنشئ مفتاح API جديداً.",
                "انسخ المفتاح فور ظهوره كاملاً؛ لن يظهر كاملاً لاحقاً.",
                "ارجع إلى هنا والصق المفتاح في الحقل الآمن ثم اضغط «حفظ واختبار وتفعيل»."
            ),
            officialSourceUrl = "https://docs.sambanova.ai",
            officialSourceLabelAr = "وثائق SambaNova Cloud الرسمية"
        )
    )

    private val byProvider: Map<AiProvider, FreeKeyOffer> = entries.associateBy { it.provider }

    /** مدخل المزود — موجود لكل مزود من الـ11. */
    fun forProvider(provider: AiProvider): FreeKeyOffer = byProvider.getValue(provider)

    /** الوكلاء المعطّلون: لا مفتاح محفوظ صالح لهم (مفقود أو غير قابل للقراءة). */
    fun disabledAgents(availability: List<AgentAvailability>): List<AgentAvailability> =
        availability.filter { !it.ready }

    /** اقتراح التفعيل لوكيل بعينه: مدخل مزوده الرسمي. */
    fun suggestionFor(agent: AgentPersona): FreeKeyOffer = forProvider(agent.provider)

    /** اقتراح التفعيل من توفر وكيل (نفس [suggestionFor] بمدخل التوفر). */
    fun suggestionFor(availability: AgentAvailability): FreeKeyOffer =
        forProvider(availability.agent.provider)

    /**
     * المعطّلون مرتبين للاقتراح: المجاني الحقيقي أولاً، ثم النماذج المجانية،
     * ثم من لا مجاني مضمون له؛ وداخل كل مجموعة بترتيب الوكلاء الأصلي.
     */
    fun rankedDisabledAgents(availability: List<AgentAvailability>): List<AgentAvailability> =
        disabledAgents(availability)
            .withIndex()
            .sortedWith(
                compareBy({ kindRank(suggestionFor(it.value).kind) }, { it.index })
            )
            .map { it.value }

    /** كل المداخل مرتبة للاقتراح (المجاني الحقيقي أولاً). */
    fun rankedEntries(): List<FreeKeyOffer> =
        entries.withIndex()
            .sortedWith(compareBy({ kindRank(it.value.kind) }, { it.index }))
            .map { it.value }
}
