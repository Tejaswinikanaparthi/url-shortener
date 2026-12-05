package com.urlshortener.persistence;

import com.urlshortener.domain.UrlClick;
import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UrlClickRepository extends JpaRepository<UrlClick, Long> {

    List<UrlClick> findByShortUrlIdOrderByClickedAtAsc(Long shortUrlId);

    List<UrlClick> findTop100ByShortUrlIdOrderByClickedAtDesc(Long shortUrlId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            DELETE FROM url_clicks
            WHERE id IN (
                SELECT id FROM url_clicks
                WHERE clicked_at < :cutoff
                LIMIT :batchSize
            )
            """, nativeQuery = true)
    int deleteOlderThanBatch(@Param("cutoff") Instant cutoff, @Param("batchSize") int batchSize);
}
