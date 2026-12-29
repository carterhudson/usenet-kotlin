package io.github.carterhudson.usenet

import java.io.IOException
import javax.net.ssl.SSLException

/** Why [NntpServer.probe] did not complete. */
public sealed interface NntpProbeFailure {
    public data class InvalidInput(public val message: String) : NntpProbeFailure

    public data object TimedOut : NntpProbeFailure

    public data class TlsFailed(public val cause: SSLException) : NntpProbeFailure

    public data class ConnectionFailed(public val cause: IOException) : NntpProbeFailure

    public data class ConnectionClosed(public val stage: Stage) : NntpProbeFailure

    /**
     * The server sent a greeting other than 200 or 201. [reply] is the raw server line; redact sensitive values before
     * logging or displaying it.
     */
    public data class UnexpectedGreeting(public val reply: String) : NntpProbeFailure

    public data object PasswordRequired : NntpProbeFailure

    /**
     * The server rejected AUTHINFO credentials. [reply] is the raw server line and may echo the submitted password;
     * redact it before logging or displaying it.
     */
    public data class AuthenticationFailed(public val reply: String) : NntpProbeFailure

    public enum class Stage {
        GREETING,
        AUTHENTICATION,
        PASSWORD,
    }
}
