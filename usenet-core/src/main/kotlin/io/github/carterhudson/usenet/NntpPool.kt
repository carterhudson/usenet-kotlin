package io.github.carterhudson.usenet

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Up to [size] connections to one provider, opened on demand and reused most-recently-used first. Idle
 * connections older than [idleTimeout] are dropped, a failed connection is aborted, and transient I/O failures
 * retry up to [maxFreshAttempts] fresh connections.
 */
internal class NntpPool(
    private val size: Int,
    private val connect: () -> NntpConnection,
    private val idleTimeout: Duration = 60.seconds,
    private val maxFreshAttempts: Int = 2,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    init {
        require(maxFreshAttempts >= 1) { "maxFreshAttempts must be >= 1" }
    }

    private val permits = Semaphore(size)
    private val idle = ConcurrentLinkedDeque<IdleConnection>()

    val maxConnections: Int
        get() = size

    val activeConnections: Int
        get() = (size - permits.availablePermits).coerceAtLeast(0)

    val idleConnections: Int
        get() {
            evictExpired()
            return idle.size
        }

    private class IdleConnection(
        val connection: NntpConnection,
        val returnedAt: TimeMark,
    )

    suspend fun <T> use(block: (NntpConnection) -> T): T = permits.withPermit {
        withContext(ioDispatcher) {
            val reused = takeIdle() ?: return@withContext runFresh(block)
            try {
                run(
                    connection = reused,
                    block = block,
                )
            } catch (_: IOException) {
                // Providers drop idle sockets; fall back to fresh connections.
                runFresh(block)
            }
        }
    }

    /** Closes idle connections; ones in use stay open until their caller finishes and returns or aborts them. */
    fun close() {
        while (true) idle.pollFirst()?.connection?.close() ?: return
    }

    private fun takeIdle(): NntpConnection? {
        while (true) {
            val entry = idle.pollFirst() ?: return null
            if (entry.returnedAt.elapsedNow() < idleTimeout) return entry.connection
            entry.connection.abort()
        }
    }

    private fun <T> runFresh(block: (NntpConnection) -> T): T {
        var lastFailure: IOException? = null
        repeat(maxFreshAttempts) {
            try {
                return run(
                    connection = connect(),
                    block = block,
                )
            } catch (exception: IOException) {
                lastFailure = exception
            }
        }
        throw checkNotNull(lastFailure)
    }

    private fun <T> run(
        connection: NntpConnection,
        block: (NntpConnection) -> T,
    ): T {
        val result = try {
            block(connection)
        } catch (exception: Exception) {
            connection.abort()
            throw exception
        }

        idle.addFirst(
            IdleConnection(
                connection = connection,
                returnedAt = timeSource.markNow(),
            ),
        )
        evictExpired()
        return result
    }

    private fun evictExpired() {
        while (true) {
            val oldest = idle.peekLast() ?: return
            if (oldest.returnedAt.elapsedNow() < idleTimeout) return
            if (idle.removeLastOccurrence(oldest)) oldest.connection.abort()
        }
    }
}
