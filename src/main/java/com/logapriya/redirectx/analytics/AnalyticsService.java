package com.logapriya.redirectx.analytics;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.logapriya.redirectx.analytics.AnalyticsDtos.DeviceBreakdown;
import com.logapriya.redirectx.analytics.AnalyticsDtos.Point;
import com.logapriya.redirectx.analytics.AnalyticsDtos.ReferrerCount;
import com.logapriya.redirectx.analytics.AnalyticsDtos.Summary;
import com.logapriya.redirectx.analytics.AnalyticsDtos.TimeSeries;
import com.logapriya.redirectx.analytics.AnalyticsDtos.TopLink;
import com.logapriya.redirectx.common.ApiException;
import com.logapriya.redirectx.link.LinkService;

/**
 * Dashboard reads come only from pre-aggregated tables, never from a scan of raw click_events.
 * Every link-specific query first verifies ownership through LinkService.getOwned (404 otherwise).
 */
@Service
public class AnalyticsService {

    private static final int MAX_DAYS = 366;
    private static final int MAX_HOURLY_DAYS = 7;

    private final JdbcTemplate jdbc;
    private final LinkService links;

    public AnalyticsService(JdbcTemplate jdbc, LinkService links) {
        this.jdbc = jdbc;
        this.links = links;
    }

    public record Range(LocalDate from, LocalDate to) {}

    public static Range range(LocalDate from, LocalDate to, int maxDays) {
        LocalDate t = to != null ? to : LocalDate.now(ZoneOffset.UTC);
        LocalDate f = from != null ? from : t.minusDays(29);
        if (f.isAfter(t)) throw ApiException.badRequest("invalid_range", "from must be on or before to");
        if (ChronoUnit.DAYS.between(f, t) + 1 > maxDays) {
            throw ApiException.badRequest("invalid_range", "range must be at most " + maxDays + " days");
        }
        return new Range(f, t);
    }

    public Summary summary(long ownerId, long linkId, LocalDate from, LocalDate to) {
        links.getOwned(ownerId, linkId);
        Range r = range(from, to, MAX_DAYS);
        return jdbc.queryForObject("""
                SELECT coalesce(sum(total_clicks),0), coalesce(sum(unique_visitors),0) FROM link_daily_stats
                WHERE link_id = ? AND stat_date BETWEEN ? AND ?""",
                (rs, i) -> new Summary(linkId, r.from(), r.to(), rs.getLong(1), rs.getLong(2),
                        pendingEvents(linkId), java.time.Instant.now()),
                linkId, Date.valueOf(r.from()), Date.valueOf(r.to()));
    }

    // Uses the partial index on unpublished rows, which stays small in normal operation
    private long pendingEvents(long linkId) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND aggregate_id = ?",
                Long.class, String.valueOf(linkId));
        return n == null ? 0 : n;
    }

    /** Zero-filled series so the chart shows gaps honestly instead of joining distant points. */
    public TimeSeries timeseries(long ownerId, long linkId, LocalDate from, LocalDate to, String interval) {
        links.getOwned(ownerId, linkId);
        String iv = interval == null ? "day" : interval.toLowerCase();
        Map<Instant, Long> counts = new HashMap<>();
        List<Point> points = new ArrayList<>();
        switch (iv) {
            case "day" -> {
                Range r = range(from, to, MAX_DAYS);
                jdbc.query("SELECT stat_date, total_clicks FROM link_daily_stats WHERE link_id = ? AND stat_date BETWEEN ? AND ?",
                        rs -> { counts.put(rs.getDate(1).toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC), rs.getLong(2)); },
                        linkId, Date.valueOf(r.from()), Date.valueOf(r.to()));
                for (LocalDate d = r.from(); !d.isAfter(r.to()); d = d.plusDays(1)) {
                    Instant k = d.atStartOfDay().toInstant(ZoneOffset.UTC);
                    points.add(new Point(k, counts.getOrDefault(k, 0L)));
                }
            }
            case "hour" -> {
                LocalDate t = to != null ? to : LocalDate.now(ZoneOffset.UTC);
                Range r = range(from != null ? from : t.minusDays(1), t, MAX_HOURLY_DAYS);
                Instant start = r.from().atStartOfDay().toInstant(ZoneOffset.UTC);
                Instant end = r.to().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
                jdbc.query("SELECT stat_hour, total_clicks FROM link_hourly_stats WHERE link_id = ? AND stat_hour >= ? AND stat_hour < ?",
                        rs -> { counts.put(rs.getTimestamp(1).toInstant(), rs.getLong(2)); },
                        linkId, Timestamp.from(start), Timestamp.from(end));
                for (Instant h = start; h.isBefore(end); h = h.plus(1, ChronoUnit.HOURS)) {
                    points.add(new Point(h, counts.getOrDefault(h, 0L)));
                }
            }
            default -> throw ApiException.badRequest("invalid_interval", "interval must be day or hour");
        }
        return new TimeSeries(linkId, iv, points);
    }

    public List<ReferrerCount> referrers(long ownerId, long linkId, LocalDate from, LocalDate to) {
        links.getOwned(ownerId, linkId);
        Range r = range(from, to, MAX_DAYS);
        return jdbc.query("""
                SELECT referrer_domain, sum(clicks) AS c FROM link_referrer_daily_stats
                WHERE link_id = ? AND stat_date BETWEEN ? AND ?
                GROUP BY referrer_domain ORDER BY c DESC, referrer_domain LIMIT 10""",
                (rs, i) -> new ReferrerCount(rs.getString(1), rs.getLong(2)),
                linkId, Date.valueOf(r.from()), Date.valueOf(r.to()));
    }

    public DeviceBreakdown devices(long ownerId, long linkId, LocalDate from, LocalDate to) {
        links.getOwned(ownerId, linkId);
        Range r = range(from, to, MAX_DAYS);
        return jdbc.queryForObject("""
                SELECT coalesce(sum(mobile_clicks),0), coalesce(sum(desktop_clicks),0), coalesce(sum(tablet_clicks),0),
                       coalesce(sum(bot_clicks),0), coalesce(sum(other_clicks),0)
                FROM link_daily_stats WHERE link_id = ? AND stat_date BETWEEN ? AND ?""",
                (rs, i) -> new DeviceBreakdown(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5)),
                linkId, Date.valueOf(r.from()), Date.valueOf(r.to()));
    }

    /** Owner's links ranked by clicks in the range. Owner filter is in the SQL join. */
    public List<TopLink> topLinks(long ownerId, LocalDate from, LocalDate to, int limit) {
        Range r = range(from, to, MAX_DAYS);
        int safeLimit = Math.min(Math.max(limit, 1), 50);
        return jdbc.query("""
                SELECT l.id, l.short_code, l.destination_url, sum(s.total_clicks) AS c
                FROM link_daily_stats s JOIN links l ON l.id = s.link_id
                WHERE l.owner_id = ? AND l.status <> 'DELETED' AND s.stat_date BETWEEN ? AND ?
                GROUP BY l.id, l.short_code, l.destination_url ORDER BY c DESC, l.id LIMIT ?""",
                (rs, i) -> new TopLink(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4)),
                ownerId, Date.valueOf(r.from()), Date.valueOf(r.to()), safeLimit);
    }
}
