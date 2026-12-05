package com.urlshortener.service;

import com.urlshortener.config.UrlShortenerProperties;
import com.urlshortener.persistence.ShortUrlRepository;
import com.urlshortener.persistence.UrlClickRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes soft-deleted or expired {@code short_urls} rows (cascading to
 * {@code url_clicks}) and prunes aged click history in bounded batches.
 * Guarded by a PostgreSQL session advisory lock so only one instance runs at a time.
 */
@Service
public class PurgeJob {

    public static final long PURGE_LOCK_KEY = 0x75726c5f70757267L; // "url_purg"

    private static final Logger log = LoggerFactory.getLogger(PurgeJob.class);

    private final ShortUrlRepository shortUrls;
    private final UrlClickRepository clicks;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactionTemplate;
    private final UrlShortenerProperties properties;
    private final Clock clock;
    private final Counter purgedUrlsCounter;
    private final Counter purgedClicksCounter;

    public PurgeJob(
            ShortUrlRepository shortUrls,
            UrlClickRepository clicks,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            UrlShortenerProperties properties,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        this.shortUrls = shortUrls;
        this.clicks = clicks;
        this.jdbc = jdbc;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.properties = properties;
        this.clock = clock;
        this.purgedUrlsCounter = Counter.builder("url_shortener.purge.urls")
                .description("Soft-deleted or expired URLs removed by purge job")
                .register(meterRegistry);
        this.purgedClicksCounter = Counter.builder("url_shortener.purge.clicks")
                .description("Old url_clicks rows pruned by purge job")
                .register(meterRegistry);
    }

    @Scheduled(cron = "${url-shortener.purge.cron:0 0 3 * * *}")
    public void runScheduled() {
        if (!properties.purge().enabled()) {
            return;
        }
        purgeNow();
    }

    public PurgeResult purgeNow() {
        return jdbc.execute((Connection conn) -> {
            if (!tryAcquireLock(conn)) {
                log.debug("Skipping purge; another instance holds PostgreSQL advisory lock {}", PURGE_LOCK_KEY);
                return new PurgeResult(0L, 0L, false);
            }
            try {
                Instant now = clock.instant();
                Instant urlCutoff = now.minus(properties.purge().retention());
                Instant clickCutoff = now.minus(properties.purge().clickRetention());
                int batchSize = properties.purge().batchSize();

                long deletedUrls = deleteInBatches(() ->
                        shortUrls.deleteExpiredOrDeletedBatch(urlCutoff, batchSize), batchSize);
                long deletedClicks = deleteInBatches(() ->
                        clicks.deleteOlderThanBatch(clickCutoff, batchSize), batchSize);

                if (deletedUrls > 0) {
                    purgedUrlsCounter.increment(deletedUrls);
                }
                if (deletedClicks > 0) {
                    purgedClicksCounter.increment(deletedClicks);
                }
                if (deletedUrls > 0 || deletedClicks > 0) {
                    log.info("Purge completed: removed {} short_urls and {} url_clicks", deletedUrls, deletedClicks);
                }
                return new PurgeResult(deletedUrls, deletedClicks, true);
            } finally {
                releaseLock(conn);
            }
        });
    }

    private static boolean tryAcquireLock(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
            ps.setLong(1, PURGE_LOCK_KEY);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    private static void releaseLock(Connection conn) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT pg_advisory_unlock(?)")) {
            ps.setLong(1, PURGE_LOCK_KEY);
            ps.execute();
        } catch (SQLException ex) {
            log.warn("Failed to release PostgreSQL advisory lock {}", PURGE_LOCK_KEY, ex);
        }
    }

    private long deleteInBatches(BatchDeleteAction action, int batchSize) {
        long total = 0;
        while (true) {
            Integer deleted = transactionTemplate.execute(status -> action.deleteBatch());
            int count = deleted == null ? 0 : deleted;
            total += count;
            if (count < batchSize) {
                return total;
            }
        }
    }

    @FunctionalInterface
    private interface BatchDeleteAction {
        int deleteBatch();
    }

    public record PurgeResult(long deletedUrls, long deletedClicks, boolean lockAcquired) {
    }
}
