package io.github.carterhudson.usenet

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class YencTest {
    // Every byte value, so the escaped ones (NUL, LF, CR, '=') are covered.
    private val original = ByteArray(600) { it.toByte() }

    @Test
    fun `a part decodes to its bytes and offset`() {
        val part = Yenc.decode(
            yencEncode(
                data = original,
                begin = 1_001,
                fileSize = 5_000,
            ),
        )

        assertContentEquals(
            expected = original,
            actual = part.data,
        )
        assertEquals(
            expected = 1_000,
            actual = part.offset,
        )
        assertEquals(
            expected = "a file.mkv",
            actual = part.name,
        )
        assertEquals(
            expected = 5_000,
            actual = part.fileSize,
        )
    }

    @Test
    fun `a size that is not decimal is rejected as not yEnc`() {
        // Both the begin and end lines carry size=600.
        val body = yencEncode(
            data = original,
            begin = 1,
            fileSize = 600,
        )
            .toString(Charsets.ISO_8859_1)
            .replace(
                oldValue = "size=600",
                newValue = "size=fa",
            )
            .toByteArray(Charsets.ISO_8859_1)

        assertFailsWith<IOException> { Yenc.decode(body) }
    }

    @Test
    fun `a corrupt part is rejected`() {
        val body = yencEncode(
            data = original,
            begin = 1,
            fileSize = 600,
        )
        val middle = body.size / 2 // inside the data, past the header lines
        body[middle] = (body[middle] + 1).toByte()

        assertFailsWith<IOException> { Yenc.decode(body) }
    }
}
