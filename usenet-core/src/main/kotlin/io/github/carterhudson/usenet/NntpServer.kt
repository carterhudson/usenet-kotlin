package io.github.carterhudson.usenet

/**
 * A Usenet provider's NNTP (Network News Transfer Protocol) server. [tls] defaults to on for every port but 119,
 * the plain-text port. [connections] is how many connections the client may open at once: the plan's limit at most.
 */
public data class NntpServer(
    public val host: String,
    public val port: Int = 563,
    public val tls: Boolean = port != 119,
    public val username: String? = null,
    public val password: String? = null,
    public val connections: Int = 20,
) {
    override fun toString(): String = "NntpServer(host=$host, port=$port, tls=$tls, username=$username, " +
        "connections=$connections)"
}
