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
private const val CODE_GREETING_POSTING_OK = 200
private const val CODE_GREETING_NO_POSTING = 201
private const val CODE_ARTICLE_BODY = 222
private const val CODE_ARTICLE_EXISTS = 223
private const val CODE_AUTH_ACCEPTED = 281
private const val CODE_PASSWORD_REQUIRED = 381
private const val CODE_NO_SUCH_ARTICLE = 430
private const val NNTP_CODE_LENGTH = 3
private const val MAX_REPLY_LINE_BYTES = 16 * 1024
private const val COMMAND_AUTHINFO_USER = "AUTHINFO USER "
private const val COMMAND_AUTHINFO_PASS = "AUTHINFO PASS "
private const val COMMAND_QUIT = "QUIT\r\n"
private const val CRLF = "\r\n"
private const val TLS_ENDPOINT_IDENTIFICATION_ALGORITHM = "HTTPS"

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
    ): NntpConnection = when (
        val outcome = handshake(
            user = user,
            password = password,
        )
    ) {
        is HandshakeOutcome.Connected -> this
        is HandshakeOutcome.Failed -> throw outcome.reason.toIoException()
    }

    /** Reads the greeting and runs optional AUTHINFO login. Protocol failures are returned, not thrown. */
    internal fun handshake(
        user: String?,
        password: String?,
    ): HandshakeOutcome {
        val greeting = readLineOrNull()
            ?: return HandshakeOutcome.Failed(NntpProbeFailure.ConnectionClosed(NntpProbeFailure.Stage.GREETING))
        val greetingCode = greeting.code()
        if (greetingCode != CODE_GREETING_POSTING_OK && greetingCode != CODE_GREETING_NO_POSTING) {
            return HandshakeOutcome.Failed(NntpProbeFailure.UnexpectedGreeting(greeting))
        }
        if (user == null) return HandshakeOutcome.Connected(greeting)

        sendCommand("$COMMAND_AUTHINFO_USER$user")
        val userReply = readLineOrNull()
            ?: return HandshakeOutcome.Failed(
                NntpProbeFailure.ConnectionClosed(NntpProbeFailure.Stage.AUTHENTICATION),
            )
        val userCode = userReply.code()
        if (userCode == CODE_AUTH_ACCEPTED) return HandshakeOutcome.Connected(greeting)
        if (userCode != CODE_PASSWORD_REQUIRED) {
            return HandshakeOutcome.Failed(NntpProbeFailure.AuthenticationFailed(userReply))
        }
        if (password.isNullOrEmpty()) {
            return HandshakeOutcome.Failed(NntpProbeFailure.PasswordRequired)
        }

        sendCommand("$COMMAND_AUTHINFO_PASS$password")
        val passwordReply = readLineOrNull()
            ?: return HandshakeOutcome.Failed(NntpProbeFailure.ConnectionClosed(NntpProbeFailure.Stage.PASSWORD))
        if (passwordReply.code() == CODE_AUTH_ACCEPTED) return HandshakeOutcome.Connected(greeting)
        return HandshakeOutcome.Failed(NntpProbeFailure.AuthenticationFailed(passwordReply))
    }

    /** The article's body with dot-stuffing removed, or null if the provider no longer has it. */
    fun body(messageId: String): ByteArray? {
        val reply = command("BODY <$messageId>")
        if (reply.code() == CODE_NO_SUCH_ARTICLE) return null
        expect(
            reply,
            CODE_ARTICLE_BODY,
        )
        return readMultiline()
    }

    /** Whether the provider still has the article, without downloading it. */
    fun has(messageId: String): Boolean {
        val reply = command("STAT <$messageId>")
        if (reply.code() == CODE_NO_SUCH_ARTICLE) return false
        expect(
            reply,
            CODE_ARTICLE_EXISTS,
        )
        return true
    }

    override fun close() {
        try {
            output.write(COMMAND_QUIT.toByteArray(Charsets.ISO_8859_1))
            output.flush()
        } catch (_: IOException) {
            // closing anyway
        }
        socket.close()
    }

    /** Closes the socket without sending QUIT, for broken or expired connections. */
    fun abort() {
        try {
            socket.close()
        } catch (_: IOException) {
            // closing anyway
        }
    }

    private fun sendCommand(line: String) {
        output.write("$line$CRLF".toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    private fun command(line: String): String {
        sendCommand(line)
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

    private fun readLine(): String = readLineOrNull() ?: throw IOException("NNTP connection closed")

    private fun readLineOrNull(): String? {
        val line = ByteArrayOutputStream(128)
        while (true) {
            val value = input.read()
            if (value < 0) return null
            if (value == LF) return line.toString(Charsets.ISO_8859_1)
            if (value != CR) {
                if (line.size() >= MAX_REPLY_LINE_BYTES) {
                    throw IOException("NNTP reply line exceeded $MAX_REPLY_LINE_BYTES bytes")
                }
                line.write(value)
            }
        }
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

    internal sealed interface HandshakeOutcome {
        data class Connected(val greeting: String) : HandshakeOutcome

        data class Failed(val reason: NntpProbeFailure) : HandshakeOutcome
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
                socket.soTimeout = readTimeout.inWholeMilliseconds.coerceIn(
                    minimumValue = 1L,
                    maximumValue = Int.MAX_VALUE.toLong(),
                ).toInt()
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
 *
 * [onSocket] receives the underlying plain TCP socket before connect, so callers can close it to abort a blocked
 * connect, TLS handshake, or read without waiting on a TLS close_notify.
 */
internal fun openSocket(
    server: NntpServer,
    connectTimeout: Duration,
    onSocket: (Socket) -> Unit = {},
): Socket {
    val plain = Socket()
    onSocket(plain)
    val timeoutMillis = connectTimeout.inWholeMilliseconds.coerceIn(
        minimumValue = 1L,
        maximumValue = Int.MAX_VALUE.toLong(),
    ).toInt()
    try {
        plain.soTimeout = timeoutMillis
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
            secure.sslParameters = secure.sslParameters.apply {
                endpointIdentificationAlgorithm = TLS_ENDPOINT_IDENTIFICATION_ALGORITHM
            }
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

private fun String.code(): Int = trimStart().take(NNTP_CODE_LENGTH).toIntOrNull() ?: -1

private fun expect(
    reply: String,
    vararg codes: Int,
) {
    if (reply.code() !in codes) throw IOException("NNTP: $reply")
}

private fun NntpProbeFailure.toIoException(): IOException = when (this) {
    is NntpProbeFailure.ConnectionClosed -> IOException("NNTP connection closed")
    is NntpProbeFailure.UnexpectedGreeting -> IOException("NNTP: $reply")
    NntpProbeFailure.PasswordRequired -> IOException("NNTP: password required, and none is set")
    is NntpProbeFailure.AuthenticationFailed -> IOException("NNTP: $reply")
    is NntpProbeFailure.ConnectionFailed -> cause
    is NntpProbeFailure.TlsFailed -> cause
    NntpProbeFailure.TimedOut -> IOException("NNTP connection timed out")
    is NntpProbeFailure.InvalidInput -> IOException("NNTP: $message")
}
