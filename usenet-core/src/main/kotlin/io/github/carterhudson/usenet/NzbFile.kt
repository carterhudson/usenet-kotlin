package io.github.carterhudson.usenet

/** One posted file and its articles in order. [name] is the file name in the subject. */
public data class NzbFile(
    public val name: String,
    public val segments: List<NzbSegment>,
) {
    /** The size of its articles as posted, a measure of how big the file is before its first article is read. */
    internal val encodedBytes: Long get() = segments.sumOf { it.encodedBytes }
}
