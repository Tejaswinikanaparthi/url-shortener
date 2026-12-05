# ADR 006: Soft Delete with Partial Unique Index and Scheduled Purge

## Status

Accepted

## Context

Users can delete a short link via `DELETE /api/urls/{code}` with their `X-Delete-Token`. We need to decide between immediate `DELETE FROM short_urls` (hard delete) and setting a `deleted_at` timestamp (soft delete).

## Decision

Use **soft delete** (`deleted_at TIMESTAMPTZ`), paired with:
1. A partial unique index `UNIQUE (original_url) WHERE deleted_at IS NULL` so deleting a link allows the same destination URL to be shortened again later with a fresh code and delete token.
2. Global unique index `UNIQUE (short_code)` across all rows so a deleted `short_code` is **never reassigned** to a different destination URL.
3. A scheduled `PurgeJob` that permanently removes soft-deleted and expired rows older than a configurable retention period (`30d` default) in bounded batches.

## Why Not Immediate Hard Delete

- **Link safety / auditability:** Preventing immediate reuse of a deleted `short_code` stops an attacker from hijacking a recently deleted code to redirect existing bookmarks/emails to a malicious site.
- **Race safety:** Paired with the 30s Redis delete tombstone (ADR 008), soft-deleted rows remain identifiable in PostgreSQL during concurrent operations.
- **Storage control:** `PurgeJob` with V2 partial indexes (`WHERE deleted_at IS NOT NULL`, `WHERE expires_at IS NOT NULL`) prevents unbounded table growth after the retention window expires.

## Consequences

- Queries for active links (`getActive`, `resolveForRedirect`, `stats`, duplicate lookup) must consistently filter out `deleted_at IS NOT NULL`.
- Once `PurgeJob` removes a row after `30d`, its `short_code` could theoretically be reused only if a custom alias explicitly chooses it, while sequence-generated codes never repeat.
