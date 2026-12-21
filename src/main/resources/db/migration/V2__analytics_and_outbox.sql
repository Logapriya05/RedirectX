-- Transactional outbox: rows are written by the app, published by OutboxPublisher.
CREATE TABLE outbox_events (
    id              BIGSERIAL PRIMARY KEY,
    event_id        UUID         NOT NULL UNIQUE,
    aggregate_type  VARCHAR(50)  NOT NULL,
    aggregate_id    VARCHAR(64)  NOT NULL,
    event_type      VARCHAR(100) NOT NULL,
    payload         TEXT         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at    TIMESTAMPTZ,
    attempts        INT          NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_error      VARCHAR(500)
);
-- Partial index: the publisher only ever scans unpublished rows
CREATE INDEX ix_outbox_pending ON outbox_events (next_attempt_at, id) WHERE published_at IS NULL;

-- Raw click events written by the consumer. UNIQUE(event_id) is the dedup record:
-- a redelivered event hits the constraint and its aggregates are not applied twice.
CREATE TABLE click_events (
    id                BIGSERIAL PRIMARY KEY,
    event_id          UUID        NOT NULL UNIQUE,
    link_id           BIGINT      NOT NULL REFERENCES links (id),
    occurred_at       TIMESTAMPTZ NOT NULL,
    referrer_domain   VARCHAR(255),
    device_category   VARCHAR(20) NOT NULL,
    visitor_key       VARCHAR(64) NOT NULL,
    processed_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_click_events_link_time ON click_events (link_id, occurred_at);

CREATE TABLE link_daily_stats (
    link_id         BIGINT NOT NULL REFERENCES links (id),
    stat_date       DATE   NOT NULL,
    total_clicks    BIGINT NOT NULL DEFAULT 0,
    unique_visitors BIGINT NOT NULL DEFAULT 0,
    mobile_clicks   BIGINT NOT NULL DEFAULT 0,
    desktop_clicks  BIGINT NOT NULL DEFAULT 0,
    tablet_clicks   BIGINT NOT NULL DEFAULT 0,
    bot_clicks      BIGINT NOT NULL DEFAULT 0,
    other_clicks    BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (link_id, stat_date)
);

CREATE TABLE link_hourly_stats (
    link_id      BIGINT      NOT NULL REFERENCES links (id),
    stat_hour    TIMESTAMPTZ NOT NULL,
    total_clicks BIGINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (link_id, stat_hour)
);

CREATE TABLE link_referrer_daily_stats (
    link_id         BIGINT       NOT NULL REFERENCES links (id),
    stat_date       DATE         NOT NULL,
    referrer_domain VARCHAR(255) NOT NULL, -- '(direct)' when no Referer header
    clicks          BIGINT       NOT NULL DEFAULT 0,
    PRIMARY KEY (link_id, stat_date, referrer_domain)
);

-- One row per (link, day, visitor key) so unique_visitors increments at most once per visitor/day.
CREATE TABLE link_daily_visitors (
    link_id     BIGINT      NOT NULL REFERENCES links (id),
    stat_date   DATE        NOT NULL,
    visitor_key VARCHAR(64) NOT NULL,
    PRIMARY KEY (link_id, stat_date, visitor_key)
);
