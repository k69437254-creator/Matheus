package com.matheus.app

import com.matheus.app.io.StreamCompat
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class StreamCompatTest {
    @Test
    fun readsNoMoreThanRequestedLimit() {
        val input = ByteArrayInputStream(byteArrayOf(1, 2, 3, 4, 5))
        assertArrayEquals(
            byteArrayOf(1, 2, 3),
            StreamCompat.readUpTo(input, 3)
        )
    }

    @Test
    fun returnsAvailableBytesWhenStreamEndsEarly() {
        val input = ByteArrayInputStream(byteArrayOf(7, 8))
        assertArrayEquals(
            byteArrayOf(7, 8),
            StreamCompat.readUpTo(input, 10)
        )
    }

    @Test
    fun zeroLimitReturnsEmptyArray() {
        assertArrayEquals(
            byteArrayOf(),
            StreamCompat.readUpTo(ByteArrayInputStream(byteArrayOf(1)), 0)
        )
    }
}
