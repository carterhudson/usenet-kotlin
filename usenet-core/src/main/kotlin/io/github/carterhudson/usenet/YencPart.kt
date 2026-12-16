package io.github.carterhudson.usenet

/**
 * One decoded article: [data] belongs at [offset] (0-based) in a file of [fileSize] bytes, named [name] by its poster.
 */
internal class YencPart(
    val offset: Long,
    val fileSize: Long,
    val data: ByteArray,
    val name: String? = null,
)
