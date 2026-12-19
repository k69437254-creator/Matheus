package com.matheus.app

import com.matheus.app.apk.AdvancedApkInspector
import com.matheus.app.apk.ApkSignatureInspector
import com.matheus.app.core.AnalysisSession
import com.matheus.app.core.ToolPipeline
import com.matheus.app.crypto.DecodeToolkit
import com.matheus.app.webapi.WebsiteInspector
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ToolsIntelligenceTest {

    @Test fun decodeToolkitRoundTripsAndChains() {
        assertEquals("hello", DecodeToolkit.decodeBase64("aGVsbG8=").getOrThrow())
        assertEquals("aGVsbG8=", DecodeToolkit.encodeBase64("hello").getOrThrow())
        assertEquals("hello", DecodeToolkit.decodeHex("68656c6c6f").getOrThrow())
        assertEquals("68656c6c6f", DecodeToolkit.encodeHex("hello").getOrThrow())
        assertEquals("a b&c", DecodeToolkit.decodeUrl("a%20b%26c").getOrThrow())
        assertEquals("uryyb", DecodeToolkit.rot13("hello").getOrThrow())
        assertEquals("hello", DecodeToolkit.caesar("khoor", -3).getOrThrow())
        val xored = DecodeToolkit.xorWithKey("hello", "key").getOrThrow()
        assertEquals("hello", DecodeToolkit.xorHexWithKey(xored, "key").getOrThrow())
        assertTrue(DecodeToolkit.decodeBase64("!!!not-base64!!!").isFailure)
        assertTrue(DecodeToolkit.decodeHex("xyz").isFailure)
        assertTrue(DecodeToolkit.decodeBase64("").isFailure)

        // Nested: Base64(Hex("https://api.example.com/v1"))
        val inner = DecodeToolkit.encodeHex("https://api.example.com/v1").getOrThrow()
        val outer = DecodeToolkit.encodeBase64(inner).getOrThrow()
        val chain = DecodeToolkit.decodeChain(outer).getOrThrow()
        assertEquals("https://api.example.com/v1", chain.finalText)
        assertEquals(2, chain.steps.size)
    }

    @Test fun hashesAndJwtAndAes() {
        assertEquals(
            "5d41402abc4b2a76b9719d911017c592",
            DecodeToolkit.hash("hello", "MD5").getOrThrow()
        )
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            DecodeToolkit.hash("hello", "SHA-256").getOrThrow()
        )
        assertTrue(DecodeToolkit.hash("hello", "SHA-999").isFailure)

        fun b64url(text: String) = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(text.toByteArray(Charsets.UTF_8))
        val jwt = b64url("""{"alg":"HS256","typ":"JWT"}""") + "." +
            b64url("""{"sub":"42","exp":1893456000}""") + "." + b64url("signature-bytes")
        val parts = DecodeToolkit.decodeJwt(jwt).getOrThrow()
        assertEquals("HS256", parts.algorithm)
        assertEquals(1893456000L, parts.expiresAtEpochSeconds)
        assertTrue(parts.payloadJson.contains("\"sub\":\"42\""))
        assertTrue(DecodeToolkit.decodeJwt("only.two").isFailure)
        assertEquals(DecodeToolkit.Encoding.JWT, DecodeToolkit.detect(jwt))

        val key = "0123456789abcdef"
        val iv = "abcdef0123456789"
        val encrypted = DecodeToolkit.aesEncrypt("secret payload", key, iv, "GCM").getOrThrow()
        assertEquals("secret payload", DecodeToolkit.aesDecrypt(encrypted, key, iv, "GCM").getOrThrow())
        assertTrue(DecodeToolkit.aesDecrypt(encrypted, "fedcba9876543210", iv, "GCM").isFailure)
        val cbc = DecodeToolkit.aesEncrypt("cbc payload!!", key, iv, "CBC").getOrThrow()
        assertEquals("cbc payload!!", DecodeToolkit.aesDecrypt(cbc, key, iv, "CBC").getOrThrow())
        assertTrue(DecodeToolkit.aesDecrypt(cbc, "short", iv, "CBC").isFailure)
    }

    @Test fun websiteInspectorExtractsEndpointsAndHeaders() {
        val html = """
            <html><head><script src="/static/app.js"></script></head><body>
            <script>
              fetch("/api/v1/users");
              axios.get("https://api.example.com/v2/items");
              const ws = new WebSocket("wss://socket.example.com/live");
              fetch("/graphql", {method: "POST"});
            </script></body></html>
        """.trimIndent()
        val js = """const u = "https://cdn.example.com/data.json"; $.ajax({url: "/api/v1/orders"});"""
        val fetcher = WebsiteInspector.Fetcher { url, _ ->
            when {
                url.endsWith("/static/app.js") -> WebsiteInspector.FetchResponse(200, emptyMap(), js, url)
                url.endsWith("/robots.txt") -> WebsiteInspector.FetchResponse(
                    200, emptyMap(), "User-agent: *\nSitemap: https://example.com/sitemap.xml\n", url
                )
                url.endsWith("/sitemap.xml") -> WebsiteInspector.FetchResponse(
                    200, emptyMap(),
                    "<urlset><url><loc>https://example.com/about</loc></url></urlset>", url
                )
                else -> WebsiteInspector.FetchResponse(
                    200,
                    mapOf("Strict-Transport-Security" to "max-age=31536000", "Content-Type" to "text/html"),
                    html, "https://example.com/"
                )
            }
        }
        val report = WebsiteInspector.inspect("example.com", fetcher = fetcher).getOrThrow()
        val urls = report.endpoints.map { it.url }
        assertTrue(urls.contains("https://example.com/api/v1/users"))
        assertTrue(urls.contains("https://api.example.com/v2/items"))
        assertTrue(urls.contains("wss://socket.example.com/live"))
        assertTrue(urls.contains("https://example.com/graphql"))
        assertTrue(urls.contains("https://example.com/api/v1/orders"))
        assertEquals(
            WebsiteInspector.EndpointKind.GRAPHQL,
            report.endpoints.first { it.url.endsWith("/graphql") }.kind
        )
        assertTrue(report.securityHeaders.first { it.name == "Strict-Transport-Security" }.present)
        assertFalse(report.securityHeaders.first { it.name == "Content-Security-Policy" }.present)
        assertTrue(report.findings.any { it.ruleId.contains("CONTENT_SECURITY_POLICY") })
        assertEquals(listOf("https://example.com/about"), report.sitemapUrls)
        assertTrue(report.evidence.isNotEmpty())
        assertTrue(report.evidence.all { it.source.isNotBlank() })

        val probe = WebsiteInspector.probe("https://example.com/api/v1/users", fetcher = fetcher)
        assertEquals(200, probe.status)
        assertNull(probe.error)
        val badProbe = WebsiteInspector.probe("ftp://example.com", fetcher = fetcher)
        assertNotNull(badProbe.error)
    }

    @Test fun pipelineConnectsTextToEndpointsSecretsAndDecoding() {
        val encodedUrl = DecodeToolkit.encodeBase64("https://hidden.example.com/api/v9/data").getOrThrow()
        val text = """
            const base = "https://api.example.com/v1";
            const key = "sk_live_${"B".repeat(24)}";
            const payload = "$encodedUrl";
        """.trimIndent()
        val result = ToolPipeline.fromText("classes.dex", text)
        assertTrue(result.endpoints.any { it.value == "https://api.example.com/v1" })
        assertTrue(result.endpoints.any { it.value == "https://hidden.example.com/api/v9/data" })
        assertTrue(result.secrets.isNotEmpty())
        assertTrue(result.decoded.any { it.chain.finalText.contains("hidden.example.com") })
        assertTrue(result.evidence.isNotEmpty())
        assertTrue(result.evidence.all { it.source.isNotBlank() })

        val session = result.mergeInto(
            AnalysisSession(sourceName = "test.apk", startedAt = 1L)
        )
        val json = ToolPipeline.exportJson(session)
        assertTrue(json.contains("\"evidence\""))
        assertTrue(json.contains("api.example.com"))
        assertTrue(json.startsWith("{") && json.endsWith("}"))
    }

    @Test fun apkInspectorSurvivesCorruptAndReportsSignatureState() {
        val corrupt = Files.createTempFile("corrupt", ".apk").toFile()
        corrupt.writeBytes(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 1, 2, 3))
        assertTrue(AdvancedApkInspector().analyze(corrupt).isFailure)
        assertFalse(ApkSignatureInspector.hasSigningBlock(corrupt))

        val apk = Files.createTempFile("unsigned", ".apk").toFile()
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write("dex\n035\u0000".toByteArray(Charsets.UTF_8) + ByteArray(64))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("lib/arm64-v8a/libdemo.so"))
            zip.write(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0) + ByteArray(56))
            zip.closeEntry()
        }
        val inventory = AdvancedApkInspector().analyze(apk).getOrThrow()
        assertEquals(listOf("classes.dex"), inventory.dexEntries)
        assertEquals(1, inventory.nativeLibraries.size)
        assertTrue(inventory.nativeLibraries[0].validElf)
        assertNotNull(inventory.signature)
        assertFalse(inventory.signature!!.hasV1Signature)
        assertTrue(inventory.findings.any { it.ruleId == "APK_UNSIGNED" })
        assertTrue(inventory.warnings.isNotEmpty())
    }
}
