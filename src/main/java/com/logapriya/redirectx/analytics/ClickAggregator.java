package com.logapriya.redirectx.analytics;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Idempotent analytics update. In ONE transaction: insert the raw click keyed by event_id
 * (ON CONFLICT DO NOTHING), and only if that row is new, upsert the daily/hourly/referrer
 * aggregates. A duplicate delivery inserts nothing and changes nothing. A crash mid-way rolls
 * back everything, so a redelivery applies the event exactly once. All buckets are UTC.
 */
@Component
public class ClickAggregator {

    private final JdbcTemplate jdbc;
    private final Counter applied, duplicates;

    public ClickAggregator(JdbcTemplate jdbc, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.applied = metrics.counter("redirectx.analytics.events", "result", "applied");
        this.duplicates = metrics.counter("redirectx.analytics.events", "result", "duplicate");
    }

    /** @return true if applied, false if it was a duplicate. */
    @Transactional
    public boolean apply(ClickEvent e) {
        int inserted = jdbc.update("""
                INSERT INTO click_events (event_id, link_id, occurred_at, referrer_domain, device_category, visitor_key)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (event_id) DO NOTHING""",
                e.eventId(), e.linkId(), Timestamp.from(e.occurredAt()), e.referrerDomain(), e.deviceCategory(), e.visitorKey());
        if (inserted == 0) {
            duplicates.increment();
            return false;
        }
        LocalDate day = e.occurredAt().atOffset(ZoneOffset.UTC).toLocalDate();
        int newVisitor = jdbc.update("""
                INSERT INTO link_daily_visitors (link_id, stat_date, visitor_key) VALUES (?, ?, ?)
                ON CONFLICT DO NOTHING""", e.linkId(), day, e.visitorKey());
        String d = e.deviceCategory();
        jdbc.update("""
                INSERT INTO link_daily_stats (link_id, stat_date, total_clicks, unique_visitors,
                    mobile_clicks, desktop_clicks, tablet_clicks, bot_clicks, other_clicks)
                VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (link_id, stat_date) DO UPDATE SET
                    total_clicks    = link_daily_stats.total_clicks    + 1,
                    unique_visitors = link_daily_stats.unique_visitors + EXCLUDED.unique_visitors,
                    mobile_clicks   = link_daily_stats.mobile_clicks   + EXCLUDED.mobile_clicks,
                    desktop_clicks  = link_daily_stats.desktop_clicks  + EXCLUDED.desktop_clicks,
                    tablet_clicks   = link_daily_stats.tablet_clicks   + EXCLUDED.tablet_clicks,
                    bot_clicks      = link_daily_stats.bot_clicks      + EXCLUDED.bot_clicks,
                    other_clicks    = link_daily_stats.other_clicks    + EXCLUDED.other_clicks""",
                e.linkId(), day, newVisitor,
                flag(d, "mobile"), flag(d, "desktop"), flag(d, "tablet"), flag(d, "bot"), flag(d, "other"));
        jdbc.update("""
                INSERT INTO link_hourly_stats (link_id, stat_hour, total_clicks) VALUES (?, ?, 1)
                ON CONFLICT (link_id, stat_hour) DO UPDATE SET total_clicks = link_hourly_stats.total_clicks + 1""",
                e.linkId(), Timestamp.from(e.occurredAt().truncatedTo(ChronoUnit.HOURS)));
        jdbc.update("""
                INSERT INTO link_referrer_daily_stats (link_id, stat_date, referrer_domain, clicks) VALUES (?, ?, ?, 1)
                ON CONFLICT (link_id, stat_date, referrer_domain) DO UPDATE SET clicks = link_referrer_daily_stats.clicks + 1""",
                e.linkId(), day, e.referrerDomain() == null ? "(direct)" : e.referrerDomain());
        applied.increment();
        return true;
    }

    private static int flag(String device, String bucket) {
        return device.equals(bucket) ? 1 : 0;
    }
}
