package io.github.carterhudson.usenet

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val LF = '\n'.code
private const val CR = '\r'.code
private const val DOT = '.'.code

/**
 * One logged-in connection to a Usenet provider. Blocking, and not thread-safe: [NntpPool] hands each to one caller
 * at a time. Any [IOException] leaves it in an unknown state, so the caller closes it.
 */
internal class NntpConnection(private val socket: Socket) : Closeable {
    private val input = BufferedInputStream(
        socket.inputStream,
        64 * 1024,
    )
    private val output = socket.outputStream

    /** Reads the greeting and logs in. [user] null skips login, for providers that do not ask. */
    fun open(
        user: String?,
        password: String?,
    ): NntpConnection {
        expect(
            readLine(),
            200,
            201,
        )
        if (user == null) return this

        val userReply = command("AUTHINFO USER $user")
        if (userReply.code() == 281) return this
        expect(
            userReply,
            381,
        )
        if (password == null) throw IOException("NNTP: $userReply, and no password is set")
        expect(
            command("AUTHINFO PASS $password"),
            281,
        )
        return this
    }

    /** The article's body with dot-stuffing removed, or null if the provider no longer has it. */
    fun body(messageId: String): ByteArray? {
        val reply = command("BODY <$messageId>")
        if (reply.code() == 430) return null
        expect(
            reply,
            222,
        )
        return readMultiline()
    }

    /** Whether the provider still has the article, without downloading it. */
    fun has(messageId: String): Boolean {
        val reply = command("STAT <$messageId>")
        if (reply.code() == 430) return false
        expect(
            reply,
            223,
        )
        return true
    }

    override fun close() {
        try {
            output.write("QUIT\r\n".toByteArray())
        } catch (_: IOException) {
            // closing anyway
        }
        socket.close()
    }

    /** Closes the socket without sending QUIT, for broken or expired connections. */
    fun abort() = socket.close()

    private fun command(line: String): String {
        output.write("$line\r\n".toByteArray(Charsets.ISO_8859_1))
        output.flush()
        return readLine()
    }

    private fun readMultiline(): ByteArray {
        val body = ByteArrayOutputStream(1024 * 1024)
        val line = ByteArrayOutputStream(1024)

        while (true) {
            line.reset()
            readLineBytes(line)
            val bytes = line.toByteArray()

            if (bytes.size == 1 && bytes[0].toInt() == DOT) return body.toByteArray()

            // A leading dot was doubled by the server so a data line cannot end the article.
            val start = if (bytes.size >= 2 && bytes[0].toInt() == DOT && bytes[1].toInt() == DOT) 1 else 0
            body.write(
                bytes,
                start,
                bytes.size - start,
            )
            body.write(LF)
        }
    }

    private fun readLine(): String {
        val line = ByteArrayOutputStream(128)
        readLineBytes(line)
        return line.toString(Charsets.ISO_8859_1)
    }

    /** Appends one line, without its CRLF, to [line]. */
    private fun readLineBytes(line: ByteArrayOutputStream) {
        while (true) {
            val value = input.read()
            if (value < 0) throw IOException("NNTP connection closed")
            if (value == LF) return
            if (value != CR) line.write(value)
        }
    }

    companion object {
        fun connect(
            server: NntpServer,
            connectTimeout: Duration = 10.seconds,
            readTimeout: Duration = 15.seconds,
        ): NntpConnection {
            val socket = openSocket(
                server = server,
                connectTimeout = connectTimeout,
            )
            return try {
                val connection = NntpConnection(socket).open(
                    user = server.username,
                    password = server.password,
                )
                socket.soTimeout = readTimeout.inWholeMilliseconds.toInt()
                connection
            } catch (exception: Exception) {
                socket.close()
                throw exception
            }
        }
    }
}

/**
 * A socket connected to [server] within [connectTimeout]. Over TLS the certificate must name the server's host, as
 * HTTPS checks it, and the host is sent in the handshake for providers that serve several names.
 */
internal fun openSocket(
    server: NntpServer,
    connectTimeout: Duration,
): Socket {
    val plain = Socket()
    val timeoutMillis = connectTimeout.inWholeMilliseconds.toInt()
    try {
        plain.connect(
            InetSocketAddress(
                server.host,
                server.port,
            ),
            timeoutMillis,
        )
        val socket = if (server.tls) {
            val secure = SSLContext.getDefault().socketFactory.createSocket(
                plain,
                server.host,
                server.port,
                true,
            ) as SSLSocket
            secure.sslParameters = secure.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            secure
        } else {
            plain
        }
        socket.soTimeout = timeoutMillis
        return socket
    } catch (exception: Exception) {
        plain.close()
        throw exception
    }
}

private fun String.code(): Int = take(3).toIntOrNull() ?: -1

private fun expect(
    reply: String,
    vararg codes: Int,
) {
    if (reply.code() !in codes) throw IOException("NNTP: $reply")
}
