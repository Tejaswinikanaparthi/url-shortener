package com.urlshortener.api.dto;

import java.time.Instant;

public record UrlResponse(
        String code,
        String shortUrl,
        String originalUrl,
        Instant createdAt,
        Instant expiresAt,
        Instant lastAccessedAt,
        long clickCount,
        boolean expired
) {
}
