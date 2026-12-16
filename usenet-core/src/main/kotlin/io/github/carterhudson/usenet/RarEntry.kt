package io.github.carterhudson.usenet

/**
 * A file's header in one RAR volume: its data is [dataLength] bytes at [dataOffset] in that volume. [volumeNumber]
 * counts from 0 and comes from RAR 5's main header; RAR 4 does not record it there, so it is null.
 */
internal data class RarEntry(
    val name: String,
    val dataOffset: Long,
    val dataLength: Long,
    val unpackedSize: Long,
    val stored: Boolean,
    val encrypted: Boolean,
    val volumeNumber: Int? = null,
)
