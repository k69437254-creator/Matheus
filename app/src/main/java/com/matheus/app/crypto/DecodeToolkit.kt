package com.matheus.app.crypto

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Real, offline decode/decrypt toolbox. Every operation validates its input
 * and returns a clear failure instead of throwing into the UI.
 */
object DecodeToolkit {
    private const val MAX_INPUT_CHARS = 2 * 1024 * 1024
    private const val MAX_OUTPUT_CHARS = 2 * 1024 * 1024

    enum class Encoding { BASE64, BASE64_URL, HEX, URL, JWT, PLAIN_TEXT, UNKNOWN }

    data class DecodeStep(val encoding: Encoding, val inputPreview: String, val output: String)
    data class ChainResult(val steps: List<DecodeStep>, val finalText: String, val warnings: List<String>)
    data class JwtParts(val headerJson: String, val payloadJson: String, val signatureBase64Url: String, val algorithm: String?, val expiresAtEpochSeconds: Long?)

    private fun guard(input: String): Result<String> = when {
        input.isEmpty() -> Result.failure(IllegalArgumentException("الإدخال فارغ"))
        input.length > MAX_INPUT_CHARS -> Result.failure(IllegalArgumentException("الإدخال يتجاوز حد ${MAX_INPUT_CHARS} حرف"))
        else -> Result.success(input)
    }

    private fun textResult(bytes: ByteArray): Result<String> {
        if (bytes.size > MAX_OUTPUT_CHARS) return Result.failure(IllegalArgumentException("الناتج يتجاوز الحد الآمن"))
        val text = String(bytes, StandardCharsets.UTF_8)
        if (text.any { it.code == 0 }) return Result.failure(IllegalArgumentException("الناتج بيانات ثنائية وليس نصاً قابلاً للعرض"))
        return Result.success(text)
    }

    fun decodeBase64(input: String): Result<String> = guard(input).mapCatching {
        val clean = it.filterNot { c -> c.isWhitespace() }
        require(clean.length % 4 != 1) { "طول Base64 غير صالح" }
        val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
        textResult(Base64.getDecoder().decode(padded)).getOrThrow()
    }

    fun encodeBase64(input: String): Result<String> = guard(input).map {
        Base64.getEncoder().encodeToString(it.toByteArray(StandardCharsets.UTF_8))
    }

    fun decodeBase64Url(input: String): Result<String> = guard(input).mapCatching {
        val clean = it.trim().filterNot { c -> c.isWhitespace() }
        require(clean.length % 4 != 1) { "طول Base64URL غير صالح" }
        val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
        textResult(Base64.getUrlDecoder().decode(padded)).getOrThrow()
    }

    fun decodeHex(input: String): Result<String> = guard(input).mapCatching {
        val clean = it.trim().removePrefix("0x").removePrefix("0X").filterNot { c -> c.isWhitespace() || c == ':' || c == '-' }
        require(clean.isNotEmpty() && clean.length % 2 == 0 && clean.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' }) { "Hex غير صالح" }
        val bytes = ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        textResult(bytes).getOrThrow()
    }

    fun encodeHex(input: String): Result<String> = guard(input).map {
        it.toByteArray(StandardCharsets.UTF_8).joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
    }

    fun decodeUrl(input: String): Result<String> = guard(input).mapCatching {
        URLDecoder.decode(it, StandardCharsets.UTF_8.name())
    }

    fun encodeUrl(input: String): Result<String> = guard(input).map {
        URLEncoder.encode(it, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }

    fun rot13(input: String): Result<String> = caesar(input, 13)

    fun caesar(input: String, shift: Int): Result<String> = guard(input).map {
        val s = ((shift % 26) + 26) % 26
        it.map { c ->
            when (c) {
                in 'a'..'z' -> 'a' + (c - 'a' + s) % 26
                in 'A'..'Z' -> 'A' + (c - 'A' + s) % 26
                else -> c
            }
        }.joinToString("")
    }

    /** XORs text with a key and returns Hex, since XOR output is usually not printable text. Reverse with [xorHexWithKey]. */
    fun xorWithKey(input: String, key: String): Result<String> {
        if (key.isEmpty()) return Result.failure(IllegalArgumentException("مفتاح XOR فارغ"))
        return guard(input).map {
            val data = it.toByteArray(StandardCharsets.UTF_8)
            val keyBytes = key.toByteArray(StandardCharsets.UTF_8)
            ByteArray(data.size) { i -> (data[i].toInt() xor keyBytes[i % keyBytes.size].toInt()).toByte() }
                .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
        }
    }

    /** XOR over hex-encoded ciphertext with a text key, returning readable text. */
    fun xorHexWithKey(hexInput: String, key: String): Result<String> {
        if (key.isEmpty()) return Result.failure(IllegalArgumentException("مفتاح XOR فارغ"))
        return decodeHexBytes(hexInput).mapCatching { data ->
            val keyBytes = key.toByteArray(StandardCharsets.UTF_8)
            val out = ByteArray(data.size) { i -> (data[i].toInt() xor keyBytes[i % keyBytes.size].toInt()).toByte() }
            textResult(out).getOrThrow()
        }
    }

    fun decodeHexBytes(input: String): Result<ByteArray> = guard(input).mapCatching {
        val clean = input.trim().removePrefix("0x").removePrefix("0X").filterNot { c -> c.isWhitespace() || c == ':' || c == '-' }
        require(clean.isNotEmpty() && clean.length % 2 == 0 && clean.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' }) { "Hex غير صالح" }
        ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    fun hash(input: String, algorithm: String): Result<String> {
        val normalized = algorithm.uppercase().replace("-", "")
        val jca = when (normalized) {
            "MD5" -> "MD5"; "SHA1" -> "SHA-1"; "SHA256" -> "SHA-256"; "SHA512" -> "SHA-512"
            else -> return Result.failure(IllegalArgumentException("خوارزمية Hash غير مدعومة: $algorithm"))
        }
        return guard(input).map {
            MessageDigest.getInstance(jca).digest(it.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
        }
    }

    fun hashes(input: String): Result<Map<String, String>> = guard(input).map {
        linkedMapOf(
            "MD5" to hash(it, "MD5").getOrThrow(),
            "SHA-1" to hash(it, "SHA1").getOrThrow(),
            "SHA-256" to hash(it, "SHA256").getOrThrow(),
            "SHA-512" to hash(it, "SHA512").getOrThrow()
        )
    }

    /**
     * AES decryption with a user-supplied key/IV. Ciphertext may be Base64 or
     * Hex; key/IV may be raw UTF-8 (16/24/32 and 16 bytes) or Hex.
     * GCM expects the authentication tag appended to the ciphertext (standard).
     */
    fun aesDecrypt(cipherText: String, key: String, iv: String, mode: String = "GCM"): Result<String> {
        val normalizedMode = mode.uppercase()
        if (normalizedMode !in setOf("GCM", "CBC")) return Result.failure(IllegalArgumentException("وضع AES غير مدعوم: $mode"))
        val keyBytes = keyMaterial(key) ?: return Result.failure(IllegalArgumentException("مفتاح AES يجب أن يكون 16 أو 24 أو 32 بايت (نصاً أو Hex)"))
        if (keyBytes.size !in setOf(16, 24, 32)) return Result.failure(IllegalArgumentException("طول مفتاح AES غير صالح: ${keyBytes.size}"))
        val ivBytes = keyMaterial(iv) ?: return Result.failure(IllegalArgumentException("IV غير صالح"))
        if (ivBytes.size !in 12..16) return Result.failure(IllegalArgumentException("طول IV يجب أن يكون 12-16 بايت"))
        val cipherBytes = decodeBase64Bytes(cipherText).getOrElse { decodeHexBytes(cipherText).getOrElse { e -> return Result.failure(e) } }
        return runCatching {
            val cipher = Cipher.getInstance(if (normalizedMode == "GCM") "AES/GCM/NoPadding" else "AES/CBC/PKCS5Padding")
            val secret = SecretKeySpec(keyBytes, "AES")
            if (normalizedMode == "GCM") cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, ivBytes))
            else cipher.init(Cipher.DECRYPT_MODE, secret, IvParameterSpec(ivBytes.copyOf(16)))
            textResult(cipher.doFinal(cipherBytes)).getOrThrow()
        }.recoverCatching { throw IllegalArgumentException("فشل فك AES: تحقق من المفتاح وIV والوضع (${it.javaClass.simpleName})") }
    }

    fun aesEncrypt(plainText: String, key: String, iv: String, mode: String = "GCM"): Result<String> {
        val normalizedMode = mode.uppercase()
        if (normalizedMode !in setOf("GCM", "CBC")) return Result.failure(IllegalArgumentException("وضع AES غير مدعوم: $mode"))
        val keyBytes = keyMaterial(key) ?: return Result.failure(IllegalArgumentException("مفتاح AES غير صالح"))
        if (keyBytes.size !in setOf(16, 24, 32)) return Result.failure(IllegalArgumentException("طول مفتاح AES غير صالح"))
        val ivBytes = keyMaterial(iv) ?: return Result.failure(IllegalArgumentException("IV غير صالح"))
        if (ivBytes.size !in 12..16) return Result.failure(IllegalArgumentException("طول IV يجب أن يكون 12-16 بايت"))
        return guard(plainText).mapCatching {
            val cipher = Cipher.getInstance(if (normalizedMode == "GCM") "AES/GCM/NoPadding" else "AES/CBC/PKCS5Padding")
            val secret = SecretKeySpec(keyBytes, "AES")
            if (normalizedMode == "GCM") cipher.init(Cipher.ENCRYPT_MODE, secret, GCMParameterSpec(128, ivBytes))
            else cipher.init(Cipher.ENCRYPT_MODE, secret, IvParameterSpec(ivBytes.copyOf(16)))
            Base64.getEncoder().encodeToString(cipher.doFinal(it.toByteArray(StandardCharsets.UTF_8)))
        }
    }

    private fun keyMaterial(value: String): ByteArray? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        // Raw text of exactly a valid key/IV length wins over Hex reading.
        val raw = trimmed.toByteArray(StandardCharsets.UTF_8)
        if (raw.size in setOf(12, 16, 24, 32)) return raw
        val hex = decodeHexBytes(trimmed).getOrNull()
        if (hex != null && hex.size in setOf(12, 16, 24, 32) && trimmed.length == hex.size * 2) return hex
        return raw
    }

    private fun decodeBase64Bytes(input: String): Result<ByteArray> = guard(input).mapCatching {
        val clean = it.filterNot { c -> c.isWhitespace() }
        require(clean.length % 4 != 1) { "Base64 غير صالح" }
        Base64.getDecoder().decode(clean + "=".repeat((4 - clean.length % 4) % 4))
    }

    /** Structural JWT decode. Signature is NOT verified without the issuer key. */
    fun decodeJwt(token: String): Result<JwtParts> = guard(token).mapCatching {
        val parts = it.trim().split('.')
        require(parts.size == 3 && parts.all { p -> p.isNotEmpty() }) { "JWT يجب أن يتكون من 3 أجزاء مفصولة بنقاط" }
        val header = decodeBase64Url(parts[0]).getOrElse { e -> throw IllegalArgumentException("ترويسة JWT غير صالحة: ${e.message}") }
        val payload = decodeBase64Url(parts[1]).getOrElse { e -> throw IllegalArgumentException("حمولة JWT غير صالحة: ${e.message}") }
        require(header.trimStart().startsWith("{") && payload.trimStart().startsWith("{")) { "أجزاء JWT ليست JSON" }
        val alg = Regex(""""alg"\s*:\s*"([^"]+)"""").find(header)?.groupValues?.get(1)
        val exp = Regex(""""exp"\s*:\s*(\d+)""").find(payload)?.groupValues?.get(1)?.toLongOrNull()
        JwtParts(header, payload, parts[2], alg, exp)
    }

    fun detect(input: String): Encoding {
        val value = input.trim()
        if (value.isEmpty()) return Encoding.UNKNOWN
        if (value.split('.').size == 3 && decodeJwt(value).isSuccess) return Encoding.JWT
        if (Regex("^[0-9a-fA-F\\s:-]+$").matches(value) && value.filter { it.isLetterOrDigit() }.length >= 8 &&
            value.filter { it.isLetterOrDigit() }.length % 2 == 0 && decodeHex(value).isSuccess) return Encoding.HEX
        if (value.contains('%') && Regex("%[0-9a-fA-F]{2}").containsMatchIn(value)) return Encoding.URL
        if (Regex("^[A-Za-z0-9+/=\\s]+$").matches(value) && value.length >= 8 && decodeBase64(value).isSuccess) return Encoding.BASE64
        if (Regex("^[A-Za-z0-9_-]+={0,2}$").matches(value) && value.length >= 8 && decodeBase64Url(value).isSuccess) return Encoding.BASE64_URL
        return if (value.any { it.isLetter() }) Encoding.PLAIN_TEXT else Encoding.UNKNOWN
    }

    /** Repeatedly detects and decodes nested encodings, bounded and cycle-safe. */
    fun decodeChain(input: String, maxSteps: Int = 6): Result<ChainResult> = guard(input).mapCatching {
        require(maxSteps in 1..12) { "عدد خطوات الفك يجب أن يكون 1-12" }
        val steps = mutableListOf<DecodeStep>()
        val warnings = mutableListOf<String>()
        var current = it.trim()
        val seen = mutableSetOf(current)
        repeat(maxSteps) {
            val encoding = detect(current)
            val next = when (encoding) {
                Encoding.BASE64 -> decodeBase64(current)
                Encoding.BASE64_URL -> decodeBase64Url(current)
                Encoding.HEX -> decodeHex(current)
                Encoding.URL -> decodeUrl(current)
                Encoding.JWT -> decodeJwt(current).map { jwt -> jwt.payloadJson }
                else -> return@repeat
            }.getOrElse { e ->
                warnings += "توقف الفك عند $encoding: ${e.message}"
                return@repeat
            }
            if (next == current || next in seen) {
                warnings += "توقف الفك: الناتج مكرر"
                return@repeat
            }
            steps += DecodeStep(encoding, current.take(120), next)
            seen += next
            current = next.trim()
        }
        ChainResult(steps, current, warnings)
    }
}
