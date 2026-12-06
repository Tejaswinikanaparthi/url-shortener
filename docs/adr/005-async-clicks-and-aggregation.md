# ADR 005: In-Process LongAdder Aggregation & Scheduled Click Flush

## Status

Accepted

## Context

Originally, every redirect queued an `@Async` task that executed `UPDATE short_urls SET click_count = click_count + 1` and `INSERT INTO url_clicks` directly against PostgreSQL. Even with Redis absorbing reads, write traffic still scaled 1:1 with redirects, causing hot-row lock contention on viral links and silent task drops on executor queue overflow.

## Decision

Keep click tracking **in-process** without blocking the `302` response on DB/Redis I/O, using a synchronous in-memory `LongAdder` aggregator (`ClickRecorder`) paired with `@Scheduled` batch flushes:

1. `ClickRecorder.record(id, now)` increments a `ConcurrentHashMap<Long, PendingBucket>` backed by `LongAdder`, an `AtomicLong` max timestamp, and a bounded sample queue (`max-click-samples-per-flush`, default `10`) directly on the calling thread (~50ns, no `@Async` thread-pool or `queue_full` overhead).
2. `@Scheduled` (`flush-interval`, default `5s`) and `@PreDestroy` flush aggregated `(delta, lastAccessedAt)` updates to PostgreSQL in one `UPDATE` per active link per interval, plus at most `CLICK_SAMPLES_PER_FLUSH` `UrlClick` rows.
3. **Failure & missing-row accounting:**
   - If `addClicks` throws (transient DB outage), `url_shortener.clicks.flush_errors` increments and the `delta` plus capped `samples` are **re-queued** into the bucket for the next flush retry.
   - `url_shortener.clicks.flushed` increments only when `addClicks` returns `1`.
   - When `addClicks` returns `0` (the row was hard-purged or soft-deleted before flush), `url_shortener.clicks.discarded` increments.
   - Only exceeding `max-pending-entries` (default `50,000` distinct concurrent links) drops and counts `url_shortener.clicks.dropped{reason="buffer_full"}`.
4. **Exact totals vs sampled history:** `clickCount` sums every redirect via `LongAdder` and is **exact** (with `GET /api/urls/{code}/stats` adding local unflushed `pendingCount(id)` to PostgreSQL's persisted `click_count`). By contrast, `recentClicks` (`url_clicks`) is **sampled** (up to `CLICK_SAMPLES_PER_FLUSH` timestamps per link per 5s window). Raising `CLICK_SAMPLES_PER_FLUSH` increases timestamp granularity at the cost of linear `url_clicks` insert and index write volume under traffic spikes.

## Alternatives Considered

| Option | Pros | Cons |
| --- | --- | --- |
| **In-memory `LongAdder` + `@Scheduled` flush (Chosen)** | Zero Redis/DB write per click; collapses 10k clicks/5s on a viral link into 1 `UPDATE`; survives Redis outage; retries transient DB flush failures | Up to `flush-interval` (5s) of un-flushed clicks in JVM memory could be lost on `SIGKILL`; `/stats` across multiple instances is eventually consistent within 5s |
| **Redis `HINCRBY` + scheduled Postgres flush** | Survives JVM restart; shared across app instances | Adds a Redis write command per click; couples click durability to Redis availability |
| **Message Queue (Kafka / RabbitMQ) + Consumer** | Durable, replayable, decouples analytics completely | Adds broker operations and deployment complexity outside a modular monolith |
| **Per-click async DB `UPDATE` + `INSERT`** | Simplest implementation | Severe row lock contention on viral URLs; unbounded `url_clicks` growth |

## Consequences

- Redirect latency is completely decoupled from PostgreSQL write throughput.
- At 10x multi-instance scale where unsampled or zero-loss clickstreams are required, replace `ClickRecorder` behind `record(id, instant)` with Redis Streams or Kafka without changing `UrlService` or `RedirectController`.
