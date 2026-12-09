package io.github.carterhudson.usenet.ktor

import io.github.carterhudson.usenet.UsenetClient
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.defaultForFilePath
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.utils.io.writeFully

/**
 * Serves files registered in [registry] at `GET /stream/{id}`, with HTTP byte ranges so a player can seek. Bytes
 * come from [client] as the player asks for them.
 */
public fun Route.streamRoutes(
    registry: StreamRegistry,
    client: UsenetClient,
) {
    get("/stream/{id}") {
        val file = registry.get(call.parameters["id"].orEmpty())
            ?: return@get call.respond(
                HttpStatusCode.NotFound,
                "Unknown stream",
            )

        val range = call.request.headers[HttpHeaders.Range]?.let { header ->
            parseRange(
                header = header,
                size = file.size,
            )
        }
        val start = range?.first ?: 0
        val end = range?.last ?: (file.size - 1)

        if (start > end || start >= file.size) {
            call.response.header(
                HttpHeaders.ContentRange,
                "bytes */${file.size}",
            )
            return@get call.respond(HttpStatusCode.RequestedRangeNotSatisfiable)
        }

        call.response.header(
            HttpHeaders.AcceptRanges,
            "bytes",
        )
        if (range != null) {
            call.response.header(
                HttpHeaders.ContentRange,
                "bytes $start-$end/${file.size}",
            )
        }

        call.respondBytesWriter(
            contentType = ContentType.defaultForFilePath(file.name),
            status = if (range != null) HttpStatusCode.PartialContent else HttpStatusCode.OK,
            contentLength = end - start + 1,
        ) {
            client
                .bytes(
                    file = file,
                    range = start..end,
                )
                .collect { bytes ->
                    writeFully(bytes)
                    flush()
                }
        }
    }
}

/** The first range of a "bytes=" header, clamped to [size]; null when malformed, which means the whole file. */
internal fun parseRange(
    header: String,
    size: Long,
): LongRange? {
    val spec = header
        .removePrefix("bytes=")
        .substringBefore(',')
        .trim()
    val parts = spec.split(
        '-',
        limit = 2,
    )
    if (parts.size != 2) return null

    val (from, to) = parts
    if (from.isEmpty()) {
        val suffix = to.toLongOrNull() ?: return null
        return (size - suffix).coerceAtLeast(0)..(size - 1)
    }

    val start = from.toLongOrNull() ?: return null
    val end = to
        .toLongOrNull()
        ?.coerceAtMost(size - 1)
        ?: (size - 1)
    return start..end
}
