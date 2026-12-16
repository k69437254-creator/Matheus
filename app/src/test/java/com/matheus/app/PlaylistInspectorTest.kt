package com.matheus.app

import com.matheus.app.playlist.PlaylistInspector
import com.matheus.app.secrets.SecretDiscovery
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PlaylistInspectorTest {
    @Test
    fun preservesExactPlaylistTextUrlsQueriesTagsDuplicatesAndMalformedLines() {
        val original = """#EXTM3U
#EXTINF:-1 group-title="أخبار",قناة عربية
https://stream.example/live.m3u8?token=a%2Bb&x=1
#EXTINF:-1,مكرر
https://stream.example/live.m3u8?token=a%2Bb&x=1
malformed line
"""
        val document = PlaylistInspector.inspect("channels.m3u8", original.toByteArray()).getOrThrow()

        assertTrue(document.isPlaylist)
        assertEquals(original, document.originalText)
        assertEquals(original.toByteArray().toList(), document.exportBytes().toList())
        assertEquals(2, document.entries.size)
        assertEquals(document.entries[0].url, document.entries[1].url)
        assertEquals("https://stream.example/live.m3u8?token=a%2Bb&x=1", document.entries[0].url)
        assertEquals(3, document.entries[0].lineNumber)
        assertEquals(5, document.entries[1].lineNumber)
        assertTrue(document.entries[0].metadataLines.any { it.contains("group-title") })
        assertTrue(document.warnings.any { it.contains("السطر 6") })
    }

    @Test
    fun treatsM3umAsRawContentWithoutAssumingAFormat() {
        val bytes = byteArrayOf(0, 1, 2, 3, 4)
        val document = PlaylistInspector.inspect("opaque.m3um", bytes).getOrThrow()
        assertTrue(document.isPlaylist)
        assertEquals("ISO-8859-1 fallback", document.encoding)
        assertArrayEquals(bytes, document.exportBytes())
        assertTrue(document.warnings.any { it.contains("M3UM") })
    }

    @Test
    fun scansPlaylistEntriesEmbeddedInZipWithoutOpeningUrls() {
        val file = Files.createTempFile("playlist-fixture", ".apk").toFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("assets/channels.m3u"))
            zip.write("#EXTM3U\nhttps://owned.example/a?key=full-value\n".toByteArray())
            zip.closeEntry()
        }
        val documents = PlaylistInspector.inspectArchive(file).getOrThrow()
        assertEquals(1, documents.size)
        assertEquals("https://owned.example/a?key=full-value", documents.single().entries.single().url)
        file.delete()
    }

    @Test
    fun secretEvidenceRetainsRawValueAndDoesNotDeduplicateOccurrences() {
        val file = Files.createTempFile("secret-fixture", ".txt").toFile()
        val raw = "api_key=local-test-secret-12345\napi_key=local-test-secret-12345\n"
        file.writeText(raw)
        val report = SecretDiscovery().analyze(file).getOrThrow()
        val candidates = report.candidates.filter { it.provider == "Generic" }
        assertEquals(2, candidates.size)
        assertTrue(report.evidence.all { it.value.contains("local-test-secret-12345") })
        assertTrue(report.evidence.all { it.details["rawValueStored"] == "true" })
        file.delete()
    }
}
