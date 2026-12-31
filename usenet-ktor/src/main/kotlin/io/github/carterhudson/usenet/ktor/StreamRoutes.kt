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
 * come from [client] as the player asks for them. [onBytesSent] is called after each chunk is written to the player,
 * with the stream's id and the chunk's size; it must be quick and not throw, since it runs inside the response.
 */
@JvmOverloads
public fun Route.streamRoutes(
    registry: StreamRegistry,
    client: UsenetClient,
    onBytesSent: (streamId: String, byteCount: Int) -> Unit = { _, _ -> },
) {
    get("/stream/{id}") {
        val streamId = call.parameters["id"].orEmpty()
        val file = registry.get(streamId)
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

        val missesFile = outsideFile(
            start = start,
            end = end,
            size = file.size,
        )
        if (missesFile) {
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
                    onBytesSent(
                        streamId,
                        bytes.size,
                    )
                }
        }
    }
}

/** Whether bytes [start] to [end] miss a file of [size] bytes entirely, which is answered 416. */
internal fun outsideFile(
    start: Long,
    end: Long,
    size: Long,
) = start > end || start >= size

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

    val [from, to] = parts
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
