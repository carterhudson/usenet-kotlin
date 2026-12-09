package io.github.carterhudson.usenet

/**
 * One file as posted to Usenet: a video, or one RAR volume. Every article but the last decodes to [partSize]
 * bytes, as posting tools split files, so a byte offset maps straight to an article.
 */
internal class PostedFile(
    val segments: List<NzbSegment>,
    val size: Long,
    val partSize: Int,
)
