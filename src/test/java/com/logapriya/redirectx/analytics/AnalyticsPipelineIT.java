package com.logapriya.redirectx.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.logapriya.redirectx.support.IntegrationTestBase;

class AnalyticsPipelineIT extends IntegrationTestBase {

    @Autowired ClickCaptureService capture;
    @Autowired OutboxPublisher publisher;
    @Autowired ClickAggregator aggregator;

    private void awaitOutboxRows(long expected) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            capture.drainNow();
            if (jdbc.queryForObject("SELECT count(*) FROM outbox_events", Long.class) >= expected) return;
            Thread.sleep(100);
        }
        throw new AssertionError("outbox did not reach " + expected + " rows");
    }

    @Test
    void redirectToClickToOutboxToAggregateToDashboard() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"flow1\"}").get("id").asLong();

        mvc.perform(get("/r/flow1").header("User-Agent", "Mozilla/5.0 (iPhone; Mobile)").header("Referer", "https://www.google.com/"));
        mvc.perform(get("/r/flow1").header("User-Agent", "Mozilla/5.0 (iPhone; Mobile)").header("Referer", "https://www.google.com/"));
        mvc.perform(get("/r/flow1").header("User-Agent", "Mozilla/5.0 (Windows NT 10.0)"));
        awaitOutboxRows(3);
        // Nothing is aggregated until the publisher runs: the redirect did not wait for analytics
        assertThat(jdbc.queryForObject("SELECT count(*) FROM click_events", Long.class)).isZero();

        publisher.publishBatch();

        mvc.perform(get("/api/v1/links/" + id + "/analytics/summary").header("Authorization", bearer(t)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalClicks").value(3))
                .andExpect(jsonPath("$.uniqueVisitors").value(2)); // same IP+UA twice = 1 visitor
        mvc.perform(get("/api/v1/links/" + id + "/analytics/devices").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$.mobile").value(2)).andExpect(jsonPath("$.desktop").value(1));
        mvc.perform(get("/api/v1/links/" + id + "/analytics/referrers").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$[0].referrer").value("google.com")).andExpect(jsonPath("$[0].clicks").value(2))
                .andExpect(jsonPath("$[1].referrer").value("(direct)"));
        mvc.perform(get("/api/v1/links/" + id + "/analytics/timeseries?interval=day").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$.points.length()").value(30))
                .andExpect(jsonPath("$.points[29].clicks").value(3));
        mvc.perform(get("/api/v1/links/" + id + "/analytics/timeseries?interval=hour").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$.points.length()").value(48));
        mvc.perform(get("/api/v1/analytics/top-links").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$[0].shortCode").value("flow1")).andExpect(jsonPath("$[0].clicks").value(3));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Long.class)).isZero();
    }

    @Test
    void duplicateEventDoesNotInflateAggregates() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\"}").get("id").asLong();
        var e = new ClickEvent(1, UUID.randomUUID(), id, Instant.now(), "t.co", "desktop", "visitor-1");

        assertThat(aggregator.apply(e)).isTrue();
        assertThat(aggregator.apply(e)).isFalse(); // redelivery
        assertThat(aggregator.apply(e)).isFalse();

        assertThat(jdbc.queryForObject("SELECT total_clicks FROM link_daily_stats WHERE link_id = ?", Long.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT sum(total_clicks) FROM link_hourly_stats WHERE link_id = ?", Long.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT clicks FROM link_referrer_daily_stats WHERE link_id = ?", Long.class, id)).isEqualTo(1);
    }

    @Test
    void crashAfterSendBeforeMarkPublishedIsSafeToReplay() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"crash1\"}").get("id").asLong();
        mvc.perform(get("/r/crash1"));
        awaitOutboxRows(1);
        publisher.publishBatch();
        // Simulate a crash between "transport delivered" and "UPDATE published_at" committing:
        jdbc.update("UPDATE outbox_events SET published_at = NULL");
        publisher.publishBatch(); // the event is delivered a second time (at-least-once)

        assertThat(jdbc.queryForObject("SELECT total_clicks FROM link_daily_stats WHERE link_id = ?", Long.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Long.class)).isZero();
    }

    @Test
    void failedDeliveryStaysPendingWithBackoff() {
        // A poison payload makes the local transport throw: the row must not be marked published
        jdbc.update("""
                INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, event_type, payload)
                VALUES (?, 'link', '1', 'link.clicked', '{broken')""", UUID.randomUUID());
        assertThat(publisher.publishBatch()).isEqualTo(-1); // batch stops at the first failure
        var row = jdbc.queryForMap("SELECT published_at, attempts, next_attempt_at > now() AS deferred, last_error FROM outbox_events");
        assertThat(row.get("published_at")).isNull();
        assertThat(row.get("attempts")).isEqualTo(1);
        assertThat(row.get("deferred")).isEqualTo(true);
        assertThat(row.get("last_error")).isNotNull();
        // Not picked up again before its backoff elapses
        assertThat(publisher.publishBatch()).isZero();
    }
}
