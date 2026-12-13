package com.matheus.app.core

import org.json.JSONTokener
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Validates RFC 8259 syntax before delegating value construction to org.json. */
object StrictJsonParser {
    fun parseBytes(bytes: ByteArray): Any {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return parse(decoder.decode(ByteBuffer.wrap(bytes)).toString())
    }

    fun parse(text: String): Any {
        Syntax(text).validate()
        val tokener = JSONTokener(text)
        val value = tokener.nextValue()
        require(tokener.nextClean() == '\u0000') { "Trailing data after JSON document" }
        return value
    }

    private class Syntax(private val input: String) {
        private var index = 0

        fun validate() {
            whitespace()
            require(index < input.length) { "Empty JSON document" }
            value(0)
            whitespace()
            require(index == input.length) { "Trailing data after JSON document" }
        }

        private fun value(depth: Int) {
            require(depth <= 128) { "JSON nesting exceeds limit" }
            require(index < input.length) { "Unexpected end of JSON" }
            when (input[index]) {
                '{' -> objectValue(depth + 1)
                '[' -> arrayValue(depth + 1)
                '"' -> stringValue()
                't' -> literal("true")
                'f' -> literal("false")
                'n' -> literal("null")
                '-', in '0'..'9' -> numberValue()
                else -> throw IllegalArgumentException("Invalid JSON token at offset $index")
            }
        }

        private fun objectValue(depth: Int) {
            index++
            whitespace()
            if (take('}')) return
            while (true) {
                require(index < input.length && input[index] == '"') { "JSON object key must be a double-quoted string" }
                stringValue()
                whitespace()
                require(take(':')) { "Missing colon in JSON object" }
                whitespace()
                value(depth)
                whitespace()
                if (take('}')) return
                require(take(',')) { "Missing comma in JSON object" }
                whitespace()
            }
        }

        private fun arrayValue(depth: Int) {
            index++
            whitespace()
            if (take(']')) return
            while (true) {
                value(depth)
                whitespace()
                if (take(']')) return
                require(take(',')) { "Missing comma in JSON array" }
                whitespace()
            }
        }

        private fun stringValue() {
            require(take('"'))
            while (index < input.length) {
                val c = input[index++]
                when {
                    c == '"' -> return
                    c == '\\' -> {
                        require(index < input.length) { "Incomplete JSON escape" }
                        when (input[index++]) {
                            '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                            'u' -> repeat(4) {
                                require(index < input.length && input[index].isHexDigit()) { "Invalid Unicode escape" }
                                index++
                            }
                            else -> throw IllegalArgumentException("Invalid JSON escape")
                        }
                    }
                    c.code < 0x20 -> throw IllegalArgumentException("Unescaped control character in JSON string")
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun numberValue() {
            take('-')
            require(index < input.length) { "Incomplete JSON number" }
            if (take('0')) {
                require(index >= input.length || input[index] !in '0'..'9') { "Leading zero in JSON number" }
            } else {
                require(input[index] in '1'..'9') { "Invalid JSON number" }
                while (index < input.length && input[index] in '0'..'9') index++
            }
            if (take('.')) {
                require(index < input.length && input[index] in '0'..'9') { "Invalid JSON fraction" }
                while (index < input.length && input[index] in '0'..'9') index++
            }
            if (index < input.length && (input[index] == 'e' || input[index] == 'E')) {
                index++
                if (index < input.length && (input[index] == '+' || input[index] == '-')) index++
                require(index < input.length && input[index] in '0'..'9') { "Invalid JSON exponent" }
                while (index < input.length && input[index] in '0'..'9') index++
            }
        }

        private fun literal(value: String) {
            require(input.regionMatches(index, value, 0, value.length)) { "Invalid JSON literal" }
            index += value.length
        }

        private fun whitespace() {
            while (index < input.length && input[index] in charArrayOf(' ', '\t', '\r', '\n')) index++
        }

        private fun take(c: Char): Boolean = if (index < input.length && input[index] == c) { index++; true } else false
        private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
    }
}
