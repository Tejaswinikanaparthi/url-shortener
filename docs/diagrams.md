# Architecture & Schema Diagrams

All diagrams use GitHub-compatible Mermaid syntax.

## 1. High-Level System Architecture

```mermaid
flowchart LR
    Client["Client / Browser"] -->|"HTTPS / HTTP"| Proxy["Reverse Proxy (Caddy in Prod)"]
    Proxy -->|"HTTP :8080"| App["Spring Boot App (Modular Monolith)"]
    App -->|"Cache-Aside + Rate Limit"| Redis[("Redis 7")]
    App -->|"Source of Truth + Flyway V1/V2"| Postgres[("PostgreSQL 16")]
    App -->|"/actuator/health,metrics"| Ops["Health & Micrometer Metrics"]
```

## 2. Internal Component Interaction

```mermaid
flowchart TD
    UC["UrlController (/api/urls)"] --> US["UrlService"]
    RC["RedirectController (/{code})"] --> US
    RLI["RateLimitInterceptor"] -->|"Lua fixed-window"| RL["RedisRateLimiter"]
    RL --> Redis[("Redis 7")]

    US --> TV["TargetUrlValidator (SSRF & Blocklist)"]
    US --> AV["CustomAliasValidator"]
    US --> DT["DeleteTokenService (SHA-256)"]
    US --> B62["Base62Encoder"]
    US --> Cache["RedisRedirectCache (Tombstone-guarded)"]
    Cache --> Redis
    US --> CR["ClickRecorder (In-Memory LongAdder Buffer)"]
    US --> SR["ShortUrlRepository"]
    US --> UCR["UrlClickRepository"]

    CR -->|"Scheduled batch flush"| SR
    CR -->|"Sampled history flush"| UCR
    PJ["PurgeJob (@Scheduled + Advisory Lock)"] -->|"Batch delete aged rows"| SR
    PJ -->|"Batch prune aged clicks"| UCR

    SR --> PG[("PostgreSQL 16")]
    UCR --> PG
```

## 3. Sequence Diagram — URL Creation (`POST /api/urls/shorten`)

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant RLI as RateLimitInterceptor
    participant UC as UrlController
    participant US as UrlService
    participant V as TargetUrlValidator
    participant DB as PostgreSQL

    C->>RLI: POST /api/urls/shorten {url, customAlias?, expiresAt?}
    RLI->>RLI: Check Redis rl:shorten:{ip} (30/min)
    alt Rate limit exceeded
        RLI-->>C: 429 Too Many Requests + Retry-After
    else Allowed
        RLI->>UC: Forward request
        UC->>US: shorten(command)
        US->>V: normalizeAndValidate(url)
        Note over V: Syntax, http/https, private/CGNAT/IPv6, blocklist, self-loop (no DNS/HTTP fetch)
        US->>DB: SELECT active row by original_url
        alt Active duplicate exists
            US-->>UC: ShortenResult.reused (deleteToken = null)
            UC-->>C: 200 OK
        else New mapping
            US->>DB: SELECT nextval('short_urls_id_seq')
            alt Custom alias provided
                US->>DB: Check existsByShortCode(alias)
            else Auto Base62 code
                US->>US: Base62 encode id (skip if alias collision)
            end
            US->>DB: INSERT INTO short_urls (Persistable isNew=true, no SELECT)
            Note over US,DB: On concurrent unique-constraint race, retry once in fresh transaction
            US-->>UC: ShortenResult.created (raw deleteToken shown once)
            UC-->>C: 201 Created + Location header
        end
    end
```

## 4. Sequence Diagram — Redirect (`GET /{code}`) & Async Click Path

```mermaid
sequenceDiagram
    autonumber
    participant B as Browser
    participant RLI as RateLimitInterceptor
    participant RC as RedirectController
    participant US as UrlService
    participant R as RedisRedirectCache
    participant DB as PostgreSQL
    participant CR as ClickRecorder

    B->>RLI: GET /{code}
    RLI->>RLI: Check Redis rl:redirect:{ip} (300/min)
    RLI->>RC: Forward request
    RC->>US: resolveForRedirect(code)
    US->>R: GET url:{code}

    alt Cache Hit (and not expired)
        R-->>US: CachedRedirect(id, originalUrl, expiresAt)
        US->>CR: record(id, now) [in-memory LongAdder increment]
        US-->>RC: originalUrl
        RC-->>B: 302 Found + Location
    else Cache Miss or Redis Outage
        R-->>US: Empty (fail-open on Redis error)
        US->>DB: SELECT by short_code (unique index)
        alt Missing or deleted_at != null
            DB-->>US: Empty / deleted
            US-->>B: 404 Not Found
        else Expired
            US-->>B: 410 Gone
        else Active
            DB-->>US: ShortUrl
            US->>R: Lua SET url:{code} PX ttl (only if url:del:{code} absent)
            US->>CR: record(id, now) [in-memory LongAdder increment]
            US-->>RC: originalUrl
            RC-->>B: 302 Found + Location
        end
    end

    loop Every flush-interval (default 5s)
        CR->>DB: UPDATE short_urls SET click_count = click_count + delta, last_accessed_at = max(...)
        CR->>DB: INSERT sampled UrlClick rows (up to maxSamplesPerFlush)
    end
```

## 5. Entity-Relationship Diagram (V1 + V2 Schema)

```mermaid
erDiagram
    SHORT_URLS {
        bigint id PK "DEFAULT nextval('short_urls_id_seq')"
        varchar_16 short_code UK "UNIQUE, Base62 or custom alias"
        text original_url "Partial UNIQUE WHERE deleted_at IS NULL"
        timestamptz created_at "NOT NULL DEFAULT now()"
        timestamptz expires_at "Partial index WHERE expires_at IS NOT NULL (V2)"
        timestamptz deleted_at "Partial index WHERE deleted_at IS NOT NULL (V2)"
        bigint click_count "NOT NULL DEFAULT 0, flushed in batches"
        timestamptz last_accessed_at "Updated during click flush"
        varchar_64 delete_token_hash "SHA-256 hex of 32-byte random token"
    }

    URL_CLICKS {
        bigserial id PK
        bigint short_url_id FK "ON DELETE CASCADE, index (short_url_id, clicked_at)"
        timestamptz clicked_at "Sampled history, indexed on (clicked_at) (V2)"
    }

    SHORT_URLS ||--o{ URL_CLICKS : "has sampled click events"
```
