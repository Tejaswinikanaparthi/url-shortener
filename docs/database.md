# Database

PostgreSQL 16 is the source of truth. Redis is a cache-aside layer for redirects, not a second database.

Schema is applied by **Flyway** (`src/main/resources/db/migration`). Hibernate `ddl-auto` stays `none`.

## Migrations

- `V1__create_url_tables.sql` — creates `short_urls_id_seq`, `short_urls`, `url_clicks`, unique indexes, and `(short_url_id, clicked_at)`.
- `V2__add_purge_indexes.sql` — adds partial indexes on `short_urls(expires_at)` and `short_urls(deleted_at)` plus `url_clicks(clicked_at)` for the single-instance advisory-locked `PurgeJob`.

## Tables

### `short_urls`

| Column | Role |
| --- | --- |
| `id` | `BIGINT` from `short_urls_id_seq`. Encoded to Base62 for auto-generated codes. |
| `short_code` | Public path segment (`VARCHAR(16)`). Unique. |
| `original_url` | Destination (`TEXT` because real URLs exceed 255 characters). |
| `created_at` | Insert time (`TIMESTAMPTZ`). |
| `expires_at` | Null means never expires. Checked on read and purged after retention. |
| `deleted_at` | Soft delete. Null means live. |
| `click_count` | Denormalized total; updated in scheduled batches by `ClickRecorder`. |
| `last_accessed_at` | Last successful redirect timestamp (updated during batch flush). |
| `delete_token_hash` | SHA-256 hex of the one-time delete token. Never store the raw token. |

### `url_clicks`

Sampled append-only click history: `short_url_id` -> `short_urls(id)` `ON DELETE CASCADE`, `clicked_at`.

`ShortUrl` does **not** declare a `@OneToMany` of clicks so redirect never loads history.

## Every Index (V1 + V2): Purpose, Read Benefit, and Write Cost

| Migration | Table | Index Name & Definition | Why It Exists (Read Benefit) | Write / Storage Cost |
| --- | --- | --- | --- | --- |
| **V1** | `short_urls` | `short_urls_pkey` (`PRIMARY KEY (id)`) | Row identity, `addClicks` updates by `id`, and FK target for `url_clicks` | Standard B-tree insert maintenance per URL |
| **V1** | `short_urls` | `ux_short_urls_short_code` (`UNIQUE (short_code)`) | O(log n) point lookup on redirect cache misses and `/api/urls/{code}`; final uniqueness guarantee for Base62 and custom aliases | Unique B-tree check and write on every `short_urls` insert |
| **V1** | `short_urls` | `ux_short_urls_original_url_active` (`UNIQUE (original_url) WHERE deleted_at IS NULL`) | Enforces "one active mapping per URL" (`200` duplicate reuse) while allowing re-shortening after soft delete | Unique B-tree check/write on active inserts (~140 B/row because URLs are wider than codes); soft-deleted rows leave this index |
| **V1** | `url_clicks` | `url_clicks_pkey` (`PRIMARY KEY (id)`) | Row identity and `PurgeJob` batched deletes (`WHERE id IN (...)`) | Standard B-tree insert maintenance per sampled click |
| **V1** | `url_clicks` | `ix_url_clicks_short_url_id_clicked_at` (`(short_url_id, clicked_at)`) | Serves `GET /api/urls/{code}/stats` (`ORDER BY clicked_at DESC LIMIT 100`) via an index-only/backward range scan | One B-tree insert per sampled `url_clicks` row (mitigated by `CLICK_SAMPLES_PER_FLUSH=10`) |
| **V2** | `short_urls` | `ix_short_urls_expires_at` (`(expires_at) WHERE expires_at IS NOT NULL`) | Lets `PurgeJob` locate aged expired URLs in O(log n + k) without a full `short_urls` sequential scan | Partial index: zero write/storage cost for URLs with `expires_at IS NULL` |
| **V2** | `short_urls` | `ix_short_urls_deleted_at` (`(deleted_at) WHERE deleted_at IS NOT NULL`) | Lets `PurgeJob` locate aged soft-deleted URLs without scanning live rows | Partial index: zero write cost on `POST /api/urls/shorten`; entries appear only on `DELETE` and leave on purge |
| **V2** | `url_clicks` | `ix_url_clicks_clicked_at` (`(clicked_at)`) | Enables fast range-scan pruning (`WHERE clicked_at < :cutoff LIMIT :batchSize`) on `url_clicks` | Extra B-tree insert per sampled click (small because `url_clicks` writes are bounded per flush window) |

## Sequence, Zero-Select Inserts, and Multi-Instance Purge Lock

- **Zero-select inserts:** The service calls `nextval('short_urls_id_seq')`, encodes the value (or validates a custom alias), and inserts one row. `ShortUrl` implements `Persistable<Long>` (`isNew = true` on construction, `false` after `@PostPersist`/`@PostLoad`) so Spring Data JPA calls `EntityManager.persist()` instead of `merge()`, eliminating the extra pre-insert `SELECT`.
- **Single-instance purge:** `PurgeJob` acquires PostgreSQL session advisory lock `pg_try_advisory_lock(0x75726c5f70757267)` on a dedicated JDBC connection across all delete batches so multiple app instances cannot run overlapping purge loops.
