package com.logapriya.redirectx.common;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Typed view of the {@code app.*} block in application.yml. Records keep configuration immutable. */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        String publicBaseUrl,
        List<String> corsAllowedOrigins,
        Security security,
        Shortcode shortcode,
        Cache cache,
        Analytics analytics,
        Outbox outbox,
        RateLimits rateLimits,
        Quota quota) {

    public record Security(String jwtSecret, Duration jwtTtl) {}

    public record Shortcode(int length, int maxAttempts) {}

    public record Cache(Duration maxTtl, int breakerFailureThreshold, Duration breakerOpenFor) {}

    public record Analytics(String transport, String topic, int captureQueueCapacity, String visitorHashSecret,
                            Duration rawRetention) {}

    public record Outbox(Duration pollInterval, int batchSize, int maxAttempts) {}

    /** Per-window request limits; 0 disables a limit. */
    public record RateLimits(int linkCreatePerUserPerMinute, int authPerIpPerMinute,
                             int redirectPerIpPerMinute, int abuseReportPerIpPerHour) {}

    public record Quota(int maxLinksPerUser) {}
}
