package io.github.carterhudson.usenet

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Up to [size] connections to one provider, opened on demand and reused. A connection that fails is closed; a
 * reused one that fails is retried once on a fresh connection, since providers drop idle connections.
 */
internal class NntpPool(
    private val size: Int,
    private val connect: () -> NntpConnection,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val permits = Semaphore(size)
    private val idle = ConcurrentLinkedQueue<NntpConnection>()

    suspend fun <T> use(block: (NntpConnection) -> T): T = permits.withPermit {
        withContext(ioDispatcher) {
            val reused = idle.poll()
            if (reused == null) {
                run(
                    connection = connect(),
                    block = block,
                )
            } else {
                try {
                    run(
                        connection = reused,
                        block = block,
                    )
                } catch (_: IOException) {
                    run(
                        connection = connect(),
                        block = block,
                    )
                }
            }
        }
    }

    /** Closes the idle connections; ones in use are returned to the queue and stay open until the next close. */
    fun close() {
        while (true) idle.poll()?.close() ?: return
    }

    private fun <T> run(
        connection: NntpConnection,
        block: (NntpConnection) -> T,
    ): T {
        val result = try {
            block(connection)
        } catch (exception: Exception) {
            connection.close()
            throw exception
        }

        idle += connection
        return result
    }
}
