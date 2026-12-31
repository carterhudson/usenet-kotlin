package io.github.carterhudson.usenet

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class NntpPoolTest {
    @Test
    fun `a reused connection the provider dropped is retried on a fresh one`() = runTest {
        var connects = 0
        val pool = NntpPool(
            size = 1,
            connect = {
                connects++
                providerConnection()
            },
        )

        repeat(2) {
            assertContentEquals(
                expected = "data\n".toByteArray(),
                actual = pool.use { connection -> connection.body("a@x") },
            )
        }
        assertEquals(
            expected = 2,
            actual = connects,
        )
        pool.close()
    }

    @Test
    fun `reuses the most recently used connection first`() = runTest {
        var connects = 0
        val firstBorrowed = CompletableDeferred<Unit>()
        val secondBorrowed = CompletableDeferred<Unit>()
        val releaseFirst = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val pool = NntpPool(
            size = 2,
            connect = {
                connects++
                persistentConnection(response = "conn-$connects")
            },
        )

        val first = async {
            pool.use { connection ->
                firstBorrowed.complete(Unit)
                assertTrue(releaseFirst.await(5, TimeUnit.SECONDS))
                connection.body("a@x")
            }
        }
        firstBorrowed.await()

        val second = async {
            pool.use { connection ->
                secondBorrowed.complete(Unit)
                assertTrue(releaseSecond.await(5, TimeUnit.SECONDS))
                connection.body("a@x")
            }
        }
        secondBorrowed.await()

        releaseFirst.countDown()
        assertContentEquals(
            expected = "conn-1\n".toByteArray(),
            actual = first.await(),
        )
        releaseSecond.countDown()
        assertContentEquals(
            expected = "conn-2\n".toByteArray(),
            actual = second.await(),
        )

        assertContentEquals(
            expected = "conn-2\n".toByteArray(),
            actual = pool.use { connection -> connection.body("a@x") },
        )
        assertEquals(
            expected = 2,
            actual = connects,
        )
        pool.close()
    }

    @Test
    fun `a connection idle past idleTimeout is closed on borrow and replaced`() = runTest {
        val time = TestTimeSource()
        val closedFirst = CountDownLatch(1)
        var connects = 0
        val pool = NntpPool(
            size = 1,
            connect = {
                connects++
                if (connects == 1) {
                    persistentConnection(
                        response = "first",
                        closed = closedFirst,
                    )
                } else {
                    persistentConnection(response = "second")
                }
            },
            idleTimeout = 60.seconds,
            timeSource = time,
        )

        assertContentEquals(
            expected = "first\n".toByteArray(),
            actual = pool.use { connection -> connection.body("a@x") },
        )
        time += 60.seconds
        assertContentEquals(
            expected = "second\n".toByteArray(),
            actual = pool.use { connection -> connection.body("a@x") },
        )
        assertEquals(
            expected = 2,
            actual = connects,
        )
        assertTrue(withContext(Dispatchers.IO) { closedFirst.await(5, TimeUnit.SECONDS) })
        pool.close()
    }

    @Test
    fun `expired connections at the tail are evicted when an active connection returns`() = runTest {
        val time = TestTimeSource()
        val closedFirst = CountDownLatch(1)
        var connects = 0
        val firstBorrowed = CompletableDeferred<Unit>()
        val secondBorrowed = CompletableDeferred<Unit>()
        val releaseFirst = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val pool = NntpPool(
            size = 2,
            connect = {
                connects++
                if (connects == 1) {
                    persistentConnection(
                        response = "first",
                        closed = closedFirst,
                    )
                } else {
                    persistentConnection(response = "second")
                }
            },
            idleTimeout = 60.seconds,
            timeSource = time,
        )

        val first = async {
            pool.use { connection ->
                firstBorrowed.complete(Unit)
                assertTrue(releaseFirst.await(5, TimeUnit.SECONDS))
                connection.body("a@x")
            }
        }
        firstBorrowed.await()

        val second = async {
            pool.use { connection ->
                secondBorrowed.complete(Unit)
                assertTrue(releaseSecond.await(5, TimeUnit.SECONDS))
                connection.body("a@x")
            }
        }
        secondBorrowed.await()

        releaseFirst.countDown()
        first.await()
        time += 30.seconds
        releaseSecond.countDown()
        second.await()

        time += 35.seconds
        assertEquals(
            expected = 1L,
            actual = closedFirst.count,
        )
        assertContentEquals(
            expected = "second\n".toByteArray(),
            actual = pool.use { connection -> connection.body("a@x") },
        )
        assertEquals(
            expected = 2,
            actual = connects,
        )
        assertTrue(withContext(Dispatchers.IO) { closedFirst.await(5, TimeUnit.SECONDS) })
        pool.close()
    }

    @Test
    fun `a transient connect failure is retried on a fresh attempt`() = runTest {
        var connects = 0
        val pool = NntpPool(
            size = 1,
            connect = {
                connects++
                if (connects == 1) throw IOException("handshake timed out")
                persistentConnection(response = "recovered")
            },
            maxFreshAttempts = 2,
        )

        assertContentEquals(
            expected = "recovered\n".toByteArray(),
            actual = pool.use { connection -> connection.body("a@x") },
        )
        assertEquals(
            expected = 2,
            actual = connects,
        )
        pool.close()
    }

    @Test
    fun `activeConnections and idleConnections reflect live pool usage`() = runTest {
        val borrowed = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val pool = NntpPool(
            size = 3,
            connect = { persistentConnection(response = "ok") },
        )

        assertEquals(
            expected = 3,
            actual = pool.maxConnections,
        )
        assertEquals(
            expected = 0,
            actual = pool.activeConnections,
        )
        assertEquals(
            expected = 0,
            actual = pool.idleConnections,
        )

        val job = async {
            pool.use { connection ->
                borrowed.complete(Unit)
                assertTrue(release.await(5, TimeUnit.SECONDS))
                connection.body("a@x")
            }
        }
        borrowed.await()

        assertEquals(
            expected = 1,
            actual = pool.activeConnections,
        )

        release.countDown()
        job.await()

        assertEquals(
            expected = 0,
            actual = pool.activeConnections,
        )
        assertEquals(
            expected = 1,
            actual = pool.idleConnections,
        )

        pool.close()
        assertEquals(
            expected = 0,
            actual = pool.idleConnections,
        )
    }

    @Test
    fun `idleConnections evicts and closes connections past idleTimeout`() = runTest {
        val time = TestTimeSource()
        val closed = CountDownLatch(1)
        val pool = NntpPool(
            size = 2,
            connect = {
                persistentConnection(
                    response = "ok",
                    closed = closed,
                )
            },
            idleTimeout = 60.seconds,
            timeSource = time,
        )

        pool.use { connection -> connection.body("a@x") }
        assertEquals(
            expected = 1,
            actual = pool.idleConnections,
        )

        time += 60.seconds
        assertEquals(
            expected = 0,
            actual = pool.idleConnections,
        )
        assertTrue(withContext(Dispatchers.IO) { closed.await(5, TimeUnit.SECONDS) })

        pool.close()
    }

    @Test
    fun `a fresh connection failing mid-request retries up to maxFreshAttempts`() = runTest {
        var connects = 0
        val pool = NntpPool(
            size = 1,
            connect = {
                connects++
                if (connects == 1) droppingConnection() else persistentConnection(response = "ok")
            },
            maxFreshAttempts = 2,
        )

        assertContentEquals(
            expected = "ok\n".toByteArray(),
            actual = pool.use { connection -> connection.body("a@x") },
        )
        assertEquals(
            expected = 2,
            actual = connects,
        )
        pool.close()

        var failConnects = 0
        val failingPool = NntpPool(
            size = 1,
            connect = {
                failConnects++
                droppingConnection()
            },
            maxFreshAttempts = 2,
        )

        assertFailsWith<IOException> {
            failingPool.use { connection -> connection.body("a@x") }
        }
        assertEquals(
            expected = 2,
            actual = failConnects,
        )
        failingPool.close()
    }

    @Test
    fun `a non-IOException is not retried`() = runTest {
        val closed = CountDownLatch(1)
        var connects = 0
        val pool = NntpPool(
            size = 1,
            connect = {
                connects++
                persistentConnection(closed = closed)
            },
            maxFreshAttempts = 2,
        )

        assertFailsWith<IllegalStateException> {
            pool.use { throw IllegalStateException("boom") }
        }
        assertEquals(
            expected = 1,
            actual = connects,
        )
        assertTrue(withContext(Dispatchers.IO) { closed.await(5, TimeUnit.SECONDS) })
        pool.close()
    }

    /** A connection to a provider that answers one BODY, then hangs up as providers do with idle connections. */
    private fun providerConnection(): NntpConnection = scriptConnection { reader, writer ->
        writer.write("200 ready\r\n".toByteArray())
        reader.readLine()
        writer.write("222 body\r\ndata\r\n.\r\n".toByteArray())
    }

    /** A connection that accepts login, then drops as soon as the first command arrives. */
    private fun droppingConnection(): NntpConnection = scriptConnection { reader, writer ->
        writer.write("200 ready\r\n".toByteArray())
        reader.readLine()
    }

    /**
     * A connection that answers repeated BODY commands with [response] until QUIT or disconnect, counting down
     * [closed] once the socket closes.
     */
    private fun persistentConnection(
        response: String = "data",
        closed: CountDownLatch? = null,
    ): NntpConnection = scriptConnection(closed = closed) { reader, writer ->
        writer.write("200 ready\r\n".toByteArray())
        while (true) {
            val line = reader.readLine() ?: break
            if (line == "QUIT") break
            if (line.startsWith("BODY")) writer.write("222 body\r\n$response\r\n.\r\n".toByteArray())
        }
    }

    private fun scriptConnection(
        closed: CountDownLatch? = null,
        session: (BufferedReader, OutputStream) -> Unit,
    ): NntpConnection {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            try {
                server.use {
                    server.accept().use { client ->
                        session(
                            client.getInputStream().bufferedReader(Charsets.ISO_8859_1),
                            client.getOutputStream(),
                        )
                    }
                }
            } finally {
                closed?.countDown()
            }
        }
        return NntpConnection(Socket("127.0.0.1", server.localPort)).open(
            user = null,
            password = null,
        )
    }
}
