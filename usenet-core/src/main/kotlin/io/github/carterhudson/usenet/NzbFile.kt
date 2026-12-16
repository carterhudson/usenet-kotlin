package io.github.carterhudson.usenet

/** One posted file and its articles in order. [name] is the file name in the subject. */
public data class NzbFile(
    public val name: String,
    public val segments: List<NzbSegment>,
)
