# usenet-kotlin

[![Maven Central](https://img.shields.io/maven-central/v/io.github.carterhudson/usenet-core)](https://central.sonatype.com/namespace/io.github.carterhudson)

Stream files straight from Usenet in Kotlin, with no download client and nothing written to disk.

Give it an NZB and a Usenet provider. It checks that the articles are still there, finds the video, and hands back
any byte range of it as it downloads. Seeking is just asking for another range.

- **`usenet-core`**: NZB parsing, a pooled NNTP (Network News Transfer Protocol) client over TLS, yEnc decoding,
  and RAR volume reading. Depends only on kotlinx.coroutines.
- **`usenet-ktor`**: serves opened files from a Ktor server at `GET /stream/{id}`, with HTTP byte ranges, so any
  video player can stream and seek.

## What streams

- A video posted as a plain file (`.mkv`, `.mp4`, `.avi`, `.ts`, `.mov`, `.webm`, `.m4v`). The largest one wins,
  unless a RAR set beside it is bigger, as when the plain file is a sample.
- A video stored, uncompressed, across RAR 4 or RAR 5 volumes (`name.part01.rar`, or `name.rar`, `name.r00`, ...).

Compressed or encrypted archives cannot be read in place, so they are reported as dead, as are posts with missing
articles or incomplete volumes. Obfuscated file names are not recovered.

## Install

On Maven Central:

| Module | Coordinates |
|---|---|
| `usenet-core` | `io.github.carterhudson:usenet-core:0.4.0` |
| `usenet-ktor` | `io.github.carterhudson:usenet-ktor:0.4.0` |

Gradle (Kotlin DSL):

```kotlin
dependencies {
    implementation("io.github.carterhudson:usenet-core:0.4.0")
    // Only for serving over Ktor:
    implementation("io.github.carterhudson:usenet-ktor:0.4.0")
}
```

Maven:

```xml
<dependency>
    <groupId>io.github.carterhudson</groupId>
    <artifactId>usenet-core</artifactId>
    <version>0.4.0</version>
</dependency>
```

Requires JVM 17.

## Use

```kotlin
val client = UsenetClient(
    NntpServer(
        host = "news.example.com",
        username = "user",
        password = "secret",
        connections = 20, // your plan's limit
    ),
)

when (val opened = client.open(Nzb.parse(nzbBytes))) {
    is OpenResult.Ready -> {
        val file = opened.file
        client.bytes(file, range = 0L..1_048_575L).collect { chunk -> output.write(chunk) }
    }
    is OpenResult.Dead -> println("Never streams: ${opened.reason}") // try another post
    is OpenResult.Unavailable -> println("Provider trouble: ${opened.cause}") // retry later
}
```

`bytes()` downloads a few articles ahead of the one it is emitting (`readAhead`, 8 by default). Cancel the
collector to stop. `open()` first checks a sample of articles across the whole post (`healthSample`, 20 by default),
so a taken-down post fails in about a second.

Pass `fallbacks` (a block account, say) to fetch the articles your main server is missing from other servers, in
order. Pick one on a different backbone: takedowns remove articles from one backbone at a time. Only missing articles
are downloaded from a fallback, and a post counts as dead only when no server has an article.

```kotlin
val client = UsenetClient(
    server = NntpServer(host = "news.example.com", username = "user", password = "secret"),
    fallbacks = listOf(
        NntpServer(host = "block.example.net", username = "user", password = "secret", connections = 10),
    ),
)
```

`client.articlesFromFallbacks()` and `client.bytesFromFallbacks()` count the articles and article body bytes each
fallback has supplied, in the same order, to show how much a block account is used. Pass `fallbackAllowed` (taking
the zero-based fallback index) to skip a fallback dynamically once a quota cap is reached. `client.poolStats()` gives
the same counts for every server, the primary first, along with its connections in use, idle, and allowed.

### Serving over Ktor

```kotlin
val client = UsenetClient(server)
val registry = StreamRegistry()

embeddedServer(CIO, port = 8080) {
    routing { streamRoutes(registry = registry, client = client) }
}.start()

// After opening:
val id = registry.register(opened.file)
// Play http://localhost:8080/stream/$id in mpv, VLC or a browser that supports the container.
```

## Connections

`NntpServer.tls` defaults to on for every port but 119. Connections open on demand up to `connections` and are
reused most-recently-used first, with idle connections expired after a minute. Transient I/O failures retry on a
fresh connection. `client.close()` closes the idle ones.

## Acknowledgements

Inspired by [NzbDAV](https://github.com/nzbdav-dev/nzbdav), which first showed that a release can be played
straight from Usenet, including from stored RAR volumes, without downloading it first. This library is a separate
implementation and shares no code with it.

## Licence

Apache License 2.0. See [LICENSE](LICENSE).
