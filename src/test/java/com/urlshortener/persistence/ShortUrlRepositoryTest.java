package com.urlshortener.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.urlshortener.domain.ShortUrl;
import com.urlshortener.domain.UrlClick;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

/**
 * Runs against PostgreSQL from {@code docker compose up}.
 * Testcontainers is not used here: the Java Docker client on this machine
 * talks to Docker Desktop's CLI pipe, not the engine pipe Compose uses.
 */
@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ShortUrlRepositoryTest {

    private static final String TOKEN_HASH = "a".repeat(64);

    @Autowired
    private ShortUrlRepository shortUrls;

    @Autowired
    private UrlClickRepository clicks;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void nextIdAllocatesIncreasingValues() {
        Long first = shortUrls.nextId();
        Long second = shortUrls.nextId();

        assertThat(second).isGreaterThan(first);
    }

    @Test
    void saveAndFindByShortCode() {
        ShortUrl saved = persist("abc12", "https://example.com/a");

        assertThat(shortUrls.findByShortCode("abc12"))
                .isPresent()
                .get()
                .extracting(ShortUrl::getOriginalUrl)
                .isEqualTo("https://example.com/a");
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getClickCount()).isZero();
    }

    @Test
    void duplicateShortCodeIsRejectedByDatabase() {
        persist("samecode", "https://example.com/one");

        assertThatThrownBy(() -> persist("samecode", "https://example.com/two"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void duplicateActiveOriginalUrlIsRejected() {
        persist("code1", "https://example.com/dup");

        assertThatThrownBy(() -> persist("code2", "https://example.com/dup"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void sameOriginalUrlAllowedAfterSoftDelete() {
        ShortUrl first = persist("oldcode", "https://example.com/reuse");
        first.markDeleted(Instant.parse("2026-01-01T00:00:00Z"));
        shortUrls.saveAndFlush(first);

        ShortUrl second = persist("newcode", "https://example.com/reuse");

        assertThat(shortUrls.findByOriginalUrlAndDeletedAtIsNull("https://example.com/reuse"))
                .contains(second);
    }

    @Test
    void clickHistoryIsAppendOnlyPerUrl() {
        ShortUrl url = persist("clicks", "https://example.com/stats");
        Instant t1 = Instant.parse("2026-01-01T00:00:00Z");
        Instant t2 = Instant.parse("2026-01-01T00:00:01Z");

        clicks.saveAndFlush(new UrlClick(url, t1));
        clicks.saveAndFlush(new UrlClick(url, t2));

        assertThat(clicks.findByShortUrlIdOrderByClickedAtAsc(url.getId()))
                .extracting(UrlClick::getClickedAt)
                .containsExactly(t1, t2);
    }

    @Test
    void insertDoesNotIssueExtraSelect() {
        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        Long id = shortUrls.nextId();
        stats.clear();

        ShortUrl saved = shortUrls.saveAndFlush(new ShortUrl(
                id,
                "noselect1",
                "https://example.com/no-select",
                null,
                TOKEN_HASH
        ));

        assertThat(saved.isNew()).isFalse();
        assertThat(stats.getEntityInsertCount()).isEqualTo(1L);
        assertThat(stats.getEntityLoadCount()).isZero();
        assertThat(stats.getPrepareStatementCount()).isEqualTo(1L);
    }

    private ShortUrl persist(String code, String originalUrl) {
        ShortUrl entity = new ShortUrl(
                shortUrls.nextId(),
                code,
                originalUrl,
                null,
                TOKEN_HASH
        );
        return shortUrls.saveAndFlush(entity);
    }
}
