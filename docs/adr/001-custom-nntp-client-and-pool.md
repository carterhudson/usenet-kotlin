# 001: Custom raw-byte NNTP client, LIFO pool, and 430-only fallback

Status: Accepted
Date: 2026-12-18

## Context

`usenet-core` streams yEnc-encoded video articles directly from Usenet over TLS under high concurrency (`readAhead`,
release racing, and seek cancellation) while keeping its runtime dependency list to `kotlinx.coroutines` only.

## Decision

- Implement `NntpConnection` directly over `java.net.Socket` and `SSLSocket` instead of Apache Commons Net
  (`NNTPClient`). Only 4 commands (`AUTHINFO`, `STAT`, `BODY`, `QUIT`) plus dot-unstuffing are needed, yEnc carries
  raw 8-bit bytes that should not pass through a `Reader` decoding layer, and Commons Net has no `NNTPSClient`, so
  TLS hostname verification (`endpointIdentificationAlgorithm = "HTTPS"`) and SNI must be wired directly anyway.
- Split socket timeouts into `connectTimeout` (`10s` for TCP connect, TLS handshake, greeting, and login) and
  `readTimeout` (`15s` for `BODY` and `STAT`). Add `abort()` to close broken or expired sockets without sending
  `QUIT`.
- Implement `NntpPool` directly with a suspending `Semaphore` and a LIFO `ConcurrentLinkedDeque` instead of Apache
  Commons Pool 2 (`GenericObjectPool`). `Semaphore.withPermit` suspends coroutines and honors cancellation
  immediately during release races and seeks. LIFO reuse keeps active sockets warm while `idleTimeout` (`60s`) evicts
  cold sockets on borrow and from the tail on return. Transient `IOException`s retry up to `maxFreshAttempts` (`2`).
- Keep `UsenetClient` fallback servers (typically paid block accounts) strictly for NNTP `430` missing articles, not
  for primary-server `IOException`s.

## Consequences

- `usenet-core` keeps zero extra runtime dependencies beyond `kotlinx.coroutines`.
- Transient primary-server stalls recover on retry without silently spending paid block-account quota.
- Revisit `commons-pool2` only if background eviction threads, idle keep-alives, or full drain-on-close tracking are
  needed. Revisit Ktor raw sockets or Netty only if mid-read non-blocking cancellation is needed.
