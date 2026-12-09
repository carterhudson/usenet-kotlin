package io.github.carterhudson.usenet

/** One posted file and its articles in order. [name] comes from the quoted part of the subject, if any. */
public data class NzbFile(
    public val name: String,
    public val segments: List<NzbSegment>,
)
