package com.matheus.app

import com.matheus.app.secrets.SecretClass
import com.matheus.app.secrets.SecretDiscovery
import com.matheus.app.secrets.SecretScanOptions
import com.matheus.app.webapi.HarImporter
import com.matheus.app.webapi.HttpRequestSpec
import com.matheus.app.webapi.HttpWorkbench
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WebApiIntelligenceTest {
    @Test fun secretScannerReturnsRawValuesForLocalAnalysisResults() {
        val google = "AIza" + "A".repeat(35)
        val stripe = "sk_live_" + "B".repeat(24)
        val file = Files.createTempFile("web-secrets", ".js").toFile()
        file.writeText("""const mapsKey = "$google";
const stripeKey = "$stripe";
const api_key = "local-test-secret-12345";
""")
        val report = SecretDiscovery().analyze(file).getOrThrow()
        assertTrue(report.candidates.any { it.provider == "Google" && it.classification == SecretClass.PUBLIC_CLIENT_KEY_CANDIDATE })
        assertTrue(report.candidates.any { it.provider == "Stripe" && it.classification == SecretClass.PRIVATE_CREDENTIAL_CANDIDATE })
        assertTrue(report.candidates.any { it.provider == "Generic" })
        // Raw candidates and persistent local evidence retain the original values.
        assertTrue(report.evidence.any { it.value.contains(google) })
        assertTrue(report.evidence.any { it.value.contains(stripe) })
        assertTrue(report.evidence.any { it.value.contains("local-test-secret-12345") })
        assertEquals(google, report.candidates.single { it.provider == "Google" }.rawValue)
        assertEquals(stripe, report.candidates.single { it.provider == "Stripe" }.rawValue)
        assertEquals("local-test-secret-12345", report.candidates.single { it.provider == "Generic" }.rawValue)
    }

    @Test fun secretScannerReadsDexAndJavascriptInsideApkZip() {
        val google = "AIza" + "C".repeat(35)
        val token = "ghp_" + "D".repeat(36)
        val archive = Files.createTempFile("web-secrets", ".apk").toFile()
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write("const key=\"$google\"".toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("assets/js/app.js")); zip.write("const token=\"$token\"".toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("res/drawable/icon.png")); zip.write(byteArrayOf(1, 2, 3)); zip.closeEntry()
        }
        val report = SecretDiscovery().analyze(archive).getOrThrow()
        assertEquals(2, report.scannedFiles)
        assertTrue(report.candidates.any { it.source == "classes.dex" })
        assertTrue(report.candidates.any { it.source == "assets/js/app.js" })
    }

    @Test fun secretScannerShowsRawValueAndUnredactedSourceLineLocally() {
        val secret = "local-test-secret-12345"
        val file = Files.createTempFile("web-context", ".js").toFile()
        file.writeText("const api_key = \"$secret\";\n")
        val report = SecretDiscovery().analyze(file).getOrThrow()
        val candidate = report.candidates.single { it.provider == "Generic" }
        assertEquals(secret, candidate.rawValue)
        assertTrue(candidate.contextPreview.contains("api_key"))
        assertTrue(candidate.contextPreview.contains(secret))
    }

    @Test fun secretScannerEnforcesCandidateAndByteLimits() {
        val file = Files.createTempFile("web-limit", ".txt").toFile()
        file.writeText("api_key=abcdefghijklmnop\napi_key=qrstuvwxyzabcdef\n")
        val report = SecretDiscovery(SecretScanOptions(maxCandidates = 1, maxEntryBytes = 1024, maxTotalBytes = 1024)).analyze(file).getOrThrow()
        assertEquals(1, report.candidates.size)
        assertTrue(report.truncated)
    }

    private class FakeConnection(url: URL, private val response: String, private val status: Int = 200) : HttpURLConnection(url) {
        val requestBytes = ByteArrayOutputStream()
        override fun disconnect() { connected = false }
        override fun usingProxy(): Boolean = false
        override fun connect() { connected = true }
        override fun getOutputStream(): OutputStream = requestBytes
        override fun getInputStream(): InputStream = ByteArrayInputStream(response.toByteArray())
        override fun getErrorStream(): InputStream? = if (status >= 400) ByteArrayInputStream(response.toByteArray()) else null
        override fun getResponseCode(): Int = status
        override fun getHeaderFields(): MutableMap<String?, MutableList<String>?> = mutableMapOf(
            "Content-Type" to mutableListOf("application/json"),
            "Set-Cookie" to mutableListOf("sessionid=do-not-show")
        )
        override fun getHeaderField(name: String?): String? = when (name?.lowercase()) {
            "location" -> null
            else -> getHeaderFields().entries.firstOrNull { it.key.equals(name, true) }?.value?.joinToString(", ")
        }
    }

    @Test fun httpWorkbenchRestrictsSchemeAndExactScopeBeforeConnecting() {
        var opened = false
        val workbench = HttpWorkbench(connectionFactory = { opened = true; FakeConnection(it, """{"ok":true}""") })
        assertTrue(workbench.execute(HttpRequestSpec("http://api.example.test/v1", "api.example.test")).isFailure)
        assertTrue(workbench.execute(HttpRequestSpec("https://other.example.test/v1", "api.example.test")).isFailure)
        assertFalse(opened)
    }

    @Test fun httpWorkbenchDisplaysRawCredentialHeadersUrlsAndBodies() {
        var fake: FakeConnection? = null
        val workbench = HttpWorkbench(connectionFactory = {
            FakeConnection(it, """{"ok":true,"access_token":"very-secret-token-value"}""").also { conn -> fake = conn }
        })
        val result = workbench.execute(HttpRequestSpec(
            url = "https://api.example.test/v1?api_key=secret-query",
            allowedHost = "api.example.test",
            method = "POST",
            headersText = "Authorization: Bearer abc.def.ghi\nX-Test: yes",
            body = """{"password":"example-password-123"}"""
        )).getOrThrow()
        assertEquals(200, result.status)
        assertTrue(result.url.contains("api_key=secret-query"))
        assertEquals("Bearer abc.def.ghi", result.requestHeaders["Authorization"])
        assertEquals("sessionid=do-not-show", result.responseHeaders["Set-Cookie"])
        assertTrue(result.responseBody.contains("very-secret-token-value"))
        assertTrue(result.requestBody.contains("example-password-123"))
        assertEquals("""{"password":"example-password-123"}""", fake?.requestBytes?.toString("UTF-8"))
    }

    @Test fun httpWorkbenchRejectsHopByHopAndHostHeaders() {
        val workbench = HttpWorkbench(connectionFactory = { FakeConnection(it, "ok") })
        assertTrue(workbench.execute(HttpRequestSpec("https://api.example.test", "api.example.test", headersText = "Host: other.example.test")).isFailure)
        assertTrue(workbench.execute(HttpRequestSpec("https://api.example.test", "api.example.test", headersText = "Connection: close")).isFailure)
    }

    @Test fun harImporterDisplaysRawCredentialHeadersUrlsAndBodies() {
        val har = """
            {"log":{"entries":[{"time":12.5,
              "request":{"method":"GET","url":"https://api.example.test/user?token=verysecret",
                "headers":[{"name":"Authorization","value":"Bearer secret-token"}]},
              "response":{"status":200,"headers":[{"name":"Set-Cookie","value":"sid=secret-cookie"}],
                "content":{"text":"{\"access_token\":\"body-secret-token\",\"ok\":true}","mimeType":"application/json"}}}]}}
        """.trimIndent()
        val result = HarImporter.parse(har)
        assertEquals(1, result.exchanges.size)
        val exchange = result.exchanges.single()
        assertEquals(200, exchange.status)
        assertTrue(exchange.url.contains("token=verysecret"))
        assertEquals("Bearer secret-token", exchange.requestHeaders["Authorization"])
        assertEquals("sid=secret-cookie", exchange.responseHeaders["Set-Cookie"])
        assertTrue(exchange.responseBody.contains("body-secret-token"))
    }

    @Test fun harImporterDecodesBase64TextButShowsBinaryAsHex() {
        val body = "{\"access_token\":\"decoded-test-secret\"}"
        val encoded = java.util.Base64.getEncoder().encodeToString(body.toByteArray(Charsets.UTF_8))
        val har = "{\"log\":{\"entries\":[{\"request\":{\"method\":\"GET\",\"url\":\"https://api.example.test/data\",\"headers\":[]},\"response\":{\"status\":200,\"headers\":[],\"content\":{\"encoding\":\"base64\",\"text\":\"$encoded\"}}}]}}"
        val exchange = HarImporter.parse(har).exchanges.single()
        assertTrue(exchange.responseBody.contains("decoded-test-secret"))
        assertFalse(exchange.responseBody.contains("Base64 body omitted"))

        val binaryBytes = byteArrayOf(0, 1, 2, 0xff.toByte(), 0x80.toByte())
        val binaryEncoded = java.util.Base64.getEncoder().encodeToString(binaryBytes)
        val binaryHar = "{\"log\":{\"entries\":[{\"request\":{\"method\":\"GET\",\"url\":\"https://api.example.test/bin\",\"headers\":[]},\"response\":{\"status\":200,\"headers\":[],\"content\":{\"encoding\":\"base64\",\"text\":\"$binaryEncoded\"}}}]}}"
        val binaryResult = HarImporter.parse(binaryHar).exchanges.single().responseBody
        assertTrue(binaryResult.contains("hex preview"))
        assertTrue(binaryResult.contains("00 01 02 ff 80"))
    }

    @Test fun harImporterRejectsInvalidHarAndExcessiveEntryCounts() {
        assertTrue(runCatching { HarImporter.parse("{bad") }.isFailure)
        val many = (0..1000).joinToString(",") { """{"request":{},"response":{}}""" }
        assertTrue(runCatching { HarImporter.parse("""{"log":{"entries":[$many]}}""") }.isFailure)
    }
}
