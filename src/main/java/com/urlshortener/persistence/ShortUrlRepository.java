package com.urlshortener.persistence;

import com.urlshortener.domain.ShortUrl;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ShortUrlRepository extends JpaRepository<ShortUrl, Long> {

    /**
     * Allocates the next primary key. The service Base62-encodes this value
     * (or uses a custom alias) and then inserts a full row in one write.
     */
    @Query(value = "SELECT nextval('short_urls_id_seq')", nativeQuery = true)
    Long nextId();

    Optional<ShortUrl> findByShortCode(String shortCode);

    Optional<ShortUrl> findByOriginalUrlAndDeletedAtIsNull(String originalUrl);

    boolean existsByShortCode(String shortCode);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update ShortUrl s
            set s.clickCount = s.clickCount + :delta,
                s.lastAccessedAt = case
                    when s.lastAccessedAt is null or s.lastAccessedAt < :accessedAt then :accessedAt
                    else s.lastAccessedAt
                end
            where s.id = :id and s.deletedAt is null
            """)
    int addClicks(@Param("id") long id, @Param("delta") long delta, @Param("accessedAt") Instant accessedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            DELETE FROM short_urls
            WHERE id IN (
                SELECT id FROM short_urls
                WHERE (deleted_at IS NOT NULL AND deleted_at < :cutoff)
                   OR (expires_at IS NOT NULL AND expires_at < :cutoff)
                LIMIT :batchSize
            )
            """, nativeQuery = true)
    int deleteExpiredOrDeletedBatch(@Param("cutoff") Instant cutoff, @Param("batchSize") int batchSize);
}
