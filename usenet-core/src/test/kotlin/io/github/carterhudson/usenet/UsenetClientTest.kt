package io.github.carterhudson.usenet

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class UsenetClientTest {
    // 250 bytes posted as three articles of 100, 100 and 50.
    private val video = ByteArray(250) { (it * 7).toByte() }
    private val articles = (0 until 3).associate { index ->
        val start = index * 100
        val end = minOf(start + 100, video.size)
        "part$index@test" to yencEncode(
            data = video.copyOfRange(start, end),
            begin = start + 1L,
            fileSize = video.size.toLong(),
        )
    }
    private val part1Only = articles.filterKeys { it == "part1@test" }
    private val nzb = Nzb(
        listOf(
            NzbFile(
                name = "Show.S01E01.mkv",
                segments = articles.keys.mapIndexed { index, messageId ->
                    NzbSegment(
                        number = index + 1,
                        encodedBytes = 100,
                        messageId = messageId,
                    )
                },
            ),
        ),
    )

    @Test
    fun `a range across articles streams the right bytes`() = runTest {
        val client = UsenetClient(
            pools = listOf(
                NntpPool(
                    size = 4,
                    connect = { providerConnection(articles) },
                ),
            ),
            healthSample = 20,
            readAhead = 8,
        )

        val opened = client.open(nzb)
        assertIs<OpenResult.Ready>(opened)
        val file = opened.file
        assertEquals(
            expected = 250,
            actual = file.size,
        )

        val bytes = client
            .bytes(
                file = file,
                range = 150L..230L,
            )
            .toList()

        assertContentEquals(
            expected = video.copyOfRange(150, 231),
            actual = bytes.reduce { all, next -> all + next },
        )
    }

    @Test
    fun `a range to Long's maximum streams the rest of the file`() = runTest {
        val client = clientServing(articles)
        val opened = client.open(nzb)
        assertIs<OpenResult.Ready>(opened)

        val bytes = client
            .bytes(
                file = opened.file,
                range = 100L..Long.MAX_VALUE,
            )
            .toList()

        assertContentEquals(
            expected = video.copyOfRange(100, 250),
            actual = bytes.reduce { all, next -> all + next },
        )
    }

    @Test
    fun `a range across RAR volumes streams the right bytes`() = runTest {
        // The 250-byte video stored in two RAR 4 volumes of 130 and 120 bytes, each posted as 100-byte articles.
        val [client, nzb] = postedVolumes(
            "Show.rar" to rar4Volume(name = "Show.S01E01.mkv", data = video.copyOfRange(0, 130), unpackedSize = 250),
            "Show.r00" to rar4Volume(name = "Show.S01E01.mkv", data = video.copyOfRange(130, 250), unpackedSize = 250),
        )

        val opened = client.open(nzb)
        assertIs<OpenResult.Ready>(opened)
        val file = opened.file
        assertEquals(
            expected = 250,
            actual = file.size,
        )

        val bytes = client
            .bytes(
                file = file,
                range = 100L..249L,
            )
            .toList()

        assertContentEquals(
            expected = video.copyOfRange(100, 250),
            actual = bytes.reduce { all, next -> all + next },
        )
    }

    @Test
    fun `RAR5 volumes stream in their own order when the subjects list them wrong`() = runTest {
        fun volume(
            number: Int,
            range: IntRange,
        ) = rar5Volume(
            name = "Show.S01E01.mkv",
            data = video.copyOfRange(range.first, range.last + 1),
            unpackedSize = 250,
            volumeNumber = number,
        )

        val [client, nzb] = postedVolumes(
            "Show.part1.rar" to volume(number = 0, range = 0..99),
            "Show.part2.rar" to volume(number = 2, range = 180..249),
            "Show.part3.rar" to volume(number = 1, range = 100..179),
        )

        assertContentEquals(
            expected = video,
            actual = client.wholeVideo(nzb),
        )
    }

    @Test
    fun `RAR4 volumes stream in their yEnc names' order when the subjects list them wrong`() = runTest {
        fun volume(range: IntRange) = rar4Volume(
            name = "Show.S01E01.mkv",
            data = video.copyOfRange(range.first, range.last + 1),
            unpackedSize = 250,
        )

        val [client, nzb] = postedVolumes(
            "Show.part1.rar" to volume(0..99),
            "Show.part2.rar" to volume(180..249),
            "Show.part3.rar" to volume(100..179),
            yencNames = listOf("Show.part1.rar", "Show.part3.rar", "Show.part2.rar"),
        )

        assertContentEquals(
            expected = video,
            actual = client.wholeVideo(nzb),
        )
    }

    @Test
    fun `RAR4 volumes keep the subjects' order when their yEnc names carry no number`() = runTest {
        fun volume(range: IntRange) = rar4Volume(
            name = "Show.S01E01.mkv",
            data = video.copyOfRange(range.first, range.last + 1),
            unpackedSize = 250,
        )

        val [client, nzb] = postedVolumes(
            "Show.part1.rar" to volume(0..99),
            "Show.part2.rar" to volume(100..179),
            "Show.part3.rar" to volume(180..249),
            yencNames = listOf("a1b2c3", "d4e5f6", "g7h8i9"),
        )

        assertContentEquals(
            expected = video,
            actual = client.wholeVideo(nzb),
        )
    }

    @Test
    fun `volumes whose numbers skip are dead`() = runTest {
        fun volume(
            number: Int,
            range: IntRange,
        ) = rar5Volume(
            name = "Show.S01E01.mkv",
            data = video.copyOfRange(range.first, range.last + 1),
            unpackedSize = 250,
            volumeNumber = number,
        )

        val [client, nzb] = postedVolumes(
            "Show.part1.rar" to volume(number = 0, range = 0..129),
            "Show.part2.rar" to volume(number = 2, range = 130..249),
        )

        assertEquals(
            expected = OpenResult.Dead(DeadReason.UnknownVolumeOrder),
            actual = client.open(nzb),
        )
    }

    @Test
    fun `volumes with encrypted headers are reported encrypted`() = runTest {
        val volumes = listOf(
            rar4Volume(name = "Show.S01E01.mkv", data = video, unpackedSize = 250, encryptedHeaders = true),
            rar5Volume(name = "Show.S01E01.mkv", data = video, unpackedSize = 250, encryptedHeaders = true),
        )

        for (volume in volumes) {
            val [client, nzb] = postedVolumes("Show.rar" to volume)
            assertEquals(
                expected = OpenResult.Dead(DeadReason.EncryptedRar),
                actual = client.open(nzb),
            )
        }
    }

    @Test
    fun `a RAR set beats a smaller plain sample`() = runTest {
        val [client, nzb] = postedVolumes(
            "Show.rar" to rar4Volume(name = "Show.S01E01.mkv", data = video.copyOfRange(0, 130), unpackedSize = 250),
            "Show.r00" to rar4Volume(name = "Show.S01E01.mkv", data = video.copyOfRange(130, 250), unpackedSize = 250),
            "Show.sample.mkv" to video.copyOfRange(0, 40),
        )

        assertContentEquals(
            expected = video,
            actual = client.wholeVideo(nzb),
        )
    }

    @Test
    fun `a volume listed without articles is left out`() = runTest {
        val [client, nzb] = postedVolumes(
            "Show.rar" to rar4Volume(name = "Show.S01E01.mkv", data = video.copyOfRange(0, 130), unpackedSize = 250),
            "Show.r00" to rar4Volume(name = "Show.S01E01.mkv", data = video.copyOfRange(130, 250), unpackedSize = 250),
        )
        val withEmptyVolume = Nzb(
            nzb.files + NzbFile(
                name = "Show.r01",
                segments = emptyList(),
            ),
        )

        assertContentEquals(
            expected = video,
            actual = client.wholeVideo(withEmptyVolume),
        )
    }

    @Test
    fun `a release missing an article is dead`() = runTest {
        val client = UsenetClient(
            pools = listOf(
                NntpPool(
                    size = 4,
                    connect = { providerConnection(articles - "part1@test") },
                ),
            ),
            healthSample = 20,
            readAhead = 8,
        )

        assertEquals(
            expected = OpenResult.Dead(DeadReason.MissingArticles),
            actual = client.open(nzb),
        )
    }

    @Test
    fun `an article missing from the server comes from the fallback`() = runTest {
        // The server lost part1; the fallback has only part1, so every other article must still come from the server.
        val client = clientServing(
            articles - "part1@test",
            part1Only,
        )

        val opened = client.open(nzb)
        assertIs<OpenResult.Ready>(opened)
        val bytes = client.bytes(opened.file).toList()

        assertContentEquals(
            expected = video,
            actual = bytes.reduce { all, next -> all + next },
        )
        assertEquals(
            expected = listOf(1L),
            actual = client.articlesFromFallbacks(),
        )
        assertEquals(
            expected = listOf(part1Only.getValue("part1@test").size.toLong()),
            actual = client.bytesFromFallbacks(),
        )

        val stats = client.poolStats()
        assertEquals(
            expected = 2,
            actual = stats.size,
        )
        assertEquals(
            expected = 3L,
            actual = stats[0].articles,
        )
        assertEquals(
            expected = (articles.getValue("part0@test").size * 2 + articles.getValue("part2@test").size).toLong(),
            actual = stats[0].bytes,
        )
        assertEquals(
            expected = 1L,
            actual = stats[1].articles,
        )
        assertEquals(
            expected = part1Only.getValue("part1@test").size.toLong(),
            actual = stats[1].bytes,
        )
    }

    @Test
    fun `a disallowed fallback is skipped during health checks and downloads`() = runTest {
        val client = clientServing(
            articles - "part1@test",
            part1Only,
            fallbackAllowed = { false },
        )

        assertIs<OpenResult.Unavailable>(client.open(nzb))
        assertEquals(
            expected = listOf(0L),
            actual = client.articlesFromFallbacks(),
        )
        assertEquals(
            expected = listOf(0L),
            actual = client.bytesFromFallbacks(),
        )
    }

    @Test
    fun `a fallback disallowed mid-stream throws IOException during download without marking dead`() = runTest {
        var allowed = true
        val client = clientServing(
            articles - "part1@test",
            part1Only,
            fallbackAllowed = { allowed },
        )

        val opened = client.open(nzb)
        assertIs<OpenResult.Ready>(opened)

        // Cap reached after open() succeeded, before part1 is downloaded.
        allowed = false
        assertFailsWith<IOException> { client.bytes(opened.file).toList() }
        assertEquals(
            expected = listOf(0L),
            actual = client.articlesFromFallbacks(),
        )
    }

    @Test
    fun `a disallowed first fallback falls through to the next allowed fallback`() = runTest {
        val client = clientServing(
            articles - "part1@test",
            part1Only,
            part1Only,
            fallbackAllowed = { fallbackIndex -> fallbackIndex != 0 },
        )

        val opened = client.open(nzb)
        assertIs<OpenResult.Ready>(opened)
        val bytes = client.bytes(opened.file).toList()

        assertContentEquals(
            expected = video,
            actual = bytes.reduce { all, next -> all + next },
        )
        assertEquals(
            expected = listOf(0L, 1L),
            actual = client.articlesFromFallbacks(),
        )
        assertEquals(
            expected = listOf(0L, part1Only.getValue("part1@test").size.toLong()),
            actual = client.bytesFromFallbacks(),
        )
    }

    @Test
    fun `an NZB that leaves out an article is dead`() = runTest {
        val file = nzb.files.single()
        val gapped = Nzb(listOf(file.copy(segments = file.segments - file.segments[1])))

        assertEquals(
            expected = OpenResult.Dead(
                DeadReason.Incomplete(
                    haveBytes = 200,
                    needBytes = 250,
                ),
            ),
            actual = clientServing(articles).open(gapped),
        )
    }

    @Test
    fun `an empty first article is dead`() = runTest {
        val emptyFirst = yencEncode(
            data = ByteArray(0),
            begin = 1,
            fileSize = 250,
        )

        assertEquals(
            expected = OpenResult.Dead(
                DeadReason.Incomplete(
                    haveBytes = 0,
                    needBytes = 250,
                ),
            ),
            actual = clientServing(articles + ("part0@test" to emptyFirst)).open(nzb),
        )
    }

    @Test
    fun `a short article fails the read with an IOException`() = runTest {
        val shortSecond = yencEncode(
            data = video.copyOfRange(100, 160),
            begin = 101,
            fileSize = 250,
        )
        val client = clientServing(articles + ("part1@test" to shortSecond))
        val opened = client.open(nzb)
        assertIs<OpenResult.Ready>(opened)

        assertFailsWith<IOException> { client.bytes(opened.file).toList() }
    }

    private fun clientServing(
        vararg providers: Map<String, ByteArray>,
        fallbackAllowed: (Int) -> Boolean = { true },
    ) = UsenetClient(
        pools = providers.map { articles ->
            NntpPool(
                size = 4,
                connect = { providerConnection(articles) },
            )
        },
        healthSample = 20,
        readAhead = 8,
        fallbackAllowed = fallbackAllowed,
    )

    /**
     * Posts each (subject name, bytes) volume as 100-byte articles, its yEnc header naming it [yencNames] or else its
     * subject name, and a client that serves them.
     */
    private fun postedVolumes(
        vararg volumes: Pair<String, ByteArray>,
        yencNames: List<String> = volumes.map { [name, _] -> name },
    ): Pair<UsenetClient, Nzb> {
        val articles = mutableMapOf<String, ByteArray>()
        val files = volumes.mapIndexed { volumeIndex, [name, bytes] ->
            val segments = (0 until bytes.size step 100).mapIndexed { index, start ->
                val messageId = "$name-$index@test"
                articles[messageId] = yencEncode(
                    data = bytes.copyOfRange(start, minOf(start + 100, bytes.size)),
                    begin = start + 1L,
                    fileSize = bytes.size.toLong(),
                    name = yencNames[volumeIndex],
                )
                NzbSegment(
                    number = index + 1,
                    encodedBytes = 100,
                    messageId = messageId,
                )
            }
            NzbFile(
                name = name,
                segments = segments,
            )
        }
        val client = UsenetClient(
            pools = listOf(
                NntpPool(
                    size = 4,
                    connect = { providerConnection(articles) },
                ),
            ),
            healthSample = 20,
            readAhead = 8,
        )
        return client to Nzb(files)
    }

    private suspend fun UsenetClient.wholeVideo(nzb: Nzb): ByteArray {
        val opened = open(nzb)
        assertIs<OpenResult.Ready>(opened)
        return bytes(opened.file)
            .toList()
            .reduce { all, next -> all + next }
    }

    private fun providerConnection(articles: Map<String, ByteArray>): NntpConnection =
        NntpConnection(Socket("127.0.0.1", fakeProvider(articles))).open(
            user = null,
            password = null,
        )

    /** Serves [articles] on one connection; STAT and BODY only. Returns its port. */
    private fun fakeProvider(articles: Map<String, ByteArray> = this.articles): Int {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            server.accept().use { client ->
                val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val writer = client.getOutputStream()
                writer.write("200 ready\r\n".toByteArray())
                while (true) {
                    val line = reader.readLine() ?: break
                    val messageId = line.substringAfter('<').substringBefore('>')
                    val article = articles[messageId]
                    when {
                        line == "QUIT" -> break
                        article == null -> writer.write("430 no such article\r\n".toByteArray())
                        line.startsWith("STAT") -> writer.write("223 exists\r\n".toByteArray())
                        line.startsWith("BODY") -> {
                            writer.write("222 body\r\n".toByteArray())
                            // Dot-stuff lines that start with a dot, as a real server does.
                            article
                                .toString(Charsets.ISO_8859_1)
                                .trimEnd('\n')
                                .split('\n')
                                .forEach { articleLine ->
                                    val stuffed = if (articleLine.startsWith(".")) ".$articleLine" else articleLine
                                    writer.write("$stuffed\r\n".toByteArray(Charsets.ISO_8859_1))
                                }
                            writer.write(".\r\n".toByteArray())
                        }
                    }
                }
            }
            server.close()
        }
        return server.localPort
    }
}
