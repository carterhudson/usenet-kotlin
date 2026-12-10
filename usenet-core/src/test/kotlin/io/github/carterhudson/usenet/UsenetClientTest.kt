package io.github.carterhudson.usenet

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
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
    fun `a range across RAR volumes streams the right bytes`() = runTest {
        // The 250-byte video stored in two RAR 4 volumes of 130 and 120 bytes, each posted as 100-byte articles.
        val volumes = listOf(
            "Show.rar" to rar4Volume(name = "Show.S01E01.mkv", data = video.copyOfRange(0, 130), unpackedSize = 250),
            "Show.r00" to rar4Volume(name = "Show.S01E01.mkv", data = video.copyOfRange(130, 250), unpackedSize = 250),
        )
        val rarArticles = mutableMapOf<String, ByteArray>()
        val files = volumes.map { [name, bytes] ->
            val segments = (0 until bytes.size step 100).mapIndexed { index, start ->
                val messageId = "$name-$index@test"
                rarArticles[messageId] = yencEncode(
                    data = bytes.copyOfRange(start, minOf(start + 100, bytes.size)),
                    begin = start + 1L,
                    fileSize = bytes.size.toLong(),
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
                    connect = { providerConnection(rarArticles) },
                ),
            ),
            healthSample = 20,
            readAhead = 8,
        )

        val opened = client.open(Nzb(files))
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
        val client = UsenetClient(
            pools = listOf(
                NntpPool(
                    size = 4,
                    connect = { providerConnection(articles - "part1@test") },
                ),
                NntpPool(
                    size = 4,
                    connect = { providerConnection(articles.filterKeys { it == "part1@test" }) },
                ),
            ),
            healthSample = 20,
            readAhead = 8,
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
