package io.github.carterhudson.usenet

/** What [UsenetClient.open] found. */
public sealed interface OpenResult {
    /** The release streams: read it with [UsenetClient.bytes]. */
    public data class Ready(public val file: UsenetFile) : OpenResult

    /** The release will never stream, so try another one. */
    public data class Dead(public val reason: DeadReason) : OpenResult

    /** The server could not be reached or answered oddly. This says nothing about the release. */
    public data class Unavailable(public val cause: Exception) : OpenResult
}

/** Why a release will never stream. */
public sealed interface DeadReason {
    /** The provider no longer has some of its articles, usually after a takedown. */
    public data object MissingArticles : DeadReason

    /** No video file and no RAR volumes among its file names, or no video inside the volumes. */
    public data object NoVideo : DeadReason

    /** The volumes compress the video, so its bytes cannot be read in place. */
    public data object CompressedRar : DeadReason

    /** The volumes are encrypted. */
    public data object EncryptedRar : DeadReason

    /** The volumes' own numbers skip or repeat, so their order is unknown. */
    public data object UnknownVolumeOrder : DeadReason

    /**
     * The volumes hold [haveBytes] of the video's [needBytes], or a volume's data runs past its end, or the NZB lists
     * articles for [haveBytes] of a posted file's [needBytes].
     */
    public data class Incomplete(public val haveBytes: Long, public val needBytes: Long) : DeadReason
}
