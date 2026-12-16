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
              {"name":"frida-gadget-17.32.1-android-arm64.so.xz","browser_download_url":"https://github.com/frida/frida/releases/download/17.32.1/frida-gadget-17.32.1-android-arm64.so.xz","digest":"sha256:327033d01013bf362609c8a0b23b7dbf08b65517968fdf2693919dc2a9d1499f","size":1234}
            ]}
        """.trimIndent()
        val asset = OfficialGadgetDownloader.selectAsset(json, "arm64-v8a")
        assertEquals("17.32.1", asset.version)
        assertEquals("arm64-v8a", asset.abi)
        assertEquals(64, asset.archiveSha256.length)
    }

    @Test fun gadgetVersionIsPinnedToBundledJavaBridgeCompatibleRelease() {
        assertEquals("16.7.19", OfficialGadgetDownloader.SUPPORTED_GADGET_VERSION)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedAbiBeforeNetworkUse() {
        OfficialGadgetDownloader.selectAsset("{\"tag_name\":\"17.32.1\",\"assets\":[]}", "mips")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAssetWithoutPublishedDigest() {
        val json = """
            {"tag_name":"17.32.1","assets":[
              {"name":"frida-gadget-17.32.1-android-x86.so.xz","browser_download_url":"https://example.invalid/gadget","size":1234}
            ]}
        """.trimIndent()
        OfficialGadgetDownloader.selectAsset(json, "x86")
    }

    @Test fun validatesLittleEndianAarch64ElfHeader() {
        val bytes = ByteArray(32)
        bytes[0] = 0x7f; bytes[1] = 'E'.code.toByte(); bytes[2] = 'L'.code.toByte(); bytes[3] = 'F'.code.toByte()
        bytes[4] = 2; bytes[5] = 1; bytes[16] = 3; bytes[18] = 183.toByte()
        val header = OfficialGadgetDownloader.validateElf(Files.createTempFile("gadget", ".so").toFile().also { it.writeBytes(bytes) }, "arm64-v8a")
        assertEquals(2, header.elfClass)
        assertEquals(183, header.machine)
        assertTrue(header.littleEndian)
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
        bytes[0] = 0x7f; bytes[1] = 'E'.code.toByte(); bytes[2] = 'L'.code.toByte(); bytes[3] = 'F'.code.toByte()
        bytes[4] = 2; bytes[5] = 1; bytes[16] = 3; bytes[18] = 3
        OfficialGadgetDownloader.validateElf(Files.createTempFile("gadget", ".so").toFile().also { it.writeBytes(bytes) }, "x86_64")
    }
}
