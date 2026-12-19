package com.matheus.app.frida

import org.json.JSONObject
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Downloads the pinned official Frida asset; verifies a published digest when GitHub provides one. */
object OfficialGadgetDownloader {
    /**
     * Frida 17.32.1: current line, 16 KiB-aligned 64-bit Gadget builds, and
     * Android/ART fixes the EOL 16.7.x line no longer receives. Frida 17 does
     * not bundle the Java bridge, so Matheus ships frida-java-bridge itself
     * (see GadgetScriptWrapper) instead of pinning an old Gadget for it.
     */
    const val SUPPORTED_GADGET_VERSION = "17.32.1"
    private const val MAX_ARCHIVE_BYTES = 200L * 1024 * 1024
    private const val MAX_EXTRACTED_BYTES = 100L * 1024 * 1024

    enum class Kind { GADGET, SERVER }
    data class Asset(val version: String, val abi: String, val name: String, val url: String, val archiveSha256: String?, val size: Long, val kind: Kind = Kind.GADGET, val extractedSha256: String? = null)

    /** SHA-256 of the extracted gadget .so, pinned from the bundled gadget-manifest.json. */
    val PINNED_GADGET_SHA256: Map<String, String> = mapOf(
        "arm64-v8a" to "37d92d00036db71a97ad5998e3ede9219b45d762ef13c8e9524ff090a5a62f8e",
        "armeabi-v7a" to "16e2deb7eb76e490d48915ec8ae62f7b376be4edac7ee2699b3f24894f9fb149",
        "x86" to "8cffdef8d416c3cd39b8de3255d8ae110982b45a8f0122357cf09b5e8ef8bd8b",
        "x86_64" to "25c6c528e71ac2687febdb156794e76a701be600ac38c8ebbd73a6b5c5f786c1"
    )

    fun serverAssetName(version: String, abi: String): String = "frida-server-$version-${when (abi) {
        "arm64-v8a" -> "android-arm64.xz"
        "armeabi-v7a" -> "android-arm.xz"
        "x86" -> "android-x86.xz"
        "x86_64" -> "android-x86_64.xz"
        else -> throw IllegalArgumentException("Unsupported Android ABI: $abi")
    }}"

    fun pinnedServerAsset(abi: String): Asset {
        val size = when (abi) {
            "arm64-v8a" -> 25_046_768L
            "armeabi-v7a" -> 10_109_268L
            "x86" -> 23_423_340L
            "x86_64" -> 45_684_704L
            else -> throw IllegalArgumentException("Unsupported Android ABI: $abi")
        }
        val name = serverAssetName(SUPPORTED_GADGET_VERSION, abi)
        val url = "https://github.com/frida/frida/releases/download/$SUPPORTED_GADGET_VERSION/$name"
        require(isOfficialHttpsUrl(url))
        return Asset(SUPPORTED_GADGET_VERSION, abi, name, url, null, size, Kind.SERVER)
    }
    data class Result(val asset: Asset, val extractedSha256: String, val bytes: Long)
    data class ElfHeader(val elfClass: Int, val littleEndian: Boolean, val type: Int, val machine: Int)

    fun assetName(version: String, abi: String): String = "frida-gadget-$version-${when (abi) {
        "arm64-v8a" -> "android-arm64.so.xz"
        "armeabi-v7a" -> "android-arm.so.xz"
        "x86" -> "android-x86.so.xz"
        "x86_64" -> "android-x86_64.so.xz"
        else -> throw IllegalArgumentException("Unsupported Android ABI: $abi")
    }}"

    fun pinnedAsset(abi: String): Asset {
        val size = when (abi) {
            "arm64-v8a" -> 10_157_296L
            "armeabi-v7a" -> 7_964_984L
            "x86" -> 11_152_704L
            "x86_64" -> 10_326_684L
            else -> throw IllegalArgumentException("Unsupported Android ABI: $abi")
        }
        val name = assetName(SUPPORTED_GADGET_VERSION, abi)
        val url = "https://github.com/frida/frida/releases/download/$SUPPORTED_GADGET_VERSION/$name"
        require(isOfficialHttpsUrl(url))
        return Asset(SUPPORTED_GADGET_VERSION, abi, name, url, null, size, Kind.GADGET, PINNED_GADGET_SHA256[abi])
    }

    fun selectAsset(releaseJson: String, abi: String): Asset {
        val root = JSONObject(releaseJson)
        val version = root.getString("tag_name")
        require(version == SUPPORTED_GADGET_VERSION) { "Unexpected Frida release tag: $version" }
        val assets = root.getJSONArray("assets")
        assetName(version, abi)
        for (i in 0 until assets.length()) {
            val item = assets.getJSONObject(i)
            val name = item.getString("name")
            if (name == assetName(version, abi)) {
                val digest = if (item.isNull("digest")) {
                    null
                } else {
                    item.optString("digest", "").removePrefix("sha256:").lowercase().also { published ->
                        require(published.matches(Regex("[0-9a-f]{64}"))) { "Official asset has a malformed SHA-256 digest" }
                    }
                }
                val size = item.optLong("size", -1L)
                val pinnedSize = when (abi) {
                    "arm64-v8a" -> 10_157_296L
                    "armeabi-v7a" -> 7_964_984L
                    "x86" -> 11_152_704L
                    "x86_64" -> 10_326_684L
                    else -> throw IllegalArgumentException("Unsupported Android ABI: $abi")
                }
                require(size == pinnedSize) { "Official Gadget size does not match the pinned Frida $SUPPORTED_GADGET_VERSION asset" }
                val url = item.getString("browser_download_url")
                val expectedUrl = "https://github.com/frida/frida/releases/download/$version/${assetName(version, abi)}"
                require(url == expectedUrl && isOfficialHttpsUrl(url)) { "Official asset URL does not match the pinned Frida release" }
                return Asset(version, abi, name, url, digest, size)
            }
        }
        throw IOException("No official Frida Gadget asset for ABI $abi in release $version")
    }

    fun downloadLatest(abi: String, destination: File, cancel: () -> Boolean = { false }, progress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }): Result =
        downloadAsset(pinnedAsset(abi), destination, cancel, progress)

    fun downloadServer(abi: String, destination: File, cancel: () -> Boolean = { false }, progress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }): Result =
        downloadAsset(pinnedServerAsset(abi), destination, cancel, progress)

    /**
     * Resumable, retrying download of a pinned official asset. The .part archive is kept
     * across failures so a later call resumes with an HTTP Range request. Nothing is
     * installed until size, XZ, ELF ABI and (for Gadget) the pinned SHA-256 all verify.
     */
    fun downloadAsset(asset: Asset, destination: File, cancel: () -> Boolean = { false }, progress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }): Result {
        val parent = destination.parentFile ?: throw IOException("Destination has no parent")
        require(parent.exists() || parent.mkdirs()) { "Unable to create Frida directory" }
        val archive = File(parent, asset.name + ".part")
        var lastError: Exception? = null
        for (attempt in 1..3) {
            check(!cancel()) { "Frida download cancelled" }
            try {
                downloadTo(URL(asset.url), archive, asset.size, cancel, progress)
                lastError = null
                break
            } catch (e: Exception) {
                if (cancel()) throw e
                lastError = e
                if (attempt < 3) Thread.sleep(1_500L * attempt)
            }
        }
        lastError?.let { throw it }
        asset.archiveSha256?.let { publishedDigest ->
            check(sha256(archive) == publishedDigest) { "Official Frida archive SHA-256 mismatch" }
        }
        val extracted = File(parent, destination.name + ".extract.part")
        try {
            XZInputStream(archive.inputStream().buffered()).use { input ->
                extracted.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        check(!cancel()) { "Frida download cancelled" }
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= MAX_EXTRACTED_BYTES) { "Extracted Frida binary exceeds safety limit" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            val header = validateElf(extracted, asset.abi)
            if (asset.kind == Kind.GADGET) check(header.type == 3) { "Gadget ELF is not a shared object (type=${header.type})" }
            check(extracted.length() > 4L) { "Extracted Frida binary is empty" }
            val extractedSha = sha256(extracted)
            asset.extractedSha256?.let { pinned ->
                check(extractedSha == pinned) { "SHA-256 للملف المستخرج لا يطابق البصمة المثبّتة؛ تم رفض التثبيت" }
            }
            installAtomically(extracted, destination)
            destination.setReadable(true, true)
            if (asset.kind == Kind.SERVER) destination.setExecutable(true, true)
            archive.delete()
            return Result(asset, extractedSha, destination.length())
        } finally {
            extracted.delete()
        }
    }

    private fun installAtomically(source: File, destination: File) {
        runCatching {
            java.nio.file.Files.move(source.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }.recoverCatching {
            val staging = File(destination.parentFile, destination.name + ".install.part")
            source.inputStream().buffered().use { input -> staging.outputStream().buffered().use { input.copyTo(it) } }
            check(staging.renameTo(destination)) { "rename failed" }
        }.getOrElse { throw IOException("Unable to atomically install verified Frida binary", it) }
    }

    private fun downloadTo(url: URL, output: File, expected: Long, cancel: () -> Boolean, progress: (Long, Long) -> Unit) {
        var existing = if (output.isFile) output.length() else 0L
        if (expected > 0 && existing > expected) { output.delete(); existing = 0L }
        if (expected > 0 && existing == expected) { progress(existing, expected); return }
        val connection = open(url, existing)
        try {
            val append = existing > 0 && connection.responseCode == 206
            if (!append) existing = 0L
            java.io.FileOutputStream(output, append).buffered().use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var count = existing
                    progress(count, expected)
                    while (true) {
                        check(!cancel()) { "Frida download cancelled" }
                        val n = input.read(buffer)
                        if (n < 0) break
                        count += n
                        check(count <= MAX_ARCHIVE_BYTES && (expected <= 0L || count <= expected)) { "Official Frida download exceeded expected size" }
                        out.write(buffer, 0, n)
                        progress(count, expected)
                    }
                    check(expected <= 0L || count == expected) { "Official Frida download incomplete: $count/$expected bytes (will resume)" }
                }
            }
        } finally { connection.disconnect() }
    }

    private fun open(url: URL, resumeFrom: Long = 0L): HttpURLConnection {
        require(isOfficialHttpsUrl(url.toString())) { "Refusing non-official Frida URL: $url" }
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000; connection.readTimeout = 90_000; connection.instanceFollowRedirects = true
        connection.useCaches = false
        connection.setRequestProperty("Accept", "application/octet-stream")
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("User-Agent", "Matheus-Frida-Gadget-Downloader/1.0")
        if (resumeFrom > 0) connection.setRequestProperty("Range", "bytes=$resumeFrom-")
        connection.connect()
        require(isOfficialHttpsUrl(connection.url.toString())) { "رفض التحويل إلى مضيف غير موثوق: ${connection.url.host}" }
        val code = connection.responseCode
        if (code !in 200..299) {
            val body = runCatching { connection.errorStream?.use { stream ->
                val bytes = ByteArray(2048); val n = stream.read(bytes); if (n > 0) String(bytes, 0, n, Charsets.UTF_8) else ""
            }.orEmpty() }.getOrDefault("")
            throw IOException("طلب Frida الرسمي فشل: HTTP $code ${connection.responseMessage ?: ""} ${body.take(500)}".trim())
        }
        return connection
    }

    fun isOfficialHttpsUrl(raw: String): Boolean = runCatching {
        val url = URL(raw)
        url.protocol == "https" && url.host.lowercase() in setOf(
            "api.github.com", "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com"
        )
    }.getOrDefault(false)

    /** Reads a bounded prefix without Java 9 InputStream APIs unavailable on older Android releases. */
    private fun readPrefix(file: File, length: Int): ByteArray {
        require(length >= 0) { "Read length must not be negative" }
        val buffer = ByteArray(length)
        var offset = 0
        file.inputStream().use { input ->
            while (offset < buffer.size) {
                val count = input.read(buffer, offset, buffer.size - offset)
                when {
                    count < 0 -> break
                    count == 0 -> {
                        val single = input.read()
                        if (single < 0) break
                        buffer[offset++] = single.toByte()
                    }
                    else -> offset += count
                }
            }
        }
        return if (offset == buffer.size) buffer else buffer.copyOf(offset)
    }

    fun validateElf(file: File, abi: String): ElfHeader {
        val bytes = readPrefix(file, 32)
        require(bytes.size >= 20 && bytes[0] == 0x7f.toByte() && bytes[1] == 'E'.code.toByte() && bytes[2] == 'L'.code.toByte() && bytes[3] == 'F'.code.toByte()) { "Extracted Gadget is not ELF" }
        val elfClass = bytes[4].toInt() and 0xff
        val data = bytes[5].toInt() and 0xff
        require(elfClass in setOf(1, 2) && data in setOf(1, 2)) { "Unsupported ELF class or endianness" }
        val little = data == 1
        val type = u16(bytes, 16, little)
        val machine = u16(bytes, 18, little)
        val expected = when (abi) { "arm64-v8a" -> 183; "armeabi-v7a" -> 40; "x86" -> 3; "x86_64" -> 62; else -> error("Unsupported Android ABI: $abi") }
        val expectedClass = if (abi == "arm64-v8a" || abi == "x86_64") 2 else 1
        require(machine == expected && elfClass == expectedClass) { "ELF ABI mismatch: abi=$abi class=$elfClass machine=$machine" }
        return ElfHeader(elfClass, little, type, machine)
    }

    /**
     * Largest PT_LOAD p_align in the ELF, or 0 when it cannot be parsed.
     * Devices with 16 KiB pages abort (SIGABRT in the linker) when loading
     * native libraries whose load segments are only 4 KiB aligned, so this
     * is checked before any dlopen instead of crashing.
     */
    fun maxLoadAlignment(file: File): Long = runCatching {
        val header = validateElf(file, when (readPrefix(file, 20).let { u16(it, 18, it[5].toInt() == 1) }) {
            183 -> "arm64-v8a"; 40 -> "armeabi-v7a"; 3 -> "x86"; 62 -> "x86_64"; else -> return@runCatching 0L
        })
        val bytes = readPrefix(file, 4096)
        fun u16At(o: Int) = u16(bytes, o, header.littleEndian)
        fun u32At(o: Int): Long {
            var v = 0L
            if (header.littleEndian) for (i in 3 downTo 0) v = (v shl 8) or (bytes[o + i].toLong() and 0xff)
            else for (i in 0..3) v = (v shl 8) or (bytes[o + i].toLong() and 0xff)
            return v
        }
        fun u64At(o: Int): Long {
            var v = 0L
            if (header.littleEndian) for (i in 7 downTo 0) v = (v shl 8) or (bytes[o + i].toLong() and 0xff)
            else for (i in 0..7) v = (v shl 8) or (bytes[o + i].toLong() and 0xff)
            return v
        }
        val is64 = header.elfClass == 2
        val phoff = if (is64) u64At(32) else u32At(28)
        val phentsize = u16At(if (is64) 54 else 42)
        val phnum = u16At(if (is64) 56 else 44)
        if (phoff <= 0 || phentsize <= 0 || phnum <= 0 || phoff > Int.MAX_VALUE) return@runCatching 0L
        val table = file.inputStream().buffered().use { input ->
            input.skip(phoff)
            val buffer = ByteArray(phentsize * phnum)
            var read = 0
            while (read < buffer.size) {
                val n = input.read(buffer, read, buffer.size - read)
                if (n < 0) break
                read += n
            }
            buffer.copyOf(read)
        }
        var maxAlign = 0L
        for (index in 0 until phnum) {
            val base = index * phentsize
            if (base + phentsize > table.size) break
            fun t16(o: Int) = u16(table, base + o, header.littleEndian)
            fun t32(o: Int): Long {
                var v = 0L
                if (header.littleEndian) for (i in 3 downTo 0) v = (v shl 8) or (table[base + o + i].toLong() and 0xff)
                else for (i in 0..3) v = (v shl 8) or (table[base + o + i].toLong() and 0xff)
                return v
            }
            fun t64(o: Int): Long {
                var v = 0L
                if (header.littleEndian) for (i in 7 downTo 0) v = (v shl 8) or (table[base + o + i].toLong() and 0xff)
                else for (i in 0..7) v = (v shl 8) or (table[base + o + i].toLong() and 0xff)
                return v
            }
            val type = t32(0)
            if (type == 1L) { // PT_LOAD
                val align = if (is64) t64(48) else t32(28)
                if (align > maxAlign) maxAlign = align
            }
            @Suppress("UNUSED_EXPRESSION") t16(0)
        }
        maxAlign
    }.getOrDefault(0L)

    private fun u16(bytes: ByteArray, offset: Int, little: Boolean): Int {
        val a = bytes[offset].toInt() and 0xff; val b = bytes[offset + 1].toInt() and 0xff
        return if (little) a or (b shl 8) else (a shl 8) or b
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
