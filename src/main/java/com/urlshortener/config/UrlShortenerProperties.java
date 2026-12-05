package com.urlshortener.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Maps {@code url-shortener.*} from {@code application.yml} into a Java object.
 *
 * Nested records match nested YAML keys. Spring Boot converts kebab-case
 * ({@code min-custom-alias-length}) to camelCase ({@code minCustomAliasLength})
 * and {@code 1h} into {@link Duration}.
 */
@ConfigurationProperties(prefix = "url-shortener")
public record UrlShortenerProperties(
        String baseUrl,
        ShortCode shortCode,
        Cache cache,
        Validation validation,
        RateLimit rateLimit,
        Analytics analytics,
        Purge purge
) {
    public record ShortCode(
            String alphabet,
            int minCustomAliasLength,
            int maxCustomAliasLength
    ) {
    }

    public record Cache(
            Duration ttl,
            String keyPrefix,
            Duration deleteTombstoneTtl
    ) {
        public Cache {
            if (deleteTombstoneTtl == null) {
                deleteTombstoneTtl = Duration.ofSeconds(30);
            }
        }
    }

    public record Validation(
            int maxUrlLength,
            List<String> reservedAliases,
            List<String> blockedDomains,
            boolean blockSelfDomain
    ) {
        public Validation {
            reservedAliases = reservedAliases == null ? List.of() : List.copyOf(reservedAliases);
            blockedDomains = blockedDomains == null ? List.of() : List.copyOf(blockedDomains);
        }
    }

    /**
     * Fixed-window counters in Redis, shared by every app instance.
     * {@code trustForwardedHeaders} must stay false unless a reverse proxy
     * strips client {@code X-Forwarded-For} and sets its own.
     */
    public record RateLimit(
            int shortenPerMinute,
            int redirectPerMinute,
            Duration window,
            String keyPrefix,
            boolean trustForwardedHeaders
    ) {
    }

    public record Analytics(
            Duration flushInterval,
            int maxPendingEntries,
            int maxClickSamplesPerFlush
    ) {
        public Analytics {
            if (flushInterval == null) {
                flushInterval = Duration.ofSeconds(5);
            }
            if (maxPendingEntries <= 0) {
                maxPendingEntries = 50_000;
            }
            if (maxClickSamplesPerFlush <= 0) {
                maxClickSamplesPerFlush = 10;
            }
        }
    }

    public record Purge(
            boolean enabled,
            String cron,
            Duration retention,
            Duration clickRetention,
            int batchSize
    ) {
        public Purge {
            if (cron == null || cron.isBlank()) {
                cron = "0 0 3 * * *";
            }
            if (retention == null) {
                retention = Duration.ofDays(30);
            }
            if (clickRetention == null) {
                clickRetention = Duration.ofDays(90);
            }
            if (batchSize <= 0) {
                batchSize = 1000;
            }
        }
    }
}
