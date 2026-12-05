-- Support scheduled purge of expired/soft-deleted short URLs and old click history
-- without sequential scans.

-- Partial index: most URLs have expires_at IS NULL, so only expiring rows pay write/storage cost.
CREATE INDEX ix_short_urls_expires_at
    ON short_urls (expires_at)
    WHERE expires_at IS NOT NULL;

-- Partial index: active rows have deleted_at IS NULL and pay zero index overhead on insert.
CREATE INDEX ix_short_urls_deleted_at
    ON short_urls (deleted_at)
    WHERE deleted_at IS NOT NULL;

-- Range-delete index for pruning old url_clicks rows during retention cleanup.
CREATE INDEX ix_url_clicks_clicked_at
    ON url_clicks (clicked_at);
