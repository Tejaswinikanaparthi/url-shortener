# Performance Testing

This document defines the k6 load-test scenarios, how to run them on Windows PowerShell, what metrics to observe, and how to measure the Section B optimizations honestly.

## 1. Prerequisites

- [k6](https://k6.io/docs/get-started/installation/) installed (`winget install k6 --source winget`).
- Full stack running (`docker compose up --build -d`) or local app + Compose infra (`docker compose up -d postgres redis` + `mvn spring-boot:run`).
- **Important about rate limits:** Default limits (`30/min` shorten, `300/min` redirect per IP) will return HTTP `429` during single-machine k6 runs. For throughput benchmarks, override them temporarily in `.env` or environment variables:

```powershell
$env:RATE_LIMIT_SHORTEN = "100000"
$env:RATE_LIMIT_REDIRECT = "100000"
docker compose up --build -d
```

Reset them back to `30` and `300` afterward.

---

## 2. Running the Scenarios

All scripts use `redirects: 0` so k6 measures our `302` response time without calling external hosts like `example.com`.

| Script | Workload | Command |
| --- | --- | --- |
| `perf/redirect-warm.js` | Warm Redis cache-aside redirect (ramp + 80 VU spike) | `k6 run perf/redirect-warm.js` |
| `perf/redirect-cold.js` | Cold cache miss redirect (500 distinct uncached codes -> Postgres) | `k6 run perf/redirect-cold.js` |
| `perf/shorten-load.js` | Unique URL creation (`POST /api/urls/shorten`, ramp + spike) | `k6 run perf/shorten-load.js` |
| `perf/mixed-workload.js` | ~95% redirects / ~5% creates (ramp + spike) | `k6 run perf/mixed-workload.js` |

To point at another host:

```powershell
$env:BASE_URL = "http://localhost:8080"
k6 run perf/mixed-workload.js
```

---

## 3. What to Watch

### k6 output
- `http_req_duration`: inspect `med` (p50), `p(95)`, `p(99)`.
- `http_reqs`: requests per second (throughput).
- `http_req_failed`: error rate (should be `0.00%` when rate limits are raised).

### Spring Boot Actuator Metrics

Query metrics before and immediately after a run:

```powershell
Invoke-RestMethod http://localhost:8080/actuator/metrics/url_shortener.redirect.latency
Invoke-RestMethod http://localhost:8080/actuator/metrics/url_shortener.cache.hits
Invoke-RestMethod http://localhost:8080/actuator/metrics/url_shortener.cache.misses
Invoke-RestMethod http://localhost:8080/actuator/metrics/url_shortener.clicks.dropped
Invoke-RestMethod http://localhost:8080/actuator/metrics/url_shortener.clicks.flushed
Invoke-RestMethod http://localhost:8080/actuator/metrics/hikaricp.connections.active
Invoke-RestMethod http://localhost:8080/actuator/metrics/hikaricp.connections.pending
```

Calculate cache hit ratio from deltas (`before` -> `after`):

`hit_rate = delta_hits / (delta_hits + delta_misses)`

Watch `hikaricp.connections.pending`: if it rises above `0` consistently during `redirect-cold` or `shorten-load`, the DB pool (`DB_POOL_SIZE`, default 10) is saturating.

---

## 4. Results Table (Fill After Running Locally)

> Do not invent numbers. Run each script on your machine and record your measured values below.

| Scenario | VUs (Steady / Spike) | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Error Rate | Redis Hit Rate | Dropped Clicks |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Warm Redirect (`redirect-warm.js`) | 20 / 80 | | | | | | | |
| Cold Redirect (`redirect-cold.js`) | 10 | | | | | | | |
| Shorten Load (`shorten-load.js`) | 10 / 30 | | | | | | | |
| Mixed 95/5 (`mixed-workload.js`) | 20 / 60 | | | | | | | |

---

## 5. Before / After Measurement Procedure (Section B Optimizations)

### A. Extra `SELECT` on Insert (`Persistable<Long>`)
1. Check automated proof in `ShortUrlRepositoryTest.insertDoesNotIssueExtraSelect` (`Statistics.getPrepareStatementCount() == 1`, `getEntityLoadCount() == 0`).
2. Under `shorten-load.js`, inspect PostgreSQL query counts before/after (`docker exec url-shortener-postgres psql -U urlshortener -c "SELECT calls, query FROM pg_stat_statements ORDER BY calls DESC LIMIT 10;"` if `pg_stat_statements` is enabled, or enable `spring.jpa.show-sql=true` briefly and count `select ... from short_urls where id=?` = 0).

### B. Click Write Amplification (Per-Click `UPDATE`+`INSERT` -> `LongAdder` Aggregation + Scheduled Flush)
1. Measure PostgreSQL tuple writes before and after `redirect-warm.js` (e.g., 10,000 redirects):
   ```powershell
   docker exec url-shortener-postgres psql -U urlshortener -d urlshortener -c "SELECT relname, n_tup_ins, n_tup_upd FROM pg_stat_user_tables WHERE relname IN ('short_urls', 'url_clicks');"
   ```
2. Expected shift:
   - Before: ~10,000 `short_urls` updates + ~10,000 `url_clicks` inserts.
   - After: `short_urls` updates drop to roughly `active_links * (test_duration_s / flush_interval_s)`, and `url_clicks` inserts are capped at `max_samples_per_flush` (10) per link per flush window.
3. Compare `url_shortener.clicks.dropped` and `hikaricp.connections.active` during the 80 VU spike.

---

## 6. Testing Concurrency & Rate Limiting Under Load

- **Concurrency:** Automated in `ConcurrencyIntegrationTest` (`ExecutorService` + `CountDownLatch` across 10 threads for duplicate URLs, distinct URLs, and contested custom aliases). To stress concurrency with k6, point `redirect-warm.js` or a custom k6 script with `constant-vus` at a single `url` body.
- **Rate limiting under load:** Leave `RATE_LIMIT_SHORTEN=30` and `RATE_LIMIT_REDIRECT=300`, run `k6 run perf/redirect-warm.js` with `20 VUs`, and verify HTTP `429` responses appear after 300 requests within the 60s window and include `Retry-After: 60`. Automated verification lives in `RateLimitIntegrationTest`.
