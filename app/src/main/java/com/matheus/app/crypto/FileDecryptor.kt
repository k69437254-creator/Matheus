package com.matheus.app.crypto

import com.matheus.app.api.ApiDiscovery
import com.matheus.app.core.Confidence
import com.matheus.app.secrets.SecretCandidate
import com.matheus.app.secrets.SecretDiscovery
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ln

/**
 * File/app decryption triage for the user's test environment: identify the
 * file, name known packers/protections, extract encoded strings from
 * APK/DEX/binaries and decode them in chains, and decrypt with a supplied
 * key (AES-GCM/CBC, DES/3DES, XOR). Honest limit: strong encryption without
 * its key/IV cannot be broken here; the report says so instead of guessing.
 */
object FileDecryptor {
    private const val MAX_FILE_BYTES = 512L * 1024 * 1024
    private const val MAX_SCAN_BYTES = 64 * 1024 * 1024
    private const val MAX_STRINGS = 50_000
    private const val MAX_CANDIDATES = 300

    enum class FileKind { APK_OR_ZIP, DEX, ELF, PE_EXECUTABLE, PDF, PNG, JPEG, GZIP, XZ, JSON, XML, TEXT, UNKNOWN_BINARY }

    data class Protection(val name: String, val evidence: String, val confidence: Confidence)

    data class DecodedString(
        val original: String,
        val source: String,
        val encoding: String,
        val decoded: String,
        val steps: List<String>
    )

    data class FileReport(
        val name: String,
        val kind: FileKind,
        val sizeBytes: Long,
        val magicHex: String,
        val entropyBitsPerByte: Double,
        val printableRatio: Double,
        val protections: List<Protection>,
        val archiveEntries: List<String>,
        val decodedStrings: List<DecodedString>,
        val secrets: List<SecretCandidate>,
        val endpoints: List<String>,
        val warnings: List<String>,
        val honestLimits: List<String>
    ) {
        fun render(): String = buildString {
            appendLine("الملف: $name")
            appendLine("النوع: $kind • الحجم: $sizeBytes بايت • Magic: $magicHex")
            appendLine("العشوائية (Entropy): ${"%.2f".format(entropyBitsPerByte)} بت/بايت • نسبة القابل للطباعة: ${"%.0f".format(printableRatio * 100)}%")
            if (protections.isNotEmpty()) {
                appendLine("حمايات/حزم مكتشفة:")
                protections.forEach { appendLine("- ${it.name} (${it.confidence}): ${it.evidence}") }
            }
            if (archiveEntries.isNotEmpty()) appendLine("ملفات الحزمة: ${archiveEntries.size}")
            if (decodedStrings.isNotEmpty()) {
                appendLine("سلاسل فُكّ ترميزها (${decodedStrings.size}):")
                decodedStrings.take(50).forEach {
                    appendLine("- [${it.source}] ${it.original.take(80)} ← ${it.decoded.take(160)} (${it.steps.joinToString(">")})")
                }
            }
            if (secrets.isNotEmpty()) {
                appendLine("أسرار بقيمها الكاملة (${secrets.size}):")
                secrets.take(50).forEach {
                    appendLine("- ${it.label} [${it.source}:${it.line}] (${it.confidence}): ${it.rawValue}")
                }
            }
            if (endpoints.isNotEmpty()) {
                appendLine("روابط/API (${endpoints.size}):")
                endpoints.take(50).forEach { appendLine("- $it") }
            }
            warnings.forEach { appendLine("تحذير: $it") }
            honestLimits.forEach { appendLine("حد صادق: $it") }
        }.trimEnd()
    }

    data class DecryptResult(
        val algorithm: String,
        val plainBytes: ByteArray,
        val plainText: String?,
        val warnings: List<String>
    ) {
        override fun equals(other: Any?) = other is DecryptResult && algorithm == other.algorithm &&
            plainBytes.contentEquals(other.plainBytes)
        override fun hashCode() = 31 * algorithm.hashCode() + plainBytes.contentHashCode()
    }

    data class XorCandidate(val keyByte: Int, val score: Double, val preview: String)

    // ------------------------------------------------------------ detection

    fun detectKind(bytes: ByteArray, name: String = ""): FileKind {
        if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) return FileKind.APK_OR_ZIP
        if (bytes.size >= 4 && String(bytes, 0, 4, StandardCharsets.US_ASCII) == "dex\n") return FileKind.DEX
        if (bytes.size >= 4 && bytes[0] == 0x7F.toByte() && String(bytes, 1, 3, StandardCharsets.US_ASCII) == "ELF") return FileKind.ELF
        if (bytes.size >= 2 && bytes[0] == 'M'.code.toByte() && bytes[1] == 'Z'.code.toByte()) return FileKind.PE_EXECUTABLE
        if (bytes.size >= 4 && String(bytes, 0, 4, StandardCharsets.US_ASCII) == "%PDF") return FileKind.PDF
        if (bytes.size >= 4 && bytes[0] == 0x89.toByte() && String(bytes, 1, 3, StandardCharsets.US_ASCII) == "PNG") return FileKind.PNG
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return FileKind.JPEG
        if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) return FileKind.GZIP
        if (bytes.size >= 6 && bytes[0] == 0xFD.toByte() && String(bytes, 1, 5, StandardCharsets.US_ASCII) == "7zXZ\u0000") return FileKind.XZ
        val head = String(bytes.take(4096).toByteArray(), StandardCharsets.UTF_8).trimStart()
        if (head.startsWith("{") || head.startsWith("[")) return FileKind.JSON
        if (head.startsWith("<")) return FileKind.XML
        if (bytes.isNotEmpty() && printableRatio(bytes) > 0.9) return FileKind.TEXT
        return FileKind.UNKNOWN_BINARY
    }

    fun entropy(bytes: ByteArray): Double {
        if (bytes.isEmpty()) return 0.0
        val counts = IntArray(256)
        bytes.forEach { counts[it.toInt() and 0xff]++ }
        var result = 0.0
        for (count in counts) {
            if (count == 0) continue
            val p = count.toDouble() / bytes.size
            result -= p * (ln(p) / ln(2.0))
        }
        return result
    }

    fun printableRatio(bytes: ByteArray): Double {
        if (bytes.isEmpty()) return 0.0
        val printable = bytes.count { b ->
            val v = b.toInt() and 0xff
            v in 32..126 || v == 10 || v == 13 || v == 9
        }
        return printable.toDouble() / bytes.size
    }

    /** Name known packers/protectors/runtimes from entry names and strings. */
    fun detectProtections(entryNames: List<String>, textSample: String = ""): List<Protection> {
        val haystack = (entryNames.joinToString("\n") + "\n" + textSample).lowercase()
        val found = mutableListOf<Protection>()
        for ((name, markers) in PROTECTION_MARKERS) {
            val marker = markers.firstOrNull { it in haystack } ?: continue
            found += Protection(name, "علامة: $marker", Confidence.INFERRED)
        }
        return found
    }

    // -------------------------------------------------------------- strings

    /** ASCII + UTF-16LE printable strings, bounded. */
    fun extractStrings(bytes: ByteArray, minLength: Int = 6, maxStrings: Int = MAX_STRINGS): List<String> {
        require(minLength in 3..64) { "الحد الأدنى لطول السلسلة غير صالح" }
        val result = linkedSetOf<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.length >= minLength) result += current.toString()
            current.setLength(0)
        }
        for (b in bytes) {
            val v = b.toInt() and 0xff
            if (v in 32..126) current.append(v.toChar()) else flush()
            if (result.size >= maxStrings) return result.toList()
        }
        flush()
        // UTF-16LE
        var i = 0
        val utf16 = StringBuilder()
        while (i + 1 < bytes.size) {
            val v = bytes[i].toInt() and 0xff
            if (v in 32..126 && bytes[i + 1].toInt() == 0) {
                utf16.append(v.toChar()); i += 2
            } else {
                if (utf16.length >= minLength) result += utf16.toString()
                utf16.setLength(0); i++
            }
            if (result.size >= maxStrings) break
        }
        if (utf16.length >= minLength) result += utf16.toString()
        return result.take(maxStrings)
    }

    /** Decode token-like strings in chains; only real decodings are kept. */
    fun decodeCandidates(strings: List<String>, source: String, maxCandidates: Int = MAX_CANDIDATES): List<DecodedString> {
        val decoded = mutableListOf<DecodedString>()
        val seen = mutableSetOf<String>()
        for (raw in strings) {
            if (decoded.size >= maxCandidates) break
            val tokens = TOKEN_REGEX.findAll(raw).flatMap { match ->
                // Also try the value side of key=value / key:value embeddings.
                sequenceOf(match.value) + match.value.split('=', ':').asSequence()
            }
            for (token in tokens) {
                if (decoded.size >= maxCandidates) break
                if (!seen.add(token)) continue
                val encoding = DecodeToolkit.detect(token)
                if (encoding == DecodeToolkit.Encoding.PLAIN_TEXT || encoding == DecodeToolkit.Encoding.UNKNOWN) continue
                val chain = DecodeToolkit.decodeChain(token).getOrNull() ?: continue
                if (chain.steps.isEmpty()) continue
                if (!isMeaningful(chain.finalText)) continue
                decoded += DecodedString(
                    original = token, source = source, encoding = encoding.name,
                    decoded = chain.finalText,
                    steps = chain.steps.map { it.encoding.name }
                )
            }
        }
        return decoded
    }

    // ------------------------------------------------------------- analysis

    fun analyzeFile(
        file: File,
        aesKey: String? = null,
        aesIv: String? = null,
        aesMode: String = "GCM"
    ): Result<FileReport> = runCatching {
        require(file.isFile && file.canRead()) { "الملف غير موجود أو غير قابل للقراءة" }
        require(file.length() <= MAX_FILE_BYTES) { "الملف يتجاوز حد التحليل $MAX_FILE_BYTES بايت" }
        val warnings = mutableListOf<String>()
        val head = file.inputStream().use { it.readNBytesCompat(minOf(file.length(), MAX_SCAN_BYTES.toLong()).toInt()) }
        val kind = detectKind(head, file.name)
        if (file.length() > MAX_SCAN_BYTES) warnings += "اقتصر مسح السلاسل على أول ${MAX_SCAN_BYTES / 1024 / 1024} MiB"

        val archiveEntries = mutableListOf<String>()
        val decoded = mutableListOf<DecodedString>()
        val secrets = mutableListOf<SecretCandidate>()
        val endpoints = linkedSetOf<String>()
        val secretEngine = SecretDiscovery()
        val apiEngine = ApiDiscovery()

        if (kind == FileKind.APK_OR_ZIP) {
            ZipFile(file).use { zip ->
                val entries = zip.entries().asSequence().filterNot { it.isDirectory }.take(20_000).toList()
                archiveEntries += entries.map { it.name }
                var scanned = 0L
                for (entry in entries) {
                    if (scanned >= MAX_SCAN_BYTES) { warnings += "اقتصر فحص الحزمة على حد المسح"; break }
                    if (entry.size > 32L * 1024 * 1024) continue
                    val bytes = runCatching { zip.getInputStream(entry).use { it.readBytes() } }.getOrNull() ?: continue
                    scanned += bytes.size
                    val strings = extractStrings(bytes)
                    decoded += decodeCandidates(strings, entry.name, MAX_CANDIDATES - decoded.size)
                    val text = strings.joinToString("\n")
                    secrets += secretEngine.scanText(entry.name, text).candidates
                    endpoints += apiEngine.extractFromText(entry.name, text).endpoints.map { it.value }
                    if (decoded.size >= MAX_CANDIDATES) break
                }
            }
        } else {
            val strings = extractStrings(head)
            decoded += decodeCandidates(strings, file.name)
            val text = if (kind in setOf(FileKind.TEXT, FileKind.JSON, FileKind.XML)) {
                String(head, StandardCharsets.UTF_8)
            } else strings.joinToString("\n")
            secrets += secretEngine.scanText(file.name, text).candidates
            endpoints += apiEngine.extractFromText(file.name, text).endpoints.map { it.value }
        }

        // Optional supplied-key AES attempt over the whole file / decoded blobs.
        if (!aesKey.isNullOrBlank() && !aesIv.isNullOrBlank()) {
            val asText = String(head, StandardCharsets.UTF_8)
            DecodeToolkit.aesDecrypt(asText.trim(), aesKey, aesIv, aesMode)
                .onSuccess { plain ->
                    decoded += DecodedString("(الملف كاملاً)", file.name, "AES-$aesMode", plain, listOf("AES-$aesMode"))
                }
                .onFailure { warnings += "محاولة فك AES بالمفتاح المزوّد فشلت: ${it.message}" }
        }

        val protections = detectProtections(archiveEntries, extractStrings(head, 4, 2000).joinToString("\n"))
        val ent = entropy(head)
        val limits = mutableListOf<String>()
        if (ent > 7.5 && kind == FileKind.UNKNOWN_BINARY) {
            limits += "العشوائية عالية جداً؛ المحتوى غالباً مشفر/مضغوط بقوة ولا يمكن فكه دون المفتاح أو الخوارزمية."
        }
        if (protections.isNotEmpty()) {
            limits += "وجود حزمة حماية يعني أن الكود الحقيقي قد يُفك وقت التشغيل فقط؛ التحليل الثابت يرى الغلاف."
        }
        limits += "التشفير القوي (AES/RSA) دون مفتاحه لا يُكسر هنا؛ زوّد المفتاح وIV لفك فعلي."

        FileReport(
            name = file.name, kind = kind, sizeBytes = file.length(),
            magicHex = head.take(8).joinToString(" ") { "%02X".format(it.toInt() and 0xff) },
            entropyBitsPerByte = ent, printableRatio = printableRatio(head),
            protections = protections, archiveEntries = archiveEntries,
            decodedStrings = decoded.distinctBy { it.original + it.source },
            secrets = secrets.distinctBy { it.rawValue + it.source },
            endpoints = endpoints.sorted(), warnings = warnings.distinct(),
            honestLimits = limits
        )
    }

    // ------------------------------------------------------------ decryption

    /**
     * Decrypt bytes with a supplied key. Algorithms: AES-GCM, AES-CBC,
     * DES-CBC, 3DES-CBC (DESede), XOR (key bytes repeat).
     * Key/IV accept raw UTF-8 of the right length or Hex.
     */
    fun decryptBytes(
        data: ByteArray,
        algorithm: String,
        key: String,
        iv: String? = null
    ): Result<DecryptResult> = runCatching {
        require(data.isNotEmpty()) { "البيانات فارغة" }
        require(key.isNotEmpty()) { "المفتاح فارغ" }
        val normalized = algorithm.uppercase().replace("_", "-")
        val plain = when (normalized) {
            "XOR" -> {
                val keyBytes = key.toByteArray(StandardCharsets.UTF_8)
                ByteArray(data.size) { i -> (data[i].toInt() xor keyBytes[i % keyBytes.size].toInt()).toByte() }
            }
            "AES-GCM", "AES-CBC", "DES-CBC", "3DES-CBC", "DESEDE-CBC" -> {
                val ivBytes = iv?.let { keyMaterial(it, setOf(8, 12, 16)) } ?: error("IV مطلوب لهذه الخوارزمية")
                val (transformation, keyAlgorithm, validKeySizes) = when (normalized) {
                    "AES-GCM" -> Triple("AES/GCM/NoPadding", "AES", setOf(16, 24, 32))
                    "AES-CBC" -> Triple("AES/CBC/PKCS5Padding", "AES", setOf(16, 24, 32))
                    "DES-CBC" -> Triple("DES/CBC/PKCS5Padding", "DES", setOf(8))
                    else -> Triple("DESede/CBC/PKCS5Padding", "DESede", setOf(24))
                }
                val keyBytes = keyMaterial(key, validKeySizes) ?: error("مفتاح غير صالح")
                require(keyBytes.size in validKeySizes) {
                    "طول المفتاح ${keyBytes.size} غير صالح لـ$normalized (المقبول: $validKeySizes بايت)"
                }
                val cipher = Cipher.getInstance(transformation)
                val secret = SecretKeySpec(keyBytes, keyAlgorithm)
                if (normalized == "AES-GCM") {
                    require(ivBytes.size in 12..16) { "طول IV لـGCM يجب أن يكون 12-16 بايت" }
                    cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, ivBytes))
                } else {
                    val blockSize = if (keyAlgorithm == "AES") 16 else 8
                    require(ivBytes.size >= blockSize) { "IV أقصر من حجم الكتلة $blockSize" }
                    cipher.init(Cipher.DECRYPT_MODE, secret, IvParameterSpec(ivBytes.copyOf(blockSize)))
                }
                cipher.doFinal(data)
            }
            else -> error("خوارزمية غير مدعومة: $algorithm (المقبول: AES-GCM, AES-CBC, DES-CBC, 3DES-CBC, XOR)")
        }
        val text = runCatching {
            val decoded = String(plain, StandardCharsets.UTF_8)
            if (decoded.any { it.code == 0 }) null else decoded
        }.getOrNull()
        DecryptResult(normalized, plain, text, emptyList())
    }.recoverCatching {
        throw IllegalArgumentException("فشل فك التشفير: ${it.message ?: it.javaClass.simpleName}")
    }

    /** Brute-force a single-byte XOR key, ranked by readable-text score. */
    fun xorSingleByteBrute(data: ByteArray, topResults: Int = 5): List<XorCandidate> {
        require(data.isNotEmpty()) { "البيانات فارغة" }
        return (0..255).map { key ->
            val decoded = ByteArray(data.size) { i -> (data[i].toInt() xor key).toByte() }
            val text = String(decoded, StandardCharsets.UTF_8)
            XorCandidate(key, textScore(text), text.take(200))
        }.sortedByDescending { it.score }.take(topResults.coerceIn(1, 32))
    }

    private fun textScore(text: String): Double {
        if (text.isEmpty()) return 0.0
        var score = 0.0
        for (c in text) {
            score += when {
                c == ' ' -> 3.0
                c.lowercaseChar() in "etaoinshrdlu" -> 2.0
                c.isLetterOrDigit() -> 1.0
                c in ".,:;!?-_/(){}[]\"'" -> 0.5
                c.code in 32..126 -> 0.0
                else -> -4.0
            }
        }
        return score / text.length
    }

    private fun isMeaningful(text: String): Boolean {
        if (text.length < 4) return false
        val printable = text.count { it.code in 32..126 || it.code > 160 }
        return printable.toDouble() / text.length > 0.85
    }

    private fun keyMaterial(value: String, preferredSizes: Set<Int> = setOf(8, 12, 16, 24, 32)): ByteArray? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        // Raw text of exactly a valid key/IV length wins over Hex reading:
        // "0123456789abcdef" is a 16-byte AES key, not 8 Hex bytes.
        val raw = trimmed.toByteArray(StandardCharsets.UTF_8)
        if (raw.size in preferredSizes) return raw
        val hex = DecodeToolkit.decodeHexBytes(trimmed).getOrNull()
        if (hex != null && hex.size in preferredSizes && trimmed.length == hex.size * 2) return hex
        return raw
    }

    private fun java.io.InputStream.readNBytesCompat(count: Int): ByteArray {
        val buffer = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = read(buffer, read, count - read)
            if (n < 0) break
            read += n
        }
        return if (read == count) buffer else buffer.copyOf(read)
    }

    private val TOKEN_REGEX = Regex("[A-Za-z0-9+/=_-]{16,}(?:\\.[A-Za-z0-9+/=_-]{8,}){0,2}")

    private val PROTECTION_MARKERS: List<Pair<String, List<String>>> = listOf(
        "Bangcle (梆梆)" to listOf("libbangcle", "bangcle", "libsecexe", "libsecshield"),
        "SecNeo (梆梆企业)" to listOf("libsecneo", "secneo"),
        "Qihoo 360 Jiagu" to listOf("libjiagu", "jiagu", "libprotectclass"),
        "Tencent Legu" to listOf("libshella", "libshellx", "libshell", "tencent.stub"),
        "Baidu Protect" to listOf("libbaiduprotect", "baidu.protect"),
        "Ijiami (爱加密)" to listOf("libijiami", "ijiami", "libexecmain"),
        "DexProtector" to listOf("dexprotector", "libdexprotector"),
        "Arxan / Digital.ai" to listOf("arxan", "libarxan"),
        "Promon SHIELD" to listOf("promon", "libshield"),
        "UPX Packer" to listOf("upx0", "upx1", "upx!"),
        "VMProtect" to listOf("vmprotect", ".vmp"),
        "Themida / WinLicense" to listOf("themida", "winlicense"),
        "Flutter" to listOf("libflutter.so", "flutter_assets"),
        "React Native" to listOf("libreactnative", "index.android.bundle", "libhermes"),
        "Unity IL2CPP" to listOf("libil2cpp.so", "global-metadata.dat"),
        "Xamarin / .NET" to listOf("libmonodroid", "assemblies/"),
        "Cordova / Capacitor" to listOf("www/cordova.js", "capacitor.config"),
        "ProGuard/R8 Obfuscation (محتمل)" to listOf("proguard", "r8$$")
    )
}
