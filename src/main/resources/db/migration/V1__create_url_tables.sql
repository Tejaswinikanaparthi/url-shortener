-- Source of truth for mappings and click history.
-- Uniqueness is enforced here, not by "check then insert" in Java.

CREATE SEQUENCE short_urls_id_seq AS BIGINT INCREMENT BY 1 START WITH 1;

CREATE TABLE short_urls (
    id                  BIGINT PRIMARY KEY DEFAULT nextval('short_urls_id_seq'),
    short_code          VARCHAR(16)  NOT NULL,
    original_url        TEXT         NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at          TIMESTAMPTZ,
    deleted_at          TIMESTAMPTZ,
    click_count         BIGINT       NOT NULL DEFAULT 0,
    last_accessed_at    TIMESTAMPTZ,
    delete_token_hash   VARCHAR(64)  NOT NULL,
    CONSTRAINT short_urls_short_code_format
        CHECK (short_code ~ '^[0-9A-Za-z_-]+$'),
    CONSTRAINT short_urls_click_count_non_negative
        CHECK (click_count >= 0)
);

ALTER SEQUENCE short_urls_id_seq OWNED BY short_urls.id;

-- Redirect hot path: point lookup by public code. Also the uniqueness guarantee.
CREATE UNIQUE INDEX ux_short_urls_short_code ON short_urls (short_code);

-- Duplicate long-URL handling: one *active* mapping per destination.
-- Soft-deleted rows are excluded so the same URL can be shortened again later.
CREATE UNIQUE INDEX ux_short_urls_original_url_active
    ON short_urls (original_url)
    WHERE deleted_at IS NULL;

CREATE TABLE url_clicks (
    id            BIGSERIAL PRIMARY KEY,
    short_url_id  BIGINT      NOT NULL REFERENCES short_urls (id) ON DELETE CASCADE,
    clicked_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Stats: "history for this code, ordered by time".
CREATE INDEX ix_url_clicks_short_url_id_clicked_at
    ON url_clicks (short_url_id, clicked_at);
