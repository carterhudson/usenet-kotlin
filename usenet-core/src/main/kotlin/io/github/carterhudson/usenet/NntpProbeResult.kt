package io.github.carterhudson.usenet

import kotlin.time.Duration

/** Outcome of [NntpServer.probe]. */
public sealed interface NntpProbeResult {
    public val latency: Duration?

    public data class Connected(
        public val tls: Boolean,
        public val authenticated: Boolean,
        public val greeting: String,
        override val latency: Duration,
    ) : NntpProbeResult

    public data class Failed(
        public val reason: NntpProbeFailure,
        override val latency: Duration? = null,
    ) : NntpProbeResult
}
