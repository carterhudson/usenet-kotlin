package io.github.carterhudson.usenet.ktor

import kotlin.test.Test
import kotlin.test.assertEquals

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
}
