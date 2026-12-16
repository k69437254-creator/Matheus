package com.matheus.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxFridaBridgeTest {
    @Test fun shellQuoteEscapesSingleQuotesWithoutExecutingThem() {
        assertEquals("'safe'", TermuxFridaBridge.shellQuote("safe"))
        assertEquals("'a'\\''b'", TermuxFridaBridge.shellQuote("a'b"))
    }

    @Test fun endpointValidationRejectsShellInjectionAndInvalidPorts() {
        TermuxFridaBridge.validateEndpoint("127.0.0.1", 27042)
        assertFalse(runCatching { TermuxFridaBridge.validateEndpoint("127.0.0.1;id", 27042) }.isSuccess)
        assertFalse(runCatching { TermuxFridaBridge.validateEndpoint("127.0.0.1", 70000) }.isSuccess)
        assertFalse(runCatching { TermuxFridaBridge.validateEndpoint("-n", 27042) }.isSuccess)
    }

    @Test fun startCommandTargetsOnlyGadgetAndDoesNotEmbedRawScript() {
        val script = "send('safe');; $(touch /tmp/not-run)"
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val command = TermuxFridaBridge.buildStartCommand("0123456789abcdef0123456789abcdef", "127.0.0.1", 27042, encoded)
        assertTrue(command.contains("-n Gadget"))
        assertTrue(command.contains("-H '127.0.0.1:27042'"))
        assertTrue(command.contains("base64 -d"))
        assertFalse(command.contains(script))
        assertFalse(command.contains(" -f "))
    }

    @Test fun sessionCommandsAcceptOnlyGeneratedHexIds() {
        assertTrue(TermuxFridaBridge.buildReadCommand("0123456789abcdef0123456789abcdef").contains("tail -n 200"))
        assertTrue(runCatching { TermuxFridaBridge.buildStopCommand("../../data") }.isFailure)
    }
}
