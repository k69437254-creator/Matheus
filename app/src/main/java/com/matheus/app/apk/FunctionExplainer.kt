package com.matheus.app.apk

/**
 * Arabic explanations for DEX classes/functions, generated from the name,
 * signature, called methods and referenced strings. This is an informed
 * reading aid (confidence is stated), not a decompiler: it explains what a
 * function most likely does and why it matters, instead of showing the raw
 * signature only.
 */
object FunctionExplainer {

    data class FunctionExplanation(
        val signature: String,
        val readableName: String,
        val summaryAr: String,
        val purposeAr: String,
        val inputsAr: List<String>,
        val outputAr: String,
        val callsAr: List<String>,
        val notesAr: List<String>,
        val confidenceAr: String
    ) {
        fun render(): String = buildString {
            appendLine("الدالة: $readableName")
            appendLine("التوقيع: $signature")
            appendLine("ماذا تفعل غالباً: $summaryAr")
            appendLine("فائدتها: $purposeAr")
            if (inputsAr.isNotEmpty()) appendLine("المدخلات: ${inputsAr.joinToString("، ")}")
            appendLine("الناتج: $outputAr")
            if (callsAr.isNotEmpty()) appendLine("تستدعي: ${callsAr.joinToString("؛ ")}")
            notesAr.forEach { appendLine("ملاحظة: $it") }
            append("درجة الثقة في الشرح: $confidenceAr")
        }
    }

    data class ClassExplanation(
        val descriptor: String,
        val readableName: String,
        val summaryAr: String,
        val purposeAr: String,
        val methodCount: Int,
        val fieldCount: Int,
        val notesAr: List<String>
    ) {
        fun render(): String = buildString {
            appendLine("الكلاس: $readableName ($descriptor)")
            appendLine("ماذا يمثل غالباً: $summaryAr")
            appendLine("فائدته: $purposeAr")
            appendLine("الدوال: $methodCount • الحقول: $fieldCount")
            notesAr.forEach { appendLine("ملاحظة: $it") }
        }.trimEnd()
    }

    fun explainFunction(method: DexExplorer.DexMethod): FunctionExplanation =
        explainFunction(method.signature, method.methodReferences, method.stringReferences, method.instructionCount)

    /**
     * Explain one function from its DEX signature, e.g.
     * `Lcom/example/Auth;->verifyToken(Ljava/lang/String;)Z`.
     */
    fun explainFunction(
        signature: String,
        calls: List<String> = emptyList(),
        strings: List<String> = emptyList(),
        instructionCount: Int = 0
    ): FunctionExplanation {
        val parsed = parseSignature(signature)
        val words = splitWords(parsed.name)
        val verb = words.firstOrNull()?.lowercase()
        val objectWords = words.drop(1)
        val objectAr = translateWords(objectWords).ifBlank { "قيمة" }
        val classAr = describeClassName(parsed.className)
        val action = VERBS[verb]
        val summary = when {
            parsed.name == "<init>" -> "منشئ (Constructor) يهيئ كائناً جديداً من $classAr ويضبط قيمه الأولية."
            parsed.name == "<clinit>" -> "تهيئة ثابتة للكلاس $classAr تعمل مرة واحدة عند تحميله أول مرة."
            action != null -> "${action.first} $objectAr داخل $classAr."
            else -> "تنفّذ عملية «${translateWords(words).ifBlank { parsed.name }}» داخل $classAr."
        }
        val purpose = action?.second
            ?: "جزء من منطق $classAr؛ فائدتها الدقيقة تُستنتج من مستدعيها والسلاسل التي تستخدمها."
        val inputs = parsed.parameters.mapIndexed { index, type ->
            "المعامل ${index + 1}: ${describeType(type)}"
        }
        val output = describeType(parsed.returnType, isReturn = true)
        val callsAr = calls.take(12).map { call ->
            val callParsed = parseSignature(call)
            val callWords = splitWords(callParsed.name)
            val callVerb = VERBS[callWords.firstOrNull()?.lowercase()]?.first
            if (callVerb != null) "$callVerb ${translateWords(callWords.drop(1)).ifBlank { callParsed.name }} (${callParsed.className})"
            else "${callParsed.className}.${callParsed.name}"
        }
        val notes = mutableListOf<String>()
        val allText = (signature + " " + calls.joinToString(" ") + " " + strings.joinToString(" ")).lowercase()
        CATEGORY_NOTES.forEach { (keywords, note) ->
            if (keywords.any { it in allText }) notes += note
        }
        if (strings.isNotEmpty()) {
            notes += "تستخدم سلاسل نصية مثل: ${strings.take(3).joinToString("، ") { "«${it.take(60)}»" }}"
        }
        if (instructionCount > 0) {
            notes += when {
                instructionCount < 20 -> "دالة قصيرة ($instructionCount تعليمة)؛ غالباً عملية واحدة بسيطة."
                instructionCount < 200 -> "دالة متوسطة الحجم ($instructionCount تعليمة)."
                else -> "دالة كبيرة ($instructionCount تعليمة)؛ تحتوي منطقاً متفرعاً يستحق قراءة Smali."
            }
        }
        val confidence = when {
            action != null && calls.isNotEmpty() -> "عالية نسبياً (الاسم والاستدعاءات متفقان)"
            action != null -> "متوسطة (مبنية على الاسم والتوقيع)"
            else -> "منخفضة (الاسم غير وصفي؛ راجع Smali والاستدعاءات)"
        }
        return FunctionExplanation(
            signature = signature,
            readableName = "${parsed.className}.${parsed.name}",
            summaryAr = summary,
            purposeAr = purpose,
            inputsAr = inputs,
            outputAr = output,
            callsAr = callsAr,
            notesAr = notes.distinct(),
            confidenceAr = confidence
        )
    }

    fun explainClass(dexClass: DexExplorer.DexClass): ClassExplanation {
        val simpleName = dexClass.descriptor.removePrefix("L").removeSuffix(";").substringAfterLast('/')
        val words = splitWords(simpleName)
        val role = CLASS_ROLES.entries.firstOrNull { (suffix, _) ->
            simpleName.endsWith(suffix, ignoreCase = true)
        }?.value
        val summary = role?.first
            ?: "كلاس «${translateWords(words).ifBlank { simpleName }}» في حزمة ${dexClass.packageName.ifBlank { "(بدون حزمة)" }}."
        val purpose = role?.second ?: "يجمع بيانات وسلوكاً مرتبطاً بـ${translateWords(words).ifBlank { simpleName }}."
        val notes = mutableListOf<String>()
        dexClass.superclass?.let { notes += "يرث من ${readableType(it)}." }
        if (dexClass.interfaces.isNotEmpty()) {
            notes += "ينفّذ واجهات: ${dexClass.interfaces.joinToString("، ") { readableType(it) }}."
        }
        val allText = (dexClass.descriptor + " " + dexClass.methods.joinToString(" ") { it.name }).lowercase()
        CATEGORY_NOTES.forEach { (keywords, note) ->
            if (keywords.any { it in allText }) notes += note
        }
        if (dexClass.methods.any { it.name.startsWith("on") && it.name.length > 2 }) {
            notes += "يحتوي دوال أحداث دورة حياة (on*)؛ راجعها لفهم سلوكه عند الفتح والإغلاق."
        }
        return ClassExplanation(
            descriptor = dexClass.descriptor,
            readableName = simpleName,
            summaryAr = summary,
            purposeAr = purpose,
            methodCount = dexClass.methods.size,
            fieldCount = dexClass.fields.size,
            notesAr = notes.distinct()
        )
    }

    /** Explain every method of a class (bounded), ready for UI/report use. */
    fun explainClassMethods(dexClass: DexExplorer.DexClass, maxMethods: Int = 200): List<FunctionExplanation> =
        dexClass.methods.take(maxMethods.coerceIn(1, 2000)).map { explainFunction(it) }

    // ------------------------------------------------------------- internals

    private data class Parsed(val className: String, val name: String, val parameters: List<String>, val returnType: String)

    private fun parseSignature(signature: String): Parsed {
        val arrow = signature.indexOf("->")
        val classPart = if (arrow >= 0) signature.substring(0, arrow) else ""
        val rest = if (arrow >= 0) signature.substring(arrow + 2) else signature
        val paren = rest.indexOf('(')
        val name = if (paren >= 0) rest.substring(0, paren) else rest
        val close = rest.indexOf(')', paren.coerceAtLeast(0))
        val paramsRaw = if (paren >= 0 && close > paren) rest.substring(paren + 1, close) else ""
        val returnType = if (close >= 0 && close + 1 < rest.length) rest.substring(close + 1) else "V"
        return Parsed(
            className = readableType(classPart).ifBlank { "كلاس غير معروف" },
            name = name.ifBlank { "دالة" },
            parameters = splitTypes(paramsRaw),
            returnType = returnType
        )
    }

    private fun splitTypes(raw: String): List<String> {
        val types = mutableListOf<String>()
        var i = 0
        while (i < raw.length) {
            var j = i
            while (j < raw.length && raw[j] == '[') j++
            if (j >= raw.length) break
            if (raw[j] == 'L') {
                val semi = raw.indexOf(';', j)
                if (semi < 0) break
                types += raw.substring(i, semi + 1)
                i = semi + 1
            } else {
                types += raw.substring(i, j + 1)
                i = j + 1
            }
        }
        return types
    }

    private fun readableType(descriptor: String): String {
        if (descriptor.isBlank()) return ""
        var value = descriptor
        var arrays = 0
        while (value.startsWith("[")) { arrays++; value = value.substring(1) }
        val base = when (value) {
            "V" -> "void"; "Z" -> "boolean"; "B" -> "byte"; "C" -> "char"
            "S" -> "short"; "I" -> "int"; "J" -> "long"; "F" -> "float"; "D" -> "double"
            else -> value.removePrefix("L").removeSuffix(";").replace('/', '.')
        }
        return base + "[]".repeat(arrays)
    }

    private fun describeType(descriptor: String, isReturn: Boolean = false): String {
        val readable = readableType(descriptor)
        val meaning = when {
            descriptor == "V" -> "لا ترجع قيمة (تنفّذ أثراً جانبياً فقط)"
            descriptor == "Z" -> "قيمة منطقية (صح/خطأ)؛ غالباً نتيجة فحص أو شرط"
            descriptor in setOf("I", "J", "S", "B") -> "عدد صحيح؛ غالباً عدّاد أو معرّف أو رمز حالة"
            descriptor in setOf("F", "D") -> "عدد عشري؛ غالباً قياس أو نسبة"
            descriptor == "Ljava/lang/String;" -> "نص"
            descriptor == "[B" -> "مصفوفة بايتات؛ غالباً بيانات خام أو مشفرة أو ملف"
            descriptor.startsWith("[") -> "مصفوفة من ${readableType(descriptor.drop(1))}"
            descriptor.contains("List") || descriptor.contains("Collection") -> "قائمة عناصر"
            descriptor.contains("Map") -> "خريطة مفاتيح وقيم"
            descriptor.contains("Context") -> "سياق أندرويد للوصول لخدمات النظام والموارد"
            descriptor.contains("Intent") -> "Intent لفتح شاشة أو تمرير بيانات بين المكونات"
            descriptor.contains("View") -> "عنصر واجهة مستخدم"
            descriptor.contains("File") -> "ملف على التخزين"
            descriptor.contains("Uri") -> "معرّف مورد (رابط أو ملف)"
            else -> "كائن من نوع $readable"
        }
        return if (isReturn) "$meaning ($readable)" else "$meaning ($readable)"
    }

    private fun describeClassName(className: String): String {
        val simple = className.substringAfterLast('.')
        val role = CLASS_ROLES.entries.firstOrNull { (suffix, _) -> simple.endsWith(suffix, true) }?.value
        return if (role != null) "كلاس $simple (${role.first})" else "كلاس $simple"
    }

    private fun splitWords(name: String): List<String> {
        val clean = name.removePrefix("get").takeIf { name.startsWith("get") && name.length > 3 }
            ?.let { "get" + it } ?: name
        return clean.replace('_', ' ')
            .replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ")
            .replace(Regex("(?<=[A-Z])(?=[A-Z][a-z])"), " ")
            .split(' ', '$').filter { it.isNotBlank() }
    }

    private fun translateWords(words: List<String>): String =
        words.joinToString(" ") { word -> WORDS[word.lowercase()] ?: word }

    private val VERBS: Map<String, Pair<String, String>> = mapOf(
        "get" to ("تجلب" to "قراءة قيمة جاهزة دون تعديل الحالة غالباً."),
        "set" to ("تضبط" to "كتابة قيمة جديدة في حالة الكائن."),
        "is" to ("تفحص هل" to "إرجاع قرار منطقي يُستخدم في الشروط."),
        "has" to ("تفحص وجود" to "إرجاع قرار منطقي عن وجود عنصر أو صلاحية."),
        "can" to ("تفحص إمكانية" to "التحقق قبل تنفيذ عملية قد تفشل."),
        "check" to ("تتحقق من" to "بوابة تحقق قبل متابعة التنفيذ."),
        "verify" to ("تتحقق من صحة" to "التأكد من سلامة بيانات أو توقيع أو هوية قبل الوثوق بها."),
        "validate" to ("تتحقق من صلاحية" to "رفض المدخلات غير الصالحة مبكراً."),
        "encrypt" to ("تشفّر" to "حماية البيانات قبل حفظها أو إرسالها."),
        "decrypt" to ("تفك تشفير" to "استرجاع البيانات الأصلية من صورتها المشفرة."),
        "hash" to ("تحسب بصمة" to "إنتاج بصمة ثابتة للتحقق من السلامة أو المقارنة."),
        "sign" to ("توقّع" to "إثبات المصدر والسلامة بتوقيع رقمي."),
        "login" to ("تسجّل الدخول عبر" to "بدء جلسة مستخدم موثقة."),
        "logout" to ("تسجّل الخروج من" to "إنهاء الجلسة ومسح بياناتها."),
        "auth" to ("تصادق على" to "إثبات الهوية قبل منح الوصول."),
        "request" to ("تطلب" to "جلب بيانات أو خدمة من مصدر خارجي أو داخلي."),
        "fetch" to ("تجلب" to "تحميل بيانات عند الحاجة."),
        "download" to ("تنزّل" to "جلب ملف أو بيانات من الشبكة وحفظها."),
        "upload" to ("ترفع" to "إرسال ملف أو بيانات إلى خادم."),
        "send" to ("ترسل" to "تمرير بيانات أو حدث إلى وجهة أخرى."),
        "receive" to ("تستقبل" to "معالجة بيانات واردة."),
        "parse" to ("تحلّل" to "تحويل نص/بيانات خام إلى بنية قابلة للاستخدام."),
        "encode" to ("ترمّز" to "تحويل البيانات لصيغة نقل أو تخزين."),
        "decode" to ("تفك ترميز" to "استرجاع البيانات من صيغة مرمزة."),
        "create" to ("تنشئ" to "بناء كائن أو مورد جديد."),
        "build" to ("تبني" to "تجميع مكوّنات في ناتج نهائي."),
        "make" to ("تصنع" to "إنتاج قيمة أو كائن جديد."),
        "delete" to ("تحذف" to "إزالة بيانات أو مورد نهائياً."),
        "remove" to ("تزيل" to "إخراج عنصر من مجموعة أو حالة."),
        "update" to ("تحدّث" to "مزامنة الحالة مع أحدث قيمة."),
        "save" to ("تحفظ" to "تثبيت البيانات لتبقى بعد الإغلاق."),
        "load" to ("تحمّل" to "قراءة بيانات محفوظة أو موارد."),
        "read" to ("تقرأ" to "جلب محتوى دون تعديله."),
        "write" to ("تكتب" to "حفظ محتوى في ملف أو مخزن."),
        "open" to ("تفتح" to "بدء استخدام مورد أو شاشة."),
        "close" to ("تغلق" to "تحرير مورد وإنهاء استخدامه بأمان."),
        "init" to ("تهيئ" to "إعداد الحالة الأولية قبل الاستخدام."),
        "start" to ("تبدأ" to "تشغيل عملية أو خدمة."),
        "stop" to ("توقف" to "إنهاء عملية جارية وتحرير مواردها."),
        "show" to ("تعرض" to "إظهار واجهة أو رسالة للمستخدم."),
        "hide" to ("تخفي" to "إخفاء واجهة أو عنصر."),
        "find" to ("تبحث عن" to "العثور على عنصر مطابق."),
        "search" to ("تبحث في" to "تصفية النتائج حسب معيار."),
        "convert" to ("تحوّل" to "نقل البيانات بين صيغتين."),
        "format" to ("تنسّق" to "عرض البيانات بصيغة مقروءة."),
        "generate" to ("تولّد" to "إنتاج قيمة جديدة كمعرّف أو مفتاح."),
        "refresh" to ("تنعش" to "إعادة جلب أحدث حالة."),
        "connect" to ("تصل بـ" to "فتح قناة اتصال."),
        "disconnect" to ("تفصل" to "إغلاق قناة الاتصال."),
        "handle" to ("تعالج" to "الاستجابة لحدث أو خطأ."),
        "process" to ("تعالج" to "تنفيذ خطوات على بيانات واردة."),
        "calculate" to ("تحسب" to "اشتقاق قيمة من مدخلات."),
        "compare" to ("تقارن" to "تحديد العلاقة أو الترتيب بين قيمتين."),
        "register" to ("تسجّل" to "إضافة مستمع أو مكوّن لقائمة فعالة."),
        "unregister" to ("تلغي تسجيل" to "إزالة مستمع أو مكوّن من القائمة الفعالة."),
        "on" to ("تستجيب لحدث" to "معالج حدث من دورة حياة أو واجهة.")
    )

    private val WORDS: Map<String, String> = mapOf(
        "user" to "المستخدم", "users" to "المستخدمين", "token" to "الرمز", "access" to "الوصول",
        "refresh" to "التجديد", "password" to "كلمة المرور", "key" to "المفتاح", "secret" to "السر",
        "data" to "البيانات", "file" to "الملف", "files" to "الملفات", "image" to "الصورة",
        "name" to "الاسم", "id" to "المعرّف", "url" to "الرابط", "api" to "الواجهة البرمجية",
        "config" to "الإعدادات", "settings" to "الإعدادات", "session" to "الجلسة",
        "device" to "الجهاز", "network" to "الشبكة", "server" to "الخادم", "response" to "الاستجابة",
        "request" to "الطلب", "error" to "الخطأ", "message" to "الرسالة", "list" to "القائمة",
        "item" to "العنصر", "items" to "العناصر", "count" to "العدد", "time" to "الوقت",
        "date" to "التاريخ", "version" to "الإصدار", "package" to "الحزمة", "permission" to "الصلاحية",
        "signature" to "التوقيع", "certificate" to "الشهادة", "account" to "الحساب",
        "profile" to "الملف الشخصي", "cache" to "الذاكرة المؤقتة", "database" to "قاعدة البيانات",
        "content" to "المحتوى", "text" to "النص", "value" to "القيمة", "result" to "النتيجة",
        "state" to "الحالة", "status" to "الحالة", "info" to "المعلومات", "detail" to "التفاصيل",
        "details" to "التفاصيل", "history" to "السجل", "location" to "الموقع", "channel" to "القناة",
        "stream" to "البث", "video" to "الفيديو", "audio" to "الصوت", "media" to "الوسائط"
    )

    private val CLASS_ROLES: Map<String, Pair<String, String>> = mapOf(
        "Activity" to ("شاشة أندرويد" to "واجهة مرئية يتفاعل معها المستخدم."),
        "Fragment" to ("جزء شاشة" to "وحدة واجهة قابلة لإعادة الاستخدام داخل شاشة."),
        "Service" to ("خدمة خلفية" to "عمل طويل دون واجهة مباشرة."),
        "Receiver" to ("مستقبل أحداث نظام" to "الاستجابة لبثوث النظام أو التطبيقات."),
        "Provider" to ("مزود بيانات" to "مشاركة بيانات منظمة بين المكونات."),
        "ViewModel" to ("نموذج عرض" to "حفظ حالة الشاشة ومنطقها بعيداً عن الواجهة."),
        "Repository" to ("مستودع بيانات" to "توحيد الوصول للبيانات من الشبكة والتخزين."),
        "Manager" to ("مدير مكوّن" to "تنسيق دورة حياة مكوّن وعملياته."),
        "Helper" to ("مساعد" to "دوال مساندة مشتركة."),
        "Util" to ("أدوات" to "دوال عامة قابلة لإعادة الاستخدام."),
        "Utils" to ("أدوات" to "دوال عامة قابلة لإعادة الاستخدام."),
        "Adapter" to ("محول عرض" to "ربط البيانات بعناصر القوائم."),
        "Client" to ("عميل اتصال" to "التحدث مع خادم أو خدمة خارجية."),
        "Api" to ("واجهة برمجية" to "تعريف طلبات الخادم واستجاباته."),
        "Database" to ("قاعدة بيانات" to "حفظ البيانات المنظمة محلياً."),
        "Dao" to ("وصول بيانات" to "استعلامات قاعدة البيانات."),
        "Model" to ("نموذج بيانات" to "تمثيل بنية بيانات."),
        "Entity" to ("كيان بيانات" to "صف في قاعدة البيانات."),
        "Factory" to ("مصنع كائنات" to "إنشاء كائنات بإعداد موحد."),
        "Builder" to ("بانٍ" to "تجميع كائن معقد خطوة بخطوة."),
        "Listener" to ("مستمع أحداث" to "الاستجابة عند وقوع حدث."),
        "Callback" to ("رد نداء" to "إشعار بنتيجة عملية غير متزامنة."),
        "Task" to ("مهمة" to "وحدة عمل مجدولة أو خلفية."),
        "Worker" to ("عامل خلفي" to "تنفيذ عمل مؤجل أو دوري."),
        "Crypto" to ("تشفير" to "حماية البيانات واسترجاعها."),
        "Auth" to ("مصادقة" to "إثبات الهوية وإدارة الجلسة.")
    )

    private val CATEGORY_NOTES: List<Pair<List<String>, String>> = listOf(
        listOf("cipher", "encrypt", "decrypt", "secretkey", "messagedigest", "signature", "keystore") to
            "تلمس التشفير/التوقيع؛ نقطة مهمة لفهم حماية البيانات والمفاتيح.",
        listOf("http", "url", "socket", "okhttp", "retrofit", "request", "response") to
            "تلمس الشبكة؛ غالباً نقطة اتصال بخادم أو API.",
        listOf("sharedpreferences", "sqlite", "database", "room", "fileoutput", "fileinput") to
            "تلمس التخزين المحلي؛ راجع ما يُحفظ وأين.",
        listOf("class.forname", "getmethod", "getfield", "invoke", "reflection") to
            "تستخدم انعكاساً (Reflection)؛ قد تخفي استدعاءات غير ظاهرة في التحليل الثابت.",
        listOf("loadlibrary", "system.load", "native") to
            "تتصل بكود أصلي (Native)؛ المنطق الفعلي قد يكون داخل مكتبة .so.",
        listOf("token", "password", "credential", "authorization", "bearer") to
            "تتعامل مع بيانات اعتماد؛ راجع مصدرها وطريقة حفظها وإرسالها.",
        listOf("root", "su ", "/system/bin", "magisk", "frida", "xposed", "emulator", "debugger") to
            "قد تكون جزءاً من فحوص بيئة/حماية (Root/Frida/محاكي).",
        listOf("intent", "startactivity", "broadcast") to
            "تنقّل بين مكونات أندرويد أو ترسل أحداثاً بينها."
    )
}
