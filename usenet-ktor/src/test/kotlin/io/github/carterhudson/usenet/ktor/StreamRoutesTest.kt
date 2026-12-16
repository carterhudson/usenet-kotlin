package io.github.carterhudson.usenet.ktor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamRoutesTest {
    @Test
    fun `range headers parse`() {
        assertEquals(
            expected = 0L..249L,
            actual = parseRange(header = "bytes=0-", size = 250),
        )
        assertEquals(
            expected = 200L..249L,
            actual = parseRange(header = "bytes=-50", size = 250),
        )
        assertEquals(
            expected = 10L..249L,
            actual = parseRange(header = "bytes=10-9999", size = 250),
        )
    }

    @Test
    fun `ranges that miss the file are not satisfiable`() {
        fun outside(
            header: String,
            size: Long,
        ): Boolean {
            val range = parseRange(
                header = header,
                size = size,
            ) ?: (0 until size)
            return outsideFile(
                start = range.first,
                end = range.last,
                size = size,
            )
        }

        assertTrue(outside(header = "bytes=300-", size = 250))
        assertTrue(outside(header = "bytes=250-260", size = 250))
        assertTrue(outside(header = "bytes=-0", size = 250))
        assertTrue(outside(header = "bytes=0-", size = 0))
        assertFalse(outside(header = "bytes=249-", size = 250))
        assertFalse(outside(header = "bytes=-500", size = 250))
    }
}
