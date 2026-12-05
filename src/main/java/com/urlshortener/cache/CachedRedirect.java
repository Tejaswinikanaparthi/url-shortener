package com.urlshortener.cache;

import java.time.Instant;

/**
 * What Redis stores for a live mapping. Includes {@code id} so a cache hit
 * can record a click without a second Postgres lookup for the row.
 */
public record CachedRedirect(long id, String originalUrl, Instant expiresAt) {
}
