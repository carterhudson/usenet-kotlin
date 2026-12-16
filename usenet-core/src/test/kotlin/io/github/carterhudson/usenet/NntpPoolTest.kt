package io.github.carterhudson.usenet

import kotlinx.coroutines.test.runTest
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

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
    }

    /** A connection to a provider that answers one BODY, then hangs up as providers do with idle connections. */
    private fun providerConnection(): NntpConnection {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            server.use {
                server.accept().use { client ->
                    val writer = client.getOutputStream()
                    writer.write("200 ready\r\n".toByteArray())
                    client.getInputStream().bufferedReader().readLine()
                    writer.write("222 body\r\ndata\r\n.\r\n".toByteArray())
                }
            }
        }
        return NntpConnection(Socket("127.0.0.1", server.localPort)).open(
            user = null,
            password = null,
        )
    }
}
