package io.github.carterhudson.usenet

import java.io.IOException
import java.util.zip.CRC32

private const val LF = '\n'.code.toByte()
private const val CR = '\r'.code.toByte()
private const val ESCAPE = '='.code

// Sizes and offsets are decimal; only the CRC is hex.
private val HEADER_FIELD = Regex("""\b(size|begin)=([0-9]+)\b|\b(pcrc32)=([0-9a-fA-F]+)\b""")

/** Decodes yEnc article bodies, the encoding of nearly every binary post. */
internal object Yenc {
    /** [body] is an article body with NNTP dot-stuffing already removed. Throws if the part's CRC does not match. */
    fun decode(body: ByteArray): YencPart {
        val decoded = ByteArray(body.size)
        var length = 0
        var fileSize: Long? = null
        var begin = 1L
        var expectedCrc: Long? = null
        var name: String? = null
        var lineStart = 0

        while (lineStart < body.size) {
            val lineBreak = body
                .indexOf(
                    byte = LF,
                    from = lineStart,
                )
                .takeIf { it >= 0 } ?: body.size
            val lineEnd = if (lineBreak > lineStart && body[lineBreak - 1] == CR) lineBreak - 1 else lineBreak

            if (body.isHeaderLine(lineStart, lineEnd)) {
                val line = String(
                    body,
                    lineStart,
                    lineEnd - lineStart,
                    Charsets.ISO_8859_1,
                )
                val fields = headerFields(line)
                if (name == null && line.contains(" name=")) name = line.substringAfter(" name=").trim()
                fields["size"]?.let { if (fileSize == null) fileSize = it.toLong() }
                fields["begin"]?.let { begin = it.toLong() }
                fields["pcrc32"]?.let { expectedCrc = it.toLong(16) }
            } else {
                var index = lineStart
                while (index < lineEnd) {
                    var value = body[index].toInt() and 0xFF
                    if (value == ESCAPE && index + 1 < lineEnd) {
                        index++
                        value = (body[index].toInt() and 0xFF) - 64
                    }
                    decoded[length++] = (value - 42).toByte()
                    index++
                }
            }

            lineStart = lineBreak + 1
        }

        val data = decoded.copyOf(length)
        expectedCrc?.let { expected ->
            val actual = CRC32()
                .apply { update(data) }
                .value
            if (actual != expected) throw IOException("yEnc part CRC mismatch")
        }

        return YencPart(
            offset = begin - 1,
            fileSize = fileSize ?: throw IOException("Article is not yEnc encoded"),
            data = data,
            name = name,
        )
    }
}

/** "=ybegin", "=ypart" and "=yend" lines. Escaped data never starts with "=y": yEnc escapes only critical bytes. */
private fun ByteArray.isHeaderLine(
    start: Int,
    end: Int,
) = end - start >= 2 && this[start] == ESCAPE.toByte() && this[start + 1] == 'y'.code.toByte()

private fun headerFields(line: String): Map<String, String> = HEADER_FIELD
    .findAll(line.substringBefore(" name="))
    .associate { match ->
        val groups = match.groupValues
        if (groups[1].isNotEmpty()) groups[1] to groups[2] else groups[3] to groups[4]
    }

private fun ByteArray.indexOf(
    byte: Byte,
    from: Int,
): Int {
    for (index in from until size) if (this[index] == byte) return index
    return -1
}
