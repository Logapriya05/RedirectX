-- Roles: USER (default) or ADMIN. Admins are promoted manually (see README), never via the API.
ALTER TABLE users ADD COLUMN role VARCHAR(20) NOT NULL DEFAULT 'USER';
ALTER TABLE users ADD CONSTRAINT ck_users_role CHECK (role IN ('USER', 'ADMIN'));

CREATE TABLE abuse_reports (
    id            BIGSERIAL PRIMARY KEY,
    link_id       BIGINT       NOT NULL REFERENCES links (id),
    reporter_id   BIGINT       REFERENCES users (id),   -- null for anonymous reports
    reason        VARCHAR(20)  NOT NULL,
    details       VARCHAR(1000),
    status        VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
    resolution    VARCHAR(20),
    resolved_by   BIGINT       REFERENCES users (id),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    resolved_at   TIMESTAMPTZ,
    CONSTRAINT ck_abuse_reason CHECK (reason IN ('PHISHING', 'MALWARE', 'SPAM', 'ILLEGAL', 'OTHER')),
    CONSTRAINT ck_abuse_status CHECK (status IN ('OPEN', 'RESOLVED')),
    CONSTRAINT ck_abuse_resolution CHECK (resolution IS NULL OR resolution IN ('LINK_DISABLED', 'DISMISSED'))
);
CREATE INDEX ix_abuse_reports_open ON abuse_reports (created_at) WHERE status = 'OPEN';
CREATE INDEX ix_abuse_reports_link ON abuse_reports (link_id);

-- Append-only record of who changed what. metadata is free-form JSON text.
CREATE TABLE audit_events (
    id         BIGSERIAL PRIMARY KEY,
    actor_id   BIGINT       REFERENCES users (id),
    action     VARCHAR(50)  NOT NULL,
    link_id    BIGINT       REFERENCES links (id),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    metadata   TEXT
);
CREATE INDEX ix_audit_link ON audit_events (link_id, created_at);

-- Supports the raw-click retention job
CREATE INDEX ix_click_events_occurred ON click_events (occurred_at);
