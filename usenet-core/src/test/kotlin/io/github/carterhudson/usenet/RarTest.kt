package io.github.carterhudson.usenet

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
}
