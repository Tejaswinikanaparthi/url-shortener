package com.urlshortener.service;

import com.urlshortener.domain.ShortUrl;
import java.time.Instant;
import java.util.List;

public record UrlStats(
        ShortUrl url,
        long clickCount,
        Instant lastAccessedAt,
        List<Instant> recentClicks
) {
    public UrlStats(ShortUrl url, List<Instant> recentClicks) {
        this(url, url.getClickCount(), url.getLastAccessedAt(), recentClicks);
    }
}
