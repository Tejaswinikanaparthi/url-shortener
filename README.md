# URL Shortener

A production-style URL shortener built as a **Java 21 / Spring Boot 3.4 modular monolith** backed by **PostgreSQL 16** (source of truth) and **Redis 7** (cache-aside + distributed rate limiting).

Designed for low-latency redirects (`GET /{code}`), strong database uniqueness guarantees under concurrency, SSRF-safe validation, and observable performance.

---
## Application Screenshots

### Swagger API Documentation
![Swagger UI](https://raw.githubusercontent.com/Tejaswinikanaparthi/url-shortener/main/screenshots/swagger-ui.png)

### URL Creation — 201 Created
![URL Creation](https://raw.githubusercontent.com/Tejaswinikanaparthi/url-shortener/main/screenshots/url-creation.png)

### URL Redirection
![URL Redirect](https://raw.githubusercontent.com/Tejaswinikanaparthi/url-shortener/main/screenshots/url-redirect.png)
## Key Features

- **Deterministic Base62 codes + custom aliases:** Sequence-allocated `BIGINT` IDs encoded in Base62 (`short_urls_id_seq`), with automatic skip on custom-alias collisions and a final `UNIQUE (short_code)` index guarantee.
- **Zero-select inserts:** `ShortUrl` implements `Persistable<Long>`, eliminating Hibernate's extra `SELECT` before `INSERT`.
- **Active duplicate reuse:** Partial unique index `UNIQUE (original_url) WHERE deleted_at IS NULL` returns `200 OK` for active duplicates while allowing re-shortening after soft delete.
- **Hot-path Redis cache-aside:** `GET /{code}` reads Redis first (`TTL = min(1h, time until expiry)`), falls back transparently to PostgreSQL on Redis outages, evicts after commit on delete, and uses a 30s atomic Lua delete tombstone to prevent stale cache refills.
- **Write-amplification-free click analytics:** In-memory `LongAdder` aggregation batches `click_count` updates and sampled `url_clicks` inserts to PostgreSQL on a 5s schedule (re-queuing failed batches on transient DB errors), keeping redirects lock-free. `clickCount` is exact; `recentClicks` is sampled (`CLICK_SAMPLES_PER_FLUSH=10`, raise in `.env` for finer history at higher DB write cost).
- **SSRF & static abuse defense:** Rejects non-HTTP(S) schemes, credentials, special-use IPv4/IPv6 ranges (`10.0.0.0/8`, `100.64.0.0/10`, `169.254.0.0/16`, `::ffff:127.0.0.1`, etc.), obfuscated numeric hosts, a static configurable domain blocklist, and self-domain redirect loops — without opening sockets or performing DNS lookups. Live phishing feeds (such as Google Safe Browsing) are future work, not implemented.
- **Token-protected soft delete & advisory-locked purge:** One-time 32-byte delete tokens stored as SHA-256 hashes (constant-time verified) plus daily batched cleanup (`PurgeJob` guarded by a PostgreSQL advisory lock + Flyway V2 partial indexes).
- **Distributed rate limiting & observability:** Redis Lua fixed-window rate limits (`30/min` shorten, `300/min` redirect per IP) and Micrometer metrics (`url_shortener.cache.hits`, `misses`, `clicks.dropped`, `redirect.latency`) on `/actuator/metrics`.

---

## Architecture Summary

```text
Client ──► Reverse Proxy (Caddy) ──► Spring Boot Modular Monolith (:8080)
                                        ├── Redis 7 (cache-aside url:{code}, tombstone url:del:{code}, rate limit rl:*)
                                        └── PostgreSQL 16 (source of truth, Flyway V1 + V2)
```

See [Architecture](docs/architecture.md), [Mermaid Diagrams](docs/diagrams.md), and [Scalability & Capacity Planning](docs/scalability.md).

---

## Quick Start

### Option 1: Full Containerized Stack (Docker Compose)

```powershell
Copy-Item .env.example .env
docker compose up --build -d
Invoke-RestMethod http://localhost:8080/actuator/health
```

### Option 2: Local JVM + Compose Infrastructure (Development & Tests)

```powershell
docker compose up -d postgres redis
mvn spring-boot:run
```

### Try the API (PowerShell)

```powershell
# 1. Shorten a URL
$created = Invoke-RestMethod -Method Post `
  -Uri http://localhost:8080/api/urls/shorten `
  -ContentType application/json `
  -Body '{"url":"https://example.com/docs"}'
$created

# 2. Inspect 302 redirect without following it
Invoke-WebRequest -Uri "http://localhost:8080/$($created.code)" -MaximumRedirection 0 -ErrorAction SilentlyContinue

# 3. Check stats (after a short wait or flush)
Invoke-RestMethod -Uri "http://localhost:8080/api/urls/$($created.code)/stats"

# 4. Soft-delete using the one-time deleteToken
Invoke-WebRequest -Method Delete `
  -Uri "http://localhost:8080/api/urls/$($created.code)" `
  -Headers @{ "X-Delete-Token" = $created.deleteToken }
```

Swagger UI: `http://localhost:8080/swagger-ui.html` · Postman collection: [url-shortener.postman_collection.json](docs/postman/url-shortener.postman_collection.json)

---

## API Summary

| Method & Path | Purpose | Status Codes |
| --- | --- | --- |
| `POST /api/urls/shorten` | Create or reuse active short URL (`deleteToken` shown on `201` only) | `201`, `200`, `400`, `409`, `429` |
| `GET /{code}` | Redirect to target URL (`302 Found`, in-memory click tracking) | `302`, `404`, `410`, `429` |
| `GET /api/urls/{code}` | Mapping metadata (`expired: true` if past `expiresAt`) | `200`, `404` |
| `GET /api/urls/{code}/stats` | Exact `clickCount` + up to 100 recent sampled click timestamps (`recentClicks`) | `200`, `404` |
| `DELETE /api/urls/{code}` | Soft-delete via `X-Delete-Token` + post-commit Redis eviction | `204`, `401`, `403`, `404` |

Full contract: [docs/api.md](docs/api.md)

---

## Testing

Repository and lifecycle integration tests use the Compose PostgreSQL and Redis instances on `localhost` (`PurgeJobIntegrationTest` uses a 100-year retention override so it never touches your local dev rows):

```powershell
docker compose up -d postgres redis
mvn test
```

Run a single test class:

```powershell
mvn test "-Dtest=ConcurrencyIntegrationTest"
```

---

## Performance Testing

k6 scripts for warm cache, cold cache, write load, and 95/5 mixed ramp + spike workloads live in [`perf/`](perf/). See [docs/performance.md](docs/performance.md) for commands, Actuator metrics, and the results template.

---

## Deployment

Step-by-step instructions for single-VM Docker Compose + Caddy HTTPS deployment (plus optional managed RDS/ElastiCache migration) are in [docs/deployment.md](docs/deployment.md). CI runs `mvn -B verify` with Postgres 16 and Redis 7 service containers via [`.github/workflows/ci.yml`](.github/workflows/ci.yml).

---

## Project Structure

```text
.
├── .github/workflows/ci.yml
├── Dockerfile
├── docker-compose.yml
├── .env.example
├── perf/                       # k6 load-test scripts
├── docs/
│   ├── architecture.md
│   ├── diagrams.md             # Mermaid system, sequence & ER diagrams
│   ├── scalability.md          # 1M / 10M / 100M / 1B-redirect capacity math
│   ├── performance.md
│   ├── deployment.md
│   ├── database.md
│   ├── api.md
│   ├── interview-notes.md
│   ├── postman/
│   └── adr/                    # ADRs 001–009
└── src/
    ├── main/java/com/urlshortener/
    │   ├── api/                # Controllers, DTOs, mapper, error handler
    │   ├── service/            # UrlService, Base62Encoder, PurgeJob
    │   ├── domain/             # ShortUrl (Persistable), UrlClick, exceptions
    │   ├── persistence/        # Spring Data JPA repositories
    │   ├── cache/              # RedisRedirectCache (Lua tombstone-guarded)
    │   ├── security/           # TargetUrlValidator, RateLimiter, DeleteTokenService
    │   ├── analytics/          # ClickRecorder (LongAdder + scheduled flush)
    │   └── config/             # Properties, Async/Scheduling, Web, OpenAPI
    └── main/resources/
        └── db/migration/       # V1__create_url_tables.sql, V2__add_purge_indexes.sql
```

---

## Design Decisions (ADRs)

- [ADR 001: Flyway owns the schema](docs/adr/001-flyway-schema.md)
- [ADR 002: Base62 of database IDs](docs/adr/002-base62-database-ids.md)
- [ADR 003: Cache-aside Redis on redirect](docs/adr/003-cache-aside-redis.md)
- [ADR 004: Redis fixed-window rate limits](docs/adr/004-redis-rate-limit.md)
- [ADR 005: In-process LongAdder aggregation & scheduled click flush](docs/adr/005-async-clicks-and-aggregation.md)
- [ADR 006: Soft delete with partial unique index & purge](docs/adr/006-soft-delete.md)
- [ADR 007: HTTP 302 vs 301](docs/adr/007-http-302-vs-301.md)
- [ADR 008: Delete/cache race mitigation](docs/adr/008-delete-cache-race.md)
- [ADR 009: Single-VM Docker Compose deployment](docs/adr/009-single-vm-compose-deployment.md)

---

## Known Limitations & Future Work

- **In-memory click buffer & sampled click history:** Up to 5 seconds (`CLICK_FLUSH_INTERVAL`) of un-flushed clicks live in JVM memory; a hard `SIGKILL` loses that window, and multi-instance `/stats` is eventually consistent within 5s. `clickCount` is exact, while `recentClicks` is sampled (`CLICK_SAMPLES_PER_FLUSH=10` per link per 5s). *(Future: Redis counters or Kafka/ClickHouse stream.)*
- **Static blocklist only (no live threat feed):** Phishing/malware defense is limited to structural/SSRF checks and a static configurable domain blocklist without calling external reputation APIs. *(Future: asynchronous Google Safe Browsing / PhishTank lookup, not implemented.)*
- **Sequential codes are enumerable:** Base62 of `short_urls_id_seq` reveals approximate link volume. *(Future: 64-bit Feistel permutation before encoding.)*
- **Fixed-window rate limit boundary burst:** Up to 2x burst is possible across a minute boundary; acceptable for coarse abuse protection. *(Future: sliding window or edge WAF/API Gateway.)*
