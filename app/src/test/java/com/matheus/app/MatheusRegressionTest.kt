package com.matheus.app

import com.matheus.app.core.*
import com.matheus.app.api.ApiReport
import com.matheus.app.apk.ApkInventory
import com.matheus.app.crypto.CryptoLab
import com.matheus.app.crypto.CryptoReport
import com.matheus.app.evidence.EvidenceRepository
import com.matheus.app.network.*
import com.matheus.app.storage.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MatheusRegressionTest {
    private fun zip(vararg entries: Pair<String, ByteArray>): File = Files.createTempFile("matheus-fixture", ".apk").toFile().also { file ->
        ZipOutputStream(file.outputStream()).use { out -> entries.forEach { (name, bytes) -> out.putNextEntry(ZipEntry(name)); out.write(bytes); out.closeEntry() } }
    }
    private fun text(value: String) = value.toByteArray(Charsets.ISO_8859_1)
    private fun dexFixture(): ByteArray = requireNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/matheus-network-classes.dex")).use { it.readBytes() }

    /** Project-owned binary AXML fixture: string pool, start/end-element and typed string attributes. */
    private fun binaryManifestFixture(): ByteArray {
        val values = listOf("http://schemas.android.com/apk/res/android", "manifest", "package", "com.example.fixture", "versionCode", "7", "versionName", "Demo", "uses-sdk", "minSdkVersion", "26", "targetSdkVersion", "35", "uses-permission", "name", "android.permission.INTERNET", "application", "activity", ".MainActivity", "exported", "true", "intent-filter", "action", "android.intent.action.VIEW", "category", "android.intent.category.BROWSABLE", "data", "scheme", "https", "host", "example.test", "path", "/open", "meta-data", "com.example.flag", "value", "enabled")
        val ids = values.withIndex().associate { it.value to it.index }
        val data = java.io.ByteArrayOutputStream(); val offsets = mutableListOf<Int>()
        values.forEach { value -> val bytes = value.toByteArray(Charsets.UTF_8); offsets += data.size(); data.write(value.length); data.write(bytes.size); data.write(bytes); data.write(0) }
        val poolBytes = data.toByteArray()
        val pool = java.nio.ByteBuffer.allocate(28 + values.size * 4 + poolBytes.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        pool.putShort(1.toShort()); pool.putShort(28.toShort()); pool.putInt(pool.capacity()); pool.putInt(values.size); pool.putInt(0); pool.putInt(0x100); pool.putInt(28 + values.size * 4); pool.putInt(0)
        offsets.forEach { pool.putInt(it) }; pool.put(poolBytes)
        val androidNs = values[0]
        fun start(tag: String, attrs: List<Triple<String?, String, String>> = emptyList()): ByteArray {
            val size = 36 + attrs.size * 20
            return java.nio.ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0x0102.toShort()); putShort(16.toShort()); putInt(size); putInt(1); putInt(-1); putInt(-1); putInt(ids.getValue(tag))
                putShort(20); putShort(20); putShort(attrs.size.toShort()); putShort(0); putShort(0); putShort(0)
                attrs.forEach { (ns, name, value) ->
                    putInt(ns?.let(ids::getValue) ?: -1); putInt(ids.getValue(name)); putInt(ids.getValue(value))
                    putShort(8.toShort()); put(0.toByte()); put(0x03.toByte()); putInt(ids.getValue(value))
                }
            }.array()
        }
        fun end(tag: String): ByteArray = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0103.toShort()); putShort(16.toShort()); putInt(24); putInt(1); putInt(-1); putInt(-1); putInt(ids.getValue(tag))
        }.array()
        val body = listOf(
            start("manifest", listOf(Triple(null, "package", "com.example.fixture"), Triple(androidNs, "versionCode", "7"), Triple(androidNs, "versionName", "Demo"))),
            start("uses-sdk", listOf(Triple(androidNs, "minSdkVersion", "26"), Triple(androidNs, "targetSdkVersion", "35"))), end("uses-sdk"),
            start("uses-permission", listOf(Triple(androidNs, "name", "android.permission.INTERNET"))), end("uses-permission"),
            start("application"),
            start("activity", listOf(Triple(androidNs, "name", ".MainActivity"), Triple(androidNs, "exported", "true"))),
            start("intent-filter"), start("action", listOf(Triple(androidNs, "name", "android.intent.action.VIEW"))), end("action"),
            start("category", listOf(Triple(androidNs, "name", "android.intent.category.BROWSABLE"))), end("category"),
            start("data", listOf(Triple(androidNs, "scheme", "https"), Triple(androidNs, "host", "example.test"), Triple(androidNs, "path", "/open"))), end("data"),
            end("intent-filter"), end("activity"),
            start("meta-data", listOf(Triple(androidNs, "name", "com.example.flag"), Triple(androidNs, "value", "enabled"))), end("meta-data"),
            end("application"), end("manifest")
        ).fold(java.io.ByteArrayOutputStream()) { out, chunk -> out.apply { write(chunk) } }.toByteArray()
        val total = 8 + pool.capacity() + body.size
        return java.nio.ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            putShort(3.toShort()); putShort(8.toShort()); putInt(total); put(pool.array()); put(body)
        }.array()
    }

    @Test fun binaryManifestFixtureDecodesPackageComponentsFiltersAndMetadata() {
        val manifest = com.matheus.app.apk.BinaryAndroidManifestParser.parse(binaryManifestFixture())
        assertEquals("com.example.fixture", manifest.packageName); assertEquals("7", manifest.versionCode); assertEquals("Demo", manifest.versionName)
        assertEquals("26", manifest.minSdk); assertEquals("35", manifest.targetSdk)
        assertEquals(listOf("android.permission.INTERNET"), manifest.permissions)
        val activity = manifest.components.single()
        assertEquals("com.example.fixture.MainActivity", activity.name); assertEquals(true, activity.exported)
        val filter = activity.intentFilters.single()
        assertEquals(listOf("android.intent.action.VIEW"), filter.actions)
        assertEquals(listOf("android.intent.category.BROWSABLE"), filter.categories)
        assertEquals(listOf("https://example.test/open"), filter.deepLinks)
        assertEquals("enabled", manifest.metadata["com.example.flag"])
    }

    @Test fun dexlib2ReadsRealDexClassesMethodsFieldsStringsAndBaksmaliOutput() {
        val bytes = dexFixture()
        val dex = com.matheus.app.apk.DexExplorer.analyze("classes3.dex", bytes).getOrThrow()
        assertEquals("classes3.dex", dex.source)
        assertTrue(dex.classes.any { it.descriptor == "Lcom/matheus/app/network/Direction;" })
        assertTrue(dex.classes.any { it.methods.isNotEmpty() })
        assertTrue(dex.classes.any { it.fields.isNotEmpty() })
        assertTrue(dex.classes.flatMap { it.methods }.any { it.methodReferences.isNotEmpty() })
        assertTrue(dex.strings.isNotEmpty())
        val withCode = dex.classes.first { cls -> cls.methods.any { it.instructionCount > 0 } }
        val smali = com.matheus.app.apk.DexExplorer.disassemble(bytes, withCode.descriptor).getOrThrow()
        assertTrue(smali.contains(".class")); assertTrue(smali.contains(".method")); assertTrue(smali.contains("#@"))
    }

    @Test fun apkInspectorIntegratesBinaryManifestAndCategorizedArchiveResources() {
        val apk = zip(
            "AndroidManifest.xml" to binaryManifestFixture(), "classes.dex" to dexFixture(), "classes2.dex" to dexFixture(),
            "res/layout/main.xml" to text("compiled xml path"), "res/values/strings.xml" to text("strings path"),
            "res/drawable/logo.png" to byteArrayOf(1, 2, 3), "assets/config.json" to text("{}"),
            "assets/channels.m3u8" to text("#EXTM3U\n#EXTINF:-1,Demo\nhttps://stream.example/live?token=full-value\nhttps://stream.example/live?token=full-value\n")
        )
        val inventory = com.matheus.app.apk.AdvancedApkInspector().analyze(apk).getOrThrow()
        assertEquals("com.example.fixture", inventory.manifest?.packageName)
        assertEquals(listOf("classes.dex", "classes2.dex"), inventory.dexIndexes.map { it.source }.sorted())
        assertEquals(2, inventory.evidence.count { it.kind == EvidenceKind.DEX_INDEX })
        assertTrue(inventory.dexIndexes.flatMap { it.classes }.any { it.fields.isNotEmpty() })
        assertTrue(inventory.dexIndexes.flatMap { it.classes }.any { it.methods.isNotEmpty() })
        assertFalse(inventory.evidence.any { it.kind in setOf(EvidenceKind.DEX_CLASS, EvidenceKind.DEX_METHOD, EvidenceKind.DEX_FIELD, EvidenceKind.DEX_CALL, EvidenceKind.DEX_STRING) })
        assertTrue(inventory.evidence.any { it.kind == EvidenceKind.PERMISSION && it.value == "android.permission.INTERNET" })
        assertEquals(listOf("res/layout/main.xml"), inventory.resourceGroups["Layouts"])
        assertEquals(listOf("res/values/strings.xml"), inventory.resourceGroups["Strings"])
        assertEquals(listOf("assets/channels.m3u8", "assets/config.json"), inventory.resourceGroups["Assets"])
        assertEquals(1, inventory.playlistDocuments.size)
        assertEquals(2, inventory.playlistDocuments.single().entries.size)
        assertTrue(inventory.playlistDocuments.single().originalText.contains("token=full-value"))
    }

    @Test fun cryptoDoesNotConfuseGenericDigestOrShaAlgorithms() {
        val f = zip("classes.dex" to text("Ljava/security/MessageDigest; getInstance runtime choice"), "classes2.dex" to text("MessageDigest.getInstance(\"SHA-256\") SHA-1"))
        val r = CryptoLab().analyze(f).getOrThrow()
        assertFalse(r.findings.any { it.ruleId == "CRYPTO_MD5" })
        assertTrue(r.findings.any { it.ruleId == "CRYPTO_SHA256" })
        assertTrue(r.findings.any { it.ruleId == "CRYPTO_SHA1" })
    }

    @Test fun cryptoNeedsSpecificMd5AndCipherEvidenceAndHandlesKeystoreContext() {
        val f = zip("classes.dex" to text("MessageDigest.getInstance(\"MD5\") AES/GCM/NoPadding AndroidKeyStore"))
        val r = CryptoLab().analyze(f).getOrThrow()
        assertTrue(r.findings.any { it.ruleId == "CRYPTO_MD5" })
        assertTrue(r.findings.any { it.ruleId == "CRYPTO_AES_GCM" })
        assertFalse(r.findings.any { it.ruleId == "CRYPTO_ECB" })
        val keyStore = r.findings.single { it.ruleId == "CRYPTO_KEYSTORE" }
        assertEquals(Severity.INFO, keyStore.severity)
        assertNull(keyStore.remediation)
    }

    @Test fun desRequiresCryptoContextAndDexLimitIsReported() {
        val f = zip("classes.dex" to text("design description DES words"), "classes2.dex" to text("DESede/ECB"))
        val r = CryptoLab(maxBytesPerDex = 24).analyze(f).getOrThrow()
        assertTrue(r.findings.any { it.ruleId == "CRYPTO_DES" })
        assertTrue(r.warnings.isNotEmpty())
        val falsePositive = zip("classes.dex" to text("DES is a common word in a design description"))
        assertFalse(CryptoLab().analyze(falsePositive).getOrThrow().findings.any { it.ruleId == "CRYPTO_DES" })
    }

    private fun ipv4(protocol: Int = 6, payload: ByteArray = ByteArray(20), flagsOffset: Int = 0): ByteArray {
        val p = ByteArray(20 + payload.size); p[0] = 0x45; val total = p.size
        p[2] = (total ushr 8).toByte(); p[3] = total.toByte(); p[6] = (flagsOffset ushr 8).toByte(); p[7] = flagsOffset.toByte(); p[9] = protocol.toByte()
        p[12] = 10; p[15] = 1; p[16] = 8; p[19] = 8; payload.copyInto(p, 20); return p
    }
    private fun tcp(src: Int = 1234, dst: Int = 443): ByteArray = ByteArray(20).also { b -> b[0] = (src ushr 8).toByte(); b[1] = src.toByte(); b[2] = (dst ushr 8).toByte(); b[3] = dst.toByte(); b[12] = 0x50 }
    private fun udp(src: Int = 1200, dst: Int = 53, length: Int = 8): ByteArray = ByteArray(8).also { b -> b[0] = (src ushr 8).toByte(); b[1] = src.toByte(); b[2] = (dst ushr 8).toByte(); b[3] = dst.toByte(); b[4] = (length ushr 8).toByte(); b[5] = length.toByte() }
    private fun observation(time: Long, source: String = "10.0.0.1", sourcePort: Int = 1000, destination: String = "10.0.0.2", destinationPort: Int = 443, direction: Direction = Direction.OUTBOUND) =
        PacketObservation(time, direction, 4, Transport.TCP, Endpoint(source, sourcePort), Endpoint(destination, destinationPort), 60)

    @Test fun packetParserValidatesIpAndTransportHeaders() {
        val parser = NetworkPacketParser()
        assertEquals(1234, parser.parse(ipv4(payload = tcp()), 1, Direction.OUTBOUND).getOrThrow().source.port)
        assertTrue(parser.parse(ipv4(protocol = 17, payload = udp(length = 80)), 1, Direction.OUTBOUND).isFailure)
        val brokenOffset = tcp().also { it[12] = 0x40 }
        assertTrue(parser.parse(ipv4(payload = brokenOffset), 1, Direction.OUTBOUND).isFailure)
        val truncated = ipv4(payload = tcp()); truncated[3] = 80
        assertTrue(parser.parse(truncated, 1, Direction.OUTBOUND).isFailure)
        val ipv6 = ByteArray(40).also { it[0] = 0x60 }
        assertTrue(parser.parse(ipv6, 1, Direction.OUTBOUND).exceptionOrNull()?.message?.contains("IPv6") == true)
    }

    @Test fun fragmentsNeverReadPortsFromNonFirstFragment() {
        val parser = NetworkPacketParser()
        val first = parser.parse(ipv4(payload = tcp(), flagsOffset = 0x2000), 1, Direction.OUTBOUND).getOrThrow()
        assertEquals(1234, first.source.port)
        val later = parser.parse(ipv4(payload = ByteArray(8), flagsOffset = 1), 2, Direction.OUTBOUND).getOrThrow()
        assertNull(later.source.port); assertNull(later.destination.port)
    }

    @Test fun tcpFragmentHeaderBoundsUseDeclaredIpv4PayloadNotTrailingArrayBytes() {
        val parser = NetworkPacketParser()
        val ordinary = parser.parse(ipv4(payload = tcp()), 1, Direction.OUTBOUND).getOrThrow()
        assertEquals(1234, ordinary.source.port)

        val headerWithOptions = ByteArray(24).also { payload -> tcp().copyInto(payload); payload[12] = 0x60 }
        val validFirstFragment = ipv4(payload = headerWithOptions, flagsOffset = 0x2000)
        assertEquals(1234, parser.parse(validFirstFragment, 2, Direction.OUTBOUND).getOrThrow().source.port)

        // The actual array carries four extra bytes, but IPv4 Total Length stops before the TCP options.
        val trailingBytes = ByteArray(28).also { payload -> tcp().copyInto(payload); payload[12] = 0x60 }
        val invalidFirstFragment = ipv4(payload = trailingBytes, flagsOffset = 0x2000)
        invalidFirstFragment[2] = 0
        invalidFirstFragment[3] = 43 // 20-byte IP header + 23-byte payload, but TCP Data Offset is 24.
        val failure = parser.parse(invalidFirstFragment, 3, Direction.OUTBOUND)
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()?.message.orEmpty().contains("IPv4 payload"))

        val validUdpFragment = parser.parse(ipv4(protocol = 17, payload = udp(length = 80), flagsOffset = 0x2000), 4, Direction.OUTBOUND).getOrThrow()
        assertEquals(1200, validUdpFragment.source.port)
        assertTrue(parser.parse(ipv4(protocol = 17, payload = udp(length = 8)), 5, Direction.OUTBOUND).isSuccess)
        assertTrue(parser.parse(ipv4(protocol = 17, payload = udp(length = 80)), 6, Direction.OUTBOUND).isFailure)
    }

    @Test fun flowAggregationIsBidirectionalBoundedAndKeepsDirections() {
        val parser = NetworkPacketParser()
        val out = parser.parse(ipv4(payload = tcp()), 10, Direction.OUTBOUND).getOrThrow()
        val reverse = parser.parse(ipv4(payload = tcp(443, 1234)).also { it[12] = 8; it[15] = 8; it[16] = 10; it[19] = 1 }, 12, Direction.INBOUND).getOrThrow()
        val ag = FlowAggregator(1); ag.accept(out); val merged = ag.accept(reverse)
        assertEquals(1, ag.snapshot().size); assertEquals(2, merged.packets); assertEquals(1, merged.inboundPackets); assertEquals(1, merged.outboundPackets)
        val next = parser.parse(ipv4(payload = tcp(55, 56)), 13, Direction.OUTBOUND).getOrThrow(); ag.accept(next); assertEquals(1, ag.snapshot().size)
    }

    @Test fun flowIdleTimeoutIsDeterministicAndPreservesActiveAndBidirectionalFlows() {
        val aggregator = FlowAggregator(maxFlows = 2, idleTimeoutMs = 10)
        val created = aggregator.accept(observation(100))
        assertEquals(100L, created.firstSeenMs); assertEquals(100L, created.lastSeenMs)
        assertEquals(1, aggregator.snapshot().size)
        val refreshed = aggregator.accept(observation(109, direction = Direction.INBOUND, source = "10.0.0.2", sourcePort = 443, destination = "10.0.0.1", destinationPort = 1000))
        assertEquals(100L, refreshed.firstSeenMs); assertEquals(109L, refreshed.lastSeenMs)
        assertEquals(1, refreshed.inboundPackets); assertEquals(1, refreshed.outboundPackets)
        assertEquals(0, aggregator.cleanupExpired(118)) // 9 ms idle; active flow is retained.
        assertEquals(1, aggregator.snapshot().size)
        assertEquals(1, aggregator.cleanupExpired(119)) // exactly 10 ms idle.
        assertTrue(aggregator.snapshot().isEmpty())

        aggregator.accept(observation(200))
        aggregator.accept(observation(220, source = "10.0.0.3", sourcePort = 1001)) // New arrival expires the old flow.
        assertEquals(1, aggregator.snapshot().size)
        assertTrue(setOf(aggregator.snapshot().single().key.source.address, aggregator.snapshot().single().key.destination.address).contains("10.0.0.3"))

        val reverse = FlowAggregator(maxFlows = 2, idleTimeoutMs = 10)
        reverse.accept(observation(300))
        val earlier = reverse.accept(observation(290, direction = Direction.INBOUND, source = "10.0.0.2", sourcePort = 443, destination = "10.0.0.1", destinationPort = 1000))
        assertEquals(290L, earlier.firstSeenMs); assertEquals(300L, earlier.lastSeenMs)
        assertEquals(0, reverse.cleanupExpired(309))
        assertEquals(1, reverse.cleanupExpired(310))

        val bounded = FlowAggregator(maxFlows = 2, idleTimeoutMs = 100)
        bounded.accept(observation(400)); bounded.accept(observation(401, source = "10.0.0.3", sourcePort = 1001)); bounded.accept(observation(402, source = "10.0.0.4", sourcePort = 1002))
        assertEquals(2, bounded.snapshot().size)
    }

    @Test fun storageValidatesJsonScalarsAndTrailingContent() {
        fun inspect(ext: String, body: String) = Files.createTempFile("json-fixture", ext).toFile().apply { writeText(body) }
        for ((body, expected) in listOf("{}" to "object", "[]" to "array", "7" to "scalar", "true" to "scalar", "\"ok\"" to "scalar")) {
            val r = StorageInspector().analyze(inspect(".dat", body)).getOrThrow(); assertEquals(StorageKind.JSON, r.kind); assertTrue(r.summary.contains(expected))
        }
        assertTrue(StorageInspector().analyze(inspect(".json", "{broken")).isFailure)
        assertTrue(StorageInspector().analyze(inspect(".json", "{} garbage")).isFailure)
        assertTrue(StorageInspector().analyze(inspect(".json", "'single quote'")).isFailure)
        assertTrue(StorageInspector().analyze(inspect(".json", "{'single': true}")).isFailure)
        assertTrue(StorageInspector().analyze(inspect(".json", "{unquoted: true}")).isFailure)
        assertTrue(StorageInspector().analyze(inspect(".json", "[1,]")).isFailure)
        assertTrue(StorageInspector().analyze(inspect(".json", "01")).isFailure)
    }

    @Test fun storageSecuresXmlDetectsSqliteByHeaderAndEnforcesSize() {
        val valid = Files.createTempFile("safe", ".xml").toFile().apply { writeText("<root><ok/></root>") }
        assertTrue(StorageInspector().analyze(valid).getOrThrow().summary.contains("root"))
        val xxe = Files.createTempFile("xxe", ".xml").toFile().apply { writeText("<!DOCTYPE root [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><root>&x;</root>") }
        assertTrue(StorageInspector().analyze(xxe).isFailure)
        val sqlite = Files.createTempFile("db", ".bin").toFile().apply { writeBytes("SQLite format 3\u0000data".toByteArray()) }
        val dbReport = StorageInspector().analyze(sqlite).getOrThrow(); assertEquals(StorageKind.SQLITE_DETECTED, dbReport.kind); assertTrue(dbReport.summary.contains("لم يُحلل"))
        val fake = Files.createTempFile("fake", ".sqlite").toFile().apply { writeText("not sqlite") }
        assertEquals(StorageKind.UNKNOWN, StorageInspector().analyze(fake).getOrThrow().kind)
        assertTrue(StorageInspector(1).analyze(valid).isFailure)
    }

    @Test fun evidenceRoundTripPreservesAllFieldsAndSkipsCorruptReports() {
        val dir = Files.createTempDirectory("repository").toFile(); val repo = EvidenceRepository(dir)
        val ev = Evidence(id = "e1", engine = EngineId.CRYPTO, kind = EvidenceKind.CRYPTO_REFERENCE, source = "classes2.dex", value = "MD5 \"raw\"\nسطر ثانٍ", confidence = Confidence.INFERRED, details = mapOf("context" to "getInstance", "raw" to "قيمة كاملة\nبلا إخفاء"), collectedAtMs = 123)
        val finding = Finding(id = "f1", engine = EngineId.CRYPTO, ruleId = "CRYPTO_MD5", title = "title", description = "desc", severity = Severity.HIGH, confidence = Confidence.INFERRED, evidenceIds = listOf("e1"), remediation = "replace algorithm")
        val original = AnalysisSession(id = "s1", sourceName = "app.apk", sourceSha256 = "abc", startedAt = 42, findings = listOf(finding), evidence = listOf(ev), warnings = listOf("warning"))
        assertTrue(repo.save(original)); assertEquals(original, repo.list().single())
        File(dir, "corrupt.json").writeText("{bad json")
        val restored = repo.listWithWarnings(); assertEquals(1, restored.sessions.size); assertEquals(1, restored.warnings.size)
    }

    @Test fun evidenceRepositoryStreamsLargeReportsAndPreservesFullUnicodeValues() {
        val dir = Files.createTempDirectory("repository-large").toFile()
        val repo = EvidenceRepository(dir, maxReportBytes = 8L * 1024 * 1024)
        val items = (0 until 6_000).map { index ->
            Evidence(id = "large-$index", engine = EngineId.APK, kind = EvidenceKind.DEX_INDEX,
                source = "classes$index.dex", value = "قيمة خام-$index-" + "x".repeat(128), confidence = Confidence.CONFIRMED)
        }
        val session = AnalysisSession(id = "large-session", sourceName = "large.apk", startedAt = 99, evidence = items)
        assertTrue(repo.save(session))
        val restored = repo.list().single()
        assertEquals(items.size, restored.evidence.size)
        assertEquals(items.last(), restored.evidence.last())
    }

    @Test fun coordinatorRunsOnlyApplicableApkEnginesAndLinksEvidence() {
        val f = zip("AndroidManifest.xml" to byteArrayOf(1), "classes.dex" to text("MD5 AES/ECB"), "classes2.dex" to text("https://api.example.com/v1"), "assets/config.json" to text("{\"api_key\":\"local-sensitive-value-123456\"}"), "resources.arsc" to byteArrayOf(1, 2), "res/raw/config.xml" to text("<config/>"), "lib/arm64-v8a/libvalid.so" to byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0xb7.toByte(), 0), "lib/arm64-v8a/libbad.so" to text("not an ELF"))
        val repository = EvidenceRepository(Files.createTempDirectory("coordinator").toFile())
        val coordinator = AnalysisCoordinator(repository)
        val report = coordinator.analyze(f)
        assertTrue(report.saved); assertEquals(5, report.engines.count { it.status == EngineExecutionStatus.EXECUTED })
        assertEquals(8, report.engines.size)
        assertEquals(EngineExecutionStatus.SKIPPED, report.engines.single { it.engine == EngineId.STORAGE }.status)
        assertEquals(EngineExecutionStatus.EXECUTED, report.engines.single { it.engine == EngineId.EVIDENCE }.status)
        assertEquals(EngineExecutionStatus.UNAVAILABLE, report.engines.single { it.engine == EngineId.FRIDA }.status)
        assertEquals(EngineExecutionStatus.UNAVAILABLE, report.engines.single { it.engine == EngineId.NETWORK }.status)
        val inventory = report.engines.single { it.engine == EngineId.APK }.payload as com.matheus.app.apk.ApkInventory
        assertEquals(2, inventory.dexEntries.size); assertEquals(2, inventory.nativeLibraries.size)
        assertTrue(inventory.nativeLibraries.any { it.validElf }); assertTrue(inventory.nativeLibraries.any { !it.validElf }); assertTrue(inventory.resources.isNotEmpty())
        assertTrue(report.engines.single { it.engine == EngineId.API }.evidence.isNotEmpty())
        val secretReport = report.engines.single { it.engine == EngineId.SECRETS }.payload as com.matheus.app.secrets.SecretScanReport
        assertTrue(secretReport.candidates.any { it.rawValue == "local-sensitive-value-123456" })
        assertTrue(report.session.evidence.any { it.engine == EngineId.SECRETS && it.value == "local-sensitive-value-123456" })
        assertTrue(report.session.findings.all { finding -> finding.evidenceIds.all { id -> report.session.evidence.any { it.id == id } } })
        assertEquals(report.session, repository.list().single())
    }

    @Test fun coordinatorReportsSkippedEnginesForNonApkSources() {
        val source = Files.createTempFile("coordinator-storage", ".json").toFile().apply { writeText("{\"ok\":true}") }
        val report = AnalysisCoordinator(EvidenceRepository(Files.createTempDirectory("storage-coordinator").toFile())).analyze(source)
        assertTrue(report.saved)
        assertEquals(EngineExecutionStatus.EXECUTED, report.engines.single { it.engine == EngineId.STORAGE }.status)
        for (engine in listOf(EngineId.APK, EngineId.CRYPTO, EngineId.API)) {
            assertEquals(EngineExecutionStatus.SKIPPED, report.engines.single { it.engine == engine }.status)
        }
        assertEquals(EngineExecutionStatus.EXECUTED, report.engines.single { it.engine == EngineId.EVIDENCE }.status)
        assertEquals(8, report.engines.size)
    }

    @Test fun coordinatorCancellationKeepsCompletedResultsAndDoesNotRunNetwork() {
        val f = zip("AndroidManifest.xml" to byteArrayOf(1), "classes.dex" to text("SHA-256"))
        var checks = 0
        val result = AnalysisCoordinator(EvidenceRepository(Files.createTempDirectory("cancel").toFile())).analyze(f, isCancelled = { checks++ >= 1 })
        assertTrue(result.cancelled); assertTrue(result.engines.any { it.engine == EngineId.APK && it.status == EngineExecutionStatus.EXECUTED }); assertTrue(result.saved)
        assertEquals(EngineExecutionStatus.SKIPPED, result.engines.single { it.engine == EngineId.CRYPTO }.status)
        assertEquals(EngineExecutionStatus.EXECUTED, result.engines.single { it.engine == EngineId.EVIDENCE }.status)
    }

    @Test fun failedEngineDoesNotDiscardSuccessfulSiblingResults() {
        val f = zip("AndroidManifest.xml" to byteArrayOf(1), "classes.dex" to text("SHA-256 https://example.test/v1"))
        val failingApk = object : AnalysisEngine<File, com.matheus.app.apk.ApkInventory> {
            override val id = EngineId.APK
            override fun analyze(input: File): Result<com.matheus.app.apk.ApkInventory> = Result.failure(IllegalStateException("synthetic APK engine failure"))
        }
        val report = AnalysisCoordinator(EvidenceRepository(Files.createTempDirectory("isolated-engine").toFile()), apk = failingApk).analyze(f)
        assertEquals(EngineExecutionStatus.FAILED, report.engines.single { it.engine == EngineId.APK }.status)
        assertEquals(EngineExecutionStatus.EXECUTED, report.engines.single { it.engine == EngineId.CRYPTO }.status)
        assertEquals(EngineExecutionStatus.EXECUTED, report.engines.single { it.engine == EngineId.API }.status)
        assertTrue(report.session.evidence.any { it.engine == EngineId.API })
        assertTrue(report.saved)
        assertEquals(EngineExecutionStatus.EXECUTED, report.engines.single { it.engine == EngineId.EVIDENCE }.status)
    }

    @Test fun presentationKeepsApkAndApiResultsWhenCryptoFailsAndRepositorySaves() {
        val source = zip("AndroidManifest.xml" to byteArrayOf(1), "classes.dex" to text("https://api.example.test/v2/resource"))
        val failingCrypto = object : AnalysisEngine<File, CryptoReport> {
            override val id = EngineId.CRYPTO
            override fun analyze(input: File): Result<CryptoReport> = Result.failure(IllegalStateException("synthetic Crypto failure"))
        }
        val repository = EvidenceRepository(Files.createTempDirectory("partial-presentation").toFile())
        val report = AnalysisCoordinator(repository, crypto = failingCrypto).analyze(source)
        assertTrue(report.saved)
        assertEquals(report.session, repository.list().single())

        val display = AnalysisPresentation.engines(report).associateBy { it.engine }
        val apk = display.getValue(EngineId.APK)
        val crypto = display.getValue(EngineId.CRYPTO)
        val api = display.getValue(EngineId.API)
        assertEquals(EngineExecutionStatus.EXECUTED, apk.status); assertTrue(apk.payload is ApkInventory)
        assertEquals(EngineExecutionStatus.FAILED, crypto.status); assertTrue(crypto.message.contains("synthetic Crypto failure")); assertNull(crypto.payload)
        assertEquals(EngineExecutionStatus.EXECUTED, api.status); assertTrue(api.payload is ApiReport)
        assertEquals(1, (api.payload as ApiReport).endpoints.size)
        assertEquals(EngineExecutionStatus.EXECUTED, display.getValue(EngineId.EVIDENCE).status)
        assertEquals("تم حفظ التقرير", display.getValue(EngineId.EVIDENCE).message)
        assertTrue(apk.message.contains("1 DEX")); assertTrue(api.message.contains("واجهات API المحتملة: 1"))
    }

    @Test fun presentationWarnsInsteadOfCrashingWhenExecutedEngineHasNoPayload() {
        val result = EngineExecutionResult(EngineId.CRYPTO, EngineExecutionStatus.EXECUTED)
        val display = AnalysisPresentation.engine(result)
        assertEquals(EngineExecutionStatus.EXECUTED, display.status)
        assertNull(display.payload)
        assertNotNull(display.warning)
        assertTrue(display.message.contains("حمولة التقرير غير موجودة"))
        val failedWithStalePayload = AnalysisPresentation.engine(EngineExecutionResult(EngineId.CRYPTO, EngineExecutionStatus.FAILED, error = "failed", payload = CryptoReport("hash", emptyList(), emptyList(), emptyList())))
        assertNull(failedWithStalePayload.payload)
        assertEquals("failed", failedWithStalePayload.message)
    }
}
