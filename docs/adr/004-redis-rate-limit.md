# ADR 004: Redis fixed-window rate limits

## Decision

Count requests in Redis (`INCR` + `EXPIRE` in one Lua script) keyed by client IP and bucket (`shorten` vs `redirect`). Create is capped at 30/minute; redirect at 300/minute. HTTP 429 includes `Retry-After`.

## Why not in-memory Bucket4j

An in-process counter resets per instance. Horizontal scale would multiply the effective limit. Redis is already required for cache-aside.

## Why not Kafka / API gateway

A gateway is the right place at large scale. v1 has one Spring process plus Compose Redis. An interceptor is enough and stays in this codebase.

## Trade-offs

Fixed windows allow a burst at the boundary (30 at 00:00.999 and 30 at 00:01.000). Token buckets smooth that; they are more code. Abuse protection does not need that precision yet.

`X-Forwarded-For` is ignored unless `trust-forwarded-headers` is true. Clients can otherwise spoof the header and bypass the limit.

Redis errors **fail open** so a cache outage does not freeze the product. Health still reports Redis DOWN.
