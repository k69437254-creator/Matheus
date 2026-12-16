package com.matheus.app.apk

import com.matheus.app.io.StreamCompat

import com.matheus.app.core.*
import com.matheus.app.playlist.PlaylistInspector
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

data class ApkInventory(
    val sourceName: String, val sizeBytes: Long, val sha256: String,
    val dexEntries: List<String>, val nativeLibraries: List<NativeLibrary>, val resources: List<String>,
    val evidence: List<Evidence>, val findings: List<Finding>, val warnings: List<String>,
    val manifest: BinaryAndroidManifestParser.ManifestInfo? = null,
    val resourceGroups: Map<String, List<String>> = emptyMap(),
    val dexIndexes: List<DexExplorer.DexFileIndex> = emptyList(),
    val playlistDocuments: List<PlaylistInspector.Document> = emptyList()
)
data class NativeLibrary(val path: String, val abi: String?, val elfClass: Int?, val machine: Int?, val validElf: Boolean)
data class ApkInspectOptions(
    val maxDexBytes: Int = DexExplorer.DEFAULT_MAX_DEX_BYTES,
    val maxEntries: Int = 20_000,
    val maxManifestBytes: Int = 8 * 1024 * 1024,
    val maxPlaylistBytes: Int = 32 * 1024 * 1024
)

class AdvancedApkInspector(private val options: ApkInspectOptions = ApkInspectOptions()) : AnalysisEngine<File, ApkInventory> {
    override val id = EngineId.APK
    override fun analyze(input: File): Result<ApkInventory> = runCatching {
        require(input.isFile && input.length() > 0) { "APK غير موجود أو فارغ" }
        val hash = sha256(input)
        val ev = mutableListOf(Evidence(engine = id, kind = EvidenceKind.FILE_HASH, source = input.name, value = hash, confidence = Confidence.CONFIRMED))
        val dex = mutableListOf<String>(); val dexIndexes = mutableListOf<DexExplorer.DexFileIndex>()
        val libs = mutableListOf<NativeLibrary>(); val resources = mutableListOf<String>(); val warnings = mutableListOf<String>()
        val playlists = mutableListOf<PlaylistInspector.Document>()
        var manifest: BinaryAndroidManifestParser.ManifestInfo? = null
        val groups = linkedMapOf("XML" to mutableListOf<String>(), "Images" to mutableListOf<String>(), "Assets" to mutableListOf<String>(), "Strings" to mutableListOf<String>(), "Layouts" to mutableListOf<String>(), "Other resources" to mutableListOf<String>())
        ZipFile(input).use { zip ->
            val entries = zip.entries().asSequence().take(options.maxEntries + 1).toList()
            require(entries.size <= options.maxEntries) { "عدد ملفات APK يتجاوز الحد" }
            entries.forEach { entry ->
                if (entry.isDirectory) return@forEach
                val name = entry.name
                if (name.matches(Regex("classes(\\d*)\\.dex"))) {
                    dex += name
                    if (entry.size > options.maxDexBytes) warnings += "تجاوز $name حد DEX (${options.maxDexBytes} بايت)؛ لم يُحلل هذا الملف"
                    else {
                        val dexBytes = zip.getInputStream(entry).use { StreamCompat.readUpTo(it, options.maxDexBytes + 1) }
                        if (dexBytes.size > options.maxDexBytes) warnings += "تجاوز $name حد القراءة؛ لم يُحلل هذا الملف"
                        else DexExplorer.analyze(name, dexBytes, options.maxDexBytes)
                            .onSuccess { index ->
                                dexIndexes += index
                                index.classes.forEach { cls -> ev += Evidence(engine = id, kind = EvidenceKind.DEX_CLASS, source = name, value = cls.descriptor, confidence = Confidence.CONFIRMED) }
                                index.classes.flatMap { it.methods }.forEach { method -> ev += Evidence(engine = id, kind = EvidenceKind.DEX_METHOD, source = name, value = method.signature, confidence = Confidence.CONFIRMED) }
                                index.classes.flatMap { cls -> cls.fields.map { cls.descriptor to it.signature } }.forEach { (owner, field) -> ev += Evidence(engine = id, kind = EvidenceKind.DEX_FIELD, source = name, value = "$owner -> $field", confidence = Confidence.CONFIRMED) }
                                index.classes.flatMap { cls -> cls.methods.flatMap { method -> method.methodReferences.map { cls.descriptor to it } } }.forEach { (owner, call) -> ev += Evidence(engine = id, kind = EvidenceKind.DEX_CALL, source = name, value = "$owner -> $call", confidence = Confidence.CONFIRMED) }
                                index.strings.forEach { value -> ev += Evidence(engine = id, kind = EvidenceKind.DEX_STRING, source = name, value = value, confidence = Confidence.CONFIRMED) }
                                if (index.truncated) warnings += "نتائج $name محدودة بحدود الأمان؛ بعض العناصر لم تُعرض"
                            }
                            .onFailure { warnings += "تعذر تحليل $name: ${it.message ?: it.javaClass.simpleName}" }
                    }
                }
                if (name == "AndroidManifest.xml") {
                    val bytes = zip.getInputStream(entry).use { StreamCompat.readUpTo(it, options.maxManifestBytes + 1) }
                    if (bytes.size > options.maxManifestBytes) warnings += "تجاوز AndroidManifest.xml حد القراءة (${options.maxManifestBytes} بايت)"
                    else runCatching { BinaryAndroidManifestParser.parse(bytes) }
                        .onSuccess { parsed ->
                            manifest = parsed
                            parsed.permissions.forEach { perm -> ev += Evidence(engine = id, kind = EvidenceKind.PERMISSION, source = "AndroidManifest.xml", value = perm, confidence = Confidence.CONFIRMED) }
                            parsed.components.forEach { component -> ev += Evidence(engine = id, kind = EvidenceKind.MANIFEST, source = "AndroidManifest.xml", value = "${component.type}:${component.name};exported=${component.exported ?: "unspecified"}", confidence = Confidence.CONFIRMED) }
                        }
                        .onFailure { warnings += "تعذر فك AndroidManifest.xml: ${it.message ?: it.javaClass.simpleName}" }
                }
                if (name.startsWith("lib/") && name.endsWith(".so")) {
                    val bytes = zip.getInputStream(entry).use { StreamCompat.readUpTo(it, 64) }
                    val elf = ElfHeader.parse(bytes)
                    val abi = name.split('/').getOrNull(1)
                    libs += NativeLibrary(name, abi, elf?.elfClass, elf?.machine, elf != null)
                    ev += Evidence(engine = id, kind = EvidenceKind.NATIVE_LIBRARY, source = name, value = "abi=${abi ?: "unknown"};elf=${elf != null}", confidence = if (elf != null) Confidence.CONFIRMED else Confidence.UNKNOWN)
                }
                if (name.startsWith("res/") || name == "resources.arsc" || name.startsWith("assets/")) {
                    resources += name
                    groups.getValue(resourceCategory(name)) += name
                }
                val extension = name.substringAfterLast('.', "").lowercase()
                if (extension in setOf("m3u", "m3u8", "m3um")) {
                    if (entry.size > options.maxPlaylistBytes) {
                        warnings += "تجاوزت قائمة التشغيل $name حد القراءة (${options.maxPlaylistBytes} بايت)؛ لم تُعرض كاملة"
                    } else {
                        val bytes = zip.getInputStream(entry).use { StreamCompat.readUpTo(it, options.maxPlaylistBytes + 1) }
                        if (bytes.size > options.maxPlaylistBytes) {
                            warnings += "تجاوزت قائمة التشغيل $name حد القراءة؛ لم تُعرض كاملة"
                        } else PlaylistInspector.inspect(name, bytes)
                            .onSuccess { playlists += it }
                            .onFailure { warnings += "تعذر فحص قائمة التشغيل $name: ${it.message ?: it.javaClass.simpleName}" }
                    }
                }
            }
        }
        if (manifest == null && warnings.none { it.startsWith("تعذر فك") || it.startsWith("تجاوز AndroidManifest") }) warnings += "لم يُعثر على AndroidManifest.xml في APK"
        val findings = mutableListOf<Finding>()
        if (dex.isEmpty()) findings += Finding(engine = id, ruleId = "APK_NO_DEX", title = "لا توجد ملفات DEX", description = "لم يُعثر على classes.dex في الأرشيف.", confidence = Confidence.CONFIRMED)
        if (libs.any { !it.validElf }) findings += Finding(engine = id, ruleId = "APK_INVALID_ELF", title = "مكتبة Native غير ELF", description = "توجد مكتبة .so لا يبدأ محتواها بترويسة ELF.", severity = Severity.MEDIUM, confidence = Confidence.CONFIRMED)
        ApkInventory(input.name, input.length(), hash, dex.sorted(), libs.sortedBy { it.path }, resources.sorted(), ev, findings, warnings, manifest, groups.mapValues { it.value.sorted() }.filterValues { it.isNotEmpty() }, dexIndexes, playlists)
    }
    private fun resourceCategory(path: String): String = when {
        path.startsWith("assets/") -> "Assets"
        path == "resources.arsc" -> "Other resources"
        path.startsWith("res/layout") -> "Layouts"
        path.startsWith("res/values") -> "Strings"
        path.startsWith("res/") && path.substringAfterLast('.', "").lowercase() == "xml" -> "XML"
        path.startsWith("res/") && path.substringAfterLast('.', "").lowercase() in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp") -> "Images"
        else -> "Other resources"
    }
    private fun sha256(file: File): String { val d = MessageDigest.getInstance("SHA-256"); file.inputStream().use { input -> val b = ByteArray(8192); while (true) { val n = input.read(b); if (n < 0) break; d.update(b, 0, n) } }; return d.digest().joinToString("") { "%02x".format(it) } }
    data class ElfHeader(val elfClass: Int, val machine: Int) { companion object {
        fun parse(b: ByteArray): ElfHeader? {
            if (b.size < 20 || b[0].toInt() and 0xff != 0x7f || b[1].toInt() != 'E'.code || b[2].toInt() != 'L'.code || b[3].toInt() != 'F'.code) return null
            val cls = b[4].toInt() and 0xff
            if (cls !in 1..2 || (b[5].toInt() and 0xff) !in 1..2 || (b[6].toInt() and 0xff) != 1) return null
            val machine = if (b[5].toInt() and 0xff == 1) (b[18].toInt() and 0xff) or ((b[19].toInt() and 0xff) shl 8) else ((b[18].toInt() and 0xff) shl 8) or (b[19].toInt() and 0xff)
            return ElfHeader(cls, machine)
        }
    } }
}
