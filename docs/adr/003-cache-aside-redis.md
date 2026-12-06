# ADR 003: Cache-Aside Redis on Redirect

## Status

Accepted (Updated with Tombstone Guard)

## Context

`GET /{code}` is the hot path. Redirect traffic heavily outweighs creation traffic, and PostgreSQL should not serve repeated point lookups for popular links.

## Decision

`GET /{code}` checks Redis key `url:{code}` first. On a cache miss, it queries PostgreSQL via the unique index on `short_code`, validates `!deleted && !expired`, and populates Redis with `TTL = min(configured CACHE_TTL, time until expires_at)`.

Redis errors (timeouts or outages) are logged as warnings and fall through to PostgreSQL so a cache outage never breaks redirects.

## Why Cache-Aside

- **Write-through** would add Redis latency to `POST /api/urls/shorten` for links that may never be clicked.
- **Write-behind** would make Redis the source of truth and risk losing URL mappings on eviction or restart.
- **Cache-aside** keeps PostgreSQL authoritative and limits Redis to a rebuildable read optimization.

## Invalidation & Race Mitigation

Soft-delete sets `deleted_at` in PostgreSQL and registers a `TransactionSynchronization.afterCommit()` callback to evict `url:{code}`. To prevent an in-flight cache-miss reader from repopulating `url:{code}` after eviction, `evict()` atomically deletes `url:{code}` and writes a short-lived delete tombstone (`url:del:{code}`, 30s default), which `put()` checks inside a Redis Lua script (see [ADR 008](008-delete-cache-race.md)).
