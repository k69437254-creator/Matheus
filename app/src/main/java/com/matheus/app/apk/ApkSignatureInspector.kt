package com.matheus.app.apk

import java.io.ByteArrayInputStream
import com.matheus.app.io.StreamCompat
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.zip.ZipFile

/**
 * APK signing inspection: v1 (JAR/PKCS#7 in META-INF) certificates with
 * fingerprints, plus detection of the v2/v3 APK Signing Block before the
 * ZIP central directory. Read-only and fully bounded.
 */
object ApkSignatureInspector {
    private const val MAX_SIGNATURE_ENTRY_BYTES = 4 * 1024 * 1024
    private val SIGNING_BLOCK_MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)

    data class SigningCertificate(
        val entryName: String,
        val subject: String,
        val issuer: String,
        val serialNumber: String,
        val notBeforeMs: Long,
        val notAfterMs: Long,
        val sha1Fingerprint: String,
        val sha256Fingerprint: String,
        val selfSigned: Boolean
    )

    data class SignatureReport(
        val certificates: List<SigningCertificate>,
        val hasV1Signature: Boolean,
        val hasSigningBlockV2OrV3: Boolean,
        val warnings: List<String>
    )

    fun inspect(file: File): Result<SignatureReport> = runCatching {
        require(file.isFile && file.length() > 0) { "APK غير موجود أو فارغ" }
        val warnings = mutableListOf<String>()
        val certificates = mutableListOf<SigningCertificate>()
        var hasV1 = false
        ZipFile(file).use { zip ->
            val signatureEntries = zip.entries().asSequence()
                .filter { entry ->
                    val name = entry.name.uppercase()
                    name.startsWith("META-INF/") &&
                        (name.endsWith(".RSA") || name.endsWith(".EC") || name.endsWith(".DSA"))
                }
                .take(16)
                .toList()
            hasV1 = signatureEntries.isNotEmpty()
            for (entry in signatureEntries) {
                if (entry.size > MAX_SIGNATURE_ENTRY_BYTES) {
                    warnings += "${entry.name}: يتجاوز حد قراءة التوقيع"
                    continue
                }
                val bytes = zip.getInputStream(entry).use { StreamCompat.readUpTo(it, MAX_SIGNATURE_ENTRY_BYTES + 1) }
                if (bytes.size > MAX_SIGNATURE_ENTRY_BYTES) {
                    warnings += "${entry.name}: يتجاوز حد قراءة التوقيع"
                    continue
                }
                runCatching {
                    val factory = CertificateFactory.getInstance("X.509")
                    factory.generateCertificates(ByteArrayInputStream(bytes))
                        .filterIsInstance<X509Certificate>()
                        .forEach { cert ->
                            certificates += SigningCertificate(
                                entryName = entry.name,
                                subject = cert.subjectX500Principal.name,
                                issuer = cert.issuerX500Principal.name,
                                serialNumber = cert.serialNumber.toString(16),
                                notBeforeMs = cert.notBefore.time,
                                notAfterMs = cert.notAfter.time,
                                sha1Fingerprint = fingerprint(cert.encoded, "SHA-1"),
                                sha256Fingerprint = fingerprint(cert.encoded, "SHA-256"),
                                selfSigned = cert.subjectX500Principal == cert.issuerX500Principal
                            )
                        }
                }.onFailure { warnings += "تعذر قراءة شهادة ${entry.name}: ${it.message ?: it.javaClass.simpleName}" }
            }
        }
        SignatureReport(
            certificates = certificates.distinctBy { it.sha256Fingerprint },
            hasV1Signature = hasV1,
            hasSigningBlockV2OrV3 = hasSigningBlock(file),
            warnings = warnings
        )
    }

    /**
     * The APK Signing Block sits immediately before the ZIP Central
     * Directory and ends with its 64-bit size followed by "APK Sig Block 42".
     */
    fun hasSigningBlock(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            if (length < 22 + 24) return@use false
            // Find End Of Central Directory (last 64KiB + 22).
            val tailSize = minOf(length, 65_557L).toInt()
            val tail = ByteArray(tailSize)
            raf.seek(length - tailSize)
            raf.readFully(tail)
            var eocd = -1
            for (i in tailSize - 22 downTo 0) {
                if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4b.toByte() &&
                    tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
                ) { eocd = i; break }
            }
            if (eocd < 0) return@use false
            fun u32(at: Int): Long =
                (tail[at].toLong() and 0xff) or ((tail[at + 1].toLong() and 0xff) shl 8) or
                    ((tail[at + 2].toLong() and 0xff) shl 16) or ((tail[at + 3].toLong() and 0xff) shl 24)
            val centralDirectoryOffset = u32(eocd + 16)
            if (centralDirectoryOffset < 24 || centralDirectoryOffset > length) return@use false
            // Footer: 8-byte block size + 16-byte magic, ending at CD offset.
            val footer = ByteArray(24)
            raf.seek(centralDirectoryOffset - 24)
            raf.readFully(footer)
            footer.copyOfRange(8, 24).contentEquals(SIGNING_BLOCK_MAGIC)
        }
    }.getOrDefault(false)

    private fun fingerprint(encoded: ByteArray, algorithm: String): String =
        MessageDigest.getInstance(algorithm).digest(encoded)
            .joinToString(":") { b: Byte -> "%02X".format(b.toInt() and 0xff) }
}
