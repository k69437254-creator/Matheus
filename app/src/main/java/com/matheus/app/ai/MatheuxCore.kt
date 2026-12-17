package com.matheus.app.ai

import com.matheus.app.core.*
import com.matheus.app.apk.DexExplorer

/** Local retrieval layer: the model receives only facts that exist in the current analysis session. */
class MatheuxEvidenceRetriever {
    data class Match(val title: String, val source: String, val detail: String, val confidence: Confidence, val evidenceId: String)
    fun find(report: UnifiedAnalysisReport, query: String, limit: Int = 30): List<Match> {
        val tokens = query.lowercase().split(Regex("""[^\p{L}\p{N}_$]+""")).filter { it.length >= 3 }.distinct()
        if (tokens.isEmpty()) return emptyList()
        return report.session.evidence.asSequence().filter { it.kind != EvidenceKind.SECRET_CANDIDATE }.mapNotNull { evidence ->
            val haystack = (evidence.source + " " + evidence.value + " " + evidence.details.values.joinToString(" ")).lowercase()
            val score = tokens.count(haystack::contains)
            if (score == 0) null else Match(evidence.kind.name, evidence.source, redact(evidence.value), evidence.confidence, evidence.id) to score
        }.sortedByDescending { it.second }.take(limit).map { it.first }.toList()
    }
    private fun redact(text: String) = text.replace(Regex("(?i)(authorization|bearer|token|password|secret|api[_-]?key)=?[^&\\s]+"), "$1=[REDACTED]").take(2_000)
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

    fun systemPrompt(): String = """
أنت Matheux داخل Matheus. استخدم الأدلة المرفقة فقط. لا تخترع أسماء Classes أو Methods أو نتائج تنفيذ. ميّز بوضوح بين CONFIRMED وINFERRED وPOSSIBLE. إذا طلب المستخدم تنفيذ Frida، افصل بين توليد السكربت والتحقق والتنفيذ، واذكر أن عدم توفر backend يعني عدم حدوث تنفيذ. لا تعرض قيم الأسرار.
""".trimIndent()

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
