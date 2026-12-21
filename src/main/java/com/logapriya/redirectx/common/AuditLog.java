package com.logapriya.redirectx.common;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Append-only audit trail. Writes join the caller's transaction, so an audit row exists if and
 * only if the change it describes was committed.
 */
@Component
public class AuditLog {

    private final JdbcTemplate jdbc;

    public AuditLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(Long actorId, String action, Long linkId, String metadataJson) {
        jdbc.update("INSERT INTO audit_events (actor_id, action, link_id, metadata) VALUES (?, ?, ?, ?)",
                actorId, action, linkId, metadataJson);
    }
}
