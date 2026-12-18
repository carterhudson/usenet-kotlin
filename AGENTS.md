# usenet-kotlin

A Kotlin library for streaming plain or uncompressed RAR-stored videos straight from Usenet articles, with no download
client and nothing written to disk.

## Modules

| Module | What it is | Key files |
|---|---|---|
| `usenet-core` | NZB parsing, pooled NNTP client over TLS, yEnc decoding, RAR volume reading (`kotlinx.coroutines` only) | `UsenetClient.kt`, `NntpPool.kt`, `NntpConnection.kt`, `Nzb.kt`, `Rar.kt`, `Yenc.kt` |
| `usenet-ktor` | Ktor route handler serving opened files at `GET /stream/{id}` with HTTP byte ranges | `StreamRegistry.kt`, `StreamRoutes.kt` |

`usenet-core` enables Kotlin `explicitApi()` and publishes to Maven Central alongside `usenet-ktor`.

## Architecture decisions

Design reasoning lives in `docs/adr/`; read relevant ADRs before changing a design.

## Commands

```bash
./gradlew test                          # run all tests in usenet-core and usenet-ktor
./gradlew :usenet-core:test             # core tests only
```

## Conventions

- Commit messages are one plain sentence describing the user-visible effect. One topic per commit.
- One top-level type per file.
- Kotlin 2.5, JVM toolchain 17. Versions live in `gradle/libs.versions.toml`.
