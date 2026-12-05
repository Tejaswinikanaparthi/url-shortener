package com.urlshortener;

import static org.assertj.core.api.Assertions.assertThat;

import com.urlshortener.domain.ShortUrl;
import com.urlshortener.domain.UrlClick;
import com.urlshortener.persistence.ShortUrlRepository;
import com.urlshortener.persistence.UrlClickRepository;
import com.urlshortener.service.PurgeJob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/**
 * Uses a 100-year retention override ({@code 36500d}) and synthetic rows dated
 * 36,600 days ago so running tests against a shared local dev database never
 * deletes real development URLs or clicks.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "url-shortener.purge.retention=36500d",
        "url-shortener.purge.click-retention=36500d"
})
class PurgeJobIntegrationTest {

    private static final String TOKEN_HASH = "b".repeat(64);

    @Autowired
    private ShortUrlRepository shortUrls;

    @Autowired
    private UrlClickRepository clicks;

    @Autowired
    private PurgeJob purgeJob;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void purgesAgedDeletedAndExpiredUrlsAndPrunesOldClicks() {
        Instant now = Instant.now();
        String suffix = UUID.randomUUID().toString().substring(0, 6);

        ShortUrl oldDeleted = new ShortUrl(
                shortUrls.nextId(),
                "od" + suffix,
                "https://example.com/old-deleted-" + suffix,
                null,
                TOKEN_HASH
        );
        oldDeleted.markDeleted(now.minus(36_600, ChronoUnit.DAYS));
        shortUrls.saveAndFlush(oldDeleted);

        ShortUrl recentDeleted = new ShortUrl(
                shortUrls.nextId(),
                "rd" + suffix,
                "https://example.com/recent-deleted-" + suffix,
                null,
                TOKEN_HASH
        );
        recentDeleted.markDeleted(now.minus(2, ChronoUnit.DAYS));
        shortUrls.saveAndFlush(recentDeleted);

        ShortUrl oldExpired = new ShortUrl(
                shortUrls.nextId(),
                "oe" + suffix,
                "https://example.com/old-expired-" + suffix,
                now.minus(36_600, ChronoUnit.DAYS),
                TOKEN_HASH
        );
        shortUrls.saveAndFlush(oldExpired);

        ShortUrl activeWithClicks = new ShortUrl(
                shortUrls.nextId(),
                "ac" + suffix,
                "https://example.com/active-clicks-" + suffix,
                null,
                TOKEN_HASH
        );
        shortUrls.saveAndFlush(activeWithClicks);

        UrlClick oldClick = clicks.saveAndFlush(
                new UrlClick(activeWithClicks, now.minus(36_600, ChronoUnit.DAYS))
        );
        UrlClick recentClick = clicks.saveAndFlush(
                new UrlClick(activeWithClicks, now.minus(1, ChronoUnit.DAYS))
        );

        try {
            PurgeJob.PurgeResult result = purgeJob.purgeNow();

            assertThat(result.lockAcquired()).isTrue();
            assertThat(result.deletedUrls()).isGreaterThanOrEqualTo(2);
            assertThat(result.deletedClicks()).isGreaterThanOrEqualTo(1);
            assertThat(shortUrls.findById(oldDeleted.getId())).isEmpty();
            assertThat(shortUrls.findById(oldExpired.getId())).isEmpty();
            assertThat(shortUrls.findById(recentDeleted.getId())).isPresent();
            assertThat(shortUrls.findById(activeWithClicks.getId())).isPresent();
            assertThat(clicks.findById(oldClick.getId())).isEmpty();
            assertThat(clicks.findById(recentClick.getId())).isPresent();
        } finally {
            shortUrls.deleteById(recentDeleted.getId());
            shortUrls.deleteById(activeWithClicks.getId());
        }
    }

    @Test
    void skipsRunWhenAnotherConnectionHoldsAdvisoryLock() {
        Instant now = Instant.now();
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        ShortUrl purgeCandidate = new ShortUrl(
                shortUrls.nextId(),
                "lk" + suffix,
                "https://example.com/lock-test-" + suffix,
                now.minus(36_600, ChronoUnit.DAYS),
                TOKEN_HASH
        );
        shortUrls.saveAndFlush(purgeCandidate);

        try {
            PurgeJob.PurgeResult skipped = jdbc.execute((Connection conn) -> {
                try (PreparedStatement lockPs = conn.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
                    lockPs.setLong(1, PurgeJob.PURGE_LOCK_KEY);
                    try (ResultSet rs = lockPs.executeQuery()) {
                        assertThat(rs.next() && rs.getBoolean(1)).isTrue();
                    }
                }
                try {
                    return purgeJob.purgeNow();
                } finally {
                    try (PreparedStatement unlockPs = conn.prepareStatement("SELECT pg_advisory_unlock(?)")) {
                        unlockPs.setLong(1, PurgeJob.PURGE_LOCK_KEY);
                        unlockPs.execute();
                    }
                }
            });

            assertThat(skipped).isNotNull();
            assertThat(skipped.lockAcquired()).isFalse();
            assertThat(skipped.deletedUrls()).isZero();
            assertThat(shortUrls.findById(purgeCandidate.getId())).isPresent();

            PurgeJob.PurgeResult ran = purgeJob.purgeNow();
            assertThat(ran.lockAcquired()).isTrue();
            assertThat(shortUrls.findById(purgeCandidate.getId())).isEmpty();
        } finally {
            shortUrls.findById(purgeCandidate.getId()).ifPresent(shortUrls::delete);
        }
    }
}
