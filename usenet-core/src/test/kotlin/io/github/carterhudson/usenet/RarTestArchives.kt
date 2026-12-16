package io.github.carterhudson.usenet

import java.io.ByteArrayOutputStream

/**
 * One RAR 4 volume holding [data], a slice of [name], with [method] 0x30 meaning stored. [encrypted] sets the file's
 * flag; [encryptedHeaders] only sets the main header's, and the headers stay readable. An [unpackedSize] past 4 GB
 * makes the file header a large one, with 64-bit sizes. CRCs are left zero.
 */
internal fun rar4Volume(
    name: String,
    data: ByteArray,
    unpackedSize: Long,
    method: Int = 0x30,
    encrypted: Boolean = false,
    encryptedHeaders: Boolean = false,
): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))

    // Main archive header: CRC, type, flags, size, then 6 reserved bytes.
    val mainFlags: Byte = if (encryptedHeaders) 0x80.toByte() else 0
    out.write(byteArrayOf(0, 0, 0x73, mainFlags, 0, 13, 0, 0, 0, 0, 0, 0, 0))

    val nameBytes = name.toByteArray()
    val large = unpackedSize > 0xFFFFFFFFL
    var fileFlags = 0x8000L // data follows the header
    if (encrypted) fileFlags = fileFlags or 0x04
    if (large) fileFlags = fileFlags or 0x100
    out.write(byteArrayOf(0, 0, 0x74))
    out.writeLittleEndian(value = fileFlags, bytes = 2)
    out.writeLittleEndian(value = (if (large) 40L else 32L) + nameBytes.size, bytes = 2)
    out.writeLittleEndian(value = data.size.toLong(), bytes = 4)
    out.writeLittleEndian(value = unpackedSize, bytes = 4)
    out.write(byteArrayOf(2, 0, 0, 0, 0, 0, 0, 0, 0, 29, method.toByte()))
    out.writeLittleEndian(value = nameBytes.size.toLong(), bytes = 2)
    out.write(byteArrayOf(0x20, 0, 0, 0))
    if (large) {
        out.writeLittleEndian(value = 0, bytes = 4) // high 32 bits of the packed size
        out.writeLittleEndian(value = unpackedSize shr 32, bytes = 4)
    }
    out.write(nameBytes)
    out.write(data)

    out.write(byteArrayOf(0, 0, 0x7B, 0, 0, 7, 0))
    return out.toByteArray()
}

/**
 * One RAR 5 volume holding [data], a slice of [name], with [method] 0 meaning stored. [volumeNumber] (under 128)
 * marks it as volume of a set; null leaves the archive whole. [extraArea] (under 128 bytes) ends the file header.
 * [encryptedHeaders] puts an encryption header first; the headers after it stay readable. CRCs are left zero.
 */
internal fun rar5Volume(
    name: String,
    data: ByteArray,
    unpackedSize: Long,
    method: Int = 0,
    volumeNumber: Int? = null,
    extraArea: ByteArray = ByteArray(0),
    encryptedHeaders: Boolean = false,
): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00))

    // Encryption header: type, header flags, version, flags, KDF count, then a 16-byte salt.
    if (encryptedHeaders) out.writeRar5Header(byteArrayOf(4, 0, 0, 0, 15) + ByteArray(16))

    // Main archive header: type, header flags, archive flags (0x1 a volume, 0x2 its number follows), number.
    val mainHeader = when (volumeNumber) {
        null -> byteArrayOf(1, 0, 0)
        0 -> byteArrayOf(1, 0, 1)
        else -> byteArrayOf(1, 0, 3, volumeNumber.toByte())
    }
    out.writeRar5Header(mainHeader)

    val nameBytes = name.toByteArray()
    val fileHeader = ByteArrayOutputStream()
    fileHeader.writeVint(2) // file
    if (extraArea.isEmpty()) {
        fileHeader.writeVint(0x2) // a data area follows
    } else {
        fileHeader.writeVint(0x3) // an extra area ends the header, and a data area follows
        fileHeader.writeVint(extraArea.size.toLong())
    }
    fileHeader.writeVint(data.size.toLong())
    fileHeader.writeVint(0) // file flags
    fileHeader.writeVint(unpackedSize)
    fileHeader.writeVint(0) // attributes
    fileHeader.writeVint(method.toLong() shl 7)
    fileHeader.writeVint(0) // host OS
    fileHeader.writeVint(nameBytes.size.toLong())
    fileHeader.write(nameBytes)
    fileHeader.write(extraArea)
    out.writeRar5Header(fileHeader.toByteArray())
    out.write(data)

    out.writeRar5Header(byteArrayOf(5, 0, 0)) // end of archive
    return out.toByteArray()
}

private fun ByteArrayOutputStream.writeRar5Header(header: ByteArray) {
    write(ByteArray(4)) // CRC32
    writeVint(header.size.toLong())
    write(header)
}

internal fun ByteArrayOutputStream.writeVint(value: Long) {
    var remaining = value // unsigned, so a negative value takes ten bytes
    while (remaining !in 0..0x7F) {
        write(((remaining and 0x7F) or 0x80).toInt())
        remaining = remaining ushr 7
    }
    write(remaining.toInt())
}

private fun ByteArrayOutputStream.writeLittleEndian(
    value: Long,
    bytes: Int,
) {
    for (index in 0 until bytes) write(((value shr (8 * index)) and 0xFF).toInt())
}
