# Interview Preparation Notes

Use this guide to explain and defend every architectural choice in interviews for SDE roles.

---

## 1. Short-Code Generation (`short_urls_id_seq` + Base62 + `Persistable`)

### 60-Second Explanation
> "When creating a new short link, we call `nextval('short_urls_id_seq')` in PostgreSQL to allocate a unique 64-bit integer ID, encode it in Base62 (`0-9a-zA-Z`), and insert the `ShortUrl` row in a single `INSERT`. Because `ShortUrl` implements Spring Data's `Persistable<Long>` with an `isNew` flag, Hibernate calls `persist()` instead of `merge()`, avoiding a wasted `SELECT` before every `INSERT`. If a custom alias already claimed the Base62 string for that ID, `UrlService` skips it and pulls the next sequence value, while PostgreSQL's `UNIQUE(short_code)` index acts as the final guarantee."

### Trade-Offs
- **Pros:** Zero random collision retries under high occupancy, compact codes (6 chars hold $62^6 \approx 56.8$ billion URLs), single insert round-trip.
- **Cons:** Codes are sequential/enumerable (`10`, `11`, `12`); a single PostgreSQL sequence is a central allocator.

### Follow-Up Questions & Strong Answers
- **Q: Why not random 7-character strings?**
  Random strings work at small scale, but you must catch `DataIntegrityViolationException` and retry on collisions (birthday paradox). Sequence + Base62 gives deterministic uniqueness without probing.
- **Q: What if competitors scrape your link count from sequential IDs?**
  Apply a reversible 64-bit Feistel permutation (or XOR with a secret + bit-shuffle) to the sequence ID before Base62 encoding. It stays 1-to-1 unique without changing the schema or adding lookups.
- **Q: Why did `repository.save()` originally issue an extra `SELECT`?**
  In Spring Data JPA, when `@Id` is manually assigned (not `@GeneratedValue`), `SimpleJpaRepository.save()` sees `id != null`, assumes the entity is detached, and calls `em.merge()`, which queries the DB first. Implementing `Persistable<Long>` tells Spring Data explicitly when the entity is new.

### What I Would Change at 10x Scale
Allocate sequence blocks in memory (Hi-Lo with `INCREMENT BY 1000`) or move to Snowflake-style 64-bit IDs per region so nodes generate IDs locally with zero DB sequence round-trips.

---

## 2. Caching & Invalidation (Cache-Aside + Delete Tombstone)

### 60-Second Explanation
> "Redirects (`GET /{code}`) are read-heavy, so we put Redis cache-aside in front of PostgreSQL under key `url:{code}`. On a hit, we verify `expiresAt` in the JSON payload and return `302` without touching Postgres. On a miss — or if Redis is down — we fall back to Postgres via `ux_short_urls_short_code` and populate Redis with `TTL = min(1 hour, time until expiry)`. On `DELETE`, we evict Redis inside `TransactionSynchronization.afterCommit()` and write a 30s delete tombstone (`url:del:{code}`), which `put()` checks atomically in a Lua script so an in-flight cache-miss reader cannot re-populate a deleted link."

### Trade-Offs
- **Pros:** PostgreSQL remains the authoritative source of truth; Redis failures degrade latency rather than availability (fail-open to DB); the 30s tombstone closes the classic cache-aside delete race without distributed locks.
- **Cons:** Cold cache misses pay one extra Redis miss check; a JVM thread paused >30s (extreme GC pause) between DB read and Redis write could still leave a stale entry up to `CACHE_TTL`.

### Follow-Up Questions & Strong Answers
- **Q: Why `afterCommit()` instead of evicting inside the `@Transactional` method?**
  If you `DEL` Redis before Postgres commits, another concurrent `GET` reads the still-uncommitted active row from Postgres and immediately writes it back to Redis.
- **Q: What happens if Redis goes completely down?**
  `RedisRedirectCache` catches `RuntimeException`, logs a warning, and returns `Optional.empty()` on `get` (no-op on `put`/`evict`). Redirects keep returning `302` from Postgres, while `/actuator/health` reports Redis `DOWN`.
- **Q: Why not negative-cache 404s?**
  If attackers scan random codes, caching every 404 would pollute Redis memory (cache penetration). At 10x scale, a Bloom filter in front of Postgres would block non-existent code lookups cheaply.

### What I Would Change at 10x Scale
Move Redis to Sentinel/Cluster for HA, add a tiny in-JVM Caffeine L1 cache (10s TTL) for extreme hot keys, and place a Bloom filter in front of DB misses to deflect random-code scans.

---

## 3. Rate Limiting (Redis Lua Fixed Window)

### 60-Second Explanation
> "`RateLimitInterceptor` runs before `shorten` (`30/min` per IP) and `redirect` (`300/min` per IP). It executes a single atomic Lua script (`INCR` + conditional `EXPIRE` on count `1`) in Redis so counters are shared across stateless app instances and a process crash can never leave a permanent key without a TTL. On limit exceeded, we throw `RateLimitExceededException`, returning HTTP `429` with a `Retry-After` header. If Redis fails, the limiter fails open so an infrastructure blip doesn't take down redirects."

### Trade-Offs
- **Pros:** Atomic, shared across instances, simple (~50 lines), zero extra dependencies.
- **Cons:** Fixed windows allow up to a 2x burst right across a minute boundary (`00:59.9` and `01:00.1`).

### Follow-Up Questions & Strong Answers
- **Q: Why not Bucket4j in-memory?**
  In-memory buckets are per-JVM; scaling to 4 instances silently multiplies every user's quota by 4.
- **Q: How do you prevent `X-Forwarded-For` spoofing?**
  `trust-forwarded-headers` defaults to `false` (using `request.getRemoteAddr()`). We only flip it to `true` when Caddy/ALB is configured to overwrite `X-Forwarded-For` with the true client socket IP.
- **Q: Why fail open instead of fail closed?**
  For a URL shortener, blocking all legitimate redirects during a Redis restart is worse than temporarily disabling rate limiting. For a payment or login endpoint, you might choose fail-closed.

### What I Would Change at 10x Scale
Move coarse IP rate limiting to the edge/API gateway (Cloudflare, Envoy, AWS WAF) so abusive traffic is dropped before consuming Tomcat worker threads.

---

## 4. In-Process Analytics & Click Aggregation

### 60-Second Explanation
> "Originally, every redirect queued an `@Async` DB `UPDATE` + `INSERT`, which meant Redis only absorbed reads while PostgreSQL writes still scaled 1:1 with traffic and viral links contended on one row. I replaced that with a lock-free in-memory `ConcurrentHashMap` of `LongAdder` counters and `AtomicLong` max timestamps (`ClickRecorder`), flushed to PostgreSQL in batches every 5 seconds via `@Scheduled`. `clickCount` is exact, while `url_clicks` (`recentClicks`) caps inserts at `CLICK_SAMPLES_PER_FLUSH` (10) per link per 5s to bound history growth. Failed flushes increment `flush_errors` and re-queue the delta and capped samples for retry; deleted targets increment `clicks.discarded`."

### Trade-Offs
- **Pros:** Zero DB/Redis writes and zero thread-pool queuing overhead on the 302 critical path; collapses 10,000 clicks on a viral link over 5s into a single PostgreSQL `UPDATE`; `/stats` adds local pending deltas so `clickCount` stays exact on a single instance.
- **Cons:** Up to 5 seconds of unflushed clicks in JVM memory could be lost on an ungraceful crash (`SIGKILL`, though `@PreDestroy` flushes on graceful shutdown), and `recentClicks` timestamps are sampled rather than exhaustive under heavy load (configurable via `CLICK_SAMPLES_PER_FLUSH`).

### Follow-Up Questions & Strong Answers
- **Q: Why `LongAdder` instead of `AtomicLong`?**
  Under high concurrency on a hot URL, `AtomicLong` spins on a single CAS memory location. `LongAdder` stripes increments across cells per thread and sums them on flush.
- **Q: How do you retire idle buckets from the map without losing a concurrent click?**
  Each bucket uses a `StampedLock`: `record()` acquires a shared read lock (lock-free across clickers) and checks `!retired`; cleanup acquires the write lock only when `count.sum() == 0` to mark `retired = true` before removing from the map.
- **Q: Why not Kafka?**
  A modular monolith shouldn't pay Kafka operational overhead for v1 analytics. Because `ClickRecorder.record(id, instant)` is behind a clean service boundary, swapping to Kafka/SQS later requires changing only `ClickRecorder`.

### What I Would Change at 10x Scale
Publish click events to Kafka/Kinesis and consume them into ClickHouse or partitioned PostgreSQL for zero-loss, cross-instance analytics.

---

## 5. SSRF & URL Abuse Protection

### 60-Second Explanation
> "A URL shortener must **never** fetch or DNS-resolve user-submitted URLs synchronously — doing so turns the server into an SSRF proxy that probes internal networks or metadata endpoints (`169.254.169.254`), and DNS can also be bypassed via DNS rebinding. Instead, `TargetUrlValidator` performs purely structural checks plus a static configurable domain blocklist in Java: `http`/`https` only, no userinfo credentials, trailing-dot normalization, full RFC 6890 special-use IPv4/IPv6 CIDR blocking (including CGNAT `100.64.0.0/10` and `::ffff:` IPv4-mapped IPv6), obfuscated numeric IP rejection (`2130706433`, `0x7f.0.0.1`), blocked domains, and self-domain loop prevention. Dynamic phishing reputation checks (e.g., Google Safe Browsing) are explicitly future work, not implemented."

### Trade-Offs
- **Pros:** Sub-microsecond validation, immune to synchronous SSRF and DNS timeouts.
- **Cons:** Syntactic checks cannot catch a public domain (`evil.com`) whose DNS record resolves to `127.0.0.1` or serves phishing content.

### Follow-Up Questions & Strong Answers
- **Q: Why not call `InetAddress.getByName(host)` to check if a domain resolves to `10.0.0.0/8`?**
  Because `getByName` performs live network DNS queries (latency, availability coupling, DNS exfiltration), and an attacker controls their DNS TTL (DNS rebinding: return `1.2.3.4` at validation time, `127.0.0.1` later). Since our server never fetches the destination (the user's browser does), our server isn't exposed to DNS rebinding; we only protect users from malicious literal/self-loop URLs.
- **Q: How would you detect phishing/malware domains?**
  Integrate **Google Safe Browsing Lookup API** (or an async background scanner + local hash-prefix cache) asynchronously after creation or via an API check before activation — explicitly documented as future work, not implemented today.

### What I Would Change at 10x Scale
Add an asynchronous reputation worker checking newly created URLs against Google Safe Browsing / PhishTank and auto-flagging/disabling malicious links.

---

## 6. Concurrency & Uniqueness

### 60-Second Explanation
> "In distributed systems, 'check-then-insert' in Java always has a TOCTOU race. So PostgreSQL owns uniqueness via two indexes: `UNIQUE (short_code)` and partial `UNIQUE (original_url) WHERE deleted_at IS NULL`. When two threads shorten the same URL concurrently, both miss the initial `SELECT` and attempt `INSERT`. One commits; the other fails with `DataIntegrityViolationException`. Because Hibernate marks that transaction rollback-only, `UrlService.shorten()` is non-transactional and retries `self.persistShorten()` once in a brand-new transaction, where it reads and reuses the winner's committed row."

### Trade-Offs
- **Pros:** Correct under arbitrary concurrency across multiple app instances; zero application-level distributed locks needed.
- **Cons:** Contested duplicate inserts pay one rolled-back transaction before succeeding on retry.

### Follow-Up Questions & Strong Answers
- **Q: How did you verify this?**
  `ConcurrencyIntegrationTest` uses an `ExecutorService` + `CountDownLatch` with 10 threads firing simultaneously against real PostgreSQL: same-URL produces 1 `201` + 9 `200`s and 1 DB row; contested custom-alias produces 1 `201` + 9 `409`s.

### What I Would Change at 10x Scale
If duplicate-URL enforcement becomes a hot-path write bottleneck across shards, drop the global `original_url` unique constraint or move it to an idempotency key per user/request.

---

## 7. Scaling to 1B Redirects/Month

### 60-Second Explanation
> "1 billion redirects/month is ~386 avg QPS and ~1,930 peak QPS (at 5x). With a 90–95% Redis hit rate, Redis handles ~1,930 req/s (well below its ~50k–100k ops/s ceiling) and PostgreSQL sees only ~100–200 point-lookup QPS. At 100M URLs (~550 bytes/row including indexes), `short_urls` is ~55 GB and a 20% hot working set in Redis is ~5 GB. We size HikariCP via `instances × pool_size < Postgres max_connections` (e.g. 8 × 10 = 80 < 100)."

### What I Would Change at 10x Scale
Add PgBouncer + Postgres read replicas for cold lookups/stats, monthly range-partition `url_clicks` (so retention drops whole partitions cleanly), and shard `short_urls` by `short_code` at 100M+ rows.

---

## 8. Schema & Indexes (V1 + V2)

### 60-Second Explanation
> "Flyway manages all DDL (`ddl-auto: none`) because Hibernate cannot express partial unique indexes cleanly. V1 defines `short_urls` and `url_clicks` (`ON DELETE CASCADE`) with `UNIQUE(short_code)` and partial `UNIQUE(original_url) WHERE deleted_at IS NULL`. V2 adds two partial indexes (`expires_at WHERE expires_at IS NOT NULL`, `deleted_at WHERE deleted_at IS NOT NULL`) so normal active inserts pay zero extra index overhead while `PurgeJob` deletes expired/deleted rows in bounded batches of 1,000 without table scans."

### What I Would Change at 10x Scale
Range-partition `url_clicks` by month so pruning old click rows is `DROP TABLE` metadata work instead of `DELETE` + `VACUUM`.

---

## 9. Transactions & the `@Lazy` Self-Injected Proxy in `UrlService`

### 60-Second Explanation
> "Spring `@Transactional` works via an AOP proxy wrapping `UrlService`. If a non-transactional method `this.persistShorten()` were called directly via `this`, it would bypass the proxy and run without a transaction — and worse, catching `DataIntegrityViolationException` inside `@Transactional` fails because Hibernate marks the transaction rollback-only. Injecting `@Lazy UrlService self` lets `shorten()` run *outside* a transaction and call `self.persistShorten()` through the proxy, giving each retry its own clean transaction."

### Follow-Up Questions & Strong Answers
- **Q: Is there an alternative to `@Lazy self`?**
  Yes: extract `ShortenPersistenceService` into a separate Spring bean (cleaner when classes grow), or use `TransactionTemplate` programmatically (which we used in `ClickRecorder` and `PurgeJob` for exactly this reason).

---

## Honest Limitations to Volunteer Upfront

1. **Up to 5s of click data in memory:** `ClickRecorder` buffers deltas in JVM memory between scheduled flushes; a hard crash loses that window, and multi-instance `/stats` is eventually consistent within 5s.
2. **Sequential codes reveal volume:** Base62 of `short_urls_id_seq` is enumerable until a Feistel permutation is added.
3. **No live threat intelligence:** `TargetUrlValidator` blocks special-use IPs and static blocked domains without calling Google Safe Browsing.
4. **Fixed-window rate limit edge burst:** A client can send up to 2x requests straddling a 60-second window boundary.
5. **Single-VM deployment baseline:** Current Compose + Caddy setup has one host failure domain; HA requires managed RDS/ElastiCache and multiple app replicas.
