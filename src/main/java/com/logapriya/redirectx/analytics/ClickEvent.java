package com.logapriya.redirectx.analytics;

import java.time.Instant;
import java.util.UUID;

/**
 * Versioned click event schema (v1). Contains no raw IP address or full user agent: only a
 * daily-rotating salted visitor hash, a coarse device category and the referrer domain.
 * Evolve by adding optional fields; a breaking change bumps schemaVersion and the topic suffix.
 */
public record ClickEvent(
        int schemaVersion,
        UUID eventId,
        long linkId,
        Instant occurredAt,
        String referrerDomain,
        String deviceCategory,
        String visitorKey) {

    public static final int CURRENT_VERSION = 1;
    public static final String TYPE = "link.clicked";
}
