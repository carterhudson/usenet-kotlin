package io.github.carterhudson.usenet

/** One article of a posted file: its place in the file, its encoded size, and its message id (without brackets). */
public data class NzbSegment(
    public val number: Int,
    public val encodedBytes: Long,
    public val messageId: String,
)
