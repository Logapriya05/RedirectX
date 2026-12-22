package com.logapriya.redirectx.analytics;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.logapriya.redirectx.common.AppProperties;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Polls pending outbox rows and delivers them through the configured transport.
 *
 * <p>FOR UPDATE SKIP LOCKED lets several app instances poll concurrently without picking the
 * same rows. A row is marked published only after the transport confirms delivery; on failure
 * it is rescheduled with exponential backoff. The transport receives the whole batch at once. A crash after send but before the UPDATE causes a
 * re-send, which is why consumers deduplicate by event_id (at-least-once + idempotency).
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ClickEventTransport transport;
    private final AppProperties.Outbox cfg;
    private final Counter published, failed;
    private final AtomicLong backlog = new AtomicLong();
    private final AtomicLong oldestPendingAgeSeconds = new AtomicLong();
    private final AtomicLong deadCount = new AtomicLong();

    record Row(long id, String aggregateId, String payload, int attempts) {}

    public OutboxPublisher(JdbcTemplate jdbc, TransactionTemplate tx, ClickEventTransport transport,
                           AppProperties props, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.transport = transport;
        this.cfg = props.outbox();
        this.published = metrics.counter("redirectx.outbox.published");
        this.failed = metrics.counter("redirectx.outbox.publish_failures");
        metrics.gauge("redirectx.outbox.backlog", backlog);
        metrics.gauge("redirectx.outbox.oldest_pending_age_seconds", oldestPendingAgeSeconds);
        metrics.gauge("redirectx.outbox.dead", deadCount);
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval:PT1S}")
    public void poll() {
        try {
            refreshGauges(); // before publishing too, so a stuck broker still shows the backlog
            int n;
            do {
                n = publishBatch();
            } while (n == cfg.batchSize());
            refreshGauges();
        } catch (Exception e) {
            log.warn("Outbox poll failed: {}", e.toString());
        }
    }

    /** Returns how many rows were picked up, or -1 if any delivery in the batch failed. */
    public int publishBatch() {
        Integer count = tx.execute(status -> {
            List<Row> rows = jdbc.query("""
                    SELECT id, aggregate_id, payload, attempts FROM outbox_events
                    WHERE published_at IS NULL AND next_attempt_at <= now() AND attempts < ?
                    ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED""",
                    (rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4)),
                    cfg.maxAttempts(), cfg.batchSize());
            if (rows.isEmpty()) return 0;
            ClickEventTransport.Result result = transport.publish(rows.stream()
                    .map(r -> new ClickEventTransport.Message(r.id(), r.aggregateId(), r.payload())).toList());

            jdbc.batchUpdate("UPDATE outbox_events SET published_at = now(), attempts = attempts + 1 WHERE id = ?",
                    result.delivered().stream().map(id -> new Object[]{id}).toList());
            published.increment(result.delivered().size());
            for (Row row : rows) {
                String err = result.failed().get(row.id());
                if (err == null) continue;
                failed.increment();
                Instant next = Instant.now().plus(withJitter(backoff(row.attempts() + 1)));
                jdbc.update("UPDATE outbox_events SET attempts = attempts + 1, next_attempt_at = ?, last_error = ? WHERE id = ?",
                        Timestamp.from(next), err.substring(0, Math.min(err.length(), 500)), row.id());
                log.warn("Outbox delivery failed for row {} (attempt {}): {}", row.id(), row.attempts() + 1, err);
            }
            return result.failed().isEmpty() ? rows.size() : -1;
        });
        return count == null ? 0 : count;
    }

    /**
     * Published rows are only kept for debugging/replay: delete those older than 24 h, in small
     * chunks so the job never holds long locks.
     */
    @Scheduled(fixedDelayString = "PT10M", initialDelayString = "PT1M")
    public void purgePublished() {
        try {
            int deleted;
            do {
                deleted = jdbc.update("""
                        DELETE FROM outbox_events WHERE id IN (
                            SELECT id FROM outbox_events
                            WHERE published_at IS NOT NULL AND published_at < now() - interval '24 hours'
                            LIMIT 5000)""");
            } while (deleted == 5000);
        } catch (Exception e) {
            log.warn("Outbox purge failed: {}", e.toString());
        }
    }

    public record OutboxStatus(long pending, long oldestPendingAgeSeconds, long dead, List<String> recentErrors) {}

    /** Operator view of the outbox: what is waiting, what gave up, and why. */
    public OutboxStatus status() {
        refreshGauges();
        List<String> errors = jdbc.queryForList("""
                SELECT DISTINCT last_error FROM outbox_events
                WHERE published_at IS NULL AND last_error IS NOT NULL LIMIT 5""", String.class);
        return new OutboxStatus(backlog.get(), oldestPendingAgeSeconds.get(), deadCount.get(), errors);
    }

    /**
     * Gives rows that exhausted max-attempts another full set of attempts, starting now. Use after
     * fixing the cause (broker back, bad config fixed). Safe to repeat: delivery is idempotent downstream.
     */
    public int requeueDead() {
        int n = jdbc.update("""
                UPDATE outbox_events SET attempts = 0, next_attempt_at = now()
                WHERE published_at IS NULL AND attempts >= ?""", cfg.maxAttempts());
        refreshGauges();
        return n;
    }

    /** ±20% so rows that failed together (broker outage) do not all retry in the same instant. */
    static Duration withJitter(Duration base) {
        double factor = 0.8 + java.util.concurrent.ThreadLocalRandom.current().nextDouble() * 0.4;
        return Duration.ofMillis((long) (base.toMillis() * factor));
    }

    static Duration backoff(int attempt) {
        long seconds = Math.min(300, 1L << Math.min(attempt, 9)); // 2s, 4s, 8s ... capped at 5 min
        return Duration.ofSeconds(seconds);
    }

    void refreshGauges() {
        jdbc.query("""
                SELECT count(*) FILTER (WHERE attempts < ?),
                       coalesce(extract(epoch FROM now() - min(created_at) FILTER (WHERE attempts < ?)), 0),
                       count(*) FILTER (WHERE attempts >= ?)
                FROM outbox_events WHERE published_at IS NULL""",
                rs -> {
                    backlog.set(rs.getLong(1));
                    oldestPendingAgeSeconds.set((long) rs.getDouble(2));
                    deadCount.set(rs.getLong(3));
                }, cfg.maxAttempts(), cfg.maxAttempts(), cfg.maxAttempts());
    }
}
