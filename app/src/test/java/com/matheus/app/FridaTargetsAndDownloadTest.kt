package com.matheus.app

import com.matheus.app.frida.FridaTargets
import com.matheus.app.frida.OfficialGadgetDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FridaTargetsAndDownloadTest {
    private fun app(
        label: String, pkg: String, system: Boolean = false,
        debuggable: Boolean = false, gadget: Boolean = false, running: Boolean = false
    ) = FridaTargets.AppEntry(label, pkg, "1.0", 1L, "arm64-v8a", debuggable, system, running, gadget)

    @Test fun filterSearchesLabelAndPackageAndSortsGadgetFirst() {
        val apps = listOf(
            app("Zeta", "com.zeta"),
            app("Alpha", "com.alpha", gadget = true),
            app("System UI", "com.android.systemui", system = true)
        )
        assertEquals(listOf("com.alpha"), FridaTargets.filter(apps, "alpha").map { it.packageName })
        assertEquals("com.alpha", FridaTargets.filter(apps, "").first().packageName)
        assertEquals(
            listOf("com.android.systemui"),
            FridaTargets.filter(apps, "", FridaTargets.Filter.SYSTEM).map { it.packageName }
        )
        assertFalse(FridaTargets.filter(apps, "", FridaTargets.Filter.USER).any { it.systemApp })
    }

    @Test fun injectionPathIsHonestWithoutRoot() {
        assertEquals("unavailable-no-root", FridaTargets.injectionPath(app("A", "a"), false, false))
        assertEquals("debuggable-no-root", FridaTargets.injectionPath(app("A", "a", debuggable = true), false, false))
        assertEquals("gadget-listen", FridaTargets.injectionPath(app("A", "a", gadget = true), false, false))
        assertEquals("root-spawn", FridaTargets.injectionPath(app("A", "a"), true, true))
        assertEquals("root-attach", FridaTargets.injectionPath(app("A", "a", running = true), true, true))
        assertEquals("root-server-not-verified", FridaTargets.injectionPath(app("A", "a"), true, false))
        assertTrue(FridaTargets.injectionPathLabel("unavailable-no-root").contains("Root"))
    }

    @Test fun pinnedGadgetCarriesExtractedSha256ForEveryAbi() {
        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")) {
            val asset = OfficialGadgetDownloader.pinnedAsset(abi)
            assertEquals(OfficialGadgetDownloader.PINNED_GADGET_SHA256[abi], asset.extractedSha256)
            assertTrue(asset.extractedSha256!!.matches(Regex("[0-9a-f]{64}")))
            assertTrue(OfficialGadgetDownloader.isOfficialHttpsUrl(asset.url))
        }
    }

    @Test fun pinnedServerAssetsUseOfficialNamesAndSizes() {
        val arm64 = OfficialGadgetDownloader.pinnedServerAsset("arm64-v8a")
        assertEquals("frida-server-17.32.1-android-arm64.xz", arm64.name)
        assertEquals(25_046_768L, arm64.size)
        assertEquals(OfficialGadgetDownloader.Kind.SERVER, arm64.kind)
        assertEquals(
            "frida-server-17.32.1-android-arm.xz",
            OfficialGadgetDownloader.serverAssetName("17.32.1", "armeabi-v7a")
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun serverAssetRejectsUnsupportedAbi() {
        OfficialGadgetDownloader.pinnedServerAsset("mips64")
    }
}
