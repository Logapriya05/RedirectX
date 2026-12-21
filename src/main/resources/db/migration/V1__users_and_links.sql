-- Users and owner-scoped links. PostgreSQL is the source of truth for every link.
CREATE TABLE users (
    id            BIGSERIAL PRIMARY KEY,
    email         VARCHAR(254) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    status        VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);
-- Case-insensitive uniqueness: Alice@x.com and alice@x.com are the same account
CREATE UNIQUE INDEX uq_users_email_lower ON users (lower(email));

CREATE TABLE links (
    id              BIGSERIAL PRIMARY KEY,
    owner_id        BIGINT        NOT NULL REFERENCES users (id),
    short_code      VARCHAR(32)   NOT NULL,
    destination_url VARCHAR(2048) NOT NULL,
    custom_alias    BOOLEAN       NOT NULL DEFAULT FALSE,
    status          VARCHAR(20)   NOT NULL,
    expires_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    -- Optimistic-lock version; also used as the cache entry version (see LinkCache)
    version         BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ck_links_status CHECK (status IN ('ACTIVE', 'DISABLED', 'DELETED'))
);
-- The single guarantee against duplicate codes, for generated codes AND custom aliases.
-- Deleted links keep their row (soft delete), so a code is never reissued to someone else.
ALTER TABLE links ADD CONSTRAINT uq_links_short_code UNIQUE (short_code);
CREATE INDEX ix_links_owner_created ON links (owner_id, created_at DESC);
