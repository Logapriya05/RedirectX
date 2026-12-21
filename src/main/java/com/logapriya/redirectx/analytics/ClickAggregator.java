package com.logapriya.redirectx.analytics;

import java.sql.Connection;
import java.sql.Savepoint;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Idempotent, batched analytics update. In ONE transaction per batch:
 * <ol>
 *   <li>Multi-row INSERT of raw clicks keyed by event_id with ON CONFLICT DO NOTHING RETURNING:
 *       only events that were not seen before come back. Redeliveries change nothing.</li>
 *   <li>Same for (link, day, visitor) rows, to count new unique visitors.</li>
 *   <li>Combine the new events in memory and write ONE upsert per (link, day), (link, hour) and
 *       (link, day, referrer) instead of one per event. Keys are sorted so concurrent consumers
 *       lock rows in the same order (no deadlocks).</li>
 * </ol>
 * A crash anywhere rolls the whole batch back, so redelivery applies each event exactly once.
 *
 * <p>Failure isolation: the batch runs under a JDBC savepoint on the caller's connection. Inside the
 * outbox publisher's transaction, a failed batch rolls back only its own work and the caller can
 * retry events one by one. A {@link BatchRejectedException} is deliberately not a rollback trigger,
 * so it does not poison the publisher's transaction. (REQUIRES_NEW was tried first: it opened a
 * second connection while the publisher held outbox row locks, an app-level deadlock PostgreSQL
 * cannot detect. Spring's NESTED propagation is not supported by the Hibernate JPA dialect, hence
 * the manual savepoint.) Without an outer transaction (Kafka consumer) it simply starts a new one.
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
    @Transactional(noRollbackFor = BatchRejectedException.class) // self-call skips applyBatch's proxy
    public boolean apply(ClickEvent e) {
        return applyBatch(List.of(e)) == 1;
    }

    record DayKey(long linkId, LocalDate day) implements Comparable<DayKey> {
        public int compareTo(DayKey o) {
            int c = Long.compare(linkId, o.linkId);
            return c != 0 ? c : day.compareTo(o.day);
        }
    }

    record HourKey(long linkId, Instant hour) implements Comparable<HourKey> {
        public int compareTo(HourKey o) {
            int c = Long.compare(linkId, o.linkId);
            return c != 0 ? c : hour.compareTo(o.hour);
        }
    }

    record RefKey(long linkId, LocalDate day, String referrer) implements Comparable<RefKey> {
        public int compareTo(RefKey o) {
            int c = Long.compare(linkId, o.linkId);
            if (c != 0) return c;
            c = day.compareTo(o.day);
            return c != 0 ? c : referrer.compareTo(o.referrer);
        }
    }

    static final class DayAgg {
        long total, uniques, mobile, desktop, tablet, bot, other;

        void add(String device) {
            total++;
            switch (device) {
                case "mobile" -> mobile++;
                case "desktop" -> desktop++;
                case "tablet" -> tablet++;
                case "bot" -> bot++;
                default -> other++;
            }
        }
    }

    /** @return number of events newly applied (the rest were duplicates). */
    @Transactional(noRollbackFor = BatchRejectedException.class)
    public int applyBatch(List<ClickEvent> events) {
        if (events.isEmpty()) return 0;
        return jdbc.execute((ConnectionCallback<Integer>) con -> {
            Savepoint sp = con.setSavepoint();
            try {
                int n = applyInsideSavepoint(events);
                con.releaseSavepoint(sp);
                return n;
            } catch (RuntimeException e) {
                con.rollback(sp);
                throw new BatchRejectedException(e);
            }
        });
    }

    /** Thrown after the batch's own work was rolled back to its savepoint. */
    public static class BatchRejectedException extends RuntimeException {
        BatchRejectedException(RuntimeException cause) {
            super(cause.getMessage(), cause);
        }
    }

    private int applyInsideSavepoint(List<ClickEvent> events) {
        Map<UUID, ClickEvent> byId = new LinkedHashMap<>();
        for (ClickEvent e : events) byId.putIfAbsent(e.eventId(), e); // in-batch duplicates

        List<ClickEvent> fresh = insertNewClicks(new ArrayList<>(byId.values()));
        duplicates.increment(events.size() - fresh.size());
        if (fresh.isEmpty()) return 0;

        Map<DayKey, DayAgg> daily = new TreeMap<>();
        Map<HourKey, Long> hourly = new TreeMap<>();
        Map<RefKey, Long> referrers = new TreeMap<>();
        for (ClickEvent e : fresh) {
            LocalDate day = day(e.occurredAt());
            daily.computeIfAbsent(new DayKey(e.linkId(), day), k -> new DayAgg()).add(e.deviceCategory());
            hourly.merge(new HourKey(e.linkId(), e.occurredAt().truncatedTo(ChronoUnit.HOURS)), 1L, Long::sum);
            referrers.merge(new RefKey(e.linkId(), day, e.referrerDomain() == null ? "(direct)" : e.referrerDomain()), 1L, Long::sum);
        }
        insertNewVisitors(fresh).forEach((k, n) -> daily.get(k).uniques += n);

        jdbc.batchUpdate("""
                INSERT INTO link_daily_stats (link_id, stat_date, total_clicks, unique_visitors,
                    mobile_clicks, desktop_clicks, tablet_clicks, bot_clicks, other_clicks)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (link_id, stat_date) DO UPDATE SET
                    total_clicks    = link_daily_stats.total_clicks    + EXCLUDED.total_clicks,
                    unique_visitors = link_daily_stats.unique_visitors + EXCLUDED.unique_visitors,
                    mobile_clicks   = link_daily_stats.mobile_clicks   + EXCLUDED.mobile_clicks,
                    desktop_clicks  = link_daily_stats.desktop_clicks  + EXCLUDED.desktop_clicks,
                    tablet_clicks   = link_daily_stats.tablet_clicks   + EXCLUDED.tablet_clicks,
                    bot_clicks      = link_daily_stats.bot_clicks      + EXCLUDED.bot_clicks,
                    other_clicks    = link_daily_stats.other_clicks    + EXCLUDED.other_clicks""",
                new ArrayList<>(daily.entrySet()), daily.size(), (ps, en) -> {
                    DayAgg a = en.getValue();
                    ps.setLong(1, en.getKey().linkId());
                    ps.setObject(2, en.getKey().day());
                    ps.setLong(3, a.total);
                    ps.setLong(4, a.uniques);
                    ps.setLong(5, a.mobile);
                    ps.setLong(6, a.desktop);
                    ps.setLong(7, a.tablet);
                    ps.setLong(8, a.bot);
                    ps.setLong(9, a.other);
                });
        jdbc.batchUpdate("""
                INSERT INTO link_hourly_stats (link_id, stat_hour, total_clicks) VALUES (?, ?, ?)
                ON CONFLICT (link_id, stat_hour) DO UPDATE SET total_clicks = link_hourly_stats.total_clicks + EXCLUDED.total_clicks""",
                new ArrayList<>(hourly.entrySet()), hourly.size(), (ps, en) -> {
                    ps.setLong(1, en.getKey().linkId());
                    ps.setTimestamp(2, Timestamp.from(en.getKey().hour()));
                    ps.setLong(3, en.getValue());
                });
        jdbc.batchUpdate("""
                INSERT INTO link_referrer_daily_stats (link_id, stat_date, referrer_domain, clicks) VALUES (?, ?, ?, ?)
                ON CONFLICT (link_id, stat_date, referrer_domain) DO UPDATE SET clicks = link_referrer_daily_stats.clicks + EXCLUDED.clicks""",
                new ArrayList<>(referrers.entrySet()), referrers.size(), (ps, en) -> {
                    ps.setLong(1, en.getKey().linkId());
                    ps.setObject(2, en.getKey().day());
                    ps.setString(3, en.getKey().referrer());
                    ps.setLong(4, en.getValue());
                });
        applied.increment(fresh.size());
        return fresh.size();
    }

    private static LocalDate day(Instant t) {
        return t.atOffset(ZoneOffset.UTC).toLocalDate();
    }

    /** One statement for the whole batch; returns only the events whose event_id was new. */
    private List<ClickEvent> insertNewClicks(List<ClickEvent> events) {
        int n = events.size();
        UUID[] ids = new UUID[n];
        Long[] links = new Long[n];
        Timestamp[] times = new Timestamp[n];
        String[] refs = new String[n], devices = new String[n], visitors = new String[n];
        for (int i = 0; i < n; i++) {
            ClickEvent e = events.get(i);
            ids[i] = e.eventId();
            links[i] = e.linkId();
            times[i] = Timestamp.from(e.occurredAt());
            refs[i] = e.referrerDomain();
            devices[i] = e.deviceCategory();
            visitors[i] = e.visitorKey();
        }
        List<UUID> inserted = withArrays(con -> jdbc.queryForList("""
                INSERT INTO click_events (event_id, link_id, occurred_at, referrer_domain, device_category, visitor_key)
                SELECT * FROM unnest(?::uuid[], ?::bigint[], ?::timestamptz[], ?::text[], ?::text[], ?::text[])
                ON CONFLICT (event_id) DO NOTHING RETURNING event_id""", UUID.class,
                con.createArrayOf("uuid", ids), con.createArrayOf("bigint", links), con.createArrayOf("timestamptz", times),
                con.createArrayOf("text", refs), con.createArrayOf("text", devices), con.createArrayOf("text", visitors)));
        var set = new java.util.HashSet<>(inserted);
        return events.stream().filter(e -> set.contains(e.eventId())).toList();
    }

    /** Inserts (link, day, visitor) rows; returns how many were new per (link, day). */
    private Map<DayKey, Long> insertNewVisitors(List<ClickEvent> events) {
        int n = events.size();
        Long[] links = new Long[n];
        java.sql.Date[] days = new java.sql.Date[n];
        String[] visitors = new String[n];
        for (int i = 0; i < n; i++) {
            ClickEvent e = events.get(i);
            links[i] = e.linkId();
            days[i] = java.sql.Date.valueOf(day(e.occurredAt()));
            visitors[i] = e.visitorKey();
        }
        Map<DayKey, Long> out = new HashMap<>();
        withArrays(con -> {
            jdbc.query("""
                    INSERT INTO link_daily_visitors (link_id, stat_date, visitor_key)
                    SELECT DISTINCT * FROM unnest(?::bigint[], ?::date[], ?::text[])
                    ON CONFLICT DO NOTHING RETURNING link_id, stat_date""",
                    rs -> { out.merge(new DayKey(rs.getLong(1), rs.getDate(2).toLocalDate()), 1L, Long::sum); },
                    con.createArrayOf("bigint", links), con.createArrayOf("date", days), con.createArrayOf("text", visitors));
            return null;
        });
        return out;
    }

    private interface ArrayWork<T> { T run(Connection con) throws java.sql.SQLException; }

    /** Runs on the transaction's connection, so java.sql.Array objects can be created for it. */
    private <T> T withArrays(ArrayWork<T> work) {
        return jdbc.execute((ConnectionCallback<T>) work::run);
    }

}
