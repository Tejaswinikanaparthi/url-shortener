# ADR 008: Delete/Cache Race Mitigation via Short-Lived Redis Tombstone

## Status

Accepted

## Context

In a cache-aside architecture, a subtle race exists between `GET /{code}` (cache miss) and `DELETE /api/urls/{code}`:

1. Request A (`GET /{code}`) misses Redis and reads an active row from PostgreSQL (`deleted_at IS NULL`).
2. Before Request A populates Redis, Request B (`DELETE /api/urls/{code}`) commits `deleted_at = now()` in PostgreSQL and runs `afterCommit` cache eviction (`DEL url:{code}`).
3. Request A resumes and executes `SET url:{code} ... EX 3600`.
4. Because `DEL` ran before `SET`, the deleted link would remain cached in Redis for up to `CACHE_TTL` (1 hour).

## Decision

Implement a **lightweight atomic tombstone** in `RedisRedirectCache`:
- On `evict(code)`, execute a Lua script that deletes `url:{code}` and sets `url:del:{code} = "1"` with a short TTL (`delete-tombstone-ttl`, default `30s`).
- On `put(code, value, ttl)`, execute a Lua script that checks `EXISTS url:del:{code}` and **refuses to write `url:{code}`** if the tombstone is present.

## Alternatives Considered

| Option | Pros | Cons |
| --- | --- | --- |
| **30s Redis Delete Tombstone + Lua `put` guard (Chosen)** | Eliminates the race for all normal request lifetimes (<30s) with 1 atomic Lua round-trip; zero DB overhead | Residual theoretical staleness if a JVM thread stalls for >30s (e.g., extreme GC pause) between DB read and Redis `put` |
| **Document 1h staleness with no mitigation** | Zero extra code | Leaves a 1-hour stale window easily triggered under concurrent delete + redirect load |
| **Distributed lock per `short_code` on read/delete** | Eliminates even >30s pauses | Adds lock contention and failure modes to the hot redirect path |
| **Negative caching with global short TTL (e.g., 5s)** | Simple | Destroys Redis cache efficiency, pushing 12x–720x more miss load to PostgreSQL |

## Honest Residual Limitation

If a thread reads PostgreSQL before delete commit and pauses for longer than `delete-tombstone-ttl` (30s) before executing `put()`, it can still cache the stale entry up to `CACHE_TTL`. Because deleted `short_code` values are never reassigned (ADR 006), the tombstone never blocks a valid new link.
