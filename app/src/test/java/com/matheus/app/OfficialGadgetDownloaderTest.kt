package com.matheus.app

import com.matheus.app.frida.OfficialGadgetDownloader
import org.junit.Assert.assertEquals
import org.junit.Test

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
}
