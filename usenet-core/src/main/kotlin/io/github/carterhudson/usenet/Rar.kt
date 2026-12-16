package io.github.carterhudson.usenet

private val RAR4_SIGNATURE = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)
private val RAR5_SIGNATURE = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)

private val NEW_STYLE_VOLUME = Regex("""(?i)^(.+)\.part(\d+)\.rar$""")
private val OLD_STYLE_VOLUME = Regex("""(?i)^(.+)\.(rar|r\d{3}|[r-y]\d{2})$""")

/**
 * Just enough of RAR 4 and RAR 5 to stream a video stored (not compressed) across volumes: each volume holds one
 * contiguous slice of it, found from the file header near the volume's start.
 */
internal object Rar {
    /** The RAR set with the most data among [files], first volume first; empty if there is none. */
    fun volumes(files: List<NzbFile>): List<NzbFile> = files
        .mapNotNull { file -> volumeKey(file.name)?.let { [set, number] -> Triple(set, number, file) } }
        .groupBy { [set, _, _] -> set.lowercase() }
        .values
        .maxByOrNull { volumes -> volumes.sumOf { [_, _, file] -> file.encodedBytes } }
        ?.sortedBy { [_, number, _] -> number }
        ?.map { [_, _, file] -> file }
        .orEmpty()

    /**
     * The number in a volume's file name: "Show.part02.rar" is 2, "Show.rar" is -1, "Show.r00" is 0 and "Show.s00",
     * which follows "Show.r99", is 100.
     */
    fun volumeNumber(name: String): Int? = volumeKey(name)?.second

    /** The first video's header in a volume's leading bytes; null if they hold none, or are not RAR. */
    fun videoEntry(head: ByteArray): RarEntry? = try {
        when {
            head.startsWith(RAR5_SIGNATURE) -> rar5VideoEntry(head)
            head.startsWith(RAR4_SIGNATURE) -> rar4VideoEntry(head)
            else -> null
        }
    } catch (_: IndexOutOfBoundsException) {
        null // the header runs past the bytes we have
    } catch (_: IllegalStateException) {
        null // a RAR 5 number longer than 63 bits, so the header is broken
    }

    /** Whether a volume's headers are encrypted, hiding its file names: RAR 4 flags it, RAR 5 starts with a header. */
    fun headersEncrypted(head: ByteArray): Boolean = try {
        when {
            head.startsWith(RAR5_SIGNATURE) -> {
                val reader = VintReader(
                    bytes = head,
                    position = RAR5_SIGNATURE.size + 4, // past the header CRC32
                )
                reader.next() // header size
                reader.next() == 4L
            }
            head.startsWith(RAR4_SIGNATURE) -> {
                val mainHeader = RAR4_SIGNATURE.size
                head.u8(mainHeader + 2) == 0x73 && head.u16(mainHeader + 3) and 0x80 != 0
            }
            else -> false
        }
    } catch (_: IndexOutOfBoundsException) {
        false
    } catch (_: IllegalStateException) {
        false
    }

    private fun rar4VideoEntry(head: ByteArray): RarEntry? {
        var position = RAR4_SIGNATURE.size.toLong()

        while (position + 7 <= head.size) {
            val block = position.toInt()
            val type = head.u8(block + 2)
            val flags = head.u16(block + 3)
            val headerSize = head.u16(block + 5)
            if (headerSize < 7) return null // too short to hold itself, so reading would never move on
            var dataSize = if (flags and 0x8000 != 0) head.u32(block + 7) else 0L

            when (type) {
                0x7B -> return null // end of archive
                0x74 -> {
                    var packed = head.u32(block + 7)
                    var unpacked = head.u32(block + 11)
                    val method = head.u8(block + 25)
                    val nameSize = head.u16(block + 26)
                    var nameOffset = block + 32
                    if (flags and 0x100 != 0) {
                        packed += head.u32(block + 32) shl 32
                        unpacked += head.u32(block + 36) shl 32
                        nameOffset += 8
                    }
                    if (packed < 0 || unpacked < 0) return null // past 2^63 bytes, so the header is broken
                    // Unicode names follow the plain one after a NUL.
                    val name = String(
                        head,
                        nameOffset,
                        nameSize,
                        Charsets.ISO_8859_1,
                    ).substringBefore('\u0000')

                    if (name.isVideoName()) {
                        return RarEntry(
                            name = name,
                            dataOffset = position + headerSize,
                            dataLength = packed,
                            unpackedSize = unpacked,
                            stored = method == 0x30,
                            encrypted = flags and 0x04 != 0,
                        )
                    }
                    dataSize = packed
                }
            }

            position += headerSize + dataSize
        }
        return null
    }

    private fun rar5VideoEntry(head: ByteArray): RarEntry? {
        var position = RAR5_SIGNATURE.size.toLong()
        var volumeNumber: Int? = null

        while (position < head.size) {
            val reader = VintReader(
                bytes = head,
                position = position.toInt() + 4, // past the header CRC32
            )
            val headerSize = reader.next()
            if (headerSize > head.size - reader.position) return null // runs past the bytes we have
            val headerEnd = reader.position + headerSize
            val type = reader.next()
            val flags = reader.next()
            val extraSize = if (flags and 0x1 != 0L) reader.next() else 0L
            val dataSize = if (flags and 0x2 != 0L) reader.next() else 0L
            if (extraSize > headerSize) return null

            when (type) {
                4L, 5L -> return null // encrypted headers, or end of archive
                1L -> {
                    // The first volume leaves its number out.
                    val archiveFlags = reader.next()
                    volumeNumber = if (archiveFlags and 0x2 != 0L) reader.next().toInt() else 0
                }
                2L -> {
                    val fileFlags = reader.next()
                    val unpacked = reader.next()
                    reader.next() // attributes
                    if (fileFlags and 0x2 != 0L) reader.skip(4) // modification time
                    if (fileFlags and 0x4 != 0L) reader.skip(4) // data CRC32
                    val compression = reader.next()
                    reader.next() // host OS
                    val nameLength = reader.next().toInt()
                    val name = String(
                        head,
                        reader.position,
                        nameLength,
                        Charsets.UTF_8,
                    )

                    if (name.isVideoName()) {
                        return RarEntry(
                            name = name,
                            dataOffset = headerEnd,
                            dataLength = dataSize,
                            unpackedSize = unpacked,
                            stored = (compression shr 7) and 0x7 == 0L,
                            encrypted = hasEncryptionRecord(
                                head = head,
                                start = (headerEnd - extraSize).toInt(),
                                end = headerEnd.toInt(),
                            ),
                            volumeNumber = volumeNumber,
                        )
                    }
                }
            }

            if (dataSize > head.size - headerEnd) return null // the next header is past the bytes we have
            position = headerEnd + dataSize
        }
        return null
    }

    /** RAR 5 marks an encrypted file with an extra-area record of type 1. */
    private fun hasEncryptionRecord(
        head: ByteArray,
        start: Int,
        end: Int,
    ): Boolean {
        var recordStart = start
        while (recordStart < end) {
            val reader = VintReader(
                bytes = head,
                position = recordStart,
            )
            val size = reader.next()
            if (size > end - reader.position) return false // runs past the extra area, so it is broken
            val recordEnd = reader.position + size
            if (reader.next() == 1L) return true
            recordStart = recordEnd.toInt()
        }
        return false
    }
}

/** "Show.part01.rar" is (Show, 1); "Show.rar" is (Show, -1), "Show.r00" is (Show, 0) and "Show.s00" (Show, 100). */
private fun volumeKey(name: String): Pair<String, Int>? {
    NEW_STYLE_VOLUME.find(name)?.let { match ->
        return match.groupValues[1] to match.groupValues[2].toInt()
    }
    return OLD_STYLE_VOLUME.find(name)?.let { match ->
        val extension = match.groupValues[2].lowercase()
        val number = when {
            extension == "rar" -> -1
            extension.length == 4 -> extension.drop(1).toInt() // "r100"
            else -> (extension[0] - 'r') * 100 + extension.drop(1).toInt() // "s00" follows "r99"
        }
        match.groupValues[1] to number
    }
}

/** Reads RAR 5's variable-length integers: 7 bits a byte, low bits first, high bit set while more follow. */
private class VintReader(
    private val bytes: ByteArray,
    var position: Int,
) {
    fun next(): Long {
        var value = 0L
        var shift = 0
        while (true) {
            val byte = bytes[position++].toInt() and 0xFF
            value = value or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) return value
            shift += 7
            check(shift <= 56) { "RAR 5 number longer than 63 bits" }
        }
    }

    fun skip(count: Int) {
        position += count
    }
}

private fun ByteArray.startsWith(prefix: ByteArray) =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

private fun ByteArray.u8(index: Int) = this[index].toInt() and 0xFF

private fun ByteArray.u16(index: Int) = u8(index) or (u8(index + 1) shl 8)

private fun ByteArray.u32(index: Int) = (u16(index).toLong()) or (u16(index + 2).toLong() shl 16)
