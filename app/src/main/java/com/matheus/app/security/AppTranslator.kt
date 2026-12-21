package com.matheus.app.security

import com.matheus.app.apk.ApkEditor
import com.matheus.app.apk.DexExplorer
import com.matheus.app.io.StreamCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Extract translatable strings from an APK (ZIP) and apply translations to
 * source-form `res/values-<locale>/strings.xml` entries in a new APK copy.
 *
 * Honest limits (also surfaced in every report):
 * - In a compiled APK, `res/values/strings.xml` normally does NOT exist as
 *   text: string resources are compiled into the binary `resources.arsc`,
 *   and layouts/manifests are binary AXML. This tool cannot rewrite
 *   `resources.arsc`; only source-text `strings.xml` entries actually
 *   present in the archive are replaced. Real localization of a compiled
 *   APK requires rebuilding from source with `res/values-<locale>/`.
 * - DEX strings are extracted for reference/dictionary building only
 *   (via [DexExplorer]); they are never rewritten in place.
 * - Any modification invalidates the original signature. The output must
 *   be re-signed with an authorized key via [ApkEditor] (v1 JAR signing;
 *   see ApkEditor docs for v2/v3 limits). Keeping the *original*
 *   signature is impossible without the original private key.
 */
object AppTranslator {

    private const val MAX_ENTRIES = 20_000
    private const val MAX_TEXT_ENTRY_BYTES = 16 * 1024 * 1024
    private const val MAX_DEX_STRINGS = 5_000
    private const val MAX_TOTAL_ENTRIES = 50_000

    enum class EntryKind { STRINGS_XML, JSON, XML_TEXT, TEXT, DEX_STRING }

    data class TranslatableEntry(
        val key: String,
        /** Archive path the string came from, e.g. res/values/strings.xml. */
        val source: String,
        /** Locale qualifier from res/values-<locale>, or null for default/text. */
        val locale: String?,
        val value: String,
        val kind: EntryKind
    )

    data class TranslationBundle(
        val apkName: String,
        val entries: List<TranslatableEntry>,
        val stringsXmlPaths: List<String>,
        val dexPaths: List<String>,
        val hasResourcesArsc: Boolean,
        val warnings: List<String>
    ) {
        /**
         * key -> original value. Default-locale strings.xml entries win;
         * DEX strings are excluded (reference only, not replaceable).
         */
        fun dictionary(): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            val ordered = entries
                .filter { it.kind != EntryKind.DEX_STRING }
                .sortedWith(compareBy({ it.locale != null }, { it.kind != EntryKind.STRINGS_XML }))
            ordered.forEach { entry -> result.putIfAbsent(entry.key, entry.value) }
            return result
        }

        /** Translation-pack JSON: fill `translations` values, keep keys. */
        fun toJson(): String {
            val root = JSONObject()
            root.put("apk", apkName)
            root.put("format", "matheus-translation-bundle/1")
            root.put("hasResourcesArsc", hasResourcesArsc)
            val dictionaryJson = JSONObject()
            dictionary().forEach { (k, v) -> dictionaryJson.put(k, v) }
            root.put("dictionary", dictionaryJson)
            val translationsJson = JSONObject()
            dictionary().keys.forEach { translationsJson.put(it, "") }
            root.put("translations", translationsJson)
            val entriesJson = JSONArray()
            entries.forEach { entry ->
                entriesJson.put(
                    JSONObject()
                        .put("key", entry.key)
                        .put("source", entry.source)
                        .put("locale", entry.locale ?: JSONObject.NULL)
                        .put("kind", entry.kind.name)
                        .put("value", entry.value)
                        .put("translation", "")
                )
            }
            root.put("entries", entriesJson)
            root.put("warnings", JSONArray(warnings))
            return root.toString(2)
        }
    }

    data class TranslationReport(
        val input: File,
        val output: File,
        val replacedEntries: Int,
        val replacedStrings: Int,
        val unmatchedKeys: List<String>,
        val signed: Boolean,
        val signerSubject: String?,
        val warnings: List<String>
    ) {
        fun render(): String = buildString {
            appendLine("ترجمة APK: ${input.name} ← ${output.name}")
            appendLine("ملفات strings.xml مستبدلة: $replacedEntries؛ سلاسل مترجمة مطبقة: $replacedStrings")
            appendLine("مفاتيح بلا مقابل: ${unmatchedKeys.size}${if (unmatchedKeys.isNotEmpty()) " (${unmatchedKeys.take(20).joinToString()})" else ""}")
            appendLine(
                if (signed) "موقّعة بمفتاح مصرّح عبر ApkEditor: ${signerSubject ?: "?"} (توقيع v1)"
                else "غير موقّعة: يجب إعادة التوقيع بمفتاح مصرّح عبر ApkEditor قبل التثبيت"
            )
            warnings.forEach { appendLine("تحذير: $it") }
        }.trimEnd()
    }

    private val LIMIT_WARNINGS = listOf(
        "resources.arsc الثنائي لا يُعدَّل بهذه الطريقة: السلاسل المترجمة فعلياً في APK مصرّف تعيش فيه، واستبدال strings.xml المصدرية وحده لا يغيّر نصوص التطبيق المصرّفة؛ الترجمة الحقيقية تتطلب إعادة بناء من المصدر مع res/values-<locale>/strings.xml",
        "أي تعديل يُبطل توقيع APK الأصلي: أعد التوقيع بمفتاح مصرّح عبر ApkEditor (توقيع v1؛ راجع حدود v2/v3 في ApkEditor)، والحفاظ على نفس توقيع الأصلي مستحيل دون مفتاحه الخاص",
        "سلاسل DEX مستخرجة للمرجع وبناء القاموس فقط ولا تُستبدل داخل DEX"
    )

    // ------------------------------------------------------------- extract
    fun extract(apk: File): TranslationBundle {
        require(apk.isFile && apk.canRead()) { "APK غير موجود أو غير قابل للقراءة: ${apk.path}" }
        val entries = mutableListOf<TranslatableEntry>()
        val stringsXmlPaths = mutableListOf<String>()
        val dexPaths = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var hasArsc = false
        var dexStrings = 0

        ZipFile(apk).use { zip ->
            val zipEntries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
            require(zipEntries.size <= MAX_ENTRIES) { "عدد ملفات APK يتجاوز الحد $MAX_ENTRIES" }
            for (entry in zipEntries) {
                if (entries.size >= MAX_TOTAL_ENTRIES) {
                    warnings += "بلغ الاستخراج حد $MAX_TOTAL_ENTRIES سلسلة؛ توقف"
                    break
                }
                val name = entry.name
                when {
                    name == "resources.arsc" -> hasArsc = true
                    isStringsXmlPath(name) -> {
                        val bytes = readBounded(zip, entry, warnings) ?: continue
                        if (!looksLikeTextXml(bytes)) {
                            warnings += "$name ثنائي (AXML مصرّف) وليس XML مصدرياً؛ لا يمكن استخراج/استبدال سلاسله نصياً"
                            continue
                        }
                        stringsXmlPaths += name
                        entries += parseStringsXml(name, String(bytes, Charsets.UTF_8))
                    }
                    name.matches(Regex("""classes(\d*)\.dex""")) -> {
                        dexPaths += name
                        if (entry.size > DexExplorer.DEFAULT_MAX_DEX_BYTES) {
                            warnings += "$name يتجاوز حد تحليل DEX؛ لم تُستخرج سلاسله"
                            continue
                        }
                        val bytes = zip.getInputStream(entry).use {
                            StreamCompat.readUpTo(it, DexExplorer.DEFAULT_MAX_DEX_BYTES + 1)
                        }
                        DexExplorer.analyze(name, bytes)
                            .onSuccess { index ->
                                if (index.truncated) warnings += "$name: سلاسل DEX مقتطعة عند حدود التحليل"
                                index.strings.forEachIndexed { i, value ->
                                    if (dexStrings >= MAX_DEX_STRINGS) return@forEachIndexed
                                    if (isHumanText(value)) {
                                        entries += TranslatableEntry(
                                            key = "dex:$name:$i", source = name, locale = null,
                                            value = value, kind = EntryKind.DEX_STRING
                                        )
                                        dexStrings++
                                    }
                                }
                            }
                            .onFailure { warnings += "تعذر تحليل $name لاستخراج السلاسل: ${it.message ?: it.javaClass.simpleName}" }
                    }
                    isTranslatableTextPath(name) -> {
                        val bytes = readBounded(zip, entry, warnings) ?: continue
                        val text = String(bytes, Charsets.UTF_8)
                        entries += when {
                            name.endsWith(".json", true) -> parseJsonStrings(name, text, warnings)
                            name.endsWith(".xml", true) -> parseGenericXmlText(name, text)
                            else -> parsePlainText(name, text)
                        }
                    }
                }
            }
        }
        if (hasArsc) warnings += "يوجد resources.arsc: نصوص الموارد المصرّفة فيه لن تتغير باستبدال strings.xml"
        if (stringsXmlPaths.isEmpty()) {
            warnings += "لا ملفات res/values-<locale>/strings.xml مصدرية نصية في الأرشيف (المعتاد في APK مصرّف)؛ التطبيق المباشر للترجمات لن يجد ما يستبدله"
        }
        warnings += LIMIT_WARNINGS
        return TranslationBundle(apk.name, entries, stringsXmlPaths, dexPaths, hasArsc, warnings.distinct())
    }

    // --------------------------------------------------------------- apply
    /**
     * Write a new APK copy with [translations] applied to source-text
     * `res/values-<locale>/strings.xml` entries; every other entry is copied
     * byte-for-byte. Translation keys may be plain string names (`app_name`)
     * or path-qualified (`res/values-ar/strings.xml:app_name`).
     *
     * When [signingKey] is supplied the result is re-signed through
     * [ApkEditor] with that authorized key; otherwise the output is
     * unsigned and must be signed before installation.
     */
    fun applyTranslations(
        apk: File,
        translations: Map<String, String>,
        output: File,
        signingKey: ApkEditor.SigningKey? = null
    ): TranslationReport {
        require(apk.isFile && apk.canRead()) { "APK غير موجود أو غير قابل للقراءة: ${apk.path}" }
        require(apk.canonicalFile != output.canonicalFile) { "ملف الإخراج يجب أن يختلف عن APK الأصلي" }
        val usable = translations.filterValues { it.isNotEmpty() }
        val warnings = mutableListOf<String>()
        val matchedKeys = mutableSetOf<String>()
        var replacedStrings = 0

        // Compute replaced strings.xml contents first so both the plain-zip
        // and ApkEditor-signed paths share identical replacement logic.
        val replacements = LinkedHashMap<String, ByteArray>()
        var hasArsc = false
        ZipFile(apk).use { zip ->
            val zipEntries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
            require(zipEntries.size <= MAX_ENTRIES) { "عدد ملفات APK يتجاوز الحد $MAX_ENTRIES" }
            for (entry in zipEntries) {
                if (entry.name == "resources.arsc") hasArsc = true
                if (!isStringsXmlPath(entry.name)) continue
                val bytes = readBounded(zip, entry, warnings) ?: continue
                if (!looksLikeTextXml(bytes)) {
                    warnings += "${entry.name} ثنائي (AXML مصرّف)؛ لم يُستبدل"
                    continue
                }
                val original = String(bytes, Charsets.UTF_8)
                val (updated, count, matched) = replaceStringsXml(entry.name, original, usable)
                if (count > 0) {
                    replacements[entry.name] = updated.toByteArray(Charsets.UTF_8)
                    replacedStrings += count
                    matchedKeys += matched
                }
            }
        }
        if (replacements.isEmpty()) {
            warnings += "لم تُستبدل أي سلسلة: لا strings.xml مصدرية مطابقة لمفاتيح الترجمة"
        }
        if (hasArsc) warnings += "resources.arsc نُسخ كما هو دون تعديل؛ نصوص الموارد المصرّفة فيه لن تعكس الترجمة"
        warnings += LIMIT_WARNINGS

        output.parentFile?.mkdirs()
        var signed = false
        var signerSubject: String? = null
        if (signingKey != null && replacements.isNotEmpty()) {
            val edits = replacements.map { (path, bytes) -> ApkEditor.ApkEdit.Replace(path, bytes) }
            val report = ApkEditor.applyEdits(apk, output, edits, signingKey).getOrThrow()
            signed = report.signed
            signerSubject = report.signerSubject
            warnings += report.warnings
        } else {
            copyZipWithReplacements(apk, output, replacements)
            if (signingKey != null) {
                // Nothing replaced: still honor the signing request via ApkEditor.
                val temp = File(output.parentFile ?: File("."), output.name + ".unsigned.tmp")
                try {
                    output.copyTo(temp, overwrite = true)
                    val report = ApkEditor.signV1(temp, output, signingKey).getOrThrow()
                    signed = report.signed
                    signerSubject = report.signerSubject
                    warnings += report.warnings
                } finally {
                    temp.delete()
                }
            }
        }
        val unmatched = usable.keys.filter { it !in matchedKeys }
        return TranslationReport(
            input = apk,
            output = output,
            replacedEntries = replacements.size,
            replacedStrings = replacedStrings,
            unmatchedKeys = unmatched,
            signed = signed,
            signerSubject = signerSubject,
            warnings = warnings.distinct()
        )
    }

    /** Copy the archive preserving entry bytes, method and timestamps. */
    private fun copyZipWithReplacements(apk: File, output: File, replacements: Map<String, ByteArray>) {
        ZipFile(apk).use { zip ->
            ZipOutputStream(output.outputStream().buffered()).use { out ->
                val entries = zip.entries().asSequence().toList()
                for (entry in entries) {
                    val replacement = replacements[entry.name]
                    val newEntry = ZipEntry(entry.name)
                    if (entry.time > 0) newEntry.time = entry.time
                    if (entry.isDirectory) {
                        newEntry.method = ZipEntry.STORED
                        newEntry.size = 0
                        newEntry.crc = 0
                        out.putNextEntry(newEntry)
                        out.closeEntry()
                        continue
                    }
                    val bytes: ByteArray? = replacement
                    if (bytes != null) {
                        // Replaced text: deflate (alignment of stored entries
                        // is ApkEditor.rebuild's job on the signed path).
                        newEntry.method = ZipEntry.DEFLATED
                        out.putNextEntry(newEntry)
                        out.write(bytes)
                        out.closeEntry()
                    } else if (entry.method == ZipEntry.STORED && entry.size >= 0 && entry.crc >= 0) {
                        // Preserve stored entries (e.g. resources.arsc, .so)
                        // by streaming with the original size/CRC.
                        newEntry.method = ZipEntry.STORED
                        newEntry.size = entry.size
                        newEntry.compressedSize = entry.size
                        newEntry.crc = entry.crc
                        out.putNextEntry(newEntry)
                        zip.getInputStream(entry).use { input -> input.copyTo(out) }
                        out.closeEntry()
                    } else {
                        newEntry.method = ZipEntry.DEFLATED
                        out.putNextEntry(newEntry)
                        zip.getInputStream(entry).use { input -> input.copyTo(out) }
                        out.closeEntry()
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ checklist
    fun renderChecklist(bundle: TranslationBundle): String = buildString {
        appendLine("قائمة ترجمة ${bundle.apkName}")
        appendLine("سلاسل مستخرجة: ${bundle.entries.size} " +
            "(strings.xml: ${bundle.entries.count { it.kind == EntryKind.STRINGS_XML }}، " +
            "نص/JSON/XML: ${bundle.entries.count { it.kind != EntryKind.STRINGS_XML && it.kind != EntryKind.DEX_STRING }}، " +
            "DEX للمرجع: ${bundle.entries.count { it.kind == EntryKind.DEX_STRING }})")
        appendLine("ملفات strings.xml مصدرية: ${bundle.stringsXmlPaths.ifEmpty { listOf("لا شيء") }.joinToString()}")
        appendLine("ملفات DEX: ${bundle.dexPaths.ifEmpty { listOf("لا شيء") }.joinToString()}")
        appendLine("resources.arsc: ${if (bundle.hasResourcesArsc) "موجود (لن يُعدَّل)" else "غير موجود"}")
        appendLine("الخطوات:")
        appendLine("1. صدّر حزمة الترجمة JSON (dictionary/entries) واملأ translations بقيم اللغة الهدف، محافظاً على %s و%d ووسوم التنسيق كما هي.")
        appendLine("2. راجع مفاتيح DEX للمرجع فقط؛ ترجمتها الفعلية تتطلب تعديل المصدر/إعادة البناء، لا الاستبدال داخل DEX.")
        appendLine("3. طبّق الترجمات على نسخة APK جديدة عبر applyTranslations (تُستبدل strings.xml المصدرية فقط وتُنسخ بقية المدخلات كما هي).")
        appendLine("4. إن وُجد resources.arsc أو strings.xml ثنائية، فالترجمة الظاهرة للمستخدم تتطلب إعادة بناء من المصدر مع res/values-<locale>/strings.xml؛ لا تدّعِ أن النسخة المعدّلة مترجمة بالكامل.")
        appendLine("5. أعد التوقيع بمفتاح مصرّح عبر ApkEditor (توقيع v1)؛ نفس توقيع الأصلي يتطلب مفتاحه الخاص، وبدونه لن تُثبَّت النسخة كتحديث للأصلية.")
        appendLine("6. اختبر النسخة الموقعة على جهاز/محاكي اختبار مصرّح: اتجاه RTL، توسّع النصوص، والعناصر النائبة.")
        if (bundle.warnings.isNotEmpty()) {
            appendLine("تحذيرات:")
            bundle.warnings.forEach { appendLine("- $it") }
        }
    }.trimEnd()

    /** Parse a filled translation pack: {translations:{...}}, flat map, or entries[].translation. */
    fun parseTranslationJson(json: String): Map<String, String> {
        val root = JSONObject(json)
        val result = LinkedHashMap<String, String>()
        val translations = root.optJSONObject("translations")
        if (translations != null) {
            translations.keys().forEach { key ->
                val value = translations.optString(key)
                if (value.isNotEmpty()) result[key] = value
            }
            if (result.isNotEmpty()) return result
        }
        val entries = root.optJSONArray("entries")
        if (entries != null) {
            for (i in 0 until entries.length()) {
                val entry = entries.optJSONObject(i) ?: continue
                val key = entry.optString("key")
                val value = entry.optString("translation")
                if (key.isNotEmpty() && value.isNotEmpty()) result[key] = value
            }
            if (result.isNotEmpty()) return result
        }
        // Flat {key: translation} map.
        root.keys().forEach { key ->
            val value = root.opt(key)
            if (value is String && value.isNotEmpty()) result[key] = value
        }
        return result
    }

    // -------------------------------------------------------------- parsing
    private fun isStringsXmlPath(path: String): Boolean =
        Regex("""res/values(?:-[^/]+)?/strings\.xml""").matches(path)

    private fun localeOf(path: String): String? {
        val dir = path.substringBeforeLast('/').substringAfterLast('/')
        return dir.removePrefix("values").removePrefix("-").ifEmpty { null }
    }

    private fun isTranslatableTextPath(path: String): Boolean {
        val lower = path.lowercase(Locale.ROOT)
        val ext = lower.substringAfterLast('.', "")
        if (ext !in setOf("json", "xml", "txt", "properties")) return false
        return lower.startsWith("assets/") || lower.startsWith("res/raw/") ||
            (lower.startsWith("res/values") && ext == "xml")
    }

    private fun readBounded(zip: ZipFile, entry: ZipEntry, warnings: MutableList<String>): ByteArray? {
        if (entry.size > MAX_TEXT_ENTRY_BYTES) {
            warnings += "${entry.name} يتجاوز حد قراءة النص ($MAX_TEXT_ENTRY_BYTES بايت)؛ تُخطي"
            return null
        }
        val bytes = zip.getInputStream(entry).use { StreamCompat.readUpTo(it, MAX_TEXT_ENTRY_BYTES + 1) }
        if (bytes.size > MAX_TEXT_ENTRY_BYTES) {
            warnings += "${entry.name} يتجاوز حد قراءة النص؛ تُخطي"
            return null
        }
        return bytes
    }

    private fun looksLikeTextXml(bytes: ByteArray): Boolean {
        val head = bytes.take(64).toByteArray().toString(Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return head.startsWith("<")
    }

    private val STRING_TAG = Regex(
        """<string\s+[^>]*name\s*=\s*"([^"]+)"[^>]*>(.*?)</string>""",
        RegexOption.DOT_MATCHES_ALL
    )

    private fun parseStringsXml(path: String, xml: String): List<TranslatableEntry> {
        val locale = localeOf(path)
        val result = mutableListOf<TranslatableEntry>()
        STRING_TAG.findAll(xml).forEach { match ->
            result += TranslatableEntry(
                key = match.groupValues[1], source = path, locale = locale,
                value = unescapeXml(stripCdata(match.groupValues[2]).trim()),
                kind = EntryKind.STRINGS_XML
            )
        }
        // string-array / plurals items: key[index]
        Regex("""<(?:string-array|plurals)\s+[^>]*name\s*=\s*"([^"]+)"[^>]*>(.*?)</(?:string-array|plurals)>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).forEach { block ->
                Regex("""<item[^>]*>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
                    .findAll(block.groupValues[2]).forEachIndexed { index, item ->
                        result += TranslatableEntry(
                            key = "${block.groupValues[1]}[$index]", source = path, locale = locale,
                            value = unescapeXml(stripCdata(item.groupValues[1]).trim()),
                            kind = EntryKind.STRINGS_XML
                        )
                    }
            }
        return result
    }

    /** Returns (updatedXml, replacedCount, matchedTranslationKeys). */
    private fun replaceStringsXml(
        path: String,
        xml: String,
        translations: Map<String, String>
    ): Triple<String, Int, Set<String>> {
        var count = 0
        val matched = mutableSetOf<String>()
        val updated = STRING_TAG.replace(xml) { match ->
            val name = match.groupValues[1]
            val qualified = "$path:$name"
            val translation = translations[qualified] ?: translations[name]
            if (translation == null) {
                match.value
            } else {
                count++
                matched += if (translations.containsKey(qualified)) qualified else name
                val openTag = match.value.substringBefore('>') + ">"
                openTag + escapeXml(translation) + "</string>"
            }
        }
        return Triple(updated, count, matched)
    }

    private fun parseJsonStrings(path: String, text: String, warnings: MutableList<String>): List<TranslatableEntry> {
        val result = mutableListOf<TranslatableEntry>()
        runCatching {
            fun walk(prefix: String, value: Any?) {
                when (value) {
                    is JSONObject -> value.keys().forEach { key ->
                        walk(if (prefix.isEmpty()) key else "$prefix.$key", value.opt(key))
                    }
                    is JSONArray -> for (i in 0 until value.length()) walk("$prefix[$i]", value.opt(i))
                    is String -> if (isHumanText(value)) {
                        result += TranslatableEntry("$path:$prefix", path, null, value, EntryKind.JSON)
                    }
                }
            }
            val trimmed = text.trim()
            if (trimmed.startsWith("{")) walk("", JSONObject(trimmed))
            else if (trimmed.startsWith("[")) walk("", JSONArray(trimmed))
        }.onFailure { warnings += "$path JSON غير صالح للاستخراج: ${it.message}" }
        return result
    }

    private fun parseGenericXmlText(path: String, xml: String): List<TranslatableEntry> {
        if (!looksLikeTextXml(xml.toByteArray(Charsets.UTF_8))) return emptyList()
        val result = mutableListOf<TranslatableEntry>()
        Regex("""<([A-Za-z0-9_.-]+)(?:\s[^>]*)?>([^<>]+)</\1>""").findAll(xml).forEachIndexed { index, match ->
            val value = unescapeXml(match.groupValues[2].trim())
            if (isHumanText(value)) {
                result += TranslatableEntry(
                    "$path:${match.groupValues[1]}#$index", path, localeOf(path), value, EntryKind.XML_TEXT
                )
            }
        }
        return result
    }

    private fun parsePlainText(path: String, text: String): List<TranslatableEntry> {
        val result = mutableListOf<TranslatableEntry>()
        text.lines().forEachIndexed { index, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@forEachIndexed
            val eq = line.indexOf('=')
            if (eq > 0 && !line.substring(0, eq).contains(' ')) {
                val value = line.substring(eq + 1).trim()
                if (isHumanText(value)) {
                    result += TranslatableEntry("$path:${line.substring(0, eq).trim()}", path, null, value, EntryKind.TEXT)
                }
            } else if (isHumanText(line)) {
                result += TranslatableEntry("$path:line${index + 1}", path, null, line, EntryKind.TEXT)
            }
        }
        return result
    }

    /** Heuristic for user-visible text vs identifiers/URLs/descriptors. */
    private fun isHumanText(value: String): Boolean {
        val v = value.trim()
        if (v.length < 3 || v.length > 2_000) return false
        if (!v.any { it.isLetter() }) return false
        if (v.startsWith("L") && v.endsWith(";") && !v.contains(' ')) return false // DEX descriptor
        if (Regex("""^(?:https?|wss?)://\S+$""").matches(v)) return false
        if (Regex("""^[a-z0-9_.$/-]+$""").matches(v) && !v.contains(' ')) return false // identifier/path
        if (v.contains('\u0000')) return false
        return true
    }

    private fun stripCdata(value: String): String {
        val trimmed = value.trim()
        return if (trimmed.startsWith("<![CDATA[") && trimmed.endsWith("]]>")) {
            trimmed.removePrefix("<![CDATA[").removeSuffix("]]>")
        } else value
    }

    private fun unescapeXml(value: String): String = value
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'")
        .replace("\\'", "'").replace("\\\"", "\"")
        .replace("&amp;", "&")

    private fun escapeXml(value: String): String = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "\\'")
}
