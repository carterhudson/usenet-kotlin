package io.github.carterhudson.usenet

/** A file's header in one RAR volume: its data is [dataLength] bytes at [dataOffset] in that volume. */
internal data class RarEntry(
    val name: String,
    val dataOffset: Long,
    val dataLength: Long,
    val unpackedSize: Long,
    val stored: Boolean,
    val encrypted: Boolean,
)
