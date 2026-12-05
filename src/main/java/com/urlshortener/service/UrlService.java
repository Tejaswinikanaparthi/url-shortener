package com.urlshortener.service;

import com.urlshortener.analytics.ClickRecorder;
import com.urlshortener.cache.CachedRedirect;
import com.urlshortener.cache.RedirectCache;
import com.urlshortener.config.UrlShortenerProperties;
import com.urlshortener.domain.AliasTakenException;
import com.urlshortener.domain.ForbiddenDeleteException;
import com.urlshortener.domain.InvalidExpirationException;
import com.urlshortener.domain.MissingDeleteTokenException;
import com.urlshortener.domain.ShortUrl;
import com.urlshortener.domain.ShortUrlNotFoundException;
import com.urlshortener.domain.UrlAlreadyShortenedException;
import com.urlshortener.domain.UrlClick;
import com.urlshortener.domain.UrlExpiredException;
import com.urlshortener.persistence.ShortUrlRepository;
import com.urlshortener.persistence.UrlClickRepository;
import com.urlshortener.security.CustomAliasValidator;
import com.urlshortener.security.DeleteTokenService;
import com.urlshortener.security.TargetUrlValidator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class UrlService {

    private static final Logger log = LoggerFactory.getLogger(UrlService.class);
    private static final int AUTO_CODE_ATTEMPTS = 8;

    private final UrlService self;
    private final ShortUrlRepository shortUrls;
    private final UrlClickRepository clicks;
    private final TargetUrlValidator urlValidator;
    private final CustomAliasValidator aliasValidator;
    private final DeleteTokenService deleteTokens;
    private final Base62Encoder base62;
    private final UrlShortenerProperties properties;
    private final Clock clock;
    private final RedirectCache redirectCache;
    private final ClickRecorder clickRecorder;
    private final MeterRegistry meterRegistry;
    private final Counter cacheHits;
    private final Counter cacheMisses;
    private final Timer redirectLatency;

    public UrlService(
            @Lazy UrlService self,
            ShortUrlRepository shortUrls,
            UrlClickRepository clicks,
            TargetUrlValidator urlValidator,
            CustomAliasValidator aliasValidator,
            DeleteTokenService deleteTokens,
            Base62Encoder base62,
            UrlShortenerProperties properties,
            Clock clock,
            RedirectCache redirectCache,
            ClickRecorder clickRecorder,
            MeterRegistry meterRegistry
    ) {
        this.self = self;
        this.shortUrls = shortUrls;
        this.clicks = clicks;
        this.urlValidator = urlValidator;
        this.aliasValidator = aliasValidator;
        this.deleteTokens = deleteTokens;
        this.base62 = base62;
        this.properties = properties;
        this.clock = clock;
        this.redirectCache = redirectCache;
        this.clickRecorder = clickRecorder;
        this.meterRegistry = meterRegistry;
        this.cacheHits = Counter.builder("url_shortener.cache.hits")
                .description("Redirect cache hits in Redis")
                .register(meterRegistry);
        this.cacheMisses = Counter.builder("url_shortener.cache.misses")
                .description("Redirect cache misses falling back to PostgreSQL")
                .register(meterRegistry);
        this.redirectLatency = Timer.builder("url_shortener.redirect.latency")
                .description("Time spent resolving redirect destination")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(meterRegistry);
    }

    /**
     * One retry outside the failed transaction: a unique-constraint race marks
     * that transaction rollback-only, so we must not continue inside it.
     */
    public ShortenResult shorten(ShortenCommand command) {
        try {
            return self.persistShorten(command);
        } catch (DataIntegrityViolationException first) {
            log.info("Unique constraint hit on shorten; retrying once");
            try {
                return self.persistShorten(command);
            } catch (DataIntegrityViolationException second) {
                throw mapIntegrityFailure(command, second);
            }
        }
    }

    @Transactional
    public ShortenResult persistShorten(ShortenCommand command) {
        String originalUrl = urlValidator.normalizeAndValidate(command.url());
        Instant now = clock.instant();
        Instant expiresAt = command.expiresAt();
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new InvalidExpirationException();
        }

        String alias = blankToNull(command.customAlias());
        if (alias != null) {
            alias = aliasValidator.validate(alias);
        }

        var existing = shortUrls.findByOriginalUrlAndDeletedAtIsNull(originalUrl);
        if (existing.isPresent()) {
            ShortUrl row = existing.get();
            if (row.isExpired(now)) {
                row.markDeleted(now);
                shortUrls.save(row);
                evictAfterCommit(row.getShortCode());
            } else if (alias != null && !alias.equals(row.getShortCode())) {
                throw new UrlAlreadyShortenedException(row.getShortCode());
            } else {
                log.debug("Reusing active short code {} for duplicate URL", row.getShortCode());
                return ShortenResult.reused(row, publicUrl(row.getShortCode()));
            }
        }

        if (alias != null) {
            if (shortUrls.existsByShortCode(alias)) {
                throw new AliasTakenException(alias);
            }
            return insert(shortUrls.nextId(), alias, originalUrl, expiresAt);
        }

        for (int attempt = 0; attempt < AUTO_CODE_ATTEMPTS; attempt++) {
            Long id = shortUrls.nextId();
            String code = base62.encode(id);
            if (shortUrls.existsByShortCode(code)) {
                log.debug("Base62 code {} already used as an alias; allocating another id", code);
                continue;
            }
            return insert(id, code, originalUrl, expiresAt);
        }
        throw new IllegalStateException("Could not allocate a unique short code");
    }

    @Transactional(readOnly = true)
    public ShortUrl getActive(String code) {
        return requireExisting(code);
    }

    @Transactional
    public void delete(String code, String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new MissingDeleteTokenException();
        }
        ShortUrl url = requireExisting(code);
        if (!deleteTokens.matches(rawToken, url.getDeleteTokenHash())) {
            throw new ForbiddenDeleteException();
        }
        url.markDeleted(clock.instant());
        shortUrls.save(url);
        evictAfterCommit(code);
        log.info("Soft-deleted short code {}", code);
    }

    @Transactional(readOnly = true)
    public UrlStats stats(String code) {
        ShortUrl url = requireExisting(code);
        List<UrlClick> newestFirst = clicks.findTop100ByShortUrlIdOrderByClickedAtDesc(url.getId());
        List<Instant> chronological = new ArrayList<>(newestFirst.size());
        for (int i = newestFirst.size() - 1; i >= 0; i--) {
            chronological.add(newestFirst.get(i).getClickedAt());
        }
        long totalClicks = url.getClickCount() + clickRecorder.pendingCount(url.getId());
        Instant lastAccessed = maxInstant(url.getLastAccessedAt(), clickRecorder.pendingLastAccessedAt(url.getId()));
        return new UrlStats(url, totalClicks, lastAccessed, Collections.unmodifiableList(chronological));
    }

    /**
     * Hot path: Redis then unique-index lookup. Click recording is an in-memory
     * LongAdder increment flushed asynchronously on a schedule; it never writes
     * to Postgres or Redis on the 302 critical path.
     */
    public String resolveForRedirect(String code) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            Instant now = clock.instant();

            var cached = redirectCache.get(code);
            if (cached.isPresent()) {
                CachedRedirect hit = cached.get();
                if (isExpired(hit.expiresAt(), now)) {
                    redirectCache.evict(code);
                    throw new UrlExpiredException(code);
                }
                cacheHits.increment();
                recordClickSafely(hit.id(), now);
                return hit.originalUrl();
            }

            cacheMisses.increment();
            ShortUrl url = shortUrls.findByShortCode(code)
                    .orElseThrow(() -> new ShortUrlNotFoundException(code));
            if (url.isDeleted()) {
                throw new ShortUrlNotFoundException(code);
            }
            if (url.isExpired(now)) {
                throw new UrlExpiredException(code);
            }

            Duration ttl = cacheTtl(url.getExpiresAt(), now);
            redirectCache.put(code, new CachedRedirect(url.getId(), url.getOriginalUrl(), url.getExpiresAt()), ttl);
            recordClickSafely(url.getId(), now);
            return url.getOriginalUrl();
        } finally {
            sample.stop(redirectLatency);
        }
    }

    private void recordClickSafely(long shortUrlId, Instant now) {
        try {
            clickRecorder.record(shortUrlId, now);
        } catch (RuntimeException ex) {
            log.warn("Async click dispatch failed for url id {}", shortUrlId, ex);
        }
    }

    private Duration cacheTtl(Instant expiresAt, Instant now) {
        Duration configured = properties.cache().ttl();
        if (expiresAt == null) {
            return configured;
        }
        Duration untilExpiry = Duration.between(now, expiresAt);
        if (untilExpiry.compareTo(configured) < 0) {
            return untilExpiry;
        }
        return configured;
    }

    private static boolean isExpired(Instant expiresAt, Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    private static Instant maxInstant(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.isAfter(b) ? a : b;
    }

    private ShortUrl requireExisting(String code) {
        ShortUrl url = shortUrls.findByShortCode(code)
                .orElseThrow(() -> new ShortUrlNotFoundException(code));
        if (url.isDeleted()) {
            throw new ShortUrlNotFoundException(code);
        }
        return url;
    }

    private void evictAfterCommit(String code) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    redirectCache.evict(code);
                }
            });
        } else {
            redirectCache.evict(code);
        }
    }

    private ShortenResult insert(Long id, String code, String originalUrl, Instant expiresAt) {
        String rawToken = deleteTokens.generateRawToken();
        ShortUrl saved = shortUrls.save(new ShortUrl(
                id,
                code,
                originalUrl,
                expiresAt,
                deleteTokens.hash(rawToken)
        ));
        log.info("Created short code {} for {}", code, originalUrl);
        return ShortenResult.created(saved, publicUrl(code), rawToken);
    }

    private String publicUrl(String code) {
        String base = properties.baseUrl();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/" + code;
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value;
    }

    private RuntimeException mapIntegrityFailure(ShortenCommand command, DataIntegrityViolationException ex) {
        String alias = blankToNull(command.customAlias());
        if (alias != null) {
            return new AliasTakenException(aliasValidator.validate(alias));
        }
        return new IllegalStateException("Could not persist short URL after retry", ex);
    }
}
