# Architecture

This project is a modular monolith built with Java 21, Spring Boot 3.4, PostgreSQL 16, and Redis 7. One deployable JVM process keeps deployment simple while strict package boundaries preserve clean separation of concerns.

## Package Responsibilities

| Package | Responsibility |
| --- | --- |
| `api` | HTTP endpoints (`UrlController`, `RedirectController`), DTOs, `UrlMapper`, and `GlobalExceptionHandler` (`ApiError` responses + `Retry-After` on 429). |
| `service` | Use-case orchestration (`UrlService`), `Base62Encoder`, transaction-retry handling on concurrent unique-key collisions, and scheduled retention cleanup (`PurgeJob`). |
| `domain` | JPA entities (`ShortUrl` implementing `Persistable<Long>`, `UrlClick`) and domain exceptions mapped to HTTP status codes. |
| `persistence` | Spring Data JPA repositories (`ShortUrlRepository`, `UrlClickRepository`) with native sequence allocation and batched click/purge queries. |
| `cache` | `RedirectCache` abstraction and `RedisRedirectCache` implementing cache-aside reads, Lua tombstone-guarded fills, and fail-open fallback on Redis errors. |
| `security` | Static SSRF-safe `TargetUrlValidator` (special-use IPv4/IPv6 + static configurable domain blocklist + self-loop guard, zero network calls; Safe Browsing is future work), `CustomAliasValidator`, SHA-256 `DeleteTokenService`, `RedisRateLimiter`, and `RateLimitInterceptor`. |
| `analytics` | `ClickRecorder`: in-memory `LongAdder` aggregation with bounded `url_clicks` sampling and scheduled batch flush + retry requeue to PostgreSQL. |
| `config` | Type-safe `UrlShortenerProperties`, `AsyncConfig` (bounded thread pool + scheduling + drop metric), `WebConfig`, `TimeConfig`, and `OpenApiConfig`. |

## Request & Response Flows

### 1. Shorten (`POST /api/urls/shorten`)
1. `RateLimitInterceptor` checks `rl:shorten:{ip}` in Redis (default 30/min, fails open).
2. `TargetUrlValidator` normalizes scheme/host and rejects invalid schemes, credentials, special-use IPv4/IPv6 literals, obfuscated numeric hosts, configured blocked domains, and self-domain loops — without opening any socket or DNS connection.
3. `UrlService.shorten()` delegates to `self.persistShorten()` (through the Spring `@Lazy` proxy so `@Transactional` applies cleanly) and retries once in a fresh transaction if a concurrent request hits a PostgreSQL unique constraint.
4. Active duplicate `original_url` rows (`deleted_at IS NULL`) are reused (`200 OK`, `deleteToken: null`); expired duplicates are soft-deleted and replaced.
5. New rows allocate `id` from `short_urls_id_seq`, compute Base62 (skipping any colliding custom alias) or validate the custom alias, and call `save()` with `Persistable.isNew() == true` so Hibernate executes a single `INSERT` with no preceding `SELECT`.

### 2. Redirect (`GET /{code}`)
1. `RateLimitInterceptor` checks `rl:redirect:{ip}` (default 300/min).
2. `UrlService.resolveForRedirect()` records latency with Micrometer `Timer` (`url_shortener.redirect.latency`) and checks Redis (`url:{code}`).
3. **Cache hit:** checks `expiresAt` in payload (evicting if expired), increments `url_shortener.cache.hits`, dispatches async click recording, and returns `302 Found` with `Location`.
4. **Cache miss (or Redis failure):** increments `url_shortener.cache.misses`, queries PostgreSQL by unique `short_code`, validates `!deleted && !expired`, fills Redis with `TTL = min(configured TTL, time to expiry)`, updates `ClickRecorder`, and returns `302 Found`.
5. **Click path:** `ClickRecorder.record()` increments an in-memory `LongAdder` bucket per `short_url_id` and captures up to `CLICK_SAMPLES_PER_FLUSH` (`10`) timestamps per flush window (~50ns, zero DB/Redis I/O on the 302 thread). `@Scheduled` flushes aggregated deltas to PostgreSQL every 5 seconds, re-queuing deltas/samples on transient DB errors and counting missing/deleted targets under `url_shortener.clicks.discarded`.

### 3. Stats & Metadata (`GET /api/urls/{code}`, `GET /api/urls/{code}/stats`)
- Metadata and stats read PostgreSQL for authoritative status and recent sampled `url_clicks` (up to 100).
- `/stats` adds any unflushed in-memory `ClickRecorder` delta for that instance so `clickCount` stays exact while `recentClicks` remains bounded/sampled.

### 4. Soft Delete (`DELETE /api/urls/{code}`) & Cache Invalidation
1. `DeleteTokenService` compares `SHA-256(X-Delete-Token)` in constant time (`MessageDigest.isEqual`).
2. `UrlService.delete()` sets `deleted_at` in PostgreSQL and registers a `TransactionSynchronization.afterCommit()` callback to call `redirectCache.evict(code)`.
3. `RedisRedirectCache.evict()` atomically `DEL`s `url:{code}` and sets a short-lived delete tombstone `url:del:{code}` (`30s` default). `RedisRedirectCache.put()` uses a Lua script that refuses to populate `url:{code}` if `url:del:{code}` exists, closing the window where an in-flight DB read could re-cache a deleted link.

### 5. Scheduled Purge (`PurgeJob`)
- Runs daily at 03:00 UTC (`0 0 3 * * *`) under a PostgreSQL session advisory lock (`pg_try_advisory_lock`) so only one app instance executes cleanup at a time. Deletes soft-deleted/expired `short_urls` older than `30d` (cascading to `url_clicks`) and prunes `url_clicks` older than `90d` in bounded batches of `1000` rows using V2 partial/range indexes.

## Scale: Implemented Now vs Future

| Concern | Implemented Now | Future Evolution (10x–100x Scale) |
| --- | --- | --- |
| Application tier | Stateless Spring Boot JVM, Docker Compose | Multiple stateless instances behind L7 load balancer |
| Database | Single PostgreSQL 16 + HikariCP + V2 partial indexes | Read replicas for analytics/misses; hash partitioning on `short_urls` |
| ID generation | Single `short_urls_id_seq` + Base62 | Per-region sequence offsets or Snowflake / Hi-Lo ID allocator |
| Caching | Single Redis 7 cache-aside + 30s delete tombstone | Redis Cluster / Sentinel + optional tiny in-JVM L1 cache for viral links |
| Analytics | In-process `LongAdder` aggregation + 5s batch flush | Kafka/SQS event stream + dedicated analytics consumer / ClickHouse |
| Rate limiting | Redis Lua fixed-window interceptor | Edge / API Gateway (Cloudflare / Envoy / Kong) rate limiting |
