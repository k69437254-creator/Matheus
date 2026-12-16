package com.matheus.app.storage

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID
import java.util.zip.ZipFile

/** App-private APK project store. No broad storage permission or external application is required. */
class ApkWorkspaceRepository(
    private val root: File,
    private val maxApkBytes: Long = MAX_APK_BYTES
) {
    data class Project(
        val id: String,
        val displayName: String,
        val apk: File,
        val bytes: Long,
        val sha256: String,
        val importedAt: Long
    )

    init { require(maxApkBytes > 0); check(root.isDirectory || root.mkdirs()) { "Could not create APK workspace" } }

    @Synchronized
    fun importApk(input: InputStream, displayName: String, isCancelled: () -> Boolean = { false }): Project {
        val safeName = sanitizeName(displayName)
        val staging = File(root, ".import-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val stagedApk = File(staging, "original.apk")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            input.use { source -> stagedApk.outputStream().buffered().use { target ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException("APK import cancelled")
                    val count = source.read(buffer)
                    if (count < 0) break
                    copied += count
                    require(copied <= maxApkBytes) { "APK exceeds the ${maxApkBytes}-byte import limit" }
                    digest.update(buffer, 0, count)
                    target.write(buffer, 0, count)
                }
            } }
            require(copied > 0) { "Selected APK is empty" }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            validateApkZip(stagedApk)

            val existing = projectDir(hash)
            if (existing.isDirectory) {
                return readProject(existing) ?: error("Existing workspace entry is corrupt")
            }
            require(list().size < MAX_PROJECTS) { "Workspace project limit ($MAX_PROJECTS) reached" }
            require(totalStoredBytes() + copied <= MAX_WORKSPACE_BYTES) { "Workspace storage limit exceeded" }

            val metadata = Properties().apply {
                setProperty("schemaVersion", SCHEMA_VERSION.toString())
                setProperty("id", hash)
                setProperty("displayName", safeName)
                setProperty("bytes", copied.toString())
                setProperty("sha256", hash)
                setProperty("importedAt", System.currentTimeMillis().toString())
            }
            File(staging, "project.properties").outputStream().use { metadata.store(it, "Matheus APK workspace project") }
            check(staging.renameTo(existing)) { "Could not atomically move APK into workspace" }
            return readProject(existing) ?: error("Could not read imported workspace project")
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    fun list(): List<Project> = root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
        ?.mapNotNull(::readProject)
        ?.sortedByDescending { it.importedAt }
        .orEmpty()

    fun find(id: String): Project? = if (isHash(id)) readProject(projectDir(id)) else null

    @Synchronized
    fun delete(id: String): Boolean {
        require(isHash(id)) { "Invalid workspace project id" }
        val directory = projectDir(id)
        val canonicalRoot = root.canonicalFile
        val canonicalDirectory = directory.canonicalFile
        require(canonicalDirectory.parentFile == canonicalRoot) { "Refusing to delete outside workspace" }
        return !directory.exists() || directory.deleteRecursively()
    }

    fun export(id: String, output: OutputStream) {
        val project = find(id) ?: error("Workspace APK not found")
        output.buffered().use { target -> project.apk.inputStream().buffered().use { input -> input.copyTo(target) } }
    }

    private fun validateApkZip(file: File) {
        ZipFile(file).use { zip ->
            require(zip.getEntry("AndroidManifest.xml") != null) { "ZIP is not an APK: AndroidManifest.xml missing" }
            val entries = zip.entries()
            var count = 0
            while (entries.hasMoreElements()) {
                entries.nextElement()
                count++
                require(count <= MAX_ZIP_ENTRIES) { "APK has more than $MAX_ZIP_ENTRIES entries" }
            }
        }
    }

    private fun readProject(directory: File): Project? = runCatching {
        val metadata = Properties()
        File(directory, "project.properties").inputStream().use { metadata.load(it) }
        require(metadata.getProperty("schemaVersion") == SCHEMA_VERSION.toString())
        val id = metadata.getProperty("id") ?: error("Missing project id")
        val apk = File(directory, "original.apk")
        val bytes = metadata.getProperty("bytes")?.toLong() ?: error("Missing project size")
        val hashValue = metadata.getProperty("sha256") ?: error("Missing project hash")
        val importedAt = metadata.getProperty("importedAt")?.toLong() ?: error("Missing import date")
        require(isHash(id) && directory.name == id && apk.isFile && apk.length() == bytes)
        val hash = sha256(apk)
        require(hash == hashValue && hash == id)
        Project(id, metadata.getProperty("displayName") ?: "imported.apk", apk, bytes, hash, importedAt)
    }.getOrNull()

    private fun totalStoredBytes(): Long = list().sumOf { it.bytes }
    private fun projectDir(id: String) = File(root, id)

    companion object {
        const val MAX_APK_BYTES = 512L * 1024 * 1024
        const val MAX_WORKSPACE_BYTES = 2L * 1024 * 1024 * 1024
        const val MAX_PROJECTS = 100
        const val MAX_ZIP_ENTRIES = 20_000
        private const val SCHEMA_VERSION = 1

        fun sanitizeName(name: String): String = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().take(120).ifBlank { "imported.apk" }

        private fun isHash(id: String) = id.matches(Regex("[a-f0-9]{64}"))

        private fun sha256(file: File): String {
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
}
