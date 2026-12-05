package com.urlshortener.api.dto;

import java.time.Instant;
import java.util.List;

public record UrlStatsResponse(
        String code,
        String shortUrl,
        String originalUrl,
        Instant createdAt,
        Instant expiresAt,
        Instant lastAccessedAt,
        long clickCount,
        List<Instant> recentClicks
) {
}
