package io.github.carterhudson.usenet

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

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
    fun `volumes of the biggest set come in order`() {
        fun file(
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

    /** [block]'s result, failing the test if it runs past a few seconds, as a header loop would. */
    private fun <T> withinSeconds(block: () -> T): T = CompletableFuture
        .supplyAsync(block)
        .get(
            5,
            TimeUnit.SECONDS,
        )
}
