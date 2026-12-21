-- The publisher selects pending rows ORDER BY id. The V2 index was keyed on (next_attempt_at, id),
-- so PostgreSQL used the primary key instead and filtered out every already-published row
-- (measured: 159 ms per 100-row batch with 527k published rows). This partial index contains only
-- pending rows, already in id order, so each poll reads just the rows it returns.
DROP INDEX IF EXISTS ix_outbox_pending;
CREATE INDEX ix_outbox_pending_id ON outbox_events (id) WHERE published_at IS NULL;
-- Supports the retention job that deletes old published rows.
CREATE INDEX ix_outbox_published_at ON outbox_events (published_at) WHERE published_at IS NOT NULL;
