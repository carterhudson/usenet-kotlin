package io.github.carterhudson.usenet

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/** yEnc-encodes [data] as one part starting at [begin] (1-based) of a file [name] of [fileSize] bytes, CRC included. */
internal fun yencEncode(
    data: ByteArray,
    begin: Long,
    fileSize: Long,
    name: String = "a file.mkv",
): ByteArray {
    val crc = CRC32()
        .apply { update(data) }
        .value
    val out = ByteArrayOutputStream()
    out.write("=ybegin part=1 line=128 size=$fileSize name=$name\n".toByteArray())
    out.write("=ypart begin=$begin end=${begin + data.size - 1}\n".toByteArray())

    data.forEachIndexed { index, byte ->
        val value = ((byte.toInt() and 0xFF) + 42) and 0xFF
        if (value == 0 || value == 10 || value == 13 || value == '='.code) {
            out.write('='.code)
            out.write((value + 64) and 0xFF)
        } else {
            out.write(value)
        }
        if (index % 128 == 127) out.write('\n'.code)
    }

    out.write("\n=yend size=${data.size} part=1 pcrc32=${crc.toString(16)}\n".toByteArray())
    return out.toByteArray()
}
