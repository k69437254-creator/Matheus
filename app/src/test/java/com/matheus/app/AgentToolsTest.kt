package com.matheus.app

import com.matheus.app.apk.ApkEditor
import com.matheus.app.apk.FunctionExplainer
import com.matheus.app.crypto.DecodeToolkit
import com.matheus.app.crypto.FileDecryptor
import com.matheus.app.webapi.WebsiteInspector
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.jar.JarFile
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class AgentToolsTest {

    private fun fakeApk(): File {
        val apk = Files.createTempFile("fake", ".apk").toFile()
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(byteArrayOf(0x03, 0x00, 0x08, 0x00) + ByteArray(64))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write("dex\n035\u0000".toByteArray(Charsets.UTF_8) + ByteArray(128))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("assets/config.json"))
            zip.write("""{"api":"https://old.example.com/v1","name":"demo"}""".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("res/values/strings.xml"))
            zip.write("<resources><string name=\"app\">OldName</string></resources>".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("lib/arm64-v8a/libdemo.so"))
            zip.write(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()) + ByteArray(8192))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("resources.arsc"))
            zip.write(ByteArray(1024) { 7 })
            zip.closeEntry()
        }
        return apk
    }

    @Test fun apkEditBuildSignAndVerify() {
        val dir = Files.createTempDirectory("apk-editor-test").toFile()
        val input = fakeApk()
        val keystore = File(dir, "matheus.p12")
        val password = "test-password".toCharArray()
        val key = ApkEditor.ensureSigningKey(keystore, password).getOrThrow()
        assertTrue(keystore.isFile && keystore.length() > 0)
        // Same key is loaded again (persisted), not regenerated.
        val reloaded = ApkEditor.ensureSigningKey(keystore, password).getOrThrow()
        assertEquals(key.sha256Fingerprint, reloaded.sha256Fingerprint)
        assertTrue(ApkEditor.loadSigningKey(keystore, "wrong".toCharArray()).isFailure)

        val output = File(dir, "edited.apk")
        val report = ApkEditor.applyEdits(
            input, output,
            listOf(
                ApkEditor.ApkEdit.ReplaceText("assets/config.json", "old.example.com", "new.example.com"),
                ApkEditor.ApkEdit.ReplaceTextAll("OldName", "NewName"),
                ApkEditor.ApkEdit.Add("assets/added.txt", "added by agent".toByteArray(Charsets.UTF_8)),
                ApkEditor.ApkEdit.Replace("classes.dex", "dex\n035\u0000patched".toByteArray(Charsets.UTF_8) + ByteArray(64)),
                ApkEditor.ApkEdit.Delete("resources.arsc")
            ),
            signingKey = key
        ).getOrThrow()
        assertTrue(report.signed)
        assertEquals(5, report.applied.size)
        assertTrue(report.outputSha256.length == 64)

        ZipFile(output).use { zip ->
            val config = zip.getInputStream(zip.getEntry("assets/config.json")).readBytes().toString(Charsets.UTF_8)
            assertTrue(config.contains("new.example.com"))
            val strings = zip.getInputStream(zip.getEntry("res/values/strings.xml")).readBytes().toString(Charsets.UTF_8)
            assertTrue(strings.contains("NewName"))
            assertNotNull(zip.getEntry("assets/added.txt"))
            assertNull(zip.getEntry("resources.arsc"))
            assertNotNull(zip.getEntry("META-INF/MANIFEST.MF"))
            assertNotNull(zip.getEntry("META-INF/CERT.SF"))
            assertNotNull(zip.getEntry("META-INF/CERT.RSA"))
        }
        val verify = ApkEditor.verifyV1(output)
        assertTrue("verify errors: ${verify.errors}", verify.valid)
        assertTrue(verify.entriesChecked >= 5)
        assertNotNull(verify.signerSubject)

        // JAR verification by the JDK itself must accept the signature.
        JarFile(output, true).use { jar ->
            val entries = jar.entries().asSequence().filterNot { it.isDirectory }.toList()
            var signedEntries = 0
            for (entry in entries) {
                jar.getInputStream(entry).use { it.readBytes() }
                if (entry.certificates?.isNotEmpty() == true) signedEntries++
            }
            assertTrue("JDK JarFile saw no signed entries", signedEntries >= 5)
        }

        // Tampering after signing must be detected.
        val tampered = File(dir, "tampered.apk")
        ApkEditor.replaceText(output, tampered, "assets/config.json", "new.example.com", "evil.example.com").getOrThrow()
        assertFalse(ApkEditor.verifyV1(tampered).valid)

        // Unpack + export round trip.
        val unpackDir = File(dir, "unpacked")
        val unpacked = ApkEditor.unpack(output, unpackDir).getOrThrow()
        assertTrue(unpacked.entries >= 8)
        assertTrue(File(unpackDir, "assets/added.txt").isFile)
        val exported = File(dir, "exported.apk")
        assertEquals(output.length(), ApkEditor.exportApk(output, exported).getOrThrow())

        // Clear failures, no fake success.
        assertTrue(
            ApkEditor.applyEdits(input, File(dir, "x.apk"),
                listOf(ApkEditor.ApkEdit.Delete("nope.txt"))).isFailure
        )
        assertTrue(
            ApkEditor.applyEdits(input, File(dir, "y.apk"),
                listOf(ApkEditor.ApkEdit.Add("assets/config.json", byteArrayOf(1)))).isFailure
        )
        assertTrue(
            ApkEditor.applyEdits(input, File(dir, "z.apk"),
                listOf(ApkEditor.ApkEdit.Add("../escape.txt", byteArrayOf(1)))).isFailure
        )
    }

    @Test fun websiteInspectorSourceMapsSecretsAndCache() {
        val secret = "sk_live_" + "C".repeat(24)
        val html = """
            <html><body>
            <form action="/api/login"></form>
            <a href="/api/v2/profile">profile</a>
            <script src="/static/app.js"></script>
            <script>fetch("/graphql"); const k = "$secret";</script>
            </body></html>
        """.trimIndent()
        val js = """
            axios.get("https://api.example.com/v3/items");
            const ws = new WebSocket("wss://socket.example.com/live");
            //# sourceMappingURL=app.js.map
        """.trimIndent()
        val map = """{"version":3,"sources":["src/api.ts"],"sourcesContent":["fetch('/api/v9/hidden'); const t='ghp_${"D".repeat(36)}';"]}"""
        var fetches = 0
        val fetcher = WebsiteInspector.Fetcher { url, _ ->
            fetches++
            when {
                url.endsWith("/static/app.js") -> WebsiteInspector.FetchResponse(200, emptyMap(), js, url)
                url.endsWith("/static/app.js.map") -> WebsiteInspector.FetchResponse(200, emptyMap(), map, url)
                url.endsWith("/robots.txt") -> WebsiteInspector.FetchResponse(404, emptyMap(), "", url)
                url.endsWith("/sitemap.xml") -> WebsiteInspector.FetchResponse(404, emptyMap(), "", url)
                else -> WebsiteInspector.FetchResponse(200, mapOf("Content-Type" to "text/html"), html, "https://example.com/")
            }
        }
        WebsiteInspector.clearCache()
        val report = WebsiteInspector.inspectCached("example.com", fetcher = fetcher).getOrThrow()
        val urls = report.endpoints.map { it.url }
        assertTrue(urls.contains("https://example.com/api/login"))
        assertTrue(urls.contains("https://example.com/api/v2/profile"))
        assertTrue(urls.contains("https://example.com/api/v9/hidden"))
        assertTrue(report.sourceMapUrls.any { it.endsWith("app.js.map") })
        assertEquals(listOf("src/api.ts"), report.sourceFiles)
        // Secrets with full values, from page and source map.
        assertTrue(report.secrets.any { it.rawValue == secret })
        assertTrue(report.secrets.any { it.rawValue.startsWith("ghp_") })
        assertTrue(report.evidence.any { it.value == secret })
        val rendered = report.render()
        assertTrue(rendered.contains(secret))
        assertTrue(rendered.contains("SourceMap:src/api.ts"))
        assertTrue(report.endpointsBySource().keys.any { it.startsWith("SourceMap") })

        val fetchesAfterFirst = fetches
        WebsiteInspector.inspectCached("example.com", fetcher = fetcher).getOrThrow()
        assertEquals("cache should avoid refetch", fetchesAfterFirst, fetches)
        WebsiteInspector.clearCache()
    }

    @Test fun fileDecryptorDetectsDecodesAndDecrypts() {
        val dir = Files.createTempDirectory("decryptor-test").toFile()
        val encoded = DecodeToolkit.encodeBase64("https://hidden.example.com/api/v7/data").getOrThrow()
        val apk = File(dir, "sample.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("lib/arm64-v8a/libjiagu.so"))
            zip.write(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()) + ByteArray(256))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write("dex\n035\u0000 payload=$encoded key=sk_live_${"E".repeat(24)}".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        val report = FileDecryptor.analyzeFile(apk).getOrThrow()
        assertEquals(FileDecryptor.FileKind.APK_OR_ZIP, report.kind)
        assertTrue(report.protections.any { it.name.contains("360") })
        assertTrue(report.decodedStrings.any { it.decoded.contains("hidden.example.com") })
        assertTrue(report.secrets.any { it.rawValue.startsWith("sk_live_") })
        assertTrue(report.render().contains("sk_live_"))
        assertTrue(report.honestLimits.isNotEmpty())

        assertEquals(FileDecryptor.FileKind.DEX, FileDecryptor.detectKind("dex\n035\u0000".toByteArray()))
        assertTrue(FileDecryptor.entropy(ByteArray(1024) { (it % 256).toByte() }) > 7.9)
        assertTrue(FileDecryptor.extractStrings("hello\u0000world-test".toByteArray()).contains("world-test"))

        // AES-GCM round trip through decryptBytes, wrong key fails clearly.
        val key = "0123456789abcdef"
        val iv = "abcdef012345"
        val cipherText = DecodeToolkit.aesEncrypt("agent payload", key, iv, "GCM").getOrThrow()
        val cipherBytes = java.util.Base64.getDecoder().decode(cipherText)
        val plain = FileDecryptor.decryptBytes(cipherBytes, "AES-GCM", key, iv).getOrThrow()
        assertEquals("agent payload", plain.plainText)
        assertTrue(FileDecryptor.decryptBytes(cipherBytes, "AES-GCM", "fedcba9876543210", iv).isFailure)
        assertTrue(FileDecryptor.decryptBytes(cipherBytes, "AES-GCM", "short", iv).isFailure)
        assertTrue(FileDecryptor.decryptBytes(cipherBytes, "ROT99", key, iv).isFailure)

        // XOR + single-byte brute force.
        val xored = FileDecryptor.decryptBytes(
            "the quick brown fox jumps over the lazy dog".toByteArray(), "XOR", "K"
        ).getOrThrow().plainBytes
        val candidates = FileDecryptor.xorSingleByteBrute(xored)
        assertEquals('K'.code, candidates.first().keyByte)
        assertTrue(candidates.first().preview.contains("quick brown fox"))
    }

    @Test fun functionExplainerExplainsInArabic() {
        val explanation = FunctionExplainer.explainFunction(
            "Lcom/example/AuthManager;->verifyToken(Ljava/lang/String;)Z",
            calls = listOf(
                "Ljavax/crypto/Cipher;->doFinal([B)[B",
                "Lcom/example/ApiClient;->requestToken()Ljava/lang/String;"
            ),
            strings = listOf("Authorization"),
            instructionCount = 64
        )
        assertTrue(explanation.summaryAr.contains("تتحقق"))
        assertTrue(explanation.purposeAr.isNotBlank())
        assertTrue(explanation.inputsAr.single().contains("نص"))
        assertTrue(explanation.outputAr.contains("منطقية"))
        assertTrue(explanation.notesAr.any { it.contains("تشفير") || it.contains("اعتماد") })
        assertTrue(explanation.render().contains("ماذا تفعل غالباً"))

        val getter = FunctionExplainer.explainFunction("Lcom/example/User;->getName()Ljava/lang/String;")
        assertTrue(getter.summaryAr.contains("تجلب"))
        val constructor = FunctionExplainer.explainFunction("Lcom/example/User;-><init>(Ljava/lang/String;)V")
        assertTrue(constructor.summaryAr.contains("منشئ"))

        val dexClass = com.matheus.app.apk.DexExplorer.DexClass(
            descriptor = "Lcom/example/LoginActivity;",
            packageName = "com.example",
            superclass = "Landroidx/appcompat/app/AppCompatActivity;",
            interfaces = emptyList(),
            accessFlags = 0,
            fields = emptyList(),
            methods = listOf(
                com.matheus.app.apk.DexExplorer.DexMethod(
                    "onCreate", "Lcom/example/LoginActivity;->onCreate(Landroid/os/Bundle;)V",
                    0, 40, emptyList(), emptyList(), emptyList(), emptyList()
                )
            ),
            dependencies = emptyList()
        )
        val classExplanation = FunctionExplainer.explainClass(dexClass)
        assertTrue(classExplanation.summaryAr.contains("شاشة"))
        assertEquals(1, FunctionExplainer.explainClassMethods(dexClass).size)
    }
}
