package io.github.carterhudson.usenet

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Default total timeout for [NntpServer.probe]. */
public val DEFAULT_PROBE_TIMEOUT: Duration = 8.seconds

private const val MIN_PORT = 1
private const val MAX_PORT = 65_535

/**
 * Connects to this NNTP server over plain TCP or TLS, reads its greeting, and checks optional AUTHINFO credentials.
 * Cancelling the calling coroutine or exceeding [timeout] closes the open socket to unblock I/O (DNS lookup itself
 * remains blocking on the JVM).
 */
public suspend fun NntpServer.probe(
    timeout: Duration = DEFAULT_PROBE_TIMEOUT,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): NntpProbeResult {
    require(timeout.isPositive()) { "timeout must be positive" }

    if (host.hasLineBreak() || username.hasLineBreak() || password.hasLineBreak()) {
        return NntpProbeResult.Failed(
            reason = NntpProbeFailure.InvalidInput("Host, username, and password must not contain line breaks."),
        )
    }
    val trimmedHost = host.trim()
    if (trimmedHost.isEmpty()) {
        return NntpProbeResult.Failed(
            reason = NntpProbeFailure.InvalidInput("Host must not be blank."),
        )
    }
    if (port !in MIN_PORT..MAX_PORT) {
        return NntpProbeResult.Failed(
            reason = NntpProbeFailure.InvalidInput("Port must be a whole number from $MIN_PORT to $MAX_PORT."),
        )
    }

    val target = copy(
        host = trimmedHost,
        username = username?.takeIf { it.isNotEmpty() },
        password = password?.takeIf { it.isNotEmpty() },
    )
    val startedAt = TimeSource.Monotonic.markNow()
    val activeSocket = AtomicReference<Socket?>(null)

    return try {
        withTimeout(timeout) {
            val probeJob = coroutineContext.job
            val watcher = launch(
                context = Dispatchers.Unconfined,
                start = CoroutineStart.UNDISPATCHED,
            ) {
                try {
                    awaitCancellation()
                } finally {
                    activeSocket.getAndSet(null).closeQuietly()
                }
            }
            try {
                withContext(ioDispatcher) {
                    probeBlocking(
                        server = target,
                        timeout = timeout,
                        activeSocket = activeSocket,
                        isActive = { probeJob.isActive },
                        startedAt = startedAt,
                    )
                }
            } finally {
                watcher.cancel()
                activeSocket.getAndSet(null).closeQuietly()
            }
        }
    } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        NntpProbeResult.Failed(
            reason = NntpProbeFailure.TimedOut,
            latency = startedAt.elapsedNow(),
        )
    }
}

private fun probeBlocking(
    server: NntpServer,
    timeout: Duration,
    activeSocket: AtomicReference<Socket?>,
    isActive: () -> Boolean,
    startedAt: TimeMark,
): NntpProbeResult {
    var plainSocket: Socket? = null
    var openedSocket: Socket? = null
    return try {
        val opened = openSocket(
            server = server,
            connectTimeout = timeout,
            onSocket = { plain ->
                plainSocket = plain
                activeSocket.set(plain)
                if (!isActive()) {
                    activeSocket.getAndSet(null).closeQuietly()
                }
            },
        )
        openedSocket = opened
        if (opened is SSLSocket) {
            opened.startHandshake()
        }

        val connection = NntpConnection(opened)
        val outcome = connection.handshake(
            user = server.username,
            password = server.password,
        )
        connection.close()

        when (outcome) {
            is NntpConnection.HandshakeOutcome.Connected -> NntpProbeResult.Connected(
                tls = server.tls,
                authenticated = server.username != null,
                greeting = outcome.greeting,
                latency = startedAt.elapsedNow(),
            )
            is NntpConnection.HandshakeOutcome.Failed -> NntpProbeResult.Failed(
                reason = outcome.reason,
                latency = startedAt.elapsedNow(),
            )
        }
    } catch (_: SocketTimeoutException) {
        NntpProbeResult.Failed(
            reason = NntpProbeFailure.TimedOut,
            latency = startedAt.elapsedNow(),
        )
    } catch (exception: SSLException) {
        NntpProbeResult.Failed(
            reason = NntpProbeFailure.TlsFailed(exception),
            latency = startedAt.elapsedNow(),
        )
    } catch (exception: IOException) {
        NntpProbeResult.Failed(
            reason = NntpProbeFailure.ConnectionFailed(exception),
            latency = startedAt.elapsedNow(),
        )
    } finally {
        activeSocket.compareAndSet(
            plainSocket,
            null,
        )
        openedSocket.closeQuietly()
        plainSocket.closeQuietly()
    }
}

private fun Socket?.closeQuietly() {
    try {
        this?.close()
    } catch (_: IOException) {
        // Closing anyway.
    }
}

private fun String?.hasLineBreak(): Boolean = this != null && ('\r' in this || '\n' in this)
