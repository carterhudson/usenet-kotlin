package io.github.carterhudson.usenet

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

private val VIDEO_EXTENSIONS = listOf(".mkv", ".mp4", ".m4v", ".avi", ".ts", ".mov", ".webm")

internal fun String.isVideoName() = VIDEO_EXTENSIONS.any { endsWith(it, ignoreCase = true) }

/**
 * Streams videos straight from Usenet articles, for releases posted as a plain video file or as RAR volumes that
 * store the video uncompressed. Any other packing cannot stream, so such a release counts as dead.
 *
 * Each article comes from [server] when it has it, else from the first of [fallbacks] that does, such as a block
 * account on another backbone: a takedown removes articles from one backbone, not from all of them. An article counts
 * as missing only when no server has it.
 *
 * [healthSample] articles, spread across the whole release, are checked before it opens. [readAhead] articles are
 * downloaded ahead of the one being sent, so reading does not wait on each round trip. [fallbackAllowed] receives
 * the zero-based fallback index and is checked before each health check and download; returning false skips that
 * fallback.
 */
public class UsenetClient internal constructor(
    /** One pool per server, in the order they are asked. */
    private val pools: List<NntpPool>,
    private val healthSample: Int,
    private val readAhead: Int,
    private val fallbackAllowed: (Int) -> Boolean = { true },
) : Closeable {
    public constructor(
        server: NntpServer,
        fallbacks: List<NntpServer> = emptyList(),
        healthSample: Int = 20,
        readAhead: Int = 8,
        fallbackAllowed: (Int) -> Boolean = { true },
    ) : this(
        pools = (listOf(server) + fallbacks).map { each ->
            NntpPool(
                size = each.connections,
                connect = { NntpConnection.connect(each) },
            )
        },
        healthSample = healthSample,
        readAhead = readAhead,
        fallbackAllowed = fallbackAllowed,
    )

    /** Articles downloaded from each server pool so far (primary at index 0, fallbacks at 1..n). */
    private val poolArticles = List(pools.size) { AtomicLong() }

    /** Article body bytes downloaded from each server pool so far (primary at index 0, fallbacks at 1..n). */
    private val poolBytes = List(pools.size) { AtomicLong() }

    /**
     * How many articles each fallback server has supplied since this client was made, in the order the fallbacks
     * were given: how much a block account is used. Health checks are not counted.
     */
    public fun articlesFromFallbacks(): List<Long> = poolArticles.drop(1).map { it.get() }

    /**
     * How many article body bytes (after dot-unstuffing, excluding CR and TLS framing) each fallback server has
     * supplied since this client was made, in the order the fallbacks were given. Health checks are not counted.
     */
    public fun bytesFromFallbacks(): List<Long> = poolBytes.drop(1).map { it.get() }

    /**
     * Live connection and download counters for every server pool: the primary server first, followed by fallbacks
     * in the order they were given.
     */
    public fun poolStats(): List<PoolStats> = pools.mapIndexed { index, pool ->
        PoolStats(
            maxConnections = pool.maxConnections,
            activeConnections = pool.activeConnections,
            idleConnections = pool.idleConnections,
            articles = poolArticles[index].get(),
            bytes = poolBytes[index].get(),
        )
    }

    /** Checks the release's articles, then finds its largest video, posted plain or stored in RAR volumes. */
    public suspend fun open(nzb: Nzb): OpenResult = try {
        // A file listed without articles has nothing to read.
        val files = nzb.files.filter { it.segments.isNotEmpty() }
        val plain = files
            .filter { it.name.isVideoName() }
            .maxByOrNull { it.encodedBytes }
        val volumes = Rar.volumes(files)
        when (checkHealth(files)) {
            HealthStatus.Missing -> OpenResult.Dead(DeadReason.MissingArticles)
            HealthStatus.SkippedFallback -> OpenResult.Unavailable(
                IOException("Article check skipped a disallowed fallback server"),
            )
            HealthStatus.Present -> when {
                // A sample posted beside the RAR set is a plain video too, so the bigger of the two is the release.
                plain != null && plain.encodedBytes >= volumes.sumOf { it.encodedBytes } -> plainVideo(plain)
                else -> storedRarVideo(volumes)
            }
        }
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: ArticleMissingException) {
        OpenResult.Dead(DeadReason.MissingArticles)
    } catch (exception: Exception) {
        OpenResult.Unavailable(exception)
    }

    /**
     * Bytes [range] of [file], in order, as each article arrives. Cancelling the collector stops the downloads. Fails
     * with an [IOException] when the provider drops out mid-read.
     */
    public fun bytes(
        file: UsenetFile,
        range: LongRange = 0 until file.size,
    ): Flow<ByteArray> = flow {
        coroutineScope {
            val chunks = chunks(
                file = file,
                start = range.first,
                end = range.last,
            ).iterator()
            val window = ArrayDeque<Pair<Chunk, Deferred<YencPart>>>()

            fun fillWindow() {
                while (window.size < readAhead && chunks.hasNext()) {
                    val chunk = chunks.next()
                    window += chunk to async {
                        part(
                            file = chunk.file,
                            index = chunk.index,
                        )
                    }
                }
            }

            fillWindow()
            while (window.isNotEmpty()) {
                val [chunk, download] = window.removeFirst()
                val part = download.await()
                fillWindow()
                emit(part.data.copyOfRange(chunk.from, chunk.until))
            }
        }
    }

    /** Closes the idle connections. Reads still running finish on theirs. */
    override fun close(): Unit = pools.forEach { it.close() }

    private suspend fun plainVideo(video: NzbFile): OpenResult {
        val posted = posted(video)
        posted.incomplete()?.let { return OpenResult.Dead(it) }
        return OpenResult.Ready(
            UsenetFile(
                name = video.name,
                size = posted.size,
                pieces = listOf(
                    VideoPiece(
                        file = posted,
                        offset = 0,
                        length = posted.size,
                    ),
                ),
            ),
        )
    }

    /** Ready only if every volume holds an uncompressed, unencrypted slice of one video and the slices add up. */
    private suspend fun storedRarVideo(volumes: List<NzbFile>): OpenResult = coroutineScope {
        fun dead(reason: DeadReason) = OpenResult.Dead(reason)

        if (volumes.isEmpty()) return@coroutineScope dead(DeadReason.NoVideo)

        val heads = volumes
            .map { volume -> async { download(volume.segments.first()) } }
            .awaitAll()

        val pieces = volumes.zip(heads).map { [volume, head] ->
            if (Rar.headersEncrypted(head.data)) return@coroutineScope dead(DeadReason.EncryptedRar)
            val entry = Rar.videoEntry(head.data)
                ?: return@coroutineScope dead(DeadReason.NoVideo)
            if (entry.encrypted) return@coroutineScope dead(DeadReason.EncryptedRar)
            if (!entry.stored) return@coroutineScope dead(DeadReason.CompressedRar)
            if (entry.dataLength > head.fileSize - entry.dataOffset) {
                return@coroutineScope dead(
                    DeadReason.Incomplete(
                        haveBytes = head.fileSize - entry.dataOffset,
                        needBytes = entry.dataLength,
                    ),
                )
            }

            val posted = PostedFile(
                segments = volume.segments,
                size = head.fileSize,
                partSize = head.data.size,
            )
            posted.incomplete()?.let { return@coroutineScope dead(it) }

            entry to VideoPiece(
                file = posted,
                offset = entry.dataOffset,
                length = entry.dataLength,
            )
        }

        // Subjects can list volumes out of order, so the volumes' own numbers decide it: RAR 5's header, else the
        // file name in the yEnc header. Releases with neither keep the subjects' order.
        val numbered = pieces.zip(heads).mapNotNull { [piece, head] ->
            val number = piece.first.volumeNumber ?: head.name?.let(Rar::volumeNumber)
            number?.let { it to piece }
        }
        val ordered = if (numbered.size < pieces.size) {
            pieces
        } else {
            val sorted = numbered.sortedBy { [number, _] -> number }
            if (sorted.zipWithNext().any { [previous, next] -> next.first != previous.first + 1 }) {
                return@coroutineScope dead(DeadReason.UnknownVolumeOrder)
            }
            sorted.map { [_, piece] -> piece }
        }

        val [firstEntry, _] = ordered.first()
        val size = ordered.sumOf { [_, piece] -> piece.length }
        if (size != firstEntry.unpackedSize) {
            return@coroutineScope dead(
                DeadReason.Incomplete(
                    haveBytes = size,
                    needBytes = firstEntry.unpackedSize,
                ),
            )
        }

        OpenResult.Ready(
            UsenetFile(
                name = firstEntry.name,
                size = size,
                pieces = ordered.map { [_, piece] -> piece },
            ),
        )
    }

    private suspend fun posted(file: NzbFile): PostedFile {
        val first = download(file.segments.first())
        return PostedFile(
            segments = file.segments,
            size = first.fileSize,
            partSize = first.data.size,
        )
    }

    private suspend fun part(
        file: PostedFile,
        index: Int,
    ): YencPart {
        val part = download(file.segments[index])
        val expectedOffset = index.toLong() * file.partSize
        if (part.offset != expectedOffset) {
            throw IOException("Article $index starts at ${part.offset}, not $expectedOffset")
        }
        val expectedSize = minOf(
            file.partSize.toLong(),
            file.size - expectedOffset,
        )
        if (part.data.size < expectedSize) {
            throw IOException("Article $index holds ${part.data.size} bytes, not $expectedSize")
        }
        return part
    }

    private suspend fun download(segment: NzbSegment): YencPart {
        var skippedFallback = false

        for ([index, pool] in pools.withIndex()) {
            if (!isAllowed(index)) {
                skippedFallback = true
                continue
            }

            val body = pool.use { connection ->
                connection.body(segment.messageId)?.also { downloaded ->
                    recordPoolUse(
                        poolIndex = index,
                        byteCount = downloaded.size.toLong(),
                    )
                }
            } ?: continue

            return Yenc.decode(body)
        }
        if (skippedFallback) {
            throw IOException("Article <${segment.messageId}> not found on allowed servers; a fallback was skipped")
        }
        throw ArticleMissingException(segment.messageId)
    }

    private suspend fun checkHealth(files: List<NzbFile>): HealthStatus = coroutineScope {
        val segments = files.flatMap { it.segments }
        if (segments.isEmpty()) return@coroutineScope HealthStatus.Missing

        val count = minOf(
            segments.size,
            healthSample,
        )
        val sample = List(count) { segments[it * (segments.size - 1) / maxOf(1, count - 1)] }.distinct()

        val statuses = sample
            .map { segment ->
                async { checkSegment(segment) }
            }
            .awaitAll()

        when {
            HealthStatus.Missing in statuses -> HealthStatus.Missing
            HealthStatus.SkippedFallback in statuses -> HealthStatus.SkippedFallback
            else -> HealthStatus.Present
        }
    }

    private suspend fun checkSegment(segment: NzbSegment): HealthStatus {
        var skippedFallback = false

        for ([index, pool] in pools.withIndex()) {
            if (!isAllowed(index)) {
                skippedFallback = true
                continue
            }

            if (pool.use { connection -> connection.has(segment.messageId) }) {
                return HealthStatus.Present
            }
        }

        return if (skippedFallback) HealthStatus.SkippedFallback else HealthStatus.Missing
    }

    private fun isAllowed(poolIndex: Int): Boolean =
        poolIndex == 0 || fallbackAllowed(poolIndex - 1)

    private fun recordPoolUse(
        poolIndex: Int,
        byteCount: Long,
    ) {
        poolArticles[poolIndex].incrementAndGet()
        poolBytes[poolIndex].addAndGet(byteCount)
    }

    private enum class HealthStatus {
        Present,
        Missing,
        SkippedFallback,
    }
}

/** Bytes [from] until [until] of article [index] of [file]. */
private class Chunk(
    val file: PostedFile,
    val index: Int,
    val from: Int,
    val until: Int,
)

/** The article slices that hold video bytes [start] to [end] (inclusive), in order. */
private fun chunks(
    file: UsenetFile,
    start: Long,
    end: Long,
): Sequence<Chunk> = sequence {
    var pieceStart = 0L

    for (piece in file.pieces) {
        val pieceEnd = pieceStart + piece.length
        val overlapStart = maxOf(start, pieceStart)
        val overlapEnd = minOf(end, pieceEnd - 1) + 1 // end + 1 would overflow at Long.MAX_VALUE

        // From video coordinates to the posted file's.
        var position = piece.offset + (overlapStart - pieceStart)
        val stop = piece.offset + (overlapEnd - pieceStart)
        val partSize = piece.file.partSize.toLong()

        while (position < stop) {
            val index = (position / partSize).toInt()
            val partStart = index * partSize
            val until = minOf(stop, partStart + partSize)

            yield(
                Chunk(
                    file = piece.file,
                    index = index,
                    from = (position - partStart).toInt(),
                    until = (until - partStart).toInt(),
                ),
            )
            position = until
        }

        pieceStart = pieceEnd
    }
}

private class ArticleMissingException(messageId: String) : IOException("Article <$messageId> missing from the provider")
