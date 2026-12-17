package com.matheus.app

import com.matheus.app.api.ApiDiscovery
import com.matheus.app.apk.AdvancedApkInspector
import com.matheus.app.core.*
import com.matheus.app.crypto.CryptoLab
import com.matheus.app.evidence.EvidenceRepository
import com.matheus.app.network.*
import com.matheus.app.storage.StorageInspector
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Matheus2EngineTest {
    private fun fixture(): File { val f=Files.createTempFile("matheus2", ".apk").toFile(); ZipOutputStream(f.outputStream()).use { z -> fun add(n:String,s:String){z.putNextEntry(ZipEntry(n));z.write(s.toByteArray());z.closeEntry()}; add("classes.dex","https://api.example.com/v1 AES/ECB MessageDigest MD5"); add("classes2.dex","https://api.example.com/v2"); add("lib/arm64-v8a/libx.so","not elf") }; return f }
    @Test fun apkCryptoAndApiProduceEvidence() { val f=fixture(); val apk=AdvancedApkInspector().analyze(f).getOrThrow(); assertEquals(listOf("classes.dex","classes2.dex"),apk.dexEntries); assertTrue(apk.evidence.isNotEmpty()); assertTrue(CryptoLab().analyze(f).getOrThrow().findings.any { it.ruleId=="CRYPTO_ECB" }); assertEquals(2,ApiDiscovery().analyze(f).getOrThrow().endpoints.size) }
    @Test fun apiDiscoveryPreservesFullRawUrlQueryValues() {
        val file = Files.createTempFile("matheus-api-raw", ".apk").toFile()
        val full = "https://api.example.test/v1?access_token=local-sensitive-value-123456&mode=full"
        ZipOutputStream(file.outputStream()).use { zip -> zip.putNextEntry(ZipEntry("classes.dex")); zip.write(full.toByteArray()); zip.closeEntry() }
        val report = ApiDiscovery().analyze(file).getOrThrow()
        assertTrue(report.endpoints.any { it.value == full })
    }

    @Test fun apiDiscoveryReportsPerDexAndAggregateReadLimits() {
        val file = Files.createTempFile("matheus-api-limits", ".apk").toFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(("https://api.example.test/" + "A".repeat(200)).toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes2.dex")); zip.write("https://api2.example.test/v1".toByteArray()); zip.closeEntry()
        }
        val report = ApiDiscovery(maxBytesPerDex = 32, maxTotalDexBytes = 40, maxDexEntries = 2).analyze(file).getOrThrow()
        assertTrue(report.truncated)
        assertTrue(report.warnings.isNotEmpty())
    }

    @Test fun networkParserAndAggregatorAreDeterministic() { val b=ByteArray(40); b[0]=0x45.toByte(); b[2]=0; b[3]=40; b[9]=6; b[12]=10; b[13]=0; b[14]=0; b[15]=1; b[16]=8; b[17]=8; b[18]=8; b[19]=8; b[20]=0; b[21]=80; b[22]=1; b[23]=187.toByte(); b[32]=0x50; val p=NetworkPacketParser().parse(b,1,Direction.OUTBOUND).getOrThrow(); assertEquals(Transport.TCP,p.transport); assertEquals(80,p.source.port); assertEquals(443,p.destination.port); assertEquals(1,FlowAggregator().accept(p).packets) }
    @Test fun storageReportsJsonAndRejectsOversized() { val f=Files.createTempFile("data", ".json").toFile().apply { writeText("{\"ok\":true}") }; assertEquals(com.matheus.app.storage.StorageKind.JSON,StorageInspector().analyze(f).getOrThrow().kind); assertTrue(StorageInspector(1).analyze(f).isFailure) }
    @Test fun evidenceRepositoryRoundTrips() { val d=Files.createTempDirectory("evidence").toFile(); val s=AnalysisSession(sourceName="x.apk",startedAt=1).add(Evidence(engine=EngineId.APK,kind=EvidenceKind.FILE_HASH,source="x",value="abc",confidence=Confidence.CONFIRMED)); val r=EvidenceRepository(d); r.save(s); assertEquals("x.apk",r.list().single().sourceName); assertEquals("abc",r.list().single().evidence.single().value) }
}
