package com.matheus.app.frida

import org.json.JSONObject
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Downloads only official Frida release assets and verifies the GitHub-published archive digest. */
object OfficialGadgetDownloader {
    private const val RELEASE_API = "https://api.github.com/repos/frida/frida/releases/latest"
    private const val MAX_METADATA_BYTES = 2 * 1024 * 1024
    private const val MAX_ARCHIVE_BYTES = 200L * 1024 * 1024

    data class Asset(val version: String, val abi: String, val name: String, val url: String, val archiveSha256: String, val size: Long)
    data class Result(val asset: Asset, val extractedSha256: String, val bytes: Long)

    fun selectAsset(releaseJson: String, abi: String): Asset {
        val root = JSONObject(releaseJson)
        val version = root.getString("tag_name")
        val assets = root.getJSONArray("assets")
        val suffix = when (abi) {
            "arm64-v8a" -> "android-arm64.so.xz"
            "armeabi-v7a" -> "android-arm.so.xz"
            "x86" -> "android-x86.so.xz"
            "x86_64" -> "android-x86_64.so.xz"
            else -> throw IllegalArgumentException("Unsupported Android ABI: $abi")
        }
        for (i in 0 until assets.length()) {
            val item = assets.getJSONObject(i)
            val name = item.getString("name")
            if (name == "frida-gadget-$version-$suffix") {
                val digest = item.optString("digest").removePrefix("sha256:").lowercase()
                require(digest.matches(Regex("[0-9a-f]{64}"))) { "Official asset has no valid SHA-256 digest" }
                val size = item.optLong("size", -1L)
                require(size in 1..MAX_ARCHIVE_BYTES) { "Official asset size is invalid or too large" }
                return Asset(version, abi, name, item.getString("browser_download_url"), digest, size)
            }
        }
        throw IOException("No official Frida Gadget asset for ABI $abi in release $version")
    }

    fun downloadLatest(abi: String, destination: File, cancel: () -> Boolean = { false }, progress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }): Result {
        val metadata = httpBytes(URL(RELEASE_API), MAX_METADATA_BYTES, cancel) { _, _ -> }
        val asset = selectAsset(String(metadata, Charsets.UTF_8), abi)
        val parent = destination.parentFile ?: throw IOException("Destination has no parent")
        require(parent.exists() || parent.mkdirs()) { "Unable to create Gadget directory" }
        val archive = File(parent, destination.name + ".${asset.version}.xz.part")
        try {
            downloadTo(URL(asset.url), archive, asset.size, cancel, progress)
            check(sha256(archive) == asset.archiveSha256) { "Official Gadget archive SHA-256 mismatch" }
            val extracted = File(parent, destination.name + ".so.part")
            XZInputStream(archive.inputStream().buffered()).use { input -> extracted.outputStream().buffered().use { output -> input.copyTo(output) } }
            check(extracted.length() > 4L) { "Extracted Gadget is empty" }
            extracted.inputStream().use { input -> require(input.read() == 0x7f && input.read() == 'E'.code && input.read() == 'L'.code && input.read() == 'F'.code) { "Extracted file is not ELF" } }
            check(extracted.renameTo(destination) || runCatching { extracted.copyTo(destination, overwrite = true); extracted.delete(); true }.getOrDefault(false)) { "Unable to install verified Gadget" }
            destination.setReadable(true, true)
            return Result(asset, sha256(destination), destination.length())
        } finally {
            archive.delete()
            File(parent, destination.name + ".so.part").delete()
        }
    }

    private fun httpBytes(url: URL, maxBytes: Int, cancel: () -> Boolean, progress: (Long, Long) -> Unit): ByteArray {
        val connection = open(url)
        return try {
            val total = connection.contentLengthLong
            val out = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                var count = 0L
                while (true) {
                    check(!cancel()) { "Gadget download cancelled" }
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    check(count <= maxBytes) { "Release metadata exceeds safety limit" }
                    out.write(buffer, 0, n)
                    progress(count, total)
                }
            }
            out.toByteArray()
        } finally { connection.disconnect() }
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

    private fun open(url: URL): HttpURLConnection = (url.openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = true
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("User-Agent", "Matheus-Frida-Gadget-Downloader")
        require(responseCode in 200..299) { "Official Frida request failed: HTTP $responseCode" }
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
