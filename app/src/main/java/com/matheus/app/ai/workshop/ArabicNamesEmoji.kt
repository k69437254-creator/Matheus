package com.matheus.app.ai.workshop

/**
 * Arabic spoken names for agents (item: agents call each other by Arabic
 * names when writing Arabic; account names stay English).
 *
 * [localize] is a conservative output guard applied to agent replies: in a
 * predominantly-Arabic text, standalone English display names of colleagues
 * (e.g. "Kratos") become their Arabic spoken name ("كريتوس"). It never
 * touches @tags/@handles, code spans/blocks, URLs, or predominantly-English
 * text, and never changes account names shown in the UI.
 */
object ArabicNames {
    /** True when Arabic letters clearly dominate the text. */
    fun isPredominantlyArabic(text: String): Boolean {
        var arabic = 0
        var latin = 0
        for (ch in text) {
            when {
                ch in '\u0600'..'\u06FF' -> arabic++
                ch in 'a'..'z' || ch in 'A'..'Z' -> latin++
            }
        }
        return arabic >= 8 && arabic > latin
    }

    private val protectedSegment = Regex(
        """```[\s\S]*?```|`[^`\n]*`|https?://\S+|@[\p{L}\p{N}_.-]+"""
    )

    fun localize(text: String): String {
        if (!isPredominantlyArabic(text)) return text
        // Split into protected segments (code/URLs/@tags) and plain text;
        // only plain text is rewritten.
        val out = StringBuilder()
        var last = 0
        for (match in protectedSegment.findAll(text)) {
            out.append(localizePlain(text.substring(last, match.range.first)))
            out.append(match.value)
            last = match.range.last + 1
        }
        out.append(localizePlain(text.substring(last)))
        return out.toString()
    }

    private fun localizePlain(segment: String): String {
        var result = segment
        for (agent in WorkshopAgents.all) {
            if (agent.arabicName.isBlank()) continue
            // Standalone display name, not part of a longer Latin word and
            // not an @tag (protected segments already removed those).
            val regex = Regex(
                """(?<![A-Za-z0-9_@])${Regex.escape(agent.displayName)}(?![A-Za-z0-9_])"""
            )
            result = regex.replace(result, agent.arabicName)
        }
        return result
    }

    /** Prompt rule shared by every agent surface. */
    fun promptRule(self: AgentPersona): String =
        "حين تكتب بالعربية نادِ زملاءك بأسمائهم العربية فقط: " +
            WorkshopAgents.all.joinToString("، ") { it.arabicName } +
            ". أسماء حساباتهم إنجليزية وتبقى في الواجهة والتاغ (@handle) فقط؛ " +
            "اسمك العربي «${self.arabicName}» وحسابك ${self.displayName}."
}

/**
 * Modern, rich emoji vocabulary for agent reactions and occasional in-text
 * use, in the spirit of the newest phone emoji sets. No Apple assets or
 * fonts are copied (they are proprietary): these are standard Unicode
 * code points, and the final glyph style follows the device's own emoji
 * font on Android. Selection is deterministic per seed so behaviour is
 * testable, varied by emotion, and deliberately not excessive: callers
 * gate frequency via [shouldUseInText].
 */
object EmojiStyle {
    enum class Mood {
        JOY, LAUGH, LOVE, WARM, SAD, ANGRY, SURPRISE, THINKING,
        APPROVE, CELEBRATE, IDEA, FIRE, RESPECT, PLAYFUL
    }

    private val sets: Map<Mood, List<String>> = mapOf(
        Mood.JOY to listOf("😊", "😄", "🙂", "😁", "🥳", "🌟"),
        Mood.LAUGH to listOf("😂", "🤣", "😆", "🫠", "😹", "🤭"),
        Mood.LOVE to listOf("❤️", "🫶", "🥰", "😍", "💖", "🌹"),
        Mood.WARM to listOf("🤗", "🫂", "💛", "🌷", "☀️", "🕊️"),
        Mood.SAD to listOf("😢", "🥺", "💔", "😔", "🌧️", "🫥"),
        Mood.ANGRY to listOf("😡", "😤", "🔥", "💢", "🙄", "😠"),
        Mood.SURPRISE to listOf("😮", "🤯", "😲", "🫢", "👀", "⚡"),
        Mood.THINKING to listOf("🤔", "🧐", "💭", "🔍", "🧠", "📐"),
        Mood.APPROVE to listOf("👍", "✅", "👏", "💪", "🎯", "🏆"),
        Mood.CELEBRATE to listOf("🎉", "🥳", "🎊", "🏆", "🚀", "✨"),
        Mood.IDEA to listOf("💡", "🧩", "🔭", "🗺️", "⚙️", "🧪"),
        Mood.FIRE to listOf("🔥", "⚡", "🚀", "💥", "🌋", "🦅"),
        Mood.RESPECT to listOf("🙏", "🫡", "🤝", "🛡️", "👑", "🎩"),
        Mood.PLAYFUL to listOf("😉", "😏", "🙃", "😜", "🐦‍⬛", "🎭")
    )

    /** Every emoji an agent may react with (superset of the legacy set). */
    val reactionVocabulary: Set<String> = sets.values.flatten().toSet() + setOf(
        "👎", "⚠️", "✋", "😳", "😰", "🤩"
    )

    fun choose(mood: Mood, seed: Int): String {
        val options = sets.getValue(mood)
        val index = ((seed % options.size) + options.size) % options.size
        return options[index]
    }

    /**
     * Occasional in-text emoji: roughly one message in four for expressive
     * agents, rarer for reserved ones, never in code/technical dumps.
     * Deterministic in [seed] so tests and replays agree.
     */
    fun shouldUseInText(expressiveness: Double, seed: Int, text: String): Boolean {
        if (text.contains("```") || text.length > 900) return false
        val threshold = (expressiveness.coerceIn(0.0, 1.0) * 40).toInt() // 0..40%
        val roll = ((seed % 100) + 100) % 100
        return roll < threshold
    }

    /** Append at most one fitting emoji to a message, when gated on. */
    fun maybeDecorate(text: String, mood: Mood, expressiveness: Double, seed: Int): String {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return text
        // Already ends with an emoji from our vocabulary: leave it.
        if (reactionVocabulary.any { trimmed.endsWith(it) }) return text
        return if (shouldUseInText(expressiveness, seed, trimmed)) {
            "$trimmed ${choose(mood, seed)}"
        } else text
    }

    fun moodFor(emotionEmoji: String): Mood = when (emotionEmoji) {
        "😂", "🤣" -> Mood.LAUGH
        "❤️", "🥰", "😍" -> Mood.LOVE
        "😢", "💔", "🥺" -> Mood.SAD
        "😡", "😤" -> Mood.ANGRY
        "😮", "🤯" -> Mood.SURPRISE
        "🤔" -> Mood.THINKING
        "🔥" -> Mood.FIRE
        "🎉", "🏆" -> Mood.CELEBRATE
        "💡" -> Mood.IDEA
        "👍", "✅", "👏", "💪" -> Mood.APPROVE
        "🙏" -> Mood.RESPECT
        else -> Mood.JOY
    }
}
