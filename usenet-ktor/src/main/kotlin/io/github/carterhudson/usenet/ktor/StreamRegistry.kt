package io.github.carterhudson.usenet.ktor

import io.github.carterhudson.usenet.UsenetFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Opened files by stream id, for [streamRoutes] to serve. */
public class StreamRegistry {
    // ponytail: entries live as long as the registry; each is a few KB of article ids. Add removal if it matters.
    private val files = ConcurrentHashMap<String, UsenetFile>()

    public fun register(file: UsenetFile): String = UUID.randomUUID().toString().also { files[it] = file }

    public fun get(id: String): UsenetFile? = files[id]
}
