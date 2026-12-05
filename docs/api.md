# API

Base URL: `http://localhost:8080`

## POST `/api/urls/shorten`

Creates a mapping, or reuses an existing **active** one for the same normalized URL.

Request:

```json
{
  "url": "https://example.com/very/long/path",
  "customAlias": "docs",
  "expiresAt": "2027-01-01T00:00:00Z"
}
```

`customAlias` and `expiresAt` are optional.

| Status | When |
| --- | --- |
| 201 | New mapping. `Location: /api/urls/{code}`. `deleteToken` shown once. |
| 200 | Duplicate active URL reused. `reused: true`. `deleteToken` is null. |
| 400 | Invalid URL, alias, or expiration |
| 409 | Custom alias taken, or alias requested for a URL that already has a different code |
| 429 | Rate limited (default 30 create requests / IP / minute). `Retry-After` is set. |

201 example:

```json
{
  "code": "10",
  "shortUrl": "http://localhost:8080/10",
  "originalUrl": "https://example.com/very/long/path",
  "createdAt": "2026-11-26T10:00:00Z",
  "expiresAt": null,
  "deleteToken": "opaque-secret",
  "reused": false
}
```

Save `deleteToken`. It is not stored in plaintext and is not returned on GET.

## GET `/api/urls/{code}`

Metadata for a non-deleted mapping (expired rows still return 200 with `"expired": true`).

404 if unknown or soft-deleted.

## GET `/{code}`

Browser redirect. **302 Found** + `Location: <originalUrl>`. No JSON body.

| Status | When |
| --- | --- |
| 302 | Live mapping |
| 404 | Unknown or deleted |
| 410 | Expired |
| 429 | Rate limited (default 300 redirects / IP / minute) |

Clicks are recorded asynchronously after the status is decided.

## GET `/api/urls/{code}/stats`

Totals plus up to 100 recent **sampled** click timestamps (oldest first in `recentClicks`).

- `clickCount` is **exact** for all accepted redirects: it combines PostgreSQL's persisted total with any unflushed in-memory `ClickRecorder` delta on the serving instance (flushed every 5s by default).
- `recentClicks` is **sampled**: to prevent unbounded `url_clicks` growth and write amplification on viral links, `ClickRecorder` persists at most `CLICK_SAMPLES_PER_FLUSH` (default `10`) timestamps per link per flush interval (`5s`). Raise `CLICK_SAMPLES_PER_FLUSH` in `.env` if finer timestamp granularity is needed (trading higher DB insert/index volume).

404 if unknown or deleted. Expired mappings still return stats.

```json
{
  "code": "10",
  "shortUrl": "http://localhost:8080/10",
  "originalUrl": "https://example.com/very/long/path",
  "createdAt": "2026-11-26T10:00:00Z",
  "expiresAt": null,
  "lastAccessedAt": "2026-11-26T10:05:00Z",
  "clickCount": 2,
  "recentClicks": [
    "2026-11-26T10:04:00Z",
    "2026-11-26T10:05:00Z"
  ]
}
```

## DELETE `/api/urls/{code}`

Soft-deletes the mapping. Requires header `X-Delete-Token` (the value returned once on create). Redis key `url:{code}` is deleted **after the database commit** so a later redirect cannot serve a stale cache.

| Status | When |
| --- | --- |
| 204 | Deleted |
| 401 | Missing token |
| 403 | Wrong token |
| 404 | Unknown or already deleted |

## OpenAPI

- Swagger UI: `http://localhost:8080/swagger-ui.html`
- Spec: `http://localhost:8080/v3/api-docs`

## Errors

```json
{
  "timestamp": "2026-11-26T10:00:00Z",
  "status": 400,
  "error": "INVALID_URL",
  "message": "URL must use http or https",
  "path": "/api/urls/shorten"
}
```
