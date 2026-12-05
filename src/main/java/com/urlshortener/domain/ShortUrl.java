package com.urlshortener.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.Objects;
import org.springframework.data.domain.Persistable;

/**
 * One public short code and the long URL it maps to.
 *
 * {@code id} is assigned from {@code short_urls_id_seq} in the service layer
 * (so we can Base62-encode it before insert). Hibernate does not generate it.
 * Implements {@link Persistable} so Spring Data {@code save()} calls
 * {@code persist()} directly instead of issuing a {@code SELECT} via {@code merge()}.
 */
@Entity
@Table(name = "short_urls")
public class ShortUrl implements Persistable<Long> {

    @Id
    private Long id;

    @Transient
    private boolean isNew = false;

    @Column(name = "short_code", nullable = false, unique = true, length = 16)
    private String shortCode;

    @Column(name = "original_url", nullable = false, columnDefinition = "TEXT")
    private String originalUrl;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "click_count", nullable = false)
    private Long clickCount;

    @Column(name = "last_accessed_at")
    private Instant lastAccessedAt;

    @Column(name = "delete_token_hash", nullable = false, length = 64)
    private String deleteTokenHash;

    protected ShortUrl() {
        // JPA
    }

    public ShortUrl(
            Long id,
            String shortCode,
            String originalUrl,
            Instant expiresAt,
            String deleteTokenHash
    ) {
        this.id = id;
        this.shortCode = shortCode;
        this.originalUrl = originalUrl;
        this.expiresAt = expiresAt;
        this.deleteTokenHash = deleteTokenHash;
        this.clickCount = 0L;
        this.isNew = true;
    }

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
        if (clickCount == null) {
            clickCount = 0L;
        }
    }

    @PostPersist
    @PostLoad
    void markNotNew() {
        this.isNew = false;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public boolean isExpired(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    public boolean isRedirectable(Instant now) {
        return !isDeleted() && !isExpired(now);
    }

    public void markDeleted(Instant when) {
        this.deletedAt = when;
    }

    public void recordAccess(Instant when) {
        this.lastAccessedAt = when;
        this.clickCount = this.clickCount + 1;
    }

    public Long getId() {
        return id;
    }

    public String getShortCode() {
        return shortCode;
    }

    public String getOriginalUrl() {
        return originalUrl;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public Long getClickCount() {
        return clickCount;
    }

    public Instant getLastAccessedAt() {
        return lastAccessedAt;
    }

    public String getDeleteTokenHash() {
        return deleteTokenHash;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ShortUrl other)) {
            return false;
        }
        return id != null && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }
}
