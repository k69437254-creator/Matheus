package com.matheus.app.apk

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Calendar
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipFile

/**
 * Real APK editing/building/signing for the user's own test environment.
 *
 * - Unpack an APK to files (zip-slip safe, bounded).
 * - Replace / add / delete entries and replace text in text resources.
 * - Rebuild a ZIP with zipalign-style alignment for stored entries
 *   (resources.arsc 4-byte, native .so 4096-byte page alignment).
 * - Sign with a generated, persisted RSA key using JAR (v1) signing:
 *   MANIFEST.MF + CERT.SF + CERT.RSA (PKCS#7 SignedData), implemented with
 *   plain Java/Android APIs including a minimal X.509 self-signed
 *   certificate encoder, so no external crypto library is required.
 *
 * Honest limits: APK Signature Scheme v2/v3 blocks are NOT produced (that
 * requires the apksig block format); the old v2/v3 block of the source APK
 * is dropped on rebuild and the result is v1-signed only. Android 11+
 * requires v2 for targetSdk 30+ installs, so a v1-only rebuild may need a
 * test device / lower target or an external apksigner for installation.
 * Every step returns a real result or a clear error; nothing fakes success.
 */
object ApkEditor {
    const val MAX_ENTRIES = 20_000
    const val MAX_ENTRY_BYTES = 512L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
    private const val BUFFER = 64 * 1024

    data class EntryInfo(val path: String, val size: Long, val compressedSize: Long, val method: Int, val crc: Long)

    data class UnpackReport(val apk: File, val destination: File, val entries: Int, val totalBytes: Long, val warnings: List<String>)

    sealed class ApkEdit {
        data class Replace(val path: String, val bytes: ByteArray) : ApkEdit() {
            override fun equals(other: Any?) = other is Replace && path == other.path && bytes.contentEquals(other.bytes)
            override fun hashCode() = 31 * path.hashCode() + bytes.contentHashCode()
        }
        data class Add(val path: String, val bytes: ByteArray, val overwrite: Boolean = false) : ApkEdit() {
            override fun equals(other: Any?) = other is Add && path == other.path && overwrite == other.overwrite && bytes.contentEquals(other.bytes)
            override fun hashCode() = 31 * path.hashCode() + bytes.contentHashCode()
        }
        data class Delete(val path: String) : ApkEdit()
        /** Replace text inside one entry (UTF-8). Fails when [requireMatch] and nothing matched. */
        data class ReplaceText(val path: String, val find: String, val replacement: String, val requireMatch: Boolean = true) : ApkEdit()
        /** Replace text in every text-like entry (xml/json/txt/properties/html/js/smali...). */
        data class ReplaceTextAll(val find: String, val replacement: String, val requireMatch: Boolean = true) : ApkEdit()
    }

    data class AppliedEdit(val description: String, val replacements: Int = 0)

    data class EditReport(
        val input: File,
        val output: File,
        val applied: List<AppliedEdit>,
        val entriesWritten: Int,
        val outputBytes: Long,
        val outputSha256: String,
        val signed: Boolean,
        val signerSubject: String?,
        val warnings: List<String>
    )

    data class SigningKey(
        val alias: String,
        val privateKey: PrivateKey,
        val certificate: X509Certificate,
        val keystoreFile: File?
    ) {
        val subject: String get() = certificate.subjectX500Principal.name
        val sha256Fingerprint: String
            get() = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                .joinToString(":") { "%02X".format(it.toInt() and 0xff) }
    }

    data class VerifyReport(
        val valid: Boolean,
        val entriesChecked: Int,
        val signerSubject: String?,
        val errors: List<String>
    )

    // ------------------------------------------------------------------ list

    fun listEntries(apk: File): Result<List<EntryInfo>> = runCatching {
        require(apk.isFile && apk.canRead()) { "APK غير موجود أو غير قابل للقراءة: ${apk.path}" }
        ZipFile(apk).use { zip ->
            val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
            require(entries.size <= MAX_ENTRIES) { "عدد ملفات الحزمة يتجاوز الحد $MAX_ENTRIES" }
            entries.map { EntryInfo(it.name, it.size, it.compressedSize, it.method, it.crc) }
        }
    }

    fun readEntry(apk: File, path: String, maxBytes: Long = 64L * 1024 * 1024): Result<ByteArray> = runCatching {
        val safe = safeEntryPath(path)
        ZipFile(apk).use { zip ->
            val entry = zip.getEntry(safe) ?: error("الملف غير موجود داخل الحزمة: $safe")
            require(entry.size in 0..maxBytes) { "حجم الملف يتجاوز حد القراءة $maxBytes بايت" }
            zip.getInputStream(entry).use { it.readBytes() }
        }
    }

    // ---------------------------------------------------------------- unpack

    fun unpack(apk: File, destination: File): Result<UnpackReport> = runCatching {
        require(apk.isFile && apk.canRead()) { "APK غير موجود أو غير قابل للقراءة: ${apk.path}" }
        require(destination.mkdirs() || destination.isDirectory) { "تعذر إنشاء مجلد الفك: ${destination.path}" }
        val root = destination.canonicalFile
        val warnings = mutableListOf<String>()
        var count = 0
        var total = 0L
        ZipFile(apk).use { zip ->
            val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
            require(entries.size <= MAX_ENTRIES) { "عدد ملفات الحزمة يتجاوز الحد $MAX_ENTRIES" }
            for (entry in entries) {
                val safe = safeEntryPath(entry.name)
                require(entry.size in 0..MAX_ENTRY_BYTES) { "ملف يتجاوز حد الحجم: $safe" }
                total += entry.size
                require(total <= MAX_TOTAL_BYTES) { "الحجم الإجمالي بعد الفك يتجاوز الحد الآمن" }
                val target = File(root, safe).canonicalFile
                require(target.toPath().startsWith(root.toPath())) { "مسار ملف خارج مجلد الفك: ${entry.name}" }
                target.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input ->
                    target.outputStream().use { output -> copyBounded(input, output, MAX_ENTRY_BYTES) }
                }
                count++
            }
        }
        if (count == 0) warnings += "الحزمة لا تحتوي ملفات"
        UnpackReport(apk, destination, count, total, warnings)
    }

    // ----------------------------------------------------------------- edits

    /**
     * Apply [edits] to [inputApk], rebuild aligned, optionally v1-sign with
     * [signingKey], and write [outputApk]. The output is verified as a
     * readable ZIP (and v1 signature checked when signed) before success.
     */
    fun applyEdits(
        inputApk: File,
        outputApk: File,
        edits: List<ApkEdit>,
        signingKey: SigningKey? = null
    ): Result<EditReport> = runCatching {
        require(edits.isNotEmpty()) { "لا توجد تعديلات لتطبيقها" }
        val workDir = createTempDir()
        try {
            val unpacked = unpack(inputApk, workDir).getOrThrow()
            val applied = edits.map { edit -> applyOne(workDir, edit) }
            val written = rebuild(workDir, outputApk, signingKey).getOrThrow()
            EditReport(
                input = inputApk, output = outputApk, applied = applied,
                entriesWritten = written, outputBytes = outputApk.length(),
                outputSha256 = sha256(outputApk), signed = signingKey != null,
                signerSubject = signingKey?.subject, warnings = unpacked.warnings
            )
        } finally {
            workDir.deleteRecursively()
        }
    }

    fun replaceEntry(inputApk: File, outputApk: File, path: String, bytes: ByteArray, signingKey: SigningKey? = null) =
        applyEdits(inputApk, outputApk, listOf(ApkEdit.Replace(path, bytes)), signingKey)

    fun addEntry(inputApk: File, outputApk: File, path: String, bytes: ByteArray, overwrite: Boolean = false, signingKey: SigningKey? = null) =
        applyEdits(inputApk, outputApk, listOf(ApkEdit.Add(path, bytes, overwrite)), signingKey)

    fun deleteEntry(inputApk: File, outputApk: File, path: String, signingKey: SigningKey? = null) =
        applyEdits(inputApk, outputApk, listOf(ApkEdit.Delete(path)), signingKey)

    fun replaceText(inputApk: File, outputApk: File, path: String, find: String, replacement: String, signingKey: SigningKey? = null) =
        applyEdits(inputApk, outputApk, listOf(ApkEdit.ReplaceText(path, find, replacement)), signingKey)

    private fun applyOne(root: File, edit: ApkEdit): AppliedEdit = when (edit) {
        is ApkEdit.Replace -> {
            val target = resolveIn(root, edit.path)
            require(target.isFile) { "لا يمكن الاستبدال: الملف غير موجود داخل الحزمة: ${edit.path}" }
            target.writeBytes(edit.bytes)
            AppliedEdit("استبدال ${edit.path} (${edit.bytes.size} بايت)")
        }
        is ApkEdit.Add -> {
            val target = resolveIn(root, edit.path)
            require(edit.overwrite || !target.exists()) { "الملف موجود أصلاً داخل الحزمة: ${edit.path} (فعّل overwrite للاستبدال)" }
            target.parentFile?.mkdirs()
            target.writeBytes(edit.bytes)
            AppliedEdit("إضافة ${edit.path} (${edit.bytes.size} بايت)")
        }
        is ApkEdit.Delete -> {
            val target = resolveIn(root, edit.path)
            require(target.isFile && target.delete()) { "لا يمكن الحذف: الملف غير موجود داخل الحزمة: ${edit.path}" }
            AppliedEdit("حذف ${edit.path}")
        }
        is ApkEdit.ReplaceText -> {
            require(edit.find.isNotEmpty()) { "نص البحث فارغ" }
            val target = resolveIn(root, edit.path)
            require(target.isFile) { "الملف غير موجود داخل الحزمة: ${edit.path}" }
            require(target.length() <= 64L * 1024 * 1024) { "الملف أكبر من حد تعديل النص" }
            val text = target.readText(Charsets.UTF_8)
            val count = countOccurrences(text, edit.find)
            require(count > 0 || !edit.requireMatch) { "لم يُعثر على النص داخل ${edit.path}" }
            if (count > 0) target.writeText(text.replace(edit.find, edit.replacement), Charsets.UTF_8)
            AppliedEdit("استبدال نص في ${edit.path}", count)
        }
        is ApkEdit.ReplaceTextAll -> {
            require(edit.find.isNotEmpty()) { "نص البحث فارغ" }
            var total = 0
            var files = 0
            root.walkTopDown().filter { it.isFile && isTextLike(it.name) && it.length() <= 16L * 1024 * 1024 }
                .forEach { file ->
                    val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return@forEach
                    val count = countOccurrences(text, edit.find)
                    if (count > 0) {
                        file.writeText(text.replace(edit.find, edit.replacement), Charsets.UTF_8)
                        total += count; files++
                    }
                }
            require(total > 0 || !edit.requireMatch) { "لم يُعثر على النص في أي مورد نصي" }
            AppliedEdit("استبدال نص في $files ملفاً", total)
        }
    }

    // --------------------------------------------------------------- rebuild

    /**
     * Rebuild an APK from an unpacked directory with alignment. When
     * [signingKey] is given, old signature files are stripped and fresh v1
     * signature entries are generated over the exact bytes written.
     * Returns the number of entries written.
     */
    fun rebuild(sourceDir: File, outputApk: File, signingKey: SigningKey? = null): Result<Int> = runCatching {
        require(sourceDir.isDirectory) { "مجلد المصدر غير موجود: ${sourceDir.path}" }
        val root = sourceDir.canonicalFile
        val files = root.walkTopDown().filter { it.isFile }.map { file ->
            file.relativeTo(root).path.replace(File.separatorChar, '/') to file
        }.filterNot { (path, _) -> signingKey != null && isSignatureEntry(path) }
            .sortedBy { it.first }.toList()
        require(files.isNotEmpty()) { "لا توجد ملفات لإعادة الحزم" }
        require(files.size <= MAX_ENTRIES) { "عدد الملفات يتجاوز الحد $MAX_ENTRIES" }
        outputApk.parentFile?.mkdirs()
        val tempOut = File(outputApk.parentFile ?: File("."), outputApk.name + ".tmp")
        try {
            val entries = files.map { (path, file) -> ZipSource(path, file) }.toMutableList()
            if (signingKey != null) {
                val signatureEntries = buildV1SignatureEntries(entries, signingKey)
                // Signature files first, as installers expect.
                entries.addAll(0, signatureEntries)
            }
            writeAlignedZip(entries, tempOut)
            // Verify before declaring success.
            ZipFile(tempOut).use { zip ->
                val names = zip.entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toList()
                require(names.size == entries.size) { "التحقق بعد الحزم فشل: عدد الملفات غير متطابق" }
                for (entry in zip.entries()) {
                    if (!entry.isDirectory) zip.getInputStream(entry).use { drain(it) }
                }
            }
            if (signingKey != null) {
                val verify = verifyV1(tempOut)
                require(verify.valid) { "التحقق من التوقيع v1 فشل: ${verify.errors.joinToString("; ")}" }
            }
            if (outputApk.exists()) require(outputApk.delete()) { "تعذر استبدال ملف الناتج" }
            require(tempOut.renameTo(outputApk)) { "تعذر نقل الناتج إلى ${outputApk.path}" }
            entries.size
        } finally {
            if (tempOut.exists()) tempOut.delete()
        }
    }

    /** Sign an existing APK (v1) into [outputApk], stripping old signatures. */
    fun signV1(inputApk: File, outputApk: File, signingKey: SigningKey): Result<EditReport> = runCatching {
        val workDir = createTempDir()
        try {
            val unpacked = unpack(inputApk, workDir).getOrThrow()
            val written = rebuild(workDir, outputApk, signingKey).getOrThrow()
            EditReport(
                inputApk, outputApk, listOf(AppliedEdit("توقيع v1 بمفتاح ${signingKey.alias}")),
                written, outputApk.length(), sha256(outputApk), true, signingKey.subject, unpacked.warnings
            )
        } finally {
            workDir.deleteRecursively()
        }
    }

    /** Copy a built APK to a user-chosen destination; returns bytes copied. */
    fun exportApk(source: File, destination: File): Result<Long> = runCatching {
        require(source.isFile) { "ملف APK المصدر غير موجود" }
        destination.parentFile?.mkdirs()
        source.inputStream().use { input ->
            destination.outputStream().use { output -> copyBounded(input, output, MAX_TOTAL_BYTES) }
        }
        require(destination.length() == source.length()) { "حجم النسخة المصدرة غير متطابق" }
        destination.length()
    }

    // ------------------------------------------------------------ signing key

    /**
     * Load the persisted signing key from [keystoreFile] (PKCS12), or
     * generate a fresh RSA-2048 key + self-signed certificate and save it
     * there atomically. The same key is reused on later calls.
     */
    fun ensureSigningKey(
        keystoreFile: File,
        password: CharArray,
        alias: String = "matheus",
        commonName: String = "Matheus Test",
        validityYears: Int = 25
    ): Result<SigningKey> = runCatching {
        require(password.isNotEmpty()) { "كلمة مرور مخزن المفاتيح فارغة" }
        require(alias.isNotBlank()) { "اسم المفتاح فارغ" }
        if (keystoreFile.isFile && keystoreFile.length() > 0) {
            return@runCatching loadSigningKey(keystoreFile, password, alias).getOrThrow()
        }
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048, SecureRandom())
        val keyPair = generator.generateKeyPair()
        val certificate = SelfSignedCertificate.create(keyPair, commonName, validityYears)
        val keyStore = KeyStore.getInstance("PKCS12")
        keyStore.load(null, password)
        keyStore.setKeyEntry(alias, keyPair.private, password, arrayOf(certificate))
        keystoreFile.parentFile?.mkdirs()
        val temp = File(keystoreFile.parentFile ?: File("."), keystoreFile.name + ".tmp")
        temp.outputStream().use { keyStore.store(it, password) }
        if (keystoreFile.exists()) keystoreFile.delete()
        require(temp.renameTo(keystoreFile)) { "تعذر حفظ مخزن المفاتيح" }
        SigningKey(alias, keyPair.private, certificate, keystoreFile)
    }

    fun loadSigningKey(keystoreFile: File, password: CharArray, alias: String = "matheus"): Result<SigningKey> = runCatching {
        require(keystoreFile.isFile) { "مخزن المفاتيح غير موجود: ${keystoreFile.path}" }
        val keyStore = KeyStore.getInstance("PKCS12")
        keystoreFile.inputStream().use { keyStore.load(it, password) }
        val key = keyStore.getKey(alias, password) as? PrivateKey
            ?: error("المفتاح الخاص غير موجود بالاسم: $alias")
        val certificate = keyStore.getCertificate(alias) as? X509Certificate
            ?: error("شهادة التوقيع غير موجودة بالاسم: $alias")
        SigningKey(alias, key, certificate, keystoreFile)
    }

    // ---------------------------------------------------------------- verify

    /**
     * Verify v1 (JAR) signature digests: every entry digest in MANIFEST.MF,
     * the CERT.SF digests over the manifest, and that CERT.RSA parses as a
     * PKCS#7 block containing a certificate. Does not claim v2/v3 validity.
     */
    fun verifyV1(apk: File): VerifyReport {
        val errors = mutableListOf<String>()
        var checked = 0
        var subject: String? = null
        runCatching {
            ZipFile(apk).use { zip ->
                val manifestEntry = zip.getEntry("META-INF/MANIFEST.MF")
                    ?: error("لا يوجد META-INF/MANIFEST.MF")
                val manifestBytes = zip.getInputStream(manifestEntry).use { it.readBytes() }
                val sections = parseManifestSections(manifestBytes)
                val entryDigests = sections.filter { it.first != null }
                    .associate { it.first!! to it.second["SHA-256-Digest"] }
                require(entryDigests.isNotEmpty()) { "MANIFEST.MF لا يحتوي بصمات ملفات" }
                for ((name, expected) in entryDigests) {
                    val entry = zip.getEntry(name) ?: run { errors += "ملف مذكور في المانيفست غير موجود: $name"; null }
                    if (entry != null) {
                        val actual = zip.getInputStream(entry).use { sha256Base64(it) }
                        if (actual != expected) errors += "بصمة غير متطابقة: $name" else checked++
                    }
                }
                val sfEntry = zip.entries().asSequence()
                    .firstOrNull { it.name.startsWith("META-INF/") && it.name.endsWith(".SF") }
                    ?: error("لا يوجد ملف توقيع .SF")
                val sfBytes = zip.getInputStream(sfEntry).use { it.readBytes() }
                val sfSections = parseManifestSections(sfBytes)
                val sfMain = sfSections.firstOrNull { it.first == null }?.second ?: emptyMap()
                val manifestDigest = Base64.getEncoder()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(manifestBytes))
                if (sfMain["SHA-256-Digest-Manifest"] != manifestDigest) {
                    errors += "بصمة MANIFEST.MF في ملف التوقيع غير متطابقة"
                }
                val rsaEntry = zip.entries().asSequence()
                    .firstOrNull { it.name.startsWith("META-INF/") && (it.name.endsWith(".RSA") || it.name.endsWith(".DSA") || it.name.endsWith(".EC")) }
                    ?: error("لا يوجد كتلة توقيع PKCS#7")
                val pkcs7 = zip.getInputStream(rsaEntry).use { it.readBytes() }
                subject = Pkcs7.extractCertificate(pkcs7)?.subjectX500Principal?.name
                    ?: run { errors += "تعذر استخراج الشهادة من كتلة PKCS#7"; null }
            }
        }.onFailure { errors += it.message ?: it.javaClass.simpleName }
        return VerifyReport(errors.isEmpty() && checked > 0, checked, subject, errors)
    }

    // ------------------------------------------------------------- internals

    private class ZipSource(val path: String, val file: File? = null, val bytes: ByteArray? = null) {
        val size: Long get() = bytes?.size?.toLong() ?: file!!.length()
        fun open(): java.io.InputStream = bytes?.let { ByteArrayInputStream(it) } ?: file!!.inputStream()
        fun readAll(): ByteArray = bytes ?: file!!.readBytes()
    }

    private fun buildV1SignatureEntries(entries: List<ZipSource>, key: SigningKey): List<ZipSource> {
        val manifest = StringBuilder()
        manifest.append("Manifest-Version: 1.0\r\nCreated-By: Matheus\r\n\r\n")
        val sectionDigests = linkedMapOf<String, String>()
        for (entry in entries) {
            val digest = entry.open().use { sha256Base64(it) }
            val section = StringBuilder()
            appendManifestLine(section, "Name: ${entry.path}")
            appendManifestLine(section, "SHA-256-Digest: $digest")
            section.append("\r\n")
            sectionDigests[entry.path] = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(section.toString().toByteArray(Charsets.UTF_8))
            )
            manifest.append(section)
        }
        val manifestBytes = manifest.toString().toByteArray(Charsets.UTF_8)
        val mainAttributes = "Signature-Version: 1.0\r\nCreated-By: Matheus\r\n" +
            "SHA-256-Digest-Manifest: ${Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(manifestBytes))}\r\n"
        val sf = StringBuilder(mainAttributes).append("\r\n")
        for ((name, digest) in sectionDigests) {
            appendManifestLine(sf, "Name: $name")
            appendManifestLine(sf, "SHA-256-Digest: $digest")
            sf.append("\r\n")
        }
        val sfBytes = sf.toString().toByteArray(Charsets.UTF_8)
        val pkcs7 = Pkcs7.sign(sfBytes, key)
        return listOf(
            ZipSource("META-INF/MANIFEST.MF", bytes = manifestBytes),
            ZipSource("META-INF/CERT.SF", bytes = sfBytes),
            ZipSource("META-INF/CERT.RSA", bytes = pkcs7)
        )
    }

    private fun appendManifestLine(out: StringBuilder, line: String) {
        // JAR manifest lines wrap at 72 bytes with a leading-space continuation.
        var bytes = line.toByteArray(Charsets.UTF_8)
        var first = true
        while (true) {
            val limit = if (first) 72 else 71
            if (bytes.size <= limit) {
                if (!first) out.append(' ')
                out.append(String(bytes, Charsets.UTF_8)).append("\r\n")
                return
            }
            var cut = limit
            while (cut > 0 && (bytes[cut].toInt() and 0xC0) == 0x80) cut-- // don't split UTF-8
            if (!first) out.append(' ')
            out.append(String(bytes, 0, cut, Charsets.UTF_8)).append("\r\n")
            bytes = bytes.copyOfRange(cut, bytes.size)
            first = false
        }
    }

    private fun parseManifestSections(bytes: ByteArray): List<Pair<String?, Map<String, String>>> {
        val text = String(bytes, Charsets.UTF_8).replace("\r\n ", "").replace("\n ", "")
        return text.split(Regex("\r?\n\r?\n")).filter { it.isNotBlank() }.map { block ->
            val attrs = linkedMapOf<String, String>()
            block.lines().forEach { line ->
                val idx = line.indexOf(": ")
                if (idx > 0) attrs[line.substring(0, idx)] = line.substring(idx + 2).trim()
            }
            attrs["Name"] to attrs
        }
    }

    private fun writeAlignedZip(entries: List<ZipSource>, output: File) {
        require(entries.size < 0xFFFF) { "عدد الملفات يتجاوز حد ZIP دون ZIP64" }
        val central = ByteArrayOutputStream()
        var offset = 0L
        output.outputStream().buffered().use { out ->
            for (entry in entries) {
                val nameBytes = entry.path.toByteArray(Charsets.UTF_8)
                val stored = isStoredEntry(entry.path)
                val alignment = when {
                    entry.path.endsWith(".so") -> 4096
                    entry.path == "resources.arsc" -> 4
                    stored -> 4
                    else -> 1
                }
                val crc = CRC32()
                entry.open().use { input ->
                    val buffer = ByteArray(BUFFER)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        crc.update(buffer, 0, count)
                    }
                }
                // Prepare payload (deflate to temp bytes only for small entries,
                // stream through a temp file for large ones to bound memory).
                var tempPayload: File? = null
                val payloadBytes: ByteArray?
                val compressedSize: Long
                if (stored) {
                    payloadBytes = null
                    compressedSize = entry.size
                } else if (entry.size <= 16L * 1024 * 1024) {
                    payloadBytes = deflate(entry.readAll())
                    compressedSize = payloadBytes.size.toLong()
                } else {
                    tempPayload = createTempFile()
                    tempPayload.outputStream().use { tmp ->
                        entry.open().use { input -> deflateStream(input, tmp) }
                    }
                    payloadBytes = null
                    compressedSize = tempPayload.length()
                }
                require(entry.size < 0xFFFFFFFFL && compressedSize < 0xFFFFFFFFL) { "ملف يتجاوز حد ZIP دون ZIP64: ${entry.path}" }
                val method = if (stored) 0 else 8
                val headerStart = offset
                var extraLength = 0
                if (alignment > 1) {
                    val dataStartWithoutExtra = offset + 30 + nameBytes.size
                    var padding = ((alignment - (dataStartWithoutExtra % alignment)) % alignment).toInt()
                    if (padding in 1..3) padding += alignment
                    extraLength = padding
                }
                val local = ByteArrayOutputStream()
                writeInt(local, 0x04034b50)
                writeShort(local, 20) // version needed
                writeShort(local, 0x0800) // UTF-8 names
                writeShort(local, method)
                writeShort(local, 0) // mod time
                writeShort(local, 0x21) // mod date 1980-01-01
                writeInt(local, crc.value.toInt())
                writeInt(local, compressedSize.toInt())
                writeInt(local, entry.size.toInt())
                writeShort(local, nameBytes.size)
                writeShort(local, extraLength)
                local.write(nameBytes)
                if (extraLength > 0) {
                    writeShort(local, 0xFFFF) // padding extra field
                    writeShort(local, extraLength - 4)
                    local.write(ByteArray(extraLength - 4))
                }
                val localBytes = local.toByteArray()
                out.write(localBytes)
                offset += localBytes.size
                when {
                    stored -> entry.open().use { copyBounded(it, out, MAX_ENTRY_BYTES) }
                    payloadBytes != null -> out.write(payloadBytes)
                    else -> tempPayload!!.inputStream().use { copyBounded(it, out, MAX_TOTAL_BYTES) }
                }
                tempPayload?.delete()
                offset += compressedSize

                val cd = ByteArrayOutputStream()
                writeInt(cd, 0x02014b50)
                writeShort(cd, 20) // version made by
                writeShort(cd, 20) // version needed
                writeShort(cd, 0x0800)
                writeShort(cd, method)
                writeShort(cd, 0); writeShort(cd, 0x21)
                writeInt(cd, crc.value.toInt())
                writeInt(cd, compressedSize.toInt())
                writeInt(cd, entry.size.toInt())
                writeShort(cd, nameBytes.size)
                writeShort(cd, 0) // extra
                writeShort(cd, 0) // comment
                writeShort(cd, 0) // disk
                writeShort(cd, 0) // internal attrs
                writeInt(cd, 0) // external attrs
                writeInt(cd, headerStart.toInt())
                cd.write(nameBytes)
                central.write(cd.toByteArray())
            }
            val centralBytes = central.toByteArray()
            out.write(centralBytes)
            val eocd = ByteArrayOutputStream()
            writeInt(eocd, 0x06054b50)
            writeShort(eocd, 0); writeShort(eocd, 0)
            writeShort(eocd, entries.size); writeShort(eocd, entries.size)
            writeInt(eocd, centralBytes.size)
            writeInt(eocd, offset.toInt())
            writeShort(eocd, 0)
            out.write(eocd.toByteArray())
        }
    }

    private fun isStoredEntry(path: String): Boolean =
        path == "resources.arsc" || path.endsWith(".so") ||
            path.startsWith("META-INF/") && (path.endsWith(".SF") || path.endsWith(".RSA") || path.endsWith(".MF"))

    private fun isSignatureEntry(path: String): Boolean {
        val upper = path.uppercase()
        return upper == "META-INF/MANIFEST.MF" ||
            (upper.startsWith("META-INF/") && (upper.endsWith(".SF") || upper.endsWith(".RSA") ||
                upper.endsWith(".DSA") || upper.endsWith(".EC")))
    }

    private fun isTextLike(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in
            setOf("xml", "json", "txt", "properties", "html", "htm", "js", "css", "smali", "yaml", "yml", "ini", "cfg", "conf", "md")

    private fun safeEntryPath(path: String): String {
        val normalized = path.replace('\\', '/').trim()
        require(normalized.isNotEmpty() && !normalized.startsWith("/") && !normalized.contains("..")) {
            "مسار ملف غير آمن داخل الحزمة: $path"
        }
        require(normalized.length <= 1024) { "مسار ملف طويل جداً" }
        return normalized
    }

    private fun resolveIn(root: File, path: String): File {
        val safe = safeEntryPath(path)
        val target = File(root, safe).canonicalFile
        require(target.toPath().startsWith(root.canonicalFile.toPath())) { "مسار خارج مجلد العمل: $path" }
        return target
    }

    private fun countOccurrences(text: String, find: String): Int {
        var count = 0; var index = 0
        while (true) {
            index = text.indexOf(find, index)
            if (index < 0) return count
            count++; index += find.length
        }
    }

    private fun copyBounded(input: java.io.InputStream, output: OutputStream, maxBytes: Long): Long {
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= maxBytes) { "تجاوز حد النسخ الآمن" }
            output.write(buffer, 0, count)
        }
        return total
    }

    private fun drain(input: java.io.InputStream) {
        val buffer = ByteArray(BUFFER)
        while (input.read(buffer) >= 0) { /* CRC verified by ZipFile */ }
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(data)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            out.write(buffer, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun deflateStream(input: java.io.InputStream, output: OutputStream) {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        val inBuffer = ByteArray(BUFFER)
        val outBuffer = ByteArray(BUFFER)
        while (true) {
            val count = input.read(inBuffer)
            if (count < 0) break
            deflater.setInput(inBuffer, 0, count)
            while (!deflater.needsInput()) {
                val produced = deflater.deflate(outBuffer)
                if (produced > 0) output.write(outBuffer, 0, produced)
            }
        }
        deflater.finish()
        while (!deflater.finished()) {
            val produced = deflater.deflate(outBuffer)
            if (produced > 0) output.write(outBuffer, 0, produced)
        }
        deflater.end()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun sha256Base64(input: java.io.InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return Base64.getEncoder().encodeToString(digest.digest())
    }

    private fun writeShort(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xff); out.write((value shr 8) and 0xff)
    }

    private fun writeInt(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xff); out.write((value shr 8) and 0xff)
        out.write((value shr 16) and 0xff); out.write((value shr 24) and 0xff)
    }

    private fun createTempDir(): File {
        val dir = File.createTempFile("matheus-apk-", "")
        dir.delete()
        require(dir.mkdirs()) { "تعذر إنشاء مجلد عمل مؤقت" }
        return dir
    }

    private fun createTempFile(): File = File.createTempFile("matheus-entry-", ".deflate")

    // ------------------------------------------------------- DER / X.509 / PKCS7

    internal object Der {
        fun length(len: Int): ByteArray = when {
            len < 0x80 -> byteArrayOf(len.toByte())
            len < 0x100 -> byteArrayOf(0x81.toByte(), len.toByte())
            len < 0x10000 -> byteArrayOf(0x82.toByte(), (len shr 8).toByte(), len.toByte())
            else -> byteArrayOf(0x83.toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte())
        }

        fun tlv(tag: Int, content: ByteArray): ByteArray =
            byteArrayOf(tag.toByte()) + length(content.size) + content

        fun sequence(vararg parts: ByteArray): ByteArray = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
        fun set(vararg parts: ByteArray): ByteArray =
            tlv(0x31, parts.sortedWith { a, b -> compareBytes(a, b) }.fold(ByteArray(0)) { a, b -> a + b })
        fun integer(value: BigInteger): ByteArray = tlv(0x02, value.toByteArray())
        fun integer(value: Int): ByteArray = integer(BigInteger.valueOf(value.toLong()))
        fun oid(encoded: ByteArray): ByteArray = tlv(0x06, encoded)
        fun nullValue(): ByteArray = byteArrayOf(0x05, 0x00)
        fun octetString(data: ByteArray): ByteArray = tlv(0x04, data)
        fun bitString(data: ByteArray): ByteArray = tlv(0x03, byteArrayOf(0) + data)
        fun utf8(value: String): ByteArray = tlv(0x0C, value.toByteArray(Charsets.UTF_8))
        fun generalizedTime(calendar: Calendar): ByteArray {
            val text = "%04d%02d%02d%02d%02d%02dZ".format(
                calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1,
                calendar.get(Calendar.DAY_OF_MONTH), calendar.get(Calendar.HOUR_OF_DAY),
                calendar.get(Calendar.MINUTE), calendar.get(Calendar.SECOND)
            )
            return tlv(0x18, text.toByteArray(Charsets.US_ASCII))
        }
        fun explicit(tag: Int, content: ByteArray): ByteArray = tlv(0xA0 or tag, content)
        fun implicit(tag: Int, content: ByteArray): ByteArray = tlv(0xA0 or tag, content)

        private fun compareBytes(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val diff = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
                if (diff != 0) return diff
            }
            return a.size - b.size
        }

        val OID_SHA256_WITH_RSA = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)
        val OID_RSA_ENCRYPTION = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x01)
        val OID_SHA256 = byteArrayOf(0x60, 0x86.toByte(), 0x48, 0x01, 0x65, 0x03, 0x04, 0x02, 0x01)
        val OID_DATA = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x07, 0x01)
        val OID_SIGNED_DATA = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x07, 0x02)
        val OID_CONTENT_TYPE = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x09, 0x03)
        val OID_MESSAGE_DIGEST = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x09, 0x04)
        val OID_COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03)
        val OID_BASIC_CONSTRAINTS = byteArrayOf(0x55, 0x1D, 0x13)
        val OID_KEY_USAGE = byteArrayOf(0x55, 0x1D, 0x0F)

        fun algorithmIdentifier(oidBytes: ByteArray): ByteArray = sequence(oid(oidBytes), nullValue())
    }

    internal object SelfSignedCertificate {
        fun create(keyPair: java.security.KeyPair, commonName: String, validityYears: Int): X509Certificate {
            val name = Der.sequence(Der.set(Der.sequence(Der.oid(Der.OID_COMMON_NAME), Der.utf8(commonName))))
            val now = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            val notBefore = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
            val notAfter = (now.clone() as Calendar).apply { add(Calendar.YEAR, validityYears) }
            val serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE)
            val extensions = Der.explicit(
                3,
                Der.sequence(
                    Der.sequence(Der.oid(Der.OID_BASIC_CONSTRAINTS), Der.octetString(Der.sequence())),
                    // keyUsage: digitalSignature (bit 0)
                    Der.sequence(Der.oid(Der.OID_KEY_USAGE), Der.octetString(Der.tlv(0x03, byteArrayOf(7, 0x80.toByte()))))
                )
            )
            val tbs = Der.sequence(
                Der.explicit(0, Der.integer(2)), // v3
                Der.integer(serial),
                Der.algorithmIdentifier(Der.OID_SHA256_WITH_RSA),
                name,
                Der.sequence(Der.generalizedTime(notBefore), Der.generalizedTime(notAfter)),
                name,
                keyPair.public.encoded, // SubjectPublicKeyInfo, already DER
                extensions
            )
            val signer = Signature.getInstance("SHA256withRSA")
            signer.initSign(keyPair.private)
            signer.update(tbs)
            val certificateDer = Der.sequence(
                tbs,
                Der.algorithmIdentifier(Der.OID_SHA256_WITH_RSA),
                Der.bitString(signer.sign())
            )
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certificateDer)) as X509Certificate
            certificate.verify(keyPair.public)
            return certificate
        }
    }

    internal object Pkcs7 {
        /** PKCS#7 SignedData over [content] (detached), JAR-signing style. */
        fun sign(content: ByteArray, key: SigningKey): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256").digest(content)
            val contentTypeAttr = Der.sequence(Der.oid(Der.OID_CONTENT_TYPE), Der.set(Der.oid(Der.OID_DATA)))
            val messageDigestAttr = Der.sequence(Der.oid(Der.OID_MESSAGE_DIGEST), Der.set(Der.octetString(digest)))
            val attributes = listOf(contentTypeAttr, messageDigestAttr)
            val signedAttributesDer = Der.set(*attributes.toTypedArray())
            val signer = Signature.getInstance("SHA256withRSA")
            signer.initSign(key.privateKey)
            signer.update(signedAttributesDer)
            val signature = signer.sign()
            val issuerAndSerial = Der.sequence(
                key.certificate.issuerX500Principal.encoded,
                Der.integer(key.certificate.serialNumber)
            )
            val signerInfo = Der.sequence(
                Der.integer(1),
                issuerAndSerial,
                Der.algorithmIdentifier(Der.OID_SHA256),
                // [0] IMPLICIT SET OF attributes: same content, context tag.
                Der.implicit(0, attributes.sortedWith { a, b ->
                    var result = 0
                    for (i in 0 until minOf(a.size, b.size)) {
                        result = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
                        if (result != 0) break
                    }
                    if (result != 0) result else a.size - b.size
                }.fold(ByteArray(0)) { a, b -> a + b }),
                Der.algorithmIdentifier(Der.OID_RSA_ENCRYPTION),
                Der.octetString(signature)
            )
            val signedData = Der.sequence(
                Der.integer(1),
                Der.set(Der.algorithmIdentifier(Der.OID_SHA256)),
                Der.sequence(Der.oid(Der.OID_DATA)),
                Der.implicit(0, key.certificate.encoded),
                Der.set(signerInfo)
            )
            return Der.sequence(Der.oid(Der.OID_SIGNED_DATA), Der.explicit(0, signedData))
        }

        /** Extract the first embedded X.509 certificate from a PKCS#7 block. */
        fun extractCertificate(pkcs7: ByteArray): X509Certificate? {
            // The certificate is a DER SEQUENCE inside the [0] certificates
            // field; scan for a parseable certificate at sequence boundaries.
            var index = 0
            while (index < pkcs7.size - 4) {
                if (pkcs7[index] == 0x30.toByte()) {
                    val parsed = runCatching {
                        CertificateFactory.getInstance("X.509")
                            .generateCertificate(ByteArrayInputStream(pkcs7, index, pkcs7.size - index)) as X509Certificate
                    }.getOrNull()
                    if (parsed != null) return parsed
                }
                index++
            }
            return null
        }
    }
}
