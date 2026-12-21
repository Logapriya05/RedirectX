package com.logapriya.redirectx.analytics;

import java.sql.Timestamp;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.logapriya.redirectx.common.AppProperties;

/**
 * Privacy retention: raw click rows and per-day visitor keys older than app.analytics.raw-retention
 * (default 90 days) are deleted. Aggregated counters are kept, so dashboards keep working.
 * Deleting old click_events also ends their role as dedup records; an event redelivered after
 * 90 days would be counted again, which is acceptable because outbox rows and Kafka retention are
 * far shorter.
 */
@Component
public class ClickRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(ClickRetentionJob.class);
    private static final int CHUNK = 5000;

    private final JdbcTemplate jdbc;
    private final AppProperties props;

    public ClickRetentionJob(JdbcTemplate jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    @Scheduled(cron = "${app.analytics.retention-cron:0 30 3 * * *}", zone = "UTC")
    public void purge() {
        Instant cutoff = Instant.now().minus(props.analytics().rawRetention());
        long clicks = deleteInChunks("DELETE FROM click_events WHERE id IN (SELECT id FROM click_events WHERE occurred_at < ? LIMIT " + CHUNK + ")",
                Timestamp.from(cutoff));
        long visitors = deleteInChunks("""
                DELETE FROM link_daily_visitors WHERE ctid IN (
                    SELECT ctid FROM link_daily_visitors WHERE stat_date < ?::date LIMIT %d)""".formatted(CHUNK),
                Timestamp.from(cutoff));
        if (clicks + visitors > 0) log.info("Retention purge removed {} click rows and {} visitor keys older than {}", clicks, visitors, cutoff);
    }

    private long deleteInChunks(String sql, Object arg) {
        long total = 0;
        int n;
        do {
            n = jdbc.update(sql, arg);
            total += n;
        } while (n == CHUNK);
        return total;
    }
}
