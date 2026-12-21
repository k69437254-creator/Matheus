package com.matheus.app

import com.matheus.app.security.AppTranslator
import com.matheus.app.security.SecurityTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class SecurityToolsTest {

    @Test fun catalogHasTenUniqueAuthorizedTools() {
        val catalog = SecurityTools.catalog()
        assertEquals(10, catalog.size)
        assertEquals(10, catalog.map { it.id }.toSet().size)
        catalog.forEach { tool ->
            assertTrue(tool.titleAr.isNotBlank())
            assertTrue(tool.descriptionAr.isNotBlank())
            assertTrue(tool.limitsAr.isNotBlank())
        }
        assertTrue(catalog.any { it.requiresAuthorization })
    }

    @Test fun manifestAnalysisFlagsDangerousPermissionsAndExportedComponents() {
        val manifest = """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.app">
              <uses-permission android:name="android.permission.READ_SMS"/>
              <uses-permission android:name="android.permission.INTERNET"/>
              <application>
                <activity android:name=".MainActivity" android:exported="true">
                  <intent-filter><action android:name="android.intent.action.MAIN"/></intent-filter>
                </activity>
                <service android:name=".SyncService">
                  <intent-filter><action android:name="com.example.SYNC"/></intent-filter>
                </service>
                <receiver android:name=".BootReceiver" android:exported="false"/>
                <provider android:name=".DataProvider" android:exported="true"
                    android:permission="com.example.permission.DATA"/>
              </application>
            </manifest>
        """.trimIndent()
        val result = SecurityTools.analyzeManifest(manifestText = manifest)
        val rendered = result.render()
        assertTrue(rendered.contains("READ_SMS"))
        assertTrue(rendered.contains("MainActivity"))
        assertTrue(rendered.contains("SyncService")) // exported inferred from intent-filter
        assertFalse(result.findings.any { it.contains("BootReceiver") })
        assertFalse(result.findings.any { it.contains("DataProvider") && it.contains("بلا إذن") })
        assertEquals("manifest-permissions", result.toolId)
    }

    @Test fun fingerprintsAreRealAndWarnAboutMd5() {
        val result = SecurityTools.fingerprintText("hello")
        assertTrue(result.evidence.any {
            it.contains("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824")
        })
        assertTrue(result.evidence.any { it.contains("5d41402abc4b2a76b9719d911017c592") })
        assertTrue(result.findings.any { it.contains("MD5") && it.contains("توافق") })
        val bytes = SecurityTools.fingerprintBytes("hello".toByteArray(Charsets.UTF_8))
        assertEquals(result.evidence, bytes.evidence)
    }

    @Test fun jwtDecodeReportsExpiryWithoutClaimingVerification() {
        fun b64url(text: String) = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(text.toByteArray(Charsets.UTF_8))
        val jwt = b64url("""{"alg":"HS256","typ":"JWT"}""") + "." +
            b64url("""{"sub":"42","exp":1000000000,"password":"hunter2secret"}""") + "." +
            b64url("signature-bytes")
        val result = SecurityTools.analyzeJwt(jwt, nowEpochSeconds = 1_700_000_000)
        assertTrue(result.findings.any { it.contains("منتهٍ") })
        assertTrue(result.findings.any { it.contains("لم يُتحقق من التوقيع") })
        assertTrue(result.findings.any { it.contains("password") })
        assertFalse(result.render().contains("hunter2secret"))
        val noneJwt = b64url("""{"alg":"none"}""") + "." + b64url("""{"sub":"1"}""") + "."
        assertTrue(SecurityTools.analyzeJwt(noneJwt).findings.any { it.contains("توقيع فارغ") })
        assertTrue(SecurityTools.analyzeJwt("not-a-jwt").findings.any { it.contains("تعذر فك") })
    }

    @Test fun linkExtractionClassifiesAndRedactsSecrets() {
        val html = """
            <a href="https://example.com/about">About</a>
            <script>fetch("/api/v1/users?token=supersecrettokenvalue");
            const ws = new WebSocket("wss://example.com/socket");
            fetch("https://api.example.com/graphql");
            fetch("http://legacy.example.com/login");</script>
        """.trimIndent()
        val result = SecurityTools.extractLinks(html, baseUrl = "https://example.com/")
        val rendered = result.render()
        assertTrue(rendered.contains("API"))
        assertTrue(rendered.contains("WebSocket"))
        assertTrue(rendered.contains("GraphQL"))
        assertTrue(result.findings.any { it.contains("HTTP غير مشفرة") })
        assertFalse(rendered.contains("supersecrettokenvalue"))
    }

    @Test fun headerAnalysisFlagsCorsCookiesAndMissingHeaders() {
        val result = SecurityTools.analyzeHeaders(
            mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Access-Control-Allow-Credentials" to "true",
                "Set-Cookie" to "session=abc123secret; Path=/",
                "Server" to "Apache/2.4.1"
            ),
            url = "https://example.com/"
        )
        val rendered = result.render()
        assertTrue(rendered.contains("HSTS مفقودة"))
        assertTrue(rendered.contains("CSP"))
        assertTrue(result.findings.any { it.contains("CORS خطرة") })
        assertTrue(result.findings.any { it.contains("session") && it.contains("HttpOnly") })
        assertFalse(rendered.contains("abc123secret"))

        val good = SecurityTools.analyzeHeaders(
            mapOf(
                "Strict-Transport-Security" to "max-age=63072000; includeSubDomains",
                "Content-Security-Policy" to "default-src 'self'; frame-ancestors 'none'",
                "X-Content-Type-Options" to "nosniff",
                "Referrer-Policy" to "no-referrer",
                "Permissions-Policy" to "camera=()",
                "Set-Cookie" to "session=xyz; Secure; HttpOnly; SameSite=Lax"
            ),
            url = "https://example.com/"
        )
        assertFalse(good.findings.any { it.contains("مفقودة") })
    }

    @Test fun tlsEvaluationChecksHostExpiryAndWeakAlgorithms() {
        val now = 1_700_000_000_000L
        val bad = SecurityTools.evaluateTls(
            SecurityTools.TlsCertificateInput(
                hostname = "example.com",
                subject = "CN=other.example.net",
                issuer = "CN=Test CA",
                sanDns = listOf("other.example.net"),
                notBeforeMs = now - 400L * 86_400_000,
                notAfterMs = now - 86_400_000,
                signatureAlgorithm = "SHA1withRSA",
                publicKeyAlgorithm = "RSA",
                keySizeBits = 1024,
                protocol = "TLSv1.1",
                cipherSuite = "TLS_RSA_WITH_RC4_128_SHA",
                selfSigned = true
            ),
            nowMs = now
        )
        assertTrue(bad.findings.any { it.contains("عدم مطابقة مضيف") })
        assertTrue(bad.findings.any { it.contains("منتهية") })
        assertTrue(bad.findings.any { it.contains("SHA1withRSA") })
        assertTrue(bad.findings.any { it.contains("1024") })
        assertTrue(bad.findings.any { it.contains("مهجور") })
        assertTrue(bad.findings.any { it.contains("RC4") })

        val good = SecurityTools.evaluateTls(
            SecurityTools.TlsCertificateInput(
                hostname = "api.example.com",
                sanDns = listOf("*.example.com"),
                notBeforeMs = now - 86_400_000,
                notAfterMs = now + 90L * 86_400_000,
                signatureAlgorithm = "SHA256withRSA",
                publicKeyAlgorithm = "RSA",
                keySizeBits = 2048,
                protocol = "TLSv1.3"
            ),
            nowMs = now
        )
        assertTrue(good.findings.any { it.contains("يطابق المضيف") })
        assertTrue(good.findings.any { it.contains("سارية زمنياً") })
    }

    @Test fun dnsEvaluationFlagsSpfDmarcAndExternalCname() {
        val result = SecurityTools.evaluateDnsRecords(
            listOf(
                "example.com. 3600 IN A 192.0.2.10",
                "example.com. 3600 IN MX 10 mail.example.com.",
                "example.com. 3600 IN TXT \"v=spf1 include:_spf.example.net +all\"",
                "_dmarc.example.com. 3600 IN TXT \"v=DMARC1; p=none; rua=mailto:dmarc@example.com\"",
                "old.example.com. 3600 IN CNAME abandoned-bucket.s3.amazonaws.com."
            ),
            domain = "example.com"
        )
        assertTrue(result.findings.any { it.contains("+all") })
        assertTrue(result.findings.any { it.contains("p=none") })
        assertTrue(result.findings.any { it.contains("CNAME خارجي") })
        assertTrue(result.findings.any { it.contains("لا سجل CAA") })
        assertTrue(SecurityTools.extractHosts("see mail.example.com and api.example.org.").contains("mail.example.com"))
        assertTrue(SecurityTools.evaluateDnsRecords(listOf("garbage line")).findings.any { it.contains("لم تُفهم") })
    }

    @Test fun harInventoryRedactsAuthAndSecrets() {
        val har = """
            {"log":{"version":"1.2","entries":[
              {"request":{"method":"GET","url":"https://api.example.com/api/v1/users?token=harsecretvalue123",
                "headers":[{"name":"Authorization","value":"Bearer harbearertokenvalue"}]},
               "response":{"status":200}},
              {"request":{"method":"POST","url":"http://api.example.com/login","headers":[]},
               "response":{"status":500}},
              {"request":{"method":"GET","url":"https://cdn.example.net/app.js",
                "headers":[{"name":"Cookie","value":"session=harcookievalue"}]},
               "response":{"status":404}}
            ]}}
        """.trimIndent()
        val result = SecurityTools.analyzeHar(har)
        val rendered = result.render()
        assertTrue(rendered.contains("GET=2"))
        assertTrue(rendered.contains("api.example.com"))
        assertTrue(result.findings.any { it.contains("ترويسات مصادقة") })
        assertTrue(result.findings.any { it.contains("HTTP غير مشفرة: 1") })
        assertTrue(result.findings.any { it.contains("5xx: 1") })
        assertFalse(rendered.contains("harsecretvalue123"))
        assertFalse(rendered.contains("harbearertokenvalue"))
        assertFalse(rendered.contains("harcookievalue"))
        assertTrue(SecurityTools.analyzeHar("{not json").findings.any { it.contains("غير صالح") })
    }

    @Test fun elfHeaderParsingIdentifiesArm64AndRejectsNonElf() {
        val header = ByteArray(64)
        header[0] = 0x7f; header[1] = 'E'.code.toByte(); header[2] = 'L'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4] = 2 // ELF64
        header[5] = 1 // little-endian
        header[6] = 1 // version
        header[16] = 3 // ET_DYN
        header[18] = 183.toByte() // AArch64, little-endian low byte
        header[19] = 0
        val result = SecurityTools.analyzeElf(header, "lib/arm64-v8a/libnative.so")
        assertTrue(result.findings.any { it.contains("ELF64") })
        assertTrue(result.findings.any { it.contains("AArch64") && it.contains("arm64-v8a") })
        assertTrue(result.findings.any { it.contains("متوافق") })

        val mismatch = SecurityTools.analyzeElf(header, "lib/x86_64/libnative.so")
        assertTrue(mismatch.findings.any { it.contains("عدم توافق ABI") })

        val notElf = SecurityTools.analyzeElf("plain text".toByteArray(Charsets.UTF_8), "lib/arm64-v8a/libfake.so")
        assertTrue(notElf.findings.any { it.contains("ليست ترويسة ELF") })
    }

    @Test fun encodingEntropySecretsMasksCandidateValues() {
        val token = "ghp_" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"
        val result = SecurityTools.analyzeEncodingEntropySecrets("config token = $token end")
        val rendered = result.render()
        assertTrue(result.findings.any { it.contains("Entropy") })
        assertTrue(result.findings.any { it.contains("مرشحات سر") })
        assertFalse(rendered.contains(token))
        assertTrue(SecurityTools.shannonEntropy(ByteArray(0)) == 0.0)
        assertTrue(SecurityTools.shannonEntropy("aaaa".toByteArray(Charsets.UTF_8)) == 0.0)
        val encoded = SecurityTools.analyzeEncodingEntropySecrets("aGVsbG8gd29ybGQ=")
        assertTrue(encoded.findings.any { it.contains("BASE64") })
    }

    // ---------------------------------------------------------- translator
    private fun buildSampleApk(dir: File): File {
        val apk = File(dir, "sample.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            fun add(path: String, content: ByteArray) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content)
                zip.closeEntry()
            }
            add(
                "res/values/strings.xml",
                """<?xml version="1.0" encoding="utf-8"?>
                <resources>
                  <string name="app_name">Sample App</string>
                  <string name="welcome">Welcome back</string>
                  <string name="unchanged">Keep me</string>
                </resources>""".toByteArray(Charsets.UTF_8)
            )
            add(
                "res/values-ar/strings.xml",
                """<resources><string name="app_name">تطبيق تجريبي</string></resources>"""
                    .toByteArray(Charsets.UTF_8)
            )
            add("assets/config.json", """{"greeting":"Hello there friend","count":3}""".toByteArray(Charsets.UTF_8))
            add("assets/notes.txt", "title=My Notes App\nJust a plain sentence here".toByteArray(Charsets.UTF_8))
            add("resources.arsc", byteArrayOf(2, 0, 12, 0, 1, 2, 3, 4))
            add("classes.dex", "not a real dex".toByteArray(Charsets.UTF_8))
            add("lib/arm64-v8a/libnative.so", byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1))
            add("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".toByteArray(Charsets.UTF_8))
        }
        return apk
    }

    @Test fun translatorExtractsStringsAndBuildsBundle() {
        val dir = Files.createTempDirectory("translator-test").toFile()
        try {
            val apk = buildSampleApk(dir)
            val bundle = AppTranslator.extract(apk)
            assertTrue(bundle.hasResourcesArsc)
            assertTrue(bundle.stringsXmlPaths.contains("res/values/strings.xml"))
            assertEquals("Sample App", bundle.dictionary()["app_name"]) // default locale wins
            assertEquals("Welcome back", bundle.dictionary()["welcome"])
            assertTrue(bundle.entries.any { it.kind == AppTranslator.EntryKind.JSON && it.value == "Hello there friend" })
            assertTrue(bundle.warnings.any { it.contains("resources.arsc") })
            assertTrue(bundle.warnings.any { it.contains("classes.dex") }) // invalid dex reported, not claimed

            val json = bundle.toJson()
            assertTrue(json.contains("matheus-translation-bundle/1"))
            val filled = """{"translations":{"app_name":"تطبيق نموذجي","welcome":"أهلاً بعودتك","empty":""}}"""
            val parsed = AppTranslator.parseTranslationJson(filled)
            assertEquals("تطبيق نموذجي", parsed["app_name"])
            assertFalse(parsed.containsKey("empty"))

            val checklist = AppTranslator.renderChecklist(bundle)
            assertTrue(checklist.contains("resources.arsc"))
            assertTrue(checklist.contains("ApkEditor"))
            assertTrue(checklist.contains("مفتاحه الخاص"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun translatorAppliesToStringsXmlAndPreservesOtherEntries() {
        val dir = Files.createTempDirectory("translator-apply").toFile()
        try {
            val apk = buildSampleApk(dir)
            val output = File(dir, "sample-ar.apk")
            val report = AppTranslator.applyTranslations(
                apk,
                mapOf(
                    "welcome" to "أهلاً بعودتك",
                    "res/values/strings.xml:app_name" to "تطبيق نموذجي",
                    "missing_key" to "لا مقابل"
                ),
                output
            )
            assertTrue(output.isFile)
            assertEquals(2, report.replacedStrings)
            assertEquals(1, report.replacedEntries)
            assertEquals(listOf("missing_key"), report.unmatchedKeys)
            assertFalse(report.signed)
            assertTrue(report.warnings.any { it.contains("resources.arsc") })
            assertTrue(report.render().contains("ApkEditor"))

            ZipFile(output).use { zip ->
                val strings = zip.getInputStream(zip.getEntry("res/values/strings.xml"))
                    .readBytes().toString(Charsets.UTF_8)
                assertTrue(strings.contains("أهلاً بعودتك"))
                assertTrue(strings.contains("تطبيق نموذجي"))
                assertTrue(strings.contains("Keep me"))
                val arStrings = zip.getInputStream(zip.getEntry("res/values-ar/strings.xml"))
                    .readBytes().toString(Charsets.UTF_8)
                assertTrue(arStrings.contains("تطبيق تجريبي")) // untouched locale file
                val arsc = zip.getInputStream(zip.getEntry("resources.arsc")).readBytes()
                assertTrue(arsc.contentEquals(byteArrayOf(2, 0, 12, 0, 1, 2, 3, 4)))
                val dex = zip.getInputStream(zip.getEntry("classes.dex")).readBytes()
                assertEquals("not a real dex", dex.toString(Charsets.UTF_8))
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
