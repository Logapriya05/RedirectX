package com.logapriya.redirectx.abuse;

import java.sql.Timestamp;
import java.util.List;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.logapriya.redirectx.abuse.AbuseDtos.Action;
import com.logapriya.redirectx.abuse.AbuseDtos.CreateReportRequest;
import com.logapriya.redirectx.abuse.AbuseDtos.ReportCreated;
import com.logapriya.redirectx.abuse.AbuseDtos.ReportPage;
import com.logapriya.redirectx.abuse.AbuseDtos.ReportView;
import com.logapriya.redirectx.common.ApiException;
import com.logapriya.redirectx.common.AuditLog;
import com.logapriya.redirectx.link.LinkService;

/**
 * Anyone (logged in or not) can report a short link. Admins review open reports and either
 * disable the link (which resolves every open report on it) or dismiss the report.
 */
@Service
public class AbuseService {

    private final JdbcTemplate jdbc;
    private final LinkService links;
    private final AuditLog audit;

    public AbuseService(JdbcTemplate jdbc, LinkService links, AuditLog audit) {
        this.jdbc = jdbc;
        this.links = links;
        this.audit = audit;
    }

    @Transactional
    public ReportCreated report(Long reporterId, CreateReportRequest req) {
        Long linkId;
        try {
            linkId = jdbc.queryForObject("SELECT id FROM links WHERE short_code = ? AND status <> 'DELETED'",
                    Long.class, req.shortCode().trim());
        } catch (EmptyResultDataAccessException e) {
            throw ApiException.notFound("Short link");
        }
        Long id = jdbc.queryForObject("""
                INSERT INTO abuse_reports (link_id, reporter_id, reason, details) VALUES (?, ?, ?, ?) RETURNING id""",
                Long.class, linkId, reporterId, req.reason().name(), req.details());
        return new ReportCreated(id, "OPEN");
    }

    private static final String VIEW = """
            SELECT r.id, l.short_code, l.id AS link_id, l.destination_url, l.status AS link_status, r.reason, r.details,
                   r.status, r.resolution, r.created_at, r.resolved_at,
                   (SELECT count(*) FROM abuse_reports o WHERE o.link_id = r.link_id AND o.status = 'OPEN') AS open_for_link
            FROM abuse_reports r JOIN links l ON l.id = r.link_id
            """;

    private static ReportView map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp resolved = rs.getTimestamp("resolved_at");
        return new ReportView(rs.getLong("id"), rs.getString("short_code"), rs.getLong("link_id"),
                rs.getString("destination_url"), rs.getString("link_status"), rs.getString("reason"),
                rs.getString("details"), rs.getString("status"), rs.getString("resolution"),
                rs.getTimestamp("created_at").toInstant(), resolved == null ? null : resolved.toInstant(),
                rs.getLong("open_for_link"));
    }

    @Transactional(readOnly = true)
    public ReportPage list(String status, int page, int size) {
        String st = status == null ? "OPEN" : status.toUpperCase();
        if (!st.equals("OPEN") && !st.equals("RESOLVED")) {
            throw ApiException.badRequest("invalid_status", "status must be OPEN or RESOLVED");
        }
        int safeSize = Math.min(Math.max(size, 1), 100);
        int safePage = Math.max(page, 0);
        List<ReportView> items = jdbc.query(VIEW + " WHERE r.status = ? ORDER BY r.created_at, r.id LIMIT ? OFFSET ?",
                (rs, i) -> map(rs), st, safeSize, safePage * safeSize);
        Long total = jdbc.queryForObject("SELECT count(*) FROM abuse_reports WHERE status = ?", Long.class, st);
        return new ReportPage(items, safePage, safeSize, total == null ? 0 : total);
    }

    @Transactional
    public ReportView resolve(long adminId, long reportId, Action action) {
        Long linkId;
        String status;
        try {
            var row = jdbc.queryForMap("SELECT link_id, status FROM abuse_reports WHERE id = ? FOR UPDATE", reportId);
            linkId = ((Number) row.get("link_id")).longValue();
            status = (String) row.get("status");
        } catch (EmptyResultDataAccessException e) {
            throw ApiException.notFound("Report");
        }
        if (!"OPEN".equals(status)) {
            throw new ApiException(HttpStatus.CONFLICT, "already_resolved", "Report is already resolved");
        }
        if (action == Action.DISABLE_LINK) {
            links.adminDisable(adminId, linkId, "{\"reportId\":" + reportId + "}");
            // One decision covers every open report on the same link
            jdbc.update("""
                    UPDATE abuse_reports SET status = 'RESOLVED', resolution = 'LINK_DISABLED', resolved_by = ?, resolved_at = now()
                    WHERE link_id = ? AND status = 'OPEN'""", adminId, linkId);
        } else {
            jdbc.update("""
                    UPDATE abuse_reports SET status = 'RESOLVED', resolution = 'DISMISSED', resolved_by = ?, resolved_at = now()
                    WHERE id = ?""", adminId, reportId);
            audit.record(adminId, "ABUSE_REPORT_DISMISSED", linkId, "{\"reportId\":" + reportId + "}");
        }
        return jdbc.queryForObject(VIEW + " WHERE r.id = ?", (rs, i) -> map(rs), reportId);
    }
}
