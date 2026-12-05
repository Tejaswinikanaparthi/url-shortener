package com.urlshortener;

import com.urlshortener.config.UrlShortenerProperties;
import java.time.Duration;
import java.util.List;

public final class TestFixtures {

    static final String ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private TestFixtures() {
    }

    public static UrlShortenerProperties properties() {
        return new UrlShortenerProperties(
                "http://localhost:8080",
                new UrlShortenerProperties.ShortCode(ALPHABET, 4, 16),
                new UrlShortenerProperties.Cache(Duration.ofHours(1), "url:", Duration.ofSeconds(30)),
                new UrlShortenerProperties.Validation(
                        2048,
                        List.of("api", "actuator", "swagger"),
                        List.of("bit.ly", "tinyurl.com", "evil.example"),
                        true
                ),
                new UrlShortenerProperties.RateLimit(30, 300, Duration.ofMinutes(1), "rl:", false),
                new UrlShortenerProperties.Analytics(Duration.ofSeconds(5), 50_000, 10),
                new UrlShortenerProperties.Purge(true, "0 0 3 * * *", Duration.ofDays(30), Duration.ofDays(90), 1000)
        );
    }
}
