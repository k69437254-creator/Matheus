package com.matheus.app

import com.matheus.app.storage.ApkWorkspaceRepository
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkWorkspaceRepositoryTest {
    @Test
    fun importsPersistsDeduplicatesAndExportsVerifiedApk() {
        val root = Files.createTempDirectory("matheus-workspace").toFile()
        val repository = ApkWorkspaceRepository(root)
        val bytes = apkBytes()

        val first = repository.importApk(ByteArrayInputStream(bytes), "owned-test.apk")
        val duplicate = repository.importApk(ByteArrayInputStream(bytes), "duplicate.apk")
        assertEquals(first.id, duplicate.id)
        assertEquals(1, repository.list().size)
        assertTrue(first.apk.isFile)
        assertEquals(bytes.size.toLong(), first.bytes)
        assertEquals(first.id, first.sha256)

        val exported = ByteArrayOutputStream()
        repository.export(first.id, exported)
        assertArrayEquals(bytes, exported.toByteArray())
        assertTrue(repository.delete(first.id))
        assertTrue(repository.list().isEmpty())
        root.deleteRecursively()
    }

    @Test
    fun rejectsZipWithoutApkManifestAndCleansStaging() {
        val root = Files.createTempDirectory("matheus-invalid-apk").toFile()
        val repository = ApkWorkspaceRepository(root)
        val invalid = zipBytes("not-an-apk.txt", "no manifest")
        val result = runCatching { repository.importApk(ByteArrayInputStream(invalid), "fake.apk") }
        assertFalse(result.isSuccess)
        assertTrue(repository.list().isEmpty())
        assertEquals(0, root.listFiles()?.size ?: 0)
        root.deleteRecursively()
    }

    @Test
    fun cancellationDoesNotLeavePartialProject() {
        val root = Files.createTempDirectory("matheus-cancelled-apk").toFile()
        val repository = ApkWorkspaceRepository(root)
        val result = runCatching {
            repository.importApk(ByteArrayInputStream(apkBytes()), "cancel.apk") { true }
        }
        assertFalse(result.isSuccess)
        assertTrue(repository.list().isEmpty())
        assertEquals(0, root.listFiles()?.size ?: 0)
        root.deleteRecursively()
    }

    @Test
    fun rejectsInputBeyondConfiguredSizeLimit() {
        val root = Files.createTempDirectory("matheus-oversized-apk").toFile()
        val repository = ApkWorkspaceRepository(root, maxApkBytes = 8)
        val result = runCatching { repository.importApk(ByteArrayInputStream(ByteArray(9)), "large.apk") }
        assertFalse(result.isSuccess)
        assertTrue(repository.list().isEmpty())
        assertEquals(0, root.listFiles()?.size ?: 0)
        root.deleteRecursively()
    }

    private fun apkBytes(): ByteArray = zipBytes("AndroidManifest.xml", byteArrayOf(3, 0, 8, 0))

    private fun zipBytes(name: String, content: ByteArray): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(content)
            zip.closeEntry()
        }
    }.toByteArray()

    private fun zipBytes(name: String, content: String) = zipBytes(name, content.toByteArray())
}
