package com.urlshortener.api;

import com.urlshortener.api.dto.ShortenResponse;
import com.urlshortener.api.dto.UrlResponse;
import com.urlshortener.api.dto.UrlStatsResponse;
import com.urlshortener.domain.ShortUrl;
import com.urlshortener.service.ShortenResult;
import com.urlshortener.service.UrlStats;
import java.time.Instant;
import org.springframework.stereotype.Component;

@Component
public class UrlMapper {

    public ShortenResponse toShortenResponse(ShortenResult result) {
        ShortUrl url = result.url();
        return new ShortenResponse(
                url.getShortCode(),
                result.shortUrl(),
                url.getOriginalUrl(),
                url.getCreatedAt(),
                url.getExpiresAt(),
                result.deleteToken(),
                result.reused()
        );
    }

    public UrlResponse toUrlResponse(ShortUrl url, String publicUrl, Instant now) {
        return new UrlResponse(
                url.getShortCode(),
                publicUrl,
                url.getOriginalUrl(),
                url.getCreatedAt(),
                url.getExpiresAt(),
                url.getLastAccessedAt(),
                url.getClickCount(),
                url.isExpired(now)
        );
    }

    public UrlStatsResponse toStatsResponse(UrlStats stats, String publicUrl) {
        ShortUrl url = stats.url();
        return new UrlStatsResponse(
                url.getShortCode(),
                publicUrl,
                url.getOriginalUrl(),
                url.getCreatedAt(),
                url.getExpiresAt(),
                stats.lastAccessedAt(),
                stats.clickCount(),
                stats.recentClicks()
        );
    }
}
