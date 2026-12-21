package com.matheus.app.io

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Android-compatible bounded stream reader.
 * Reads no more than the requested number of bytes and leaves stream ownership
 * to the caller.
 */
object StreamCompat {
    @JvmStatic
    fun readUpTo(input: InputStream, byteLimit: Int): ByteArray {
        require(byteLimit >= 0) { "Byte limit must not be negative" }
        if (byteLimit == 0) return ByteArray(0)

        val output = ByteArrayOutputStream(minOf(byteLimit, 8192))
        val buffer = ByteArray(minOf(byteLimit, 8192))
        var remaining = byteLimit

        while (remaining > 0) {
            val count = input.read(buffer, 0, minOf(buffer.size, remaining))
            when {
                count < 0 -> break
                count == 0 -> {
                    val single = input.read()
                    if (single < 0) break
                    output.write(single)
                    remaining--
                }
                else -> {
                    output.write(buffer, 0, count)
                    remaining -= count
                }
            }
        }
        return output.toByteArray()
    }
}
