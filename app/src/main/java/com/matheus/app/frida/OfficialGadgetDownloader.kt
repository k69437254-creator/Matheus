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
    /** Frida 17+ no longer bundles language bridges; keep Java.perform compatible with the runtime shipped by Matheus. */
    const val SUPPORTED_GADGET_VERSION = "16.7.19"
    private const val MAX_ARCHIVE_BYTES = 200L * 1024 * 1024
    private const val MAX_EXTRACTED_BYTES = 100L * 1024 * 1024

    data class Asset(val version: String, val abi: String, val name: String, val url: String, val archiveSha256: String?, val size: Long)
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
            "arm64-v8a" -> 7_005_552L
            "armeabi-v7a" -> 6_200_800L
            "x86" -> 8_084_680L
            "x86_64" -> 7_737_292L
            else -> throw IllegalArgumentException("Unsupported Android ABI: $abi")
        }
        val name = assetName(SUPPORTED_GADGET_VERSION, abi)
        val url = "https://github.com/frida/frida/releases/download/$SUPPORTED_GADGET_VERSION/$name"
        require(isOfficialHttpsUrl(url))
        return Asset(SUPPORTED_GADGET_VERSION, abi, name, url, null, size)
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
                    "arm64-v8a" -> 7_005_552L
                    "armeabi-v7a" -> 6_200_800L
                    "x86" -> 8_084_680L
                    "x86_64" -> 7_737_292L
                    else -> throw IllegalArgumentException("Unsupported Android ABI: $abi")
                }
                require(size == pinnedSize) { "Official Gadget size does not match the pinned Frida 16.7.19 asset" }
                val url = item.getString("browser_download_url")
                val expectedUrl = "https://github.com/frida/frida/releases/download/$version/${assetName(version, abi)}"
                require(url == expectedUrl && isOfficialHttpsUrl(url)) { "Official asset URL does not match the pinned Frida release" }
                return Asset(version, abi, name, url, digest, size)
            }
        }
        throw IOException("No official Frida Gadget asset for ABI $abi in release $version")
    }

    fun downloadLatest(abi: String, destination: File, cancel: () -> Boolean = { false }, progress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }): Result {
        // The release API is not reliably reachable on all mobile carriers. The release tag,
        // ABI-specific filename and official asset sizes are pinned and validated locally.
        val asset = pinnedAsset(abi)
        val parent = destination.parentFile ?: throw IOException("Destination has no parent")
        require(parent.exists() || parent.mkdirs()) { "Unable to create Gadget directory" }
        val archive = File(parent, destination.name + ".${asset.version}.xz.part")
        try {
            downloadTo(URL(asset.url), archive, asset.size, cancel, progress)
            asset.archiveSha256?.let { publishedDigest ->
                check(sha256(archive) == publishedDigest) { "Official Gadget archive SHA-256 mismatch" }
            }
            val extracted = File(parent, destination.name + ".so.part")
            XZInputStream(archive.inputStream().buffered()).use { input ->
                extracted.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        check(!cancel()) { "Gadget download cancelled" }
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= MAX_EXTRACTED_BYTES) { "Extracted Gadget exceeds safety limit" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            validateElf(extracted, abi)
            check(extracted.length() > 4L) { "Extracted Gadget is empty" }
            runCatching {
                java.nio.file.Files.move(extracted.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }.getOrElse { throw IOException("Unable to atomically install verified Gadget", it) }
            destination.setReadable(true, true)
            return Result(asset, sha256(destination), destination.length())
        } finally {
            archive.delete()
            File(parent, destination.name + ".so.part").delete()
        }
    }

    private fun downloadTo(url: URL, output: File, expected: Long, cancel: () -> Boolean, progress: (Long, Long) -> Unit) {
        val connection = open(url)
        try {
            output.outputStream().buffered().use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var count = 0L
                    while (true) {
                        check(!cancel()) { "Gadget download cancelled" }
                        val n = input.read(buffer)
                        if (n < 0) break
                        count += n
                        check(count <= MAX_ARCHIVE_BYTES && (expected <= 0L || count <= expected + 1024)) { "Official Gadget download exceeded expected size" }
                        out.write(buffer, 0, n)
                        progress(count, expected)
                    }
                    check(expected <= 0L || count == expected) { "Official Gadget download size mismatch" }
                }
            }
        } finally { connection.disconnect() }
    }

    private fun open(url: URL): HttpURLConnection {
        require(isOfficialHttpsUrl(url.toString())) { "Refusing non-official Frida URL: $url" }
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000; connection.readTimeout = 90_000; connection.instanceFollowRedirects = true
        connection.useCaches = false
        connection.setRequestProperty("Accept", "application/octet-stream")
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("User-Agent", "Matheus-Frida-Gadget-Downloader/1.0")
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
