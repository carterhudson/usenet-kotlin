package io.github.carterhudson.usenet

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class NntpProbeTest {
    @Test
    fun `probe authenticates with 200 greeting, 381 password prompt, and 281 accept`() = runBlocking<Unit> {
        withNntpServer { reader, writer ->
            writer.send("200 News ready")
            assertEquals(
                expected = "AUTHINFO USER alice",
                actual = reader.readLine(),
            )
            writer.send("381 Password required")
            assertEquals(
                expected = "AUTHINFO PASS secret-password",
                actual = reader.readLine(),
            )
            writer.send("281 Authentication accepted")
            assertEquals(
                expected = "QUIT",
                actual = reader.readLine(),
            )
            writer.send("205 Closing")
        }.use { server ->
            val result = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
                username = "alice",
                password = "secret-password",
            ).probe(
                timeout = 2.seconds,
                ioDispatcher = Dispatchers.IO,
            )
            val connected = assertIs<NntpProbeResult.Connected>(result)
            assertFalse(connected.tls)
            assertTrue(connected.authenticated)
            assertEquals(
                expected = "200 News ready",
                actual = connected.greeting,
            )
        }
    }

    @Test
    fun `probe returns AuthenticationFailed with raw reply on 481`() = runBlocking<Unit> {
        withNntpServer { reader, writer ->
            writer.send("200 News ready")
            assertEquals(
                expected = "AUTHINFO USER alice",
                actual = reader.readLine(),
            )
            writer.send("381 Password required")
            assertEquals(
                expected = "AUTHINFO PASS wrong-password",
                actual = reader.readLine(),
            )
            writer.send("481 Bad password")
            reader.readLine()
        }.use { server ->
            val result = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
                username = "alice",
                password = "wrong-password",
            ).probe(
                timeout = 2.seconds,
                ioDispatcher = Dispatchers.IO,
            )
            val failed = assertIs<NntpProbeResult.Failed>(result)
            val reason = assertIs<NntpProbeFailure.AuthenticationFailed>(failed.reason)
            assertEquals(
                expected = "481 Bad password",
                actual = reason.reply,
            )
        }
    }

    @Test
    fun `probe returns PasswordRequired when server responds 381 without password`() = runBlocking<Unit> {
        withNntpServer { reader, writer ->
            writer.send("201 No posting")
            assertEquals(
                expected = "AUTHINFO USER alice",
                actual = reader.readLine(),
            )
            writer.send("381 Password required")
            reader.readLine()
        }.use { server ->
            val result = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
                username = "alice",
                password = null,
            ).probe(
                timeout = 2.seconds,
                ioDispatcher = Dispatchers.IO,
            )
            val failed = assertIs<NntpProbeResult.Failed>(result)
            assertIs<NntpProbeFailure.PasswordRequired>(failed.reason)
        }
    }

    @Test
    fun `probe accepts 281 directly after AUTHINFO USER`() = runBlocking<Unit> {
        withNntpServer { reader, writer ->
            writer.send("200 News ready")
            assertEquals(
                expected = "AUTHINFO USER tokenuser",
                actual = reader.readLine(),
            )
            writer.send("281 Ok")
            assertEquals(
                expected = "QUIT",
                actual = reader.readLine(),
            )
        }.use { server ->
            val result = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
                username = "tokenuser",
                password = null,
            ).probe(
                timeout = 2.seconds,
                ioDispatcher = Dispatchers.IO,
            )
            val connected = assertIs<NntpProbeResult.Connected>(result)
            assertTrue(connected.authenticated)
        }
    }

    @Test
    fun `probe returns UnexpectedGreeting on non-200 greeting`() = runBlocking<Unit> {
        withNntpServer { _, writer ->
            writer.send("502 Service unavailable")
        }.use { server ->
            val result = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
            ).probe(timeout = 2.seconds)
            val failed = assertIs<NntpProbeResult.Failed>(result)
            val reason = assertIs<NntpProbeFailure.UnexpectedGreeting>(failed.reason)
            assertEquals(
                expected = "502 Service unavailable",
                actual = reason.reply,
            )
        }
    }

    @Test
    fun `probe reports ConnectionClosed at greeting, authentication, and password stages`() = runBlocking<Unit> {
        withNntpServer { _, _ -> }.use { server ->
            val result = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
            ).probe(timeout = 2.seconds)
            val failed = assertIs<NntpProbeResult.Failed>(result)
            val reason = assertIs<NntpProbeFailure.ConnectionClosed>(failed.reason)
            assertEquals(
                expected = NntpProbeFailure.Stage.GREETING,
                actual = reason.stage,
            )
        }

        withNntpServer { reader, writer ->
            writer.send("200 News ready")
            reader.readLine()
        }.use { server ->
            val result = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
                username = "alice",
                password = "secret",
            ).probe(timeout = 2.seconds)
            val failed = assertIs<NntpProbeResult.Failed>(result)
            val reason = assertIs<NntpProbeFailure.ConnectionClosed>(failed.reason)
            assertEquals(
                expected = NntpProbeFailure.Stage.AUTHENTICATION,
                actual = reason.stage,
            )
        }

        withNntpServer { reader, writer ->
            writer.send("200 News ready")
            reader.readLine()
            writer.send("381 Password required")
            reader.readLine()
        }.use { server ->
            val result = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
                username = "alice",
                password = "secret",
            ).probe(timeout = 2.seconds)
            val failed = assertIs<NntpProbeResult.Failed>(result)
            val reason = assertIs<NntpProbeFailure.ConnectionClosed>(failed.reason)
            assertEquals(
                expected = NntpProbeFailure.Stage.PASSWORD,
                actual = reason.stage,
            )
        }
    }

    @Test
    fun `probe reports TlsFailed against plain-text server and ConnectionFailed on closed port`() = runBlocking<Unit> {
        withNntpServer { reader, writer ->
            writer.send("200 Plain text greeting, not TLS")
            reader.read()
        }.use { server ->
            val result = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = true,
            ).probe(timeout = 2.seconds)
            val failed = assertIs<NntpProbeResult.Failed>(result)
            assertIs<NntpProbeFailure.TlsFailed>(failed.reason)
        }

        val closedPort = ServerSocket(0).use { it.localPort }
        val result = NntpServer(
            host = "127.0.0.1",
            port = closedPort,
            tls = false,
        ).probe(timeout = 2.seconds)
        val failed = assertIs<NntpProbeResult.Failed>(result)
        assertIs<NntpProbeFailure.ConnectionFailed>(failed.reason)
    }

    @Test
    fun `probe rejects oversized reply lines without newline`() = runBlocking<Unit> {
        withNntpServer { _, writer ->
            writer.write("2".repeat(20_000))
            writer.flush()
        }.use { server ->
            val result = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
            ).probe(timeout = 2.seconds)
            val failed = assertIs<NntpProbeResult.Failed>(result)
            assertIs<NntpProbeFailure.ConnectionFailed>(failed.reason)
        }
    }

    @Test
    fun `probe enforces total timeout even against a server dripping bytes`() = runBlocking<Unit> {
        val stop = CompletableDeferred<Unit>()
        ServerSocket(0).use { server ->
            val acceptThread = thread(isDaemon = true) {
                try {
                    server.accept().use { client ->
                        val output = client.getOutputStream()
                        while (!stop.isCompleted) {
                            output.write('2'.code)
                            output.flush()
                            Thread.sleep(50)
                        }
                    }
                } catch (_: Exception) {
                }
            }

            val startedAt = TimeSource.Monotonic.markNow()
            val timedOut = NntpServer(
                host = "127.0.0.1",
                port = server.localPort,
                tls = false,
            ).probe(
                timeout = 200.milliseconds,
                ioDispatcher = Dispatchers.IO,
            )
            val elapsed = startedAt.elapsedNow()
            stop.complete(Unit)
            acceptThread.join(1_000)

            val failed = assertIs<NntpProbeResult.Failed>(timedOut)
            assertIs<NntpProbeFailure.TimedOut>(failed.reason)
            assertTrue(
                elapsed < 1.seconds,
                "Expected total timeout to abort quickly, took $elapsed",
            )
        }
    }

    @Test
    fun `probe closes socket immediately on parent cancellation`() = runBlocking<Unit> {
        val accepted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        ServerSocket(0).use { server ->
            val acceptThread = thread(isDaemon = true) {
                try {
                    server.accept().use {
                        accepted.complete(Unit)
                        runBlocking { release.await() }
                    }
                } catch (_: Exception) {
                }
            }

            val job = async {
                NntpServer(
                    host = "127.0.0.1",
                    port = server.localPort,
                    tls = false,
                ).probe(
                    timeout = 5.seconds,
                    ioDispatcher = Dispatchers.IO,
                )
            }
            accepted.await()

            val cancelledAt = TimeSource.Monotonic.markNow()
            job.cancel()
            assertFailsWith<CancellationException> { job.await() }
            val elapsed = cancelledAt.elapsedNow()

            release.complete(Unit)
            acceptThread.join(1_000)
            assertTrue(
                elapsed < 1.seconds,
                "Expected cancellation to unblock promptly, took $elapsed",
            )
        }
    }

    @Test
    fun `probe rejects CRLF injection and blank host without network latency`() = runBlocking<Unit> {
        val injected = NntpServer(
            host = "127.0.0.1",
            port = 563,
            tls = false,
            username = "alice\r\nQUIT",
            password = "password",
        ).probe()
        val injectedFailed = assertIs<NntpProbeResult.Failed>(injected)
        assertNull(injectedFailed.latency)
        assertIs<NntpProbeFailure.InvalidInput>(injectedFailed.reason)

        val blankHost = NntpServer(
            host = "   ",
            port = 563,
            tls = false,
        ).probe()
        val blankFailed = assertIs<NntpProbeResult.Failed>(blankHost)
        assertNull(blankFailed.latency)
        assertIs<NntpProbeFailure.InvalidInput>(blankFailed.reason)
    }

    private fun withNntpServer(handler: (BufferedReader, OutputStreamWriter) -> Unit): ServerSocket {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            try {
                server.accept().use { client ->
                    val reader = BufferedReader(
                        InputStreamReader(
                            client.getInputStream(),
                            Charsets.ISO_8859_1,
                        ),
                    )
                    val writer = OutputStreamWriter(
                        client.getOutputStream(),
                        Charsets.ISO_8859_1,
                    )
                    handler(
                        reader,
                        writer,
                    )
                }
            } catch (_: Exception) {
            }
        }
        return server
    }

    private fun OutputStreamWriter.send(line: String) {
        write("$line\r\n")
        flush()
    }
}
