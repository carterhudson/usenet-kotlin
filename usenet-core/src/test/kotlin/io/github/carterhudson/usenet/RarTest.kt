package io.github.carterhudson.usenet

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RarTest {
    private val data = ByteArray(40) { it.toByte() }

    @Test
    fun `a RAR4 volume locates its stored slice`() {
        val volume = rar4Volume(
            name = "Show.S01E01.mkv",
            data = data,
            unpackedSize = 100,
        )

        val entry = Rar.videoEntry(volume)!!

        assertEquals(
            expected = RarEntry(
                name = "Show.S01E01.mkv",
                dataOffset = (volume.size - 7 - data.size).toLong(),
                dataLength = 40,
                unpackedSize = 100,
                stored = true,
                encrypted = false,
            ),
            actual = entry,
        )
        assertEquals(
            expected = data.toList(),
            actual = volume
                .copyOfRange(entry.dataOffset.toInt(), (entry.dataOffset + entry.dataLength).toInt())
                .toList(),
        )
    }

    @Test
    fun `a RAR4 large file header reads sizes past 4 GB`() {
        val volume = rar4Volume(
            name = "Show.S01E01.mkv",
            data = data,
            unpackedSize = 5_000_000_000,
        )

        val entry = Rar.videoEntry(volume)!!

        assertEquals(
            expected = 5_000_000_000,
            actual = entry.unpackedSize,
        )
        assertEquals(
            expected = data.toList(),
            actual = volume
                .copyOfRange(entry.dataOffset.toInt(), (entry.dataOffset + entry.dataLength).toInt())
                .toList(),
        )
    }

    @Test
    fun `encrypted files are found in RAR4 and RAR5`() {
        val rar4 = rar4Volume(
            name = "a.mkv",
            data = data,
            unpackedSize = 40,
            encrypted = true,
        )
        // An extra-area record of 1 byte, its type: 1, encryption.
        val rar5 = rar5Volume(
            name = "a.mkv",
            data = data,
            unpackedSize = 40,
            extraArea = byteArrayOf(1, 1),
        )

        assertTrue(Rar.videoEntry(rar4)!!.encrypted)
        assertTrue(Rar.videoEntry(rar5)!!.encrypted)
        assertFalse(Rar.videoEntry(rar5Volume(name = "a.mkv", data = data, unpackedSize = 40))!!.encrypted)
    }

    @Test
    fun `a RAR5 volume locates its stored slice`() {
        val volume = rar5Volume(
            name = "Show.S01E01.mkv",
            data = data,
            unpackedSize = 100,
        )

        val entry = Rar.videoEntry(volume)!!

        assertEquals(
            expected = data.toList(),
            actual = volume
                .copyOfRange(entry.dataOffset.toInt(), (entry.dataOffset + entry.dataLength).toInt())
                .toList(),
        )
        assertEquals(
            expected = 100,
            actual = entry.unpackedSize,
        )
    }

    @Test
    fun `a RAR5 volume reads its number from the main header`() {
        fun numberOf(volumeNumber: Int?) = Rar.videoEntry(
            rar5Volume(
                name = "a.mkv",
                data = data,
                unpackedSize = 40,
                volumeNumber = volumeNumber,
            ),
        )?.volumeNumber

        assertEquals(
            expected = 0,
            actual = numberOf(0),
        )
        assertEquals(
            expected = 2,
            actual = numberOf(2),
        )
        assertNull(Rar.videoEntry(rar4Volume(name = "a.mkv", data = data, unpackedSize = 40))?.volumeNumber)
    }

    @Test
    fun `compressed volumes are not stored`() {
        assertFalse(Rar.videoEntry(rar4Volume(name = "a.mkv", data = data, unpackedSize = 40, method = 0x33))!!.stored)
        assertFalse(Rar.videoEntry(rar5Volume(name = "a.mkv", data = data, unpackedSize = 40, method = 3))!!.stored)
    }

    @Test
    fun `a volume without a video has no entry`() {
        assertNull(Rar.videoEntry(rar4Volume(name = "Show.nfo", data = data, unpackedSize = 40)))
        assertNull(Rar.videoEntry("not a rar".toByteArray()))
    }

    @Test
    fun `old style volumes past r99 go on to s00`() {
        val volumes = Rar.volumes(
            listOf(
                file(name = "Show.s00", bytes = 100),
                file(name = "Show.r99", bytes = 100),
                file(name = "Show.rar", bytes = 100),
            ),
        )

        assertEquals(
            expected = listOf("Show.rar", "Show.r99", "Show.s00"),
            actual = volumes.map { it.name },
        )
    }

    @Test
    fun `volumes of the biggest set come in order`() {
        val volumes = Rar.volumes(
            listOf(
                file(name = "Show.r01", bytes = 100),
                file(name = "Subs.rar", bytes = 5),
                file(name = "Show.rar", bytes = 100),
                file(name = "Show.par2", bytes = 1),
                file(name = "Show.r00", bytes = 100),
            ),
        )

        assertEquals(
            expected = listOf("Show.rar", "Show.r00", "Show.r01"),
            actual = volumes.map { it.name },
        )
    }

    @Test
    fun `a RAR4 header of size 0 does not loop forever`() {
        val volume = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00, 0, 0, 0x73, 0, 0, 0, 0, 0, 0, 0)

        assertNull(withinSeconds { Rar.videoEntry(volume) })
    }

    @Test
    fun `a RAR4 large file header with a negative size does not loop forever`() {
        // A file header whose 64-bit packed size is minus its own size, so the next header would be this one again.
        val name = "a.nfo".toByteArray()
        val headerSize = 40 + name.size
        val packed = -headerSize.toLong()
        val header = ByteBuffer
            .allocate(headerSize)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0)
            .put(0x74)
            .putShort(0x8100.toShort()) // data follows, sizes are 64-bit
            .putShort(headerSize.toShort())
            .putInt(packed.toInt())
            .putInt(0)
            .put(ByteArray(11))
            .putShort(name.size.toShort())
            .putInt(0)
            .putInt((packed shr 32).toInt())
            .putInt(0)
            .put(name)
            .array()
        val volume = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00) + header

        assertNull(withinSeconds { Rar.videoEntry(volume) })
    }

    @Test
    fun `a RAR5 number longer than 63 bits does not loop forever`() {
        // A header size of minus 14, as ten vint bytes, would lead back to this header's start.
        val volume = rar5HeaderOfSize(-14)

        assertNull(withinSeconds { Rar.videoEntry(volume) })
    }

    @Test
    fun `a RAR5 header size past the bytes read does not loop forever`() {
        // The header's end would overflow to Long.MIN_VALUE + 8, which reads as this header's start again.
        val volume = rar5HeaderOfSize(Long.MAX_VALUE - 12)

        assertNull(withinSeconds { Rar.videoEntry(volume) })
    }

    @Test
    fun `a RAR5 extra record past the extra area does not loop forever`() {
        // A record of 2^32 - 5 bytes ends, as an Int, where it started.
        val extraArea = ByteArrayOutputStream()
            .apply {
                writeVint((1L shl 32) - 5)
                writeVint(2)
            }
            .toByteArray()
        val volume = rar5Volume(
            name = "a.mkv",
            data = data,
            unpackedSize = 40,
            extraArea = extraArea,
        )

        assertFalse(withinSeconds { Rar.videoEntry(volume) }!!.encrypted)
    }

    /** A RAR 5 signature, then a header claiming [size] bytes, of an unknown type and no flags. */
    private fun rar5HeaderOfSize(size: Long): ByteArray = ByteArrayOutputStream()
        .apply {
            write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00))
            write(ByteArray(4)) // CRC32
            writeVint(size)
            writeVint(3)
            writeVint(0)
        }
        .toByteArray()

    private fun file(
        name: String,
        bytes: Long,
    ) = NzbFile(
        name = name,
        segments = listOf(
            NzbSegment(
                number = 1,
                encodedBytes = bytes,
                messageId = name,
            ),
        ),
    )

    /** [block]'s result, failing the test if it runs past a few seconds, as a header loop would. */
    private fun <T> withinSeconds(block: () -> T): T = CompletableFuture
        .supplyAsync(block)
        .get(
            5,
            TimeUnit.SECONDS,
        )
}
