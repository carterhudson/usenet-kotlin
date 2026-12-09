package io.github.carterhudson.usenet

/** A video ready to stream: its [pieces], in order, add up to [size] bytes. */
public class UsenetFile internal constructor(
    public val name: String,
    public val size: Long,
    internal val pieces: List<VideoPiece>,
)
