package com.logapriya.redirectx.analytics;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.logapriya.redirectx.auth.CurrentUser;
import com.logapriya.redirectx.common.AuditLog;

/** ADMIN only (SecurityConfig matches /api/v1/admin/**). See docs/runbook.md "Outbox backlog". */
@RestController
@RequestMapping("/api/v1/admin/outbox")
public class OutboxAdminController {

    private final OutboxPublisher outbox;
    private final AuditLog audit;

    public OutboxAdminController(OutboxPublisher outbox, AuditLog audit) {
        this.outbox = outbox;
        this.audit = audit;
    }

    @GetMapping
    public OutboxPublisher.OutboxStatus status() {
        return outbox.status();
    }

    @PostMapping("/requeue-dead")
    public Map<String, Integer> requeueDead() {
        int n = outbox.requeueDead();
        audit.record(CurrentUser.id(), "OUTBOX_REQUEUED", null, "{\"rows\":" + n + "}");
        return Map.of("requeued", n);
    }
}
