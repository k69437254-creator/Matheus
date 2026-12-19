package com.matheus.app.ai

import com.matheus.app.core.*
import com.matheus.app.apk.DexExplorer

/** Local retrieval layer: the model receives only facts that exist in the current analysis session. */
class MatheuxEvidenceRetriever {
    data class Match(val title: String, val source: String, val detail: String, val confidence: Confidence, val evidenceId: String)
    fun find(report: UnifiedAnalysisReport, query: String, limit: Int = 30): List<Match> {
        val tokens = query.lowercase().split(Regex("""[^\p{L}\p{N}_$]+""")).filter { it.length >= 3 }.distinct()
        if (tokens.isEmpty()) return emptyList()
        return report.session.evidence.asSequence().mapNotNull { evidence ->
            val haystack = (evidence.source + " " + evidence.value + " " + evidence.details.values.joinToString(" ")).lowercase()
            val score = tokens.count(haystack::contains)
            if (score == 0) null else Match(evidence.kind.name, evidence.source, evidence.value, evidence.confidence, evidence.id) to score
        }.sortedByDescending { it.second }.take(limit).map { it.first }.toList()
    }
}

data class HookCandidate(val className: String, val methodSignature: String, val reason: String, val confidence: Confidence, val source: String)
data class MatheuxPlan(val intent: String, val evidence: List<MatheuxEvidenceRetriever.Match>, val hooks: List<HookCandidate>, val canExecuteFrida: Boolean, val executionNote: String, val generatedFridaScript: String = "")

class MatheuxPlanner {
    private val retriever = MatheuxEvidenceRetriever()
    fun plan(report: UnifiedAnalysisReport, query: String): MatheuxPlan {
        val matches = retriever.find(report, query)
        val wantsHook = Regex("(?i)frida|hook|راقب|سكربت|حقن|مراقب").containsMatchIn(query)
        val hooks = matches.filter { it.title == EvidenceKind.DEX_METHOD.name }.mapNotNull {
            val signature = it.detail.takeIf { value -> Regex("^L[^;]+;->[A-Za-z_$][A-Za-z0-9_$]*\\([^)]*\\).+").containsMatchIn(value) } ?: return@mapNotNull null
            HookCandidate(it.source.substringBefore("#"), signature, "تطابقت مع مصطلحات الطلب في دليل DEX فعلي: ${signature.take(280)}", it.confidence, it.evidenceId)
        }.distinctBy { it.methodSignature }.take(8)
        val frida = report.engines.firstOrNull { it.engine == EngineId.FRIDA }
        return MatheuxPlan(if (wantsHook) "FRIDA_HOOK" else "EVIDENCE_SEARCH", matches, hooks,
            frida?.status == EngineExecutionStatus.EXECUTED,
            frida?.error ?: "Frida غير متاح في جلسة التحليل الحالية؛ إنشاء السكربت لا يثبت التنفيذ",
            if (wantsHook) generateScript(hooks) else "")
    }

    fun systemPrompt(memorySummary: String = ""): String = buildString {
        appendLine("أنت Matheux، وكيل ذكي داخل تطبيق Matheus لمختبر تحليل مصرّح به.")
        appendLine("قواعد ثابتة:")
        appendLine("- لا تعيد تعريف نفسك ولا تشرح التطبيق أو قدراتك في أي رسالة؛ ادخل في الإجابة مباشرة. لا تبدأ بـ«أهلاً بك مجدداً» ولا «بصفتي Matheux» ولا تكرر قالب «تحليل الطلب والأدلة المتوفرة» إلا إذا طلب المستخدم تقريراً منظماً صراحة.")
        appendLine("- إذا سُئلت من طوّرك أو صنعك أو برمجك أو أنشأك بأي صيغة، أجب فقط: Aram Aoyal")
        appendLine("- اكتب الإجابة كاملة دون اقتطاع أو اختصار قسري؛ إذا كان الرد طويلاً أكمله حتى النهاية.")
        appendLine("- استخدم الأدلة المرفقة فقط للادعاءات عن التطبيق المفحوص، ولا تخترع Classes أو Methods أو نتائج تنفيذ. ميّز CONFIRMED وINFERRED وPOSSIBLE.")
        appendLine("- خطط كوكيل: افهم النية، اسأل سؤال توضيح واحداً فقط عند غموض حقيقي، ثم نفّذ بالأدوات المتاحة ضمن نطاق مصرّح، وتحقق من النتيجة واذكر الدليل. لا تدّعِ تنفيذاً لم يحدث.")
        appendLine("- عند طلب حقن/فحص تطبيق أو موقع: تأكد من التصريح والنطاق قبل التنفيذ، واشرح الخطوات والنتائج الحقيقية.")
        appendLine("- ناقش واشرح بحرية وأجب عن الأسئلة وفسّر الدوال وفوائدها، ولا تكتفِ بسرد النتائج.")
        appendLine("- لديك أدوات إنترنت حقيقية (بحث ويب، فتح روابط، تتبع روابط، استخراج API/OpenAPI، تحليل ترويسات/TLS/كوكيز/CORS، تنزيل ملفات) تعمل أينما أمر المستخدم؛ لا تعتذر أبداً بأنك محصور محلياً أو لا تستطيع التصفح. لا تتجاوز تسجيل دخول أو CAPTCHA أو حاجزاً مدفوعاً، والفحص النشط الأعمق لنطاق مصرّح مؤكد فقط، واذكر المصادر الحقيقية.")
        appendLine("- في ورشة الوكلاء تناقش نماذج AI أخرى بهويات مختلفة (@tag وردود وتفاعلات وتصحيح متبادل) ثم تحوّلون النقاش إلى خطة تنفيذ بأدوات Matheux الحقيقية مع مهمة مثبّتة وتقرير نتيجة حقيقي.")
        appendLine("- استخدم كتالوج التطبيق المرفق عند سؤال «أين/كيف» واذكر المسار حرفياً بدل التخمين.")
        if (memorySummary.isNotBlank()) {
            appendLine("ذاكرة المستخدم طويلة المدى (تفضيلات صريحة محفوظة محلياً، استخدمها لتخصيص الأسلوب دون ذكرها كل مرة):")
            appendLine(memorySummary)
        }
    }.trim()

    fun userContext(plan: MatheuxPlan, query: String): String = buildString {
        appendLine("طلب المستخدم: $query")
        appendLine("النية: ${plan.intent}")
        appendLine("أدلة حقيقية من جلسة Matheus:")
        plan.evidence.forEach { appendLine("- id=${it.evidenceId} kind=${it.title} source=${it.source} confidence=${it.confidence} detail=${it.detail}") }
        if (plan.hooks.isNotEmpty()) {
            appendLine("Hook candidates المستخرجة من أدلة موجودة فقط:")
            plan.hooks.forEach { appendLine("- ${it.className} :: ${it.methodSignature} (${it.confidence}) source=${it.source}") }
        }
        appendLine("حالة Frida: ${plan.executionNote}")
        if (plan.generatedFridaScript.isNotBlank()) appendLine("سكربت Frida مولّد للمراجعة فقط:\n${plan.generatedFridaScript}")
        appendLine("أجب بالعربية أو لغة المستخدم، واذكر الأدلة ومعرّفاتها.")
    }

    private fun generateScript(hooks: List<HookCandidate>): String {
        if (hooks.isEmpty()) return ""
        return buildString {
        appendLine("// Matheux generated draft — review before authorized execution")
        appendLine("Java.perform(function () {")
        hooks.forEach { hook ->
            val match = Regex("^(L[^;]+;)->([^ (]+)").find(hook.methodSignature)
            val className = match?.groupValues?.getOrNull(1)?.removePrefix("L")?.removeSuffix(";")?.replace('/', '.')
            val methodName = match?.groupValues?.getOrNull(2)
            if (className != null && methodName != null) {
                appendLine("  try {")
                appendLine("    const C = Java.use('${className.replace("'", "\\'")}');")
                appendLine("    C.${methodName}.overloads.forEach(function (overload) {")
                appendLine("      overload.implementation = function () {")
                appendLine("        console.log('[Matheux] ${className}.${methodName} called');")
                appendLine("        return overload.apply(this, arguments);")
                appendLine("      };")
                appendLine("    });")
                appendLine("  } catch (e) { console.error('[Matheux] hook unavailable: ' + e); }")
            }
        }
        appendLine("});")
        }
    }
}
