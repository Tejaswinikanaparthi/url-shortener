# Scalability & Capacity Planning

This document evaluates how the current architecture scales to **1M**, **10M**, and **100M** stored URLs and **1 billion redirects/month**, with explicit arithmetic and clear separation between what is **implemented now** and what belongs to **future scale stages**.

---

## 1. Traffic & QPS Arithmetic (1 Billion Redirects / Month)

Assume **1,000,000,000 redirects per 30-day month** and a typical **95% read / 5% write** (or 20:1) URL shortener ratio (note: many public shorteners see 100:1, so we estimate both):

- **Seconds per 30-day month:** `30 * 24 * 3600 = 2,592,000 seconds`
- **Average redirect QPS:** `1,000,000,000 / 2,592,000 ≈ 385.8 req/s` (~386 QPS)
- **Peak redirect QPS (5x diurnal + regional peak factor):** `386 * 5 ≈ 1,930 req/s`
- **Flash-crowd spike QPS (10x burst):** `386 * 10 ≈ 3,860 req/s`
- **Write (shorten) QPS:**
  - At 100:1 read:write: ~3.9 avg, ~19 peak QPS (~10M new URLs/month)
  - At 20:1 read:write: ~19.3 avg, ~96 peak QPS (~50M new URLs/month)

With a **90–95% Redis cache hit ratio** at 1,930 peak redirect QPS:
- **Redis read QPS:** ~1,930 req/s (easily handled by a single Redis 7 node, which saturates around 50k–100k simple ops/s).
- **PostgreSQL read QPS (5–10% cache misses):** ~97–193 req/s (primary-key/unique-index point lookups).
- **PostgreSQL write QPS (with 5s `LongAdder` batch flush):** bounded by the number of *distinct active links clicked per 5s window*, not raw click volume — a viral link getting 1,000 req/s causes **1 `UPDATE` every 5 seconds** instead of 1,000 `UPDATE`s/s.

---

## 2. Storage, Index & Cache Memory Estimates

### Row Size in `short_urls`
| Field / Overhead | Estimated Bytes |
| --- | --- |
| PostgreSQL HeapTupleHeader + line pointer | ~28 B |
| `id` (`BIGINT`) + `click_count` (`BIGINT`) | 16 B |
| `created_at`, `expires_at`, `deleted_at`, `last_accessed_at` (4x `TIMESTAMPTZ` + null bitmap) | ~32 B |
| `short_code` (avg 6–10 chars + varlena header) | ~10 B |
| `original_url` (avg 90–120 chars + varlena header) | ~110 B |
| `delete_token_hash` (64-char SHA-256 hex + varlena) | ~65 B |
| Alignment & page fill-factor overhead (~15%) | ~39 B |
| **Total table row footprint** | **~300 B / URL** |

### Index Footprint per `short_urls` Row
| Index | Estimated Bytes / Row |
| --- | --- |
| `PRIMARY KEY (id)` (B-tree) | ~32 B |
| `ux_short_urls_short_code` (B-tree) | ~40 B |
| `ux_short_urls_original_url_active` (B-tree on ~110B URL) | ~140 B |
| V2 partial `expires_at` + `deleted_at` (only non-null rows) | ~10 B amortized |
| **Total indexes** | **~222 B / URL** |
| **Combined DB size per URL (`short_urls` + indexes)** | **~522 B (~550 B with bloat)** |

*(Plus `url_clicks`: ~48 B/row + ~64 B indexes ≈ ~112 B/row. Sampling at max 10 samples/link/5s + 90-day `PurgeJob` keeps `url_clicks` bounded instead of growing linearly with 1B clicks/month, which would otherwise add `~112 GB/month` unchecked!)*

### Redis Cache Working-Set Memory
Each `url:{code}` entry stores `{"id":12345,"originalUrl":"https://...","expiresAt":null}` (~130 B) + key (~12 B) + Redis `redisObject`/dict/jemalloc overhead (~108 B) ≈ **~250 B / cached key**.

### Capacity Summary Table

| Scale Tier | `short_urls` Table + Indexes (~550 B/row) | Redis Cache (20% hot working set @ ~250 B/key) | First Bottleneck |
| --- | --- | --- | --- |
| **1M URLs** | ~550 MB | 200K keys ≈ **~50 MB** | Single VM CPU / HikariCP pool if cache is cold |
| **10M URLs** | ~5.5 GB | 2M keys ≈ **~500 MB** | `ux_short_urls_original_url_active` index fits in RAM (8–16 GB DB), watch vacuum & WAL on writes |
| **100M URLs** | ~55 GB | 20M keys ≈ **~5 GB** | Single Postgres buffer pool / write IOPS & B-tree index cache residency (`original_url` partial unique index alone is ~14 GB) |

---

## 3. Scaling Mechanisms & Bottleneck Playbook

### Horizontal Scaling & Connection Pool Math
Because the app stores no session state in memory (except transient click deltas flushed every 5s), multiple instances can sit behind an L7 load balancer (Nginx, ALB, Envoy).

**Connection pool math:**
$$\text{Total DB connections} = (\text{App instances} \times \text{HikariCP max-pool-size}) + \text{Admin/Migration reserve} < \text{Postgres max\_connections}$$
- Default Postgres `max_connections` is `100`.
- With `DB_POOL_SIZE = 10` per instance, **up to 8 app instances** (`8 × 10 = 80 < 100`) run safely without exhausting Postgres connections.
- Beyond ~10–15 app instances, add **PgBouncer** (transaction pooling) in front of PostgreSQL so hundreds of app threads share ~20–40 active backend Postgres connections.

### Hot URLs & Traffic Spikes
- **Problem:** One viral link receives 10,000+ req/s.
  - DB write contention is already mitigated by in-memory `LongAdder` aggregation (1 DB `UPDATE` per 5s).
  - Remaining bottleneck at >50k req/s on one key: single Redis shard network/CPU saturation on `GET url:{code}`.
- **Future mitigation:** Tiny bounded **L1 in-process cache** (e.g., Caffeine 10,000 keys, 10–30s TTL) or CDN edge caching with short `Cache-Control: max-age=30` on `302` responses. (Trade-off: delays delete visibility up to L1 TTL.)

### Read Replicas & Partitioning (100M+ URLs)
- **Read replicas:** Route `GET /api/urls/{code}/stats` and cache-miss lookups (with slight replication-lag tolerance) to Postgres read replicas; keep `POST /api/urls/shorten` and `DELETE` on the primary.
- **Partitioning:** At 100M+ URLs, hash-partition `short_urls` by `short_code` (or range-partition `url_clicks` monthly by `clicked_at` so pruning old clicks becomes an instant `DROP TABLE partition` instead of `DELETE` + `VACUUM`). Note: `UNIQUE (original_url) WHERE deleted_at IS NULL` cannot span hash partitions keyed by `short_code` unless duplicate-URL enforcement moves to a separate lookup table or is relaxed at massive scale.

### Distributed ID Generation
- Current `short_urls_id_seq` is a single round-trip per insert (`~0.2ms` in LAN).
- At multi-region or >10k writes/s: allocate sequence ranges (`INCREMENT BY 1000` Hi-Lo in memory) or use **Snowflake / ULID-like 64-bit IDs** (timestamp + datacenter/worker ID + sequence) per region so nodes generate unique Base62 codes with zero DB coordination.

### Rate Limiting at Gateway
- Current `RedisRateLimiter` runs inside Spring MVC (`RateLimitInterceptor`), meaning abusive traffic still consumes JVM Tomcat threads.
- At high scale, enforce coarse IP/WAF rate limits at the **edge / API gateway** (Cloudflare, AWS API Gateway, Envoy) and keep application-level limits for per-tenant or semantic quotas.

---

## 4. Implemented Now vs Future Roadmap

| Feature | Status | Notes |
| --- | --- | --- |
| Stateless Spring Boot + Redis cache-aside | **Implemented** | Ready for multi-instance behind LB (`TRUST_FORWARDED_HEADERS=true`) |
| `LongAdder` click aggregation + sampled `url_clicks` | **Implemented** | Eliminates per-click DB write amplification |
| V2 partial indexes + scheduled `PurgeJob` | **Implemented** | Keeps `short_urls` and `url_clicks` bounded |
| Configurable HikariCP pool (`DB_POOL_SIZE`) | **Implemented** | Sized via `instances × pool < max_connections` |
| Redis Sentinel / Cluster HA | **Future** | Swap `spring.data.redis.host` for cluster/sentinel config |
| PostgreSQL Read Replicas & PgBouncer | **Future** | Needed above ~8–10 instances or heavy cold-read load |
| Partitioned `url_clicks` / Hash-sharded `short_urls` | **Future** | Needed at 100M+ rows |
| L1 Caffeine hot-key cache / Edge CDN | **Future** | Needed if a single key exceeds ~30k–50k req/s on Redis |
| Kafka + ClickHouse click pipeline | **Future** | Needed if full unsampled clickstream durability is required |
