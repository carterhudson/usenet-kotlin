package io.github.carterhudson.usenet

/** Live connection and download counters for one NNTP server pool. */
public data class PoolStats(
    val maxConnections: Int,
    val activeConnections: Int,
    val idleConnections: Int,
    val articles: Long,
    val bytes: Long,
)
