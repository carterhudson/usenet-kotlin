package io.github.carterhudson.usenet

/**
 * One file as posted to Usenet: a video, or one RAR volume. Every article but the last decodes to [partSize]
 * bytes, as posting tools split files, so a byte offset maps straight to an article.
 */
internal class PostedFile(
    val segments: List<NzbSegment>,
    val size: Long,
    val partSize: Int,
) {
    /** Why the articles cannot hold [size] bytes: the NZB lists too few or too many, or the first is empty. */
    fun incomplete(): DeadReason.Incomplete? {
        if (partSize > 0 && segments.size.toLong() == (size + partSize - 1) / partSize) return null
        return DeadReason.Incomplete(
            haveBytes = minOf(
                size,
                segments.size.toLong() * partSize,
            ),
            needBytes = size,
        )
    }
}
