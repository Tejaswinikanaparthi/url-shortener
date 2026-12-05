package com.urlshortener.api.dto;

import java.time.Instant;

public record ShortenResponse(
        String code,
        String shortUrl,
        String originalUrl,
        Instant createdAt,
        Instant expiresAt,
        String deleteToken,
        boolean reused
) {
}
