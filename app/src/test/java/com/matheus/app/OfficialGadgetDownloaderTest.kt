package com.matheus.app

import com.matheus.app.frida.OfficialGadgetDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class OfficialGadgetDownloaderTest {
    @Test fun selectsOfficialAssetForProcessAbiAndDigest() {
        val json = """
            {"tag_name":"17.32.1","assets":[
              {"name":"frida-gadget-17.32.1-android-arm64.so.xz","browser_download_url":"https://github.com/frida/frida/releases/download/17.32.1/frida-gadget-17.32.1-android-arm64.so.xz","digest":"sha256:327033d01013bf362609c8a0b23b7dbf08b65517968fdf2693919dc2a9d1499f","size":10157296}
            ]}
        """.trimIndent()
        val asset = OfficialGadgetDownloader.selectAsset(json, "arm64-v8a")
        assertEquals("17.32.1", asset.version)
        assertEquals("arm64-v8a", asset.abi)
        assertEquals(64, asset.archiveSha256?.length)
    }

    @Test fun pinnedAssetUsesOfficialDirectUrlAndExactArm64SizeWithoutMetadataApi() {
        val asset = com.matheus.app.frida.OfficialGadgetDownloader.pinnedAsset("arm64-v8a")
        assertEquals("17.32.1", asset.version)
        assertEquals("frida-gadget-17.32.1-android-arm64.so.xz", asset.name)
        assertEquals("https://github.com/frida/frida/releases/download/17.32.1/${asset.name}", asset.url)
        assertEquals(10_157_296L, asset.size)
        assertEquals(null, asset.archiveSha256)
    }

    @Test fun gadgetVersionIsPinnedToCurrentFridaRelease() {
        assertEquals("17.32.1", OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedAbiBeforeNetworkUse() {
        OfficialGadgetDownloader.selectAsset("{\"tag_name\":\"17.32.1\",\"assets\":[]}", "mips")
    }

    @Test fun acceptsOfficialAssetWhenGitHubDoesNotPublishDigest() {
        val json = """
            {"tag_name":"17.32.1","assets":[
              {"name":"frida-gadget-17.32.1-android-arm64.so.xz","browser_download_url":"https://github.com/frida/frida/releases/download/17.32.1/frida-gadget-17.32.1-android-arm64.so.xz","digest":null,"size":10157296}
            ]}
        """.trimIndent()
        val asset = OfficialGadgetDownloader.selectAsset(json, "arm64-v8a")
        assertEquals("17.32.1", asset.version)
        assertEquals(null, asset.archiveSha256)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedPublishedDigest() {
        val json = """
            {"tag_name":"17.32.1","assets":[
              {"name":"frida-gadget-17.32.1-android-arm64.so.xz","browser_download_url":"https://github.com/frida/frida/releases/download/17.32.1/frida-gadget-17.32.1-android-arm64.so.xz","digest":"sha256:not-a-valid-digest","size":10157296}
            ]}
        """.trimIndent()
        OfficialGadgetDownloader.selectAsset(json, "arm64-v8a")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnexpectedAssetSize() {
        val json = """
            {"tag_name":"17.32.1","assets":[
              {"name":"frida-gadget-17.32.1-android-arm64.so.xz","browser_download_url":"https://github.com/frida/frida/releases/download/17.32.1/frida-gadget-17.32.1-android-arm64.so.xz","digest":null,"size":10157297}
            ]}
        """.trimIndent()
        OfficialGadgetDownloader.selectAsset(json, "arm64-v8a")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnexpectedReleaseVersion() {
        OfficialGadgetDownloader.selectAsset("{\"tag_name\":\"16.7.19\",\"assets\":[]}", "arm64-v8a")
    }

    @Test fun validatesLittleEndianAarch64ElfHeader() {
        val bytes = ByteArray(32)
        bytes[0] = 0x7f
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 2
        bytes[5] = 1
        bytes[16] = 3
        bytes[18] = 183.toByte()
        val file = Files.createTempFile("gadget", ".so").toFile()
        try {
            file.writeBytes(bytes)
            val header = OfficialGadgetDownloader.validateElf(file, "arm64-v8a")
            assertEquals(2, header.elfClass)
            assertEquals(183, header.machine)
            assertTrue(header.littleEndian)
        } finally {
            file.delete()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTruncatedElfHeader() {
        val file = Files.createTempFile("gadget-short", ".so").toFile()
        try {
            file.writeBytes(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
            OfficialGadgetDownloader.validateElf(file, "arm64-v8a")
        } finally {
            file.delete()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsElfWithWrongMachineForAbi() {
        val bytes = ByteArray(32)
        bytes[0] = 0x7f
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 2
        bytes[5] = 1
        bytes[16] = 3
        bytes[18] = 3
        val file = Files.createTempFile("gadget-wrong-abi", ".so").toFile()
        try {
            file.writeBytes(bytes)
            OfficialGadgetDownloader.validateElf(file, "x86_64")
        } finally {
            file.delete()
        }
    }

    @Test fun maxLoadAlignmentReadsPtLoadAlignment() {
        // Minimal ELF64 header + one PT_LOAD program header with p_align=16384.
        val bytes = ByteArray(64 + 56)
        bytes[0] = 0x7f; bytes[1] = 'E'.code.toByte(); bytes[2] = 'L'.code.toByte(); bytes[3] = 'F'.code.toByte()
        bytes[4] = 2; bytes[5] = 1
        bytes[16] = 3; bytes[18] = 183.toByte()
        fun put64(offset: Int, value: Long) { for (i in 0..7) bytes[offset + i] = (value shr (8 * i)).toByte() }
        fun put16(offset: Int, value: Int) { bytes[offset] = value.toByte(); bytes[offset + 1] = (value shr 8).toByte() }
        put64(32, 64)          // e_phoff
        put16(54, 56)          // e_phentsize
        put16(56, 1)           // e_phnum
        bytes[64] = 1          // p_type = PT_LOAD
        put64(64 + 48, 16384)  // p_align
        val file = Files.createTempFile("gadget-align", ".so").toFile()
        try {
            file.writeBytes(bytes)
            assertEquals(16384L, OfficialGadgetDownloader.maxLoadAlignment(file))
        } finally {
            file.delete()
        }
    }
}
