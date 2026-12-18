package io.github.carterhudson.usenet

import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class NntpConnectionTest {
    @Test
    fun `logs in reads bodies and checks articles`() {
        val server = ServerSocket(0)
        val received = mutableListOf<String>()
        thread {
            server.accept().use { client ->
                val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val writer = client.getOutputStream()
                fun reply(text: String) = writer.write(text.toByteArray(Charsets.ISO_8859_1))

                reply("200 welcome\r\n")
                while (true) {
                    val line = reader.readLine() ?: break
                    received += line
                    when {
                        line.startsWith("AUTHINFO USER") -> reply("381 password\r\n")
                        line.startsWith("AUTHINFO PASS") -> reply("281 ok\r\n")
                        line == "BODY <a@x>" -> reply("222 body\r\nfirst\r\n..dotted\r\n.\r\n")
                        line == "STAT <a@x>" -> reply("223 exists\r\n")
                        line == "STAT <gone@x>" -> reply("430 no such article\r\n")
                        line == "QUIT" -> break
                    }
                }
            }
        }

        val connection = NntpConnection(Socket("127.0.0.1", server.localPort)).open(
            user = "me",
            password = "secret",
        )

        assertContentEquals(
            expected = "first\n.dotted\n".toByteArray(),
            actual = connection.body("a@x"),
        )
        assertTrue(connection.has("a@x"))
        assertFalse(connection.has("gone@x"))
        connection.close()
        assertEquals(
            expected = "AUTHINFO USER me",
            actual = received.first(),
        )
    }

    @Test
    fun `a refused login closes the socket`() {
        val server = ServerSocket(0)
        var afterRefusal = 0
        val provider = thread {
            server.accept().use { client ->
                client.soTimeout = 5_000
                client.getOutputStream().write("502 go away\r\n".toByteArray())
                // A socket left open blocks here until the timeout.
                afterRefusal = client.getInputStream().read()
            }
        }

        assertFailsWith<IOException> {
            NntpConnection.connect(
                NntpServer(
                    host = "127.0.0.1",
                    port = server.localPort,
                    tls = false,
                ),
            )
        }
        provider.join()

        assertEquals(
            expected = -1,
            actual = afterRefusal,
        )
        server.close()
    }

    @Test
    fun `a provider asking for a password gets none when none is set`() {
        val server = ServerSocket(0)
        val received = mutableListOf<String>()
        thread(isDaemon = true) {
            server.accept().use { client ->
                val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val writer = client.getOutputStream()
                writer.write("200 welcome\r\n".toByteArray())
                while (true) {
                    val line = reader.readLine() ?: break
                    received += line
                    val reply = if (line.startsWith("AUTHINFO USER")) "381 password\r\n" else "281 ok\r\n"
                    writer.write(reply.toByteArray())
                }
            }
        }

        assertFailsWith<IOException> {
            NntpConnection(Socket("127.0.0.1", server.localPort)).open(
                user = "me",
                password = null,
            )
        }
        assertEquals(
            expected = listOf("AUTHINFO USER me"),
            actual = received,
        )
        server.close()
    }

    @Test
    fun `TLS checks that the certificate names the server's host`() {
        val server = ServerSocket(0)

        val socket = openSocket(
            server = NntpServer(
                host = "localhost",
                port = server.localPort,
                tls = true,
            ),
            connectTimeout = 5.seconds,
        )

        assertIs<SSLSocket>(socket)
        assertEquals(
            expected = "HTTPS",
            actual = socket.sslParameters.endpointIdentificationAlgorithm,
        )
        socket.close()
        server.close()
    }

    @Test
    fun `greeting and login time out after connectTimeout`() {
        val server = ServerSocket(0)
        var afterTimeout = 0
        val provider = thread(isDaemon = true) {
            server.accept().use { client ->
                client.soTimeout = 5_000
                afterTimeout = client.getInputStream().read()
            }
        }

        assertFailsWith<SocketTimeoutException> {
            NntpConnection.connect(
                server = NntpServer(
                    host = "127.0.0.1",
                    port = server.localPort,
                    tls = false,
                ),
                connectTimeout = 100.milliseconds,
                readTimeout = 5.seconds,
            )
        }
        provider.join()

        assertEquals(
            expected = -1,
            actual = afterTimeout,
        )
        server.close()
    }

    @Test
    fun `article read times out after readTimeout once logged in`() {
        val server = ServerSocket(0)
        val provider = thread(isDaemon = true) {
            server.accept().use { client ->
                client.soTimeout = 5_000
                val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                client.getOutputStream().write("200 ready\r\n".toByteArray())
                reader.readLine()
                // Hold the socket open without answering BODY until the client disconnects.
                reader.read()
            }
        }

        val connection = NntpConnection.connect(
            server = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
            ),
            connectTimeout = 5.seconds,
            readTimeout = 100.milliseconds,
        )

        assertFailsWith<SocketTimeoutException> {
            connection.body("a@x")
        }
        connection.abort()
        provider.join()
        server.close()
    }

    @Test
    fun `abort closes the socket without sending QUIT`() {
        val server = ServerSocket(0)
        var received: String? = "unexpected"
        val provider = thread(isDaemon = true) {
            server.accept().use { client ->
                client.soTimeout = 5_000
                client.getOutputStream().write("200 ready\r\n".toByteArray())
                received = client.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine()
            }
        }

        val connection = NntpConnection(Socket("127.0.0.1", server.localPort)).open(
            user = null,
            password = null,
        )
        connection.abort()
        provider.join()

        assertEquals(
            expected = null,
            actual = received,
        )
        server.close()
    }
}
